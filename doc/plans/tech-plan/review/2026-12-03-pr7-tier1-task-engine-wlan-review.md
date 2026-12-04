# PR7 第一档任务引擎与 WLAN 过程 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-03-pr7-tier1-task-engine-wlan.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「总体结构 / 进程与线程」「模块」「一次任务的时序」「本地技能命中」「任务状态机」「停止原因」「屏幕模型」「工具与模型协议」「本地技能」「首次使用检查」「设置」「数据存放、保留与删除」「失败语义」「延迟预算」「API / 接口」「可观察性」「数据模型」「PR Plan / PR 7」「Key Decisions 12、13、14、18、21、22」；`2026-12-02-pr3-local-log-stop-delete.md`、`2026-12-03-pr4-dump-perception.md`、`2026-12-03-pr5-safety-gate.md`、`2026-12-03-pr6-verified-command-executor.md`、`2026-12-03-pr13-tool-gateway-cloud-loop.md`、`2026-12-03-pr15-floating-ball.md`、`2026-12-03-pr16-push-to-talk-tts.md`；当前 `task/StopController.kt`、`task/StopReason.kt`、`data/LocalData.kt`、`data/LocalDataEraser.kt`、`log/LogEvent.kt`、`log/LogLine.kt`、`log/UncaughtExceptionLogger.kt`、`AutoDroidApp.kt`、`exec/RootShell.kt`、`probe/DeviceProbe.kt`、`ui/MainActivity.kt`、`ui/SettingsActivity.kt` 及现有 JVM / androidTest
- 日期：2026-12-03
- 本次没有改方案；没有运行 Gradle、测试或设备，只做了只读源码与文档核对。WLAN 选择器的 2026-12-02 / 12-03 设备事实按计划已记录处理，未重新上机核对（未复核）。

## 概览

风险等级：中

方案把第一档收在 `TaskEngine`、`OpenWlan`、说法文件和任务页上，状态枚举与架构的十个值逐字一致，`TaskEngine` 由 `Application` 持有、`start` 用 `appScope.async(taskDispatcher)`、停止把 `Shell.close()` 投到专用 `stop` 单线程，`start` / `startProcedure` / `stop` 以及 `lastTerminal` / `progress` 也接得上 PR13、PR15、PR16 的后续扩展；范围没有提前做模型、TTS、悬浮球或无障碍观察。按原文实现仍有五处必须改：任务终态后设置页的「删除本机数据」会一直禁用；安全闸 `Deny` 在去文字之前返回，锁屏通知正文的去文字函数在唯一需要它的路径上不执行；预算边界和过期编号的两组引擎测试产生不了所声明的状态；架构 PR7 要求覆盖「过期编号的第一次和第二次」，计划把它整个留给 PR13；「退到后台不取消任务」只有目标没有检查。另有收尾原因口径、`DeviceProbe` 的副作用和坏说法文件被覆盖三处建议修。改完这些句子后可以按合并 Plan 实现，不必再拆 Coding Plan。

## 问题清单

### 任务终态后「删除本机数据」会一直禁用

- 位置：`doc/plans/tech-plan/2026-12-03-pr7-tier1-task-engine-wlan.md` 的「界面」`SettingsActivity` 段（第 282 行）、「风险与决策 / 终态保留到下一次 `start`」（第 457 行）、「核心验证 / 设备检查」的「回归」行（第 424 行）
- 问题：计划规定「任务不是 `Idle` 时禁用『删除本机数据』」，同时规定终态在枚举里一直保留到下一次 `start` 才换成 `CheckingDevice`。两者合起来，第一次任务结束后 `state` 是 `Completed` / `Stopped` / `Failed`，不是 `Idle`；`stop()` 在终态又直接返回，所以删除按钮会一直禁用，只有 force-stop 进程把状态重置成 `Idle` 才能再删。架构「设置」把「删除本机数据」列为第一档功能，「数据存放、保留与删除」也把它当唯一的删除入口；PR3 的 `LocalDataEraser` 已经实现，本计划这一句把它关掉了。计划自己的「回归」行还要求「删除仍正常」，按这个条件执行会失败。
- 风险：中；使用者在跑过一次任务后无法删除密钥、日志和已验证说法，隐私功能被永久挡住；验收表的回归行与界面条件自相矛盾
- 处理：必须改
- 修复：把禁用条件改成「任务正在运行」，即 `state` 是 `CheckingDevice`、`Observing`、`ExecutingLocalSkill`、`Stopping`（PR13 之后还有 `RequestingModel`、`ExecutingTool`）时禁用；`Idle` 和三个终态都允许删除。补一条设备检查：任务 `Completed` 后回到设置页，「删除本机数据」仍可点并成功清掉 `files/skills`。

