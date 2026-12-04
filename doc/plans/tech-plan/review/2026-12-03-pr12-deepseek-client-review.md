# PR12 DeepSeek 客户端 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-03-pr12-deepseek-client.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「工具与模型协议」「一次任务的时序 / 云端多步」「任务状态机 / 停止原因」「失败语义」「延迟预算」「API / 接口」「安全与隐私」「可观察性」「待验证」「PR Plan / PR 12」「Key Decisions 6、9、10」；`2026-12-03-pr11-keystore-verified-apps.md`、`2026-12-03-pr13-tool-gateway-cloud-loop.md`、`2026-12-03-pr7-tier1-task-engine-wlan.md`；当前 `task/StopReason.kt`、`log/LogLine.kt`、`AutoDroidApp.kt`、`AndroidManifest.xml`、`app/build.gradle.kts` 及 `app/src/test` 的 JUnit 4 / `org.json` 用法；DeepSeek 官方文档的 Thinking Mode、Tool Calls、Chat Completions API、Error Codes、Models & Pricing
- 日期：2026-12-03
- 本次没有改方案；没有运行 Gradle、测试或设备，也没有使用真实密钥。只做了只读源码 / 文档核对、官方文档核对，以及一次不带密钥的 `POST https://api.deepseek.com/v1/chat/completions` 端点探测（返回 401 而不是 404，只证明路由存在；响应形状和 `reasoning_content` 仍按计划标为待验证）。

## 概览

风险等级：高

方案把 PR12 收在 `model` 包的请求编码、响应解析、`ToolDefinitions` 和 `HttpURLConnection` 传输上，请求的五个顶层键、`deepseek-flash`、`thinking.type=disabled`、`tool_choice=required`、四条首轮消息、`arguments` 原样字符串和 `reasoning_content` 的 null / 空串区分都与架构逐条对得上；官方文档也确认 `deepseek-flash`、`thinking` 开关、`tool_choice` 的 `required`（仅非思考模式）、`stream` 默认 false，`reasoning_content` 只属于思考模式。按原文实现仍有一处高风险的完成门槛矛盾：计划一边说「没有真实密钥时 `DeepSeekSpikeTest` 跳过、其余 JVM 测试全绿」，一边说「spike 是唯一的前置证据，通过前 PR12 不合并」，而「失败判定」没有「spike 未执行」这一条，实施者可以在没有真实请求证据时把 PR12 标成完成。另有 `ToolDefinitions` 与 PR13 网关约束不一致、非 200 状态表缺 402 / 408 / 413 / 422、`HttpTransport` 可见性与公开构造函数冲突、`cancel()` 线程所有权和 PR13 不一致等中低风险问题。改完这些句子后可以按合并 Plan 实现，不必再拆 Coding Plan。

## 问题清单

### spike 未执行也能算完成

