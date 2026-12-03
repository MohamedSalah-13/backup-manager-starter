package io.github.mohamedsalah13.backupmanager.storage.gdrive;

import com.google.api.client.http.GenericUrl;
import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.http.LowLevelHttpResponse;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.google.api.services.drive.Drive;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Google Drive's v3 HTTP API, in memory, behind the real client library.
 *
 * <p>Implements what the provider calls, with the rules of the real service it has to get
 * right: a folder is a file with the folder MIME type and parents link the tree, several files
 * may share one name in one folder, search queries are single-quoted strings in which a quote
 * or backslash must be escaped, a page may hold fewer results than were asked for, and file
 * content goes up through a resumable upload session.
 */
final class FakeDrive extends MockHttpTransport {

    static final String FOLDER = "application/vnd.google-apps.folder";
    static final String ROOT = "root";

    private static final Pattern PARENT = Pattern.compile("^'((?:[^'\\\\]|\\\\.)*)' in parents");
    private static final Pattern NAME = Pattern.compile(" and name = '((?:[^'\\\\]|\\\\.)*)'");
    private static final Pattern MIME = Pattern.compile(" and mimeType = '((?:[^'\\\\]|\\\\.)*)'");
    private static final Pattern WHOLE_QUERY = Pattern.compile(
            "'(?:[^'\\\\]|\\\\.)*' in parents( and (name|mimeType) = '(?:[^'\\\\]|\\\\.)*')* and trashed = false");

    private final Map<String, Node> files = new LinkedHashMap<>();
    private final Map<String, Upload> uploads = new HashMap<>();
    private final Map<String, Deque<Integer>> failures = new HashMap<>();
    private final AtomicInteger ids = new AtomicInteger();

    /** Every request, as "METHOD path". */
    final List<String> calls = new CopyOnWriteArrayList<>();
    /** The most results one page holds, whatever was asked for. */
    volatile int pageLimit = 1000;
    volatile Long quotaLimit = 1000L;
    volatile long quotaUsage = 300L;

    FakeDrive() {
        files.put(ROOT, new Node(ROOT, "My Drive", FOLDER, null, null));
    }

    Drive drive() {
        return new Drive.Builder(this, GsonFactory.getDefaultInstance(), request -> { })
                .setApplicationName("backup-manager-test")
                .build();
    }

    /** The next requests whose "METHOD path" starts with {@code call} answer with these statuses. */
    synchronized void failNext(String call, int... statuses) {
        Deque<Integer> queue = failures.computeIfAbsent(call, c -> new ArrayDeque<>());
        for (int status : statuses) {
            queue.add(status);
        }
    }

    synchronized List<Node> children(String parentId, String name) {
        return files.values().stream()
                .filter(n -> parentId.equals(n.parent) && (name == null || name.equals(n.name)))
                .toList();
    }

    synchronized Node file(String id) {
        return files.get(id);
    }

    synchronized Node put(String parentId, String name, byte[] content) {
        Node node = new Node(nextId(), name, "application/octet-stream", parentId, content);
        files.put(node.id, node);
        return node;
    }

    synchronized Node folder(String parentId, String name) {
        Node node = new Node(nextId(), name, FOLDER, parentId, null);
        files.put(node.id, node);
        return node;
    }

    @Override
    public LowLevelHttpRequest buildRequest(String method, String url) {
        return new MockLowLevelHttpRequest(url) {
            @Override
            public LowLevelHttpResponse execute() throws IOException {
                String override = getFirstHeaderValue("X-HTTP-Method-Override");
                synchronized (FakeDrive.this) {
                    return handle(override != null ? override : method, new GenericUrl(url), body(this));
                }
            }
        };
    }

    // ------------------------------------------------------------- routing

