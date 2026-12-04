# AutoDroid 文本目标解析 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 10 — 文本目标解析」，以及正文的「工具与模型协议」（`type_text`）「屏幕模型」「首次使用检查」「失败语义」（`InputChannelUnavailable`）「API / 接口」（`ScreenNode`、`Observation`、`ObservationStore`）、Key Decisions 4、22；`ScreenNode`、`Bounds`、`ObservationStore` 以 `doc/plans/tech-plan/2026-12-03-pr4-dump-perception.md` 为准，`ExecResult`、`ExecError` 以 `2026-12-03-pr6-verified-command-executor.md` 为准，`TextInputService`、`AccessibilityTextInput` 以 `2026-12-03-pr8-accessibility-confirmation.md` 为准，PR9 的边界以 `2026-12-03-pr9-accessibility-observation-deferred.md` 为准；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 到 PR3 已经在 `com.autodroid.assistant` 里落地：进程内唯一的 `RootShell`、`DeviceProbe` 的 root 与 SELinux 检查、六字段本机日志、`StopController` 的停止标志和删除本机数据。PR4 到 PR9 目前只有 Tech Plan，代码还没进仓库。当前 `exec` 包只有 `RootShell`、`ShellRunner`、`ShellResult`；`task/StopReason.kt` 只有 `UserStop`；`ui` 只有主界面、设置和日志三个页面，没有任务页，也没有文本输入入口。

架构把 `type_text` 定成「编号和字符串」：编号来自当前观察，且该节点 `editable` 为真；执行器按该节点的 resource-id、bounds 和 text 在无障碍树里找回同一个节点，做 `ACTION_SET_TEXT`；找不到就停止 `InputChannelUnavailable`；空字符串表示清空；不按焦点猜另一个框，不走 `input text`。PR6 只做 root 命令、按键、点击、启动、亮度和音量，把 `type_text` 留给 PR10；PR8 提供 `TextInputService` 和最小写入接口 `AccessibilityTextInput`，但不做目标映射，也不生产 `InputChannelUnavailable`。PR10 补执行侧：目标映射、写入、读回、错误和停止原因。PR10 不建工具网关、任务入口、模型客户端，也不做无障碍观察或点击。

2026-12-02 在本机和目标设备上核对到：

