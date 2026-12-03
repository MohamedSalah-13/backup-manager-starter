# Project Status

- **Last reviewed:** 2026-12-03
- **Commit:** 3ec2f2d (feat/18-standalone-restore-tool, with #18 on top)
- **Summary:** 22 done · 0 in progress · 7 remaining

Phases 1 to 3 of the 1.0 plan ([#24](https://github.com/MohamedSalah-13/backup-manager-starter/issues/24))
are complete: issues #1 to #14 are all closed, and #24's checkboxes are ticked for them and for
#15 to #17 and #23. Phase 4 is under way: #16, #15, #17 and #23 are merged, #18 is done on its
branch, and #19 is open. Phase 5 has not started. 0.3.0 is the latest release; `main` is on
0.4.0-SNAPSHOT, and none of #15, #16, #17, #23 or #18 is in a release yet. Publishing to Maven
Central is a goal of its own. A full local build of this branch on Windows passed: 424 tests,
39 of them skipped, without the 7 S3 tests and before #51 was merged into it; the MySQL, MariaDB
and S3 tests need Docker, which CI on Ubuntu has.

## Done

### Engine
- [x] Pipeline: dump, compress, encrypt, digest, stage, upload to every destination, verify,
  catalog, retention — `backup-manager-core/.../engine/BackupEngine.java`
- [x] Restore, including incremental and differential chains resolved back to their full
  backup — `RestoreEngine.java`
- [x] Restore tests on a schedule of their own: the latest backup read through, or restored into
  a scratch database (MySQL, MariaDB, H2) dropped afterwards; the result kept on the record,
  shown by Actuator (health `DOWN` on a failed test), the JavaFX history and a
  `restore-test-failed` notification; `restore-test` in YAML. The MySQL and MariaDB scratch
  tests run only where Docker is, on CI — `RestoreEngine.test`, `BackupManager.testRestore`,
  `model/RestoreTest.java`, #23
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
- [x] Notifications when a backup fails, is stored only in part, succeeds again after a failure,
  or when a job has had no good backup for too long: a webhook (full JSON or a chat service's
  text field), a Telegram bot, mail over STARTTLS or TLS; the JDK only, English and Arabic, sent
  off the run's thread and retried once; the starter builds it from `backup.notifications` and
  names the module when it is missing. Tested against a local SMTP server and HTTP server, not
  against Telegram, Slack or a real mail provider — `backup-manager-notify/`,
  `spring/notify/BackupNotificationAutoConfiguration.java`, #17

### Tools
- [x] A standalone restore tool, `backup-manager-cli`: `inspect`, `verify`, `extract` and
  `restore` from the backup file, its manifest and the password alone, through the library's own
  `RestoreEngine`; incremental chains from the manifests in one folder; a backup without its
  manifest read from its name and header; passwords from the environment or a prompt, never
  from an argument. Reads local files only, not S3, Drive or Dropbox — `backup-manager-cli/`,
  `AesGcmEncryptor.readHeader`, #18

### Security
- [x] Passwords never on a command line; the options file is owner-only on Windows and its
  values are quoted — `util/ProcessRunner.java`, #14

### Project
- [x] 434 tests, including MySQL/MariaDB, S3, Drive, Dropbox and JavaFX integration tests;
  CI on Ubuntu and Windows; Apache-2.0 licence; releases 0.1.0 and 0.2.0 through JitPack;
  runnable examples; README in English and Arabic — #9 #10 #11 #12
- [x] Release 0.3.0 with the fixes the integration tests found (MySQL views and missing
  database, S3 `list`, Dropbox `delete`, `FxBackupService`): tag `0.3.0` on 39749a0, GitHub
  Release, every module built by JitPack, `main` moved to 0.4.0-SNAPSHOT — #42 #43

## In progress
- None.

## Remaining

Release:
- [ ] Publish to Maven Central — the owner's goal (2026-12-03), now first in the README roadmap.
  Releases go through JitPack until then. Needs the `io.github.mohamedsalah13` namespace
  verified with Sonatype (the account is `MohamedSalah-13`, see CLAUDE.md "Coordinates"), signed
  artifacts, javadoc jars beside the existing sources jars, and the `developers` and `scm`
  sections Central requires (the root `pom.xml` has a licence but neither of these)

Phase 4 of #24, for the end user:
- [ ] JavaFX settings screen: destination, encryption, connection test — #19

Phase 5 of #24, reach:
- [ ] Google Drive with the user's own sign-in (OAuth), not only a service account — #20
- [ ] PostgreSQL source — #21
- [ ] SFTP / FTP destination — #22

Bug found while testing #18, with no issue yet:
- [ ] Restoring an incremental or differential chain of file backups brings back a file changed
  after the full backup with its old content: only the first link may replace existing files
  (`RestoreEngine.run`, `i == 0 && opts.isReplaceExisting()`), and `FileSystemBackupSource.restore`
  keeps a file that exists, including one the earlier link just wrote. The library's chain tests
  check only files added later — `BackupManagerIntegrationTest.restoringAnIncrementalReplaysTheWholeChain`

Known limitation with no issue:
- [ ] Restores have no timeout; `cancel(job)` stops one only between the backups of a chain —
  README "Known limitations" (`RestoreEngine` does not use `RunWatchdog`)

## Open questions
- Should the restore timeout get its own issue? The README says every known limitation is
  tracked as one, and this one is not.
- Can Google Drive service accounts store backups in a regular folder? They have no storage
  quota of their own, so uploads may need a Shared Drive (`supportsAllDrives`). Not verified
  against the real service.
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
- 2026-12-03 (e11a806): No code changes since 184bd20; only this file changed (#48). Remaining
  items and open questions unchanged; #24's checkboxes are still all unticked.
- 2026-12-03 (e11a806, feat/17-notifications): #17 done on its branch: the module
  `backup-manager-notify` and `backup.notifications` in the starter; 384 tests. #24's
  checkboxes ticked for #1–#16. Maven Central answered as a goal: added to Remaining and to the
  README roadmap, which no longer lists encryption v2 (done in 0.2.0). Two open questions
  closed; 8 remaining.
- 2026-12-03 (84a723e, feat/23-scheduled-restore-test): #17 merged (#49). #23 done on its
  branch: scheduled restore tests, read or into a scratch database, with the result on the
  record, in Actuator, the JavaFX history and the notifications; H2 no longer ignores a restore
  target, and an H2 ZIP backup can be tested. 409 tests (402 here). 7 remaining; open questions unchanged.
- 2026-12-03 (3ec2f2d, feat/18-standalone-restore-tool): #23 merged (#50), and the JavaFX
  history fix merged as #51. #18 done on its branch: the module `backup-manager-cli`, a
  standalone tool that inspects, verifies, extracts and restores a backup from its file and
  password alone. Testing it found that an incremental chain of file backups restores a file
  changed after the full backup with its old content: added to Remaining. 434 tests (424 here,
  before the two the review of #52 added).
  7 remaining; open questions unchanged.
