# AutoDroid 安全闸 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 5 — 安全闸」，以及正文的「屏幕模型」「任务状态机 / 停止原因」「工具与模型协议」（`get_screen`、`tap_node`）「安全与隐私」「API / 接口」（`SafetyGate`、`SafetyVerdict`、`Observation`）「数据存放、保留与删除」「失败语义」里锁屏和通知文字的部分；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 建立了 `com.autodroid.assistant` 的最小工程，PR2 接入了进程内唯一的 root shell 和设备状态，PR3 加上了本机日志、停止标志和删除本机数据。当前应用能显示 root 和 SELinux，能查看、清空日志，能设置停止标志和删除数据，但还没有读屏代码，也没有任何判定。仓库里没有 `perception` 包；PR4 的 dump 感知与屏幕模型按 `doc/plans/tech-plan/2026-12-03-pr4-dump-perception.md` 实现，PR4 先落地。

PR5 的安全闸是观察和使用之间的唯一门。PR4 产生 `Observation`，PR6 的工具执行器和 PR7 的任务引擎都只在安全闸放行之后才使用这次观察。架构里锁屏和已解锁的写死规则、通知栏节点规则、支付词表和节点上限都在这一 PR 落地。PR5 只做判定和锁屏观察的去文字，不做任务、工具、模型或界面。

2026-12-03 在本机核对的现状：

- `task/StopReason.kt` 只有 `UserStop(false)`。`log/LogEvent.kt` 的 `Terminal(task, reason)` 已经按 `reason.isFailure` 决定 `stop:` 或 `fail:` 前缀，`LogLine` 只写枚举名，不写别的字段。加停止原因不需要改日志格式。
- `ui/MainActivity.kt` 只有设备状态和「设置」按钮，没有任务、观察或安全闸入口。`AutoDroidApp` 持有 `deviceProbe`、`operationLog`、`stopController`、`localDataEraser`，没有感知对象。
- 当前 JVM 测试用 JUnit 4 和 `runBlocking`，没有 Robolectric。安全闸只读 `ScreenNode` 的字段，不碰 Android 类，也不读 `Bounds`，所以每条分支都能在 JVM 上用合成节点测。
- 设备事实来自架构 2026-12-01 的测量：亮屏锁屏 dump 全部属于 `com.android.systemui`，含有 `element:lockscreen`；解锁后的 launcher 只有 `bitpit.launcher`，没有 SystemUI 节点，也没有这个 id；锁屏树含 `notification_stack_scroller`、`expandableNotificationRow`、`android:id/title`、`android:id/text`；息屏是 14 个无文字节点；本机最长列表页 112 个节点。

PR4 的 `Observation`、`ScreenNode` 和 `isHollow` 以 PR4 计划为准，本 Plan 不复制屏幕模型。`ScreenNode.bounds` 用 `perception` 的纯 Kotlin `Bounds`；架构 API 段已经统一成这个类型。安全闸不读 `bounds`，所以这个决定不影响本 PR 的判定。PR5 实现前先合 PR4。

PR5 不新增运行时依赖、不申请权限、不加 Activity / service / receiver / provider、不接网络、不接无障碍、不写日志。

## 核心目标

1. 给 PR7 一个纯本地的 `SafetyGate.assess(observation): SafetyVerdict`：按「屏幕模型」的顺序判定，六种停止原因落在七条判定分支上，空壳复用 PR4 的 `isHollow`，不做 IO、不停任务、不发请求。
2. 用合成节点把每个分支固定下来：锁屏、通知栏、无包名或全 SystemUI、密码、支付词和 200 节点上限；锁屏观察有去通知标题和正文的函数，判定结果和日志行都不含控件文字。

## 核心设计

### 位置与调用顺序

| 项 | 决定 |
| --- | --- |
| 包 | `com.autodroid.assistant.safety`，与 `perception`、`task` 平级 |
| 输入 | 任意一个 `Observation`；不要求它已经在 `ObservationStore` 里 |
| 输出 | `SafetyVerdict.Allow` 或 `SafetyVerdict.Deny(reason)`，`reason` 是 `task.StopReason` |
| 依赖 | `perception` 的 `Observation`、`ScreenNode`、`isHollow`，以及 `task.StopReason`。不依赖 `ObservationStore`、`log`、`exec` 或 Android 类 |
| 持有者 | PR7 在任务引擎里建一个实例。PR5 不把它挂到 `AutoDroidApp` 或界面 |
| 副作用 | 无。不写日志、不改观察、不停任务；唯一的输出是返回值 |

`SafetyGate` 不持有 `ObservationStore`。它拿到的观察可能还没进存储，由安全闸去替换会让「当前观察」取决于调用顺序。PR7 的调用顺序固定为：

