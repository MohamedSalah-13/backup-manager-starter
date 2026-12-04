package io.github.mohamedsalah13.backupmanager.core.source;

import io.github.mohamedsalah13.backupmanager.core.api.BackupContext;
import io.github.mohamedsalah13.backupmanager.core.api.BackupSource;
import io.github.mohamedsalah13.backupmanager.core.api.RestoreContext;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupPhase;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressStep;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Backs up files and directories as an uncompressed TAR stream. TAR rather than ZIP
 * because the engine's compression stage runs next: {@code .tar.gz} compresses across
 * files, while a ZIP would deflate each entry separately and then be deflated again.
 *
 * <p>Incremental runs include only entries modified since the base backup. A restore
 * therefore has to replay the full backup first and then each increment in order, which
 * the engine handles. A later backup overwrites a file an earlier one restored, so every file
 * comes back as it was last backed up; with {@code replaceExisting} off, a file that was at the
 * target before the restore began is kept.
 */
public class FileSystemBackupSource implements BackupSource {

    private static final Logger log = LoggerFactory.getLogger(FileSystemBackupSource.class);

    /** Entry names, one per line, of files that could not be read and were left out. */
    public static final String ATTR_SKIPPED = "skippedFiles";
    public static final String ATTR_SKIPPED_COUNT = "skippedFileCount";
    /** Entry names of files that changed while being read and were padded to their listed size. */
    public static final String ATTR_INCOMPLETE = "incompleteFiles";
    public static final String ATTR_INCOMPLETE_COUNT = "incompleteFileCount";
    /** Set when more files were left out than the two lists above have room to name. */
    public static final String ATTR_LIST_TRUNCATED = "unreadFileListTruncated";

    /** The catalog is rewritten on every change, so the lists it carries stay bounded. */
    static final int MAX_LISTED = 500;

    private static final byte[] ZEROS = new byte[8192];

    private final List<Path> roots = new ArrayList<>();
    private final Set<String> excludePatterns = new LinkedHashSet<>();
    private Path restoreTarget;
    private boolean followSymlinks;
    private long maxFileSize = -1;

    public FileSystemBackupSource(Path... roots) {
        for (Path root : roots) {
            this.roots.add(root.toAbsolutePath().normalize());
        }
    }

    public FileSystemBackupSource addRoot(Path root) {
        roots.add(root.toAbsolutePath().normalize());
        return this;
    }

    /**
     * Excludes paths matching a glob, evaluated against the path relative to its root —
     * for example {@code **}{@code /*.tmp} or {@code cache/**}.
     */
    public FileSystemBackupSource exclude(String glob) {
        excludePatterns.add(glob);
        return this;
    }

    /** Where a restore writes to, when it should not go back to the original location. */
    public FileSystemBackupSource restoreTo(Path target) {
        this.restoreTarget = target.toAbsolutePath().normalize();
        return this;
    }

    public FileSystemBackupSource followSymlinks(boolean follow) {
        this.followSymlinks = follow;
        return this;
    }

    /** Skips files above this size. {@code -1} includes everything. */
    public FileSystemBackupSource maxFileSize(long bytes) {
        this.maxFileSize = bytes;
        return this;
    }

    @Override
    public String type() {
        return "files";
    }

    @Override
    public String describe() {
        return "files:" + roots;
    }

    @Override
    public String defaultExtension() {
        return "tar";
    }

    @Override
    public Set<BackupType> supportedTypes() {
        return EnumSet.of(BackupType.FULL, BackupType.INCREMENTAL, BackupType.DIFFERENTIAL);
    }

    @Override
    public void validate() {
        if (roots.isEmpty()) {
            throw new BackupException.Configuration("File backup source has no roots configured");
        }
        for (Path root : roots) {
            if (!Files.exists(root)) {
                throw new BackupException.Configuration("Backup source path does not exist: " + root);
            }
            if (!Files.isReadable(root)) {
                throw new BackupException.Configuration("Backup source path is not readable: " + root);
            }
        }
    }

    @Override
    public long estimateSize() {
        long total = 0;
        for (Path root : roots) {
            try (var walk = Files.walk(root)) {
                total += walk.filter(Files::isRegularFile).mapToLong(p -> {
                    try {
                        return Files.size(p);
                    } catch (IOException e) {
                        return 0L;
                    }
                }).sum();
            } catch (IOException e) {
                log.debug("Could not size {}: {}", root, e.getMessage());
                return -1L;
            }
        }
        return total;
    }

