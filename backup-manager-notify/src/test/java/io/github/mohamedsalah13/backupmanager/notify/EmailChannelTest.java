package io.github.mohamedsalah13.backupmanager.notify;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The mail channel against a fake SMTP server, over STARTTLS, implicit TLS and plain text. */
class EmailChannelTest {

    /** Made for each run, so no password is written in the source. */
    private static final String PASSWORD = UUID.randomUUID().toString();

    private static Notification notification(String subject, String text) {
        return new Notification(NotificationEvent.FAILED, "erp", null, null, Instant.now(), "shop-1", subject, text);
    }

    private static EmailChannel.Builder channel(FakeSmtpServer server) throws Exception {
        return EmailChannel.builder()
                .host("localhost")
                .port(server.port())
                .credentials("backups@example.com", PASSWORD)
                .from("backups@example.com")
                .fromName("Backups, \"main\"")
                .to("it@example.com", "owner@example.com")
                .sslSocketFactory(TestTls.get().client.getSocketFactory());
    }

    @Test
    void sendsOverStartTlsAndSignsInWithPlain() throws Exception {
        try (FakeSmtpServer server = new FakeSmtpServer(FakeSmtpServer.Tls.STARTTLS, TestTls.get().server,
                "LOGIN", "PLAIN")) {
            channel(server).build().send(notification("فشل النسخ الاحتياطي: erp — نسخة الليل",
                    "فشلت النسخة الاحتياطية لـ erp.\nالخطأ: Access denied for user 'backup'"));

            FakeSmtpServer.Received mail = server.take();
            assertThat(mail.encrypted()).isTrue();
            assertThat(mail.user()).isEqualTo("backups@example.com");
            assertThat(mail.password()).isEqualTo(PASSWORD);
            assertThat(mail.mailFrom()).isEqualTo("backups@example.com");
            assertThat(mail.rcptTo()).containsExactly("it@example.com", "owner@example.com");
            assertThat(header(mail.data(), "From")).isEqualTo("\"Backups, \\\"main\\\"\" <backups@example.com>");
            assertThat(header(mail.data(), "To")).isEqualTo("it@example.com, owner@example.com");
            assertThat(decodeSubject(header(mail.data(), "Subject"))).isEqualTo("فشل النسخ الاحتياطي: erp — نسخة الليل");
            assertThat(body(mail.data())).isEqualTo("فشلت النسخة الاحتياطية لـ erp.\r\nالخطأ: Access denied for user 'backup'");
            // Nothing before STARTTLS but the greeting: the password went over TLS only.
            assertThat(server.commands.subList(0, 2)).allMatch(c -> c.startsWith("EHLO") || c.equals("STARTTLS"));
        }
    }

    @Test
    void signsInWithLoginWhenThatIsAllTheServerOffers() throws Exception {
        try (FakeSmtpServer server = new FakeSmtpServer(FakeSmtpServer.Tls.STARTTLS, TestTls.get().server, "LOGIN")) {
            channel(server).build().send(notification("Backup failed: erp", "It failed."));

            FakeSmtpServer.Received mail = server.take();
            assertThat(mail.user()).isEqualTo("backups@example.com");
            assertThat(mail.password()).isEqualTo(PASSWORD);
            assertThat(header(mail.data(), "Subject")).isEqualTo("Backup failed: erp");
            assertThat(server.commands).contains("AUTH LOGIN");
        }
    }

    @Test
    void sendsOverImplicitTls() throws Exception {
        try (FakeSmtpServer server = new FakeSmtpServer(FakeSmtpServer.Tls.IMPLICIT, TestTls.get().server, "PLAIN")) {
            channel(server).security(EmailChannel.Security.SSL).build().send(notification("s", "t"));

            assertThat(server.take().encrypted()).isTrue();
        }
    }

    @Test
    void sendsPlainToARelayThatNeedsNoSignIn() throws Exception {
        try (FakeSmtpServer server = new FakeSmtpServer(FakeSmtpServer.Tls.NONE, null)) {
            EmailChannel.builder().host("localhost").port(server.port()).security(EmailChannel.Security.NONE)
                    .from("backups@example.com").to("it@example.com").build()
                    .send(notification("s", "t"));

            FakeSmtpServer.Received mail = server.take();
            assertThat(mail.encrypted()).isFalse();
            assertThat(mail.user()).isNull();
        }
    }

    @Test
    void refusesToGoOnWhenTheServerDoesNotOfferStartTls() throws Exception {
        try (FakeSmtpServer server = new FakeSmtpServer(FakeSmtpServer.Tls.STARTTLS, TestTls.get().server, "PLAIN")) {
            server.offerStartTls = false;

            assertThatThrownBy(() -> channel(server).build().send(notification("s", "t")))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("does not offer STARTTLS");
            assertThat(server.commands).noneMatch(c -> c.startsWith("AUTH") || c.startsWith("MAIL"));
        }
    }

