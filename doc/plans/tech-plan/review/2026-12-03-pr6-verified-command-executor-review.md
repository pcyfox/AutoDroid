# PR6 已验证命令执行器 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-03-pr6-verified-command-executor.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR 6」「工具与模型协议」「失败语义」「延迟预算」「数据模型」「模块」「屏幕模型」「停止原因」；PR4 的 `Observation` / `ObservationStore` / `Bounds`；PR7 的任务引擎与本地过程；PR13 的工具网关；PR5 的停止原因；PR11 / PR14 / PR16 的已验证应用与 `<queries>`；当前 `exec/RootShell`、`ShellRunner`、`ShellResult`、`task/StopReason`、`StopController`；2026-12-03 在本机上的 adb 核对（以只读为主，一次 `am start` 语法核对见日期行）
- 日期：2026-12-03
- 本次没有改方案；没有跑 Gradle 或设备测试。只做只读 adb 核对（`getprop`、`cmd display get-brightness`、`settings get`、`cmd media_session volume --get`、`dumpsys activity activities`、`cmd package resolve-activity`、`pm list packages`）；核对 `--activity-clear-top` 时一条 `am start` 实际打开了设置首页，已用 `am start -n com.autodroid.assistant/.ui.MainActivity` 恢复到核对前的应用前台，没有改设置、没有安装或卸载。

## 概览

风险等级：中

方案把 15 条命令、构建号、空 stdout 标志、tap 目标解析、启动应用、亮度、音量和错误映射收在一个执行器里，和架构 PR 6、PR4 的 `ScreenNode` 接得上；命令整行和 `cmd` 参数顺序经得起本机核对。按原文实现仍有两处必须改：`tap_node` 没有观察代次，旧编号在新观察里同号时会点到另一个节点；音量设备测试写当前已经是下限的 0，无法证明写入。其余是 PR7 / PR13 的映射口径、`<queries>` 和测试可执行性。

## 问题清单

### 旧编号在新观察里同号时没有代次检查

- 位置：`doc/plans/tech-plan/2026-12-03-pr6-verified-command-executor.md` 的「tap_node」第 1 步、「错误映射和检查位置」、「核心验证 / 设备测试」的 `TapDeviceTest`
- 问题：`tapNode(store, nodeId)` 只做 `store.node(nodeId)`，为 null 才返回 `NodeIdExpired`。PR4 的「编号与父编号」明确写：`replace` 之后旧编号查不到；如果新观察里恰好有同号节点，`node` 返回新节点；`ScreenNode` 不存 generation、expiry。架构「屏幕模型」写的是「替换后，旧编号的 `tap_node` 不执行」。PR13 的模型可以记住上一轮 tool 消息里的编号；复查观察替换 `store` 后，同一个编号在新屏幕上是另一个节点，前台包如果仍是同一个应用，`ForegroundMismatch` 不会触发，执行器会点下去。`TapDeviceTest` 的「切到桌面后的旧观察」期望的是前台包不一致：如果它没有重新 dump，测到的只是前台包；如果它重新 dump 了，旧编号可能在新观察里同号，测试的预期不成立。`CommandExecutorTest` 的「编号过期」也只覆盖 `node` 返回 null。PR7 的 `TaskEngineTest` 自己也写「旧编号查不到或指向新节点」。
- 风险：中；模型复用旧编号时会在同一应用的新界面上点到另一个节点，和架构的「旧编号不执行」相反
- 处理：必须改
- 修复：给 `tapNode` 增加期望观察代次。`ObservationStore` 暴露当前 `Observation.observationId`（PR4 已有这个字段），`CommandExecutor.tapNode(expectedObservationId, store, nodeId)` 在解析前比较；不相等返回 `NodeIdExpired`，不跑前台命令。PR7 传当前观察的 id，PR13 传最近一次发给模型的 `screenText` 所属观察 id；PR4 的「同号返回新节点」保留，但执行器不再接受旧代次。`CommandExecutorTest` 加一条：新观察同号节点 + 旧 `observationId` → `NodeIdExpired`，假 shell 里没有 `input tap`。设备测试在设置页 dump、切到桌面、重新 dump 后拿旧编号再试。

### 音量设备测试写下限是空操作

