# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A reusable backup/restore library published as a Maven dependency for other Java, JavaFX and
Spring Boot projects — not an application. The public SPI is a contract for downstream
consumers: add new implementations rather than changing existing signatures.

The user writes in Arabic; the README is Arabic, and code/identifiers are English.

## Build and test

```bash
mvn clean install
```

Building a single module standalone fails unless the parent POM is in the local repository.
Either install it once, or use `-am`:

```bash
mvn -N install
```

```bash
mvn -pl backup-manager-db-file -am test
```

Run one test class or one method:

```bash
mvn -pl backup-manager-core test -Dtest=AesGcmEncryptorTest
```

```bash
mvn -pl backup-manager-core test -Dtest=CronExpressionTest#handlesLastDayOfMonth
```

Java 21, Maven 3.9+. There is no linter configured.

CI (`.github/workflows/ci.yml`) runs `mvn -B -ntp verify` on `ubuntu-latest` and
`windows-latest` for every pull request and every push to `main`. Ubuntu is the only place the
MySQL, MariaDB and S3 tests run, in Docker; on Windows `MySqlTestServer` and
`S3StorageProviderTest` see that Docker runs Windows containers and skip them. A test that only fails on Linux (a path, a `sh` script, file
permissions) shows up there and nowhere on a Windows workstation, so read the Ubuntu job before
assuming a failure is flaky.

## Module layout and the dependency rule

```
backup-manager-core                 ← engine + SPI + local storage + settings. No heavy dependencies.
backup-manager-db-mysql             ← MySQL/MariaDB source
backup-manager-db-file              ← SQLite / H2 / Derby sources
backup-manager-storage-{s3,gdrive,dropbox}
backup-manager-notify               ← notifications: webhook, Telegram, SMTP; the JDK only
backup-manager-spring-boot-starter  ← auto-config, YAML binding, Actuator
backup-manager-javafx               ← UI panes; JavaFX is `provided` scope
backup-manager-cli                  ← standalone restore tool; a shaded `-all` jar with its drivers
```

Core depends only on SLF4J, Jackson and commons-compress. Every SDK (AWS, Google, Dropbox,
JDBC drivers) lives in its own module, and the starter declares them `<optional>true</optional>`.
The CLI is an application, not a library, so it is the one module that brings its own drivers
(SQLite, H2, MySQL) and an SLF4J binding; nothing should depend on it.
Do not add a heavy dependency to core — that is the constraint the whole layout exists to
protect.

`BackupJobFactory.requireModule(...)` in the starter turns a missing optional module into a
message naming the artifact to add. New source/destination types wired from YAML should go
through it.

## The pipeline

`BackupEngine.execute` is the spine; reading it explains most of the system.

```
source.dump → Compressor → Encryptor → DigestOutputStream → staging file
                                        → upload to every destination
                                        → verify → catalog → retention
```

Order is load-bearing:

- **Compression before encryption** — ciphertext does not compress.
- **Digest at the bottom** — it covers exactly the bytes that reach storage, which is what
  `verifyStoredCopies` re-reads and what a restore checks.
- **Staging to a local file before upload** — the checksum is known before anything is
  published, a second destination costs one more copy rather than another database dump,
  and a failed upload retries without touching the source again.

One run is one record. `maxRetries` applies per step: the dump is retried from the start only
while nothing is staged (and never for `BackupException.Configuration`); after that, only the
destinations that refused are retried, in rounds, from the same staged file
(`uploadToDestinations`). Do not put a retry loop back around the whole run: it re-dumps the
database and multiplies the records, which is issue #6.

`RestoreEngine` reverses it, and resolves incremental chains back to the anchoring full
backup (`resolveChain`).

## SPI contracts

`BackupSource` is deliberately symmetric: `dump(ctx, OutputStream)` writes a payload,
`restore(ctx, InputStream)` reads that same payload back. Compression, encryption,
checksums, fan-out and retention are the engine's job — a source only serialises its own data.

**Implementations must not close the stream they are given.** The engine owns it and has
trailers to write. `NonClosingOutputStream` guards this on the dump side, but respect the
rule anyway.

