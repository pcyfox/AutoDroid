# AutoDroid 第一档任务引擎与 WLAN 过程 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 7 — 第一档任务引擎与 WLAN 过程」，以及正文的「总体结构」「一次任务的时序」「本地技能命中」「任务状态机」「停止原因」「屏幕模型」「工具与模型协议」（`tap_node`、`press_key`、`launch_app`）「本地技能」「首次使用检查」「设置」「数据存放、保留与删除」「失败语义」「可观察性」「延迟预算」「API / 接口」（`TaskState`、`TaskRequest`、`TaskTerminal`、`TaskEngine`）、Key Decisions 12、13、14、18、21、22；`Observation`、`ObservationStore`、`ScreenDumper` 以 `doc/plans/tech-plan/2026-12-03-pr4-dump-perception.md` 为准，`SafetyGate`、`SafetyVerdict`、`withoutNotificationText` 以 `2026-12-03-pr5-safety-gate.md` 为准，`CommandExecutor`、`ExecError`、命令目录和已验证应用以 `2026-12-03-pr6-verified-command-executor.md` 为准；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 到 PR3 已经在 `com.autodroid.assistant` 里落地：进程内唯一的 `RootShell`、`DeviceProbe` 的 root 与 SELinux 检查、六字段本机日志、`StopController` 的停止标志和删除本机数据。PR4 的 dump 感知、PR5 的安全闸、PR6 的已验证命令执行器目前只有 Tech Plan，代码还没进仓库；PR7 按 PR4 → PR5 → PR6 → PR7 的顺序实现，只消费它们的类型和入口，不修改它们的判定。

PR7 是第一档的最后一块，也是这个应用第一次有「任务」：任务页能发起一个命名过程，过程先观察、再过安全闸、再注入，失败能停，停止能打断正在阻塞的 shell，结束后说法文件里多一条「打开 WLAN」。当前 `task` 包只有 `StopController` 和 `StopReason.UserStop`，`StopController.request` 会异步写一行 `task: 0` 的 `stop:UserStop`；主界面只有设备状态和「设置」按钮；没有任何状态机、任务页或说法文件。

2026-12-02 在这台手机上核对到的事实（架构与 PR4–PR6 计划已记录，本 Plan 直接引用）：

- Pixel 8（shiba）系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，root 域 `u:r:magisk:s0`；`Build.DISPLAY` 与 `getprop ro.build.display.id` 的相等性由 PR6 的设备测试确认。
- WLAN 路径是「设置 → 网络和互联网 → 互联网」。第三步页面标题是 WLAN，开关是 `com.android.settings:id/switchWidget`（`android.widget.Switch`，`checked` 可读，`clickable=false`），要点「启用 WLAN」所在整行。
- dump 一次 2.4–3.5 秒；`input keyevent` 0.1 秒量级。第一档 WLAN 整段是数十秒，由 dump 主导，不设亚秒级目标。
- 当前 JVM 测试用 JUnit 4、`runBlocking` 和假 `ShellRunner`，没有 Robolectric；`androidTest` 有 `androidx.test.ext:junit` 和 `androidx.test:runner`，没有 `ActivityScenario` 或 Espresso。

PR7 不新增权限、不加运行时依赖、不接网络、不接无障碍、不加 service、receiver 或前台服务，不改 `AndroidManifest.xml` 里的权限和 `allowBackup`，只加一个 `exported=false` 的 Activity。

## 核心目标

1. 任务页能一次跑完「设置 → 网络和互联网 → 互联网」：第一次注入之前先观察并过安全闸，动作后的观察兼作下一步预检，收尾观察写进日志后才完成；失败、界面无变化、预算用尽和停止都有确定的终态原因，每次任务写一行终态日志，成功后把「打开 WLAN」写进 `files/skills/verified_phrases.json`，失败不写。
2. `TaskEngine` 由 `Application` 持有、在单线程 `task` 调度器上跑、用 `StateFlow` 暴露状态；停止在约 1 秒内进入 `Stopped` 并打断正在阻塞的 shell，旋转屏幕和退到后台不取消任务，终态仍写日志。

## 核心设计

### 范围与边界

| 本 PR 做 | 本 PR 不做 |
| --- | --- |
| `TaskState`、`TaskRequest`、`TaskTerminal`、`TaskEngine`、任务序号、观察 27 / 动作 24 预算 | 模型客户端、`RequestingModel`/`ExecutingTool` 的转移、请求预算、`done`、`get_screen` 工具调用 |
| 本地说法文件读写、无槽说法匹配、过程注册（只有 `OpenWlan`） | `{n}` 参数提取与范围检查、亮度/音量/静音/回到桌面等过程 |
| `OpenWlan` 的三级导航、开关读取、开关行点击 | Wi-Fi 开关命令、截图、无障碍观察、无障碍确认 |
| 观察 → 安全闸 → 动作 → 复查；结构指纹；`NoScreenChange` | 无障碍三项确认（PR8）、`type_text`（PR10）、云端循环（PR13） |
| 任务页入口、停止按钮、设置页的停止和已验证说法 | 通知栏停止（PR13）、悬浮球（PR15）、语音（PR16）、开机拉起（PR17） |
| 终态日志、任务页计数、未捕获行的任务序号 | 前台服务、通知、权限、`<queries>` |

`TaskEngine` 不持有模型、不启动前台服务；`skill` 包不持有 shell，也不直接调用感知或执行，全部经由引擎。

### 包与文件

| 文件 | 内容 | 职责 |
| --- | --- | --- |
| `task/TaskState.kt` | `TaskState`、`TaskTerminal` | 状态枚举和终态值 |
| `task/TaskRequest.kt` | `TaskRequest` | 一次请求的句子 |
| `task/TaskEngine.kt` | `TaskEngine`、`TaskProgress` | 状态机、编排、终态、日志 |
| `task/TaskBudget.kt` | `TaskBudget` | 观察 27 / 动作 24 的纯计数 |
| `task/StopReason.kt` | 新增八个成员 | 本 PR 生产的停止原因 |
| `task/StopController.kt` | 去掉日志，只留标志 | 停止标志的唯一持有者 |
| `skill/VerifiedPhrases.kt` | `PhraseEntry`、`VerifiedPhrases`、`matchPhrase` | 说法文件读写和匹配 |
| `skill/LocalProcedure.kt` | `LocalProcedure`、`ProcedureStep` | 命名过程的接口和一步的结果 |
| `skill/OpenWlan.kt` | `OpenWlan` | WLAN 过程的步骤和选择器 |
| `perception/StructureFingerprint.kt` | `Observation.structureFingerprint()` | 结构指纹纯函数 |
| `exec/ShellRunner.kt`、`exec/RootShell.kt` | 不修改 | 使用 PR2 已加的 `close()` 在专用线程关 shell |
| `exec/CommandCatalog.kt` | 不修改 | 使用 PR6 的 `open_settings` 记录 |
| `exec/CommandExecutor.kt` | 不修改 | 使用 PR6 的 `openSettings()` 和 `tapNode()` |
| `probe/DeviceProbe.kt` | `DeviceProbe.check()` 的取消与超时分支 | 保留上一次状态，不发布 `SelinuxNotEnforcing` |
| `data/LocalData.kt` | 加 `VERIFIED_PHRASES_FILE` | 说法文件名 |
| `log/LogEvent.kt`、`log/LogLine.kt` | `Terminal` 的 `reason` 可空、加可空 `cause` | 终态行带完成或底层原因 |
| `AutoDroidApp.kt` | 建引擎、调度器和依赖 | 进程级所有权 |
| `ui/MainActivity.kt`、`ui/TaskActivity.kt`、`ui/SettingsActivity.kt` | 任务入口、任务页、设置改动 | 界面 |

### 状态与转移

`TaskState` 与架构 API 段逐字一致，十个值一次定义好：

```kotlin
enum class TaskState {
    Idle,
    CheckingDevice,
    ExecutingLocalSkill,
    Observing,
    RequestingModel,
    ExecutingTool,
    Stopping,
    Stopped,
    Completed,
    Failed,
}
```

第一档只走其中八个；`RequestingModel` 和 `ExecutingTool` 由 PR13 的云端循环进入，本 PR 的测试断言第一个任务的全过程里 `state` 从不等于这两个值。

| 从 | 到 | 触发 |
| --- | --- | --- |
| `Idle`、`Stopped`、`Completed`、`Failed` | `CheckingDevice` | `start` / `startProcedure` 被接受，分配任务序号 |
| `CheckingDevice` | `Failed` | `NoRoot`、`SelinuxNotEnforcing` |
| `CheckingDevice` | `Stopped` | `BuildMismatch`、`ApiKeyMissing`（没有命中本地说法） |
| `CheckingDevice` | `Observing` | 过程名已知（过程按钮，或说法命中后取到的过程名） |
| `Observing` | `Stopped` | 安全闸 `Deny`；`ScreenUnclear`；`NoScreenChange`；`ObservationLimit`；`ActionLimit` |
| `Observing` | `Failed` | `DumpFailed`、`TrailingObservationFailed` |
| `Observing` | `ExecutingLocalSkill` | 本次观察已允许，过程返回一个动作，预算也够 |
| `Observing` | `Completed` | 本次观察已允许，过程返回完成，且这条观察已写日志 |
| `ExecutingLocalSkill` | `Observing` | 动作成功，接着做复查观察 |
| `ExecutingLocalSkill` | `Stopped` | `NodeIdExpired`、`ScreenUnclear` |
| `ExecutingLocalSkill` | `Failed` | `CommandTimeout`、`CommandFailed` |
| 任意非终态、非 `Stopping` | `Stopping` → `Stopped` | `stop(UserStop)` |
| 终态 | 保持 | 下一次 `start` 才离开 |

