package io.github.mohamedsalah13.backupmanager.core.api;

import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What the backups of one restore share, for any source that writes item by item. */
class RestoreContextTest {

    private final AtomicBoolean cancelled = new AtomicBoolean();

    private RestoreContext first(int chainLength, boolean replaceExisting) {
        return new RestoreContext(new BackupRecord(), Path.of("work"), ProgressCallback.NOOP, cancelled)
                .setChainLength(chainLength)
                .setReplaceExisting(replaceExisting);
    }

    @Test
    void aBackupRestoredOnItsOwnReplacesOnlyWhenTold() {
        RestoreContext keeping = first(1, false);
        keeping.markRestored("a.txt");
        assertThat(keeping.replacesExisting("a.txt")).isFalse();

        assertThat(first(1, true).replacesExisting("a.txt")).isTrue();
    }

    @Test
    void aLaterBackupReplacesWhatAnEarlierOneWroteAndKeepsTheRest() {
        RestoreContext full = first(3, false);
        full.markRestored("a.txt");

        BackupRecord middle = new BackupRecord();
        RestoreContext second = full.nextLink(middle);
        assertThat(second.getRecord()).isSameAs(middle);
        assertThat(second.getChainIndex()).isEqualTo(1);
        assertThat(second.replacesExisting("a.txt")).isTrue();
        assertThat(second.replacesExisting("was-there-before.txt")).isFalse();
        second.markRestored("b.txt");

        RestoreContext last = second.nextLink(new BackupRecord());
        assertThat(last.getChainIndex()).isEqualTo(2);
        assertThat(last.getChainLength()).isEqualTo(3);
        assertThat(last.replacesExisting("a.txt")).isTrue();
        assertThat(last.replacesExisting("b.txt")).isTrue();
        // No backup comes after the last, so it has nothing to remember.
        last.markRestored("c.txt");
        assertThat(last.replacesExisting("c.txt")).isFalse();
    }

    @Test
    void onlyTheFirstBackupMayDropButEveryOneReplacesWhenTheRestoreDoes() {
        RestoreContext full = first(2, true);
        RestoreContext later = full.nextLink(new BackupRecord());

        assertThat(full.isReplaceExisting()).isTrue();
        assertThat(later.isReplaceExisting()).isFalse();
        assertThat(later.replacesExisting("was-there-before.txt")).isTrue();
    }

    @Test
    void aLaterBackupKeepsTheRestoresTargetAndChoices() {
        RestoreContext full = first(2, false)
                .setTargetOverride("elsewhere")
                .setContinueOnError(true)
                .setDryRun(true);

        RestoreContext later = full.nextLink(new BackupRecord());

        assertThat(later.getTargetOverride()).isEqualTo("elsewhere");
        assertThat(later.isContinueOnError()).isTrue();
        assertThat(later.isDryRun()).isTrue();
        assertThat(later.getWorkDir()).isEqualTo(full.getWorkDir());
        cancelled.set(true);
        assertThat(later.isCancelled()).isTrue();
    }

    @Test
    void thereIsNoBackupPastTheEndOfTheChain() {
        assertThatThrownBy(() -> first(1, true).nextLink(new BackupRecord()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> first(1, true).setChainLength(0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