- Pixel 8（shiba），系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`；root 域 `u:r:magisk:s0`。
- PR8 的三项预验证通过：本应用的标准 `EditText` 和系统设置搜索框都能被 `ACTION_SET_TEXT` 写入，写入的是中文。
- 架构 PR10 条目已记录：`type_text` 对非焦点但 `editable` 的节点也能写入。本条是 PR10 的主要设备前提，本 Plan 仍要在设备测试里复核。
- 前两档的观察来源只有 dump；无障碍快照仍是 PR9 的延后项。PR10 只在执行时读一次活动窗口的节点树来找目标，不生成 `Observation`，也不依赖 PR9。

## 核心目标

1. 建立 `type_text` 的执行侧：调用方传入 `expectedObservationId`，执行器先与 `ObservationStore.currentObservationId()` 比较；一致时从当前观察里取出一个 `editable` 节点，按 resource-id、bounds 和 text 在活动窗口的无障碍树里找回同一个节点，且只有一个候选，调用 `AccessibilityTextInput.setText` 做 `ACTION_SET_TEXT`；空字符串清空。成功以 `performAction` 返回 true 且刷新后读回文本逐字相等为准。不请求焦点，不主动显示输入法，不点击，不走 `input text`。
2. 固定失败语义：服务未连接、没有活动窗口、找不到唯一目标、`performAction` 返回 false、节点刷新失败都返回 `ExecError.InputChannelUnavailable`，并在 `task/StopReason.kt` 加入 `InputChannelUnavailable(false)`；不可编辑、bounds 为空、读回不一致分别返回执行器错误，不混成同一条停止原因。

## 核心设计

### 范围与依赖

| 本 PR 做 | 本 PR 不做 |
| --- | --- |
| `type_text` 的目标映射、写入、读回和执行器 | 工具网关、`ToolGateway`、模型参数解析、任务入口 |
| `ExecError` 的文本写入错误、`StopReason.InputChannelUnavailable` | 无障碍点击、`ACTION_CLICK`、手势、按键注入、`press_key(enter)` |
| JVM 映射测试、执行器测试、设备写入测试 | 无障碍观察、快照、`getWindows()`、完整树标志、`Observation` |
| 与 PR4 的 `ScreenNode`、PR6 的 `ExecResult`、PR8 的 `AccessibilityTextInput` 对接 | dump、`input text`、`screencap`、`settings`、`am` 等 shell 命令 |
| 在现有枚举上追加成员 | 权限、清单组件、运行时依赖、界面、前台服务、PR9 依赖 |

依赖关系：

| 依赖 | 用途 | 状态 |
| --- | --- | --- |
| PR4 | `ScreenNode`、`Bounds`、`Observation`、`ObservationStore`（含 `currentObservationId()`） | 只有 Tech Plan，必须先实现 |
| PR6 | `ExecResult`、`ExecError`、`CommandExecutor` 的写法 | 只有 Tech Plan |
| PR8 | `TextInputService`、`AccessibilityTextInput`、`flagReportViewIds` | 只有 Tech Plan，必须先实现 |
| PR9 | 无 | 不依赖；PR9 延后，PR10 不读快照 |

PR10 的直接依赖是 PR4、PR6、PR8；按架构的 PR 顺序，PR7 在 PR8 之前落地。PR10 不调用 PR7 的 `TaskEngine`，也不增加任务入口。若 PR7 已经先合并，`StopReason` 里已有它的成员，PR10 只在末尾追加自己的成员，不重排；若 PR7 尚未合并，PR10 只加 `UserStop` 之后的 `InputChannelUnavailable`，PR7 合并时保留已有顺序。

### 目标映射

一次 `type_text` 的目标来自当前 `ObservationStore` 里的节点。映射只用三个匹配字段，加一个可编辑前提：

| 字段 | 规则 | 为 null 或空时 |
| --- | --- | --- |
| `resourceId` | 有值时按原始字符串精确相等，区分大小写；有值时是必需条件，不退回 bounds + text | 观察里为 null 或空串时不要求 id，改用 bounds + text |
| `bounds` | 四个边 `left`、`top`、`right`、`bottom` 全部精确相等；不设容差 | `bounds.isEmpty` 在进入无障碍之前就返回 `ExecError.EmptyBounds` |
| `text` | 非空时按原始字符串精确相等，区分大小写，不 trim；null 和空串视为同一个空文本 | null 按空串处理；候选的 null 和空串也按空串处理 |
| `editable` | 观察节点必须为真；候选节点也必须为真 | 不适用 |

精确相等的原因是 dump 和无障碍树读取的是同一套 `AccessibilityNodeInfo` 数据：`uiautomator dump` 的 resource-id、bounds 和 text 来自它，`AccessibilityTextInput.rootInActiveWindow()` 也来自它。同一个节点在没有布局变化时，这三项应当逐字、逐像素一致；不一致就说明界面已经变了，写入不安全。

映射顺序固定：

1. 先比较 `ObservationStore.currentObservationId()` 与 `expectedObservationId`；不一致返回 `ExecError.NodeIdExpired`，不解析节点、不读无障碍树。一致时用 `ObservationStore.node(nodeId)` 取当前观察里的节点；取不到同样返回 `NodeIdExpired`。
2. 观察节点 `editable` 为假，返回 `ExecError.TargetNotEditable`；`bounds.isEmpty` 为真，返回 `ExecError.EmptyBounds`。
3. 在 `Dispatchers.Main.immediate` 的主线程段确认服务已连接，再取 `rootInActiveWindow()`；服务未连接或根节点为空，返回 `ExecError.InputChannelUnavailable`。
4. 从根节点按前序遍历收集所有节点，包含不可编辑节点；不调用 `getWindows()`，不按可见性或窗口过滤。
5. 只保留 `editable` 为真的候选。
6. 观察节点的 `resourceId` 非空时，候选的 `resourceId` 必须逐字相等；观察节点没有 id 时跳过这一条。
7. 候选的 `bounds` 必须与观察节点四边完全相等。
8. 候选的 `text` 与观察节点的 `text` 按上面的空文本规则相等。
9. 过滤后恰好剩一个候选，才是找到目标；零个是 `NotFound`，多于一个是 `Ambiguous`，两者都返回 `ExecError.InputChannelUnavailable`。

`Ambiguous` 不按 `focused`、遍历顺序、类名或包名挑一个。观察里同时有多个节点在三个匹配字段上完全一致时，无法证明哪个是原来那个；按焦点或先后顺序挑就是猜另一个框，违反「不按焦点猜」。`packageName`、`class`、`contentDescription`、`parentId` 都不参与匹配。

旧观察和当前屏幕：

- `ObservationStore` 是编号和代次的唯一来源。`currentObservationId()` 返回当前观察的 id；与 `expectedObservationId` 不一致时，执行器先返回 `NodeIdExpired`，不解析节点、不读无障碍树。这是 PR13 的「第一次回错误文本、第二次停止」路径，不是 `InputChannelUnavailable`。
- 编号只在同一代观察里有效。执行器不假设编号递增，也不跨观察复用；代次不同就是过期，即使新观察里恰好有相同 `nodeId`。PR4 的 `ObservationStore` 提供 `currentObservationId()`；PR10 只读，不写 store。
- 观察是当前的，但屏幕已经变化（例如使用者在观察和执行之间滚动或切页）时，三个匹配字段对不上，执行器返回 `InputChannelUnavailable`。PR10 不重新 dump、不刷新观察、不重试第二次匹配。让模型重新观察是上层的职责。

### 写入与成功判定

`TypeTextExecutor` 只调用 PR8 的接口：

```kotlin
interface AccessibilityTextInput {
    fun isConnected(): Boolean
    fun rootInActiveWindow(): AccessibilityNodeInfo?
    fun setText(node: AccessibilityNodeInfo, text: String): Boolean
}
```

`setText` 内部按 PR8 的约定构造 `ACTION_SET_TEXT`：

```kotlin
val arguments = Bundle().apply {
    putCharSequence(
        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
        text,
    )
}
node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
```

- `text` 是 `String`，空串也作为空 `CharSequence` 放进 bundle；不传 null，不改用按键清空，不调用 `ACTION_FOCUS`、`ACTION_CLICK`、`ACTION_PASTE`。
- 执行器把映射得到的那个节点原样交给 `setText`，不重新查找一次，也不缓存到下一次调用。
- 写入前不请求焦点，不显示或隐藏输入法，不发送按键。输入框有没有焦点都可以写；2026-12-02 的预验证已经覆盖非焦点节点，PR10 的设备测试再覆盖一次。
- 空串表示清空。字段里已经有文字时，仍然走同一条 `ACTION_SET_TEXT`，不先全选、不先删除、不发退格键；字段本来就是空的时候也照常执行并读回，不把它当成无需执行的成功。

成功判定分三步：

| 步骤 | 检查 | 不满足时 |
| --- | --- | --- |
| 1 | `AccessibilityTextInput.setText(node, text)` 返回 true | `ExecError.InputChannelUnavailable` |
| 2 | `node.refresh()` 返回 true，节点仍在树里 | `ExecError.InputChannelUnavailable` |
| 3 | 刷新后的 `node.text`（getter 每次读取 `AccessibilityNodeInfo.getText()`）与请求的 `text` 按空文本规则逐字相等 | `ExecError.TextWriteMismatch` |

选择「action true + 读回相等」而不是只看 action 返回值，原因是 `performAction` 返回 true 只表示动作被接受，不保证输入过滤器、自动格式化或自定义编辑器留下了完整文本；而结构指纹不比较 text，动作后的观察无法发现文本没写对。读回是这一步唯一直接的文本结果验证。读回只做一次，不轮询、不等待、不重试。

`node.refresh()` 失败按 `InputChannelUnavailable` 处理：节点可能已经被页面替换，无法证明写入的是原来那个框。刷新成功但文本不一致按 `TextWriteMismatch` 处理：动作确实发生了，只是结果不同，这更像参数或输入过滤器问题，不是通道不可用。

动作完成后的复查契约：PR10 只返回 `Success(Unit)`；PR13 把 `type_text` 记为 `ToolOutcome.ActionCompleted(changesScreen = true, compareFingerprint = false)`。动作后仍做一次复查观察并计入观察预算，但不比较结构指纹、绝不产生 `NoScreenChange`；无论是否比较，都用新观察替换 `ObservationStore`，旧编号作废，下一轮 tool 消息使用新的 `screenText`。这样只改文字、结构指纹不变时不会误停，紧接着对同一输入框再写新文本也能拿到新观察。

### 线程与生命周期

- `TypeTextExecutor` 是进程内无状态对象，只持有 `TextInputSession` 和主线程调度器；不持有 Activity、Context、shell 或任务状态。
- `typeText` 只允许在持有 `ObservationStore` 的同一 `task` 调度器上调用，和 PR6 的 `tapNode` 一致。执行器先在调用线程上读 `currentObservationId()` 和 `store.node`，再把「连接、取根、遍历、映射、写入、刷新、读回」整段放进 `withContext(mainDispatcher)`。`AccessibilityTextInput` 和 `AccessibilityNodeInfo` 只在主线程使用；不在主线程调用 `typeText`，也不在主线程读 store。
- 主线程段只读活动窗口，不调用 shell、不做文件 IO、不发网络、不等待；节点量级参考 PR9 的 109 个设置首页节点，遍历在毫秒级。
- 服务可能在 `isConnected()` 之后、`setText` 之前断开。`setText` 返回 false 就按 `InputChannelUnavailable` 处理，不重试。
- 协程取消在 `withContext` 入口生效，主线程段开始前再 `ensureActive()` 一次。`performAction` 是同步调用，取消恰好发生在写入过程中时，写入可能已经发生；执行器不为此做补偿，也不把 `CancellationException` 转成 `InputChannelUnavailable`，取消原样抛出。
- 节点只在这一次调用里使用，返回后不保留引用，不缓存节点树，不跨调用复用 `AccessibilityNodeInfo`。SDK 37 上 `recycle()` 已废弃，代码不调用它。

### 错误与停止原因

`exec` 继续不 import `task`。执行器返回 PR6 的 `ExecResult` 和 `ExecError`，停止原因的映射由有任务上下文的上层做。PR10 在 `exec/CommandExecutor.kt` 的 `ExecError` 里追加三个成员：`TargetNotEditable`、`InputChannelUnavailable`、`TextWriteMismatch`；复用已有的 `NodeIdExpired` 和 `EmptyBounds`。`TargetNotEditable` 与 PR6 的 `TargetNotClickable` 同层，表示目标节点本身不符合工具要求；不复用 `InvalidArgument`，因为后者表示参数格式错误。

| 情况 | 执行器返回 | 上层终态 |
| --- | --- | --- |
| 编号在当前观察里不存在 | `NodeIdExpired` | 按现有 `NodeIdExpired` 规则：第一次回错误文本，第二次停止 |
| 观察节点不可编辑 | `TargetNotEditable` | 工具错误；第一次回错误文本，第二次 `RepeatedFailure` |
| 观察节点 bounds 为空 | `EmptyBounds` | 工具错误；第一次回错误文本，第二次 `RepeatedFailure` |
| 服务未连接 | `InputChannelUnavailable` | 立即停止，原因 `InputChannelUnavailable` |
| 没有活动窗口 | `InputChannelUnavailable` | 立即停止，原因 `InputChannelUnavailable` |
| 无障碍调用抛 `RemoteException` / `IllegalStateException` / `SecurityException` | `InputChannelUnavailable` | 立即停止，原因 `InputChannelUnavailable` |
| 三个匹配字段找不到候选 | `InputChannelUnavailable` | 立即停止，原因 `InputChannelUnavailable` |
| 多个候选同样匹配 | `InputChannelUnavailable` | 立即停止，原因 `InputChannelUnavailable` |
| `performAction` 返回 false | `InputChannelUnavailable` | 立即停止，原因 `InputChannelUnavailable` |
| `node.refresh()` 返回 false | `InputChannelUnavailable` | 立即停止，原因 `InputChannelUnavailable` |
| 刷新后文本不一致 | `TextWriteMismatch` | 工具错误；第一次回错误文本，第二次 `RepeatedFailure` |
| 写入和读回都成功 | `Success(Unit)` | 无停止原因 |

分层和停止原因：

```kotlin
enum class StopReason(val isFailure: Boolean) {
    UserStop(false),
    // PR5、PR6、PR7 已有的成员保持原顺序
    InputChannelUnavailable(false),
}
```

- `InputChannelUnavailable` 按架构「停止原因」表是停止，`isFailure = false`；日志行由现有 `LogLine` 写成 `stop:InputChannelUnavailable`，不新写日志格式。
- 架构的触发条件是「需要写入文字，但无障碍不可用，或按观察里的 resource-id、bounds、text 找不到同一个可编辑节点」。服务断开、没有活动窗口、找不到、多个候选、动作被拒绝都属于「通道不可用或找不回同一个节点」；不可编辑、bounds 为空、读回不一致不属于这一条，因此是执行器错误，不是新的停止原因。
- 只把无障碍调用抛出的 `RemoteException`、`IllegalStateException`、`SecurityException`、`isConnected()` 为假和 `root()` 为 null 映射成 `InputChannelUnavailable`。`resolveTextTarget` 的 `IndexOutOfBoundsException`、`TextInputNode` 的 `NullPointerException`、`getChild` 相关异常都属于执行器自身逻辑错误，不捕获，交给 PR3 的未捕获异常处理写 `fail:Uncaught`。
- PR10 只加枚举成员和执行器错误，不建 `ToolGateway`，也不改 `TaskEngine`。第一个有任务上下文的调用方是 PR13 的 `ToolGateway`，它把 `ExecError.InputChannelUnavailable` 一对一映射成 `StopReason.InputChannelUnavailable` 并立即停止。PR10 的验收覆盖执行器结果和枚举；端到端的停止日志行在 PR13 的验收里出现。这是 PR6「`exec` 不 import `task`」边界的直接结果；如果要求 PR10 内就能看到停止行，需要同时引入最小网关，超出本 PR。
- `TargetNotEditable`、`EmptyBounds`、`TextWriteMismatch` 都按工具错误回给模型一次，同一失败第二次由 PR13 按 `RepeatedFailure` 停止。PR10 不实现第一次 / 第二次计数。

### 边界

- 不做无障碍观察：不生成 `Observation`，不调用 `getWindows()`，不加 `flagIncludeNotImportantViews` 或 `flagRetrieveInteractiveWindows`，不把这次读取的树交给安全闸、模型或日志。PR10 的读取只用于找当前这一个目标。
- 不做无障碍点击：不调用 `ACTION_CLICK`、`ACTION_FOCUS`、`ACTION_PASTE`、`performGlobalAction`，不做手势、滚动、按键或触摸探索。`tap_node` 的 bounds 中心和可点击祖先已经在 PR6 / PR7，PR10 不重复。
- 不做提交：不自动发送 Enter，不点搜索图标，不调用 `press_key`。提交是模型另一次 `press_key(enter)`，走 PR6 的 root 按键通路。
- 不走文本注入命令：不执行 `input text`、`am`、`settings`、`uiautomator dump`、`screencap`，不调用 `ShellRunner`。`TypeTextExecutor` 没有 shell 依赖。
- 不依赖 PR9：PR9 延后或取消都不影响 PR10；PR10 的目标映射只读当前观察和当前活动窗口。PR9 以后引入快照也只改变 `ScreenNode` 的来源，不改变三个匹配字段和写入方式。
- 不读 `confirmation.json`：三项确认是云端入口的门槛，由 PR8 的状态和 PR13 的入口控制；PR10 只检查服务连接和实际写入。产品入口不会在未确认时调用它，执行器本身不重复确认检查。
- 不做安全判定：密码框、支付字样、锁屏和通知栏由 PR5 的安全闸在调用前拒绝；PR10 不重复判定，也不读取观察里的 `password` 字段。
- 不改清单和权限：`TextInputService` 的声明、`flagReportViewIds`、`canRetrieveWindowContent` 都由 PR8 提供；PR10 不加 `<uses-permission>`、service、receiver、provider、Activity 或 `<queries>`。
- 不改 `AutoDroidApp`、任务页、设置页或日志页。PR13 需要时再创建 `TypeTextExecutor` 实例。

## 关键实现

1. 新建 `exec/TextInputSession.kt`：
   - `interface TextInputSession { fun isConnected(): Boolean; fun root(): TextInputNode? }`；
   - `interface TextInputNode`：`resourceId: String?`、`bounds: Bounds`、`text: String?`（getter，每次读取 `AccessibilityNodeInfo.getText()`，不缓存）、`editable: Boolean`、`children: List<TextInputNode>`、`fun setText(text: String): Boolean`、`fun refresh(): Boolean`；
   - `class AccessibilityTextInputSession(private val input: AccessibilityTextInput) : TextInputSession`，`root()` 把 `rootInActiveWindow()` 包成 `AccessibilityTextInputNode`；
   - `AccessibilityTextInputNode` 从 `AccessibilityNodeInfo` 读 `viewIdResourceName`、`getBoundsInScreen`、`text`、`isEditable`、`childCount` / `getChild`，`text` 用 `get() = node.text?.toString()` 每次读取，`setText` 调 `input.setText(node, text)`，`refresh` 调 `node.refresh()`；节点不回收、不缓存。
2. 新建 `exec/TextTarget.kt`：
   - `sealed interface TextTargetResolution`：`data class Found(val index: Int)`、`data object NotFound`、`data object Ambiguous`；
   - `fun resolveTextTarget(observed: ScreenNode, candidates: List<TextInputNode>): TextTargetResolution`，按上面的顺序做精确匹配，返回候选列表下标；不读 Android 类，JVM 可测。
3. 新建 `exec/TypeTextExecutor.kt`：
   - 构造参数 `session: TextInputSession`、`mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate`；
   - `suspend fun typeText(store: ObservationStore, nodeId: Int, text: String, expectedObservationId: Long): ExecResult<Unit>`；
   - 在调用线程先比较 `store.currentObservationId()` 与 `expectedObservationId`，再读 `store.node`、检查 `editable` 和 `bounds.isEmpty`，然后 `withContext(mainDispatcher)` 做连接检查、前序遍历、`resolveTextTarget`、`setText`、`refresh`、读回比较；
   - 捕获 `CancellationException` 原样抛出；只把无障碍调用的 `RemoteException`、`IllegalStateException`、`SecurityException` 映射成 `InputChannelUnavailable`，执行器自身逻辑异常不捕获，走 `fail:Uncaught`。
4. 改 `exec/CommandExecutor.kt`：在 `ExecError` 枚举末尾追加 `TargetNotEditable`、`InputChannelUnavailable`、`TextWriteMismatch`，各带一行 KDoc。`CommandExecutor` 本身不加 `typeText` 方法，避免把 Android 无障碍类型带进 PR6 的纯执行器。
5. 改 `task/StopReason.kt`：追加 `InputChannelUnavailable(false)`，KDoc 写明「需要写入文字，但无障碍不可用，或按当前观察找不到唯一可编辑节点」。已有成员顺序不动。
6. 加 JVM 测试 `exec/TextTargetTest.kt` 和 `exec/TypeTextExecutorTest.kt`，覆盖下面的映射组合和执行器分支；在 `log/LogLineTest.kt` 加一条 `InputChannelUnavailable` 的 `stop:` 前缀断言。
7. 加设备测试 `exec/TypeTextDeviceTest.kt`，覆盖标准 `EditText`、非焦点写入、中文、空串清空和系统设置搜索框；服务未连接作为独立手工 harness，不放进 connected test。
8. 构建、跑 JVM 测试和设备测试，按「核心验证」逐条检查。

文件结构：

```text
app/src/main/java/com/autodroid/assistant/
├── exec/
│   ├── CommandExecutor.kt        （修改：ExecError 追加三个成员）
│   ├── TextInputSession.kt       （新增）
│   ├── TextTarget.kt             （新增）
│   └── TypeTextExecutor.kt       （新增）
└── task/
    └── StopReason.kt             （修改：追加一个停止原因）