- 位置：`doc/plans/tech-plan/2026-12-03-pr12-deepseek-client.md` 的「核心验证 / 条件」第 420 行、「核心验证 / 设备检查」中「构建与单元测试」第 517 行、「核心验证 / 失败判定」第 554 行、「风险与决策 / `deepseek-flash` 和这套开关还没有在本机跑过」第 571 行；`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR 12 — DeepSeek 客户端」第 1152 行和「待验证 / DeepSeek 真实请求 spike」第 1008 行
- 问题：计划的条件行写「没有真实密钥时，`DeepSeekSpikeTest` 被跳过，其余 JVM 测试必须全绿」，设备检查也只要求「除 `DeepSeekSpikeTest` 外全部通过」，失败判定只列「spike 返回 400 却继续实现」，没有列「spike 未执行」。同一份计划的第 571 行却写「spike 是唯一的前置证据；在它通过之前，PR12 不合并」，架构也要求「开始实现前先用真实密钥做一次 spike……结果写进实施记录」。按前一种读法，密钥不可用时 PR12 可以带着一个跳过的测试合并；按后一种读法，PR12 不能合并。计划没有把「spike 未执行」定义成阻塞项，执行记录表也没有成为完成门槛。
- 风险：高；这是完成声明问题。真实密钥下的请求形状（`thinking`、`tool_choice`、`reasoning_content`、`tool_calls` 数量）完全没有证据时，PR12 可能被标成完成，PR13 的云端循环再在这套未验证的协议上开发；如果真实 API 返回 400，问题会被推迟到 PR13 才暴露。
- 处理：必须改
- 修复：把完成条件写死：「没有真实密钥时 `DeepSeekSpikeTest` 可以跳过以保持 CI 绿，但 PR12 不能标记完成或合并；执行记录必须写『spike 未执行』，并交 Owner 决定是否阻塞 PR13。」在「失败判定」增加「spike 未执行或执行记录缺少状态、耗时、`tool_calls` 数量、`arguments` 字符串形状、`reasoning_content` 有无、第二轮状态中的任意一项」。或者由 Owner 明确把 spike 挪到 PR13 并同步架构；不能同时保留「跳过也可以」和「通过才合并」两种口径。

### `get_screen` / `launch_app` 的 schema 与 PR13 网关约束不一致

- 位置：`doc/plans/tech-plan/2026-12-03-pr12-deepseek-client.md` 的「工具定义」表 `get_screen` 第 194 行、`launch_app` 第 198 行、第 173 行「参数校验按同一份 schema 的约束实现」、第 204 行「多给的参数由 PR13 的网关拒绝」；`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「参数校验」表第 122、126 行
- 问题：PR12 的 `launch_app.package` 只写 `{"type":"string"}`，PR13 要求「非空字符串」；PR12 的 `get_screen` 没有 `properties` 也没有 `required`，结构上允许 `argumentsJson` 是空串，而 PR13 要求它「必须是 `{}`」，`JSONObject("")` 会解析失败。计划一边说「参数校验按同一份 schema 的约束实现」，一边说「两边不一致是 PR13 的测试项」，但这两处是网关比 schema 更严，schema 无法表达「空串不接受」和「无参数工具必须写 `{}`」。`get_screen` 是每一轮都可能调用的工具，模型返回 `""` 时会被网关判 `invalid_arguments`，占一次请求；连续发生还会触发 `RepeatedFailure`。
- 风险：中；主路径 `get_screen` 可能被拒，`launch_app` 空包名 schema 允许但网关拒绝，计划声称的「同一份 schema」不成立。
- 处理：必须改
- 修复：给 `launch_app.package` 加 `"minLength": 1`；在 `get_screen` 的 description 或 schema 旁写明「无参数，`arguments` 用 `{}`」，并让 PR13 的网关对 `get_screen` 接受空串 / 只含空白的 `argumentsJson` 并按 `{}` 处理（或在 PR13 的参数校验表里写明这个归一化）。补测试：`ToolDefinitionsTest` 断言 `launch_app.package.minLength=1`；`ToolGatewayTest` 的 `get_screen` 同时喂 `"{}"`、`""` 和空白串；`DeepSeekResponseTest` 保留 `arguments=""` 返回原样字符串的用例。把第 173 行改成「schema 是模型提示；PR13 网关另有非空、`{}` 和字段白名单的运行时约束」。

### 非 200 状态表缺 402 / 408 / 413 / 422 和兜底

