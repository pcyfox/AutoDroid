# AutoDroid 进程内 root shell 与不可用状态 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 2 — 进程内 root shell 与不可用状态」；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 已经建立 `com.autodroid.assistant` 的最小工程。当前主界面只有一个居中的 AutoDroid 文字。PR2 第一次接入 libsu，建立后续探针、感知兜底和系统命令共用的 root shell，并把 root 与 SELinux 的检查结果放到主界面。

libsu 是 Magisk 生态里启动 `su` shell 的库。root shell 是以 `uid=0` 运行命令的 `su` 会话。SELinux 是 Android 的强制访问控制，产品只在 Enforcing 下工作。JitPack 是按 Git 仓库发布 Maven 构件的仓库。StateFlow 是协程里的可观察状态容器，订阅者能拿到当前值。AGP 是 Android Gradle Plugin。

2026-12-02 在本机和目标设备上核对到：

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`。`adb shell 'su --mount-master -c id'` 返回 `uid=0(root) ... context=u:r:magisk:s0`，Magisk 版本为 `0972f67d-alpha`。
- PR1 的包已经安装，核对时 uid 为 10344。Magisk 的 `policies` 表里还没有这个 uid，所以第一次验收可以先看未授权界面，再在 Superuser 页授权看可用界面。
- `libsu core 6.0.0` 只发布在 JitPack；Maven Central 的同坐标返回 404。JitPack 的 metadata 已确认 `6.0.0`，POM 没有传递依赖。`kotlinx-coroutines-android 1.8.0` 在 Maven Central。
- 当前工程没有依赖、没有 JitPack 仓库，也没有测试依赖。本机只有 Android 33 和 36.1 的模拟器镜像，`minSdk 37` 安装不上，root 路径要在 Pixel 8 上验收。

## 核心目标

1. 建立应用进程里唯一的 root shell：`FLAG_MOUNT_MASTER`，每次新建 shell 的验证等待 15 秒；单条命令由 `RootShell.exec` 自己计时 15 秒，命令在单线程上串行，主线程不调用 shell。
2. 主界面按检查清单的固定说法显示 root 和 SELinux 状态：没有 root 或 SELinux 不是 Enforcing 时，助手不可用；两者都通过时显示可用。主界面提供「重新检查设备」：先在专用 `close` 调度器上关掉缓存的非 root shell，等关闭完成再重跑 `check()`；检查期间显示 `Checking`。PR2 不点击、不改设置、不写日志。

## 核心设计

### 依赖与仓库

在 `settings.gradle.kts` 的 `dependencyResolutionManagement.repositories` 里保留 `google()`、`mavenCentral()`，追加 `maven("https://jitpack.io")`。仓库配置留在设置文件里，继续使用现有的 `FAIL_ON_PROJECT_REPOS`。

在 `app/build.gradle.kts` 加：

```kotlin
android {
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
}