- 终态在枚举里一直保留，直到下一次 `start` 把它换成 `CheckingDevice`。图中的 `[*]` 表示这次任务结束，不需要一条回到「空闲」的边；`start` 的接受条件因此是「当前是 `Idle` 或终态」，拒绝条件是「当前是 `Stopping` 或任何正在跑的状态」，与架构「已有任务或正处于 `Stopping` 时立即拒绝」一致。
- 「检查设备」里的顺序固定：`DeviceProbe.check()`（`NoRoot`、`SelinuxNotEnforcing`）→ `VerifiedCommands.isBuildVerified(build)`（`BuildMismatch`）→ 读说法文件 → 匹配。构建号在匹配之前，匹配在第一次观察之前；构建号不符时旧说法和旧命令都不跑。`DeviceProbe.check()` 每个任务重跑一次，主界面的 root / SELinux 状态跟着更新。停止发生在检查期间时，`DeviceProbe.check()` 对 `cancelled` / `timedOut` 不发布 `SelinuxNotEnforcing`，保留上一次状态；引擎按停止标志进入 `Stopped`，不把取消当成环境失败。
- 未命中本地说法时按架构的步骤 5 处理：本 PR 还没有密钥存储（PR11）和无障碍确认（PR8），云端条件恒为假，所以直接停 `ApiKeyMissing`，句子留在手机上、不发网络。PR11 只提供 `ApiKeyStore.state`，PR13 的 `CloudEntry` 把「恒为假」换成真实的密钥和无障碍条件；本 PR 的原因名和转移不变。
- `Stopping` 只在停止路径上写，由 `task` 调度器负责：停止原因已经记下、专用 `stop` 线程正在关 shell、终态还没写的那一小段就是「停止中」。`Stopping` 期间 `start` 返回 null。
- 停止只进入 `Stopped`，不从 `Stopping` 进 `Failed` 或 `Completed`；任务循环在写终态之前先看停止标志，同一次调用里的超时或失败被丢弃。

### 请求、终态与两个入口

```kotlin
data class TaskRequest(val phrase: String)

data class TaskTerminal(val state: TaskState, val reason: StopReason?)

class TaskEngine {
    val state: StateFlow<TaskState>
    val lastTerminal: StateFlow<TaskTerminal?>
    val progress: StateFlow<TaskProgress>
    val currentTaskNumber: Int
    suspend fun start(request: TaskRequest): TaskTerminal?
    suspend fun startProcedure(name: String): TaskTerminal?
    fun stop(reason: StopReason)
}

data class TaskProgress(val observations: Int, val actions: Int, val lastDumpMs: Long?)
```

- `pause()`、`resume()` 和 `paused` 是第三档 PR15 的追加，架构 API 段已经列出；本 PR 不提前实现暂停，也不新增 `Paused` 状态。PR15 只在 `TaskEngine` 上补这三个成员和四个检查点。
- `TaskTerminal.state` 只可能是 `Stopped`、`Completed`、`Failed`；完成时 `reason` 为 null。
- `start` 返回 `TaskTerminal?`：null 表示这次请求没有开始任务，只有三种情况：已有任务、`Stopping`、`startProcedure` 的过程名不认识。拒绝时不分配任务序号、不写日志、不改状态，任务页显示「已有任务在执行。」。PR13 的 `CloudEntry` 是云端入口的唯一判定，密钥检查由 `TaskEngine.start` 在 `CheckingDevice` 里接入；本 PR 不实现它们。接受时先用一次 CAS 占住「有任务」，再发布 `CheckingDevice`，两次并发的点击只有一个通过。说法不在注册表不算拒绝：它是在「检查设备」的匹配步骤里停 `ApiKeyMissing`，见下。
- `startProcedure(name)` 是任务页过程按钮的入口：按过程名直接跑，不经过说法匹配，也不带句子。`TaskRequest` 只有 `phrase` 一个字段，放不下过程名；见「风险与决策」。
- `lastTerminal` 在每次接受任务时清成 null，在终态时写入。任务页和设置页在旋转后靠它和 `state` 恢复显示。
- `progress` 在每次接受任务时清零，每次成功观察和动作更新；`lastDumpMs` 只记最近一次成功 dump 的毫秒。这几个数字就是日志里那几行的计数，没有第二套埋点。
- 任务序号从 1 开始，进程内递增，进程重启后重新从 1 开始；`currentTaskNumber` 给未捕获异常行用。

### 本地说法注册表

文件是 `files/skills/verified_phrases.json`（`LocalData.SKILLS_DIR` 加新常量 `VERIFIED_PHRASES_FILE = "verified_phrases.json"`）。格式按架构「数据模型」：

```json
{"phrases":[{"phrase":"打开 WLAN","procedure":"OpenWlan"}]}
```

| 情况 | 行为 |
| --- | --- |
| 文件不存在、空文件、读失败 | 当成没有说法；不创建目录或文件，下次任务照常跑 |
| 格式正确 | 逐条读 `phrase` 和 `procedure`，其他字段忽略 |
| 不是 JSON、`phrases` 不是数组、记录缺字段或类型不对 | 这一份当成没有说法；不删除、不覆盖、不迁移 |
| `phrase` 重复 | 取文件里第一条，写回时按 phrase 去重 |
| 含 `{n}` 的说法 | 加载但不显示成可运行项、也不匹配；参数提取属于 PR10 / PR14 |
| `procedure` 不认识 | 保留在文件里，不显示、不匹配；不删除别人的记录 |
| 写回失败 | 任务结果不变，下次成功运行再写；不写日志 |

- 架构「本地技能」写「注册表是应用私有 JSON，初始为空数组」，数据模型给的是带 `phrases` 键的对象；本 Plan 按对象格式读写，缺文件等同于空列表。
- 读取时机：每次接受任务时读一次（`start` 和 `startProcedure` 都读，切到 `Dispatchers.IO`），任务页和设置页显示列表时各读一次。不在进程启动时缓存，删除数据或外部改动之后不会拿着旧列表。
- 匹配：无槽说法整句相等，`打开 WLAN` 命中，`请打开 WLAN` 不命中；不 trim、不做近义替换、不按包含关系匹配。命中后取记录里的 `procedure`，本 PR 只认识 `OpenWlan`。
- 写入时机：过程完成、收尾观察已经写进日志之后，追加 `{"phrase":"打开 WLAN","procedure":"OpenWlan"}` 并整份写回。先写同目录 `verified_phrases.json.tmp`，再用 `Files.move` 的 `ATOMIC_MOVE` 替换，和 PR3 的日志整理同一套写法；不支持原子移动时退回 `REPLACE_EXISTING`。目录不存在时先建。
- 删除本机数据删掉整个 `files/skills` 目录，PR3 的 `LocalDataEraser` 已经覆盖，本 PR 不加代码。

不引入新的 JSON 库：读写用平台自带的 `org.json`，JVM 测试用 PR3 已经加过的 `org.json:json:20240303`，和日志那一套一致。

### OpenWlan

`OpenWlan.NAME = "OpenWlan"`，`OpenWlan.PHRASE = "打开 WLAN"`。每次运行一个新实例，内部只有一个步号，从 0 开始；`nextStep(observation)` 返回动作时把步号加一。

| 步 | 当前观察里找什么 | 动作 | 找不到 |
| --- | --- | --- | --- |
| 0 | 不找节点（这是起始预检） | `open_settings` | — |
| 1 | 文字「网络和互联网」 | `tap_node` 这一行 | `ScreenUnclear` |
| 2 | 文字「互联网」 | `tap_node` 这一行 | `ScreenUnclear` |
| 3 | 标题「WLAN」和开关节点 | 开关 `checked` 为真则完成；否则 `tap_node` 开关行 | `ScreenUnclear` |
| 4 | 收尾：标题「WLAN」和开关节点仍在 | 完成 | `ScreenUnclear` |

第 3 步和第 4 步都可能成为过程的最后一次读取：步号 3 开关已开就直接完成，开关未开则读成功后还要点开关行；两者的读取失败都不再区分原因，统一按 `TrailingObservationFailed`，所以 `isConfirming()` 在步号 3 和 4 为真。

选择器全部是候选，逐条在设备上核对，写法以验证记录为准：

| 目标 | 候选选择器 | 设备验证 |
| --- | --- | --- |
| 「网络和互联网」 | `text` 或 `contentDescription` 逐字相等，取文档顺序里第一个自身或某个祖先 `clickable` 的节点；不看 resource-id | 设置首页 dump 里逐字确认这段文字；确认点它能进网络和互联网页 |
| 「互联网」 | 同上 | 网络和互联网页 dump 里逐字确认；确认点它进 Internet 页 |
| WLAN 标题 | `text` 逐字等于 `WLAN` | Internet 页 dump 里确认标题节点用的字段和文字 |
| 开关 | `resourceId` 等于 `com.android.settings:id/switchWidget`，`class` 是 `android.widget.Switch`；`checked` 读它 | 2026-12-02 和 2026-12-03 两次确认 id、类名和 `checked` 可读，`clickable` 为假；实现时再核对一次 |
| 开关行 | 开关节点的最近可点击祖先（`tap_node` 自己沿父编号找）；没有可点击祖先时，改用「启用 WLAN」文字节点的最近可点击祖先 | 关闭 WLAN 后点一次，确认 `checked` 从 false 变 true、结构指纹随之变化，然后恢复原状态 |