### 安全闸 `Deny` 在去文字之前返回，锁屏通知正文没有去文字

- 位置：同文件的「观察、安全闸与动作」第 3、4 步（第 197–198 行）和第 210 行「每份观察都按 PR5 的顺序处理：先判定、再去文字、再存储」
- 问题：第 3 步 `SafetyGate.assess(observation)` 的 `Deny` 分支「按返回的原因停止」，第 4 步才 `store.replace(observation.withoutNotificationText())`。带 `element:lockscreen` 且含 `android:id/title` / `android:id/text` 的观察一定在第 3 步以 `Deny(SensitiveLockscreen)` 返回，第 4 步不会执行；而普通界面本来就没有锁屏标记，`withoutNotificationText()` 原样返回。结果这个函数在产品路径上一次都不会删节点，只在测试里被调用。PR5 的计划要求「`assess` 之后、处理 verdict 之前立即去文字，`Deny` 用去文字后的观察走停止路径」，PR5 的评审也已经把这条列为 PR7 的必改；架构「屏幕模型」把「分类之后的观察不得仍带通知标题和正文」写成安全不变量。PR7 的「核心验证」也没有 PR5 要求的「存储里没有 `android:id/title` 和 `android:id/text`」验收行。
- 风险：中；去文字在唯一会命中的锁屏路径上不执行，计划第 210 行的安全声明不成立；当前停止路径不再读这份观察，所以不会立刻上传或写日志，但以后任何在停止前保存、打印或上传观察的改动都会带回通知正文
- 处理：必须改
- 修复：在 `assess` 返回后、按 `verdict` 分支之前执行 `val redacted = observation.withoutNotificationText()`；`Deny` 用 `redacted` 走停止路径，`Allow` 才 `store.replace(redacted)`。在核心验证加一条：锁屏 `Deny` 之后用于停止的观察里没有 `android:id/title` 和 `android:id/text` 节点（可与 PR5 的 JVM 测试共用）。

### 预算边界的引擎测试产生不了 `ObservationLimit`

- 位置：同文件的「预算」（第 233 行）、「核心验证 / JVM 测试」的 `TaskEngineTest` 预算边界和终态原因两行（第 389–390 行）
- 问题：计划把引擎测试的上限缩成 `newBudget = { TaskBudget(2, 1) }`，并期望「引擎分别以 `ObservationLimit`、`ActionLimit` 停止」。按计划自己的顺序「先查动作预算」：观察 1 → 动作 1 → 观察 2 之后，过程再要动作时 `canAct()` 是 `1 < 1` 为假，先返回 `ActionLimit`，`canObserve()` 永远不会被问到；`ObservationLimit` 到不了。默认 27 / 25 下本地 WLAN 过程也不会出现：每轮是「一次观察 → 一个动作或终态」，观察数 = 动作数 + 1，最多 5 次观察 / 4 次动作，动作数先到 25 的 `ActionLimit`，观察数到不了 27。所以「每个原因一条」里的 `ObservationLimit` 也没有任何可运行用例。
- 风险：中；一个写进状态表和核心验证的终态原因无法按计划产生，测试要么被删掉，要么实现时临时加一个只有测试用的过程注入点；架构 PR7 要求覆盖观察和动作上限的边界，这一条会落空
- 处理：必须改
- 修复：拆成两个夹具：`TaskBudget(2, 1)` 覆盖 `ActionLimit`；`TaskBudget(2, 2)` 覆盖 `ObservationLimit`（观察 1、动作 1、观察 2 之后动作待执行时 `canObserve()` 为假）。或者加一个测试专用、只观察不动作的过程；同时在「预算」一节写明默认 27 / 25 下本地过程只可能触发 `ActionLimit`，`ObservationLimit` 是防御性原因。

