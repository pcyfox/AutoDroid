# AutoDroid 悬浮球 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 15 — 悬浮球」，以及正文的「总体结构 / 进程与线程」「一次任务的时序」「任务状态机」「停止原因」「失败语义」「安全与隐私」「设置」「交付与回滚」和 Key Decisions 13、17、18；`TaskEngine`、`StopController`、停止路径和任务页以 `doc/plans/tech-plan/2026-12-03-pr7-tier1-task-engine-wlan.md` 为准，`TaskEngine.stop`、通知栏停止、前台服务、`EmergencyStop` 和暂停边界以 `2026-12-03-pr13-tool-gateway-cloud-loop.md` 为准，固定任务清单以 `2026-12-03-pr14-five-fixed-tasks.md` 为准；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 到 PR3 已经在 `com.autodroid.assistant` 里落地：进程内唯一的 `RootShell`、`DeviceProbe` 的 root 与 SELinux 检查、六字段本机日志、`StopController` 的停止标志和删除本机数据。PR4 到 PR14 目前只有 Tech Plan，代码还没进仓库；当前 `task` 包只有 `StopReason.UserStop` 和会写 `task: 0` 停止行的 `StopController`，`AutoDroidApp` 只建探针、日志、停止标志和删除数据，界面只有主界面、设置和日志，清单里没有权限、`service`、`receiver` 或 `provider`。

PR15 是第三档的第一个 PR：第一次出现悬浮窗、`SYSTEM_ALERT_WINDOW` 和 `EmergencyStop` 的调用方，也是第一次有「暂停」。它不实现语音和 TTS（PR16）、开机拉起（PR17），不新增工具、模型路径、任务状态或停止原因。

2026-12-03 在本机和目标设备上核对到的事实（前面的 Plan 已记录，本 Plan 直接引用）：

- Pixel 8（shiba），系统 `CP3A.261005.005`，Android 17 / SDK 37，SELinux `Enforcing`，root 域 `u:r:magisk:s0`。
- dump 一次 2.4–3.5 秒，`input keyevent` 0.1 秒量级。悬浮球的拖动和点按不依赖 dump 的耗时。
- `TYPE_APPLICATION_OVERLAY` 需要 `SYSTEM_ALERT_WINDOW` 的 appops 允许。这台设备上用 `appops set` 授权、`Settings.canDrawOverlays` 是否能读到结果，尚未实测；命令名和结果列入「核心验证」。
- 还没有在设备上确认 `uiautomator dump` 会不会把悬浮窗节点带进观察。本 Plan 用 `importantForAccessibility = NO` 让悬浮球和面板不进无障碍树，但接受节点可能出现在 dump；设备检查记录实际结果，不把出现当失败。
- 任务前台服务按 `specialUse` 在本机 `startForeground` 是否成功，由 PR13 验证。PR15 不新增 service；悬浮球开启时复用 PR13 的任务前台服务持有进程，`syncVisibility()` 挂上球时通过 `holdForOverlay()` 启动或保持服务，没有任务时 `TaskForegroundService.onStartCommand` 进入空闲悬浮球模式，任务结束后服务保持，PR17 只负责开机拉起它。

PR15 的边界固定：

| 本 PR 做 | 本 PR 不做 |
| --- | --- |
| `TYPE_APPLICATION_OVERLAY` 悬浮球、拖动、点按、展开面板 | 第二档的悬浮窗；通知栏之外的第二个常驻前台服务 |
| `SYSTEM_ALERT_WINDOW`、`appops set` 说明、只读设置行 | 应用内权限申请、`pm grant`、用 root 给自己改 appops |
| 触发 PR14 的五条固定任务和 `OpenWlan` 过程 | 语音识别、TTS、麦克风前台类型、自由文本输入 |
| `TaskEngine.stop(EmergencyStop)` | 音量加电源、`/dev/input`、按键过滤、Zygisk |
| `TaskEngine` 的 `pause` / `resume` 和暂停检查点 | 新 `TaskState`、新终态、新停止原因、新工具、新预算 |
| 设置页只读「悬浮窗」状态、任务页「已暂停」一行 | 开机脚本、`BOOT_COMPLETED`、PR16 / PR17 的入口 |

## 核心目标

1. 第三档装好并允许 `SYSTEM_ALERT_WINDOW` 后，悬浮球浮在别的应用上方：点按展开面板，面板把 PR14 的五条固定任务句子或 `OpenWlan` 过程名送进现有的 `TaskEngine.start` / `startProcedure`；长按或面板上的「紧急停止」调用 `TaskEngine.stop(EmergencyStop)`，与通知栏停止走同一条停止路径，只写一行终态，主线程不直接关 shell。没有悬浮窗权限时球不出现、不崩溃，设置页只读显示「未允许」。
2. `TaskEngine` 增加 `pause` / `resume`：暂停在**当前原子步骤结束后**生效，之后不再开始新的 dump、模型请求、工具执行或本地动作；恢复后从同一个调用点继续，不重放、不重新观察。暂停不是新状态、不写终态、不占用预算，停止和 `Stopping` 优先于暂停；任务页能看到「已暂停」，悬浮球是唯一的恢复入口。

## 核心设计

### 范围与边界

- 悬浮球和面板都在 `com.autodroid.assistant` 进程的主线程上，不建第二进程，不持有 shell，不发模型请求，不解析 dump。
- 悬浮球只调用 `TaskEngine` 的 `start`、`startProcedure`、`stop`、`pause`、`resume`。它不直接调 `StopController`、`RootShell`、`DeepSeekClient` 或 `CommandExecutor`。
- 不新增 `TaskRequest` 字段。点按面板里的固定任务就是把 `FixedTasks.all` 的整句交给 `TaskEngine.start(TaskRequest(sentence))`；WLAN 入口就是把 `OpenWlan.NAME` 交给 `TaskEngine.startProcedure`。没有自由文本、没有语音、没有第二条模型路径。不新增 Gradle 依赖，用平台视图和现有协程。
- 不新增第二个常驻前台服务。悬浮球开启时复用 PR13 的任务前台服务：应用启动或回到前台时按权限挂上；服务在任务结束后回到空闲悬浮球模式，进程继续被持有。权限被撤销或使用者从通知停止服务时，球随进程结束。PR17 的开机服务负责开机后的首次拉起，PR15 不写开机脚本。
- 第三档的暂停没有档位开关；PR15 合并后，所有非空闲任务（本地 WLAN 和云端任务）都能被悬浮球暂停。第一档、第二档的构建没有悬浮球，因此没有暂停入口。
- 回滚：PR15 没有 Magisk 模块或开机脚本；停止任务、删除本机数据、卸载应用即可。卸载后悬浮窗随进程消失，appops 条目按系统卸载行为处理；不撤销 Magisk 授权，不改其他模块。第三档的开机模块回滚在 PR17。

### 依赖

| 依赖 | 本 Plan 消费的入口 | 状态 |
| --- | --- | --- |
| PR7 | `TaskEngine`、`TaskState`、`TaskTerminal`、`TaskBudget`、任务页 | 只有 Tech Plan，必须先实现 |
| PR13 | `TaskEngine.stop`、通知栏停止、`TaskForegroundService`、`TaskForegroundController`、`CloudEntry` | 只有 Tech Plan，必须先实现 |
| PR14 | `FixedTasks.all`、任务页的云端入口可见性 | 只有 Tech Plan，必须先实现 |

PR4 到 PR12 通过 PR7 / PR13 间接依赖（dump、安全闸、执行器、无障碍、密钥、模型客户端）。PR15 只消费这些入口，不修改它们的判定。

### 包与文件

