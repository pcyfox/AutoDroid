# AutoDroid 工具网关、云端循环与通知栏停止 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 13 — 工具网关、云端状态机、通知栏停止」，以及正文的「总体结构」「一次任务的时序 / 云端多步」「任务状态机」「停止原因」「屏幕模型」「工具与模型协议」「本地技能」「首次使用检查」「失败语义」「可观察性」「交付与回滚」和 Key Decisions 6、7、9、12、13、14、16、18、21、22；`Observation`、`ObservationStore`、`ScreenDumper`、`isHollow` 以 `doc/plans/tech-plan/2026-12-03-pr4-dump-perception.md` 为准，`SafetyGate`、`SafetyVerdict`、`withoutNotificationText` 以 `2026-12-03-pr5-safety-gate.md` 为准，`CommandExecutor`、`ExecError`、`tap_node` / `launch_app` / 亮度 / 音量 / 按键入口以 `2026-12-03-pr6-verified-command-executor.md` 为准，`TaskEngine` 骨架、预算、停止路径和任务页以 `2026-12-03-pr7-tier1-task-engine-wlan.md` 为准，`TypeTextExecutor`、`InputChannelUnavailable` 以 `2026-12-03-pr10-text-target-resolution.md` 为准，`ApiKeyStore`、密钥状态以 `2026-12-03-pr11-keystore-verified-apps.md` 为准，`DeepSeekClient`、`DeepSeekHistory`、`ToolDefinitions`、`ChatMessage`、`ToolCall`、`reasoning_content` 以 `2026-12-03-pr12-deepseek-client.md` 为准；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 到 PR3 已经在 `com.autodroid.assistant` 里落地：进程内唯一的 `RootShell`、`DeviceProbe` 的 root 与 SELinux 检查、六字段本机日志、`StopController` 的停止标志和删除本机数据。PR4 到 PR12 目前只有 Tech Plan，代码还没进仓库；当前 `task` 包只有 `StopReason.UserStop` 和会写 `task: 0` 停止行的 `StopController`，`exec` 只有 root shell，主界面只有设备状态和设置入口，清单里没有权限、`service`、`receiver` 或 `provider`。

PR13 是第二档的核心：第一次把 `Observation`、`SafetyGate`、`CommandExecutor`、`TypeTextExecutor`、`DeepSeekClient` 和 `ToolGateway` 接成一个云端循环，也是第一次出现任务前台服务和通知栏停止。PR13 不实现五条固定任务（PR14）、悬浮球（PR15）、语音和 TTS（PR16）、开机拉起（PR17），也不实现无障碍快照（PR9）。

2026-12-03 在本机和目标设备上核对到的事实（前面的 Plan 已记录，本 Plan 直接引用）：

- Pixel 8（shiba），系统 `CP3A.261005.005`，Android 17 / SDK 37，SELinux `Enforcing`；root 域是 `u:r:magisk:s0`。
- dump 一次 2.4–3.5 秒；`input keyevent` 0.1 秒量级。模型往返在本机还没测；PR12 的真实请求 spike 尚未执行。不能把评估里的 1–3 秒写进界面、注释或超时。
- 任务前台服务按 `specialUse` 在本机 `startForeground` 是否成功还没有验证；失败则这一档不算完成，不用另一个类型碰运气。
- Android 13 以后通知栏权限会影响通知是否出现在抽屉里。架构的权限清单在第二档加入 `POST_NOTIFICATIONS`；本 Plan 声明该权限，在任务页第一次显示云端入口前请求一次，未授予时 `NotificationStopUnavailable`，入口不出现。

PR13 不新增运行时依赖，不接 `openai-client`，不新增工具、任务状态或停止原因以外的枚举成员，不改 `ScreenNode`、`SafetyGate` 的判定和命令目录。没有远程开关；回滚仍是停止任务、删除本机数据、卸载应用。

## 核心目标

1. 建立八个工具的网关和完整云端循环：首轮观察作为 seed 工具结果，模型每轮必须恰好返回一个工具调用；动作后按界面类型复查，亮度和音量不复查；错误文本只回传一次，同一失败第二次停止；观察 27、动作 24、请求 25 按边界计数，`done` 的收尾读取单独保留；停止时关 shell、取消模型请求并只写一个终态。
2. 加第二档任务前台服务：`specialUse` 类型、`FOREGROUND_SERVICE_SPECIAL_USE` 权限、`POST_NOTIFICATIONS` 权限、通知栏停止按钮，不含麦克风。云端入口只在密钥已保存、无障碍已确认、通知权限已授予且通知栏停止可用时出现；通知栏停止不可用之前，云端循环不作为可运行任务暴露。

## 核心设计

### 范围与依赖

| 本 PR 做 | 本 PR 不做 |
| --- | --- |
| `tool` 包的 `ToolGateway`、`ToolOutcome`、`ToolError`、屏幕文本格式 | 第九个工具、截图、滑动、自然语言理解 |
| 云端循环、首轮 seed、历史、复查、`done`、预算 | 五条固定任务的选择和登记（PR14）；带 `{n}` 的说法、参数范围检查和 `ArgumentOutOfRange`（PR14） |
| `ToolCallCount`、`RequestLimit`、`RepeatedFailure` 三个停止原因 | 悬浮球、`EmergencyStop` 的调用方（PR15） |
| 任务前台服务、通知渠道、通知栏停止 | 语音、TTS、麦克风前台类型（PR16） |
| 云端入口判定、`ApiKeyMissing` 的入口和运行中路径 | 开机脚本（PR17）、无障碍快照（PR9） |
| `TaskEngine` 的 `RequestingModel` / `ExecutingTool` 转移、日志和任务页计数 | 修改 `ScreenNode`、`SafetyGate`、命令目录或已验证应用清单 |

依赖关系：

| 依赖 | 用途 | 状态 |
| --- | --- | --- |
| PR4 | `ScreenNode`、`Observation`、`ObservationStore`、`ScreenDumper` | 只有 Tech Plan，必须先实现 |
| PR5 | `SafetyGate`、`withoutNotificationText`、节点上限 | 只有 Tech Plan，必须先实现 |
| PR6 | `CommandExecutor`、`ExecError`、`CommandCatalog` | 只有 Tech Plan，必须先实现 |
| PR7 | `TaskEngine`、`TaskState`、`TaskBudget`、`ShellRunner`、任务页 | 只有 Tech Plan，必须先实现 |
| PR8 | `A11yConfirmationState`、`TextInputService` | 只有 Tech Plan，必须先实现 |
| PR10 | `TypeTextExecutor`、`InputChannelUnavailable` | 只有 Tech Plan，必须先实现 |
| PR11 | `ApiKeyStore.state` / `load()` | 只有 Tech Plan，必须先实现 |
| PR12 | `DeepSeekClient`、`DeepSeekHistory`、`ToolDefinitions`、`ChatMessage`、`ToolCall` | 只有 Tech Plan，必须先实现 |

实现顺序按 PR4 → PR5 → PR6 → PR7 → PR8 → PR10 → PR11 → PR12 → PR13。PR13 只消费这些类型和入口，不修改它们的判定；PR6 的 `ExecError` 映射若有冲突，按本 Plan 的「错误映射」一节处理。

### 包与文件

| 文件 | 内容 | 职责 |
| --- | --- | --- |
| `tool/ToolGateway.kt` | `ToolGateway` | 工具名、参数、范围校验和分发 |
| `tool/ToolOutcome.kt` | `ToolOutcome`、`ToolStop` | 网关返回值；不 import `task` |
| `tool/ToolError.kt` | `ToolError`、`ToolErrorKind` | 工具错误类别和固定错误文本 |
| `tool/ScreenText.kt` | `screenText(observation)` | 允许上传的精简节点文本 |
| `task/CloudEntry.kt` | `CloudEntryBlocker`、`cloudEntryBlocker` | 密钥、无障碍、通知栏停止的入口判定 |
| `task/TaskBudget.kt` | `canObserve(reserveTrailingRead)`、`canAct`、`canRequest` | 27 / 24 / 25 的纯计数 |
| `task/TaskState.kt` | `TaskTerminal.summary`、`TaskProgress.requests` / `lastModelMs` | 任务页显示字段 |
| `task/TaskEngine.kt` | 云端循环、失败跟踪、预算、终态 | 编排 |
| `task/TaskForegroundController.kt` | 服务启动、通知状态、通知设置判定 | 前台服务入口 |
| `task/TaskForegroundService.kt` | `Service`、通知、停止动作 | 任务通知 |
| `log/LogEvent.kt`、`log/LogLine.kt` | `LogEvent.Tool`、`model` 行 | 工具行和请求耗时 |
| `ui/TaskActivity.kt`、`ui/TaskStateTexts.kt`、`ui/SettingsActivity.kt` | 计数、摘要、停止 | 任务页和设置页 |
| `AutoDroidApp.kt` | 建客户端、网关、服务控制器和引擎 | 进程级所有权 |
| `AndroidManifest.xml`、`res/values/strings.xml` | 前台服务、权限、文案 | 第二档组件 |