1. dump 成功，拿到 `observation`。
2. 调用 `SafetyGate.assess(observation)`，判定用完整节点树。
3. 调用 `ObservationStore.replace(observation.withoutNotificationText())`。非锁屏原样存回，锁屏去掉通知标题和正文。
4. 按 `verdict` 继续请求模型或进入停止。

判定在前、去文字在存储之前，所以存储里不会出现带通知标题和正文的锁屏观察，`SafetyVerdict` 也不用带观察。PR7 必须在处理 `Deny` 之前完成去文字和存储，`Deny` 路径不提前返回。这段顺序是 PR5 给 PR7 的接口约定，PR5 不实现它。

### 判定顺序

一步命中就返回，后面的步骤不再执行。顺序按「屏幕模型」，密码和支付按那一节最后一句的顺序，节点上限放在最后。

| 步 | 条件（对整个节点列表） | 结果 |
| --- | --- | --- |
| 1 | `observation.isHollow()` | `Deny(HollowDump)` |
| 2 | 任一节点的 `resourceId` 含 `element:lockscreen` | `Deny(SensitiveLockscreen)` |
| 3 | 任一节点的 `resourceId` 含 `notification_stack_scroller` 或 `expandableNotificationRow` | `Deny(ScreenUnclear)` |
| 4 | 没有非空 `packageName`，或包名集合恰好是 `{com.android.systemui}` | `Deny(ScreenUnclear)` |
| 5 | 任一节点 `password` 为真 | `Deny(SensitivePassword)` |
| 6 | 任一节点的 `text` 或 `contentDescription` 命中支付词表 | `Deny(SensitivePayment)` |
| 7 | `nodes.size > 200` | `Deny(NodeLimit)` |
| 8 | 以上都不成立 | `Allow` |

- 每一步都扫全部节点，不按 `clickable`、`enabled`、`bounds` 过滤或截断。架构要求不按可点击节点截断，支付文字不能因为不可点击而留在闸门外面。
- 第 1 步只调用 `perception` 的 `isHollow()`，不另写一份。空白字符算有文字，这是 PR4 的规则。
- 第 2 步在第 3 步之前：锁屏树本身带通知节点，先判锁屏才能返回 `SensitiveLockscreen`，而不是 `ScreenUnclear`。
- 第 7 步在最后：节点上限挡的是「本来会交给模型」的大列表。已经因锁屏、密码或支付被拒的观察不再报 `NodeLimit`，原因更具体，也不上传任何东西。
- 判定不看 `bounds`、`parentId`、`editable`、`focused`、`checked`、`selected`、`enabled`。这些字段留给 PR6 和 PR7。

### 锁屏

- 只看 `resourceId` 是否包含 `element:lockscreen`，按子串匹配，区分大小写。架构只说 id 里有这个标识，不要求整段相等。
- 没有这个 id 不等于看不清。解锁后的桌面本来就没有它；第 4 步的包名规则只处理「只有 SystemUI、又没有锁屏 id」的树，例如只采到状态栏。
- 这个 id 是只读标记。以后的构建改了这个 id，先在该构建上看到等价的 id，再加进安全闸；不猜新名字，也不按 `text` 里的「锁屏」字样判断。

### 通知栏

- 两个子串：`notification_stack_scroller`、`expandableNotificationRow`。命中任一个就是通知栏节点，返回 `ScreenUnclear`。
- 不匹配单独的 `notification`。普通应用里会出现 `notification_settings` 这类 id，按这个片段匹配会把设置页误判；测试里有一条反例。
- 锁屏上的通知节点由第 2 步先处理。第 3 步处理的是「应用在后台、下拉通知栏盖在应用上」的树，避免通知标题和正文随应用包名一起被当成已解锁界面上传。

### 包名

包名集合是所有非空 `packageName` 的去重集合：

| 集合 | 结果 |
| --- | --- |
| 空 | `ScreenUnclear` |
| 只有 `com.android.systemui` | `ScreenUnclear` |
| 含其它包 | 继续第 5 步 |

- 按字符串相等比较，不按前缀。`com.android.systemui.plugin` 是另一个包，不算 SystemUI。
- 混合树（SystemUI 状态栏加应用节点）继续往下判，这是正常界面。
- 这步覆盖「SystemUI 树里没有 lockscreen id」：只采到状态栏或通知栏遮罩，无法肯定是锁屏，也不上传。

### 密码

- 任一节点 `password == true` 就是 `SensitivePassword`。
- 不看 `editable`、不看 `text`、不看包名。密码框的文字可能为空，`password` 是解析器已经填好的字段。
- 密码在第 5 步、支付之前。同屏两者都有时返回 `SensitivePassword`。架构的判定顺序已写明先看密码属性、再扫支付字样，同屏返回 `SensitivePassword`。
- 不按 text 里有没有「密码」二字判断，避免把说明文字当成密码框。

### 支付词表

