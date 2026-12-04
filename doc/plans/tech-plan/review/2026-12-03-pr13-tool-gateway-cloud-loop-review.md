# PR13 工具网关、云端循环与通知栏停止 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「总体结构」「一次任务的时序 / 云端多步」「任务状态机」「停止原因」「屏幕模型」「工具与模型协议」「本地技能」「首次使用检查」「失败语义」「延迟预算」「API / 接口」「安全与隐私」「可观察性」「交付与回滚」「PR Plan / PR 13」和 Key Decisions 6、7、9、12、13、14、16、18、21、22；`2026-12-03-pr4-dump-perception.md`、`2026-12-03-pr5-safety-gate.md`、`2026-12-03-pr6-verified-command-executor.md`、`2026-12-03-pr7-tier1-task-engine-wlan.md`、`2026-12-03-pr8-accessibility-confirmation.md`、`2026-12-03-pr10-text-target-resolution.md`、`2026-12-03-pr11-keystore-verified-apps.md`、`2026-12-03-pr12-deepseek-client.md`、`2026-12-03-pr14-five-fixed-tasks.md`、`2026-12-03-pr15-floating-ball.md`；当前 `task/StopController.kt`、`task/StopReason.kt`、`log/LogEvent.kt`、`log/LogLine.kt`、`AndroidManifest.xml`；Android 官方前台服务启动限制与 `specialUse` 类型文档
- 日期：2026-12-03
- 本次没有改方案；没有运行 Gradle、测试或设备，也没有在 Pixel 8 上复核 `startForeground`、`PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 和通知栏权限的实际行为。只做了只读源码 / 文档核对和相邻 Plan 的契约核对。

## 概览

风险等级：高

方案把 PR13 收在 `ToolGateway`、云端循环、观察 / 动作 / 请求三套预算、`done` 收尾和 `specialUse` 任务前台服务上。八个工具的闭集、四消息 seed、`RequestingModel` → `ExecutingTool` → `Observing` / `RequestingModel` / `Completed` 的往返、终态原因表、`StopController` 单次消费、`screenText` 不含 bounds / password / packageName、通知栏停止和 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 大体都能对上架构。按原文实现仍有一处高风险：`ActionCompleted(changesScreen = true)` 同时覆盖 `type_text`，而引擎的复查分支会把它拿去做结构指纹比较；`type_text` 写文字不改变指纹，成功也会被判 `NoScreenChange`，PR14 的 T5 主路径会被误停。另有三处中风险阻塞：27 / 25 / 25 的算术在 25 次请求下让 `ActionLimit` 和 `ObservationLimit` 不可达，对应测试也到不了声称的状态；`get_screen` 的空 `arguments` 与 PR12 的 schema 不一致；`RepeatedFailure` 对非法参数使用原始 JSON 作为目标键，模型改一个空格就能绕过第二次停止。前台服务完成路径、`startForegroundService` 异常和 `StopController.clear()` 也缺少明确的机制或验证。

## 问题清单

### `type_text` 的动作后复查仍会进入结构指纹比较

- 位置：`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「工具网关契约 / 输入与输出」第 89、111 行、「云端循环与历史 / 一轮的顺序」第 239 行、「风险与决策 / `type_text` 的动作后复查已按架构执行」第 615 行；`doc/架构/V1.0/AutoDroid-应用架构.md` 的「一次任务的时序 / 云端多步」第 274 行和「停止原因 / `NoScreenChange`」第 411 行；`2026-12-03-pr10-text-target-resolution.md` 的「风险与决策 / `type_text` 的动作后复查不参与指纹」第 307 行；`2026-12-03-pr14-five-fixed-tasks.md` 的 T5 第 155 行
- 问题：`ToolOutcome.ActionCompleted` 只有一个 `changesScreen: Boolean`，计划明确把 `tap_node`、`type_text`、`press_key`、`launch_app` 都设为 `true`。第 239 行随后写「`ActionCompleted(changesScreen=true)`：……复查允许后比较动作前和复查的结构指纹；相同则 `NoScreenChange` 停止」，只在同一段末尾补了一句「`type_text` 仍做复查观察，但不参与指纹比较」。`ActionCompleted` 没有第二个字段或工具名例外，引擎无法在不看 `call.name` 的情况下区分 `type_text`；按第 239 行的字面顺序实现，成功写入「晚安」后结构指纹仍是同一屏（指纹不比较 text），任务会以 `NoScreenChange` 停止。计划自己在 `TaskEngineCloudTest` 的「复查」行写「`type_text` 的读回成功不被指纹误判」，但没有给出实现机制。
- 风险：高；这是 PR14 的 T5 主路径。`ACTION_SET_TEXT` 成功、读回相等，仍会误报界面无变化并停止，用户看到的是「界面没有变化」，而不是「已写入」。
- 处理：必须改
- 修复：在 `ActionCompleted` 增加明确的 `compareFingerprint: Boolean`（`tap_node`、`press_key`、`launch_app` 为 true，`type_text` 为 false），或由引擎按 `call.name == "type_text"` 走单独分支；把第 239 行改成「`changesScreen=true` 时先复查；`compareFingerprint` 为真的动作才比较指纹，`type_text` 只刷新观察和 tool 消息」。补一条 `TaskEngineCloudTest`：`type_text` 成功且前后结构相同 → 不停止、新观察替换、tool 消息是新 `screenText`；同一结构下的 `tap_node` → `NoScreenChange`。

