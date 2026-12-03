package io.github.mohamedsalah13.backupmanager.notify;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * One SMTP conversation that delivers one message (RFC 5321), with STARTTLS (RFC 3207) and
 * AUTH PLAIN or LOGIN (RFC 4954).
 *
 * <p>Nothing it throws holds the password: what goes into an error is the server's own reply.
 */
final class SmtpSession implements Closeable {

    private static final Logger log = LoggerFactory.getLogger(SmtpSession.class);

    /** An SMTP line may be 1000 octets with its CRLF; a reply longer than that is not one. */
    private static final int MAX_LINE = 4096;

    private final EmailChannel mail;
    private final String where;
    private Socket socket;
    private InputStream in;
    private OutputStream out;

    private SmtpSession(EmailChannel mail) {
        this.mail = mail;
        this.where = mail.host + ":" + mail.port;
    }

    static void deliver(EmailChannel mail, String clientName, String message) throws IOException {
        try (SmtpSession session = new SmtpSession(mail)) {
            session.run(clientName, message);
        }
    }

    private void run(String clientName, String message) throws IOException {
        connect();
        expect(read(), "connecting", 220);
        Reply hello = ehlo(clientName);
        if (mail.security == EmailChannel.Security.STARTTLS) {
            if (!hello.offers("STARTTLS")) {
                throw new IOException("The mail server at " + where + " does not offer STARTTLS, so the "
                        + "connection would not be encrypted; nothing was sent");
            }
            command("STARTTLS", "starting TLS", 220);
            secure();
            hello = ehlo(clientName);
        }
        if (mail.username != null) {
            authenticate(hello);
        }
        command("MAIL FROM:<" + mail.from + ">", "the sender " + mail.from, 250);
        for (String recipient : mail.to) {
            command("RCPT TO:<" + recipient + ">", "the recipient " + recipient, 250, 251);
        }
        command("DATA", "the message", 354);
        StringBuilder data = new StringBuilder();
        for (String line : message.split("\r\n", -1)) {
            // A line that starts with a dot gets a second one, or the server takes it for the end.
            data.append(line.startsWith(".") ? "." : "").append(line).append("\r\n");
        }
        // The message ends with CRLF already, so the split left an empty last line.
        data.setLength(data.length() - 2);
        data.append(".\r\n");
        write(data.toString());
        expect(read(), "the message", 250);
        try {
            command("QUIT", "closing", 221);
        } catch (IOException e) {
            // The message is accepted; how the server says goodbye does not matter.
        }
    }

    private void connect() throws IOException {
        int timeout = (int) Math.min(Integer.MAX_VALUE, mail.timeout.toMillis());
        Socket plain = new Socket();
        try {
            plain.connect(new InetSocketAddress(mail.host, mail.port), timeout);
            plain.setSoTimeout(timeout);
        } catch (IOException e) {
            plain.close();
            throw new IOException("Could not connect to the mail server at " + where + ": " + e.getMessage(), e);
        }
        socket = plain;
        streams();
        if (mail.security == EmailChannel.Security.SSL) {
            secure();
        }
    }

    /** Puts TLS over the connection, checking that the certificate is the host's. */
    private void secure() throws IOException {
        SSLSocket tls = (SSLSocket) mail.sslSocketFactory.createSocket(socket, mail.host, mail.port, true);
        SSLParameters parameters = tls.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        tls.setSSLParameters(parameters);
        try {
            tls.startHandshake();
        } catch (IOException e) {
            throw new IOException("Could not set up TLS with the mail server at " + where + ": " + e.getMessage(), e);
        }
        socket = tls;
        streams();
    }

    private void streams() throws IOException {
        in = new BufferedInputStream(socket.getInputStream());
        out = socket.getOutputStream();
    }

    private Reply ehlo(String clientName) throws IOException {
        return command("EHLO " + clientName, "the greeting", 250);
    }

    private void authenticate(Reply hello) throws IOException {
        List<String> mechanisms = hello.authMechanisms();
        if (mail.security == EmailChannel.Security.NONE && !socketIsLocal()) {
            // Allowed, since NONE was asked for, but worth knowing about.
            log.warn("Signing in to the mail server at {} over a connection that is not encrypted", where);
        }
        if (mechanisms.contains("PLAIN")) {
            String token = "\0" + mail.username + "\0" + mail.password;
            command("AUTH PLAIN " + base64(token), "the user name and password", 235);
        } else if (mechanisms.contains("LOGIN")) {
            command("AUTH LOGIN", "signing in", 334);
            command(base64(mail.username), "the user name", 334);
            command(base64(mail.password), "the user name and password", 235);
        } else {
            throw new IOException("The mail server at " + where + " offers no way to sign in that this "
                    + "channel knows (PLAIN or LOGIN)" + (mechanisms.isEmpty() ? "" : ": it offers " + mechanisms));
        }
    }

    private boolean socketIsLocal() {
        return socket.getInetAddress() != null && socket.getInetAddress().isLoopbackAddress();
    }

    private Reply command(String line, String what, int... accepted) throws IOException {
        write(line + "\r\n");
        return expect(read(), what, accepted);
    }

    private Reply expect(Reply reply, String what, int... accepted) throws IOException {
        for (int code : accepted) {
            if (reply.code == code) {
                return reply;
            }
        }
        throw new IOException("The mail server at " + where + " refused " + what + ": " + reply);
    }

    private void write(String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private Reply read() throws IOException {
        List<String> lines = new ArrayList<>();
        int code;
        while (true) {
            String line = readLine();
            if (line.length() < 3 || !line.substring(0, 3).chars().allMatch(Character::isDigit)
                    || line.length() > 3 && line.charAt(3) != ' ' && line.charAt(3) != '-') {
                throw new IOException("The mail server at " + where + " gave an answer that is not SMTP: " + line);
            }
            code = Integer.parseInt(line.substring(0, 3));
            lines.add(line.length() > 4 ? line.substring(4) : "");
            if (line.length() == 3 || line.charAt(3) == ' ') {
                return new Reply(code, lines);
            }
        }
    }

    private String readLine() throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int previous = -1;
        while (true) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException("The mail server at " + where + " closed the connection");
            }
            if (b == '\n') {
                byte[] bytes = line.toByteArray();
                int length = previous == '\r' ? bytes.length - 1 : bytes.length;
                return new String(bytes, 0, length, StandardCharsets.UTF_8);
            }
            if (line.size() >= MAX_LINE) {
                throw new IOException("The mail server at " + where + " sent a line too long to be SMTP");
            }
            line.write(b);
            previous = b;
        }
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void close() throws IOException {
        if (socket != null) {
            socket.close();
        }
    }

    /** A server's answer: its code and the text of each line. */
    private record Reply(int code, List<String> lines) {

        /** True when an EHLO answer lists the extension, such as {@code STARTTLS}. */
        boolean offers(String extension) {
            return lines.stream().skip(1)
                    .anyMatch(l -> l.toUpperCase(Locale.ROOT).split(" ")[0].equals(extension));
        }

        /** The mechanisms an EHLO answer's {@code AUTH} line lists. */
        List<String> authMechanisms() {
            return lines.stream().skip(1)
                    .map(l -> l.toUpperCase(Locale.ROOT).split(" "))
                    .filter(words -> words[0].equals("AUTH"))
                    .flatMap(words -> java.util.Arrays.stream(words).skip(1))
                    .toList();
        }

        @Override
        public String toString() {
            return code + " " + String.join(" ", lines);
        }
    }
}