dependencies {
    implementation("com.github.topjohnwu.libsu:core:6.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")

    testImplementation("junit:junit:4.13.2")

    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
```

libsu 的 AAR 只带一个 `uses-sdk minSdkVersion=19`，没有权限和组件。AndroidX Test 只进测试 APK，运行时不进应用。运行时依赖只有 libsu 和协程；界面继续用平台 `Activity`、`LinearLayout` 和系统主题。

这段只新增 `testInstrumentationRunner`，并入现有 `defaultConfig`，保留已有的 `namespace`、`compileSdk`、`applicationId`、`minSdk`、`targetSdk`。

如果 JitPack 的 metadata 与 AGP 9.1.1 不兼容，或者 libsu 6.0.0 与协程 1.8.0 在本机编译不过，停下来记录实际错误。换成别的构件或版本要先确认。

### 进程与线程

`AutoDroidApp` 是进程级入口，和 Activity 在同一个应用进程。它持有进程里唯一的 `val deviceProbe = DeviceProbe(RootShell)`，以及进程级作用域 `val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)`。它在 `onCreate` 里 `appScope.launch { deviceProbe.check() }`，此后 Activity 只订阅这个实例的 `status`。Activity 重建不重新建 shell；重新检查只在进程启动和点「重新检查设备」时发生，进程重启会重新检查。主线程只启动协程和更新状态，`ensureRootShell()` 和 `exec()` 内部再切到 `root-shell` 调度器，主线程不阻塞等待 shell。

`RootShell` 是 `object`，进程内唯一。它持有一个名为 `root-shell` 的单线程调度器：

```kotlin
Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "root-shell").apply { isDaemon = true }
}.asCoroutineDispatcher()
```

`ensureRootShell()` 和 `exec()` 都用 `withContext(dispatcher)` 进入这个调度器。`Shell.getShell()` 会阻塞，不能放在主线程。

### RootShell

`RootShell` 在 `init` 里设置 libsu 的默认 Builder，且在任何 `Shell.getShell()` 之前执行：

```kotlin
Shell.setDefaultBuilder(
    Shell.Builder.create()
        .setFlags(Shell.FLAG_MOUNT_MASTER)
        .setTimeout(15)
)
```

`setTimeout(15)` 只限制每次新建 shell 的验证等待。libsu 的 `ShellImpl` 在验证时会运行 `id`，`isRoot()` 只有在输出含 `uid=0` 时为真。未授权时 libsu 依次尝试 `su --mount-master`、`su`、`sh`；前两次各自受 15 秒限制，最后回落到 `sh`，`isRoot()` 为假。因此未授权路径的「检查中」可能持续约 30 秒，界面要能一直显示这个状态。

`ShellRunner` 和 `ShellResult` 的契约：

```kotlin
interface ShellRunner {
    suspend fun ensureRootShell(): Boolean
    suspend fun exec(command: String, timeoutSec: Int = 15): ShellResult
    suspend fun close()
}

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val cancelled: Boolean,
)
```

`RootShell` 实现这三个方法。`ensureRootShell()`：

```kotlin
override suspend fun ensureRootShell(): Boolean = withContext(dispatcher) {
    try {
        Shell.getShell().isRoot()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }
}
```

- 建成 root shell 返回 `true`。
- 回落成 `sh`、`NoShellException`、验证超时或其他构建异常都返回 `false`。界面把这些情况统一归入 `NoRoot`，使用 root 的固定说法。
- 协程取消原样抛出，不把 `CancellationException` 归入 `NoRoot`；`CancellationException` 用 `kotlinx.coroutines.CancellationException`。
- root 判定以建成实例的 `isRoot()` 为准。`Shell.isAppGrantedRoot()` 在首次成功建 shell 前返回 null，不能单独作为判定。

`close()` 在专用的单线程 `close` 调度器上调用 `Shell.close()`，不排在 `root-shell` 后面；`root-shell` 正在等命令时也能关闭。调用返回即关闭完成，供「重新检查设备」在重跑检查前清掉非 root 的 `sh`。`exec` 正在等待时，`close()` 会让它返回 `cancelled = true`、`timedOut = false`。

`exec(command, timeoutSec = 15)`：

1. 在 `root-shell` 调度器上取 `Shell.getShell()`，保留这个本地 `shell` 引用。取不到或 `isRoot()` 为假时，不提交命令，返回 `exitCode = -1`、`timedOut = false`、`cancelled = false` 的 `ShellResult`。
2. 创建 `shell.newJob().add(command).to(stdout, stderr).enqueue()`，用 `future.get(timeoutSec, TimeUnit.SECONDS)` 等结果。
3. 正常返回后，先看 shell 是否还活着。`!shell.isAlive()` 或 `result.code == Shell.Result.JOB_NOT_EXECUTED` 时，返回 `exitCode = -1`、`timedOut = false`、`cancelled = true`。停止入口（PR7 接入）在调用线程记录原因并置停止标志，把 `Shell.close()` 投到专用的 stop/IO 单线程；关闭会让排队中的任务走 `shellDied()`（结果 `-1`），也会让正在跑的任务因流关闭结束（结果可能是 `-1` 或 `1`）；`Future.get` 本身不会因此抛 `InterruptedException`。shell 在命令期间自行退出也会落到同一判据，PR2 没有停止入口，按取消处理；PR3 的停止按钮只设标志，不关 shell。其余情况返回真实退出码，两个标志都为假。
4. `TimeoutException` 到期时调用 `shell.close()`，返回 `exitCode = -1`、`timedOut = true`、`cancelled = false`。关闭后缓存的 shell 失效，下一次调用会重新建 shell。这里直接结束 shell 进程；`waitAndClose()` 会等待当前命令结束，超时路径不用它。
5. `InterruptedException` 返回 `exitCode = -1`、`cancelled = true`、`timedOut = false`。PR2 没有界面停止，这个分支正常路径不会触发。
6. `CancellationException` 原样抛出。提交命令或等待结果时的其他异常返回 `exitCode = -1`，两个标志都为假。`Future` 的静态类型声明了 `ExecutionException`，`ResultFuture` 运行时不会抛出它；停止判据不要依赖这个分支。

没拿到 root shell、超时、取消和异常路径返回空的 `stdout` 和 `stderr`；非 0 退出的输出保留在结果里，供调用方判断。

命令以整行字符串交给 `add`。`stdout` 和 `stderr` 只留在 `ShellResult` 里供调用方判断，不写日志、不写文件；界面只显示从结果推导出的状态，不显示原始输出块。`cancelled` 表示这次执行期间 shell 不再存活，或 `Future.get` 被中断；PR2 没有停止入口，PR7 在专用 stop/IO 单线程 `Shell.close()`，PR3 只设停止标志。

`getenforce` 是 PR2 唯一的应用发起的 shell 命令。它退出 0 且 `stdout.trim() == "Enforcing"` 时算通过；退出非 0、空输出或其他文本算 SELinux 不通过；`timedOut` 或 `cancelled` 不发布新状态，保留上一次终态。PR2 还没有 PR6 的命令目录和 `allowsEmptyStdout`，这条只读探针直接写在 `DeviceProbe` 里。

### DeviceProbe

`DeviceProbe` 持有 `StateFlow<DeviceStatus>`，初始值为 `Checking`。`AutoDroidApp` 在启动时调用一次 `check()`：

```kotlin
private val checking = AtomicBoolean(false)