`StorageProvider` must be thread-safe (a job fans out to destinations). `BackupCatalog` must
be thread-safe. `BackupListener` exceptions are logged and swallowed by `ListenerDispatcher`
— a broken listener must never fail a backup that reached storage.

## Invariants that are easy to break

**Encryption wire format** (`AesGcmEncryptor`): magic `BMENC`, version byte, KDF id,
iteration count, salt, nonce prefix, chunk size; then chunks. Format 2 (written since 0.2.0)
frames each chunk as `last(1) | length(4) | ciphertext+tag` and seals it with header + index +
`last` as AAD; every chunk but the last holds exactly `chunkSize` bytes, the last is always
written (empty if need be), and nothing may follow it. Format 1 (0.1.0) used header + index as
AAD and ended with an unauthenticated zero-length frame; it must stay readable, and the fixtures
in `src/test/resources/crypto/` are real format 1 output that proves it. A new format gets a
new version byte and a reader beside the old ones, never a change to an existing one. The
iteration count is read from the artifact, not from config, and is bounded
(`MAX_ITERATIONS`) before any derivation, because the header is only authenticated once a key
exists.

**Restore uses the record's codec, not the job's.** `Compressors.byId(record.getCompressorId())`.
A job whose compression setting changed must still read what it wrote last month. New
codecs must be registered in `Compressors` or old artifacts become unreadable.

**A later backup of a chain replaces what an earlier one restored.** `RestoreEngine.run` makes
the first backup's `RestoreContext` and every later one with `nextLink`, which shares what the
restore wrote (`markRestored`) and leaves `isReplaceExisting()` false. That flag means drop and
recreate (H2's `DROP ALL OBJECTS`), and on a later backup it would drop the earlier ones. A source
that writes item by item decides with `replacesExisting(key)`, never `isReplaceExisting()`: true
when an earlier backup of the restore wrote the item or the restore replaces existing data, so
with `replaceExisting` off only what was at the target before the restore is kept. The file
source asked `isReplaceExisting()`, and every file changed after the full backup came back with
the full backup's content. `markRestored` keeps nothing on the last backup of the chain or when
everything is replaced anyway, so a long restore holds the set only when it has to.

**Retention combines as a union of what to keep**, so enabling another rule can only preserve
more, never fewer. Failed runs do not consume the keep quota — otherwise a week of failures
with `keepLast=7` evicts every good backup. `minimumKept` is a floor applied last.

**Retention never breaks a chain.** A policy selects by age and count and knows nothing about
`baseRecordId`, so `BackupEngine.applyRetention` passes every selection through `ChainGuard`,
which drops any record a restorable survivor still restores through. Keep the guard in the
engine, not in a policy: it has to hold for a custom `RetentionPolicy` too. `fullEvery(n)` is
what ends a chain so the previous one can be pruned as a whole; without it an incremental job
never deletes anything.

**Every artifact has a manifest beside it** (`<artifact>.manifest.json`, see `BackupManifest`),
written by `BackupEngine.publishManifests` after verification and removed with the artifact. It
is what lets `CatalogRebuilder` rebuild the catalog from a destination alone. Two things it
depends on: `StorageProvider.list` must report a path whose last segment is the stored file's
real name and which `fetch`, `exists` and `delete` accept, the same form `store` returns (on S3
the whole key, `keyPrefix` included: a key with the prefix stripped was taken for one that still
had it whenever the job's folder had the prefix's name, `erp/erp/...`); and a rebuild always
rewrites a record's location to where the copy was actually found, because the path a manifest
recorded can be stale (a local destination stores absolute paths). The envelope has a
`formatVersion`; bump it only when an older reader would misread the file.

**A destination answers "not there" the same way everywhere.** `fetch` of a missing artifact
throws `FileNotFoundException`, `exists` returns false only when the artifact is missing and
throws on any other error, and `delete` of something already gone succeeds: retention deletes
copies someone may have removed by hand, and a provider that throws there keeps that record for
ever (Dropbox did). Read "not found" from the SDK's typed error (Dropbox's `LookupError`), never
from the message text.

