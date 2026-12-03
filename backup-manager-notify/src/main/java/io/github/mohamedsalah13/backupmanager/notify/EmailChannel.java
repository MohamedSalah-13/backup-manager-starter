package io.github.mohamedsalah13.backupmanager.notify;

import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Sends each notification as a plain-text mail through an SMTP server, with nothing but the JDK.
 *
 * <pre>{@code
 * EmailChannel.builder()
 *         .host("smtp.example.com")                 // port 587 and STARTTLS by default
 *         .credentials("backups@example.com", System.getenv("SMTP_PASSWORD"))
 *         .from("backups@example.com")
 *         .to("it@example.com")
 *         .build();
 * }</pre>
 *
 * <p>The connection is encrypted unless {@link Security#NONE} is asked for: {@link Security#STARTTLS}
 * (port 587) refuses a server that does not offer it rather than send the password in the clear,
 * and {@link Security#SSL} (port 465) is encrypted from the first byte. Either way the server's
 * certificate must be valid for the host name. A server whose certificate a company CA signed
 * takes an {@link Builder#sslSocketFactory} that trusts that CA.
 *
 * <p>The user name and password are sent with {@code AUTH PLAIN}, or {@code AUTH LOGIN} when
 * that is all the server offers. Leave them out for a relay that needs none.
 */
public final class EmailChannel implements NotificationChannel {

    /** How the connection to the mail server is protected. */
    public enum Security {
        /** Plain text throughout. Only for a relay on the same machine or network. */
        NONE(25),
        /** Plain at first, then encrypted with {@code STARTTLS} before anything else is sent. */
        STARTTLS(587),
        /** Encrypted from the first byte, often called SMTPS. */
        SSL(465);

        private final int defaultPort;

        Security(int defaultPort) {
            this.defaultPort = defaultPort;
        }

        public int getDefaultPort() {
            return defaultPort;
        }
    }

    private static final Pattern ADDRESS = Pattern.compile("[!#-'*+\\-./0-9=?A-Z^-~]+@[A-Za-z0-9.\\-\\[\\]:]+");
    private static final Pattern HOST_NAME = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9.\\-]*[A-Za-z0-9])?");
    /** Raw bytes per encoded word, which keeps each word within the 75 characters RFC 2047 allows. */
    private static final int ENCODED_WORD_BYTES = 45;

    final String host;
    final int port;
    final Security security;
    final String username;
    final String password;
    final String from;
    final String fromName;
    final List<String> to;
    final java.time.Duration timeout;
    final SSLSocketFactory sslSocketFactory;

    private EmailChannel(Builder b) {
        this.host = b.host;
        this.security = b.security;
        this.port = b.port > 0 ? b.port : b.security.getDefaultPort();
        this.username = b.username;
        this.password = b.password;
        this.from = b.from;
        this.fromName = b.fromName;
        this.to = List.copyOf(b.to);
        this.timeout = b.timeout;
        this.sslSocketFactory = b.sslSocketFactory != null
                ? b.sslSocketFactory : (SSLSocketFactory) SSLSocketFactory.getDefault();
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public String name() {
        return "email";
    }

    @Override
    public void send(Notification notification) throws IOException {
        String client = clientName();
        String message = message(notification.subject(), notification.text(), Instant.now(),
                "<" + UUID.randomUUID() + "@" + client + ">");
        SmtpSession.deliver(this, client, message);
    }

    /** The whole message: headers, a blank line, then the text in base64. Lines end in CRLF. */
    String message(String subject, String text, Instant date, String messageId) {
        StringBuilder m = new StringBuilder();
        m.append("Date: ").append(DateTimeFormatter.RFC_1123_DATE_TIME.format(date.atOffset(ZoneOffset.UTC)))
                .append("\r\n");
        m.append("From: ").append(fromName == null ? from : displayName(fromName) + " <" + from + ">").append("\r\n");
        m.append("To: ").append(String.join(", ", to)).append("\r\n");
        m.append("Subject: ").append(header(subject)).append("\r\n");
        m.append("Message-ID: ").append(messageId).append("\r\n");
        m.append("MIME-Version: 1.0\r\n");
        m.append("Content-Type: text/plain; charset=UTF-8\r\n");
        m.append("Content-Transfer-Encoding: base64\r\n");
        m.append("\r\n");
        String body = Base64.getMimeEncoder(76, "\r\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(text.replace("\r\n", "\n").replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8));
        m.append(body).append("\r\n");
        return m.toString();
    }

    /** A header value: as it is when it is plain ASCII, else as RFC 2047 encoded words. */
    static String header(String value) {
        String flat = value.replaceAll("[\\r\\n\\t]+", " ").strip();
        if (flat.chars().allMatch(c -> c >= 0x20 && c < 0x7f)) {
            return flat;
        }
        List<String> words = new ArrayList<>();
        StringBuilder chunk = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < flat.length(); ) {
            int cp = flat.codePointAt(i);
            String c = new String(Character.toChars(cp));
            int size = c.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + size > ENCODED_WORD_BYTES) {
                words.add(encodedWord(chunk.toString()));
                chunk.setLength(0);
                bytes = 0;
            }
            chunk.append(c);
            bytes += size;
            i += Character.charCount(cp);
        }
        if (!chunk.isEmpty()) {
            words.add(encodedWord(chunk.toString()));
        }
        // Folded: each word on a line of its own, the next one starting with a space.
        return String.join("\r\n ", words);
    }

    private static String encodedWord(String text) {
        return "=?UTF-8?B?" + Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    private static String displayName(String name) {
        String flat = name.replaceAll("[\\r\\n\\t]+", " ").strip();
        if (flat.chars().allMatch(c -> c >= 0x20 && c < 0x7f)) {
            return "\"" + flat.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        }
        return header(flat);
    }

    /** The name this machine gives itself in {@code EHLO}. */
    private static String clientName() {
        try {
            String name = InetAddress.getLocalHost().getHostName();
            if (HOST_NAME.matcher(name).matches()) {
                return name;
            }
        } catch (IOException | RuntimeException e) {
            // A machine that cannot name itself still sends mail.
        }
        return "localhost";
    }

    @Override
    public String toString() {
        return "EmailChannel[" + host + ":" + port + " " + security + " to " + to + "]";
    }

    public static final class Builder {

        private String host;
        private int port;
        private Security security = Security.STARTTLS;
        private String username;
        private String password;
        private String from;
        private String fromName;
        private final List<String> to = new ArrayList<>();
        private java.time.Duration timeout = java.time.Duration.ofSeconds(30);
        private SSLSocketFactory sslSocketFactory;

        private Builder() {
        }

        public Builder host(String host) {
            this.host = host;
            return this;
        }

        /** The server's port; by default the one {@link Security} calls for: 587, 465 or 25. */
        public Builder port(int port) {
            this.port = port;
            return this;
        }

        public Builder security(Security security) {
            this.security = Objects.requireNonNull(security, "security");
            return this;
        }

        /** The account to sign in with. The password is never logged; read it from the environment. */
        public Builder credentials(String username, String password) {
            this.username = username;
            this.password = password;
            return this;
        }

        public Builder from(String address) {
            this.from = address;
            return this;
        }

        /** The sender's name as a mail client shows it, such as {@code Backups}. */
        public Builder fromName(String name) {
            this.fromName = name == null || name.isBlank() ? null : name;
            return this;
        }

        public Builder to(String... addresses) {
            return to(List.of(addresses));
        }

        public Builder to(List<String> addresses) {
            addresses.forEach(a -> to.add(a == null ? null : a.strip()));
            return this;
        }

        /** How long to wait to connect, and then for each answer of the server. 30 seconds by default. */
        public Builder timeout(java.time.Duration timeout) {
            if (timeout == null || timeout.isZero() || timeout.isNegative()) {
                throw new IllegalArgumentException("The timeout must be positive");
            }
            this.timeout = timeout;
            return this;
        }

        /** Trusts what this factory trusts instead of the JDK's own certificate authorities. */
        public Builder sslSocketFactory(SSLSocketFactory factory) {
            this.sslSocketFactory = factory;
            return this;
        }

        public EmailChannel build() {
            if (host == null || host.isBlank()) {
                throw new IllegalArgumentException("A mail channel needs the SMTP server's host");
            }
            host = host.strip();
            if (port < 0 || port > 65535) {
                throw new IllegalArgumentException("Not a port: " + port);
            }
            if (username != null && username.isBlank()) {
                username = null;
            }
            if (username != null && (password == null || password.isEmpty())) {
                throw new IllegalArgumentException("The mail account '" + username + "' needs its password");
            }
            from = requireAddress(from == null ? null : from.strip(), "sender");
            if (to.isEmpty()) {
                throw new IllegalArgumentException("A mail channel needs at least one recipient");
            }
            to.replaceAll(a -> requireAddress(a, "recipient"));
            return new EmailChannel(this);
        }

        private static String requireAddress(String address, String role) {
            if (address == null || address.isEmpty()) {
                throw new IllegalArgumentException("A mail channel needs a " + role + " address");
            }
            if (!ADDRESS.matcher(address).matches()) {
                throw new IllegalArgumentException("Not a mail address the channel can send to, as the "
                        + role + ": " + address);
            }
            return address;
        }
    }
}