### 过期编号的引擎测试没有注入点，且与架构 PR7 的第一次 / 第二次要求冲突

- 位置：同文件的「执行器的结果 / 过期编号」（第 225 行）、「核心验证 / JVM 测试」的 `TaskEngineTest` 过期编号和动作后替换两行（第 391–392 行）；`doc/架构/V1.0/AutoDroid-应用架构.md` 的 PR 7 说明（第 1122 行）
- 问题：`OpenWlan` 的编号都从当前传入的观察里选，`startProcedure` 只接受注册过的过程名，`runTask(procedure)` 是私有方法，`TaskEngine` 的构造参数里没有 `procedure` 或 `LocalProcedure` 注入点，`ObservationStore` 是 final 类。因此 `TaskEngineTest` 的「用当前观察里不存在的编号走一次」没有产生路径；引擎层唯一能产生 `NodeIdExpired` 的方式是让假 `dumpsys` 返回与目标节点不同的前台包（`ForegroundMismatch`），计划没有这样写。同一张表的「动作后替换」也有同样的问题：如果新观察仍然有 1..N 的节点，旧编号会解析成新节点，执行器会走前台包核对并点击，假 shell 里就会出现 `input tap`，和「旧编号查不到、没有 `input tap`」的预期相反；必须让新观察的节点数少于旧编号，才能成立。另外架构 PR7 明确要求「单元测试覆盖……过期编号的第一次和第二次」，计划第 225 行和测试行都说第一档没有第一次 / 第二次、留给 PR13；这是对架构验收项的偏离，计划没有在「风险与决策」里记录需要同步架构。
- 风险：中；一个必须覆盖的终态原因和架构 PR7 的验收项没有可运行用例；实现者要么加临时测试接口，要么跳过；动作后替换的断言可能因编号复用而误判
- 处理：必须改
- 修复：二选一并写清：给 `TaskEngine` 加一个测试可见的过程注入点（例如 `runTask` 接受 `LocalProcedure`，或 `startProcedure` 查一个可替换的注册表），用返回不存在编号的过程测引擎层 `NodeIdExpired`；或者把引擎层用例改成 `ForegroundMismatch`，不存在编号的用例留在 `CommandExecutor.tapNode` 直接调用（现有的「动作后替换」行）。「动作后替换」的新观察要明确少于旧编号或前台包不同，保证没有 `input tap`。同时把架构 PR7 的那句改成「本地过程第一次即停；第一次 / 第二次规则属于 PR13」，或在计划里注明架构该行已被本 PR 的语义取代。

### 旋转和退到后台的验证不能证明目标

- 位置：同文件的「核心目标 2」（第 25 行）、「核心验证 / 设备检查」的「旋转」行（第 418 行）和「命令」的旋转命令（第 443 行）、「失败判定」（第 452 行）
- 问题：核心目标写「旋转屏幕和退到后台不取消任务」，失败判定也写「旋转或退到后台取消了任务」，但设备检查只有旋转一行，没有任何「任务运行中按 Home / 切到别的应用」的检查。旋转一行用 `adb shell settings put system user_rotation 1` 改变系统设置，也不保证当前 Activity 真的重建：自动旋转开启时 `user_rotation` 可能被覆盖，Activity 也可能自己处理配置变化而不销毁；检查里的「重建的任务页」可能根本没有重建，任务继续也会通过。计划没有记录这次旋转是否真的触发了 Activity 重建。
- 风险：中；R14 的「旋转或退到后台不取消任务」是两个目标，只有一个做了名义上的检查，而且这个检查可能空过；退到后台这条路径完全没有验证
- 处理：必须改
- 修复：加一条后台检查：启动过程后按 Home（或打开设置）让任务页退到后台，等终态，再回到任务页，断言 `Completed` / `Stopped`、计数和 `ops.jsonl` 终态行；结束恢复前台。旋转检查先记录 `accelerometer_rotation`，需要时置 `0`，并在旋转后确认 Activity 确实重建（例如在 `TaskActivity` 记录 `onCreate` 次数，或从 `dumpsys` 看配置变化），把实际结果写进执行记录；结束后恢复两个设置。

