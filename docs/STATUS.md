# Project Status

- **Last reviewed:** 2026-12-04
- **Commit:** 5372736 (main)
- **Summary:** 23 done · 0 in progress · 5 remaining

Phases 1 to 4 of the 1.0 plan ([#24](https://github.com/MohamedSalah-13/backup-manager-starter/issues/24))
are complete: issues #1 to #19 and #23 are all closed, and #24's checkboxes are ticked for every
one of them. Phase 5 (#20, #21, #22) has not started. 0.3.0 is the latest release; `main` is on
0.4.0-SNAPSHOT, and none of phase 4 (#15 to #19 and #23) is in a release yet. Publishing to Maven
Central is a goal of its own. After phase 4, two JavaFX fixes merged with the README's
screenshots (#58, #59). CI passed on `main` after the last of them (5372736): 518 tests on
Ubuntu, 3 of them skipped, and 510 on Windows, 40 of them skipped, because the MySQL, MariaDB
and S3 tests need Docker, which only CI on Ubuntu has.

## Done

### Engine
- [x] Pipeline: dump, compress, encrypt, digest, stage, upload to every destination, verify,
  catalog, retention — `backup-manager-core/.../engine/BackupEngine.java`
- [x] Restore, including incremental and differential chains resolved back to their full
  backup, each later backup replacing what an earlier one restored, so every file comes back in
  its newest version — `RestoreEngine.java`, `RestoreContext.replacesExisting`, #53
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
  their language while the English `detail` stays as it was. A value written left to right, such
  as a network path, keeps its order inside Arabic text. Tested headless on Monocle; drawn from
  real windows on Windows for the README's pictures, which is how two bugs were found and fixed:
  the schedule editor's fields squashed to "..." and a network path's `\\` shown at its end —
  `fx/BackupMessages.java`, `fx/messages_ar.properties`, `core/model/ProgressStep.java`,
  #15 #47 #58 #59
- [x] Notifications when a backup fails, is stored only in part, succeeds again after a failure,
  or when a job has had no good backup for too long: a webhook (full JSON or a chat service's
  text field), a Telegram bot, mail over STARTTLS or TLS; the JDK only, English and Arabic, sent
  off the run's thread and retried once; the starter builds it from `backup.notifications` and
  names the module when it is missing. Tested against a local SMTP server and HTTP server, not
  against Telegram, Slack or a real mail provider — `backup-manager-notify/`,
  `spring/notify/BackupNotificationAutoConfiguration.java`, #17

- [x] A settings screen for the end user, `BackupSettingsPane`: destinations of every type on the
  classpath with a connection test, the password, retention and the schedule, in English and
  Arabic. Saved as a `BackupSettings` JSON with no secret in it; secrets in a `SecretStore`
  (`FileSecretStore`, owner-only). A new password keeps the old ones, and encryption off keeps
  them too, so earlier backups still restore. A destination type is a `DestinationType` found by
  `ServiceLoader`; the local folder, S3, Google Drive and Dropbox have one. The desktop example
  has a Settings tab. Save forgets a removed destination's secrets only once the settings are
  written, and refuses a cron expression that is not valid. Tested headless, and drawn from real
  windows for the README; the S3 connection test runs on CI's Ubuntu job — `core/settings/`,
  `core/storage/StorageCheck.java`, `fx/BackupSettingsPane.java`, #19 #56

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
- [x] 518 tests, including MySQL/MariaDB, S3, Drive, Dropbox and JavaFX integration tests;
  CI on Ubuntu and Windows; Apache-2.0 licence; releases 0.1.0 and 0.2.0 through JitPack;
  runnable examples; README in English and Arabic, with pictures of the panes in each language,
  drawn again by `ReadmeScreenshots` in the desktop example when a pane changes —
  #9 #10 #11 #12 #58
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

Phase 5 of #24, reach:
- [ ] Google Drive with the user's own sign-in (OAuth), not only a service account — #20
- [ ] PostgreSQL source — #21
- [ ] SFTP / FTP destination — #22

Known limitation with no issue:
- [ ] Restores have no timeout; `cancel(job)` stops one only between the backups of a chain —
  README "Known limitations" (`RestoreEngine` does not use `RunWatchdog`)

## Open questions
- Should the restore timeout get its own issue? The README says every known limitation is
  tracked as one, and this one is not.
- Can Google Drive service accounts store backups in a regular folder? They have no storage
  quota of their own, so uploads may need a Shared Drive (`supportsAllDrives`). Not verified
  against the real service.
- Do the Arabic panes work well in a visible window, in use? They have now been drawn from real
  windows on Windows for the README (`docs/screenshots/ar`), and in those pictures the font,
  joined letters and right-to-left alignment look right, after the two fixes of #58 and #59. No
  one has yet typed into them or used them for a while; `examples/README.md` gives the command
  for the desktop example in Arabic.
- A backup is fetched from the destination whose name it recorded, so renaming or removing a
  destination in the settings strands the backups stored there until the name is back. The
  settings screen warns; should a removed destination stay on as one that restores but takes no
  new backups?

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
- 2026-12-04 (b8b80c4, feat/18-standalone-restore-tool): #23 merged (#50), and the JavaFX
  history fix merged as #51. #18 done on its branch: the module `backup-manager-cli`, a
  standalone tool that inspects, verifies, extracts and restores a backup from its file and
  password alone. Testing it found that an incremental chain of file backups restored a file
  changed after the full backup with its old content; fixed and merged as #53. 452 tests.
  6 remaining; open questions unchanged.
- 2026-12-04 (0476f0f): #18 merged (#52) and closed, and its box in #24 ticked; phase 4 has only
  #19 left. No other code changes; the merged branches deleted locally. Remaining items and open
  questions unchanged.
- 2026-12-04 (0476f0f, feat/19-javafx-settings): #19 done on its branch, not committed: the
  settings model and secret store in core, a `DestinationType` for each destination, the
  connection test, `BackupSettingsPane`, and a Settings tab in the desktop example; changing or
  turning off the password keeps the earlier ones for restores. 503 tests in a local build on
  Windows, 40 of them skipped there. 5 remaining; a new open question on destinations renamed or
  removed.
- 2026-12-04 (49458ac): #19 merged (#56) and closed, and its box in #24 ticked, which completes
  phase 4. The review of #56 found two things in the settings screen, both fixed before the
  merge: a Save whose handler failed had already forgotten a removed destination's secrets, and
  a cron expression that was not valid saved the schedule before it. 513 tests on Ubuntu, 505 on
  Windows. 5 remaining; open questions unchanged.
- 2026-12-04 (5372736): The README has pictures of the panes in English and Arabic (#58),
  drawn from real windows by `ReadmeScreenshots`. Drawing them found two bugs, both fixed: the
  schedule editor squashed its fields to "..." and reopened a daily or weekly schedule as cron
  (#58), and the Arabic settings showed a network path's `\\` at its end (#59). 518 tests on
  Ubuntu, 510 on Windows. The summary said 24 done but the list has 23; corrected. 5 remaining;
  the open question on the Arabic panes narrowed to use in a visible window.