### 27 / 25 / 25 的算术让 `ActionLimit` 和 `ObservationLimit` 在云端循环里不可达

- 位置：`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「预算与 27 / 25 / 25」第 255–269 行、「JVM 测试 / `TaskEngineCloudTest` 动作预算」第 552 行、「观察预算」第 553 行、「终态原因」第 558 行；`doc/架构/V1.0/AutoDroid-应用架构.md` 的「停止原因 / 计数段」第 418 行；`2026-12-03-pr7-tier1-task-engine-wlan.md` 的「预算」第 230–236 行
- 问题：预算表说请求 25 次、动作 25 次、普通观察 26 次；但 `RequestLimit` 是每次 `DeepSeekClient.complete` 一次，首轮 seed 是本地的、不计请求。每个动作必须由一次模型响应给出，25 次请求最多给出 25 个动作，之后还需要第 26 次请求才能拿到 `done`；因此一个正常完成的任务最多执行 24 个动作，25 个动作的路径会在动作之后停 `RequestLimit`，而不是 `ActionLimit`。同理，普通观察最多是 seed 1 次加 25 次模型轮次的观察，共 26 次；第 27 次普通观察需要第 26 次请求，已经被 `RequestLimit` 挡住，`ObservationLimit` 也没有生产者。`TaskEngineCloudTest` 的「第 25 个动作后还要动作 → 第 26 个 `ActionLimit`」和「普通观察 26 次后 `get_screen` / UI 动作 / `done`」都不可能到达：要拿到第 26 个动作或第 27 次观察，先要过第 26 次请求，实际终态是 `RequestLimit`。另外计划在动作之前检查观察额度并停 `ObservationLimit`，状态还在 `ExecutingTool`；架构的「执行工具 → 停止」只列 `ActionLimit`，`ObservationLimit` 只在「观察 → 停止」出现，状态归属也需要写明。
- 风险：中；终态原因表和「每个原因一条」的引擎测试会出现假覆盖，实施者要么写死不可达的分支，要么为了让测试通过私自放宽 25 次请求，违背架构。整个 27 = 1 + 25 + 1 的预算说明在云端路径上不成立。
- 处理：必须改
- 修复：先承认请求上限是绑定约束，给出一个自洽的口径。二选一：把云端动作上限写成 24（25 次请求 = seed 后的 25 轮，最后一轮必须是 `done`），并同步架构；或保留 25 个动作，把请求上限提高到 26 并说明为什么架构的 25 要改。无论选哪个，`ActionLimit` / `ObservationLimit` 如果保留为防御性检查，必须在测试里用注入的 `TaskBudget`（例如 `newBudget = { TaskBudget(actionLimit = 1, requestLimit = 30) }`）才能到达；`TaskEngineCloudTest` 的动作 / 观察预算行要写明缩小上限，不能拿默认 25 / 25 的引擎测试声称覆盖。补一条「24 个动作 + `done` 完成；第 25 个动作后请求第 26 次 → `RequestLimit`」的用例，并写明 `ObservationLimit` 在 `Observing` 还是 `ExecutingTool` 检查。

### `get_screen` 的空 `arguments` 与 PR12 的 `ToolDefinitions` 不一致

- 位置：`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「工具网关契约 / 参数校验」第 122、132 行、「首轮与状态」第 223 行；`2026-12-03-pr12-deepseek-client.md` 的「工具定义」`get_screen` 第 194 行、第 204 行、「响应解析 / arguments 原样」第 260 行；`doc/plans/tech-plan/review/2026-12-03-pr12-deepseek-client-review.md` 的第 2 条
- 问题：PR12 的 `get_screen` schema 是 `{"type":"object","properties":{}}`，没有 `required`，也没有「`arguments` 必须是 `{}`」的约束；PR12 的响应解析又把 `arguments` 原样保留，不替网关解析。模型对无参数工具返回空字符串 `""` 或只含空白的字符串时，PR13 的「`argumentsJson` 必须能解析成 JSON 对象」会失败，`JSONObject("")` 抛异常，网关返回 `invalid_arguments`；这不是一次动作，但会占一次请求，同一失败第二次按 `RepeatedFailure` 停止。`get_screen` 是云端循环每轮都可能调用的工具，PR12 的评审已经要求 PR13 接受空串 / 空白并按 `{}` 处理，PR13 的计划没有接。`launch_app` 的 schema 只有 `{"type":"string"}`，PR13 要求非空字符串；空包名同样会被网关拒绝，PR12 的 schema 没有 `minLength`。
- 风险：中；主路径 `get_screen` 可能被无意义地拒绝，连续两次会让任务以 `RepeatedFailure` 停止；`launch_app` 的 schema 与网关约束也不一致，计划声称的「PR12 与 PR13 使用同一组键名」不能推出「同一组约束」。
- 处理：必须改
- 修复：PR13 的 `get_screen` 校验对 `""` 和纯空白按 `{}` 处理（或统一规定无参数工具的空串归一化）；PR12 的 `launch_app.package` 加 `"minLength": 1`，`get_screen` 的 schema / description 写明「无参数，`arguments` 用 `{}`」。`ToolGatewayTest` 的 `get_screen` 行同时喂 `"{}"`、`""`、`"  "`，前两者（含空白）返回 `ScreenRequested`，多字段仍拒绝；`ToolDefinitionsTest` 断言 `launch_app.package.minLength=1`。把第 132 行的「必须是 `{}`」改成「空串、空白和 `{}` 等价，其他形状拒绝」。

