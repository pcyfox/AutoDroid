# PR15 悬浮球 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-03-pr15-floating-ball.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 15」「任务状态机」「停止原因」「设置」「数据存放、保留与删除」「安全与隐私」「一次任务的时序」「失败语义」「交付与回滚」「API / 接口」「Key Decisions 13、17、18」；`2026-12-02-pr3-local-log-stop-delete.md`、`2026-12-03-pr7-tier1-task-engine-wlan.md`、`2026-12-03-pr13-tool-gateway-cloud-loop.md`、`2026-12-03-pr14-five-fixed-tasks.md`、`2026-12-03-pr16-push-to-talk-tts.md`、`2026-12-03-pr17-magisk-boot-start.md`；当前 `app/src/main/AndroidManifest.xml`、`app/src/main/java/com/autodroid/assistant/AutoDroidApp.kt`、`task/StopReason.kt`、`task/StopController.kt`、`data/LocalData.kt`、`data/LocalDataEraser.kt`、`ui/SettingsActivity.kt`、`res/values/strings.xml`、`res/layout/activity_settings.xml`、`app/build.gradle.kts` 及现有 JVM / androidTest；设备上只读执行了 `adb shell appops get ...`、`adb shell su -c 'appops get ...'` 和 `adb shell appops` 用法查询
- 日期：2026-12-03
- 本次没有改方案；只读了源码、现有测试和相关 Plan，在 Pixel 8（`38291FDJH00BSK`，`CP3A.261005.005`）上只执行了只读的 `appops get` 与 `appops` 用法查询，没有安装、卸载、修改 appops、运行 Gradle 或测试。

## 概览

风险等级：中

方案把第三档的悬浮球收在 `TYPE_APPLICATION_OVERLAY`、`appops` 只读状态、面板触发和 `TaskEngine.pause` / `resume` 上，范围干净，`paused` 是独立 StateFlow、没有新增 `Paused`，`EmergencyStop` 也走 PR13 的同一条停止路径；但前台服务的空闲悬浮球模式没有启动、保持和停止的调用方，面板的固定任务列表不随云端入口刷新，面板在任务运行中打开会长时间盖住屏幕，且「dump 不带球」在失败判定与风险段互相矛盾。按原文实现会出现首次任务前球不受前台服务保护、保存密钥后悬浮球面板仍不显示五条固定任务、以及验收无法判定成败；改完这些句子和测试夹具后可以合并。

## 问题清单

### 空闲悬浮球服务没有启动、保持与停止的调用方