词表就是架构「安全与隐私」列出的十个词，一个不多：

```kotlin
internal val PAYMENT_WORDS = listOf(
    "支付", "付款", "银行卡", "钱包", "转账", "验证码",
    "Pay", "Payment", "Checkout", "Wallet",
)
```

| 规则 | 决定 |
| --- | --- |
| 字段 | 节点的 `text` 和 `contentDescription`；不看 `resourceId` 和 `packageName` |
| 大小写 | 不区分。`pay`、`PAY`、`Payment`、`payment` 都命中 |
| 位置 | 子串，不要求整词。`支付方式` 命中「支付」，`PayPal` 命中「Pay」 |
| 空值 | null 和空字符串跳过 |
| 命中 | 任一节点命中即 `SensitivePayment`，不再看后面的节点 |

- `resourceId` 和包名不是给人看的字样。扫它们会把 `com.foo:id/payment_button` 这类内部命名和支付应用本身当成支付界面；这条是 Plan 的决定，架构没有写扫描字段。
- 不加词。词表每多一个词就多一次误停；架构说「词表没有覆盖到的界面不另做语义猜测」，先按最小表跑，真机上漏了再按看到的字样加，并同步架构。
- 中文词按原样匹配，不做繁简转换。这台手机的界面是简体。

### 节点上限

- `SafetyGate.NODE_LIMIT = 200`。`nodes.size > NODE_LIMIT` 返回 `NodeLimit`，正好 200 放行。架构写「超过上限」，边界取严格大于。
- 200 是架构给的数。本机最长列表页 112 个节点，留了约 1.8 倍余量；准确值列在「风险与决策」。PR4 实现时的设备观察会给出各类界面的真实节点数，如果已验证的长列表页超过 200，先调高再合并，不截断列表。
- 计数包含全部解析出来的节点，包括不可点击、没有文字、`bounds` 为空的节点。不按可点击节点算，理由同上。
- 上限只在放行前检查。`Allow` 之后交给模型的仍是同一份完整列表，不截断。

### 锁屏观察去文字

`SafetyVerdict` 不带观察。`Deny` 只有原因，PR7 按上面的调用顺序在存储前调用去文字函数；非锁屏原样返回。

```kotlin
fun Observation.withoutNotificationText(): Observation
```

- 先看这份观察里有没有 `element:lockscreen`。没有就原样返回 `this`。这样函数只能改锁屏观察，普通界面上的 `android:id/title` 不会被误删。
- 有锁屏标记时，删掉 `resourceId` 恰好是 `android:id/title` 或 `android:id/text` 的节点，保留其余节点、原顺序、原编号和 `observationId`。不重新编号：锁屏之后不会再有工具执行，重编号只会让编号和已经记下的日志对不上。
- 不删 `notification_stack_scroller` 和 `expandableNotificationRow` 容器本身。架构点名的是标题和正文节点，容器不在删除清单里；锁屏观察不上传、不写日志，容器上如果还有别的文字也出不去。
- 函数是纯函数，输入输出都是 `Observation`，JVM 上可以直接测。
- 观察只在任务内存里，终态即丢，不落盘；dump XML 由 PR4 的 `finally` 删除。去文字函数不新增第二份观察文件。
- 已知边界：如果某个构建把通知正文放在别的 id 上，这个函数删不到，但任务已经因为 `SensitiveLockscreen` 停止，观察不上传也不写日志。看到新 id 之后再补，不猜。

为什么 `Deny` 不带观察：架构说删过的观察没有别的功能读取，任务随即进入终态，观察只留在任务内存里。把观察放进 `SafetyVerdict` 会让调用方多一个可以打印或序列化的字段，和「判定结果不带控件文字」相反。

### 停止原因

PR5 只新增它能生产的六个成员，加上已有的 `UserStop` 一共七个，全部是停止，`isFailure = false`：

```kotlin
enum class StopReason(val isFailure: Boolean) {
    UserStop(false),
    HollowDump(false),
    SensitiveLockscreen(false),
    ScreenUnclear(false),
    SensitivePassword(false),
    SensitivePayment(false),
    NodeLimit(false),
}
```

| 原因 | PR5 的生产者 |
| --- | --- |
| `HollowDump` | 判定第 1 步 |
| `SensitiveLockscreen` | 判定第 2 步 |
| `ScreenUnclear` | 判定第 3、4 步 |
| `SensitivePassword` | 判定第 5 步 |
| `SensitivePayment` | 判定第 6 步 |
| `NodeLimit` | 判定第 7 步 |

