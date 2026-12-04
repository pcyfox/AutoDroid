# AutoDroid 最小工程 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 1 — 建立 AutoDroid 最小工程」；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

仓库现在只有文档，没有 Gradle 工程，也没有应用代码。PR 2 到 PR 18 都在同一个应用包里开发，先要有一个能装到目标 Pixel 8 上、能打开的空应用，把应用 id、SDK 下限和应用清单（`AndroidManifest.xml`）边界固定下来。

2026-12-02 在这台开发机上核对到：

- Android SDK 位于 `/Users/pcy/Data/Lib/Android/sdk`。`build-tools;37.0.0` 已安装，`platforms;android-37.0` 尚未安装。
- JDK 17.0.19 可用；Android Studio 2026.2；本机缓存了 Gradle 9.7.1，可用于生成 Gradle wrapper（固定构建所用 Gradle 版本的启动脚本）。
- Android Gradle Plugin（AGP，Android 的 Gradle 构建插件）9.1.1 支持 compileSdk 37.0，要求 Gradle 9.3.1。AGP 9.0.0 的测试上限是 36.1。
- 目标 Pixel 8（代号 shiba，Android 17 / SDK 37）当前没有连接。`adb devices` 里是一台华为 HBN-AL00（Android 12 / SDK 31），不能作为安装验证设备。

## 核心目标

建一个可安装、可启动的 AutoDroid 空应用：包名 `com.autodroid.assistant`，`minSdk` 和 `targetSdk` 都是 37，`allowBackup=false`，并用 `dataExtractionRules` 排除 D2D 迁移，桌面显示名 AutoDroid。装到 Pixel 8 后打开只显示应用名，不申请权限，也不含 root、无障碍、输入法、模型或后台服务代码。

工程保持单一 `:app` 模块和固定的应用 id，后续 PR 直接在同一个工程里加代码，不改包名和 SDK 级别。

## 核心设计

### 工程结构

```text
AutoDroid/
├── .gitignore
├── settings.gradle.kts
├── build.gradle.kts
├── gradlew
├── gradlew.bat
├── gradle/wrapper/gradle-wrapper.jar
├── gradle/wrapper/gradle-wrapper.properties
└── app/
    ├── build.gradle.kts
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/autodroid/assistant/ui/MainActivity.kt
        └── res/
            ├── layout/activity_main.xml
            ├── values/strings.xml
            └── xml/data_extraction_rules.xml
```

PR1 手工创建这些文件，不用 Android Studio 的空项目模板。模板会带入 AppCompat、测试依赖和图标资源，超出这一 PR 的范围。

### 构建工具链

- AGP 9.1.1，Gradle wrapper 9.3.1，JDK 17。
- `compileSdk` 用 AGP 9 的块写法，明确 API 37.0：

  ```kotlin
  compileSdk {
      version = release(37) {
          minorApiLevel = 0
      }
  }
  ```

- `minSdk = 37`，`targetSdk = 37`；`versionCode = 1`，`versionName = "1.0"`。
- 第一次构建前安装 SDK Platform 37.0。SDK 37 的平台包名是 `platforms;android-37.0`，`compileSdk` 也写到 37.0。
- AGP 9 自带 Kotlin 编译（built-in Kotlin），不另加 Kotlin Android 插件，Kotlin 标准库由 AGP 自动加入。PR1 不声明任何应用依赖。
- Gradle wrapper 由本机缓存的 Gradle 9.7.1 生成，distributionUrl 指向 9.3.1，wrapper jar 提交进仓库。

### 应用身份与清单

- `namespace` 和 `applicationId` 都是 `com.autodroid.assistant`。前者是代码包名，后者是安装后的应用 id。
- 应用名 `AutoDroid` 放在 `res/values/strings.xml`。
- 应用清单的 `<application>` 设置 `android:allowBackup="false"` 和 `android:dataExtractionRules="@xml/data_extraction_rules"`。`allowBackup=false` 只关闭云备份；Android 12+ 的 D2D 迁移由 `dataExtractionRules` 的 `<device-transfer>` 控制。
- `res/xml/data_extraction_rules.xml` 的 `<cloud-backup>` 和 `<device-transfer>` 都排除 `root`、`file`、`database`、`sharedpref`、`external` 五个域的 `path="."`。
- PR1 固定 `allowBackup=false`；D2D 由 `dataExtractionRules` 的 `<device-transfer>` 排除。删除本机数据只删应用私有文件，不依赖备份开关。
- 只有一个 `MainActivity`，`android:exported="true"`，带 `MAIN` / `LAUNCHER`，让桌面能启动它。
- 清单里没有 `<uses-permission>`、`<service>`、`<receiver>`、`<provider>`、`<queries>`。PR1 不申请 `INTERNET`、麦克风、悬浮窗、前台服务、无障碍或输入法权限。这些权限在对应的后续 PR 加入。
- 不写 `<uses-sdk>`；`minSdk` 和 `targetSdk` 由 Gradle 写进合并清单。
- 主题用系统 `@android:style/Theme.DeviceDefault.NoActionBar`，不引入 AppCompat 或 Material 依赖。

### 主 Activity

- 放在 `com.autodroid.assistant.ui`，继承 `android.app.Activity`。
- `onCreate` 只调用 `setContentView`。
- 布局是一个居中的 `TextView`，文本为 `@string/app_name`。
- 不写业务逻辑，不申请权限，不初始化 shell，不注册服务。

### PR1 不包含