- 动作落到执行器的两个入口：`open_settings` 走 `CommandExecutor.openSettings()`，`tap_node` 走 `CommandExecutor.tapNode(store, 编号, store.currentObservationId())`。不经过工具网关，也没有 JSON 参数；编号来自 `nextStep` 收到的那份观察，和 `store` 里的当前观察是同一份；执行器第一步比较代次，不一致返回 `NodeIdExpired`，不解析节点、不读前台包、不发 `input tap`。
- 完成标准是架构写的三级导航加读到标题为 WLAN 的页面；不把「WLAN 已开」当完成条件，也不写 Wi-Fi 开关命令（`cmd wifi status` 只确认了能读）。
- 不接受多条候选并存：设备验证先试开关节点的可点击祖先，不成立才换成「启用 WLAN」文字节点，最终只留一条。
- 过程不用 `press_key`：打开设置走已验证命令，与当前前台应用无关；`press_key(home)`（`KEYCODE_HOME`）属于候选技能「回到桌面」，本 PR 不实现。2026-12-03 已验证 `open_settings` 必须带 `--activity-clear-top`；PR6 的目录记录已经包含这个参数，过程直接消费。以后设置组件变化时按设备实际整行更新目录，不加 `press_key(home)`，也不改三次导航动作的时序。
- 过程不用 `launch_app`：设置不在已验证应用清单里，打开设置走命令目录的 `open_settings`。

### 观察、安全闸与动作

一轮的顺序固定，每个动作之前都有一份已经允许的观察：

1. 查观察预算：还有额度才 dump。
2. 每次读取之前先记下过程这一刻是不是「这次读取失败时按收尾读失败处理」（`procedure.isConfirming()`，见下）。`ScreenDumper.read()` 失败时，这一刻是确认读就记 `TrailingObservationFailed`，否则记 `DumpFailed`；`Cancelled` 看 `StopController.reason`，有原因按停止，没有原因按同一规则记 `DumpFailed` 或 `TrailingObservationFailed`。
3. `SafetyGate.assess(observation)` 得到判定；接着 `val redacted = observation.withoutNotificationText()`。
4. `store.replace(redacted)`，旧编号随即作废。`Deny` 不提前返回：去文字和存储之后才按返回的原因停止，不写观察行，不发任何命令。
5. 写一条观察行（`get_screen`，`ms` 为这次 dump 的耗时），更新 `progress`。
6. 不是第一次观察时，先比较这一份和上一份已允许观察的结构指纹；相同就记 `NoScreenChange`，不再问过程下一步。
7. 调 `procedure.nextStep(store 中的当前观察)`：
   - `OpenSettings` 或 `TapNode(编号)`：查动作预算和复查额度，执行，成功后回到第 1 步。
   - `Complete`：写说法文件、写终态行、进入 `Completed`。
   - `UnexpectedScreen`：记 `ScreenUnclear`。

- 动作后的观察兼作下一步的预检，不为同一步再 dump 一次；起始预检是必须的，它被拒绝时 shell 不发出会改界面的命令。
- 结构指纹放在 `perception`，是 `Observation` 上的纯函数：按节点顺序拼 `packageName|resourceId|left,top,right,bottom|clickable|checked|selected|enabled`，用换行连接。不比较 `text` 和 `contentDescription`，桌面时钟、计时器、电量百分比不会让没变化的界面看起来变了。
- 指纹只和同一过程里上一份已经允许的观察比；起始观察没有可比对象，不判 `NoScreenChange`。
- 起始观察一般就是任务页：按钮从任务页按，`open_settings` 之前通常还没有停在设置首页，动作后指纹会变。使用者在 dump 的 2.4–3.5 秒里手动切到设置首页这一种情况会得到 `NoScreenChange`，这是「界面没变化就停」的直接结果，不为此加特例。
- 每份观察都按 PR5 的顺序处理：先判定、再去文字、再存储；`Deny` 也先完成去文字和存储再停止，存储里不会出现带通知标题和正文的锁屏观察。

执行器的结果按 PR6 的映射落到终态：

| 执行器结果 | 本 PR 的终态 |
| --- | --- |
| 成功 | 回到观察 |
| `BuildMismatch` | `BuildMismatch`（停止）。检查设备已经挡过一次，这是第二道 |
| `NodeIdExpired`、`ForegroundUnavailable`、`ForegroundMismatch` | `NodeIdExpired`（停止） |
| `CommandTimeout` | `CommandTimeout`（失败） |
| `CommandFailed` | `CommandFailed`（失败） |
| `TargetNotClickable`、`EmptyBounds`、`InvalidArgument` | `ScreenUnclear`（停止） |
| `Cancelled` | 读 `StopController.reason`：有原因按停止，没有原因记 `CommandFailed` |
| `AppNotVerified`、`AutoBrightnessOn`、亮度或音量越界 | 本 PR 不产生：不调 `launch_app`，不写亮度和音量 |

- 过期编号：`tapNode` 第一步比较 `store.currentObservationId()` 和 `expectedObservationId`，不一致返回 `NodeIdExpired`，不解析节点、不读前台包、不发 `input tap`；一致时才按 PR6 的顺序查编号和前台包。本 PR 的动作传 `store.currentObservationId()`，正常路径上不会取到不存在的编号；能出现的是前台包不符（使用者在观察和点击之间切走）和测试注入的旧代次。第一档没有模型可以接收错误文本，所以没有「第一次回错误文本、第二次停止」：出现就停，原因 `NodeIdExpired`。那条第一次 / 第二次的规则由 PR13 在模型循环里实现；架构 PR7 的「过期编号的第一次和第二次」已按本 PR 的语义改成「本地过程第一次即停」，本 Plan 按这个语义实现。
- `ScreenUnclear` 在本 PR 有两个生产者：PR5 的安全闸，和这里的选择器（预期文字不在当前观察、目标不可点击、bounds 为空）。两者都是「无法判断是哪一种界面」，都停止、不上传。
- 收尾观察：本 PR 没有 `done`，收尾观察就是打开 WLAN 页之后、过程返回完成之前的那一次读取。过程用 `isConfirming()` 预先声明「这次读取失败时按收尾读失败处理」，`OpenWlan` 在步号 3 和 4 为真。这次读取失败记 `TrailingObservationFailed`，同一条终态行带 `:DumpFailed`；它通过安全闸之后过程返回 `UnexpectedScreen` 记 `ScreenUnclear`，不记成完成。开关本来就开着时，步号 3 的读取就是完成读；开关未开时，步号 3 读成功后还要点开关行，步号 4 才是完成读。两条路径的失败都只记 `TrailingObservationFailed`，不按 WLAN 原来开没开报两个原因。

### 预算

- 观察上限 27，动作上限 24，每个任务从零开始，记在 `TaskBudget` 里。每次成功 dump 记一次观察；`open_settings` 和 `tap_node` 各记一次动作，`press_key` 在本 PR 不出现，出现时同样记一次。
- 收尾观察算在 27 之内：过程最后一次观察就是某个动作的复查，它在动作之前已经占好额度。
- 动作之前同时要求 `canAct()` 和 `canObserve()`：前者是 `actions < 24`，后者是 `observations < 27`，也就是「这次动作之后还有一次观察可用」。`canAct()` 不成立记 `ActionLimit`，`canObserve()` 不成立记 `ObservationLimit`，先查动作预算。这就是架构「收尾读取保留一次」在第一档的落地。
- `done` 和请求在本 PR 不存在：完成由过程返回 `Complete` 决定，不需要额外读取，也没有 `get_screen` 或 `done` 工具调用。默认值仍和云端共用：25 次请求里最后一轮留给 `done`，所以正常完成最多 24 个动作；27 = 首轮 1 + 最多 24 个 UI 动作复查 + `done` 1 + 1 个余量（`get_screen` 或额外观察占用的位置，会相应减少可用动作）。本 PR 只有本地动作和观察，第 27 个观察位置实际用不到。本 PR 的 `canObserve()` 不带保留参数，27 次普通观察都可用；PR13 的云端循环才加 `canObserve(reserveTrailingRead)`，把普通观察收到 26，第 27 个位置留给 `done`。
- 本地过程两个默认上限都到不了：一般情形观察数 = 动作数 + 1，`ActionLimit` 会先到（第 24 个动作允许、第 25 个动作在执行前停止），`ObservationLimit` 是防御性原因。边界由 `TaskBudget` 的单元测试和两个缩小上限的引擎夹具覆盖：`TaskBudget(2, 1)` 产生 `ActionLimit`，`TaskBudget(2, 2)` 产生 `ObservationLimit`。

### 停止

`stop(reason)` 在调用线程（主线程）按顺序做：

1. 当前是 `Idle` 或终态：直接返回，不改标志、不写日志。
2. `stopController.request(reason)`；已经请求过就返回，由 `compareAndSet` 保证只生效一次。
3. 把 `shell.close()` 投到专用的单线程 `stop` 调度器。`ShellRunner.close()` 由 PR2 提供，只关 shell，不等当前命令结束，不阻塞主线程。
4. 把终态写入投到 `task` 调度器：先写 `Stopping`，再写一行终态，再写 `Stopped` 和 `lastTerminal`。这条投递只负责记停止，不再等任何命令；它走引擎拿到的 `scope`（`AutoDroidApp.appScope`）加 `task` 调度器。
5. 本 PR 没有模型请求，所以没有 `DeepSeekClient.cancel()`。PR13 在同一个 `stop` 里、第 3 步之后加这次调用，取消进行中的 HTTP 请求，不等 60 秒读超时。

