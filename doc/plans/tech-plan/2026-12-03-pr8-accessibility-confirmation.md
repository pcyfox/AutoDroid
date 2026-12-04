# AutoDroid 无障碍三项确认 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 8 — 无障碍三项确认」，以及正文的「进程与线程」「模块」「总体结构」「首次使用检查」「屏幕模型」「数据存放、保留与删除」「API / 接口」；Key Decisions 3、4、21；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 到 PR3 已经在 `com.autodroid.assistant` 里落地：进程内唯一的 `RootShell`、`DeviceProbe` 的 root 与 SELinux 检查、六字段本机日志、`StopController` 的停止标志和删除本机数据。PR4 到 PR7 目前只有 Tech Plan，代码还没进仓库；PR8 按 PR7 之后的顺序实现，只消费 PR7 的任务页和 `TaskEngine` 边界，不修改它们的状态机和停止原因。

当前代码里没有无障碍服务：`AndroidManifest.xml` 只有三个 Activity，没有 `<service>`、没有权限；主界面只显示 root 和 SELinux 两行；`ui/StatusTexts.kt` 只把 `DeviceStatus` 映射成这两行；`data/LocalData.kt` 只有 `logs`、`secrets`、`skills` 三个目录，`LocalDataEraser` 只删这三处；`task/StopReason.kt` 只有 `UserStop`。

2026-12-02 在这台手机上核对到的事实（架构「首次使用检查」「待验证」已记录）：

- Pixel 8（shiba），系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`。
- Scene 的无障碍包是 `com.omarea.vtools`，当前已启用。
- 三项预验证都通过：两个无障碍服务同时绑定，Scene 没有掉线；读到 `bitpit.launcher` 的 30 个节点；`ACTION_SET_TEXT` 写入了本应用的标准 `EditText` 和系统设置搜索框。
- 这次预验证没有落盘。PR8 仍要按三项确认在本机记录完整结果，写入 `files/a11y/confirmation.json`。

PR8 是第二档开始前的门槛，不是安装后的静默探测。它只回答三件事：与 Scene 共存、读得到解锁后 launcher 的节点、能向标准 `EditText` 写入中文。三项通过后中文输入走无障碍 `ACTION_SET_TEXT`，点击仍然走 root 的 bounds 中心；三项没通过时中文输入不可用，点击不变。无障碍快照、`type_text` 的目标解析、云端循环和模型都不在这一 PR。

## 核心目标

1. 新增一个只做 `ACTION_SET_TEXT` 的无障碍服务：系统设置里可见，描述写明读取可见控件和写入文字，不写点击；服务不生成任务的 `Observation`，不点击、不截图、不按键。由用户在确认页触发三项确认，结果带构建号写入 `files/a11y/confirmation.json`，字段是构建号、三项布尔值和确认时间。
2. 主界面检查清单增加「无障碍确认」行：文件缺失、损坏或构建号不符显示「未确认」，构建号相符但任一项为假显示「确认失败」，三项全真显示「已确认」；PR8 只提供 `A11yConfirmationState`，云端入口由 PR14 画、PR13 提供 `CloudEntry` 判定；确认失败时用固定说法说明中文输入不可用。删除本机数据同时删除这个文件。全程不访问网络，不向 DeepSeek 发任何请求。

## 核心设计

### 范围与边界

| 本 PR 做 | 本 PR 不做 |
| --- | --- |
| 无障碍服务声明、配置、连接状态和最小写入接口 | 无障碍快照、`getWindows()`、`flagIncludeNotImportantViews`、`flagRetrieveInteractiveWindows` |
| 三项确认：Scene 共存、launcher 节点、中文 `ACTION_SET_TEXT` | `type_text` 的目标映射、`editable` 编号校验、`InputChannelUnavailable` 的生产 |
| `files/a11y/confirmation.json` 的读写、构建号规则、删除 | `Observation`、`ScreenNode`、`ObservationStore`、dump 的任何改动 |
| 主界面「无障碍确认」行、固定文案、`A11yConfirmationState` 门槛 | 云端入口本身、DeepSeek 客户端、API 密钥、请求预算 |
| 服务的系统设置可见性和描述 | 点击、手势、滚动、按键、通知栏停止、前台服务、悬浮球 |
| 三项确认的设备记录 | 关闭、启用或配置 Scene，切换默认输入法，读取 Scene 的节点 |

服务只属于执行通道里的文字写入，不是第二个观察来源。确认过程中的几次节点读取只用于回答三项，读完即丢，不进入任务状态、不写日志、不上传。前两档的观察来源仍然只有 dump；PR8 不改变这条路径。`TaskState` 和 `StopReason` 都不改；确认失败只是检查清单状态，不是任务停止原因，`InputChannelUnavailable` 仍由 PR10 在 `type_text` 运行时生产。

### 包与文件

| 文件 | 内容 | 职责 |
| --- | --- | --- |
| `exec/TextInputService.kt` | `TextInputService` | 系统绑定的无障碍服务；只持有连接和当前窗口入口 |
| `exec/TextInput.kt` | `AccessibilityTextInput`、`ServiceAccessibilityTextInput` | 给确认和 PR10 用的最小写入接口 |
| `probe/A11yConfirmation.kt` | `A11yConfirmation`、`A11yConfirmationState`、解析和编码 | 确认文件的数据、纯状态判定 |
| `probe/A11yConfirmationStore.kt` | `A11yConfirmationStore` | 文件读写、`StateFlow`、原子覆盖 |
| `probe/A11yConfirmationRunner.kt` | `A11yConfirmationRunner`、`ConfirmationChecks`、`A11yRunResult`、`StartResult` | 单次确认的顺序、运行结果、运行期间拒绝第二次开始、保存 |
| `probe/AndroidConfirmationChecks.kt` | `AndroidConfirmationChecks` | 三项确认在设备上的实际操作 |
| `data/LocalData.kt` | 加 `A11Y_DIR`、`CONFIRMATION_FILE` | 固定路径 |
| `data/LocalDataEraser.kt` | 删除 `files/a11y` | 删除本机数据 |
| `AutoDroidApp.kt` | 创建 store、checks、runner，启动 `refresh()` | 进程级所有权 |
| `ui/MainActivity.kt`、`ui/StatusTexts.kt` | 检查清单行和按钮 | 状态展示 |
| `ui/SettingsActivity.kt` | 删除成功后刷新无障碍状态 | 删除本机数据 |
| `ui/A11yConfirmationActivity.kt` | 确认页 | 三项结果、写入目标、触发 |
| `res/xml/accessibility_service_config.xml`、`AndroidManifest.xml` | 服务配置和声明 | 系统绑定 |
| `res/layout/activity_main.xml`、`activity_a11y_confirmation.xml`、`res/values/strings.xml` | 布局和文案 | 界面 |

`probe` 按架构的模块表负责检查清单和无障碍确认；`exec` 按模块表负责 `ACTION_SET_TEXT`。不新建 `a11y` 包。

### 服务声明与配置

在 `AndroidManifest.xml` 的 `<application>` 里加一个服务，不申请 `<uses-permission>`：

```xml
<service
    android:name=".exec.TextInputService"
    android:exported="true"
    android:label="@string/a11y_service_label"
    android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
    <intent-filter>
        <action android:name="android.accessibilityservice.AccessibilityService" />
    </intent-filter>
    <meta-data
        android:name="android.accessibilityservice"
        android:resource="@xml/accessibility_service_config" />
</service>
```

`res/xml/accessibility_service_config.xml`：

```xml
<accessibility-service xmlns:android="http://schemas.android.com/apk/res/android"
    android:accessibilityEventTypes="typeWindowStateChanged"
    android:accessibilityFeedbackType="feedbackGeneric"
    android:accessibilityFlags="flagReportViewIds"
    android:canRetrieveWindowContent="true"
    android:description="@string/a11y_service_description" />
