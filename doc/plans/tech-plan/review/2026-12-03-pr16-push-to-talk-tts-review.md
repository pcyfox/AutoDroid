# PR16 按键说话与系统 TTS Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-03-pr16-push-to-talk-tts.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 15」「PR 16」「目标与非目标」「总体结构 / 进程与线程」「一次任务的时序」「任务状态机」「停止原因」「工具与模型协议」「首次使用检查」「设置」「数据存放、保留与删除」「失败语义」「API / 接口」「安全与隐私」「可观察性」「交付与回滚」「Key Decisions 18」；`2026-12-03-pr7-tier1-task-engine-wlan.md`、`2026-12-03-pr11-keystore-verified-apps.md`、`2026-12-03-pr13-tool-gateway-cloud-loop.md`、`2026-12-03-pr14-five-fixed-tasks.md`、`2026-12-03-pr15-floating-ball.md`；当前 `app/src/main/AndroidManifest.xml`、`AutoDroidApp.kt`、`data/LocalData.kt`、`data/LocalDataEraser.kt`、`test/data/LocalDataEraserTest.kt`、`task/StopReason.kt`、`ui/SettingsActivity.kt`、`res/layout/activity_settings.xml`、`res/values/strings.xml`、`app/build.gradle.kts`；Android 官方「Restrictions on starting foreground services」文档（`developer.android.com/develop/background-work/services/fgs/restrictions-bg-start`）的 while-in-use 段与豁免表、`SpeechRecognizer` 文档、包可见性文档
- 日期：2026-12-03
- 本次没有改方案；只读了源码、现有测试和相关 Plan，用 `curl` 读了 Android 官方前台服务文档，没有运行 Gradle、仪器测试或语音输入，没有安装、卸载、改 appops 或改设备状态。

## 概览

风险等级：高

方案把第三档的语音收在系统 `SpeechRecognizer`、只在按下那段存在的麦克风前台服务和系统 TTS 上，范围、权限归属、`done.summary` 的 80 码点口径和「不新增状态 / 停止原因 / 工具 / 模型路径」大体对得上架构。按原文实现会在主路径上失败：面板浮在别的应用上时应用没有可见 Activity，而 Android 14+ 的 while-in-use 规则不允许从后台创建 `microphone` 类型的前台服务，`SYSTEM_ALERT_WINDOW` 不在 while-in-use 豁免表里，`startForegroundService` / `startForeground` 会失败；方案却把这条写成「同一条 SYSTEM_ALERT_WINDOW 豁免路径」。此外删除本机数据没有清 `speech` 偏好，语音行显示条件与按下检查不一致，最复杂的段状态机和 TTS 失败路径没有可失败的自动验证。改完这些句子、接口和测试夹具后再评审。

## 问题清单

### 从悬浮球面板启动 microphone 前台服务被 Android 14+ 的 while-in-use 规则禁止