### 工具名和参数契约没有真正落到 PR12 的单一来源

- 位置：`2026-12-03-pr12-deepseek-client.md` 的「工具定义」第 172–175 行、第 204 行、「关键实现」第 379 行；`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「包与文件」第 73 行、「检查分层」第 139–143 行、「关键实现」第 448 行、`ToolGatewayTest` 工具名第 531 行
- 问题：PR12 明确说「PR13 不再维护第二份工具名列表，参数校验按同一份 schema 的约束实现；两边不一致是 PR13 的测试项」，并说 PR13 的 `tool` 包直接消费 `ToolDefinitions`。PR13 的 `tool` 包 import 白名单只写 `model` 的 `ToolCall`，没有 `ToolDefinitions`；`ToolGateway` 的八个工具名和参数表是另写的一份，`ToolGatewayTest` 只测「八个名字各一次 / 未知名字」，没有断言这份名单等于 `ToolDefinitions.all` 或 `ToolDefinitions.names`。如果 PR12 以后增加、改名或删除一个工具，PR13 的 `when` 和参数表不会跟着失败，工具闭集出现两份定义。
- 风险：中；工具名 / 参数约束的单一来源没有落地，模型看到的 schema 和网关接受的分支可能漂移；这正是 PR12 评审要求 PR13 兜住的跨 Plan 契约。
- 处理：必须改
- 修复：`ToolGateway` 用 `ToolDefinitions.names` 作为接受的名字集合（或让 `ToolDefinitions` 提供一个共享的 `ToolName` 列表），`when` 只负责分发；`tool` 的 import 白名单补 `ToolDefinitions`；`ToolGatewayTest` 加「网关接受的名字集合 == `ToolDefinitions.names`」和「`ToolDefinitions.all` 的每个 schema 参数都能被网关的参数表覆盖」两条断言。如果 Owner 决定网关保留自己的名字表，就删除 PR12 的「PR13 直接消费同一份清单」表述，并明确哪一份是权威。

### `RepeatedFailure` 对非法参数使用原始 JSON 作为目标键，且成功不重置

- 位置：`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「错误分类与第一次 / 第二次 / 目标键」第 182–199 行、「一轮的顺序 / 第一次与第二次」第 198–201 行；`doc/架构/V1.0/AutoDroid-应用架构.md` 的「停止原因 / 同一失败的定义」第 420 行
- 问题：目标键表把「未知工具、参数错误、摘要超长」定义为「工具名加原始 `argumentsJson`」。模型把 `{"id":0}` 改成 `{"id": 0}`（多一个空格）或改字段顺序，语义完全相同、错误类别仍然相同，但原始字符串不同，按这张表就是「新的目标」，第一次错误再次只回文本；模型可以这样一直改到 `RequestLimit`，`RepeatedFailure` 不会触发。架构说「同一失败」是工具名、解析后的目标和错误类别相同，并明确「模型改写说法不算新的尝试」；没有解析后目标时，原始 JSON 不是稳定的目标，应该用工具名 + `errorCode`（或规范化后的 JSON）作为键。计划也没有定义成功动作是否清除失败记录：同一 `(tool,target,kind)` 在中间成功一次之后再来一次，是第二次停止还是重新第一次，`TaskEngineCloudTest` 的「第二次错误」只覆盖连续两次完全相同的输入。
- 风险：中；提示注入或模型参数抖动可以让同一非法调用绕过第二次停止，堆到请求上限；「同一失败第二次」的承诺不成立。
- 处理：必须改
- 修复：对没有解析后目标的错误（`unknown_tool`、`invalid_arguments`、`summary_too_long`）使用「工具名 + `errorCode`」作为目标键，或先把 `argumentsJson` 规范化（键排序、去空白）再拼；不要把原始字符串直接当目标。明确成功动作 / 成功观察是否清空失败记录：建议只保留「上一次失败」并在任何成功动作或 `ExecutingTool` 正常返回后清空，同时用测试固定该行为。`RepeatedFailure` 的测试加「同一非法参数两次，只差空白 / 字段顺序 → 第二次停止」；`CommandFailed` 仍是 `ToolStop`，不进入 `RepeatedFailure`。