```

- `android:exported="true"` 是系统绑定所必需的；`BIND_ACCESSIBILITY_SERVICE` 是签名级权限，只有系统持有。应用不申请普通权限，也不需要 `INTERNET`。架构说的「权限包括无障碍」在这里落在服务声明上，不是 `<uses-permission>`。
- `canRetrieveWindowContent="true"` 是读目标节点和确认节点所必需的。没有它，第 2、3 项和 PR10 都无法工作。
- `flagReportViewIds` 是按 view id 找节点所必需的（`findAccessibilityNodeInfosByViewId`）；第 3 项和 PR10 都用它。它不是快照标志。
- 不声明 `flagIncludeNotImportantViews`、`flagRetrieveInteractiveWindows`，不声明 `canPerformGestures`、`canRequestFilterKeyEvents`、`canRequestTouchExplorationMode`。前两个属于 PR9 的快照路径，后三个会引入点击、按键过滤或触摸探索，都不在本 PR。
- `typeWindowStateChanged` 只是服务配置需要的单一事件类型；`onAccessibilityEvent` 体为空，不读事件、不保存节点、不做观察。`onInterrupt` 也为空。
- `onServiceConnected` 只把服务实例放进进程内的 `@Volatile` 引用；`onUnbind` 和 `onDestroy` 清掉引用。不建 shell、不读写文件、不发网络。
- 服务描述只写读取和写入：「读取屏幕上的可见控件，向标准输入框写入文字。」不写点击。标签是「AutoDroid 文字输入」。

服务不放在第二进程，不设 `android:process`，也不加前台服务类型。它和 Activity、任务引擎在 `com.autodroid.assistant` 一个进程里，符合「进程与线程」的约束。

### 最小写入接口

`exec/TextInput.kt` 只暴露三件事：

```kotlin
interface AccessibilityTextInput {
    fun isConnected(): Boolean
    fun rootInActiveWindow(): AccessibilityNodeInfo?
    fun setText(node: AccessibilityNodeInfo, text: String): Boolean
}
```

- `ServiceAccessibilityTextInput` 从 `TextInputService` 的进程内引用取当前服务；引用为空时 `isConnected()` 为假、根节点为 null、写入返回 false。
- `setText` 只做 `ACTION_SET_TEXT`，参数是 `AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE`；不调用 `ACTION_FOCUS`、`ACTION_CLICK`、`ACTION_PASTE`，不按焦点猜节点，不走 `input text`。
- 节点只在调用线程上立即使用，不缓存、不跨调用保存。接口约定只在主线程调用；确认的 runner 在 `appScope` 的主线程上调用，PR10 的执行器也要把「找节点 + 写入」放在主线程段里。
- 这个接口是 PR10 的全部依赖：PR10 自己按 resource-id、bounds 和 text 找回可编辑节点，判断 `editable`，然后调用 `setText`；通道类失败由 PR10 映射成 `InputChannelUnavailable`，`TargetNotEditable`、`EmptyBounds`、`TextWriteMismatch` 等由 PR10 按自己的表映射。PR8 不实现这些细分，也不把目标选择写进接口。

`TextInputService` 的 `onAccessibilityEvent` 为空，是因为 PR8 不需要事件；确认的读取由 `AndroidConfirmationChecks` 主动调用 `rootInActiveWindow()`，不经过事件回调。这样服务没有观察回调，也没有点击回调。

### 三项确认

三项只在用户按下确认页的「开始确认」时运行一次，不在安装、启动或服务启用时自动跑。顺序固定为：第 1 项（开始）→ 第 3 项 → 第 2 项 → 第 1 项（结束）。第 3 项要在本应用前台做，第 2 项要离开本应用，所以第 3 项排在第 2 项之前。

| 项 | 操作 | 通过 | 不通过 |
| --- | --- | --- | --- |
| 1. 与 Scene 同时启用 | 读 `AccessibilityManager.getEnabledAccessibilityServiceList(FEEDBACK_ALL_MASK)`，开始和结束各一次；同时看 `AccessibilityTextInput.isConnected()` | 两次都看到包名 `com.omarea.vtools` 的服务、本服务在同一列表里，且本服务已连接 | Scene 不在列表、本服务不在列表、任一次读取时本服务未连接 |
| 2. 读取解锁后 launcher 的可见节点 | 启动 HOME；每 200 毫秒读一次 `rootInActiveWindow()`，最多 5 秒，取 `packageName` 非空、不是本应用、不是 `com.android.systemui` 的活动窗口包名；遍历根节点 | 活动窗口包名符合上述条件；可见节点至少 2 个；至少一个非根可见节点的 `text` 或 `contentDescription` 非空 | 5 秒内没等到、活动窗口仍是本应用或 `com.android.systemui`、没有可读的可见节点 |
| 3. 向标准 `EditText` 写入中文 | 确认页先清空自己的 `EditText`；确认活动窗口是本应用后，按 `getResourceName(R.id.a11y_test_input)` 找回节点，要求类名 `android.widget.EditText`、`editable=true`、`visibleToUser=true`；`ACTION_SET_TEXT` 写入固定中文串「中文输入确认」；重新取根节点读回 | `performAction` 返回 true，重新读到的 `text` 逐字等于「中文输入确认」 | 活动窗口不是本应用、找不到节点、节点不可编辑或不可见、`performAction` 返回 false、读回不一致 |

#### 第 1 项：共存

- 只读已启用服务列表，不绑定、不配置、不启用、不关闭 Scene，也不读 Scene 的节点。Scene 的包名来自架构，服务类名不写死；只要该包名下有一个服务在列表里就算。
- 应用没有公开 API 读「Scene 是否仍处于绑定状态」。产品侧可行的判据是：Scene 的服务仍在已启用列表里，本服务同时连接，并且本服务在第 2、3 项里确实能读能写。预验证的「Scene 没有掉线」来自系统侧观察；本 Plan 不为此调用 shell 或 `dumpsys`，这样就不需要控制 Scene。
- 如果第 1 项开始时 Scene 就不在列表里，这一项记假；第 2、3 项仍继续做，结果文件里三项都记录，界面显示「确认失败」。不把「Scene 没启用」误报成「本服务不能用」。

#### 第 2 项：launcher 节点

- 桌面包不预取。启动 HOME 后轮询 `rootInActiveWindow()`，把 `packageName` 非空、不是本应用、不是 `com.android.systemui` 的活动窗口当作桌面；这台设备的预期值是 `bitpit.launcher`，只作为设备检查的记录值，不写进判据。取不到就记假，不猜包名、不用 `RoleManager.getRoleHolders`、不反射、不加 `MANAGE_ROLE_HOLDERS`、不加 `<queries>`、不扫已安装应用。
- 用 `Intent(ACTION_MAIN).addCategory(CATEGORY_HOME).addFlags(FLAG_ACTIVITY_NEW_TASK)` 启动 HOME。这是确认流程的一部分，不是点击、不是 shell；确认页会说明接下来会回到桌面。等 `rootInActiveWindow()` 的 `packageName` 满足上述条件后再读树。
- 读树只数 `isVisibleToUser` 的节点，并看非根节点的 `text` / `contentDescription` 是否非空。预验证读到 30 个节点；30 只作为预期量级，不作为门槛，门槛是「至少 2 个可见节点且至少一个可读」。锁屏时活动窗口是 `com.android.systemui`，自然不通过。
- 读到的节点文字不写文件、不写日志、不带回仓库；只留下布尔结果和节点计数用于本机核对。

#### 第 3 项：中文写入

- 目标就是确认页自己的标准 `EditText`（`android:id="@+id/a11y_test_input"`），不是系统设置搜索框。预验证同时用过本应用 `EditText` 和系统设置搜索框；本 Plan 选前者，因为它在同一页、可重复、不依赖另一应用的界面路径。目标按 view id 找回，不按焦点猜；`editable=true` 是硬条件。
- 确认页在每次开始前把输入框清空，避免上一次留下的同一串中文造成假通过。清空是页面本地操作，不算确认的一项。
- 写入只调用 `ACTION_SET_TEXT`，固定串是「中文输入确认」。不通过输入法提交，不发送按键，不用 `input text`；检查本身不请求焦点。写入后重新取活动窗口的根节点，再按同一个 view id 找回节点并读 `text`；只有逐字相等才算通过。
- 通过后输入框里会留着这串测试文字，确认页会说明它不会保存；下一次确认开始前会被清空。

### 确认文件

固定路径是 `files/a11y/confirmation.json`。`LocalData` 增加：

```kotlin
const val A11Y_DIR = "a11y"
const val CONFIRMATION_FILE = "confirmation.json"
```

文件内容与架构「数据模型」一致：

```json
{
  "build": "CP3A.261005.005",
  "coexistsWithScene": true,
  "readsLauncherNodes": true,
  "writesChineseText": true,
  "confirmedAt": "2026-12-03T10:00:00+08:00"
}
```

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `build` | 字符串 | 确认时的 `android.os.Build.DISPLAY`；PR6 的设备测试会确认它与 `getprop ro.build.display.id` 相等，PR8 不写成 `BuildConfig.DISPLAY` |
| `coexistsWithScene` | 布尔 | 第 1 项 |
| `readsLauncherNodes` | 布尔 | 第 2 项 |
| `writesChineseText` | 布尔 | 第 3 项 |
| `confirmedAt` | 字符串 | 确认完成时间，ISO-8601 带偏移，秒级，例如 `2026-12-03T10:00:00+08:00` |

读取和状态判定：

| 文件情况 | 判定 | 界面 |
| --- | --- | --- |
| 文件不存在 | `Unconfirmed` | 「未确认」+ 未确认固定说法 |
| 读失败、不是 JSON、缺字段、字段类型不对、`confirmedAt` 解析不了 | `Unconfirmed` | 同上；文件不删、不覆盖 |
| 字段完整，但 `build` 与当前 `android.os.Build.DISPLAY` 不同 | `Unconfirmed` | 同上；文件保留 |
| `build` 相同，三项全为真 | `Confirmed` | 「已确认」 |
| `build` 相同，任一项为假 | `Failed` | 「确认失败」+ 失败固定说法 |

- 构建号比较在布尔值之前：构建号不符时，即使文件里三项都是真，也按未确认处理。
- `confirmedAt` 只记录时间，不设过期时间；构建号不变就一直有效。没有「几天后自动过期」的规则。
- 解析只认这五个键；多出来的键忽略，不写回。缺一个键或类型不对就算整份无效，不尝试补默认值。

写入规则：

- 只有确认页的「开始确认」会触发写入。应用启动、服务启用、构建号变化都不会自动跑确认或自动改文件。
- 一次完整运行结束后，`A11yConfirmationStore.save` 用 `build`、三项布尔和当前时间生成整份记录，先写同目录的 `confirmation.json.tmp`，再用 `Files.move` 的 `ATOMIC_MOVE` 替换；文件系统不支持原子移动时退回 `REPLACE_EXISTING`。目录不存在时先建。
- 重新确认会整份覆盖，包括把原来的 `Confirmed` 覆盖成 `Failed`，并换新的 `confirmedAt`。不追加历史，不保留旧记录。
- 服务在开始前未连接时，不写文件，状态不变；确认页显示固定提示。
- 三项中的某一项失败，或服务在中途断开，仍写完整的三项布尔和新的时间；失败项为假，状态变成 `Failed`。
- 写入失败时删掉 `confirmation.json.tmp`，旧文件保持原样，`state` 不更新，确认页显示「确认结果没能保存。」；不把内存里的通过结果当成已保存。
- 进程在运行中被杀时没有完整结果，不写文件；旧文件保持原样，下次打开按旧文件显示。
- 删除本机数据删除 `files/a11y` 整个目录，和 `secrets`、`skills`、`logs` 一样按「先删目录里的内容，再删目录」处理；目录本来不存在也算成功。`confirm_delete_data` 的文案改成同时列出无障碍确认结果。
- `confirmation.json` 和其他应用私有文件一样受 D2D 规则覆盖：PR1 固定 `android:allowBackup="false"` 关闭云备份，Android 12+ 的设备迁移由清单的 `android:dataExtractionRules="@xml/data_extraction_rules"`（`res/xml/data_extraction_rules.xml`）的 `<device-transfer>` 排除应用私有文件域；本 PR 不新增备份配置，删除本机数据只删应用私有文件，不依赖备份开关。

确认结果不写操作日志。操作日志的六字段是任务和工具的白名单，确认不是任务；结果只在 `confirmation.json` 和界面里。

### 检查清单与云端门槛

`A11yConfirmationState` 只有三个值，和文件的三种可判定结果一一对应：

| 状态 | 行值 | 说明文字 | 云端入口含义 |
| --- | --- | --- | --- |
| `Unconfirmed` | 「未确认」 | 「root 可用。无障碍还没确认，中文输入不可用。设备通路和本地说法仍可用。」 | 无障碍条件不满足 |
| `Failed` | 「确认失败」 | 「无障碍确认没通过。中文输入不可用，点击继续走 root 的 bounds 中心。」 | 无障碍条件不满足 |
| `Confirmed` | 「已确认」 | 无 | 无障碍条件已满足；密钥和通知栏停止由 PR13 的 `CloudEntry` 另判，PR14 才决定是否画入口 |

- 两条说明文字逐字使用架构「首次使用检查」里的固定说法，不改写、不合并成「部分异常」。
- 说明文字只在 root 状态是 `Available` 时显示。root 不可用或 SELinux 不是 Enforcing 时，root / SELinux 的说明已经说明助手不可用；再显示「root 可用」的句子会自相矛盾，所以无障碍说明留空。行值仍然按文件状态显示。
- 启动时 store 先以 `Unconfirmed` 出现，`refresh()` 在 IO 上读完后更新；文件读取是毫秒级，不新增第四个「检查中」状态。
- 确认运行期间，行值保持上一次的已保存状态，不新增「确认中」这种持久状态；确认页的按钮改成「确认中…」并禁用。运行结束后按保存结果更新。
- 主界面在 SELinux 行和说明文字之后加「无障碍确认」行、说明文字和「确认无障碍」按钮；已确认时按钮文案是「重新确认」。按钮打开 `ui/A11yConfirmationActivity`，不直接打开系统设置。
- 云端入口本 PR 不画。PR8 只提供 `A11yConfirmationStore.state`，不添加占位按钮。云端入口的唯一判定是 PR13 的 `CloudEntry`，界面由 PR14 画：PR14 把 `state == Confirmed` 作为 `cloudEntryBlocker` 的无障碍输入，未确认和失败都不画入口（不是置灰）；密钥和通知栏停止由 PR13 的 `CloudEntry` 判定。入口归属只在 PR13 / PR14 的 Plan 里写，PR8 不声明入口由谁添加，也不新增 `CloudEntry` 或任务页按钮。
- PR8 不改 `TaskEngine`。PR7 在未命中本地说法时仍按 `ApiKeyMissing` 停止，因为密钥到 PR11 才存在；PR11 只提供 `ApiKeyStore.state`，PR13 的 `CloudEntry` 再把云端条件从「一直为假」换成「密钥已保存、`a11y.state == Confirmed` 且通知栏停止可用」。密钥未保存时任务仍可按 `ApiKeyMissing` 停止；无障碍未确认或通知栏停止不可用时，PR13 的 `start` 不分配任务、不写终态、不上传句子，PR14 不画入口。本 PR 只保证这个条件里的无障碍那一半有唯一、可测试的来源。
- 确认页和检查清单只读本机文件，不发网络请求。`DeviceProbe` 不新增检查项，也不为无障碍确认调用 shell。

### 界面

`A11yConfirmationActivity`（`exported=false`）从上到下：

1. 标题「无障碍确认」。
2. 说明：「确认会读取一次桌面节点，并向本页输入框写入一段中文。不会点击、截图或上传。」
3. 一个标准 `EditText`，`android:id="@+id/a11y_test_input"`，单行，`inputType="text"`；旁边注明「第 3 项会写入这个输入框；这里的内容不会保存。」
4. 三行结果：与 Scene 同时启用、读取桌面节点、写入中文；值分别是「未检查」「通过」「没通过」。Activity 同时订阅 `store.state` 和 `store.confirmation`；`state` 不是 `Confirmed` / `Failed` 时三行都显示「未检查」，没有文件、文件损坏或构建号不符时同样如此，因为旧结果不属于当前构建。一次运行结束后显示 `lastRun` 的三项结果、`launcherPackage` 和 `visibleNodeCount`（这两个值不落盘），即使保存失败也显示，同时在状态文字里说明没有保存。
5. 「开始确认」按钮；运行中改成「确认中…」并禁用。点击时先在主线程禁用按钮并清空输入框，再调用 `runner.start()`；返回 `ServiceNotConnected` 或 `AlreadyRunning` 时恢复按钮，返回 `Started` 时保持禁用，直到 `running` 变回 false。
6. 状态文字：服务未连接、保存成功、保存失败。
7. 「打开无障碍设置」按钮，打开 `Settings.ACTION_ACCESSIBILITY_SETTINGS`。服务是否启用由用户在系统设置里决定，应用不能替用户打开；这个按钮只是快捷入口。

确认页不自动开始，不自动重试。用户从系统设置启用服务后回到确认页，再按「开始确认」。服务已启用但连接还没建立时，提示「无障碍服务还没有连接。请先在系统设置里启用 AutoDroid 的「AutoDroid 文字输入」。」，不写文件。

`MainActivity` 订阅 `deviceProbe.status` 和 `a11yConfirmationStore.state`，用 `combine` 合成一份 `StatusText`；`ui/StatusTexts.kt` 的纯函数改成接收 `DeviceStatus`、`A11yConfirmationState` 和包名，返回 root、SELinux、无障碍三行，以及 root / SELinux 说明和无障碍说明。Activity 只负责设值。

### 线程与生命周期

- 服务的 `onServiceConnected`、`onUnbind`、`onDestroy`、`onAccessibilityEvent`、`onInterrupt` 都在主线程；回调体只改 `@Volatile` 引用，不做文件 IO、不调用 shell、不发网络、不解析节点树。
- `AccessibilityTextInput` 的节点读取和 `ACTION_SET_TEXT` 在主线程执行。确认 runner 由 `AutoDroidApp.appScope`（`Dispatchers.Main.immediate`）启动，轮询用 `delay`，不阻塞主线程。
- `A11yConfirmationStore.refresh()` 和 `save()` 在 `Dispatchers.IO` 上读写文件；`state` 和 `confirmation` 是 `StateFlow`，主线程只订阅。`newConfirmation` 只做时间和字段组装，不读文件。
- `A11yConfirmationRunner` 由 `Application` 持有，运行期间拒绝第二次开始：正在跑时第二次 `start()` 返回 `AlreadyRunning`，不排队、不重复写。Activity 只触发和订阅，旋转或退到后台不取消这次确认；进程被杀时没有结果，下次打开按旧文件显示。
- 第 2 项启动 HOME 后本应用退到后台，进程在几秒内继续运行并保存结果；没有前台服务、没有通知。用户回到应用后看到结果；不回来时，下次打开主界面从文件读到结果。
- 服务与确认 runner 都不依赖 `ShellRunner`，没有 `uiautomator dump`、`input`、`settings`、`am`、`dumpsys` 或任何 root 调用。

## 关键实现

1. 新建 `exec/TextInputService.kt`：`TextInputService : AccessibilityService`，伴生对象持有 `@Volatile` 实例；`onServiceConnected` 赋值，`onUnbind` / `onDestroy` 清空，`onAccessibilityEvent` / `onInterrupt` 为空；不写 `onCreate` 逻辑。
2. 新建 `exec/TextInput.kt`：`AccessibilityTextInput` 接口和 `ServiceAccessibilityTextInput` 实现；`setText` 只使用 `ACTION_SET_TEXT` 和 `ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE`，调用前确认服务引用不为空。
3. 新建 `res/xml/accessibility_service_config.xml`，按上面的配置写；在 `AndroidManifest.xml` 加 `<service>` 和 `<meta-data>`；`res/values/strings.xml` 加服务标签和描述。
4. 改 `data/LocalData.kt`：加 `A11Y_DIR = "a11y"`、`CONFIRMATION_FILE = "confirmation.json"`。
5. 新建 `probe/A11yConfirmation.kt`：
   - `data class A11yConfirmation(build, coexistsWithScene, readsLauncherNodes, writesChineseText, confirmedAt)`，`allPassed` 是三项的与；
   - `enum class A11yConfirmationState { Unconfirmed, Confirmed, Failed }`；
   - `fun parseConfirmation(text: String?): A11yConfirmation?`：`JSONObject` 解析，五个键齐全、类型正确、`confirmedAt` 能用 `OffsetDateTime.parse` 解析，否则返回 null；
   - `fun confirmationState(text: String?, build: String): A11yConfirmationState`：先解析，再比构建号，再看三项；
   - `fun encodeConfirmation(record: A11yConfirmation): String`：用 `JSONObject` 写五个键，UTF-8。
6. 新建 `probe/A11yConfirmationStore.kt`：
   - 构造参数 `file: File`、`build: String`、`clock: Clock`、`ioDispatcher: CoroutineDispatcher`；
   - `state: StateFlow<A11yConfirmationState>` 初值 `Unconfirmed`，`confirmation: StateFlow<A11yConfirmation?>` 初值 null；`confirmation` 只保存当前构建可用的记录，解析失败、读失败或构建号不符时置 null；
   - `suspend fun refresh()` 在 IO 上读文件，按 `confirmationState` 更新两个流；解析失败、读失败、构建号不符时 `confirmation` 置 null；文件不存在或读失败不创建文件；
   - `fun newConfirmation(...)` 用 `build` 和 `OffsetDateTime.now(clock)` 生成记录，时间截到秒；
   - `suspend fun save(record)` 在 IO 上建目录、写 `confirmation.json.tmp`、原子替换；成功才更新两个流（状态用同一套 `confirmationState` 判定），失败时删临时文件、返回 false 并保留旧文件。
7. 新建 `probe/A11yConfirmationRunner.kt`：
   - `data class LauncherReadResult(val passed: Boolean, val packageName: String?, val visibleNodeCount: Int)`；`interface ConfirmationChecks { fun isReady(): Boolean; suspend fun coexistsWithScene(): Boolean; suspend fun readsLauncherNodes(): LauncherReadResult; suspend fun writesChineseText(): Boolean }`；四个方法都不向调用方抛异常，失败返回失败结果（布尔方法返回 false，`readsLauncherNodes()` 返回 `passed=false` 的结果），`CancellationException` 除外；
   - `data class A11yRunResult(val confirmation: A11yConfirmation, val saved: Boolean, val launcherPackage: String?, val visibleNodeCount: Int)`；`launcherPackage` 和 `visibleNodeCount` 不落盘；
   - `enum class StartResult { Started, AlreadyRunning, ServiceNotConnected }`；
   - `class A11yConfirmationRunner(checks, store, scope)`：`running` 和 `lastRun` 两个 `StateFlow`；`fun start(): StartResult` 先查 `checks.isReady()`，再用只成功一次的标志启动 `scope.launch { running.value = true; try { lastRun.value = run() } finally { running.value = false } }`；
   - `suspend fun run(): A11yRunResult?`：开始第 1 项，做第 3 项，做第 2 项，再做第 1 项；三项都做完后生成记录、保存，返回记录和保存结果。开始前 `isReady()` 为假时返回 null，不写文件。第 1 项的结果是开始和结束两次的与；第 3、2 项各自一次；`readsLauncherNodes()` 的 `packageName` 和 `visibleNodeCount` 放进 `A11yRunResult`，不写文件。
8. 新建 `probe/AndroidConfirmationChecks.kt`：
   - 构造参数 `context: Context`、`textInput: AccessibilityTextInput`；
   - `isReady()` = `textInput.isConnected()`；
   - 三个检查方法各自捕获异常并返回失败结果（`coexistsWithScene` / `writesChineseText` 为 false，`readsLauncherNodes` 返回 `passed=false` 的 `LauncherReadResult`），`CancellationException` 重新抛出，保证一项出错不会吞掉另外两项的记录；
   - `coexistsWithScene()` 按上面读 `AccessibilityManager`，用 `ComponentName(context, TextInputService::class.java)` 找本服务，用包名 `com.omarea.vtools` 找 Scene，并要求 `textInput.isConnected()`；
   - `readsLauncherNodes()` 启动 HOME，`withTimeoutOrNull(5_000)` 内每 200 毫秒轮询 `rootInActiveWindow()`，取 `packageName` 非空、不是本应用、不是 `com.android.systemui` 的活动窗口，再遍历可见节点；返回 `LauncherReadResult`（包名、可见节点数、是否通过）；
   - `writesChineseText()` 先确认活动窗口包名是本应用，再按 `context.resources.getResourceName(R.id.a11y_test_input)` 找节点，检查 `class`、`editable`、`visible`，调用 `textInput.setText(node, "中文输入确认")`，再重新取根节点读回。
9. 改 `AutoDroidApp.kt`：在 `onCreate` 里建 `a11yConfirmationStore` 和 `a11yConfirmationRunner`；`appScope.launch { a11yConfirmationStore.refresh() }` 与 `prune()`、`deviceProbe.check()` 并发启动。字段用 `lateinit`，和 PR3 的风格一致。
10. 改 `ui/StatusTexts.kt` 和 `ui/MainActivity.kt`：`StatusText` 增加 `a11y` 和 `a11yDescription`，`statusTexts` 增加 `a11y` 参数；主界面加无障碍行、说明和按钮；订阅两个状态流。`res/layout/activity_main.xml` 加对应控件，`res/values/strings.xml` 加行标签、三个值、两条固定说法和按钮文案。
11. 新建 `ui/A11yConfirmationActivity.kt`、`res/layout/activity_a11y_confirmation.xml`：目标 `EditText`、三行结果、开始按钮、设置按钮、状态文字；`onCreate` 清空输入框，按 `store.state` 和 `store.confirmation` 填初始结果（非 `Confirmed` / `Failed` 三行「未检查」）；观察 `runner.running`、`runner.lastRun`、`store.state` 和 `store.confirmation`；显示 `lastRun.launcherPackage` 和 `lastRun.visibleNodeCount`；`onDestroy` 取消页面订阅，不取消 runner。
12. 改 `data/LocalDataEraser.kt`：在删除 `secrets`、`skills`、`logs` 之后删除 `files/a11y`；`confirm_delete_data` 文案加上无障碍确认结果。改 `ui/SettingsActivity.kt` 的删除动作：`eraseAll()` 返回后调用 `app.a11yConfirmationStore.refresh()`，再显示删除成功或失败；这样删掉文件后主界面的行会回到「未确认」。
13. 在 `AndroidManifest.xml` 加 `A11yConfirmationActivity`，`exported=false`。
14. 加测试，按「核心验证」的表逐条实现。

文件结构：

```text
app/src/main/java/com/autodroid/assistant/
├── AutoDroidApp.kt                 （修改）
├── exec/
│   ├── TextInput.kt
│   └── TextInputService.kt
├── probe/
│   ├── A11yConfirmation.kt
│   ├── A11yConfirmationRunner.kt
│   ├── A11yConfirmationStore.kt
│   └── AndroidConfirmationChecks.kt
├── data/
│   ├── LocalData.kt                （修改）
│   └── LocalDataEraser.kt          （修改）
└── ui/
    ├── A11yConfirmationActivity.kt
    ├── MainActivity.kt             （修改）
    ├── SettingsActivity.kt         （修改：删除后刷新）
    └── StatusTexts.kt              （修改）