- 位置：`doc/plans/tech-plan/2026-12-03-pr15-floating-ball.md` 的「背景」第 19 行、「核心设计 / 范围与边界」第 44、91 行、「关键实现」第 11 条（第 272–277 行）和第 18 条（第 297 行）、「风险与决策」第 441 行；`doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「前台服务与通知 / 启动、类型与失败」第 351–357 行和「停止」第 306 行；`doc/plans/tech-plan/2026-12-03-pr17-magisk-boot-start.md` 的 `service.sh` 第 135 行和前置条件第 260 行
- 问题：PR13 规定 `TaskForegroundController` 是进程内唯一入口，`TaskEngine.start` 在分配任务序号之前调用它，服务在任务终态后由 `controller.stop()` 停止；PR15 的 `FloatingBallController` 构造参数只有 `context`、`taskEngine`、`appScope`、`fixedTasks`、`cloudEntryAvailable`，没有 `TaskForegroundController` 或服务引用，`syncVisibility()` 只负责 `addView` / `removeViewImmediate`。计划新增的 `holdForOverlay()` / `releaseOverlay()` 没有任何调用方：`AutoDroidApp` 只建控制器并调用 `syncVisibility()`，`FloatingBallController` 也拿不到前台控制器。结果是，允许 `SYSTEM_ALERT_WINDOW` 后打开应用、不跑任务直接按 Home，进程里没有 `TaskForegroundService`，球只是后台进程上的 overlay，和「悬浮球开启时该服务保持进程」不一致；计划自己的「任务结束后保持」设备检查只覆盖跑过一次任务之后。PR17 在开机时直接 `am start-foreground-service`，绕过 `TaskForegroundController.start()`，`holdForOverlay` 同样不会被调用，PR17 所说的「PR15 已让它在悬浮球开启时保持空闲模式」没有落点。计划又写「使用者点通知『停止』或悬浮窗权限被撤销时才停服务」，但没有 appops 监听；权限在应用后台被撤销时，`syncVisibility()` 只在下一次回到前台才执行。任务运行中按通知栏「停止」时，PR13 的 `ACTION_STOP` 只调用 `TaskEngine.stop(UserStop)`，终态路径再调 `controller.stop()`；PR15 的空闲模式若让 `stop()` 不停止服务，这次「停止」只停了任务，服务仍在，必须再按一次空闲通知的「停止」才会停，和计划这一句不是一回事。另有一个定义问题：计划反复用「悬浮球开启且权限允许」，但设置页只有只读「悬浮窗」一行，架构「设置」表也只有只读的 appops 状态，计划第 84 行又说位置不落偏好；「开启」是 `canDrawOverlays` 还是另一个用户开关没有定义，也没有对应的存储、设置项和删除步骤。
- 风险：中；首次任务前和 PR17 开机启动后球都没有前台服务持有进程，PR15 ↔ PR13 / PR17 的生命周期契约变成单向；「任务结束后保持」检查可以通过，而空闲模式的启动、权限撤销和通知停止仍不成立；「悬浮球开启」若被实现成一个新的偏好，删除本机数据不会清掉它，和架构的数据表冲突
- 处理：必须改
- 修复：把「悬浮球开启」固定为 `canDrawOverlays(context)`，写明没有 SharedPreferences 开关，设置页仍是只读一行，删除本机数据不改 appops，PR16 的 `speech` 仍是唯一偏好、PR3 的 `LocalDataEraser` 不是它的所有者。给 `FloatingBallController` 加 `TaskForegroundController` 参数（或 `onAttached` / `onDetached` 回调）；`syncVisibility()` 挂上球时调用 `holdForOverlay()`，移除球或 `canDrawOverlays` 为假时调用 `releaseOverlay()`。`TaskForegroundController.stop()` 按这个条件选择停止服务或改「空闲」通知；`TaskForegroundService.onStartCommand` 在 `canDrawOverlays` 为真且没有任务时进入空闲悬浮球模式，覆盖 PR17 的直接启动。明确通知栏「停止」在任务运行中的语义：要么在任务终态且原因来自这次通知停止时顺带停服务，要么保留两次停止，并在计划里写清楚。补设备检查：允许 appops、冷启动、不跑任务按 Home，`dumpsys activity services` 能看到该服务且 `isForeground=true`；按通知「停止」后服务停止；后台撤销 appops 后服务停止或球和通知一起消失；任务运行中按通知「停止」只写一行终态，服务行为与写明的规则一致。

### 面板的固定任务列表不随云端入口刷新，点击前也不重算

- 位置：同文件的「触发入口」第 171–175 行、「包与文件」的 `BallTrigger.kt` / `OverlayUiState.kt`（第 254–258 行）、「关键实现」第 6 条和第 11 条（第 252–277 行）、「核心验证」的 `BallTriggerTest` 和「触发固定任务」（第 357、393 行）；`2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「云端入口」第 371–386 行；`2026-12-03-pr14-five-fixed-tasks.md` 的任务页第 249 行；`2026-12-03-pr16-push-to-talk-tts.md` 的面板第 84 行
- 问题：计划把云端入口判定写成 `cloudEntryAvailable: () -> Boolean`，触发列表由纯函数 `ballTriggers(cloudEntryAvailable, fixedTasks)` 生成；但控制器的刷新流是 `combine(state, lastTerminal, paused)`（第 277 行），`FloatingPanelView.apply(uiState)` 的参数只有 `OverlayUiState`（第 257 行），`hasTriggers` 只是一个布尔，触发列表本身没有进入刷新路径。计划没有一句说「每次打开面板重算 `ballTriggers`」，也没有说入口变化时重建列表。于是：应用启动时球已挂上但密钥还没保存，之后在设置里保存密钥（不重启应用）再回到别的应用打开面板，面板仍可能只有 WLAN；反过来，保存过密钥后删除本机数据，面板仍可能列出五条固定任务。点击这种过期项时，密钥缺失会让 `TaskEngine.start` 接受任务并在「检查设备」停止 `ApiKeyMissing`（PR13 第 384 行），无障碍或通知栏停止缺失会让 `start` 返回 null、面板只提示「任务未开始。」（PR13 第 381–386 行）；PR14 的任务页明确要求入口不可用时整节不显示、点击前再算一次、入口已不可用就整节隐藏且不调用 `start`（PR14 第 249 行）。PR16 的面板行已经写了「面板每次打开时重算这四个条件」，PR15 的触发列表缺少同一句。计划的设备检查只测「云端入口可用时」这一种，`BallTriggerTest` 只测纯函数的两个输入，测不到挂载后的入口变化。
- 风险：中；最常见的「先开应用、再存密钥、再回到别的应用用球」路径下面板没有五条固定任务，主目标不成立；反向路径会把一个入口条件不满足的任务送进 `start`，和 PR13 / PR14 的「入口不出现」契约不一致
- 处理：必须改
- 修复：把 `cloudEntryAvailable` 改成 `StateFlow<Boolean>` 并放进控制器的收集，或在 `openPanel()` 里调用 `ballTriggers(cloudEntryAvailable(), fixedTasks)` 重建触发列表；面板已打开时入口变不可用就只留 WLAN。点触发项前再判一次，入口不可用就关面板、不调用 `start`，和 PR14 的任务页一致。补设备检查：没有密钥时打开面板只有 WLAN；保存密钥后不重启应用、再打开面板出现五条；删除密钥或撤销通知权限后再打开只剩 WLAN；过期项点击后 `ops.jsonl` 没有新的任务或终态行。