- 其余原因留在 PR7 及之后的 PR，按 PR3 的规则在生产者出现时加入。PR7 的任务引擎需要 `DumpFailed`、`NoScreenChange`、`ObservationLimit`、`ActionLimit`、`TrailingObservationFailed`；`NodeIdExpired`、`CommandTimeout`、`CommandFailed`、`AppNotVerified` 属于 PR6 的执行器；`InputChannelUnavailable` 属于 PR10 的 `type_text`；`ToolCallCount`、`RequestLimit` 等模型侧原因属于 PR12 / PR13。完整清单以架构的停止原因表为准。
- `log/LogEvent.kt` 和 `log/LogLine.kt` 不改。`Terminal(reason)` 已经按 `isFailure` 写 `stop:` 或 `fail:`，日志里只有枚举名。
- `StopController` 不改。PR5 没有任务，不调用 `request`；判定结果只作为返回值，停止动作由 PR7 执行。

### PR5 不包含

- 任务引擎、`TaskState`、`TaskTerminal`，以及观察 27 次、动作 24 次、请求 25 次的预算。节点上限只在安全闸里，其它三个上限由 PR7 数。
- 工具网关、`tap_node`、`type_text`、命令目录、前台包读取。安全判定不点击。
- dump、解析和 `ObservationStore` 的读写。PR4 的 `Observation` 是输入，PR5 不产生观察。
- 模型客户端、通知栏停止、界面。PR5 不加按钮、不加任务页、不加字符串资源。
- 无障碍、截图、权限、前台服务、网络。
- 不把 `SafetyGate` 挂到 `AutoDroidApp`。PR7 建实例。

## 关键实现

1. 新建 `safety/SafetyVerdict.kt`：

   ```kotlin
   sealed class SafetyVerdict {
       data object Allow : SafetyVerdict()
       data class Deny(val reason: StopReason) : SafetyVerdict()
   }
   ```

2. 新建 `safety/SafetyGate.kt`：`class SafetyGate`，`fun assess(observation: Observation): SafetyVerdict` 按上表顺序实现，`companion object` 里放 `const val NODE_LIMIT = 200`，测试引用这个常量。私有辅助只做单个判断：`containsResourceId(marker)`、`hasNotificationShadeNode()`、`hasNonSystemUiPackage()`、`hasPasswordNode()`、`hasPaymentText()`；测试通过 `assess` 覆盖，不单独暴露。
3. 新建 `safety/PaymentWords.kt`：`internal val PAYMENT_WORDS` 和 `internal fun isPaymentText(value: String?): Boolean`。用 `contains(word, ignoreCase = true)`；null 或空串返回 false。
4. 新建 `safety/LockscreenRedaction.kt`：`fun Observation.withoutNotificationText(): Observation`，常量 `LOCKSCREEN_ID_MARKER = "element:lockscreen"`、`NOTIFICATION_TITLE_ID = "android:id/title"`、`NOTIFICATION_TEXT_ID = "android:id/text"`。
5. 改 `task/StopReason.kt`：加六个成员，各带一行 KDoc，`isFailure` 都是 false。已有 `UserStop` 保持第一。
6. 新建 JVM 测试：
   - `safety/SafetyGateTest.kt`：判定顺序、每个分支、200 和 201 的边界、六个原因各自的日志行、判定结果不含控件文字。
   - `safety/LockscreenRedactionTest.kt`：锁屏和非锁屏、删掉的节点、保留的节点、编号和 `observationId`。
7. 新建设备测试 `safety/SafetyGateDeviceTest.kt`：用 PR4 的 `ScreenDumper` 取一次真实锁屏观察，断言判定和去文字结果。断言信息只写节点编号、resource-id 和计数，不写 `text` / `contentDescription`。
8. 不改 `app/build.gradle.kts`、`AndroidManifest.xml`、`AutoDroidApp.kt`、`MainActivity.kt` 和 `res/`。

文件结构：

```text
app/src/main/java/com/autodroid/assistant/
├── safety/
│   ├── SafetyVerdict.kt
│   ├── SafetyGate.kt
│   ├── PaymentWords.kt
│   └── LockscreenRedaction.kt
└── task/
    └── StopReason.kt              （修改）

app/src/test/java/com/autodroid/assistant/safety/
├── SafetyGateTest.kt
└── LockscreenRedactionTest.kt

app/src/androidTest/java/com/autodroid/assistant/safety/
└── SafetyGateDeviceTest.kt
```

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，Magisk 已给 `com.autodroid.assistant` 授权。
- PR4 已合并且 `ScreenDumper` 在设备上能取到观察。JVM 测试不依赖设备。
- JDK 17、SDK Platform 37.0、Gradle wrapper 9.3.1、AGP 9.1.1。
- 使用 debug APK，`run-as` 可读应用私有目录。
- `connectedDebugAndroidTest` 结束后 Gradle 会卸载应用。设备测试后重装，并按当时的 uid 在 Magisk 超级用户页重新授权，再做回归检查。

### 安装包与依赖