`tool` 包只 import `model` 的 `ToolCall`、`ToolDefinitions`、`perception` 的 `Observation` / `ObservationStore` / `ScreenNode`、`exec` 的执行器，以及 `org.json`；不 import `task`、`log`、`ui`、`safety`。停止原因映射留在 `TaskEngine`。`TaskForegroundService` 和 `TaskForegroundController` 放在 `task`，因为它们只服务任务，不新开模块。

### 工具网关契约

#### 输入与输出

```kotlin
class ToolGateway(
    private val commands: CommandExecutor,
    private val typeText: TypeTextExecutor,
) {
    suspend fun execute(
        call: ToolCall,
        store: ObservationStore,
        expectedObservationId: Long,
    ): ToolOutcome
}

sealed interface ToolOutcome {
    data class ActionCompleted(
        val changesScreen: Boolean,
        val compareFingerprint: Boolean,
    ) : ToolOutcome
    data object ScreenRequested : ToolOutcome
    data class Done(val summary: String?) : ToolOutcome
    data class Rejected(val error: ToolError) : ToolOutcome
    data class Terminal(val stop: ToolStop) : ToolOutcome
    data object Cancelled : ToolOutcome
}

enum class ToolStop { BuildMismatch, InputChannelUnavailable, CommandTimeout, CommandFailed }

data class ToolError(
    val kind: ToolErrorKind,
    val targetKey: String,
    val message: String,
)

data class ToolErrorKind(val errorCode: String, val secondFailureStop: SecondFailureStop)

enum class SecondFailureStop { RepeatedFailure, NodeIdExpired, AppNotVerified }
```

- `get_screen` 返回 `ScreenRequested`，由引擎的观察路径读取；网关只确认「没有参数」。这样 dump、安全闸、`ObservationStore.replace`、观察预算和 `get_screen` 日志只有一条路径，不会出现网关和安全闸各存一份当前观察。
- 六个动作工具返回 `ActionCompleted`：`tap_node`、`press_key`、`launch_app` 是 `changesScreen=true`、`compareFingerprint=true`；`type_text` 是 `changesScreen=true`、`compareFingerprint=false`；`set_brightness`、`set_volume` 是 `changesScreen=false`、`compareFingerprint=false`。
- `done` 返回 `Done(summary)`；`summary` 缺失或空串为 null。
- `Rejected` 是第一次工具错误，由引擎把 `message` 作为 tool 消息回传；`Terminal` 是立即停止或失败；`Cancelled` 由引擎先看 `StopController.reason`。
- 网关不持有预算、不计数失败、不写日志、不改状态、不写终态、不改历史。它只在需要目标键时读 `store.node(id)` 的 bounds，不判断编号是否存在。
- `expectedObservationId` 是引擎生成这轮 `screenText` 时记下的观察 id。网关把它原样交给 `tap_node` / `type_text` 的执行器，由执行器先比较 `store.currentObservationId()`；`get_screen` 不使用这个 id。

#### 参数校验

`argumentsJson` 必须能解析成 JSON 对象；字段类型必须严格匹配，不做字符串到数字、布尔到整数的转换。多给的字段拒绝。八个工具的允许字段：

| 工具 | 允许字段 | 校验 |
| --- | --- | --- |
| `get_screen` | 无 | `argumentsJson` 为 `{}`、空串或纯空白，三者等价；多字段或非对象形状拒绝 |
| `tap_node` | `id` | 整数，`id >= 1`；0、负数、小数、字符串都拒绝 |
| `type_text` | `id`、`text` | `id` 同上；`text` 必须是字符串，空串允许 |
| `press_key` | `key` | 字符串，只能是 `home`、`back`、`recents`、`enter` |
| `launch_app` | `package` | 非空字符串，空串和纯空白拒绝；是否在已验证列表由执行器判断 |
| `set_brightness` | `value` | 整数，`0 <= value <= 100` |
| `set_volume` | `value` | 整数；上下限由执行器运行时读取 |
| `done` | `summary`（可选） | 字符串，按 Unicode 码点不超过 80；空串按 null |

- 未知工具名、参数不是 JSON 对象、缺字段、类型不对、多字段、编号 0 或负数、亮度越界、按键不在枚举、摘要超长，都返回 `Rejected`，不执行。`get_screen` 的空串和纯空白在解析前归一化成 `{}`。
- `tap_node` 的编号存在性、可点击祖先、空 bounds、前台包校验都在 `CommandExecutor` 里；`type_text` 的 editable、目标映射、写入和读回在 `TypeTextExecutor` 里。网关不重复这些检查。
- `launch_app` 的包名是否安装、是否在 `VerifiedApps` 里，由 `CommandExecutor.launchApp` 判断；网关只拒绝空串。
- `set_brightness` 的 0–100 在网关和执行器各查一次：网关挡住模型，执行器作为本地过程的防御。
- 校验顺序固定：工具名 → `argumentsJson` 解析 → 字段/类型/范围 → 分发。任何一步失败都返回同一种 `Rejected`，不调用执行器。

#### 检查分层

| 层 | 负责 | 不负责 |
| --- | --- | --- |
| `ToolGateway` | `ToolDefinitions.names` 的八个工具名、JSON 解析、字段和类型、编号正整数、亮度 0–100、按键枚举、摘要长度、目标键、执行器错误到 `ToolError` / `ToolStop` 的映射 | 编号是否存在、可点击祖先、bounds、前台包、editable、已验证应用、自动亮度、音量范围、预算、计数、终态 |
| `CommandExecutor` / `TypeTextExecutor` | 设备侧目标解析、前台包核对、命令执行、已验证应用、亮度模式、音量范围、文本写入和读回 | 工具名、JSON 形状、第一次/第二次、预算、日志 |
| `TaskEngine` | 恰好一个工具调用、观察/动作/请求预算、失败跟踪、第一次错误文本、第二次停止、终态和日志、安全闸、观察存储、历史 | 参数解析和设备命令 |

这条分层沿用 PR6 的边界：`exec` 不 import `task`，执行器只返回 `ExecResult` / `ExecError`；`tool` 不 import `task`，只返回网关结果；停止原因和计数在引擎。

#### 错误分类与第一次 / 第二次

`ToolErrorKind` 的 `errorCode` 直接组成错误文本 `error:<errorCode>`，不带屏幕文字、bounds、坐标、异常 message 或参数正文。固定的类别和第二次行为：

| `errorCode` | 何时 | 第二次同一失败 |
| --- | --- | --- |
| `unknown_tool` | 工具名不在八个之内 | `RepeatedFailure` |
| `invalid_arguments` | JSON、字段、类型、编号 0/负数、亮度越界、按键枚举、摘要超长 | `RepeatedFailure` |
| `node_id_expired` | 执行器返回编号不存在（`NodeIdExpired`）；前台包读不到 / 不一致分别走下面两行 | `NodeIdExpired` |
| `target_not_clickable` | 没有可点击祖先 | `RepeatedFailure` |
| `empty_bounds` | 目标 bounds 为空 | `RepeatedFailure` |
| `foreground_unavailable` | 前台包读取失败 | `NodeIdExpired` |
| `foreground_mismatch` | 前台包与目标 `packageName` 不一致 | `NodeIdExpired` |
| `target_not_editable` | `type_text` 的编号不是 editable | `RepeatedFailure` |
| `text_write_mismatch` | `ACTION_SET_TEXT` 后读回不一致 | `RepeatedFailure` |
| `app_not_verified` | 包未安装或不在已验证列表 | `AppNotVerified` |
| `auto_brightness_on` | 自动亮度为 1，拒绝写亮度 | `RepeatedFailure` |
| `brightness_out_of_range` | 亮度值越界（执行器防御） | `RepeatedFailure` |
| `brightness_mode_unavailable` | 自动亮度模式读不到 | `RepeatedFailure` |
| `brightness_read_invalid` | 亮度读数无法解析 | `RepeatedFailure` |
| `volume_out_of_range` | 音量值不在当前范围 | `RepeatedFailure` |
| `volume_range_unavailable` | 媒体音量范围读不到 | `RepeatedFailure` |
| `summary_too_long` | `done.summary` 超过 80 个码点 | `RepeatedFailure` |

`InputChannelUnavailable`、`BuildMismatch`、`CommandTimeout`、`CommandFailed` 不进入 `ToolError`，它们是 `ToolStop`：

| `ToolStop` | 引擎终态 |
| --- | --- |
| `InputChannelUnavailable` | `Stopped` + `InputChannelUnavailable`，立即停止，不回错误文本 |
| `BuildMismatch` | `Stopped` + `BuildMismatch` |
| `CommandTimeout` | `Failed` + `CommandTimeout` |
| `CommandFailed` | `Failed` + `CommandFailed` |

**目标键。** 同一失败的判定键是「工具名 + 解析后的目标 + 错误类别」：

| 工具 | `targetKey` |
| --- | --- |
| `tap_node`、`type_text` | 编号在当前观察里时用 `bounds:left,top,right,bottom`；不存在时用 `node:<id>` |
| `press_key` | `key:<home/back/recents/enter>` |
| `launch_app` | `package:<包名>` |
| `set_brightness` | `brightness:<整数>` |
| `set_volume` | `volume:<整数>` |
| 未知工具、参数错误、摘要超长 | 工具名 + `errorCode`（或键排序、去空白后的规范化 JSON），不用原始字符串 |