    @Test
    void checksThatTheCertificateIsTheHosts() throws Exception {
        // The certificate names localhost only; reached as 127.0.0.1, it is not that host's.
        try (FakeSmtpServer server = new FakeSmtpServer(FakeSmtpServer.Tls.STARTTLS, TestTls.get().server, "PLAIN")) {
            assertThatThrownBy(() -> channel(server).host("127.0.0.1").build().send(notification("s", "t")))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("TLS");
            assertThat(server.commands).noneMatch(c -> c.startsWith("AUTH"));
        }
    }

    @Test
    void aRefusalNamesWhatWasRefusedAndNeverThePassword() throws Exception {
        try (FakeSmtpServer server = new FakeSmtpServer(FakeSmtpServer.Tls.STARTTLS, TestTls.get().server, "PLAIN")) {
            server.refuseRecipient = "owner@example.com";

            assertThatThrownBy(() -> channel(server).build().send(notification("s", "t")))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("refused the recipient owner@example.com")
                    .hasMessageContaining("550")
                    .satisfies(e -> assertThat(e.toString()).doesNotContain(PASSWORD)
                            .doesNotContain(Base64.getEncoder().encodeToString(PASSWORD.getBytes(StandardCharsets.UTF_8))));
            assertThat(server.nothingReceived()).isTrue();
        }
    }

    @Test
    void aServerThatIsNotThereIsAnIoError() throws Exception {
        int unused;
        try (FakeSmtpServer server = new FakeSmtpServer(FakeSmtpServer.Tls.NONE, null)) {
            unused = server.port();
        }
        int port = unused;
        assertThatThrownBy(() -> EmailChannel.builder().host("localhost").port(port).security(EmailChannel.Security.NONE)
                .from("a@example.com").to("b@example.com").build().send(notification("s", "t")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Could not connect to the mail server at localhost:" + port);
    }

    @Test
    void aLongSubjectInArabicIsFoldedIntoEncodedWordsOfLegalLength() {
        String subject = "لا توجد نسخة احتياطية حديثة لقاعدة بيانات المبيعات والمخزون في الفرع الرئيسي منذ يومين";
        String header = EmailChannel.header(subject);

        String[] lines = header.split("\r\n");
        assertThat(lines.length).isGreaterThan(1);
        for (String line : lines) {
            assertThat(line.strip()).matches("=\\?UTF-8\\?B\\?[A-Za-z0-9+/=]+\\?=").hasSizeLessThanOrEqualTo(75);
        }
        assertThat(decodeSubject(header)).isEqualTo(subject);
        assertThat(EmailChannel.header("Plain\r\nBcc: someone@example.com")).isEqualTo("Plain Bcc: someone@example.com");
    }

    @Test
    void anAddressThatCouldAddAHeaderIsRefused() {
        assertThatThrownBy(() -> EmailChannel.builder().host("smtp.example.com")
                .from("a@example.com\r\nBcc: x@example.com").to("b@example.com").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sender");
        assertThatThrownBy(() -> EmailChannel.builder().host("smtp.example.com")
                .from("a@example.com").to("b@example.com>, <c@example.com").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recipient");
        assertThatThrownBy(() -> EmailChannel.builder().host("smtp.example.com")
                .credentials("user", "").from("a@example.com").to("b@example.com").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("password");
        assertThat(EmailChannel.builder().host("smtp.example.com").security(EmailChannel.Security.SSL)
                .from("a@example.com").to("b@example.com").build().port).isEqualTo(465);
    }

    private static String header(String data, String name) {
        String headers = data.substring(0, data.indexOf("\r\n\r\n"));
        Matcher m = Pattern.compile("(?m)^" + name + ": (.*(?:\r\n .*)*)").matcher(headers);
        assertThat(m.find()).as("header " + name).isTrue();
        return m.group(1);
    }

    private static String decodeSubject(String header) {
        Matcher word = Pattern.compile("=\\?UTF-8\\?B\\?([^?]+)\\?=").matcher(header);
        StringBuilder text = new StringBuilder();
        boolean any = false;
        while (word.find()) {
            text.append(new String(Base64.getDecoder().decode(word.group(1)), StandardCharsets.UTF_8));
            any = true;
        }
        return any ? text.toString() : header;
    }

    private static String body(String data) {
        String base64 = data.substring(data.indexOf("\r\n\r\n") + 4).replace("\r\n", "");
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }
}