```

测试文件：

```text
app/src/test/java/com/autodroid/assistant/
├── probe/A11yConfirmationTest.kt
├── probe/A11yConfirmationRunnerTest.kt
├── probe/A11yConfirmationStoreTest.kt
├── ui/StatusTextsTest.kt            （修改）
└── data/LocalDataEraserTest.kt      （修改）

app/src/androidTest/java/com/autodroid/assistant/
└── exec/TextInputServiceConfigTest.kt
```

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`；设备已解锁。
- Scene（`com.omarea.vtools`）已启用；应用已安装。无障碍服务需要用户在系统设置里手动启用；Android 13 以后用 adb 安装的应用可能还要在应用信息里「允许受限设置」，这是系统行为，应用不绕过。`connectedDebugAndroidTest` 结束会卸载应用，重装后要重新在系统设置里启用服务，并确认 `settings get secure enabled_accessibility_services` 含 `com.autodroid.assistant/.exec.TextInputService`、`settings get secure accessibility_enabled` 为 1。
- PR6 的设备测试会确认 `android.os.Build.DISPLAY` 与 `getprop ro.build.display.id` 相等；PR8 用 `android.os.Build.DISPLAY`，不写成 `BuildConfig.DISPLAY`。
- PR7 已实现，任务页和 `TaskEngine` 可用；PR8 只新增确认，不改任务引擎。
- JDK 17、SDK Platform 37.0、Gradle wrapper 9.3.1、AGP 9.1.1；debug APK，`run-as` 可读应用私有目录。