| 文件 | 内容 | 职责 |
| --- | --- | --- |
| `overlay/FloatingBallController.kt` | `FloatingBallController` | 权限检查、`WindowManager` 挂载/移除、面板开关、订阅任务状态、前台服务挂/卸 |
| `overlay/FloatingBallView.kt` | 球的视图和触摸处理 | 点按、长按、拖动、边界夹取 |
| `overlay/FloatingPanelView.kt` | 面板视图 | 状态、触发列表、暂停/恢复、紧急停止、关闭；任务非空闲时收成小控制条 |
| `overlay/BallGesture.kt` | `BallGesture`、`classifyBallGesture` | 手势判定的纯函数和阈值 |
| `overlay/BallTrigger.kt` | `BallTrigger`、`ballTriggers` | 面板触发项；云端入口不可用时保留 WLAN 和「打开任务页」 |
| `overlay/OverlayUiState.kt` | `OverlayStatus`、`OverlayUiState`、`overlayUiState` | 状态到面板显示/可用的纯映射 |
| `overlay/OverlayPermission.kt` | `canDrawOverlays` | `Settings.canDrawOverlays` 的唯一包装 |
| `task/TaskPause.kt` | `TaskPause` | 暂停标志和 `awaitStep` 挂起 |
| `task/TaskEngine.kt` | 修改 | 增加 `paused` / `pause` / `resume` 和四个检查点 |
| `task/TaskForegroundController.kt` | 修改 | `holdForOverlay()` / `releaseOverlay()`、空闲模式、第二次任务的 `start()` 重入 |
| `task/TaskForegroundService.kt` | 修改 | `onStartCommand` 在无任务时进入空闲模式，悬浮窗是否允许都可启动 |
| `task/StopReason.kt` | 修改 | 加入架构已有的 `EmergencyStop` |
| `AutoDroidApp.kt` | 修改 | 建控制器、注册 Activity 生命周期回调、配置变更时夹取位置 |
| `ui/SettingsActivity.kt`、`res/layout/activity_settings.xml` | 修改 | 只读「悬浮窗」一行，含「已允许」/「未允许」/「不可用」 |
| `ui/TaskActivity.kt`、`res/layout/activity_task.xml` | 修改 | 暂停时显示「已暂停」一行，不加按钮 |
| `res/values/strings.xml` | 修改 | 悬浮球、面板、设置行文案 |
| `AndroidManifest.xml` | 修改 | 只加 `SYSTEM_ALERT_WINDOW` |

`overlay` 只 import `task` 的 `TaskEngine`、`TaskState`、`TaskTerminal`、`StopReason`、`FixedTask`，`skill` 的 `OpenWlan`，`ui` 的 `TaskStateTexts`，以及平台视图类；不 import `exec`、`model`、`tool`、`perception`。任务页和悬浮球共用 `TaskStateTexts`，不复制状态中文名。

### 悬浮窗与进程生命周期

- 用 `applicationContext.getSystemService(WindowManager::class.java)` 和 `WindowManager.addView`，窗口类型固定 `WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY`。不用 `TYPE_PHONE`、`TYPE_SYSTEM_ALERT` 或 `TYPE_APPLICATION_PANEL`。
- 球窗口参数：`FLAG_NOT_FOCUSABLE`、`PixelFormat.TRANSLUCENT`、`Gravity.TOP or Gravity.START`，宽高 `WRAP_CONTENT`，球面 56dp，初始位置在屏幕右上、纵向约 1/4 处。`x` / `y` 用 `WindowMetrics.bounds` 夹在屏幕内，拖动时每次 `updateViewLayout` 都夹取。球不获取焦点，不拦键盘，不吃窗口外的触摸。位置只在内存里，进程重启回到默认位置；不新增偏好文件或数据字段。
- 面板是第二个 `TYPE_APPLICATION_OVERLAY` 窗口，同样 `FLAG_NOT_FOCUSABLE`，宽度不超过 320dp，高度不超过屏幕的 60%，内容超出时面板内部用 `ScrollView`。面板靠近球展开，放不下时夹到屏幕内。面板打开时不加全屏透明遮罩，不拦截面板外的触摸；关闭用面板上的「关闭」或再点一次球。
- 两个窗口都设 `importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO`（面板用 `NO_HIDE_DESCENDANTS`），尽量减少悬浮球和面板节点进入无障碍树；但接受系统可能仍把节点带进 dump，失败判定不以此为准。代价是 TalkBack 读不到悬浮球；这是单设备产品的取舍，列入「风险与决策」。
- `FloatingBallController` 由 `AutoDroidApp` 持有，生命周期等于进程。`AutoDroidApp.onCreate` 建好控制器后调用一次 `syncVisibility()`；`Application.registerActivityLifecycleCallbacks` 的 `onActivityResumed` 再调用 `syncVisibility()`；`onConfigurationChanged` 调用 `clampToScreen()`。Activity 销毁不移除球，球不是 Activity 的窗口。
- 控制器持有 PR13 的 `TaskForegroundController`：构造参数注入，或 `onAttached` / `onDetached` 回调。`syncVisibility()` 挂上球时调用 `holdForOverlay()`，移除球或 `detach()` 时调用 `releaseOverlay()`。`holdForOverlay()` 启动或保持任务前台服务并让通知进入「空闲」；`releaseOverlay()` 只在没有运行中任务时停服务，有任务时只放弃悬浮球保持，任务继续、通知栏「停止」仍可用。权限被撤销时同样走 `releaseOverlay()`；任务不会因为球消失而停止。
- `syncVisibility()` 幂等：权限允许且未挂载时 `addView`；权限不允许且已挂载时移除；已经符合状态时什么都不做。`addView` 捕获 `SecurityException`、`WindowManager.BadTokenException` 和 `IllegalArgumentException`，失败就把状态置为未挂载并记录 `attachFailed=true`，设置页「悬浮窗」一行显示「不可用」，不重试、不崩溃；下一次 `addView` 成功时清 `attachFailed`。移除用 `removeViewImmediate`，已经移除时忽略。
- 权限被撤销时，系统可能直接杀掉进程，也可能只移除窗口。控制器不假设哪一种：`onActivityResumed` 再 `syncVisibility()`，球上的每次点按/长按前也重新读一次 `canDrawOverlays`；读到不允许就移除窗口并停止响应。进程被杀时没有终态、也没有终态行，和 PR7 / PR13 的进程回收边界相同。
- 任务运行期间球保持挂载，长按随时可用。点按面板里的触发项时先关面板再调 `start`，避免面板盖住第一次观察；任务从空闲或终态进入非空闲时，控制器也关掉已经打开的面板，用户需要暂停时再点球展开。任务非空闲时面板收成一个小控制条，只显示状态、暂停/恢复、紧急停止和关闭，不显示触发小节；恢复成功后立即关面板，下一次观察开始前不留下盖住屏幕的窗口。
- 不新增 service、receiver 或 provider。PR15 扩展 PR13 的 `TaskForegroundController` 和 `TaskForegroundService`：悬浮球开启（即 `canDrawOverlays` 为真）且权限允许时，任务终态后不调用 `stopSelf`，服务回到空闲悬浮球模式，通知正文为「空闲」；`onStartCommand` 在没有任务时也直接进入这个空闲模式，供 PR17 的 `am start-foreground-service` 使用；悬浮窗未允许时服务照样前台运行并显示「空闲」，只是不挂球，进程保持到使用者按通知「停止」或应用被卸载。第二次任务开始时复用已经在前台的服务，`TaskForegroundController.start()` 幂等，只把通知从「空闲」更新为任务正文，不重复 `startForegroundService`。任务通知的 `specialUse` 类型、`stopWithTask=false` 和「停止」动作保持不变；只有使用者点通知「停止」，或 `releaseOverlay()` 在没有运行中任务时执行，才停服务。PR17 只负责开机拉起这个服务，不再加应用层保持。

### 权限与 appops

- 清单只加一条：

  ```xml
  <uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />
  ```

  不加 `RECORD_AUDIO`、`FOREGROUND_SERVICE_MICROPHONE`、`RECEIVE_BOOT_COMPLETED`、`<queries>` 或任何 service；`POST_NOTIFICATIONS` 已由 PR13 加入，本 PR 不重复。

- 运行时只用一个检查：`Settings.canDrawOverlays(context)`。它读的就是 `SYSTEM_ALERT_WINDOW` 的 appops；不再用第二套反射或 `AppOpsManager` 查询。检查抛异常时按「未允许」处理。
- `SYSTEM_ALERT_WINDOW` 是 appops，不是运行时权限，`pm grant` 不适用。授权用 shell 的 `appops set`，候选整行是：

  ```bash
  adb shell appops set com.autodroid.assistant SYSTEM_ALERT_WINDOW allow
  adb shell appops get com.autodroid.assistant SYSTEM_ALERT_WINDOW
  ```

  设备上有 root 时，使用者也可以在 shell 里用 `su -c 'appops set ...'`；应用代码不执行这两条命令。op 名、`allow` 的写法和 `appops get` 的输出在 Android 17 上要按「核心验证」核对；不把这条命令写进应用代码或界面。架构要求用 `appops set`，不用 `pm grant`。

