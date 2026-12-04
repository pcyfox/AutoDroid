# AutoDroid 按键说话与系统 TTS Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 16 — 按键说话与系统 TTS」，以及正文的「目标与非目标」（第三档才做系统 `SpeechRecognizer`，按下才听、非常驻麦克风，不做 Porcupine 和热词）「总体结构」（`speech` 与 `overlay` 调用同一套 `task`）「一次任务的时序」（第三档把识别文本送进同一入口；命中本地说法本地执行，否则走云端条件）「任务状态机」（语音不新增状态；任务非空闲时 `start` 拒绝）「工具与模型协议」（`done.summary` 不超过 80 个汉字，只用于任务页和 TTS）「首次使用检查」（不加语音项）「设置」（按键说话和朗读一行；关闭后不申请麦克风前台服务）「失败语义」的停止控制表（第三档麦克风段另加 `microphone` 和 `FOREGROUND_SERVICE_MICROPHONE`；任务前台服务不带麦克风类型）「安全与隐私」（麦克风只在按下之后打开；松手或停止就结束识别并退出前台类型；系统指示器可见）「可观察性」（TTS 只播报 `done.summary` 和停止原因；超过约 80 个汉字只播报「详情在界面上」）「交付与回滚」和 Key Decision 18；`TaskEngine.start`、`TaskRequest`、任务页和停止路径以 `doc/plans/tech-plan/2026-12-03-pr7-tier1-task-engine-wlan.md` 为准，`done.summary`、终态原因、通知和任务前台服务以 `2026-12-03-pr13-tool-gateway-cloud-loop.md` 为准，悬浮球、面板、`overlayUiState` 和 800ms 长按紧急停止以 `2026-12-03-pr15-floating-ball.md` 为准；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 到 PR3 已经在 `com.autodroid.assistant` 里落地：进程内唯一的 `RootShell`、`DeviceProbe` 的 root 与 SELinux 检查、六字段本机日志、`StopController`、`LocalDataEraser`，以及主界面、设置和日志三个界面。当前清单只有这三个 `Activity`，没有权限、`service`、`receiver`、`provider`；`AutoDroidApp` 只建探针、日志、停止标志和删除数据；`StopReason` 只有 `UserStop`；`strings.xml` 只有第一档文案。PR4 到 PR15 目前只有 Tech Plan，代码还没进仓库。

PR16 是第三档的第二步：第一次出现麦克风、`SpeechRecognizer`、系统 TTS 和第二个前台服务（麦克风段）。它不实现五条固定任务（PR14）、悬浮球本体（PR15）和开机拉起（PR17），也不新增工具、模型路径、任务状态或停止原因。

2026-12-03 在本机和目标设备上核对到的事实：

- Pixel 8（shiba），系统 `CP3A.261005.005`，Android 17 / SDK 37，SELinux `Enforcing`，root 域 `u:r:magisk:s0`。
- dump 一次 2.4–3.5 秒。语音识别从按下到开始听、松手后多久给最终结果，这台设备上还没有数据，列入「核心验证」。
- 应用还没有麦克风权限、TTS 初始化、`SpeechRecognizer`、`SpeechActivity` 或麦克风前台服务。`POST_NOTIFICATIONS` 由 PR13 声明并在 `TaskActivity` 首次请求；PR16 只在语音设置打开时读状态，不重复请求，和 PR13 共享 `notification_requested` 标志。本机未复测通知权限与麦克风前台服务通知的组合。
- 本机识别服务、TTS 引擎、中文支持和麦克风指示器归属都没有实测。`SpeechRecognizer.isRecognitionAvailable` 在缺少 `<queries>` 时可能为假，TTS 引擎的发现也受同一套包可见性规则影响。
- 麦克风前台服务是 `microphone` 类型，受 Android 14+ 的 while-in-use 规则约束：应用必须在有可见 Activity 时启动它。`SYSTEM_ALERT_WINDOW` 只负责悬浮窗，不在 while-in-use 豁免表里，不能作为后台启动麦克风服务的依据。本 Plan 用可见的 `SpeechActivity` 承担这个入口。

PR16 的边界固定：

| 本 PR 做 | 本 PR 不做 |
| --- | --- |
| 面板里的「语音输入」按钮和可见的 `SpeechActivity`（按住、松手、滑开取消） | 常驻麦克风、热词、Porcupine、自定义识别引擎 |
| 系统 `SpeechRecognizer`、中文、只取最终结果 | 录音文件、`AudioRecord`、`MediaRecorder`、应用自己上传音频 |
| 识别结果进现有的 `TaskEngine.start` | 新的任务入口、新的 `TaskRequest` 字段、第二套模型路径 |
| 麦克风前台服务与 `microphone` 类型，只在 `SpeechActivity` 可见且按下那段 | 把任务前台服务改成麦克风类型、运行时切换类型 |
| 系统 TTS 朗读 `done.summary` 和停止原因 | 长文朗读、屏幕文字、任务句子、日志、通知朗读 |
| 设置行「按键说话和朗读」和麦克风权限申请 | 启动时申请权限、开机拉起、新工具、新状态、新停止原因 |

## 核心目标

1. 悬浮球面板的「语音输入」按钮只打开可见的 `SpeechActivity`；在 Activity 里按住「按住说话」才启动麦克风前台服务，服务就绪后启动系统 `SpeechRecognizer`，松手结束识别；最佳假设非空才交给 `TaskEngine.start`，命中本地说法就本地执行，否则走现有云端条件。空结果、取消、识别错误、超时都不建任务。麦克风只在这一段存在，松手就停麦克风前台服务，取消或错误后立即销毁识别器；`SpeechActivity` 在松手、取消、错误或结果后结束。Activity 不可见时不启动麦克风前台服务；设置关闭时面板不显示「语音输入」，不启动麦克风前台服务；应用启动不申请麦克风权限。
2. 系统 TTS 只朗读两种内容：完成任务的 `done.summary`，以及停止或失败的原因。超过 80 个码点的结果只播报「详情在界面上。」，正文留在任务页。不朗读屏幕文字、任务句子、日志或通知。TTS 初始化失败不影响按键说话，设置行写明「朗读不可用」。

## 核心设计

### 范围与边界

- 第三档的入口仍然是悬浮球：面板里的「语音输入」按钮打开 `speech.SpeechActivity`，由 Activity 里的「按住说话」启动麦克风前台服务和识别器。任务页不加第二个语音按钮，避免两套麦克风生命周期。
- `SpeechActivity` 是可见 Activity，清单固定 `android:exported="false"`、`android:excludeFromRecents="true"`、`android:noHistory="true"`，主题半透明，不显示屏幕正文或任务句子。麦克风前台服务和 `SpeechRecognizer` 只在 Activity 可见时启动；Activity 不可见、松手、取消或结束后停止服务。`SYSTEM_ALERT_WINDOW` 只负责悬浮窗，不满足 Android 14+ 的 while-in-use 规则，不能代替可见 Activity。
- `speech` 包只做识别、麦克风前台服务和朗读。它不读屏幕、不解析 dump、不发模型请求、不持有 shell、不判断本地说法；匹配和云端条件仍由 `TaskEngine.start` 在「检查设备」里决定。
- 不新增 `TaskState`、`StopReason`、工具、预算或日志事件。识别错误只在 `SpeechActivity` 里显示一句提示，没有任务、没有终态行。
- 不新增 `TaskRequest` 字段。识别结果就是 `TaskRequest(phrase)`，和固定任务、说法走同一个入口。
- 不做 `AudioRecord`、`MediaRecorder`、音频文件、热词、常驻监听、开机脚本、Porcupine 或任何自定义识别引擎。系统识别服务可能把音频发到它自己的服务器；应用不额外上传音频。
- 回滚：PR16 没有 Magisk 模块或开机脚本。关闭「按键说话和朗读」就不再启动麦克风前台服务、不再朗读；卸载应用会一起移除权限和偏好，不撤销 Magisk 授权。

### 依赖

| 依赖 | 本 Plan 消费的入口 | 状态 |
| --- | --- | --- |
| PR7 | `TaskEngine.start(TaskRequest)`、`TaskTerminal`、任务序号、日志和任务页 | 只有 Tech Plan，必须先实现 |
| PR13 | `TaskTerminal.summary`、终态原因、`TaskForegroundService`、通知渠道和 `startForeground` 的写法 | 只有 Tech Plan，必须先实现 |
| PR15 | `FloatingBallController`、`FloatingPanelView`、`overlayUiState`、`overlay_start_rejected` | 只有 Tech Plan，必须先实现 |

PR4 到 PR12 通过 PR7 / PR13 间接依赖。PR16 只消费这些入口，不修改它们的判定。

### 包与文件