### 前台服务的完成路径没有停止机制和验证

- 位置：`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「停止」第 304 行、「前台服务与通知 / 启动、类型与失败」第 354–355 行、`TaskEngineCloudTest` 完成第 548 行、仪器测试第 574 行、设备检查第 570–583 行
- 问题：`TaskForegroundController.stop()` 只写在 `TaskEngine.stop(reason)` 的第 5 步；完成路径不调用 `stop()`，计划没有说 `terminate(Completed)` 或任务循环在写 `Completed` 后调用前台控制器。第 355 行虽然写「服务在任务终态后由 `TaskForegroundController.stop()` 停止」，但测试表只验证服务启动（第 583 行）和通知栏停止（第 574 行），没有一条「任务正常完成 → 通知消失、服务停止」的 JVM / 仪器 / 设备检查。`TaskEngineCloudTest` 的完成用例没有写假前台控制器或断言它被调用，`TaskForegroundControllerTest` 只测控制器自身。
- 风险：中；如果实现只把 `foreground.stop()` 放在 `stop()`，每个成功完成的任务都会留下 `specialUse` 前台服务和常驻通知；`stopWithTask=false` 会让服务在任务结束后继续存活，用户看到「已完成」但通知不消失。
- 处理：必须改
- 修复：把 `foreground.stop()` 放进 `terminate(state, reason, cause)` 在所有终态（`Completed`、`Stopped`、`Failed`）写完后调用，而不是只在 `stop()` 里；`TaskEngineCloudTest` 的完成 / 停止 / 失败用例都注入假前台控制器并断言 `stop()` 调用次数；加一条仪器或设备检查「跑完本地 WLAN 过程到 `Completed` → 通知被移除、`dumpsys activity services` 不再显示前台服务」，并写明 PR15 的空闲悬浮球模式是对这条默认路径的显式改写。

### 准入重排没有写明 `StopController.clear()`

- 位置：`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「关键实现 / 改 `TaskEngine`」第 470 行、「停止」第 300–312 行；`2026-12-03-pr7-tier1-task-engine-wlan.md` 的「停止」第 240–243 行、「关键实现」`runTask` 第 320 行；当前 `task/StopController.kt` 的 `clear()`
- 问题：PR7 的 `runTask` 在任务被接受后先 `stopController.clear()`，再分配序号和进入 `CheckingDevice`。PR13 为了在分配序号之前判断云端入口，把「加载说法 + 匹配」提前到准入阶段，但没有说 `clear()` 还在哪里。如果实现按新顺序把 `start` 重写成「检查 → 启动服务 → 分配序号」，而漏掉 `clear()`，上一次任务的 `UserStop` 会留在 `StopController` 里，新任务的第一次观察前就会看到旧原因并立即 `Stopped`；任务页显示刚启动就停止。计划没有这条回归测试。
- 风险：中；第一次停止之后的所有新任务都可能无法运行，属于主路径状态残留。
- 处理：建议修
- 修复：在「关键实现」第 470 行明确「准入通过、开始新任务时调用 `stopController.clear()`，位置在分配序号之后、第一次观察之前；准入返回 null 时不分配、不清除上一次终态记录」。`TaskEngineStopTest` 或 `TaskEngineTest` 加「`stop(UserStop)` 进入终态 → 再 `start` 一个本地过程 → 第一次观察正常、终态不是旧的 `UserStop`」。