- 应用不引导授权：没有「去开启悬浮窗」按钮，不跳 `Settings.ACTION_MANAGE_OVERLAY_PERMISSION`，不弹权限对话框，不在设置里教使用者伪装权限。设置页只有一行只读状态：标签「悬浮窗」，值「已允许」或「未允许」。应用也绝不通过自己的 root shell 执行 `appops set` 给自己授权；那会变成隐藏的权限提升。
- 权限缺失或撤销时的行为：

  | 情况 | 行为 |
  | --- | --- |
  | 从未允许 | `syncVisibility()` 不 `addView`；没有球；设置页「未允许」；任务页、通知栏停止和本地过程照常可用 |
  | 使用中撤销 | 下一次 `syncVisibility()` 或下一次点按前读到不允许，移除球和面板；系统若杀进程则不再有窗口；没有崩溃、没有重试循环 |
  | 撤销时任务在跑 | 球消失，任务继续；通知栏「停止」仍可用；任务终态照常写；重新允许并回到前台后球重新出现，暂停状态保留 |
  | 重新允许 | `onActivityResumed` 的 `syncVisibility()` 挂上球；不需要重启应用，不需要新权限 |
  | 检查抛异常 | 按未允许处理，不 `addView`，不写日志 |

### 悬浮球与面板

球的视图是一个 56dp 的圆形 `TextView`，球面文字固定 `A`，背景用代码生成的 `GradientDrawable` 圆形，不新增 drawable 资源。`contentDescription` 是「AutoDroid 悬浮球」，但视图对无障碍不可见，见上一节。

手势判定用两个固定阈值：`TAP_MAX_MS = 400`、`LONG_PRESS_MS = 800`，拖动阈值为 `ViewConfiguration.scaledTouchSlop`。按下后 800ms 内没有移动就触发长按；移动超过 slop 就取消长按并开始拖动；抬起时只有按下到抬起不超过 400ms 且没有移动才算点按，400–800ms 之间既不算点按也不算长按。纯函数 `classifyBallGesture(durationMs, distancePx, touchSlopPx)` 返回 `Tap` / `LongPress` / `Drag` / `None`，视图用同一组阈值和 `postDelayed` 实现，测试直接测这个函数。

| 手势 | 条件 | 行为 |
| --- | --- | --- |
| 点按 | 按下到抬起 ≤ 400ms，位移 ≤ slop | 开关面板；任务运行中只展开面板，不触发任务、不停止 |
| 长按 | 按住 ≥ 800ms，位移 ≤ slop | 任务非空闲且不在 `Stopping` 时调用 `TaskEngine.stop(EmergencyStop)`；空闲或终态时什么都不做；触发一次触觉反馈 |
| 拖动 | 位移 > slop | 移动球并夹在屏幕内；取消长按；不开关面板、不停止 |
| 其他 | 400–800ms 抬起且没移动 | 什么都不做 |

- 正常点按不会停止：点按最多 400ms，长按要 800ms，位移超过 slop 就取消长按；面板里的「紧急停止」是独立的一行，和触发列表分开，放在面板底部。长按是即时的，没有二次确认；这是紧急停止，不是普通停止。
- 面板从球展开，从上到下固定为：标题「AutoDroid」、状态行、触发小节（标题「触发任务」，WLAN、五条固定任务和「打开任务页」）、暂停/恢复一行、紧急停止一行、关闭一行。任务非空闲时触发小节隐藏，面板收成小控制条，只留状态、暂停/恢复、紧急停止和关闭。
- 状态行优先级从高到低：`Stopping` 显示「停止中」；终态显示 `TaskStateTexts` 的状态名加原因，格式与任务页一致，例如「已停止：EmergencyStop」；`paused` 为真显示「已暂停」；`Idle` 显示「空闲」；其余显示「任务进行中」。暂停和终态同时出现时终态优先，不显示成「已暂停」。
- 暂停行：未暂停且任务可暂停时是「暂停任务」，暂停中是「恢复任务」，`Idle`、终态和 `Stopping` 时置灰。紧急停止行只在任务可停止时可用，`Idle`、终态和 `Stopping` 时置灰。
- 面板不显示任务句子以外的屏幕内容、`done.summary`、`reasoning_content`、日志或节点文字；固定任务句子来自 `FixedTasks.all`，不在 `strings.xml` 里再抄一份。接受球或面板节点可能出现在 dump：即使出现，面板可见内容也只有固定任务名、WLAN、打开任务页、暂停/恢复、紧急停止和关闭这些固定控件，没有屏幕正文、摘要或日志；失败判定不把「出现在 dump」当失败。

新增字符串（资源名按现有 `strings.xml` 的命名核对，文字为准；已有同文资源不重复建）：

| 资源名 | 文字 | 用途 |
| --- | --- | --- |
| `overlay_ball_description` | AutoDroid 悬浮球 | 球的 `contentDescription`，仅代码保留 |
| `overlay_status_idle` | 空闲 | 面板状态 |
| `overlay_status_running` | 任务进行中 | 面板状态 |
| `overlay_status_paused` | 已暂停 | 面板和任务页共用 |
| `overlay_pause` | 暂停任务 | 暂停行 |
| `overlay_resume` | 恢复任务 | 暂停行 |
| `overlay_stop` | 紧急停止 | 停止行 |
| `overlay_close` | 关闭 | 关闭行 |
| `overlay_trigger_title` | 触发任务 | 触发小节标题 |
| `overlay_wlan` | 运行 WLAN 过程 | WLAN 入口；PR7 已有同文按钮时复用 |
| `overlay_permission_label` | 悬浮窗 | 设置行标签 |
| `overlay_permission_allowed` | 已允许 | 设置行值 |
| `overlay_permission_denied` | 未允许 | 设置行值 |
| `overlay_permission_error` | 不可用 | appops 允许但 `addView` 失败时的设置行值 |
| `overlay_open_task_page` | 打开任务页 | 面板触发项；打开 `TaskActivity` |
| `overlay_start_rejected` | 任务未开始。 | `start` 返回 null 且当前没有任务时的提示 |

面板标题用现有的 `app_name`（「AutoDroid」）。「停止中」和终态文字来自 `TaskStateTexts`，不新增同义字符串；「已有任务在执行。」沿用 PR7。

### 触发入口

面板提供三种入口，前两种是已有任务入口，第三种只打开任务页：

| 面板项 | 调用 | 送进任务入口的内容 |
| --- | --- | --- |
| 运行 WLAN 过程 | `TaskEngine.startProcedure(OpenWlan.NAME)` | 过程名 `OpenWlan`，不带句子 |
| 五条固定任务 | `TaskEngine.start(TaskRequest(task.sentence))` | `FixedTasks.all` 里的整句，逐字，不加前缀 |
| 打开任务页（`BallTrigger.OpenTaskPage`） | 用 `FLAG_ACTIVITY_NEW_TASK` 启动 `TaskActivity` | 不进入 `TaskEngine`，不分配任务、不写日志 |

- 五条只在 PR13 / PR14 的云端入口可用时出现：密钥已保存、无障碍确认通过、通知栏停止可用。判定复用 PR13 的 `cloudEntryBlocker`，输入和 PR14 任务页相同，不在悬浮球里复制一套；入口不可用时只显示 WLAN 和「打开任务页」，不置灰、不放占位按钮。
- 面板每次打开时重建触发项，用当时的 `cloudEntryAvailable()` 重新计算；点触发项前再判一次，读到不可用就只提示、不启动。面板保持打开时不订阅密钥、无障碍和通知状态，下一次打开再刷新；这是本 PR 的最低要求。
- 「打开任务页」始终可用，不受云端入口影响；任务非空闲时和触发小节一起隐藏。它只打开 `TaskActivity`，由任务页按 PR14 的规则显示入口，悬浮球不替任务页判断。
- 任务非空闲时不显示触发项，避免第二个任务；即使极小时间窗里点到了，`start` 返回 null，悬浮球按「已有任务在执行。」提示，不分配任务、不写日志。
- 触发前先关面板，再 `appScope.launch { taskEngine.start(...) }`；不阻塞主线程，不在点按回调里等待任务。`start` 返回 null 且当前是 `Idle` 或终态时提示「任务未开始。」，具体原因（前台服务不可用等）仍以任务页为准。
- 没有 `EditText`、没有 `SpeechRecognizer`、没有麦克风、没有新的 `TaskRequest` 字段、没有直接调用 `DeepSeekClient` 或 `ToolGateway`。从悬浮球启动的任务仍走现有的检查设备、观察、安全闸和预算；悬浮球不读屏幕、不提前判断界面、不绕过任何停止原因。固定任务从别的应用上方启动时，第一次观察是当前应用而不是任务页；五条句子都以「打开 AutoDroid 主界面」开头，理论上仍能走通，PR15 用 T1 在设备上复核这一点。若外部界面路径失败，按设备检查的预案改从「打开任务页」入口在任务页触发 T1，验证目标是任务页路径能完成，外部界面路径记为失败，不用回退掩盖。