- 位置：`doc/plans/tech-plan/2026-12-03-pr12-deepseek-client.md` 的「错误映射与不重试」表第 347 行、「实施前 spike / 停止条件」第 462 行
- 问题：DeepSeek 官方 Error Codes 同时列出 400 Invalid Format 和 422 Invalid Parameters；计划的非 200 行只列 401、403、404、409、429、5xx，没有 402、408、413、422，也没有「其他所有非 200」的兜底。按这张表实现，422（参数不合法）会落到未定义分支或 `ModelTransport`，而架构的 `ModelRejected` 描述是「工具参数、消息历史或模型名不合法都归这条」。计划虽然跟随架构「只把 400 单列」，但没有把 422 的处理写成明确决定，实施者可能自行把 422 归到 `ModelRejected`，与架构不一致。
- 风险：中；错误语义和终态原因会随实现者变化，参数错误可能被报成传输失败；不重试本身不受影响。
- 处理：建议修
- 修复：在表里加一行「其他所有非 200（含 402、408、413、422）→ `ModelTransport`」，并写明「422 是 DeepSeek 的 Invalid Parameters，但架构只把 400 归 `ModelRejected`，本 PR 按架构不扩展；若 Owner 要把 422 并入 `ModelRejected`，先改架构」。在 `DeepSeekClientTest` 的「其他状态」里加 422，断言 `ModelTransport` 且 `execute` 一次。

### `HttpTransport` 的可见性与公开构造函数冲突

- 位置：`doc/plans/tech-plan/2026-12-03-pr12-deepseek-client.md` 的「包与文件」第 89 行、「传输、超时与取消」第 284–296 行
- 问题：计划说「对外只暴露 `DeepSeekClient`、`DeepSeekHistory`、`ChatMessage`、`ToolCall`、`ModelException`」，但 `DeepSeekClient` 的公开构造函数有 `newTransport: () -> HttpTransport`，`HttpTransport.execute` 又接收 `HttpRequest`、返回 `HttpResponse`。Kotlin 要求这些类型至少和公开构造函数一样可见；如果按第 89 行把 `HttpTransport` / `HttpRequest` / `HttpResponse` 做成 `internal`，`DeepSeekClient` 的公开构造函数会编译失败；如果做成 `public`，第 89 行的「只暴露」清单就不对。PR13 生产代码只用默认构造，但它的 JVM 测试要用 `FakeHttpTransport` 注入，可见性决定会直接影响 PR13 的测试写法。
- 风险：中；实现时出现编译错误或无意扩大公开 API；PR13 的 `FakeHttpTransport` 可能与 PR12 的可见性不一致。
- 处理：建议修
- 修复：把可见性写清：二选一。方案 A：`HttpRequest`、`HttpResponse`、`HttpTransport` 都 `public`，第 89 行的清单补上它们；方案 B：`DeepSeekClient` 只保留 `loadApiKey` 的公开构造函数，把 `newTransport` / `ioDispatcher` 的测试注入放到 `internal` 次构造函数，`HttpTransport` 等保持 `internal`，并写明同模块测试可用。PR13 的 `FakeHttpTransport` 按同一可见性复用，不另写第二份。

### 失败路径的密钥清零和异常 message 没有单测

- 位置：`doc/plans/tech-plan/2026-12-03-pr12-deepseek-client.md` 的「JVM 测试」中 `DeepSeekClientTest` 密钥第 493 行、400 第 496 行、「失败判定」第 554 行
- 问题：现有密钥用例只写「密钥数组在 `complete` 后检查」，没有指定 400 / 传输异常 / 200 坏响应路径；这些失败路径同样会构造 `Bearer` 头，也必须在 `finally` 里清零，计划没有在这些路径断言。失败判定把「密钥出现在异常 message」列为失败，但没有用例让假传输抛出带测试密钥的 `IOException`，再断言 `ModelException.message` 不含密钥。实现如果只在成功分支清零，或在 `IOException` 上保留 cause，现有测试会全绿。
- 风险：中；密钥数组在失败路径可能残留，异常 message 可能带出密钥；这是计划自己写的安全不变量，没有可执行检查。
- 处理：建议修
- 修复：加两条 `DeepSeekClientTest`：假传输返回 400（以及抛 `IOException`）时，`loadApiKey` 返回的数组在 `complete` 结束后全部为零；假传输抛 `IOException("...<测试密钥>...")` 时，`ModelException.message` 不含测试密钥。`loadApiKey` 返回密钥但 `newTransport` 抛异常也补一条同样的清零断言。

### 响应解析测试没有覆盖全部缺失 / 类型错误形状