**An unreadable file never fails a file backup** (`FileSystemBackupSource.archiveFile`). A TAR
header states the size before the content, so the first block is read *before* the header is
written: a file that cannot be opened or read is skipped cleanly instead of being archived as
zeros that a restore would write over the real file. After the header, a short read is padded
with zeros and reported. Only reads are guarded; a failure to write the archive must still fail
the run. Skipped and incomplete names go on the record as attributes, and the next chained run
takes them again by name, because their old modification time would otherwise hide them for
ever.

**The JDBC dump of MySQL is one transaction** (`MySqlJdbcDumper.dump`): `REPEATABLE READ`,
opened `WITH CONSISTENT SNAPSHOT` before the table list is taken, so every table is read as of
the same moment while the application keeps writing. Never run a statement inside it that
commits implicitly (any DDL, `LOCK TABLES`). The connection may be borrowed from the
application's pool, so autocommit and the isolation level are put back in a `finally`. Tables
are listed from `information_schema.TABLES`, not `DatabaseMetaData.getTables`: drivers disagree
on table type names (Connector/J has no `"BASE TABLE"`), and an unknown type matches nothing,
which once made this dump empty and successful. The script's order is what a restore can
replay: tables with their rows, then routines, then views (`inDependencyOrder`, each after the
views it reads), then triggers, so loading the rows fires no trigger. The server checks what a
view refers to when the view is created, but not a routine's body.

**A MySQL restore must not need the database it restores into.** After a lost server it is
gone, so `MySqlBackupSource.restore` creates it when `information_schema.SCHEMATA` lacks it, and
the JDBC path connects through `MySqlConfig.openServerConnection()`, whose URL names no database,
then `setCatalog`s the target. The connection may be the application's pooled one, so its
catalog is put back in `finally`; on a connection opened with no database `getCatalog()` is
blank, and `setCatalog("")` fails.

**The native command lines are built for the installed vendor** (`MySqlToolVersion`, read from
`--version`). MySQL's and MariaDB's `mysqldump` and `mysql` share names, not options, and either
refuses to start on an option it does not know. So every option in
`MySqlBackupSource.dumpCommand` and `restoreCommand` must exist in both, or be guarded by the
tool version: `--set-gtid-purged` and `--column-statistics` are MySQL-only,
`--abort-source-on-error` is MariaDB-only and is not needed (a client reading stdin stops at the
first error unless `--force`), and `ssl-mode` in the options file is MySQL-only. Under `AUTO`, a
`mysqldump` that fails falls back to the JDBC dump only while it has written nothing: the
output stream is the compression and encryption pipeline and cannot be rewound.

**A job does one thing at a time.** `BackupManager.claim` puts an `Activity` in `active` for
every backup and restore, and a second claim throws `BackupException.Busy`. The cancel flag lives
in the activity, so each run has its own: never share a flag between runs (the old
`computeIfAbsent` map let a refused run clear the cancel of the running one). The async methods
claim before submitting, and `submit` releases on every path, including a rejected submission
and a future cancelled while still queued: `CompletableFuture` then never runs the task, so the
task's own `finally` cannot be the only release. An `AtomicBoolean` decides whether the worker or
the canceller got there first; a cancel after the start sets the run's cancel flag instead.

**The timeout and cancel are enforced by `RunWatchdog`**, one poller thread for all runs. Past the
deadline it sets the cancel flag; once cancelled it runs the context's `onCancel` actions (the
JDBC dump aborts its connection, `ProcessRunner` kills the process tree); after 5 more seconds it
interrupts the worker, but only inside `enterGuarded`/`exitGuarded` (dump, upload, verify), and
`exitGuarded` clears that interrupt so it never leaks into a pooled thread's next task. An
`InterruptedException` is re-asserted only when the run was not cancelled. `disarm()` after
verification: a run whose copies are stored must not be failed by its deadline.

`ProcessRunner` enforces its own `timeout` the same way: a watcher thread kills the process tree
at the deadline or on cancel. A timed `waitFor` alone is not enough, because stdout is read to
the end first, and a tool that hangs while holding its output open (a `--version` probe, a dump
waiting on a lock) never reaches it.

