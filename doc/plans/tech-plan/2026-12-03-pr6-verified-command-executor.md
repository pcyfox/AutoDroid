# AutoDroid 已验证命令执行器 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 6 — 已验证命令执行器」，以及正文的「工具与模型协议」「失败语义」「本地技能」「首次使用检查」「数据存放、保留与删除」「与本机现状的边界」「延迟预算」「API / 接口」「风险」R5 / R15、Key Decisions 15 / 16 / 22；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`；`ScreenNode` / `ObservationStore` 以 `doc/plans/tech-plan/2026-12-03-pr4-dump-perception.md` 为准
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 到 PR3 已经在 `com.autodroid.assistant` 里落地：进程内唯一的 `RootShell`、`DeviceProbe` 的 root 与 SELinux 检查、`StopController` 和六字段本机日志。当前 `exec` 包只有 `RootShell`、`ShellRunner`、`ShellResult`，没有任何命令目录，也没有按键、点击、启动应用、亮度或音量的入口。`task/StopReason.kt` 目前只有 `UserStop`。

PR4 的 `perception` 和 PR5 的 `safety` 只有 Tech Plan，代码还没进仓库。PR6 的 `tap_node` 要用 PR4 的 `ScreenNode`、`Bounds` 和 `ObservationStore`；实现顺序必须是 PR4 先落地，PR6 只消费这些类型，不修改它们。PR6 不依赖 PR5 的安全闸代码；运行时由 PR7 先过安全闸，再把允许的观察交给执行器。

2026-12-03 在本机和目标设备上核对到：

- Pixel 8（shiba，`38291FDJH00BSK`）已连接，系统 `CP3A.261005.005`，Android 17 / SDK 37。`getprop ro.build.display.id` 与命令目录要写的构建号一致。
- `cmd display get-brightness --unit percentage` 返回 float，例如 `50.258827`、`65.83229`。`settings get system screen_brightness_mode` 当前是 `1`，自动亮度开着；`settings get system screen_brightness` 是 `16`，不是百分比。
- `cmd media_session volume --stream 3 --get` 的 stdout 有多行 `[V] ...`，最后一行是 `[V] volume is 0 in range [0..25]`。媒体音量范围是 0–25，不是 0–15。`--stream 3` 对应 `STREAM_MUSIC`；`--set 0` 退出 0。
- `dumpsys activity activities | grep -m1 ResumedActivity` 退出 0，stdout 是一行 `ActivityRecord{...}`。root 下看到的前缀是 `topResumedActivity=`，普通 shell 下也看到过 `ResumedActivity:`；解析按 `ActivityRecord` 里的包名，不看前缀。`dumpsys window | grep -m1 mCurrentFocus` 在锁屏和通知栏展开时返回 `NotificationShade`，不能用来判断应用包名。
- `cmd package resolve-activity --brief com.google.android.deskclock` 返回 `com.google.android.deskclock/com.android.deskclock.DeskClock`；`com.autodroid.assistant` 返回 `com.autodroid.assistant/.ui.MainActivity`。`am start -W -n <组件>` 对两者都返回 `Status: ok`。`am start -W -a MAIN -c LAUNCHER -p <包名>` 对时钟成功，对 `com.autodroid.assistant` 报 `unable to resolve Intent`，不能作为统一写法。
- `pm list packages <包名>` 已安装时输出 `package:<包名>`，未安装时退出 0、stdout 为空。
- `input keyevent KEYCODE_HOME`、`KEYCODE_APP_SWITCH` 退出 0，stdout 为空。root 域 `input tap` 退出 0 且无 stdout 已由架构记录；`input swipe 540 1800 540 700 250` 的耗时 0.330 秒也已由可行性评估记录。
- 设备当前可能停在锁屏或通知栏展开状态。界面相关的设备测试要先解锁，并关掉通知栏。应用是否已授权 root 按实现时的 uid 重新核对；`connectedDebugAndroidTest` 结束后应用会被卸载。

这些核对证明 adb / root shell 上的输出格式和整行可执行，不代表执行器里的整行已经通过 PR6 的设备测试。下面所有新命令在执行器里仍按候选处理，设备测试结果写进执行记录后才算目录里的已验证行。

## 核心目标

1. 建立只读的已验证命令目录和执行器。每条命令带构建号和 `allowsEmptyStdout`，构建号不符时执行器不发出任何命令；生产代码只在目录里保存命令字符串，`press_key`、`tap_node`、`swipe`、`launch_app`、亮度读写和音量读写的入口都从这里取命令。
2. 把设备侧的拒绝规则做实：`tap_node` 先核对观察代次，再解析编号、最近可点击祖先、空 bounds 和前台包；`launch_app` 只接受已验证应用清单里的包；`set_brightness` 固定 0–100 并拒绝自动亮度；`set_volume` 使用运行时读到的媒体音量范围；`swipe` 只作为执行器入口。每条命令和每条拒绝都有 JVM 测试或真机测试。

## 核心设计

### 范围与依赖

PR6 新增 `exec` 包的命令目录、已验证应用清单、执行器和解析辅助，修改 `task/StopReason.kt`。它不建工具网关、任务状态机、模型客户端、无障碍、界面或前台服务；`type_text` 属 PR10，`ToolGateway` 和 `screenText` 属 PR13。PR6 只做 `tap_node`、`press_key`、`launch_app`、亮度、音量、前台包读取、`open_settings`、`swipe`。

| 依赖 | 用途 | 状态 |
| --- | --- | --- |
| PR2 | `RootShell.exec`、`ShellResult` | 已实现 |
| PR3 | `StopReason`、日志字段 | 已实现；本 PR 只加停止原因 |
| PR4 | `Bounds`、`ScreenNode`、`Observation`、`ObservationStore` | 只有 Tech Plan，必须先实现 |

`exec` 不 import `task`。执行器返回自己的 `ExecError`，由 PR7 / PR13 映射成停止原因，停止原因的映射留在上层。`exec` 会用 PR4 的 `ScreenNode` 和 `ObservationStore`，这是本 PR 对 `perception` 的唯一依赖。

本 PR 不加权限、不加运行时依赖、不改 `AndroidManifest.xml`、不加 `<queries>`。`launch_app` 的安装检查和启动都走 root shell，不需要包可见性声明。

### 执行器入口

```kotlin
class CommandExecutor(
    private val shell: ShellRunner,
    private val build: String,
) {
    suspend fun pressKey(key: PressKey): ExecResult<Unit>
    suspend fun tapNode(store: ObservationStore, nodeId: Int, expectedObservationId: Long): ExecResult<Unit>
    suspend fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMs: Int): ExecResult<Unit>
    suspend fun launchApp(packageName: String): ExecResult<Unit>
    suspend fun openSettings(): ExecResult<Unit>
    suspend fun readBrightness(): ExecResult<Int>
    suspend fun readBrightnessMode(): ExecResult<BrightnessMode>
    suspend fun setBrightness(value: Int): ExecResult<Unit>
    suspend fun readVolume(): ExecResult<VolumeLevel>
    suspend fun setVolume(value: Int): ExecResult<Unit>
}
```

每个入口先过构建号检查，再执行下面各节描述的命令。`BrightnessMode` 和 `VolumeLevel` 定义在 `CommandOutput.kt`，随解析器一起测试。读取入口给设备测试和 PR7 的本地检查用；`setBrightness` 和 `setVolume` 内部也调用它们，不复制解析。

### 命令目录

`VerifiedCommand` 的字段与架构 API 段一致：

```kotlin
data class VerifiedCommand(
    val id: String,
    val commandLine: String,
    val verifiedBuild: String,
    val allowsEmptyStdout: Boolean = false,
)
```

`VerifiedCommands` 是 `exec` 包内的 `internal object`，拥有唯一的构建号常量和全部命令：

```kotlin
internal object VerifiedCommands {
    const val VERIFIED_BUILD = "CP3A.261005.005"

    val pressHome: VerifiedCommand
    val pressBack: VerifiedCommand
    // ... 其余记录
    val all: List<VerifiedCommand>

    fun isBuildVerified(actual: String): Boolean = actual == VERIFIED_BUILD
}
```

- `verifiedBuild` 在每条记录上仍然保留，由私有工厂统一填 `VERIFIED_BUILD`，构建号字符串只出现一次。
- `all` 是目录的唯一清单，JVM 测试按它检查 id、构建号、空 stdout 标志和重复项。
- 目录是 `internal`，生产代码只有 `CommandExecutor` 读它；PR7 的本地过程按动作调用 `CommandExecutor` 的入口，不按 id 取记录，也不直接拿命令字符串。PR11 只读已验证应用清单，不碰命令目录。

**带参数的记录用整行模板。** `commandLine` 里用命名占位符保存一条完整命令，例如 `input tap {x} {y}`。`render(values)` 只接受 `Int`、`VerifiedApps` 清单里的包名和经过 `parseResolvedComponent` 校验的组件字符串，替换后检查没有残留的 `{`、没有多余参数，再把整行交给 `RootShell.exec`。这是对架构「`commandLine` 是整行跑通的命令」的唯一扩展：点击坐标、包名、亮度和音量本来就是运行时值，逐值存一条记录不可行。模板本身和每个实际值都要在设备上跑通；验证记录里写的是实际渲染后的整行。架构的 `VerifiedCommand` 段已写明这个模板规则。

`press_key` 不接受字符串。`PressKey` 枚举只有 `Home`、`Back`、`Recents`、`Enter`，各自带日志用的 `logName`；模型或其他调用方给的字符串在 PR13 就转成枚举，未知值拒绝，不会到达命令目录。

**构建号检查。** `VerifiedCommands.isBuildVerified(actual)` 做整串相等比较，不做前缀或版本区间。执行器的每个入口先检查两件事：