### 单元测试与设备测试

| 测试 | 覆盖 | 预期 |
| --- | --- | --- |
| `A11yConfirmationTest` 文件解析 | 缺失、空串、坏 JSON、缺 `build`、缺三项布尔、布尔写成字符串、缺 `confirmedAt`、`confirmedAt` 不可解析、多一个无关键 | 前八种是 `Unconfirmed`；多键时仍按五个键解析 |
| `A11yConfirmationTest` 构建号 | 文件构建号与当前相同 / 不同；三项全真 | 相同且全真为 `Confirmed`；不同为 `Unconfirmed` |
| `A11yConfirmationTest` 八种组合 | 三项布尔的所有真/假组合 | 只有全真为 `Confirmed`；其余七种为 `Failed` |
| `A11yConfirmationTest` 编码 | 编码后再解析 | 五个字段一致，键集合正好是 `build`、`coexistsWithScene`、`readsLauncherNodes`、`writesChineseText`、`confirmedAt` |
| `A11yConfirmationStoreTest` | 缺失文件、正常读写、构建号不符、读失败、重新保存覆盖旧记录、写入失败、写入后无临时文件 | 缺失为 `Unconfirmed` 且不建目录；正常保存后 `state` 和 `confirmation` 更新；构建号不符或读失败时 `state` 为 `Unconfirmed` 且 `confirmation` 为 null；覆盖后 `confirmedAt` 更新、旧值不保留；写入失败返回 false、旧文件不变；临时文件不残留 |
| `A11yConfirmationRunnerTest` 八种组合 | 假 `ConfirmationChecks` 分别返回三项真/假的所有组合，第 1 项开始和结束返回同一个值 | `state` 和文件三项与组合一致；只有全真 `Confirmed`；每次恰好写一份文件 |
| `A11yConfirmationRunnerTest` 未就绪 | `isReady()` 为假 | `start()` 返回 `ServiceNotConnected`；`run()` 返回 null，不创建文件，`state` 不变 |
| `A11yConfirmationRunnerTest` 中途断开 | 第 1 项开始为真、结束为假；第 2、3 项为真 | 第 1 项记假，文件写 `Failed`，三项都记录 |
| `A11yConfirmationRunnerTest` 保存失败 | store 的路径不可写 | 返回 `saved=false`，`state` 保持旧值，文件不变 |
| `A11yConfirmationRunnerTest` 重复开始 | 运行中再次 `start()` | 第二次返回 `AlreadyRunning`，只跑一次，只写一份文件 |
| `A11yConfirmationRunnerTest` `running` 复位 | `run()` 因服务断开返回 null，或保存失败 | `start()` 后 `running` 从 true 回到 false，第二次 `start()` 可以再次进入；`launcherPackage` 和 `visibleNodeCount` 从 `readsLauncherNodes()` 的结果进入 `lastRun`，不写文件 |
| `StatusTextsTest` | 三个 `A11yConfirmationState` × root 的 `Available` / `Checking` / `NoRoot` / `SelinuxNotEnforcing` | 行值按表；无障碍说明只在 root `Available` 且未确认/失败时出现；两条固定说法逐字一致 |
| `LocalDataEraserTest` | 放入 `files/a11y/confirmation.json`、`files/other.txt` 等 | 删除后 `files/a11y` 不存在，`other.txt` 保留；某一步失败时继续删其余目标 |
| `TextInputServiceConfigTest`（设备） | 用 `AccessibilityManager.getInstalledAccessibilityServiceList()` 找本服务 | 服务已声明；`capabilities` 有 `CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT`，没有 `CAPABILITY_CAN_PERFORM_GESTURES`；`flags` 有 `FLAG_REPORT_VIEW_IDS`，没有 `FLAG_INCLUDE_NOT_IMPORTANT_VIEWS`、`FLAG_RETRIEVE_INTERACTIVE_WINDOWS`；`eventTypes` 只有 `TYPE_WINDOW_STATE_CHANGED` |