| 文件 | 内容 | 职责 |
| --- | --- | --- |
| `speech/SpeechActivity.kt` | `SpeechActivity` | 可见入口；按住说话、松手/取消收尾、`onStop` 清理 |
| `speech/PressToTalkController.kt` | `PressToTalkController` | 按下、松手、取消、30 秒上限、识别器生命周期、可用性检查 |
| `speech/SpeechRecognizerFactory.kt` | `SpeechRecognizerFactory`、`SpeechRecognizerHandle` | 识别器创建、启动、停止、取消、销毁的薄接口，生产实现包系统类 |
| `speech/SpeechForegroundService.kt` | `SpeechForegroundService` | 麦克风前台服务、渠道、通知、`startForeground` |
| `speech/SpeechForegroundController.kt` | `SpeechForegroundController`、`SpeechForegroundState` | 启动服务、等就绪、停止、失败状态 |
| `speech/SpeechOutput.kt` | `SpeechOutput`、`SpeechOutputState` | TTS 初始化、语言、朗读、音频焦点、关闭 |
| `speech/TtsEngine.kt` | `TtsEngine` | `TextToSpeech` 的薄接口，供 `SpeechOutput` 和测试 fake 使用 |
| `speech/SpokenResult.kt` | `SpokenResult`、`spokenResult` | 终态到朗读内容的纯映射，含 80 码点回退 |
| `speech/RecognizedPhrase.kt` | `recognizedPhrase` | 识别结果到句子的纯映射 |
| `speech/SpeechSettings.kt` | `SpeechSettings` | 设置开关的持久化和读取 |
| `speech/SpeechStatus.kt` | `SpeechSettingStatus`、`shouldShowSpeechRow`、`speechSettingStatus` | 面板行和设置行的纯映射；含 `ForegroundUnavailable` |
| `speech/SpeechNotice.kt` | `SpeechNotice` | 面板提示的种类，不含任务原因 |
| `data/LocalData.kt` | 修改 | 增加清除 `SharedPreferences` 的 `speech` 偏好入口 |
| `data/LocalDataEraser.kt` | 修改 | `eraseAll()` 在目录删除之后清 `speech` 偏好 |
| `overlay/FloatingPanelView.kt` | 修改 | 语音按钮、提示文字 |
| `overlay/FloatingBallController.kt` | 修改 | 语音按钮打开 `SpeechActivity`，不转发触摸 |
| `overlay/OverlayUiState.kt` | 修改 | `showSpeech` 字段 |
| `AutoDroidApp.kt` | 修改 | 建语音设置、前台控制器、朗读和按键说话控制器 |
| `ui/SettingsActivity.kt`、`res/layout/activity_settings.xml` | 修改 | 「按键说话和朗读」开关和状态行；删除后取消 TTS 和语音段 |
| `res/layout/activity_speech.xml` | 新建 | 半透明界面、状态文字、按住说话按钮 |
| `res/values/strings.xml` | 修改 | 语音按钮、提示、通知、朗读固定句 |
| `AndroidManifest.xml` | 修改 | 麦克风权限、麦克风前台服务、`SpeechActivity`、两条 `<queries>` |

`speech` 只 import `task` 的 `TaskTerminal`、`TaskState`、根包 `AutoDroidApp` 和平台类；不 import `overlay`、`ui`、`exec`、`model`、`tool`、`perception`。`overlay` 和 `ui` 可以 import `speech`。`TaskRequest` 和 `TaskEngine.start` 由 `AutoDroidApp` 在 `PressToTalkController` 的 `onPhrase` 回调里接，`speech` 不直接构造 `TaskRequest`。

### 入口：面板按钮与 SpeechActivity

- 位置：`FloatingPanelView` 的触发小节顶部，触发列表之前。第一行是「语音输入」按钮，下面一行小字显示设置状态或提示。面板其余顺序不变：标题、状态、语音按钮、触发列表、暂停/恢复、紧急停止、关闭。
- 语音按钮只在 `shouldShowSpeechRow(enabled, recognizerAvailable, micGranted, notificationUsable, taskIdleOrTerminal)` 为真时出现：设置开、识别服务可用、麦克风权限已给、通知可用、任务处于 `Idle` 或终态。任务非空闲（含暂停和 `Stopping`）时和触发列表一起隐藏，任务终态后重新出现。面板每次打开时重算这五个条件；设置页改过开关后，下一次打开面板生效。
- 点按语音按钮只做两件事：关闭面板，用 `FLAG_ACTIVITY_NEW_TASK` 启动 `speech.SpeechActivity`。面板和 `FloatingBallController` 不启动麦克风前台服务、不建识别器、不提交句子。
- `SpeechActivity` 是半透明可见界面，`exported=false`、`excludeFromRecents=true`、`noHistory=true`，里面只有状态文字和「按住说话」按钮。Activity 可见是启动 `microphone` 前台服务的前提；`SYSTEM_ALERT_WINDOW` 不是 while-in-use 豁免，不能代替它。Activity 打开时按同一判定再检查一次，不满足就显示状态并结束。
- `PressToTalkController` 由 Activity 驱动：按下、松手、取消、30 秒上限都在 Activity 可见时发生。松手、取消、识别错误或拿到结果后停止麦克风前台服务并 `finish()`；`onStop` / `onPause` 也取消正在进行的段并停服务，不在后台留麦克风。
- 球的 800ms 长按仍然只调用 `TaskEngine.stop(EmergencyStop)`，语音按钮不调用 `stop`，也不改变长按阈值；按住语音按钮多久都不会停止任务。
- 任务页不加语音按钮。TTS 对任务页、悬浮球触发的任务和本地过程用同一规则：只有 `done.summary` 或停止原因才出声。语音输入只有一个入口。
- 代价是语音输入依赖悬浮窗权限：没有 `SYSTEM_ALERT_WINDOW` 时面板不存在，设置行写明「悬浮窗未允许，语音入口不可用。」，TTS 仍可用。打开 `SpeechActivity` 后，麦克风服务按可见 Activity 规则启动，不靠悬浮窗豁免。

### 按下、松手与取消

下文把一次按下到收尾叫一段，同一时间只有一段。

| 事件 | 当前状态 | 行为 |
| --- | --- | --- |
| `ACTION_DOWN` | Activity 可见，`Idle` 或终态 | 用 `shouldShowSpeechRow(enabled, recognizerAvailable, micGranted, notificationUsable, taskIdleOrTerminal)` 和 `foreground.state != Unavailable` 重查；通过则先停朗读，再启动麦克风前台服务，进入 `Starting`；任务非空闲时隐藏按钮并 `cancel()`，不会进入这一行 |
| 服务就绪 | `Starting` | 在主线程建识别器并 `startListening`，进入 `Listening`；行文「正在听…」 |
| 服务 5 秒未就绪 | `Starting` | 放弃这一段，提示「语音不可用。」；不建识别器 |
| `ACTION_UP`，按住 < 300ms | `Listening` | `cancel()`，结束这一段，提示「按住说话，松手结束。」 |
| `ACTION_UP`，按住 ≥ 300ms | `Listening` | `stopListening()` 并立即停麦克风前台服务，进入 `Finishing`，最多等 2 秒最终结果 |
| `ACTION_UP` | `Starting` | 放弃这一段，不补听，提示「语音还没准备好。」 |
| 手指滑出按钮超过 slop，或 `ACTION_CANCEL` | 任意 | `cancel()`，结束这一段，不提示 |
| 最终结果，松手前或松手后 | `Listening` / `Finishing` | 结束这一段；有可用句子就提交，否则提示「没有听清。」 |
| 识别错误 | `Listening` / `Finishing` | 结束这一段，按错误表提示，不重试 |
| 30 秒到 | `Starting` / `Listening` | `cancel()`，结束这一段，提示「说话时间过长，已取消。」 |
| 2 秒结果超时 | `Finishing` | `cancel()`，结束这一段，提示「没有听清。」 |
| Activity 关闭、`onStop` / `onPause`、设置关闭 | 任意 | `cancel()`，结束这一段，停麦克风前台服务，不提示 |
| 没有可见 Activity | 任意 | 不启动这一段，不调用 `startForegroundService`；没有可用的按住按钮 |

| 常量 | 值 | 作用 |
| --- | --- | --- |
| `MIN_PRESS_MS` | 300 | 短于这个时长的按压当误触，不建任务 |
| `MAX_LISTEN_MS` | 30_000 | 一段的硬上限，防触摸事件丢失后麦克风留在后台 |
| `RESULT_TIMEOUT_MS` | 2_000 | 松手后等最终结果的上限 |
| `SERVICE_READY_TIMEOUT_MS` | 5_000 | 等 `startForeground` 成功，和 PR13 的任务服务一致 |
| `CANCEL_SLOP` | `ViewConfiguration.getScaledTouchSlop()` | 滑出按钮多远算取消 |

