package io.github.mohamedsalah13.backupmanager.fx;

import io.github.mohamedsalah13.backupmanager.core.model.BackupPhase;
import io.github.mohamedsalah13.backupmanager.core.model.BackupProgress;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressMessage;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressStep;
import javafx.geometry.NodeOrientation;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.time.Duration;
import java.time.Instant;
import java.util.ListResourceBundle;
import java.util.Locale;
import java.util.Properties;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** The panes' texts in English and Arabic (#15): complete, consistent, and formatted for the reader. */
class BackupMessagesTest {

    private static final Locale ARABIC = Locale.forLanguageTag("ar");
    private static final BackupMessages EN = BackupMessages.forLocale(Locale.ENGLISH);
    private static final BackupMessages AR = BackupMessages.forLocale(ARABIC);

    // ------------------------------------------------------------ the bundles

    @Test
    void everyTextIsInArabicWithTheSameArguments() throws IOException {
        Properties english = load("messages.properties");
        Properties arabic = load("messages_ar.properties");

        assertThat(arabic.stringPropertyNames()).isEqualTo(english.stringPropertyNames());
        for (String key : english.stringPropertyNames()) {
            assertThat(arguments(arabic.getProperty(key)))
                    .as("the arguments of %s", key)
                    .isEqualTo(arguments(english.getProperty(key)));
        }
    }

    @Test
    void everyTextIsAPatternThatKeepsItsQuotes() throws IOException {
        for (String file : new String[]{"messages.properties", "messages_ar.properties"}) {
            Properties texts = load(file);
            for (String key : texts.stringPropertyNames()) {
                String value = texts.getProperty(key);
                new MessageFormat(value);
                // A lone quote starts a quoted section in MessageFormat and vanishes from the text.
                assertThat(value.replace("''", "")).as("%s in %s", key, file).doesNotContain("'");
            }
        }
    }

    @Test
    void everyStepPhaseStatusAndTypeHasATextAndTheEnglishIsTheLibrarys() throws IOException {
        Properties english = load("messages.properties");
        for (ProgressStep step : ProgressStep.values()) {
            assertThat(english.getProperty("progress." + step.name()))
                    .as("progress.%s", step.name())
                    .isEqualTo(step.getEnglishPattern());
        }
        for (BackupPhase phase : BackupPhase.values()) {
            assertThat(english.getProperty("phase." + phase.name())).isEqualTo(phase.getDisplayName());
        }
        for (BackupStatus status : BackupStatus.values()) {
            assertThat(english).containsKey("status." + status.name());
        }
        for (BackupType type : BackupType.values()) {
            assertThat(english).containsKey("type." + type.name());
        }
    }

    // ------------------------------------------------------------ choosing the language

    @Test
    void arabicIsLaidOutRightToLeftAndEnglishFollowsItsWindow() {
        assertThat(AR.isRightToLeft()).isTrue();
        assertThat(AR.getOrientation()).isEqualTo(NodeOrientation.RIGHT_TO_LEFT);
        assertThat(BackupMessages.forLocale(Locale.forLanguageTag("ar-EG")).isRightToLeft()).isTrue();
        assertThat(BackupMessages.forLocale(Locale.forLanguageTag("fa")).isRightToLeft()).isTrue();
        assertThat(BackupMessages.forLocale(Locale.forLanguageTag("he")).isRightToLeft()).isTrue();

        assertThat(EN.isRightToLeft()).isFalse();
        assertThat(EN.getOrientation()).isEqualTo(NodeOrientation.INHERIT);
    }

    @Test
    void aCountryOfArabicIsArabic() {
        assertThat(BackupMessages.forLocale(Locale.forLanguageTag("ar-EG")).text("history.verify")).isEqualTo("تحقق");
        assertThat(BackupMessages.forLocale(Locale.forLanguageTag("ar-u-nu-latn")).text("history.verify"))
                .isEqualTo("تحقق");
    }

    @Test
    void aLanguageTheLibraryDoesNotShipIsEnglishEvenOnAnArabicMachine() {
        Locale machine = Locale.getDefault();
        try {
            Locale.setDefault(ARABIC);
            assertThat(BackupMessages.forLocale(Locale.ENGLISH).text("history.verify")).isEqualTo("Verify");
            assertThat(BackupMessages.forLocale(Locale.FRENCH).text("history.verify")).isEqualTo("Verify");
            assertThat(BackupMessages.forDefaultLocale().text("history.verify")).isEqualTo("تحقق");
        } finally {
            Locale.setDefault(machine);
        }
    }

    @Test
    void anApplicationRewordsSomeTextsAndKeepsTheRest() {
        BackupMessages reworded = BackupMessages.forLocale(Locale.ENGLISH, bundle(
                "history.verify", "Check it",
                "history.backUpNow", "Save now"));

        assertThat(reworded.text("history.verify")).isEqualTo("Check it");
        assertThat(reworded.text("history.backUpNow")).isEqualTo("Save now");
        assertThat(reworded.text("history.delete")).isEqualTo("Delete");
    }

    @Test
    void anApplicationAddsALanguageTheLibraryDoesNotShip() {
        BackupMessages french = BackupMessages.forLocale(Locale.FRENCH, bundle(
                "status.SUCCESS", "Réussie",
                "progress.STORING", "Enregistrement sur {0}"));

        assertThat(french.status(BackupStatus.SUCCESS)).isEqualTo("Réussie");
        assertThat(french.message(ProgressStep.STORING.with("nas"))).isEqualTo("Enregistrement sur nas");
        assertThat(french.status(BackupStatus.FAILED)).as("not translated, so English").isEqualTo("Failed");
    }