### `startForegroundService` 的异常没有处理

- 位置：`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「前台服务与通知 / 启动、类型与失败」第 351–354 行；Android 官方「Foreground service launch restrictions」文档
- 问题：计划只写 `startForeground` 抛 `ForegroundServiceStartNotAllowedException`、`SecurityException` 或其他运行时异常时置 `Unavailable`、`stopSelf()`。`Context.startForegroundService` 本身在应用处于后台、没有豁免时也会抛 `ForegroundServiceStartNotAllowedException`（Android 12+），还可能抛 `SecurityException` / `IllegalStateException`；第 1 步直接调用它，没有 try/catch。异常会从 `TaskForegroundController.start()` 传给 `TaskEngine.start`，调用方（任务页或 PR15 悬浮球）可能崩溃，或者控制器已经置 `Starting` 但没有服务写回 `Ready` / `Unavailable`，之后所有 `start` 都卡在这个状态。
- 风险：中；PR15 从别的应用上方启动和仪器测试都可能从后台调用；这不是「`startForeground` 失败」的同一分支。PR17 的 `am start-foreground-service` 不经过这个 `Context.startForegroundService` 调用，不受这一条影响，但服务自身的 `startForeground` 仍要按第 4 步处理。
- 处理：建议修
- 修复：把 `startForegroundService` 和等 `Ready` 的整个 `start()` 包在 try/catch 里，任何异常都置 `Unavailable`、调用 `stopSelf`（如果服务已建立）并返回 false；服务侧仍保留 `startForeground` 的 try/catch。`TaskForegroundControllerTest` 加「`startService` lambda 抛 `ForegroundServiceStartNotAllowedException` / `SecurityException` → 状态 `Unavailable`、返回 false、不卡在 `Starting`」；注明 PR15 的后台启动依赖这条分支。

### 云端入口的设备检查在 PR13 没有可观察对象

- 位置：`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「云端入口」第 379–388 行、「界面」第 423–430 行、「核心验证 / 设备检查 / 云端入口」第 583 行；`2026-12-03-pr14-five-fixed-tasks.md` 的任务页入口第 249 行
- 问题：PR13 明确「不新增用户可见的云端入口」「不新增云端按钮」，云端入口由 PR14 的固定任务按钮提供；但第 583 行的设备检查仍写「密钥未保存 / 无障碍未确认 / 通知权限拒绝 / 通知关闭四种状态各看一次 → 云端入口不出现」。PR13 里根本没有这个入口，检查无论实现是否正确都会通过；`CloudEntryTest` 只覆盖纯函数，`TaskEngine.start` 在 `A11yUnconfirmed` / `NotificationStopUnavailable` 时返回 null、不分配任务、不写终态的实现没有被引擎测试覆盖。PR14 的入口可见性还有自己的检查，PR13 的这条设备检查是空的。
- 风险：中；云端入口的准入条件可能在 PR13 实现错，PR13 仍然全绿，直到 PR14 才发现；或者 PR13 为了通过检查临时加一个不该有的入口。
- 处理：建议修
- 修复：把「云端入口不出现」的设备检查移到 PR14；PR13 保留 `CloudEntryTest` 的组合覆盖，并在 `TaskEngineCloudTest` 加「假 key / a11y / 通知状态 → `start` 返回 null、不分配序号、不写终态、不启动云端循环、不上传」的引擎用例。如果 PR13 确实要验证入口，就在任务页临时只调用 `cloudEntryBlocker` 并显示结果，而不是加一个不交付的云端按钮。

### 首轮 seed 没有明确走 PR12 的 `DeepSeekHistory`