- 位置：`doc/plans/tech-plan/2026-12-03-pr12-deepseek-client.md` 的「响应解析」表第 253–258 行、「JVM 测试」中 `DeepSeekResponseTest` 的 0 个和 2 个第 488 行、坏响应第 491 行
- 问题：解析表要求 `choices` 必须是数组、`message` 必须是对象、`tool_calls` 缺失或 null 都算 0 个；坏响应用例覆盖了 `choices` 为空 / 两条、`message` 缺失、`tool_calls` 不是数组，但没有覆盖 `choices` 缺失或不是数组、`message` 是 null / 数组 / 字符串、`tool_calls` 为 JSON null。一个把 `choices` 当对象读、把 `message` 当数组读、或把 `tool_calls: null` 当解析失败的实现，可以躲过现在的测试。
- 风险：低到中；响应形状覆盖不全，坏 200 可能崩溃或被归错原因；这是任务里点名要求覆盖的 `missing choices/message/tool_calls`。
- 处理：建议修
- 修复：在坏响应行补 `choices` 缺失、`choices` 为对象 / 字符串、`message` 为 null / 数组 / 字符串、`tool_calls` 为 null、`tool_calls[i]` 不是对象、`type` 缺失或不是 `function`、`id` / `function.name` 不是字符串、`arguments` 为 null / 数字；统一断言 `ModelTransport`。`tool_calls: null` 单独断言返回 0 个调用，不是异常。

### `cancel()` 的线程所有权与 PR13 的 `stop` 单线程不一致

