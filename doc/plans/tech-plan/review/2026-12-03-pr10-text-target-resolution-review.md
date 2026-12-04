# PR10 文本目标解析 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-03-pr10-text-target-resolution.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「工具与模型协议」「屏幕模型」「停止原因」「失败语义」「首次使用检查」「安全与隐私」「数据存放、保留与删除」「可观察性」「API / 接口」，Key Decisions 3、4、5、8、21、22，PR 10；PR4 的 `Bounds` / `ScreenNode` / `ObservationStore`、PR6 的 `ExecResult` / `ExecError` / `tapNode`、PR7 的 `StopReason` / 预算 / 任务线程、PR8 的 `AccessibilityTextInput` / `ServiceAccessibilityTextInput`、PR9 的延后边界、PR13 的 `ToolGateway` / `ToolErrorKind` / `ToolStop` / `type_text` 复查；当前 `exec`（`RootShell`、`ShellRunner`、`ShellResult`）、`task/StopReason.kt`、`log/LogEvent.kt`、`log/LogLine.kt`、`log/LogLineTest.kt`、`AndroidManifest.xml`、`app/build.gradle.kts`、根 `build.gradle.kts`、`settings.gradle.kts` 和 Gradle wrapper 版本
- 日期：2026-12-03
- 本次没有改方案；没有跑 Gradle 或设备测试，没有连接设备，Pixel 8 的构建号 / SELinux / 服务启用状态未复核，只做了源码与计划对照。

## 概览

风险等级：中

方案把 `type_text` 的执行侧（目标映射、`ACTION_SET_TEXT` 写入、读回、错误和停止原因）收在 PR10：工具输入仍是 `id` 和 `text`，目标来自当前观察里的 `editable` 节点，按 resource-id、bounds、text 精确匹配，空串清空，成功以 action true 加读回相等为准；通道类失败返回 `InputChannelUnavailable`，不可编辑、空 bounds、读回不一致返回执行器错误。方向与架构「工具与模型协议」「屏幕模型」「失败语义」以及 PR6 / PR8 / PR13 的命名和错误归属基本一致，没有新增权限、服务、输入法或云端入口。按原文实现的主要风险在验证和跨计划契约：`connectedDebugAndroidTest` 结束卸载应用后无障碍服务的启用顺序、服务停用用例无法自动化，以及 PR13 对 `type_text` 复查的 `NoScreenChange` 例外还没有写成可执行分支；`TextInputNode.text` 的读回方式和 `Bounds.EMPTY` 的判据也需要收紧。没有发现高风险的权限、安全或数据丢失问题，但上述问题会让主路径 `type_text` 的验证或停止判定失真。

## 问题清单

### 设备测试的前提与 `connectedDebugAndroidTest` 的卸载顺序矛盾

- 位置：`doc/plans/tech-plan/2026-12-03-pr10-text-target-resolution.md` 的「核心验证 / 条件」第 222–225 行、「核心验证 / 构建与静态检查 / 设备测试」第 273 行、「核心验证 / 命令」第 290–300 行
- 问题：条件要求 `TextInputService` 已在系统设置里启用并连接，设备测试却用 `./gradlew :app:connectedDebugAndroidTest` 一次跑完；计划自己写明 connected test 结束会卸载应用，而无障碍服务的启用状态属于该包，卸载后就没了。命令块把 `adb install -r` 放在 connected test 之后，所以在一次卸载后的干净设备上，测试运行前服务不可能已启用，所有写入用例都会得到 `InputChannelUnavailable`，被当成产品失败。计划没有给出「先安装 → 在系统设置启用服务 → 用 `settings get secure enabled_accessibility_services` 确认含 `com.autodroid.assistant/.exec.TextInputService` → 再跑 connected test」这个顺序，也没有说明 connected test 的覆盖安装会保留已启用的服务，只有第一次需要手工启用。
- 风险：中；按 Plan 的命令块直接执行时，服务启用状态与 connected test 的安装/卸载顺序没有闭合，写入用例会因环境失败，验收结果不可复现。
- 处理：必须改
- 修复：在「条件」和「命令」最前面加一段固定准备步骤：`./gradlew :app:installDebug`（或 `adb install -r`）→ 在系统设置启用 AutoDroid 无障碍 → `adb -s <serial> shell settings get secure enabled_accessibility_services` 应含 `com.autodroid.assistant/.exec.TextInputService` 且 `accessibility_enabled` 为 `1` → 再跑 `./gradlew :app:connectedDebugAndroidTest`；以 `settings get` 的结果为准确认覆盖安装是否保留这份设置，如果保留就只第一次手工启用，如果覆盖安装也清掉就在测试前重新启用；结束后卸载，下一次运行重复这段。若要求必须从未安装状态开始，则把设备写入测试改成安装后单独运行的 manual/脚本检查，不要让 `connectedDebugAndroidTest` 同时承担安装和前提准备。