### 面板在任务运行中保持打开，最多盖住 60% 屏幕，恢复后不关闭

- 位置：同文件的「悬浮窗与进程生命周期」第 85–89 行、「悬浮球与面板」第 137–140 行、「暂停与恢复」第 198–217 行、「关键实现」第 11 条（第 277 行）、「核心验证」的暂停 / 恢复两行（第 402–403 行）、「风险与决策」的「悬浮球可能盖住目标节点」（第 447 行）
- 问题：面板是第二个 `TYPE_APPLICATION_OVERLAY` 窗口，宽不超过 320dp、高不超过屏幕的 60%，视图内的按钮可触摸；任务运行中用户点球展开面板暂停或恢复，计划只在「任务从空闲或终态进入非空闲」时关面板（第 89 行），没有在 `resume()` 后关面板，`onPauseOrResume` 只调 `pause()` / `resume()`（第 277 行）。暂停期间没有新步骤，但恢复后任务继续，面板仍盖在屏幕上；下一次观察或点击如果落在面板区域，触摸会到面板的暂停/停止/关闭行，模型的点击落不到目标，可能产生 `NoScreenChange`、`NodeIdExpired`，甚至点到「紧急停止」把任务停掉。计划的「面板打开时不加全屏透明遮罩，不拦截面板外的触摸」只对面板外成立；「悬浮球可能盖住目标节点」的风险只写了 56dp 的球，没有写 320dp × 60% 的面板。暂停 / 恢复的设备检查只看日志，没有检查面板是否挡了下一步。
- 风险：中；暂停 / 恢复这条主路径会让任务在恢复后失败或被面板上的停止行停掉；悬浮球面板成了覆盖屏幕的第二套 UI，和「悬浮球不复制任务页、不干扰任务」的目标冲突
- 处理：必须改
- 修复：`resume()` 成功后立即关面板，或任务非空闲时把面板收成一条只含「暂停/恢复」「紧急停止」的小控制条；至少要在恢复后、下一次观察前关闭面板。把面板写进「可能盖住目标节点」的风险，并补设备检查：跑一条固定任务，在 `Observing` 时打开面板、暂停、恢复，确认面板关闭或任务不因面板遮挡失败，日志没有由此产生的 `NoScreenChange` / `NodeIdExpired`。

### 「dump 不带球/面板」在失败判定和风险段互相矛盾

