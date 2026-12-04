# PR1 最小工程 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-02-pr1-minimal-project.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的 PR Plan、PR 1、Key Decision 20、R10；PR1 提交 `14725e1` 与当前 HEAD `779bff6` 的 `build.gradle.kts`、`settings.gradle.kts`、`app/build.gradle.kts`、`gradle/libs.versions.toml`（不存在）、`gradle/wrapper/gradle-wrapper.properties`、`AndroidManifest.xml`、`MainActivity.kt`、`strings.xml`；`2026-12-02-pr2-root-shell-unavailable.md` 的「依赖与仓库」；`2026-12-03-pr11-keystore-verified-apps.md` 的「allowBackup=false 已经在 PR1 固定」；当前 APK 和 Pixel 8 的只读检查
- 日期：2026-12-03
- 本次没有改方案；未运行构建、测试或安装，只做了只读的 `adb devices`、`getprop`、`dumpsys package`、`aapt2`、`apkanalyzer` 检查

## 概览

风险等级：中

方案把 PR1 收成一个可安装的空应用：AGP 9.1.1、Gradle wrapper 9.3.1、JDK 17、compileSdk 37.0、min/target 37，单一 `:app`、单一导出的 `MainActivity`、无权限、无 libsu。PR1 提交 `14725e1` 与计划的设计逐项一致；当前 HEAD 的 libsu、协程、`AutoDroidApp`、`SettingsActivity`/`LogActivity` 都是 PR2/PR3 的增量，不是本计划的漂移。主要问题是 `allowBackup=false` 在 Android 12+ 的设备间迁移（D2D）中会被系统忽略，PR1 的清单边界和 PR11 的「密钥不进入备份」因此不完整；产物检查的命令也没有固定到 SDK 37 的工具路径。计划本身可执行，改掉这些说明后可以合并。

## 问题清单

### `allowBackup=false` 不覆盖 Android 12+ 的设备间迁移

- 位置：`doc/plans/tech-plan/2026-12-02-pr1-minimal-project.md` 的「核心目标」「应用身份与清单」「产物检查」；`doc/架构/V1.0/AutoDroid-应用架构.md` 的 Key Decision 20、R10；`2026-12-03-pr11-keystore-verified-apps.md` 的「`allowBackup=false` 已经在 PR1 固定，密钥不进入备份」
- 问题：`android:allowBackup="false"` 只关闭云备份。Android 12 起，targetSdk 31+ 的应用在 D2D 迁移中会忽略这个属性（AOSP `BackupEligibilityRules` 的兼容变更 `IGNORE_ALLOW_BACKUP_IN_D2D`；Android 12 行为变更把 D2D 交给 `android:dataExtractionRules`）。PR1 的清单没有 `dataExtractionRules`，也没有 `<device-transfer>` 排除项，默认会转移全部私有文件。计划的产物检查只验证 `allowBackup=false`，所以会通过，但 PR3 的日志和 PR11 的 API 密钥在 D2D 时会一起被带走；架构的「应用不参与自动备份」和 PR11 的「密钥不进入备份」在这条路径上不成立。未在本机做 D2D 实测，这是 AOSP 默认行为。
- 风险：中；PR1 空应用没有数据，风险在 PR3/PR11 写入日志和密钥后出现，但清单边界在 PR1 固定，且架构 R10 是高危项
- 处理：必须改
- 修复：在 PR1 的清单边界加 `android:dataExtractionRules="@xml/data_extraction_rules"`，在 `res/xml/data_extraction_rules.xml` 的 `<cloud-backup>` 和 `<device-transfer>` 中排除全部域。若 PR1 不再加资源，就在 Plan 里明确交给 PR11/PR12：在第一次写密钥或日志前补上，并把 PR11 的「`allowBackup=false` 已经在 PR1 固定，密钥不进入备份」改成「PR1 固定 allowBackup，D2D 由本 PR 补」。验证加一条 `apkanalyzer manifest print` 检查 `dataExtractionRules` 存在；`allowBackup=false` 只作为云备份检查，不再单独当成完整备份边界。

### 产物检查依赖 PATH 里的旧工具和旧字段名

- 位置：`doc/plans/tech-plan/2026-12-02-pr1-minimal-project.md` 的「产物检查」和「安装与启动」
- 问题：计划用裸 `aapt2`、`apkanalyzer`、`adb logcat`。本机 `which aapt2` 指向 `build-tools/30.0.3/aapt2`，`apkanalyzer` 不在 PATH；实际工具在 `$ANDROID_HOME/build-tools/37.0.0/` 和 `$ANDROID_HOME/cmdline-tools/latest/bin/`。build-tools 37.0.0 的 `aapt2 dump badging` 输出是 `minSdkVersion:'37'` 和 `targetSdkVersion:'37'`，不是计划写的 `sdkVersion`。`adb logcat` 是流式命令，未先清空或按包过滤时会一直运行，或读到旧安装留下的 `FATAL EXCEPTION`。
- 风险：低；`apkanalyzer` 一条会直接找不到命令，`aapt2` 可能用旧工具，但 `dumpsys` 和 `aapt2` 仍能覆盖大部分检查，验证不能按原文原样复现
- 处理：建议修
- 修复：产物检查固定写 `"$ANDROID_HOME/build-tools/37.0.0/aapt2"` 和 `"$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"`；最小 SDK 的字段按 build-tools 37 写成 `minSdkVersion`，必要时同时接受 `sdkVersion`。启动前先 `adb logcat -c`，启动后用 `adb logcat -d -b crash` 或按进程号过滤，再判断有没有该包的 `FATAL EXCEPTION`。