    @Override
    public void dump(BackupContext ctx, OutputStream out) throws Exception {
        Instant since = ctx.getType().requiresChain()
                ? ctx.getChangesSince().orElse(null)
                : null;
        if (ctx.getType().requiresChain() && since == null) {
            log.info("No base backup found for job '{}'; falling back to a full file backup",
                    ctx.getJobName());
        }

        // A file the base backup could not read has an old modification time, so the
        // timestamp test alone would never pick it up again. Take those by name.
        Set<String> retry = Set.of();
        if (since != null) {
            BackupRecord base = ctx.getBaseRecord().orElseThrow();
            if (Boolean.parseBoolean(base.getAttributes().get(ATTR_LIST_TRUNCATED))) {
                log.info("The base backup of job '{}' left out more files than it could list;"
                        + " archiving everything this time", ctx.getJobName());
                since = null;
            } else {
                retry = new HashSet<>(namesIn(base, ATTR_SKIPPED));
                retry.addAll(namesIn(base, ATTR_INCOMPLETE));
            }
        }

        List<PathMatcher> excludes = compileExcludes();
        Tally tally = new Tally();

        TarArchiveOutputStream tar = new TarArchiveOutputStream(out);
        // Names and sizes in real trees routinely exceed the 1988-era TAR limits.
        tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
        tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);

        for (Path root : roots) {
            ctx.checkCancelled();
            archiveRoot(ctx, tar, root, since, retry, excludes, tally);
        }

        tar.finish();
        // The engine owns the underlying stream, so the trailer is flushed but not closed.
        tar.flush();