- `ACTION_UP` 发生在 `Finishing` 时什么都不做，避免第二次提交。
- 一段没有结束时再按下不开始第二段；同一时间只有一个识别器、一个麦克风前台服务。
- 识别服务可能在松手前就给出最终结果（说话中间停顿）。先结束这一段并提交，松手不再重复提交。
- 一段结束时按这个顺序收尾：段号加一、`cancel()`（如果还没正常结束）、`destroy()`、停麦克风前台服务、清计时器、`onListeningChanged(false)`。松手时已经先停过服务，`endSegment()` 再调一次是幂等的。有句子时先收尾再 `onPhrase`，任务开始前已经请求停掉麦克风前台服务。收尾后 `SpeechActivity` 调用 `finish()`；`onStop` 再调一次 `cancel()` / `stop()` 也是幂等的。段号让取消后迟到的回调变成空操作。
- 面板里的 `ScrollView` 滚动不会触发语音按钮；按钮只处理点击，不处理按住、滑动或取消。
- 只处理第一个手指；第二根手指按下或抬起不改变这一段。

### 识别会话

- 可用性只用一个检查：`SpeechRecognizer.isRecognitionAvailable(context)`。为假时设置行显示「本机没有语音识别。」，面板不显示语音按钮。
- 每段在应用主线程 `SpeechRecognizer.createSpeechRecognizer(context)`，同一段结束时 `cancel()` 加 `destroy()`，不复用。`SpeechRecognizer` 只在主线程调用，回调也在主线程（创建线程）。
- `startListening` 的 Intent：

  | 项 | 值 |
  | --- | --- |
  | action | `RecognizerIntent.ACTION_RECOGNIZE_SPEECH`（`android.speech.action.RECOGNIZE_SPEECH`） |
  | `EXTRA_LANGUAGE_MODEL` | `RecognizerIntent.LANGUAGE_MODEL_FREE_FORM` |
  | `EXTRA_LANGUAGE` | `Locale.SIMPLIFIED_CHINESE.toLanguageTag()`，本机是 `zh-CN` |
  | `EXTRA_MAX_RESULTS` | `1` |
  | `EXTRA_PARTIAL_RESULTS` | `false` |
  | `EXTRA_PREFER_OFFLINE` | `true` |
  | `EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS` | `2000` |

- 不用 `RecognizerIntent.ACTION_RECOGNIZE_SPEECH` 的 Activity 入口，不弹系统识别对话框；只用 `SpeechRecognizer`。
- `EXTRA_PREFER_OFFLINE` 和静音长度都是提示，识别服务可以不遵守。前者用来优先本机识别，后者减少说话中间停顿就结束；设备上按实际行为记录。
- 只看 `RESULTS_RECOGNITION` 的第 0 条。`trim()` 后为空就是没有结果。系统给了 `CONFIDENCE_SCORES` 也不设数值阈值：分数是可选的，不同识别服务不一致，自造阈值会把正常句子静默丢掉。低置信度由识别服务用 `ERROR_NO_MATCH` 表达。
- `onPartialResults` 不显示、不提交；面板不出现半句文字。
- 识别错误：

  | `onError` | 面板提示 | 建任务 |
  | --- | --- | --- |
  | `ERROR_NO_MATCH`、`ERROR_SPEECH_TIMEOUT` | 没有听清。 | 否 |
  | `ERROR_RECOGNIZER_BUSY` | 语音识别忙，请稍后再试。 | 否 |
  | `ERROR_INSUFFICIENT_PERMISSIONS` | 没有麦克风权限。 | 否 |
  | `ERROR_NETWORK`、`ERROR_NETWORK_TIMEOUT`、`ERROR_SERVER`、`ERROR_CLIENT`、`ERROR_AUDIO`、其余 | 语音不可用。 | 否 |

- `cancel()` 之后迟到的 `onError`（常见是 `ERROR_CLIENT`）按段号丢弃。
- `createSpeechRecognizer` 或 `startListening` 抛 `IllegalStateException`、`SecurityException` 时，按「语音不可用。」收尾，不崩溃、不重试。

### 结果路由

- `recognizedPhrase(results)` 只取第 0 条，去掉首尾空白；空串或只有空白返回 null。不截断、不改写、不做同音替换。
- 有句子时，`SpeechActivity` 先收尾并 `finish()`（面板在点按钮时已经关闭，不会盖住第一次观察），再由 `AutoDroidApp` 的 `onPhrase` 回调 `appScope.launch { taskEngine.start(TaskRequest(phrase)) }` 提交。主线程不等待任务。
- 不走 `startProcedure`：识别结果只有句子，没有过程名。说「打开 WLAN」时，`start` 在「检查设备」里按本地说法命中 `OpenWlan`，过程名由引擎取，不由语音层拼。
- 本地说法优先、未命中再走云端条件，都是 `TaskEngine` 在「检查设备」里的现有顺序。语音层不先匹配、不检查密钥、不检查无障碍，也不读屏幕。
- `start` 返回 null 时沿用 PR15 的「任务未开始。」；不分配任务、不写日志、不改状态。任务里的 `ApiKeyMissing` 等终态由引擎按 PR13 处理，语音层不另加原因。
- 识别文本不写日志、不进通知、不在面板回显；提交后临时变量丢掉。任务页照旧不显示句子（PR7）。
- 识别结果只有识别器给的句子，不拼接当前屏幕、不读 `Observation`、不带 `done.summary`。

### 麦克风前台服务与权限

`AndroidManifest.xml` 增加：

```xml
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />

<queries>
    <intent>
        <action android:name="android.speech.RecognitionService" />
    </intent>
    <intent>
        <action android:name="android.intent.action.TTS_SERVICE" />
    </intent>
</queries>

<activity
    android:name=".speech.SpeechActivity"
    android:exported="false"
    android:excludeFromRecents="true"
    android:noHistory="true"
    android:theme="@android:style/Theme.Translucent.NoTitleBar" />

<service
    android:name=".speech.SpeechForegroundService"
    android:exported="false"
    android:foregroundServiceType="microphone"
    android:stopWithTask="false" />
```

- `FOREGROUND_SERVICE`、`SYSTEM_ALERT_WINDOW` 和 `POST_NOTIFICATIONS` 已由 PR13 / PR15 加入，本 PR 不重复声明。不加 `RECORD_AUDIO` 之外的麦克风权限、receiver、provider、`BOOT_COMPLETED` 或 `QUERY_ALL_PACKAGES`。
- 两条 `<queries>` 是平台在 Android 11 以后发现识别服务和 TTS 引擎所需的 intent 查询，不枚举安装包。架构的 `<queries>` 规则已经允许这两条，见「API / 接口」前一段，不再需要 Owner 决定。

服务与通知：

- `SpeechForegroundService` 只负责前台类型和通知，不建识别器、不持有 shell、不发模型请求、不写日志；识别器在 `PressToTalkController` 里。
- 渠道 id `speech`，名称「语音输入」，重要性 `IMPORTANCE_LOW`，无声音、无振动、不显示角标；在服务 `onCreate` 里幂等创建。
- 通知 id 固定为 2（任务通知是 1）；标题「AutoDroid 语音」，正文「正在听…」；`setOngoing(true)`、`setOnlyAlertOnce(true)`、`setShowWhen(false)`、`setCategory(Notification.CATEGORY_SERVICE)`；小图标用平台自带的 drawable。没有动作按钮，不显示识别文本、任务句子、摘要或屏幕文字。
- `onStartCommand` 在返回前调用 `startForeground(2, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)`，成功后才通知控制器 `Ready`。返回 `START_NOT_STICKY`，进程被杀后不自动重启。
- 控制器状态：`Stopped`、`Starting`、`Ready`、`Unavailable`。`start()` 先置 `Starting` 再 `startForegroundService`；`stop()` 调 `stopService`，幂等；`onDestroy` 移除通知。
- 顺序固定：按下 → 启服务 → `Ready` → `startListening`。服务没就绪就不打开识别器，避免没有麦克风前台类型时访问麦克风。
- 结束顺序：松手 → `stopListening()` → `stopService`（麦克风这一段结束）；最终结果或 2 秒超时后再 `destroy()`。正常松手后麦克风指示应在 2 秒内消失，服务不再出现在 `dumpsys activity services`。

失败处理：

| 失败点 | 行为 |
| --- | --- |
| `startForegroundService` 抛 `ForegroundServiceStartNotAllowedException`、`SecurityException` | 不建识别器；提示「语音不可用。」；不重试、不换启动方式 |
| `startForeground` 抛异常（含类型或权限问题） | 服务 `stopSelf()`；控制器置 `Unavailable`；提示；不换类型重试 |
| 5 秒内没到 `Ready` | `stopService`；提示；不建识别器 |
| 服务被系统停止 | 控制器回 `Stopped`；下一次按下重新启动 |