suspend fun check(closeShell: Boolean = false): DeviceStatus {
    if (!checking.compareAndSet(false, true)) return _status.value
    val previous = _status.value
    _status.value = DeviceStatus.Checking
    return try {
        if (closeShell) shell.close()
        val nextStatus = if (!shell.ensureRootShell()) {
            DeviceStatus.NoRoot
        } else {
            val result = shell.exec("getenforce")
            when {
                result.timedOut || result.cancelled -> previous
                result.exitCode == 0 && result.stdout.trim() == "Enforcing" -> DeviceStatus.Available
                else -> DeviceStatus.SelinuxNotEnforcing
            }
        }
        _status.value = nextStatus
        nextStatus
    } finally {
        checking.set(false)
    }
}

suspend fun recheck(): DeviceStatus = check(closeShell = true)
```

`check()` 开头在 `AtomicBoolean` 保护下把状态置 `Checking`；已有检查在跑时直接返回当前状态，不重复建 shell、不发 `getenforce`。`recheck()` 先调 `shell.close()` 在专用 `close` 线程关闭缓存 shell，等关闭完成后再在 `root-shell` 调度器重跑检查。按钮保持可用，重复点击由防重入标志忽略；首次检查超时后状态仍是 `Checking`，可以再点一次重试。

状态只有四个：

| 状态                  | 含义                                             |
| --------------------- | ------------------------------------------------ |
| `Checking`            | 进程刚启动或正在重新检查，shell 还在建或 `getenforce` 还没返回 |
| `Available`           | 拿到 root shell，且 `getenforce` 确认 Enforcing  |
| `NoRoot`              | 没有拿到 root shell                              |
| `SelinuxNotEnforcing` | 拿到 root shell，但没有确认 Enforcing            |

PR2 固定用这四个状态。`NoRoot` 覆盖没有 root、没有 Magisk 和 shell 建不起来；`SelinuxNotEnforcing` 覆盖 `getenforce` 非 0、空输出和其他文本。`getenforce` 返回 `timedOut` 或 `cancelled` 时不发布新状态，保留上一次终态；首次检查没有上一次终态时保持 `Checking`，由使用者点「重新检查设备」重试。固定文案对这两种情况做近似表达：`SelinuxNotEnforcing` 的含义是「未能确认 Enforcing」；`NoRoot` 的文案假设设备有 Magisk。以后要区分这些原因，另开产品决定。

`ShellRunner` 让 `DeviceProbe` 在 JVM 上用假实现测试；运行时只有 `RootShell` 一个实现。`ShellRunner` 的 `close()` 由 `RootShell` 在专用 `close` 调度器上执行 `Shell.close()`，不排在 `root-shell` 后面。进程里唯一的 `DeviceProbe` 由 `AutoDroidApp` 持有，`MainActivity` 只订阅这个实例的 `status`，不新建探针。

### 主界面

主界面换成检查清单的第一版：顶部是 AutoDroid，下面是「设备状态」，再下面是 root 和 SELinux 两行，最后是一段说明文字和「重新检查设备」按钮。布局用 `ScrollView` 包一个垂直 `LinearLayout`，不引入卡片或自定义控件。PR2 只显示 root 和 SELinux；构建号、无障碍或输入法、密钥、已验证应用这些行由各自的 PR 追加。

固定说法照抄检查清单：

| 状态                  | root 行 | SELinux 行 | 说明文字                                                                                   |
| --------------------- | ------- | ---------- | ------------------------------------------------------------------------------------------ |
| `Checking`            | 检查中… | 未检查     | 正在检查设备…                                                                              |
| `Available`           | 可用    | Enforcing  | 空                                                                                         |
| `NoRoot`              | 不可用  | 未检查     | 助手不可用。Magisk 还没有事先授权 com.autodroid.assistant。请在 Superuser 页授权后再打开。 |
| `SelinuxNotEnforcing` | 可用    | 不可用     | 助手不可用。SELinux 不是 Enforcing。助手不会更改它。                                       |

root 说法用带 `%1$s` 的字符串，渲染时传 `packageName`，保证包名和安装后的 id 一致。两条固定说法不合成「部分异常」之类的总结。

状态到字符串资源的映射放在 `ui/StatusTexts.kt` 的纯函数 `statusTexts(status, packageName)` 里，返回三行文本的资源 id 和可选的格式化参数。`MainActivity` 只负责把返回值设到三个 `TextView` 上。

`MainActivity` 用平台 `Activity`，在 `onCreate` 里设置布局、找三个 `TextView` 和「重新检查设备」按钮，用主线程 `CoroutineScope` 订阅 `(application as AutoDroidApp).deviceProbe.status`；`onDestroy` 取消订阅。按钮点击调用 `(application as AutoDroidApp).recheckDevice()`，重复点击由 `DeviceProbe` 的防重入标志忽略。Activity 重建时 `StateFlow` 会重放当前值，所以旋转屏幕不会重新建 shell；重新检查在进程级 `appScope` 里跑，旋转不会取消它。Activity 重建和回到前台都不会自动重新检查。

### 启动时序

```mermaid
sequenceDiagram
  participant App as AutoDroidApp
  participant Probe as DeviceProbe
  participant Shell as RootShell
  participant Libsu as libsu
  participant UI as MainActivity
  App->>Probe: check()
  Probe->>Shell: ensureRootShell()
  Shell->>Libsu: Shell.getShell(); isRoot()
  alt 没有 root
    Shell-->>Probe: false
    Probe-->>App: NoRoot
  else 有 root
    Probe->>Shell: exec("getenforce")
    Shell->>Libsu: enqueue + Future.get(15s)
    Libsu-->>Shell: stdout 或超时
    Shell-->>Probe: ShellResult
    Probe-->>App: Available 或 SelinuxNotEnforcing
  end
  Probe-->>UI: StateFlow 更新