### 暂停与恢复

`TaskEngine` 增加三个成员，`start` / `stop` 的签名不变：

```kotlin
val paused: StateFlow<Boolean>
fun pause(): Boolean
fun resume()
```

- `pause()` 只在任务非空闲、非 `Stopping`、非终态时生效，返回 true；`Idle`、终态、`Stopping` 返回 false，不改变标志。`resume()` 幂等，清标志。两个方法都不挂起、不切线程，主线程可以调用。
- `paused` 是独立的 `StateFlow`，不是 `TaskState` 的成员。不新增 `Paused` 状态：架构的状态表只有十个值，暂停要能叠加在任何一个非终态上，不能成为终态，也不能和 `Stopping` 抢状态。`TaskEngine` 的 `state` 在暂停时停在最后一个已经发布的非终态值。
- 原子步骤定义为引擎主动发起的一次外部调用：一次 `ScreenDumper.read()`、一次 `DeepSeekClient.complete()`、一次 `ToolGateway.execute()`（八个工具都算，包括 `get_screen`）、一次本地过程的 `CommandExecutor` 调用（`openSettings` / `tapNode`）。`DeviceProbe.check()` 不算，它在任务开头且只读；暂停在它之后、第一次观察之前生效。
- 检查点固定四个：

  | 检查点 | 位置 | 暂停时 |
  | --- | --- | --- |
  | 观察 | `observe()` 入口，查观察预算之前 | 不 dump，挂起；恢复后做同一次观察 |
  | 模型请求 | 发布 `RequestingModel` 和查请求预算之前 | 不发请求，挂起；预算不增加 |
  | 工具 | 发布 `ExecutingTool` 和查动作预算之前 | 不执行工具，挂起；模型响应留在内存，恢复后执行一次 |
  | 本地动作 | 发布 `ExecutingLocalSkill` 和查动作预算之前 | 不点、不按键、不启动、不写设置，挂起 |

- `TaskPause.awaitStep(stopReason)` 用 `combine(paused, stopReason)` 的 `first` 等 `!paused || stopReason != null`，不轮询、不 `Thread.sleep`、不阻塞 `task` 线程。返回后调用方先看 `StopController.reason`：有原因就走停止，没有就继续。
- 暂停只挡**新**步骤。已经发出的调用不取消，结果照常校验、计数、写日志；如果这一步产生终态（例如 `done` 收尾读取完成、命令失败），终态优先，暂停不会把它改成未完成。`done` 的收尾读取属于 `done` 这一步，不再经过检查点；本地过程的收尾确认读取仍是一次普通观察，会经过检查点，恢复后才完成。
- 恢复从同一个调用点继续：不重新观察、不重新请求模型、不重放已经完成的动作，也不重建历史。模型响应已经追加到历史时，恢复后只补一次工具执行和一条 tool 消息。
- 暂停不写日志、不写终态、不改变任务序号、不改变观察/动作/请求预算。日志仍只有 PR3 / PR13 的六字段，没有暂停行；任务页和面板显示「已暂停」。
- 和停止、`Stopping` 的关系：

  | 情况 | 行为 |
  | --- | --- |
  | 运行中暂停 | 标志置真；当前步骤完成；下一个检查点挂起 |
  | 暂停中恢复 | 标志清假；挂起的同一调用点继续 |
  | 暂停中停止 | 停止优先：`stop()` 记原因、投递关 shell / 取消模型和终态；检查点看到停止原因后返回，不再发新步骤；`terminate` 清 `paused` |
  | `Stopping` 中暂停 | `pause()` 返回 false，不改变任何东西；界面显示「停止中」 |
  | 暂停中任务失败/完成 | 终态写入，`paused` 清假；界面显示终态而不是「已暂停」 |
  | 空闲时暂停 | `pause()` 返回 false；悬浮球的暂停行置灰，没有对象 |
  | 下一次任务 | `start` 接受时先清 `paused`，新任务从不暂停开始 |

- 除了 `resume()`，`TaskEngine.start` 和 `terminate` 是仅有的两个清 `paused` 的地方；`stop` 只依赖 `terminate`，不自己清，避免和挂起的检查点抢时序。
- `FloatingBallController` 在 `resume()` 返回成功后立即 `closePanel()`；恢复后的第一次观察开始前面板不盖住屏幕。暂停时面板可以保持打开或收成小控制条，恢复动作本身总会关面板。
- 任务页在状态行下面加一行只读「已暂停」，订阅 `paused`；不加恢复按钮，恢复只在悬浮球。悬浮球权限被撤销时，暂停中的任务保持暂停，通知栏「停止」仍可用；重新允许并回到前台后，球恢复，可以继续。

### 紧急停止

- `StopReason` 加入架构已有的成员 `EmergencyStop(false)`，KDoc 写明「第三档悬浮球。没有音量加电源」。这不是新增停止原因，代码里第一次出现这个成员；已有成员和顺序不动。
- 悬浮球的长按和面板「紧急停止」都调用 `TaskEngine.stop(StopReason.EmergencyStop)`，与 PR13 的通知栏停止调用同一个方法。悬浮球不直接调 `StopController.request`，不直接 `Shell.close()`，不直接 `DeepSeekClient.cancel()`。
- `TaskEngine.stop` 在调用线程记原因，把 `Shell.close()` 和 `DeepSeekClient.cancel()` 投到专用单线程 `stop`，把终态写入投到 `task`；主线程立即返回。长按回调在主线程，只做这一次调用。
- 终态写入仍由 `TaskEngine.terminate` 的只成功一次的标志保护：长按两次、长按和面板各一次、先通知栏 `UserStop` 再长按，都只写一行终态。第一个请求的原因获胜：先 `UserStop` 就是 `UserStop`，先 `EmergencyStop` 就是 `EmergencyStop`。
- 紧急停止后球不消失；面板显示「已停止：EmergencyStop」，触发列表重新出现，可以开始下一个任务。停止不删日志、不改设置、不动 Magisk 授权。
- 任务空闲或已经终态时长按不做任何事，不写日志、不改标志；`Stopping` 中长按同样不做。

### 设置与任务页

- `SettingsActivity` 在「设备状态」或「任务」小节加一行只读：标签「悬浮窗」，值「已允许」/「未允许」/「不可用」。`onResume` 读一次 `canDrawOverlays` 和控制器的挂载状态：允许且已挂载显示「已允许」，不允许显示「未允许」，允许但 `attachFailed` 为真显示「不可用」。没有按钮、没有跳转、没有申请。这一行只在第三档构建里出现，不放到主界面的检查清单。
- `TaskActivity` 在状态行下面加一行「已暂停」，订阅 `taskEngine.paused`，为假时清空；不加暂停/恢复按钮。任务页原有的停止按钮继续调用 `taskEngine.stop(UserStop)`（PR7 / PR13 的入口），和悬浮球的 `EmergencyStop` 是两个调用方、同一条停止路径。
- 设置页的「停止当前任务」在 PR7 之后已经改调 `TaskEngine.stop(UserStop)`；PR15 不改它，只加悬浮窗状态行。

## 关键实现

1. 改 `AndroidManifest.xml`：只加 `SYSTEM_ALERT_WINDOW`。不加 service、receiver、provider、`<queries>`、麦克风、通知或开机权限。

2. 改 `task/StopReason.kt`：加入 `EmergencyStop(false)` 和一行 KDoc；已有成员不动。若 PR7 / PR13 的实现已经加了它，跳过，不重复。

3. 新建 `task/TaskPause.kt`：
   - `MutableStateFlow<Boolean>`、`paused`、`pause()`、`resume()`；
   - `suspend fun awaitStep(stopReason: StateFlow<StopReason?>)`，用 `combine` 加 `first`，条件 `!paused || stopReason != null`；
   - KDoc 写明「只等新步骤，不取消当前步骤」。

