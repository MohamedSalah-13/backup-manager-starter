# Backup Manager

A pluggable backup and restore library for Java, JavaFX and Spring Boot applications.

![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.4-6DB33F?logo=springboot&logoColor=white)
![JavaFX](https://img.shields.io/badge/JavaFX-21-2E7DAF?logo=java&logoColor=white)
![Maven](https://img.shields.io/badge/Maven-3.9+-C71A36?logo=apachemaven&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL_·_MariaDB-backup-4479A1?logo=mysql&logoColor=white)
[![CI](https://github.com/MohamedSalah-13/backup-manager-starter/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/MohamedSalah-13/backup-manager-starter/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/License-Apache_2.0-D22128?logo=apache&logoColor=white)](LICENSE)
[![JitPack](https://jitpack.io/v/MohamedSalah-13/backup-manager-starter.svg)](https://jitpack.io/#MohamedSalah-13/backup-manager-starter)

**English** | [العربية](README.ar.md)

<img src="docs/screenshots/en/02-history.png" alt="The backup history pane: each backup with its status, size, destinations and restore test" width="800">

## About

Backup Manager puts everything an application needs for backups in one dependency: sources,
compression, encryption, scheduling, retention, verification, restore, and ready-made JavaFX
screens.

It is built for applications that have to back themselves up — a desktop program installed on a
customer's machine, or a Spring Boot service — rather than for servers managed by an
administrator with cron and shell scripts. The core runs in any plain Java application without
Spring; with Spring Boot it is configured entirely from `application.yml`.

> **Status:** `0.3.0`. The API may still change before 1.0. Read
> [Known limitations](#known-limitations) before relying on it for real data.

## Features

**Sources**
- MySQL / MariaDB through `mysqldump`, or through pure JDBC when no client tools are installed
- SQLite (consistent snapshot with `VACUUM INTO`), H2 and Derby
- Files and folders, with exclude globs and full, incremental and differential backups

**Destinations**
- Local folder or network share
- Amazon S3 and S3-compatible services (MinIO, R2, B2), with multipart upload
- Google Drive and Dropbox
- Several destinations per job; one failing destination gives `PARTIAL`, not `FAILED`

**Pipeline**
- Compression: gzip, bzip2, zip, or none
- Encryption: AES-256-GCM in independently sealed chunks, from a password or a raw key
- SHA-256 checksum of the stored bytes, re-verified by downloading every stored copy
- Retries, cooperative cancellation, progress callbacks and listeners

**Scheduling and retention**
- Cron expressions, fixed interval, daily, hourly and weekly schedules, with a pinned time zone
- A run missed while the application was closed is made up soon after it starts again, and a
  last backup can be taken as it closes, with a limit on how long closing waits for it
- Retention by count, by age, grandfather-father-son (daily / weekly / monthly / yearly), and a
  minimum-kept floor

**Restore**
- Restore a specific backup or the latest one, to the original target or a different one
- Falls back to the next stored copy when one destination is unreachable
- Restore tests on a schedule of their own: the latest backup is read through, or restored into
  a throwaway database (MySQL, MariaDB, H2) that is dropped afterwards, and the result is kept on
  the backup
- The catalog can be rebuilt from a destination alone, after the machine that held it is lost
- A standalone tool, `backup-manager-cli`, inspects, verifies, extracts or restores a backup from
  its file and its password alone, on a machine with neither the application nor its catalog

**Notifications**
- Told when a backup fails, is stored only in part, works again after failing, has not
  succeeded for longer than it should, including a job that has stopped running at all, or did
  not restore when it was tested
- Through a webhook (full JSON, or the one text field Slack, Discord or Google Chat expect), a
  Telegram bot, or SMTP mail over STARTTLS or TLS, with nothing but the JDK; in English or Arabic

**Integrations**
- Spring Boot starter: auto-configuration, YAML binding, health indicator and Actuator endpoint
- JavaFX: dashboard, history and schedule-editor panes, plus bindable progress properties, in
  English or in Arabic laid out right to left
- A settings screen the end user fills in: destinations with a connection test, the password,
  retention and the schedule, saved without a secret in the file

## What's New

Older releases, and the full list, are in [CHANGELOG.md](CHANGELOG.md).

### Coming in 0.4.0 (on `main`, not released yet)

> **Upgrading:** the JavaFX panes now follow the machine's language, so on an Arabic system they
> are in Arabic; pass `BackupMessages.forLocale(Locale.ENGLISH)` to keep them in English. Code
> that takes `BackupProgress` or `BackupManager.JobStatus` apart with a record pattern has one
> more component to list.

**New**
- A settings screen for the end user, `BackupSettingsPane`: destinations with a connection test,
  the password, retention and the schedule, saved as a JSON file that holds no secret. A new
  password keeps the old one, so the backups already made still restore.
- A standalone restore tool, `backup-manager-cli`: inspect, verify, extract or restore a backup
  from its file and its password alone, on a machine with neither the application nor its
  catalog.
- Restore tests on a schedule of their own: the latest backup is read through, or restored into
  a throwaway database that is dropped afterwards, and the result shows in Actuator, the JavaFX
  history and the notifications.
- Notifications, in the new `backup-manager-notify` module: a webhook (Slack, Discord, Google
  Chat), a Telegram bot or SMTP mail, when a backup fails, is stored only in part, works again,
  or has not succeeded for too long.
- The JavaFX panes in Arabic, laid out right to left, with dates, sizes and digits for the
  locale.
- For desktop applications: a run missed while the application was closed is made up when it
  starts, and a last backup can be taken as it closes.

**Fixed**
- Restoring an incremental or differential file backup brings back the newest version of every
  file, not the full backup's.
- H2: a restore into another target no longer restores over the live database.
- JavaFX: "All jobs" in the history no longer loses the other jobs' backups when one job runs.
- JavaFX: the schedule editor's time, day and cron fields are no longer squashed in a window, and
  a daily or weekly schedule reopens as daily or weekly, not as a cron expression.
- `Schedule.every(interval, initialDelay)` now waits the initial delay before the first run.

### 0.3.0

> **Upgrading:** 0.3.0 reads backups written by 0.2.0. A MySQL or MariaDB backup taken over JDBC
> by an earlier version, of a database with a view that calls a function or reads a view whose
> name sorts after its own, still fails to restore: take a new full backup of such a database
> after upgrading.

**New**
- Integration tests for MySQL and MariaDB, S3, Google Drive, Dropbox and the JavaFX service:
  277 tests in all.

**Fixed**
- MySQL and MariaDB: a database with a view that calls a function, or a view on another view,
  now restores from a JDBC dump.
- MySQL and MariaDB: a restore onto a server that no longer has the database creates it instead
  of failing.
- S3: with a `keyPrefix`, rebuilding the catalog from the bucket failed for a job whose folder
  had the prefix's name.
- Dropbox: a backup someone removed by hand no longer blocks retention.
- JavaFX: a failed backup reaches `onFailure`, not `onSuccess`; cancelling the returned task
  stops the backup; `running` stays true until the last operation ends.

## Screenshots

The library's own JavaFX panes, over the jobs of the [desktop example](examples/desktop-javafx).
[`ReadmeScreenshots`](examples/desktop-javafx/src/test/java/io/github/mohamedsalah13/backupmanager/examples/desktop/ReadmeScreenshots.java)
draws them in English and in Arabic; run it again when a pane changes (the command is in its
comment).

| Overview: each job's last and next run | Settings: where the copies go |
|:---:|:---:|
| <img src="docs/screenshots/en/01-overview.png" alt="The overview pane: each job's last run, result, next run and number of backups" width="400"> | <img src="docs/screenshots/en/03-settings.png" alt="The settings screen's destinations tab: a local folder and a network share" width="400"> |
| **Settings: when it runs, with the next runs** | **The history in Arabic, right to left** |
| <img src="docs/screenshots/en/04-schedule.png" alt="The settings screen's schedule tab: daily at 2:30, with the next five runs" width="400"> | <img src="docs/screenshots/ar/02-history.png" alt="The backup history pane in Arabic, laid out right to left" width="400"> |

## Tech Stack

| Area | Technology |
|---|---|
| Language and build | Java 21, Maven 3.9+ |
| Core | SLF4J 2.0, Jackson 2.18, Apache Commons Compress 1.27 |
| Spring | Spring Boot 3.4 (auto-configuration, Actuator) |
| Desktop UI | JavaFX 21 (`provided` scope) |
| Cloud storage | AWS SDK for Java 2.29, Google Drive API v3, Dropbox SDK 7.0 |
| Tests | JUnit 5.11, AssertJ 3.26 |

### Modules

| Module | Purpose | Heavy dependencies |
|---|---|---|
| `backup-manager-core` | Engine, pipeline, encryption, scheduling, retention, local storage | None (SLF4J + Jackson + commons-compress) |
| `backup-manager-db-mysql` | MySQL / MariaDB through `mysqldump` or JDBC | Optional |
| `backup-manager-db-file` | SQLite / H2 / Derby | Optional |
| `backup-manager-storage-s3` | S3 and compatible services | AWS SDK |
| `backup-manager-storage-gdrive` | Google Drive | Google API Client |
| `backup-manager-storage-dropbox` | Dropbox | Dropbox SDK |
| `backup-manager-notify` | Notifications: webhook, Telegram, SMTP mail | None (the JDK) |
| `backup-manager-spring-boot-starter` | Auto-configuration + `application.yml` + Actuator | Spring Boot |
| `backup-manager-javafx` | Ready-made screens | JavaFX (`provided`) |
| `backup-manager-cli` | Standalone restore tool, run with `java -jar` | The SQLite, H2 and MySQL drivers, inside its `-all` jar |

Take the core, add what you need. Nothing else is forced on you.

## Getting Started

### Requirements

- JDK 21
- Maven 3.9 or newer

### Add the dependency

Releases are served by [JitPack](https://jitpack.io/#MohamedSalah-13/backup-manager-starter), which
builds each one from its git tag. Add its repository:

```xml
<repositories>
    <repository>
        <id>jitpack.io</id>
        <url>https://jitpack.io</url>
    </repository>
</repositories>
```

Then the core:

```xml
<dependency>
    <groupId>com.github.MohamedSalah-13.backup-manager-starter</groupId>
    <artifactId>backup-manager-core</artifactId>
    <version>0.3.0</version>
</dependency>
```

Then the modules your project needs:

```xml
<dependency>
    <groupId>com.github.MohamedSalah-13.backup-manager-starter</groupId>
    <artifactId>backup-manager-db-mysql</artifactId>
    <version>0.3.0</version>
</dependency>
<dependency>
    <groupId>com.github.MohamedSalah-13.backup-manager-starter</groupId>
    <artifactId>backup-manager-javafx</artifactId>
    <version>0.3.0</version>
</dependency>
```

With Gradle:

```kotlin
repositories {
    maven("https://jitpack.io")
}
dependencies {
    implementation("com.github.MohamedSalah-13.backup-manager-starter:backup-manager-core:0.3.0")
}
```

JitPack builds a version the first time anyone asks for it, so the first download of a new release
can take a few minutes. The library is not on Maven Central yet.

### Build from source

```bash
mvn clean install
```

This installs the modules in your local Maven repository under their own groupId,
`io.github.mohamedsalah13`, at the version in `pom.xml`.

### Run the examples

Two ready-to-run projects with no external setup. Details are in
[examples/README.md](examples/README.md) (Arabic).

After `mvn clean install`, run either one **from inside its own folder**. The command fails from
the root with `-pl`; the examples README explains why.

JavaFX desktop application (SQLite + ready-made screens + restore):

```bash
cd examples/desktop-javafx && mvn javafx:run
```

Spring Boot service configured entirely from `application.yml`:

```bash
cd examples/spring-boot-service && mvn spring-boot:run
```

### Use it in a plain Java / JavaFX application

```java
BackupManager manager = BackupManager.builder()
        .storageRoot(Path.of("C:/ProgramData/MyApp/backups"))
        .job(BackupJob.builder("main-db")
                .source(new MySqlBackupSource(
                        MySqlConfig.of("localhost", 3306, "sales", "backup_user", password)))
                .destination(new LocalStorageProvider("disk", Path.of("D:/backups")))
                .destination(LocalStorageProvider.networkShare("nas", "\\\\nas\\backups"))
                .compressor(new GzipCompressor())
                .encryptWithPassword(encryptionPassword)
                .schedule(Schedule.dailyAt(2, 30).catchUpIfMissed(true))
                .restoreTest(Schedule.weeklyOn(DayOfWeek.SUNDAY, 4, 0), RestoreTest.Method.SCRATCH)
                .backupOnShutdown(Duration.ofSeconds(30))
                .retention(RetentionRule.gfs(7, 4, 12, 0))
                .build())
        .build();

manager.start();                                      // starts the scheduler
BackupRecord record = manager.backupNow("main-db");   // run now
manager.restore(record.getId());                      // restore
```

Close it when the application shuts down, after the backup the job asks for at shutdown:

```java
manager.backupOnShutdown();
manager.close();
```

### JavaFX screens

```java
FxBackupService service = new FxBackupService(manager);

TabPane tabs = new TabPane(
        new Tab("Overview", new BackupDashboardPane(manager)),
        new Tab("History", new BackupHistoryPane(service)),
        new Tab("Schedule", new ScheduleEditorPane(job.getSchedule())));
```

`FxBackupService` publishes everything through `Platform.runLater`, so properties bind directly:

```java
progressBar.progressProperty().bind(service.progressProperty());
statusLabel.textProperty().bind(service.statusMessageProperty());
runButton.disableProperty().bind(service.runningProperty());
```

`backup(job, type, onSuccess, onFailure)` calls `onSuccess` with a backup that can be restored
and `onFailure` with the reason one failed, including a run the engine recorded as failed. A
cancelled backup calls neither. Cancelling the task it returns cancels the job, which stops at
its next checkpoint, and `running` stays true until the last operation the service started has
ended.

`ScheduleEditorPane` shows the **next five actual run times** while you edit — the quickest way
to catch a wrong cron expression before a month of missing backups does. Its check box turns the
catch-up of a missed run, described next, on or off.

The panes are in the machine's language: English, or Arabic laid out right to left. Choose one
with `BackupMessages` and give the same one to the dashboard and the schedule editor; the history
pane takes it from the service:

```java
BackupMessages arabic = BackupMessages.forLocale(Locale.forLanguageTag("ar"));
FxBackupService service = new FxBackupService(manager, arabic);

new BackupDashboardPane(manager, arabic);
new BackupHistoryPane(service);
new ScheduleEditorPane(job.getSchedule(), arabic);
```

Dates, sizes and counts follow the locale too, digits included: Arabic gets Arabic-Indic digits
(١٢٣), and `ar-u-nu-latn` keeps Western ones. A language the library does not ship falls back to
English, not to the machine's language. The cron expression and the time of day stay left to
right, as they are written. To reword a text, or add a language, pass a bundle of your own; a key
it lacks comes from the library's
[messages.properties](backup-manager-javafx/src/main/resources/io/github/mohamedsalah13/backupmanager/fx/messages.properties):

```java
BackupMessages.forLocale(Locale.FRENCH, ResourceBundle.getBundle("myapp.backup", Locale.FRENCH));
```

Progress reaches the status line in the same language: every update the library sends names its
step (`BackupProgress.message()`, a `ProgressStep` and its arguments) beside the English
`detail`. An error message from a database or a cloud service is shown as it came.

### A settings screen for the end user

`BackupSettingsPane` lets the person using the application choose where a job's backups go, the
password, how many are kept and when the job runs, with no code and no YAML. It edits a
`BackupSettings`, which is saved as JSON, and the job is built from that:

```java
SecretStore secrets = new FileSecretStore(dataDir.resolve("secrets.json"));
Path file = dataDir.resolve("backup-settings.json");
BackupSettings settings = Files.exists(file) ? BackupSettings.read(file) : BackupSettings.create();

BackupSettingsPane pane = new BackupSettingsPane(settings, secrets, messages);
pane.setOnSave(saved -> {
    // Built first, so settings that cannot make a job are refused before anything is written.
    BackupJob job = saved.applyTo(BackupJob.builder("erp").source(source), secrets).build();
    saved.write(file);
    manager.registerJob(job);   // in place of the old one; the next run uses it
});
```

`applyTo` sets the destinations, the encryption, the retention and the schedule; what the
application decides, the source above all, stays in code. A job needs a destination, so on a
first run, before anything has been saved, show the pane before registering the job. The desktop
example has a Settings tab built this way (`DemoBackupSetup.databaseJob`).

- **Destinations** are the types the classpath offers: a folder or network share from core, and
  S3, Google Drive and Dropbox when their modules are there. A saved destination whose module has
  gone is kept as it is and named, not dropped. **Test connection** writes a small file, reads it
  back and deletes it, off the JavaFX thread, and says which step failed or how much space is
  free.
- **No secret is in the settings file.** Passwords, secret keys and tokens go to the
  `SecretStore`, so the JSON can be copied, versioned or sent to support. `FileSecretStore` keeps
  them in a file only the current user can read (on Windows, an ACL with the owner as its only
  entry). An application with a credential store of its own implements `SecretStore`: three
  methods.
- **A new password keeps the old one.** New backups use the new password, the ones already made
  keep the one they were made with, and a restore tries each. Turning encryption off keeps the
  password too, so the encrypted backups still restore. Losing the secrets file, though, loses
  every encrypted backup: keep the password somewhere else as well.
- **A backup is found by the name of its destination.** Renaming or removing one leaves its
  backups where they are, but the application cannot restore them until a destination of that
  name is back, and the pane says so before Save. Retention leaves them alone, and
  `backup-manager-cli` still restores them from their files.

`BackupSettings` and `StorageCheck` are in core, not in the JavaFX module, so a web or Spring
screen can do the same: `StorageCheck.run(provider)` is the connection test.

### Desktop applications that are not always running

A desktop application is usually closed at night, so a job set for 02:30 would never run. Two
settings cover that:

- **`catchUpIfMissed(true)` on the schedule.** When the scheduler starts and the job's last
  successful backup is older than the last time the schedule was due, the job runs a minute after
  start instead of waiting for the next due time; `catchUpIfMissed(Duration)` sets another delay.
  The last backup is read from the catalog, so this holds across restarts, and a job that has
  never backed up successfully counts as having missed its run. When the schedule is about to
  fire anyway, no second run is added.
- **`backupOnShutdown(maxWait)` on the job.** `manager.backupOnShutdown()` backs up every job that
  has it, waiting at most that long for each. A backup still going then is stopped and recorded as
  failed, and closing never waits more than ten seconds past that: a backup that has not ended by
  then, say because a destination hangs while its manifest is written, is left to finish in the
  background. A job already backing up, say with its catch-up, is waited for instead of being
  backed up twice.

`backupOnShutdown()` blocks until the backups end, so call it off the JavaFX application thread
while the window is showing:

```java
stage.setOnCloseRequest(event -> {
    event.consume();
    stage.getScene().getRoot().setDisable(true);
    Thread.ofPlatform().name("backup-on-close").start(() -> {
        manager.backupOnShutdown();
        Platform.exit();            // Application.stop() then calls manager.close()
    });
});
```

The [desktop example](examples/desktop-javafx) does both for its database.

## Configuration

### Spring Boot

Add the starter:

```xml
<dependency>
    <groupId>com.github.MohamedSalah-13.backup-manager-starter</groupId>
    <artifactId>backup-manager-spring-boot-starter</artifactId>
    <version>0.3.0</version>
</dependency>
```

Then configure everything in `application.yml`. Keep passwords in environment variables:

```yaml
backup:
  storage-root: ./backup-data
  auto-start: true

  jobs:
    main-db:
      source:
        type: mysql
        host: localhost
        database: sales
        username: backup_user
        password: ${DB_BACKUP_PASSWORD}
        exclude-tables: [audit_log, session_cache]

      destinations:
        - type: local
          path: D:/backups
        - type: local
          name: nas
          path: \\\\nas\\backups
        - type: s3
          bucket: company-backups
          region: eu-central-1
          storage-class: STANDARD_IA

      schedule:
        cron: "0 30 2 * * *"
        catch-up-if-missed: true      # down at 02:30? back up a minute after starting again

      restore-test:                   # prove the latest backup restores, every Sunday at 04:00
        cron: "0 0 4 * * SUN"
        method: scratch               # into a throwaway database, dropped afterwards

      compression: gzip
      encryption:
        password: ${BACKUP_ENCRYPTION_PASSWORD}

      retention:
        keep-daily: 7
        keep-weekly: 4
        keep-monthly: 12
        minimum-kept: 3

      backup-on-shutdown: true        # back up as the application stops,
      shutdown-max-wait: 1m           # waiting at most this long

    user-documents:
      source:
        type: files
        paths: [C:/MyApp/documents, C:/MyApp/templates]
        exclude: ["**/*.tmp", "**/cache/**"]
      destinations:
        - type: local
          path: D:/backups/docs
      schedule:
        fixed-rate: 6h
      retention:
        keep-last: 20
```

`catch-up-if-missed` and `backup-on-shutdown` are the two settings of
[Desktop applications that are not always running](#desktop-applications-that-are-not-always-running);
`catch-up-delay` changes the minute. The shutdown backups run as the context closes, while the
backup manager and the data source are still up, one job after another. Keep
`shutdown-max-wait` inside whatever stops the process from outside, such as the 30-second grace
period Kubernetes gives by default. `run-on-startup: true` is different: it backs up every job at
every start, whether a run was missed or not.

`restore-test` takes the same fields as `schedule`, and `method`; see
[Test the restore](#test-the-restore-not-only-the-backup).

`BackupManager` becomes an ordinary bean:

```java
@Service
public class ReportService {

    private final BackupManager backups;

    public ReportService(BackupManager backups) {
        this.backups = backups;
    }

    public void beforeRiskyMigration() {
        backups.backupNow("main-db");
    }
}
```

### Actuator

With `spring-boot-actuator` on the classpath:

- `GET /actuator/health` → the `backup` entry turns `DOWN` when the last run failed, when the
  last successful backup is older than `backup.actuator.stale-after` (two days by default), **or**
  when the job's latest restore test failed
- `GET /actuator/backup` → status of every job, with its latest restore test and when the next is due
- `GET /actuator/backup/{job}` → history of one job, each backup with its restore test
- `POST /actuator/backup/{job}` → run a backup now; the answer has `started: false` and the
  reason when the job is busy

> The endpoint triggers backups, so expose it only on a protected management port.
> Restore is deliberately not available over HTTP.

### Notifications

A backup that fails silently is how data gets lost. Add `backup-manager-notify` and say where to
send word of it:

```xml
<dependency>
    <groupId>com.github.MohamedSalah-13.backup-manager-starter</groupId>
    <artifactId>backup-manager-notify</artifactId>
    <version>0.3.0</version>
</dependency>
```

```yaml
backup:
  notifications:
    stale-after: 26h                  # a daily job that missed a day
    locale: ar                        # the messages in Arabic; the machine's language by default
    origin: Branch 3                  # names the machine in every message; its host name by default
    telegram:
      bot-token: ${TELEGRAM_BOT_TOKEN}
      chat-id: "123456789"
    email:
      host: smtp.example.com          # port 587 and STARTTLS by default
      username: backups@example.com
      password: ${SMTP_PASSWORD}
      from: backups@example.com
      to: [it@example.com]
    webhook:
      url: ${BACKUP_WEBHOOK_URL}
      text-field: content             # Discord; "text" for Slack or Google Chat; unset for full JSON
    jobs:
      archive:
        stale-after: 0                # never reported stale
```

Five events are sent, all of them unless `events: [failed, stale]` picks some:

| Event | When |
|---|---|
| `failed` | A run failed, or stopped at its timeout |
| `partial` | A run was stored on some destinations only; the message names the ones that refused |
| `recovered` | A run succeeded after the one before it had not, judged from the catalog, so across restarts too |
| `stale` | A job has had no successful backup for longer than `stale-after`, checked every 15 minutes |
| `restore-test-failed` | A backup did not restore when it was [tested](#test-the-restore-not-only-the-backup) |

A job that never runs fires no event, which is why staleness is checked on a timer of its own. A
stale job is reported once, and again only after it has had a good backup and gone stale anew.

Sending happens on a thread of its own: a slow or broken channel never holds up or fails a backup.
One that fails is tried once more a minute later, then logged. Without the module, a configured
channel stops the application with the dependency to add, rather than leaving it silent.

Without Spring, build it yourself, and close it before the manager:

```java
BackupNotifier notifier = BackupNotifier.builder(manager)
        .channel(new TelegramChannel(System.getenv("TELEGRAM_BOT_TOKEN"), "123456789"))
        .channel(EmailChannel.builder()
                .host("smtp.example.com")
                .credentials("backups@example.com", System.getenv("SMTP_PASSWORD"))
                .from("backups@example.com")
                .to("it@example.com")
                .build())
        .staleAfter(Duration.ofHours(26))
        .locale(Locale.forLanguageTag("ar"))
        .build();
notifier.start();

notifier.sendTest();   // one message through every channel, and how each went
```

Keep tokens, passwords and webhook URLs in environment variables. None of them appears in a log
line or an error. Mail is sent only over an encrypted connection to a server whose certificate
matches its name, unless `security: none` is asked for, for a relay on the same network.

### Test the restore, not only the backup

A backup nobody has read is a hypothesis, not a safety net. Give the job a restore test with a
schedule of its own, and its latest restorable backup is tested on it:

```java
BackupJob.builder("main-db")
        // ...
        .restoreTest(Schedule.weeklyOn(DayOfWeek.SUNDAY, 4, 0), RestoreTest.Method.SCRATCH)
```

- **`READ`**, the default when no method is given, downloads the backup, checks its checksum, decrypts and decompresses
  it, and reads it through the source without writing anything.
- **`SCRATCH`** restores it for real, into a throwaway database beside the live one, then drops
  that database however the test ends. On MySQL and MariaDB it is `bm_restore_test_` and twelve
  hexadecimal digits, so the account needs to be allowed to create and drop it:
  ``GRANT ALL ON `bm\_restore\_test\_%`.* TO 'backup_user'@'%'``. An H2 backup taken as a SQL
  script goes into an in-memory database. Any other backup, such as files, SQLite or an H2 ZIP
  archive, is read through instead, and the result says `READ`.

The result, a `RestoreTest` with when, whether it passed, how, how long it took and why it failed,
is kept on the backup's record and in the catalog, so `manager.lastRestoreTest("main-db")`
answers "when did a restore last work?" across restarts. Listeners hear `onRestoreTested`, a
failed test is sent as `restore-test-failed`, the Actuator health turns `DOWN` until a test
passes, and the JavaFX history shows the result beside each backup. A test does not hold up the
job: backups run while it does, and none is skipped. `catchUpIfMissed` works as it does for
backups.

To test one now, `manager.testLatestRestore("main-db", progress)`, or
`manager.testRestore(recordId, RestoreTest.Method.SCRATCH, progress)` for a given backup.

### Backup types

| Type | Content | Restore |
|---|---|---|
| `FULL` | Everything | Standalone |
| `INCREMENTAL` | What changed since the last backup | Replays the whole chain |
| `DIFFERENTIAL` | What changed since the last `FULL` | Needs the `FULL` plus this one |

Database sources support `FULL` only (a logical dump is always a complete snapshot). The file
source supports all three. When an incremental backup is requested and no base backup exists, it
is promoted to `FULL` automatically.

An incremental or differential job should end its chain regularly. `fullEvery(n)` makes every
n-th run a full backup:

```java
BackupJob.builder("documents")
        .source(new FileSystemBackupSource(Path.of("C:/MyApp/documents")))
        .destination(new LocalStorageProvider("disk", Path.of("D:/backups/docs")))
        .defaultType(BackupType.INCREMENTAL)
        .fullEvery(7)                       // one full backup, then six increments
        .retention(RetentionRule.keepLast(14))
        .build();
```

```yaml
backup:
  jobs:
    user-documents:
      type: INCREMENTAL
      full-every: 7
```

Without it the job extends a single chain for ever: every backup stays restorable, but
retention can never delete anything in that chain.

### Retention policies

```java
RetentionRule.keepLast(10)
RetentionRule.maxAgeDays(90)
RetentionRule.gfs(7, 4, 12, 3)   // 7 daily, 4 weekly, 12 monthly, 3 yearly
RetentionRule.keepLast(5).setMaxAge(Duration.ofDays(30)).setMinimumKept(3)
```

`minimumKept` is a floor applied last — no other rule can go below it.

## Design decisions

### Encryption: AES-256-GCM in chunks

`CipherOutputStream` with GCM is a poor fit for backups: the tag is only verified at the very
end, so a multi-gigabyte file has to be fully buffered or blindly trusted, and some JDK versions
swallow a tag failure entirely.

Here every 1 MiB chunk is sealed on its own:
- Memory use stays flat however large the file is
- Corruption is caught within one chunk
- The header, the chunk index and a "last chunk" flag are part of each chunk's AAD, the way the
  STREAM construction does it. Header tampering, reordering and truncation are all detected,
  including a file deliberately cut at a chunk boundary, and nothing may follow the last chunk.
- An empty backup still carries one sealed chunk, so a wrong password is caught even then

Key derivation: PBKDF2-HMAC-SHA256 with 600,000 iterations, OWASP's figure for SHA-256. The
iteration count is stored in the file, so changing the default never breaks old backups.

This is format 2, written since 0.2.0. Backups written by 0.1.0 are in format 1 and still restore.
Format 1 marked its end with a frame no tag covered, so a file cut at a chunk boundary could pass
decryption; the SHA-256 checksum the catalog keeps for every backup still catches that on a
normal restore.

> **If the password is lost, the backups cannot be recovered — by design.** Store it separately
> from the backups.

### Staging before upload

The file is written locally first and then uploaded:
- The checksum is known before anything is published
- A second destination costs one more copy, not one more dump of the database
- A destination that refuses the file is offered it again, without touching the database

### Retries: each step on its own

`maxRetries` (default 2) and `retryDelay` (default 30 s) apply to each step separately. A failed
dump is taken again from the start. A destination that refuses the artifact is tried again,
alone, from the same staged file, after the healthy destinations are done. A run ends with one
record, whatever it took; `dumpAttempts` on the record says how many tries the dump needed. A
configuration error is not retried.

### One run at a time per job

While a job is backing up or restoring, another backup or restore of it is refused with
`BackupException.Busy`, and nothing is queued. Two dumps of one job would write the same file,
and a restore would overwrite the data being dumped. `backupAsync` claims the job before it
returns, so `isRunning` is true at once and a second click fails at once. Cancelling the future
it returns cancels the run, whether it is still queued or already running. A scheduled run that
finds the job busy is skipped, and `backupAll` leaves out the busy job. Different jobs still run
side by side.

### The timeout stops a run that hangs

`timeout` (default 6 hours) bounds the whole run, retries and waits included. At the deadline
the run is cancelled and recorded as `FAILED` with "Timed out after …". Cancelling with
`cancel(job)` takes the same path and records `CANCELLED`:

1. The cancel flag is set; sources check it between units of work.
2. The source's cancel actions run at once, from another thread: the JDBC dump aborts its
   connection, and `mysqldump` is killed with every process it started. A read waiting on a locked
   table never returns by itself, and Java cannot interrupt a socket read.
3. A source still running 5 seconds later has its thread interrupted.

Once every copy is stored and verified the timeout stops applying, so a run whose copies are safe
is never failed in its last moments.

### Destinations do not take each other down

One failing destination gives the status `PARTIAL` and keeps the copies that succeeded, not
`FAILED`. To change that: `requireAllDestinations(true)`.

### Failed runs do not consume the retention quota

With `keepLast=7`, a week of failures will not evict the last good backup. Retention rules
combine as a union of what to **keep**, so enabling another rule can only delete less, never
more.

### Retention never breaks a chain

A backup that a kept incremental or differential backup still restores through is never deleted,
whatever the policy selects — including a custom `RetentionPolicy`. A chain is removed as a whole
once no kept backup depends on it.

### A manifest beside every backup

The catalog (`catalog.json`) lives on the machine being backed up, which is the machine a restore
has to work without. So every artifact gets a small `<artifact>.manifest.json` beside it on each
destination, holding its catalog entry: codec, checksum, chain link, timestamps.

The manifest is written in the clear even when the artifact is encrypted. It holds no password and
no key, but it does show the job name, sizes and times. Retention and `deleteBackup` remove it
together with the artifact.

### Verification after storing

On by default: every stored copy is downloaded again and its checksum compared. That is the
difference between "the upload call returned" and "the bytes are really there and correct". It
costs a full download per destination — turn it off with `verifyAfterStore(false)` for very large
files on metered links.

### MySQL without installed tools

`Strategy.AUTO` looks for `mysqldump`, and when it is not found produces the dump through pure
JDBC. That is what lets the library work on a customer machine installed from an MSI with no
MySQL tools.

The tools can be MySQL's or MariaDB's. They share names but no longer accept the same options,
and a tool refuses to start on an option it does not know, so the library reads `--version` and
builds the command line for the vendor and release it finds. The record says which it was
(`dumpTool`, for example `MariaDB 10.11`).

- If `mysqldump` is installed but fails before writing anything (a login method it cannot use, an
  option it rejects), `AUTO` takes that backup over JDBC instead and puts what the tool said on
  the record (`nativeToolError`). `Strategy.NATIVE_TOOL` never does this: it fails.
- Some recent MariaDB installs (the official 11.4 Docker image, for one) have `mariadb-dump` and
  `mariadb` only, without the old names. `AUTO` then finds no `mysqldump` and uses JDBC. To use
  the tools, name them:
  `config.setMysqldumpPath("mariadb-dump").setMysqlClientPath("mariadb")`.

Passwords are never passed as a command-line argument (visible to every user in the process
list); they go through an options file instead. That file is created empty, restricted to its
owner (mode 0600, or on Windows an access list naming the owner alone), and only then written,
and it is deleted when the tool finishes. Values in it are quoted, so a password may contain `#`,
quotes, backslashes or spaces.

The JDBC dump reads every table in one `REPEATABLE READ` transaction opened
`WITH CONSISTENT SNAPSHOT`, the counterpart of `mysqldump --single-transaction`. The application
can keep writing during the backup: the dump holds the database as it was at one moment, so an
invoice never arrives without its lines.

- The snapshot covers transactional tables only (InnoDB). MyISAM, MEMORY and other
  non-transactional tables are still in the dump, but each as it was when it was read. Their names
  go on the record (`nonTransactionalTables`) and into the log.
- As with `mysqldump --single-transaction`, the snapshot does not isolate the dump from
  `ALTER TABLE`, `DROP TABLE`, `RENAME TABLE` or `TRUNCATE TABLE`. Run schema changes outside the
  backup window.
- With `MySqlConfig.fromDataSource(...)` the dump borrows a connection from your pool and hands
  it back with its autocommit and isolation settings as they were.
- Procedures and functions are written before the views, and each view after the views it
  reads, because the server checks what a view refers to when the view is created.

A restore onto a server that does not have the database, such as a new server after the old one
was lost, creates it with `utf8mb4` first, through either path; the account then needs the
`CREATE` privilege. A JDBC restore under another name (`setTargetOverride`) does not need the
original database to exist, and hands a pooled connection back pointing at the database it had.

### Files that cannot be read

A file locked by another program, or one that changes while it is being read, does not fail a file
backup:

- A file that cannot be opened or read is left out. Its name goes on the record
  (`skippedFiles`, `skippedFileCount`) and into the log.
- A file that shrinks, or stops being readable part-way, is padded with zeros to the size it was
  listed with and recorded as `incompleteFiles`. This is what GNU tar does, and it keeps every
  later file in the archive readable. A file that grows is cut at its listed size.
- The next incremental or differential run takes both kinds again, whatever their modification
  time says, so a file locked on Monday is not silently missing until the next full backup.

A backup with skipped files still reports `SUCCESS`. Check `record.getAttributes()` if every file
matters.

### SQLite: never copy the file directly

Copying a `.db` file while it is being written gives an inconsistent copy, and with WAL the most
recent changes live in a separate file that a naive copy misses. The library uses `VACUUM INTO`,
which writes a consistent, complete copy while the database stays open for reading.

## Extending

Everything sits behind an interface. To add a storage destination (FTP, SFTP, Azure Blob):

```java
public class SftpStorageProvider implements StorageProvider {
    public String name() { return "sftp"; }
    public String store(Path localFile, String remotePath, ProgressCallback progress) { ... }
    public void fetch(String remotePath, Path localTarget, ProgressCallback progress) { ... }
    public boolean exists(String remotePath) { ... }
    public void delete(String remotePath) { ... }
    public List<RemoteEntry> list(String prefix) { ... }
}
```

Then `.destination(new SftpStorageProvider(...))`. The engine needs no change.

To add a source (PostgreSQL, MongoDB) implement `BackupSource`. The interface is deliberately
symmetric: `dump` writes the payload and `restore` reads it back. Compression, encryption,
checksums, fan-out and retention are the engine's job. If the dump can block on something
outside your loop (a socket, a process), register what frees it, so a cancel or a timeout reaches
it:

```java
try (Connection connection = open();
     BackupContext.CancelRegistration onCancel = ctx.onCancel(() -> abort(connection))) {
    ...
}
```

To offer a destination on the settings screen, implement `DestinationType` beside its
`StorageProvider`: an id, a name, its fields (text, secret, folder, file or flag) and `create`,
which makes the provider from what was entered. List it in
`META-INF/services/io.github.mohamedsalah13.backupmanager.core.settings.DestinationType`, and
every application with the module on its classpath offers it. A field marked `SECRET` goes to the
secret store, never to the settings file.

To add a compressor: implement `Compressor` and register it with `Compressors.register(...)` at
application start. The id stored in the record is what a restore uses, so old backups stay
readable.

## Tests

452 tests, including:
- A full encryption round trip on 5 MB, wrong password, flipped bytes, header tampering, truncated file
- A file cut at a chunk boundary with a forged end, an empty backup under a wrong password, and
  artifacts written in format 1 by 0.1.0 still decrypting
- 18 cron tests covering wrapping ranges, `L`, daylight-saving transitions, day and month names
- Real backup and restore of actual SQLite and H2 databases with real rows
- A consistent SQLite snapshot while an uncommitted transaction is open
- SQL splitting with `DELIMITER` and semicolons inside strings and comments
- One destination failing, every destination failing, incremental chains, corruption detection
- A destination that recovers on its third try, and one that stays down: one dump and one record
  either way
- A second backup, a restore during a backup and a backup during a restore of the same job, all
  refused; a cancel that reaches the right run
- A run past its timeout: a stalled source, a source deaf to interrupts, a dump waiting on a table
  locked by another MySQL or MariaDB connection, and a `mysqldump` that hangs
- Catching up: a daily run missed while the application was closed and one that was not, a
  manual backup since the due time, a failed last run, a catch-up the schedule would beat, a
  fixed interval, and a catalog that cannot be read
- A backup at shutdown stopped when its wait runs out, one stuck on a destination after its copy
  is stored no longer holding up closing, a busy job waited for rather than backed up twice, and a
  Spring context closing, but not a child context of it
- Retention with incremental chains: the base of a kept backup survives, and a finished chain is
  pruned as a whole
- File backups with a file locked by a real Windows lock, a file that shrinks, grows or fails
  part-way, and a skipped file picked up by the next incremental run
- Restoring an incremental or differential chain of file backups: a file changed after the full
  backup comes back in its newest version, and a file already at the target is kept unless the
  restore replaces existing data
- A JDBC dump of a real MySQL server while another connection keeps committing invoices and
  their lines: the restored database has no invoice without its lines
- The same against a MariaDB server, through MySQL's JDBC driver and through MariaDB's own
- Backup and restore through the installed `mysqldump` and `mysql` client, against MySQL and
  against MariaDB, and a `mysqldump` that fails being replaced by the JDBC dump
- Losing the catalog, rebuilding it from the destination and restoring — including an encrypted
  incremental chain, and a backup disk that came back under a different path
- A whole MySQL or MariaDB database through each dump path and back onto a server that no longer
  has it: Arabic text and characters outside the BMP, a BLOB holding every byte value, a trigger
  that must not fire twice, a procedure, a function and a view on a view
- The S3 destination against an S3 server: a multipart upload, a failed one that leaves no parts
  behind, and a listing longer than one page
- Google Drive and Dropbox through their real client libraries against fakes of their HTTP APIs:
  chunked and resumable uploads, paging, names with quotes, and rate limits and server errors
  retried by the job
- Rebuilding the catalog from S3, Google Drive and Dropbox and restoring from it
- `FxBackupService` on a headless JavaFX toolkit: every change on the FX thread, the right
  handler for each outcome, and cancel
- The panes in Arabic: right to left with the cron field and the time of day left to right,
  every text translated with the same arguments, and dates and sizes in Arabic-Indic digits
- Notifications: mail through a real SMTP conversation over STARTTLS and implicit TLS, with a
  server whose certificate names another host refused and no password in any error; a webhook
  and Telegram against a local HTTP server; a recovery noticed although retention had already
  deleted the failed run, a stale job reported once, and a channel that hangs holding up no
  backup
- Restore tests: a damaged backup failing its test with the reason kept, a test into a scratch
  MySQL, MariaDB and H2 database that is dropped however the test ends while the live one is left
  alone, a backup deleted by retention during its test staying deleted, a backup taken while a
  test runs, and a missed test caught up from the catalog
- The standalone tool on backups the library made, with no catalog: verified and restored with the
  password from the environment or typed at a prompt, a wrong password, a changed byte, a raw key,
  a ZIP whose last encrypted chunk only a read to the end checks, an extract that writes over
  nothing but its output, an incremental chain found through its manifests, a backup without its
  manifest, a target that already holds data refused, a MySQL database restored onto a server that
  does not have it, and passwords refused on the command line

```bash
mvn test
```

Thirty-eight of them need a real server: twenty-two MySQL, sixteen MariaDB. They start `mysql:8.4` and
`mariadb:11.4` in Docker when Docker is running, which takes a few minutes, or use servers you
already have, and are skipped when there is neither:

```bash
mvn test -Dbackup.test.mysql=localhost:3306 -Dbackup.test.mysql.user=root -Dbackup.test.mysql.password=...
mvn test -Dbackup.test.mariadb=localhost:3307 -Dbackup.test.mariadb.user=root -Dbackup.test.mariadb.password=...
```

The account must be allowed to create and drop databases. Each test works in a database of its
own named `bm_test_...` and drops it afterwards. The tests of the command-line tools also need
`mysqldump` and `mysql` installed; `-Dbackup.test.mysqldump=...` and
`-Dbackup.test.mysqlclient=...` name them when they are not on `PATH`.

The seven S3 tests start `adobe/s3mock` in Docker the same way, or run against an S3-compatible
service you name, a MinIO for one: `-Dbackup.test.s3=http://host:port` with
`-Dbackup.test.s3.user=...` and `-Dbackup.test.s3.password=...`.

[CI](.github/workflows/ci.yml) runs `mvn -B verify` with JDK 21 on every pull request and after
every merge to `main`, on two machines:

- **Ubuntu** runs everything, the MySQL, MariaDB and S3 tests included, in Docker.
- **Windows** runs the Windows-only tests, such as the file locked by a real Windows lock. Its
  Docker runs only Windows containers, so the database and S3 tests skip themselves there.

When a build fails, its test reports are attached to the run for 14 days.

Google Drive and Dropbox are tested against fakes that follow their documented HTTP APIs, not
against the services themselves, so a change on their side does not show up here. MariaDB's own
command-line tools were checked by hand against MariaDB 11.4, not by an automated test.

## Operational notes

**Test the restore, not only the backup.** A backup nobody has read is a hypothesis, not a
safety net: give each job a [restore test](#test-the-restore-not-only-the-backup).

**Restoring after the machine is lost.** Configure the same job against the surviving
destination — the same job name, and the same encryption password if it had one — then rebuild the
catalog and restore as usual:

```java
BackupManager manager = BackupManager.builder()
        .storageRoot(Path.of("C:/ProgramData/MyApp/backups"))   // new, empty
        .job(sameJobAsBefore)
        .build();

CatalogRebuilder.Result result = manager.importFromDestinations("main-db");
manager.restoreLatest("main-db", ProgressCallback.NOOP);
```

`result` reports what was imported and one line per manifest that could not be read. Calling it
on a healthy catalog changes nothing. Backups taken before manifests existed have none, so they
restore only from the original catalog.

**Restoring without the application.** `backup-manager-cli` needs only the backup file, the
`.manifest.json` beside it and the password. Build it once and keep the jar with the backups:
the day it is needed, the machine that could build it may be the one that was lost.

```bash
mvn -pl backup-manager-cli -am package -DskipTests
```

That writes `backup-manager-cli/target/backup-manager-cli-<version>-all.jar`, which holds the
SQLite, H2 and MySQL drivers and needs nothing but Java 21:

```bash
java -jar backup-manager-cli-all.jar inspect orders-20261203-020000.sql.gz.enc
java -jar backup-manager-cli-all.jar verify  orders-20261203-020000.sql.gz.enc
java -jar backup-manager-cli-all.jar extract orders-20261203-020000.sql.gz.enc -o orders.sql
java -jar backup-manager-cli-all.jar restore orders-20261203-020000.sql.gz.enc --to jdbc:mysql://localhost:3306/orders --db-user root
```

| Command | What it does |
|---|---|
| `inspect` | Says what the backup is: job, date, source, type, codec, how it was encrypted, checksum. Needs no password |
| `verify` | Checks the checksum against the manifest, then decrypts and decompresses to the end, so every encrypted chunk is authenticated |
| `extract` | Writes the decoded content: a `.sql` script, a `.tar` of files, a SQLite `.db`, or an H2 `.zip` |
| `restore` | Restores into a target, with every backup an incremental one builds on, oldest first |

What `--to` names depends on what made the backup: a folder for files and Derby, a database file
for SQLite, a JDBC URL for H2 (`jdbc:h2:file:D:/data/orders`) and for MySQL or MariaDB, with
`--db-user`. A MySQL database that does not exist is created. A target that already holds data is
refused unless `--replace` is given.

Passwords are never taken on the command line, where every user of the machine can read them in
the process list; `--password` is refused. The backup's password comes from `BACKUP_PASSWORD`
(or the variable `--password-env` names), a raw key from `BACKUP_KEY` in Base64 or from
`--key-file`, and the database account's password from `BACKUP_DB_PASSWORD`; when the variable is
not set, the tool asks without echoing.

Without its manifest a backup is still read: the codec from the file name, the encryption from
its first bytes. There is no checksum to compare then, and `restore` needs `--type` (`files`,
`sqlite`, `h2`, `derby` or `mysql`). An incremental backup needs every backup of its chain, with
their manifests, in the same folder. The tool reads local files only: download a backup and its
manifest from S3, Google Drive or Dropbox with their own tools first. Exit codes are 0 when it
worked, 1 when the backup could not be read (a wrong password, a damaged file), and 2 when the
command was given wrongly.

**The work directory** (`storageRoot/work`) needs room for the largest file the biggest job
produces, and it holds unencrypted data while a job runs. It is cleared when the application
starts, in case of an earlier crash.

**Time zone:** pin `zone` in the schedule when backups have to follow a specific business
calendar rather than the server settings.

**Publishing to Maven Central:** the `io.github.mohamedsalah13` namespace requires proving
ownership of the matching GitHub account during namespace verification. The groupId drops the
hyphen from `MohamedSalah-13` because Java package names do not allow one — check that with
Sonatype, or use a domain you own instead. None of this is needed for internal use through
`mvn install`.

## Known limitations

These come from a code review and are tracked as issues.

- **Restores have no timeout.** `cancel(job)` stops one between the backups of a chain only,
  which can leave the target partly restored.

## Roadmap

The full plan is in [#24](https://github.com/MohamedSalah-13/backup-manager-starter/issues/24).

1. **Release readiness:** publishing to Maven Central; releases are on JitPack until then.
2. **Reach:** Google Drive user sign-in, a PostgreSQL source, an SFTP destination.

## License

Licensed under the [Apache License, Version 2.0](LICENSE). You may use, modify and distribute the
library, in commercial and closed-source applications too, provided you keep the license and the
[NOTICE](NOTICE) file with it and mark the files you changed.

The MySQL and MariaDB JDBC drivers are optional dependencies under their own licenses (GPL-2.0
with the Universal FOSS Exception, and LGPL-2.1). The library does not ship them: the application
that adds one takes on its license. The command-line tool's `-all` jar is the exception: it
contains MySQL's driver, so whoever hands that jar on hands on the driver under its license.

Copyright 2026 Mohamed Salah.