- 位置：`doc/plans/tech-plan/2026-12-03-pr16-push-to-talk-tts.md` 的「背景」第 19 行、「核心设计 / 入口」第 41 行、「麦克风前台服务与权限」第 200、214 行、「核心验证 / 设备检查」的「按住与指示」第 432 行、「风险与决策」第 481、486 行；`2026-12-03-pr15-floating-ball.md` 第 451 行的后台限制段；`doc/架构/V1.0/AutoDroid-应用架构.md`「失败语义」第 656 行（「启动失败则该档不算完成」）和「安全与隐私」的麦克风段；Android 官方文档 `developer.android.com/develop/background-work/services/fgs/restrictions-bg-start` 的「Restrictions on starting foreground services that need while-in-use permissions」与「Exemptions from restrictions on while-in-use permissions」
- 问题：方案第 19 行和第 214 行写「PR16 的麦克风前台服务走同一条 `SYSTEM_ALERT_WINDOW` 豁免路径」「Android 12 以后的前台服务限制允许有可见悬浮窗的应用启动前台服务」。前半句只对普通前台服务成立：官方豁免表里确实有「应用持有 `SYSTEM_ALERT_WINDOW`，targetSdk 35 及以上还要求当前有可见 overlay 窗口」，但紧接着的 while-in-use 段写得很清楚：需要一个 while-in-use 权限的前台服务（包括 `microphone`）**不能在应用处于后台时创建，即使应用命中了后台启动限制的某条豁免**；应用必须在有**可见 Activity** 时调用 `startForegroundService` / `bindService`，除非命中另一张更窄的 while-in-use 豁免表（系统组件、应用小组件、通知交互、来自另一个可见应用的 `PendingIntent`、device owner、`VoiceInteractionService`、`START_ACTIVITIES_FROM_BACKGROUND`）。`SYSTEM_ALERT_WINDOW` 不在那张表里。面板是 `TYPE_APPLICATION_OVERLAY`，浮在别的应用上时本应用没有可见 Activity，`targetSdk 37` 会在 `startForegroundService` / `startForeground` 抛 `ForegroundServiceStartNotAllowedException` / `SecurityException`（Android 14+ 在创建服务时就抛；更低版本只记 log「Foreground service started from background can not have location/camera/microphone access」）。方案的 `SpeechForegroundServiceTest` 先「启动 `MainActivity` 让应用在前台」再调 `speechForeground.start()`（第 419 行），测的是前台路径；设备检查「按住与指示」（第 432 行）没有写明「在另一个应用上方」，也可以在应用前台时跑过，因此两个检查都可能绕过真正的主路径。方案第 200 行的理由「服务没就绪就不打开识别器，避免没有麦克风前台类型时访问麦克风」也不准确：`SpeechRecognizer` 的录音发生在识别服务进程里，应用自己不打开麦克风，应用的 `microphone` 前台类型不是识别器取得麦克风的前提；它是产品层「按下才听、系统指示器可见」的声明，不是技术前置。架构第 656 行已经写「启动失败则该档不算完成」，方案第 486 行却退成「失败时语音入口不可用」，且失败判定（第 477 行）没有这一条。
- 风险：高；「按住悬浮球面板里的『按住说话』」在别的应用上方无法启动麦克风前台服务，核心目标 1 和架构第三档「按下才识别」在主路径上不成立；唯一的仪器测试只覆盖前台路径，设备检查又没指定从别的应用上方触发，容易形成「测试通过但功能不可用」的假完成。
- 处理：必须改
- 修复：先改正平台判断，删掉「同一条 `SYSTEM_ALERT_WINDOW` 豁免路径」。然后由 Owner 在三选一里定一个：(1) 把语音入口移到有可见 Activity 的地方（任务页，或面板按下时拉起一个只负责启动识别的最小 `SpeechActivity`），在 Activity 可见时启动麦克风前台服务；相应改核心目标、入口、面板、测试和架构「第三档入口」。(2) 不在应用里声明 `microphone` 前台服务，直接用 `SpeechRecognizer`，录音由识别服务负责、系统指示器显示识别服务；这需要同步修改架构「失败语义」「安全与隐私」和本 Plan 的前台服务 / 通知章节，并请 Owner 确认，因为应用确实不录音。(3) 坚持面板 + 前台服务时，把「面板只在 AutoDroid 有可见 Activity 时可用」写成硬前提，删掉「浮在别的应用上方也能按」，并把「从面板启动 microphone 前台服务失败」写进失败判定，按架构判该档不完成。无论选哪个，都补一条没有可见 Activity 的仪器测试或设备检查，明确「在另一个应用上方按住语音行」，并让 `SpeechForegroundServiceTest` 不再用前台路径代替主路径。

### 删除本机数据没有清除 `SharedPreferences` 的 `speech` 偏好