- 没有任务时也允许这一段前台服务，它只服务按下说话，不依赖 PR13 的任务服务，并且只从可见的 `SpeechActivity` 启动。PR13 的服务仍是 `specialUse`、不带麦克风；任务开始前已经请求停掉麦克风前台服务，两个通知不会长期并存。
- 麦克风指示：识别期间系统显示指示器；归属可能是本应用，也可能是系统识别服务，设备上记录实际显示的应用名，不把「显示 AutoDroid」当成验收条件。松手、取消、错误后指示必须消失。
- while-in-use：`microphone` 类型前台服务要求应用有可见 Activity。`SpeechActivity` 可见时才允许 `SpeechForegroundController.start()`，不可见时直接拒绝，不调用 `startForegroundService`；`SYSTEM_ALERT_WINDOW` 只负责悬浮窗，不满足这条规则，不作为启动依据。启动失败时语音入口不可用，不绕过限制、不改成先启动识别器。
- `POST_NOTIFICATIONS` 已在架构第二档权限清单里，由 PR13 声明并在 `TaskActivity` 首次请求。PR16 只在语音设置打开时读状态，不重复请求；和 PR13 共享 `notification_requested` 标志，已请求过就不再弹框。拒绝通知权限或系统通知被关闭时，语音按钮不出现，状态写「通知不可用。」，不启动麦克风前台服务；设置仍可打开用于朗读。不把「麦克风指示器仍可见」当成通知可用的替代。不反复弹框、不跳系统设置。

### 朗读

- `SpeechOutput` 由 `AutoDroidApp` 持有，跟进程同寿命。设置打开时 `setEnabled(true)`：创建 `TextToSpeech(context, listener)`，状态 `Initializing`；初始化成功后 `setLanguage(Locale.SIMPLIFIED_CHINESE)`，返回 `LANG_MISSING_DATA` 或 `LANG_NOT_SUPPORTED` 时置 `Unavailable`；再设置 `AudioAttributes`（`USAGE_ASSISTANT`、`CONTENT_TYPE_SPEECH`）和 `UtteranceProgressListener`。
- 朗读触发：订阅 `TaskEngine.lastTerminal`，丢掉订阅时的第一个重放值（`lastTerminal` 在新任务开始时清空，所以之后每个值都是新终态）。只在设置打开时订阅。
- 朗读内容只有 `spokenResult(terminal)` 的返回值：

  | 终态 | 朗读 |
  | --- | --- |
  | `Completed`，`summary` 非空且不超过 80 个码点 | `summary` 原文 |
  | `Completed`，`summary` 超过 80 个码点 | 详情在界面上。 |
  | `Completed`，`summary` 为 null 或空 | 不朗读 |
  | `Stopped`，有原因 | 已停止：`<原因>`。 |
  | `Failed`，有原因 | 失败：`<原因>`。 |
  | `Stopped` / `Failed`，原因为 null（契约外） | 不朗读 |
  | 非终态 | 不朗读 |

- 只朗读 `done.summary` 和停止原因；本地 WLAN 过程没有 `done.summary`，完成时不出声，任务页显示完成。

- 80 按 Unicode 码点算，和 PR13 校验 `done.summary` 的口径一致（`codePointCount`）。PR13 已经拒绝超过 80 的摘要，这里的回退是保护，不靠它处理正常路径。
- 停止原因用枚举名，和任务页、日志同一套词（例如 `UserStop`、`DumpFailed`）。本版不另造中文原因词表，TTS 直接读枚举名。
- 不做长文朗读：不读屏幕文字、任务句子、说法、日志、通知、`reasoning_content`，也不把摘要和原因拼成一段。
- 音频焦点：朗读前请求 `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`，`UtteranceProgressListener` 的 `onDone` / `onError` / `onStop` 里放弃焦点；焦点被别的应用拿走时 `stop()`；请求被拒就不朗读，不重试。
- 新的终态到来时先 `stop()` 再读，`QUEUE_FLUSH`，不排队。按下说话时也先 `stop()`，避免朗读盖住说话。
- TTS 还在 `Initializing` 时到达的终态直接跳过，不排队、不补读；初始化完成后只读之后的新终态。
- 初始化失败：状态 `Unavailable`，没有朗读、没有崩溃、没有重试循环；设置行写「朗读不可用。」，按键说话不受影响。关闭设置或进程结束时 `shutdown()`；`Application.onTerminate` 在真机上不保证调用，不依赖它。
- TTS 不写日志，不把摘要或朗读文本写进 `ops.jsonl`，不进通知。

### 设置行

- `SettingsActivity` 的「任务」小节加一个 `Switch`，文字「按键说话和朗读」，下面一行状态。放在停止当前任务之后、数据小节之前。任务页不加。
- 默认关闭（存储里没有键时为 false）。开启过一次后写进 `SharedPreferences` 的 `speech` 文件、键 `enabled`；架构的数据表已加入「按键说话开关」一行，删除本机数据时清除并恢复默认关闭。
- 打开：由 `SettingsActivity.requestPermissions` 只请求 `RECORD_AUDIO`（如果尚未授予）；`POST_NOTIFICATIONS` 不在本 PR 请求，由 PR13 的 `TaskActivity` 首次请求。麦克风授予后写 true 并 `SpeechOutput.setEnabled(true)`；麦克风被拒绝时保持 false，状态写「没有麦克风权限。」；通知权限未授予、已拒绝或系统通知关闭时仍写 true 供朗读使用，状态写「通知不可用。」，语音按钮不出现、不启动麦克风前台服务。`notification_requested` 标志和 PR13 共享；PR16 只读它，不重复请求。不在应用启动、主界面或悬浮球里申请权限，悬浮球没有 Activity，也不跳系统设置页。
- 关闭：取消正在进行的这一段，`SpeechOutput.setEnabled(false)`，不再启动麦克风前台服务。
- `onResume` 重算状态：识别服务、麦克风权限、悬浮窗权限、TTS 状态都读当时的值。TTS 还在初始化时按可用处理，初始化失败后才显示「朗读不可用。」，避免每次打开设置都闪一下。

| 存储状态与条件 | 状态行 | 开关 |
| --- | --- | --- |
| 关 | 打开后点悬浮球面板里的「语音输入」，再按住「按住说话」。 | 识别服务存在时可打开 |
| 开，没有识别服务 | 本机没有语音识别。 | 可关闭，不能再打开 |
| 开，没有麦克风权限 | 没有麦克风权限。 | 可关闭；重新打开会再申请一次 |
| 开，通知不可用 | 通知不可用。 | 可关闭；在系统设置里打开通知后再试 |
| 开，前台服务不可用 | 语音前台服务不可用。 | 可关闭；下次按住时重试启动，不换服务类型 |
| 开，悬浮窗未允许 | 悬浮窗未允许，语音入口不可用。 | 可关闭；朗读仍可用 |
| 开，朗读不可用 | 朗读不可用。 | 可关闭；按键说话仍可用 |
| 开，全部可用 | 空 | 可关闭 |

- 状态优先级固定：没有识别服务 → 没有麦克风权限 → 通知不可用 → 前台服务不可用 → 悬浮窗未允许 → 朗读不可用。一次只显示第一条，不堆多句。
- 开关的可用性：`recognizerAvailable || storedEnabled`。识别服务不存在且当前是关时，开关置灰；已经在开的状态仍然可以关掉。
- 「删除本机数据」由 PR16 修改 `data/LocalData` 和 `data/LocalDataEraser`：`eraseAll()` 在目录删除之后清 `speech` 偏好并恢复默认关闭，目录顺序保持 PR3 / PR8 / PR11 的交接。`SpeechSettings` 在 eraser 之前建，或给 eraser 注入 `clearSpeech`。删除回调同时 `SpeechOutput.setEnabled(false)` 和 `pressToTalk.cancel()`，取消 TTS 和正在进行的语音段。`LocalDataEraserTest` 断言 `speech` 被清、`other.txt` 仍保留。
- 备份口径按 PR1：`allowBackup=false` 只关闭云备份；D2D 由 `dataExtractionRules` 的 `<device-transfer>` 排除 `sharedpref` 等五个域。删除本机数据只删应用私有文件和这个偏好，不依赖备份开关。
- 首次使用检查不加语音项；检查清单仍只有 root、SELinux、构建号、无障碍、密钥和已验证应用。

### 与 PR15、任务状态机的关系