### `settings.gradle.kts` 的仓库描述比 PR1 提交多一个

- 位置：`doc/plans/tech-plan/2026-12-02-pr1-minimal-project.md` 的「关键实现」第 3 步
- 问题：计划写「插件和依赖仓库用 `google()`、`mavenCentral()`、`gradlePluginPortal()`」。PR1 提交的 `settings.gradle.kts` 只在 `pluginManagement.repositories` 里放了 `gradlePluginPortal()`；`dependencyResolutionManagement.repositories` 只有 `google()`、`mavenCentral()` 和 `FAIL_ON_PROJECT_REPOS`。PR2 才在 `dependencyResolutionManagement` 里追加 `maven("https://jitpack.io")`。按计划字面实现会把 `gradlePluginPortal()` 加进依赖仓库，和已提交的 PR1 不一致。
- 风险：低；多一个未使用的仓库不会让构建失败，但配置描述和实际工程不一致
- 处理：建议修
- 修复：拆成两句：`pluginManagement.repositories` 用 `google()`、`mavenCentral()`、`gradlePluginPortal()`；`dependencyResolutionManagement.repositories` 用 `google()`、`mavenCentral()`，保留 `FAIL_ON_PROJECT_REPOS`。JitPack 由 PR2 追加，不写进 PR1。

## 正向亮点

- PR1 提交 `14725e1` 与计划的核心设计逐项一致：根 `build.gradle.kts` 的 AGP 9.1.1、`app/build.gradle.kts` 的 `namespace`/`applicationId`/`compileSdk` 37.0/`minSdk`/`targetSdk` 37/`versionCode` 1/`versionName` 1.0、wrapper 的 Gradle 9.3.1，以及 `.gitignore`、`gradlew`、`gradle-wrapper.jar` 都在提交里。
- 应用身份和清单边界准确：`allowBackup=false`、`@string/app_name`、系统 `Theme.DeviceDefault.NoActionBar`、唯一 `MainActivity` 带 `MAIN`/`LAUNCHER` 且 `exported=true`，没有 `<uses-permission>`、service、receiver、provider、`<queries>`，也没有 `<uses-sdk>`。
- `MainActivity` 只有 `setContentView`，布局是居中的 `TextView`；PR1 提交没有 libsu、协程、AndroidX、Compose 或测试依赖。PR2/PR3 后来加进来的 libsu、`AutoDroidApp` 和两个 Activity 都没有被写成 PR1 的内容，范围守得住。
- 工具链版本都核对得上：AGP 9.1.1 的 jar 里写着最低 Gradle 9.3.1；本机 JDK 17.0.19、Android Studio 2026.2、Gradle 9.7.1 缓存、`platforms;android-37.0` 和 `build-tools;37.0.0` 都在；`compileSdk` 的块写法和实际工程一致。已有构建记录只出现已知的 D8 API 37 警告，和计划写的「成功」不矛盾。
- 仓库没有 `gradle/libs.versions.toml`；计划也没有写版本目录，AGP 和所有版本号都内联在根 `build.gradle.kts` 与 `app/build.gradle.kts`，和 PR1 提交一致。
- 验证有条件、失败判定和停止条件：Pixel 8 不在时只做构建和产物检查，安装与启动不冒充已验证；失败清单覆盖构建、安装、启动崩溃、应用名、min/target、`allowBackup`、额外组件或权限。

## 可选改进（非阻塞）

- 「背景」的「PR 2 到 PR 18」应为「PR 2 到 PR 17」；架构的 PR Plan 表只到 PR 17，没有 PR 18。
- `dumpsys package` 不打印 `allowBackup` 字段；判断 `allowBackup=false` 以 `apkanalyzer manifest print` 为准，`dumpsys` 只用来核对 `minSdk=37`、`targetSdk=37`、请求权限为空。计划里的「没有备份标志」可以改写成「flags 里没有 `ALLOW_BACKUP`」。
- `./gradlew :app:dependencies` 在当前 HEAD 会看到 PR2 的 libsu 和协程；这是 PR2/PR3 的增量，不是计划漂移。若要在 HEAD 上复跑，写明在 PR1 提交上跑，或像 PR2 Plan 一样指定 `--configuration debugRuntimeClasspath`。
- 「PR1 不申请 … 无障碍或输入法权限。这些权限在对应的后续 PR 加入」与后续 Plan 的说法不完全一致：PR8 加的是无障碍 service 声明，不是 `<uses-permission>`；也没有后续 PR 加输入法权限。建议改成「需要的能力在对应 PR 加入」，避免把 service 声明写成权限。
- `.gitignore` 没有 `.kotlin/`。AGP 9 的 built-in Kotlin 会在工程根目录建 `.kotlin/`，当前目录是空的，暂时不影响提交；如果实现时出现 session 文件，再加这一条。
- 计划标题可以写成「PR1 最小工程 Tech Plan」，和相邻 Plan 的命名一致；当前标题不影响内容。

## 合并建议

修改后再合并

PR1 的构建、安装和清单声明都与提交 `14725e1` 一致，版本和配置没有漂移；但 `allowBackup=false` 的 D2D 边界必须先写清（或在 PR11/PR12 明确接手），产物检查也要固定到 SDK 37 的绝对路径，改完这些说明再合并这份 Plan。
