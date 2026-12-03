# Project Status

- **Last reviewed:** 2026-12-03
- **Commit:** 184bd20 (main)
- **Summary:** 19 done · 0 in progress · 8 remaining

Phases 1 to 3 of the 1.0 plan ([#24](https://github.com/MohamedSalah-13/backup-manager-starter/issues/24))
are complete: issues #1 to #14 are all closed. Phase 4 is under way: #16 and #15 are done, the
other four are open. Phase 5 has not started. 0.3.0 is the latest release; `main` is on
0.4.0-SNAPSHOT, and neither #16 nor #15 is in a release yet. Tests were not run for this review.
The CI run of #47, the same tree as 184bd20, passed on Ubuntu (339 tests, 2 skipped) and Windows
(332, 34 skipped), and so did the run on `main` itself.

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
- [x] A run missed while the application was closed is caught up at start, judged from the
  catalog's last successful backup rather than memory; a backup on close, bounded by its wait;
  both settable in YAML and in the JavaFX schedule editor. The desktop example's close handler
  is tested through `DemoBackupSetup` but was not run in a real window —
  `model/Schedule.java` (`catchUpIfMissed`), `BackupManager.backupOnShutdown`, #16 #45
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
- [x] The panes in English and Arabic, laid out right to left in Arabic, with dates, sizes and
  digits for the locale; an application can reword any text or add a language with a bundle of
  its own. Progress names its step (`ProgressStep`), so the panes word the engine's progress in
  their language while the English `detail` stays as it was. Tested headless on Monocle, not
  viewed in a real window — `fx/BackupMessages.java`, `fx/messages_ar.properties`,
  `core/model/ProgressStep.java`, #15 #47

### Security
- [x] Passwords never on a command line; the options file is owner-only on Windows and its
  values are quoted — `util/ProcessRunner.java`, #14

### Project
- [x] 339 tests, including MySQL/MariaDB, S3, Drive, Dropbox and JavaFX integration tests;
  CI on Ubuntu and Windows; Apache-2.0 licence; releases 0.1.0 and 0.2.0 through JitPack;
  runnable examples; README in English and Arabic — #9 #10 #11 #12
- [x] Release 0.3.0 with the fixes the integration tests found (MySQL views and missing
  database, S3 `list`, Dropbox `delete`, `FxBackupService`): tag `0.3.0` on 39749a0, GitHub
  Release, every module built by JitPack, `main` moved to 0.4.0-SNAPSHOT — #42 #43

## In progress
- None.

## Remaining

Phase 4 of #24, for the end user:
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
- The checkboxes of #24 are still unticked for phases 1 to 3 and for #16 and #15, although every
  one of those issues is closed.
- Do the Arabic panes look right in a real window: the font, joined letters, alignment? Only the
  headless tests have run them; `examples/README.md` gives the command for the desktop example
  in Arabic.

## History
- 2026-12-03 (c37bc59): First review. Phases 1–3 of #24 complete (#1–#14 closed), 0.2.0
  released, integration tests merged (#41). Phases 4–5 (#15–#23) not started.
- 2026-12-03 (71e70ab): 0.3.0 released (#42) and `main` moved to 0.4.0-SNAPSHOT (#43); no code
  changes. Remaining items and open questions unchanged.
- 2026-12-03 (f6e7386): #16 done (#45), the first item of phase 4: catch-up of a missed run
  and a backup on close; 315 tests. This file added (#44). 9 remaining; open questions
  unchanged.
- 2026-12-03 (184bd20): #15 done (#47): the JavaFX panes in Arabic, right to left, and progress
  that names its step; 339 tests. The previous update of this file merged as #46. 8 remaining;
  a new open question on checking the Arabic panes in a real window.