app/src/test/java/com/autodroid/assistant/exec/
├── TextTargetTest.kt             （新增）
└── TypeTextExecutorTest.kt       （新增）

app/src/androidTest/java/com/autodroid/assistant/exec/
└── TypeTextDeviceTest.kt         （新增）
```

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`；设备已解锁，Magisk 已给当前 uid 授权。
- PR4、PR6、PR8 已实现。PR8 的确认文件不是 PR10 测试的前置；PR10 直接调用执行器，不经过云端入口。
- 设备测试前按固定顺序准备：安装 debug APK → 在系统设置启用 `TextInputService` → `settings get secure enabled_accessibility_services` 含 `com.autodroid.assistant/.exec.TextInputService` 且 `settings get secure accessibility_enabled` 为 `1` → `dumpsys accessibility` 确认服务 `Bound` → 再跑 `connectedDebugAndroidTest`。如果 connected test 的覆盖安装保留已启用服务，只需第一次手工启用；如果覆盖安装清掉设置，就在每次测试前重做。
- JDK 17、SDK Platform 37.0、Gradle wrapper 9.3.1、AGP 9.1.1；debug APK。
- 没有 Android 37 模拟器镜像，设备测试只能在 Pixel 8 上跑。`connectedDebugAndroidTest` 结束会卸载应用；重装后要重复上面的准备顺序：重新在系统设置里启用无障碍服务，并按当时 uid 重新授权 Magisk。