写终态的私有方法 `terminate(state, reason, cause)` 是幂等的，用一个只成功一次的标志保护：`stop()` 投递的作业和任务循环谁先到谁写，后到的直接返回已经记下的终态。终态写完之后，任务循环的每一次状态写入都变成空操作，不会再发布 `Observing` 或 `ExecutingLocalSkill`。

任务循环在每次 dump 返回、每个动作返回和每一步边界都先看 `StopController.reason`；有原因就丢弃这次调用带回来的结果（包括超时和失败），调用 `terminate(Stopped, reason)` 并返回，不再发下一条命令。停止原因先写、状态后写；一个任务只写一行终态；重复 `stop()` 不写第二行；终态写完之后到达的 `stop()` 看到终态直接返回。

- `Shell.close()` 会让正在等待的 `exec` 返回 `cancelled = true`、`timedOut = false`。下一次 `exec` 或下一次任务的 `DeviceProbe.check()` 会重建 shell，PR2 的设备测试已经覆盖这条。
- `StopController` 在本 PR 去掉日志：构造参数不再要 `LogSink` 和 `CoroutineScope`，只保留 `reason`、`request`、`clear`。停止行由 `terminate` 按任务序号写，避免同一次停止出现 `task: 0` 和 `task: N` 两行；PR3 的 `StopControllerTest` 相应改为只断言标志。
- 旋转和退到后台不取消任务：`TaskEngine` 由 `AutoDroidApp` 持有，`start` 用 `appScope.async(taskDispatcher)` 起作业再 `await()`，作业不是调用方协程的子任务，Activity 被销毁时只取消那次 `await()`；任务页重建只重新订阅 `state`、`lastTerminal`、`progress`。
- 进程被系统回收时没有终态、没有终态行，这是第一档接受的边界（架构 R14）。重新打开应用时 `state` 是 `Idle`、`lastTerminal` 是 null，任务页不得显示成运行中。

### 日志

每个任务写这些行，字段仍是 PR3 的六个：

| 行 | `tool` | `arg` | `result` | `ms` |
| --- | --- | --- | --- | --- |
| 观察 | `get_screen` | 省略 | `ok` | 这次 dump 的毫秒 |
| 打开设置 | `open_settings` | 省略 | `ok` | 这条命令的毫秒 |
| 点击 | `tap_node` | `node:<编号>` | `ok` | 这次动作的毫秒，含前台包核对 |
| 终态 | `-` | 省略 | 完成是 `ok`；其余是 `stop:<原因>` 或 `fail:<原因>` | 省略 |

- 只给成功的观察和成功的动作写行；失败的原因只出现在终态行，同一次失败不写两行。
- `LogEvent.Terminal` 的 `reason` 在本 PR 变成可空：null 表示完成，`result` 写 `ok`；非空时按 `isFailure` 写 `stop:` 或 `fail:`。
- `tool` 用工具闭集里的名字（`get_screen`、`tap_node`）和命令目录里的 id（`open_settings`）。`open_settings` 不是第九个工具，不进模型载荷，只是把「打开设置」这条已验证命令记进同一份事件流。
- `TrailingObservationFailed` 的终态行把底层原因接在 `result` 里，例如 `fail:TrailingObservationFailed:DumpFailed`：`LogLine` 在 `cause` 非空时拼 `:<原因>`。行还是六个字段，`cause` 不单独成字段。PR4 的 `ScreenDumper` 只返回一个 `Failed`，所以在这台设备上底层原因只会是 `DumpFailed`；`:CommandTimeout` 要等 PR4 在 `DumpResult.Failed` 里带上原因才可能出现。
- 任务序号进程内从 1 开始，每接受一次任务加一，进程重启后重新从 1 开始，日志里不保证跨进程唯一。未捕获行也读当前任务序号：`UncaughtExceptionLogger` 增加一个取序号的参数，默认 0。
- 不写控件 text、XML、stdout、stderr、命令字符串或说法原文；`arg` 只写编号。任务页也不显示节点文字，只显示状态、原因和计数。

### 界面

- `MainActivity` 在「设置」旁边加「任务」按钮，打开 `ui/TaskActivity`（`exported=false`）。第一档的 WLAN 入口在任务页，不在隐藏菜单。
- `TaskActivity` 从上到下：状态、原因（有终态时）、计数（观察几次、动作几次、最近一次 dump 毫秒）、「运行 WLAN 过程」按钮、「已验证说法」列表（说法按钮，初始显示「还没有已验证说法。」）、「停止当前任务」按钮。
  - 状态用中文名（空闲、检查设备、观察、执行本地技能、停止中、已停止、已完成、失败），原因用枚举名（例如 `UserStop`），和日志同一套词。
  - 运行中禁用「运行 WLAN 过程」和说法按钮，停止按钮可用；终态后反过来；`Stopping` 期间两者都禁用。
  - 任务结束后重新读一次说法文件，把新收录的「打开 WLAN」显示出来。
  - 页面的协程跟着 Activity，销毁即取消；任务不受影响。
- `SettingsActivity`：「停止当前任务」改为调用 `taskEngine.stop(UserStop)`，状态文字跟 `state` 和 `lastTerminal`，不再跟 `stopController.reason`。新增只读的「已验证说法」一行。「删除本机数据」只在任务运行状态禁用并说明要先停止：`CheckingDevice`、`Observing`、`ExecutingLocalSkill`、`Stopping`（PR13 之后再加 `RequestingModel`、`ExecutingTool`）；`Idle` 和 `Stopped`、`Completed`、`Failed` 都允许删除。运行中删掉说法文件，过程结束后的写入会把目录重新建出来，先停再删更清楚；终态后删除不受这个理由影响。

### 启动与线程

`AutoDroidApp.onCreate` 的顺序：

1. `super.onCreate()`。
2. `OperationLog`、`StopController`、`LocalDataEraser`，按 PR3 的顺序。
3. `CommandExecutor(RootShell, Build.DISPLAY)`、`ScreenDumper(RootShell, cacheDir)`、`ObservationStore()`、`VerifiedPhrases(filesDir, Dispatchers.IO)`。
4. 两个单线程调度器：`task` 和 `stop`，都是守护线程，写法同 `RootShell` 的 `root-shell`。
5. `TaskEngine(...)`，参数是上面这些加 `appScope`、`RootShell`、`operationLog`、`deviceProbe`。
6. 未捕获异常处理器，带 `{ taskEngine.currentTaskNumber }`。
7. `prune()` 和 `deviceProbe.check()`，和 PR3 一样并发启动。

主线程只建对象、启动协程。`task` 调度器上跑状态机和编排；文件读写切到 `Dispatchers.IO`；shell 在 `root-shell`；关 shell 在 `stop`。同一时间只有一个任务，第二个 `start` 被拒绝，不排队。

## 关键实现

1. 新建 `task/TaskState.kt`：`TaskState` 十个值、`TaskTerminal(state, reason)`。
2. 新建 `task/TaskRequest.kt`：`TaskRequest(phrase)`。
3. 新建 `task/TaskBudget.kt`：`class TaskBudget(val observationLimit: Int = OBSERVATION_LIMIT, val actionLimit: Int = ACTION_LIMIT)`，字段 `observations`、`actions`，方法 `canObserve()`、`canAct()`、`recordObservation()`、`recordAction()`；伴生对象里放 27 和 24。
4. 新建 `skill/VerifiedPhrases.kt`：
   - `data class PhraseEntry(val phrase: String, val procedure: String)`；
   - `fun matchPhrase(entries: List<PhraseEntry>, phrase: String): PhraseEntry?`，纯函数，整句相等，跳过带 `{n}` 的记录；
   - `class VerifiedPhrases(private val filesDir: File, private val ioDispatcher: CoroutineDispatcher)`，`suspend fun load(): List<PhraseEntry>`、`suspend fun save(entry: PhraseEntry): Boolean`；读取失败返回空列表，写入用临时文件加原子替换，异常吞掉只返回 false。
