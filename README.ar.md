<div dir="rtl">

# Backup Manager

مكتبة نسخ احتياطي واستعادة قابلة للإضافة إلى تطبيقات Java و JavaFX و Spring Boot.

![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.4-6DB33F?logo=springboot&logoColor=white)
![JavaFX](https://img.shields.io/badge/JavaFX-21-2E7DAF?logo=java&logoColor=white)
![Maven](https://img.shields.io/badge/Maven-3.9+-C71A36?logo=apachemaven&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL_·_MariaDB-backup-4479A1?logo=mysql&logoColor=white)
[![CI](https://github.com/MohamedSalah-13/backup-manager-starter/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/MohamedSalah-13/backup-manager-starter/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/License-Apache_2.0-D22128?logo=apache&logoColor=white)](LICENSE)
[![JitPack](https://jitpack.io/v/MohamedSalah-13/backup-manager-starter.svg)](https://jitpack.io/#MohamedSalah-13/backup-manager-starter)

[English](README.md) | **العربية**

<img src="docs/screenshots/ar/02-history.png" alt="شاشة سجل النسخ: كل نسخة بحالتها وحجمها ووجهاتها واختبار استعادتها" width="800">

## عن المشروع

Backup Manager يضع كل ما يحتاجه التطبيق للنسخ الاحتياطي في تبعية واحدة: مصادر، ضغط، تشفير،
جدولة، سياسات احتفاظ، تحقق، استعادة، وشاشات JavaFX جاهزة.

المكتبة موجهة للتطبيقات التي عليها أن تنسخ بياناتها بنفسها — برنامج سطح مكتب مثبّت على جهاز
العميل، أو خدمة Spring Boot — لا للسيرفرات التي يديرها مسؤول نظام بـ cron وسكربتات. النواة
تعمل في أي تطبيق Java عادي بدون Spring، ومع Spring Boot تُضبط بالكامل من `application.yml`.

> **الحالة:** `0.3.0`. قد تتغير الواجهة قبل 1.0. اقرأ
> [القيود المعروفة](#القيود-المعروفة) قبل الاعتماد عليها مع بيانات حقيقية.

## الميزات

**المصادر**
- MySQL / MariaDB عبر `mysqldump`، أو عبر JDBC خالص عند غياب أدوات العميل
- SQLite (لقطة متسقة بـ `VACUUM INTO`) و H2 و Derby
- ملفات ومجلدات، مع أنماط استثناء ونسخ كامل وتزايدي وتفاضلي

**الوجهات**
- مجلد محلي أو مسار شبكة
- Amazon S3 والخدمات المتوافقة معه (MinIO، R2، B2)، مع رفع multipart
- Google Drive و Dropbox
- عدة وجهات للمهمة الواحدة؛ فشل وجهة واحدة يعطي `PARTIAL` لا `FAILED`

**خط المعالجة**
- الضغط: gzip أو bzip2 أو zip أو بدون
- التشفير: AES-256-GCM على chunks مختومة كل واحدة على حدة، بكلمة مرور أو بمفتاح خام
- SHA-256 للبايتات المخزّنة، ويُعاد التحقق منه بتنزيل كل نسخة مخزّنة
- إعادة محاولة، إلغاء تعاوني، متابعة التقدم، ومستمعون للأحداث

**الجدولة والاحتفاظ**
- تعبيرات cron، فاصل ثابت، يومي وكل ساعة وأسبوعي، مع منطقة زمنية مثبّتة
- الموعد الذي فات والتطبيق مغلق يُعوَّض بعد تشغيله بقليل، ويمكن أخذ نسخة أخيرة عند إغلاقه، مع حد
  أقصى لما ينتظره الإغلاق
- احتفاظ بالعدد، وبالعمر، وبنظام GFS (يومي / أسبوعي / شهري / سنوي)، وحد أدنى لا يُنزل تحته

**الاستعادة**
- استعادة نسخة محددة أو أحدث نسخة، إلى الهدف الأصلي أو إلى هدف آخر
- الانتقال إلى النسخة التالية المخزّنة إذا تعذّر الوصول إلى وجهة
- اختبار استعادة بجدول خاص به: تُقرأ أحدث نسخة كاملة، أو تُستعاد فعلًا إلى قاعدة بيانات مؤقتة
  (MySQL وMariaDB وH2) تُحذف بعدها، وتُحفظ النتيجة على النسخة
- الفهرس يُعاد بناؤه من الوجهة وحدها، بعد فقد الجهاز الذي كان يحمله
- أداة مستقلة، `backup-manager-cli`، تفحص النسخة أو تتحقق منها أو تستخرجها أو تستعيدها من ملفها
  وكلمة مرورها فقط، على جهاز ليس عليه التطبيق ولا فهرسه

**التنبيهات**
- تنبيه عندما تفشل نسخة، أو تُحفظ جزئيًا، أو تعود للعمل بعد فشل، أو حين لا تنجح أي نسخة لمدة
  أطول مما يجب، ومن ذلك مهمة توقفت عن العمل أصلًا، أو حين لا تنجح استعادة نسخة عند اختبارها
- عبر webhook (JSON كامل، أو حقل النص الوحيد الذي تنتظره Slack أو Discord أو Google Chat)، أو
  بوت Telegram، أو بريد SMTP عبر STARTTLS أو TLS، بالـ JDK وحده؛ بالإنجليزية أو بالعربية

**التكامل**
- Spring Boot starter: ضبط تلقائي، ربط YAML، مؤشر صحة ونقطة نهاية Actuator
- JavaFX: شاشات نظرة عامة وسجل ومحرر جدولة، وخصائص تقدم قابلة للربط، بالإنجليزية أو بالعربية
  من اليمين إلى اليسار
- شاشة إعدادات يملؤها المستخدم النهائي: الوجهات مع اختبار الاتصال، وكلمة المرور، والاحتفاظ،
  والجدولة، تُحفظ دون أي سر في الملف

## ما الجديد

الإصدارات الأقدم والقائمة الكاملة في [CHANGELOG.md](CHANGELOG.md).

### قادم في 0.4.0 (على `main`، لم يصدر بعد)

> **عند الترقية:** شاشات JavaFX تتبع الآن لغة الجهاز، فتظهر بالعربية على نظام عربي؛ مرّر
> `BackupMessages.forLocale(Locale.ENGLISH)` لإبقائها بالإنجليزية. الكود الذي يفكّك `BackupProgress`
> أو `BackupManager.JobStatus` بـ record pattern عليه أن يضيف المكوّن الجديد.

**جديد**
- شاشة إعدادات للمستخدم النهائي، `BackupSettingsPane`: الوجهات مع اختبار الاتصال، وكلمة المرور،
  والاحتفاظ، والجدولة، تُحفظ في ملف JSON لا يحمل أي سر. وكلمة المرور الجديدة تحتفظ بالقديمة، فتبقى
  النسخ السابقة قابلة للاستعادة.
- أداة استعادة مستقلة، `backup-manager-cli`: تفحص النسخة أو تتحقق منها أو تستخرجها أو تستعيدها من
  ملفها وكلمة مرورها فقط، على جهاز ليس عليه التطبيق ولا فهرسه.
- اختبار الاستعادة بجدول خاص به: تُقرأ أحدث نسخة كاملة، أو تُستعاد إلى قاعدة بيانات مؤقتة تُحذف
  بعدها، وتظهر النتيجة في Actuator وسجل JavaFX والتنبيهات.
- التنبيهات، في الموديول الجديد `backup-manager-notify`: عبر webhook (Slack وDiscord وGoogle Chat)
  أو بوت Telegram أو بريد SMTP، حين تفشل نسخة، أو تُحفظ جزئيًا، أو تعود للعمل، أو لا تنجح أي نسخة
  لمدة أطول مما يجب.
- شاشات JavaFX بالعربية من اليمين إلى اليسار، مع التواريخ والأحجام والأرقام حسب اللغة.
- لتطبيقات سطح المكتب: الموعد الذي فات والتطبيق مغلق يُعوَّض عند تشغيله، ويمكن أخذ نسخة أخيرة عند
  إغلاقه.

**إصلاحات**
- استعادة نسخة ملفات تزايدية أو تفاضلية تعيد الآن أحدث نسخة من كل ملف، لا نسخة النسخ الكامل.
- H2: الاستعادة إلى هدف آخر لم تعد تكتب فوق القاعدة الحية.
- JavaFX: "كل المهام" في السجل لم تعد تفقد نسخ المهام الأخرى حين تعمل مهمة واحدة.
- JavaFX: حقول الوقت واليوم وتعبير cron في محرر الجدولة لم تعد مضغوطة داخل النافذة، والجدولة
  اليومية أو الأسبوعية تُفتح يومية أو أسبوعية، لا تعبير cron.
- `Schedule.every(interval, initialDelay)` ينتظر الآن التأخير الأولي قبل أول تشغيل.

### 0.3.0

> **عند الترقية:** 0.3.0 يقرأ النسخ التي كتبها 0.2.0. لكن نسخة MySQL أو MariaDB أُخذت عبر JDBC
> بإصدار أقدم، لقاعدة فيها view تستدعي function أو تقرأ من view اسمها يأتي بعد اسمها في الترتيب،
> ما زالت تفشل عند الاستعادة: خذ نسخة كاملة جديدة لمثل هذه القاعدة بعد الترقية.

**جديد**
- اختبارات تكامل لـ MySQL و MariaDB و S3 و Google Drive و Dropbox وخدمة JavaFX: 277 اختباراً في
  المجموع.

**إصلاحات**
- MySQL و MariaDB: القاعدة التي فيها view تستدعي function، أو view مبنية على view أخرى، تُستعاد
  الآن من dump عبر JDBC.
- MySQL و MariaDB: الاستعادة على سيرفر لم تعد فيه القاعدة تنشئها بدل أن تفشل.
- S3: مع `keyPrefix`، كانت إعادة بناء الفهرس من الـ bucket تفشل لمهمة مجلدها بنفس اسم الـ prefix.
- Dropbox: نسخة حذفها أحد يدوياً لم تعد تعطّل الـ retention.
- JavaFX: النسخة الفاشلة تصل إلى `onFailure` لا `onSuccess`، وإلغاء الـ task المُعاد يوقف النسخ،
  و`running` يبقى true حتى تنتهي آخر عملية.

## صور الشاشات

شاشات JavaFX الخاصة بالمكتبة، على مهام [مثال سطح المكتب](examples/desktop-javafx). يرسمها
[`ReadmeScreenshots`](examples/desktop-javafx/src/test/java/io/github/mohamedsalah13/backupmanager/examples/desktop/ReadmeScreenshots.java)
بالعربية والإنجليزية؛ شغّله من جديد كلما تغيّرت شاشة (الأمر في تعليقه).

| نظرة عامة: آخر تشغيل لكل مهمة وموعده التالي | الإعدادات: أين تُحفظ النسخ |
|:---:|:---:|
| <img src="docs/screenshots/ar/01-overview.png" alt="شاشة النظرة العامة: آخر تشغيل لكل مهمة ونتيجته وموعده التالي وعدد نسخه" width="400"> | <img src="docs/screenshots/ar/03-settings.png" alt="تبويب الوجهات في شاشة الإعدادات: مجلد محلي ومشاركة على الشبكة" width="400"> |
| **الإعدادات: متى تعمل النسخة، مع المواعيد القادمة** | **السجل بالإنجليزية** |
| <img src="docs/screenshots/ar/04-schedule.png" alt="تبويب الجدولة في شاشة الإعدادات: يوميًا في 2:30، مع المواعيد الخمسة القادمة" width="400"> | <img src="docs/screenshots/en/02-history.png" alt="شاشة سجل النسخ بالإنجليزية" width="400"> |

## التقنيات

| المجال | التقنية |
|---|---|
| اللغة والبناء | Java 21، Maven 3.9+ |
| النواة | SLF4J 2.0، Jackson 2.18، Apache Commons Compress 1.27 |
| Spring | Spring Boot 3.4 (ضبط تلقائي، Actuator) |
| واجهة سطح المكتب | JavaFX 21 (النطاق `provided`) |
| التخزين السحابي | AWS SDK for Java 2.29، Google Drive API v3، Dropbox SDK 7.0 |
| الاختبارات | JUnit 5.11، AssertJ 3.26 |

### الموديولات

| الموديول | الغرض | التبعيات الثقيلة |
|---|---|---|
| `backup-manager-core` | المحرك، الأنابيب، التشفير، الجدولة، الاحتفاظ، التخزين المحلي | لا شيء (SLF4J + Jackson + commons-compress) |
| `backup-manager-db-mysql` | MySQL / MariaDB عبر `mysqldump` أو JDBC | اختيارية |
| `backup-manager-db-file` | SQLite / H2 / Derby | اختيارية |
| `backup-manager-storage-s3` | S3 وأي خدمة متوافقة | AWS SDK |
| `backup-manager-storage-gdrive` | Google Drive | Google API Client |
| `backup-manager-storage-dropbox` | Dropbox | Dropbox SDK |
| `backup-manager-notify` | التنبيهات: webhook وTelegram وبريد SMTP | لا شيء (الـ JDK) |
| `backup-manager-spring-boot-starter` | ضبط تلقائي + `application.yml` + Actuator | Spring Boot |
| `backup-manager-javafx` | شاشات جاهزة | JavaFX (`provided`) |
| `backup-manager-cli` | أداة استعادة مستقلة تعمل بـ `java -jar` | drivers لـ SQLite وH2 وMySQL، داخل الـ jar ذي اللاحقة `-all` |

خذ النواة فقط، وأضف ما تحتاجه. لا شيء يُفرض عليك.

## البدء

### المتطلبات

- JDK 21
- Maven 3.9 أو أحدث

### إضافة التبعية

الإصدارات تُنشر عبر [JitPack](https://jitpack.io/#MohamedSalah-13/backup-manager-starter)، الذي يبني
كل إصدار من الـ tag الخاص به على git. أضف مستودعه:

<div dir="ltr">

```xml
<repositories>
    <repository>
        <id>jitpack.io</id>
        <url>https://jitpack.io</url>
    </repository>
</repositories>
```

</div>

ثم النواة:

<div dir="ltr">

```xml
<dependency>
    <groupId>com.github.MohamedSalah-13.backup-manager-starter</groupId>
    <artifactId>backup-manager-core</artifactId>
    <version>0.3.0</version>
</dependency>
```

</div>

ثم ما يلزم مشروعك من الموديولات:

<div dir="ltr">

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

</div>

ومع Gradle:

<div dir="ltr">

```kotlin
repositories {
    maven("https://jitpack.io")
}
dependencies {
    implementation("com.github.MohamedSalah-13.backup-manager-starter:backup-manager-core:0.3.0")
}
```

</div>

JitPack يبني الإصدار عند أول طلب له، فأول تنزيل لإصدار جديد قد يأخذ بضع دقائق. والمكتبة ليست على
Maven Central بعد.

### البناء من المصدر

<div dir="ltr">

```bash
mvn clean install
```

</div>

هذا يثبّت الموديولات في مستودع Maven المحلي تحت الـ groupId الخاص بها، `io.github.mohamedsalah13`،
وبالإصدار المكتوب في `pom.xml`.

### تشغيل الأمثلة

مشروعان جاهزان بدون أي إعداد خارجي — تفاصيلهما في [examples/README.md](examples/README.md).

بعد `mvn clean install`، شغّل أياً منهما **من داخل مجلده**. الأمر يفشل من الجذر مع `-pl`،
والسبب مشروح في README الأمثلة.

تطبيق سطح مكتب JavaFX (SQLite + شاشات جاهزة + استعادة):

<div dir="ltr">

```bash
cd examples/desktop-javafx && mvn javafx:run
```

</div>

خدمة Spring Boot مضبوطة بالكامل من `application.yml`:

<div dir="ltr">

```bash
cd examples/spring-boot-service && mvn spring-boot:run
```

</div>

### الاستخدام في تطبيق Java / JavaFX عادي

<div dir="ltr">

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

manager.start();                                      // يبدأ الجدولة
BackupRecord record = manager.backupNow("main-db");   // تشغيل فوري
manager.restore(record.getId());                      // استعادة
```

</div>

أغلقه عند إنهاء التطبيق، بعد النسخة التي تطلبها المهمة عند الإغلاق:

<div dir="ltr">

```java
manager.backupOnShutdown();
manager.close();
```

</div>

### شاشات JavaFX

<div dir="ltr">

```java
FxBackupService service = new FxBackupService(manager);

TabPane tabs = new TabPane(
        new Tab("Overview", new BackupDashboardPane(manager)),
        new Tab("History", new BackupHistoryPane(service)),
        new Tab("Schedule", new ScheduleEditorPane(job.getSchedule())));
```

</div>

`FxBackupService` ينشر كل شيء عبر `Platform.runLater`، فتربط الخصائص مباشرة:

<div dir="ltr">

```java
progressBar.progressProperty().bind(service.progressProperty());
statusLabel.textProperty().bind(service.statusMessageProperty());
runButton.disableProperty().bind(service.runningProperty());
```

</div>

`backup(job, type, onSuccess, onFailure)` يستدعي `onSuccess` بنسخة قابلة للاستعادة، و`onFailure`
بسبب فشل النسخة، ومن ذلك تشغيل سجّله المحرك فاشلاً. والنسخة الملغاة لا تستدعي أياً منهما. إلغاء
الـ task الذي تعيده يلغي المهمة نفسها فتتوقف عند أول نقطة فحص، و`running` يبقى true حتى تنتهي آخر
عملية بدأتها الخدمة.

`ScheduleEditorPane` يعرض **المواعيد الخمسة القادمة فعلياً** أثناء التعديل — أسرع طريقة
لاكتشاف تعبير cron خاطئ قبل أن يكتشفه غياب النسخ بعد شهر. وفيه مربع اختيار يشغّل تعويض الموعد
الفائت، الموضّح في القسم التالي، أو يوقفه.

الشاشات بلغة الجهاز: الإنجليزية، أو العربية من اليمين إلى اليسار. اختر اللغة بـ `BackupMessages`
وأعطِ الكائن نفسه للشاشة العامة ولمحرر الجدولة؛ أما شاشة السجل فتأخذه من الخدمة:

<div dir="ltr">

```java
BackupMessages arabic = BackupMessages.forLocale(Locale.forLanguageTag("ar"));
FxBackupService service = new FxBackupService(manager, arabic);

new BackupDashboardPane(manager, arabic);
new BackupHistoryPane(service);
new ScheduleEditorPane(job.getSchedule(), arabic);
```

</div>

التواريخ والأحجام والأعداد تتبع الـ locale أيضاً، ومعها الأرقام: العربية تُكتب بالأرقام العربية
(١٢٣)، و`ar-u-nu-latn` يُبقي الأرقام الغربية. واللغة التي لا تشحنها المكتبة ترجع إلى الإنجليزية، لا
إلى لغة الجهاز. ويبقى تعبير cron ووقت اليوم من اليسار إلى اليمين كما يُكتبان. ولتغيير صياغة نص أو
إضافة لغة، مرّر bundle خاصاً بك؛ وكل مفتاح لا يوجد فيه يُؤخذ من
[messages.properties](backup-manager-javafx/src/main/resources/io/github/mohamedsalah13/backupmanager/fx/messages.properties)
في المكتبة:

<div dir="ltr">

```java
BackupMessages.forLocale(Locale.FRENCH, ResourceBundle.getBundle("myapp.backup", Locale.FRENCH));
```

</div>

ورسائل التقدم تصل إلى سطر الحالة باللغة نفسها: كل تحديث ترسله المكتبة يحمل اسم خطوته
(`BackupProgress.message()`، أي `ProgressStep` مع معاملاته) بجانب النص الإنجليزي في `detail`. أما
رسالة الخطأ القادمة من قاعدة البيانات أو من خدمة سحابية فتُعرض كما جاءت.

### شاشة إعدادات للمستخدم النهائي

`BackupSettingsPane` تتيح لمستخدم التطبيق أن يختار أين تذهب نسخ المهمة، وكلمة المرور، وعدد النسخ
المحفوظة، وموعد التشغيل، بلا كود ولا YAML. هي تعدّل كائن `BackupSettings` يُحفظ بصيغة JSON، وتُبنى
المهمة منه:

<div dir="ltr">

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

</div>

`applyTo` يضبط الوجهات والتشفير والاحتفاظ والجدولة؛ أما ما يقرره التطبيق، والمصدر أولاً، فيبقى في
الكود. والمهمة تحتاج وجهة، فعند أول تشغيل، قبل أن يُحفظ شيء، اعرض الشاشة قبل تسجيل المهمة. ومثال
سطح المكتب فيه تبويب Settings مبني بهذه الطريقة (`DemoBackupSetup.databaseJob`).

- **الوجهات** هي الأنواع التي يوفرها الـ classpath: مجلد أو مشاركة شبكة من core، وS3 وGoogle Drive
  وDropbox حين تكون موديولاتها موجودة. والوجهة المحفوظة التي اختفى موديولها تبقى كما هي ويُذكر اسمها،
  لا تُحذف. و**اختبار الاتصال** يكتب ملفاً صغيراً ثم يقرؤه ثم يحذفه، خارج خيط JavaFX، ويقول أي خطوة
  فشلت أو كم المساحة الفارغة.
- **لا سر في ملف الإعدادات.** كلمات المرور والمفاتيح السرية والـ tokens تذهب إلى `SecretStore`،
  فيمكن نسخ ملف JSON أو وضعه تحت التحكم بالإصدارات أو إرساله للدعم الفني. و`FileSecretStore` يحفظها
  في ملف لا يقرؤه إلا المستخدم الحالي (على Windows: ACL مالكُه هو مدخلُه الوحيد). والتطبيق الذي لديه
  مخزن اعتمادات خاص به ينفّذ `SecretStore`: ثلاث دوال.
- **كلمة المرور الجديدة تحتفظ بالقديمة.** النسخ الجديدة تُشفَّر بالجديدة، والنسخ السابقة تبقى بالتي
  صُنعت بها، والاستعادة تجرّب كل واحدة. وإيقاف التشفير يحتفظ بكلمة المرور أيضاً، فتبقى النسخ المشفرة
  قابلة للاستعادة. لكن ضياع ملف الأسرار يُضيّع كل نسخة مشفرة: احفظ كلمة المرور في مكان آخر أيضاً.
- **النسخة تُعرف باسم وجهتها.** إعادة تسمية وجهة أو حذفها تترك نسخها في مكانها، لكن التطبيق لا
  يستطيع استعادتها حتى تعود وجهة بهذا الاسم، والشاشة تنبّه إلى ذلك قبل الحفظ. والاحتفاظ لا يمسّها،
  و`backup-manager-cli` يستعيدها من ملفاتها.

`BackupSettings` و`StorageCheck` في core لا في موديول JavaFX، فتستطيع شاشة ويب أو Spring أن تفعل
الشيء نفسه: `StorageCheck.run(provider)` هو اختبار الاتصال.

### تطبيقات سطح المكتب التي لا تعمل طوال الوقت

تطبيق سطح المكتب يكون مغلقاً ليلاً في الغالب، فمهمة موعدها 02:30 لن تعمل أبداً. هذان إعدادان
لذلك:

- **`catchUpIfMissed(true)` على الجدول.** عند بدء الجدولة، إذا كانت آخر نسخة ناجحة للمهمة أقدم من
  آخر موعد كان مستحقاً، تعمل المهمة بعد دقيقة من البدء بدل انتظار الموعد التالي، و
  `catchUpIfMissed(Duration)` يحدد مهلة أخرى. آخر نسخة تُقرأ من الفهرس، فيصح ذلك بين مرات التشغيل،
  والمهمة التي لم تنجح لها نسخة قط تُعد قد فاتها موعدها. وإذا كان الجدول على وشك العمل على أي حال
  فلا يُضاف تشغيل ثانٍ.
- **`backupOnShutdown(maxWait)` على المهمة.** `manager.backupOnShutdown()` ينسخ كل مهمة فيها هذا
  الإعداد، وينتظر كل واحدة هذه المدة على الأكثر. والنسخة التي لم تنتهِ عندها تُوقف وتُسجَّل
  فاشلة، ولا ينتظر الإغلاق بعدها أكثر من عشر ثوانٍ: النسخة التي لم تنتهِ حتى ذلك الحين، لأن وجهة
  علقت أثناء كتابة الـ manifest مثلاً، تُترك لتكمل في الخلفية. وإذا كانت المهمة تنسخ أصلاً، بالتعويض
  مثلاً، يُنتظر ذلك التشغيل بدل نسخها مرتين.

`backupOnShutdown()` لا يعود حتى تنتهي النسخ، فاستدعه خارج خيط JavaFX ما دامت النافذة ظاهرة:

<div dir="ltr">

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

</div>

[مثال سطح المكتب](examples/desktop-javafx) يفعل الأمرين لقاعدة بياناته.

## الإعدادات

### Spring Boot

أضف الـ starter:

<div dir="ltr">

```xml
<dependency>
    <groupId>com.github.MohamedSalah-13.backup-manager-starter</groupId>
    <artifactId>backup-manager-spring-boot-starter</artifactId>
    <version>0.3.0</version>
</dependency>
```

</div>

ثم اضبط كل شيء من `application.yml`. اترك كلمات المرور في متغيرات البيئة:

<div dir="ltr">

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

</div>

`catch-up-if-missed` و`backup-on-shutdown` هما إعدادا قسم «تطبيقات سطح المكتب التي لا تعمل طوال
الوقت»، و`catch-up-delay` يغيّر الدقيقة. نسخ الإغلاق تعمل عند إغلاق الـ context، والـ backup manager
ومصدر البيانات ما زالا قائمين، مهمة بعد أخرى. اجعل `shutdown-max-wait` أقل مما يوقف العملية من
الخارج، مثل مهلة الثلاثين ثانية التي يعطيها Kubernetes افتراضياً. أما `run-on-startup: true` فأمر
مختلف: ينسخ كل المهام عند كل تشغيل، فات الموعد أم لم يفت.

و`restore-test` يأخذ حقول `schedule` نفسها ومعها `method`؛ انظر
[اختبر الاستعادة، لا النسخ فقط](#اختبر-الاستعادة-لا-النسخ-فقط).

`BackupManager` يصبح bean عادياً:

<div dir="ltr">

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

</div>

### Actuator

مع `spring-boot-actuator` على الـ classpath:

- `GET /actuator/health` ← مدخل `backup` يصبح `DOWN` إذا فشل آخر تشغيل، أو إذا مضى على آخر
  نسخة ناجحة أكثر من `backup.actuator.stale-after` (افتراضياً يومان)، **أو** إذا فشل آخر اختبار
  استعادة للمهمة
- `GET /actuator/backup` ← حالة كل مهمة، مع آخر اختبار استعادة لها وموعد الاختبار التالي
- `GET /actuator/backup/{job}` ← سجل المهمة، وكل نسخة مع اختبار استعادتها
- `POST /actuator/backup/{job}` ← تشغيل نسخة الآن؛ والرد فيه `started: false` مع السبب إن كانت
  المهمة مشغولة

> نقطة النهاية تُشغّل نسخاً احتياطية، فاعرضها على منفذ إدارة محمي فقط.
> الاستعادة غير متاحة عبر HTTP عمداً.

### التنبيهات

النسخة الاحتياطية التي تفشل بصمت هي الطريق المعتاد لضياع البيانات. أضف `backup-manager-notify`
وحدّد أين يُرسَل الخبر:

<div dir="ltr">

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

</div>

تُرسَل خمسة أحداث، كلها ما لم تختر `events: [failed, stale]` بعضها:

| الحدث | متى |
|---|---|
| `failed` | فشل تشغيل، أو أوقفته مهلته |
| `partial` | حُفظ التشغيل على بعض الوجهات فقط؛ والرسالة تسمّي الوجهات التي رفضته |
| `recovered` | نجح تشغيل بعد تشغيل سابق لم ينجح، والحكم من الفهرس، فيصح بعد إعادة التشغيل أيضًا |
| `stale` | لم تنجح أي نسخة للمهمة لمدة أطول من `stale-after`، ويُفحص ذلك كل 15 دقيقة |
| `restore-test-failed` | لم تنجح استعادة نسخة عند [اختبارها](#اختبر-الاستعادة-لا-النسخ-فقط) |

المهمة التي لا تعمل أصلًا لا تُطلق أي حدث، ولهذا يُفحص التقادم بمؤقت خاص به. وتُبلَّغ المهمة
المتقادمة مرة واحدة، ثم لا تُبلَّغ ثانية إلا بعد أن تنجح لها نسخة ثم تتقادم من جديد.

الإرسال يتم على خيط مستقل: القناة البطيئة أو المعطلة لا تؤخر أي نسخة ولا تُفشلها. والقناة التي
تفشل تُجرَّب مرة أخرى بعد دقيقة، ثم يُسجَّل الفشل. وبدون الموديول، القناة المضبوطة توقف التطبيق
وتذكر التبعية الواجب إضافتها، بدل أن تبقى صامتة.

بدون Spring ابنِه بنفسك، وأغلقه قبل الـ manager:

<div dir="ltr">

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

</div>

احتفظ بالـ tokens وكلمات المرور وروابط الـ webhook في متغيرات البيئة، ولا يظهر أي منها في سطر
log أو رسالة خطأ. ولا يُرسَل البريد إلا عبر اتصال مشفّر بخادم تطابق شهادته اسمه، إلا إذا طُلب
`security: none` لخادم ترحيل على نفس الشبكة.

### اختبر الاستعادة، لا النسخ فقط

نسخة احتياطية لم يقرأها أحد ليست شبكة أمان بل فرضية. أعطِ المهمة اختبار استعادة بجدول خاص به،
فتُختبر عليه أحدث نسخة قابلة للاستعادة:

<div dir="ltr">

```java
BackupJob.builder("main-db")
        // ...
        .restoreTest(Schedule.weeklyOn(DayOfWeek.SUNDAY, 4, 0), RestoreTest.Method.SCRATCH)
```

</div>

- **`READ`**، وهو الافتراضي إن لم تُذكر طريقة: ينزّل النسخة ويتحقق من الـ checksum ويفك تشفيرها
  وضغطها ويقرأها عبر المصدر كاملة بدون كتابة أي شيء.
- **`SCRATCH`**: يستعيدها فعلًا إلى قاعدة بيانات مؤقتة بجانب القاعدة الحقيقية، ثم يحذف تلك القاعدة
  أيًّا كانت نتيجة الاختبار. على MySQL وMariaDB اسمها `bm_restore_test_` يليه اثنا عشر رقمًا
  ست عشريًا، فيلزم أن يُسمح للحساب بإنشائها وحذفها:
  ``GRANT ALL ON `bm\_restore\_test\_%`.* TO 'backup_user'@'%'``. ونسخة H2 المأخوذة كسكربت SQL
  تُستعاد إلى قاعدة في الذاكرة. وأي نسخة أخرى، مثل الملفات أو SQLite أو أرشيف H2 بصيغة ZIP،
  تُقرأ كاملة بدلًا من ذلك، وتقول النتيجة `READ`.

النتيجة، `RestoreTest` فيه وقت الاختبار وهل نجح وطريقته ومدته وسبب فشله، تُحفظ على سجل النسخة وفي
الفهرس، فيجيب `manager.lastRestoreTest("main-db")` عن سؤال «متى نجحت استعادة آخر مرة؟» حتى بعد
إعادة التشغيل. ويصل الـ listeners الحدث `onRestoreTested`، ويُرسَل الاختبار الفاشل تنبيهًا
`restore-test-failed`، ويصبح health في Actuator `DOWN` حتى ينجح اختبار، ويعرض سجل JavaFX النتيجة
بجانب كل نسخة. والاختبار لا يعطّل المهمة: النسخ يعمل أثناءه ولا تُتخطى أي نسخة. و`catchUpIfMissed`
يعمل كما يعمل مع النسخ.

ولاختبار نسخة الآن: `manager.testLatestRestore("main-db", progress)`، أو
`manager.testRestore(recordId, RestoreTest.Method.SCRATCH, progress)` لنسخة بعينها.

### أنواع النسخ

| النوع | المحتوى | الاستعادة |
|---|---|---|
| `FULL` | كل شيء | مستقلة |
| `INCREMENTAL` | ما تغيّر منذ آخر نسخة | تُعيد تشغيل السلسلة كاملة |
| `DIFFERENTIAL` | ما تغيّر منذ آخر `FULL` | تحتاج الـ `FULL` + هذه |

مصادر قواعد البيانات تدعم `FULL` فقط (الـ dump المنطقي دائماً لقطة كاملة). مصدر الملفات يدعم
الثلاثة. إذا طُلبت نسخة تزايدية ولا توجد نسخة أساس، تُرقّى تلقائياً إلى `FULL`.

المهمة التزايدية أو التفاضلية يجب أن تُنهي سلسلتها دورياً. `fullEvery(n)` يجعل كل تشغيل رقم n
نسخة كاملة:

<div dir="ltr">

```java
BackupJob.builder("documents")
        .source(new FileSystemBackupSource(Path.of("C:/MyApp/documents")))
        .destination(new LocalStorageProvider("disk", Path.of("D:/backups/docs")))
        .defaultType(BackupType.INCREMENTAL)
        .fullEvery(7)                       // نسخة كاملة ثم ست نسخ تزايدية
        .retention(RetentionRule.keepLast(14))
        .build();
```

</div>

<div dir="ltr">

```yaml
backup:
  jobs:
    user-documents:
      type: INCREMENTAL
      full-every: 7
```

</div>

بدونه تمدّ المهمة سلسلة واحدة إلى ما لا نهاية: كل النسخ تبقى قابلة للاستعادة، لكن الاحتفاظ
لا يستطيع حذف أي شيء من تلك السلسلة.

### سياسات الاحتفاظ

<div dir="ltr">

```java
RetentionRule.keepLast(10)
RetentionRule.maxAgeDays(90)
RetentionRule.gfs(7, 4, 12, 3)   // 7 يومية، 4 أسبوعية، 12 شهرية، 3 سنوية
RetentionRule.keepLast(5).setMaxAge(Duration.ofDays(30)).setMinimumKept(3)
```

</div>

`minimumKept` أرضية تُطبَّق أخيراً — لا يمكن لأي قاعدة أخرى النزول تحتها.

## القرارات التصميمية

### التشفير: AES-256-GCM على شكل chunks

`CipherOutputStream` مع GCM غير مناسب للنسخ الاحتياطي: الوسم يُتحقق منه في النهاية فقط،
فملف بحجم عدة جيجابايت يجب تحميله كاملاً في الذاكرة أو الوثوق به أعمى — وبعض إصدارات JDK
تبتلع فشل الوسم تماماً.

هنا يُختم كل chunk بحجم 1 ميجابايت على حدة:
- استهلاك ذاكرة ثابت مهما كبر الملف
- التلف يُكتشف داخل chunk واحد
- الترويسة ورقم الـ chunk وعلامة "آخر chunk" تدخل كلها في AAD لكل chunk، على طريقة STREAM.
  فالعبث بالترويسة وإعادة الترتيب والبتر كلها تُكتشف، ومنها ملف بُتر عمداً عند حد chunk، ولا
  يُقبل أي شيء بعد آخر chunk.
- النسخة الفارغة تحمل هي أيضاً chunk مختوماً، فكلمة المرور الخاطئة تُكتشف حتى عندها

اشتقاق المفتاح: PBKDF2-HMAC-SHA256 بـ 600,000 تكرار، وهو رقم OWASP لـ SHA-256. عدد التكرارات
يُخزَّن في الملف، فتغيير الافتراضي لا يُعطّل النسخ القديمة أبداً.

هذه الصيغة 2، وتُكتب منذ 0.2.0. النسخ التي كتبها 0.1.0 بالصيغة 1 وما زالت تُستعاد. الصيغة 1 كانت
تُنهي الملف بإطار لا يغطيه أي وسم، فملف بُتر عند حد chunk قد يمر من فك التشفير؛ لكن الـ SHA-256
الذي يحفظه الفهرس لكل نسخة ما زال يكشف ذلك في الاستعادة العادية.

> **إذا ضاعت كلمة المرور فالنسخ غير قابلة للاسترجاع — بالتصميم.** خزّنها منفصلة عن النسخ.

### النسخ المرحلي قبل الرفع

الملف يُكتب محلياً أولاً ثم يُرفع:
- الـ checksum معروف قبل نشر أي شيء
- الوجهة الثانية تكلّف نسخة إضافية، لا عملية dump إضافية على قاعدة البيانات
- الوجهة التي ترفض الملف يُعرض عليها من جديد، دون لمس قاعدة البيانات

### إعادة المحاولة: كل خطوة وحدها

`maxRetries` (الافتراضي 2) و`retryDelay` (الافتراضي 30 ثانية) يُطبَّقان على كل خطوة منفصلة. الـ
dump الفاشل يُعاد من البداية. والوجهة التي ترفض الملف تُحاوَل من جديد، وحدها، من الملف المرحلي
نفسه، بعد انتهاء الوجهات السليمة. وينتهي التشغيل بسجل واحد مهما احتاج؛ والخاصية `dumpAttempts`
على السجل تذكر عدد محاولات الـ dump. خطأ الإعدادات لا يُعاد.

### تشغيل واحد في كل وقت لكل مهمة

ما دامت المهمة تنسخ أو تستعيد، تُرفض أي نسخة أو استعادة أخرى لها بـ `BackupException.Busy`، ولا
يُوضع شيء في طابور. عمليتا dump لنفس المهمة تكتبان الملف نفسه، والاستعادة تكتب فوق البيانات التي
تُنسخ. `backupAsync` تحجز المهمة قبل أن تعود، فتصبح `isRunning` صحيحة فوراً وتُرفض الضغطة الثانية
فوراً. وإلغاء الـ future الذي تعيده يلغي التشغيل، سواء كان ما زال في الطابور أو بدأ. والتشغيل
المجدول الذي يجد المهمة مشغولة يُتخطى، و`backupAll` تترك المهمة المشغولة. والمهام
المختلفة ما زالت تعمل جنباً إلى جنب.

### المهلة توقف التشغيل المعلّق

`timeout` (الافتراضي 6 ساعات) يحدّ التشغيل كله، بما فيه إعادة المحاولة والانتظار. عند المهلة
يُلغى التشغيل ويُسجَّل `FAILED` برسالة "Timed out after …". والإلغاء بـ `cancel(job)` يمر بالطريق
نفسه ويُسجَّل `CANCELLED`:

1. يُرفع علم الإلغاء؛ والمصادر تفحصه بين وحدات العمل.
2. تُنفَّذ إجراءات الإلغاء الخاصة بالمصدر فوراً من خيط آخر: الـ dump عبر JDBC يقطع اتصاله، و
   `mysqldump` تُقتل مع كل عملية بدأتها. القراءة التي تنتظر جدولاً مقفولاً لا تعود وحدها، وJava
   لا تستطيع مقاطعة قراءة من socket.
3. المصدر الذي ما زال يعمل بعد 5 ثوانٍ يُقاطَع خيطه (interrupt).

بعد تخزين كل النسخ والتحقق منها لا تعود المهلة مطبّقة، فلا يُسجَّل فاشلاً تشغيلٌ نسخه في أمان
لأنه تأخر في لحظاته الأخيرة.

### الوجهات المتعددة لا تُسقط بعضها

فشل وجهة واحدة يعطي الحالة `PARTIAL` مع الاحتفاظ بالنسخ الناجحة، لا `FAILED`.
لتغيير ذلك: `requireAllDestinations(true)`.

### التشغيلات الفاشلة لا تستهلك حصة الاحتفاظ

مع `keepLast=7`، أسبوع من الفشل لن يطرد آخر نسخة سليمة. وسياسات الاحتفاظ تعمل باتحاد ما
تريد **الإبقاء** عليه، فتفعيل قاعدة إضافية لا يمكن أن يحذف أكثر — فقط أقل.

### الاحتفاظ لا يكسر السلاسل

النسخة التي ما زالت نسخة تزايدية أو تفاضلية باقية تُستعاد عبرها لا تُحذف أبداً، مهما اختارت
السياسة — حتى لو كانت `RetentionPolicy` من كتابتك. السلسلة تُحذف كاملة عندما لا تبقى نسخة
تعتمد عليها.

### ملف manifest بجانب كل نسخة

الفهرس (`catalog.json`) موجود على الجهاز الذي تُنسخ بياناته، وهو نفسه الجهاز الذي يجب أن تنجح
الاستعادة بدونه. لذلك يُكتب بجانب كل نسخة على كل وجهة ملف صغير `<artifact>.manifest.json`
يحمل مدخلها في الفهرس: الضاغط، الـ checksum، رابط السلسلة، التواريخ.

الـ manifest يُكتب نصاً صريحاً حتى لو كانت النسخة مشفّرة. لا يحتوي كلمة مرور ولا مفتاحاً، لكنه
يُظهر اسم المهمة والأحجام والأوقات. الاحتفاظ و`deleteBackup` يحذفانه مع النسخة.

### التحقق بعد التخزين

مفعّل افتراضياً: يعيد تنزيل كل نسخة مخزّنة ويقارن الـ checksum. هذا هو الفرق بين
"استدعاء الرفع رجع بنجاح" و"البايتات موجودة فعلاً وصحيحة". يكلّف تنزيلاً كاملاً لكل وجهة —
عطّله بـ `verifyAfterStore(false)` للملفات الضخمة على وصلات محدودة.

### MySQL بدون أدوات مثبتة

`Strategy.AUTO` يبحث عن `mysqldump`، وإن لم يجده يولّد الـ dump عبر JDBC خالص.
هذا ما يجعل المكتبة تعمل على جهاز عميل مثبَّت من MSI بدون أدوات MySQL.

الأدوات قد تكون أدوات MySQL أو أدوات MariaDB. الأسماء واحدة لكن الخيارات لم تعد واحدة، والأداة
ترفض أن تعمل إذا رأت خياراً لا تعرفه، فالمكتبة تقرأ مخرجات `--version` وتبني سطر الأوامر للنوع
والإصدار الموجودين. والسجل يذكر أيهما كان (`dumpTool`، مثل `MariaDB 10.11`).

- إذا كانت `mysqldump` مثبتة لكنها فشلت قبل أن تكتب شيئاً (طريقة دخول لا تدعمها، أو خيار ترفضه)،
  يأخذ `AUTO` تلك النسخة عبر JDBC ويسجّل ما قالته الأداة على السجل (`nativeToolError`). أما
  `Strategy.NATIVE_TOOL` فلا يفعل ذلك أبداً: يفشل.
- بعض تثبيتات MariaDB الحديثة (صورة Docker الرسمية 11.4 مثلاً) فيها `mariadb-dump` و`mariadb`
  فقط، بدون الأسماء القديمة. عندها لا يجد `AUTO` الأداة `mysqldump` فيستخدم JDBC. لاستخدام
  الأدوات سمِّها:
  `config.setMysqldumpPath("mariadb-dump").setMysqlClientPath("mariadb")`.

كلمات المرور لا تُمرَّر أبداً كوسيط سطر أوامر (مرئية في قائمة العمليات لكل مستخدم)، بل عبر
ملف خيارات. هذا الملف يُنشأ فارغاً، ويُحصر بمالكه (الصلاحيات 0600، أو على ويندوز قائمة صلاحيات
لا تحوي إلا المالك)، ثم تُكتب فيه كلمة المرور، ويُحذف عند انتهاء الأداة. والقيم فيه بين علامتي
اقتباس، فيمكن أن تحتوي كلمة المرور `#` أو علامات اقتباس أو `\` أو مسافات.

الـ dump عبر JDBC يقرأ كل الجداول في معاملة واحدة بمستوى `REPEATABLE READ` تُفتح
`WITH CONSISTENT SNAPSHOT`، وهي المقابل لـ `mysqldump --single-transaction`. يستطيع التطبيق أن
يستمر في الكتابة أثناء النسخ: الـ dump يحمل القاعدة كما كانت في لحظة واحدة، فلا تخرج فاتورة بلا
بنودها.

- اللقطة تشمل الجداول التي تدعم المعاملات فقط (InnoDB). جداول MyISAM و MEMORY وما شابهها تدخل
  الـ dump أيضاً، لكن كل جدول منها كما كان لحظة قراءته. أسماؤها تُسجَّل على السجل
  (`nonTransactionalTables`) وفي الـ log.
- كما في `mysqldump --single-transaction`، اللقطة لا تعزل الـ dump عن `ALTER TABLE` و
  `DROP TABLE` و `RENAME TABLE` و `TRUNCATE TABLE`. نفّذ تغييرات الهيكل خارج وقت النسخ.
- مع `MySqlConfig.fromDataSource(...)` يستعير الـ dump اتصالاً من الـ pool الخاص بتطبيقك ويعيده
  بإعدادات autocommit ومستوى العزل كما كانت.
- الـ procedures والـ functions تُكتب قبل الـ views، وكل view بعد الـ views التي تقرأ منها، لأن
  السيرفر يتحقق مما تشير إليه الـ view عند إنشائها.

الاستعادة على سيرفر ليس فيه القاعدة، كسيرفر جديد بعد فقد القديم، تنشئها أولاً بـ `utf8mb4` في
المسارين، وعندها يحتاج الحساب صلاحية `CREATE`. والاستعادة عبر JDBC باسم آخر
(`setTargetOverride`) لا تحتاج وجود القاعدة الأصلية، وتعيد اتصال الـ pool موجّهاً إلى القاعدة
التي كان عليها.

### الملفات التي تتعذّر قراءتها

ملف مقفول من برنامج آخر، أو يتغيّر أثناء قراءته، لا يُفشل نسخة الملفات:

- الملف الذي يتعذّر فتحه أو قراءته يُترك خارج النسخة، ويُسجَّل اسمه على السجل
  (`skippedFiles` و`skippedFileCount`) وفي الـ log.
- الملف الذي يصغر، أو تتوقف قراءته في منتصفه، يُكمَّل بأصفار إلى الحجم الذي أُدرج به ويُسجَّل
  في `incompleteFiles`. هذا ما يفعله GNU tar، ويُبقي كل ما بعده في الأرشيف مقروءاً. والملف الذي
  يكبر يُقطع عند حجمه المُدرج.
- النسخة التزايدية أو التفاضلية التالية تأخذ النوعين من جديد مهما كان تاريخ تعديلهما، فالملف
  المقفول يوم الاثنين لا يبقى غائباً بصمت حتى النسخة الكاملة القادمة.

النسخة التي فيها ملفات متخطاة تبقى حالتها `SUCCESS`. راجع `record.getAttributes()` إن كان كل ملف
مهماً.

### SQLite: لا تنسخ الملف مباشرة

نسخ ملف `.db` أثناء الكتابة يعطي نسخة غير متسقة، ومع WAL فإن آخر التغييرات في ملف منفصل
يفوته النسخ الساذج. المكتبة تستخدم `VACUUM INTO` الذي يكتب نسخة متسقة ومكتملة بينما تبقى
القاعدة مفتوحة للقراءة.

## التوسّع

كل شيء خلف واجهة. لإضافة وجهة تخزين جديدة (FTP، SFTP، Azure Blob):

<div dir="ltr">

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

</div>

ثم `.destination(new SftpStorageProvider(...))`. المحرك لا يحتاج أي تعديل.

لإضافة مصدر جديد (PostgreSQL، MongoDB) نفّذ `BackupSource` — الواجهة متماثلة عمداً:
`dump` تكتب الحمولة، و`restore` تقرأها. الضغط والتشفير والـ checksum والتوزيع والاحتفاظ كلها
مسؤولية المحرك. وإن كان الـ dump قد يتوقف على شيء خارج حلقتك (socket، عملية خارجية)، فسجّل ما
يحرّره، ليصل إليه الإلغاء أو انتهاء المهلة:

<div dir="ltr">

```java
try (Connection connection = open();
     BackupContext.CancelRegistration onCancel = ctx.onCancel(() -> abort(connection))) {
    ...
}
```

</div>

ولعرض وجهة في شاشة الإعدادات، نفّذ `DestinationType` بجانب الـ `StorageProvider` الخاص بها:
معرّف، واسم، وحقولها (نص، أو سر، أو مجلد، أو ملف، أو خيار)، و`create` الذي يصنع الـ provider مما
أُدخل. واذكرها في
`META-INF/services/io.github.mohamedsalah13.backupmanager.core.settings.DestinationType`، فيعرضها كل
تطبيق فيه الموديول على الـ classpath. والحقل المعلَّم `SECRET` يذهب إلى مخزن الأسرار، لا إلى ملف
الإعدادات أبداً.

لإضافة ضاغط: نفّذ `Compressor` وسجّله بـ `Compressors.register(...)` عند بدء التطبيق —
المعرّف المخزَّن في السجل هو ما يُستخدم عند الاستعادة، فالنسخ القديمة تبقى قابلة للقراءة.

## الاختبارات

452 اختباراً، منها:
- دورة تشفير كاملة على 5 ميجابايت، كلمة مرور خاطئة، عبث بالبايتات، عبث بالترويسة، ملف مبتور
- ملف بُتر عند حد chunk مع نهاية مزوّرة، ونسخة فارغة بكلمة مرور خاطئة، وملفات بالصيغة 1 كتبها
  0.1.0 وما زالت تُفك
- 18 اختبار cron يشمل النطاقات الملتفة، `L`، الانتقال الصيفي، أسماء الأيام والشهور
- نسخ واستعادة فعليان لقواعد SQLite و H2 حقيقية بصفوف حقيقية
- لقطة SQLite متسقة أثناء وجود معاملة غير مُثبتة مفتوحة
- تقطيع SQL مع `DELIMITER` وفواصل منقوطة داخل النصوص والتعليقات
- فشل وجهة واحدة، فشل كل الوجهات، سلاسل تزايدية، كشف التلف
- وجهة تعود في محاولتها الثالثة، ووجهة تبقى متوقفة: dump واحد وسجل واحد في الحالتين
- نسخة ثانية، واستعادة أثناء نسخ، ونسخ أثناء استعادة لنفس المهمة، وكلها تُرفض؛ وإلغاء يصل إلى
  التشغيل الصحيح
- تشغيل يتجاوز مهلته: مصدر متوقف، ومصدر لا يستجيب للمقاطعة، وdump ينتظر جدولاً قفله اتصال آخر على
  MySQL وعلى MariaDB، و`mysqldump` معلّقة
- تعويض الموعد الفائت: موعد يومي فات والتطبيق مغلق وآخر لم يفت، ونسخة يدوية بعد الموعد، وآخر
  تشغيل فاشل، وتعويض يسبقه الجدول، وفاصل ثابت، وفهرس تتعذّر قراءته
- نسخة عند الإغلاق تُوقف حين تنفد مهلتها، وأخرى علقت على وجهة بعد تخزين نسختها فلا تؤخر الإغلاق،
  ومهمة مشغولة يُنتظر تشغيلها بدل نسخها مرتين، وإغلاق context لـ Spring دون إغلاق context تابع له
- الاحتفاظ مع السلاسل التزايدية: أساس النسخة الباقية يبقى، والسلسلة المنتهية تُحذف كاملة
- نسخ ملفات مع ملف مقفول بقفل ويندوز حقيقي، وملف يصغر أو يكبر أو تفشل قراءته في منتصفه،
  وملف متخطى تأخذه النسخة التزايدية التالية
- استعادة سلسلة تزايدية أو تفاضلية من نسخ الملفات: الملف الذي تغيّر بعد النسخة الكاملة يعود بآخر
  نسخة منه، والملف الموجود في الهدف قبل الاستعادة يبقى ما لم تطلب الاستعادة استبدال الموجود
- dump عبر JDBC لسيرفر MySQL حقيقي واتصال آخر يثبّت فواتير وبنودها بلا توقف: القاعدة المستعادة
  ليس فيها فاتورة بلا بنودها
- الشيء نفسه على سيرفر MariaDB، بالـ driver الخاص بـ MySQL وبالـ driver الخاص بـ MariaDB
- نسخ واستعادة عبر `mysqldump` وأداة `mysql` المثبتتين، على MySQL وعلى MariaDB، و`mysqldump`
  فاشلة يحل محلها الـ dump عبر JDBC
- فقد الفهرس ثم إعادة بنائه من الوجهة والاستعادة — ومنها سلسلة تزايدية مشفّرة، وقرص نسخ عاد
  تحت مسار مختلف
- قاعدة MySQL أو MariaDB كاملة عبر كل مسار dump ثم إليها على سيرفر لم تعد فيه: نصوص عربية
  وحروف خارج الـ BMP، و BLOB فيه كل قيم البايت، و trigger يجب ألا يعمل مرتين، و procedure و
  function و view مبنية على view
- وجهة S3 أمام سيرفر S3: رفع multipart، ورفع فاشل لا يترك أجزاءً خلفه، وقائمة أطول من صفحة واحدة
- Google Drive و Dropbox عبر مكتباتهما الحقيقية أمام نسخ مزيفة من الـ HTTP API الخاص بهما: رفع
  على أجزاء ورفع قابل للاستئناف، وتقسيم النتائج إلى صفحات، وأسماء فيها علامات اقتباس، وتجاوز حد
  الطلبات وأخطاء السيرفر التي تعيد المهمة محاولتها
- إعادة بناء الفهرس من S3 و Google Drive و Dropbox والاستعادة منه
- `FxBackupService` على JavaFX بلا شاشة: كل تغيير على الـ FX thread، والـ handler الصحيح لكل
  نتيجة، والإلغاء
- الشاشات بالعربية: من اليمين إلى اليسار مع بقاء حقل cron ووقت اليوم من اليسار إلى اليمين، وكل
  نص مترجم بنفس المعاملات، والتواريخ والأحجام بالأرقام العربية
- التنبيهات: بريد عبر محادثة SMTP حقيقية بـ STARTTLS وبـ TLS مباشر، مع رفض خادم شهادته باسم
  خادم آخر، ودون كلمة المرور في أي رسالة خطأ؛ وwebhook وTelegram أمام خادم HTTP محلي؛ وعودة
  للعمل تُلاحَظ رغم أن الاحتفاظ حذف التشغيل الفاشل، ومهمة متقادمة تُبلَّغ مرة واحدة، وقناة معلّقة
  لا تؤخر أي نسخة
- اختبارات الاستعادة: نسخة تالفة يفشل اختبارها ويُحفظ السبب، واختبار إلى قاعدة مؤقتة على MySQL
  وMariaDB وH2 تُحذف أيًّا كانت النتيجة وتبقى القاعدة الحقيقية كما هي، ونسخة يحذفها الاحتفاظ أثناء
  اختبارها تبقى محذوفة، ونسخة تُؤخذ أثناء الاختبار، واختبار فائت يُعوَّض من الفهرس
- الأداة المستقلة على نسخ صنعتها المكتبة، بلا فهرس: تحقق واستعادة بكلمة مرور من البيئة أو مكتوبة
  عند السؤال، وكلمة مرور خاطئة، وبايت متغيّر، ومفتاح خام، وملف ZIP لا يُتحقَّق من آخر chunk مشفّر
  فيه إلا بالقراءة حتى النهاية، واستخراج لا يكتب فوق أي ملف غير ملف الناتج، وسلسلة تزايدية تُعرف
  من ملفات الـ manifest، ونسخة بلا manifest، وهدف فيه بيانات يُرفض، وقاعدة MySQL تُستعاد على سيرفر
  ليست عليه، وكلمات مرور مرفوضة على سطر الأوامر

<div dir="ltr">

```bash
mvn test
```

</div>

ثمانية وثلاثون منها تحتاج سيرفراً حقيقياً: اثنان وعشرون لـ MySQL وستة عشر لـ MariaDB. تشغّل `mysql:8.4`
و`mariadb:11.4` في Docker إن كان Docker يعمل، وهذا يأخذ بضع دقائق، أو تستخدم سيرفرات عندك،
وتُتخطى إن لم يوجد أي منهما:

<div dir="ltr">

```bash
mvn test -Dbackup.test.mysql=localhost:3306 -Dbackup.test.mysql.user=root -Dbackup.test.mysql.password=...
mvn test -Dbackup.test.mariadb=localhost:3307 -Dbackup.test.mariadb.user=root -Dbackup.test.mariadb.password=...
```

</div>

يجب أن يملك الحساب صلاحية إنشاء قواعد البيانات وحذفها. كل اختبار يعمل في قاعدة خاصة به اسمها
`bm_test_...` ويحذفها بعد انتهائه. واختبارات أدوات سطر الأوامر تحتاج أيضاً `mysqldump` و`mysql`
مثبتتين؛ `-Dbackup.test.mysqldump=...` و`-Dbackup.test.mysqlclient=...` يحددان مكانهما إن لم
تكونا على `PATH`.

واختبارات S3 السبعة تشغّل `adobe/s3mock` في Docker بالطريقة نفسها، أو تعمل أمام خدمة متوافقة مع
S3 تحددها أنت، كـ MinIO مثلاً: `-Dbackup.test.s3=http://host:port` مع
`-Dbackup.test.s3.user=...` و`-Dbackup.test.s3.password=...`.

الـ [CI](.github/workflows/ci.yml) يشغّل `mvn -B verify` بـ JDK 21 على كل pull request وبعد كل دمج
في `main`، على جهازين:

- **Ubuntu** يشغّل كل شيء، ومنه اختبارات MySQL و MariaDB و S3 في Docker.
- **Windows** يشغّل الاختبارات الخاصة بويندوز، مثل الملف المقفول بقفل ويندوز حقيقي. والـ Docker
  عليه لا يشغّل إلا حاويات ويندوز، فتتخطى اختبارات قواعد البيانات و S3 نفسها هناك.

وعند فشل البناء تُرفق تقارير الاختبارات بالتشغيل لمدة 14 يوماً.

Google Drive و Dropbox مختبَرتان أمام نسخ مزيفة تتبع توثيق الـ HTTP API الخاص بهما، لا أمام
الخدمتين نفسيهما، فأي تغيير من جهتهما لا يظهر هنا. وأدوات سطر الأوامر الخاصة بـ MariaDB جُرّبت
يدوياً على MariaDB 11.4، لا باختبار آلي.

## ملاحظات تشغيلية

**اختبر الاستعادة، لا النسخ فقط.** نسخة احتياطية لم يقرأها أحد ليست شبكة أمان بل فرضية: أعطِ
كل مهمة [اختبار استعادة](#اختبر-الاستعادة-لا-النسخ-فقط).

**الاستعادة بعد فقد الجهاز.** اضبط المهمة نفسها على الوجهة الباقية — نفس اسم المهمة، ونفس
كلمة مرور التشفير إن وُجدت — ثم أعد بناء الفهرس واستعد كالمعتاد:

<div dir="ltr">

```java
BackupManager manager = BackupManager.builder()
        .storageRoot(Path.of("C:/ProgramData/MyApp/backups"))   // جديد وفارغ
        .job(sameJobAsBefore)
        .build();

CatalogRebuilder.Result result = manager.importFromDestinations("main-db");
manager.restoreLatest("main-db", ProgressCallback.NOOP);
```

</div>

`result` يذكر ما استُورد، وسطراً لكل manifest تعذّرت قراءته. استدعاؤه على فهرس سليم لا يغيّر
شيئاً. النسخ المأخوذة قبل وجود الـ manifest ليس لها واحد، فتُستعاد من الفهرس الأصلي فقط.

**الاستعادة بدون التطبيق.** `backup-manager-cli` لا يحتاج إلا ملف النسخة، وملف
`.manifest.json` الذي بجانبه، وكلمة المرور. ابنِه مرة واحدة واحتفظ بالـ jar مع النسخ: يوم
تحتاجه قد يكون الجهاز القادر على بنائه هو الجهاز الذي فُقد.

<div dir="ltr">

```bash
mvn -pl backup-manager-cli -am package -DskipTests
```

</div>

هذا يكتب `backup-manager-cli/target/backup-manager-cli-<version>-all.jar`، وفيه drivers
لـ SQLite وH2 وMySQL، ولا يحتاج إلا Java 21:

<div dir="ltr">

```bash
java -jar backup-manager-cli-all.jar inspect orders-20261203-020000.sql.gz.enc
java -jar backup-manager-cli-all.jar verify  orders-20261203-020000.sql.gz.enc
java -jar backup-manager-cli-all.jar extract orders-20261203-020000.sql.gz.enc -o orders.sql
java -jar backup-manager-cli-all.jar restore orders-20261203-020000.sql.gz.enc --to jdbc:mysql://localhost:3306/orders --db-user root
```

</div>

| الأمر | ما يفعله |
|---|---|
| `inspect` | يعرض ما هي النسخة: المهمة والتاريخ والمصدر والنوع والضاغط وطريقة التشفير والـ checksum. لا يحتاج كلمة مرور |
| `verify` | يقارن الـ checksum بالـ manifest، ثم يفك التشفير والضغط حتى النهاية، فيُتحقَّق من كل chunk مشفَّر |
| `extract` | يكتب المحتوى بعد فكّه: سكربت `.sql`، أو `.tar` للملفات، أو قاعدة SQLite بصيغة `.db`، أو `.zip` لـ H2 |
| `restore` | يستعيد إلى هدف، ومعه كل نسخة تبني عليها النسخة التزايدية، من الأقدم إلى الأحدث |

ما يسمّيه `--to` يتوقف على ما صنع النسخة: مجلد للملفات ولـ Derby، وملف قاعدة بيانات لـ SQLite،
و JDBC URL لـ H2 (`jdbc:h2:file:D:/data/orders`) ولـ MySQL أو MariaDB مع `--db-user`. قاعدة MySQL
غير الموجودة تُنشأ. والهدف الذي فيه بيانات يُرفض ما لم يُعطَ `--replace`.

كلمات المرور لا تؤخذ من سطر الأوامر أبدًا، فهناك يقرؤها كل مستخدم للجهاز في قائمة العمليات؛
و`--password` مرفوض. كلمة مرور النسخة من `BACKUP_PASSWORD` (أو من المتغير الذي يسمّيه
`--password-env`)، والمفتاح الخام من `BACKUP_KEY` بصيغة Base64 أو من `--key-file`، وكلمة مرور
حساب قاعدة البيانات من `BACKUP_DB_PASSWORD`؛ وإن لم يكن المتغير موجودًا تسأل الأداة عنها دون
إظهار ما يُكتب.

وبدون الـ manifest تُقرأ النسخة أيضًا: الضاغط من اسم الملف، والتشفير من أول بايتاته. لكن لا
يوجد checksum للمقارنة حينها، و`restore` يحتاج `--type` (`files` أو `sqlite` أو `h2` أو `derby`
أو `mysql`). النسخة التزايدية تحتاج كل نسخ سلسلتها، مع ملفات الـ manifest، في المجلد نفسه.
الأداة تقرأ ملفات محلية فقط: نزّل النسخة والـ manifest من S3 أو Google Drive أو Dropbox بأدواتها
أولًا. رمز الخروج 0 عند النجاح، و1 حين تتعذّر قراءة النسخة (كلمة مرور خاطئة، ملف تالف)، و2 حين
يُكتب الأمر خطأ.

**مجلد العمل** (`storageRoot/work`) يحتاج مساحة تكفي أكبر ملف تنتجه أضخم مهمة، ويحتوي
بيانات غير مشفَّرة أثناء التشغيل. يُنظَّف عند بدء التطبيق تحسباً لتعطّل سابق.

**المنطقة الزمنية:** ثبّت `zone` في الجدولة إذا كانت النسخ يجب أن تتوافق مع تقويم عمل محدد
بدل إعدادات الخادم.

**النشر على Maven Central:** النطاق `io.github.mohamedsalah13` يحتاج إثبات ملكية حساب GitHub
المطابق أثناء توثيق الـ namespace. الـ groupId يسقط الشرطة من `MohamedSalah-13` لأن أسماء
الـ packages في Java لا تقبلها — راجع ذلك مع Sonatype، أو استخدم نطاقاً تملكه بدلاً منه.
للاستخدام الداخلي عبر `mvn install` لا شيء من هذا يلزم.

## القيود المعروفة

هذه نتائج مراجعة للكود، وكل منها مسجَّل كـ issue.

- **الاستعادة بلا مهلة.** و`cancel(job)` يوقفها بين نسخ السلسلة فقط، وقد يترك الهدف مستعاداً
  جزئياً.

## خارطة الطريق

الخطة الكاملة في [#24](https://github.com/MohamedSalah-13/backup-manager-starter/issues/24).

1. **جاهزية النشر:** النشر على Maven Central؛ والإصدارات على JitPack حتى ذلك الحين.
2. **التوسّع:** تسجيل دخول المستخدم إلى Google Drive، مصدر PostgreSQL، وجهة SFTP.

## الترخيص

المكتبة مرخّصة بـ [Apache License, Version 2.0](LICENSE). يحق لك استخدامها وتعديلها وتوزيعها،
ومن ذلك في التطبيقات التجارية ومغلقة المصدر، بشرط أن يرافقها ملف الترخيص وملف [NOTICE](NOTICE)،
وأن تشير إلى الملفات التي عدّلتها.

الـ drivers الخاصة بـ MySQL و MariaDB اعتماديات اختيارية لها تراخيصها الخاصة (GPL-2.0 مع
Universal FOSS Exception، و LGPL-2.1). المكتبة لا تحملها معها: التطبيق الذي يضيف أحدها يلتزم
بترخيصه. الاستثناء هو الـ jar ذو اللاحقة `-all` لأداة سطر الأوامر: فيه driver الخاص بـ MySQL،
فمن يعطي هذا الـ jar لغيره يعطيه الـ driver بترخيصه.

حقوق النشر 2026 Mohamed Salah.

</div>