4. 改 `task/TaskEngine.kt`：
   - 增加 `paused`、`pause()`、`resume()`；`pause()` 在 `Idle`、终态、`Stopping` 时返回 false；
   - 在 `observe()`、`requestModel()`、`executeTool()` 和本地动作（发布 `ExecutingLocalSkill` 之前）四个入口调用 `pauseGate.awaitStep(stopController.reason)`；
   - 检查点在预算检查和发布 `RequestingModel` / `ExecutingTool` 之前；
   - `start` 接受任务时清 `paused`；`terminate` 写终态时清 `paused`；
   - `done` 的收尾读取不经过检查点；其余观察经过；
   - 不改 `start` / `stop` 的签名，不改 `TaskBudget`、`TaskState`、`ToolGateway`。

5. 新建 `overlay/BallGesture.kt`：`enum class BallGesture { Tap, LongPress, Drag, None }`、`classifyBallGesture(durationMs, distancePx, touchSlopPx)`、两个阈值常量。纯 Kotlin，不 import Android。

6. 新建 `overlay/BallTrigger.kt`：`sealed interface BallTrigger { data class Phrase(val sentence: String); data object OpenWlan; data object OpenTaskPage }` 和 `fun ballTriggers(cloudEntryAvailable: Boolean, fixedTasks: List<FixedTask>): List<BallTrigger>`；云端可用时返回五条句子、WLAN 和「打开任务页」，否则返回 WLAN 和「打开任务页」；顺序固定为固定任务在前、WLAN 其后、「打开任务页」最后。

7. 新建 `overlay/OverlayUiState.kt`：`OverlayStatus { Idle, Running, Paused, Stopping, Terminal }`、`PauseLabel { Pause, Resume }`、`OverlayUiState(status, pauseLabel, showTriggers, pauseEnabled, stopEnabled, compact)` 和 `overlayUiState(state, terminal, paused, hasTriggers)`；终态和 `Stopping` 压过 `paused`，`Idle` 压过 `paused`（空闲时没有暂停对象）；`compact` 在任务非空闲（含暂停和 `Stopping`）时为真，面板按它收成小控制条。

8. 新建 `overlay/OverlayPermission.kt`：`fun canDrawOverlays(context: Context): Boolean`，`try/catch` 包 `Settings.canDrawOverlays`，异常按 false。

9. 新建 `overlay/FloatingBallView.kt`：
   - 56dp 圆形 `TextView`，球面 `A`，代码生成背景，`importantForAccessibility = NO`；
   - 触摸处理按「悬浮球与面板」的阈值：`ACTION_DOWN` 记时间和位置、`postDelayed` 800ms 长按；`ACTION_MOVE` 超过 slop 取消长按并回调拖动；`ACTION_UP` 在 400ms 内且未拖动回调点按；`ACTION_CANCEL` 清理；
   - 回调 `onTap`、`onLongPress`、`onDrag(dx, dy)`；视图不自己调用 `TaskEngine`，由控制器决定。

10. 新建 `overlay/FloatingPanelView.kt`：
    - 代码建视图，标题、状态、触发列表、暂停/恢复、紧急停止、关闭；每次打开面板时按 `ballTriggers` 重建触发项；
    - `apply(uiState)` 更新状态文字、触发列表可见性、暂停/停止的可用性和文字；`compact` 为真时收成小控制条，只保留状态、暂停/恢复、紧急停止和关闭；状态文字用 `TaskStateTexts` 和 `TaskTerminal.reason`；
    - 面板 `importantForAccessibility = NO_HIDE_DESCENDANTS`，不显示摘要、屏幕文字或日志；
    - 回调 `onTrigger(BallTrigger)`、`onPauseOrResume`、`onEmergencyStop`、`onClose`；`BallTrigger.OpenTaskPage` 和其它触发项走同一个 `onTrigger`。

11. 新建 `overlay/FloatingBallController.kt`：
    - 构造参数：`context`、`taskEngine`、`taskForeground`（PR13 的 `TaskForegroundController`）、`appScope`、`fixedTasks`、`cloudEntryAvailable: () -> Boolean`；
    - `syncVisibility()`、`detach()`、`clampToScreen()`、`isAttached` 和 `attachFailed`（测试用只读属性）、`openPanel()` / `closePanel()`；
    - `syncVisibility()` 只在主线程调用；挂上球时 `taskForeground.holdForOverlay()`，移除球或 `detach()` 时 `taskForeground.releaseOverlay()`；`addView` / `removeViewImmediate` 捕获 `SecurityException`、`BadTokenException`、`IllegalArgumentException`，`addView` 失败置 `attachFailed=true` 供设置页显示「不可用」；
    - 挂载时用 `combine(state, lastTerminal, paused)` 收集并刷新面板，卸载时取消收集；
    - 每次 `openPanel()` 重算 `cloudEntryAvailable()` 并重建触发项；点触发项前再判一次；`BallTrigger.OpenTaskPage` 用 `FLAG_ACTIVITY_NEW_TASK` 打开 `TaskActivity`，不调用 `TaskEngine`；
    - 点按开关面板；长按在任务可停止时 `taskEngine.stop(EmergencyStop)`；触发项关闭面板后 `appScope.launch { start... }`；暂停行调 `pause()` / `resume()`，`resume()` 成功后 `closePanel()`；
    - 每次点按/长按前重读 `canDrawOverlays`，不允许就 `detach()` 并返回。

12. 改 `AutoDroidApp.kt`：
    - 在 `taskEngine` 和 `taskForeground` 之后建 `floatingBall = FloatingBallController(...)`，把 `taskForeground` 传进去；
    - `onCreate` 末尾 `floatingBall.syncVisibility()`；
    - `registerActivityLifecycleCallbacks`，`onActivityResumed` 调 `syncVisibility()`，其余回调空实现；
    - 覆写 `onConfigurationChanged` 调 `clampToScreen()`；
    - `cloudEntryAvailable` 用 PR14 任务页同一套 `cloudEntryBlocker` 和密钥、无障碍、通知状态，不另写判定。

13. 改 `ui/SettingsActivity.kt`、`res/layout/activity_settings.xml`：加只读「悬浮窗」行，`onResume` 用 `canDrawOverlays` 和控制器挂载状态设「已允许」/「未允许」/「不可用」；不加按钮。

14. 改 `ui/TaskActivity.kt`、`res/layout/activity_task.xml`：加「已暂停」`TextView`，订阅 `taskEngine.paused`；不加控制按钮。

15. 改 `res/values/strings.xml`：按「悬浮球与面板」的字符串表加文案；已有同文资源复用，不重复建。

16. 加测试：`overlay/BallGestureTest.kt`、`overlay/BallTriggerTest.kt`、`overlay/OverlayUiStateTest.kt`、`task/TaskEnginePauseTest.kt`，改 `task/TaskEngineStopTest.kt` 加 `EmergencyStop` 用例；加 `androidTest/overlay/FloatingBallDeviceTest.kt`。`BallTriggerTest` 覆盖「打开任务页」始终存在和云端不可用时的两项列表；`OverlayUiStateTest` 覆盖 `compact`；`TaskEnginePauseTest` 的 `Stopping` 用例要让状态真的停在 `Stopping`（用一个不立即完成的假 closer），不是在终态上调 `pause()`。

17. 构建、JVM 测试、仪器测试、设备检查，按「核心验证」逐条记录；不提交。

18. 改 `task/TaskForegroundController.kt` 和 `task/TaskForegroundService.kt`：
    - 加 `holdForOverlay()`：尚未运行时 `startForegroundService`，已在运行时只更新通知；悬挂浮球时由 `FloatingBallController.syncVisibility()` 调用；
    - 加 `releaseOverlay()`：没有运行中任务时停服务；有任务时只放弃悬浮球保持，服务继续、通知栏「停止」仍可用；
    - `TaskForegroundService.onStartCommand` 在无任务、`canDrawOverlays` 为真时进入空闲悬浮球模式，通知正文为 `TaskStateTexts` 的「空闲」；PR17 的 `am start-foreground-service` 走同一条路径；
    - 第二次任务的 `TaskForegroundController.start()` 幂等：服务已在前台时只更新通知，不重复 `startForegroundService`；
    - 悬浮球开启且权限允许时，任务终态不调用 `stopSelf`；保持 `specialUse` 类型和 `stopWithTask=false`，不新增服务。

文件结构：