5. 新建 `skill/LocalProcedure.kt`：`interface LocalProcedure { val name: String; val phrase: String; fun nextStep(observation: Observation): ProcedureStep; fun isConfirming(): Boolean }`，`sealed interface ProcedureStep` 有 `OpenSettings`、`TapNode(val nodeId: Int)`、`Complete`、`UnexpectedScreen` 四个成员；注释写明 `nextStep` 在返回动作时推进自己的步号，`isConfirming()` 表示「这次读取失败时按收尾读失败处理」。
6. 新建 `skill/OpenWlan.kt`：`class OpenWlan : LocalProcedure`，按上面的步骤表和选择器实现，`isConfirming()` 在步号 3 和 4 时为真；选择器写成私有纯函数（找文字行、找标题、找开关、算开关行），供 JVM 测试直接调用。常量：`NAME`、`PHRASE`、`SETTINGS_PACKAGE = "com.android.settings"`、`SWITCH_ID = "com.android.settings:id/switchWidget"`，以及三段候选文字。
7. 新建 `perception/StructureFingerprint.kt`：`fun Observation.structureFingerprint(): String`，按节点顺序拼七个字段，`\n` 连接。
8. 确认 PR2 的 `ShellRunner.close()` / `RootShell.close()` 已存在；`TaskEngine` 直接持有 `ShellRunner` 并在 `stop` 调度器调用 `close()`，不新建 `ShellCloser` 或第二条关 shell 路径。
9. 依赖 PR6 的 `open_settings` 记录和 `CommandExecutor.openSettings()`；本 PR 不新增命令字符串，也不改 `exec` 包。
10. `OpenWlan` 的 `OpenSettings` 分支调用 PR6 的 `openSettings()`，成功判定和构建号检查留在执行器里。
11. 改 `task/StopReason.kt`：加 `NoRoot(true)`、`SelinuxNotEnforcing(true)`、`ApiKeyMissing(false)`、`DumpFailed(true)`、`NoScreenChange(false)`、`ObservationLimit(false)`、`ActionLimit(false)`、`TrailingObservationFailed(true)`，各带一行 KDoc；已有成员不动，PR5 / PR6 先合并时不要重复。
12. 改 `task/StopController.kt`：去掉 `log`、`scope` 和 `request` 里的日志投递，只留 `reason`、`request`、`clear`；类注释说明停止行由 `TaskEngine` 写。
13. 改 `log/LogEvent.kt`、`log/LogLine.kt`：`Terminal(task, reason: StopReason?, cause: StopReason? = null)`；`terminalResult` 在 `reason` 为空时写 `ok`，有 `cause` 时拼成 `前缀:原因:底层原因`。
14. 新建 `task/TaskEngine.kt`：
    - 构造参数：`scope`（`appScope`）、`probe`、`build`、`dumper`、`store`、`executor`、`phrases`、`stopController`、`log`、`shell: ShellRunner`、`taskDispatcher`、`stopDispatcher`、`ioDispatcher`、`newBudget: () -> TaskBudget`；
    - 内部：`safety = SafetyGate()`、`_state`、`_lastTerminal`、`_progress`、`AtomicInteger` 任务序号、只成功一次的终态标志；`start` 用 `scope.async(taskDispatcher)` 起作业再 `await()`；
    - `start` / `startProcedure` 共用一个私有 `runTask(procedure)`：接受检查、`stopController.clear()`、分配序号、`CheckingDevice`、设备检查、构建号、说法加载与匹配、过程循环、终态写入；
    - 私有 `observe()`、`act(step)`（`TapNode` 调 `tapNode(store, 编号, store.currentObservationId())`）、`terminate(state, reason, cause)`（幂等，停止作业和循环共用）、`checkStop()`；终态之后的状态写入全部变成空操作；
    - `stop` 按「停止」一节实现。
15. 改 `AutoDroidApp.kt`：按「启动与线程」建对象；`taskEngine` 是 `lateinit var`，与 PR3 的字段同风格。
16. 新建 `ui/TaskActivity.kt`、`res/layout/activity_task.xml`、`ui/TaskStateTexts.kt`（状态到中文文案的映射）；改 `ui/MainActivity.kt` 加「任务」按钮，改 `ui/SettingsActivity.kt` 的停止和已验证说法，改 `res/values/strings.xml` 加任务页、状态、停止、说法列表的文案；改 `AndroidManifest.xml` 加一个 `exported="false"` 的 `TaskActivity`。
17. 改 `log/UncaughtExceptionLogger.kt`：构造参数加 `taskNumber: () -> Int = { 0 }`，写行时用它。
18. 改 `probe/DeviceProbe.kt`：`getenforce` 返回 `cancelled` 或 `timedOut` 时不更新 `_status`，返回上一次状态；只有正常结束且 stdout 不是 `Enforcing` 时才发布 `SelinuxNotEnforcing`。`DeviceProbeTest` 的取消和超时用例改成断言状态不变。

文件结构：

```text
app/src/main/java/com/autodroid/assistant/
├── AutoDroidApp.kt                 （修改）
├── log/
│   ├── LogEvent.kt                 （修改：cause）
│   ├── LogLine.kt                  （修改：带底层原因）
│   └── UncaughtExceptionLogger.kt  （修改：任务序号）
├── perception/
│   └── StructureFingerprint.kt
├── probe/
│   └── DeviceProbe.kt              （修改：取消/超时不发布）
├── skill/
│   ├── LocalProcedure.kt
│   ├── OpenWlan.kt
│   └── VerifiedPhrases.kt
├── task/
│   ├── StopController.kt           （修改：只留标志）
│   ├── StopReason.kt               （修改：八个成员）
│   ├── TaskBudget.kt
│   ├── TaskEngine.kt
│   ├── TaskRequest.kt
│   └── TaskState.kt
└── ui/
    ├── MainActivity.kt             （修改：任务入口）
    ├── SettingsActivity.kt         （修改：停止和说法）
    ├── TaskActivity.kt
    └── TaskStateTexts.kt
```

测试文件：

```text
app/src/test/java/com/autodroid/assistant/
├── task/TaskEngineTest.kt
├── task/TaskEngineStopTest.kt
├── task/TaskBudgetTest.kt
├── task/StopControllerTest.kt      （修改：不再断言日志）
├── task/FakeTaskShell.kt           （假 ShellRunner，含 close()）
├── skill/VerifiedPhrasesTest.kt
├── skill/OpenWlanTest.kt
├── probe/DeviceProbeTest.kt        （修改：取消/超时保留状态）
└── perception/StructureFingerprintTest.kt

app/src/androidTest/java/com/autodroid/assistant/
└── task/TaskEngineDeviceTest.kt
```

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，Magisk 已给 `com.autodroid.assistant` 授权。
- PR4、PR5、PR6 已合并且 `ScreenDumper`、`SafetyGate`、`CommandExecutor` 在设备上可用。
- 设备已解锁、通知栏已收起；WLAN 开关的验证会先关闭再打开，结束后恢复原状态。
- JDK 17、SDK Platform 37.0、Gradle wrapper 9.3.1、AGP 9.1.1；debug APK，`run-as` 可读应用私有目录。
- `connectedDebugAndroidTest` 结束后应用会被卸载；重装后按当时 uid 在 Magisk 重新授权，再做界面检查。

### JVM 测试

| 测试 | 覆盖 | 预期 |
| --- | --- | --- |
| `TaskEngineTest` 状态转移 | 假 shell 依次给出「任务页 → 设置首页 → 网络和互联网 → Internet（开关已开）」四份合成 dump | `state` 依次是 `CheckingDevice`、`Observing`、`ExecutingLocalSkill`、`Observing`、…、`Completed`；全程不等于 `RequestingModel` 和 `ExecutingTool`；`lastTerminal` 为 `Completed` 且 `reason` 为 null |
| `TaskEngineTest` 终态原因 | 每个原因一条：`NoRoot`、`SelinuxNotEnforcing`、`BuildMismatch`、`ApiKeyMissing`、`DumpFailed`、`NoScreenChange`、`ScreenUnclear`、`ObservationLimit`、`ActionLimit`、`TrailingObservationFailed`、`NodeIdExpired`、`CommandTimeout`、`CommandFailed`；`ObservationLimit` 用 `TaskBudget(2, 2)`，`ActionLimit` 用 `TaskBudget(2, 1)` | `TaskTerminal.state` 和 `reason` 按「状态与转移」「执行器的结果」两张表；每次任务恰好一行终态日志 |
| `TaskEngineTest` 预算边界 | `TaskBudget` 从 0 记到 27 / 24；两个缩小上限的夹具 `newBudget = { TaskBudget(2, 1) }`、`TaskBudget(2, 2)` | 第 27 次观察允许、第 28 次拒绝；第 24 次动作允许、第 25 次拒绝；`(2, 1)` 以 `ActionLimit` 停止，`(2, 2)` 以 `ObservationLimit` 停止；默认本地过程两个上限都到不了，`ActionLimit` 先到 |
| `TaskBudgetTest` | `canObserve()`、`canAct()` 从 0 记到 27 / 24 | 第 27 次观察允许、第 28 次拒绝；第 24 次动作允许、第 25 次拒绝；计数不越界 |
| `TaskEngineTest` 动作后替换与代次 | 动作前取编号 5；动作后的新观察只有 3 个节点；另一个用例让新观察仍有编号 5 但 `observationId` 已变 | 引擎动作传 `store.currentObservationId()`；`tapNode(store, 5, 旧代次)` 返回 `NodeIdExpired`；`store` 里是新观察的节点；假 shell 里没有 `input tap` 记录 |
| `TaskEngineTest` 过期编号 | 让假 `dumpsys` 在点击前返回与目标节点不同的前台包 | 执行器返回 `ForegroundMismatch`，引擎直接停止，原因 `NodeIdExpired`，没有第二次执行；注释写明第一次 / 第二次规则属于 PR13，架构 PR7 的该句已按本 PR 的语义同步 |
| `TaskEngineTest` 无变化 | 动作后的 dump 与动作前结构相同，只有 `text` 不同 | `Stopped` + `NoScreenChange`；只有 `text` 不同的指纹相同，`checked` 不同则不同 |
| `TaskEngineTest` 安全闸去文字 | 假 dump 是带 `android:id/title` / `android:id/text` 的锁屏观察，`SafetyGate` 返回 `Deny(SensitiveLockscreen)` | 终态 `Stopped` + `SensitiveLockscreen`；`store` 里保存的是去文字后的观察，没有这两个节点；没有 `am start` 或 `input tap` |
| `TaskEngineTest` 开关已开的收尾失败 | WLAN 开关已开，步号 3 的 dump 返回失败 | `Failed` + `TrailingObservationFailed`，终态行带 `:DumpFailed`；说法文件不写入 |
| `TaskEngineTest` 说法 | 完成时说法文件多一条；第二次运行不重复；文件缺失、空文件、坏 JSON、未知过程、重复 phrase、带 `{n}` 的记录各一条 | 只有第一条写入；其余情况不崩溃、不删除文件、不出现可运行项 |
| `TaskEngineStopTest` 停止分支 | 在 `CheckingDevice`、`Observing`、`ExecutingLocalSkill`、收尾观察各停一次 | 每次都 `Stopped` + `UserStop`，只写一行终态日志，之后假 shell 不再收到任何命令；`CheckingDevice` 停止时 `DeviceProbe.status` 保持上一次值 |
| `TaskEngineStopTest` 阻塞 shell | 假 shell 的 dump 一直阻塞，1 秒时 `stop(UserStop)`，`close()` 解开阻塞 | 约 1 秒内进入 `Stopped`；断言从停止到终态不超过 2 秒，实际值记进执行记录；`close()` 在 `stop` 调度器上调用；终态行由投到 `task` 调度器的作业写，循环返回时不再写第二行 |
| `TaskEngineStopTest` 拒绝 | 任务运行中再 `start`；`Stopping` 中再 `start`；`Idle` 时 `stop` | 前两次返回 null、不分配新序号、不写第二行日志；`Idle` 时 `stop` 什么都不做 |
| `OpenWlanTest` 选择器 | 合成观察：设置首页、网络和互联网页、Internet 页开关开 / 关、缺文字、开关不可点击 | 步号按 0→1→2→3（→4）推进；开关开时返回 `Complete`；关时返回 `TapNode`；缺文字返回 `UnexpectedScreen`；步号 3 和 4 时 `isConfirming()` 为真 |
| `StructureFingerprintTest` | 只改 `text`、只改 `checked`、改包名、改 bounds、改 `clickable` | 只有 `text` 变化时指纹相同，其余都不同 |
| `VerifiedPhrasesTest` | 缺失、空、正常、坏 JSON、缺字段、未知过程、重复、`{n}`、写入、写入失败 | 见「本地说法注册表」的表；写入后文件是带 `phrases` 键的对象，没有临时文件残留 |
| `DeviceProbeTest` 取消与超时 | 先一次 `Enforcing` 使状态为 `Available`，再让 `getenforce` 返回 `cancelled = true` / `timedOut = true` | `DeviceProbe.status` 保持 `Available`，不发布 `SelinuxNotEnforcing`；`check()` 返回上一次状态 |
| `StopControllerTest` | 第一次请求、第二次请求、`clear()` 后再请求 | 标志只变一次；`request` 不再写日志；`clear()` 后可再次请求 |