    private LowLevelHttpResponse handle(String method, GenericUrl url, byte[] body) {
        String path = url.getRawPath();
        calls.add(method + " " + path);
        for (Map.Entry<String, Deque<Integer>> failing : failures.entrySet()) {
            if ((method + " " + path).startsWith(failing.getKey()) && !failing.getValue().isEmpty()) {
                return error(failing.getValue().poll(), "backendError", "Injected failure");
            }
        }

        if (path.equals("/drive/v3/about")) {
            JsonObject quota = new JsonObject();
            if (quotaLimit != null) {
                quota.addProperty("limit", String.valueOf(quotaLimit));
            }
            quota.addProperty("usage", String.valueOf(quotaUsage));
            JsonObject about = new JsonObject();
            about.add("storageQuota", quota);
            return json(200, about);
        }
        if (path.equals("/drive/v3/files") && method.equals("GET")) {
            return list(url);
        }
        if (path.equals("/drive/v3/files") && method.equals("POST")) {
            JsonObject metadata = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject();
            Node created = create(metadata, new byte[0]);
            return created == null ? error(404, "notFound", "Parent not found") : json(200, created.toJson());
        }
        if (path.startsWith("/drive/v3/files/")) {
            String id = path.substring("/drive/v3/files/".length());
            Node node = files.get(id);
            if (node == null || node.trashed) {
                return error(404, "notFound", "File not found: " + id + ".");
            }
            return switch (method) {
                case "GET" -> "media".equals(url.getFirst("alt")) ? bytes(200, node.content) : json(200, node.toJson());
                case "DELETE" -> {
                    files.values().removeIf(n -> n.id.equals(id) || isUnder(n, id));
                    yield empty(204);
                }
                default -> error(405, "methodNotAllowed", method + " " + path);
            };
        }
        if (path.startsWith("/upload/drive/v3/files")) {
            if (url.getFirst("upload_id") != null) {
                return uploadContent(String.valueOf(url.getFirst("upload_id")), body);
            }
            if (!"resumable".equals(url.getFirst("uploadType"))) {
                return error(400, "badRequest", "Only resumable uploads are implemented");
            }
            String target = path.equals("/upload/drive/v3/files") ? null : path.substring("/upload/drive/v3/files/".length());
            if (target != null && !files.containsKey(target)) {
                return error(404, "notFound", "File not found: " + target + ".");
            }
            String uploadId = "upload-" + ids.incrementAndGet();
            JsonObject metadata = body.length == 0 ? new JsonObject()
                    : JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject();
            uploads.put(uploadId, new Upload(metadata, target));
            MockLowLevelHttpResponse response = empty(200);
            response.addHeader("Location", "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&upload_id=" + uploadId);
            return response;
        }
        return error(404, "notFound", "FakeDrive does not implement " + method + " " + path);
    }

    private LowLevelHttpResponse list(GenericUrl url) {
        String q = String.valueOf(url.getFirst("q"));
        if (!WHOLE_QUERY.matcher(q).matches()) {
            // What Drive says about a query it cannot parse, a stray quote for one.
            return error(400, "invalid", "Invalid Value: q = " + q);
        }
        String parent = unescape(group(PARENT, q));
        String name = unescape(group(NAME, q));
        String mime = unescape(group(MIME, q));
        List<Node> matches = new ArrayList<>();
        for (Node node : files.values()) {
            if (!node.trashed && parent.equals(node.parent)
                    && (name == null || name.equals(node.name))
                    && (mime == null || mime.equals(node.mimeType))) {
                matches.add(node);
            }
        }
        int pageSize = url.getFirst("pageSize") != null ? Integer.parseInt(String.valueOf(url.getFirst("pageSize"))) : 100;
        int from = url.getFirst("pageToken") != null ? Integer.parseInt(String.valueOf(url.getFirst("pageToken"))) : 0;
        int to = Math.min(matches.size(), from + Math.min(pageSize, pageLimit));
        JsonArray page = new JsonArray();
        for (int i = from; i < to; i++) {
            page.add(matches.get(i).toJson());
        }
        JsonObject result = new JsonObject();
        result.add("files", page);
        if (to < matches.size()) {
            result.addProperty("nextPageToken", String.valueOf(to));
        }
        return json(200, result);
    }

    private LowLevelHttpResponse uploadContent(String uploadId, byte[] body) {
        Upload upload = uploads.remove(uploadId);
        if (upload == null) {
            return error(404, "notFound", "No upload session " + uploadId);
        }
        if (upload.target != null) {
            Node node = files.get(upload.target);
            if (upload.metadata.has("name")) {
                node.name = upload.metadata.get("name").getAsString();
            }
            node.content = body;
            node.modified = Instant.now();
            return json(200, node.toJson());
        }
        Node created = create(upload.metadata, body);
        return created == null ? error(404, "notFound", "Parent not found") : json(200, created.toJson());
    }