    @Test
    void aValueWrittenLeftToRightIsMarkedOnlyInARightToLeftLanguage() {
        String share = "\\\\nas\\backups";
        char mark = 0x200E;

        assertThat(AR.leftToRight(share)).isEqualTo(mark + share + mark);
        assertThat(EN.leftToRight(share)).as("English is left as it is").isEqualTo(share);
        assertThat(AR.leftToRight("")).isEmpty();
    }

    @Test
    void aMissingTextShowsItsKey() {
        assertThat(AR.text("no.such.key")).isEqualTo("no.such.key");
    }

    // ------------------------------------------------------------ progress

    @Test
    void aStepIsWordedInArabicWithItsSizeInArabicUnitsAndDigits() {
        BackupProgress read = BackupProgress.of("erp", BackupPhase.DUMPING,
                ProgressStep.READ.with(ProgressMessage.size(1536)), 1536, -1);

        assertThat(AR.progress(read)).isEqualTo("قراءة المصدر — تمت قراءة ١٫٥ كيلوبايت");
        assertThat(EN.progress(read)).isEqualTo("Reading source — Read 1.5 KB");
        assertThat(BackupMessages.forLocale(Locale.forLanguageTag("ar-u-nu-latn")).progress(read))
                .isEqualTo("قراءة المصدر — تمت قراءة 1.5 كيلوبايت");
    }

    @Test
    void aStepWithNumbersAndNamesKeepsThemInPlace() {
        assertThat(AR.message(ProgressStep.STORING_AGAIN.with("nas", 2, 3)))
                .isEqualTo("الحفظ على nas (المحاولة ٢ من ٣)");
        assertThat(AR.message(ProgressStep.FAILURE.with("Access denied for user 'backup'")))
                .as("an error is shown as it came").isEqualTo("Access denied for user 'backup'");
    }

    @Test
    void anUpdateFromOutsideTheLibraryShowsItsOwnText() {
        assertThat(AR.progress(BackupProgress.of("erp", BackupPhase.UPLOADING, "Sending to the NAS")))
                .isEqualTo("الرفع — Sending to the NAS");
        assertThat(AR.progress(BackupProgress.of("erp", BackupPhase.DONE, (String) null))).isEqualTo("تم");
    }

    // ------------------------------------------------------------ formats

    @Test
    void sizesAreInTheReadersUnitsAndDigits() {
        assertThat(EN.size(500)).isEqualTo("500 B");
        assertThat(EN.size(5L * 1024 * 1024 * 1024)).isEqualTo("5.0 GB");
        assertThat(EN.size(-1)).isEqualTo("unknown");
        assertThat(AR.size(500)).isEqualTo("٥٠٠ بايت");
        assertThat(AR.size(3L * 1024 * 1024)).isEqualTo("٣٫٠ ميجابايت");
    }

    @Test
    void countsAgreeWithTheirNumber() {
        assertThat(EN.text("history.count", 0)).isEqualTo("No backups");
        assertThat(EN.text("history.count", 1)).isEqualTo("1 backup");
        assertThat(EN.text("history.count", 5)).isEqualTo("5 backups");

        assertThat(AR.text("history.count", 0)).isEqualTo("لا توجد نسخ");
        assertThat(AR.text("history.count", 1)).isEqualTo("نسخة واحدة");
        assertThat(AR.text("history.count", 2)).isEqualTo("نسختان");
        assertThat(AR.text("history.count", 7)).isEqualTo("٧ نسخ");
        assertThat(AR.text("history.count", 11)).isEqualTo("١١ نسخة");
    }

    @Test
    void datesAndDurationsAreInTheReadersDigits() {
        Instant moment = Instant.parse("2026-03-10T09:05:07Z");

        assertThat(EN.dateTime(moment)).contains("2026");
        assertThat(AR.dateTime(moment)).contains("٢٠٢٦").doesNotContainPattern("[0-9]");
        assertThat(AR.dateTimeToMinute(moment)).contains("٢٠٢٦");
        assertThat(EN.seconds(Duration.ofSeconds(75))).isEqualTo("75s");
        assertThat(AR.seconds(Duration.ofSeconds(75))).isEqualTo("٧٥ ث");
    }

    // ------------------------------------------------------------ helpers

    private static Properties load(String file) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = BackupMessages.class.getResourceAsStream(file)) {
            assertThat(in).as(file).isNotNull();
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return properties;
    }

    private static final Pattern ARGUMENT = Pattern.compile("\\{(\\d+)");

    /** Which arguments a pattern uses: {0} and {1} are not the same text as {0} alone. */
    private static Set<String> arguments(String pattern) {
        Set<String> found = new TreeSet<>();
        Matcher m = ARGUMENT.matcher(pattern);
        while (m.find()) {
            found.add(m.group(1));
        }
        return found;
    }

    private static ResourceBundle bundle(String... keysAndValues) {
        Object[][] contents = new Object[keysAndValues.length / 2][];
        for (int i = 0; i < contents.length; i++) {
            contents[i] = new Object[]{keysAndValues[2 * i], keysAndValues[2 * i + 1]};
        }
        return new ListResourceBundle() {
            @Override
            protected Object[][] getContents() {
                return contents;
            }
        };
    }
}