### 已开 WLAN 的收尾读失败记 `DumpFailed`，与架构的 `TrailingObservationFailed` 不一致

- 位置：同文件的「观察、安全闸与动作 / 收尾观察」（第 227 行）、「风险与决策 / `TrailingObservationFailed` 的底层原因和收尾口径」（第 460 行）；`doc/架构/V1.0/AutoDroid-应用架构.md` 的「停止原因」`TrailingObservationFailed` 行（第 414 行）和「本地技能命中」（第 220 行）
- 问题：架构写「`done` 或过程结束时的再读失败」终态是 `TrailingObservationFailed`，本地技能段也写「收尾观察失败进入失败……终态记 `TrailingObservationFailed`，同一条日志带上底层的 `DumpFailed`」。计划让「开关本来就开着」这条路径的最后一次读取失败记 `DumpFailed`，理由是读之前无法判断它是完成读还是点开关行前的预检。这个理由解释了 `isConfirming()` 的局限，但架构的停止原因表没有这条例外；同一次「过程最后一次读取」失败会因为 WLAN 原来开没开而报两个不同原因，任务页和日志的原因也就不可比。计划的风险段只写了这一条决定，没有同步架构。
- 风险：中；终态原因和架构停止原因表不一致，验收时无法判断 `DumpFailed` 是漏了 `TrailingObservationFailed` 还是有意选择；用户看到的原因取决于进入过程时的 WLAN 状态
- 处理：建议修
- 修复：二选一：把架构 `TrailingObservationFailed` 行补上「过程最后一步在动作前无法判断时记 `DumpFailed`」，并让计划引用这条例外；或让 `OpenWlan` 在步号 3 读到开关已开时把这一步标成确认读（读成功后直接完成，失败按 `TrailingObservationFailed`），两条路径统一。补一条「开关已开 + 最后一次 dump 失败」的测试。

### `DeviceProbe` 在 `CheckingDevice` 被停止时把 `SelinuxNotEnforcing` 写到主界面

- 位置：同文件的「状态与转移 / 检查设备」（第 102 行）、「停止」段（第 249 行）、`TaskEngineStopTest` 停止分支的 `CheckingDevice` 用例（第 395 行）；`app/src/main/java/com/autodroid/assistant/probe/DeviceProbe.kt`
- 问题：计划让 `TaskEngine` 每个任务调用共享的 `DeviceProbe.check()`，并说「主界面的 root / SELinux 状态跟着更新」。`stop()` 会关闭进程内唯一的 shell；如果停止发生在 `CheckingDevice` 的 `getenforce` 期间，`RootShell.exec` 返回 `cancelled = true`，`DeviceProbe.check()` 现有实现按 `isEnforcing = exitCode == 0 && !timedOut && !cancelled && stdout == "Enforcing"` 判成假，随即把 `_status.value` 写成 `SelinuxNotEnforcing`。`TaskEngine` 随后看到停止标志、丢弃这个结果并进入 `Stopped`，但 `DeviceProbe` 已经发布了错误状态；主界面会显示「助手不可用。SELinux 不是 Enforcing」，直到下一次任务再检查。计划的停止用例明确包含在 `CheckingDevice` 停一次，但没有处理这个副作用。
- 风险：中；一次用户停止会把主界面的 SELinux 状态误报成失败，PR2 的检查清单回归可能因此失败；使用者会以为设备环境坏了
- 处理：建议修
- 修复：让 `DeviceProbe.check()` 对 `cancelled`（以及 `timedOut`）不发布 `SelinuxNotEnforcing`，保留上一次状态或返回一个可区分的取消结果；或者 `TaskEngine` 用独立的探针结果做每个任务的检查，只在成功时更新界面。补一条 JVM 测试：停止发生在 `ensureRootShell` / `getenforce` 之间时，`DeviceProbe.status` 不变，任务仍是 `Stopped`。

### 坏说法文件会在下一次成功运行时被整份覆盖