1. `isBuildVerified(build)` 为真；
2. 当前记录的 `verifiedBuild == build`。

任一为假，执行器返回 `ExecResult.BuildMismatch`，不调用 `shell.exec`，也不提交任何命令。PR7 在「检查设备」里用 `Build.DISPLAY` 调同一个函数，构建号不符就按 `BuildMismatch` 停止，不进入观察；执行器的检查是第二次检查，防止构建号在进程运行期间变化或调用方漏检。

实际构建号从 `android.os.Build.DISPLAY` 取，不新增 `getprop` 命令。设备测试要先确认 `Build.DISPLAY` 与 `getprop ro.build.display.id` 相等；如果这个构建上不相等，改为在目录里增加 `getprop ro.build.display.id` 记录，再按同样的检查。PR7 的构建号固定说法用 `%1$s` 格式化 `VERIFIED_BUILD`，不在字符串资源里再写一遍 `CP3A.261005.005`。

**未验证命令怎么挡在仓库外。** 四条一起用：

- 命令字符串只出现在 `CommandCatalog.kt`。审查时用 `rg` 检查 `app/src/main`，除 PR2 的 `getenforce`、PR4 的 dump 命令和这个文件外，不应再出现 `input `、`settings `、`cmd `、`dumpsys `、`pm `、`am start`、`monkey `。
- `CommandCatalogTest` 固定期望的 id 集合。新增或删除记录必须同时改测试和本 Plan 的验证表，否则测试失败。
- 设备测试逐条执行目录里的记录。新增记录没有对应的设备测试，PR6 的核心验证表就不完整。
- 目录记录只能由本 PR 的验证结果填入。没有在本机构建上跑通的整行不写进 `VerifiedCommands`，也不留注释掉的草稿。

### 命令表

下表是命令目录的完整清单。2026-12-03 已在 `CP3A.261005.005` 的 root shell 上逐条核对了全部整行，见下面的说明；执行器设备测试通过后才算全部验证。`allowsEmptyStdout` 以这次核对和架构规则为准，设备测试再复核。

| id | `commandLine` | `allowsEmptyStdout` | 用途 |
| --- | --- | --- | --- |
| `press_home` | `input keyevent KEYCODE_HOME` | true | `press_key(home)` |
| `press_back` | `input keyevent KEYCODE_BACK` | true | `press_key(back)` |
| `press_recents` | `input keyevent KEYCODE_APP_SWITCH` | true | `press_key(recents)` |
| `press_enter` | `input keyevent KEYCODE_ENTER` | true | `press_key(enter)` |
| `tap` | `input tap {x} {y}` | true | `tap_node` |
| `swipe` | `input swipe {x1} {y1} {x2} {y2} {durationMs}` | true | `swipe`，只给执行器和测试 |
| `foreground_package` | `dumpsys activity activities \| grep -m1 ResumedActivity` | false | `tap_node` 点击前核对 |
| `resolve_activity` | `cmd package resolve-activity --brief {package}` | false | `launch_app` 找启动组件 |
| `start_activity` | `am start -W -n {component}` | false | `launch_app` 启动 |
| `open_settings` | `am start -W -a android.settings.SETTINGS --activity-clear-top` | false | 本地 WLAN 过程的第一步 |
| `read_brightness` | `cmd display get-brightness --unit percentage` | false | 亮度读取 |
| `read_brightness_mode` | `settings get system screen_brightness_mode` | false | 自动亮度判断 |
| `write_brightness` | `cmd display set-brightness {value} --unit percentage` | true | 亮度写入 |
| `read_volume` | `cmd media_session volume --stream 3 --get` | false | 媒体音量范围 |
| `write_volume` | `cmd media_session volume --stream 3 --set {value}` | false | 媒体音量写入 |

说明：

- 四条 `input keyevent` 的键名来自架构的 `KEYCODE_HOME`、`KEYCODE_BACK`、`KEYCODE_APP_SWITCH`、`KEYCODE_ENTER`。2026-12-03 已在 `CP3A.261005.005` 上逐条核对：四条都退出 0、stdout 为空；`HOME` 回到 `bitpit.launcher`，`APP_SWITCH` 打开最近任务，`ENTER` 在设置搜索框里提交。
- `input tap`、`input swipe`、`input keyevent` 的 `allowsEmptyStdout` 固定为真。2026-12-03 用 `tap` 从设置首页进入「网络和互联网」，用 `swipe 540 1800 540 600 250` 让设置首页变化（dump 节点 72 → 86，56 个 bounds 改变），两条都退出 0 且 stdout 为空。
- `write_brightness` 的参数顺序来自 `cmd display help`。2026-12-03 关闭自动亮度后写入 40，读回 `40.000004`，stdout 为空，退出 0；随后恢复亮度并打开自动亮度。所以 `allowsEmptyStdout` 改为 `true`，不能按缺省 `false` 判成 `CommandFailed`。
- `write_volume` 的 `--set INDEX` 来自 `cmd media_session help`。2026-12-03 写入 5 后读回 5，再恢复 0；stdout 是多行 `[V]`，所以 `allowsEmptyStdout` 仍为 `false`。
- `read_brightness` 返回 float（本次 `63.77536`）；`read_brightness_mode` 返回 `1`；`read_volume` 返回 `[V] volume is 0 in range [0..25]`。这三条仍要在执行器里跑，因为执行器走的是应用自己的 root shell，不是 adb。
- `open_settings` 不带清栈参数时，2026-12-03 从已有设置任务回到的是上次的 `SubSettings` 子页，不是设置首页；加 `--activity-clear-top` 后落到 `SettingsHomepageActivity`，从设置子页和桌面都能回到首页。目录记录必须带这个参数。
- `foreground_package` 在 launcher、时钟、设置和设置搜索页（键盘打开）都读到了对应应用包名，没有读成输入法；输出前缀可能是 `topResumedActivity=`。`dumpsys` 管道关闭时会往 stderr 打 `Broken pipe`，退出码仍为 0，执行器忽略 stderr。
- `launch_app` 用 `resolve_activity` 加 `start_activity` 两条命令。2026-12-03 对时钟和 AutoDroid 都解析出组件并以 `Status: ok` 启动；`am start -p <包名>` 对本应用失败，`monkey` 会注入事件且输出噪音大，两者都不进目录。

### 输出判定

`commandError(result, allowsEmptyStdout)` 是纯函数，返回 `ExecError?`：null 表示这条命令按目录规则成功，非 null 只可能是 `CommandTimeout` 或 `CommandFailed`。`cancelled` 由执行器在调用 `commandError` 之前处理，返回 `ExecResult.Cancelled`，不算命令失败；PR7 读 `StopController.reason`，有 `UserStop` / `EmergencyStop` 就按停止，没有原因再按 `CommandFailed`。

`commandError` 的顺序：

1. `result.timedOut` 为真，返回 `CommandTimeout`。`RootShell` 已经关掉 shell，下一次调用会重建，不重试这条命令。
2. `result.exitCode != 0`，返回 `CommandFailed`。
3. `result.exitCode == 0` 且 `stdout.trim().isEmpty()`：`allowsEmptyStdout` 为真返回 null，为假返回 `CommandFailed`。
4. 其余情况返回 null。

root 不可用时 `RootShell.exec` 返回退出码 -1、输出为空，`commandError` 按 `CommandFailed`。PR7 的检查设备已经用 `DeviceProbe` 挡过 `NoRoot`，执行器不另设 root 错误。

`stderr` 只留在 `ShellResult` 里，不参与成败判定，不写日志。`dumpsys ... | grep -m1` 在 grep 提前退出时会让 dumpsys 往 stderr 写 `Broken pipe`，这条不影响退出码和结果。`stdout` 全空白按空处理，因为 `RootShell` 会把多行拼成字符串，单独一个换行不应算有内容。

`allowsEmptyStdout` 的边界：

- 为真的记录：四条 `input keyevent`、`tap`、`swipe`、`write_brightness`。四条按键、点击和滑动是架构点名的注入命令，成功时可以没有标准输出；`write_brightness` 在 2026-12-03 的本机核对中成功时 stdout 为空。
- 为假的记录：其余八条，包括 `foreground_package`、`resolve_activity`、`start_activity`、`open_settings`、三条读取和 `write_volume`。这些命令按架构的缺省规则处理，空输出说明命令没有按预期工作。`write_volume` 在 2026-12-03 的 adb 核对里有三行 `[V]` 输出，不走空输出成功。
- `resolve_activity` 的 `No activity found` 是非空 stdout，按成功返回给执行器，再由执行器判成 `AppNotVerified`。空 stdout 仍是 `CommandFailed`。
- `start_activity` 的 `Status: ok` 是非空 stdout；退出 0 但输出里没有 `Status: ok` 时，执行器判成 `CommandFailed`。
- `open_settings` 也按 `Status: ok` 判定：退出 0 且 stdout 含 `Status: ok` 才算成功，否则 `CommandFailed`。设备测试记录整行输出；实跑不满足时把缺少的检查补进执行器。

### 已验证的前台包读取

候选命令是：

```text
dumpsys activity activities | grep -m1 ResumedActivity
```

2026-12-03 在 adb shell 和 root shell 上都核对到它退出 0、stdout 恰好一行。root 下的实际行是：

```text
    topResumedActivity=ActivityRecord{186076421 u0 com.google.android.deskclock/com.android.deskclock.DeskClock t564}
```

普通 shell 下也看到过 `ResumedActivity: ActivityRecord{...}`。两者的共同点是 `ActivityRecord{... u<用户号> <包名>/<组件> ...}`，解析只认这一段：

```text
ActivityRecord\{[^}]*\s+u\d+\s+([A-Za-z0-9_.]+)/
```

接受的规则：