- 编号不存在时没有 bounds，用编号本身作为目标；同一个不存在的编号第二次才按 `NodeIdExpired` 停，换成另一个不存在的编号是一次新的目标。
- bounds 相同但编号不同，视为同一目标；模型改写参数但目标仍是同一个 bounds，不算新尝试。
- `targetKey` 只在内存里用于失败比较，不写日志、不进模型请求。

**第一次与第二次。**

- 第一次 `Rejected`：引擎先追加模型的 assistant 消息（已追加），再追加一条 `role=tool`、`tool_call_id=call.id`、`content=error:<errorCode>` 的消息；不点击、不按键、不启动、不写设置、不计动作、不观察；下一轮请求占一次请求预算。
- 第二次同一 `(tool, targetKey, kind)`：不追加错误消息，不再请求模型，直接停止。`kind.secondFailureStop` 决定原因：`NodeIdExpired` 或 `AppNotVerified` 压过 `RepeatedFailure`。
- 不同目标或不同错误类别：重新按第一次处理。
- 任何成功动作或成功观察之后清空失败记录；同一 `(tool, targetKey, kind)` 在中间成功一次后再出现，按第一次处理，不是第二次停止。
- 错误文本只有一行，不含控件原文；模型不能从错误文本里拿到屏幕内容。
- `InputChannelUnavailable` 不适用第一次/第二次，直接停止；这是 PR10 的定义。

**命令失败的取舍。** 架构「失败语义」写明命令超时、退出码非 0 是当前任务失败，所以 `CommandTimeout` / `CommandFailed` 在本 Plan 里是 `ToolStop`，不是工具错误。PR6 的表已经按任务失败处理 `CommandFailed`，不回错误文本；PR13 只需把它映射成 `ToolStop.CommandFailed`，不需要改 PR6。`BrightnessReadInvalid`、`BrightnessModeUnavailable`、`VolumeRangeUnavailable` 不是命令退出码，仍按工具错误处理。

#### 屏幕文本

`screenText(observation)` 只用于模型请求，不写日志、不写文件：

- 每个节点一行，按 `ScreenNode` 顺序全部保留，不按可点击或文字过滤；安全闸的 `NodeLimit` 已经挡住超长列表。
- 字段顺序固定：节点编号、`clickable`、`editable`、`focused`、`checked`、`enabled`，然后是可选的 `text`、`desc`、`id`（resource-id）。
- 不写 bounds、父编号、password、packageName、checkable、selected；坐标不交给模型。
- `text` 和 `desc` 为空或 null 时省略；非空时把 `\r`、`\n` 替换成空格，不 trim。
- 布尔值写成 `true` / `false`；没有字段缩写。
- 首轮、`get_screen`、动作后复查都用这一个函数；`done` 的收尾读取不发给模型，不生成文本。

### 云端循环与历史

#### 首轮与状态

云端任务在「检查设备」之后先观察一次，安全闸允许后才进入 `RequestingModel`：

1. 观察计数 +1；dump、安全闸、`withoutNotificationText`、`ObservationStore.replace`、`get_screen` 日志，和 PR7 的本地过程共用同一个 `observe()`。
2. 调用 `DeepSeekHistory.initialMessages(phrase, screenText)` 生成四条初始消息：system、user、assistant seed、tool seed。assistant 的 `id` 是 `call_seed_screen`，工具是 `get_screen`，`arguments` 是 `"{}"`；tool 的内容是 `screenText`。本地合成的 seed 不触发第二次采集。
3. 状态 `RequestingModel`。首轮请求的消息数组就是这四条，外加 `ToolDefinitions.all` 的八个工具。

`ChatMessage` 和 `ToolCall` 的定义以 PR12 为准；`TaskEngine` 不自己拼 system / user / assistant / tool 四条消息，不补系统提示、不改历史、不把 screen text 放进 user 消息。

#### 一轮的顺序

每轮固定：

1. 看 `StopController.reason`；有原因就 `terminate(Stopped, reason)`。
2. 看请求预算；不够就 `RequestLimit`。够就计数，调用 `DeepSeekClient.complete(history)`，记录往返毫秒和一条 `model` 日志行。
3. 把返回的 assistant 消息原样追加到历史；`reasoning_content` 返回了就带着，没有就不写。
4. `toolCalls.size != 1`：不执行任何一个，`ToolCallCount` 停止，不再请求。
5. 状态 `ExecutingTool`；调用 `ToolGateway.execute(call, store, expectedObservationId)`。`expectedObservationId` 是生成当前 `screenText` 时的观察 id。
6. 按结果处理：
   - `ScreenRequested`：状态 `Observing`，做一次普通观察；安全闸允许后替换当前观察，写 `get_screen` 日志，生成 `screenText` 作为这次调用的 tool 消息；状态 `RequestingModel`。
   - `ActionCompleted(changesScreen=true)`：先记动作日志，再做复查观察。复查允许后，只有 `compareFingerprint=true` 才比较动作前和复查的结构指纹，相同则 `NoScreenChange` 停止；`compareFingerprint=false`（`type_text`）只刷新观察，不做指纹比较，绝不产生 `NoScreenChange`。无论是否比较，都 `store.replace(newObservation)`、旧编号作废、tool 消息使用新 `screenText`；状态 `RequestingModel`。
   - `ActionCompleted(changesScreen=false)`：记动作日志，tool 消息写 `ok`；不复查，旧观察继续有效；状态 `RequestingModel`。
   - `Done`：在 `ExecutingTool` 内做收尾观察（不发布 `Observing`），成功写 `get_screen` 日志、替换观察、进入 `Completed`；摘要只进 `TaskTerminal.summary` 和任务页，不写日志。
   - `Rejected`：按「错误分类」追加错误 tool 消息或停止；第一次不执行动作，回到 `RequestingModel`。
   - `Terminal`：映射成 `StopReason` 并写终态。
   - `Cancelled`：先看停止原因；有原因按停止，没有原因按 `CommandFailed`。
7. 每次 dump、命令、模型返回后都先看停止标志；停止原因已经记录时丢弃这次结果，不再发下一条命令或下一次请求。

动作预算和观察保留在调用网关之前检查：

- 六个动作工具在 `ExecutingTool` 开始前查 `canAct()`；24 次已满就 `ActionLimit`，不执行、不校验参数。
- `tap_node`、`type_text`、`press_key`、`launch_app` 还要查一次普通观察额度；没有复查额度就 `ObservationLimit`，不执行动作。
- `get_screen` 查普通观察额度；`done` 不查动作额度，只查收尾读取额度。
- 参数错误、执行器拒绝、`InputChannelUnavailable` 都不计动作。

#### 预算与 27 / 24 / 25

`TaskBudget` 的默认上限是观察 27、动作 24、请求 25，任务开始时全部为 0。云端循环的普通观察必须为 `done` 留一个位置：

| 计数 | 允许的第几次 | 第几次停止 | 说明 |
| --- | --- | --- | --- |
| 请求 | 第 25 次 | 第 26 次 | 每次 `complete` 前检查并 +1；首轮是第 1 次；错误文本的下一轮也算一次 |
| 动作 | 第 24 次 | 第 25 次 | 六个动作工具；第 25 个动作在执行前 `ActionLimit`；参数错误、未执行、`done`、`get_screen` 不计 |
| 普通观察 | 第 26 次 | 第 27 次 | 首轮、`get_screen`、UI 动作复查共用；第 27 个位置留给 `done` |
| `done` 收尾观察 | 使用剩下的那个位置，最多第 27 次 | 不会超过 27 | 只在 `observations < 27` 时允许；正常路径一定可用 |

- 25 次请求里最后一轮留给 `done`，所以正常完成最多 24 个动作；27 = 首轮 1 + 最多 24 个 UI 动作复查 + `done` 1 + 1 个余量（`get_screen` 或额外观察占用的位置，会相应减少可用动作）。
- 第 24 个动作之后如果还要做第 25 个动作：`ActionLimit`；UI 动作如果没有普通观察额度（`get_screen` 或额外观察占用了余量）：`ObservationLimit`，动作不执行。
- `set_brightness` / `set_volume` 不需要复查，即使普通观察已经是 26，仍可执行第 24 个动作；随后 `done` 的收尾读取是第 27 次。
- `done` 的收尾读取失败不占第二次；它只发生一次。如果实现错误让观察已经到 27，按 `ObservationLimit` 停止，不发出第 28 次读取。
- 本地过程（PR7 的 WLAN）没有 `done`，继续使用 27 次上限，不为云端保留位置；PR13 不改 PR7 的本地预算测试。
- 请求预算按 `DeepSeekClient.complete` 的调用次数算；模型返回 0 个或多个工具调用也占这次请求，随后 `ToolCallCount` 停止，不再发纠偏请求。
- 第一失败只得到错误文本，下一次请求占请求预算；它不占动作和观察。第二次失败直接停止，不再占请求。

#### 非 UI 动作

`set_brightness` 和 `set_volume` 成功后不 dump、不比较指纹、不替换观察，tool 消息写 `ok`，状态回到 `RequestingModel`。旧观察和旧编号继续有效，模型下一轮可以用同一批编号继续点。