```

### 边界

PR2 只有 root 和 SELinux 两条只读探针。应用不执行 `input`、`settings put`、`am start`、`setenforce`，不点击、不写设置、不写日志、不建任务、不申请权限、不接网络。命令目录、构建号检查、停止标志、日志、dump、无障碍、安全闸、工具、模型、输入法、前台服务、悬浮球和开机脚本都在后续 PR。

应用不修改 Magisk 的授权状态，也不读取 Magisk 数据库；授权在 Magisk Superuser 页完成。应用不提供自己的授权对话框；主界面提供「重新检查设备」按钮，重新检查只关缓存 shell 并重跑只读探针，不改 Magisk 授权。

## 关键实现

1. 在 `settings.gradle.kts` 加 JitPack，在 `app/build.gradle.kts` 加 libsu、协程、JUnit 和 AndroidX Test 依赖，设置 `testInstrumentationRunner`。
2. 新建 `exec/ShellResult.kt`、`exec/ShellRunner.kt`、`exec/RootShell.kt`。`RootShell` 按上面的 Builder、单线程调度器和 `exec` 顺序实现。
3. 新建 `probe/DeviceStatus.kt`、`probe/DeviceProbe.kt`。`DeviceStatus` 是四个 `data object`，`DeviceProbe` 用 `MutableStateFlow` 保存状态，构造参数是 `ShellRunner`；`check()` 用 `AtomicBoolean` 防重入并在开头置 `Checking`，`timedOut`/`cancelled` 保留上一次终态，`recheck()` 先 `close()` 再重跑检查。运行时只有 `AutoDroidApp` 用 `RootShell` 建一个实例。
4. 新建 `AutoDroidApp.kt`，持有唯一的 `val deviceProbe = DeviceProbe(RootShell)` 和进程级 `val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)`；在 `onCreate` 里 `appScope.launch { deviceProbe.check() }`，并提供 `fun recheckDevice() { appScope.launch { deviceProbe.recheck() } }`。在清单的 `<application>` 上加 `android:name=".AutoDroidApp"`，其余清单内容不动。
5. 改 `res/values/strings.xml`，加「设备状态」、`root`、`SELinux` 标签、检查中说明、「重新检查设备」按钮、五个状态值和两条固定说法。
6. 新建 `ui/StatusTexts.kt`，用纯函数 `statusTexts(status, packageName)` 实现上表。改 `res/layout/activity_main.xml` 和 `ui/MainActivity.kt`，让 Activity 只负责设值和按钮点击；`MainActivity` 订阅 `(application as AutoDroidApp).deviceProbe.status`，不新建 `DeviceProbe`；重复点击由 `DeviceProbe` 的防重入标志忽略。
7. 加 JVM 测试 `probe/DeviceProbeTest.kt`：
   - 构造后 `status.value == Checking`，假 `ensureRootShell` 挂起时仍为 `Checking`。
   - 没有 root：`NoRoot`，不调用 `exec`。
   - root + `Enforcing`：`Available`。
   - root + `Permissive`：`SelinuxNotEnforcing`。
   - root + `timedOut`：保留上一次终态，不发布 `SelinuxNotEnforcing`。
   - root + `cancelled`：保留上一次终态，不发布 `SelinuxNotEnforcing`。
   - root + 非 0 退出：`SelinuxNotEnforcing`。
   - root + 空 stdout：`SelinuxNotEnforcing`。
   - 重新检查：先 `NoRoot`，让假 shell 变为可用；`recheck()` 期间状态是 `Checking`，结束后是 `Available`。
   - 并发 `check()`：第二次调用返回当前状态，`ensureRootShell` 和 `exec` 各只调用一次。
8. 加 JVM 测试 `ui/StatusTextsTest.kt`：
   - 四个 `DeviceStatus` 各自的 root 值、SELinux 值和说明资源 id 与上表一致。
   - `NoRoot` 的说明参数是传入的包名。
   - `Available` 的说明资源 id 为空。
9. 加设备测试（instrumentation）`exec/RootShellTest.kt`：
   - `ensureRootShell()` 为真。
   - `exec("id")` 的 stdout 含 `uid=0`；在目标 Pixel 8/Magisk Alpha 上再断言含 `u:r:magisk:s0`。这条确认应用自己的 root 域；普通 `su` 也会是 magisk 域，所以它不证明 `--mount-master`。
   - `exec("sleep 20", timeoutSec = 1)` 返回 `exitCode = -1`、`timedOut = true`、`cancelled = false`。
   - 超时后再 `exec("getenforce")`，退出 0 且 stdout 为 `Enforcing`，证明 `Shell.close()` 后能重新建 shell。
   - 在另一个测试里后台调用 `exec("touch <cacheDir>/started; sleep 20")`，轮询 `<cacheDir>/started` 存在后，用测试线程 `Shell.getCachedShell()?.close()` 关闭 shell；这次 `exec` 返回 `exitCode = -1`、`cancelled = true`、`timedOut = false`，下一次 `exec("getenforce")` 仍能重建 shell。`started` 存在证明命令已经在跑，不用 `delay` 猜提交。
   - `close()` 返回后 `ensureRootShell()` 为真，随后 `exec("getenforce")` 退出 0 且输出 `Enforcing`；这条覆盖「重新检查设备」关闭缓存 shell 后的重建路径。授权状态无法由仪器测试改写，「未授权 → 授权 → 重新检查」按检查表手工验收。
   - 这个测试只跑设备，`touch`、`sleep` 和 `id` 是测试命令，不进产品命令目录。
10. 构建、跑测试、安装，按下面的验证表检查。

文件结构：

```text
app/src/main/java/com/autodroid/assistant/
├── AutoDroidApp.kt
├── exec/
│   ├── ShellResult.kt
│   ├── ShellRunner.kt
│   └── RootShell.kt
├── probe/
│   ├── DeviceStatus.kt
│   └── DeviceProbe.kt
└── ui/
    ├── MainActivity.kt
    └── StatusTexts.kt