- libsu、协程、AndroidX、Compose、日志、状态机、安全闸、感知、工具网关、模型客户端。
- 自定义应用图标、release 签名、CI、测试依赖。PR1 用系统默认图标和 debug 签名。
- `doc/` 下的文档改动，以及工作区里已有的删除。PR1 的提交只含工程文件。

## 关键实现

1. 安装 SDK Platform 37.0：

   ```bash
   "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platforms;android-37.0"
   ```

   装不上就停，不改 `compileSdk`，也不加 `android.suppressUnsupportedCompileSdk`。

2. 生成 Gradle wrapper：

   ```bash
   ~/.gradle/wrapper/dists/gradle-9.7.1-bin/*/gradle-9.7.1/bin/gradle \
     wrapper --gradle-version 9.3.1 --distribution-type bin
   ```

3. 建 `settings.gradle.kts`：`rootProject.name = "AutoDroid"`，`include(":app")`；插件和依赖仓库用 `google()`、`mavenCentral()`、`gradlePluginPortal()`。

4. 根 `build.gradle.kts` 只声明 `id("com.android.application") version "9.1.1" apply false`。

5. `app/build.gradle.kts` 应用插件，设置 namespace、compileSdk 37.0、min/target 37、versionCode/versionName。不写 `dependencies` 块。

6. 建清单、`MainActivity`、`activity_main.xml`、`strings.xml`、`data_extraction_rules.xml`。

7. 建 `.gitignore`，忽略 `.gradle/`、`build/`、`local.properties`、`.idea/`、`*.iml`、`.DS_Store`。`local.properties` 不提交；本机用已有的 `ANDROID_HOME` 找 SDK。

8. 运行 `./gradlew :app:clean :app:assembleDebug`，再把 debug 包装到 Pixel 8 上启动。

## 核心验证

### 条件

- Pixel 8 已连接，`adb devices -l` 显示 `shiba` 或 Pixel 8，系统为 Android 17 / SDK 37。
- `platforms;android-37.0` 已安装，JDK 17 可用。
- 当前连接的华为 HBN-AL00 不能用来验证：`minSdk 37` 会让安装直接失败。

### 构建

- `./gradlew --version` 显示 Gradle 9.3.1。
- `./gradlew :app:clean :app:assembleDebug` 成功，产出 `app/build/outputs/apk/debug/app-debug.apk`。

### 产物检查

用 `"$ANDROID_HOME/build-tools/37.0.0/aapt2" dump badging`、`"$ANDROID_HOME/build-tools/37.0.0/aapt2" dump permissions` 和 `"$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer" manifest print` 检查 APK：

- 包名 `com.autodroid.assistant`，应用名 `AutoDroid`。
- `minSdkVersion` 和 `targetSdkVersion` 都是 37。
- `allowBackup=false`。
- `application` 带 `android:dataExtractionRules="@xml/data_extraction_rules"`；`"$ANDROID_HOME/build-tools/37.0.0/aapt2" dump resources app/build/outputs/apk/debug/app-debug.apk` 能找到 `xml/data_extraction_rules`，APK 里存在 `res/xml/data_extraction_rules.xml`。
- 只有 `MainActivity` 一个组件，带 `MAIN` / `LAUNCHER`。
- 没有 `uses-permission`、`service`、`receiver`、`provider`。
- `./gradlew :app:dependencies` 里没有 libsu、AndroidX 或 Compose。

### 安装与启动

- `adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk` 成功。
- `adb -s <pixel-serial> shell am start -W -n com.autodroid.assistant/.ui.MainActivity` 返回 `Status: ok`。
- 屏幕上显示 AutoDroid；桌面有 AutoDroid 条目；`adb logcat` 里没有该包的 `FATAL EXCEPTION`。
- `adb -s <pixel-serial> shell dumpsys package com.autodroid.assistant` 显示 `minSdk=37`、`targetSdk=37`，请求权限为空，没有备份标志。

### 失败判定

构建失败、安装失败、启动崩溃、应用名不对、min/target 不是 37、`allowBackup` 为 true、清单缺 `dataExtractionRules` 或 APK 里没有 `res/xml/data_extraction_rules.xml`、除 `MainActivity` 外出现任何组件或权限，PR1 都不算完成。

Pixel 8 不在时，只能完成构建和产物检查；安装与启动保持未验证，PR1 不算完成。

## 风险与待确认

- **SDK Platform 37.0 未安装。** 先安装；`sdkmanager` 下载失败就停，不降 `compileSdk`。
- **AGP 9.1.1 首次构建需要联网下载。** Google Maven 和 Gradle 分发地址已确认可访问；下载失败就停，不用 `suppressUnsupportedCompileSdk` 绕过版本检查。
- **AGP 9.1.1 与 Gradle 9.3.1 的组合还没有在本仓库跑过。** 以 `assembleDebug` 成功为准。若 9.1.1 在本机无法构建，改用支持 compileSdk 37.0 的更高 AGP 和它要求的 Gradle，记录实际版本后重新验证。
- **Pixel 8 当前未连接。** 这是当前已知的阻塞验收条件。实现阶段可以先完成构建和产物检查，等设备接上后再做安装与启动。
- **清单备份边界是已合并后的补丁。** PR1 的代码已提交（`14725e1`），原清单只有 `allowBackup=false`。本 Plan 按架构补 `dataExtractionRules` 和 `res/xml/data_extraction_rules.xml`，属于 PR1 合并后的清单边界修正；D2D 迁移未在本机实测，按 AOSP 默认行为验收。

没有其他阻塞设计决定。AGP 和 Gradle 的最终版本由本机构建结果确认，PR1 不把它们写成长期版本承诺。