        ctx.putAttribute("fileCount", String.valueOf(tally.files));
        ctx.putAttribute("byteCount", String.valueOf(tally.bytes));
        if (since != null) {
            ctx.putAttribute("changesSince", since.toString());
        }
        tally.recordOn(ctx);
        log.info("Archived {} files ({} bytes) for job '{}'", tally.files, tally.bytes, ctx.getJobName());
        if (!tally.skipped.isEmpty() || !tally.incomplete.isEmpty()) {
            log.warn("Job '{}': {} file(s) could not be read and were left out, {} changed while being"
                            + " read and are incomplete. The next incremental or differential run"
                            + " takes them again.",
                    ctx.getJobName(), tally.skipped.size(), tally.incomplete.size());
        }
    }

    private static List<String> namesIn(BackupRecord record, String attribute) {
        String value = record.getAttributes().get(attribute);
        return value == null || value.isBlank() ? List.of() : List.of(value.split("\n"));
    }

    /**
     * Opens a file for archiving. Overridable so a subclass can read from a snapshot
     * instead of the live file; the stream is closed by the caller.
     */
    protected InputStream openForReading(Path file) throws IOException {
        return Files.newInputStream(file);
    }

    /**
     * Writes one file as a TAR entry of exactly {@code attrs.size()} bytes.
     *
     * <p>A TAR header states the size before the content follows, so the entry has to be
     * given that many bytes whatever the file does meanwhile. The first block is therefore
     * read before the header is written: a file that cannot be opened, or opens but cannot
     * be read — a mandatory lock on Windows — is left out cleanly rather than archived as
     * zeros that a restore would write over the real file. Past that point a file that
     * shrinks or stops being readable is padded with zeros and reported, which is what GNU
     * tar does and keeps every later entry readable; a file that grows is cut at the size
     * it had when it was listed.
     */
    private void archiveFile(TarArchiveOutputStream tar, Path file, String entryName,
                             BasicFileAttributes attrs, Tally tally) throws IOException {
        long size = attrs.size();
        byte[] buffer = tally.buffer;

        InputStream opened;
        try {
            opened = openForReading(file);
        } catch (IOException e) {
            tally.skip(entryName, file, e);
            return;
        }
        try (InputStream in = opened) {
            int first;
            try {
                first = readBlock(in, buffer, (int) Math.min(buffer.length, size));
            } catch (IOException e) {
                tally.skip(entryName, file, e);
                return;
            }

            TarArchiveEntry entry = new TarArchiveEntry(file.toFile(), entryName);
            entry.setSize(size);
            entry.setModTime(attrs.lastModifiedTime().toMillis());
            tar.putArchiveEntry(entry);
            tar.write(buffer, 0, first);

            long written = first;
            String problem = null;
            while (written < size) {
                int read;
                try {
                    // Only the read is guarded: a failure to write the archive itself
                    // must still fail the run.
                    read = in.read(buffer, 0, (int) Math.min(buffer.length, size - written));
                } catch (IOException e) {
                    problem = e.getMessage();
                    break;
                }
                if (read < 0) {
                    problem = "the file shrank while it was being read";
                    break;
                }
                tar.write(buffer, 0, read);
                written += read;
            }
            if (written < size) {
                log.warn("{} is incomplete in this backup, {} of {} bytes read: {}",
                        file, written, size, problem);
                tally.incomplete.add(entryName);
                for (long missing = size - written; missing > 0; ) {
                    int chunk = (int) Math.min(ZEROS.length, missing);
                    tar.write(ZEROS, 0, chunk);
                    missing -= chunk;
                }
            }
            tar.closeArchiveEntry();
        }
        tally.files++;
        tally.bytes += size;
    }

    /** Reads until {@code wanted} bytes are in the buffer or the stream ends. */
    private static int readBlock(InputStream in, byte[] buffer, int wanted) throws IOException {
        int total = 0;
        while (total < wanted) {
            int read = in.read(buffer, total, wanted - total);
            if (read < 0) {
                break;
            }
            total += read;
        }
        return total;
    }

    /** What one run archived and what it had to leave out. */
    private static final class Tally {

        final byte[] buffer = new byte[64 * 1024];
        final List<String> skipped = new ArrayList<>();
        final List<String> incomplete = new ArrayList<>();
        long files;
        long bytes;

        void skip(String entryName, Path file, IOException cause) {
            log.warn("Leaving {} out of this backup, it could not be read: {}", file, cause.getMessage());
            skipped.add(entryName);
        }

        /**
         * Puts the names on the record, both for whoever reads the history and for the next
         * chained run, which takes these files again whatever their modification time says.
         */
        void recordOn(BackupContext ctx) {
            if (!skipped.isEmpty()) {
                ctx.putAttribute(ATTR_SKIPPED_COUNT, String.valueOf(skipped.size()));
                ctx.putAttribute(ATTR_SKIPPED, listed(skipped));
            }
            if (!incomplete.isEmpty()) {
                ctx.putAttribute(ATTR_INCOMPLETE_COUNT, String.valueOf(incomplete.size()));
                ctx.putAttribute(ATTR_INCOMPLETE, listed(incomplete));
            }
            if (skipped.size() > MAX_LISTED || incomplete.size() > MAX_LISTED) {
                ctx.putAttribute(ATTR_LIST_TRUNCATED, "true");
            }
        }

        private static String listed(List<String> names) {
            return String.join("\n", names.subList(0, Math.min(names.size(), MAX_LISTED)));
        }
    }

    private void archiveRoot(BackupContext ctx, TarArchiveOutputStream tar, Path root,
                             Instant since, Set<String> retry, List<PathMatcher> excludes, Tally tally)
            throws IOException {

        // Entry names are prefixed with the root's folder name so several roots can be
        // archived together and separated again on restore.
        String rootLabel = root.getFileName() != null
                ? root.getFileName().toString()
                : root.toString().replaceAll("[^a-zA-Z0-9]", "_");

        Set<java.nio.file.FileVisitOption> options = followSymlinks
                ? EnumSet.of(java.nio.file.FileVisitOption.FOLLOW_LINKS)
                : EnumSet.noneOf(java.nio.file.FileVisitOption.class);

        Files.walkFileTree(root, options, Integer.MAX_VALUE, new FileVisitor<Path>() {

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (ctx.isCancelled()) {
                    return FileVisitResult.TERMINATE;
                }
                return isExcluded(root, dir, excludes)
                        ? FileVisitResult.SKIP_SUBTREE
                        : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (ctx.isCancelled()) {
                    return FileVisitResult.TERMINATE;
                }
                if (!attrs.isRegularFile() || isExcluded(root, file, excludes)) {
                    return FileVisitResult.CONTINUE;
                }
                if (maxFileSize > 0 && attrs.size() > maxFileSize) {
                    log.debug("Skipping {} ({} bytes exceeds the configured limit)", file, attrs.size());
                    return FileVisitResult.CONTINUE;
                }
                String entryName = entryName(file);
                boolean unchanged = since != null && !attrs.lastModifiedTime().toInstant().isAfter(since);
                if (unchanged && !retry.contains(entryName)) {
                    return FileVisitResult.CONTINUE;
                }

                long before = tally.files;
                archiveFile(tar, file, entryName, attrs, tally);
                if (tally.files != before && tally.files % 200 == 0) {
                    ctx.report(BackupPhase.DUMPING,
                            ProgressStep.ARCHIVED_FILES.with(tally.files), tally.bytes, -1);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                tally.skip(entryName(file), file, exc);
                return FileVisitResult.CONTINUE;
            }

            private String entryName(Path path) {
                return rootLabel + "/" + root.relativize(path).toString().replace('\\', '/');
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
    }

    @Override
    public void restore(RestoreContext ctx, InputStream in) throws Exception {
        Path target = resolveRestoreTarget(ctx);
        if (target == null) {
            throw new BackupException.Configuration(
                    "File restore needs a target directory. Call restoreTo(...) or set a target override.");
        }
        // A dry run must leave no trace, not even an empty directory.
        if (!ctx.isDryRun()) {
            Files.createDirectories(target);
        }

        long files = 0;
        long bytes = 0;
        TarArchiveInputStream tar = new TarArchiveInputStream(in);
        TarArchiveEntry entry;
        while ((entry = tar.getNextEntry()) != null) {
            ctx.checkCancelled();
            if (entry.isDirectory()) {
                continue;
            }

            Path destination = safeResolve(target, entry.getName());
            if (destination == null) {
                log.warn("Skipping archive entry with an unsafe path: {}", entry.getName());
                continue;
            }
            if (ctx.isDryRun()) {
                tar.transferTo(OutputStream.nullOutputStream());
                files++;
                continue;
            }
            // Not ctx.isReplaceExisting(): that is false on every backup of a chain but the
            // first, and would keep the full backup's copy of a file an increment changed.
            String key = target.relativize(destination).toString();
            if (Files.exists(destination) && !ctx.replacesExisting(key)) {
                log.debug("Keeping existing file {}", destination);
                tar.transferTo(OutputStream.nullOutputStream());
                continue;
            }

            Path parent = destination.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (OutputStream out = Files.newOutputStream(destination)) {
                bytes += tar.transferTo(out);
            }
            if (entry.getLastModifiedDate() != null) {
                Files.setLastModifiedTime(destination,
                        FileTime.fromMillis(entry.getLastModifiedDate().getTime()));
            }
            ctx.markRestored(key);
            files++;
            if (files % 200 == 0) {
                ctx.report(BackupPhase.PREPARING, ProgressStep.RESTORED_FILES.with(files), bytes, -1);
            }
        }
        log.info("Restored {} files ({} bytes) into {}", files, bytes, target);
    }

    private Path resolveRestoreTarget(RestoreContext ctx) {
        if (ctx.getTargetOverride() != null && !ctx.getTargetOverride().isBlank()) {
            return Path.of(ctx.getTargetOverride()).toAbsolutePath().normalize();
        }
        if (restoreTarget != null) {
            return restoreTarget;
        }
        // A single root can restore in place; several would be ambiguous.
        return roots.size() == 1 ? roots.get(0) : null;
    }

    /**
     * Resolves an archive entry under {@code base}, returning {@code null} when the name
     * would escape it. Without this, a crafted archive could write anywhere the process
     * can reach — the "zip slip" problem.
     */
    private Path safeResolve(Path base, String entryName) {
        String cleaned = entryName.replace('\\', '/');
        if (cleaned.startsWith("/") || cleaned.contains("..") || cleaned.matches("^[A-Za-z]:.*")) {
            // Still allow ".." that normalises harmlessly, but check the result below.
            if (cleaned.startsWith("/") || cleaned.matches("^[A-Za-z]:.*")) {
                return null;
            }
        }
        Path resolved = base.resolve(cleaned).normalize();
        return resolved.startsWith(base) ? resolved : null;
    }

    /**
     * Compiles the exclude globs.
     *
     * <p>A literal reading of {@code **}{@code /*.log} misses {@code app.log} at the root,
     * because {@code **}{@code /} demands at least one directory. Nobody writing an exclude
     * list means that, so the leading {@code **}{@code /} also gets a depth-zero variant.
     */
    private List<PathMatcher> compileExcludes() {
        var fs = java.nio.file.FileSystems.getDefault();
        List<PathMatcher> matchers = new ArrayList<>(excludePatterns.size());
        for (String pattern : excludePatterns) {
            matchers.add(fs.getPathMatcher("glob:" + pattern));
            if (pattern.startsWith("**/") && pattern.length() > 3) {
                matchers.add(fs.getPathMatcher("glob:" + pattern.substring(3)));
            }
        }
        return matchers;
    }

    private boolean isExcluded(Path root, Path candidate, List<PathMatcher> excludes) {
        if (excludes.isEmpty()) {
            return false;
        }
        Path relative = root.relativize(candidate);
        for (PathMatcher matcher : excludes) {
            if (matcher.matches(relative) || matcher.matches(candidate.getFileName())) {
                return true;
            }
        }
        return false;
    }

    public List<Path> getRoots() {
        return List.copyOf(roots);
    }

    /** True when every configured root is currently present. */
    public boolean rootsExist() {
        return roots.stream().allMatch(p -> Files.exists(p, LinkOption.NOFOLLOW_LINKS));
    }
}