### 「服务未连接」的设备用例不能由 `connectedDebugAndroidTest` 执行

- 位置：同 Plan 的「核心验证 / 设备测试」表「服务未连接」行第 266 行、「核心验证 / 构建与静态检查 / 设备测试」第 273 行、「核心验证 / 命令」第 299 行、「核心验证 / 失败判定」第 285 行
- 问题：该行的操作是「在系统设置里停用 AutoDroid 无障碍，直接调用执行器」，但 instrumented test 运行中不能暂停等人去改系统设置；Plan 又明确设备测试不执行 `settings put`，测试也没有 `WRITE_SECURE_SETTINGS` 或让 `TextInputService` 自己停用的 API。把它列在 `connectedDebugAndroidTest` 的预期结果里，实际只能是服务仍连接（测试通过的方式不对）或整套写入用例失败。JVM 的 `TypeTextExecutorTest 服务断开` 已经用假 `TextInputSession` 覆盖执行器分支；真实 `ServiceAccessibilityTextInput.isConnected()` 为假是 PR8 的薄包装，不需要设备写测试再证明一次。
- 风险：中；一个无法执行的验收项会让 PR10 要么被误判为未完成，要么被跳过而宣称通过。
- 处理：必须改
- 修复：从 `connectedDebugAndroidTest` 的预期和「失败判定」里删掉这一行；改成独立的手工检查，写明「先装好并启用服务，再在系统设置里停用，运行只含该用例的测试或一次性 harness，运行后重新启用」，并记录停用前后的 `enabled_accessibility_services`；或者只保留 JVM 假 session 的 `InputChannelUnavailable` 用例并引用 PR8 的 `isConnected` 测试。不要把它说成 `connectedDebugAndroidTest` 自动覆盖。

### `type_text` 的复查观察与 `NoScreenChange` 例外没有写成 PR13 可执行的契约

- 位置：同 Plan 的「风险与决策 / `type_text` 的动作后复查不参与指纹」第 306 行；PR13 的「一轮的顺序」第 239 行、「风险与决策」第 618 行；架构「屏幕模型」第 446 行和「失败语义」第 640 行
- 问题：PR10 说「PR13 按架构实现复查观察，不会把非焦点写入误判成 `NoScreenChange`」，PR13 的风险段也重复了这一点；但 PR13 的流程先写 `ActionCompleted(changesScreen=true)` → 复查 → 比较指纹 → 相同 `NoScreenChange`，到句末才补一句 `type_text` 不参与。结构指纹不含 text（架构第 446 行），所以只有文字变化的 `type_text` 通常指纹相同；按流程字面实现会在每次成功写入后停 `NoScreenChange`。反过来，如果只跳过比较但不替换当前观察，下一次对同一输入框 `type_text` 仍拿旧 text，精确匹配失败成 `InputChannelUnavailable`。PR13 的 `ToolOutcome` 没有区分「是否参与指纹」的字段，流程也没有单独的 `type_text` 分支，PR10 的「风险与决策」只说了 PR13 不会误判 `NoScreenChange`，没有把「跳过指纹 + 无条件替换观察」写成同一句契约。
- 风险：中；`type_text` 是第二档的主路径，按 PR13 的字面流程会误判 `NoScreenChange` 或让下一次写入失败。
- 处理：必须改
- 修复：在 PR13 的 `ToolOutcome` 加可区分标志（例如 `ActionCompleted(changesScreen, fingerprintExempt)`）或在引擎里加显式 `type_text` 分支：动作后仍做一次复查观察并计入观察预算，不比较结构指纹，无条件替换当前观察、旧编号作废、tool 消息用新 `screenText`，绝不产生 `NoScreenChange`。PR10 的「风险与决策」把这条写成明确契约；PR13 加一条「只改文字、指纹不变」的测试：`type_text` 成功、下一轮对同一节点 `type_text` 用新 text 成功、没有 `NoScreenChange`。

### `TextInputNode.text` 的读回没有规定在 `refresh()` 后重新读取