假 shell 放在 `FakeTaskShell.kt`：`exec` 按命令前缀分流（`uiautomator dump <path>` 写出下一份合成 XML、`dumpsys activity activities | grep -m1 ResumedActivity` 返回 `com.android.settings` 的 `ActivityRecord` 行、`am start` 返回 `Status: ok`、`input tap` 记下整行），`close()` 把正在阻塞的 dump 以 `cancelled = true` 解开。测试输入全部是合成 XML，不使用这台手机上的真实 dump。

### 设备检查

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 构建与单元测试 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` | `BUILD SUCCESSFUL`，JVM 测试全部通过，只出现已有的 D8 API 37 警告 |
| 依赖与清单 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath`、`apkanalyzer manifest print` | 运行时依赖不变；四个 Activity，`TaskActivity` 不导出；没有新权限、service、receiver、provider |
| 选择器：设置首页 | 解锁后 dump 一次设置首页，只查 `text` / `contentDescription` / `resource-id` | 找到逐字「网络和互联网」，并确认它自身或祖先可点击 |
| 选择器：网络和互联网页 | 进入后 dump，只查同样三项 | 找到逐字「互联网」，确认可点击 |
| 选择器：Internet 页 | 进入后 dump，只查同样三项 | 有 `text` 逐字等于「WLAN」的标题节点；有 `com.android.settings:id/switchWidget`、`class` 为 `android.widget.Switch`、`checked` 可读的节点；记录它有没有可点击祖先，以及「启用 WLAN」文字节点是否存在 |
| 打开设置命令 | 分别在桌面、Internet 页、本应用前台执行 `open_settings` 的整行 | 都落在设置首页；记录实际整行。落不到首页就按失败记录，不改回无清栈参数的整行 |
| 开关行 | 关闭 WLAN 后点一次开关行，再 dump | `checked` 从 false 变 true，结构指纹跟着变；恢复原状态 |
| 真实过程 | 任务页按「运行 WLAN 过程」，等终态（验证时 WLAN 先开着） | 终态 `Completed`；`files/logs/ops.jsonl` 有 4 次观察、3 次动作和一行 `ok` 终态；`files/skills/verified_phrases.json` 有「打开 WLAN」 |
| 说法复用 | 回到任务页，列表里出现「打开 WLAN」，按它再跑一次 | 走说法匹配，结果同样是 `Completed`；文件里仍只有一条 |
| 旋转 | 记录 `accelerometer_rotation`，需要时置 0；启动过程后执行旋转，确认 `TaskActivity` 真的重建（`onCreate` 次数或 `dumpsys` 配置变化） | 任务不中断，观察次数继续增长；重建的任务页状态和计数正确，`ops.jsonl` 有终态行；结束后恢复 `accelerometer_rotation` 和 `user_rotation` |
| 退到后台 | 启动过程后按 Home（或切到设置）让任务页退到后台，等终态，再回到任务页 | 任务不中断并到达 `Completed` / `Stopped`；计数正确，`ops.jsonl` 有终态行；应用没有崩溃 |
| 停止 | 过程中按「停止当前任务」 | 约 1 秒内显示「已停止：UserStop」，日志只有一行终态；之后不再有点击相关的新行 |
| 设置页停止 | 过程中在设置页按「停止当前任务」 | 与任务页同一个结果 |
| 删除按钮 | 任务运行中打开设置页，再等 `Completed` 后回到设置页 | 运行中「删除本机数据」禁用；`Completed` 后按钮可点，删除成功，`files/skills`、日志等按 PR3 清掉 |
| 失败能停 | 让过程停在一个不认识的界面（例如设置停在子页，而 `open_settings` 没有清栈） | 终态 `Stopped` + `ScreenUnclear`，没有点击新界面，日志有原因 |
| 进程回收 | 启动后 `am force-stop`，重新打开 | 任务页是「空闲」，没有终态行；不显示成运行中 |
| 日志字段 | 拉下 `ops.jsonl` 逐行解析 | 键只在 `t`、`task`、`tool`、`arg`、`result`、`ms` 内；`arg` 只有 `node:<整数>`；没有控件文字、XML 或命令字符串 |
| 回归 | 重装后打开主界面、设置、日志页 | PR2 的 root / SELinux、PR3 的日志、清空、删除仍正常；停止按钮在空闲时不可点 |

### 命令

```bash
# 构建、JVM 测试、依赖和清单检查
./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath

# 设备测试前先安装、查 uid 并在 Magisk 授权；跑完会卸载应用
adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:connectedDebugAndroidTest

# 选择器与状态核对（只读 dump 由 PR4 的 ScreenDumper 或 root 的 uiautomator dump 产生）
adb -s <pixel-serial> shell 'su -c "am start -W -n com.autodroid.assistant/.ui.TaskActivity"'  # TaskActivity 不导出
adb -s <pixel-serial> shell run-as com.autodroid.assistant cat files/skills/verified_phrases.json
adb -s <pixel-serial> shell run-as com.autodroid.assistant cat files/logs/ops.jsonl

# 旋转与进程边界
adb -s <pixel-serial> shell settings get system accelerometer_rotation
adb -s <pixel-serial> shell settings put system accelerometer_rotation 0
adb -s <pixel-serial> shell settings put system user_rotation 1
adb -s <pixel-serial> shell settings put system user_rotation 0
adb -s <pixel-serial> shell settings put system accelerometer_rotation 1
adb -s <pixel-serial> shell am force-stop com.autodroid.assistant
```

字段白名单沿用 PR3 的检查方式：把 `ops.jsonl` 拉下来，逐行 `json.loads`，断言键集合在六个之内。

### 失败判定

构建或 JVM 测试失败、运行时多出依赖、清单出现新权限或新组件、第一次注入前没有观察或没有过安全闸、动作后没有复查就继续、同一步 dump 两次、两个入口有一个绕过说法加载或预算、`state` 出现 `RequestingModel` 或 `ExecutingTool`、旋转或退到后台取消了任务、停止超过 2 秒才进入 `Stopped`、同一次停止写出两行终态、`StopController` 仍写 `task: 0` 的停止行、`TrailingObservationFailed` 的行没有底层原因或写成两个字段、日志出现控件文字或命令字符串、说法文件在失败后被写入、坏文件被删除或覆盖、点错行或点在没有可点击祖先的节点上、`open_settings` 漏进 `launch_app`、任务页在 `Idle` 或终态之外还能开始第二个任务、任务终态后「删除本机数据」仍禁用、任务运行中「删除本机数据」可点、`Deny` 路径没有去文字或存储、停止发生在 `CheckingDevice` 时 `DeviceProbe` 发布 `SelinuxNotEnforcing`、旋转没有记录或恢复 `accelerometer_rotation`、没有真正的 Activity 重建、退到后台没有检查、PR2 / PR3 的功能回归，任一条出现，PR7 都不算完成。