```

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`。
- Magisk Alpha `0972f67d-alpha` 可用。可用路径开始前，在 Superuser 页给 `com.autodroid.assistant` 授权；未授权路径在授权前做。
- JDK 17、SDK Platform 37.0、Gradle wrapper 9.3.1。当前设备没有 Android 37 模拟器镜像。

### 检查表

| 检查                 | 操作                                                                                                   | 预期                                                                                                                                                                      |
| -------------------- | ------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 依赖解析             | `./gradlew :app:dependencies --configuration debugRuntimeClasspath`                                    | 有 libsu 6.0.0 和 coroutines 1.8.0；没有 AppCompat、Compose                                                                                                               |
| 构建                 | `./gradlew :app:clean :app:assembleDebug`                                                              | `BUILD SUCCESSFUL`，产出 `app/build/outputs/apk/debug/app-debug.apk`                                                                                                      |
| JVM 测试             | `./gradlew :app:testDebugUnitTest`                                                                     | `DeviceProbeTest` 和 `StatusTextsTest` 全部通过；含 `Checking` 初值、重新检查、并发去重、`timedOut`/`cancelled` 保留上一次状态 |
| SELinux 非 Enforcing | JVM 测试用假 `getenforce` 输出 `Permissive`，`StatusTextsTest` 检查资源映射，并核对 `strings.xml` 文本 | 状态为 `SelinuxNotEnforcing`，映射到 SELinux 固定说法；真机不执行 `setenforce 0`                                                                                          |
| 清单                 | `aapt2 dump badging`、`aapt2 dump permissions`、`apkanalyzer manifest print`                           | Application 类是 `com.autodroid.assistant.AutoDroidApp`；只有一个 Activity 组件 `MainActivity`；没有权限、service、receiver、provider；min/target 37；`allowBackup=false` |
| 未授权               | 不授权，`am force-stop` 后启动；Magisk 弹窗出现时点拒绝，不点允许                                      | 检查中结束后 root 不可用、SELinux 未检查，显示 root 固定说法；没有崩溃                                                                                                    |
| 重新检查             | 保持应用运行，在 Superuser 页授权，点「重新检查设备」                                                  | 状态先回到 `Checking`，随后 root 可用、SELinux Enforcing，说明文字为空；不 force-stop、没有崩溃；`Checking` 期间重复点击不重复检查                                          |
| 已授权重启           | `am force-stop` 后重新启动                                                                             | root 可用、SELinux Enforcing，说明文字为空；没有崩溃                                                                                                                      |
| 设备测试             | `./gradlew :app:connectedDebugAndroidTest`                                                             | `RootShellTest` 通过；`id` 含 `uid=0`，目标设备含 `u:r:magisk:s0`；包含 `sleep 20` 的 1 秒超时和取消两条路径，随后 `getenforce` 成功，shell 能重建；测试前应用已授权      |
| 回归                 | 旋转屏幕、force-stop 后重开、检查 PR1 的启动                                                           | 旋转后状态保持且 Magisk 不再弹窗；重开后重新检查；应用仍能打开，没有新权限                                                                                                |