```text
app/src/main/java/com/autodroid/assistant/
├── AutoDroidApp.kt                 （修改）
├── overlay/
│   ├── BallGesture.kt
│   ├── BallTrigger.kt
│   ├── FloatingBallController.kt
│   ├── FloatingBallView.kt
│   ├── FloatingPanelView.kt
│   ├── OverlayPermission.kt
│   └── OverlayUiState.kt
├── task/
│   ├── StopReason.kt               （修改：EmergencyStop）
│   ├── TaskEngine.kt               （修改：pause/resume）
│   ├── TaskForegroundController.kt （修改：holdForOverlay/releaseOverlay、空闲模式）
│   ├── TaskForegroundService.kt    （修改：无任务且允许时进入空闲模式）
│   └── TaskPause.kt
└── ui/
    ├── SettingsActivity.kt         （修改：悬浮窗行）
    └── TaskActivity.kt             （修改：已暂停行）

app/src/main/res/
├── layout/activity_settings.xml    （修改：悬浮窗行）
├── layout/activity_task.xml        （修改：已暂停行）
└── values/strings.xml              （修改：悬浮球文案）

app/src/main/AndroidManifest.xml    （修改：SYSTEM_ALERT_WINDOW）

app/src/test/java/com/autodroid/assistant/
├── overlay/
│   ├── BallGestureTest.kt
│   ├── BallTriggerTest.kt
│   └── OverlayUiStateTest.kt
└── task/
    ├── TaskEnginePauseTest.kt
    ├── TaskEngineStopTest.kt       （修改：EmergencyStop）
    └── TaskForegroundControllerTest.kt（修改：hold/release、第二次 start）

app/src/androidTest/java/com/autodroid/assistant/
└── overlay/FloatingBallDeviceTest.kt
```

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，Magisk 已给 `com.autodroid.assistant` 授权。
- PR4 到 PR14 已按各自 Plan 实现并合并；`TaskEngine`、任务页、`TaskForegroundService`、PR14 的五条固定任务和 PR13 的云端入口可用。
- 设备已解锁，通知栏收起；悬浮窗 appops 的当前状态先记下（`appops get` 整行），仪器测试按 `allow` → `deny` 的顺序执行，全部结束后恢复原值；设备上有设置和时钟两个可切换的应用。
- debug APK，`run-as` 可读 `files/`；验证前记下 `ops.jsonl` 的行数。
- JDK 17、SDK Platform 37.0、Gradle wrapper 9.3.1、AGP 9.1.1。
- 不测试音量加电源，不模拟按键组合；设备检查里没有这一项。

### JVM 测试