- 位置：同文件的「悬浮窗与进程生命周期」第 88–89 行、「核心验证 / 设备检查」的「观察不带球」（第 403 行）、「失败判定」（第 437 行）、「风险与决策 / `uiautomator dump` 是否包含 overlay 窗口还没有本机结论」（第 449 行）
- 问题：同一件事有三种处理。失败判定写「球或面板节点进入 dump 或模型请求」时 PR15 不算完成；风险段写「若系统仍把 overlay 节点放进 dump，接受模型看到球面文字或面板文字……记录实际行为，不为它加安全闸规则或观察过滤」；设备检查写「dump 里没有……若有，记录并检查 `importantForAccessibility` 是否被系统忽略」。`importantForAccessibility = NO` / `NO_HIDE_DESCENDANTS` 是视图提示，计划自己在第 18 行也承认还没有本机结论；如果系统忽略它，面板的「暂停任务」「紧急停止」节点进入观察，模型不仅能读到文字，还能点到停止行，风险段只讨论「只有固定任务名、暂停和停止，没有屏幕正文」，没有处理这个交互。设备检查的预期是「没有」，按风险段却应该接受，执行者不知道哪一条算失败。
- 风险：中；验收不可判定，一个执行者按失败判定判 PR15 不完成，另一个按风险段接受；如果面板节点真的进入观察，任务可能被模型点到「紧急停止」而停
- 处理：必须改
- 修复：二选一并把三处写成同一个口径。要么把它当硬要求：`importantForAccessibility` 被忽略时加回退（任务运行中面板保持关闭；`ScreenDumper` / 安全闸按窗口类型或包名过滤 overlay 节点；或把停止控制移出可进入无障碍树的面板），失败判定保留这一条；要么当接受的风险：从失败判定删掉「球或面板节点进入 dump 或模型请求」，设备检查改成「记录实际 dump，确认只有固定文案且不能停止任务」，并加「任务运行中不打开面板」的规则和检查。无论哪种，都补一条「面板打开时做一次 dump」的实际记录。

### 固定任务的设备检查可以用未定义的「点球打开任务页」回退，回退不验证目标

- 位置：同文件的「触发入口」第 170–175 行、「悬浮球与面板」第 132 行、「核心验证 / 设备检查」的「触发固定任务」（第 393–394 行）、「失败判定」（第 437 行）、「风险与决策」第 444 行和第 451 行
- 问题：检查写「T1 进入 `Completed`。若第一次观察差异导致停止，记录原因，这一条不算通过，改用『点球打开任务页』的预定回退」。但球的点按在计划里固定为「展开面板」（第 132 行），面板的入口只有「运行 WLAN 过程」和五条固定任务（第 170 行），没有「打开任务页」这一项；范围表也没有它。这个回退不是「只改面板入口」，它把球的点按从「展开面板」改成「打开任务页」，会同时去掉面板的暂停 / 恢复 / 紧急停止入口。更关键的是它不验证本 PR 的目标「面板把固定任务句子送进 `TaskEngine.start`」，只验证 PR7 已有的任务页入口；按这个回退，T1 从别的应用上方触发失败也能以另一种方式「通过」。另外，后台 `startForeground` 限制的风险段写「这一条失败则 PR15 的触发不算完成」，但失败判定没有这一条，回退又可能把它掩盖过去。
- 风险：中；主目标可以在没有验证的情况下被回退路径替代，形成假的完成；新增「打开任务页」入口没有范围、文案和测试，属于未声明的范围漂移
- 处理：必须改
- 修复：二选一。要么删掉回退，T1 从另一个应用上方不能到 `Completed` 就判 PR15 的触发不完成，把「从悬浮球触发时 `startForeground` 失败」写进失败判定；要么把回退做成真实的面板入口「打开任务页」，在范围表、面板条目、字符串和测试里补上，并明确「悬浮球直接触发固定任务」未验证 / 不支持，同时修改核心目标，不把未实现的路径写成已完成。不能保留现在这种「检查失败就换入口」的写法。

### 仪器测试与命令顺序不能按原文执行