- 退出 0，`cancelled` 和 `timedOut` 都为假，stdout 里至少有一处上述匹配。
- 取第一处匹配的包名，整串与目标节点的 `packageName` 相等，不做前缀、大小写或别名比较。
- 包名必须是合法的 Android 包名片段（字母、数字、下划线、点），不能是 `null`、`NotificationShade`、`Window` 这类词。
- 包名为空、只有 `topResumedActivity=null`、只有 `mCurrentFocus` 行、输出无法匹配，都算读不到。

不采用的候选：

- `dumpsys window | grep -m1 mCurrentFocus`：锁屏或通知栏展开时返回 `Window{... NotificationShade}`，不是应用包名。输入法窗口也可能出现在这里，点击会被误拒。
- `dumpsys activity top | grep -m1 ACTIVITY`：锁屏时返回桌面或上一个 `ACTIVITY`，不保证是当前前台应用。

读不到时 `tap_node` 不点击，返回 `ForegroundUnavailable`，按 `NodeIdExpired` 处理：第一次把错误文本回给模型，第二次同一目标停止。读取本身的超时、非 0、空输出和解析失败都归 `ForegroundUnavailable`，不单报 `CommandTimeout`，因为这条读取不产生动作，架构对它的失败只给了 `NodeIdExpired`。shell 在等待期间退出（`cancelled = true`）返回 `ExecResult.Cancelled`；协程取消按 PR2 的契约原样抛出 `CancellationException`，不转成结果。

一次点击只跑这一条前台命令，不在失败后再试第二条候选。目录只保留 `dumpsys activity activities | grep -m1 ResumedActivity` 这一条；2026-12-03 已在 launcher、时钟、设置和设置搜索页（键盘打开）核对到正确包名。设备测试继续覆盖通知栏展开和锁屏，记录实际输出，不因此增加第二条候选。

### tap_node

执行器签名是 `suspend fun tapNode(store: ObservationStore, nodeId: Int, expectedObservationId: Long): ExecResult<Unit>`。`ObservationStore` 由 PR7 持有并在 `task` 调度器上使用，执行器只在同一个调度器上调用，不加锁。

构建号检查通过后，解析顺序是：

1. 比较 `store.currentObservationId()` 与 `expectedObservationId`。两者不一致（含当前没有观察）返回 `NodeIdExpired`，不解析节点、不读前台包、不发 `input tap`。
2. `store.node(nodeId)` 为 null，返回 `NodeIdExpired`，不查前台包。
3. 节点 `clickable` 为真，目标就是它；否则沿 `parentId` 逐级向上，取第一个 `clickable` 为真的祖先。
4. 向上过程中 `parentId` 为 null、指向不存在的节点，或出现环，返回 `TargetNotClickable`。环用已访问 id 集合挡住，不依赖解析器一定没有坏数据。
5. 目标的 `bounds.isEmpty` 为真（宽或高小于等于 0），返回 `EmptyBounds`。不计算中心点。
6. 目标 `packageName` 为 null，返回 `ForegroundMismatch`。没有包名就无法核对前台，按不点处理。
7. 跑前台包读取。读不到返回 `ForegroundUnavailable`；与目标包名不相等返回 `ForegroundMismatch`。
8. 用 `bounds.centerX`、`bounds.centerY` 取整数中心，渲染 `input tap {x} {y}`，按 `allowsEmptyStdout = true` 执行。
9. 命令成功就返回成功。执行器不做点击后复查，也不重试；PR7 在动作后观察，按结构指纹判断有没有变化。

代次检查在节点解析之前：调用方传旧观察的编号时，即使新观察里恰好有同号节点，也返回 `NodeIdExpired`，不会点到新节点，也不会先跑前台命令。

不检查 `enabled`、`selected`、`focused` 或 `password`。禁用节点点了没反应，由动作后的观察兜底；密码和敏感界面由 PR5 的安全闸在更早的位置拒绝。目标 bounds 来自当前 dump，执行器不读 `wm size`，不按屏幕尺寸裁剪或缩放。

前台包核对和点击是两条命令，中间屏幕可能变化。这个窗口不消除；点击后的观察负责发现没有变化。执行器能在点击前把「已经切到别的应用」这种情况挡住，这是本 PR 的边界。

**错误映射和检查位置：**

| 情况 | 执行器结果 | 默认停止原因 | 第一次 / 第二次 |
| --- | --- | --- | --- |
| 观察代次不一致，或编号不在当前观察 | `Failure(NodeIdExpired)` | `NodeIdExpired` | 第一次回错误文本，第二次停止 |
| 没有可点击祖先 | `Failure(TargetNotClickable)` | 无 | 回错误文本；同一目标第二次 `RepeatedFailure` |
| 目标 bounds 为空 | `Failure(EmptyBounds)` | 无 | 同上 |
| 前台包读不到 | `Failure(ForegroundUnavailable)` | `NodeIdExpired` | 第一次回错误文本，第二次停止 |
| 前台包与目标不一致，或目标包名为空 | `Failure(ForegroundMismatch)` | `NodeIdExpired` | 同上 |
| 点击命令非 0 或空输出不被允许 | `Failure(CommandFailed)` | `CommandFailed` | 任务失败，不重试 |
| 点击命令超时 | `Failure(CommandTimeout)` | `CommandTimeout` | 任务失败，不重试 |
| shell 在等待期间退出 | `Cancelled` | 无 | PR7 读 `StopController.reason` |

PR13 网关只做参数层的事：工具名在八个之内、`argumentsJson` 能解析、编号是正整数、字段类型正确、亮度整数在 0–100。编号是否存在、有没有可点击祖先、bounds 是否为空、前台包是否一致，都在执行器里查，因为网关不持有设备状态，PR7 的本地过程也会直接调用执行器。网关负责第一次错误文本、第二次 `RepeatedFailure` / `NodeIdExpired` 的计数和停止，执行器不计数。

### 已验证应用

`VerifiedApps` 是安装包内的只读清单，固定放两个已经在本机确认安装的应用：

| 包名 | 名称 | 为什么选它 |
| --- | --- | --- |
| `com.google.android.deskclock` | 时钟 | 系统应用，Pixel 8 自带；启动后有独立界面，适合做 `launch_app` 和点击的设备检查 |
| `com.autodroid.assistant` | AutoDroid 自己 | 本机演示应用，随本应用一起安装；不引入第二个模块，也不依赖额外 APK |

`com.google.android.calculator` 也已安装，但不进这份清单：PR14 的五条固定任务不需要它，当前两个应用已经覆盖启动、导航和中文写入。以后要用计算器，按下面的 APK 更新规则新增并重新验证。不加入 `com.android.settings`：架构规定打开设置走已验证的设置命令，不算 `launch_app` 的目标。不加入 `bitpit.launcher`：回到桌面用 `press_key(home)`，不绑定桌面包名。

**安装和启动怎么验证。** `launchApp(packageName)` 的顺序：

1. 构建号检查。
2. `VerifiedApps.verifiedPackage(packageName)` 返回清单里的原字符串；不在清单，返回 `AppNotVerified`，不跑 shell。
3. 跑 `resolve_activity`：`cmd package resolve-activity --brief {package}`。输出里必须有一行形如 `<包名>/<组件>` 的组件；`/` 前是包名，必须等于清单里的包名；`/` 后可以是全限定组件名，也可以是以 `.` 开头的简写，例如 `com.autodroid.assistant/.ui.MainActivity`。`No activity found` 或其他无法解析的文本返回 `AppNotVerified`；空输出由 `commandError` 判成 `CommandFailed`，非 0 退出也按 `CommandFailed`，都不启动。
4. 跑 `start_activity`：`am start -W -n {component}`。退出 0 且 stdout 含 `Status: ok` 才算成功；否则 `CommandFailed`。
5. 执行器不做启动后前台核对。PR7 在动作后观察；设备测试在启动后立刻读前台包，确认是目标包名。

`resolve_activity` 同时回答了「已安装」和「有启动入口」两件事。一个包已安装但没有 launcher activity 时，找不到组件，按 `AppNotVerified` 处理，不写进清单。`pm list packages` 只在排查时用，不作为产品命令；它未安装时退出 0、stdout 为空，和 `allowsEmptyStdout` 的语义容易混淆。

**新增应用的 APK 更新规则。** 清单是安装包内的只读表，没有运行时写入、界面编辑、扫描全部已安装应用或 `QUERY_ALL_PACKAGES`。新增或删除一个应用，必须改 `VerifiedApps`、在这台手机上验证安装、启动和前台包、跑完设备测试，再发一版新 APK；和命令目录的更新方式一致。清单为空时 `launch_app` 不可用，检查清单的「已验证应用列表」行显示没有可用目标，这是 R15 要避免的状态，PR6 合并前至少保留一个可用包。

### 亮度

**读取。** `read_brightness` 的候选是 `cmd display get-brightness --unit percentage`。2026-12-03 返回 `50.258827`、`65.83229` 这类 float。解析顺序：

1. `stdout.trim().toFloatOrNull()`，null、NaN、无穷大返回 `BrightnessReadInvalid`。
2. `roundToInt()` 四舍五入。
3. 结果必须在 0–100 之内，越界返回 `BrightnessReadInvalid`。

`100.4` 取整成 100，算合法；`-0.4` 取整成 0，也算合法。设备不会返回这两个值，边界只防止脏输出。

**自动亮度。** `read_brightness_mode` 的候选是 `settings get system screen_brightness_mode`。解析规则：

| stdout（trim 后） | 结果 |
| --- | --- |
| `0` | `BrightnessMode.Off`，可以写 |
| `1` | `BrightnessMode.On`，返回 `AutoBrightnessOn`，不写 |
| 其他文本，包括 `null` | 解析为 null，返回 `BrightnessModeUnavailable`，不写 |
| 空输出、非 0、超时 | `CommandFailed` / `CommandTimeout`，不写 |