### 构建与清单检查

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 构建与 JVM 测试 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` | `BUILD SUCCESSFUL`；JVM 测试全部通过；只出现已有的 D8 API 37 警告 |
| 运行时依赖 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | 仍只有 libsu、协程及其传递依赖；没有 `INTERNET`、网络客户端、AppCompat、Compose |
| 清单 | `apkanalyzer manifest print`、`aapt2 dump permissions` | 新增一个 service：`exported=true`、`BIND_ACCESSIBILITY_SERVICE`、intent-filter、meta-data；新增 `A11yConfirmationActivity`，`exported=false`；没有 `<uses-permission>`、receiver、provider、前台服务；`allowBackup=false`；没有 `<queries>` |
| 服务配置 | `aapt2 dump xmltree --file res/xml/accessibility_service_config.xml app-debug.apk` | `canRetrieveWindowContent=true`；`accessibilityFlags` 只有 `flagReportViewIds`；没有 `flagIncludeNotImportantViews`、`flagRetrieveInteractiveWindows`、`canPerformGestures`、按键过滤 |
| 服务代码审查 | 读 `exec/TextInputService.kt`、`exec/TextInput.kt` | `onAccessibilityEvent` 为空；没有 `ACTION_CLICK`、`performGlobalAction`、`getWindows`、`onKeyEvent`、`TYPE_` 事件读取、`Observation`、`ScreenNode`、`ShellRunner` |
| 无网络 | 清单权限为空；代码里没有 `DeepSeek`、HTTP、`INTERNET` | 确认和检查清单都不发请求 |

### 设备运行

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 未确认 | 全新安装，不点确认，打开主界面 | 「无障碍确认」行是「未确认」，显示未确认固定说法；没有崩溃；PR8 不验证云端入口，入口由 PR14 的设备检查覆盖 |
| 服务已启用 | `settings get secure enabled_accessibility_services`、`settings get secure accessibility_enabled`、`dumpsys accessibility` | 含 `com.autodroid.assistant/.exec.TextInputService`；`accessibility_enabled=1`；`dumpsys accessibility` 显示服务已绑定 |
| 服务可见 | 打开系统设置的无障碍列表 | 出现「AutoDroid 文字输入」，描述只写读取可见控件和写入文字，不写点击 |
| 三项确认 | 在确认页按「开始确认」，等它回到桌面读完再回到应用 | 三项都显示「通过」；`files/a11y/confirmation.json` 的 `build` 是当前构建号，三项都是 true，`confirmedAt` 是带偏移的秒级时间；主界面变成「已确认」 |
| 记录三项结果 | 从设备记录第 1 项是否通过、第 2 项的活动窗口包名和可见节点数、第 3 项是否写入成功 | 只记录布尔、`launcherPackage`（预期是 `bitpit.launcher`）和 `visibleNodeCount`；不拷节点文字、XML 或截图进仓库 |
| 重新确认 | 再按一次「重新确认」 | 文件被整份覆盖，`confirmedAt` 更新，只有一份记录，不追加旧结果 |
| 失败状态 | 用 `run-as` 把文件改成构建号相同、`readsLauncherNodes=false`，force-stop 后重开 | 行是「确认失败」，显示失败固定说法；中文输入仍不可用；PR8 不验证云端入口 |
| 坏文件 | 用 `run-as` 把 `confirmation.json` 写成坏 JSON，force-stop 后打开确认页 | 主界面「未确认」；确认页三行都是「未检查」，不显示旧结果；文件不被删除或覆盖 |
| 删除数据 | 先放一个 `files/other.txt`，设置 → 删除本机数据 → 确认 | `files/a11y` 不存在，行回到「未确认」；`files/other.txt` 仍在 |
| 服务未启用 | 在系统设置里停用 AutoDroid 无障碍，再进确认页按开始 | 显示服务未连接提示，不写文件；应用不崩溃 |
| 回归 | 主界面的 root / SELinux、设置页、日志页 | 仍按 PR2 / PR3 工作；没有新权限或新崩溃 |

### 命令

```bash
./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath

# 设备测试会卸载应用；重装后按当时 uid 在 Magisk 重新授权，并重新在系统设置启用无障碍服务
./gradlew :app:connectedDebugAndroidTest

adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <pixel-serial> shell settings get secure enabled_accessibility_services
adb -s <pixel-serial> shell settings get secure accessibility_enabled
adb -s <pixel-serial> shell dumpsys accessibility | grep -i -A2 autodroid
adb -s <pixel-serial> shell am force-stop com.autodroid.assistant
adb -s <pixel-serial> shell am start -W -n com.autodroid.assistant/.ui.MainActivity

adb -s <pixel-serial> shell run-as com.autodroid.assistant cat files/a11y/confirmation.json
adb -s <pixel-serial> shell run-as com.autodroid.assistant ls -R files
```

确认文件的结构可以用下面的脚本核对；脚本只检查键和类型，不打印节点文字：

```bash
adb -s <pixel-serial> shell run-as com.autodroid.assistant cat files/a11y/confirmation.json > /tmp/confirmation.json
python3 - <<'PY'
import json
from datetime import datetime

allowed = {"build", "coexistsWithScene", "readsLauncherNodes", "writesChineseText", "confirmedAt"}
record = json.load(open("/tmp/confirmation.json", encoding="utf-8"))
assert set(record) == allowed, record
assert isinstance(record["build"], str)
for key in ("coexistsWithScene", "readsLauncherNodes", "writesChineseText"):
    assert isinstance(record[key], bool), record