- 语音按钮和球的长按无关。长按 800ms 仍是 `TaskEngine.stop(EmergencyStop)`；语音按钮只打开 `SpeechActivity`，不调用 `stop`，也不改变长按阈值。
- 任务非空闲时语音按钮和触发列表一起隐藏。暂停中的任务不能从语音开始第二个任务，只能恢复或停止；`TaskEngine.start` 在非空闲时返回 null，语音层按「任务未开始。」处理。
- `TaskState` 仍是十个值，`StopReason` 不新增成员。识别失败不是任务终态，不写日志、不进任务页。
- `OverlayUiState` 增加 `showSpeech`，`overlayUiState(state, terminal, paused, hasTriggers, speechReady)` 计算它；PR15 的 `OverlayUiStateTest` 同步加参数和用例。`showSpeech` 只表示按钮可见，不代表正在听；「正在听…」和提示由 `SpeechActivity` 维护，`apply(uiState)` 不覆盖。
- 打开 `SpeechActivity` 后，段的生命周期由 Activity 的 `onStop` / `onPause` 管理；面板关闭、球被移除不影响已经在 Activity 里的这一句，Activity 不可见时一定取消并停服务。
- 语音按钮继承面板的 `importantForAccessibility = NO_HIDE_DESCENDANTS`，TalkBack 读不到按钮；`SpeechActivity` 本身是可见 Activity，TalkBack 可以访问其中的「按住说话」。这是 PR15 面板取舍的延续，列入「风险与决策」。

## 关键实现

1. 改 `AndroidManifest.xml`：加 `RECORD_AUDIO`、`FOREGROUND_SERVICE_MICROPHONE`、`speech.SpeechForegroundService`（类型 `microphone`）、`speech.SpeechActivity`（`exported=false`、`excludeFromRecents=true`、`noHistory=true`、半透明主题），加识别服务和 TTS 引擎两条 `<queries>`；`POST_NOTIFICATIONS` 已由 PR13 声明，不重复；不加 receiver、provider。

2. 新建 `speech/SpeechSettings.kt`：`SharedPreferences` 的 `speech` 文件、键 `enabled`，默认 false；另存共享的 `notification_requested` 标志；`var enabled` 读写；`clear()` 清空 `speech` 文件供 eraser 调用；不缓存进程级副本。

3. 新建 `speech/SpeechForegroundService.kt`：
   - 渠道 `speech`、通知 id 2、标题和正文按「麦克风前台服务与权限」；
   - `onCreate` 创建渠道；`onStartCommand` 先 `startForeground(2, notification, FOREGROUND_SERVICE_TYPE_MICROPHONE)`，再通知 `AutoDroidApp.speechForeground.onReady()`；异常时 `onUnavailable()` 并 `stopSelf()`；
   - `onDestroy` 移除通知并通知控制器 `onStopped()`；不碰识别器、任务和 shell。

4. 新建 `speech/SpeechForegroundController.kt`：
   - 构造参数 `context`、`appScope`、`isActivityVisible: () -> Boolean`；`StateFlow<SpeechForegroundState>`；`suspend fun start(): Boolean`、`stop()`、`onReady()`、`onStopped()`、`onUnavailable()`；
   - `start()` 先检查 `isActivityVisible()`；为假直接返回 false，不调用 `startForegroundService`。`SpeechActivity` 在 `onResume` 把标志置真、`onStop` 置假；在 `appScope` 的协程里最多等 5 秒 `Ready`，不阻塞主线程；超时或异常返回 false 并 `stopService`；
   - `stop()` 幂等，停止后状态回 `Stopped`；`onStopped()` 只在当前不是 `Unavailable` 时覆盖，失败状态保留到下一次 `start()`。

5. 新建 `speech/SpeechNotice.kt`：`enum class SpeechNotice { Disabled, NoPermission, NoRecognizer, NotReady, TooShort, NotHeard, Busy, Unavailable, TooLong }`；每种对应一条字符串，不含任务原因。

6. 新建 `speech/RecognizedPhrase.kt`：`fun recognizedPhrase(results: List<String>?): String?`，只取第 0 条，`trim()` 后为空返回 null。

7. 新建 `speech/SpokenResult.kt`：`sealed interface SpokenResult`（`Summary`、`Stopped`、`Failed`、`DetailsOnScreen`）和 `fun spokenResult(terminal: TaskTerminal, limit: Int = 80): SpokenResult?`；终态之外和没有摘要的完成返回 null；长度用 `codePointCount`。

8. 新建 `speech/SpeechOutput.kt`：
   - `SpeechOutputState { Off, Initializing, Ready, Unavailable }`；通过 `TtsEngine` 接口调用系统 `TextToSpeech`，JVM 测试注入 fake；
   - `setEnabled(true)` 初始化 TTS、设置语言和音频属性、启动 `lastTerminal` 收集；`setEnabled(false)` 取消收集并 `shutdown()`；
   - `stop()` 停当前朗读并放弃焦点；`speak(result)` 按 `SpokenResult` 取字符串，`QUEUE_FLUSH`；
   - 焦点请求和 `UtteranceProgressListener` 按「朗读」一节；所有 TTS 调用在主线程，回调切回主线程只做状态清理。

9. 新建 `speech/SpeechStatus.kt`：
   - `enum class SpeechSettingStatus { Off, NoRecognizer, NoMicPermission, NotificationUnavailable, ForegroundUnavailable, OverlayDenied, TtsUnavailable }`；
   - `shouldShowSpeechRow(enabled, recognizerAvailable, micGranted, notificationUsable, taskIdleOrTerminal)`；
   - `speechSettingStatus(enabled, recognizerAvailable, micGranted, notificationUsable, foregroundAvailable, overlayAllowed, ttsAvailable)`，按固定优先级；`notificationUsable` 是权限已授予、系统通知未关闭，且 `NotificationManager.getNotificationChannel("speech")` 为 null 时按可用处理，渠道存在时再检查重要性不是 `IMPORTANCE_NONE`。

10. 新建 `speech/PressToTalkController.kt`：
    - 构造参数：`context`、`appScope`、`foreground`、`settings`、`recognizerFactory: SpeechRecognizerFactory`、`notificationUsable: () -> Boolean`、`taskIdleOrTerminal: () -> Boolean`、`onPhrase: (String) -> Unit`、`onNotice: (SpeechNotice) -> Unit`、`onListeningChanged: (Boolean) -> Unit`、`stopSpeaking: () -> Unit`；
    - `isReady()` 和 `press()` 复用同一个判定：`shouldShowSpeechRow(settings.enabled, SpeechRecognizer.isRecognitionAvailable(context), RECORD_AUDIO granted, notificationUsable(), taskIdleOrTerminal())`，再加 `foreground.state != Unavailable`；
    - `press()` 通过后 `stopSpeaking()`、进入 `Starting`，在 `appScope` 里调 `foreground.start()`；返回 false 时发对应提示；任务非空闲时 `cancel()` 并隐藏，不进入 `Starting`；
    - 服务 `Ready` 后在主线程用 `recognizerFactory` 建识别器、`startListening`、进入 `Listening`；服务就绪回调先看段号，松手前已经取消的段不建识别器；`release()`、`cancel()`、5 秒 / 2 秒 / 30 秒计时器按「按下、松手与取消」；
    - 段号保护迟到回调；`onResults` 走 `recognizedPhrase`，非空时先 `endSegment()` 再 `onPhrase`；结束统一走一个私有 `endSegment()`（`cancel()`、`destroy()`、`foreground.stop()`、清计时器）；
    - `isReady()` 供面板和 `SpeechActivity` 使用；`SpeechActivity` 在 `onResume` 后再调用 `press()` / `release()`。

11. 改 `overlay/FloatingPanelView.kt`：
    - 触发小节顶部加「语音输入」按钮和一行状态/提示；按钮用 `setOnClickListener` 打开 `SpeechActivity`，不注册触摸监听、不处理 DOWN/MOVE/UP/CANCEL；
    - 回调 `onOpenSpeech`；`setSpeechVisible(visible)`、`setSpeechNotice(notice)`；打开面板时清空上一次提示；`apply(uiState)` 只改可见性，不改提示文字；
    - 面板不显示「正在听」状态，这个状态在 `SpeechActivity` 里。

12. 改 `overlay/FloatingBallController.kt`：
    - 构造参数不再接 `PressToTalkController`；`overlayUiState` 传 `speechReady`（由设置、识别服务、权限、通知和任务状态算出的布尔）；
    - 语音按钮点击时先 `closePanel()`，再用 `FLAG_ACTIVITY_NEW_TASK` 启动 `SpeechActivity`；不转发按下/松手、不提交句子；
    - `detach()`、`closePanel()`、权限撤销只影响面板和球，不取消已经打开的 `SpeechActivity`；Activity 自己按 `onStop` 收尾；
    - 不改变长按、暂停/恢复和触发项的行为。

13. 新建 `speech/SpeechActivity.kt` 和 `res/layout/activity_speech.xml`：
    - Activity 从 `(application as AutoDroidApp).pressToTalk` 取控制器；可见时显示状态和「按住说话」按钮；`onCreate` / `onResume` 用 `pressToTalk.isReady()` 设置按钮可用性，不满足时显示状态并结束；
    - 按钮 `setOnTouchListener` 处理 DOWN/MOVE/UP/CANCEL，滑出 slop 取消，只处理第一个手指；DOWN 调 `pressToTalk.press()`，UP 调 `release()`，CANCEL 调 `cancel()`；
    - `onResume` 把可见标志置真，`onStop` / `onPause` 调 `pressToTalk.cancel()` 并置假；段结束、结果提交或错误后 `finish()`；
    - Activity 不自己建识别器、不直接调 `TaskEngine`，只通过 `pressToTalk` 和它的回调。