## 风险与决策

- **`TaskState` 一次定义十个值。** 架构 API 段就是这个枚举，PR13 只加转移不加成员；第一档只走八个，测试断言不会发布 `RequestingModel` 和 `ExecutingTool`。按一次定义实现，不按生产者逐个加成员。
- **终态保留到下一次 `start`。** 状态图里终态到 `[*]`，没有回到「空闲」的边；本 Plan 让终态一直显示到下一次任务开始，`start` 的接受条件是「`Idle` 或终态」，与架构「已有任务或正处于 `Stopping` 时立即拒绝」一致。这样任务页旋转后仍能看到上次的原因；「删除本机数据」因此按是否正在运行禁用，而不是按是否 `Idle` 禁用，见「界面」。
- **`start` 返回可空，另加 `startProcedure`。** 架构的函数块现在写 `suspend fun start(request: TaskRequest): TaskTerminal?` 和 `suspend fun startProcedure(name: String): TaskTerminal?`；返回 null 表示「没有开始任务」，比造一个伪终态清楚。任务页的过程按钮需要一个不带句子的入口，而 `TaskRequest` 只有 `phrase` 一个字段；`startProcedure(name)` 补这个入口，不改 `TaskRequest`。两处都已写进架构 API 段。
- **「预期文字不在当前观察」归 `ScreenUnclear`。** 架构的停止原因表没有「找不到目标」这一项；本 Plan 用 `ScreenUnclear` 统一承载选择器落空、目标不可点击和 bounds 为空，PR5 的安全闸是它的另一个生产者。架构的 `ScreenUnclear` 行和本地技能段已写明这三类也归这条，不新增原因，也不改状态图。
- **`TrailingObservationFailed` 的底层原因和收尾口径已定。** PR4 的 `DumpResult.Failed` 不区分超时和退出码，所以本 Plan 的收尾失败只写 `:DumpFailed`；架构已改成「能区分超时时带 `CommandTimeout`，当前 dump 失败统一记 `DumpFailed`」。哪一次算收尾：第一档没有 `done`，收尾就是打开 WLAN 页之后、过程返回完成之前的那次读取；`OpenWlan` 在步号 3 和 4 的读取失败都按收尾读失败处理，因为步号 3 在开关已开时就是完成读，开关未开时它一旦失败任务也在过程末尾结束。两条路径都只记 `TrailingObservationFailed`，不按 WLAN 原来开没开报两个原因，与架构的停止原因表一致。
- **本 PR 生产 `ApiKeyMissing`。** 架构步骤 5 现在区分：密钥未保存时任务可以开始并按 `ApiKeyMissing` 停止；无障碍或通知栏停止不满足时入口不出现、不分配任务。本 PR 还没有密钥存储（PR11）和无障碍确认（PR8），所以未命中一律按 `ApiKeyMissing` 停，句子不上传、不发网络；PR11 只提供 `ApiKeyStore.state`，PR13 的 `CloudEntry` 接入密钥和无障碍条件，这一条的原因名和转移不变。任务页只显示已验证说法，正常操作路径上不会出现未命中。
- **打开设置的命令归 PR6 的目录。** 架构要求「打开设置走已验证的设置命令」，而 `launch_app` 明确不接收设置。PR6 的计划已把 `open_settings` 补进命令表和执行器；PR7 只消费，不新增命令字符串。若实现时 PR6 没有这条，先补 PR6，不在 PR7 里另建第二份目录。
- **`open_settings` 必须带清栈参数。** 2026-12-03 验证：`am start -W -a android.settings.SETTINGS` 从已有设置任务回到的是上次的 `SubSettings` 子页；加 `--activity-clear-top` 后从桌面和子页都落到 `SettingsHomepageActivity`。PR6 的目录记录已经带这个参数，PR7 直接消费；若以后设置组件变化，按设备实际整行更新目录。加 `press_key(home)` 会把导航动作从三次变成四次，需要改架构的任务时序，本 PR 不采用。
- **`open_settings` 算一次动作。** 架构的动作清单只列六个工具，但同一条时序又说「三次导航动作是一次起始预检加三次动作后观察」，打开设置必须是其中一次动作，否则观察次数对不上。24 的上限离第一档的 4 次动作很远，这个口径不改变行为。
- **停止日志换了一个写者。** PR3 的 `StopController.request` 会写一行 `task: 0` 的停止行。任务出现后这行会和任务的终态行重复，所以本 PR 把唯一的终态行交给 `TaskEngine`，`StopController` 退回纯标志；PR3 的 `StopControllerTest` 跟着改断言。这是对 PR3 已实现行为的有意替换，行为差异只在停止行带上了真实任务序号。
- **说法文件是对象格式。** 架构「本地技能」已写明顶层对象只有一个 `phrases` 数组，数据模型也是 `{"phrases":[...]}`；本 Plan 按对象格式，缺文件等于空列表。匹配和写入时机不变。
- **说法文件坏了不修。** 坏文件当成空表，不删除、不覆盖，任务页显示「还没有已验证说法。」。这样不会悄悄丢掉使用者的记录；「删除本机数据」仍是唯一的删除入口。
- **任务序号不跨进程唯一。** 进程重启后重新从 1 开始，日志里可能出现两个 `task: 1`。第一档没有跨进程的任务表，加持久化序号只会多一个文件和一次写失败处理；PR3 的 `task: 0` 行已经是同样的口径。
- **旋转和进程回收的边界。** 旋转、退到后台不取消任务，是 R14 的要求；进程被系统回收时没有终态也没有终态行，重新打开后任务页显示「空闲」。这是第一档接受的边界，不为此加前台服务或恢复机制。
- **设备依赖顺序。** PR7 依赖 PR4、PR5、PR6 的代码，而这三份现在都只有 Tech Plan。实现顺序必须是 PR4 → PR5 → PR6 → PR7；PR4 落地前 PR7 只能写不依赖它们类型的测试骨架，不能编译引擎。
- **`Shell.close()` 之后的下一条命令要重建 shell。** 停止会关掉进程内唯一的 shell；下一次 `exec` 或下一次任务的 `DeviceProbe.check()` 负责重建。root 已事先授权，重建是毫秒级；PR2 的设备测试已经验证过关闭后下一条命令可用。
- **`DeviceProbe` 的取消不是 SELinux 失败。** 停止发生在 `CheckingDevice` 时，`getenforce` 会以 `cancelled = true` 返回；当前实现会据此发布 `SelinuxNotEnforcing`，把一次用户停止误报成设备环境坏了。本 PR 必须让 `check()` 在 `cancelled` / `timedOut` 时保留上一次状态，并补 `DeviceProbeTest` 和 `TaskEngineStopTest`；这不是可选改进。
- **过期编号的第一次 / 第二次按本 PR 的语义收敛。** 架构 PR7 的验收句原本写「过期编号的第一次和第二次」，但第一档没有模型可以接收错误文本，本地过程只能第一次即停。本 Plan 按本 PR 的语义实现；架构该句已同步成「本地过程第一次即停；第一次 / 第二次规则属于 PR13」，不在代码里造一个假的第一次回传。
- **设备测试会卸载应用。** `connectedDebugAndroidTest` 结束后包被卸载，重装后 uid 可能变化；按当时 uid 在 Magisk 超级用户页重新授权，再做界面和回归检查。
- **测试用例不使用真实界面文字。** JVM 测试的合成 XML 用的是本 Plan 列出的候选文字，设备上的真实 dump 只在本机 `grep` 结构字段，不拷进仓库、不贴进执行记录。

## 执行记录

执行日期：2026-12-03。执行环境：Pixel 8（shiba，`38291FDJH00BSK`），系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，root 域 `u:r:magisk:s0`；JDK 17、Gradle wrapper 9.3.1、AGP 9.1.1。应用 uid 10369，Magisk `policies` 中 `policy=2`、`logging=1`、`notification=1`。设备验证结束后执行了「删除本机数据」，`files/logs` 与 `files/skills` 已清空；应用和 test APK 仍安装在设备上。

### 实现