### JVM 测试

| 测试 | 覆盖 | 预期 |
| --- | --- | --- |
| `TextTargetTest` 完整匹配 | id、bounds、text 都相同的合成节点 | `Found` 指向该候选 |
| `TextTargetTest` id 不同 | 观察 id 与候选 id 不同 | `NotFound`；不退回 bounds + text |
| `TextTargetTest` 无 id | 观察 `resourceId = null`，bounds 和 text 命中唯一候选 | `Found` |
| `TextTargetTest` bounds 差 1 像素 | 其余字段相同，只有一条边差 1 | `NotFound`；证明没有容差 |
| `TextTargetTest` text 不同 | 大小写、空白、中文分别测一组 | 只有逐字相同才 `Found`；不 trim，不忽略大小写 |
| `TextTargetTest` 空文本 | 观察 `text = null`，候选 `text = ""` 或 null | `Found` |
| `TextTargetTest` 重复 id 不同 bounds | 两行同 id、同 text、不同 bounds | 只命中 bounds 相同的那一个 |
| `TextTargetTest` 完全重复 | 两个候选 id、bounds、text 都相同 | `Ambiguous`，不按顺序挑第一个 |
| `TextTargetTest` 非可编辑候选 | 唯一匹配的候选 `editable = false` | `NotFound`；不可编辑的节点不参与 |
| `TextTargetTest` 观察无 id、候选有 id | 观察 id 为 null，候选 id 非空，bounds 和 text 相同 | `Found`；id 不是必需条件 |
| `TypeTextExecutorTest` 编号不存在 | 当前观察存在，`expectedObservationId` 与其一致但 `nodeId` 不存在 | `NodeIdExpired`；`TextInputSession` 没有被调用 |
| `TypeTextExecutorTest` 旧代次 | 当前观察 id 已前进，传入旧 `expectedObservationId` | `NodeIdExpired`；不解析节点、`TextInputSession` 没有被调用 |
| `TypeTextExecutorTest` 不可编辑 | 观察节点 `editable = false` | `TargetNotEditable`；不读树 |
| `TypeTextExecutorTest` bounds 零宽 | 观察节点 `bounds = Bounds(10, 10, 10, 100)` | `EmptyBounds`；不读树 |
| `TypeTextExecutorTest` bounds 零高 | 观察节点 `bounds = Bounds(10, 10, 100, 10)` | `EmptyBounds`；不读树 |
| `TypeTextExecutorTest` 服务断开 | `isConnected() = false` | `InputChannelUnavailable`；不取根 |
| `TypeTextExecutorTest` 无活动窗口 | 已连接，`root() = null` | `InputChannelUnavailable` |
| `TypeTextExecutorTest` 找不到目标 | 根和候选都不匹配 | `InputChannelUnavailable` |
| `TypeTextExecutorTest` 多个候选 | 两个候选完全匹配 | `InputChannelUnavailable` |
| `TypeTextExecutorTest` 动作被拒 | 目标匹配，`setText` 返回 false | `InputChannelUnavailable` |
| `TypeTextExecutorTest` 刷新失败 | `setText` 返回 true，`refresh` 返回 false | `InputChannelUnavailable` |
| `TypeTextExecutorTest` 读回不一致 | `setText` 返回 true，刷新后文本被改成别的 | `TextWriteMismatch` |
| `TypeTextExecutorTest` 成功 | 目标匹配，`setText` 返回 true，刷新后文本相等 | `Success`；`setText` 收到原字符串；`refresh` 被调用一次 |
| `TypeTextExecutorTest` 刷新后读回 | 假节点 `setText` 只改底层值，`text` getter 在 `refresh()` 后才返回新值 | `Success`；步骤 3 读的是刷新后的文本 |
| `TypeTextExecutorTest` 空串 | 请求空串，假节点把文本改成空 | `Success`；`setText` 收到 `""`，不是 null |
| `TypeTextExecutorTest` 取消 | 取消调用协程 | `CancellationException` 原样抛出，不变成 `InputChannelUnavailable` |
| `LogLineTest` 停止原因 | `LogEvent.Terminal(0, StopReason.InputChannelUnavailable)` | `result` 是 `stop:InputChannelUnavailable`，证明 `isFailure = false` |