14. 改 `overlay/OverlayUiState.kt`：`OverlayUiState` 加 `showSpeech`，`overlayUiState` 加 `speechReady` 参数；`showSpeech = speechReady && (Idle 或终态)`。

15. 改 `AutoDroidApp.kt`：
    - 在日志、停止标志之后、`LocalDataEraser` 之前建 `SpeechSettings`，字段名 `speechSettings`；给 eraser 传 `clearSpeech` 或让它读同一个 `SpeechSettings`；
    - 建 `SpeechForegroundController`（字段 `speechForeground`），注入 `isActivityVisible`；标志由 `SpeechActivity` 的 `onResume` / `onStop` 更新；
    - `taskEngine` 建好后建 `SpeechOutput`（字段 `speechOutput`），按设置 `setEnabled(...)`；
    - 建 `PressToTalkController`（字段 `pressToTalk`），`onPhrase` 里 `appScope.launch { taskEngine.start(TaskRequest(phrase)) }`；
    - 顺序保证 `SpeechForegroundService` 被拉起时 `speechForeground` 已经存在。

16. 改 `ui/SettingsActivity.kt`、`res/layout/activity_settings.xml`：
    - 任务小节加 `Switch` 和状态 `TextView`；开关监听里只申请 `RECORD_AUDIO` 和 `SpeechOutput.setEnabled`；
    - `onRequestPermissionsResult` 处理允许和拒绝；`onResume` 重算状态并读 `notification_requested`；
    - 删除本机数据的回调里调 `speechOutput.setEnabled(false)` 和 `pressToTalk.cancel()`；
    - 不加跳转系统设置、不加二次弹窗、不在启动时申请，不请求 `POST_NOTIFICATIONS`。

17. 改 `res/values/strings.xml`：加「语音输入」「按住说话」、提示、状态、通知和朗读固定句。资源名按现有命名核对，文字为准；已有同文资源复用。

18. 加测试：`speech/RecognizedPhraseTest.kt`、`speech/SpokenResultTest.kt`、`speech/SpeechStatusTest.kt`、`speech/PressToTalkControllerTest.kt`、`speech/SpeechOutputTest.kt`，改 `overlay/OverlayUiStateTest.kt`、`data/LocalDataEraserTest.kt`；加 `androidTest/speech/SpeechManifestTest.kt`、`androidTest/speech/SpeechForegroundServiceTest.kt`；fake 放在 `test/speech/fake/`（`FakeSpeechRecognizerFactory`、`FakeTtsEngine`）。

19. 构建、JVM 测试、仪器测试、设备检查，按「核心验证」逐条记录；不提交。

文件结构：

```text
app/src/main/java/com/autodroid/assistant/
├── AutoDroidApp.kt                 （修改）
├── speech/
│   ├── PressToTalkController.kt
│   ├── RecognizedPhrase.kt
│   ├── SpeechActivity.kt
│   ├── SpeechForegroundController.kt
│   ├── SpeechForegroundService.kt
│   ├── SpeechNotice.kt
│   ├── SpeechOutput.kt
│   ├── SpeechRecognizerFactory.kt
│   ├── SpeechSettings.kt
│   ├── SpeechStatus.kt
│   ├── SpokenResult.kt
│   └── TtsEngine.kt
├── data/
│   ├── LocalData.kt                （修改：清 speech 偏好）
│   └── LocalDataEraser.kt          （修改：eraseAll 末尾清 speech）
├── overlay/
│   ├── FloatingBallController.kt   （修改）
│   ├── FloatingPanelView.kt        （修改）
│   └── OverlayUiState.kt           （修改）
└── ui/
    └── SettingsActivity.kt         （修改）

app/src/main/res/
├── layout/activity_speech.xml      （新建：半透明界面、按住说话）
├── layout/activity_settings.xml    （修改：语音开关和状态）
└── values/strings.xml              （修改：语音文案）

app/src/main/AndroidManifest.xml    （修改：麦克风权限、SpeechActivity、service、queries）

app/src/test/java/com/autodroid/assistant/
├── speech/
│   ├── PressToTalkControllerTest.kt
│   ├── RecognizedPhraseTest.kt
│   ├── SpeechOutputTest.kt
│   ├── SpeechStatusTest.kt
│   ├── SpokenResultTest.kt
│   └── fake/
│       ├── FakeSpeechRecognizerFactory.kt
│       └── FakeTtsEngine.kt
├── data/LocalDataEraserTest.kt     （修改：speech 偏好）
└── overlay/OverlayUiStateTest.kt   （修改：showSpeech）

app/src/androidTest/java/com/autodroid/assistant/
└── speech/
    ├── SpeechForegroundServiceTest.kt
    └── SpeechManifestTest.kt
```

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，Magisk 已给 `com.autodroid.assistant` 授权。
- PR4 到 PR15 已按各自 Plan 实现并合并；`TaskEngine`、任务页、通知栏停止、悬浮球面板和五条固定任务可用。
- 设备已解锁、通知栏收起；悬浮窗 appops 已允许；云端入口可用时密钥、无障碍确认和通知栏停止都已就绪。
- PR13 的 `TaskActivity` 已在首次打开时请求 `POST_NOTIFICATIONS`；验证前记录通知权限和渠道状态。若通知未授予，语音按钮不应出现，这条不算 PR16 失败，但不能据此跳过语音服务测试（可临时在系统设置里授予）。
- 语音测试必须先启动 `SpeechActivity`；没有可见 Activity 的用例单独记录，预期是不启动麦克风前台服务。
- 设备上装有可用的系统识别服务和中文 TTS；验证前记录 `SpeechRecognizer.isRecognitionAvailable` 和 TTS 引擎名，装不上就停，不换第三方引擎。
- debug APK，`run-as` 可读 `files/`；验证前记下 `ops.jsonl` 的行数；`RECORD_AUDIO` 初始为未授予。
- JDK 17、SDK Platform 37.0、Gradle wrapper 9.3.1、AGP 9.1.1。

### JVM 测试