这两个动作仍计一次动作；它们的失败按工具错误或命令失败处理，不因为「不改界面」而跳过预算。

#### `done` 与收尾读取

- `done` 必须是八个工具里的一个调用，不能把普通文本当成 `done`；文本回复是 `ToolCallCount`。
- `done.summary` 可选，最多 80 个码点；只用于任务页和以后的 TTS，不写日志正文、不进通知。
- 收尾观察走同一个 dump 和安全闸；它占最后一个观察位置（最多第 27 次），写 `get_screen` 日志。安全闸允许才完成；拒绝按拒绝原因停止。
- 收尾读取失败：终态 `Failed` + `TrailingObservationFailed`，同一条终态日志带底层原因 `DumpFailed`（PR4 目前只有 `DumpFailed`；以后 `DumpResult.Failed` 带 `CommandTimeout` 时再带它）。
- 收尾读取被停止打断：按 `UserStop` / `EmergencyStop` 停止，不记 `TrailingObservationFailed`。
- `done` 不产生 tool 消息，因为不再发下一次请求；历史在终态后丢弃。

#### 历史与 `reasoning_content`

- 历史只活在任务内存里，终态即丢；不落盘、不写日志。
- 每条 assistant 消息原样追加；`reasoning_content` 返回就保留，没返回就省略，不补 null。
- tool 消息的 `content` 只能是：新的 `screenText`、`ok`、`error:<errorCode>` 三种之一；`done` 不追加 tool 消息。
- 模型返回的 `arguments` 保持 JSON 字符串；网关解析，客户端不把它变成 Map 或对象。
- 模型 400 进入 `ModelRejected`，其他传输失败进入 `ModelTransport`，都不重试；停止时 `cancel()` 抛出的 `ModelTransport` 被丢弃，终态是 `UserStop` / `EmergencyStop`。

### 停止

`TaskEngine.stop(reason)` 在调用线程（主线程或通知服务线程）按顺序做：

1. 当前是 `Idle` 或终态：直接返回；不写标志、不写日志、不停服务。
2. `stopController.request(reason)`；`compareAndSet` 只成功一次，重复请求直接返回。
3. 把 `shell.close()` 和 `deepSeekClient.cancel()` 投到专用的单线程 `stop` 调度器；主线程不等待当前命令，也不等 60 秒读超时。
4. 把终态写入投到 `task` 调度器：先发布 `Stopping`，再写一行终态，再发布 `Stopped` 和 `lastTerminal`。终态写入只负责记录，不再等任何命令或模型。
5. 终态写入统一走 `terminate()`：它在写完 `Completed`、`Stopped` 或 `Failed` 后调用 `TaskForegroundController.stop()`，移除通知并停止前台服务。完成、停止、失败三条路径都经过这里，不只在 `stop()` 里调用。

- `stop` 的调用方只有 `UserStop`：任务页、设置页和通知栏停止都调同一个 `TaskEngine.stop(UserStop)`。`EmergencyStop` 留给 PR15 的悬浮球，本 PR 不新增调用方。
- `Stopping` 期间 `start` 拒绝新任务；`stop` 重复调用不写第二行。
- 任务循环在每次观察、每个动作、每次模型返回和每个状态边界先看停止标志；有原因就丢弃本次结果，包括超时、失败和已经返回的 assistant 消息。
- `Shell.close()` 让正在等待的 `exec` 返回 `cancelled = true`、`timedOut = false`；`DumpResult.Cancelled` / `ExecResult.Cancelled` 由引擎按停止原因处理，不记成 `DumpFailed` / `CommandFailed`。
- `DeepSeekClient.cancel()` 取消当前 HTTP 请求；服务端可能已经收到请求，这一点不写成「没有发出」。
- 终止写入是幂等的，用一个只成功一次的标志保护；停止作业和任务循环谁先到谁写，后到的直接返回。
- 停止后迟到的模型消息、屏幕 dump 和命令输出都不使用；`tool` 不执行，历史不追加。

### 前台服务与通知

#### 清单与权限

`AndroidManifest.xml` 增加：

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<service
    android:name=".task.TaskForegroundService"
    android:exported="false"
    android:foregroundServiceType="specialUse"
    android:stopWithTask="false">
    <property
        android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
        android:value="任务运行期间的停止入口" />
</service>
```

- 不加麦克风权限、`FOREGROUND_SERVICE_MICROPHONE`、`RECORD_AUDIO`、receiver 或 provider。`POST_NOTIFICATIONS` 只用于任务通知和通知栏停止，不是麦克风或语音权限。
- `INTERNET` 由 PR12 加；本 PR 不重复。
- `specialUse` 类型和 `FOREGROUND_SERVICE_SPECIAL_USE` 是架构第二档的明确要求；`startForeground` 成功后类型固定，不做运行时切换。

#### 渠道与通知

- 渠道 id `task`，名称「任务通知」，重要性 `IMPORTANCE_LOW`，无声音、无振动、不显示角标；在进程启动或服务 `onCreate` 时幂等创建。
- 通知 id 固定为 1；标题「AutoDroid 任务」，正文用 `TaskStateTexts` 的状态名，如「请求模型」「执行工具」「停止中」；不显示任务句子、屏幕文字、`done.summary`、`reasoning_content`。
- 通知 `setOngoing(true)`、`setOnlyAlertOnce(true)`、`setShowWhen(false)`、`setCategory(Notification.CATEGORY_SERVICE)`；小图标用平台自带的 drawable，不新增图标资源。
- 一个动作「停止」：`PendingIntent.getService`，显式指向 `TaskForegroundService`，action `ACTION_STOP`，`FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE`。没有广播、没有导出组件。
- 服务收到 `ACTION_STOP` 时调用 `(application as AutoDroidApp).taskEngine.stop(StopReason.UserStop)`；任务页停止按钮和设置页停止按钮也调用同一个方法。服务自己不在动作里直接关 shell、不直接写日志。
- 没有任务或任务已终态时收到停止动作：`stop` 直接返回，服务 `stopSelf()`。

#### 启动、类型与失败

`TaskForegroundController` 是进程内唯一入口，`TaskEngine.start` 在分配任务序号之前调用它：

1. `TaskForegroundController.start()` 把状态置为 `Starting`，调用 `context.startForegroundService`；通知开关和渠道不阻止服务启动，只影响云端入口判定。
2. `TaskForegroundService.onStartCommand` 在返回前调用 `startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)`。
3. 成功时状态置为 `Ready`；控制器在 5 秒内等到 `Ready` 才让任务继续。
4. 整个 `start()`（含 `startForegroundService` 和等待 `Ready`）包在 try/catch：`startForegroundService` 或 `startForeground` 抛 `ForegroundServiceStartNotAllowedException`、`SecurityException`、`IllegalStateException` 或其他运行时异常时，状态置为 `Unavailable`，如果服务已建立就 `stopSelf()`，不换类型重试。控制器返回 false，`TaskEngine.start` 返回 null，不分配任务、不写终态日志、不上传句子；任务页读 `TaskForegroundController.state`，`Unavailable` 时显示「通知栏停止不可用，任务未开始。」，其他拒绝情况显示「已有任务在执行。」。
5. 服务在任务终态后由 `TaskForegroundController.stop()` 停止；`stop` 幂等。PR15 在悬浮球开启时扩展控制器，任务终态后不停止而回到空闲悬浮球模式；这是 PR15 的改动，不改变本 PR 的默认路径。

- PR13 之后所有任务（包括本地 WLAN 过程）都在前台服务里跑；这是第二档「任务跑起来就前台服务」的落地。第一档「没有前台服务」只是当时的交付边界，不是永久规则。
- 服务只用于任务通知和停止，不持有 shell、不生成观察、不发模型请求。
- 通知栏停止的可用性由四件事共同决定：服务声明和权限正确、`startForeground` 成功、`POST_NOTIFICATIONS` 已授予、系统通知开关和渠道没有关闭。前两项在服务启动时验证，后两项在云端入口判定。
- 通知权限、通知开关或渠道任一不可用时，云端入口不出现；本地任务仍可运行，任务页的停止按钮仍可用。`POST_NOTIFICATIONS` 由本 PR 声明；`TaskActivity` 在第二档第一次打开时请求一次，拒绝后按 `NotificationStopUnavailable` 处理，不反复弹框、不跳系统设置。

### 云端入口

`CloudEntry` 是纯判定，不启动服务、不发请求：

```kotlin
enum class CloudEntryBlocker { KeyMissing, A11yUnconfirmed, NotificationStopUnavailable }

