# PR5 安全闸 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-03-pr5-safety-gate.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「屏幕模型」「任务状态机 / 停止原因」「失败语义」「安全与隐私」「数据存放、保留与删除」「API / 接口」（`SafetyGate`、`SafetyVerdict`、`Observation`、`ScreenNode`）「PR Plan / PR 5」；`2026-12-03-pr4-dump-perception.md`（`Observation`、`ScreenNode`、`isHollow`、`ScreenDumper`）、`2026-12-03-pr6-verified-command-executor.md`（执行器错误与停止原因映射）、`2026-12-03-pr7-tier1-task-engine-wlan.md`（观察、安全闸与去文字的调用顺序）、`2026-12-03-pr10-text-target-resolution.md`（`InputChannelUnavailable`）、`2026-12-03-pr13-tool-gateway-cloud-loop.md`（`observe()`、`screenText`、安全闸拒绝）；当前 `task/StopReason.kt`、`log/LogEvent.kt`、`log/LogLine.kt`、`AutoDroidApp.kt`、`ui/MainActivity.kt`、`app/build.gradle.kts`、`AndroidManifest.xml` 和 JVM 测试；AOSP `AccessibilityNodeInfoDumper` 的 `<node>` 属性写法和 `uiautomator dump` 的输出形状
- 日期：2026-12-03
- 本次没有改方案；没有运行 Gradle、设备测试、安装或任何改变手机状态的命令，只做了只读代码 / 文档核对和 AOSP dump 格式的来源核对

## 概览

风险等级：中

方案把 PR5 收成一个纯本地的 `SafetyGate`：判定顺序按架构「屏幕模型」的六步展开，新增六个有生产者的停止原因，锁屏去文字做成只对锁屏观察生效的纯函数，生产代码不 dump、不执行、不写日志、不停任务，JVM 测试用合成节点，PR 边界和跨计划命名基本对齐。按原文不能直接合并：PR5 与 PR7 对「判定、去文字、存储」的先后写法相反，锁屏 Deny 路径上 `withoutNotificationText()` 实际上不会执行；通知栏手工核对写的是 `grep resource-id`，会把整行通知标题和正文打印出来；JVM 用例表没有写清密码 / 支付 / `NodeLimit` 行所需的非 SystemUI 包名和更早步骤的前置条件，若干用例到不了声称的分支。

## 问题清单

### 锁屏去文字在 PR7 的 Deny 路径上不会执行

- 位置：`doc/plans/tech-plan/2026-12-03-pr5-safety-gate.md` 的「核心设计 / 位置与调用顺序」第 3、4 步和「风险与决策 / 锁屏去文字的调用点」；`doc/plans/tech-plan/2026-12-03-pr7-tier1-task-engine-wlan.md` 的「观察、安全闸与动作」第 3、4 步和第 210 行
- 问题：PR5 规定 PR7 的顺序是「`assess` → `store.replace(observation.withoutNotificationText())` → 按 verdict 停止或继续」，也就是先做去文字再处理 `Deny`。PR7 的第 3 步写「`Deny` 按返回的原因停止，不写观察行，不发任何命令」，第 4 步才 `store.replace(...)`；带 `element:lockscreen` 且含通知标题 / 正文的锁屏观察（非空壳）在判定第 2 步返回 `Deny(SensitiveLockscreen)`，因此在第 3 步返回，第 4 步的去文字不会执行。PR7 第 210 行又写「每份观察都按 PR5 的顺序处理：先判定、再去文字、再存储」，与第 3、4 步自相矛盾。结果是 `withoutNotificationText()` 在唯一会删节点的锁屏路径上不执行，只在测试里被调用；架构「屏幕模型」把「分类之后的观察不得仍带通知标题和正文」写成安全不变量，PR5 的风险一节把它降成「防御纵深」，PR5 还写「PR7 的验收要检查存储里没有 `android:id/title` 和 `android:id/text`」，但 PR7 的 Plan 只有第 210 行的设计陈述，没有对应的验收行。
- 风险：中；锁屏通知标题和正文在 Deny 路径上仍留在内存中的观察里，架构的安全不变量没有落地；PR5 和 PR7 对共享调用顺序各写一套，后续实现可能按 PR7 的步骤永久漏掉去文字；如果以后有人在停止前读取或保存这份观察，就会泄漏。
- 处理：必须改
- 修复：把 PR5 的「位置与调用顺序」改成「`assess` 之后、处理 verdict 之前立即 `val redacted = observation.withoutNotificationText()`；`Deny` 用 `redacted` 走停止路径，`Allow` 才 `store.replace(redacted)`」，并让 PR7 的「观察、安全闸与动作」第 3、4 步按同一顺序改，`Deny` 不再在去文字之前返回。把「PR7 的验收要检查存储里没有 `android:id/title` 和 `android:id/text`」写进 PR7 的「核心验证」，并在 PR5 的 JVM 测试里加一条「锁屏 `Deny` 之后观察已去掉 title/text」的用例。