- `task`：`TaskState` 十个值、`TaskTerminal`、`TaskRequest`、`TaskProgress`、`TaskBudget`（观察 27 / 动作 24）、`TaskEngine`。引擎由 `Application` 持有，单线程 `task` 调度器上跑，用 `StateFlow` 暴露 `state`、`lastTerminal`、`progress`；`AtomicBoolean` 占住单任务，`terminalWritten` 加 `stateLock` 保证终态只写一次；`stop()` 先写停止原因和标志，再在调用线程发布 `Stopping`，关 shell 和终态写入分别投到 `stop`、`task` 调度器。`StopController` 去掉日志依赖，只留 `reason`、`request`、`clear`。`StopReason` 新增 `NoRoot`、`SelinuxNotEnforcing`、`ApiKeyMissing`、`DumpFailed`、`NoScreenChange`、`ObservationLimit`、`ActionLimit`、`TrailingObservationFailed`。
- `skill`：`VerifiedPhrases` 读写 `files/skills/verified_phrases.json`，对象格式、无槽逐字匹配、忽略 `{n}` 和未知过程；写回用同目录临时文件加 `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`，坏文件不删除、不覆盖。`LocalProcedure` / `ProcedureStep` 定义过程接口；`OpenWlan` 实现起始预检、三级导航、开关读取、开关行点击和收尾读取，步号 3 / 4 声明为收尾观察。
- `perception`：`Observation.structureFingerprint()` 用包名、resource-id、bounds、clickable、checked、selected、enabled 拼指纹，忽略 `text` 和 `contentDescription`。
- `log`：`LogEvent.Terminal` 的 `reason` 改为可空并新增 `cause`；`LogEvent.Tool` 记观察和动作；`LogLine` 输出 `ok`、`stop:`、`fail:` 和 `:cause`；`UncaughtExceptionLogger` 增加任务序号参数。
- `probe`：`DeviceProbe.check()` 在 `getenforce` 取消或超时时不更新状态、返回上一次状态；只有正常结束且输出不是 `Enforcing` 才发布 `SelinuxNotEnforcing`。
- `ui`：`MainActivity` 增加「任务」入口；新增 `TaskActivity`（`exported=false`）显示状态、原因、计数、运行按钮、说法列表和停止按钮；`SettingsActivity` 停止改走 `TaskEngine.stop(UserStop)`，状态跟 `state` 和 `lastTerminal`，新增只读说法行，任务运行中禁用删除并显示原因，终态后允许删除。
- `AutoDroidApp`：按 PR3 顺序建日志、停止标志、删除器，再建命令执行器、dump、观察存储、说法文件，建两个守护单线程调度器 `task` 和 `stop`，最后建 `TaskEngine`。未新增权限、依赖、`<queries>`、service、receiver、provider、前台服务、无障碍或模型。
- 测试：JVM 新增 `TaskEngineTest`、`TaskEngineStopTest`、`TaskBudgetTest`、`VerifiedPhrasesTest`、`OpenWlanTest`、`StructureFingerprintTest`，扩展 `StopControllerTest`、`DeviceProbeTest`、`LogLineTest`、`UncaughtExceptionLoggerTest`，新增假 shell `FakeTaskShell.kt` 和夹具 `EngineFixture.kt`；设备测试新增 `TaskEngineDeviceTest`。

### 验证结果

| 检查 | 结果 |
| --- | --- |
| 构建 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` 为 `BUILD SUCCESSFUL`；只出现已有的 D8 API 37 警告 |
| JVM 测试 | 259 条全部通过，0 失败、0 错误、0 跳过。新增组：`TaskEngineTest` 21、`TaskEngineStopTest` 8、`TaskBudgetTest` 4、`VerifiedPhrasesTest` 14、`OpenWlanTest` 10、`StructureFingerprintTest` 8、`LogLineTest` 8、`UncaughtExceptionLoggerTest` 3、`DeviceProbeTest` 7、`StopControllerTest` 3 |
| 运行时依赖 | `debugRuntimeClasspath` 直接依赖仍是 kotlin-stdlib 2.2.10、libsu core 6.0.0、coroutines-android 1.8.0 |
| 清单 | APK 有四个 Activity：`MainActivity` 导出，`SettingsActivity`、`TaskActivity`、`LogActivity` 不导出；没有权限、service、receiver、provider；`allowBackup=false` |
| 选择器 | 真机逐页确认设置首页的「网络和互联网」、网络页的「互联网」都有可点击祖先；Internet 页有逐字「WLAN」标题和 `com.android.settings:id/switchWidget`，开关节点 `checked` 可读，所在整行可点 |
| 真实过程（WLAN 已开） | 从任务页跑完，终态 `Completed`；4 次观察、3 次动作；第一次注入前有已通过安全闸的观察，终态前有收尾观察；`files/skills/verified_phrases.json` 只有一条「打开 WLAN」；日志一行 `ok` 终态 |
| 说法复用 | 任务页出现「打开 WLAN」，按说法再跑一次同样 `Completed`（4 次观察 / 3 次动作），文件仍只有一条 |
| 开关未开 | 先 `svc wifi disable` 使 `wifi_on=0`，再跑过程：5 次观察、4 次动作，最后点开关行后收尾读取，终态 `Completed`；`wifi_on=1`，开关恢复到运行前的开启状态 |
| 停止（任务页） | 任务开始约 1.5 秒后按停止，247 毫秒内进入 `Stopped`；阻塞中的首次 dump 被打断，任务没有写出观察或动作行；日志只有一行 `stop:UserStop` |
| 停止（设置页） | 运行中在设置页停止，210 毫秒内进入 `Stopped`；日志只有一行 `stop:UserStop`，之后没有新行 |
| 旋转 | 启动后切到 `ROTATION_90`，`TaskActivity` 真的重建；任务不中断并 `Completed`（4 次观察 / 3 次动作），终态行一行；结束后恢复 `accelerometer_rotation=1`、`user_rotation=0` |
| 退到后台 | 启动后按 Home 让任务页退到后台，等终态后回到任务页：`Completed`、4 次观察 / 3 次动作，应用 PID 不变，日志一行终态 |
| 失败停止 | 网络页点击后切到桌面，下一次读取找不到「互联网」，终态 `Stopped` + `ScreenUnclear`；3 次观察、2 次动作，没有点击新界面，日志一行终态 |
| 进程回收 | 任务运行中（已写观察和打开设置两行）`am force-stop`，日志没有终态行；重新打开后任务页是「空闲」、计数 0 / 0，任务序号从 1 重新开始 |
| 设置页界面 | 运行中截屏核对：停止按钮可用、删除按钮禁用并显示「任务运行中，先停止再删除。」；`Completed` 后删除按钮可用、停止按钮禁用；按删除并确认后状态为「本机数据已删除。」，`files/logs`、`files/skills` 不存在，重新进入设置页说法列表为空 |
| 日志字段 | 拉下 81 行逐行 `json.loads`：键只在 `t`、`task`、`tool`、`arg`、`result`、`ms` 内；`tool` 只有 `get_screen`、`open_settings`、`tap_node`、`-`；`arg` 只有 `node:16`、`node:21`、`node:23`；13 行终态，没有控件文字、XML 或命令字符串 |
| 回归 | 主界面 root「可用」、SELinux「Enforcing」，有「任务」「设置」；设置页显示已验证说法、空闲时停止禁用、删除可用；日志页按原始 JSONL 显示，最新在前 |
| 设备测试 | 只安装 test APK 后运行 `am instrument -w -e class com.autodroid.assistant.task.TaskEngineDeviceTest com.autodroid.assistant.test/androidx.test.runner.AndroidJUnitRunner`，1 条通过，`Time: 13.794`，`OK (1 test)` |

### 偏差与记录

- **`ShellRunner.close()` 是本次补上的。** Plan 写「由 PR2 提供」，实际 PR2 的接口没有 `close()`。在 `ShellRunner` 增加 `close()`，`RootShell` 用 `Shell.getCachedShell()?.close()` 实现，三个测试假 shell 补空实现。
- **`LogEvent.Tool` 是本次新增的。** PR6 只有执行器相关事件；观察和动作行需要工具名和毫秒，新增 `Tool(task, tool, arg, ms)`，字段仍走 PR3 的六个。
- **开关节点按 resource-id 选，没有 class 过滤。** 观察模型的 `ScreenNode` 没有 class 字段，`OpenWlan` 只按 `com.android.settings:id/switchWidget` 找开关，点击时找最近可点击祖先，找不到再退回「启用 WLAN」文字行。选择器核对时在设备上确认了该节点实际是 `android.widget.Switch`。
- **`Stopping` 由调用线程发布。** Plan 的顺序写的是关 shell 后由 `task` 调度器写 `Stopping` 和终态；实现改成先在 `stateLock` 下发布 `Stopping`，再把 `shell.close()` 投到 `stop` 调度器。否则关闭 shell 抢先唤醒任务循环时，可能出现 `Stopped` 先于 `Stopping`。停止作业带任务序号，旧序号到达时直接丢弃。
- **两个入口都读一次说法文件。** `resolveProcedure` 对 `start` 和 `startProcedure` 都先加载说法，过程入口只跳过匹配，不绕过文件读取；这是评审要求的「两个入口不能有一个绕过说法加载或预算」。
- **`TaskEngine.runnablePhrases()` 是新增的只读入口。** 任务页和设置页都用它过滤掉带槽或未注册过程的说法，避免界面各自解析文件。
- **坏说法文件只读不写。** `VerifiedPhrases.save` 在现有文件无法解析时返回失败，不覆盖；任务页显示为空，删除仍走「删除本机数据」。
- **设备测试没有走 `connectedDebugAndroidTest`。** 为保留已授权的 uid 和已验证数据，只 `install -r` 了 `app-debug-androidTest.apk`，用 `am instrument` 运行 `TaskEngineDeviceTest`；因此应用没有被卸载，也没有重新做 Magisk 授权。
- **运行中手动 `uiautomator dump` 会和应用自己的 dump 冲突。** 设备核对设置页运行态时，手动 dump 与引擎的 dump 并发，出现一次 `uiAutomator` 进程被杀，并让一个任务以 `fail:DumpFailed` 结束；改用截屏核对运行中按钮状态后重跑正常。`DumpFailed` 的终态行只有一行，没有第二条失败行。
- **测试辅助文件多了两个。** 除 Plan 列出的 `FakeTaskShell.kt` 外，新增 `EngineFixture.kt` 收引擎构造和场景，`FakeTaskShell.kt` 里带 `TaskScenes`；不进入主代码。
- **`TaskEngineDeviceTest` 用真实引擎。** 测试从桌面起步跑一次 `OpenWlan`，断言终态、`TaskState`、说法文件和本次新增日志恰好一行终态；没有使用合成 dump。