assert datetime.fromisoformat(record["confirmedAt"]).tzinfo is not None
print("ok")
PY
```

### 失败判定

构建或 JVM 测试失败、运行时多出网络依赖或权限、服务没有声明 `BIND_ACCESSIBILITY_SERVICE` 或没有 `exported=true`、服务配置出现点击/手势/快照标志、`onAccessibilityEvent` 非空或读取节点、确认流程调用 shell / dump / `input` / `settings` 命令 / `am` / `dumpsys`、三项没有完整记录、文件字段缺失或多了写回的字段、构建号不符却显示「已确认」、任一项为假却显示「已确认」、缺失或损坏的文件被显示成「确认失败」、构建号不符或读失败时 `confirmation` 仍非 null、重新确认追加记录或保留旧 `confirmedAt`、保存失败却把状态改成已确认、PR8 自己绘制云端入口或实现 `CloudEntry`、确认失败时没有显示固定说法、`running` 没有在结束后复位、删除本机数据后 `files/a11y` 仍在、Scene 被启用/停用/配置或被读取节点、出现 `Observation` / `ScreenNode` / `type_text` 映射 / 无障碍快照 / 通知栏停止 / 模型代码、PR2 / PR3 回归，任一条出现，PR8 都不算完成。

## 风险与决策

- **Scene 是否仍绑定的判据是近似的。** 应用只能读「已启用服务列表」，读不到 Scene 内部是否仍绑定。当前判据已定：Scene 在已启用服务列表、本服务仍连接、第 2 和第 3 项可用，就算通过。要看绑定状态需要另加一条已验证的只读命令，会扩大 shell 范围，本 Plan 不做，也不调用 `dumpsys` 或 root。
- **桌面包靠活动窗口识别，不靠 `RoleManager`。** `RoleManager.getRoleHolders` 不是公开 SDK API，普通应用不能编译或调用，`isRoleHeld` 只回答本应用是否持有，不能替代。本 Plan 启动 HOME 后轮询 `rootInActiveWindow()`，取非本应用、非 `com.android.systemui` 的活动窗口包名；`bitpit.launcher` 只作为这台设备的预期记录值，不写死、不反射、不加 `MANAGE_ROLE_HOLDERS`、不加 `<queries>` 或 `QUERY_ALL_PACKAGES`。如果 5 秒内等不到符合条件的前台包，第 2 项记假，不静默猜包名。
- **第 2 项要把应用退到后台。** 确认页启动 HOME，进程在后台继续跑几秒并写文件；没有前台服务，所以进程被系统杀掉时这次确认没有结果，旧文件保持原样。下一次打开再确认。这是第一档/第二档接受的边界，不为此加通知或前台服务。
- **第 3 项目标是本应用的标准 `EditText`。** 预验证同时用过本应用 `EditText` 和系统设置搜索框；本 Plan 选前者，因为它可重复、不依赖另一个应用的界面。它验证的是标准 `EditText` 的 `ACTION_SET_TEXT`，不承诺 WebView、自定义编辑器或只收按键的输入框。
- **确认文件是云端门槛的唯一来源。** 服务在确认之后被用户停用时，文件仍是「已确认」，行不会自动变成未确认；PR10 的 `type_text` 会在运行时按 `InputChannelUnavailable` 停止。这是「清单读文件」的直接结果，不额外加一个实时服务连接状态到文件门槛里。
- **坏文件和旧构建号文件不自动删。** 它们按未确认处理，文件本身保留；`confirmation` 流在解析失败、读失败或构建号不符时置 null，确认页因此不会再显示旧构建的三项「通过」。只有用户重新确认会覆盖，或者「删除本机数据」会删除。这样不会在用户不知情时丢掉上一次的记录，也不会把旧构建的结果当成当前结果。
- **重新确认会降级。** 用户主动重跑后，如果任一项失败，原来的「已确认」会被覆盖成「确认失败」。这是用户明确要求重新检查的结果，不保留「历史上曾通过」的第二状态。
- **`flagReportViewIds` 是必要的，不是快照。** 第 3 项和 PR10 都按 view id 找节点；没有这个标志，`findAccessibilityNodeInfosByViewId` 可能拿不到 id。`flagIncludeNotImportantViews` 和 `flagRetrieveInteractiveWindows` 仍留给 PR9，不在本 PR 出现。
- **`typeWindowStateChanged` 只用于服务配置。** `onAccessibilityEvent` 为空，不消费事件。如果设备验证发现零事件类型的配置也能正常绑定和读取，可以再去掉这个事件类型；本 Plan 先保留最小的一种，避免服务配置在系统解析时被当成无事件服务。
- **没有 `<uses-permission>` 不违背架构的「无障碍权限」。** Android 的无障碍能力由 `<service android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">` 和用户在系统设置里的启用共同决定，不是普通运行时权限。清单检查以「没有 `uses-permission`、服务声明正确」为准。
- **Android 13 以后用 adb 安装的应用可能受「受限设置」限制。** 首次启用无障碍前，系统可能要求先在应用信息里允许受限设置；这是系统行为，应用不尝试绕过，也不把它写成产品步骤之外的自动操作。设备验证时手动允许。
- **云端入口本 PR 不画。** PR8 只交付 `A11yConfirmationStore.state`，不画入口、不新增 `CloudEntry` 或任务页按钮。云端入口的唯一判定是 PR13 的 `CloudEntry`，界面由 PR14 画：PR14 把 `state == Confirmed` 作为 `cloudEntryBlocker` 的无障碍输入，未确认和失败都不画入口（不是置灰），密钥和通知栏停止也由 PR13 的 `CloudEntry` 判定。这避免了本 PR 放一个永远不可用的占位按钮，也避免了用一个恒真的入口检查来宣布门槛生效。
- **确认不写操作日志。** 日志是任务和工具的六字段白名单，确认没有任务序号，也没有工具名；把确认写成日志行会扩大日志语义。结果文件就是确认的记录。
- **删除确认文案要改。** `confirm_delete_data` 现在只说 API 密钥、本机日志和已验证说法；本 PR 加上无障碍确认结果，否则删除动作会删掉文件但确认框没说。
- **`confirmation.json` 受 D2D 规则覆盖。** 云备份由 PR1 的 `android:allowBackup="false"` 关闭；Android 12+ 的设备迁移由 `android:dataExtractionRules="@xml/data_extraction_rules"`（`res/xml/data_extraction_rules.xml`）的 `<device-transfer>` 排除全部应用私有文件。本 PR 只新增文件，不新增备份配置；删除本机数据只删应用私有文件，不依赖备份开关。

## 执行记录