### 通知栏手工检查的 `grep resource-id` 会打印整行通知文本

- 位置：`doc/plans/tech-plan/2026-12-03-pr5-safety-gate.md` 的「核心验证 / 设备检查」通知栏行、该节第 2 条「通知栏那份 XML 只在本机 grep resource-id……通知正文不打印」和「核心验证 / 失败判定」的「测试输出或日志出现控件文字」；`doc/plans/tech-plan/2026-12-03-pr4-dump-perception.md` 的「命令」段
- 问题：`uiautomator dump` 的 XML 每个 `<node>` 一行，`text`、`content-desc`、`resource-id` 是同一个开始标签的属性（AOSP `AccessibilityNodeInfoDumper.dumpNodeRec` 逐个写这些属性）。`grep resource-id` 会把整行打印出来，包含通知标题和正文；如果按 PR4「命令」段一起做 `run-as ... head -c 200 cache/ui-dump.xml` 的可读性检查，也会打印 XML 文本。PR5 同时写「通知正文不打印」和「测试输出出现控件文字，PR5 都不算完成」，按原文执行会自我矛盾，并让通知文字出现在终端或执行记录里。
- 风险：中；通知正文在验证过程中被打印，违反本 PR 的隐私约束；虽然不进仓库、不进测试数据，仍是计划自己引入的泄漏路径。
- 处理：必须改
- 修复：把命令写成只取属性，例如 `grep -o 'resource-id="[^"]*"'` 或 `sed -n 's/.*resource-id="\([^"]*\)".*/\1/p'`；明确「不执行 PR4 命令段的 `run-as head -c 200`，不 `cat` XML」，只在本机看 resource-id 列表，确认两个标记后立即删除。把这条命令和「不打印 text / content-desc」写进设备检查行。

### JVM 用例的输入没有写清更早步骤的前置条件

- 位置：`doc/plans/tech-plan/2026-12-03-pr5-safety-gate.md` 的「核心验证 / JVM 测试」表：`密码·无文字`、`密码优先`、`支付·词表`、`支付·大小写`、`支付·desc`、`支付·子串`、`支付·字段`、`上限·201`、`上限·顺序`；以及 `无包名`、`全 SystemUI`
- 问题：`assess` 第 4 步先看包名，第 5–7 步才看密码、支付和节点上限。上表这些行只写了「有文字」「`password=true`」「词在 `text`」「201 个节点」，没有写非空且不等于 `com.android.systemui` 的包名；如果测试节点按 `ScreenNode` 的缺省用 `packageName = null`，第 4 步会先返回 `ScreenUnclear`，到不了 `SensitivePassword`、`SensitivePayment` 或 `NodeLimit`。反过来，`无包名` 和 `全 SystemUI` 两行预期都是 `ScreenUnclear`，但没写「无通知栏标记」；如果合成节点带了 `notification_stack_scroller` 或 `expandableNotificationRow`，第 3 步会返回同样的 `ScreenUnclear`，用例通过却没有验证第 4 步的包名规则。表里唯一的全局约束只覆盖空壳（「每个用例至少含一个非空 `text` 或 `clickable=true` 的节点」），没有覆盖包名和通知栏标记。
- 风险：中；核心目标 2「用合成节点把每个分支固定下来」里，密码、支付、`NodeLimit` 和包名四条分支的用例可能跑不到目标步骤，或者由错误的更早步骤通过，验证结果不能证明判定顺序和分支。
- 处理：必须改
- 修复：在表前加一条统一约定：「除专门测包名的两行外，所有用例默认 `packageName = "com.android.settings"`（或另一个非 `com.android.systemui` 的包）；除 `锁屏`、`锁屏·子串`、`锁屏优先`、`通知栏·scroller`、`通知栏·row` 这几行按名称保留对应标记外，其余用例的节点不带 `element:lockscreen`、`notification_stack_scroller`、`expandableNotificationRow`。」并在 `无包名` / `全 SystemUI` 行的输入里明确写「无锁屏 id、无通知栏标记」，在密码、支付、上限各行补上包名。

## 正向亮点