### 命令

```bash
./gradlew :app:clean :app:assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:connectedDebugAndroidTest

adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <pixel-serial> shell am force-stop com.autodroid.assistant
adb -s <pixel-serial> shell am start -W -n com.autodroid.assistant/.ui.MainActivity
adb -s <pixel-serial> exec-out screencap -p > /tmp/pr2-status.png
```

Magisk 授权状态可以用下面的只读查询核对：

```bash
adb -s <pixel-serial> shell 'su -c "magisk --sqlite \"select * from policies\""'
```

root 域用下面这条核对：

```bash
adb -s <pixel-serial> shell 'su --mount-master -c id'
```

预期包含 `uid=0(root)` 和 `context=u:r:magisk:s0`。这条核对的是 adb 的 su；应用自己的 shell 由 `RootShellTest` 的 `exec("id")` 核对。

### 失败判定

构建或测试失败、JitPack 解析失败、清单出现权限或额外组件、未授权路径没有显示固定说法、已授权路径显示不可用、授权后点「重新检查设备」没有从 `Checking` 回到 `Available`、检查期间界面没有显示 `Checking`、界面出现别的总结句、应用执行了 `input` / `settings put` / `am start` / `setenforce`、shell 的 stdout 或 stderr 进入日志或文件，任一条出现，PR2 都不算完成。

## 风险与决策