JVM 测试用假的 `TextInputSession`、`TextInputNode` 和合成观察，不构造 `AccessibilityNodeInfo`，不需要 Robolectric。`TypeTextExecutor` 的 `mainDispatcher` 传 `Dispatchers.Unconfined`。

### 设备测试

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 标准 `EditText` | 先启动 PR8 的 `A11yConfirmationActivity` 并等到 RESUMED，再取 `R.id.a11y_test_input`；先对输入框 `clearFocus()`，确认 `hasFocus()` 为 false；按它的 resource-id、屏幕 bounds、当前 text 构造 `ScreenNode` 和 `Observation` | `typeText` 返回 `Success`；输入框文本是固定中文串「中文输入确认」；输入框仍然没有焦点；写入不依赖输入框焦点，执行器不调用 `ACTION_FOCUS`，也不点击 |
| 空串清空 | 输入框已有中文；把观察的 text 更新成当前文本，再调用 `typeText(..., "")` | 返回 `Success`；输入框文本为空；没有按键清空 |
| 本来就空 | 输入框为空；观察 text 为 null，调用 `typeText(..., "")` | 返回 `Success`；文本仍为空 |
| 系统设置搜索框 | 启动系统设置，等 `com.android.settings` 成为活动窗口后用 `ScreenDumper` 取一份观察，按 `packageName` 和 `editable` 找搜索框节点；不写死控件文字或 resource-id | `typeText` 返回 `Success`；刷新后搜索框文本是固定中文串；更新观察的 text 后再空串清空，文本为空 |
| 过期编号 | 用旧的 `expectedObservationId` 调用 | 返回 `NodeIdExpired`；没有写入 |
| 回归 | 主界面、设置页、日志页、PR8 的确认页 | 仍能打开；没有新权限、新组件或新崩溃 |

设备测试里的 `ScreenDumper` 走 PR4 的 root shell，只用于准备一份真实观察；`TypeTextExecutor` 本身不调用 shell，也不执行 dump。设备测试用的中文串是固定的测试串，不来自设置页或其他应用的屏幕；系统设置搜索框按 `packageName` 和 `editable` 找，不把它的控件文字或 resource-id 写进仓库，也不把 dump XML 拷回仓库。

设备测试用到 PR8 的 `A11yConfirmationActivity`（以后如果改用 PR16 的 `SpeechActivity`，同样处理）时，先启动 Activity 并等到 RESUMED，再取节点；不在主线程等待 Activity 或调用 `typeText`。