- 位置：同 Plan 的「关键实现」第 1 条第 180–182 行（`TextInputNode` 的 `text` 与 `AccessibilityTextInputNode`），「核心设计 / 写入与成功判定」第 3 步第 112 行
- 问题：`TextInputNode` 把 `text` 定义成属性；如果 `AccessibilityTextInputNode` 在构造时缓存 `AccessibilityNodeInfo.getText()`，`refresh()` 只刷新底层节点，属性仍返回旧值。步骤 3 读「刷新后的 `node.text`」就会永远读到旧文本，`type_text` 要么在写入成功后返回 `TextWriteMismatch`，要么在旧文本恰好等于新文本时假成功。JVM 的假 `TextInputNode` 不会暴露真实 wrapper 的缓存，只有设备测试会发现；Plan 没有把「`text` 是 getter」写进接口契约。
- 风险：中；主路径 `type_text` 会因实现方式全部失败或误判。
- 处理：建议修
- 修复：在 `TextInputNode` 的契约里写明 `text` 每次从 `AccessibilityNodeInfo.getText()` 读取，或 `refresh()` 成功后显式更新缓存；`AccessibilityTextInputNode` 用 `override val text: String? get() = node.text?.toString()`。`TypeTextExecutorTest` 加一个假节点：`setText` 只改底层值，`text` 在 `refresh` 后才读到新值，证明步骤 3 读的是刷新后的值。

### `Bounds.EMPTY` 与 PR6 的 `bounds.isEmpty` 判据不一致

- 位置：同 Plan 的「目标映射」表 `bounds` 行第 56 行、「映射顺序」第 2 步第 62 行、「JVM 测试」`bounds 为空` 第 242 行；PR4 的 `Bounds.isEmpty`、PR6 的 `EmptyBounds`
- 问题：PR10 写的是 `Bounds.EMPTY`；PR4 的 `Bounds.isEmpty` 是 `width <= 0 || height <= 0`，PR6 的 `EmptyBounds` 也用 `isEmpty`（宽或高小于等于 0）。`Bounds(left = 10, top = 10, right = 10, bottom = 100)` 不是 `EMPTY` 但 `isEmpty`；PR10 按 `Bounds.EMPTY` 检查会放过零宽 / 零高节点，随后仍可能精确匹配并写入。PR4 的解析器只在缺失、格式错、右小于左、下小于上时给 `EMPTY`，零宽 / 零高可以来自合法字符串。
- 风险：低；零面积或不可见节点可能被写入；和 PR6 的 `EmptyBounds` 语义不一致。
- 处理：建议修
- 修复：把 `Bounds.EMPTY` 改成 `observed.bounds.isEmpty`，与 PR6 的 `EmptyBounds` 同一判据；JVM 加一条 `Bounds(0, 0, 0, 100)` 或 `(10, 10, 10, 100)` 返回 `EmptyBounds`；错误名不变。

### `TypeTextExecutor` 把除取消外的所有异常都映射成 `InputChannelUnavailable`

- 位置：同 Plan 的「关键实现」第 3 条最后一行第 190 行；「错误与停止原因」表第 141 行
- 问题：错误表只写「读节点抛异常」→ `InputChannelUnavailable`，实现条目却写「其余异常」全部映射。`resolveTextTarget` 的 `IndexOutOfBoundsException`、`TextInputNode` 的 `NullPointerException`、`getChild` 返回 null 导致的 NPE 都会被当成无障碍通道不可用，任务以 `Stopped + InputChannelUnavailable` 结束，掩盖实现 bug，也不符合架构「停止」和「失败」的区分（`InputChannelUnavailable` 是产品停止，不是实现失败）。
- 风险：低；真实 bug 被误报成通道不可用，任务停止但日志里没有 `fail:Uncaught`，排查困难。
- 处理：建议修
- 修复：只把 `AccessibilityTextInput` / `AccessibilityNodeInfo` 调用抛出的 `RemoteException`、`IllegalStateException`、`SecurityException` 以及 `isConnected` 为假、`root` 为 null 映射成 `InputChannelUnavailable`；执行器自身的逻辑异常不要捕获，让它走 PR3 的 `fail:Uncaught`；如果必须捕获，返回内部失败而不是停止原因。`getChild` 为 null 时跳过，不加入候选。

### `ObservationStore` 的读取线程与 PR6 的「同一调度器、不加锁」约定冲突

