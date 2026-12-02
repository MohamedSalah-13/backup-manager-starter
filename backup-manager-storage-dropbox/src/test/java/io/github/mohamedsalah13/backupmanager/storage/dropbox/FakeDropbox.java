package io.github.mohamedsalah13.backupmanager.storage.dropbox;

import com.dropbox.core.DbxRequestConfig;
import com.dropbox.core.http.HttpRequestor;
import com.dropbox.core.v2.DbxClientV2;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Dropbox's HTTP API, in memory, behind the real SDK.
 *
 * <p>Implements the routes the provider calls, with the rules of the real service that the
 * provider has to get right: paths are case-insensitive and come back lower-cased, folders
 * appear when a file is written into them, every session chunk but the last is a multiple of
 * 4 MB, session offsets must match what was received, and errors arrive as HTTP 409 with the
 * route's error in JSON.
 */
final class FakeDropbox extends HttpRequestor {

    static final int FOUR_MB = 4 * 1024 * 1024;
    static final String TOKEN = "fake-token";

    private static final JsonFactory JSON = new JsonFactory();

    private final Map<String, Node> nodes = new TreeMap<>();
    private final Map<String, Session> sessions = new HashMap<>();
    private final Map<String, Deque<Integer>> failures = new HashMap<>();
    private final AtomicInteger ids = new AtomicInteger();

    /** Every route called, in order. */
    final List<String> calls = new CopyOnWriteArrayList<>();
    /** How many entries one list_folder page holds. */
    volatile int pageSize = 1000;
    volatile String acceptedToken = TOKEN;
    volatile long used = 300;
    volatile long allocated = 1000;

    DbxClientV2 client() {
        return client(TOKEN);
    }

    DbxClientV2 client(String token) {
        return new DbxClientV2(DbxRequestConfig.newBuilder("backup-manager-test").withHttpRequestor(this).build(), token);
    }

    /** The next calls to {@code route} answer with these HTTP statuses, one per call. */
    synchronized void failNext(String route, int... statuses) {
        Deque<Integer> queue = failures.computeIfAbsent(route, r -> new ArrayDeque<>());
        for (int status : statuses) {
            queue.add(status);
        }
    }

    synchronized byte[] content(String path) {
        Node node = nodes.get(key(path));
        return node == null || node.folder ? null : node.content;
    }

    synchronized void put(String path, byte[] content) {
        write(path, content);
    }

    // ------------------------------------------------------------- transport

    @Override
    public Response doGet(String url, Iterable<Header> headers) throws IOException {
        throw new IOException("The provider has no reason to GET " + url);
    }

    @Override
    public Uploader startPut(String url, Iterable<Header> headers) throws IOException {
        throw new IOException("The provider has no reason to PUT " + url);
    }