「服务未连接」不放进 `connectedDebugAndroidTest`：测试运行中不能暂停等人去改系统设置，也没有让 `TextInputService` 自己停用的 API。执行器分支由 JVM 的 `TypeTextExecutorTest` 用假 session 覆盖；需要真实设备证据时，单独做一次手工 harness：先安装并启用服务，记录 `enabled_accessibility_services`，再到系统设置里停用，运行只含该用例的测试或一次性 harness，记录停用前后的设置，最后重新启用。这一项不列入 connected test 的通过条件。

### 构建与静态检查

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 构建与 JVM 测试 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` | `BUILD SUCCESSFUL`；JVM 测试全部通过；只出现已有的 D8 API 37 警告 |
| 设备测试 | `./gradlew :app:connectedDebugAndroidTest` | `TypeTextDeviceTest` 通过；标准 `EditText`、中文、空串、非焦点、系统设置搜索框都成功 |
| 依赖 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | 仍只有 libsu、协程及其传递依赖；没有新的运行时依赖，无障碍代码只使用平台 API |
| 清单 | `apkanalyzer manifest print`、`aapt2 dump permissions` | 仍只有 PR8 的 `TextInputService` 和现有 Activity；没有新增 `<uses-permission>`、Activity、receiver、provider、前台服务；`allowBackup=false` |
| 服务配置 | `aapt2 dump xmltree --file res/xml/accessibility_service_config.xml app-debug.apk` | 仍有 `canRetrieveWindowContent=true`、`flagReportViewIds`；没有 `flagIncludeNotImportantViews`、`flagRetrieveInteractiveWindows`、`canPerformGestures`、按键过滤 |
| 执行器代码 | 读 `exec/TypeTextExecutor.kt`、`exec/TextInputSession.kt`、`exec/TextTarget.kt` | 没有 `ACTION_CLICK`、`ACTION_FOCUS`、`ACTION_PASTE`、`performGlobalAction`、`getWindows`、`ShellRunner`、`input text`、`dump`、`screencap`；没有生成 `Observation` |
| 分层 | 读 `exec` 和 `task` 的 import | `exec` 没有 import `task`；`StopReason.InputChannelUnavailable` 存在；`TypeTextExecutor` 返回 `ExecError.InputChannelUnavailable`；没有新增 `ToolGateway` 或 `TaskEngine` 调用 |
| 真实数据 | `git status --short`，检查测试资源 | 仓库里没有设备 dump XML、设置页文字、截图或日志；测试只含固定合成串 |

### 失败判定

构建或 JVM 测试失败、设备测试没有覆盖标准 `EditText` / 中文 / 空串 / 非焦点 / 系统设置搜索框、执行器调用了请求焦点或显示输入法的 API、代码出现 `ACTION_CLICK` / `ACTION_FOCUS` / `ACTION_PASTE` / `performGlobalAction` / `getWindows` / `input text` / `dump` / `screencap`、执行器调用 `ShellRunner`、读取或生成 `Observation`、把 `Ambiguous` 按顺序或焦点挑一个、bounds 加了容差、`resourceId` 有值时退回 bounds + text、空串没有真正清空、成功只看 action 返回值而没有读回、旧代次没有先返回 `NodeIdExpired`、找不到目标没有返回 `InputChannelUnavailable`、`StopReason.InputChannelUnavailable` 缺失或 `isFailure` 不是 false、`exec` import 了 `task`、清单或权限多出内容、PR8 服务配置被改、仓库出现真实屏幕文字或 XML，任一条出现，PR10 都不算完成。

### 命令

```bash
# 设备测试准备：安装 → 在系统设置启用 TextInputService → 确认服务已 Bound → 再跑 connected test
adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
# 在系统设置里启用 AutoDroid 的 TextInputService 后：
adb -s <pixel-serial> shell settings get secure enabled_accessibility_services
adb -s <pixel-serial> shell settings get secure accessibility_enabled
adb -s <pixel-serial> shell dumpsys accessibility | grep -i bound

./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:connectedDebugAndroidTest