- 位置：同文件的「设置行」第 247、264 行、「关键实现」第 14 条（第 330 行）、「核心验证 / 设备检查」的「删除本机数据」第 444 行、「包与文件」第 60–77 行和文件结构第 348–385 行；当前 `app/src/main/java/com/autodroid/assistant/data/LocalDataEraser.kt`（构造参数和 `eraseAll()`）、`data/LocalData.kt`、`test/java/com/autodroid/assistant/data/LocalDataEraserTest.kt` 的 `eraseAllRemovesFixedDirectoriesOnly`
- 问题：方案说「删除本机数据时清除并恢复默认关闭」（第 247 行）、「`LocalData` 的删除流程加一行清除偏好」（第 264 行），设备检查还要求 `shared_prefs/speech.xml` 不存在或 `enabled=false`（第 444 行）。但「包与文件」和「关键实现」都没有 `data/LocalData.kt`、`data/LocalDataEraser.kt` 或 `LocalDataEraserTest.kt`，第 330 行又把 `SpeechSettings` 建在 `localDataEraser` 之后。当前 `LocalDataEraser` 的构造参数是 `filesDir`、`operationLog`、`keystore`、`alias`，`eraseAll()` 只删 `filesDir` 下的 `secrets/`、`skills/`、`logs/` 和 Keystore 别名，类注释写明「只动这三个目录」；`LocalDataEraserTest.eraseAllRemovesFixedDirectoriesOnly` 明确断言其它文件保留。`SharedPreferences` 的 `speech` 落在 `shared_prefs/speech.xml`，不在 `filesDir` 下，现有 eraser 没有任何入口能清它。按方案列出的文件实现，删除本机数据后 `speech.xml` 和 `enabled=true` 仍在，设备检查失败，架构「删除本机数据」删除清单（第 614、624 行）也没有落地。
- 风险：中；删除本机数据后语音开关仍为开，命中方案自己的失败判定；架构要求删除的本机数据项被漏掉，且 `LocalDataEraserTest` 的「只动三个目录」契约被悄悄破坏。
- 处理：必须改
- 修复：把 `data/LocalData.kt`、`data/LocalDataEraser.kt`、`test/data/LocalDataEraserTest.kt` 加进「包与文件」和「关键实现」；把 `SpeechSettings` 建在 eraser 之前，或给 eraser 加一个 `clearSpeech: () -> Boolean` / `SharedPreferences` 参数；在 `eraseAll()` 里把清 `speech` 偏好当成第四步，和现有步骤一样只返回整体成功或失败；在 `LocalDataEraserTest` 里断言 `speech` 被清、`other.txt` 仍保留；在 `SettingsActivity` 的删除回调里同时调 `speechOutput.setEnabled(false)` 和 `pressToTalk.cancel()`，避免删除后 TTS 或正在进行的段继续存在。eraser 的注释改成「四个位置」，不要把偏好留在 `filesDir` 之外的盲区。

### 语音行的显示条件与按下检查不是同一个判定

- 位置：同文件的「入口」第 84 行、「按下、松手与取消」第 96 行、「麦克风前台服务与权限」第 215 行、「设置行」第 248、270 行、「关键实现」第 9、10 条（第 305–314 行）、第 12 条（第 322 行）、第 13 条（第 327 行）、「核心验证 / JVM」的 `SpeechStatusTest` 第 407 行和 `OverlayUiStateTest` 第 410 行
- 问题：同一个「语音行是否可用」有三套口径。第 84 行是四个条件：设置开、识别服务可用、麦克风权限已给、任务 `Idle` 或终态，不含通知；`shouldShowSpeechRow`（第 306 行）和 `SpeechStatusTest`（第 407 行）是五个条件，含 `notificationUsable`；`press()`（第 311 行）只检查设置、`isRecognitionAvailable`、`RECORD_AUDIO`，既不检查通知，也不检查任务状态。第 96 行的 `ACTION_DOWN` 只接受 `Idle`，但语音行在终态也会出现（第 84、327、410 行），终态下按字面实现会被忽略。`isReady()`（第 314 行）是面板实际使用的判定，`shouldShowSpeechRow` 只出现在测试里，两者可以各自漂移。后果是：通知被拒绝或系统通知关闭时，若按第 84 行实现，语音行仍会出现，`press()` 会照常启动麦克风前台服务，违反第 215 行和失败判定「通知不可用时仍显示语音行或启动麦克风前台服务」；任务第一次进入终态后，行可见但按下不生效，第二段语音无法开始；面板打开后从别的入口启动了任务，行已过期而 `press()` 不查任务状态，仍会启动前台服务和识别器，最后由 `TaskEngine.start` 返回 null。
- 风险：中；第二段语音和通知关闭这两种主路径会失败或违反方案自己的失败判定；面板、设置页和控制器对「可用」各说一套。
- 处理：必须改
- 修复：只保留一个判定 `shouldShowSpeechRow(enabled, recognizerAvailable, micGranted, notificationUsable, taskIdleOrTerminal)`，`PressToTalkController.isReady()` 直接调它（或面板直接用它算 `speechReady`），`press()` 再按同一个判定加 `foreground.state != Unavailable` 重查一次；第 96 行改成 `ACTION_DOWN | Idle 或终态`；`apply(uiState)` 在非空闲时隐藏语音行并 `speech.cancel()`；`SpeechStatusTest` 覆盖五个布尔的全组合和终态下的第二次按下；设备检查加一条「通知被关后按住语音行不启动麦克风前台服务」。