`settings get` 不允许空 stdout，所以空输出按命令失败处理。`null` 或别的文本说明这个构建的设置键和预期不同，安全做法是不写。

**写入。** 候选是 `cmd display set-brightness {value} --unit percentage`，参数顺序来自 `cmd display help`。先检查 `value`：必须是 0–100 的整数，越界返回 `BrightnessOutOfRange`，不读模式也不写。范围合法时再读自动亮度模式；只有模式是 `0` 才执行写命令。

`set_brightness` 的拒绝规则：

- 自动亮度为 `1`：返回 `AutoBrightnessOn`。PR13 当成一次工具错误，把错误文本回给模型，不设停止原因；同一错误第二次按 `RepeatedFailure`。PR7 的本地亮度说法在预检时读到 `1`，按 `ArgumentOutOfRange` 停止，不写设置。
- 模式命令本身失败（空输出、非 0、超时）：返回 `CommandFailed` 或 `CommandTimeout`，不写。命令成功但内容是 `null` 或其他文本：返回 `BrightnessModeUnavailable`，不写。PR7 都按 `CommandFailed`，PR13 按工具错误。
- 亮度值越界：返回 `BrightnessOutOfRange`。PR7 的本地说法按 `ArgumentOutOfRange`；PR13 在网关层就拒绝，执行器这一层是防御。

写入不读回当前亮度，也不复查界面。`set_brightness` 不改界面结构，PR7 不重新观察。设备测试在写入后读一次，确认读回值在 40 ± 1；如果写命令把自动亮度模式从 `0` 改成 `1`，这条候选不能用于产品，PR6 的亮度写入不算完成。

### 音量

**读取。** `read_volume` 的候选是 `cmd media_session volume --stream 3 --get`。2026-12-03 的 stdout 是：

```text
[V] will control stream=3 (STREAM_MUSIC)
[V] will get volume
[V] Connecting to AudioService
[V] volume is 0 in range [0..25]
```

解析用正则 `volume is (\d+) in range \[(\d+)\.\.(\d+)]`，在整段 stdout 里找最后一处匹配，不假设第一行或最后一行。返回 `VolumeLevel(current, minimum, maximum)`；`minimum > maximum`、当前值不在范围内、没有匹配，都返回 `VolumeRangeUnavailable`。

`--stream 3` 是 `STREAM_MUSIC`，产品只调媒体音量，不碰铃声和通知。范围是运行时读到的，当前设备是 0–25；不写死 0–15，也不缓存上一次的范围。

**写入。** 候选是 `cmd media_session volume --stream 3 --set {value}`。`setVolume(value)` 先读范围和当前值，`value` 不在 `minimum..maximum` 内返回 `VolumeOutOfRange`，不写；范围内才执行写命令。写入成功只看退出码，不读回。设备测试先记下当前值，写一个与当前值不同的合法值（当前为 0 时写 1），写入后读一次确认等于写入值，再恢复原值。

读取命令本身失败（空输出、非 0、超时）返回 `CommandFailed` 或 `CommandTimeout`；命令成功但范围解析失败返回 `VolumeRangeUnavailable`。PR7 的本地音量说法在预检时读不到范围，按 `CommandFailed` 停止，不执行；PR13 当成工具错误，第二次按 `RepeatedFailure`。音量写入不改界面结构，PR7 不重新观察。

### swipe

`swipe` 是执行器入口，不是工具：

```kotlin
suspend fun swipe(
    fromX: Int,
    fromY: Int,
    toX: Int,
    toY: Int,
    durationMs: Int,
): ExecResult<Unit>
```

- 坐标和时长必须是合法的非负像素、正整数毫秒，否则返回 `InvalidArgument`，不执行。
- 渲染 `input swipe {x1} {y1} {x2} {y2} {durationMs}`，`allowsEmptyStdout = true`。
- 不做前台包核对，也不做点击式的目标解析。调用方负责在安全闸允许的观察之后决定滑动的位置；PR6 没有调用方，只有设备测试和以后可能出现的本地过程。
- 设备测试用 250 ms，和可行性评估记录的 0.330 秒同一量级；执行器不额外等待，命令上限仍是 `RootShell` 的 15 秒。

为什么不是工具：

- 架构的工具闭集是 `get_screen`、`tap_node`、`type_text`、`press_key`、`launch_app`、`set_brightness`、`set_volume`、`done`，一共八个。加 `swipe` 就是第九个工具，需要新的参数校验、动作预算、错误文本和模型协议，超出本 PR。
- `InvalidArgument` 只由 `swipe` 的非法参数产生；`swipe` 不是工具，PR13 的 `ToolErrorKind` 不应包含 `InvalidArgument`。如果 PR13 的映射表写了这一项，按本 Plan 删掉。
- 当前没有任务需要滑动。第一档 WLAN 过程是三次点击，不需要列表滚动；PR14 的五条任务也按不滚动筛选。
- 执行器入口已经有用途：设备测试用它验证注入命令的空 stdout 规则，以后的本地过程可以直接调用，不需要经过模型。
- 如果以后确实要让模型滑动，那是新的产品决定，另开 PR，不在 PR6 预留工具位。

设备测试在设置页上做：先 dump 一次，记下节点集合；执行 `swipe`，再 dump 一次；断言两次观察的节点集合或 bounds 有变化。测试用当前 dump 的 bounds 算起点和终点，不读 `wm size`，也不把 1080×2400 写进产品代码。

### 包与文件

| 文件 | 内容 | 职责 |
| --- | --- | --- |
| `exec/CommandCatalog.kt` | `VerifiedCommand`、`VerifiedCommands`、`render` | 命令目录、构建号、空 stdout 标志 |
| `exec/VerifiedApps.kt` | `VerifiedApps`、`verifiedPackage` | 已验证应用清单 |
| `exec/CommandExecutor.kt` | `CommandExecutor`、`ExecResult`、`ExecError`、`PressKey` | 执行器入口和结果类型 |
| `exec/TapTarget.kt` | `resolveTapTarget`、`TapResolution` | 编号、祖先、bounds 的纯解析 |
| `exec/CommandOutput.kt` | `commandError`、`BrightnessMode`、`VolumeLevel`、前台包 / 亮度 / 音量 / 组件解析 | 纯函数，JVM 可测 |
| `task/StopReason.kt` | 新增五个成员 | 本 PR 生产的停止原因 |

`exec` 的新文件不依赖 Android 框架类，除了 `Build.DISPLAY` 由调用方以字符串传入。`CommandExecutor` 的构造参数是 `ShellRunner`、构建号字符串，运行时由 PR7 用 `RootShell` 和 `Build.DISPLAY` 创建，测试用假 `ShellRunner` 和固定构建号。

### 错误与停止原因

执行器的结果类型：

```kotlin
sealed interface ExecResult<out T> {
    data class Success<T>(val value: T) : ExecResult<T>
    data object BuildMismatch : ExecResult<Nothing>
    data class Failure(val error: ExecError) : ExecResult<Nothing>
    data object Cancelled : ExecResult<Nothing>
}

enum class ExecError {
    NodeIdExpired,
    TargetNotClickable,
    EmptyBounds,
    ForegroundUnavailable,
    ForegroundMismatch,
    AppNotVerified,
    AutoBrightnessOn,
    BrightnessOutOfRange,
    BrightnessModeUnavailable,
    BrightnessReadInvalid,
    VolumeOutOfRange,
    VolumeRangeUnavailable,
    InvalidArgument,
    CommandFailed,
    CommandTimeout,
}
```

`ExecError` 不携带 `StopReason`，`exec` 不 import `task`。映射由 PR7 / PR13 做：

| 执行器结果 | PR7 本地过程 / 任务 | PR13 工具网关 |
| --- | --- | --- |
| `NodeIdExpired`、`ForegroundUnavailable`、`ForegroundMismatch` | `NodeIdExpired` | `NodeIdExpired` |
| `AppNotVerified` | 不产生（本 PR 不调 `launch_app`） | 第一次错误文本；第二次 `AppNotVerified` |
| `CommandTimeout` | `CommandTimeout` | `CommandTimeout` |
| `CommandFailed` | `CommandFailed` | `CommandFailed`（任务失败，不回错误文本） |
| `BrightnessReadInvalid`、`BrightnessModeUnavailable`、`VolumeRangeUnavailable` | `CommandFailed` | 工具错误；第二次 `RepeatedFailure` |
| `TargetNotClickable`、`EmptyBounds` | `ScreenUnclear`（停止，本地过程没有模型可回错误文本） | 工具错误；第二次 `RepeatedFailure` |
| `InvalidArgument` | 不产生（本 PR 只有 `swipe` 的非法参数产生它） | 不产生；`swipe` 不是工具，PR13 的 `ToolErrorKind` 不映射这一项 |
| `AutoBrightnessOn` | `ArgumentOutOfRange` | 工具错误；第二次 `RepeatedFailure` |
| `BrightnessOutOfRange`、`VolumeOutOfRange` | `ArgumentOutOfRange` | 工具错误；第二次 `RepeatedFailure` |
| `Cancelled` | 读 `StopController.reason`；没有原因按 `CommandFailed` | 同左 |
| `BuildMismatch` | `BuildMismatch` | `BuildMismatch` |

`task/StopReason.kt` 本 PR 只新增五个成员，都是本 PR 有生产者的：

```kotlin
enum class StopReason(val isFailure: Boolean) {
    UserStop(false),
    BuildMismatch(false),
    NodeIdExpired(false),
    AppNotVerified(false),
    CommandTimeout(true),
    CommandFailed(true),
}
```