| 测试 | 覆盖 | 预期 |
| --- | --- | --- |
| `RecognizedPhraseTest` 取句 | 一条、两条、null、空列表、首条空白、首条带首尾空格、超长句子 | 只取第 0 条；`trim()`；空白或 null 返回 null；第二条不顶替首条；长句原样返回 |
| `SpokenResultTest` 摘要 | `Completed` 加正常摘要、null、空串、只有空格 | 正常摘要返回 `Summary`；其余返回 null（不朗读） |
| `SpokenResultTest` 长度 | 80 码点、81 码点、80 个 emoji、81 个 emoji | 80 返回 `Summary`；81 返回 `DetailsOnScreen`；按码点不是按 UTF-16 长度 |
| `SpokenResultTest` 停止和失败 | `Stopped` 加 `UserStop`、`Failed` 加 `DumpFailed`、原因为 null | `Stopped("UserStop")`、`Failed("DumpFailed")`；null 原因返回 null，不朗读 |
| `SpokenResultTest` 非终态 | `Observing`、`RequestingModel`、`Stopping` | 返回 null，不朗读 |
| `SpeechStatusTest` 面板行 | 设置开/关、识别可用/不可用、麦克风权限有/无、通知可用/不可用、任务空闲/运行 | 五项全真才显示；任一为假不显示 |
| `SpeechStatusTest` 设置状态 | 关闭、无识别、无麦克风权限、通知不可用、前台服务不可用、悬浮窗未允许、朗读不可用、全部可用 | 依次得到 `Off`、`NoRecognizer`、`NoMicPermission`、`NotificationUnavailable`、`ForegroundUnavailable`、`OverlayDenied`、`TtsUnavailable`、null |
| `SpeechStatusTest` 优先级 | 无识别加无权限、无麦克风权限加通知不可用、通知不可用加前台服务不可用、前台服务不可用加悬浮窗拒绝、悬浮窗拒绝加朗读不可用 | 只返回优先级最高的一条 |
| `PressToTalkControllerTest` 短按和取消 | DOWN 后 299ms / 300ms UP；滑动超过 slop；`ACTION_CANCEL` | 299ms 不建任务并提示 `TooShort`；300ms 走 `stopListening`；滑出和 CANCEL 都 `cancel()`、不建任务 |
| `PressToTalkControllerTest` 服务就绪 | fake foreground 5 秒内 `Ready` / 5 秒超时 | `Ready` 后建识别器并 `startListening`；超时不建识别器、提示 `NotReady`、停服务 |
| `PressToTalkControllerTest` 结果和超时 | 松手前 `onResults`；松手后 2 秒内 `onResults`；2 秒超时；30 秒上限 | 松手前结果只提交一次；松手后结果提交；2 秒超时提示 `NotHeard`；30 秒取消并提示 `TooLong` |
| `PressToTalkControllerTest` 迟到和幂等 | `cancel()` 后迟到 `onError`；连续 `endSegment()`；`endSegment()` 两次 | 迟到 `onError` 按段号丢弃；`endSegment()` 幂等，不重复 stop/destroy；不二次提交 |
| `PressToTalkControllerTest` 非空闲 | 任务运行中 `press()`；终态后 `press()` | 运行时返回 false、`cancel()`、不启动服务；终态允许，`ACTION_DOWN` 接受 `Idle` 或终态 |
| `SpeechOutputTest` TTS 失败 | fake `TtsEngine` 初始化失败、语言缺失 | 状态 `Unavailable`；`speak` 不调用；设置状态 `TtsUnavailable`；按键说话不崩溃 |
| `SpeechOutputTest` 朗读文本 | `Summary`、`DetailsOnScreen`、`Stopped`、`Failed` | 分别读摘要原文、「详情在界面上。」、「已停止：UserStop。」、「失败：DumpFailed。」；超过 80 码点不读正文 |
| `LocalDataEraserTest` speech | 预置 `shared_prefs/speech.xml` 和 `other.txt`；调用 `eraseAll()` | `speech` 键被清、默认关闭；`other.txt` 保留；返回成功 |
| `OverlayUiStateTest` 语音按钮 | `Idle`、运行中、暂停、`Stopping`、终态，`speechReady` 真/假 | 只有 `Idle` 和终态且 `speechReady` 为真时 `showSpeech` 为真；暂停和 `Stopping` 为假 |
| 构建 | 编译、清单、依赖 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` 通过；运行时依赖不变；清单符合「关键实现」第 1 条 |

### 仪器测试

| 测试 | 操作 | 预期 |
| --- | --- | --- |
| `SpeechManifestTest` 权限 | 读 `PackageInfo.requestedPermissions` | 有 `RECORD_AUDIO`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MICROPHONE`、`SYSTEM_ALERT_WINDOW`、`POST_NOTIFICATIONS` |
| `SpeechManifestTest` 服务类型 | 读两个 `ServiceInfo` | `SpeechForegroundService` 的 `foregroundServiceType` 含 `FOREGROUND_SERVICE_TYPE_MICROPHONE`，`exported=false`；`TaskForegroundService` 仍是 `FOREGROUND_SERVICE_TYPE_SPECIAL_USE`，不含麦克风 |
| `SpeechManifestTest` Activity | 读 `SpeechActivity` 的 `ActivityInfo` | `exported=false`、`noHistory=true`、`excludeFromRecents=true`；主题是半透明平台主题 |
| `SpeechForegroundServiceTest` 启动 | 先 `uiAutomation.grantRuntimePermission` 给 `RECORD_AUDIO`，启动 `SpeechActivity` 并等 `onResume`，再调 `speechForeground.start()` | 状态到 `Ready`；用 `UiAutomation.executeShellCommand("dumpsys activity services com.autodroid.assistant")` 读到服务 `isForeground=true`、类型 microphone；通知 id 2 在 `activeNotifications` 里 |
| `SpeechForegroundServiceTest` 停止 | `stop()`，再 `stop()` 一次 | 服务不再是前台；通知 id 2 消失；第二次 stop 不抛异常 |
| `SpeechForegroundServiceTest` 通知内容 | 读活动通知 | 只有「AutoDroid 语音」和「正在听…」；没有识别文本、句子、摘要或屏幕文字 |
| `SpeechForegroundServiceTest` 无可见 Activity | 不启动 `SpeechActivity`，直接调 `speechForeground.start()` | 返回 false；`dumpsys activity services` 没有 `SpeechForegroundService`；没有通知；不抛 `ForegroundServiceStartNotAllowedException` |

### 设备检查

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 首启不申请权限 | 全新安装后打开主界面和设置 | 没有麦克风或通知权限对话框；`dumpsys package` 里 `RECORD_AUDIO` 未授予，`POST_NOTIFICATIONS` 未授予；logcat 没有权限请求 |
| 通知请求归属 | 全新安装后先打开语音设置，再打开任务页 | 语音设置不弹通知权限框；`TaskActivity` 首次打开才请求 `POST_NOTIFICATIONS`；`notification_requested` 只写一次，不重复弹框 |
| 开启设置 | 先在任务页完成 PR13 的通知请求并授予，再打开语音设置打开「按键说话和朗读」 | 系统只弹麦克风权限；允许后开关为开；面板出现「语音输入」按钮；不弹第二个通知权限框 |
| 拒绝权限 | 关掉再开，在系统对话框里拒绝麦克风 | 开关回到关；状态「没有麦克风权限。」；面板没有语音按钮；不崩溃 |
| 拒绝通知权限 | 关闭设置后重新打开，麦克风允许、通知拒绝 | 开关保持开（仅朗读）；状态「通知不可用。」；面板没有语音按钮；不启动麦克风前台服务 |
| 系统通知关闭 | 权限已授予，在系统设置里关闭 AutoDroid 通知，再重开设置 | 开关保持开（仅朗读）；状态「通知不可用。」；面板没有语音按钮 |
| 打开语音界面 | 面板点「语音输入」 | `SpeechActivity` 在前台、半透明、不显示屏幕正文；面板已关闭；按钮「按住说话」可用；没有麦克风服务启动 |
| 按住与指示 | 在 `SpeechActivity` 里按住「按住说话」，说「打开 WLAN」 | 麦克风指示出现，记录系统显示的应用名；Activity 显示「正在听…」；`dumpsys activity services` 里 `SpeechForegroundService` 前台、类型 microphone；通知 id 2 存在 |
| 松手结束 | 松手 | 服务随即停止；`SpeechActivity` 结束；麦克风指示 2 秒内消失；通知消失；没有识别器残留 |
| 本地命中 | 说「打开 WLAN」 | `SpeechActivity` 先结束；WLAN 过程按 PR7 运行；日志没有识别文本，只有过程行和终态 |
| 云端命中 | 云端条件可用时说一条固定任务 | 走 PR13 / PR14 的云端任务；失败按现有原因；语音层不新增原因 |
| 空结果 | 按住不说话，松手 | 「没有听清。」；活动结束；不建任务；没有终态行；日志行数不变 |
| 短按 | 快速点一下，短于 300ms | 「按住说话，松手结束。」；不建任务；指示最多闪一下 |
| 滑开取消 | 按住后滑出按钮再松手 | 取消；活动结束；不建任务；指示消失 |
| 30 秒上限 | 按住超过 30 秒 | 自动取消；提示；活动结束；指示消失 |
| Activity 不可见 | 按住后按 Home 或启动另一个应用 | `onStop` 取消这一段、停麦克风前台服务；`SpeechActivity` 结束；指示消失；不建任务 |
| 无持续麦克风 | 松手后等 10 秒，再跑一个任务 | 指示不再出现；任务运行期间没有麦克风；`SpeechForegroundService` 不在服务列表 |
| TTS 完成 | 跑本地 WLAN 到完成，再跑一条带 `done.summary` 的云端任务 | 本地完成不朗读（没有摘要）；云端任务听到摘要原文；摘要不超过 80 码点；通知和日志里没有摘要 |
| TTS 停止 | 任务运行中按停止 | 听到「已停止：UserStop。」；只有一行终态 |
| TTS 关闭 | 关闭设置 | 不再朗读；面板语音按钮消失；没有麦克风服务 |
| 删除本机数据 | 打开语音开关，设置 → 删除本机数据 → 确认，再打开设置 | 开关回到关闭；`shared_prefs/speech.xml` 不存在或 `enabled=false`；面板没有语音按钮；TTS 和正在进行的语音段都已取消；不启动麦克风服务 |
| 朗读不可用 | 临时换一个不存在的默认 TTS 引擎，重开应用，再恢复原引擎 | 设置行「朗读不可用。」；按键说话仍可用；不崩溃；TTS 初始化失败不影响麦克风段 |
| 任务运行中 | 任务运行或暂停时打开面板 | 没有语音按钮；长按球仍是 `EmergencyStop`；语音按钮不停止任务 |
| 清单 | `apkanalyzer manifest print`、`aapt2 dump permissions` | 有麦克风、麦克风前台服务和 `POST_NOTIFICATIONS` 权限、microphone 服务、两条 queries；`SpeechActivity` 存在且 `exported=false`、`noHistory=true`、`excludeFromRecents=true`；没有 receiver、provider；`allowBackup=false`；`dataExtractionRules` 存在且 `<device-transfer>` 排除 `sharedpref` |
| 回归 | 触发固定任务、暂停/恢复、通知栏停止、任务页停止 | 与 PR15 / PR13 一致；没有新崩溃 |

### 命令