### 识别器和 TTS 没有可替换的 wrapper / fake，段状态机和朗读失败路径没有可失败的验证

- 位置：同文件的「关键实现」第 8、10 条（第 298–314 行）、第 17 条（第 342 行）、「核心验证 / JVM 测试」第 398–411 行、「仪器测试」第 413–421 行、「设备检查」第 423–448 行、「风险与决策」第 491 行
- 问题：`PressToTalkController` 直接调 `SpeechRecognizer.createSpeechRecognizer` / `startListening`，`SpeechOutput` 直接 `TextToSpeech(context, listener)`；方案没有定义识别器或 TTS 的接口，也没有 fake。JVM 测试跑不了这两个平台类，方案只测 `recognizedPhrase`、`spokenResult`、`speechSettingStatus`、`shouldShowSpeechRow`、`overlayUiState` 这些纯函数。最复杂的段状态机——300ms 短按、5 秒服务就绪、2 秒结果、30 秒上限、段号、松手前/后的 `onResults`、`cancel()` 后迟到的 `onError`、`ACTION_CANCEL`、`endSegment()` 幂等——没有任何测试；`SpeechOutput` 的初始化失败、语言缺失、音频焦点、`QUEUE_FLUSH`、`shutdown` 也没有测试。仪器测试只覆盖 `SpeechForegroundService` 和清单，不覆盖控制器。设备检查里「按住与指示」「松手结束」「本地命中」「云端命中」「空结果」都依赖真实的系统识别服务和真实语音；条件段只写「装不上就停」，没有 fake 或回退来在没有识别器的设备上验证这些规则。核心目标 2 的「TTS 初始化失败不影响按键说话、设置行写朗读不可用」只有「朗读不可用（可选）」这一条，可跳过；`SpokenResultTest` 只断言 `DetailsOnScreen` 枚举，没有断言「详情在界面上」的实际字符串。
- 风险：中；最可能出错的段状态机和 TTS 失败分支没有可失败的自动检查；JVM + 仪器测试可以全绿而按下/松手/计时器实际是坏的；语音路径只能靠一次人工说话「验证」，TTS 失败目标可以在没有检查的情况下声称完成。
- 处理：必须改
- 修复：加最小接口 `SpeechRecognizerFactory` / `SpeechRecognizerHandle`（create、start、stop、cancel、destroy、listener）和 `TtsEngine` / `SpeechOutput` 的包装，在 JVM 测试里用 fake；把段状态机抽成纯类（输入 press / release / cancel / ready / result / error / tick，输出 notice、phrase、listening、前台启停），按「按下、松手与取消」的每一行测一遍，尤其是松手前结果、松手后结果、取消后迟到错误、2 秒超时、30 秒上限、5 秒未就绪、终态第二次按下。TTS 用 fake `TtsEngine` 测 `Unavailable` → 「朗读不可用」和 `DetailsOnScreen` → 精确字符串；把「朗读不可用」设备检查改成必做。前台服务的仪器测试保留，但不要在测试里假设能直接跑 `dumpsys`（用 `UiAutomation.executeShellCommand` 或移到设备检查），并补授 `POST_NOTIFICATIONS` 或只断言前台服务状态；另加一条没有可见 Activity 的启动用例，和后台上限问题一起判定。