    @Override
    public Uploader startPost(String url, Iterable<Header> headers) {
        Map<String, String> headerMap = new HashMap<>();
        for (Header header : headers) {
            headerMap.put(header.getKey().toLowerCase(Locale.ROOT), header.getValue());
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        return new Uploader() {
            @Override
            public OutputStream getBody() {
                return body;
            }

            @Override
            public void close() {
            }

            @Override
            public void abort() {
            }

            @Override
            public Response finish() throws IOException {
                synchronized (FakeDropbox.this) {
                    return handle(url, headerMap, body.toByteArray());
                }
            }
        };
    }

    private Response handle(String url, Map<String, String> headers, byte[] body) throws IOException {
        String route = url.substring(url.indexOf("/2/") + 3);
        calls.add(route);

        if (!("Bearer " + acceptedToken).equals(headers.get("authorization"))) {
            return json(401, "{\"error_summary\":\"invalid_access_token/\",\"error\":{\".tag\":\"invalid_access_token\"}}");
        }
        Deque<Integer> failing = failures.get(route);
        if (failing != null && !failing.isEmpty()) {
            int status = failing.poll();
            Map<String, List<String>> extra = new HashMap<>();
            extra.put("Retry-After", List.of("0"));
            String error = status == 429
                    ? "{\"error_summary\":\"too_many_requests/\",\"error\":{\"reason\":{\".tag\":\"too_many_requests\"},\"retry_after\":0}}"
                    : "Internal server error";
            return new Response(status, stream(error.getBytes(StandardCharsets.UTF_8)), extra);
        }

        boolean content = url.contains("content.dropboxapi.com");
        Map<String, Object> arg = parse(content ? headers.get("dropbox-api-arg") : new String(body, StandardCharsets.UTF_8));

        return switch (route) {
            case "users/get_current_account" -> json(200, account());
            case "users/get_space_usage" -> json(200, "{\"used\":" + used
                    + ",\"allocation\":{\".tag\":\"individual\",\"allocated\":" + allocated + "}}");
            case "files/upload" -> json(200, fileJson(write(text(arg, "path"), body)));
            case "files/upload_session/start" -> {
                String id = "session-" + ids.incrementAndGet();
                Session session = new Session();
                session.append(body);
                sessions.put(id, session);
                yield json(200, "{\"session_id\":\"" + id + "\"}");
            }
            case "files/upload_session/append_v2" -> {
                Response refused = appendToSession(map(arg, "cursor"), body);
                yield refused != null ? refused : json(200, "null");
            }
            case "files/upload_session/finish" -> {
                Response refused = appendToSession(map(arg, "cursor"), body);
                if (refused != null) {
                    yield refused;
                }
                Session session = sessions.remove(text(map(arg, "cursor"), "session_id"));
                for (int i = 0; i < session.chunks.size() - 1; i++) {
                    if (session.chunks.get(i) % FOUR_MB != 0) {
                        yield json(400, "\"Every chunk but the last must be a multiple of 4 MB, chunk " + i
                                + " was " + session.chunks.get(i) + " bytes\"");
                    }
                }
                yield json(200, fileJson(write(text(map(arg, "commit"), "path"), session.data.toByteArray())));
            }
            case "files/download" -> {
                Node node = nodes.get(key(text(arg, "path")));
                if (node == null || node.folder) {
                    yield pathError("path", "not_found");
                }
                Map<String, List<String>> result = new HashMap<>();
                result.put("Dropbox-API-Result", List.of(headerSafe(fileJson(node))));
                yield new Response(200, stream(node.content), result);
            }
            case "files/get_metadata" -> {
                Node node = nodes.get(key(text(arg, "path")));
                yield node == null ? pathError("path", "not_found") : json(200, metadataJson(node));
            }
            case "files/delete_v2" -> {
                String key = key(text(arg, "path"));
                Node node = nodes.get(key);
                if (node == null) {
                    yield pathError("path_lookup", "not_found");
                }
                nodes.keySet().removeIf(k -> k.equals(key) || k.startsWith(key + "/"));
                yield json(200, "{\"metadata\":" + metadataJson(node) + "}");
            }
            case "files/list_folder" -> {
                String folder = key(text(arg, "path"));
                if (!folder.isEmpty() && (nodes.get(folder) == null || !nodes.get(folder).folder)) {
                    yield pathError("path", "not_found");
                }
                yield listPage(folder, 0);
            }
            case "files/list_folder/continue" -> {
                String[] cursor = text(arg, "cursor").split("\\|", 2);
                yield listPage(cursor[1], Integer.parseInt(cursor[0]));
            }
            default -> json(400, "\"FakeDropbox does not implement " + route + "\"");
        };
    }

    // ---------------------------------------------------------------- model

    private Node write(String path, byte[] content) {
        String display = path;
        // Folders appear as soon as something is written into them.
        int slash = display.indexOf('/', 1);
        while (slash > 0) {
            String folder = display.substring(0, slash);
            nodes.computeIfAbsent(key(folder), k -> new Node(folder, null, true, nextId()));
            slash = display.indexOf('/', slash + 1);
        }
        Node file = new Node(display, content, false, nextId());
        nodes.put(key(path), file);
        return file;
    }

    private Response appendToSession(Map<String, Object> cursor, byte[] body) throws IOException {
        Session session = sessions.get(text(cursor, "session_id"));
        if (session == null) {
            return pathError("not_found", null);
        }
        long offset = ((Number) cursor.get("offset")).longValue();
        if (offset != session.data.size()) {
            return json(409, "{\"error_summary\":\"incorrect_offset/\",\"error\":{\".tag\":\"incorrect_offset\",\"correct_offset\":"
                    + session.data.size() + "}}");
        }
        session.append(body);
        return null;
    }

    private Response listPage(String folder, int from) throws IOException {
        List<Node> children = new ArrayList<>();
        for (Map.Entry<String, Node> entry : nodes.entrySet()) {
            String key = entry.getKey();
            int slash = key.lastIndexOf('/');
            if (slash >= 0 && key.substring(0, slash).equals(folder)) {
                children.add(entry.getValue());
            }
        }
        int to = Math.min(children.size(), from + pageSize);
        StringBuilder entries = new StringBuilder();
        for (int i = from; i < to; i++) {
            entries.append(i > from ? "," : "").append(metadataJson(children.get(i)));
        }
        return json(200, "{\"entries\":[" + entries + "],\"cursor\":" + quote(to + "|" + folder)
                + ",\"has_more\":" + (to < children.size()) + "}");
    }

    private String nextId() {
        return "id:fake" + ids.incrementAndGet();
    }

    private static String key(String path) {
        String cleaned = path == null ? "" : path;
        return cleaned.equals("/") ? "" : cleaned.toLowerCase(Locale.ROOT);
    }

    private static final class Node {
        final String display;
        final byte[] content;
        final boolean folder;
        final String id;
        final Instant modified = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        Node(String display, byte[] content, boolean folder, String id) {
            this.display = display;
            this.content = content;
            this.folder = folder;
            this.id = id;
        }

        String name() {
            return display.substring(display.lastIndexOf('/') + 1);
        }
    }

    private static final class Session {
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        final List<Integer> chunks = new ArrayList<>();

        void append(byte[] chunk) {
            data.writeBytes(chunk);
            chunks.add(chunk.length);
        }
    }

    // ----------------------------------------------------------------- JSON

    private static String fileJson(Node node) {
        return "{\".tag\":\"file\",\"name\":" + quote(node.name()) + ",\"id\":" + quote(node.id)
                + ",\"client_modified\":\"" + node.modified + "\",\"server_modified\":\"" + node.modified + "\""
                + ",\"rev\":\"0123456789abcdef\",\"size\":" + node.content.length
                + ",\"path_lower\":" + quote(key(node.display)) + ",\"path_display\":" + quote(node.display) + "}";
    }

    private static String metadataJson(Node node) {
        if (!node.folder) {
            return fileJson(node);
        }
        return "{\".tag\":\"folder\",\"name\":" + quote(node.name()) + ",\"id\":" + quote(node.id)
                + ",\"path_lower\":" + quote(key(node.display)) + ",\"path_display\":" + quote(node.display) + "}";
    }

    private static String account() {
        return "{\"account_id\":\"dbid:AAH4f99T0taONIb-OurWxbNQ6ywGRopQngc\","
                + "\"name\":{\"given_name\":\"Test\",\"surname\":\"Account\",\"familiar_name\":\"Test\","
                + "\"display_name\":\"Test Account\",\"abbreviated_name\":\"TA\"},"
                + "\"email\":\"backups@example.invalid\",\"email_verified\":true,\"disabled\":false,"
                + "\"locale\":\"en\",\"referral_link\":\"https://db.tt/example\",\"is_paired\":false,"
                + "\"account_type\":{\".tag\":\"basic\"},"
                + "\"root_info\":{\".tag\":\"user\",\"root_namespace_id\":\"3235641\",\"home_namespace_id\":\"3235641\"}}";
    }

    /** A route error as Dropbox sends it: {@code {".tag": tag, tag: {".tag": reason}}}. */
    private static Response pathError(String tag, String reason) throws IOException {
        String error = reason == null
                ? "{\".tag\":\"" + tag + "\"}"
                : "{\".tag\":\"" + tag + "\",\"" + tag + "\":{\".tag\":\"" + reason + "\"}}";
        return json(409, "{\"error_summary\":\"" + tag + "/" + (reason == null ? "" : reason + "/") + "\",\"error\":" + error + "}");
    }

    private static Response json(int status, String json) {
        Map<String, List<String>> headers = new HashMap<>();
        headers.put("Content-Type", List.of("application/json"));
        return new Response(status, stream(json.getBytes(StandardCharsets.UTF_8)), headers);
    }

    private static ByteArrayInputStream stream(byte[] bytes) {
        return new ByteArrayInputStream(bytes);
    }

    private static String quote(String value) {
        try {
            StringWriter out = new StringWriter();
            try (JsonGenerator generator = JSON.createGenerator(out)) {
                generator.writeString(value);
            }
            return out.toString();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** HTTP headers carry ASCII, so the real service escapes everything else in this one. */
    private static String headerSafe(String json) {
        StringBuilder safe = new StringBuilder();
        for (char c : json.toCharArray()) {
            safe.append(c < 0x7f ? String.valueOf(c) : String.format("\\u%04x", (int) c));
        }
        return safe.toString();
    }

    private static String text(Map<String, Object> map, String field) {
        Object value = map.get(field);
        return value == null ? null : value.toString();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> map, String field) {
        return (Map<String, Object>) map.get(field);
    }

    private static Map<String, Object> parse(String json) throws IOException {
        if (json == null || json.isBlank() || json.equals("null")) {
            return Map.of();
        }
        try (JsonParser parser = JSON.createParser(json)) {
            parser.nextToken();
            Object value = read(parser);
            @SuppressWarnings("unchecked")
            Map<String, Object> map = value instanceof Map ? (Map<String, Object>) value : Map.of();
            return map;
        }
    }

    private static Object read(JsonParser parser) throws IOException {
        JsonToken token = parser.currentToken();
        switch (token) {
            case START_OBJECT -> {
                Map<String, Object> map = new LinkedHashMap<>();
                while (parser.nextToken() == JsonToken.FIELD_NAME) {
                    String field = parser.currentName();
                    parser.nextToken();
                    map.put(field, read(parser));
                }
                return map;
            }
            case START_ARRAY -> {
                List<Object> list = new ArrayList<>();
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    list.add(read(parser));
                }
                return list;
            }
            case VALUE_STRING -> {
                return parser.getText();
            }
            case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> {
                return parser.getNumberValue();
            }
            case VALUE_TRUE, VALUE_FALSE -> {
                return parser.getBooleanValue();
            }
            default -> {
                return null;
            }
        }
    }
}