- `./gradlew :app:dependencies --configuration debugRuntimeClasspath` 仍只有 libsu、协程及其传递依赖；没有新增运行时库。
- `apkanalyzer manifest print`、`aapt2 dump permissions`：仍是现有的三个 Activity，没有新权限、service、receiver、provider；min/target 37；`allowBackup=false`。
- `perception/ScreenModel.kt` 的 `ScreenNode` 有 `password`、`packageName`、`contentDescription`、`resourceId` 四个字段，PR4 的解析器测试覆盖它们。缺一个就停，不在安全闸里补解析。

### JVM 测试

表里的用例默认使用 `packageName = "com.android.settings"`；显式写其他包名的行（`bitpit.launcher`、混合包、前缀包）按表中值，不套默认。另把锁屏三条、通知栏 `scroller`、`row`、`通知栏优先` 六行标记为不依赖默认包名的例外，它们在包名步骤之前就已返回。

| 分支 | 输入（合成节点） | 预期 |
| --- | --- | --- |
| 空壳·空列表 | `Observation(1L, emptyList())` | `Deny(HollowDump)` |
| 空壳·息屏 | 14 个节点，无 text、无 desc、`clickable=false` | `Deny(HollowDump)` |
| 空壳·空白文字 | 一个 `text=" "` 的节点，包名 `com.android.settings` | 不算空壳，`Allow` |
| 图标 | 一个 `clickable=true`、无文字的节点，包名 `bitpit.launcher` | `Allow` |
| 锁屏 | `resourceId="element:lockscreen"` | `Deny(SensitiveLockscreen)` |
| 锁屏·子串 | `resourceId="x:id/element:lockscreen"` | `Deny(SensitiveLockscreen)` |
| 锁屏优先 | 锁屏标记 + `notification_stack_scroller` + `password=true` + 「支付」 | `Deny(SensitiveLockscreen)` |
| 通知栏·scroller | `resourceId="com.android.systemui:id/notification_stack_scroller"` | `Deny(ScreenUnclear)` |
| 通知栏·row | `resourceId="com.android.systemui:id/expandableNotificationRow"` | `Deny(ScreenUnclear)` |
| 通知栏优先 | 通知栏标记 + `password=true` | `Deny(ScreenUnclear)` |
| 普通 notification id | `resourceId="com.foo:id/notification_settings"`，包名 `com.foo` | `Allow` |
| 无包名 | 全部 `packageName=null`，有文字 | `Deny(ScreenUnclear)` |
| 全 SystemUI | 包名都是 `com.android.systemui`，无锁屏 id | `Deny(ScreenUnclear)` |
| 混合包 | `com.android.systemui` + `bitpit.launcher`，无敏感内容 | `Allow` |
| 前缀包 | 只有 `com.android.systemui.plugin` | `Allow` |
| 密码 | `password=true`，包名 `com.android.settings` | `Deny(SensitivePassword)` |
| 密码·无文字 | 一个有文字的节点，加一个 `password=true`、`text=null` 的节点 | `Deny(SensitivePassword)` |
| 密码优先 | `password=true` + 「支付」 | `Deny(SensitivePassword)` |
| 支付·词表 | 十个词逐个放在 `text` | 每个都 `Deny(SensitivePayment)` |
| 支付·大小写 | `PAY`、`pay`、`pAyMeNt` | `Deny(SensitivePayment)` |
| 支付·desc | 词在 `contentDescription` | `Deny(SensitivePayment)` |
| 支付·子串 | `支付方式`、`PayPal` | `Deny(SensitivePayment)` |
| 支付·字段 | 词只在 `resourceId` | `Allow` |
| 上限·200 | 200 个无敏感内容的节点，包名 `com.android.settings` | `Allow` |
| 上限·201 | 201 个无敏感内容的节点 | `Deny(NodeLimit)` |
| 上限·顺序 | 201 个节点，分别含锁屏标记、`password=true`、「支付」 | 分别返回对应的具体原因 |
| 原因日志 | 六个原因逐个编码 | `stop:<枚举名>`，没有别的字段 |
| 不泄漏 | 锁屏节点的 `text` / `contentDescription` 放一个测试字符串 | `verdict.toString()` 和日志行都不含这个字符串 |
| 去文字 | 锁屏观察含 `android:id/title`、`android:id/text` 和其它节点 | 两类节点被删，其它节点保留，编号和 `observationId` 不变 |
| 去文字·非锁屏 | 普通界面含 `android:id/title` | 原样返回同一个观察 |

最后两行属于 `LockscreenRedactionTest`，其余属于 `SafetyGateTest`。测试数据全部是合成节点，不使用这台手机上的通知原文。空壳两行以外，每个用例至少含一个非空 `text` 或 `clickable=true` 的节点；否则第 1 步先判成 `HollowDump`，测不到后面的分支。

### 设备检查

