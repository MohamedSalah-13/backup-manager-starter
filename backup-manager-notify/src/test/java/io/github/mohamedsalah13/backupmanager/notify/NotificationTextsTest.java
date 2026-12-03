package io.github.mohamedsalah13.backupmanager.notify;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ListResourceBundle;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationTextsTest {

    private static final String BASE = "/io/github/mohamedsalah13/backupmanager/notify/messages";

    private static Properties load(String suffix) throws IOException {
        Properties p = new Properties();
        try (InputStream in = NotificationTextsTest.class.getResourceAsStream(BASE + suffix + ".properties")) {
            assertThat(in).as("messages" + suffix).isNotNull();
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return p;
    }

    private static Set<String> arguments(String pattern) {
        Set<String> found = new TreeSet<>();
        Matcher m = Pattern.compile("\\{(\\d+)").matcher(pattern);
        while (m.find()) {
            found.add(m.group(1));
        }
        return found;
    }

    @Test
    void arabicHasEveryKeyWithTheSameArguments() throws IOException {
        Properties english = load("");
        Properties arabic = load("_ar");

        assertThat(arabic.stringPropertyNames()).isEqualTo(english.stringPropertyNames());
        for (String key : english.stringPropertyNames()) {
            assertThat(arguments(arabic.getProperty(key))).as(key).isEqualTo(arguments(english.getProperty(key)));
            for (Properties p : new Properties[]{english, arabic}) {
                assertThat(p.getProperty(key).replace("''", "")).as("a lone quote in " + key).doesNotContain("'");
            }
        }
        for (NotificationEvent event : NotificationEvent.values()) {
            assertThat(english.getProperty("subject." + event.name())).as("subject of " + event).isNotNull();
            assertThat(english.getProperty("text." + event.name())).as("text of " + event).isNotNull();
        }
    }

    @Test
    void aLanguageTheLibraryDoesNotShipIsEnglishWhateverTheMachineSpeaks() {
        Locale before = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("ar"));
            assertThat(NotificationTexts.forLocale(Locale.FRENCH).text("subject.FAILED", "erp"))
                    .isEqualTo("Backup failed: erp");
            assertThat(NotificationTexts.forLocale(Locale.ENGLISH).text("subject.FAILED", "erp"))
                    .isEqualTo("Backup failed: erp");
            assertThat(NotificationTexts.forDefaultLocale().text("subject.FAILED", "erp"))
                    .isEqualTo("فشل النسخ الاحتياطي: erp");
        } finally {
            Locale.setDefault(before);
        }
    }

    @Test
    void durationsUseTheirLargestWholeUnit() {
        NotificationTexts english = NotificationTexts.forLocale(Locale.ENGLISH);
        assertThat(english.duration(Duration.ofSeconds(20))).isEqualTo("less than a minute");
        assertThat(english.duration(Duration.ofMinutes(1))).isEqualTo("1 minute");
        assertThat(english.duration(Duration.ofMinutes(59))).isEqualTo("59 minutes");
        assertThat(english.duration(Duration.ofMinutes(61))).isEqualTo("1 hour");
        assertThat(english.duration(Duration.ofHours(47))).isEqualTo("47 hours");
        assertThat(english.duration(Duration.ofHours(49))).isEqualTo("2 days");

        NotificationTexts arabic = NotificationTexts.forLocale(Locale.forLanguageTag("ar"));
        assertThat(arabic.duration(Duration.ofHours(2))).isEqualTo("ساعتين");
        assertThat(arabic.duration(Duration.ofDays(3))).isEqualTo("٣ أيام");
        assertThat(arabic.duration(Duration.ofDays(11))).isEqualTo("١١ يومًا");
        assertThat(NotificationTexts.forLocale(Locale.forLanguageTag("ar-u-nu-latn")).duration(Duration.ofDays(3)))
                .isEqualTo("3 أيام");
    }

    @Test
    void datesAreInTheChosenZoneAndTheLanguagesDigits() {
        Instant at = Instant.parse("2026-12-03T00:30:00Z");
        String utc = NotificationTexts.forLocale(Locale.ENGLISH).withZone(ZoneOffset.UTC).dateTime(at);
        String cairo = NotificationTexts.forLocale(Locale.ENGLISH).withZone(ZoneOffset.ofHours(2)).dateTime(at);
        assertThat(utc).contains("Dec 3, 2026").contains("12:30");
        assertThat(cairo).contains("Dec 3, 2026").contains("2:30");
        assertThat(NotificationTexts.forLocale(Locale.forLanguageTag("ar")).withZone(ZoneOffset.UTC).dateTime(at))
                .containsPattern("[٠-٩]").doesNotContainPattern("[0-9]");
    }

    @Test
    void anApplicationCanRewordATextAndAMissingKeyShowsItself() {
        NotificationTexts texts = NotificationTexts.forLocale(Locale.ENGLISH, new ListResourceBundle() {
            @Override
            protected Object[][] getContents() {
                return new Object[][]{{"subject.FAILED", "[backup] {0} FAILED"}};
            }
        });
        assertThat(texts.text("subject.FAILED", "erp")).isEqualTo("[backup] erp FAILED");
        assertThat(texts.text("subject.STALE", "erp")).isEqualTo("No recent backup: erp");
        assertThat(texts.text("no.such.key")).isEqualTo("no.such.key");
    }
}