# connected test 会卸载应用；重装后重复上面的服务启用检查，再手工打开界面
adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <pixel-serial> shell am force-stop com.autodroid.assistant
adb -s <pixel-serial> shell am start -W -n com.autodroid.assistant/.ui.MainActivity
```

设备测试会卸载应用；重装后按当时的 uid 在 Magisk 重新授权，并在系统设置里重新启用 AutoDroid 无障碍服务。设备测试不执行 `input text`，也不执行 `settings put`。

## 风险与决策

- **bounds 初版用四边精确相等。** 架构只写按 bounds 找回，没有写容差。dump 和无障碍树都来自 `AccessibilityNodeInfo`，精确相等避免容差把相邻输入框或列表行误配成同一个。设备测试如果记录到同一节点在两次读取之间有稳定的 1–2 像素差，先记录实际四边和出现条件，另开改动再讨论容差；本 PR 不放宽。
- **成功判定用 action true + 读回相等。** 架构现在已经这样规定 `type_text` 的成功标准。只看 `performAction` 返回值会把「动作被接受但文本被输入过滤器改掉」当成成功；读回能发现这一类。读回依赖 `AccessibilityNodeInfo.refresh()` 在 `ACTION_SET_TEXT` 后能读到新文本，设备测试要确认标准 `EditText` 和系统设置搜索框都成立。不再保留「只看 action 返回值」的候选。
- **多个候选直接停止。** 架构说找回「同一个」节点；两个候选在 id、bounds、text 上完全一致时，应用无法证明哪一个是观察里的那一个。本 Plan 不按焦点、遍历顺序、类名或包名挑，返回 `InputChannelUnavailable`。代价是极少数重叠节点无法写入；换来的是不写错框。这条已定为实现规则。
- **`type_text` 的动作后复查不参与指纹。** PR10 只返回 `Success`；PR13 把 `type_text` 记为 `ToolOutcome.ActionCompleted(changesScreen = true, compareFingerprint = false)`。动作后的复查观察照做并计入观察预算，但不比较结构指纹、绝不产生 `NoScreenChange`；无论是否比较，都用新观察替换 `ObservationStore`，旧编号作废，下一轮 tool 消息使用新的 `screenText`。这样只改文字、指纹不变时不会误停，紧接着对同一节点写新文本也能拿到新观察。
- **`editable` 有两个来源。** 观察里的 `editable` 由 PR4 的 dump 规则给出（有 `editable` 属性就用，否则按 `EditText` / `AutoCompleteTextView` 类名判断）；无障碍节点用 `AccessibilityNodeInfo.isEditable`。两者不一致时，PR10 返回 `InputChannelUnavailable` 或 `TargetNotEditable`，不会写入非标准可编辑控件。PR10 只承诺标准 `EditText`；WebView、自定义编辑器和只收按键的输入框不在范围内。
- **不核对前台包名。** 架构的 `type_text` 规则只写 resource-id、bounds 和 text；`tap_node` 才有点击前的前台包校验。resource-id 通常带包名前缀，能挡住跨应用误配；没有 id 的节点只靠 bounds 和 text，如果使用者恰好在观察和执行之间切到另一个应用、同位置又有同文本的空输入框，理论上可能误配。本 Plan 按架构的三字段实现，不加 `packageName` 核对；`type_text` 的 resource-id 通常带包名前缀，已经覆盖常见的跨应用误配。以后要加前台包核对，需要另开改动并补测试。
- **`refresh()` 后读回的时序没有单独测量。** `ACTION_SET_TEXT` 对标准 `EditText` 是同步设置文本，`refresh()` 应能读到新值；如果设备上出现刷新成功但读回仍旧文本，先记录是哪一个控件，再决定是否需要重新取根节点。本 Plan 不先加轮询或延迟。
- **系统设置搜索框只按 `packageName` 和 `editable` 找。** 不写死搜索框的文字或 resource-id，避免把真实界面文字带进仓库。设备上先用 dump 确认搜索框确实是 `editable`，并且只有一个这样的节点；如果实际有多个，测试记录数量和 bounds，再决定选择规则。这是设备验证项，不是产品逻辑。
- **PR10 不读 `confirmation.json`。** 三项确认是云端入口的门槛，由 PR8 的状态和 PR13 的入口控制。PR10 的执行器只检查服务连接和实际写入，不重复确认检查。PR13 必须按 PR8 的 `Confirmed` 状态创建云端入口，不能只依赖执行器的运行时结果。
- **密码框由安全闸处理。** PR10 不检查 `password`，也不重复 PR5 的敏感界面判定。如果绕过安全闸直接对密码框调用 `type_text`，读回可能因为掩码而不一致，返回 `TextWriteMismatch`；这不是产品路径。
- **停止原因在 PR10 加成员，停止行在 PR13 出现。** `exec` 不 import `task`，PR10 的 `TypeTextExecutor` 只返回 `ExecError.InputChannelUnavailable`；PR13 的网关把它映射成 `StopReason.InputChannelUnavailable` 并停止。PR10 的验收覆盖枚举、执行器结果和 JVM 测试；端到端停止日志行在 PR13 出现。PR10 不把最小网关纳入本 PR。
- **设备测试依赖 PR8 的服务和手动启用。** `connectedDebugAndroidTest` 结束会卸载应用；重装后无障碍服务通常要重新启用，Magisk 授权也可能因 uid 变化要重做。测试前按命令块的顺序先安装、在系统设置启用服务、确认 `enabled_accessibility_services` 含 `com.autodroid.assistant/.exec.TextInputService` 且 `accessibility_enabled=1`、`dumpsys accessibility` 显示 `Bound`，再跑 connected test；否则所有写入用例都会得到 `InputChannelUnavailable`，不能当成产品失败。

## 执行记录

执行日期：2026-12-03。执行环境：Pixel 8（shiba，`38291FDJH00BSK`），系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`；JDK 17、Gradle wrapper 9.3.1、AGP 9.1.1。验证前 `enabled_accessibility_services` 原值为 `com.omarea.vtools/com.omarea.vtools.AccessibilitySceneMode`，`accessibility_enabled=1`；验证期间用 adb 临时把 AutoDroid 的 `TextInputService` 与 Scene 并列加入，结束时写回这两个原值，`dumpsys accessibility` 的 Bound services 只剩 Scene。验证过程使用过 uid 10373、10375、10377，均按当时 uid 在 Magisk `policies` 写入 `policy=2`；最终设备保留 10377。改动随后提交。

### 实现

- `exec`：`TextInputSession` 只有连接判断和根节点；`TextInputNode` 的 `text` 是 getter，每次读 `AccessibilityNodeInfo.getText()`，`children` 在读取时展开、`getChild` 返回 null 时跳过；`AccessibilityTextInputSession` 把 PR8 的 `AccessibilityTextInput` 包成节点树，节点不缓存、不回收。
- `exec`：`TextTarget` 按 resource-id、bounds、text 精确匹配，观察的 resource-id 为空串时视同缺失，null 和空串是同一个空文本，候选必须 `editable`，结果分 `Found` / `NotFound` / `Ambiguous`，不按焦点或顺序挑。
- `exec`：`TypeTextExecutor` 在调用线程比较代次、取节点、查 `editable` 和 `bounds.isEmpty`，再把连接检查、前序遍历、映射、`setText`、`refresh`、读回放进 `withContext(mainDispatcher)`；只把 `RemoteException`、`IllegalStateException`、`SecurityException` 映射成 `InputChannelUnavailable`，取消原样抛出。
- 枚举：`ExecError` 追加 `TargetNotEditable`、`InputChannelUnavailable`、`TextWriteMismatch`；`StopReason` 在末尾追加 `InputChannelUnavailable(false)`，已有成员顺序不变。
- `task`：`TaskEngine.failureOf` 的穷尽 `when` 补三个分支，见「偏差与记录」第 1 条。
- 测试：JVM 新增 `TextTargetTest` 10 条、`TypeTextExecutorTest` 15 条，`LogLineTest` 加 1 条 `stop:InputChannelUnavailable` 断言；设备测试新增 `TypeTextDeviceTest` 6 条。没有新增权限、组件、依赖，清单和 PR8 的服务配置未改。

### 验证结果