- 位置：同 Plan 的「线程与生命周期」第 2 条第 124 行；PR6 的 `tapNode` / `ObservationStore` 段
- 问题：PR6 写 `ObservationStore` 由 PR7 持有并在 `task` 调度器上使用，执行器只在同一个调度器上调用，不加锁。PR10 写「调用方通常……也可以在主线程调用。执行器先在调用线程上读 `ObservationStore`」，允许主线程读；如果任务在 `task` 调度器上替换观察，主线程 `node(id)` 没有同步，存在数据竞争和可见性问题。`TypeTextExecutor` 又被描述成进程内无状态对象，没有对 store 的线程约束。
- 风险：低；PR13 的引擎在 `task` 上调用时不触发；未来主线程调用或测试可能读到旧观察或产生竞态。
- 处理：建议修
- 修复：二选一并在 Plan 里写死：`typeText` 只允许在持有 `ObservationStore` 的同一串行调度器上调用，和 `tapNode` 一致；或让 `ObservationStore` 的当前观察引用是 `@Volatile` / 同步的，并在 Plan 里声明读取线程安全。仅把 `ScreenNode` 复制到本地不能解决 store 读取本身的竞态，不要把主线程读当成无锁安全。`TypeTextExecutorTest` 加一条调度器约束的说明或断言。

## 正向亮点

- 工具契约和架构对齐：`type_text` 只接 `id` 和 `text`，编号必须来自当前观察且 `editable` 为真；目标按 resource-id、bounds、text 找回，不按 `focused`、遍历顺序、类名或包名猜；`Ambiguous` 直接 `InputChannelUnavailable`；空串清空；`Bundle.putCharSequence(ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)` 的键和空串语义正确，不请求焦点、不显示输入法、不点击、不走 `input text`、不调用 `ACTION_PASTE`、不提交 Enter。和「工具与模型协议」「屏幕模型」「失败语义」逐条对应。
- 错误归属干净：PR10 只给 `ExecError` 加 `TargetNotEditable`、`InputChannelUnavailable`、`TextWriteMismatch`，复用 `NodeIdExpired`、`EmptyBounds`；通道类失败是 `StopReason.InputChannelUnavailable(false)`，工具错误由 PR13 的 `target_not_editable` / `empty_bounds` / `text_write_mismatch` 在第二次转 `RepeatedFailure`。PR8 明确不生产 `InputChannelUnavailable`，PR13 的 `ToolStop` 表也把 `InputChannelUnavailable` 放在「立即停止、不回错误文本」，三方一致。
- 跨计划命名和构造方向正确：`TextInputService`、`AccessibilityTextInput`、`ServiceAccessibilityTextInput` 留在 PR8；`TextInputSession`、`TextInputNode`、`AccessibilityTextInputSession`、`TypeTextExecutor` 在 PR10；PR13 的 `TypeTextExecutor(AccessibilityTextInputSession(ServiceAccessibilityTextInput()))` 是正确嵌套，没有出现反过来的 `ServiceAccessibilityTextInput(AccessibilityTextInputSession(...))`。`exec` 继续不 import `task`，PR10 也不建网关或任务入口。
- 范围和边界克制：不加权限、service、Activity、`<queries>`、前台服务、IME 或云端入口；执行器不调用 `ShellRunner`，不执行 `input text`、`dump`、`screencap`、`settings`、`am`；不调用 `getWindows()`、`ACTION_CLICK`、`ACTION_FOCUS`、`ACTION_PASTE`、`performGlobalAction`；SDK 37 的 `recycle()` 不调用，节点不跨调用缓存。
- 验证面覆盖了关键分支：JVM 覆盖 id / bounds / text 精确匹配、1 像素差、null 与空串、可编辑前提、重复/歧义、`Ambiguous`、动作被拒、刷新失败、读回不一致、空串、取消和 `LogLine` 的 `stop:` 前缀；设备测试计划覆盖标准 `EditText`、非焦点、中文、空串和系统设置搜索框（「服务未连接」一行的可执行性见问题清单）；写入目标是标准 `EditText` 和 Settings 搜索框，不涉及密码框，固定中文串是合成串，不拷真实屏幕文字；静态检查覆盖清单、服务配置、依赖、执行器代码和真实数据边界。
- 风险段把重要的未知写出来了：bounds 初版不放宽、读回时序未单独测量、`editable` 有两个来源、`type_text` 不核对前台包名、密码框交给安全闸、不读 `confirmation.json`、停止行在 PR13 出现、服务需手动启用。这些是后续实现时最容易被误改的点。