fun cloudEntryBlocker(
    key: ApiKeyState,
    a11y: A11yConfirmationState,
    notificationsEnabled: Boolean,
    channelBlocked: Boolean,
): CloudEntryBlocker?
```

判定顺序固定：密钥未保存 → `KeyMissing`；无障碍不是 `Confirmed` → `A11yUnconfirmed`；通知权限未授予、通知关闭或渠道被挡 → `NotificationStopUnavailable`；否则返回 null（可用）。`notificationsEnabled` 在权限未授予时为 false。

- 任务页的云端入口（PR14 起）只在 `cloudEntryBlocker` 为 null 时出现，不是置灰；PR13 不新增自由文本输入或云端任务列表，五条固定任务由 PR14 登记并通过同一个 `TaskEngine.start` 入口。PR13 的云端循环由 JVM 测试驱动；仪器测试只覆盖服务和通知，不使用真实模型，也不另开 debug 界面。
- `TaskEngine.start` 在分配任务序号之前做本地说法匹配；命中本地过程就按 PR7 运行，不检查密钥和无障碍。
- 未命中且 `KeyMissing`：接受任务，在检查设备和构建号之后写 `Stopped` + `ApiKeyMissing`，不请求模型、不启动云端循环。
- 未命中且 `A11yUnconfirmed` 或 `NotificationStopUnavailable`：`start` 返回 null，不分配任务、不写日志、不写终态、不把句子送出手机。架构步骤 5 与本节一致：无障碍或通知栏停止不满足时入口不出现，没有对应的停止原因；不借用 `ApiKeyMissing`，也不新造原因。密钥未保存仍是 `KeyMissing`，按上一条进入 `ApiKeyMissing` 停止。
- 密钥在任务运行中被清除：`DeepSeekClient.complete` 抛 `ApiKeyMissing`，引擎按 `Stopped` + `ApiKeyMissing` 结束。
- 无障碍服务在任务运行中断开：`type_text` 返回 `InputChannelUnavailable` 并停止；点击、按键、启动、亮度、音量不走无障碍，不受影响。
- 通知栏停止不可用之前，不把云端循环暴露成可运行任务；`TaskEngine.start` 先要求前台服务 `Ready`，服务没起来就不分配任务。
- PR13 没有用户可见的云端入口；入口可见性的设备检查归 PR14，本 PR 用 `CloudEntryTest` 和「云端入口」引擎用例覆盖判定与拒绝路径。

### 日志与可观察性

`LogEvent` 增加工具行：

```kotlin
data class Tool(
    val task: Int,
    val tool: String,
    val arg: String?,
    val result: String,
    val ms: Long?,
) : LogEvent()
```

`LogLine` 按现有六字段编码，`result` 只写 `ok`。成功的观察、动作和模型请求各写一行；失败的原因只出现在终态行。

| 行 | `tool` | `arg` | `result` | `ms` |
| --- | --- | --- | --- | --- |
| 观察 | `get_screen` | 省略 | `ok` | dump 毫秒 |
| 模型请求 | `model` | 省略 | `ok` | 往返毫秒 |
| 点击 | `tap_node` | `node:<编号>` | `ok` | 动作毫秒 |
| 文本 | `type_text` | `chars:<码点数>` | `ok` | 动作毫秒 |
| 按键 | `press_key` | `home` / `back` / `recents` / `enter` | `ok` | 动作毫秒 |
| 启动 | `launch_app` | 已验证包名 | `ok` | 动作毫秒 |
| 亮度 | `set_brightness` | 设定整数 | `ok` | 动作毫秒 |
| 音量 | `set_volume` | 设定整数 | `ok` | 动作毫秒 |
| 终态 | `-` | 省略 | `ok`、`stop:<原因>` 或 `fail:<原因>` | 省略 |

- `model` 是请求步骤的固定名字，不是第九个工具；PR7 已经把命令目录的 `open_settings` 写进同一列，这里沿用。
- `type_text` 只记码点数，不记正文；`done.summary`、错误文本、`reasoning_content`、HTTP body、屏幕文字、XML、stdout / stderr 都不进日志。
- 终态行只有一行；`TrailingObservationFailed` 的底层原因接在 `result` 里，例如 `fail:TrailingObservationFailed:DumpFailed`。
- 任务页显示状态、原因、观察次数、动作次数、请求次数、最近一次 dump 毫秒、最近一次模型往返毫秒（有记录才显示）和完成摘要。数字来自同一份 `TaskProgress`，没有第二套埋点。
- 模型往返毫秒在 `complete` 返回后记录；失败时没有 `model` 行，任务页不更新。
- 日志写入失败不影响任务结果；`OperationLog` 已经吞掉 IO 异常。

### 界面

- `TaskActivity` 在现有状态、原因和计数下增加「请求次数」「最近一次模型往返」和「完成摘要」；没有模型记录时显示空或「—」，不显示 0 秒。
- 停止按钮在非终态且非 `Stopping` 时可用，调用 `taskEngine.stop(UserStop)`；任务页和设置页不再直接调 `StopController.request`。
- 不新增云端按钮、输入框、模型选择、步数滑杆或调试页。PR14 的五条固定任务使用 `TaskEngine.start` 和 `CloudEntry`，不在本 PR 预置。
- `start` 返回 null 时，任务页读 `TaskForegroundController.state`：`Unavailable` 显示「通知栏停止不可用，任务未开始。」，其他拒绝情况显示「已有任务在执行。」。
- 第二档第一次打开 `TaskActivity` 时，如果 `POST_NOTIFICATIONS` 未授予，先请求一次；拒绝后 `CloudEntry` 返回 `NotificationStopUnavailable`，云端入口不出现。请求只发生一次，不反复弹框、不跳系统设置。
- 通知栏正文只显示状态，不显示任务句子或摘要；任务页才显示摘要。

### 启动与线程

`AutoDroidApp.onCreate` 在 PR7 的对象之后增加：

1. `apiKeyStore`、`a11yConfirmationStore`（PR8 / PR11 提供）。
2. `DeepSeekClient(loadApiKey = { apiKeyStore.load() })`、`ToolGateway(CommandExecutor(RootShell, Build.DISPLAY), TypeTextExecutor(AccessibilityTextInputSession(ServiceAccessibilityTextInput())))`。
3. `TaskForegroundController(applicationContext, ...)`，创建通知渠道。
4. `TaskEngine(..., model, toolGateway, apiKeyStore, a11yConfirmationStore, foreground)`；安全闸仍由 PR7 的引擎内部构造，PR13 不另建。
5. `TaskForegroundService` 通过 `AutoDroidApp.taskEngine` 取引擎，不自己建。

线程沿用 PR7：`task` 单线程跑状态机；`stop` 单线程关 shell 和取消模型；`root` 单线程跑 shell；`IO` 跑文件、密钥和 HTTP；主线程只做 UI 和通知。同一时间只有一个任务，第二个 `start` 被拒绝，不排队。

## 关键实现

1. 新建 `tool/ToolError.kt`：`ToolErrorKind`、`ToolError`、`SecondFailureStop` 和固定错误文本 `error:<errorCode>`；不引用 `task`。
2. 新建 `tool/ToolOutcome.kt`：`ToolOutcome`、`ToolStop`。`ToolStop` 只表达立即停止/失败，不携带 `StopReason`。
3. 新建 `tool/ScreenText.kt`：按「屏幕文本」实现 `screenText(observation)`，JVM 可测。
4. 新建 `tool/ToolGateway.kt`：
   - 构造参数 `CommandExecutor`、`TypeTextExecutor`；
   - 工具名集合来自 `ToolDefinitions.names`，`execute(call, store, expectedObservationId)` 按「参数校验」解析和分发；
   - `get_screen` 返回 `ScreenRequested`；`done` 解析摘要；六个动作工具调用执行器，`tap_node` / `type_text` 带上 `expectedObservationId`；
   - 把 `ExecResult.Failure` 映射成 `ToolError` 或 `ToolStop`，把 `ExecResult.BuildMismatch` / `Cancelled` 映射成 `ToolStop` / `Cancelled`；
   - 计算 `targetKey`，不检查编号存在性、不计数、不写日志。
5. 改 `task/TaskBudget.kt`：默认观察 27、动作 24、请求 25；加 `requestLimit`、`canRequest()`、`recordRequest()`；`canObserve(reserveTrailingRead)` 按 27 和 26 区分，参数默认 false，PR7 的本地调用不变；保留 PR7 的本地预算测试。
6. 改 `task/StopReason.kt`：追加 `ToolCallCount(false)`、`RequestLimit(false)`、`RepeatedFailure(false)`，各带一行 KDoc；已有成员顺序不动。
7. 新建 `task/CloudEntry.kt`：`CloudEntryBlocker` 和 `cloudEntryBlocker`，按密钥、无障碍、通知开关/渠道的顺序判定。
8. 改 `log/LogEvent.kt`、`log/LogLine.kt`：加 `LogEvent.Tool`，`LogRecord` 的 `arg` / `ms` 可选；终态 `reason` 为空写 `ok`，`cause` 非空拼 `:<cause>`。
9. 新建 `task/TaskForegroundController.kt`：
   - `TaskNotificationState { Idle, Starting, Ready, Unavailable }`；
   - `suspend fun start(): Boolean` 启动服务并等待 `Ready` / `Unavailable`，5 秒超时按不可用；整个函数包 try/catch，`startForegroundService` 或等待中的异常置 `Unavailable`、停服务、返回 false；
   - `fun stop()` 停服务并移除通知；
   - `fun notificationStopAvailable(): Boolean` 判断通知开关和渠道；
   - 构造参数是 `TaskNotificationStatus`、`startService: () -> Unit`、`stopService: () -> Unit`、`NotificationSettings`；`TaskNotificationStatus` 持有进程内 `StateFlow<TaskNotificationState>`，`NotificationSettings` 只有 `notificationsEnabled()` 和 `channelBlocked()`；生产实现用 `Context` 和 `NotificationManager`，JVM 测试用假 lambda 和假设置，状态变化仍由服务写回。
10. 新建 `task/TaskForegroundService.kt`：渠道、通知、`startForeground`、`ACTION_STOP`、状态文字；`onStartCommand` 只调用控制器/引擎，不碰 shell。
11. 改 `AndroidManifest.xml` 和 `res/values/strings.xml`：服务、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`、`POST_NOTIFICATIONS` 三个权限、`specialUse` 属性、通知渠道/标题/动作/不可用文案；不加麦克风、receiver 或 provider。`TaskActivity` 增加一次性的通知权限请求，拒绝后不重复请求。
12. 改 `task/TaskState.kt`：`TaskTerminal` 加 `summary: String? = null`；`TaskProgress` 加 `requests`、`lastModelMs`。
13. 改 `task/TaskEngine.kt`：
    - 依赖加 `model`、`toolGateway`、`apiKeyStore`、`a11yConfirmationStore`、`foreground`、`screenText`；首轮调用 `DeepSeekHistory.initialMessages(phrase, screenText)`；
    - `start` / `startProcedure` 在准入阶段加载说法、判断本地/云端、检查 `CloudEntry`、启动前台服务，再分配任务；`startProcedure` 的过程名不认识时在启动服务前返回 null；准入通过、分配序号后、第一次观察前调用 `stopController.clear()`，准入返回 null 时不分配、不清除上一次终态记录；
    - 云端循环按「首轮与状态」「一轮的顺序」实现；`observe` 增加 `ObservationPurpose`，云端普通观察保留一个位置，`done` 收尾读取用最后一个位置；
    - 增加失败跟踪 `(tool, targetKey, kind)` 和 `terminate` 的摘要；`terminate` 在 `Completed`、`Stopped`、`Failed` 写完后调用 `foreground.stop()`；
    - `stop` 加 `model.cancel()`。