- 位置：同 Plan 的「核心验证 / 设备测试」的 `VolumeDeviceTest`，以及「音量」的 `setVolume`
- 问题：测试的第一步是「写范围下限」。2026-12-03 本机 `cmd media_session volume --stream 3 --get` 的当前值就是 0，范围 `[0..25]`；`setVolume(0)` 写入后读回 0，和测试前完全相同。`setVolume` 又约定「写入成功只看退出码，不读回」，所以如果 `--set` 实际是空操作、甚至命令没有改变音量，这条设备测试仍然通过。`CommandExecutorTest` 用假 shell 只能证明发出了 `--set 0`，不能证明设备真的改了。
- 风险：中；音量写入在真机上没有可失败的检查，PR6 会在没有验证写入的情况下宣布完成
- 处理：必须改
- 修复：设备测试写一个与测试前当前值不同的合法值，例如当前值不等于 `minimum` 时写 `minimum`，等于 `minimum` 时写 `minimum + 1`（本机写 1），读回必须等于该值；再把测试前的值写回并读回确认。测试里记录「测试前值」和「写入值」两个数，断言两者不同；不要只写范围下限。若范围只有一个值，这条测试记未覆盖，不能算通过。

### `openSettings` 的成功判定没有落到执行器，设备测试也看不到 `Status: ok`

- 位置：同 Plan 的「命令表」`open_settings` 行、「核心验证 / 设备测试」`OpenSettingsDeviceTest`、「核心验证 / JVM 测试」`CommandExecutorTest`
- 问题：`open_settings` 的 `allowsEmptyStdout=false`，`openSettings()` 只经过 `commandError`（退出 0 + 非空 stdout 就算成功）。`OpenSettingsDeviceTest` 却要求「输出里有 `Status: ok`」，`CommandExecutorTest` 也列了「打开设置成功、输出没有 `Status: ok`」，但 `openSettings()` 返回 `ExecResult<Unit>`，设备测试拿不到 stdout；JVM 测试那一行也没有写预期结果。`start_activity` 明确要求 stdout 含 `Status: ok`，`open_settings` 没有同样的检查。`am start -W` 成功时退出 0，行为上大概率没问题；但 Plan 写的成功文本和测试口径不一致，按当前 API 无法验证。
- 风险：低；测试表写了一个执行器 API 看不到的断言，`open_settings` 的成功文本没有落到实现
- 处理：建议修
- 修复：二选一并写清。要么把 `openSettings` 的成功条件写成和 `start_activity` 一样：退出 0、stdout 非空且含 `Status: ok`，否则 `CommandFailed`，`CommandExecutorTest` 用假 shell 覆盖「有 `Status: ok`」和「无 `Status: ok`」两条，`OpenSettingsDeviceTest` 只断言前台是 `com.android.settings` / `SettingsHomepageActivity` 或 dump 标题；要么只用退出码判定，删掉两处 `Status: ok` 断言，并在 Plan 里写明 `open_settings` 不检查输出文本。

### `resolve_activity` 实际是两行，JVM 测试没有覆盖 `parseResolvedComponent`

- 位置：同 Plan 的「已验证应用」第 3 步、「关键实现」第 4 条、「核心验证 / JVM 测试」的 `CommandOutputTest`
- 问题：2026-12-03 在本机 `cmd package resolve-activity --brief com.google.android.deskclock` 的 stdout 是两行：`priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true` 和 `com.google.android.deskclock/com.android.deskclock.DeskClock`。Plan 写的是「输出里必须有一行形如 `<包名>/<组件>`」，设计上是对的，但 `CommandOutputTest` 没有 `parseResolvedComponent` 的成功用例，`CommandExecutorTest` 只列了「解析不到组件」。如果实现取第一行或整串匹配，`launchApp` 会对两个已验证应用都返回 `AppNotVerified`；`LaunchAppDeviceTest` 能抓到，但 JVM 测试先漏掉。
- 风险：中；命令目录和解析器的接口在真实输出形状上没有单测，启动应用的回归只能在设备上发现
- 处理：建议修
- 修复：`CommandOutputTest` 加三条：两行真实形状取到组件；`No activity found` 返回 null；`com.autodroid.assistant/.ui.MainActivity` 简写通过。`CommandExecutorTest` 的假 shell 用两行输出跑一次 `launchApp` 成功，再跑一次 `No activity found` 得到 `AppNotVerified`。

### PR7 的亮度 / 音量停止原因映射没有生产者