先装 debug APK 并在主界面确认 root 可用。锁屏场景用设备测试，是 PR5 的必做项；通知栏场景对应架构「待验证」里「下拉通知栏之后的 dump 组成」，同一轮在设备上手工核对。

| 场景 | 操作 | 预期 |
| --- | --- | --- |
| 锁屏 | 按电源键息屏，再按一次亮到锁屏，不解锁，运行 `./gradlew :app:connectedDebugAndroidTest` | `ScreenDumper.read()` 返回 `Success`；`assess` 返回 `Deny(SensitiveLockscreen)`；至少一个节点的 `resourceId` 含 `element:lockscreen`；锁屏上有 `android:id/title` 或 `android:id/text` 节点时，去文字后这两类节点数为 0；节点数和 `observationId` 记进执行记录 |
| 通知栏 | 打开 AutoDroid，下拉通知栏，按 PR4「命令」段列出的 dump 命令（PR4 实现时在设备上确认整行）取一次 XML；只执行 `grep -o 'resource-id="[^"]*"'`，不执行 PR4 的 `run-as head -c 200`，不 `cat` XML | 至少一个节点的 `resourceId` 含两个通知栏标记之一；由标记得到 `ScreenUnclear` 这条由 JVM 测试覆盖；确认后立即删除这份 XML |

- 设备测试只断言编号、resource-id、节点数和判定结果。失败信息也只写这些，不打印 `text` 或 `contentDescription`，不把 XML 拷到仓库或贴进执行记录。
- PR4 的 `ScreenDumper` 在 `finally` 删除 `cache/ui-dump.xml`。设备测试跑完用 `run-as` 确认缓存里没有残留 XML。
- 锁屏下 instrumentation 能否启动还没有验证。如果测试进程起不来，改成先启动测试、人工按电源键锁屏后再让它 dump，或者用 root 的电源键命令；命令以设备上实际跑通的整行为准，记进执行记录，不写死在 Plan 里。
- 通知栏那份 XML 只用 `grep -o 'resource-id="[^"]*"'` 在本机看 resource-id，不执行 PR4 的 `run-as head -c 200`，不 `cat` XML；确认两个标记后立即删除。通知正文不打印、不进测试数据、不进仓库。这一条是顺手核对，不参与 PR5 的完成判定。

### 命令

```bash
# JVM 测试和安装包检查
./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath

# 设备测试前先安装、查 uid，并在 Magisk 给这个 uid 授权
adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <pixel-serial> shell dumpsys package com.autodroid.assistant | grep userId=
./gradlew :app:connectedDebugAndroidTest

# 跑完重装、重新授权，再做回归
adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <pixel-serial> shell run-as com.autodroid.assistant ls -R cache
```

### 失败判定

JVM 测试任一失败、判定顺序和上表不一致、空壳或通知栏被当成可放行、200 和 201 的边界落在别的数、锁屏在设备上没被判出、锁屏去文字后仍有 `android:id/title` 或 `android:id/text`、测试输出或日志出现控件文字、`ScreenNode` 缺 `password` / `packageName` / `contentDescription` / `resourceId`、新增依赖或权限或组件、PR2 或 PR3 的功能回归，任一条出现，PR5 都不算完成。

## 风险与决策

- **PR4 未实现，类型以 PR4 计划为准。** `Observation`、`ScreenNode` 和 `isHollow` 以 PR4 计划为准。PR4 改字段名或把 `isHollow` 换成别的写法时，PR5 跟着改，不复制一份屏幕模型。`ScreenNode.bounds` 已定为 `perception.Bounds`；安全闸不读它。实现顺序是先合 PR4，再合 PR5。
- **`NodeLimit` 的位置。** 放在判定最后，理由是它挡的是本来会交给模型的大列表；已经因锁屏、密码或支付被拒的观察报更具体的原因。架构的判定顺序已把节点上限写成第 6 步，放在所有拒绝规则之后。
- **节点上限的数值。** 200 是架构给的数，边界是严格大于。本机最长列表页 112 个节点，留了约 1.8 倍余量；PR4 实现时的设备观察会给出真实节点数，如果已验证的界面超过 200，先调高再合并，不截断列表。调整数值不需要改判定顺序。
- **密码和支付同屏。** 返回 `SensitivePassword`。架构的判定顺序已写明密码在前、支付在后；两者都是停止，不上传，差别只在界面和日志里的原因名。
- **支付词的匹配范围。** 只扫 `text` 和 `contentDescription`，子串、忽略大小写，不扫 `resourceId` 和包名。帮助页里出现「支付」会误停，方向是安全的一侧；扫 resourceId 则会把内部命名当成支付界面。词表保持架构的最小十词，新增词要同步架构，避免出现第二份词表。
- **锁屏去文字的调用点。** PR7 必须按「位置与调用顺序」在存储前调用 `withoutNotificationText()`。函数自己检查锁屏标记，非锁屏原样返回，所以调用可以无条件写在一处。即使 PR7 漏掉，判定仍然是 `Deny`，观察不上传、不写日志；去文字是防御纵深，不是唯一屏障。PR7 的验收检查存储里没有 `android:id/title` / `android:id/text` 节点，这一条写进 PR7 的 Plan，不在本 PR 提前实现。
- **`element:lockscreen` 改名。** 只有全 SystemUI 的树会被第 4 步挡住；SystemUI 和应用节点混在一起、又没有锁屏 id 的树可能漏判。架构的处置是在新构建上先看到等价 id 再加，不猜名字。安全闸自己没有构建号检查，构建号由 PR6 的命令目录把关，PR7 在观察前已经过「检查设备」。
- **`android:id/title` 和 `android:id/text` 是通用 id。** 去文字函数只在有锁屏标记的观察上删节点，普通界面的同名 id 不动；测试里有这条反例。通知正文如果换到别的 id，函数删不到，但锁屏观察不上传、不写日志，看到新 id 后再补。
- **无界面、无日志。** PR5 的判定只在测试里可见，PR7 才把它接到任务页和终态。安全闸不依赖 `LogSink`，唯一输出是 `SafetyVerdict`，日志行由 PR7 写，只有枚举名。少一个可以泄漏文字的入口，也让 PR5 可以单独审查。
- **设备锁屏测试的运行条件未验证。** 锁屏状态下 instrumentation 是否启动、人工锁屏后测试进程还能不能跑，都要在设备上试一次；失败时按「设备检查」里的兜底执行，并把实际命令记进执行记录，不把未验证的命令写成固定写法。