14. 改 `ui/TaskActivity.kt`、`ui/TaskStateTexts.kt`、`ui/SettingsActivity.kt`：计数、摘要、停止入口；设置页停止改调 `taskEngine.stop(UserStop)`；`start` 返回 null 时按 `TaskForegroundController.state` 显示「通知栏停止不可用，任务未开始。」或「已有任务在执行。」。
15. 加测试：`ToolGatewayTest`、`ScreenTextTest`、`TaskBudgetTest`、`CloudEntryTest`、`TaskEngineCloudTest`、`TaskEngineStopTest`、`TaskEngineTest`（PR7 回归，注入假前台、假模型、假网关）、`TaskForegroundControllerTest`、`LogLineTest` 更新；仪器测试 `TaskForegroundServiceTest`。
16. 构建、跑 JVM 测试、仪器测试和设备检查，按「核心验证」逐条记录。

文件结构：

```text
app/src/main/java/com/autodroid/assistant/
├── AutoDroidApp.kt                 （修改）
├── tool/
│   ├── ToolError.kt
│   ├── ToolGateway.kt
│   ├── ToolOutcome.kt
│   └── ScreenText.kt
├── task/
│   ├── CloudEntry.kt
│   ├── TaskBudget.kt               （修改）
│   ├── TaskEngine.kt               （修改）
│   ├── TaskForegroundController.kt
│   ├── TaskForegroundService.kt
│   ├── TaskState.kt                （修改）
│   └── StopReason.kt               （修改）
├── log/
│   ├── LogEvent.kt                 （修改）
│   └── LogLine.kt                  （修改）
└── ui/
    ├── TaskActivity.kt             （修改）
    ├── TaskStateTexts.kt           （修改）
    └── SettingsActivity.kt         （修改）

app/src/test/java/com/autodroid/assistant/
├── tool/ToolGatewayTest.kt
├── tool/ScreenTextTest.kt
├── task/TaskBudgetTest.kt          （修改）
├── task/CloudEntryTest.kt
├── task/TaskEngineCloudTest.kt
├── task/TaskEngineStopTest.kt      （修改）
├── task/TaskEngineTest.kt          （修改：PR7 回归，假前台 / 假模型 / 假网关）
├── task/TaskForegroundControllerTest.kt
└── log/LogLineTest.kt              （修改）

app/src/androidTest/java/com/autodroid/assistant/
└── task/TaskForegroundServiceTest.kt
```

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，Magisk 已给 `com.autodroid.assistant` 授权。
- PR4 到 PR12 已按各自 Plan 实现并合并；`ScreenDumper`、`SafetyGate`、`CommandExecutor`、`TypeTextExecutor`、`ApiKeyStore`、`DeepSeekClient` 可用。
- 设备已解锁、通知栏已收起；WLAN 开关和设备音量按 PR6 / PR7 的夹具恢复。验证前在系统设置里确认 AutoDroid 通知可用；如果系统不提供这个开关，记录为架构缺口，不改代码绕过。
- JDK 17、SDK Platform 37.0、Gradle wrapper 9.3.1、AGP 9.1.1；debug APK，`run-as` 可读应用私有目录。
- `connectedDebugAndroidTest` 结束后应用会被卸载；重装后按当时 uid 在 Magisk 重新授权，并重新启用无障碍服务。

### JVM 测试

JVM 测试用假 `ShellRunner` 按顺序写出合成 dump、用 `FakeHttpTransport` 返回合成 JSON，再用真实的 `ScreenDumper`、`SafetyGate`、`CommandExecutor`、`DeepSeekClient` 和 `TaskEngine` 跑；不访问真实 shell、Keystore 或网络，也不使用本机的屏幕文字。