### `POST_NOTIFICATIONS` 的申请方与 PR13 / PR14 重复

- 位置：同文件「背景」第 17 行、「麦克风前台服务与权限」第 215 行、「设置行」第 248 行、「风险与决策」第 485 行；`2026-12-03-pr13-tool-gateway-cloud-loop.md` 第 18、362、429 行；`2026-12-03-pr14-five-fixed-tasks.md` 第 249 行；`doc/架构/V1.0/AutoDroid-应用架构.md`「API / 接口」的 `POST_NOTIFICATIONS` 段
- 问题：PR13 已经声明 `POST_NOTIFICATIONS`，并要求 `TaskActivity` 在第二档第一次打开时请求一次，明确「请求只发生一次，不反复弹框、不跳系统设置」；PR14 重复同一规则。PR16 又要求 `SettingsActivity` 在打开语音开关时与 `RECORD_AUDIO` 一起请求一次。三个 Plan 没有共享的「已请求过」标志或同一个请求 helper：在 `TaskActivity` 拒绝过通知权限的用户，打开语音设置会再看到一次系统对话框；Android 13+ 在多次拒绝后可能直接返回拒绝，不再弹框，设备检查「拒绝通知权限」假设的对话框就不出现。架构的「第二档云端入口**或**第三档语音设置打开时申请」需要明确一个申请方；现在是两个独立申请点。
- 风险：中；重复弹框或不可复现的检查，和 PR13 / PR14 的「只请求一次」契约冲突；用户看到两次权限询问时会以为应用在反复骚扰。
- 处理：建议修
- 修复：定一个申请方和一个持久化的 `notification_requested` 标志（放在 `SpeechSettings` 或一个共享的 `PermissionRequester`）；语音设置只在标志为 false 时请求，或明确「第三档语音设置是唯一申请点，PR13 的 TaskActivity 在语音开启时不再申请」。把「已拒绝过」的状态写进设备检查，不假设系统一定再弹框。

### `notificationUsable` 没有算 `speech` 渠道被挡

- 位置：同文件「关键实现」第 9 条（第 307 行）；`2026-12-03-pr13-tool-gateway-cloud-loop.md` 第 361、379 行；`doc/架构/V1.0/AutoDroid-应用架构.md`「API / 接口」的通知段
- 问题：`notificationUsable` 的定义是「权限已授予且系统通知未关闭」，没有检查 `speech` 渠道本身。PR16 会创建 `speech` 渠道；用户可以只挡这个渠道而保留应用通知，`areNotificationsEnabled()` 仍为 true，`notificationUsable` 为 true，语音行出现并启动麦克风前台服务，但通知被渠道挡住。架构和 PR13 的「通知栏停止可用」都把「渠道被挡」算作不可用，PR16 的口径比它们窄。
- 风险：低；麦克风前台服务在通知不可见的情况下运行，用户除系统麦克风指示外没有持续的可见提示；与架构的通知口径不一致。
- 处理：建议修
- 修复：`notificationUsable = POST_NOTIFICATIONS 已授予 && areNotificationsEnabled() && getNotificationChannel("speech").importance != IMPORTANCE_NONE`；`SpeechStatusTest` 加渠道挡住的组合，设备检查加「挡住 speech 渠道后语音行不出现、不启动前台服务」。

### 前台服务失败没有设置状态，`Unavailable` 还会被 `onStopped` 覆盖

