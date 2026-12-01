package io.github.mohamedsalah13.backupmanager.core.retention;

import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChainGuardTest {

    private static BackupRecord record(String id, BackupType type, String baseId) {
        BackupRecord r = new BackupRecord();
        r.setId(id);
        r.setJobName("job");
        r.setType(type);
        r.setBaseRecordId(baseId);
        r.setStatus(BackupStatus.SUCCESS);
        return r;
    }

    private static BackupRecord full(String id) {
        return record(id, BackupType.FULL, null);
    }

    private static BackupRecord incremental(String id, String baseId) {
        return record(id, BackupType.INCREMENTAL, baseId);
    }

    private static BackupRecord differential(String id, String baseId) {
        return record(id, BackupType.DIFFERENTIAL, baseId);
    }

    private static List<String> idsOf(List<BackupRecord> records) {
        return records.stream().map(BackupRecord::getId).sorted().toList();
    }

    @Test
    void keepsEveryLinkBeneathASurvivingIncrement() {
        BackupRecord full = full("full");
        BackupRecord inc1 = incremental("inc1", "full");
        BackupRecord inc2 = incremental("inc2", "inc1");
        BackupRecord inc3 = incremental("inc3", "inc2");
        List<BackupRecord> all = List.of(full, inc1, inc2, inc3);

        // keepLast(1) would select everything except inc3.
        List<BackupRecord> result = ChainGuard.withoutNeededBases(all, List.of(full, inc1, inc2));

        assertThat(result).isEmpty();
    }

    @Test
    void deletesAWholeChainOnceNothingKeptDependsOnIt() {
        BackupRecord oldFull = full("old-full");
        BackupRecord oldInc = incremental("old-inc", "old-full");
        BackupRecord newFull = full("new-full");
        BackupRecord newInc = incremental("new-inc", "new-full");
        List<BackupRecord> all = List.of(oldFull, oldInc, newFull, newInc);

        List<BackupRecord> result = ChainGuard.withoutNeededBases(all, List.of(oldFull, oldInc));

        assertThat(idsOf(result)).containsExactly("old-full", "old-inc");
    }

    @Test
    void aDifferentialNeedsItsFullButNotItsSiblings() {
        BackupRecord full = full("full");
        BackupRecord diff1 = differential("diff1", "full");
        BackupRecord diff2 = differential("diff2", "full");
        List<BackupRecord> all = List.of(full, diff1, diff2);

        List<BackupRecord> result = ChainGuard.withoutNeededBases(all, List.of(full, diff1));

        assertThat(idsOf(result)).containsExactly("diff1");
    }

    @Test
    void aFailedRunKeepsNothingAlive() {
        BackupRecord full = full("full");
        BackupRecord failed = incremental("failed", "full");
        failed.setStatus(BackupStatus.FAILED);
        List<BackupRecord> all = List.of(full, failed);

        List<BackupRecord> result = ChainGuard.withoutNeededBases(all, List.of(full));

        assertThat(idsOf(result)).containsExactly("full");
    }

    @Test
    void leavesStandaloneFullBackupsToThePolicy() {
        BackupRecord a = full("a");
        BackupRecord b = full("b");
        BackupRecord c = full("c");

        List<BackupRecord> result = ChainGuard.withoutNeededBases(List.of(a, b, c), List.of(a, b));

        assertThat(idsOf(result)).containsExactly("a", "b");
    }

    @Test
    void toleratesABaseThatIsAlreadyGone() {
        BackupRecord orphan = incremental("orphan", "missing");
        BackupRecord old = full("old");

        List<BackupRecord> result = ChainGuard.withoutNeededBases(List.of(orphan, old), List.of(old));

        assertThat(idsOf(result)).containsExactly("old");
    }

    @Test
    void terminatesOnACyclicChain() {
        BackupRecord a = incremental("a", "b");
        BackupRecord b = incremental("b", "a");
        BackupRecord c = incremental("c", "a");

        List<BackupRecord> result = ChainGuard.withoutNeededBases(List.of(a, b, c), List.of(a, b));

        assertThat(result).isEmpty();
    }

    @Test
    void returnsNothingWhenNothingWasSelected() {
        assertThat(ChainGuard.withoutNeededBases(List.of(full("a")), List.of())).isEmpty();
    }
}