- 位置：同文件的「核心验证 / 仪器测试」第 377–383 行、「命令」第 412–431 行、「风险与决策」第 455 行
- 问题：命令块的顺序是 `adb install -r` 在 `./gradlew :app:connectedDebugAndroidTest` 之前，注释却写「仪器测试会卸载应用；跑完重装并按当时 uid 重新授权」。`connectedDebugAndroidTest` 结束会卸载应用，后面的 `dumpsys window`、`run-as ... ops.jsonl` 和手工设备检查都对着一个已卸载的包，按原文执行会失败。仪器测试表要求「先授权、再跑允许用例；单独一次运行跑拒绝用例；撤销用例记录系统是否杀进程」，但命令块只有一次 `connectedDebugAndroidTest`，没有 `am instrument -e class` 或 `-Pandroid.testInstrumentationRunnerArguments.class` 的单独运行命令；「拒绝」「撤销」两次运行怎么在主机侧设 appops 也没有写。`FloatingBallDeviceTest` 的「允许」写「`appops set ... allow` 后启动」，仪器测试进程启动前无法自己设 appops，必须由主机先设；「撤销」在应用运行中设 `deny` 可能直接杀进程，计划说「不把杀进程当失败」，但那次 instrumentation 会随进程结束而中断，没有可判定的结果。
- 风险：中；核心验证的命令按原文执行会在仪器测试后失败；拒绝 / 撤销用例没有可运行的单独入口，测试可能被跳过或记成通过；「需要真实悬浮窗权限」虽然写了，但预置和恢复步骤不清楚
- 处理：必须改
- 修复：把顺序改成「构建 → JVM → 安装 → 主机 `appops set allow` → 跑允许用例 → 重装并重新授权 → 主机 `appops set deny` → 跑拒绝用例 → 重装并重新授权 → 手工设备检查」，或把手工检查放在仪器测试之前、仪器测试放最后。给出 `adb shell am instrument -w -e class com.autodroid.assistant.overlay.FloatingBallDeviceTest#<method> com.autodroid.assistant.test/androidx.test.runner.AndroidJUnitRunner` 一类的完整命令；拒绝和撤销各一次运行，撤销放最后并记录进程是否被杀、杀后重新安装和授权。仪器测试前记下 appops 的原值，跑完恢复。

### 旋转、屏幕开关和密度的验证缺口

- 位置：同文件的「悬浮窗与进程生命周期」第 84–89 行、「关键实现」第 12 条（第 283 行）、「核心验证 / 设备检查」第 389–405 行、「风险与决策」第 449 行
- 问题：计划只靠 `Application.onConfigurationChanged` 调 `clampToScreen()` 处理旋转；球和面板的 `x` / `y` 是像素，`56dp` 和 `320dp` 在视图创建时算成像素。没有一条设备检查旋转屏幕、熄屏再亮屏或改显示密度；`dumpsys window` 只检查窗口类型，不检查位置。`Application.onConfigurationChanged` 对一个只有 overlay 窗口的进程是否一定收到没有本机结论；如果收不到，旋转后球可能停在旧坐标，甚至整颗在屏幕外，面板也可能展开到屏幕外。计划把「拖动时夹在屏幕内」写成检查，但旋转后的重新夹取没有检查。
- 风险：中；旋转后球或面板可能不可见 / 不可点，用户只能重启进程；没有任何一条检查能发现
- 处理：建议修
- 修复：加设备检查：把球拖到右边缘，旋转 0→90→0，确认球和面板完整在屏幕内且可点；熄屏再亮屏，确认球和面板还在、没有崩溃；改一次显示密度后再看尺寸。实现上不要只依赖 `Application.onConfigurationChanged`：在 `FloatingBallController` 里用 `View.onConfigurationChanged` / `DisplayListener`，或在 `openPanel()`、`onActivityResumed()` 再 `clampToScreen()`；把夹取算法抽成纯函数做 JVM 测试。窗口坐标用 `WindowMetrics` 时注意它和 `FLAG_LAYOUT_IN_SCREEN` / 应用可用区域的差异。

### `TaskEnginePauseTest` 的 `Stopping` 用例没有真正进入 `Stopping`