    private Node create(JsonObject metadata, byte[] content) {
        String parent = metadata.has("parents") ? metadata.getAsJsonArray("parents").get(0).getAsString() : ROOT;
        Node parentNode = files.get(parent);
        if (parentNode == null || !FOLDER.equals(parentNode.mimeType)) {
            return null;
        }
        String mime = metadata.has("mimeType") ? metadata.get("mimeType").getAsString() : "application/octet-stream";
        Node node = new Node(nextId(), metadata.get("name").getAsString(), mime, parent,
                FOLDER.equals(mime) ? null : content);
        files.put(node.id, node);
        return node;
    }

    private boolean isUnder(Node node, String ancestor) {
        String parent = node.parent;
        while (parent != null) {
            if (parent.equals(ancestor)) {
                return true;
            }
            Node up = files.get(parent);
            parent = up == null ? null : up.parent;
        }
        return false;
    }

    private String nextId() {
        return "1Fake" + ids.incrementAndGet() + "xYz";
    }

    // ---------------------------------------------------------------- model

    static final class Node {
        final String id;
        String name;
        final String mimeType;
        final String parent;
        byte[] content;
        Instant modified = Instant.now();
        boolean trashed;

        Node(String id, String name, String mimeType, String parent, byte[] content) {
            this.id = id;
            this.name = name;
            this.mimeType = mimeType;
            this.parent = parent;
            this.content = content;
        }

        JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("kind", "drive#file");
            json.addProperty("id", id);
            json.addProperty("name", name);
            json.addProperty("mimeType", mimeType);
            if (parent != null) {
                JsonArray parents = new JsonArray();
                parents.add(parent);
                json.add("parents", parents);
            }
            if (content != null) {
                json.addProperty("size", String.valueOf(content.length));
            }
            json.addProperty("modifiedTime", modified.toString());
            json.addProperty("trashed", trashed);
            return json;
        }
    }

    private record Upload(JsonObject metadata, String target) {
    }

    // ------------------------------------------------------------ HTTP bits

    private static String group(Pattern pattern, String q) {
        Matcher m = pattern.matcher(q);
        return m.find() ? m.group(1) : null;
    }

    private static String unescape(String quoted) {
        if (quoted == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < quoted.length(); i++) {
            char c = quoted.charAt(i);
            if (c == '\\' && i + 1 < quoted.length()) {
                c = quoted.charAt(++i);
            }
            out.append(c);
        }
        return out.toString();
    }

    private static byte[] body(MockLowLevelHttpRequest request) throws IOException {
        if (request.getStreamingContent() == null) {
            return new byte[0];
        }
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        request.getStreamingContent().writeTo(raw);
        if ("gzip".equalsIgnoreCase(request.getContentEncoding())) {
            try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(raw.toByteArray()))) {
                return in.readAllBytes();
            }
        }
        return raw.toByteArray();
    }

    private static MockLowLevelHttpResponse json(int status, JsonObject json) {
        return new MockLowLevelHttpResponse()
                .setStatusCode(status)
                .setContentType("application/json; charset=UTF-8")
                .setContent(new Gson().toJson(json));
    }

    private static MockLowLevelHttpResponse bytes(int status, byte[] content) {
        return new MockLowLevelHttpResponse()
                .setStatusCode(status)
                .setContentType("application/octet-stream")
                .setContent(content);
    }

    private static MockLowLevelHttpResponse empty(int status) {
        return new MockLowLevelHttpResponse().setStatusCode(status).setZeroContent();
    }

    private static MockLowLevelHttpResponse error(int status, String reason, String message) {
        JsonObject detail = new JsonObject();
        detail.addProperty("domain", "global");
        detail.addProperty("reason", reason);
        detail.addProperty("message", message);
        JsonArray errors = new JsonArray();
        errors.add(detail);
        JsonObject error = new JsonObject();
        error.addProperty("code", status);
        error.addProperty("message", message);
        error.add("errors", errors);
        JsonObject root = new JsonObject();
        root.add("error", error);
        return json(status, root).setReasonPhrase(reason);
    }
}
