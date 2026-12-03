package io.github.mohamedsalah13.backupmanager.notify;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Just enough of an SMTP server to see what a client sends: EHLO, STARTTLS, AUTH PLAIN and
 * LOGIN, MAIL, RCPT, DATA and QUIT, on {@code localhost}, one connection at a time.
 */
final class FakeSmtpServer implements AutoCloseable {

    enum Tls { NONE, STARTTLS, IMPLICIT }

    /** One delivered message, as the server saw it. */
    record Received(String user, String password, String mailFrom, List<String> rcptTo, String data,
                    boolean encrypted) {
    }

    private final ServerSocket server;
    private final Tls tls;
    private final SSLContext ssl;
    private final List<String> authMechanisms;
    private final BlockingQueue<Received> received = new LinkedBlockingQueue<>();
    /** Every command line the server read, as it came. */
    final List<String> commands = new CopyOnWriteArrayList<>();
    volatile String refuseRecipient;
    volatile boolean offerStartTls = true;

    FakeSmtpServer(Tls tls, SSLContext ssl, String... authMechanisms) throws IOException {
        this.server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        this.tls = tls;
        this.ssl = ssl;
        this.authMechanisms = List.of(authMechanisms);
        Thread thread = new Thread(this::serve, "fake-smtp");
        thread.setDaemon(true);
        thread.start();
    }

    int port() {
        return server.getLocalPort();
    }

    Received take() throws InterruptedException {
        Received message = received.poll(20, TimeUnit.SECONDS);
        if (message == null) {
            throw new AssertionError("No message reached the fake SMTP server; it read " + commands);
        }
        return message;
    }

    boolean nothingReceived() {
        return received.isEmpty();
    }

    private void serve() {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(20_000);
                new Conversation(socket).run();
            } catch (IOException e) {
                // A client that hung up, or the server closing.
            }
        }
    }

    private final class Conversation {

        private Socket socket;
        private InputStream in;
        private OutputStream out;
        private boolean encrypted;
        private String user;
        private String password;
        private String mailFrom;
        private final List<String> rcptTo = new ArrayList<>();

        Conversation(Socket socket) throws IOException {
            this.socket = socket;
            streams();
        }

        void run() throws IOException {
            if (tls == Tls.IMPLICIT) {
                secure();
            }
            reply("220 localhost fake ESMTP");
            while (true) {
                String line = readLine();
                if (line == null) {
                    return;
                }
                commands.add(line);
                String upper = line.toUpperCase();
                if (upper.startsWith("EHLO")) {
                    List<String> lines = new ArrayList<>();
                    lines.add("localhost");
                    if (tls == Tls.STARTTLS && offerStartTls && !encrypted) {
                        lines.add("STARTTLS");
                    }
                    if (!authMechanisms.isEmpty()) {
                        lines.add("AUTH " + String.join(" ", authMechanisms));
                    }
                    lines.add("8BITMIME");
                    for (int i = 0; i < lines.size(); i++) {
                        reply("250" + (i == lines.size() - 1 ? " " : "-") + lines.get(i));
                    }
                } else if (upper.equals("STARTTLS")) {
                    reply("220 Ready to start TLS");
                    secure();
                } else if (upper.startsWith("AUTH PLAIN ")) {
                    String[] parts = new String(Base64.getDecoder().decode(line.substring(11)), StandardCharsets.UTF_8)
                            .split("\0", -1);
                    user = parts[1];
                    password = parts[2];
                    reply("235 Authenticated");
                } else if (upper.equals("AUTH LOGIN")) {
                    reply("334 VXNlcm5hbWU6");
                    user = decode(readLine());
                    reply("334 UGFzc3dvcmQ6");
                    password = decode(readLine());
                    reply("235 Authenticated");
                } else if (upper.startsWith("MAIL FROM:")) {
                    mailFrom = line.substring(10).replaceAll("[<>]", "");
                    reply("250 OK");
                } else if (upper.startsWith("RCPT TO:")) {
                    String to = line.substring(8).replaceAll("[<>]", "");
                    if (to.equals(refuseRecipient)) {
                        reply("550 5.1.1 No such user here");
                    } else {
                        rcptTo.add(to);
                        reply("250 OK");
                    }
                } else if (upper.equals("DATA")) {
                    reply("354 End data with <CR><LF>.<CR><LF>");
                    StringBuilder data = new StringBuilder();
                    while (true) {
                        String dataLine = readLine();
                        if (dataLine == null || dataLine.equals(".")) {
                            break;
                        }
                        data.append(dataLine.startsWith(".") ? dataLine.substring(1) : dataLine).append("\r\n");
                    }
                    received.add(new Received(user, password, mailFrom, List.copyOf(rcptTo), data.toString(), encrypted));
                    reply("250 OK queued");
                } else if (upper.equals("QUIT")) {
                    reply("221 Bye");
                    return;
                } else {
                    reply("500 Unknown command");
                }
            }
        }

        private void secure() throws IOException {
            SSLSocket tlsSocket = (SSLSocket) ssl.getSocketFactory().createSocket(socket, null, socket.getPort(), true);
            tlsSocket.setUseClientMode(false);
            tlsSocket.startHandshake();
            socket = tlsSocket;
            encrypted = true;
            streams();
        }

        private void streams() throws IOException {
            in = new BufferedInputStream(socket.getInputStream());
            out = socket.getOutputStream();
        }

        private String decode(String base64) {
            return base64 == null ? null : new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
        }

        private void reply(String line) throws IOException {
            out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        private String readLine() throws IOException {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            while (true) {
                int b = in.read();
                if (b < 0) {
                    return line.size() == 0 ? null : line.toString(StandardCharsets.UTF_8);
                }
                if (b == '\n') {
                    byte[] bytes = line.toByteArray();
                    int length = bytes.length > 0 && bytes[bytes.length - 1] == '\r' ? bytes.length - 1 : bytes.length;
                    return new String(bytes, 0, length, StandardCharsets.UTF_8);
                }
                line.write(b);
            }
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