- **当前 Magisk 还没有授权这个包。** 核对时 app uid 10344 不在 `policies` 表里。已授权路径开始前要在 Superuser 页授权；未授权路径正好可以先验收。如果实现时已经授权，先在 Superuser 页把该包改为拒绝，测完恢复允许。卸载重装后 uid 可能变化，按当时的 uid 重新授权。
- **未授权时检查中可能约 30 秒。** libsu 会先试两次 `su`，每次最多 15 秒，再回落 `sh`。如果弹窗不处理，最多约 30 秒；点拒绝会更快。PR2 接受这个等待，不添加界面超时；回落完成后显示固定说法，使用者可以点「重新检查设备」重试。以后要缩短等待或加提示，另做产品决定。
- **JitPack 的网络可用性是构建前提。** libsu 6.0.0 不在 Maven Central；JitPack 不可达时构建停止，换成别的构件或版本前先确认。
- **AGP 9.1.1、libsu 6.0.0、协程 1.8.0 的组合还没有在本仓库跑过。** 以 `assembleDebug` 和 `connectedDebugAndroidTest` 为准；失败就记录实际版本和错误，不静默升级。
- **SELinux 非 Enforcing 的文案映射只能在 JVM 测试里覆盖。** 真机上执行 `setenforce 0` 违反产品约束；不用临时改动换这一条验证。
- **`su --mount-master` 超时后会回退到普通 `su`。** libsu 在 `su --mount-master` 失败后还会试 `su`；普通 `su` 被授权时 `isRoot()` 为真，界面显示可用，但这条 shell 没有 `--mount-master`。PR2 按架构只检查 `isRoot()`，先记录这个风险；等后续命令依赖 mount master 时再决定是否强制只用 `su --mount-master`。
- **文案映射已确认。** shell 构建异常统一按 `NoRoot`；`getenforce` 非 0、空输出和其他文本按 `SelinuxNotEnforcing`；`timedOut`/`cancelled` 不发布新状态，保留上一次终态。两者都复用现有固定说法。`SelinuxNotEnforcing` 表示「未能确认 Enforcing」；`NoRoot` 的固定文案假设设备有 Magisk。PR2 接受这两种近似。如果以后要在界面上区分「未授权」「shell 建不起来」「读不到 SELinux」，需要新增文案，这是新的产品决定。
- **重新检查已确认。** PR2 提供「重新检查设备」：点击先把状态置 `Checking`、在专用 `close` 调度器上 `Shell.close()` 缓存 shell，等关闭完成后重跑 `check()`。不 force-stop；Activity 重建和回到前台不自动检查。`Shell.getShell()` 在关闭后会重新建 shell，不会返回旧的 `sh`。
- **重新检查和停止线程是已合并后的补丁。** PR2 代码已提交（`bddbbe5`），原实现没有「重新检查设备」，`check()` 不在开头置 `Checking`，`timedOut`/`cancelled` 会发布 `SelinuxNotEnforcing`，停止关 shell 也写成调用线程。本 Plan 按架构补这些，作为 PR2 合并后的补丁；设备验收按本 Plan 重跑。

交付位置：`doc/plans/tech-plan/2026-12-02-pr2-root-shell-unavailable.md`。本地稿，尚未提交。

## 执行记录

执行日期：2026-12-02。执行环境：Pixel 8（shiba），系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，Magisk Alpha `0972f67d-alpha`；JDK 17、Gradle wrapper 9.3.1、AGP 9.1.1。所有改动在工作区，未提交。

### 实现

- `settings.gradle.kts`：`dependencyResolutionManagement.repositories` 在 `google()`、`mavenCentral()` 后追加 `maven("https://jitpack.io")`，保留 `FAIL_ON_PROJECT_REPOS`。
- `app/build.gradle.kts`：新增 `testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"`；新增 libsu 6.0.0、kotlinx-coroutines-android 1.8.0、JUnit 4.13.2、`androidx.test.ext:junit:1.3.0`、`androidx.test:runner:1.7.0`。
- 新增 `AutoDroidApp.kt`：持有唯一的 `deviceProbe` 和 `appScope`，`onCreate` 启动一次 `check()`。
- 新增 `exec/ShellResult.kt`、`exec/ShellRunner.kt`、`exec/RootShell.kt`。`RootShell` 使用 `FLAG_MOUNT_MASTER`、`setTimeout(15)`、单线程 `root-shell` 调度器；`exec` 用 `enqueue` 加限时 `get`，超时关闭 shell，`!isAlive()` 或 `JOB_NOT_EXECUTED` 归为 `cancelled`。
- 新增 `probe/DeviceStatus.kt`、`probe/DeviceProbe.kt`：四个状态，`getenforce` 是唯一应用命令。
- 新增 `ui/StatusTexts.kt`：纯函数 `statusTexts(status, packageName)`；改写 `ui/MainActivity.kt`，只订阅状态并设置三个 `TextView`。
- 改写 `res/layout/activity_main.xml`：`ScrollView` 包垂直 `LinearLayout`，显示标题、「设备状态」、root 行、SELinux 行和说明。
- 改写 `res/values/strings.xml`：加入标签、五个状态值和两条固定说法，root 说法使用 `%1$s`。
- 清单添加 `android:name=".AutoDroidApp"`，其余内容未改。
- 新增 JVM 测试 `probe/DeviceProbeTest.kt`（7 条）、`ui/StatusTextsTest.kt`（4 条），设备测试 `exec/RootShellTest.kt`（3 条）。

