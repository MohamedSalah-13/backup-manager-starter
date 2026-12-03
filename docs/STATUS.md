# Project Status

- **Last reviewed:** 2026-12-03
- **Commit:** 71e70ab (main)
- **Summary:** 17 done · 0 in progress · 10 remaining

Phases 1 to 3 of the 1.0 plan ([#24](https://github.com/MohamedSalah-13/backup-manager-starter/issues/24))
are complete: issues #1 to #14 are all closed. Phases 4 and 5 have not started. 0.3.0 is the
latest release; `main` is on 0.4.0-SNAPSHOT. Tests were not run for this review; the CI run of #43, the
same tree as 71e70ab, passed on Ubuntu (277 tests) and Windows. The run on `main` itself was
still going at the time of this review.

## Done

### Engine
- [x] Pipeline: dump, compress, encrypt, digest, stage, upload to every destination, verify,
  catalog, retention — `backup-manager-core/.../engine/BackupEngine.java`
- [x] Restore, including incremental and differential chains resolved back to their full
  backup, and `testRestore` that reads a backup without writing — `RestoreEngine.java`
- [x] Encryption AES-256-GCM, format 2 with an authenticated last chunk, PBKDF2 with 600,000
  iterations, format 1 still readable — `crypto/AesGcmEncryptor.java`, #13
- [x] Compression: gzip, bzip2, zip, none — `compress/`
- [x] Retention by rules that never breaks a chain — `retention/ChainGuard.java`, #1
- [x] Catalog rebuilt from a destination after the machine is lost, through a manifest beside
  every artifact — `catalog/CatalogRebuilder.java`, `catalog/BackupManifest.java`, #2
- [x] Cron scheduling with a time zone — `schedule/CronExpression.java`, `schedule/BackupScheduler.java`
- [x] Run control: each step retried on its own, one run per job, timeout and cancel —
  `engine/RunWatchdog.java`, `BackupManager.java`, #6 #7 #8 #33

### Sources
- [x] MySQL and MariaDB: native tools with command lines built for the installed vendor, a JDBC
  dump in one consistent snapshot, fallback from a failing tool, restore onto a server without
  the database — `backup-manager-db-mysql/`, #4 #5 #12
- [x] Files, with locked and changing files handled — `source/FileSystemBackupSource.java`, #3
- [x] SQLite, H2, Derby — `backup-manager-db-file/`

### Destinations
- [x] Local folder, Amazon S3 and S3-compatible services with multipart upload, Google Drive
  (service account), Dropbox — `storage/LocalStorageProvider.java`, `backup-manager-storage-*/`

### Integration
- [x] Spring Boot starter: auto-configuration, YAML jobs, Actuator endpoint and health
  indicator — `backup-manager-spring-boot-starter/`
- [x] JavaFX panes (dashboard, history, schedule editor) and `FxBackupService` —
  `backup-manager-javafx/`

### Security
- [x] Passwords never on a command line; the options file is owner-only on Windows and its
  values are quoted — `util/ProcessRunner.java`, #14

### Project
- [x] 277 tests, including MySQL/MariaDB, S3, Drive, Dropbox and JavaFX integration tests;
  CI on Ubuntu and Windows; Apache-2.0 licence; releases 0.1.0 and 0.2.0 through JitPack;
  runnable examples; README in English and Arabic — #9 #10 #11 #12
- [x] Release 0.3.0 with the fixes the integration tests found (MySQL views and missing
  database, S3 `list`, Dropbox `delete`, `FxBackupService`): tag `0.3.0` on 39749a0, GitHub
  Release, every module built by JitPack, `main` moved to 0.4.0-SNAPSHOT — #42 #43

## In progress
- None.

## Remaining

Phase 4 of #24, for the end user:
- [ ] Catch up a missed scheduled run when the application opens, and back up on close — #16
  (the scheduler keeps the last run in memory only: `BackupScheduler.lastRunOf`)
- [ ] Arabic and RTL JavaFX screens — #15 (no `ResourceBundle` or `NodeOrientation` in the module)
- [ ] Ready-made notifications on failure or stale backups: mail, Telegram, webhook — #17
  (`BackupListener` is the extension point; no notifier ships)
- [ ] Scheduled automatic restore test with a report — #23 (`testRestore` exists, run by hand only)
- [ ] Standalone restore tool: the backup file and the password only — #18
- [ ] JavaFX settings screen: destination, encryption, connection test — #19

Phase 5 of #24, reach:
- [ ] Google Drive with the user's own sign-in (OAuth), not only a service account — #20
- [ ] PostgreSQL source — #21
- [ ] SFTP / FTP destination — #22

Known limitation with no issue:
- [ ] Restores have no timeout; `cancel(job)` stops one only between the backups of a chain —
  README "Known limitations" (`RestoreEngine` does not use `RunWatchdog`)

## Open questions
- Is Maven Central still a goal? The README roadmap lists "a first published release" while
  0.1.0 and 0.2.0 are out through JitPack (#11 closed), and "encryption format v2", done in
  0.2.0, is still listed under Robustness.
- Should the restore timeout get its own issue? The README says every known limitation is
  tracked as one, and this one is not.
- Can Google Drive service accounts store backups in a regular folder? They have no storage
  quota of their own, so uploads may need a Shared Drive (`supportsAllDrives`). Not verified
  against the real service.
- The checkboxes of #24 are still unticked for phases 1 to 3, although every issue in them is
  closed.

## History
- 2026-12-03 (c37bc59): First review. Phases 1–3 of #24 complete (#1–#14 closed), 0.2.0
  released, integration tests merged (#41). Phases 4–5 (#15–#23) not started.
- 2026-12-03 (71e70ab): 0.3.0 released (#42) and `main` moved to 0.4.0-SNAPSHOT (#43); no code
  changes. Remaining items and open questions unchanged.