- 位置：同文件的「核心验证 / JVM 测试」的 `TaskEnginePauseTest` 空闲和 `Stopping` 行（第 367 行）、「暂停与恢复」第 184–189、207–217 行、「失败判定」（第 437 行）
- 问题：用例写「`Idle` 时 `pause()`；停止后 `pause()`」，但「停止后」是终态，不是 `Stopping`。`pause()` 的 `Stopping` 分支（返回 false、不改变标志）没有用例能在 `Stopping` 窗口里调用；`TaskEngineStopTest` 只验证停止路径，不验证暂停。失败判定里「`Stopping` 中还能暂停」这一条按现在的测试表不会被发现。
- 风险：低；一个写进失败判定的状态没有被测到，实现时 `pause()` 可能只检查终态而漏掉 `Stopping`
- 处理：建议修
- 修复：在 `TaskEnginePauseTest` 里用可控的 `task` 调度器 / 闸门：`stop()` 已发布 `Stopping`、终态还没写时调用 `pause()`，断言返回 false、`paused` 保持 false、没有日志，然后放行终态。补一条断言状态序列里 `Stopping` 在 `Stopped` 之前。

### `addView` 失败但 `canDrawOverlays` 为真时没有可见状态

- 位置：同文件的「悬浮窗与进程生命周期」第 87–88 行、「权限与 appops」的缺失 / 撤销表（第 113–125 行）、「设置与任务页」第 230–231 行
- 问题：`syncVisibility()` 捕获 `SecurityException`、`BadTokenException`、`IllegalArgumentException` 后把状态置为未挂载，不重试、不崩溃；设置页只读 `canDrawOverlays`。如果 appops 是 `allow` 但 `addView` 因别的原因失败（系统限制、token 失效、视图已挂载），设置页仍显示「已允许」，球却不存在，计划没有固定文案、没有日志、也没有第三个状态。使用者无法区分「未允许」和「已允许但窗口没挂上」。
- 风险：低；静默失败，设置页和实际状态矛盾；排查只能靠 adb
- 处理：建议修
- 修复：在设置行增加第三个只读值（例如「窗口未挂载」）或写一条固定事件（不含屏幕文字），把 appops 的「已允许 / 未允许」和窗口的「已挂载 / 未挂载」分开；不要为它加自动重试循环。

## 正向亮点

- 权限路径写对了：`SYSTEM_ALERT_WINDOW` 是 appops，不是运行时权限，计划明确不用 `pm grant`，只用 `Settings.canDrawOverlays`，不跳 `ACTION_MANAGE_OVERLAY_PERMISSION`，不弹权限框，也不用自己的 root 给自己改 appops；设备上的 `appops` 用法确认 `set <PACKAGE> <OP> <MODE>` 支持 `allow`，计划给出的整行和 `appops get` 复核方式正确，`get` 在 `u:r:magisk:s0` 下也能只读执行。重新允许后不需要重启应用，`Settings.canDrawOverlays` 即时读到，计划第 122 行和「权限撤销」检查覆盖了这一点。
- 悬浮窗参数具体：`TYPE_APPLICATION_OVERLAY`、`FLAG_NOT_FOCUSABLE`、`PixelFormat.TRANSLUCENT`、`Gravity.TOP or Gravity.START`、`WRAP_CONTENT`、56dp，拖动每次 `updateViewLayout` 都夹取；两个窗口都不用 Activity 的 token，球不是 Activity 的窗口；`syncVisibility()` 幂等，`addView` / `removeViewImmediate` 的异常都接住；面板不是全屏透明遮罩，面板外触摸放行，`importantForAccessibility` 的取舍也写进了风险。
- 停止路径接得干净：`EmergencyStop` 是架构已有的停止原因，长按和面板都只调 `TaskEngine.stop`，不直接碰 `StopController`、`RootShell`、`DeepSeekClient`；`Shell.close()` 和 `cancel()` 在专用单线程，终态由 `terminate` 的只成功一次标志保护，第一个原因获胜，空闲 / 终态 / `Stopping` 长按都不写日志，球和面板在停止后的状态也写清楚了。
- 暂停设计符合架构：`paused` 是独立 `StateFlow<Boolean>`，不是 `TaskState` 成员，不新增 `Paused` 终态；四个检查点覆盖观察、模型、工具和本地动作，暂停只挡新步骤、不取消当前调用、不重放、不重新观察、不占预算、不写日志；停止和 `Stopping` 优先，`start` / `terminate` 清标志，`TaskPause.awaitStep` 用 `combine` + `first` 而不是轮询；PR16 的 `overlayUiState(..., speechReady)` 和 PR15 的签名能接上。
- 范围收得住：不新增 service、receiver、provider，不新增 `TaskState`、终态、停止原因、工具、预算、`TaskRequest` 字段或 Gradle 依赖；复用 PR13 的服务、PR14 的固定任务、PR7 的 WLAN 和 `TaskStateTexts`；面板不显示屏幕正文、`done.summary`、`reasoning_content`、日志或节点文字。
- 验证覆盖广：JVM 纯函数测手势、触发列表、UI 状态，`TaskEnginePauseTest` 覆盖观察 / 模型 / 请求 / 本地动作 / 停止优先 / 下一次任务 / 终态优先 / `done` 收尾，仪器测试覆盖挂载、移除、重复挂载、拒绝、撤销，设备检查覆盖 appops、球、面板、触发、暂停、恢复、紧急停止、通知栏停止、权限撤销、无权限首启、观察不带球、窗口类型、清单和回归，失败判定也列了明确的不可接受项。