- 位置：同文件「麦克风前台服务与权限」第 199、208 行、「关键实现」第 3、9 条（第 284–307 行）、「设置行」第 252–260 行、「风险与决策」第 486 行
- 问题：`onStartCommand` 失败时调 `onUnavailable()` 再 `stopSelf()`，`onDestroy` 又调 `onStopped()`；如果控制器不额外保护，`Unavailable` 会被覆盖成 `Stopped`，`start()` 的等待者只看到 false，面板提示可能是「语音还没准备好。」而不是「语音不可用。」。更严重的是 `SpeechSettingStatus` 只有 `Off`、`NoRecognizer`、`NoMicPermission`、`NotificationUnavailable`、`OverlayDenied`、`TtsUnavailable`，没有「前台服务不可用」；方案第 486 行说「失败时语音入口不可用，设置行给提示」，但设置状态表和枚举都没有这一项。前台服务起不来时，设置行可能显示「全部可用」（空），用户每次按住只得到一条面板提示，不知道为什么。
- 风险：低；主路径失败的后备提示没有实现，用户无法区分「服务不可用」和「自己按错了」，方案自己的承诺落空。
- 处理：建议修
- 修复：明确 `Unavailable` 的优先级，`onStopped` 只在当前不是 `Unavailable` 时覆盖；给 `SpeechSettingStatus` 加 `ForegroundUnavailable` 和对应状态行（例如「语音前台服务不可用。」），加测试和 `onResume` 读取；如果 Owner 选择改到可见 Activity 启动前台服务，这个状态仍要保留，用来表达 `startForeground` 的类型 / 权限失败。

### 仪器测试的 `dumpsys` 断言和通知权限假设

- 位置：同文件「核心验证 / 仪器测试」第 419–421 行
- 问题：测试表要在 `SpeechForegroundServiceTest` 里断言「`dumpsys activity services` 里服务 `isForeground=true`、类型 microphone」，但仪器测试进程不能直接执行 `dumpsys`，方案没有写用 `UiAutomation.executeShellCommand` 还是别的办法。测试只 `grantRuntimePermission` 给 `RECORD_AUDIO`，没有给 `POST_NOTIFICATIONS`，却要在 `activeNotifications` 里看到通知 id 2；Android 13+ 在通知权限未授予时可能不把通知放进活动列表。测试先启动 `MainActivity`，测的是前台启动，和主路径的后台面板启动不是一条。
- 风险：低；唯一的麦克风前台服务测试可能因为测试夹具或通知权限失败，或者在前台路径通过却没有覆盖主路径。
- 处理：建议修
- 修复：用 `UiAutomation.executeShellCommand("dumpsys activity services com.autodroid.assistant")` 读服务状态，或只断言 `SpeechForegroundState.Ready` 加 `getActiveNotifications()`；同时授予 / 撤销 `POST_NOTIFICATIONS`，或把通知内容检查移到设备检查；补一条没有可见 Activity 的启动用例，和上面的 while-in-use 问题一起判。

## 正向亮点

- 范围收得干净：不实现热词、Porcupine、音量加电源、第二条无障碍路径、自由对话界面，也不新增 `TaskState`、`StopReason`、工具、预算、`TaskRequest` 字段或第二个模型入口；识别结果只走 `TaskEngine.start(TaskRequest(phrase))`，本地说法优先、未命中才走现有云端条件。
- 权限归属写得准：`RECORD_AUDIO` 和 `FOREGROUND_SERVICE_MICROPHONE` 由本 PR 加，`FOREGROUND_SERVICE`、`POST_NOTIFICATIONS`、`SYSTEM_ALERT_WINDOW` 明确归 PR13 / PR15，`<queries>` 的两条 intent 查询和架构「API / 接口」的规则一致，不申请 `QUERY_ALL_PACKAGES`，不加 receiver / provider。
- 识别会话的细节完整：`isRecognitionAvailable`、每段 `createSpeechRecognizer` / `cancel` / `destroy`、只在主线程调用、只取 `RESULTS_RECOGNITION` 第 0 条、`EXTRA_MAX_RESULTS=1`、`EXTRA_PARTIAL_RESULTS=false`、`zh-CN`、`EXTRA_PREFER_OFFLINE` 只当提示、错误表、段号防迟到回调、300ms / 5s / 2s / 30s 的边界和 `endSegment()` 幂等，都是可实现的。
- 前台服务和通知的职责清楚：`SpeechForegroundService` 只负责 `microphone` 类型、渠道、通知和 `startForeground`，不建识别器、不持有 shell、不发模型请求；`START_NOT_STICKY`、`startForeground` 失败降级、任务服务保持 `specialUse` 且测试断言它不含麦克风；两个通知不长期并存。
- 隐私和可观察性对齐：音频可能离开手机、不声称端侧识别、不存音频、识别文本不进日志 / 通知 / 面板，TTS 只读 `done.summary` 和停止原因，不做长文朗读；80 码点用 `codePointCount`，和 PR13 的校验口径一致。
- TTS 映射和设置默认值合理：`SpokenResult` 纯函数、`DetailsOnScreen` 回退、`QUEUE_FLUSH`、音频焦点、`UtteranceProgressListener`、`shutdown`、初始化失败不崩溃；设置默认关闭、删除数据恢复默认关闭，权限打开时才申请。