执行日期：2026-12-03。执行环境：Pixel 8（shiba，`38291FDJH00BSK`），系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`；JDK 17、Gradle wrapper 9.3.1、AGP 9.1.1。验证前 `enabled_accessibility_services` 原值为 `com.omarea.vtools/com.omarea.vtools.AccessibilitySceneMode`，`accessibility_enabled=1`；验证期间用 adb 临时加入 AutoDroid 的服务，结束时写回这两个原值，`dumpsys accessibility` 只剩 Scene。验证过程使用过 uid 10369、10371、10373，均按当时 uid 在 Magisk `policies` 写入 `policy=2`。改动随后提交。

### 实现

- `exec`：`TextInputService` 只保存进程内的服务引用；连接、解绑、销毁都只改引用，事件和中断回调为空。`AccessibilityTextInput` / `ServiceAccessibilityTextInput` 只有连接判断、当前根节点和 `ACTION_SET_TEXT`，节点不缓存。
- 资源与清单：`res/xml/accessibility_service_config.xml` 只声明窗口状态事件、`flagReportViewIds` 和 `canRetrieveWindowContent`；清单新增 `exported=true`、`BIND_ACCESSIBILITY_SERVICE` 的 service、intent-filter 和 meta-data，以及不导出的确认 Activity；没有 `<uses-permission>`、`<queries>`、前台服务或第二进程。
- `probe`：确认记录的数据和纯判定（构建号先于三项布尔）；`A11yConfirmationStore` 在 IO 上读写，保存用同目录临时文件加原子替换，构建号不符、坏文件或读失败时把 `confirmation` 置 null；`A11yConfirmationRunner` 固定按第 1 项开始、第 3 项、第 2 项、第 1 项结束的顺序跑，运行期间拒绝第二次开始，结束时复位；`AndroidConfirmationChecks` 读已启用服务列表、启动 HOME 后轮询活动窗口、按 view id 写入并读回。
- `data`：`LocalData` 增加 `A11Y_DIR`、`CONFIRMATION_FILE`；`LocalDataEraser` 增加第五步删除 `files/a11y`，删除确认文案加入无障碍确认结果。
- 装配与界面：`AutoDroidApp` 创建 store、runner 并启动 `refresh()`；主界面加无障碍行、说明和按钮，按钮在已确认时改为重新确认；确认页显示三行结果、最近一次运行的桌面包名和可见节点数、保存状态，并说明测试文字不会保存；`SettingsActivity` 在删除后刷新 store。
- 测试：JVM 新增 `A11yConfirmationTest`、`A11yConfirmationStoreTest`、`A11yConfirmationRunnerTest`，修改 `StatusTextsTest`、`LocalDataEraserTest`；设备测试新增 `TextInputServiceConfigTest` 和真实跑三项的 `A11yConfirmationDeviceTest`。

### 验证结果

| 检查 | 操作 | 结果 |
| --- | --- | --- |
| 构建与 JVM 测试 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` | `BUILD SUCCESSFUL`；290 条全部通过；只出现已有的 D8 API 37 警告 |
| 新增 JVM 测试 | 同上 | 31 条：`A11yConfirmationTest` 14、`A11yConfirmationRunnerTest` 8、`A11yConfirmationStoreTest` 7，`StatusTextsTest` 由 4 条扩到 6 条，`LocalDataEraserTest` 4 条含新增 a11y 断言 |
| 运行时依赖 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | 仍只有 kotlin-stdlib、libsu 6.0.0、coroutines-android 1.8.0 及传递依赖；没有网络客户端、AppCompat、Compose |
| 清单 | `apkanalyzer manifest print`、`aapt2 dump permissions` | 新增一个 service：`exported=true`、`BIND_ACCESSIBILITY_SERVICE`、intent-filter、meta-data；新增确认 Activity，`exported=false`；权限输出只有包名；没有 `uses-permission`、`queries`、receiver、provider、前台服务；`allowBackup=false` |
| 服务配置 | `aapt2 dump xmltree --file res/xml/accessibility_service_config.xml` | `eventTypes=0x20`（只有窗口状态变化）、`flags=0x10`（只有 `flagReportViewIds`）、`canRetrieveWindowContent=true`；没有手势、按键过滤、通知重要视图或交互窗口标志 |
| 代码边界 | 检查 `exec/TextInput*.kt`、`probe/A11yConfirmation*.kt`、`probe/AndroidConfirmationChecks.kt`、`ui/A11yConfirmationActivity.kt` | `onAccessibilityEvent` 为空；没有 `ACTION_CLICK`、`performGlobalAction`、`getWindows`、`onKeyEvent`、事件类型读取、`Observation`、`ScreenNode`、`ShellRunner`、网络或 `DeepSeek` |
| 设备测试（解锁） | `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.notClass=com.autodroid.assistant.safety.SafetyGateDeviceTest` | `Starting 27 tests`，27/27 完成，0 失败；含新增 2 条，其中三项确认真实跑通 |
| 设备测试（锁屏） | 安装 APK 与 test APK、按 uid 10373 授权、`input keyevent 26` 两次后 `isKeyguardShowing=true`；`am instrument -w -e class com.autodroid.assistant.safety.SafetyGateDeviceTest ...` | `OK (1 test)`，`Time: 2.466` |
| 服务已启用 | `settings get secure enabled_accessibility_services`、`settings get secure accessibility_enabled`、`dumpsys accessibility` | 列表含 AutoDroid 服务；`accessibility_enabled=1`；Bound services 同时有 Scene 和 AutoDroid 文字输入 |
| 服务可见 | 打开系统无障碍设置 | 「已下载的应用」下与 Scene 并列出现 AutoDroid 文字输入；描述由设备测试断言含「读取」「写入」、不含「点击」，标签含 AutoDroid |
| 未确认 | 全新数据启动主界面 | 行值、固定说法和按钮按未确认状态显示；无崩溃 |
| 三项确认 | 在确认页按开始，等它回到桌面读完再返回 | 三项通过；文件为 `{"build":"CP3A.261005.005","coexistsWithScene":true,"readsLauncherNodes":true,"writesChineseText":true,"confirmedAt":"2026-12-03T21:31:49+08:00"}`；页面显示 `bitpit.launcher` 和 22 个可见节点；主界面变为已确认 |
| 重新确认 | 再按一次 | 文件整份覆盖，`confirmedAt` 变为 `2026-12-03T21:32:22+08:00`；只有一份文件，没有临时文件 |
| 服务未连接 | 未启用服务时在确认页按开始 | 显示服务未连接提示；`files` 下没有 a11y 目录 |
| 确认失败 | 用 `run-as` 写入构建号相同、`readsLauncherNodes=false` 的文件后 force-stop 重开 | 主界面行值与失败固定说法按状态表显示；确认页三行依次为通过、没通过、通过 |
| 构建号不符 | 写入 `CP3A.261005.000` 的三真文件后重开 | 主界面未确认；确认页三行都是未检查；文件原样保留 |
| 坏文件 | 写入 `not json` 后重开 | 主界面未确认；确认页三行都是未检查；文件原样保留 |
| 删除数据 | 放入 `files/other.txt`，设置 → 删除本机数据 | 确认框列出无障碍确认结果；删除后 `files/a11y` 不存在，`other.txt` 内容仍是 `keep`；主界面回到未确认 |
| 回归 | 主界面、设置页、任务页、日志页 | root 可用、SELinux Enforcing；任务页空闲；日志页在删除后为空；没有新权限或新崩溃 |
| 恢复设置 | 写回验证前记录的两个原值 | 列表回到只有 Scene，`accessibility_enabled=1`，AutoDroid 服务不再绑定；应用私有目录已清空；随后锁屏 |

### 偏差与记录

- **确认页不能从 adb 直接启动。** 按 Plan 声明为 `exported=false`，shell 的 `am start` 被系统拒绝；设备核对改为从主界面的确认按钮进入。
- **三项确认的设备测试要用 root 恢复服务绑定。** `am instrument` 启动时会 force-stop 目标进程，Android 把已启用的无障碍服务记为 crashed 并拒绝重绑。`A11yConfirmationDeviceTest` 作为测试夹具用进程内 `RootShell` 临时重写一次 `enabled_accessibility_services` 触发重绑，结束后还原原值；产品代码和确认流程都没有 shell、`settings` 或 `dumpsys` 调用。
- **设备测试分两轮。** 沿用 PR6 / PR7 的做法：解锁时用 `notClass` 排除 `SafetyGateDeviceTest`，锁屏后单独用 `class` 跑它；两轮合计 28 条，0 失败。锁屏测试需要真实锁屏，不属于 PR8 改动。
- **`confirmedAt` 固定写出秒。** 使用 `yyyy-MM-dd'T'HH:mm:ssXXX`，秒为 0 时也保留 `:00`，与 Plan 的示例格式一致，`OffsetDateTime.parse` 和核对脚本都能回读。
- **删除本机数据会同时清掉 a11y 文件和日志。** 最终设备上的应用私有目录为空、状态为未确认；这是删除验证的结果，不是确认失败。
- **README 的工作区改动已还原。** 执行前 `doc/plans/tech-plan/README.txt` 在工作区缺少最后一行，`git checkout` 恢复后提交不包含它。