| 测试 | 覆盖 | 预期 |
| --- | --- | --- |
| `BallGestureTest` 点按边界 | 0、200、400、401、799、800ms，位移 0 | ≤400ms 是 `Tap`；401–799ms 是 `None`；≥800ms 是 `LongPress` |
| `BallGestureTest` 拖动 | 位移等于 slop、略大于 slop，时长 200 / 900ms | 不超过 slop 按时间判点按/长按；超过 slop 一律 `Drag`，不会同时判长按 |
| `BallTriggerTest` 列表 | 云端可用 / 不可用，五条固定任务 | 可用时 7 项、固定任务在前、WLAN 其后、「打开任务页」最后，句子与 `FixedTasks.all` 逐字相同；不可用时 2 项：WLAN 和「打开任务页」 |
| `OverlayUiStateTest` 状态 | `Idle`、运行中、暂停、`Stopping`、`Stopped`、`Completed`、`Failed`，带/不带原因 | `Idle` 的 `status` 是 `Idle`，暂停/停止不可用，`compact` 假；运行中触发隐藏、暂停/停止可用、`compact` 真；暂停显示 `Resume`、`compact` 真；`Stopping` 全部不可用、`compact` 真；终态触发项重新出现、暂停/停止不可用、`compact` 假；终态压过 `paused` |
| `TaskEnginePauseTest` 观察边界 | 本地 WLAN 的 dump 阻塞时暂停，放行 dump | 当前 dump 完成并写观察行；之后的动作不执行；`state` 停在 `Observing`，`paused` 真；没有终态、没有第二条命令 |
| `TaskEnginePauseTest` 模型边界 | 模型请求返回 `tap_node` 后暂停 | 响应到达后没有 `input tap`；恢复后只执行一次，复查之后才发下一次请求；暂停期间请求次数不增加 |
| `TaskEnginePauseTest` 请求边界 | 第一次观察后暂停 | `complete` 调用 0 次；恢复后 1 次；请求预算只加 1 |
| `TaskEnginePauseTest` 本地动作边界 | 第一步观察后暂停 | `open_settings` / `input tap` 0 次；恢复后 1 次；观察预算不因暂停增加 |
| `TaskEnginePauseTest` 空闲和 `Stopping` | `Idle` 时 `pause()`；用未完成的假 closer 让 `stop()` 后 `state` 真正停在 `Stopping`，再 `pause()` | 都返回 false，`paused` 保持 false，不写日志；`Stopping` 不被改成暂停，终态仍由 stop 的收尾写入 |
| `TaskEnginePauseTest` 停止优先 | 暂停中 `stop(EmergencyStop)`；暂停中 `stop(UserStop)` | 终态一行、原因是传入的原因；`paused` 清假；没有新命令；挂起的协程退出 |
| `TaskEnginePauseTest` 下一次任务 | 暂停后停止，再 `start` | 新任务从 `CheckingDevice` 开始，`paused` 为 false，第一次观察会执行 |
| `TaskEnginePauseTest` 终态优先 | 暂停期间当前步骤返回 `DumpFailed` / `CommandFailed` | 终态按失败写入，`paused` 清假；不把失败吞掉、不改写成停止 |
| `TaskEnginePauseTest` `done` 收尾 | 暂停发生在 `done` 执行期间 | 收尾读取照常执行，任务 `Completed`，`paused` 清假；不因暂停停在收尾之前 |
| `TaskForegroundControllerTest` 悬浮球保持 | `holdForOverlay()` 后无任务；有任务时 `releaseOverlay()`；无任务时 `releaseOverlay()`；第二次任务 `start()` | 无任务时服务为前台、通知「空闲」；有任务时 release 不停服务、任务继续；无任务时 release 停服务；第二次 `start()` 复用服务、不重复 `startForegroundService` |
| `TaskEngineStopTest` 紧急停止 | 主线程调 `stop(EmergencyStop)`；假 closer 记录线程 | 终态 `Stopped` + `EmergencyStop`，一行；`close()` 在 `stop` 调度器上，不在主线程；`cancel()` 调用一次 |
| `TaskEngineStopTest` 幂等 | 两次 `EmergencyStop`；`UserStop` 后 `EmergencyStop`；`EmergencyStop` 后 `UserStop` | 都只有一行终态；第一个原因获胜；没有第二条日志 |
| `TaskEngineStopTest` 空闲 | `Idle` 时 `stop(EmergencyStop)` | 不写标志、不写日志、不关 shell |
| 构建 | 编译、依赖、清单 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` 通过；运行时依赖不变；清单只多 `SYSTEM_ALERT_WINDOW` |

### 仪器测试

| 测试 | 操作 | 预期 |
| --- | --- | --- |
| `FloatingBallDeviceTest` 允许 | `appops set ... allow` 后启动，调用 `syncVisibility()` | `isAttached` 为真；`dumpsys window windows` 里能看到该应用的 overlay 窗口（`ty=2038` 或 `APPLICATION_OVERLAY`，按实际 dump 记录）；不崩溃 |
| `FloatingBallDeviceTest` 移除 | `detach()`，再 `syncVisibility()`，再 `detach()` | `isAttached` 先假后真再假；没有 `IllegalArgumentException`；球窗口数为 0 |
| `FloatingBallDeviceTest` 重复挂载 | 连续 `syncVisibility()` 两次 | 不重复 `addView`、不抛异常；`dumpsys` 里只有一个球窗口 |
| `FloatingBallDeviceTest` 拒绝 | `appops set ... deny` 后启动，调用 `syncVisibility()` | `isAttached` 为假；没有视图、没有异常；`canDrawOverlays` 为假 |
| `FloatingBallDeviceTest` 撤销 | 允许并挂载后 `appops set ... deny`，再 `syncVisibility()` | 下一次 `syncVisibility()` 移除窗口；系统若杀进程，测试重启后仍不挂载；不崩溃 |

仪器测试按固定顺序执行：构建 → JVM 测试 → `install -r` → 主机 `appops set ... allow` → 跑允许用例（`am instrument -w -e class ...`）→ 重装并按当时 uid 重新授权 → 主机 `appops set ... deny` → 跑拒绝用例 → 重装并恢复 appops 原值。撤销用例放在最后单独跑，记录系统是否杀进程；杀进程时 instrumentation 中断不算失败，重装后记录「未挂载」。测试前记下 `appops get` 原值，结束后恢复。

### 设备检查

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| appops 授权 | `appops set com.autodroid.assistant SYSTEM_ALERT_WINDOW allow`，再 `appops get` | `get` 显示 `allow`；`Settings.canDrawOverlays` 为真；设置页「已允许」 |
| 空闲服务保持 | 允许 appops 后冷启动应用，不跑任务，按 Home；查 `dumpsys activity services com.autodroid.assistant` | `TaskForegroundService` 存在且 `isForeground=true`，类型 `specialUse`，通知正文「空闲」，球可见；点通知「停止」后服务停止，球随进程回收消失 |
| 悬浮球出现 | 打开 AutoDroid，按 Home，切到设置或时钟 | 球浮在当前应用上方，位置在右上；拖动后位置改变并夹在屏幕内 |
| 点按面板 | 点球一次 | 面板展开；标题「AutoDroid」、状态「空闲」、触发小节、暂停/停止置灰、关闭可用；再点球或「关闭」收起 |
| 面板触发项刷新 | 云端入口不可用时打开面板；补齐密钥、无障碍确认和通知后再打开 | 第一次只有 WLAN 和「打开任务页」；第二次出现五条固定任务；不重启应用、不重装 |
| 打开任务页 | 面板点「打开任务页」 | `TaskActivity` 在前台；不分配任务、不写日志；返回后球仍在，面板状态不变 |
| 触发 WLAN | 面板点「运行 WLAN 过程」 | 面板先关；任务按 PR7 的 WLAN 过程运行；任务页/日志与从任务页启动一致 |
| 触发固定任务（外部界面路径） | 云端入口可用时，在另一个应用上方点 T1「打开 AutoDroid 主界面，再打开时钟」 | 面板先关；任务从当前应用开始，第一次观察不是任务页；T1 进入 `Completed`。若第一次观察差异导致停止，记录原因，这一条记为失败，不掩盖 |
| 触发固定任务（任务页回退） | 上一条失败时，打开面板点「打开任务页」，在 `TaskActivity` 里点 T1 | `TaskActivity` 在前台；任务页路径的第一次观察是任务页；T1 进入 `Completed`。验证目标是任务页路径能完成，外部界面路径仍保留失败记录 |
| 任务结束后保持 | 触发 WLAN 或 T1 到完成，等任务终态；看通知、服务和球；再从面板触发一次 WLAN | 服务仍 `isForeground=true`、类型 `specialUse`，通知正文「空闲」，球仍在；进程没有被回收。第二次任务复用同一个服务，不重复 `startForegroundService`，通知从「空闲」回到任务正文。点通知「停止」后服务停止；球随进程结束 |
| 暂停 | 任务运行中点球，点「暂停任务」 | 面板是小控制条，状态「已暂停」；当前步骤完成后不再出现新的观察/请求/动作行；任务页也显示「已暂停」；没有终态 |
| 恢复 | 小控制条点「恢复任务」 | 从暂停的同一调用点继续；恢复成功后小控制条立即关闭，第一次观察前不盖住屏幕；日志只多出恢复后的步骤，不重复暂停前的动作 |
| 长按紧急停止 | 任务运行中按住球 800ms 不放 | 触发 `EmergencyStop`；约 1 秒内任务页「已停止：EmergencyStop」；日志只有一行终态；球仍在；服务保持，通知正文回到「空闲」（PR15 的空闲悬浮球模式） |
| 面板紧急停止 | 面板点「紧急停止」 | 与长按同一个终态、同一行日志；重复点、长按后再点都不写第二行 |
| 通知栏停止与紧急停止 | 先按通知栏「停止」，再长按球；反过来再做一次 | 第一次原因获胜；只有一行终态；没有 `CommandTimeout` / `ModelTransport` 被当成终态 |
| 空闲长按 | 没有任务时长按球 | 没有日志、没有终态、没有提示；球不移动 |
| 权限撤销 | 球可见时 `appops set ... deny`，再回到应用 | 球消失；应用不崩溃；设置页「未允许」；若进程未被杀，任务页和通知栏停止仍可用；若被杀，重新打开后是 `Idle`；重新 `allow` 并回到前台后球回来 |
| 无权限首启 | `appops set ... deny` 后冷启动应用 | 不出现球；没有权限对话框、没有跳转；logcat 没有该包的 `FATAL EXCEPTION`；设置页「未允许」 |
| 观察与球/面板 | 球可见时在另一个应用上做一次 dump（PR4 的 `ScreenDumper` 或 root 的 `uiautomator dump`）；再打开面板做一次 dump | 记录 dump 是否包含球/面板节点和哪些文字；无论是否包含都不把出现当失败；若包含，确认只有固定任务名、WLAN、打开任务页、暂停/恢复、紧急停止、关闭这些固定控件，没有屏幕正文、摘要或日志 |
| 旋转 | 球拖到右边缘，记录 `settings get system accelerometer_rotation` 和 `user_rotation` 原值，旋转 0→90→0，再恢复原值 | 每次旋转后球和面板完整在屏幕内且可点；记录 Activity 是否重建；球不重建、不崩溃；恢复原值 |
| 熄屏亮屏 | 按电源键熄屏，再亮屏 | 球和面板仍在、位置在屏幕内、可点；没有崩溃 |
| 显示密度 | `wm density` 记录原值，`wm density 480`，再 `wm density reset` | 球尺寸按 dp 重算、位置夹在屏幕内；记录 Activity 和窗口的实际重建行为；恢复原密度 |
| 窗口类型 | `dumpsys window windows` 过滤包名 | 球窗口的类型是 `TYPE_APPLICATION_OVERLAY`（`ty=2038` 或 dump 里的同名值）；没有 `TYPE_PHONE` / `TYPE_SYSTEM_ALERT` |
| 清单 | `apkanalyzer manifest print`、`aapt2 dump permissions` | 只多 `SYSTEM_ALERT_WINDOW`；没有新 service、receiver、provider、麦克风、通知或开机权限；`allowBackup=false` |
| 回归 | 重装后走主界面、设置、日志、任务页、WLAN、通知栏停止 | PR2 / PR3 / PR7 / PR13 / PR14 的行为不变；没有新崩溃；任务页停止仍是 `UserStop` |
| 不做 | 音量加电源、`/dev/input`、Zygisk、语音、开机 | 不测试、不实现、不引入依赖；代码审查确认没有按键过滤、`/dev/input`、`SpeechRecognizer`、`service.sh` |

### 命令

```bash
# 构建、JVM 测试、依赖和清单
./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath
apkanalyzer manifest print app/build/outputs/apk/debug/app-debug.apk
aapt2 dump permissions app/build/outputs/apk/debug/app-debug.apk

# 悬浮窗 appops（op 名和输出按设备实际核对）
adb -s <pixel-serial> shell appops get com.autodroid.assistant SYSTEM_ALERT_WINDOW
adb -s <pixel-serial> shell appops set com.autodroid.assistant SYSTEM_ALERT_WINDOW allow
adb -s <pixel-serial> shell appops set com.autodroid.assistant SYSTEM_ALERT_WINDOW deny

# 仪器测试：构建 → JVM → 安装 → appops allow → 允许用例 → 重装/授权 → appops deny → 拒绝用例 → 恢复原值
adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <pixel-serial> shell appops get com.autodroid.assistant SYSTEM_ALERT_WINDOW  # 记录原值
adb -s <pixel-serial> shell appops set com.autodroid.assistant SYSTEM_ALERT_WINDOW allow
adb -s <pixel-serial> shell am instrument -w -e class com.autodroid.assistant.overlay.FloatingBallDeviceTest com.autodroid.assistant.test/androidx.test.runner.AndroidJUnitRunner
adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <pixel-serial> shell appops set com.autodroid.assistant SYSTEM_ALERT_WINDOW deny
adb -s <pixel-serial> shell am instrument -w -e class com.autodroid.assistant.overlay.FloatingBallDeviceTest com.autodroid.assistant.test/androidx.test.runner.AndroidJUnitRunner
# 按记录的原值恢复 appops
adb -s <pixel-serial> shell appops set com.autodroid.assistant SYSTEM_ALERT_WINDOW <原值>

# 窗口和日志
adb -s <pixel-serial> shell dumpsys window windows | grep -i autodroid
adb -s <pixel-serial> shell run-as com.autodroid.assistant cat files/logs/ops.jsonl