- 位置：同文件的「本地说法注册表」表（第 147–149、156 行）、「核心验证 / JVM 测试」的 `TaskEngineTest` 说法和 `VerifiedPhrasesTest` 两行（第 394、400 行）、「失败判定」（第 452 行）
- 问题：计划写「不是 JSON、`phrases` 不是数组、记录缺字段或类型不对：这一份当成没有说法；不删除、不覆盖、不迁移」，失败判定也把「坏文件被删除或覆盖」列为失败。但 `VerifiedPhrases.load()` 的返回类型是 `List<PhraseEntry>`，坏文件和缺文件都返回空列表，引擎无法区分；完成时 `save(entry)` 按「追加并整份写回」执行，会把坏文件替换成只含新记录的合法文件。计划的「坏 JSON」测试如果不跑一次成功任务，测不到这条；跑了就会覆盖，和「不覆盖」冲突。PR3 的删除器仍是唯一的删除入口，这个覆盖不是删除，但同样会丢掉坏文件里可能还有的其它记录。
- 风险：低到中；计划声明的数据安全规则无法按现有 API 实现，坏文件里的旧记录可能在没有提示的情况下被替换；测试和失败判定的口径不一致
- 处理：建议修
- 修复：让 `load()` 返回带 `corrupt` / `missing` 标记的结果（例如 `PhraseLoadResult`），`save()` 在现有文件存在但解析失败时返回 false、不写；或者明确允许「成功跑通后重写整份文件」，同时改掉「不覆盖」的表述和失败判定，并加一条「坏 JSON + 一次成功运行」的测试说明期望。

## 正向亮点

- 状态枚举和架构 API 段逐字一致，十个值一次定义，第一档只走八个，测试明确断言 `RequestingModel` 和 `ExecutingTool` 不出现；`start` 从 `Idle` / 终态接受、`Stopping` 拒绝，和架构「已有任务或正处于 `Stopping` 时立即拒绝」一致，终态保留到下一次 `start` 也让任务页旋转后仍能解释上次原因。
- WLAN 过程的步骤表和选择器写得可执行：起始预检、三次导航、第三步标题 WLAN、`com.android.settings:id/switchWidget` / `android.widget.Switch` / `checked` 可读、Switch 本身不可点改为找最近可点击祖先或「启用 WLAN」文字行、已开则不点、动作后复查兼作下一步预检、收尾读失败不完成；`open_settings` 用 PR6 的 `--activity-clear-top` 记录，不把「WLAN 已开」当完成条件，也不引入 Wi-Fi 开关命令。
- 停止路径按架构落地：`stop()` 在调用线程记原因、置标志，`Shell.close()` 投到专用 `stop` 单线程，终态写入投到 `task`；`terminate` 只成功一次，任务循环在 dump / 动作 / 边界先看停止标志并丢弃迟到结果，终态行只有一行；PR2 的设备测试已经证明 `Shell.close()` 让 `exec` 返回 `cancelled = true`、`timedOut = false`，下一次命令重建 shell。PR3 的 `StopController` 去掉日志、`StopControllerTest` 改为只断言标志也在计划和测试表里明确记录。
- 说法文件的路径、格式和写入时机对得上架构：`LocalData.SKILLS_DIR` + `verified_phrases.json`、顶层 `phrases` 对象、无构建号、无槽整句相等、成功且收尾观察已写日志后才写、PR3 的 `LocalDataEraser` 覆盖 `files/skills`；`org.json` 复用 PR3 的测试依赖，没有新增运行时库。
- `TaskEngine` 的所有权和 API 适合后续 PR：`Application` 持有、`appScope.async(taskDispatcher)`、`StateFlow<TaskState>`、`lastTerminal`、`progress`、`currentTaskNumber`、`startProcedure` 和 `ShellCloser` 正好是 PR13 云端循环、PR15 暂停和 PR16 朗读要接的缝；PR13 / PR15 / PR16 的依赖表都按这些名字引用，未发现签名冲突。
- 范围控制得干净：不接模型、TTS、悬浮球、无障碍观察、service、receiver 或前台服务，不加权限和运行时依赖；`skill` 不持有 shell，`TaskEngine` 不持有模型；JVM 测试用合成 XML 和假 shell，设备检查覆盖真实过程、说法复用、停止、进程回收和 WLAN 状态恢复。

## 可选改进（非阻塞）