- 判定顺序逐条对齐架构「屏幕模型」：空壳、锁屏、通知栏、包名、密码、支付、`NodeLimit`、`Allow`，没有重排；空壳直接复用 PR4 的 `isHollow`，不另写一份；`NodeLimit` 放在所有拒绝规则之后，并用「锁屏优先」「通知栏优先」「密码优先」「上限·顺序」四条用例固定先后关系。
- `NodeLimit` 的数值和计数口径清楚：`NODE_LIMIT = 200`，`nodes.size > 200` 才拒绝，正好 200 放行；计数覆盖全部解析节点（含不可点击、无文字、空 `bounds`），不按 `clickable` 截断，和架构「不按可点击节点截断」一致；112 个节点约 1.8 倍余量。
- `StopReason` 的边界干净：只加本 PR 能生产的六个成员，`isFailure` 全为 false，与架构「停止原因」表的终态列一致；`DumpFailed` 留给 PR7、`InputChannelUnavailable` 留给 PR10、模型侧原因留给 PR12 / PR13，日志格式和 `StopController` 都不改。
- 锁屏规则符合架构：只认 `resource-id` 里的 `element:lockscreen`，明确「没有这个 id 不等于看不清」，全 SystemUI 且没有锁屏 id 的树走 `ScreenUnclear`，并写了 `element:lockscreen` 改名时先看到等价 id 再加、不猜名字的处置。
- 去文字函数是纯函数且范围收得住：只在有锁屏标记的观察上删 `android:id/title` / `android:id/text`，非锁屏原样返回 `this`，不删通知容器、不重新编号、不改 `observationId`，并有一条「普通界面的同名 id 不动」的反例。
- PR 边界干净：生产代码不 dump、不执行、不写日志、不停任务、不碰 Android 类，`SafetyGate` 只接收 `Observation` 返回 `SafetyVerdict`；JVM 测试全部用合成节点，设备测试只断言编号、resource-id、节点数和判定结果，不打印控件文字。
- 支付词表和匹配范围写得具体：取架构的最小十词，只扫 `text` 和 `contentDescription`，大小写不敏感、子串匹配，不扫 `resourceId` 和包名，并把「帮助页误停是安全的一侧」写进风险。

## 可选改进（非阻塞）

- 「200 是架构给的数」不准确：架构写的是「上限实现时定在 200 附近，见待验证」，本 Plan 取 200。建议改成「架构给的是 200 附近，本 Plan 取 200；本机 112 个节点约 1.8 倍余量」，避免后来的人把 200 当成架构写死的数。
- `SafetyGateDeviceTest` 只写了「用 PR4 的 `ScreenDumper` 取一次真实锁屏观察」，没有写 `RootShell.ensureRootShell()`、`targetContext.cacheDir` 和 `ScreenDumper` 的构造；建议照 PR4 的 `ScreenDumperDeviceTest` 补上，否则设备测试可能在断言前就因为 root 或 dumper 没准备好而失败。
- `withoutNotificationText` 删除节点后，保留节点的 `parentId` 可能仍指向被删的 title / text 节点。锁屏 `Deny` 之后没有 `tap_node`，当前无害；建议在 KDoc 里写明「删过的观察只用于存储 / 防御，不再用于点击」，或同时清掉指向被删节点的 `parentId`。
- `LockscreenRedaction` 的 `LOCKSCREEN_ID_MARKER` 和 `SafetyGate` 的锁屏子串是同一个 `element:lockscreen`；建议只留一个常量，避免以后改 id 时两处漂移。
- 「PR4 实现时的设备观察会给出各类界面的真实节点数」说得比 PR4 的验证范围大：PR4 的设备测试只覆盖应用主界面，112 个节点来自架构对设置首页 / Internet 页的测量。建议改成「按架构的 112 个节点和 PR4 的设备观察复核」。
- 支付词表「就是架构列出的十个词，一个不多」与架构「至少包括」的措辞不一致；建议改成「本 Plan 取架构列出的十个词作为最小表」，说明这是选择而不是架构的上限。
- 通知栏规则只覆盖完整下拉：部分可见的通知栏如果只剩 SystemUI 状态栏会由第 4 步兜住，heads-up 或悬浮通知如果既不带两个 resource-id、又和 app 节点混在一起，第 3、4 步都不会命中。架构的「待验证」也只写了完整下拉；建议在同一轮设备检查里各记录一次部分下拉和一条 heads-up 的 dump 组成，确认两个标记是否出现，把结果留在执行记录里，不据此新增第 3 步之外的规则。
- PR13 的 `screenText(observation)` 没有写明取 `assess` 前的原观察还是 `store` 里的 redacted 副本。锁屏观察一定被 `Deny`、非锁屏时去文字是恒等，当前模型载荷不会不同；建议在 PR13 的 `observe()` 里返回 redacted 观察并传给 `screenText`，把「模型载荷只来自 redacted 观察」写成显式契约，避免以后新增去文字规则时绕过。

## 合并建议

修改后再合并

判定顺序、停止原因边界、锁屏 / 通知栏 / 密码 / 支付 / `NodeLimit` 规则和 PR 边界都对得上架构，但锁屏去文字在 PR7 的 Deny 路径上不会执行、通知栏手工检查会打印通知正文、JVM 用例缺少包名和更早步骤的前置条件；先把这三处调用顺序和验证写法改清楚，再合并。