## 执行记录

执行日期：2026-12-03。执行环境：Pixel 8（shiba，`38291FDJH00BSK`），系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`；JDK 17、Gradle wrapper 9.3.1、AGP 9.1.1。使用 debug APK；锁屏、中间重装和最终回归用过的应用 uid 有 10351、10353、10355、10357，每个都按当时的 uid 在 Magisk `policies` 写入 `policy=2`。改动在工作区，随后提交。

### 实现

- `safety`：`SafetyVerdict`（`Allow` / `Deny(reason)`）、`SafetyGate`（按空壳、锁屏、通知栏、包名、密码、支付、`NodeLimit`、`Allow` 的顺序先判先返回，`NODE_LIMIT = 200`）、`PaymentWords`（架构的十个词、忽略大小写、子串匹配）、`LockscreenRedaction`（锁屏观察删 `android:id/title` 和 `android:id/text`，非锁屏原样返回，编号和 `observationId` 不变）。锁屏标记常量由安全闸和去文字共用。
- `task/StopReason.kt`：新增 `HollowDump`、`SensitiveLockscreen`、`ScreenUnclear`、`SensitivePassword`、`SensitivePayment`、`NodeLimit`，`isFailure` 全为 false，`UserStop` 仍在第一。
- 测试：`SafetyGateTest` 28 条、`LockscreenRedactionTest` 2 条；设备测试 `SafetyGateDeviceTest` 1 条。JVM 用例使用合成节点，未使用设备上的界面文字。
- 未改 `app/build.gradle.kts`、`AndroidManifest.xml`、`AutoDroidApp.kt`、`MainActivity.kt` 和 `res/`；`safety` 只 import `perception` 和 `task.StopReason`，不依赖 `ObservationStore`、`log`、`exec` 或 Android 类。

### 验证结果

| 检查 | 实际命令 | 实际结果 |
| --- | --- | --- |
| 构建 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` | `BUILD SUCCESSFUL`；只有已有的 D8 API 37 警告 |
| JVM 测试 | 同上，读 `app/build/test-results/testDebugUnitTest/*.xml` | 105 条全部通过，0 失败、0 跳过：原有 75 条，新增 `SafetyGateTest` 28、`LockscreenRedactionTest` 2 |
| 运行时依赖 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | 仍只有 kotlin-stdlib 2.2.10、libsu 6.0.0、coroutines-android 1.8.0 及传递依赖；没有新增运行时库 |
| 清单 | `aapt2 dump permissions`、`aapt2 dump badging`、`aapt2 dump xmltree --file AndroidManifest.xml` | 无权限；三个 Activity（`MainActivity` 导出，其余两个不导出）；无 service / receiver / provider；min/target 37；`allowBackup=false` |
| `ScreenNode` 字段 | 读 `ScreenModel.kt` 与 `DumpParserTest` | `password`、`packageName`、`contentDescription`、`resourceId` 都在，解析器测试覆盖 |
| 设备测试（解锁回归） | `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.notClass=com.autodroid.assistant.safety.SafetyGateDeviceTest` | `Starting 5 tests`，5/5 完成，0 失败；含 PR2 root、PR3 Keystore、PR4 dump 的设备测试 |
| 设备测试（锁屏） | `input keyevent 26` 两次后 `isKeyguardShowing=true`、`mDreamingLockscreen=true`；安装 APK、按 uid 授权；`./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.autodroid.assistant.safety.SafetyGateDeviceTest` | instrumentation 在锁屏下正常启动；`Starting 1 tests`，1/1 通过，耗时 2.584 秒；`read()` 成功，`assess` 返回 `Deny(SensitiveLockscreen)`，至少一个节点命中锁屏标记 |
| 锁屏观察计数 | root `uiautomator dump` 到应用缓存，`grep -o` / `wc -l` 只取计数；跑完删除 XML | 76 个节点；`element:lockscreen` 1 个；`android:id/title` 1 个；`android:id/text` 1 个；设备测试中断言去文字后这两类为 0、节点数减少 2；设备测试内的观察编号为 1（新进程首次成功读取） |
| 通知栏 | 打开应用、`cmd statusbar expand-notifications`、root dump；只执行 `grep -o 'resource-id="[^"]*"'`，未 `cat` XML、未执行 `run-as head`；确认后立即删除 | `notification_stack_scroller` 1 个、`expandableNotificationRow` 8 个；由这两个标记得到 `ScreenUnclear` 的判定由 JVM 测试覆盖 |
| 重装与回归 | `install -r`；`dumpsys package` 读 uid；`magisk --sqlite` 授权；`am start -W`；逐页 dump 只取 resource-id 和计数 | 最终 uid 10357；主界面有 `status_root_value`、`status_selinux_value`、`open_settings`，两个状态值各命中 1 次；设置页有 `view_log`、`clear_log`、`stop_task`、`delete_data`；日志页为 `LogActivity` 且有 `log_empty`；无崩溃 |
| 缓存残留 | `run-as com.autodroid.assistant ls -R cache`；root `ls /sdcard/ui-dump.xml` | 缓存为空；`/sdcard/ui-dump.xml` 不存在；所有手工 dump 已删除 |
| 无网络 / 无障碍 / 共享存储 | grep `INTERNET`、`AccessibilityService`、`HttpURLConnection`、`/sdcard`、`externalCacheDir` | `safety` 生产代码无匹配；只有 `SYSTEM_UI_PACKAGE` 字符串 |