```bash
# 构建、JVM 测试、依赖和清单
./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath
apkanalyzer manifest print app/build/outputs/apk/debug/app-debug.apk
aapt2 dump permissions app/build/outputs/apk/debug/app-debug.apk

# 权限和识别服务
adb -s <pixel-serial> shell dumpsys package com.autodroid.assistant | grep -A6 RECORD_AUDIO
adb -s <pixel-serial> shell dumpsys package com.autodroid.assistant | grep -A3 POST_NOTIFICATIONS
adb -s <pixel-serial> shell appops get com.autodroid.assistant RECORD_AUDIO

# 麦克风前台服务、通知和录音状态（字段按设备实际输出核对）
adb -s <pixel-serial> shell dumpsys activity services com.autodroid.assistant | grep -A12 SpeechForegroundService
adb -s <pixel-serial> shell dumpsys notification --noredact | grep -i -A6 autodroid
adb -s <pixel-serial> shell dumpsys audio | grep -i -A6 record

# 日志和仪器测试（仪器测试会卸载应用；跑完重装并按当时 uid 重新授权）
adb -s <pixel-serial> shell run-as com.autodroid.assistant cat files/logs/ops.jsonl
./gradlew :app:connectedDebugAndroidTest
```

`dumpsys audio` 的具体段名和 `appops` 的录音中状态在 Android 17 上未实测；设备检查以麦克风指示器和服务状态为准，命令只做记录。

### 失败判定

应用在启动时申请麦克风或通知权限、清单缺 `dataExtractionRules` 或 `<device-transfer>` 没有排除 `sharedpref`、`SpeechActivity` 之外出现第二套麦克风入口、`SpeechActivity` 不是 `exported=false` / `noHistory` / `excludeFromRecents`、没有可见 Activity 时仍启动麦克风前台服务、用 `SYSTEM_ALERT_WINDOW` 作为 while-in-use 豁免、`SpeechActivity` 在没有按住时打开麦克风、松手或取消后麦克风指示不消失、识别器在段结束后仍存在、麦克风前台服务不是 `microphone` 类型、任务前台服务被改成麦克风类型、服务在任何非 Activity 可见或非按下时段运行、通知不可用时仍显示语音按钮或启动麦克风前台服务、识别结果为空仍建任务、识别文本被改写或拼接屏幕文字、识别文本进入日志或通知、语音层新增停止原因或任务状态、`SpeechRecognizer` 之外出现第二套识别引擎、加入 Porcupine / 热词 / 录音文件 / 开机脚本、TTS 朗读摘要和停止原因之外的内容、TTS 朗读超过 80 码点的正文、TTS 初始化失败导致崩溃、设置默认打开或启动时弹权限框、PR16 请求 `POST_NOTIFICATIONS`、删除本机数据后语音开关仍为开或语音段仍在进行、长按球被语音按钮复用、点语音按钮能停止任务、PR15 / PR13 回归，任一条出现，PR16 都不算完成。

## 风险与决策

- **语音入口是悬浮球面板按钮加可见的 `SpeechActivity`，不放在任务页。** 第三档的入口是悬浮球：面板按钮打开 Activity，Activity 可见时才能启动 `microphone` 前台服务，满足 Android 14+ 的 while-in-use 规则。任务页要先打开应用，且会变成第二套麦克风生命周期。代价是语音依赖悬浮窗权限，没有悬浮窗时只有 TTS。以后改到任务页只动面板和设置两处，识别、路由和朗读不变。
- **默认关闭，偏好存 `SharedPreferences`。** 架构的设置和数据表已写明：按键说话默认关闭，开关存在 `SharedPreferences` 的 `speech`，随「删除本机数据」清除并恢复默认关闭。默认关闭让「应用启动不申请麦克风权限」成立：用户只有在设置里打开时才看到一次权限对话框。
- **语音音频可能离开手机，架构已写明。** 系统识别服务由系统或 Google 提供，音频由它处理，可能发往它的提供方；应用只拿到文字，自己不上传音频。`EXTRA_PREFER_OFFLINE` 是提示，不能保证本地识别，产品也不声称端侧识别。架构的数据和隐私段已经记录这一条；本 Plan 不新增自建识别，不承诺音频不出手机。
- **TTS 读枚举名。** 停止原因直接用任务页和日志同一套枚举名（`UserStop`、`DumpFailed`），本版不另造中文原因表，也不私自翻译。
- **`POST_NOTIFICATIONS` 由 PR13 的 `TaskActivity` 首次请求，PR16 只读状态。** 权限已由 PR13 声明；本 PR 不重复请求，只读 `notification_requested` 标志、权限和渠道状态。拒绝通知权限或系统通知被关闭时，语音按钮不出现、麦克风前台服务不启动；设置仍可打开用于朗读，TTS 不受这条影响。用户需要先在任务页或系统设置里完成通知授权，才能恢复语音入口。
- **麦克风前台服务只在 `SpeechActivity` 可见时启动。** 面板按钮打开 Activity，Activity 进入 `onResume` 后才允许 `SpeechForegroundController.start()`；Activity 不可见、`onStop` 或用户切走时取消并停服务。`SYSTEM_ALERT_WINDOW` 只负责悬浮窗，不是 while-in-use 豁免，不能用它从面板直接启动麦克风服务。启动失败时语音入口不可用，设置行给提示；不先启动识别器绕过前台类型，也不改任务服务。代价是从别的应用上方使用语音需要先打开一个半透明 Activity，这是产品接受的交互。
- **按下后服务没就绪就松手会丢这一句。** 冷进程、服务启动慢或系统忙时，5 秒内没到 `Ready` 就放弃这一段，不补听、不缓存。设备检查记录实际就绪时间；即使经常超过 1 秒，也保持「先起麦克风前台服务，再开识别器」的顺序，不改成就绪前先开识别器。
- **切走 Activity 会取消当前语音段。** `SpeechActivity` 的 `onStop` / `onPause` 取消识别、停麦克风前台服务并结束；不在后台继续听。切走或锁屏时这一句丢失，是可见 Activity 方案的接受代价，不改成后台常驻。
- **松手后的结果回调。** 松手时先 `stopListening()` 并 `stopService`，退出 microphone 前台类型；应用进程继续接收最多 2 秒的最终结果。设备检查记录回调是否到达；如果稳定丢失，改成 `stopForeground(STOP_FOREGROUND_REMOVE)` 后保留进程到结果或 2 秒，再 `stopService`，麦克风类型仍只在按住期间。2 秒内没有结果就按空结果处理。
- **麦克风指示器归属未实测。** 系统可能把指示器算在识别服务（Google）而不是 AutoDroid 上。验收只看「按住时出现、松手后消失」，记录显示的应用名；不把「显示 AutoDroid」写成要求。
- **`<queries>` 已按架构的清单规则加入。** 架构现在允许在已验证应用包名之外，再列 `android.speech.RecognitionService` 和 `android.intent.action.TTS_SERVICE` 两条 intent 查询；这正是本 Plan 的清单，不枚举安装包。Android 11 以后 `SpeechRecognizer` 和 TTS 引擎需要这两条，否则可能发现不了服务。
- **识别服务不由产品控制。** 识别质量、是否联网、是否显示自己的界面都取决于系统服务；本 Plan 不换引擎、不做 Porcupine，也不承诺离线。设备上如果识别服务不可用，PR16 的语音部分不算完成，TTS 仍可单独验证。
- **识别文本和摘要不落盘。** 和 PR13 的日志白名单一致；语音层没有新的日志事件。若以后要排查识别问题，只能靠设备上的临时 logcat，不能把识别文本写进 `ops.jsonl`。
- **悬浮窗权限是语音入口的前置。** 没有 `SYSTEM_ALERT_WINDOW` 时没有面板，也就没有「语音输入」按钮，无法打开 `SpeechActivity`；TTS 仍然工作。入口已经定在面板，见第一条；移到任务页是以后的事。
- **面板的语音按钮对无障碍不可见，`SpeechActivity` 可访问。** 语音按钮继承 PR15 的 `NO_HIDE_DESCENDANTS`，TalkBack 读不到，也不能从面板按；`SpeechActivity` 是正常可见 Activity，TalkBack 可以访问其中的「按住说话」按钮。这是单设备产品的取舍，和悬浮球一致；以后要让面板语音按钮可被 TalkBack 使用，需要改无障碍暴露策略，同时处理 dump 污染。
- **依赖顺序。** PR16 依赖 PR4 到 PR15 的代码，这些现在只有 Tech Plan。实现顺序必须是 PR4 → … → PR15 → PR16；PR15 落地前只能写不依赖面板和 `TaskEngine` 的纯函数与测试。
- **仪器测试会卸载应用。** `connectedDebugAndroidTest` 结束后包被卸载，重装后 uid 可能变化；按当时 uid 在 Magisk 重新授权，并重新给 `SYSTEM_ALERT_WINDOW` 和 `RECORD_AUDIO`。