- 已有成员保持原顺序，新成员按上表加入；`isFailure` 按架构「停止原因」的终态列填。
- 如果 PR5 已经先合并，枚举里已有它的六个成员，本 PR 只追加这五个，不重复。
- `BuildMismatch` 不在 PR5 的清单里，但架构的停止原因表有它，本 PR 是它的生产者，所以在这里加。
- `InputChannelUnavailable` 留 PR10。PR6 不做 `type_text`，这个原因在本 PR 没有生产者；本 PR 不提前加成员，等 PR10 实现无障碍写入时再加。
- `ArgumentOutOfRange`、`RepeatedFailure`、`NoScreenChange`、`ObservationLimit`、`ActionLimit`、`TrailingObservationFailed` 留 PR7，模型侧原因留 PR12 / PR13，`EmergencyStop` 留 PR15。本 PR 不提前加没有生产者的成员。

### 边界

- 不建 `ToolGateway`、`TaskEngine`、`TaskState`、`ObservationStore` 实例、`SafetyGate`、dump、`type_text`、`get_screen`、`done`、模型客户端、无障碍、界面、前台服务、通知栏和悬浮球。
- 不数观察、动作和请求预算，不判 `NoScreenChange`、`ObservationLimit`、`ActionLimit`、`RepeatedFailure`、`NodeIdExpired` 的第一次 / 第二次。执行器只返回错误，停止策略在 PR7 / PR13。
- 不判断锁屏、通知栏、密码、支付词或节点上限；这些是 PR5 安全闸的判定。执行器只核对前台包名，调用方必须先过安全闸。
- 不写操作日志。PR6 没有任务序号，工具行的 `task`、`arg`、`ms` 由 PR7 在任务边界写；执行器不碰 `OperationLog`，也不把 stdout / stderr 写进日志。
- 不执行 `input text`、`setenforce`、`screencap`、`wm size`，不写 `/sdcard`，不套 `su -c`。所有命令已经在 root shell 里。
- 不新增权限、`<queries>`、service、receiver、provider 或运行时依赖。`launch_app` 不扫描全部已安装应用，不申请 `QUERY_ALL_PACKAGES`。
- 不把从手机拷回的真实 dump XML、命令输出原文或界面文字放进产品代码和测试夹具。本 Plan 只引用验证所需的输出格式；测试断言只写包名、编号、resource-id、bounds、计数和错误类型。

## 关键实现

1. 新建 `exec/CommandCatalog.kt`：
   - `VerifiedCommand` 四个字段；
   - `VerifiedCommands` 的 `VERIFIED_BUILD`、私有工厂、十五条记录、`all`、`isBuildVerified`；
   - `VerifiedCommand.render(values)`，只接受 `Int`、`VerifiedApps` 清单里的包名和经过 `parseResolvedComponent` 校验的组件字符串；缺参数、多参数、残留 `{` 或类型不对时抛 `IllegalArgumentException`。
2. 新建 `exec/VerifiedApps.kt`：`object VerifiedApps`，`val packages: List<String>` 放时钟和 AutoDroid，`fun verifiedPackage(name: String): String?` 返回清单里的原字符串。
3. 新建 `exec/TapTarget.kt`：`data class TapTarget(node, x, y)`、`sealed interface TapResolution` 和 `fun resolveTapTarget(nodeId, lookup: (Int) -> ScreenNode?): TapResolution`。`TapResolution` 有四个结果：`Target`、`NodeIdExpired`、`NotClickable`、`EmptyBounds`。按「tap_node」的解析顺序实现，环用已访问集合挡住。
4. 新建 `exec/CommandOutput.kt`：
   - `fun commandError(result: ShellResult, allowsEmptyStdout: Boolean): ExecError?`，null 表示成功；
   - `fun parseForegroundPackage(stdout: String): String?`；
   - `fun parseBrightnessPercent(stdout: String): Int?`；
   - `enum class BrightnessMode { Off, On }` 和 `fun parseBrightnessMode(stdout: String): BrightnessMode?`；
   - `data class VolumeLevel(val current: Int, val minimum: Int, val maximum: Int)` 和 `fun parseVolume(stdout: String): VolumeLevel?`；
   - `fun parseResolvedComponent(stdout: String): String?`。
5. 新建 `exec/CommandExecutor.kt`：
   - `ExecResult`、`ExecError`、`PressKey`（含 `logName`）；
   - `CommandExecutor(shell: ShellRunner, build: String)`；
   - `pressKey`、`tapNode`、`swipe`、`launchApp`、`openSettings`、`readBrightness`、`readBrightnessMode`、`setBrightness`、`readVolume`、`setVolume`；
   - 私有 `run(record, values): ExecResult<String>` 做构建号检查、渲染、`shell.exec`、`commandError`；成功时把 stdout 交给调用方解析；
   - 私有 `readForegroundPackage()` 把前台读取的失败统一成 `ForegroundUnavailable`，`Cancelled` 原样返回。
6. 修改 `task/StopReason.kt`，只加 `BuildMismatch`、`NodeIdExpired`、`AppNotVerified`、`CommandTimeout`、`CommandFailed` 五个成员，各带一行 KDoc。
7. 加 JVM 测试：`CommandCatalogTest`、`CommandOutputTest`、`ForegroundPackageTest`、`TapTargetTest`、`BrightnessParseTest`、`VolumeParseTest`、`VerifiedAppsTest`、`CommandExecutorTest`。
8. 加设备测试：`BuildGateDeviceTest`、`PressKeyDeviceTest`、`ForegroundPackageDeviceTest`、`TapDeviceTest`、`LaunchAppDeviceTest`、`OpenSettingsDeviceTest`、`BrightnessDeviceTest`、`VolumeDeviceTest`、`SwipeDeviceTest`。
9. 构建、跑 JVM 测试和设备测试，按「核心验证」逐条检查。设备测试结束后重装应用、按当时 uid 在 Magisk 重新授权，再做界面回归。

文件结构：

```text
app/src/main/java/com/autodroid/assistant/
├── exec/
│   ├── RootShell.kt              （不改）
│   ├── ShellRunner.kt            （不改）
│   ├── ShellResult.kt            （不改）
│   ├── CommandCatalog.kt
│   ├── VerifiedApps.kt
│   ├── CommandExecutor.kt
│   ├── TapTarget.kt
│   └── CommandOutput.kt
└── task/
    └── StopReason.kt             （修改）

app/src/test/java/com/autodroid/assistant/exec/
├── CommandCatalogTest.kt
├── CommandOutputTest.kt
├── ForegroundPackageTest.kt
├── TapTargetTest.kt
├── BrightnessParseTest.kt
├── VolumeParseTest.kt
├── VerifiedAppsTest.kt
└── CommandExecutorTest.kt

app/src/androidTest/java/com/autodroid/assistant/exec/
├── BuildGateDeviceTest.kt
├── PressKeyDeviceTest.kt
├── ForegroundPackageDeviceTest.kt
├── TapDeviceTest.kt
├── LaunchAppDeviceTest.kt
├── OpenSettingsDeviceTest.kt
├── BrightnessDeviceTest.kt
├── VolumeDeviceTest.kt
└── SwipeDeviceTest.kt
```

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，Android 17 / SDK 37，SELinux `Enforcing`。
- 设备已解锁，通知栏已收起。锁屏和通知栏展开只用于前台包读取的边界检查。
- Magisk 已给 `com.autodroid.assistant` 授权。`connectedDebugAndroidTest` 结束后应用会被卸载，重装后按当时 uid 重新授权。
- 自动亮度由测试夹具切换：拒绝路径先设为 `1`，写入路径设为 `0`，测试结束后恢复原值。当前设备是 `1`。
- 媒体音量测试前记下当前值，测试结束后恢复。
- JDK 17、SDK Platform 37.0、Gradle wrapper 9.3.1、AGP 9.1.1。

### JVM 测试

| 测试 | 覆盖 | 预期 |
| --- | --- | --- |
| `CommandCatalogTest` | 目录完整性 | `all` 的 id 集合与上表一致；每条 `verifiedBuild == VERIFIED_BUILD`；id 唯一；`commandLine` 非空、单行；`allowsEmptyStdout` 与上表一致；`isBuildVerified` 对 `CP3A.261005.005` 为真，对 `CP3A.261005.006`、空串为假 |
| `CommandCatalogTest` | 渲染 | `tap(540, 1200)` 得到 `input tap 540 1200`；`swipe`、`start_activity`、`resolve_activity`、`open_settings`、`write_brightness`、`write_volume` 各自的渲染结果与表一致；缺参数、多参数、残留 `{`、组件格式不对都抛 `IllegalArgumentException`；全限定组件和 `com.autodroid.assistant/.ui.MainActivity` 简写都能渲染 |
| `CommandOutputTest` | 退出码和空 stdout | 退出 0 + 空 stdout + `allowsEmptyStdout=true` 返回 null；同一结果 + false 返回 `CommandFailed`；退出 1 返回 `CommandFailed`；`timedOut` 返回 `CommandTimeout`；只有空白的 stdout 按空处理；stderr 非空不改变结果。`cancelled` 由 `CommandExecutorTest` 覆盖 |
| `ForegroundPackageTest` | 前台包解析 | `topResumedActivity=ActivityRecord{... u0 com.google.android.deskclock/...}` 得到 `com.google.android.deskclock`；`ResumedActivity: ActivityRecord{...}` 同样；`topResumedActivity=null`、`mCurrentFocus=Window{... NotificationShade}`、空输出都返回 null；两行 `ActivityRecord` 时取第一行 |
| `TapTargetTest` | 目标和祖先 | 可点击节点取自己；不可点击节点取最近可点击祖先；没有祖先、父编号缺失、环、`bounds` 为空、编号不存在分别得到对应错误；中心点按整数除法 |
| `BrightnessParseTest` | float 和模式 | `55.066006` → 55；`55.5` → 56；`100.4` → 100；`-0.4` → 0；`101`、空串、`NaN`、`Infinity` → 无效；模式 `0` / `1` / `null` / `2` 分别得到 `Off`、`On`、null、null |
| `VolumeParseTest` | 多行范围和当前值 | 四行 `[V]` 输出取到 `0..25` 和当前 0；`range [0..15]` 同样；缺 `range`、`min > max`、当前值越界、空输出 → 无效；边界值 `min` / `max` 合法 |
| `VerifiedAppsTest` | 清单 | 恰好两个包；无重复；都是合法包名；包含时钟和 AutoDroid；不包含设置、桌面和计算器；`verifiedPackage` 只返回清单原字符串 |
| `CommandExecutorTest` | 执行器分支 | 假 `ShellRunner` 下：构建号不符返回 `BuildMismatch` 且不 exec；四条按键选对记录；点击成功、观察代次不一致（新观察同号 + 旧 id，返回 `NodeIdExpired` 且不执行 `input tap`）、编号过期、无祖先、空 bounds、前台读不到、前台不一致、点击非 0、超时、shell 取消；启动未列包、解析不到组件、启动失败；打开设置成功、输出没有 `Status: ok`；自动亮度 `1` 拒绝写入、模式 `0` 写入、模式读不到不写；亮度读取无效、亮度越界；音量范围解析失败、音量越界；`swipe` 非法参数。读取命令的成功用例给可解析的非空 stdout，注入命令的成功用例给空 stdout；写亮度允许空 stdout，写音量仍按空 stdout 判 `CommandFailed` |