## 可选改进（非阻塞）

- `su -c 'appops set ...'` 和 PR17 的开机脚本：设备上只读的 `adb shell su -c 'appops get com.autodroid.assistant SYSTEM_ALERT_WINDOW'` 在 `u:r:magisk:s0` 下成功（当前输出 `No operations. Default mode: default`），但 `set` 没有实测（会改设备状态）。PR17 的 `service.sh` 只在 `appops get` 看到 `allow` 时执行一次 `appops set ... allow` 并把 `overlay=allow` 写进日志，忽略了 `set` 的退出码；如果 magisk 域的 `set` 不生效，日志会说已允许。建议在 PR17 的验证里加一次 `su -c 'appops set ... allow'` + `appops get`，或在 PR15 里只声明 `adb shell` 这条已验证路径。
- 面板顺序前后不一致：「悬浮球与面板」第 140 行写「WLAN 一项和五条固定任务」，「关键实现」第 6 条和 `BallTriggerTest` 第 357 行写「固定任务在前、WLAN 在后」。按后者实现，改前者的文字。
- `overlay_status_idle` = 「空闲」和 `TaskStateTexts` 的「空闲」是同文资源；计划字符串表自己也说「已有同文资源不重复建」，实现时复用，不要多一条同义字符串。
- 任务结束后通知正文是「空闲」，面板按 `OverlayUiState` 显示最后一个终态（如「已停止：EmergencyStop」），任务页也保留终态；三处状态词不同。建议在计划里写明这是「服务空闲 / 任务上次结果」的区别，或让面板在空闲服务模式也显示「空闲」，避免使用者以为面板和通知不一致。
- `overlay_start_rejected` 只有「任务未开始。」，从别的应用上方触发时使用者看不到任务页里的具体原因（前台服务不可用、入口条件不满足等）。可以在面板里加一条固定原因的短文案（不显示屏幕正文），或在计划里明确「原因只在任务页，面板只报未开始」。
- 球和面板的 `x` / `y` 用 `WindowMetrics.bounds` 夹取，但窗口没有 `FLAG_LAYOUT_IN_SCREEN`；两者的坐标空间可能差状态栏 / 导航栏。建议明确用 `FLAG_LAYOUT_IN_SCREEN` 或按应用可用区域夹取，并写进旋转检查。
- `TaskForegroundService` 的 `空闲` 通知在任务结束后由控制器改正文；PR13 的 `TaskStateTexts` 只有状态名，计划没有说控制器怎么绕过 `state` 的终态直接设「空闲」。实现时把这个覆盖点写进 `TaskForegroundController` 的接口（例如 `renderIdleNotification()`），避免服务订阅 `state` 时又把它改回「已停止」。

## 合并建议

修改后再合并

六处中风险必须改都在主路径或验收上：空闲悬浮球服务的启动 / 保持 / 停止没有调用方，面板固定任务列表不随云端入口刷新，面板在任务运行中覆盖屏幕，dump 排除的验收自相矛盾，固定任务的检查可用未定义的回退掩盖目标，仪器测试与命令顺序不能执行；修完这些句子和测试夹具后可以按合并 Plan 实现。