- 位置：`2026-12-03-pr12-deepseek-client.md` 的「首轮历史与系统提示」第 150 行、「与 PR13 的调用契约」第 362 行；`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「首轮与状态」第 223 行、「启动与线程」第 435–440 行
- 问题：PR12 说「PR13 在第一次观察通过安全闸之后调用 `DeepSeekHistory.initialMessages(phrase, screenText)`，把返回的四条消息交给 `complete`」，系统提示只有 `DeepSeekHistory.SYSTEM_PROMPT` 一个来源。PR13 的「首轮与状态」写「生成四条初始消息：system、user、assistant seed、tool seed」，没有提 `DeepSeekHistory`；`AutoDroidApp` 的构造清单也没有 `DeepSeekHistory`（它是 `object`，但 `TaskEngine` 的依赖列表没有它）。计划又没有写「引擎不补系统提示」与 `initialMessages` 的关系，实现者很容易在 `TaskEngine` 里复制一份 system prompt 和 seed。
- 风险：中；system prompt 或 seed 的 `call_seed_screen` / `get_screen` / `"{}"` 出现两份，PR12 和 PR13 的测试各自通过但请求历史不同；`DeepSeekSpikeTest` 验证的是 PR12 的 seed，真实 PR13 请求可能是另一份。
- 处理：建议修
- 修复：在「首轮与状态」明确「`TaskEngine` 调用 `DeepSeekHistory.initialMessages(phrase, screenText)`，不自己拼 system / user / assistant / tool 四条消息」，把 `DeepSeekHistory` 加进 PR13 的依赖表和 `TaskEngine` 的构造参数（或明确 `object` 调用）；`TaskEngineCloudTest` 的「种子」行断言首轮历史逐条等于 `DeepSeekHistory.initialMessages` 的返回值，而不是只断言形状。

### PR6 的 `CommandFailed` 冲突是虚假的

- 位置：`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「错误分类与第一次 / 第二次 / 命令失败的取舍」第 202 行和「风险与决策 / PR6 的 `CommandFailed` 映射和架构冲突」第 617 行；`2026-12-03-pr6-verified-command-executor.md` 的「错误与停止原因」第 398 行
- 问题：PR13 的风险段说「PR6 的表把 `CommandFailed` 写成『工具错误；第二次 `RepeatedFailure`』，和架构冲突；PR13 按架构执行，PR6 实现时若已按工具错误写，需要在 PR13 合并前改映射」。PR6 当前的表实际上写的是 `CommandFailed → CommandFailed（任务失败，不回错误文本）`，已经和架构、PR13 的 `ToolStop` 一致。PR13 基于一个不存在的冲突要求改 PR6，会让实施者误以为 PR6 的映射要改成 `RepeatedFailure`，或者把 PR6 的实现改动到错误方向。
- 风险：低；跨 Plan 的契约判断错误，可能引发不必要的 PR6 改动；不影响 PR13 按现有表实现。
- 处理：建议修
- 修复：删除第 617 行「PR6 的表把……写成……」整段，改成「PR6 的表已经按任务失败处理 `CommandFailed`，PR13 只需把它映射成 `ToolStop.CommandFailed`，不需要改 PR6」。如果 Owner 记得旧版 PR6 曾写成工具错误，就在 PR6 评审里处理，不把假冲突写进 PR13。

### `node_id_expired` 的描述和 `foreground_unavailable` / `foreground_mismatch` 重复