`CommandExecutorTest` 不依赖 Android 类，`build` 用固定字符串，`ScreenNode` 和 `ObservationStore` 用 PR4 的纯 Kotlin 类型。

### 设备测试

| 测试 | 覆盖的记录 | 操作 | 预期 |
| --- | --- | --- | --- |
| `BuildGateDeviceTest` | 构建号检查 | 读 `Build.DISPLAY`，用 root 跑 `getprop ro.build.display.id` | 两者都等于 `CP3A.261005.005`；`isBuildVerified` 为真。构建号不符时所有入口返回 `BuildMismatch` 且不执行命令，由 `CommandExecutorTest` 用另一个构建号覆盖 |
| `PressKeyDeviceTest` | `press_home`、`press_back`、`press_recents`、`press_enter` | 逐条调用；home 后用前台读取确认回到桌面；back 从设置页退出；recents 后 dump 有变化；enter 在设置搜索页按下 | 四条都退出成功；`home` 后前台包是 `bitpit.launcher`；没有超时、非 0 或崩溃 |
| `ForegroundPackageDeviceTest` | `foreground_package` | 时钟前台、设置前台、设置搜索页点搜索框让键盘出现，三种状态各读一次 | 三种都读到对应应用包名；键盘打开时仍是应用包名，不是输入法包名 |
| `TapDeviceTest` | `tap` | 设置首页 dump，点一个可点击行；重新 dump 后点一个不可点击文字节点；再用同号新观察 + 旧代次编号、过期编号和切到桌面后的旧观察各试一次 | 两次有效点击进入下一层；旧代次和过期编号返回 `NodeIdExpired`，前台不一致返回 `ForegroundMismatch`，屏幕都不变化；空 bounds 由 `TapTargetTest` 覆盖 |
| `LaunchAppDeviceTest` | `resolve_activity`、`start_activity` | 对 `VerifiedApps.packages` 每个包调用 `launchApp`；再试一个不在清单的包和一个不存在的包 | 每个清单包启动后前台包等于目标包名；未列包和不存在的包返回 `AppNotVerified`，不启动 |
| `OpenSettingsDeviceTest` | `open_settings` | 从桌面、设置子页和本应用前台各调用一次 `openSettings()` | 每次都落到设置首页；记录整行输出，内含 `Status: ok`；命令退出 0；不满足时把检查补进执行器 |
| `BrightnessDeviceTest` | `read_brightness`、`read_brightness_mode`、`write_brightness` | 用测试夹具把自动亮度设为 `1` 后读值和 `setBrightness(40)`；再设为 `0` 后读值、写 40、再读、恢复原值 | `1` 时 `AutoBrightnessOn`，自动亮度仍为 `1`，亮度读回不变；`0` 时写入成功（stdout 为空也算成功），读回 40 ± 1，自动亮度仍为 `0`；恢复后读回原值。不发出写命令由 `CommandExecutorTest` 覆盖 |
| `VolumeDeviceTest` | `read_volume`、`write_volume` | 读范围和当前值；写一个与测试前值不同的合法值（当前为 0 时写 1）；再读；恢复原值；写范围外一个值 | 读到的范围包含下限和上限；写入值合法且与测试前值不同；读回等于写入值；越界返回 `VolumeOutOfRange`，音量读回不变；当前设备读到的范围是 0–25。不发出写命令由 `CommandExecutorTest` 覆盖 |
| `SwipeDeviceTest` | `swipe` | 打开设置，dump 一次，按当前 bounds 从下往上滑，再 dump | 命令成功（空 stdout 也算）；两次观察的节点集合或 bounds 有变化；坐标不来自 `wm size` |

设备测试的夹具命令（`am start -a android.settings.SEARCH_SETTINGS`、`getprop`、`settings put system screen_brightness_mode`、恢复亮度 / 音量）只出现在 `androidTest`，不进产品命令目录；`am start -W -a android.settings.SETTINGS` 是产品 `open_settings` 记录，不在此列。测试在 `finally` 里恢复自动亮度、亮度、音量和界面，失败时也恢复。

### 手工检查

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 构建号 | `adb shell getprop ro.build.display.id`，应用内读 `Build.DISPLAY` | 都是 `CP3A.261005.005`；设备测试的 `BuildGateDeviceTest` 通过 |
| 前台包 | 时钟前台、设置前台、键盘打开，各跑一次 `dumpsys activity activities \| grep -m1 ResumedActivity` | 输出行里是 `ActivityRecord{... u0 <包名>/<组件> ...}`；执行器读到的包名和 `dumpsys` 一致 |
| 前台包边界：通知栏 | 展开通知栏后跑同一条命令 | 读到的仍是应用包名；通知栏遮罩的拒绝由 PR5 安全闸负责，PR6 不用前台包判断遮罩 |
| 前台包边界：锁屏 | 锁屏后跑同一条命令 | 记录实际输出；锁屏的拒绝由 PR5 安全闸负责，执行器只按包名比较 |
| 启动 | 对时钟和 AutoDroid 各跑 `cmd package resolve-activity --brief` 和 `am start -W -n` | 解析出组件；`Status: ok`；前台包等于目标包名 |
| 亮度拒绝 | 打开自动亮度，调用 `setBrightness(40)` | 返回 `AutoBrightnessOn`；自动亮度仍是开；亮度读回不变。不发出写命令由 `CommandExecutorTest` 覆盖 |
| 亮度写入 | 关闭自动亮度，调用 `setBrightness(40)`，再读 | 读回 40 ± 1；自动亮度仍是关；恢复原值后读回原值 |
| 音量 | 读范围并记录当前值，写一个与当前值不同的合法值（当前 0 时写 1），再读 | 范围 0–25；读回等于写入值；恢复原值 |
| 滑动 | 设置页执行 `swipe` | 页面滚动；前后两次 dump 有变化 |
| 命令字符串集中 | `rg -n 'input \|settings \|cmd \|dumpsys \|pm \|am start\|monkey ' app/src/main` | 只命中 `CommandCatalog.kt`、PR2 的 `DeviceProbe.kt`、PR4 的 `ScreenDumper.kt`（实现后） |
| 日志 | 跑完设备测试后看 `files/logs/ops.jsonl` | 没有 stdout、stderr、控件文字或命令字符串；PR6 不新增日志事件 |

### 命令

```bash
# 构建、JVM 测试和安装包检查
./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath

# 设备测试会卸载应用；跑完重装并按当时 uid 在 Magisk 重新授权
./gradlew :app:connectedDebugAndroidTest

# 只读核对
adb -s <pixel-serial> shell getprop ro.build.display.id
adb -s <pixel-serial> shell 'dumpsys activity activities | grep -m1 ResumedActivity'
adb -s <pixel-serial> shell 'cmd display get-brightness --unit percentage'
adb -s <pixel-serial> shell 'settings get system screen_brightness_mode'
adb -s <pixel-serial> shell 'cmd media_session volume --stream 3 --get'
adb -s <pixel-serial> shell 'cmd package resolve-activity --brief com.google.android.deskclock'
adb -s <pixel-serial> shell 'pm list packages com.google.android.deskclock'
```

### 失败判定

构建或 JVM 测试失败、目录里出现没有设备测试的记录、执行器在构建号不符时仍提交命令、除 `CommandCatalog.kt`、`DeviceProbe.kt` 的 `getenforce` 和 PR4 `ScreenDumper.kt` 的 dump 外生产代码出现新的命令字符串、`tap_node` 不先比较观察代次、`tap_node` 没有前台包核对就点击、前台包读不到时仍点击、`launch_app` 接受清单外的包、启动失败仍返回成功、`open_settings` 输出没有 `Status: ok` 仍算成功、自动亮度为 `1` 时写入亮度、亮度写后读回偏差超过 1、音量越界仍写入、`swipe` 被注册成工具、`StopReason` 多出没有生产者的成员、执行器写日志或把 stdout / stderr 入库、`type_text` 或 `get_screen` 提前出现、新增权限或运行时依赖，任一条出现，PR6 都不算完成。

## 风险与决策