| 测试 | 覆盖 | 预期 |
| --- | --- | --- |
| `ToolGatewayTest` 工具名 | 八个名字各一次；未知名字；名字集合与 `ToolDefinitions.names` 比对 | 八个分发到对应入口；未知返回 `Rejected(unknown_tool)`，执行器调用 0 次；网关接受的名字集合等于 `ToolDefinitions.names`，每个 schema 参数都被参数表覆盖 |
| `ToolGatewayTest` 参数 | 非 JSON、数组、缺字段、类型错、多字段、`id` 0 / -1 / 1.5、亮度 -1 / 0 / 100 / 101、非法按键、空包名、摘要 80 / 81 码点 | 合法值通过；非法值统一 `invalid_arguments` / `summary_too_long`，不调用执行器 |
| `ToolGatewayTest` `get_screen` | `{}`、空串、纯空白、带多余字段 | 前三种都返回 `ScreenRequested`；多字段拒绝，不读屏幕 |
| `ToolGatewayTest` 动作类型 | `tap_node`、`type_text`、`press_key`、`launch_app`、`set_brightness`、`set_volume` | `tap_node`、`press_key`、`launch_app` 是 `changesScreen=true` / `compareFingerprint=true`；`type_text` 是 true / false；亮度、音量是 false / false |
| `ToolGatewayTest` 观察代次 | 传入旧的 `expectedObservationId` | `tap_node` / `type_text` 返回 `node_id_expired`，执行器不解析节点、不发命令；`get_screen` 不读该 id |
| `ToolGatewayTest` 目标键 | 同一节点同 bounds 两次、不同 bounds 两次、缺失编号、同一包名两次、同一亮度两次；同一非法参数只差空白 / 字段顺序 | 同目标键相同；不同目标键不同；缺失编号用 `node:<id>`；非法参数的目标键稳定，不因空白或字段顺序变化 |
| `ToolGatewayTest` 错误映射 | `NodeIdExpired`、`ForegroundUnavailable`、`ForegroundMismatch`、`AppNotVerified`、`AutoBrightnessOn`、`BrightnessOutOfRange`、`VolumeOutOfRange`、`TargetNotClickable`、`EmptyBounds`、`TargetNotEditable`、`TextWriteMismatch`、`BrightnessModeUnavailable`、`VolumeRangeUnavailable`、`BrightnessReadInvalid` | 分别得到对应 `ToolErrorKind`；`InputChannelUnavailable` / `BuildMismatch` / `CommandTimeout` / `CommandFailed` 得到 `ToolStop`；`Cancelled` 原样 |
| `ToolGatewayTest` 错误文本 | 每个 `errorCode`；三种前台错误各一次 | 恰好 `error:<errorCode>`；`node_id_expired`、`foreground_unavailable`、`foreground_mismatch` 的文本分别断言、不合并；不含节点文字、bounds、异常 message 或参数正文 |
| `ScreenTextTest` 字段 | 合成 `Observation`，含 text、desc、resource-id、布尔值、空字段 | 每节点一行；布尔齐全；空字段省略；没有 bounds、parent、password、package、checkable、selected |
| `ScreenTextTest` 换行 | text / desc 含 `\r\n` | 行内替换成空格，节点数不变 |
| `TaskBudgetTest` 请求 | 0→24→25→26 | 第 25 次可请求，第 26 次拒绝；`RecordRequest` 只加到 25 |
| `TaskBudgetTest` 动作 | 0→23→24→25 | 第 24 次可动作，第 25 次拒绝 |
| `TaskBudgetTest` 观察 | 普通 0→25→26→27；收尾 25→26→27 | 普通第 26 次允许、第 27 次拒绝；收尾第 27 次允许、第 28 次拒绝 |
| `CloudEntryTest` 组合 | key `Saved` / `NotSaved`、a11y `Confirmed` / `Failed` / `Unconfirmed`、通知开/关、渠道挡/不挡 | 只有全可用为 null；顺序是 KeyMissing → A11yUnconfirmed → NotificationStopUnavailable |
| `TaskEngineCloudTest` 完成 | 首轮观察 + `tap_node` + 复查 + `get_screen` + `set_brightness` + `done` | 状态依次 `CheckingDevice`、`Observing`、`RequestingModel`、`ExecutingTool`、`Observing`、`RequestingModel`、…、`Completed`；亮度后没有 dump；`done` 后有一次收尾 dump；终态 `Completed`，摘要进任务页；假前台控制器 `stop()` 调用一次 |
| `TaskEngineCloudTest` 24 动作 + `done` | 假模型连续返回 24 个 `tap_node`，第 25 次请求返回 `done` | 24 个动作都执行，请求恰好 25 次，终态 `Completed`；证明 25 次请求能覆盖「24 动作 + `done`」 |
| `TaskEngineCloudTest` 种子 | 首轮请求 | 历史逐条等于 `DeepSeekHistory.initialMessages(phrase, screenText)`：system、user、assistant `call_seed_screen` / `get_screen` / `"{}"`、tool screen text；user 只有句子；没有屏幕正文进 user |
| `TaskEngineCloudTest` 恰好一个 | 返回 0 个、2 个、纯文本 | 三种都 `Stopped` + `ToolCallCount`；执行器调用 0 次；没有下一次请求 |
| `TaskEngineCloudTest` 请求预算 | 25 次后还要请求 | 第 25 次允许，第 26 次 `RequestLimit`；错误文本的下一轮也计数 |
| `TaskEngineCloudTest` 动作预算 | 第 24 个动作后还要动作 | 第 24 个允许，第 25 个 `ActionLimit`；参数错误不增加动作 |
| `TaskEngineCloudTest` 观察预算 | 缩小请求 / 观察预算的夹具：普通观察 26 次后 `get_screen`；26 次后 UI 动作；26 次后 `done` | 前两者 `ObservationLimit`，动作不执行；`done` 仍可做第 27 次收尾读取并完成；默认 25 次请求下 `ObservationLimit` 不可达，测试必须用注入预算 |
| `TaskEngineCloudTest` 非 UI | 亮度 / 音量成功 | 不 dump、不比较指纹、tool 消息 `ok`、回到 `RequestingModel`；动作数 +1 |
| `TaskEngineCloudTest` 复查 | `tap_node` 前后指纹相同 / 不同；`type_text` 前后指纹相同 | `tap_node` 相同 `NoScreenChange`；不同替换观察、旧编号失效、tool 消息是新 screen text；`type_text` 不停止、新观察替换、tool 消息是新文本，紧接着对同一节点再写新文本仍成功 |
| `TaskEngineCloudTest` 重复观察 | 连续两次 `get_screen`，假 shell 给相同 / 不同的 dump | 两次都写 `get_screen` 行，观察 +2、请求 +2，不触发 `NoScreenChange`；第二次替换 store，旧编号失效 |
| `TaskEngineCloudTest` 第一次错误 | 未知工具 / 参数错 / 过期编号 / 未验证应用 | 第一次追加 `error:<wire>` tool 消息，下一次请求；不执行、不计数动作 |
| `TaskEngineCloudTest` 第二次错误 | 同一 `(tool,target,kind)` 两次；两次非法参数只差空白或字段顺序；中间成功一次后再失败 | 前两者按表停止（`RepeatedFailure` 不因空白 / 字段顺序被绕过）；成功动作或观察清空失败记录，再失败按第一次处理；不再请求 |
| `TaskEngineCloudTest` 终态原因 | 每个原因一条 | `ToolCallCount`、`RequestLimit`、`ObservationLimit`、`ActionLimit`、`RepeatedFailure`、`NodeIdExpired`、`AppNotVerified`、`InputChannelUnavailable`、`ApiKeyMissing`、`NoScreenChange`、`BuildMismatch`、`UserStop` 为 `Stopped`；`NoRoot`、`SelinuxNotEnforcing`、`ModelRejected`、`ModelTransport`、`CommandTimeout`、`CommandFailed`、`DumpFailed`、`TrailingObservationFailed` 为 `Failed` |
| `TaskEngineCloudTest` 前台停止 | 完成、停止、失败各一条任务；注入假 `TaskForegroundController` | 每次终态后 `stop()` 恰好一次；`Completed` 也移除通知并停服务 |
| `TaskEngineCloudTest` 云端入口 | 假 `ApiKeyState`、`A11yConfirmationState`、通知状态；a11y 未确认 / 通知不可用 / key 未保存 | a11y 或通知不可用时 `start` 返回 null、不分配序号、不写终态、不启动云端循环、不上传；key 未保存时接受任务并在 `CheckingDevice` 停 `ApiKeyMissing`，不请求模型、不上传 |
| `TaskEngineCloudTest` 安全闸 | 首轮、`get_screen`、动作复查分别被 `SensitivePassword` / `NodeLimit` / `ScreenUnclear` 拒绝 | 都按拒绝原因 `Stopped`；不上传、不执行后续动作；观察行已写或按拒绝点决定 |
| `TaskEngineCloudTest` dump / 模型失败 | 首轮 dump 失败、动作复查 dump 失败、400、连接失败、密钥被清除 | dump 失败 `Failed` + `DumpFailed`；400 `ModelRejected`；连接失败 `ModelTransport`；密钥清除 `ApiKeyMissing`；都不重试 |
| `TaskEngineCloudTest` 收尾失败 | `done` 时假 shell 返回失败 / 安全闸拒绝 | 失败是 `Failed` + `TrailingObservationFailed:DumpFailed`；拒绝按安全原因 `Stopped`；都不完成 |
| `TaskEngineCloudTest` 历史 | 多轮 tool 消息 | 顺序是 assistant、tool、assistant、tool；`reasoning_content` 原样保留；工具消息只有 screen text / `ok` / `error:*` |
| `TaskEngineCloudTest` 日志 | 完整任务 | 有 `get_screen`、`model`、动作行和一行终态；`type_text` 只有 `chars:<n>`；没有屏幕文字、摘要、reasoning、错误正文、HTTP body |
| `TaskEngineStopTest` 模型阻塞 | 假传输阻塞，1 秒时 `stop(UserStop)`，`cancel()` 解开 | 约 1 秒进入 `Stopped`；`cancel()` 调用一次；不记 `ModelTransport`；终态一行；状态经过 `Stopping` |
| `TaskEngineStopTest` dump / 命令 | 假 shell 阻塞，stop | `Shell.close()` 在 `stop` 调度器；`Cancelled` 被丢弃；`Stopped` + `UserStop`；不写 `CommandTimeout` / `DumpFailed` |
| `TaskEngineStopTest` 幂等 | 两次 stop、终态后 stop、Idle 时 stop | 只一行终态；不重复停服务；Idle 无动作 |
| `TaskEngineStopTest` 旧停止原因 | 先 `stop(UserStop)` 进入终态，再启动一个本地过程 | 新任务第一次观察正常，终态不是旧的 `UserStop`；`clear()` 只在准入通过、分配序号后调用 |
| `TaskEngineTest` 本地回归 | 注入总是 `Ready` 的假前台、不发起请求的假模型 / 假网关，跑 PR7 的 WLAN 四份合成 dump | 本地过程仍完成；经过前台服务启动和终态停止；不进入 `RequestingModel` / `ExecutingTool` |
| `TaskForegroundControllerTest` 服务状态 | `Starting` → `Ready` / `Unavailable` / 超时；`startService` lambda 抛 `ForegroundServiceStartNotAllowedException` / `SecurityException` | 只有 Ready 返回 true；Unavailable、超时和异常都返回 false 并停服务，不卡在 `Starting`；`stop()` 幂等 |
| `LogLineTest` 工具行 | `LogEvent.Tool` 各种 arg/ms | 六字段 JSON；`arg` / `ms` 为空时省略；`model` 行合法 |