- 位置：`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「错误分类与第一次 / 第二次」第 152–158 行；`2026-12-03-pr6-verified-command-executor.md` 的「错误与停止原因」第 235–239 行
- 问题：`node_id_expired` 行写「执行器返回编号不存在，或前台包读不到 / 不一致」，但下面又有独立的 `foreground_unavailable` 和 `foreground_mismatch` 两行，且 `ToolGatewayTest` 的错误映射要求三种 `ToolErrorKind` 分别得到对应结果。前台包读不到时，模型看到的错误文本到底是 `error:node_id_expired` 还是 `error:foreground_unavailable`？这会影响 `RepeatedFailure` 的 `kind` 键：两种不同错误类别不会累计为同一失败，计划说的「同一失败第二次」在前台读不到和编号不存在之间可能被拆成两条。
- 风险：低；错误文本和失败键的定义有歧义，测试可以按任意一种实现通过，协议的一致性靠实现者猜测。
- 处理：建议修
- 修复：把 `node_id_expired` 行改成只覆盖执行器返回的 `NodeIdExpired`；`foreground_unavailable` 和 `foreground_mismatch` 各自只覆盖自己的执行器结果。三者的 `secondFailureStop` 都保持 `NodeIdExpired`，但错误文本分别是 `error:node_id_expired` / `error:foreground_unavailable` / `error:foreground_mismatch`；在 `ToolGatewayTest` 里明确断言三种文本，不合并。

### PR7 的 `TaskEngineTest` 没有列入需要修改的文件

- 位置：`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「关键实现 / 改 `TaskEngine`」第 470 行、文件结构第 504–511 行、「风险与决策 / PR7 的 `start`」第 614 行；`2026-12-03-pr7-tier1-task-engine-wlan.md` 的测试文件表第 362 行
- 问题：PR13 给 `TaskEngine` 增加 `model`、`toolGateway`、`apiKeyStore`、`a11yConfirmationStore`、`foreground`、`screenText` 等构造依赖，并改变 `start` 的准入顺序；PR7 的 `TaskEngineTest` 用旧的构造参数和「本地任务不经过前台服务」的假设写测试，按新构造函数无法编译。PR13 的文件结构只列 `TaskEngineStopTest.kt` 和 `TaskBudgetTest.kt` 为修改，风险段只说「PR7 的任务页和测试需要相应调整」，没有把 `TaskEngineTest.kt` 列进实施清单，也没有给它准备假前台控制器 / 假模型 / 假网关。
- 风险：中；实现时会出现编译失败或 PR7 的本地回归被删掉；PR13 的「回归」设备检查无法替代 JVM 的状态机回归。
- 处理：建议修
- 修复：把 `task/TaskEngineTest.kt`（以及 `FakeTaskShell.kt` 如果需要）加进修改文件表；在 `TaskEngineTest` 里注入一个总是 `Ready` 的假 `TaskForegroundController`、不发起请求的假 `DeepSeekClient` / 假 `ToolGateway`，保留 PR7 的本地 WLAN 四份合成 dump 用例，并断言本地任务也经过前台服务启动 / 终态停止。`TaskBudgetTest` 保留 PR7 的 27 / 25 断言，新增请求预算和 `reserveTrailingRead` 用例。

### 「重复观察」没有独立的引擎测试

- 位置：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR 13 — 工具网关、云端状态机、通知栏停止」第 1158 行；`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「JVM 测试」第 530–568 行
- 问题：架构 PR13 的验收明确要求「重复观察」，PR13 的测试表只有 `TaskEngineCloudTest` 完成用例里的一个 `get_screen`，没有「连续两次 `get_screen`」「同一屏重复观察」的用例。`get_screen` 分支与动作后复查不同：它不比较结构指纹，每次占一次普通观察和一次请求；如果实现误把 `get_screen` 也送进 `NoScreenChange`，或第二次 `get_screen` 没有替换 store，现有测试不会失败。
- 风险：低；重复观察是架构点名的测试项，缺一条会让 `get_screen` 分支的保护变弱。
- 处理：建议修
- 修复：加 `TaskEngineCloudTest`「重复观察」：模型连续返回两个 `get_screen`，假 shell 给出两份相同 / 不同的合成 dump；断言两次都写 `get_screen` 日志、观察 +2、请求 +2，不因两次屏幕相同触发 `NoScreenChange`，第二次 `store` 是第二份观察，旧编号按 PR4 规则失效。如果设计上要拒绝重复观察，明确写出原因和终态，不要留空。

## 正向亮点

- 工具网关的职责切得干净：`get_screen` 只校验「没有参数」并返回 `ScreenRequested`，dump、安全闸、`ObservationStore.replace`、观察预算和 `get_screen` 日志都留在引擎的 `observe()` 一条路径上；网关不持有预算、不计数失败、不写日志、不改状态、不写终态，`tool` 包不 import `task`，符合 PR5 / PR7 的调用顺序。
- 前台服务的清单和通知形状与架构一致：`specialUse` + `FOREGROUND_SERVICE_SPECIAL_USE` + `POST_NOTIFICATIONS`，`PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 明确声明，`stopWithTask=false`，通知动作是显式的 `PendingIntent.getService`，没有广播、没有导出组件、没有麦克风，服务不持有 shell 或模型客户端。
- 停止路径写成了单次消费和单行终态：`StopController.request` 只成功一次，`shellCloser.close()` 和 `DeepSeekClient.cancel()` 投到专用 `stop` 线程，终态写入幂等，停止后迟到的 dump / 命令 / 模型结果全部丢弃，`UserStop` / `CommandTimeout` / `ModelTransport` 的优先级写清了。
- `screenText` 的隐私边界清楚：只保留编号、布尔字段、text、desc、resource-id，不带 bounds、父编号、password、packageName、checkable、selected；text / desc 的换行替换为空格，不 trim；`done.summary` 只进任务页和以后的 TTS，不进日志和通知。
- 验证条件没有把未测数据写成事实：明确模型往返未测、`startForeground` 未在本机验证、D8 警告是已有警告；JVM 测试用假 `ShellRunner` 和 `FakeHttpTransport`，不访问真实 shell、Keystore 或网络，也不使用本机屏幕文字。
- 范围控制得好：PR13 不实现 PR14 的五条固定任务、PR15 的悬浮球、PR16 的语音 / TTS，也没有第二套无障碍观察路径或自由文本入口；固定任务入口、云端界面留给 PR14，悬浮球和 `EmergencyStop` 留给 PR15。