- 位置：同 Plan 的「亮度」「音量」和「错误与停止原因」表
- 问题：Plan 写「PR7 的本地亮度说法在预检时读到 `1`，按 `ArgumentOutOfRange` 停止」「PR7 的本地音量说法在预检时读不到范围，按 `CommandFailed` 停止」，表格把 `AutoBrightnessOn`、`BrightnessOutOfRange`、`VolumeOutOfRange` 的 PR7 列都写成 `ArgumentOutOfRange`。PR7 Plan 的「范围与边界」明确本 PR 只有 `OpenWlan`，`{n}` 参数、亮度 / 音量 / 静音过程都不在 PR7；PR7 的「错误映射」也写 `AppNotVerified`、`AutoBrightnessOn`、亮度或音量越界「本 PR 不产生」。PR14 Plan 进一步写 `ArgumentOutOfRange` 在本 PR 仍没有生产者，`{n}` 说法移到 PR14 之后的独立过程 PR。PR6 把生产者写给 PR7，和两份 Plan 冲突。
- 风险：中；实现者会以为 PR7 要接亮度 / 音量，或以为 `ArgumentOutOfRange` 在 PR7 已有生产者；跨 Plan 的责任不清
- 处理：建议修
- 修复：把这三行和「亮度」「音量」两节的「PR7」改成「后续本地亮度 / 音量过程（PR14 之后）」；写明 PR7 只跑 `OpenWlan`，不产生 `AutoBrightnessOn`、`BrightnessOutOfRange`、`VolumeOutOfRange`、`ArgumentOutOfRange`。PR7 的映射表保持「本 PR 不产生」。

### 架构的 `<queries>` 要求没有落点

- 位置：同 Plan 的「范围与依赖」和「边界」；对照架构「数据模型」和 PR11 / PR16
- 问题：架构写「`<queries>` 列出已经写进已验证应用清单的包名，另加 `android.speech.RecognitionService` 和 `android.intent.action.TTS_SERVICE` 两条 intent 查询」。PR6 明确「不改 `AndroidManifest.xml`、不加 `<queries>`」，PR11 也「不新增 `<queries>`」，PR16 只加两条 speech / TTS 查询。这样最终 APK 的 `<queries>` 里没有时钟和 AutoDroid 的包名，架构的这条清单要求没有实现者。`launch_app` 走 root shell，功能上不需要包可见性，但架构文字和 Plan 的边界直接矛盾。
- 风险：中；架构和实现清单不一致，审查时无法判断 `<queries>` 是漏了还是被有意取消
- 处理：建议修
- 修复：二选一并在 Plan 里写明。要么 PR6 的清单加两个 `<package android:name="com.google.android.deskclock" />` 和 `com.autodroid.assistant`（功能上无影响，但本 PR 就改了 `AndroidManifest.xml`，需同步「不改清单」的边界）；要么把架构「数据模型」的 `<queries>` 句改成「已验证应用由 root shell 启动，不放进 `<queries>`；`<queries>` 只保留 PR16 的识别和 TTS 两条 intent 查询」。不要让 PR6、PR11、PR16 都写「不加」，而架构仍要求加。

### `InvalidArgument` 在 PR13 没有对应的 `ToolErrorKind`

- 位置：同 Plan 的「错误与停止原因」表；PR13 的「工具网关契约 / 错误分类」
- 问题：PR6 的 `ExecError` 有 `InvalidArgument`，映射表把它和 `TargetNotClickable`、`EmptyBounds` 一起写成 PR13「工具错误；第二次 `RepeatedFailure`」。PR13 的 `ToolErrorKind` 表只有 `invalid_arguments`（网关自己的参数校验），没有执行器 `InvalidArgument` 的映射；`ToolGatewayTest` 的错误映射清单也没有它。`InvalidArgument` 目前只有 `swipe` 会产生，而 PR13 明确 `swipe` 不是工具、不调用执行器的 `swipe`，所以这个错误名到不了 PR13。
- 风险：低；双向契约只写了一边，PR13 的实现者看到 PR6 表会去找一个不存在的映射
- 处理：建议修
- 修复：把 PR6 表里 `InvalidArgument` 的 PR13 列改成「不产生（`swipe` 不是工具，PR13 不调用）」；如果以后要让模型滑动，另开 PR，同时在 PR13 的 `ToolErrorKind` 和测试清单里加对应项。`TargetNotClickable` / `EmptyBounds` 仍保留 PR13 映射。

## 正向亮点