- **所有新命令先按候选处理。** 2026-12-03 的 adb 和 root shell 核对证明输出格式；执行器走应用自己的 root shell，整行仍要在设备测试里跑通。候选失败时记录实际输出，改目录或解析器后重跑，不把猜测写进 `VerifiedCommands`。没有跑通的命令不留在仓库里。
- **R5：构建号变化时停用整表。** 系统季度更新后，`Build.DISPLAY` 不再等于 `VERIFIED_BUILD`，执行器返回 `BuildMismatch`，任务在检查设备停止；不跑旧命令，也不自动改写。新构建上的候选要重新跑设备测试，验证结果写进执行记录后才更新目录。
- **前台包命令的 root / shell 差异。** root 下看到 `topResumedActivity=`，普通 shell 下看到 `ResumedActivity:`；解析器按 `ActivityRecord` 里的包名，不看前缀。`mCurrentFocus` 在锁屏和通知栏展开时返回 `NotificationShade`，已排除。目录只保留 `dumpsys activity activities | grep -m1 ResumedActivity` 这一条，设备测试覆盖键盘、通知栏和锁屏。
- **前台读取失败按 `NodeIdExpired`。** 读取的超时、非 0、空输出和解析失败都不点击，统一返回 `ForegroundUnavailable`。这是按架构「读不到...按 `NodeIdExpired` 处理」做的决定；读取的超时、非 0、空输出和解析失败都走这一条，不单独记 `CommandTimeout`，也不动命令目录。
- **`Build.DISPLAY` 还没有在应用里核对。** 设备测试先确认它等于 `getprop ro.build.display.id`。如果这个构建上不相等，增加一条 `getprop ro.build.display.id` 记录，再按同样的检查；不静默降级成不检查。
- **模板 `commandLine` 已写进架构。** 架构的 `VerifiedCommand` 段现在允许命名占位符保存整行模板；点击、包名、亮度和音量是运行时值，逐值存记录不可行。本 Plan 的 `render` 只接受整数、清单内包名和校验过的组件，渲染后的实际整行在设备验证记录里写明。
- **`BuildMismatch` 不在 PR5 的停止原因清单里。** 架构的停止原因表有它，本 PR 是生产者，所以本 PR 加。PR5 先合并时不要重复加；PR5 的清单只是它自己能生产的六个，不是完整表。
- **亮度写入命令已在 root shell 核对。** 2026-12-03 关闭自动亮度后写入 40，读回 `40.000004`，stdout 为空，随后恢复亮度和自动亮度；`cmd display help` 也确认了 `set-brightness BRIGHTNESS [--id] [--unit]` 的顺序。执行器设备测试仍要按应用自己的 root shell 重跑一次；如果写命令会把自动亮度改回 `1`，亮度写入不算完成。
- **亮度读取是 float，不是整数百分比。** 当前读数 `50.258827`、`65.83229` 会随环境光变化；解析取整后比较 0–100，不把某一次读数写死。`settings get system screen_brightness` 是 `16`，不是百分比，不拿它替代 `cmd display`。
- **音量范围是运行时值。** 当前是 0–25，不是 0–15。解析要跳过 `[V]` 开头的诊断行，找 `range [a..b]`；不假设第一行或最后一行。写命令 `--set INDEX` 已核对，读取失败时不写。
- **启动命令用 `resolve_activity` 加 `start_activity`。** `am start -p <包名>` 对本应用失败，`monkey` 会注入事件且输出噪音大，两者都不进目录。`resolve-activity` 同时回答「已安装」和「有启动入口」；启动成功看 `Status: ok`，不看退出码以外的文本猜测。
- **已验证应用清单是 APK 内容。** 清单固定为时钟和 AutoDroid，计算器不进清单。新增应用要改清单、在本机验证、跑设备测试、发新 APK；不做运行时编辑、不扫描全部应用、不申请 `QUERY_ALL_PACKAGES`。清单为空时 `launch_app` 不可用，PR6 合并前至少保留一个可用包。
- **PR4 依赖已补进架构的 PR6 依赖行。** 架构 PR6 现在写依赖 PR2、PR3、PR4；`tap_node` 需要 PR4 的 `ObservationStore` 和 `ScreenNode`。实现顺序按 PR4 → PR6；如果 PR4 还没落地，PR6 只能先写测试和目录，不能编译执行器。PR6 自己的依赖表也已列 PR4，两处一致。
- **PR6 不写日志。** 执行器返回错误和值，PR7 在任务边界按六字段白名单写 `tool` / `arg` / `ms`。PR6 没有任务序号，写 `task: 0` 的工具行会和 PR3 的停止行混在一起，意义不大；日志字段的跨 PR 契约由 PR7 接。
- **设备测试会卸载应用。** `connectedDebugAndroidTest` 结束后包被卸载，重装后 uid 可能变化；按当时的 uid 在 Magisk 超级用户页重新授权，再做界面和 PR2 / PR3 的回归。
- **测试夹具命令不是产品命令。** `getprop`、恢复亮度 / 音量的命令只在 `androidTest` 里用，不进 `VerifiedCommands`，也不出现在生产代码；`am start -a android.settings.SETTINGS` 已是 `open_settings` 的产品记录，测试复用它，不再算夹具命令。
- **点击和前台核对是两次 shell 调用。** 中间屏幕可能变化，这是 R4 接受的虚拟触摸边界；点击后的观察负责发现没有变化。执行器不轮询、不缩短等待，也不在失败后换第二条前台命令重试。
- **`<queries>` 不在 PR6 加。** 包名查询由 PR16 或架构统一处理；PR6 的 `launch_app` 走 root 的 `cmd package resolve-activity` 和 `am start`，不依赖包可见性声明，清单继续保持不加 `<queries>`。

## 执行记录

执行日期：2026-12-03。执行环境：Pixel 8（shiba，`38291FDJH00BSK`），系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`；JDK 17、Gradle wrapper 9.3.1、AGP 9.1.1。使用 debug APK；`connectedDebugAndroidTest` 每次跑完会卸载应用，中间重装和最终回归用过的应用 uid 有 10359、10361、10363、10365、10367、10369，每个都按当时的 uid 在 Magisk `policies` 写入 `policy=2`。改动在工作区，随后提交。

### 实现

- `exec/CommandCatalog.kt`：`VerifiedCommand`（四个字段）和 `render`（命名占位符，只接受 `Int`、`VerifiedApps` 清单原字符串和整串通过 `parseResolvedComponent` 的组件；缺参数、多参数、类型不对、残留花括号都抛 `IllegalArgumentException`）；`VerifiedCommands` 是 `internal object`，只有一处 `VERIFIED_BUILD = "CP3A.261005.005"`、私有工厂、15 条记录、`all` 和 `isBuildVerified`。命令总表与 Plan 的命令表逐条一致，没有增删。
- `exec/CommandOutput.kt`：`commandError`（超时优先，退出码非 0，空 stdout 按 `allowsEmptyStdout`）、`parseForegroundPackage`、`parseBrightnessPercent`、`BrightnessMode` / `parseBrightnessMode`、`VolumeLevel` / `parseVolume`、`parseResolvedComponent`。
- `exec/TapTarget.kt`：`TapTarget`、`TapResolution`、`resolveTapTarget`。编号不存在返回 `NodeIdExpired`，沿父编号找最近可点击祖先，父编号缺失或成环返回 `NotClickable`，目标 bounds 为空返回 `EmptyBounds`，中心点用整数除法。
- `exec/CommandExecutor.kt`：`ExecResult`、`ExecError`、`CommandExecutor(shell, build)`，入口为 `pressKey`、`tapNode`、`swipe`、`launchApp`、`openSettings`、`readBrightness`、`readBrightnessMode`、`setBrightness`、`readVolume`、`setVolume`；私有 `run` 做构建号双重检查、渲染、执行和判定，`readForegroundPackage` 把读取失败统一成 `ForegroundUnavailable`。`tapNode` 先比较 `ObservationStore.currentObservationId()`，再解析编号和祖先。`openSettings` 与 `launchApp` 的启动都要求 stdout 含 `Status: ok`。`exec` 不 import `task`，不写日志。
- `exec/PressKey.kt`：`Home`、`Back`、`Recents`、`Enter` 和各自的 `logName`。
- `exec/VerifiedApps.kt`：时钟和 AutoDroid 两个包，`verifiedPackage` 只返回清单原字符串。
- `task/StopReason.kt`：在 PR5 的六个成员之后追加 `BuildMismatch`、`NodeIdExpired`、`AppNotVerified`（`isFailure=false`）和 `CommandTimeout`、`CommandFailed`（`isFailure=true`），没有加没有生产者的成员。
- 测试：新增 JVM 8 个类 85 条（`CommandCatalogTest` 13、`CommandOutputTest` 8、`ForegroundPackageTest` 7、`TapTargetTest` 8、`BrightnessParseTest` 4、`VolumeParseTest` 7、`VerifiedAppsTest` 4、`CommandExecutorTest` 34）；新增设备测试 9 个类 18 条，另加 `ExecDeviceSupport.kt` 放夹具命令。
- 未改 `AndroidManifest.xml`、`app/build.gradle.kts`、权限、`<queries>`、PR1–PR5 的源码；工作区里唯一的已跟踪文件改动是 `task/StopReason.kt`。

### 验证结果

| 检查 | 实际命令 | 实际结果 |
| --- | --- | --- |
| 构建 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` | `BUILD SUCCESSFUL`；只出现已有的 D8 API 37 警告 |
| JVM 测试 | 同上，读 `app/build/test-results/testDebugUnitTest/*.xml` | 190 条全部通过，0 失败、0 跳过：原有 105 条，新增 85 条（清单见上） |
| 运行时依赖 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | 仍只有 kotlin-stdlib 2.2.10、libsu core 6.0.0、coroutines-android 1.8.0 及传递依赖；没有新增库 |
| 清单与构建文件 | `git diff -- app/src/main/AndroidManifest.xml app/build.gradle.kts`、`git status --short` | 两个文件无改动；没有新权限、`<queries>`、组件或依赖 |
| 命令字符串集中 | `rg -n 'input \|settings \|cmd \|dumpsys \|pm \|am start\|monkey ' app/src/main` 并排除 `CommandCatalog.kt`（表格里的竖线按 Markdown 转义，shell 里是 `|`） | 无输出；命令字符串只在 `exec/CommandCatalog.kt` |
| 设备测试（解锁） | `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.notClass=com.autodroid.assistant.safety.SafetyGateDeviceTest` | `Starting 23 tests`，23/23 完成，0 失败，1 分 15 秒；含新增 18 条和已有的 `RootShellTest` 3、`ScreenDumperDeviceTest` 1、`AndroidKeystoreAliasEraserTest` 1 |
| 设备测试（锁屏） | `input keyevent 26` 两次后 `isKeyguardShowing=true`；安装 APK、按 uid 授权；`./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.autodroid.assistant.safety.SafetyGateDeviceTest` | `Starting 1 tests`，1/1 通过，8 秒；锁屏下 instrumentation 正常启动 |
| 构建号 | `getprop ro.build.display.id`；`BuildGateDeviceTest` 读 `Build.DISPLAY` | 两者都是 `CP3A.261005.005`；`isBuildVerified` 为真；错误构建号的执行器返回 `BuildMismatch` |
| 亮度恢复 | 测试前 `cmd display get-brightness --unit percentage` 为 `49.9634`、模式 `1`；测试后 `settings get system screen_brightness_mode` 与 `cmd display get-brightness` | 最终模式 `1`，亮度随环境光变为 `65.24808`；`settings get system screen_brightness` 前后都是 `16` |
| 音量恢复 | 测试前 `cmd media_session volume --stream 3 --get` 最后一行是 `[V] volume is 0 in range [0..25]`；测试后同命令 | 最终 `volume is 0 in range [0..25]`，与测试前一致 |
| 重装与回归 | `installDebug`、`dumpsys package` 读 uid、`magisk --sqlite` 授权、`am start -W -n com.autodroid.assistant/.ui.MainActivity`，逐页 dump 只取 resource-id 和文字 | 最终 uid 10369，`policy=2`；主界面 root「可用」、SELinux「Enforcing」，有 `open_settings`；设置页有 `view_log`、`clear_log`、`stop_task`、`delete_data`；日志页是 `LogActivity`，显示「还没有日志。」 |
| 前台包边界（通知栏） | 时钟前台，`cmd statusbar expand-notifications` 后运行前台读取 | `topResumedActivity=ActivityRecord{51079689 u0 com.google.android.deskclock/com.android.deskclock.DeskClock t586}`，仍是应用包名 |
| 前台包边界（锁屏） | 时钟前台，锁屏（`isKeyguardShowing=true`）后运行前台读取 | `ResumedActivity: ActivityRecord{51079689 u0 com.google.android.deskclock/com.android.deskclock.DeskClock t586}`；执行器只按包名比较，锁屏拒绝由 PR5 负责 |
| 日志 | 最终重装后打开日志页 | 「还没有日志。」；PR6 不写日志事件，没有 stdout / stderr / 控件文字入库 |