**A missed run is caught up from the catalog, and only when a job is first booked.**
`BackupScheduler.scheduleNext(entry, first)` checks `Schedule.catchUpIfMissed` at `start()` and
when a job is scheduled while running, never after a run. "Missed" is
`schedule.nextRun(lastSuccess.startedAt) <= now`, with the last success read through the lookup
`BackupManager` passes (`catalog.findLatestSuccessful`), never the scheduler's in-memory
`lastRun`, which a restart empties. No success at all counts as missed. The earlier of the
catch-up and the regular next run is booked, so a catch-up never adds a second run, and a lookup
that throws books the regular run. The first run of a fixed interval waits `firstDelay()`.

**`backupOnShutdown` is bounded twice.** The wait goes into `BackupEngine.run(..., runLimit)` and
`RunWatchdog` applies the shorter of it and the job's timeout, so a shutdown backup is stopped the
way an overrunning one is and its message says which limit it hit. But the watchdog is disarmed
after verification, so publishing the manifests and retention have no deadline: the run therefore
goes on a daemon thread of its own, and the call waits for it at most `maxWait` plus
`SHUTDOWN_STOP_GRACE` (10 s), then returns empty and leaves it. Do not move the run back onto the
calling thread. A job that is busy is not backed up again: the call waits on the running
`Activity`'s `done` future, completed in `release`, and never cancels a run that is not its own.
The Spring starter calls `backupOnShutdown()` on `ContextClosedEvent`, but only for its own
context: a child context, such as Actuator's on a management port, publishes its closing to the
parent too.

**`backupNow` returns a failed run instead of throwing**, as a record with status `FAILED` or
`CANCELLED`. A caller that only looks at whether the call returned reports every failure as a
success; `FxBackupService` did. It reads the record's status, and each of its operations is an
`Operation` that ends once (`inFlight`, then `running`), when `call` returns or, if the thread
never reached `call`, on the cancel itself.

**A notification never holds up a backup.** `BackupNotifier` sends on one daemon thread of its
own, so a channel that hangs delays the next notification, never a run, and a failed send is
tried once more after `retryDelay`. `recovered` compares a success with the run before it, and
that is read from the catalog in `onStarted`, not `onCompleted`: the engine applies retention
before it calls `onCompleted`, and retention deletes failed runs older than the oldest good one
it keeps, so with `keepLast(1)` the failure is already gone. `stale` has no event to hang on, a
job that stopped running fires nothing, so a timer reads `manager.latest(job)` and reports a job
once for each last run. The notifier is not a `BackupListener` itself: the starter collects every
`BackupListener` bean into the `BackupManager` the notifier needs, which would be a cycle, so
`start()` adds an inner one. No channel puts a secret in a log or an error: the webhook names
only its scheme and host, Telegram strips the token, and SMTP never repeats the password. Mail
refuses a server that does not offer the STARTTLS it was asked for, and checks the certificate's
host name.

**The restore tool needs only the files** (`backup-manager-cli`). It reads the record from the
manifest beside the backup and restores through the library's own `RestoreEngine`, over an
`InMemoryCatalog` holding the chain (found by `baseRecordId` among the manifests in the same
folder) and a `LocalStorageProvider` on that folder, so a fix to restoring reaches the tool too.
Without a manifest, the codec comes from the name, and a codec's suffix counts only after another
extension (`orders.zip` is an H2 archive stored as it is, `orders.sql.zip` a zipped script); the
encryption comes from `AesGcmEncryptor.readHeader`, which needs no key. A secret is never an
argument: `Arguments` refuses `--password` and the like, and `Secrets` reads an environment
variable or a prompt that does not echo. A target that already holds data is refused without
`--replace`. A new source type needs a case in `RestoreTarget`, or the tool cannot restore it.