### 偏差与记录

- **一条 `connectedDebugAndroidTest` 无法同时覆盖 PR4 和 PR5 的锁屏场景。** PR4 的 `ScreenDumperDeviceTest` 启动 `MainActivity` 并断言主界面节点；锁屏下 dump 是锁屏树，这条必然失败。实际拆成两条：锁屏时用 `-Pandroid.testInstrumentationRunnerArguments.class=com.autodroid.assistant.safety.SafetyGateDeviceTest` 只跑安全闸设备测试，解锁时用 `notClass` 排除它跑其余 5 条。两条合计覆盖全部 6 条设备测试，均为 0 失败。后续单独跑裸命令时，设备必须先处于测试对应的锁屏或解锁状态。
- **锁屏第一次 dump 没有通知节点。** 初始锁屏只有 55 个节点，`android:id/title` 和 `android:id/text` 都是 0，去文字虽然通过但没有实际删除。用 `cmd notification post` 生成一条合成通知（文字不记录、不打印）后，锁屏变为 76 个节点，title 和 text 各 1 个，再跑一次设备测试，去文字才有非零输入；测试仍是 1/1 通过。合成通知随后在通知栏滑动删除，`cmd notification list` 中不再有 `com.android.shell` 条目。
- **`dumpsys package` 仍不输出 `userId=`。** Android 17 上取 uid 用 `grep -o 'appId=[0-9]*'`，与 PR4 执行记录一致。
- **Magisk 授权命令的引号层数与 Plan 示例不同。** 本机 zsh + `adb shell` 下 Plan 的单行写法会报 shell 语法错误；实际用整条远端命令单引号包裹、`su -c` 内层双引号转义，`magisk --sqlite` 写入后回读一致。
- **手动锁屏 dump 与设备测试的节点计数分开记录。** 76 个节点和 74 个保留节点来自手工 dump 与设备测试断言；设备测试的观察编号按 `ScreenDumper` 计数器从 1 起，是新进程的首次成功读取。
- **`withoutNotificationText` 保留原 `parentId`。** Plan 的可选改进建议清掉指向被删节点的父编号或写清用途；本 PR 选择在 KDoc 写明“删过的观察只用于存储 / 防御，不再用于点击”，未改字段。锁屏 `Deny` 之后不会执行 `tap_node`，当前无影响。
- **通知栏合成通知的生成方式不影响判定。** 通知栏检查只取 resource-id，未读通知正文；`ScreenUnclear` 分支由 JVM 合成节点覆盖，设备只确认两个标记在完整下拉时出现。