## 可选改进（非阻塞）

- `TaskForegroundService.onStartCommand` 的返回模式没有写。建议明确返回 `START_NOT_STICKY`（或 `START_REDELIVER_INTENT`）并处理 null `Intent`，避免进程被回收后服务以空意图重启、显示没有任务的常驻通知。
- 渠道写「不显示角标」，但没有写 `setShowBadge(false)`；`IMPORTANCE_LOW` 仍可能显示角标，建议在创建渠道时显式关闭。
- `TaskForegroundController.start()` 用 5 秒等 `Ready`，而系统的 FGS 启动期限也是 5 秒；建议用 4 秒以内的超时，避免控制器的超时和系统的 `ForegroundServiceDidNotStartInTimeException` 撞在同一时刻。
- `TaskActivity` 在 PR13 就请求 `POST_NOTIFICATIONS`，但 PR13 没有云端入口；如果这次请求只为本地任务的停止通知，建议在文案 / 注释里写清；如果只为云端入口，建议移到 PR14 首次显示固定任务前。
- `CloudEntryBlocker.A11yUnconfirmed` 同时表示「未确认」和「确认失败」，PR14 的界面文案需要区分两者；建议在 `CloudEntry` 返回 blocker 时保留 `A11yConfirmationState` 的原值，或加一个只读的 `a11yFailed` 布尔，避免把「确认失败」显示成「还没确认」。
- `TaskGateway` 的 import 白名单第 73 行没有写 `perception.ObservationStore`，但 `ToolGateway.execute(call, store: ObservationStore)` 需要它；补进白名单，避免实现时误以为网关只能读 `ScreenNode`。
- `type_text` 的 `text` 没有长度上限，模型可以一次写入很长的字符串；虽然日志只记 `chars:<n>`，仍建议在网关加一个合理上限（例如 2000 个码点）并返回 `invalid_arguments`，或明确写出「不限制，由执行器 / 输入框自行截断」。
- `launch_app` 和 `press_key` 的动作后复查是立即 dump；`am start -W` 返回后目标应用可能还没完成首帧，2.4–3.5 秒的 dump 通常够，但值得在 PR14 的 T1 设备验证里记录一次「第一次复查是否看到旧界面」，不要在没有数据时加等待。
- `TaskForegroundService` 是否随 `state` 更新通知正文没有写清；建议明确订阅 `TaskEngine.state` 并在 `Stopping` / 终态更新一次，否则通知可能一直显示「请求模型」。
- `TaskEngine.start` 在分配序号之前启动前台服务；如果随后 CAS 失败（已有任务）或准入条件在极小时间窗变化，建议显式停止刚启动的服务，避免留下一个没有任务的 `specialUse` 通知。
- `TaskStateTexts` 在 `ui`，`TaskForegroundService` 在 `task`；如果服务直接 import `ui.TaskStateTexts`，会形成 `task → ui` 的依赖。建议把状态文字映射放到 `task` 可用的位置，或让服务只传状态、由控制器格式化。

## 合并建议

禁止合并

`type_text` 的复查会进入结构指纹比较，成功写入也会被误判 `NoScreenChange`，这是 PR14 T5 主路径的高风险错误；同时 27 / 25 / 25 的算术让 `ActionLimit` / `ObservationLimit` 和对应引擎测试不可达，`get_screen` 空参数和 `RepeatedFailure` 目标键还分别破坏 PR12 契约和第二次停止的承诺。先修这几条，再把前台服务完成路径和 `startForegroundService` 异常补上，才能按本 Plan 实现。