**A restore test is not a restore** (`RestoreEngine.test`, `BackupManager.testAndRecord`). It
fires `onRestoreTested` alone, never the `onRestore*` events, and it does not `claim` the job: it
changes none of the job's data, and a weekly test must not make the nightly backup refuse to run.
Its result goes on the tested record through `BackupCatalog.update`, which changes a record only
while it exists. Retention may delete that record during the test, and a `save` would bring it
back, so a result for a deleted record is returned but neither kept nor announced. `SCRATCH`
restores into what `BackupSource.scratchTarget` names and calls `dropScratchTarget` in a
`finally`. A source may name a target only if its `restore` honours `targetOverride`: one that
ignores it restores the test over the live data, as H2 did before #23. A source with no target is
read through, and the result says `READ`, not `SCRATCH`. MySQL's scratch databases are
`bm_restore_test_` and twelve hex digits, and `dropScratchTarget` refuses any other name. The
tests are booked by a second `BackupScheduler` over `BackupJob::getRestoreTestSchedule`, and its
catch-up reads the last test from the catalog (`lastRestoreTest`), not the last backup. Every
restore and test works in a folder of its own (`createTempDirectory`), because the two can run on
the same backup at once.

**Partial success is not failure.** One unreachable destination yields `PARTIAL` and keeps the
copies that succeeded; only `requireAllDestinations(true)` escalates to `FAILED`.

**Progress names its step; the panes word it.** Every `report` made by the library's own modules
passes a `ProgressStep` (`ProgressStep.X.with(args)`), never bare text: the English `detail` is
derived from it and stays what it always was, and `BackupMessages` words it in the pane's
language. A new step needs its English pattern in the enum and a `progress.<NAME>` line in
`messages.properties` (equal to that pattern) and in `messages_ar.properties`; `BackupMessagesTest`
fails otherwise, and `ProgressMessageTest` fails on a plain-text report during a backup or a
restore. A number of bytes goes in as `ProgressMessage.size(bytes)`, so the reader's units and
digits format it. The `report` methods that take text stay, for sources outside the library.