### 验证结果

| 检查 | 结果 |
| --- | --- |
| 依赖解析 | `debugRuntimeClasspath` 有 libsu 6.0.0、coroutines-android 1.8.0 及传递的 coroutines-core；没有 AppCompat、Compose |
| 构建 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` 为 `BUILD SUCCESSFUL`，产出 debug APK；只出现已有的 D8 API 37 警告 |
| JVM 测试 | `DeviceProbeTest` 7 条、`StatusTextsTest` 4 条全部通过，共 11 条 |
| 清单 | Application 类为 `com.autodroid.assistant.AutoDroidApp`；只有 `MainActivity` 一个组件；无权限、service、receiver、provider；min/target 37；`allowBackup=false` |
| 未授权 | 新安装、uid 10347 未授权时，root「不可用」、SELinux「未检查」，显示完整 root 固定说法，无崩溃 |
| 已授权 | 在 Magisk 超级用户页授权 uid 10347 后，root「可用」、SELinux「Enforcing」，说明文字为空 |
| 设备测试 | `./gradlew :app:connectedDebugAndroidTest` 通过 3 条；`id` 含 `uid=0` 和 `u:r:magisk:s0`；`sleep 20` 的 1 秒超时路径返回 `-1`/`timedOut=true`/`cancelled=false`；外部 `Shell.close()` 路径返回 `-1`/`timedOut=false`/`cancelled=true`；两条路径之后的 `getenforce` 都退出 0 且输出 `Enforcing`，证明 shell 能重建 |
| 回归 | 旋转屏幕后状态保持；force-stop 后重开重新检查；旋转和重开过程中没有新的 su 请求提示；应用仍能打开，无新增权限 |
| 输出泄漏 | 应用代码没有日志或文件写入；logcat 中未出现应用的 stdout、stderr 或 `Enforcing` 原始输出 |

### 偏差与记录

- **本机 Magisk 对新 su 请求直接拒绝，没有弹窗。** 未授权启动时 logcat 出现 `Magisk: su: request rejected (10347)` 两次，对应 libsu 的 `su --mount-master` 和 `su` 两次尝试。因此计划中的「弹窗出现时点拒绝」没有发生；应用仍然在很短时间内进入 `NoRoot` 并显示固定说法。授权改用 Magisk「超级用户 → +」应用列表勾选完成，`policies` 表写入 `uid=10347|policy=2`。
- **`connectedDebugAndroidTest` 结束后会卸载应用。** Gradle 跑完设备测试后包被卸载，重新安装后 uid 从 10344 变为 10347，需要在 Magisk 重新授权。已按新 uid 重新授权并复核可用界面。
- **`Checking` 没有在真机上截到。** 授权和拒绝两条路径都结束得太快，界面直接到终态；`Checking` 的 root/SELinux/说明映射由 `StatusTextsTest` 覆盖，`StateFlow` 初值路径由 `MainActivity` 的订阅实现保证。
- **`StatusTextsTest` 使用生成的真实资源 id。** 已核对 `R$string` 中的 id 非 0，测试不是空比较。
- **PR2 的约束没有扩大。** 应用自身只执行 `getenforce`；`id`、`sleep 20`、`getenforce` 只出现在设备测试中。没有点击、`settings put`、`am start`、`setenforce`、日志或文件输出。

按计划的失败判定逐条核对后，PR2 的构建、测试、未授权和已授权界面均达到预期。改动尚未提交。

本执行记录对应补丁前的实现；「重新检查设备」、`check()` 重入和停止线程补丁不在其中，按本 Plan 重新验收。