- 位置：`doc/plans/tech-plan/2026-12-03-pr12-deepseek-client.md` 的「传输、超时与取消」第 317、323 行、「风险与决策 / `cancel()` 直接 `disconnect()`」第 565 行；`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「停止」第 302 行、「风险与决策 / 停止时 `cancel()` 的线程」第 629 行
- 问题：PR12 说 `cancel()`「可以从主线程调用」，并让 PR13 的设备停止测试「记录主线程返回时间；如果这个调用在本机阻塞，再把 `disconnect()` 投到 PR7 的 `stop` 单线程」。PR13 已经写明它把 `Shell.close()` 和 `DeepSeekClient.cancel()` 都投到专用的 `stop` 单线程，主线程不直接调用。两边对「谁保证主线程不阻塞」和「是否需要把 `disconnect()` 再投一次」说法不一致；PR12 的这句话会让实现者以为 `cancel()` 必须主线程安全，也会让 PR13 的测试作者按错误路径写断言。
- 风险：低；不影响功能，但跨 Plan 的线程所有权是一方定义、另一方已经做了另一种实现；设备停止测试可能测不到真实路径。
- 处理：建议修
- 修复：按 PR13 的实际路径改写：`cancel()` 可能短暂阻塞在 `disconnect()`；PR13 在 `stop` 单线程调用，主线程不直接调用。设备测试断言主线程立即返回、任务在停止预算内进入终态；如果 `disconnect()` 阻塞，已有线程隔离，不改接口。删掉「如果本机阻塞再投到 `stop` 单线程」这句，或注明 PR13 已经这样做。

### `ToolDefinitionsTest` 没有断言每个工具的 `required` 数组

- 位置：`doc/plans/tech-plan/2026-12-03-pr12-deepseek-client.md` 的「工具定义」表第 192–201 行、「JVM 测试」中 `ToolDefinitionsTest` schema 第 480 行
- 问题：测试只检查了 `tap_node` / `type_text` 的 `id`、`press_key` 的 `enum`、`set_brightness` 的范围、`set_volume` 没有上下限、`done.summary` 可选，没有逐个断言 `tap_node`、`type_text`、`press_key`、`launch_app`、`set_brightness`、`set_volume` 的 `required` 数组，也没有断言 `get_screen` 没有必填字段、`done` 的 `required` 为空。`launch_app` 漏掉 `package`、`press_key` 漏掉 `key`、`set_brightness` / `set_volume` 漏掉 `value` 这类错误会通过测试，而 schema 是 PR13 网关校验的单一来源。
- 风险：低；schema 回归会让模型少给或多给参数，网关报 `invalid_arguments`，多占一次请求。
- 处理：建议修
- 修复：按第 192–201 行的表逐行断言 `required` 的精确值：`get_screen`、`done` 为空；`tap_node` 为 `["id"]`；`type_text` 为 `["id","text"]`；`press_key` 为 `["key"]`；`launch_app` 为 `["package"]`；`set_brightness`、`set_volume` 为 `["value"]`。同时断言 `launch_app.package.minLength=1`（若接受上一条修复）和 `get_screen.parameters.properties` 为空。

### spike 的往返耗时单位写错

- 位置：`doc/plans/tech-plan/2026-12-03-pr12-deepseek-client.md` 的「核心验证 / 实施前 spike」记录表第 451 行
- 问题：`curl -w '%{time_total}'` 输出的是秒，不是毫秒；表里写「`curl -w` 的第二个数，毫秒」。执行记录如果原样抄这个数，会差 1000 倍。另外 `--max-time 75` 是总上限，不是 60 秒读超时，spike 不能证明客户端 `setReadTimeout(60_000)` 的行为。
- 风险：低；只影响 spike 记录和超时验证口径，不影响客户端代码。
- 处理：建议修
- 修复：把记录项改成「`time_total`，单位秒；记录时 ×1000 写成毫秒，或直接写秒」，并注明「spike 的 `--max-time 75` 只是连接 15 秒 + 读 60 秒的总上限，不替代 60 秒读超时；超时由 `HttpURLConnection.setReadTimeout` 承担，JVM 测试只断言常量」。

## 正向亮点

- 请求形状与架构逐字对齐：只有 `model`、`thinking`、`tool_choice`、`messages`、`tools` 五个顶层键，`deepseek-flash`、`{"type":"disabled"}`、`required` 三个值写死；首轮四条消息的角色、`call_seed_screen`、`get_screen` / `"{}"`、`tool_call_id` 和系统提示都能在架构的请求示例里找到同一份文本。
- 响应解析的「恰好一个」边界写得清楚：0 个和 2 个都原样返回给调用方，由 PR13 停 `ToolCallCount`；2 个里有一个缺 `function.name` 或 `arguments` 不是字符串时归 `ModelTransport`，不是 `ToolCallCount`；`arguments` 始终是字符串，不替网关解析。这个区分和架构的 `ModelTransport`、「工具与模型协议」的「不执行、不再请求」一致。
- `reasoning_content` 的 null / 空串 / 缺失三种状态分开处理，序列化只在非 null 时写出，不本地补 `null`；这和架构 R9 及「返回了就带回，没有就省略」的要求一致，也给 PR13 原样接回历史留下了正确接口。
- 安全边界收得干净：密钥只从 `ApiKeyStore.load()` 取 `ByteArray?`，构造 `Bearer` 头后在 `finally` 清零；不进 URL、body、日志、异常 message；请求不带截图、不带 `openai-client`；清单只加 `INTERNET`；`instanceFollowRedirects=false`，3xx 不把 `Authorization` 带到别的主机；`allowBackup=false` 不变。
- 传输和取消的边界可测试：`HttpTransport` + `HttpURLConnectionTransport`，`execute` 阻塞、在 `ioDispatcher` 上调用，15 / 60 秒常量，取消标志 + `disconnect()` + 读后二次检查，`ActiveRequest` 只属于本次请求；JVM 测试用假传输 / 假连接 / 锁存器，不访问真实网络，也不新增 `kotlinx-coroutines-test`。
- 范围控制得好：PR12 不建 `AutoDroidApp` 实例、不做 UI、不做工具网关、不写 `TaskState` / `RequestLimit` / 日志；`ToolDefinitions` 作为 schema 的单一来源交给 PR13；`ChatMessage` / `ToolCall` 的落点、`StopReason` 的两个新成员和 PR7 / PR11 / PR13 的接口都对得上。
- spike 过程写得可执行：密钥只从环境变量读，600 权限的临时 curl 配置，不把密钥放进命令行，不记录响应原文；记录 HTTP 状态、耗时、`tool_calls` 数量、`arguments` 形状、`reasoning_content` 有无和第二轮状态；400 停止并交 Owner，不擅自换模型名、删 `thinking`、删 `tools` 或换端点。

## 可选改进（非阻塞）

- `model` 包的 import 白名单第 54 行只写 `task.StopReason`、`java.net` / `java.io`、`org.json` 和协程调度器；第 316 行用了 `AtomicBoolean` / `AtomicReference`，属于 `java.util.concurrent.atomic`。把这包加进白名单，或改用 `@Volatile` + 同步块。
- 架构 PR12 说明写「响应不是恰好一个工具调用时返回 `ToolCallCount`」，API 段写「返回给编排器去停」；PR12 和 PR13 都按后者分工。建议把架构 PR12 那句改成「交给编排器停 `ToolCallCount`」，避免下一个 PR 误以为客户端要抛这个原因。
- 架构 API 段说 `ChatMessage` / `ToolCall` 的最小定义在 PR7 / PR13，PR12 的计划把定义放在 PR12，PR13 已按 PR12 复用。建议在架构 API 段同步类型落点，或注明 PR12 先行定义。
- 显式补一句「`complete(history)` 只服务任务循环，不是自由对话接口；`done.summary` 只由 PR13 用于任务页和 TTS，PR12 不写日志、不朗读」。PR12 没有 UI，风险低，但架构 PR12 明确写了「不在任务页暴露自由对话」。
- 说明 `FakeHttpTransport` 的可见性和复用方式：PR13 的 JVM 测试第 530 行会用到它，若 PR12 的测试类不是 `public` / `internal`，PR13 可能只好复制一份。建议在 PR12 的测试文件表里写清「同模块测试可复用」。
- `aapt2 dump permissions` 和 `apkanalyzer manifest print` 是裸命令；开发机的 PATH 不一定有它们。建议写成 `$ANDROID_HOME/build-tools/<ver>/aapt2`、`$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer`，或改用 Gradle 任务。
- 60 秒按每次读计算、没有总时限，是计划自己写清的解释；架构的「60 秒是失败阈值：到点按 `ModelTransport` 停止」如果被理解为总时限，两者会有偏差。建议在计划里标成「待 Owner 确认」，或加一个总 deadline（例如 `connect + read` 的 75 秒上限），再决定是否保留 per-read 语义。
- `DeepSeekSpikeTest` 只以 `DEEPSEEK_API_KEY` 是否存在作为 opt-in；开发机如果为其它目的设置了这个变量，普通 `testDebugUnitTest` 会真的发请求。建议加一个显式 Gradle 属性 / 系统属性（例如 `-PdeepseekSpike`）或单独 task，避免误跑。
- `HttpResponse.body` 没有大小上限；虽然对端是 DeepSeek，HTTPS 也挡住了中间人，仍可以给 200 响应加一个便宜的上限（例如 1 MiB），超过按 `ModelTransport`，避免异常大响应把进程内存打满。
- `DeepSeekResponse` 的 `tool_calls: null`、`choices` 缺失 / 不是数组、`message` 不是对象这几条只在解析表里写了，测试表可以补上（见问题清单第 6 条）。

## 合并建议

禁止合并

问题清单第 1 条是高风险的完成门槛矛盾：计划允许在没有真实密钥、spike 被跳过时把其余测试全绿当成完成，同时又写「spike 是唯一的前置证据，通过前不合并」；这会让 PR12 在没有真实 API 证据时被标成完成，PR13 再在未验证的协议上开发。修掉这一条并把第 2 条 `get_screen` / `launch_app` 的 schema 与 PR13 网关对齐后，其余建议修可以按本 Plan 实现。