**No text in a pane is a literal.** It is a key in `messages.properties`, with the same key and
the same arguments in `messages_ar.properties`, both `MessageFormat` patterns (a single quote is
written twice). A pane takes its direction from its `BackupMessages` (`orient`), and whatever is
written left to right in any language (the cron field, hours then minutes) sets `LEFT_TO_RIGHT`
itself: in a right-to-left field `0 30 2` shows as `2 30 0`. A value written left to right
inside a text (a path in a destination's row) goes through `BackupMessages.leftToRight`, and one
in an Arabic pattern is written between two `U+200E` escapes: otherwise the `\\` that starts a
network share is drawn at its end. Use that mark (LRM), not the isolates (U+2066 to U+2069) or the
embeddings (U+202A to U+202C): JavaFX 21 orders them all right, but draws those as boxes in fonts
such as Tahoma and Times New Roman. JavaFX words its own OK and Cancel
only in the languages it ships, which Arabic is not, so a dialog gets the library's `ButtonType`s.
`getBundle` falls back to the machine's language before the base bundle, so `libraryBundle`
re-reads the base one when that happens: English asked for on an Arabic machine is English. A
history column holds the value (`Instant`, `Long`, `Duration`) and formats it in its cell, so it
sorts by value.

**Secrets never go on a command line.** `ProcessRunner.writeSecureOptionsFile` exists because
`--password=` is visible to every user via the process list. It creates the file (failing if it
exists), restricts it, and only then writes it. On Windows the restriction is an ACL with the
owner as its only entry: `File.setReadable` does nothing there, and a work folder under
`C:\ProgramData` lets every local user read what it inherits. Option values are written through
`MySqlBackupSource.optionValue`, double-quoted with `\`, `"` and control characters escaped,
because an unquoted `#` starts a comment.

**Settings hold no secret, and a password is added, never replaced** (`core.settings`).
`BackupSettings` is the JSON a settings screen saves. The encryption password and every field a
`DestinationType` marks `SECRET` go to a `SecretStore`, keyed `<settingsId>/encryption/password`
and `<settingsId>/destinations/<destinationId>/<field>`, never into the JSON. `changePassword`
copies the current password to the next free `password.N` before it writes the new one, and
`createEncryptor` hands them all to `AesGcmEncryptor.withPasswords`, which tries each on the first
chunk; with encryption off and a password kept it is `decryptOnly`, whose `isEnabled()` is false
and `canDecrypt()` true. A restore asks `canDecrypt()`, never `isEnabled()`: a job that stopped
encrypting, or changed its password, must still read what it wrote last month. `FileSecretStore`
creates a temporary file, restricts it to its owner (`ProcessRunner.restrictToOwner`), and only
then writes it and moves it over the old one. `BackupSettingsPane` writes secrets only on Save.

**A destination type is found, not named** (`DestinationTypes`): `ServiceLoader` over the context
class loader, then the library's own, so a module that is missing is a type that is absent, not
an error. A saved destination of an absent type is kept as it is and named with `moduleOf`, never
dropped, or the next Save would lose it. A storage module registers its type in
`META-INF/services/io.github.mohamedsalah13.backupmanager.core.settings.DestinationType`. A backup
is fetched from the destination of the name its location records (`RestoreEngine.downloadArtifact`),
so renaming or removing a destination strands the backups stored there: the pane warns before
Save (`settings.destinations.left`), retention leaves their copies in place, and the CLI still
restores them. `StorageCheck.run` is the connection test, and never throws: it reports the step
that failed and deletes its test file whatever happened.

## Optional modules must stay optional

`BackupJobFactory` must never name a type from an optional module in its own code. Spring
introspects every bean class with `getDeclaredMethods()`, the JVM resolves the types a class
names while doing so, and this happens long before any guard inside a method body can run —
so one direct reference to `MySqlConfig` stops the entire application context from starting
for anyone who omits `backup-manager-db-mysql`. Each optional integration therefore lives in
a nested support class (`BackupJobFactory.MySqlSupport` and friends), loaded on first actual
use. `OptionalModuleAbsenceTest` enforces this by scanning the outer class file's constant
pool; classloader-based versions of that test were vacuous and the test comments explain why.

The notifications follow the same rule another way: `BackupNotificationAutoConfiguration` is
conditional on the notifier's class *by name*, and `BackupNotificationModuleGuard`, conditional
on its absence, plays `requireModule`'s part when `backup.notifications` names a channel.

Related: `enabled: false` on a properties job means the job is *not created at all*, so a
cloud job can sit in the file until its credentials exist without dragging the SDK onto the
classpath. A job that should exist but never fire on its own is enabled with no schedule.

## Test conventions

Artifact names use whole-second timestamps (`FileNames.TIMESTAMP`), so tests that create
several backups for one job sleep ~1100 ms between them to avoid name collisions.

`FileDatabaseBackupTest` drives real SQLite and H2 databases, not mocks. Prefer that over
mocking when adding a source — the failures worth catching are in the actual engine behaviour.

The JavaFX tests run on Monocle's headless platform (`openjfx-monocle`, switched on by the
surefire `systemPropertyVariables` in the module's POM), so they need no screen and run in CI.
`FxBackupServiceTest` records every property change made off the FX thread and fails on any. A
test that reads a pane's text passes `FxBackupServiceTest.ENGLISH`, so it passes on a machine in
any language; `ArabicPanesTest` reads the Arabic ones. The
desktop example keeps its whole backup configuration in `DemoBackupSetup`, outside the
`Application` class, so a headless test can run it — worth copying for any UI code that
configures the library.

The README's pictures (`docs/screenshots/en` and `ar`) are drawn by `ReadmeScreenshots` in the
desktop example, from real windows shown off the screen, so it needs a desktop and runs only
with `-Dscreenshots=true`; run it again when a pane changes. A pane laid out in a `Scene` alone,
with `applyCss()` and `layout()`, is laid out as a window lays it out: `ScheduleEditorPaneTest`
checks every control's width that way.

The cloud destinations are tested through their real SDKs. S3 runs against S3Mock
(`adobe/s3mock`, pinned) in Docker, or a service named by `-Dbackup.test.s3=http://host:port`
with `.user` and `.password`; MinIO's images can no longer be pulled without an account.
Dropbox runs against `FakeDropbox`, an `HttpRequestor` handed to `DbxRequestConfig`, and Google
Drive against `FakeDrive`, a `MockHttpTransport`. The fakes answer the HTTP calls the SDK makes,
so they check what the provider sends (paths, chunk sizes, query escaping) and can fail a given
call (`failNext`); they follow the services' documentation, so a change on Dropbox's or
Google's side does not show up here.

The mail channel is tested against `FakeSmtpServer`, which speaks enough SMTP to take a message
over STARTTLS or implicit TLS and records what it was sent. `TestTls` makes its certificate with
`keytool` when the tests run, for `localhost` only, so the repository holds no key and connecting
to `127.0.0.1` shows that a name mismatch is refused. `BackupNotifierTest` drives a real engine
with a `MutableClock`; `awaitQueued()` and `checkStaleness()` run the notifier's work at once.

Spring tests use `ApplicationContextRunner`, not `@SpringBootTest`.

`RestoreTestTest` drives restore tests through a real engine: `ScratchFiles` is a source with a
scratch target that records what it created and dropped, and `HoldingDisk` holds a test inside
its download so a backup, or a deletion, can happen meanwhile.

`BackupCliTest` runs the tool in the test's own JVM (`new BackupCli(env, prompt, out,
err).run(args)`) on backups a real `BackupManager` wrote, in a folder with no catalog. Its MySQL
test takes `MySqlTestServer` from db-mysql's test-jar, which is why that class and its `Server`
are public.

`BackupSchedulerTest` books runs against a fixed `Clock` and reads them back with `nextRunOf`,
so a booking is checked exactly without waiting for it to fire.

`BackupRunControlTest` covers retries, the per-job lock and the timeout with a `ControlledSource`
that can be held inside a dump or a restore (`holdDumps`, `awaitDump`, `releaseDumps`) or made to
block deaf to interrupts until its cancel action runs. It carries `@Timeout(60)`, because a
regression here shows up as a hang, not a failure.

The MySQL tests that need a real server get it from `MySqlTestServer`: the one named by
`-Dbackup.test.mysql=host:port` (with `.user` and `.password`, default `root` and empty), else a
Testcontainers MySQL when Docker is running, else the tests are skipped. `backup.test.mariadb`
and `requireMariaDb()` do the same for MariaDB; `MariaDb*Test` subclass the MySQL test classes
and override `findServer()`, so a test added to the parent runs against both servers. Each test
creates and drops its own `bm_test_*` databases. `MySqlToolFallbackTest` stands in for a broken
`mysqldump` with a generated script (`.cmd` on Windows, `sh` elsewhere). To put a write at an exact point of a dump, hook the
`ProgressCallback`: the dumper reports each table before it reads it, on the worker thread.
`MySqlRoundTripTest` takes a whole database (a trigger, a procedure, a function, views on views,
Arabic text, every byte value) out through each path and, with the source dropped, back in; a
schema object the dump writes in an order the server refuses shows up there.

The settings tests register a destination type with a secret through
`src/test/resources/META-INF/services`, as a storage module does: `VaultDestinationType` in core
and `TestVaultType` in the JavaFX module. `BackupSettingsPaneTest` drives the pane through its
node ids (`settings-*`); a `TabPane` or a `ScrollPane` has no children until its skin exists, so
its `nodes` walks `Tab.getContent()` and `ScrollPane.getContent()` instead.

`examples/` is in the reactor on purpose, so the samples cannot drift from the API. Both
examples run with no external setup; see `examples/README.md`.

## Coordinates

`groupId` is `io.github.mohamedsalah13`; Java packages mirror it under
`io.github.mohamedsalah13.backupmanager.*`. Keep the two in step if either ever changes.

Releases go out through JitPack, which builds a git tag on first request (`jitpack.yml`) and
serves each module as `com.github.MohamedSalah-13.backup-manager-starter:<artifactId>:<tag>`.
Tags carry no `v` (`0.1.0`), because JitPack uses the tag as the version. A release is: set the
version in every `pom.xml`, add its section to `CHANGELOG.md` and the README coordinates, merge,
tag the merge commit, publish a GitHub Release, then move `main` to the next `-SNAPSHOT`. Every
module gets a `-sources.jar` from the parent POM.

Publishing to Maven Central under an `io.github.*` namespace requires proving control of the
matching GitHub account. The account is `MohamedSalah-13`, and the groupId drops the hyphen
because Java package names cannot contain one — expect to resolve that with Sonatype during
namespace verification, or switch to an owned domain instead.