## 可选改进（非阻塞）

- **bounds 跨 dump / 无障碍的实测记录。** 精确四边相等是 PR10 的核心假设，「系统设置搜索框」是设备测试里唯一用真实 dump 构造观察的用例。建议把 dump 侧和 `AccessibilityNodeInfo.getBoundsInScreen` 侧的四边写进执行记录并比较；如果出现稳定差异，按 Plan 的「先记录实际四边和出现条件，另开改动再讨论容差」处理，不在本 PR 静默放宽。
- **聚焦输入框 + 输入法打开的活动窗口归属待验证。** 「标准 EditText」用例先 `clearFocus()`，「系统设置搜索框」用例可能仍处于聚焦且键盘打开的状态；`rootInActiveWindow()` 是否仍返回应用窗口，直接影响精确匹配能否找到目标。建议在设备测试里加一条「输入框聚焦、键盘可见」的记录，打印活动窗口的包名；如果是 IME 窗口，就把「只读活动窗口」的失败明确成已知限制，或另开改动讨论 `getWindows()` 过滤。
- **`标准 EditText` 用例的清理。** 第一例写入后由第二例清空，测试中途失败时输入框会留下固定串。加 `@After` / `try-finally` 清空输入框并结束 Activity，保证重复运行和「输入框本来就空」的前提稳定。
- **「过期编号」设备行的「无障碍树没有被读取」不可观测。** 真实 `AccessibilityTextInputSession` 不会暴露是否读过树；这条已由 JVM 假 session 的「编号不存在」覆盖。设备表可以删掉「树没有被读取」的断言，或改用记录调用的假 session。
- **`StopReason` 的追加位置表述。** 「若 PR7 尚未合并，PR10 只加 `UserStop` 之后的 `InputChannelUnavailable`」与关键实现的「追加」以及 PR6 已有的五个成员容易读成「紧挨 `UserStop` 插入」。改成「在现有成员末尾追加，不插到 PR6 / PR7 的成员之间」，避免枚举序号无谓变化。
- **`type_text` 输入键名再写死一句。** 在 `TypeTextExecutor` 签名旁写明工具 JSON 只有 `id` 和 `text`，模型不能指定 resource-id、bounds、focused 或输入法；PR13 负责解析，执行器只接收 `Int` 和 `String`。现在从签名和架构引用能推出来，但补一句更不容易被后续实现放宽。
- **设备测试失败信息不要打印真实界面文字。** 「系统设置搜索框」用 `ScreenDumper` 取的是真实 Settings 树；断言失败时只打印编号、resource-id、bounds 和计数，不打印 `text` / contentDescription / XML。计划已在「真实数据」检查仓库内容，但没有约束测试输出。
- **`AccessibilityTextInputNode` 的 `getChild` 空值。** `AccessibilityNodeInfo.getChild(i)` 可以返回 null；遍历时跳过 null，不要把它包成节点或直接解引用。`childCount` 和 `getChild` 之间树可能变化，也按同一规则处理。
- **`TextTargetTest` 补空串 `resourceId`。** 表里写「null 或空串都不要求 id」，现有用例只测了 null；加一条观察和候选 `resourceId = ""` 的组合，防止实现把空串当成有值。
- **取消用例的调度器。** `Dispatchers.Unconfined` 下 `withContext` 可能同步完成，取消不一定能被观察到；用一个会挂起的假 `TextInputSession`，或在 `runTest` 里先启动再取消，避免用例空转。
- **系统设置搜索历史。** 测试向真实 Settings 搜索框写入固定中文串，虽然随后清空，Settings 可能保留搜索历史。固定串不是真实界面文字，风险低；如果在意，测试后清空历史或改用本应用 `EditText` 覆盖同一路径。
- **静态检查命令补 APK 路径。** `apkanalyzer manifest print`、`aapt2 dump permissions`、`aapt2 dump xmltree` 都缺 `app/build/outputs/apk/debug/app-debug.apk` 参数；补上路径，命令可直接复制执行。

## 合并建议

修改后再合并

`type_text` 的工具契约、错误归属和跨计划命名已经对齐，但设备测试的安装/服务启用顺序、服务停用用例的可执行性，以及 PR13 对 `type_text` 复查和 `NoScreenChange` 的例外还没有写成可执行契约；`TextInputNode.text` 的读回方式也会直接影响主路径成功判定，先修正这些再合并。