# 旋转、熄屏、密度（记录原值并恢复）
adb -s <pixel-serial> shell settings get system accelerometer_rotation
adb -s <pixel-serial> shell settings get system user_rotation
adb -s <pixel-serial> shell wm density
adb -s <pixel-serial> shell wm density reset
```

字段白名单沿用 PR3：把 `ops.jsonl` 拉下来逐行解析，键只在 `t`、`task`、`tool`、`arg`、`result`、`ms` 内；`EmergencyStop` 只出现在终态行的 `result`，没有暂停行。

### 失败判定

构建或 JVM 测试失败、清单在 PR12 / PR13 已有权限和 `SYSTEM_ALERT_WINDOW` 之外多出权限或新组件、应用用 `pm grant` 或自己的 root 给自己改 appops、应用内出现悬浮窗申请按钮或跳转、没有权限仍然 `addView`、窗口不是 `TYPE_APPLICATION_OVERLAY`、点按能停止任务、400ms 以内的点按被判成长按、面板触发用了自由文本/语音/新模型路径、第二个任务从悬浮球启动、悬浮球挂上后没有前台服务或服务不在空闲模式、`releaseOverlay()` 在有任务时停服务、第二次任务重复 `startForegroundService`、面板打开时不重建触发项或点击前不重判云端入口、恢复后面板仍盖住屏幕、`addView` 失败但设置页仍显示「已允许」、悬浮球开启时任务结束后服务被停或通知消失、暂停写了日志或终态、暂停取消了当前步骤或丢掉当前步骤的结果、暂停占用观察/动作/请求预算、暂停后恢复重放动作或重新观察、暂停时 `state` 变成新的 `Paused`、`Stopping` 中还能暂停、停止被暂停挡住、长按/面板/通知栏停止写出两行终态、主线程直接调 `Shell.close()`、加入音量加电源 / `/dev/input` / 按键过滤 / Zygisk / 语音 / 开机脚本、PR7 / PR13 / PR14 回归，任一条出现，PR15 都不算完成。

## 风险与决策

- **复用 PR13 的任务前台服务保持进程。** 悬浮球开启且权限允许时，`FloatingBallController` 挂上球就调用 `holdForOverlay()`：没有任务时由 `onStartCommand` 进入空闲悬浮球模式，任务结束后不停止，通知正文「空闲」，继续持有进程；球不依赖 Activity。`releaseOverlay()` 只在没有运行中任务时停服务，有任务时释放悬浮球保持但任务继续，通知栏「停止」仍可用。仍只有一个前台服务、一个 `specialUse` 通知，`stopWithTask=false` 和「停止」动作不变。使用者从通知停止服务后，进程可能被回收，球消失；重新打开应用或 PR17 开机拉起后重建。PR17 只负责开机拉起这个服务，不新增应用代码。
- **触发项是 PR14 的五条固定任务、WLAN 和「打开任务页」。** 悬浮球点开后的面板列出 T1–T5、「打开 WLAN」和固定的「打开任务页」，使用现有固定句子和过程名，不新增自由输入。点球不直接打开任务页，也不只触发一条默认任务；这样面板本身就能完成第三档的触发，外部界面路径失败时也有已定义的入口回到任务页。以后改菜单只动 `ballTriggers` 和面板，不动引擎和停止路径。
- **手势阈值和面板布局已定。** 400ms 点按、800ms 长按、slop 拖动、面板底部放紧急停止，都是为了让普通点按不误触停止。长按直接紧急停止，不加二次确认；面板单击不停止任务。任务页只显示「已暂停」行，不加控制按钮。以后改这些只动视图层，不改 `TaskEngine`。
- **暂停检查点与架构一致。** 架构现在写「不再发起新的观察、模型请求或输入注入」；本 Plan 的四个检查点覆盖观察、模型、工具和本地动作，让「暂停后不再出现新步骤」可以用日志验证。
- **`TaskEngine.pause` / `resume` / `paused` 已进架构 API。** 架构 API 段现在有这三个成员，和本 Plan 一致；`paused` 是独立状态流，不是 `TaskState` 的成员。实现上仍用 `TaskPause` 承载标志和 `awaitStep`，`TaskEngine` 只转发；不新增 `Paused` 状态。
- **`EmergencyStop` 是架构已有原因，代码里第一次加入。** PR3 的旧说明曾把悬浮球写成 PR16，与架构 PR Plan 的 PR15 不一致；PR3 的 Plan 已按架构改成 PR15。PR15 只加 `StopReason.EmergencyStop` 一个成员，不新增原因。
- **悬浮球从别的应用上方触发固定任务，第一次观察不是任务页。** PR14 的五条任务是在任务页验证的，句子都以「打开 AutoDroid 主界面」开头，理论上能从任意界面走通；设备检查用 T1 复核。如果模型在别的界面上先点当前应用而不是 `launch_app`，记录实际路径；不为此改句子或加新的模型提示。外部界面路径失败时，用已定义的 `BallTrigger.OpenTaskPage` 入口打开任务页，在任务页触发 T1，验证目标是任务页路径能完成；外部界面路径的失败保留在记录里，不用回退掩盖。
- **悬浮球和面板可能盖住目标节点。** 球是顶层窗口，模型点击的 bounds 中心如果正好在球下面，触摸会落到球上。任务非空闲时面板收成小控制条，`resume()` 成功后立即关面板，避免完整面板长时间盖住屏幕；产品不自动隐藏球，使用者可以拖走。设备检查跑一条固定任务确认默认位置不挡关键按钮，并检查暂停/恢复期间面板不遮挡第一次观察。若实测经常挡住，只能改默认位置或缩小球，不改点击路径。
- **`uiautomator dump` 是否包含 overlay 窗口还没有本机结论。** 本 Plan 用 `importantForAccessibility = NO` 把球和面板排除在无障碍树外，但口径是「接受球/面板节点可能出现在 dump」：设备检查记录实际结果，不把出现当失败；失败判定也没有这一条。即使出现，面板内容只有固定任务名、WLAN、打开任务页、暂停/恢复、紧急停止和关闭这些固定控件，没有屏幕正文、摘要或日志。记录实际行为，不为它加安全闸规则或观察过滤。
- **`appops set` 的操作名和输出在 Android 17 上未实测。** 候选整行是 `appops set com.autodroid.assistant SYSTEM_ALERT_WINDOW allow`，`get` 用来确认。若设备上的 op 名不同，按 `appops get` 的实际输出记录，不改应用代码；应用只读 `Settings.canDrawOverlays`。
- **从悬浮球启动任务时，后台前台服务限制可能挡住 PR13 的 `startForeground`。** Android 12 以后有 `SYSTEM_ALERT_WINDOW` 的豁免，但本机没验证过。这条只适用于 `specialUse` 的任务前台服务；PR16 的 `microphone` 服务由可见的 `SpeechActivity` 启动，`SYSTEM_ALERT_WINDOW` 不满足 while-in-use 规则，不走这条豁免。设备检查会从另一个应用上方触发 WLAN；如果 `startForeground` 失败，`TaskEngine.start` 返回 null，球只提示「任务未开始。」，任务页显示 PR13 的「通知栏停止不可用，任务未开始。」。这一条失败则 PR15 的触发不算完成；不换 FGS 类型、不绕过限制。
- **权限撤销时任务可能没有终态。** 系统撤销 appops 可能直接杀进程；运行中的任务和暂停中的任务都不会写终态，和 PR7 / PR13 的进程回收边界一致。通知栏停止只在进程还活着时可用；重新打开应用后任务页是 `Idle`。这是接受的边界，不为此加持久化任务状态。
- **暂停中的任务在权限撤销后保持暂停。** 球消失后任务不自动恢复，通知栏「停止」仍可用；重新允许悬浮窗并回到前台后球回来，才能恢复。这是接受的边界，不在任务页加恢复按钮，也不在权限撤销时自动恢复。
- **设备依赖顺序。** PR15 依赖 PR4 到 PR14 的代码；这些现在只有 Tech Plan。实现顺序必须是 PR4 → … → PR14 → PR15；PR14 落地前 PR15 只能写不依赖 `TaskEngine`、`FixedTasks` 的视图和纯函数测试，不能编译完整功能。
- **仪器测试会卸载应用。** `am instrument` 的测试进程结束后包可能被卸载，重装后 uid 可能变化；按当时 uid 在 Magisk 重新授权，并重新给 `SYSTEM_ALERT_WINDOW`。允许和拒绝用例按「仪器测试」一节分开跑，跑完恢复 appops 原值；拒绝用例可能杀进程，杀进程时 instrumentation 中断不记成失败。