- 15 条命令的整行、`cmd` 参数顺序和空 stdout 标志都按本机核对写：`cmd display help` 的 `set-brightness BRIGHTNESS [--id] [--unit]`、`cmd media_session` 的 `--set INDEX`、`get-brightness --unit percentage` 的 float、`settings get system screen_brightness_mode` 的 `1`、`volume is 0 in range [0..25]`、`ResumedActivity: ActivityRecord{...}` 都和 Plan 一致；`resolve_activity` 的 `No activity found` 退出 0 也已核对。
- `tap_node` 的目标解析写全了：最近可点击祖先、父编号缺失 / 环、空 bounds、包名为 null、前台读不到 / 不一致、`CommandFailed` / `CommandTimeout` / `Cancelled`，并且不接受坐标、不读 `wm size`、不重试；`ForegroundUnavailable` / `ForegroundMismatch` 按 `NodeIdExpired` 映射，和架构一致。
- `launch_app` 只接受 `VerifiedApps` 的两个包，`resolve_activity` 同时回答安装和启动入口，`open_settings` 不混进应用清单；`render` 只接受整数、清单包名和校验过的组件，渲染后检查残留占位符，注入面很小。
- `RootShell` 仍是唯一 shell：执行器接 `ShellRunner`，`exec` 不 import `task`，不写操作日志，不实现 `type_text` / `get_screen` / `done`，不加权限和运行时依赖；构建号是每个入口的第一道检查。
- JVM / 设备测试和失败判定覆盖了大部分拒绝：目录 id 集合、空 stdout、构建号、前台包、亮度模式、音量范围、启动、滑动；`风险与决策` 把新命令按候选处理、`Build.DISPLAY` 未核对、测试夹具命令不进产品都写明了。

## 可选改进（非阻塞）

- `rg` 的 `\|` 是 Markdown 表格转义，ripgrep 里 `|` 才是交替。手工检查写成 `rg -n 'input |settings |cmd |dumpsys |pm |am start|monkey ' app/src/main`，或把命令放进 fenced block；否则这条「命令字符串集中」的守卫会按字面 `|` 匹配，什么都查不到。
- `exec` 引用 `perception` 的 `ScreenNode` / `ObservationStore`，而 PR4 的 `ScreenDumper` 又引用 `exec.ShellRunner`，形成 `exec ↔ perception` 包循环；架构「模块」图只有 `TOOL --> PERC` / `TOOL --> EXEC`，没有 `EXEC --> PERC`。可考虑把 `ObservationStore` 放到 `task`（PR4 已说移动不改变行为），或在 `exec` 定义一个只含 `node(id)` 的小接口；不改也能编译，但边界图和代码不一致。
- 「都是本 PR 有生产者」这五个 `StopReason` 的表述不准：PR6 生产的是 `ExecResult` / `ExecError`，`BuildMismatch`、`NodeIdExpired`、`AppNotVerified`、`CommandTimeout`、`CommandFailed` 的停止行由 PR7 / PR13 写。改成「本 PR 定义执行器错误，PR7 / PR13 映射；为避免重复添加，本 PR 先加入成员」。
- `BrightnessDeviceTest` 在自动亮度为 `1` 时断言「亮度读回不变」；自动亮度会随环境光调整 slider 值，前后两次读可能差几个百分点。`CommandExecutorTest` 已经覆盖「不发写命令」，设备上更稳的断言是 `AutoBrightnessOn` 且模式仍为 `1`，亮度只做记录或带容差。
- 「手工检查」里的「调用 `setBrightness(40)`」「读范围，写到下限」「设置页执行 `swipe`」没有 PR6 的界面入口，只能靠设备测试或 `adb shell`；同样「跑完设备测试后看 `files/logs/ops.jsonl`」在 `connectedDebugAndroidTest` 卸载应用后文件已经不在。把这几行改成设备测试里的断言，或在 `finally` / 重装后明说读的是哪一份日志。
- `PressKeyDeviceTest` 把 `bitpit.launcher` 写进断言。它是设备测试，不是产品代码，但架构「与本机现状的边界」不把桌面包写进产品；若要更稳，用 `RoleManager.ROLE_HOME` 或先读当前 launcher 再断言，避免换机时误报。
- `read_brightness` 的 `--unit percentage` 已由构建号锁定，`cmd display help` 也写明单位；如果以后有人把 `--unit` 改掉，返回的 `[0,1]` 浮点会落进 0–100 的合法区间（`0.5` 取整成 1），不会报 `BrightnessReadInvalid`。构建号检查已经挡住跨构建变化，这一条只是提醒：解析器目前不校验单位，只校验范围。

## 合并建议

修改后再合并

两处必须改都在主路径上：`tap_node` 缺观察代次，旧编号同号会点到新界面的另一个节点；音量设备测试写当前已是下限的 0，无法证明写入。其余是 PR7 / PR13 的映射口径、`<queries>` 和测试可执行性，改完这些句子就可以按这份合并 Plan 实现，不必再拆 Coding Plan。