| 检查 | 操作 | 结果 |
| --- | --- | --- |
| 构建与 JVM 测试 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` | `BUILD SUCCESSFUL`；316 条全部通过，0 失败；只出现已有的 D8 API 37 警告 |
| 新增 JVM 测试 | 同上 | `TextTargetTest` 10、`TypeTextExecutorTest` 15、`LogLineTest` 9（原 8 条加 1 条） |
| 运行时依赖 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | 仍只有 kotlin-stdlib 2.2.10、libsu 6.0.0、coroutines-android 1.8.0；没有新依赖 |
| 清单 | `aapt2 dump permissions`、`apkanalyzer manifest print` | 权限输出只有包名；Activity 仍是 5 个，service 仍是 PR8 的 `TextInputService`；没有 `<queries>`、receiver、provider、前台服务；`allowBackup=false` |
| 服务配置 | `aapt2 dump xmltree --file res/xml/accessibility_service_config.xml` | `eventTypes=0x20`、`flags=0x10`、`canRetrieveWindowContent=true`；没有手势、按键过滤、交互窗口标志，与 PR8 一致 |
| 代码边界 | 读 `TextInputSession.kt`、`TextTarget.kt`、`TypeTextExecutor.kt` | 没有 `ACTION_CLICK`、`ACTION_FOCUS`、`ACTION_PASTE`、`performGlobalAction`、`getWindows`、`ShellRunner`、`input text`、`dump`、`screencap`；不生成 `Observation`；`exec` 没有 import `task` |
| 设备测试（服务已启用） | 安装 debug APK → 把 `TextInputService` 与 Scene 并列写入 `enabled_accessibility_services` → `settings get secure` 与 `dumpsys accessibility` 确认已 Bound → `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.notClass=com.autodroid.assistant.safety.SafetyGateDeviceTest` | `Finished 34 tests`，0 失败，1 跳过（服务未连接的手工 harness）；`TypeTextDeviceTest` 其余 5 条通过 |
| 标准 `EditText` + 非焦点 + 中文 | 启动 PR8 的确认页，输入框 `clearFocus()` 后按它的 resource-id、屏幕 bounds、空 text 构造观察 | `Success`；输入框文本是固定串「中文输入确认」；`hasFocus()` 仍为 false |
| 空串清空 | 输入框先放固定串，观察 text 同步为该串，再写空串 | `Success`；输入框文本为空 |
| 本来就空 | 输入框为空、观察 text 为 null，再写空串 | `Success`；文本仍为空 |
| 系统设置搜索框 | 打开设置首页，点开首页搜索入口，按活动包名和 `editable` 取节点，dump 一份观察后写入 | 写入 `Success`；新 dump 读回固定串。清空见「偏差与记录」第 5 条 |
| 过期编号 | 当前观察是 2，调用方传 1 | `NodeIdExpired`；输入框文本不变 |
| 服务未连接（手工 harness） | 把 `enabled_accessibility_services` 写回只有 Scene，`dumpsys accessibility` 不再有 AutoDroid，再 `am instrument -w -e class com.autodroid.assistant.exec.TypeTextDeviceTest#serviceDownIsInputChannelUnavailable ...` | `OK (1 test)`；执行器返回 `InputChannelUnavailable`。服务连接时同一用例按 Assume 跳过 |
| bounds 跨来源一致 | 标准 `EditText` 的 view 四边与无障碍 `getBoundsInScreen`；设置搜索框的 dump bounds 与无障碍 bounds | 两处四边完全相等，没有出现 1–2 像素差；没有放宽匹配 |
| 聚焦 + 输入法 | 设置搜索框聚焦、`dumpsys input_method` 为 `mInputShown=true` 时写入 | `rootInActiveWindow()` 仍是 Settings 搜索窗口，写入、读回和 dump 都成功；没有把输入法窗口当成活动窗口 |
| 回归 | 主界面、确认页、任务页、设置页、日志页 | root 可用、SELinux Enforcing；无障碍确认未确认；任务页空闲；日志页为空；都能打开，没有新权限或崩溃 |
| 恢复设置 | 写回验证前记录的两个原值 | 列表回到只有 Scene，`accessibility_enabled=1`，AutoDroid 服务不再绑定；随后锁屏 |

### 偏差与记录

- **`TaskEngine` 必须补分支，Plan 没有写。** `ExecError` 新增成员后，PR7 的 `TaskEngine.failureOf` 穷尽 `when` 编译不过。补了三个分支：`InputChannelUnavailable` 映射成同名 `StopReason.InputChannelUnavailable`；`TargetNotEditable` 和 `TextWriteMismatch` 本档不会产生，按现有「本档不会产生的错误按看不清处理」的写法映射成 `ScreenUnclear`。`exec` 仍然不 import `task`。
- **设备测试的服务启用顺序。** `connectedDebugAndroidTest` 会安装、跑完再卸载应用，卸载后无障碍设置也没了。本次按固定顺序执行：安装 → 把服务与 Scene 并列写入 → 确认已 Bound → 跑 connected → 重装并按新 uid 重新授权。`am instrument` 启动会 force-stop 目标进程，系统把已启用服务记为 crashed 并拒绝重绑，所以每条写入用例在开始时用 root 重写一次 `enabled_accessibility_services` 触发重绑、结束时写回原值；产品代码不调用 shell 或 settings。
- **服务未连接不参与 connected 的通过条件。** 该用例带 `Assume`，服务连接时跳过；手工 harness 是先把服务停用，再单独用 `am instrument -e class ...#serviceDownIsInputChannelUnavailable` 跑，结果 `OK (1 test)`，随后重新启用服务。
- **系统设置的搜索框不在设置首页，也不属于 `com.android.settings`。** 设置首页只有一个可点击的空搜索条，没有任何 `editable` 节点；点开后才是 `com.google.android.settings.intelligence` 的搜索页，可编辑输入框属于该包。设备测试改为按首页第一个可点击节点进入搜索页，再按当前活动包名和 `editable` 取输入框，没有写死控件文字或 resource-id。
- **搜索框空文本时 `getText()` 返回 hint。** 该输入框为空时无障碍 `getText()` 和 `getHintText()` 都是同一段提示文字，dump 的 `text` 也是它。所以写入非空文本可以匹配并成功；写空串后读回仍是提示文字，不等于空串，执行器按 `TextWriteMismatch` 上报（界面确实回到提示状态）。标准 `EditText` 没有 hint，空串清空用例通过。产品语义没有放宽，这一条记成已知边界。
- **写入后控件重排。** 设置搜索框有内容时 bounds 变窄（出现清除按钮），所以清空步骤用新的 dump 和新的编号，不沿用旧观察。
- **设备测试要等窗口就位。** `ActivityScenario.launch` 返回后，无障碍服务可能还把上一个 Activity 的窗口当活动窗口（包名相同、bounds 已变）。夹具用与执行器同一套映射函数轮询到目标唯一出现再调用；执行器本身不重试。
- **第一轮 connected 有两条写入用例失败。** 失败原因是同一进程里连续跑多条用例时窗口/服务状态未就位（单独跑每条都通过），不是执行器逻辑；夹具有了上面的等待后，整套连跑两次都通过，之后又跑了一次完整 connected。
- **未跑 `SafetyGateDeviceTest`。** 它是锁屏用例，沿用 PR6 / PR7 / PR8 的两轮做法，本轮只跑解锁用例；该用例与 PR10 无关。
- **设置搜索历史。** 测试向真实搜索框写入固定合成串并清空，设置可能保留搜索历史；串是固定合成串，没有把界面文字带进仓库。