命令目录逐条真机结果：

| id | 设备测试 | 实际结果 |
| --- | --- | --- |
| `press_home` | `PressKeyDeviceTest.homeReturnsToLauncher` | 退出成功；前台包与 `cmd package resolve-activity ... HOME` 解析出的 `bitpit.launcher` 相等 |
| `press_back` | `PressKeyDeviceTest.backLeavesSettings` | 退出成功；前台包不再是 `com.android.settings` |
| `press_recents` | `PressKeyDeviceTest.recentsChangesTheScreen` | 退出成功；前后两次 dump 结构不同，前台为 `com.google.android.apps.nexuslauncher/.com.android.quickstep.RecentsActivity` |
| `press_enter` | `PressKeyDeviceTest.enterIsAcceptedOnSettingsSearch` | 退出成功；搜索页前台正常 |
| `tap` | `TapDeviceTest.clickableRowAndTextChildAreTapped` | 点击设置首页整行后结构变化并进入下一层；再点一个不可点击文字节点的可点击祖先成功 |
| `swipe` | `SwipeDeviceTest.swipeScrollsSettings` | 退出成功；设置首页前后两次 dump 结构不同 |
| `foreground_package` | `ForegroundPackageDeviceTest` 三条 | 时钟、设置、键盘打开三种状态都读到对应包名；键盘打开时读 `com.google.android.settings.intelligence`，不是 `doubaoime` |
| `resolve_activity` | `LaunchAppDeviceTest` | 时钟和 AutoDroid 都解析出 `<包名>/<组件>`；未列包和不存在的包返回 `AppNotVerified` |
| `start_activity` | `LaunchAppDeviceTest` | 两个包启动输出都含 `Status: ok`，启动后前台包等于目标包名 |
| `open_settings` | `OpenSettingsDeviceTest` | 从桌面、搜索子页和本应用前台调用都落到 `SettingsHomepageActivity`；输出含 `Status: ok` |
| `read_brightness` | `BrightnessDeviceTest` | 自动亮度开、关两种状态都读取成功；自动亮度开着时的读数只记录、不比较 |
| `read_brightness_mode` | `BrightnessDeviceTest` | 读到 `On` / `Off`，与 `settings get system screen_brightness_mode` 一致 |
| `write_brightness` | `BrightnessDeviceTest` | 模式 `1` 时返回 `AutoBrightnessOn`，模式仍为 `1`；模式 `0` 时写 40，读回在 40 ± 1；写入后模式仍为 `0` |
| `read_volume` | `VolumeDeviceTest` | 读到 `0..25`，当前 0 |
| `write_volume` | `VolumeDeviceTest` | 写 1 后读回 1；写 26 返回 `VolumeOutOfRange` 且读回不变；恢复 0 后读回 0 |

### 偏差与记录

- **`PressKey` 单独放 `exec/PressKey.kt`。** Plan 的文件表把 `PressKey` 写在 `CommandExecutor.kt` 里，本次按实现范围拆成单独文件，枚举内容和行为不变。
- **Android 的 ICU 正则不接受单个转义的 `{`。** `CommandCatalog` 的占位符正则最初写成 `\{([A-Za-z0-9_]+)}`，JVM 测试通过，但第一次设备测试在 `VerifiedCommands` 初始化时报 `PatternSyntaxException`；改成 `[{]([A-Za-z0-9_]+)[}]`，`ACTIVITY_RECORD` 也改成 `[{]`，两端一致后设备测试通过。
- **设备测试方法的返回类型。** 第一次设备运行有 4 个测试类报 `initializationError`：`= runBlocking { ... }` 的最后一个表达式不是 `Unit` 时，JUnit 认为方法不是 void。测试方法改成显式 `: Unit`，JVM 代码未改。
- **搜索页的动作名。** 本机构建上 `am start -a android.settings.SEARCH_SETTINGS` 报 `unable to resolve Intent`；`android.settings.APP_SEARCH_SETTINGS` 解析到 `com.google.android.settings.intelligence/.modules.search.SearchActivity`。设备测试改用后者，键盘打开时前台包是 `com.google.android.settings.intelligence`，不是 Plan 推测的某一个设置包；断言仍保证不是输入法。
- **`open_settings` 的 `Status: ok` 检查落在执行器。** Plan 的命令表要求退出 0 且 stdout 含 `Status: ok`，评审给出的两个选项里选了“和 `start_activity` 一样检查”；`CommandExecutorTest` 覆盖有和没有 `Status: ok` 两条，设备上三次调用都通过。
- **第一次失败的设备运行把自动亮度留在了 `0`。** 那次在 `BrightnessDeviceTest` 的 `finally` 里走 `setBrightness` 时触发正则初始化异常，`if (originalMode == "1") writeMode(1)` 没有执行；发现后用 `settings put system screen_brightness_mode 1` 恢复到测试前的 `1`，随后两次完整设备运行都由 `finally` 自动恢复并断言模式等于测试前值。最终设备模式为 `1`。
- **锁屏测试仍拆成两轮。** 与 PR5 相同：解锁时用 `notClass` 排除 `SafetyGateDeviceTest`，锁屏时用 `class` 只跑它；两轮合计 24 次设备测试执行，0 失败。
- **新增 `androidTest` 夹具文件 `ExecDeviceSupport.kt`。** 只放 `getprop`、`am start -a android.settings.APP_SEARCH_SETTINGS`、`am force-stop com.google.android.settings.intelligence`、`settings get` / `settings put`、`dumpsys input_method`、HOME 解析和 dump 辅助；产品命令目录没有因此增加记录。
- **桌面包名不写死。** `PressKeyDeviceTest` 用 `cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME` 取当前桌面包再比较，没有把 `bitpit.launcher` 写进断言常量。
- **亮度和音量的写入设备测试都用了与测试前不同的值。** 音量测试前是 0，写入 1，读回 1 后恢复 0；亮度测试前模式 1，拒绝路径确认不写，模式 0 后写入 40，读回通过 40 ± 1 容差，再恢复原亮度值（取整后的 50）和模式 1。
- **手工检查里的锁屏前台读取读到的是锁屏下面的时钟。** 锁屏和通知栏展开时 `dumpsys activity activities | grep -m1 ResumedActivity` 仍返回应用 ActivityRecord；这些状态下的拒绝由 PR5 安全闸负责，PR6 只按包名比较，和 Plan 的边界一致。
- **命令字符串检查只命中目录文件。** 为满足这条守卫，把 `CommandOutput.kt` 和 `CommandExecutor.kt` 注释里出现的命令原文改成不含 `settings ` / `cmd ` / `am start` 的表述；行为未改。

