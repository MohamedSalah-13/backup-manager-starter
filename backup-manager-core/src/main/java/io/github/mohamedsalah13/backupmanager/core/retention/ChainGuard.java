package io.github.mohamedsalah13.backupmanager.core.retention;

import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Keeps a retention pass from deleting a backup that a surviving backup still restores
 * through.
 *
 * <p>An incremental or differential backup is only as good as the chain beneath it: delete
 * the full backup it builds on and every later link reports success while being impossible
 * to restore. A {@link io.github.mohamedsalah13.backupmanager.core.api.RetentionPolicy}
 * chooses by age and count and knows nothing about chains, so the engine applies this guard
 * to whatever any policy returns, including one supplied by the application.
 */
public final class ChainGuard {

    private ChainGuard() {
    }

    /**
     * @param all    every record of one job
     * @param doomed what a retention policy selected for deletion
     * @return {@code doomed} without the records that a restorable survivor depends on,
     *         directly or through earlier links
     */
    public static List<BackupRecord> withoutNeededBases(List<BackupRecord> all, List<BackupRecord> doomed) {
        if (doomed == null || doomed.isEmpty()) {
            return List.of();
        }
        if (all == null || all.isEmpty()) {
            return List.copyOf(doomed);
        }

        Map<String, BackupRecord> byId = new HashMap<>();
        for (BackupRecord record : all) {
            if (record.getId() != null) {
                byId.put(record.getId(), record);
            }
        }
        Set<String> doomedIds = new HashSet<>();
        for (BackupRecord record : doomed) {
            doomedIds.add(record.getId());
        }

        Set<String> needed = new HashSet<>();
        for (BackupRecord survivor : all) {
            // A failed run left no artifact, so nothing has to be kept on its behalf.
            if (doomedIds.contains(survivor.getId()) || !survivor.getStatus().isRestorable()) {
                continue;
            }
            BackupRecord current = survivor;
            while (current != null && current.getType().requiresChain()) {
                String baseId = current.getBaseRecordId();
                // add() returning false means this base was already walked from another
                // survivor, which also ends the loop on a corrupt, cyclic chain.
                if (baseId == null || !needed.add(baseId)) {
                    break;
                }
                current = byId.get(baseId);
            }
        }

        return doomed.stream()
                .filter(record -> !needed.contains(record.getId()))
                .toList();
    }
}