## 可选改进（非阻塞）

- 架构「可观察性」第 948 行写「只播报『详情在界面上』」，方案第 35、226 行写「详情在界面上。」，多了句号；`SpokenResultTest` 只断言枚举，没有断言实际字符串。建议统一到架构的精确文本，或在架构里补句号，并让测试断言字符串。
- PR13 已经拒绝超过 80 码点的 `done.summary`（`summary_too_long` → `RepeatedFailure`），`DetailsOnScreen` 在正常路径上不可达；方案的「超过 80 只播报详情」是保护分支，建议在测试和文字里标明「防御性、正常路径不触发」，不要把它当成可端到端验收的行为。
- `SpeechStatus.shouldShowSpeechRow` 和 `PressToTalkController.isReady()` 是同一判定的两份实现，建议合成一个函数（见问题清单第三条），避免面板、设置和控制器各自漂移。
- `SettingsActivity` 在 `onResume` 里用代码设置 `Switch.isChecked` 时，如果监听器已经挂上，会触发 `onCheckedChange` 再发一次权限请求或 `setEnabled`；实现时加一个绑定标志，先设值再挂监听，或忽略非用户触发的回调。
- `SpeechOutput` 只在 `onResume` 读一次 `SpeechOutputState`；`TextToSpeech` 初始化是异步的，失败可能发生在 `onResume` 之后，设置行会暂时显示「全部可用」。建议订阅 `SpeechOutputState`，或在状态变化时刷新设置行。
- `SpeechOutput` 没有在识别段进行时暂停朗读；如果任务在按住期间进入终态，TTS 可能与麦克风同时工作。建议在 `onListeningChanged(true)` 时也 `stop()`，或在计划里明确接受这一点。
- 语音行是自由输入入口，不使用 PR13 的 `CloudEntry`。没有密钥时，未命中本地说法的句子会让 `TaskEngine.start` 接受任务并以 `ApiKeyMissing` 停止（PR13 第 384 行的既有行为），面板只显示终态或「任务未开始。」；如果产品希望和 PR14 / PR15 的云端入口一样先提示，建议在面板加一句固定原因，但不要因此隐藏本地说法。
- `SpeechForegroundService` 的通知小图标用 `android.R.drawable` 在部分 OEM 上可能不存在；Pixel 8 目标设备可用，建议在计划里写死一个平台常量或在本机确认。

## 合并建议

禁止合并

高风险的主路径与 Android 14+ 的 while-in-use 前台服务规则冲突：从悬浮球面板启动 microphone 类型前台服务在别的应用上方会失败，`SYSTEM_ALERT_WINDOW` 不是这条规则的豁免，方案却把它当成同一条路径；另有删除本机数据不清 `speech` 偏好、语音行显示条件与按下检查不一致、段状态机和 TTS 失败路径没有可失败验证三处中风险问题。先把入口与前台服务的关系、偏好删除和单一口径的显示 / 按下判定改清楚，再补 fake 和后台启动用例，才能按合并 Plan 实现。