### 仪器与设备检查

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 构建与单元测试 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` | `BUILD SUCCESSFUL`；JVM 测试全部通过；只出现已有的 D8 API 37 警告 |
| 依赖 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | 仍只有 libsu、协程及其传递依赖；没有 OkHttp、Retrofit、`openai-client`、`security-crypto` |
| 清单 | `apkanalyzer manifest print`、`aapt2 dump permissions` | 新增 `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`、`POST_NOTIFICATIONS`、`INTERNET`（PR12）；一个 `exported=false` 的 `TaskForegroundService`，`foregroundServiceType=specialUse`，`stopWithTask=false`，有 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`；没有麦克风、receiver、provider；`allowBackup=false` |
| `startForeground` | 启动一个任务（本地 WLAN 也可）；`dumpsys activity services com.autodroid.assistant` | 服务 `isForeground=true`，类型是 `specialUse`；没有崩溃；`NotificationManager` 有渠道 `task`、通知 id 1、动作「停止」 |
| 仪器测试 | `TaskForegroundServiceTest` 启动本地 WLAN 任务，读活动通知并发送停止 action | 任务进入 `Stopped` + `UserStop`；通知消失；服务停止；只写一行终态 |
| 完成后服务消失 | 跑一条本地 WLAN 过程到 `Completed`；`dumpsys activity services com.autodroid.assistant` | 通知被移除；不再显示前台服务；终态只写一行；控制器 `stop()` 调用一次 |
| 通知栏停止 | 任务运行中下拉通知栏，按「停止」 | 任务约 1 秒进入 `Stopped` + `UserStop`；通知消失；日志一行终态；之后不再有动作行 |
| 任务页停止 | 同一任务在任务页按「停止当前任务」 | 与通知栏停止同一个结果；只写一行终态；服务停止 |
| 设置页停止 | 同一任务在设置页按「停止当前任务」 | 与任务页相同 |
| 通知内容 | 检查通知标题、正文、动作 | 只有「AutoDroid 任务」、状态名和「停止」；没有任务句子、屏幕文字、摘要、`reasoning_content` |
| 服务失败分支 | JVM 用假状态让 `startForeground` 失败；设备上不强行制造 | `TaskEngine.start` 返回 null，不分配任务、不写终态日志；任务页显示「通知栏停止不可用，任务未开始。」；不换 FGS 类型重试 |
| 计数与摘要 | 跑一条云端任务（instrumentation 或真实密钥） | 任务页的观察/动作/请求次数和日志行数一致；`done` 的摘要只出现在任务页，不在日志和通知 |
| 日志字段 | 拉 `files/logs/ops.jsonl` | 每行键在 `t`、`task`、`tool`、`arg`、`result`、`ms` 内；`arg` 只有 `node:<id>`、`chars:<n>`、按键名、包名、亮度/音量整数；没有屏幕文字、XML、摘要、reasoning、错误正文 |
| 服务不持 shell | 代码审查 `TaskForegroundService`、`TaskForegroundController` | 没有 `ShellRunner`、`ScreenDumper`、`DeepSeekClient`、`SafetyGate`；只调 `TaskEngine.stop` 和状态订阅 |
| 无麦克风 / 无悬浮窗 | 清单和代码审查 | 没有 `RECORD_AUDIO`、`FOREGROUND_SERVICE_MICROPHONE`、`microphone` 类型、`SYSTEM_ALERT_WINDOW`、悬浮窗代码 |
| 回归 | 重装后打开主界面、设置、日志、WLAN 过程 | PR2 / PR3 / PR7 的功能仍正常；WLAN 有通知但能完成；任务页停止仍有效；没有新崩溃 |

### 命令

```bash
# 构建、JVM 测试、依赖和清单
./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath
apkanalyzer manifest print app/build/outputs/apk/debug/app-debug.apk
aapt2 dump permissions app/build/outputs/apk/debug/app-debug.apk

# 设备测试会卸载应用；跑完重装并按当时 uid 重新授权
adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:connectedDebugAndroidTest

# 服务与通知
adb -s <pixel-serial> shell dumpsys activity services com.autodroid.assistant
adb -s <pixel-serial> shell dumpsys notification --noredact | grep -A 20 com.autodroid.assistant
adb -s <pixel-serial> shell run-as com.autodroid.assistant cat files/logs/ops.jsonl
```

### 失败判定

构建或 JVM 测试失败、运行时多出网络或 JSON 库、清单多出麦克风/receiver/provider 或缺少 `POST_NOTIFICATIONS`、服务不是 `specialUse` 或 `startForeground` 失败、通知没有「停止」动作、通知栏停止没有进入终态、任务页和通知停止写出两行终态、云端循环在通知栏停止可用之前被用户入口暴露、通知权限拒绝后入口仍出现或反复弹框、首轮不是四条消息、模型返回 0/2 个调用仍执行、`reasoning_content` 被改写或补 null、`arguments` 被解析成对象、请求带截图、观察上限不是 27（普通 26 加收尾 1）或动作/请求上限不是 24 / 25、非 UI 动作后 dump、第一次错误执行了动作、第二次同一失败没有停止、`CommandFailed` 被当成可重试工具错误、日志出现屏幕文字/摘要/reasoning/错误正文、服务持有 shell、PR7 的本地过程或停止回归，任一条出现，PR13 都不算完成。

## 风险与决策

- **PR7 的 `start` 在 `CheckingDevice` 里匹配说法。** PR13 为了在分配任务序号之前判断云端入口，把「加载说法 + 匹配」提前到准入检查；设备、SELinux、构建号和过程执行仍在 `CheckingDevice`。已命中本地过程的行为不变，未命中且入口不可用时 `start` 直接返回 null，不分配任务。PR7 的任务页和测试需要相应调整；这是本 Plan 对 PR7 入口顺序的修改。
- **PR6 的 `CommandFailed` 已按任务失败处理。** PR6 的表把 `CommandFailed` 归为任务失败、不回错误文本，和架构「失败语义」一致；PR13 只需把它映射成 `ToolStop.CommandFailed`，不需要改 PR6。`BrightnessReadInvalid`、`BrightnessModeUnavailable`、`VolumeRangeUnavailable` 是解析/读取错误，仍按工具错误。
- **`type_text` 的动作后复查已按架构执行。** `ActionCompleted` 带 `changesScreen` 和 `compareFingerprint` 两个标志：`type_text` 的 `changesScreen=true`、`compareFingerprint=false`，仍做复查观察以刷新 text，但不参与结构指纹比较，也不产生 `NoScreenChange`；成功以执行器的 `performAction` 为真加读回一致为准。复查成功后无条件替换观察，旧编号作废，tool 消息用新 `screenText`。
- **无障碍未确认、通知栏停止不可用没有对应停止原因。** 架构步骤 5 已改成：这两项不满足时入口不出现，`start` 返回 null，不分配任务、不写终态、不上传句子；密钥未保存仍按 `ApiKeyMissing` 停止。停止原因表没有新增成员，也不借用 `ApiKeyMissing` 表示无障碍或通知栏停止问题。
- **`POST_NOTIFICATIONS` 已进架构权限清单。** Android 13 以后不授予通知权限时，前台服务通知可能只出现在任务管理器，通知抽屉里没有停止按钮。本 PR 声明权限，`TaskActivity` 在第二档第一次打开时请求一次；拒绝后 `NotificationStopUnavailable`，云端入口不出现，本地任务仍可跑。请求只发生一次，不反复弹框、不跳系统设置。`areNotificationsEnabled()` 和渠道检查仍保留，覆盖权限已授予但用户关闭通知的情况。
- **`get_screen` 不直接在网关里 dump。** 网关只校验 `get_screen` 无参数并返回 `ScreenRequested`，由引擎的 `observe()` 做 dump、安全闸、存储、预算和日志。这样只有一条观察路径，符合 PR5 / PR7 的调用顺序；代价是架构图里 `TOOL → PERC` 的边在代码里表现为「网关把读取请求交回引擎」。这是实现落点，不改变工具闭集和行为。
- **前台服务覆盖所有任务。** PR13 之后本地 WLAN 过程也有通知栏停止；这是第二档「任务跑起来就前台服务」的落地。第一档「没有前台服务」是交付边界，不是永久规则。服务启动失败时任务不开始，不借用其他停止原因。
- **通知渠道和通知文案是新的实现细节。** 架构只规定 `specialUse`、权限和停止动作，没有规定渠道 id、重要性、标题和小图标。本 Plan 用 `task` 渠道、低重要性、平台小图标；这些不影响安全判定，设备上按通知是否可操作验证。
- **目标键在编号不存在时用编号本身。** 架构的 `RepeatedFailure` 行已写明：有效编号用解析后的 bounds 作为目标键，编号不存在时用 `node:<id>`。因此同一个不存在的编号第二次才停，换成另一个不存在的编号算新目标。
- **`done.summary` 的 80 按 Unicode 码点算。** 架构写「80 个汉字」，本 Plan 用码点计数，中文和常见符号都按一个字算；超长按 `summary_too_long` 工具错误处理，不截断、不替模型改写。
- **`model` 是日志里的固定名字，不是第九个工具。** 任务页需要最近一次模型往返毫秒，架构说这个数字来自日志白名单里的 `ms`，所以写一行 `tool=model`。它不进模型载荷、不是工具闭集成员；PR7 的 `open_settings` 已经有同类先例。
- **PR13 不新增用户可见云端入口。** 五条固定任务是 PR14 的范围；本 PR 只实现 `CloudEntry` 和 `TaskEngine.start` 的云端分支，任务页保持本地过程/说法入口。云端循环由 JVM 和仪器测试驱动，不另开 debug 界面，也不在 PR13 预置文本入口；用户可见入口由 PR14 的固定任务提供。
- **模型往返和 `startForeground` 还没有本机数据。** PR12 的 spike 和本机第一条云端任务的往返记录仍是未验证项；`startForeground` 失败则第二档不算完成。两者都不改变本 Plan 的状态机、工具闭集或预算。
- **停止时 `cancel()` 的线程。** 本 Plan 把 `Shell.close()` 和 `DeepSeekClient.cancel()` 都投到 `stop` 单线程，主线程立即返回；如果设备上 `disconnect()` 阻塞，已有线程隔离，不需要改接口。`cancel()` 不 join、不重试、不抛给调用方。