- `StopReason.kt` 的文件树注释写「七个成员」（第 345 行），「包与文件」表和「关键实现」第 11 条列的是八个（`NoRoot`、`SelinuxNotEnforcing`、`ApiKeyMissing`、`DumpFailed`、`NoScreenChange`、`ObservationLimit`、`ActionLimit`、`TrailingObservationFailed`）；改成八个。
- 计划的转移表把 `ActionLimit` 画在 `Observing → Stopped`，把 `NodeIdExpired` / `ScreenUnclear` 画在 `ExecutingLocalSkill → Stopped`，`BuildMismatch` 又从 `ExecutingLocalSkill` 停止；架构图里 `ActionLimit` 只从 `执行工具` 出发，`执行本地技能 → 停止` 只列 `UserStop` / `EmergencyStop`，`BuildMismatch` 只在 `检查设备`。这些是本地过程消费 PR6 错误的自然落点，但按架构逐边比对会读成漂移；建议在计划里注明这些边是本地过程的补充，并同步架构图或停止原因的状态列。
- `TaskEngineStopTest` 的每个停止用例只断言 `Stopped` + `UserStop`，没有断言状态经过 `Stopping`（第 395 行）；计划新增了 `Stopping` 和任务页的「停止中」，建议在停止分支或阻塞 shell 用例里收集状态序列，断言 `Stopping` 在 `Stopped` 之前出现。
- 计划改了 `LogEvent.Terminal` 的可空 `reason` 和 `cause`（第 315 行），但测试文件表没有 `log/LogLineTest.kt`；建议加两条：`Terminal(reason = null)` 编码成 `ok`，`Terminal(TrailingObservationFailed, cause = DumpFailed)` 编码成 `fail:TrailingObservationFailed:DumpFailed`，并确认仍是六个字段。`UncaughtExceptionLogger` 新增的 `taskNumber` 参数也没有测试行。
- 测试文件表列了 `androidTest/task/TaskEngineDeviceTest.kt`（第 371 行），但「核心验证 / 设备检查」没有它的用例或预期；真实过程、旋转和停止都是手工表。要么把它定义成启动 `OpenWlan`、断言 `Completed` / 日志 / 说法文件的仪器测试，要么删掉这一行，避免列一个没有验收内容的测试。
- `TaskEngineTest` 的终态原因没有安全闸原因，也没有一条「第一份观察被 `Deny`、假 shell 没有 `am start` / `input tap`」的引擎级用例；PR5 的测试只证明 `assess` 返回原因，不证明引擎在第一次注入前调用了它。建议加一条 `Deny(SensitivePassword)` 或 `Deny(HollowDump)` 的首观察用例，断言 `Stopped`、原因和零命令，顺带覆盖 `Deny` 原因到终态的透传。
- `StructureFingerprintTest` 只覆盖 `text`、`checked`、包名、bounds、`clickable`，没有覆盖指纹里的 `selected` 和 `enabled`；补两条用例。`VerifiedPhrases.save` 的移动建议和 PR3 的 `OperationLog.moveIntoPlace` 完全一致：第一次同时带 `ATOMIC_MOVE` 和 `REPLACE_EXISTING`，只在 `AtomicMoveNotSupportedException` 时退回 `REPLACE_EXISTING`，避免同目录下目标已存在时的提供商差异。
- `OpenWlan` 的「启用 WLAN」文字行是开关节点没有可点击祖先时的备选，但「关键实现」第 6 条只列了「三段候选文字」，没有这个备选常量；实现时补上或明确它来自 `contentDescription` 而不是 `text`。
- 计划第 129 行写 `start` 返回 null「只有三种情况」；PR13 的 `CloudEntry` 会在分配任务前再加 `A11yUnconfirmed` / `NotificationStopUnavailable` 两种，PR13 的风险段已说明它会改 PR7 的入口顺序。建议在 PR7 这句话后加「PR13 会扩展」的备注，避免下一个 PR 把这句话当成不可改的契约。

## 合并建议

修改后再合并

五个必须改都在主路径或计划自己的验收项上：终态后删除数据被一直挡住、锁屏 `Deny` 的去文字不执行、预算和过期编号测试产生不了声明的状态、架构 PR7 的第一次 / 第二次没有落点、退到后台没有检查；修完这些句子和测试夹具后，状态机、停止路径、WLAN 过程和跨 PR 接口可以按这份合并 Plan 实现。
