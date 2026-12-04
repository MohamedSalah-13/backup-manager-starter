# Changelog

All notable changes to this project are recorded here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow
[Semantic Versioning](https://semver.org/). Before 1.0, a minor version may still change the API.

## [Unreleased]

### Added

- **Catching up a missed run.** `Schedule.catchUpIfMissed(true)` makes up a run missed while the
  application was closed. When the scheduler starts and the job's last successful backup is older
  than the last time the schedule was due, or there is none, the job runs a minute after start
  instead of waiting for the next due time; `catchUpIfMissed(Duration)` sets another delay. In
  `application.yml` these are `schedule.catch-up-if-missed` and `schedule.catch-up-delay`, and
  `ScheduleEditorPane` has a check box for it
  ([#16](https://github.com/MohamedSalah-13/backup-manager-starter/issues/16)).
- **A backup at shutdown.** `BackupJob.Builder.backupOnShutdown(maxWait)` asks for a backup as the
  application closes, and `BackupManager.backupOnShutdown()` takes it, waiting at most `maxWait`
  for each job; `backupOnShutdown(job, maxWait)` does the same for one job. A backup still going
  then is stopped and recorded as failed, and the call returns no later than ten seconds after
  `maxWait` even when a destination hangs after the copy is stored. A job already backing up is
  waited for instead of being backed up twice. The Spring Boot starter takes these backups as the context closes; in
  `application.yml` they are `backup-on-shutdown` and `shutdown-max-wait`
  ([#16](https://github.com/MohamedSalah-13/backup-manager-starter/issues/16)).
- The scheduler books runs against the clock given to `BackupManager.Builder.clock`, and
  `BackupEngine.run` accepts a time limit for one run.
- **The JavaFX panes in Arabic, right to left.** `FxBackupService`, `BackupHistoryPane`,
  `BackupDashboardPane` and `ScheduleEditorPane` take a `BackupMessages`, which holds their texts
  in one language and lays them out right to left for a language written that way. English and
  Arabic ship with the library; a language it does not ship is English. An application can reword
  any text, or add a language, with a `ResourceBundle` of its own. The cron expression and the
  time of day stay left to right
  ([#15](https://github.com/MohamedSalah-13/backup-manager-starter/issues/15)).
- **Progress that a user interface can translate.** Every update the library sends carries a
  `ProgressStep` and its arguments as `BackupProgress.message()`, beside the English `detail`,
  which is unchanged. `ProgressCallback`, `BackupContext` and `RestoreContext` take a
  `ProgressMessage` in new `report` methods; the ones taking text remain, for sources and
  destinations outside the library
  ([#15](https://github.com/MohamedSalah-13/backup-manager-starter/issues/15)).
- **Notifications**, in the new module `backup-manager-notify`. A `BackupNotifier` tells a
  webhook, a Telegram chat or an e-mail address when a backup fails, is stored on only some of
  its destinations, succeeds again after a failure, or when a job has had no successful backup
  for longer than its `staleAfter`, which also catches a job that stopped running. The channels
  use the JDK alone: the webhook sends the full JSON or the one text field a chat service takes,
  and mail goes over STARTTLS or TLS to a server whose certificate matches its name. Messages are
  in English or Arabic. Sending happens on a thread of its own, so a slow channel delays no
  backup, and a failed send is tried once more. The Spring Boot starter builds it from
  `backup.notifications`, and stops the application naming the dependency to add when a channel
  is configured without the module
  ([#17](https://github.com/MohamedSalah-13/backup-manager-starter/issues/17)).
- **Restore tests on a schedule.** `BackupJob.Builder.restoreTest(schedule)` tests the job's
  latest restorable backup on a schedule of its own, and keeps the result, a `RestoreTest` with
  when, whether it passed, how, how long it took and why it failed, on that backup's record
  (`BackupRecord.getRestoreTest()`) and in the catalog. `restoreTest(schedule,
  RestoreTest.Method.SCRATCH)` goes further than reading the backup through: it restores it into
  a throwaway database beside the live one, `bm_restore_test_<id>` on MySQL and MariaDB or an
  in-memory database for an H2 script backup, and drops it however the test ends; any other
  source is read through, and the result says so. A test does not hold the job, so no backup
  waits for one or is skipped. `catchUpIfMissed` works as it does for backups, from the last test
  in the catalog. `BackupManager` adds `testRestore(recordId, method, progress)`,
  `testLatestRestore(job, progress)`, `lastRestoreTest(job)` and `nextRestoreTestOf(job)`, and
  `JobStatus.lastRestoreTest()`. Listeners hear `onRestoreTested`; the notifications send
  `restore-test-failed`; the Actuator health turns `DOWN` when a job's latest test failed and the
  endpoint shows each test; the JavaFX history has a "Restore test" column. In `application.yml`
  it is `restore-test`, with the fields of `schedule` and `method: read` or `scratch`
  ([#23](https://github.com/MohamedSalah-13/backup-manager-starter/issues/23)).
- `BackupSource.scratchTarget(workDir)` and `dropScratchTarget(target)` let a source offer a
  place a restore test may really restore into. `BackupCatalog.update(id, change)` changes a
  stored record only if it is still there; the default reads then saves, and both built-in
  catalogs do it as one step, so a backup deleted by retention during its test stays deleted.
- **A standalone restore tool.** The module `backup-manager-cli` builds
  `backup-manager-cli-<version>-all.jar`, which restores a backup from its file, the manifest
  beside it and the password, on a machine that has neither the application nor its catalog.
  `inspect` says what a backup is without a password; `verify` checks the checksum and decodes
  it to the end; `extract` writes the `.sql`, `.tar`, `.db` or `.zip` inside; `restore` puts it
  back into a folder, a SQLite file, or an H2, MySQL or MariaDB database named by its JDBC URL,
  replaying an incremental backup's chain from the manifests in its folder. A target that holds
  data is refused without `--replace`. Passwords come from an environment variable or a prompt
  that does not echo, and the tool refuses them as arguments. A backup without its manifest is
  read from its name and first bytes
  ([#18](https://github.com/MohamedSalah-13/backup-manager-starter/issues/18)).
- `AesGcmEncryptor.readHeader(in)` reads how an artifact was encrypted (format, a password and
  its iteration count or a raw key, chunk size) without a key, and is empty for a file this
  library did not encrypt.
- **A settings screen for the end user.** `BackupSettingsPane`, in the JavaFX module, edits a
  job's destinations, its encryption password, its retention and its schedule, in English or in
  Arabic. It offers every destination type on the classpath, tests a destination by writing,
  reading back and deleting a small file, keeps a destination whose module is missing instead of
  dropping it, and warns before a destination that backups were stored at is renamed or removed.
  What it edits is a `BackupSettings` (in core, package `core.settings`), saved as JSON and turned
  into the job with `applyTo(BackupJob.Builder, SecretStore)`. The JSON holds no secret:
  passwords, secret keys and tokens go to a `SecretStore`, and `FileSecretStore` keeps them in a
  file only the current user can read. Changing the password keeps the old one, and turning
  encryption off keeps it too, so the backups already made still restore
  ([#19](https://github.com/MohamedSalah-13/backup-manager-starter/issues/19)).
- `DestinationType`, found with `ServiceLoader`, describes a destination's fields to a settings
  screen and makes the provider from what was entered. Core registers the local folder, and the
  S3, Google Drive and Dropbox modules register theirs. `StorageCheck.run(provider)` is the
  connection test, outside JavaFX.
- `ScheduleEditorPane.problemProperty()` says why the form describes no schedule, such as a cron
  expression not valid yet, while `getSchedule()` keeps the last one it did describe. The
  settings screen refuses Save meanwhile.
- `AesGcmEncryptor.withPasswords(password, earlier)` encrypts with a password and decrypts with it
  or any earlier one; `decryptOnly(passwords)` encrypts nothing and still reads what those
  passwords encrypted. `Encryptor.canDecrypt()`, true by default when `isEnabled()` is, is what a
  restore now asks.

### Changed

- The JavaFX panes follow the machine's language (`Locale.getDefault()`), so on an Arabic system
  they are now in Arabic. Pass `BackupMessages.forLocale(Locale.ENGLISH)` to keep them in English.
- The panes format dates, sizes and counts for their locale, with its digits, instead of
  `yyyy-MM-dd HH:mm:ss` and English units. The date, size and duration columns of the history
  sort by value; sorting the size as text put 10 KB after 2 MB.
- `BackupProgress` has a sixth component, `message`. Its five-argument constructor and its
  factories remain, but a record pattern that lists five components no longer compiles.
- `BackupManager.testRestore` no longer calls `onRestoreStarted`, `onRestoreCompleted` or
  `onRestoreFailed`: a test is not a restore, and a listener that counts restores counted tests.
  It calls `onRestoreTested` instead, and keeps its result on the backup.
- `BackupManager.JobStatus` has an eighth component, `lastRestoreTest`. Its seven-argument
  constructor remains, but a record pattern that lists seven components no longer compiles.
- Each restore works in a folder of its own, so a restore and a test of the same backup no longer
  share one.

### Fixed

- `Schedule.every(interval, initialDelay)` ignored the initial delay, so the first run came one
  interval after start. It now comes after the initial delay.
- **H2:** a restore given another target (`RestoreOptions.setTargetOverride`) ignored it and
  restored over the database the job backs up. It now restores into the H2 database the target
  names by its JDBC URL, such as `jdbc:h2:file:/data/copy`, and refuses a target that is not one.
- **H2:** testing a `NATIVE_ZIP` backup always failed, because such a backup cannot be restored
  while the database is open. A test now reads the archive through, checking every file in it.
- With two jobs or more, "All jobs" in `BackupHistoryPane` lost every other job's backups as soon
  as one job finished a run, until Refresh. `FxBackupService.refreshHistory(jobName)` reloaded
  the whole history with that job's backups alone; it now replaces only that job's, and
  `refreshHistory()` still reloads all of them.
- **Restoring an incremental or differential file backup brought back the full backup's version
  of every file changed since.** Each backup after the first in the chain was restored as one
  that may not replace existing files, so it skipped every file the full backup had just written;
  only files added after the full backup came back as last backed up, and the restore reported
  success. A later backup of a chain now replaces what an earlier one restored, so every file
  comes back in its newest version. With `RestoreOptions.setReplaceExisting(false)` a file that
  was at the target before the restore is still kept; with it on, the default, a file at the
  target that only a later backup holds is now replaced as well. A source of your own that
  produces chained backups does the same with the new `RestoreContext.replacesExisting(key)` and
  `markRestored(key)`. `isReplaceExisting()` is unchanged, true on the first backup of a chain
  only, so a database source never drops what an earlier backup restored.
- **`ScheduleEditorPane` in a window:** the time of day, the day, the interval and the cron field
  were laid out at their smallest width, so the spinners showed "..." and the cron field was a few
  pixels wide. They now get the width they ask for. A schedule made with `Schedule.dailyAt` or
  `weeklyOn` also reopened as a cron expression, `0 30 2 * * *`; it now reopens as daily or
  weekly, with its time and day.
- In Arabic, `BackupSettingsPane` showed a network share with its leading backslashes at the
  wrong end, `\\nas\backups\customers` as `nas\backups\customers\\`, in the list of destinations
  and in the hint under the folder. A path, bucket or folder now keeps the order it is written in
  inside right-to-left text. The English text is unchanged.

## [0.3.0] - 2026-12-03

**Upgrading:** the file format has not changed; 0.3.0 reads backups written by 0.2.0. But a
JDBC dump keeps the order it was written in, so a MySQL or MariaDB backup taken over JDBC by 0.2.0
or earlier, of a database with a view that calls a function or reads a view whose name sorts
after its own, still fails to restore. Take a new full backup of such a database after upgrading. Backups made by `mysqldump`
are not affected. Code that calls these directly sees two changes: `S3StorageProvider.list`
returns whole keys, `keyPrefix` included, and `FxBackupService` sends a failed backup to
`onFailure` instead of `onSuccess`.

### Added

- Tests that run a whole MySQL and MariaDB database through each dump path and back onto a
  server without it, run the S3 destination against an S3 server in Docker, run Google Drive and
  Dropbox through their real client libraries against fakes of their HTTP APIs, and run
  `FxBackupService` on a headless JavaFX toolkit
  ([#12](https://github.com/MohamedSalah-13/backup-manager-starter/issues/12)). They found every
  fix below.

### Fixed

- **MySQL and MariaDB, JDBC dump:** a view that calls a function, or reads a view whose name sorts
  after its own, made the restore fail, because views were written before the functions and in
  name order. Functions and procedures now come first, and each view after the views it reads.
- **MySQL and MariaDB, restore:** restoring onto a server without the database, such as a new
  server after the old one was lost, failed on both paths. The database is now created first,
  with `utf8mb4`. A JDBC restore under another name also failed when the original database was
  gone, and it left a pooled connection pointing at the restored database; both are fixed.
- **S3:** with a `keyPrefix` set, rebuilding the catalog from the bucket could not read the
  backups of a job whose folder had the same name as the prefix. `list` now returns whole keys,
  the form `store` returns.
- **Dropbox:** deleting a backup someone had already removed by hand failed, so retention kept
  its record for ever; it now succeeds. Errors that read "null" now say what went wrong, and a
  missing file is recognised from Dropbox's error code instead of its message text.
- **JavaFX `FxBackupService`:** a failed backup called `onSuccess`, because the engine returns a
  failed run instead of throwing; it now calls `onFailure`. A cancel left the status at
  "Cancelling…", cancelling the returned task did not stop the backup, and `running` turned false
  when the first of two overlapping operations ended. A finished backup now says "Backup
  complete" rather than "Done — Backup complete".

## [0.2.0] - 2026-12-02

**Upgrading:** backups encrypted by 0.2.0 are in encryption format 2, which 0.1.0 cannot read.
Update every machine that restores before relying on new backups. 0.2.0 reads backups written by
0.1.0.

### Changed

- **Encryption format 2.** Every chunk now carries a "last chunk" flag inside its authenticated
  data, so a file cut at a chunk boundary is rejected even when an end marker is forged, nothing
  may follow the last chunk, and an empty backup still detects a wrong password. Backups written
  by 0.1.0 (format 1) still restore
  ([#13](https://github.com/MohamedSalah-13/backup-manager-starter/issues/13)).
- New password-encrypted backups use 600,000 PBKDF2-HMAC-SHA256 iterations, OWASP's figure for
  SHA-256, instead of 210,000. The count is stored in each file, so older backups are unaffected
  ([#13](https://github.com/MohamedSalah-13/backup-manager-starter/issues/13)).

### Fixed

- On Windows, the options file that hands the database password to `mysqldump` and `mysql` kept
  the permissions of its folder, so other local users could read it while the tool ran. It now
  has an access list naming its owner alone, and the password is written only after that
  ([#14](https://github.com/MohamedSalah-13/backup-manager-starter/issues/14)).
- A database password containing `#` was cut short in that file, since `#` starts a comment
  there, and the login failed with a misleading "Access denied". Values are now quoted
  ([#14](https://github.com/MohamedSalah-13/backup-manager-starter/issues/14)).
- A corrupt iteration count in an encrypted file's header could hold a restore for hours before
  failing. Counts above 10,000,000 are now refused before any key is derived.

## [0.1.0] - 2026-12-02

The first release, published through [JitPack](https://jitpack.io/#MohamedSalah-13/backup-manager-starter).

### Added

- **Sources:** MySQL and MariaDB through `mysqldump` or pure JDBC; SQLite, H2 and Derby; files
  and folders with exclude globs. Full, incremental and differential backups.
- **Destinations:** a local folder or network share, Amazon S3 and S3-compatible services,
  Google Drive and Dropbox, several per job.
- **Pipeline:** gzip, bzip2 or zip compression; AES-256-GCM encryption in sealed chunks; a SHA-256
  checksum re-verified by downloading every stored copy.
- **Scheduling and retention:** cron, interval, daily, hourly and weekly schedules; retention by
  count, by age and grandfather-father-son, with a minimum-kept floor. `fullEvery(n)` ends an
  incremental chain every n runs so retention can prune the previous one.
- **Restore:** a specific backup or the latest, to the original target or another one, falling
  back to the next stored copy; `testRestore` decodes a backup end to end without writing.
- **Catalog rebuild:** a manifest is stored beside every backup, and
  `importFromDestinations(job)` rebuilds the catalog from a destination alone after the machine
  that held it is lost.
- **Run control:** `BackupException.Busy` refuses a second backup or restore of a busy job;
  the job `timeout` is enforced; `BackupContext.onCancel` lets a source free whatever it is
  blocked on when the run is cancelled or times out.
- **Integrations:** a Spring Boot starter (auto-configuration, `application.yml`, health
  indicator, Actuator endpoint) and JavaFX panes (dashboard, history, schedule editor).
- Two runnable examples, a JavaFX desktop application and a Spring Boot service.
- CI on Ubuntu and Windows, with the MySQL and MariaDB tests running against real servers in
  Docker.
- The Apache License 2.0.

### Fixed

These are fixes to the code as it stood on GitHub before this release.

- Retention could delete the full or incremental backup that a kept incremental backup restores
  through, leaving the kept one unrestorable
  ([#1](https://github.com/MohamedSalah-13/backup-manager-starter/issues/1)).
- A file locked by another program, or one that changed size while being read, failed the whole
  file backup. It is now skipped or padded, reported on the record, and taken again by the next
  incremental run ([#3](https://github.com/MohamedSalah-13/backup-manager-starter/issues/3)).
- **The JDBC dump of a MySQL database was empty with MySQL's own driver (Connector/J)**, and still
  reported success. Backups taken that way hold no data; take a new one
  ([#4](https://github.com/MohamedSalah-13/backup-manager-starter/issues/4)).
- The JDBC dump read each table at a different moment. It now reads them all in one consistent
  snapshot ([#4](https://github.com/MohamedSalah-13/backup-manager-starter/issues/4)).
- Restoring through MySQL's `mysql` client, backing up with MariaDB's `mysqldump`, and backing up a
  MariaDB server with MySQL 8's `mysqldump` all failed on options the installed tool did not know
  ([#5](https://github.com/MohamedSalah-13/backup-manager-starter/issues/5)).
- On Linux, `mysqldump` and `mysql` with the host `localhost` used the local socket and ignored
  the port, reaching a different server from the JDBC one, or none.
- A `mysqldump` that hung on `--version` held the backup indefinitely.
- A destination that was down made the job dump the database again on every retry, leaving several
  records and several copies
  ([#6](https://github.com/MohamedSalah-13/backup-manager-starter/issues/6)).
- Two runs of the same job could overlap, and a second call could clear the cancel of the first
  ([#7](https://github.com/MohamedSalah-13/backup-manager-starter/issues/7)).
- The job `timeout` was never enforced
  ([#8](https://github.com/MohamedSalah-13/backup-manager-starter/issues/8)).
- A Spring application failed to start when an optional module was absent from the classpath.

[Unreleased]: https://github.com/MohamedSalah-13/backup-manager-starter/compare/0.3.0...HEAD
[0.3.0]: https://github.com/MohamedSalah-13/backup-manager-starter/releases/tag/0.3.0
[0.2.0]: https://github.com/MohamedSalah-13/backup-manager-starter/releases/tag/0.2.0
[0.1.0]: https://github.com/MohamedSalah-13/backup-manager-starter/releases/tag/0.1.0
