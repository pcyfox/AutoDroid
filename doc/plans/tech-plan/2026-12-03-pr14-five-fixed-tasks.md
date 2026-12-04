# AutoDroid 五个固定任务与白天往返记录 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 14 — 五个固定任务与白天往返记录」，以及正文的「目标与非目标」「一次任务的时序 / 云端多步」「工具与模型协议」「本地技能」「交付与回滚」（五条筛选规则和 2–3 周估计）「待验证」（五条任务与白天往返）「延迟预算」「可观察性」和 Key Decision 18；已验证应用、命令目录和「不临时加包名」以 `doc/plans/tech-plan/2026-12-03-pr6-verified-command-executor.md` 为准，本地说法注册表和 `OpenWlan` 以 `2026-12-03-pr7-tier1-task-engine-wlan.md` 为准，云端循环、`done.summary`、`RequestLimit` / `ActionLimit`、前台服务和日志以 `2026-12-03-pr13-tool-gateway-cloud-loop.md` 为准；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 到 PR3 已经在 `com.autodroid.assistant` 里落地：进程内唯一的 `RootShell`、`DeviceProbe` 的 root 与 SELinux 检查、六字段本机日志、`StopController` 和删除本机数据。PR4 到 PR13 目前只有 Tech Plan，代码还没进仓库；当前 `ui` 只有 `MainActivity`、`SettingsActivity`、`LogActivity`，没有任务页；`strings.xml` 没有任务相关文案；`LogEvent` 只有终态和未捕获异常两种，PR13 的 `model` 行还不存在。

PR14 是第二档的最后一步：把五条固定任务登记进应用，在 Pixel 8 上逐条验证，并记录第一条在工作日白天的真实模型往返。PR14 不实现云端循环、工具网关、前台服务或文本输入，这些都来自 PR13 和它依赖的 PR4–PR12。

这份 Plan 在 PR13 实现之前写，本身就是架构要求的「第二档开始前写下来的五条清单」；PR14 的代码只负责把这份清单登记进应用、做真机验证和记录往返。这样清单不必等到 PR13 完成才确定，2–3 周的估计也能在这份清单上先确认。

固定任务的范围被已验证应用清单限制得很小。PR6 的清单固定为 `com.google.android.deskclock`（时钟）和 `com.autodroid.assistant`（本应用），计算器不在清单里；PR14 只能引用这份清单，不能临时加包名。八个工具里没有滚动，所以五条任务只能是「打开已验证应用、在几个固定界面之间导航、写入一次中文」这类短路径，不是五条互不相关的产品故事。这是当前交付范围的结果，不是任务设计的偏好。

下面五条按筛选标准选定，作为 PR14 的固定任务；以后整条替换时，替换项按同一协议重新验证和记录。

2026-12-03 在这台设备上已经核对、本 Plan 直接引用的事实：

- Pixel 8（shiba），系统 `CP3A.261005.005`，Android 17 / SDK 37，SELinux `Enforcing`，root 域 `u:r:magisk:s0`。
- dump 一次 2.4–3.5 秒；`input keyevent` 0.1 秒量级。五条任务的步数都很短，整段仍由 dump 主导，不设秒级目标。
- 时钟和本应用都能由 `am start -W -n` 启动；`resolve_activity` 对两者都返回组件，`Status: ok`。计算器已安装，但不进 PR6 的已验证应用清单。
- 结构指纹比较包名、resource-id、bounds、clickable、checked、selected、enabled，不比较 text 和 content-desc。模型载荷不含 `selected`，也没有别的字段告诉模型哪个标签页当前被选中。
- PR12 的真实请求 spike 只证明请求形状和响应字段，不是 PR14 要的工作日白天往返；PR12 的 Plan 已经写明这一点。

## 核心目标

1. 登记正好五条固定云端任务。每条一个固定句子，只引用 PR6 的已验证应用和八个工具，不用滚动、不依赖 `checked` 开关状态、不碰支付、银行、锁屏和 WebView；每条写完预期界面、完成证据、失败分支和无障碍 / 已验证应用前置。任务页只在云端入口可用时列出这五条，运行中隐藏这一节和「停止当前任务」按钮；点击走现有的 `TaskEngine.start`，不新建执行路径。
2. 在 Pixel 8 上让每条连续通过 3 次，并把第一条在工作日白天完成的固定任务的真实模型往返记为 `files/logs/ops.jsonl` 里那条 `model` 行的 `ms`。第一次运行失败或数值不可信就停，不重跑取一个好看的数，不把任何延迟数字写进界面、注释或字符串。

## 核心设计

### 范围与边界

| 本 PR 做 | 本 PR 不做 |
| --- | --- |
| 五条固定任务的句子、预期路径、完成证据、失败分支和前置条件 | 新工具、新状态、新停止原因、新预算，修改云端循环或工具网关 |
| `task/FixedTasks.kt` 的只读清单和一条 JVM 测试 | 新增应用包名、修改 `VerifiedApps`、扫描已安装应用 |
| 任务页的「固定任务」列表、入口可见性、运行中隐藏和摘要文案；设置页破坏性控件在任务运行中隐藏或禁用 | 自由文本输入、自然语言入口、模型选择、步数设置 |
| 逐条 3/3 的真机验证和失败演练 | 滚动、滑动工具、依赖 `checked` 的任务、WebView、支付 / 银行 / 锁屏界面 |
| 第一条工作日白天模型往返的记录规则和执行记录 | 把延迟写死进界面或代码；平均、取最小值、做延迟基准 |
| 在验证记录里写清设备、构建号、网络和实际日志行 | 修改架构文档、PR6 / PR7 / PR13 的 Plan 或代码 |

- 五条任务都从任务页的固定按钮进入，句子就是 `TaskRequest.phrase`。不新增 `TaskRequest` 字段，不加任务 id，不在 `TaskEngine` 里加分支；五条都走同一个状态机和同一套转移。
- 固定任务不写进 `files/skills/verified_phrases.json`。那份文件只登记本机跑通的本地过程；写进去会让 `TaskEngine` 先命中本地技能，句子不再走云端。
- 本 PR 不新增权限、不新增依赖、不改 `AndroidManifest.xml`、不改命令目录、不改 `ScreenNode`、`SafetyGate`、`TaskBudget` 和结构指纹。
- 架构 PR14 行原先写「带 `{n}` 的说法在这一 PR 按模板收录」。本 Plan 把 `{n}` 说法移到 PR14 之后的独立过程 PR：PR7 只实现了 `OpenWlan`，`{n}` 还需要新的亮度 / 音量本地过程、范围检查和自动亮度拒绝，混进 PR14 会把云端任务验证和本地技能实现绑在一起。架构 PR14 行已同步为不在本 PR 收录；`ArgumentOutOfRange` 在本 PR 仍没有生产者。

### 固定任务的登记形态

```kotlin
// task/FixedTasks.kt
data class FixedTask(val sentence: String)

object FixedTasks {
    val all: List<FixedTask> = listOf(
        FixedTask("打开 AutoDroid 主界面，再打开时钟"),
        FixedTask("打开 AutoDroid 主界面，进入设置"),
        FixedTask("打开 AutoDroid 主界面，进入设置，再按返回回到主界面"),
        FixedTask("打开 AutoDroid 主界面，进入无障碍确认页"),
        FixedTask("打开 AutoDroid 主界面，在无障碍确认页的输入框里写入晚安"),
    )
}
```

- 句子同时是按钮文字和请求内容，只有这一份；和 `OpenWlan.PHRASE` 一样放在 Kotlin 常量里，不另在 `strings.xml` 抄一遍。`strings.xml` 只放小节标题、摘要标签和两句说明。
- 清单是只读的安装包内容，没有运行时编辑、没有扫描、没有 `{n}`。不是正好五条时，`FixedTasksTest` 失败，PR14 不算完成。
- 运行时入口是 `TaskEngine.start(TaskRequest(task.sentence))`。引擎先读本地说法并整句匹配；五条都不等于任何已收录说法或本地候选，所以不会命中本地过程。这条顺序不改。
- 五条句子都以「打开 AutoDroid 主界面」开头。任务从本应用的任务页发起，这一句让起点固定为主界面，也避免把某一条写成「打开时钟」这种单步句子；T1 虽然含「再打开时钟」，整句仍不等于「打开时钟」。

### 五条固定任务（已选定）

下面五条按「筛选标准」选定，作为 PR14 的固定任务。每条都在 PR6 的已验证应用范围内，不需要新包、滚动、开关状态或新工具。T1 到 T5 是难度阶梯：两次启动、一次应用内导航、两级导航、无障碍页、中文写入。T2 和 T3、T4 和 T5 共用前缀，但终点不同；T4 单独存在，是为了在中文写入不可用时仍有一条能走到确认页的任务。

| 编号 | 句子 | 用到的应用 | 中文输入 | 动作数 | 观察数 | 模型请求数 | 终点 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| T1 | 打开 AutoDroid 主界面，再打开时钟 | AutoDroid、时钟 | 否 | 2 | 4 | 3 | 时钟主界面 |
| T2 | 打开 AutoDroid 主界面，进入设置 | AutoDroid | 否 | 2 | 4 | 3 | 设置页 |
| T3 | 打开 AutoDroid 主界面，进入设置，再按返回回到主界面 | AutoDroid | 否 | 3 | 5 | 4 | AutoDroid 主界面 |
| T4 | 打开 AutoDroid 主界面，进入无障碍确认页 | AutoDroid | 否 | 2 | 4 | 3 | 无障碍确认页 |
| T5 | 打开 AutoDroid 主界面，在无障碍确认页的输入框里写入晚安 | AutoDroid | 是 | 3 | 5 | 4 | 确认页，输入框里是「晚安」 |

表中的动作数、观察数和模型请求数是预期值：观察 = 首轮 1 + 每个动作后的复查 + `done` 的收尾 1；请求 = 每次模型调用一次，`done` 之前也要一次。实际计数以日志为准，上限仍是 PR13 的观察 27、动作 24、请求 25。

#### T1 打开 AutoDroid 主界面，再打开时钟

| 步 | 工具和参数 | 动作前界面 | 动作后界面 |
| --- | --- | --- | --- |
| 0 | 首轮观察（本地合成，不是模型往返） | 任务页 | 任务页 |
| 1 | `launch_app {"package":"com.autodroid.assistant"}` | 任务页 | AutoDroid 主界面（检查清单） |
| 2 | `launch_app {"package":"com.google.android.deskclock"}` | AutoDroid 主界面 | 时钟主界面，标签页是上次留下的那一个 |
| 3 | `done {"summary":"已打开时钟"}` | 时钟主界面 | 收尾观察仍是时钟主界面 |

- 前置：时钟和 AutoDroid 都在 `VerifiedApps` 里；云端入口可用（密钥已保存、无障碍已确认、通知栏停止可用）；root、SELinux、构建号正常。
- 完成证据：`done` 到达，摘要非空，收尾观察的安全闸允许，前台包是 `com.google.android.deskclock`。任务页显示摘要；摘要不写日志，也不当成指令。
- 失败分支：`launch_app` 的 `AppNotVerified` 第一次回错误文本，第二次停止；`CommandFailed` / `CommandTimeout` 直接失败，不回错误文本。时钟启动后停在系统对话框或升级页，最终前台不是时钟，验收不通过（不点对话框，也不换包）；`done` 的收尾读取失败是 `TrailingObservationFailed:DumpFailed`；界面在全过程中被通知栏或锁屏盖住，按 `ScreenUnclear` 或 `SensitiveLockscreen` 停止。
- 无障碍依赖：只作为云端入口的门槛，不参与动作。中文输入：无。

#### T2 打开 AutoDroid 主界面，进入设置

| 步 | 工具和参数 | 动作前界面 | 动作后界面 |
| --- | --- | --- | --- |
| 0 | 首轮观察 | 任务页 | 任务页 |
| 1 | `launch_app {"package":"com.autodroid.assistant"}` | 任务页 | AutoDroid 主界面 |
| 2 | `tap_node` 主界面上的「设置」按钮 | AutoDroid 主界面 | 设置页 |
| 3 | `done {"summary":"已打开设置页"}` | 设置页 | 收尾观察仍是设置页 |

- 前置：AutoDroid 在已验证清单里；云端入口可用。
- 完成证据：`done`、非空摘要、收尾观察允许、前台包是 `com.autodroid.assistant` 且页面是设置页。
- 失败分支：主界面没有「设置」按钮时，第一次回 `node_id_expired` 错误文本，第二次 `NodeIdExpired`；点击后界面没变化是 `NoScreenChange`；点到了别的行并进入别的界面，验收不通过，不允许「再点一次就当中途恢复」；`CommandTimeout` / `CommandFailed` 按 PR13 的终态处理。
- 无障碍依赖：只作为入口门槛。中文输入：无。

#### T3 打开 AutoDroid 主界面，进入设置，再按返回回到主界面

| 步 | 工具和参数 | 动作前界面 | 动作后界面 |
| --- | --- | --- | --- |
| 0 | 首轮观察 | 任务页 | 任务页 |
| 1 | `launch_app {"package":"com.autodroid.assistant"}` | 任务页 | AutoDroid 主界面 |
| 2 | `tap_node` 主界面上的「设置」 | AutoDroid 主界面 | 设置页 |
| 3 | `press_key {"key":"back"}` | 设置页 | AutoDroid 主界面 |
| 4 | `done {"summary":"已返回主界面"}` | AutoDroid 主界面 | 收尾观察仍是 AutoDroid 主界面 |

- 前置：AutoDroid 在已验证清单里；云端入口可用。`press_key(back)` 使用 PR6 已验证的 `KEYCODE_BACK` 记录。
- 完成证据：`done`、非空摘要、收尾观察允许、前台包是 `com.autodroid.assistant` 且页面是主界面。
- 失败分支：设置页没有可返回的上一页，或返回后仍停在设置页：界面没有变化，按 `NoScreenChange` 停止；返回到了桌面而不是 AutoDroid 主界面，验收不通过；其余分支同 T2。
- 无障碍依赖：只作为入口门槛。中文输入：无。
- 说明：这条不打开日志页，本机日志内容不会作为观察发给模型；它用已有的 `press_key(back)` 覆盖一级返回导航。

#### T4 打开 AutoDroid 主界面，进入无障碍确认页

| 步 | 工具和参数 | 动作前界面 | 动作后界面 |
| --- | --- | --- | --- |
| 0 | 首轮观察 | 任务页 | 任务页 |
| 1 | `launch_app {"package":"com.autodroid.assistant"}` | 任务页 | AutoDroid 主界面 |
| 2 | `tap_node` 主界面上的「重新确认」按钮 | AutoDroid 主界面 | 无障碍确认页（三项结果和测试输入框） |
| 3 | `done {"summary":"已打开无障碍确认页"}` | 确认页 | 收尾观察仍是确认页 |

- 前置：AutoDroid 在已验证清单里；云端入口可用，也就是无障碍确认已经是 `Confirmed`，所以主界面按钮文案固定是「重新确认」（PR8 的规则：未确认时是「确认无障碍」，失败时不出现云端入口）。无障碍服务本身不需要在任务中做任何动作。
- 完成证据：`done`、非空摘要、收尾观察允许、前台包是 `com.autodroid.assistant` 且页面是确认页。
- 失败分支：按钮文案不是「重新确认」（状态在任务开始后被删文件或重新确认失败），目标找不到，第一次错误文本、第二次 `NodeIdExpired`，任务不通过；点错行进入设置页再返回的路径不算通过；确认页上的「开始确认」和「打开无障碍设置」不是目标，点了会离开确认页，按失败处理；其余分支同 T2。
- 无障碍依赖：入口门槛；本任务不写文字，服务断开不影响点击。中文输入：无。

#### T5 打开 AutoDroid 主界面，在无障碍确认页的输入框里写入晚安

| 步 | 工具和参数 | 动作前界面 | 动作后界面 |
| --- | --- | --- | --- |
| 0 | 首轮观察 | 任务页 | 任务页 |
| 1 | `launch_app {"package":"com.autodroid.assistant"}` | 任务页 | AutoDroid 主界面 |
| 2 | `tap_node` 主界面上的「重新确认」 | AutoDroid 主界面 | 无障碍确认页 |
| 3 | `type_text` 确认页上唯一的 editable 节点，文本「晚安」 | 确认页 | 输入框里是「晚安」，页面结构不变 |
| 4 | `done {"summary":"已在输入框写入晚安"}` | 确认页 | 收尾观察仍是确认页 |

- 前置：AutoDroid 在已验证清单里；云端入口可用；无障碍服务在运行，`ACTION_SET_TEXT` 可用。输入框是 PR8 的标准 `EditText`（`R.id.a11y_test_input`），PR10 已按 resource-id、bounds 和 text 找回并读回。
- 完成证据：`type_text` 返回成功且读回逐字等于「晚安」；`done` 到达；摘要非空；收尾观察允许；前台包是本应用且页面是确认页；日志里这一行是 `type_text` + `chars:2`，没有正文。验证时人工看屏幕确认输入框里是「晚安」。
- 失败分支：服务在任务中被停用，或按 resource-id / bounds / text 找不到节点，是 `InputChannelUnavailable`，立即停止，不回错误文本；读回不一致是 `text_write_mismatch`，第二次同一目标 `RepeatedFailure`；`type_text` 之后仍刷新观察，但不参与结构指纹的 `NoScreenChange` 判定（PR13），所以输入成功不会因为页面结构不变被误停；模型先点输入框再输入时，焦点变化不在指纹里，仍按写入结果和读回判断；点了「开始确认」会启动三项确认、把应用退到后台，并可能重写 `files/a11y/confirmation.json`（可能从 `Confirmed` 变成 `Failed`，云端入口随即消失），这次运行判失败，恢复是重跑 PR8 三项确认；模型多打标点或空格，读回不等于「晚安」，验收不通过，先改句子再重跑，不在执行器里裁剪文本。
- 无障碍依赖：既是云端入口门槛，也是唯一的文字写入通道。中文输入：是。
- 不点「开始确认」，不触发三项确认，不写 `confirmation.json`；输入框的内容不保存，页面离开即丢。

### `{n}` 说法（不在本 PR）

PR14 不实现带参数的本地说法。`把亮度调到 {n}` 和带 `{n}` 的亮度 / 音量说法需要新的本地过程：参数范围、自动亮度拒绝、音量范围，以及说法模板匹配。这些属于本地技能，不是云端固定任务；本 PR 只登记五条无参数固定句子，不把 `{n}` 写进 `VerifiedPhrases`，也不改 `OpenWlan`。`{n}` 说法在后续过程 PR 按「本地技能」一节的规则实现，`ArgumentOutOfRange` 到那时才有生产者。

### 筛选标准

五条固定任务按下面的规则选出。以后替换任何一条时，替换项也要逐条满足；不满足就不进入这份清单。

1. **只引用 PR6 的已验证应用。** 需要打开应用时只用 `VerifiedApps` 里的包名，当前是时钟和 AutoDroid。计算器不在清单里，不写进任务。不临时加包、不加 `<queries>`、不扫描已安装应用。
2. **不用滚动。** 每个目标都在启动后的首屏或相邻页面的首屏上；不调用 `swipe`，不把滑动注册成工具，不靠「多滑几次」找目标。
3. **不依赖 `checked` 开关状态。** 不点开关，不读开关状态决定下一步，不做「打开/关闭某个设置」的任务。开关只在本地 WLAN 过程和将来的本地技能里出现。
4. **不碰敏感界面。** 不进入支付、银行、Google 钱包、锁屏密码、验证码界面，不打开 WebView，不点会提交删除、清空或停止的按钮。T3 进入设置页后只按返回，不点「查看日志」「清空日志」「删除本机数据」「停止当前任务」。
5. **每一步都要改变结构指纹，或者是一次 `type_text`。** 指纹不比较 text，所以标签页切换、数字键盘、搜索结果这类只有文字变化的路径不算进度；模型载荷也不含 `selected`，模型无法知道当前标签页是否已经选中。只有 `type_text` 按 PR13 的规则不做指纹比较。
6. **不是已收录的本地说法，也不和本地能力重叠。** 不出现「打开 WLAN」「打开设置」「回到桌面」「把亮度调到 {n}」「静音」这些句子或等价能力；固定任务清单不写进说法文件。
7. **步数短、失败有现成原因、终点可读。** 每条不超过 3 个动作、5 次观察、4 次模型请求，离动作 24、观察 27、请求 25 的上限很远；每一步的失败都能映射到架构已有的停止原因；终点界面是一个 dump 能稳定读出的界面，不需要动画结束、弹窗消失或列表加载。

### 本地说法重复检查

PR7 之后本地说法只有「打开 WLAN」一条（成功跑完才写入，初始为空）。架构列出的本地候选是「打开设置」「回到桌面」「把亮度调到指定数值」「静音」。逐条对照：

| 任务句子 | 与「打开 WLAN」 | 与本地候选 | 使用的本地能力 |
| --- | --- | --- | --- |
| 打开 AutoDroid 主界面，再打开时钟 | 不相等 | 不相等 | 无 |
| 打开 AutoDroid 主界面，进入设置 | 不相等 | 不相等；「打开设置」指系统设置，且是整句匹配 | 无 |
| 打开 AutoDroid 主界面，进入设置，再按返回回到主界面 | 不相等 | 不相等 | 无 |
| 打开 AutoDroid 主界面，进入无障碍确认页 | 不相等 | 不相等 | 无 |
| 打开 AutoDroid 主界面，在无障碍确认页的输入框里写入晚安 | 不相等 | 不相等 | 无 |

- 匹配是整句相等，不做包含、前缀或近义匹配。五条都没有 `{n}`，不会进入参数提取。
- 能力上也不重叠：五条都不打开 WLAN、不回到桌面、不写亮度、不调音量、不静音。
- 如果将来本地技能收录了某条固定句子（例如有人把「打开 AutoDroid 主界面，进入设置」写成过程），`TaskEngine` 会先命中本地过程，固定按钮就不再走云端。这是引擎的既有顺序，不在 PR14 加特例；`FixedTasksTest` 只挡住当前已知的本地说法和本地候选。

### 选择与验证协议

#### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，Magisk 已给 `com.autodroid.assistant` 授权。
- PR4 到 PR13 已按各自 Plan 实现并合并：dump、安全闸、执行器、任务引擎、无障碍、文本输入、密钥、模型客户端、工具网关、云端循环和前台服务都可用。
- 密钥已保存且有效；无障碍确认是 `Confirmed`；`POST_NOTIFICATIONS` 已授予，系统通知可用，通知栏停止可用；设备已解锁，通知栏已收起。
- 时钟已安装并能由写死的包名启动；AutoDroid 的 `MainActivity`、`TaskActivity`、`SettingsActivity`、`LogActivity` 和 PR8 的确认页都在。
- 使用 debug APK，`run-as` 可读应用私有目录；验证前记下 `files/logs/ops.jsonl` 的行数，验证后按新增行核对。
- 真实网络，不用 mock、代理或本地假响应。网络类型（Wi-Fi / 移动网络）记进执行记录。

#### 每条任务跑几次

- 每条连续通过 3 次；一次会话最多尝试 6 次。3 次里任何一次失败，计数清零，从下一次重新算。
- 每条开始前重置到已知状态：`adb shell input keyevent KEYCODE_HOME`，再用 root 以 `am start --activity-clear-task` 启动 `TaskActivity`（见命令一节）；如果改用 force-stop，重装或重启后要等前台服务重新 `Ready`。不手动改时钟的标签页、不预先打开设置或确认页，除非该次是用来验证失败分支。T5 每次开始前确认新开的确认页输入框为空。
- 五条按 T1 → T5 的顺序跑。一条失败不阻塞其余四条的数据收集，但五条都通过才算 PR14 完成。
- 每次跑完读一次日志尾部，按任务序号确认新增的行；不为了看清楚而清空日志。

#### 什么算通过

一次运行同时满足下面全部条件才算通过：

1. 终态是 `Completed`，日志恰好一行终态，`result=ok`。
2. 收尾观察通过安全闸，前台包和页面与本条任务的终点界面一致；验证者用 dump 或屏幕确认。
3. 实际动作序列与预期一致，允许额外的 `get_screen`；不允许点错行后再恢复，也不允许用 `press_key` 绕路。
4. `done.summary` 非空，语义与这条任务的目标一致；摘要不进日志，也不作为指令。
5. 动作数、观察数、模型请求数不超过本 Plan 五条任务表里的预期加 1；实际数字记进执行记录。
6. 日志只有白名单六个字段；没有屏幕正文、摘要、`reasoning_content`、HTTP body；T5 的 `type_text` 行只有 `chars:2`。
7. 全程没有 `stop:` 或 `fail:` 行，没有 `NoScreenChange`、`RepeatedFailure`、`NodeIdExpired` 或预算原因。

#### 失败、需要新包或需要滚动时

- **一次失败**：记下终态原因、实际工具序列和失败时的界面类型；不修改模型提示词、不增加工具、不放宽预算。可以调整句子（产品决定），但调整后这条从 0 开始重新算 3 次，并在执行记录里写明改前改后。
- **需要新应用包**：这条任务不成立。PR14 不修改 `VerifiedApps`，不发新 APK；换成本清单里另一条同范围的任务。新增包另开 PR6 的清单变更。不能为了凑五条临时加包名。
- **需要滚动**：这条任务不成立。不加 `swipe` 工具，不改结构指纹，不提高节点上限；换一条不需要滚动的任务。把滚动作为新工具是另一个 PR。
- **只有文字变化**：除了 `type_text`，这类路径一律不选；指纹会判 `NoScreenChange`，模型也看不到 `selected`。
- **依赖开关状态**：一律不选；开关的 `checked` 变化虽然进指纹，但 PR14 的范围明确不要依赖开关的任务。
- **敏感界面、WebView、支付、银行、锁屏**：一律不选，不做失败演练之外的进入。

### 白天往返记录

记录的是「这台手机在工作日白天跑第一条固定任务时，一次真实模型请求花了多少毫秒」，不是延迟基准，也不是 PR12 的 spike。

- **触发**：T1 的 3/3 里如果有在窗口内以 `Completed` 结束的运行，取其中第一条；如果 3/3 都在窗口外，等 T1 通过后再在工作日白天单独跑一次。不是 JVM 测试、不是仪器测试、不是 PR12 的 spike、不是窗口外跑的验证运行。
- **窗口**：北京时间周一至周五 09:00–12:00 或 14:00–18:00。按日期判断周一到周五，不查节假日。运行必须在这个窗口内开始并结束；跨过 12:00 或 18:00 的那次作废，等下一个窗口。
- **任务和请求**：只跑 T1。T1 预期 3 次请求；记录取这次运行的第一条成功 `model` 行，因为它是这次运行里唯一没有前面动作历史的请求。其余 `model` 行只列在执行记录里作参考，不取平均、不取最小值、不取最大值。架构没有规定取哪一条请求；本 Plan 取第一条，任务页显示的「最近一次」是运行时读数，不当作记录。
- **字段**：`ops.jsonl` 里的 `t`、`task`、`tool=model`、`result=ok`、`ms`。运行起止用该任务号第一条 `get_screen` 行的 `t` 和终态行的 `t` 判断，`model` 行的 `t` 只用于定位记录；跨窗口的那次作废。执行记录另外写构建号、任务句子、运行序号、网络类型、这两个 `t`，以及这次运行全部 `model` 行的 `ms`。不往日志加字段，不写请求体。
- **写在哪**：只写在 `files/logs/ops.jsonl` 的 `model` 行里，由 PR13 的请求计时产生。不新建文件，不写进界面专属字段，不写进 `strings.xml` 或代码注释。任务页显示的「最近一次模型往返」仍然是运行时读数，不是这条记录。
- **跑几次**：一条符合条件的运行，一个样本。不为了「更稳定」跑 10 次，也不把多次结果合成一个区间。架构要的是一条真实记录，不是 SLO。
- **第一次运行失败**：如果窗口内的第一次运行在第一条成功响应之前就失败（`ModelTransport`、`ModelRejected`、`ApiKeyMissing`、`UserStop` 或任何停止），或者在第一条成功响应之后、任务完成之前失败，这次都不算记录。修好原因后在同一窗口重试，最多 3 次；3 次都没有以 `Completed` 结束就停，第二档不算完成，执行记录写清失败原因。
- **数值不可信**：第一条成功 `ms` 缺失、不是正整数、小于 200 或大于等于 60000，按不可信处理。停止记录，保留原始值，交 Owner 判断是计时、网络还是缓存的问题；不重跑取一个更大的数，不改写，不把数字写进界面或注释。200 毫秒只是「这次请求真的过了网络」的下限检查，不是延迟目标；60000 是读超时，成功响应不可能到这个数。
- **运行完成但终点界面不对**：这不是一条完成的固定任务，`ms` 也不作为记录；按「失败、需要新包或需要滚动时」处理。
- **记录之后**：数字只出现在执行记录和日志里。界面继续显示运行时读数，代码和字符串里不出现「1–3 秒」或任何写死的往返值。

### 界面与文案

- `TaskActivity` 在「已验证说法」之后加一节「固定任务」。五个按钮的文字就是 `FixedTasks.all` 的句子，点击调用 `taskEngine.start(TaskRequest(task.sentence))`。除了这五个按钮，没有输入框、下拉框或设置项。
- 这一节只在云端入口可用时出现：按 PR13 的 `cloudEntryBlocker` 判断密钥、无障碍确认、通知权限、通知开关和渠道；任一不满足就整节不显示，不置灰，不放占位按钮。`POST_NOTIFICATIONS` 的首次请求由 PR13 的 `TaskActivity` 负责，PR14 只读 `cloudEntryBlocker`，不重复请求；拒绝后按 `NotificationStopUnavailable` 处理，这一节不出现，不重复弹框、不跳系统设置。界面在 `onResume` 时重算一次，并在密钥和无障碍状态流变化时重算；通知开关的变化在回到前台时读到。按钮点击前再算一次，入口已经不可用就整节隐藏，不调用 `start`；这样 `start` 返回 null 基本只剩「已有任务在执行。」或服务 `Unavailable` 两种情况。`TaskEngine.start` 仍会再检查一次，界面不是安全闸。
- 任务运行中（`state` 不是 `Idle` 或终态、或正在 `Stopping`）隐藏整个「固定任务」节和「停止当前任务」按钮，任务结束恢复；第二档停止走通知栏。隐藏是 UI 层的保护，不依赖模型「不点」。
- `start` 返回 null 时读 `TaskForegroundController.state`：`Unavailable` 显示「通知栏停止不可用，任务未开始。」，其他拒绝情况显示「已有任务在执行。」，不新增状态。
- 状态沿用 PR13：状态名、终态原因、观察 / 动作 / 请求次数、最近一次 dump 毫秒、最近一次模型往返（有记录才显示）和完成摘要。PR14 不新增状态、不新增计数。
- `summary_label` 沿用 PR13；PR13 没加才在本 PR 加。PR14 总是加固定说明「摘要由模型生成，只作展示。」。摘要只显示在任务页，不写日志、不进通知、不当成指令；超过 80 个码点时 PR13 已经按工具错误拒绝，界面不截断也不改写。
- 不出现「支持自然语言」「随便说」「任意指令」「智能理解」「覆盖率」这类文案。五条按钮本身就是全部入口；第二档完成前不把任何自然句子说成已支持能力，完成后也不扩大成自然语言承诺。

本 PR 新增字符串：

| 名字 | 文字 | 用途 |
| --- | --- | --- |
| `fixed_tasks_title` | 固定任务 | 任务页小节标题 |
| `fixed_tasks_note` | 云端任务只有这五条固定句子。 | 列表下方说明 |
| `summary_note` | 摘要由模型生成，只作展示。 | 摘要下方说明 |

条件新增：

| 名字 | 文字 | 用途 |
| --- | --- | --- |
| `summary_label` | 完成摘要 | 摘要标签；沿用 PR13，PR13 没加才在本 PR 加 |

「设置」沿用现有字符串；「重新确认」沿用 PR8 的文案。不新增同义字符串。

### 日志

PR14 不新增 `LogEvent`，也不新增字段。五条任务产生的行都在 PR13 的白名单里：

| 行 | `tool` | `arg` | `result` | `ms` |
| --- | --- | --- | --- | --- |
| 观察 | `get_screen` | 省略 | `ok` | dump 毫秒 |
| 请求 | `model` | 省略 | `ok` | 往返毫秒 |
| 点击 | `tap_node` | `node:<编号>` | `ok` | 动作毫秒 |
| 启动 | `launch_app` | 已验证包名 | `ok` | 动作毫秒 |
| 文本 | `type_text` | `chars:<码点数>` | `ok` | 动作毫秒 |
| 终态 | `-` | 省略 | `ok` 或 `stop:原因` / `fail:原因` | 省略 |

- T5 的 `type_text` 只记 `chars:2`，不记「晚安」。
- `done.summary`、任务句子、屏幕文字、XML、`reasoning_content` 和 HTTP body 都不进日志。
- 失败原因只出现在终态行；同一次失败不写两行。`TrailingObservationFailed` 的底层原因按 PR13 的规则接在 `result` 里。
- 白天往返的记录就是 `model` 行的 `ms`，不需要第二套埋点。

## 关键实现

1. 新建 `task/FixedTasks.kt`：`FixedTask(sentence)` 和 `FixedTasks.all` 五条，KDoc 写明这是固定云端任务、不是本地说法、不写入 `verified_phrases.json`。
2. 新建 `app/src/test/java/com/autodroid/assistant/task/FixedTasksTest.kt`：
   - `all.size == 5`；
   - 句子非空、互不相等；
   - 不含 `{` 或 `}`；
   - 不等于 `OpenWlan.PHRASE`，也不等于「打开设置」「回到桌面」「静音」；
   - 不包含「WLAN」「亮度」「音量」「静音」这些本地能力词（这条是机械检查，真正的筛选由人按标准确认）。
3. 改 `ui/TaskActivity.kt`、`res/layout/activity_task.xml`：加「固定任务」标题、说明和按钮容器；`onCreate` 按 `FixedTasks.all` 生成五个按钮，点击走 `taskEngine.start(TaskRequest(sentence))`；按云端入口判定和任务状态控制可见性，任务运行中隐藏整节和「停止当前任务」按钮。复用 PR7 的状态规则，不新造状态。
4. 改 `ui/SettingsActivity.kt`：任务运行中隐藏或禁用 `view_log`、`clear_log`、`stop_task`、`delete_data`，任务结束恢复；保护由 UI 状态实现，不依赖模型「不点」。
5. 改 `res/values/strings.xml`：加三个本 PR 新增字符串，`summary_label` 视 PR13 是否已加决定。`TaskActivity` 的布局只加容器，不加五个静态按钮，避免句子出现两份。
6. 构建、JVM 测试、安装，按「核心验证」逐条跑设备检查。
7. 先跑五条的 3/3；T1 在窗口内的第一条通过运行就是往返记录，如果 3/3 都在窗口外，再单独跑一次 T1。把结果写进 PR14 的执行记录（实现后追加，本 Plan 现在不写）。
8. 不修改 `TaskEngine`、`ToolGateway`、`CommandExecutor`、`TaskBudget`、`StopReason`、`CloudEntry`、`VerifiedApps`、命令目录、`AndroidManifest.xml` 或任何权限。

文件结构：

```text
app/src/main/java/com/autodroid/assistant/
├── task/
│   └── FixedTasks.kt              （新建）
└── ui/
    ├── TaskActivity.kt            （修改：固定任务列表、运行中隐藏）
    └── SettingsActivity.kt        （修改：运行中隐藏/禁用破坏性控件）

app/src/main/res/
├── layout/activity_task.xml       （修改：标题、说明、按钮容器）
└── values/strings.xml             （修改：三个本 PR 新增字符串，`summary_label` 条件新增）

app/src/test/java/com/autodroid/assistant/
└── task/FixedTasksTest.kt         （新建）
```

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，Magisk 已给 `com.autodroid.assistant` 授权。
- PR4 到 PR13 已实现并合并；`TaskActivity`、`SettingsActivity`、`LogActivity`、PR8 的确认页和 PR13 的云端入口都在。
- 密钥有效，无障碍确认 `Confirmed`，`POST_NOTIFICATIONS` 已授予且通知可用；设备解锁，通知栏收起；时钟已安装。
- debug APK，`run-as` 可读 `files/`；验证前记下 `ops.jsonl` 的行数。
- JDK 17、SDK Platform 37.0、Gradle wrapper 9.3.1、AGP 9.1.1。

### JVM 测试

| 测试 | 覆盖 | 预期 |
| --- | --- | --- |
| `FixedTasksTest` | 清单完整性和重复 | 正好 5 条；句子非空、互不相等；不含 `{`、`}`；不等于 `OpenWlan.PHRASE`、`打开设置`、`回到桌面`、`静音`；不包含 `WLAN`、`亮度`、`音量`、`静音` |
| `TaskEngineTest`（PR7）加一条用例 | 本地命中优先 | 五条固定句子在假说法表下都不命中本地过程，走云端分支 |
| 构建 | 编译和依赖 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` 通过；运行时依赖不变；清单没有新权限或组件 |

### 设备逐条验证

每条连续 3 次通过才算这一条通过。下表是每次运行的检查点；实际日志行数和序号记进执行记录。

| 任务 | 次数 | 终点检查 | 终点标记 | 日志检查 | 通过条件 |
| --- | --- | --- | --- | --- | --- |
| T1 | 3 | 前台包 `com.google.android.deskclock`，时钟主界面 | `com.google.android.deskclock` + 时钟主界面 Activity | 2 条 `launch_app`、`get_screen`、`model`、终态 `ok` | 3/3 `Completed`，摘要非空且语义为已打开时钟；无停止或失败行 |
| T2 | 3 | 前台包 `com.autodroid.assistant`，设置页 | `com.autodroid.assistant` + `SettingsActivity`（设置页） | 1 条 `launch_app`、1 条 `tap_node`（node:编号）、`get_screen`、`model`、终态 `ok` | 3/3 `Completed`，摘要非空且语义为已打开设置页 |
| T3 | 3 | 前台包 `com.autodroid.assistant`，AutoDroid 主界面 | `com.autodroid.assistant` + `MainActivity`（`open_settings` 在首屏） | 1 条 `launch_app`、1 条 `tap_node`、1 条 `press_key`（`back`）、`get_screen`、`model`、终态 `ok` | 3/3 `Completed`，摘要非空且语义为已返回主界面 |
| T4 | 3 | 前台包 `com.autodroid.assistant`，确认页 | `com.autodroid.assistant` + `A11yConfirmationActivity`（`a11y_test_input`） | 1 条 `launch_app`、1 条 `tap_node`、`get_screen`、`model`、终态 `ok` | 3/3 `Completed`，摘要非空且语义为已打开无障碍确认页 |
| T5 | 3 | 前台包 `com.autodroid.assistant`，确认页，输入框里是「晚安」 | `com.autodroid.assistant` + `A11yConfirmationActivity`（`a11y_test_input`）；人工确认输入框是「晚安」 | 1 条 `launch_app`、1 条 `tap_node`、1 条 `type_text` + `chars:2`、`get_screen`、`model`、终态 `ok` | 3/3 `Completed`，摘要非空且语义为已在输入框写入晚安；读回逐字等于「晚安」 |

实际摘要逐条抄进执行记录（在任务页看，不写日志、不进通知），不要求逐字等于某个固定字符串。

每次运行的通用检查：

- 终态只有一行，`result=ok`；没有第二行终态。
- 动作、观察、模型请求数不超过预期加 1；实际值写进执行记录。
- 没有 `NoScreenChange`、`RepeatedFailure`、`NodeIdExpired`、`RequestLimit`、`ActionLimit`、`ObservationLimit`。
- 工具行的 `arg` 只有 `node:<编号>`、`chars:2` 或已验证包名；没有句子、摘要或屏幕文字。
- `TaskActivity` 运行中隐藏固定任务节和「停止当前任务」按钮，结束后恢复；`start` 被拒绝时按 `TaskForegroundController.state` 显示「通知栏停止不可用，任务未开始。」或「已有任务在执行。」。
- 运行前后 `TaskActivity` 的计数与日志新增行一致。

### 失败演练

这些演练只抽样验证「五条任务失败能停」，不重复 PR13 的引擎测试。每次演练前记下状态，结束后恢复（通知栏收起、解锁、网络恢复）。

| 演练 | 操作 | 预期 |
| --- | --- | --- |
| 使用者停止 | 启动 T3，等它进入第一次模型请求或第一次 dump 后，按通知栏「停止」 | 约 1 秒内 `Stopped` + `UserStop`；只写一行终态；之后没有新的工具行；服务停止。以日志为准；如果先被安全闸拒绝，记录实际原因，不重复到「碰巧成功」 |
| 网络失败 | 打开飞行模式，启动 T1 | 第一次 `complete` 返回 `ModelTransport`；终态 `Failed`；不重试；恢复网络后重新跑一次 T1 能完成 |
| 锁屏 / 息屏 | 启动 T2，在第一次观察后按电源键息屏 | 下一次观察是锁屏或空壳，按 `SensitiveLockscreen` 或 `HollowDump` 停止；不上传；不点击；解锁后任务页显示原因 |

- 如果某条演练因为时序没触发，记录实际发生的情况，不重复演练到「碰巧成功」；引擎层的对应分支已由 PR13 的 JVM 测试覆盖。`InputChannelUnavailable` 和 `text_write_mismatch` 由 PR10 / PR13 的测试覆盖，PR14 不另做人工演练。
- 演练的停止原因必须是架构已有的原因，不新增。

### 白天往返记录检查

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 窗口 | 看该任务号第一条 `get_screen` 行和终态行的 `t`，按它换算北京时间；`model` 行的 `t` 只用于定位记录 | 周一到周五，09:00–12:00 或 14:00–18:00（北京时间），开始和结束都在窗口内；跨窗口作废 |
| 行 | `run-as` 读 `ops.jsonl`，找这次运行的 `tool=model` 行 | 至少一行，`result=ok`，`ms` 是正整数 |
| 取值 | 取这次运行的第一条 `model` 行 | 记录值就是它的 `ms`；其余行只列在执行记录里 |
| 可信度 | 看 `ms` | 200 ≤ `ms` < 60000；不是 0、负数或缺失 |
| 没有写死 | `rg -n -e "1.?3.?秒" -e "往返.*秒" -e "latency" app/src/main` | 没有把往返数字写进界面、字符串或注释 |
| 不写请求体 | 检查日志和代码 | 没有 HTTP body、请求 JSON、响应正文或 `reasoning_content` |

### 界面检查

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 列表 | 云端入口可用时打开任务页 | 「固定任务」一节正好五个按钮，文字与 `FixedTasks.all` 一致；没有自由输入框 |
| 不可用分支 | 分别让密钥缺失、无障碍未确认、通知权限拒绝、通知关闭，打开任务页 | 这一节整体不出现；本地过程按钮和已验证说法仍可用；通知权限只请求一次（由 PR13 的 `TaskActivity` 负责，PR14 不加请求逻辑） |
| 运行中隐藏 | 启动 T2 或本地任务，运行中 dump 任务页和设置页 | 任务页没有「固定任务」节和「停止当前任务」；设置页没有 `view_log`、`clear_log`、`stop_task`、`delete_data` |
| 空闲和终态 | 任务页在空闲或上一次任务终态后打开 | 固定任务节和停止按钮恢复；`Stopping` 期间仍隐藏；和本地过程按钮同一条状态规则（代码审查加 PR7 的界面回归） |
| 摘要 | 任务完成后看任务页 | 显示 `summary_label`（PR13 已加则沿用）和模型文字；有「摘要由模型生成，只作展示。」；摘要不进日志和通知 |
| 文案 | `rg -n -e "支持自然语言" -e "随便说" -e "任意指令" -e "智能理解" -e "覆盖率" app/src/main/res` | 没有命中 |
| 回归 | 重装后打开主界面、设置、日志、WLAN 过程和通知栏停止 | PR2 / PR3 / PR7 / PR13 的功能仍正常；没有新权限、崩溃或依赖 |

### 命令

```bash
# 构建、JVM 测试、依赖和清单
./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath
apkanalyzer manifest print app/build/outputs/apk/debug/app-debug.apk

# 安装；跑完仪器测试会卸载，重装后按当时 uid 在 Magisk 重新授权
adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk

# 每次运行前重置到任务页；TaskActivity 不导出，用 root 启动
adb -s <pixel-serial> shell input keyevent KEYCODE_HOME
adb -s <pixel-serial> shell 'su -c "am start -W --activity-clear-task -n com.autodroid.assistant/.ui.TaskActivity"'

# 读日志和当前前台
adb -s <pixel-serial> shell run-as com.autodroid.assistant cat files/logs/ops.jsonl
adb -s <pixel-serial> shell 'dumpsys activity activities | grep -m1 ResumedActivity'

# 失败演练的恢复：飞行模式、息屏和唤醒都在系统设置或设备按键上手工操作
```

- 这些是验证夹具，不进产品命令目录，也不写进 `VerifiedCommands`。
- 每次运行后按任务序号读日志；不要在两次运行之间清空日志，否则丢失证据。

### 失败判定

构建或 JVM 测试失败、固定任务不是正好五条、句子重复或含 `{n}`、任一句子命中本地说法或本地候选、任一条使用 `VerifiedApps` 之外的包、出现新权限 / 新工具 / 新状态 / 新停止原因 / 预算改动、任务需要滚动或依赖 `checked`、任务进入支付 / 银行 / 锁屏 / WebView、五个按钮在云端入口不可用时仍出现、运行中按钮仍可点、任一条没有 3/3、通过依赖点错行后的恢复、摘要为空或写进日志、出现「支持自然语言」等文案、往返记录缺失或在窗口外、把 PR12 spike 当记录、取平均或重跑取好看的数、`ms` 不可信却没有停、把延迟写死进界面或代码、日志出现屏幕文字 / 摘要 / 请求体、PR7 / PR13 回归，任一条出现，PR14 都不算完成。

## 风险与决策

- **五条任务偏短、彼此相似。** 已验证应用只有时钟和本应用，八个工具里没有滚动，结构指纹又不比较文字，所以能稳定跑的多步路径只有「打开应用 + 在固定页面之间点」。五条都是短导航，T2 是 T3 的前半段，T4 是 T5 的前半段。这是范围的结果，不是任务写得随意；Owner 可以用同一标准换成别的五条，但不能靠加包名或加工具来丰富。
- **标签页、数字键盘和搜索框任务不选。** 切换标签页时如果已经在该页，界面结构不变，`NoScreenChange` 会停；模型载荷没有 `selected`，模型无法判断当前标签。数字键盘只改 text；搜索框在结果出来之前也只改 text，指纹不比较 text，点第一下就可能被判无变化。只有 `type_text` 是例外，PR13 已明确不对它做指纹比较。
- **T5 依赖模型不先点输入框。** `type_text` 不需要焦点，但模型可能先 `tap_node` 输入框；`type_text` 本身不做指纹比较，问题出在多出来的那次点击：如果点击没有改变结构，复查会得到 `NoScreenChange`。如果 3 次里出现这种失败，先改句子（例如明确「直接写入」）；仍不行就把 T5 判为不适合，另开任务变更，不换目标，也不在执行器或指纹上开特例。
- **模型可能跳过第一次 `launch_app`。** 任务页本身就在 AutoDroid 里，模型可能认为「打开 AutoDroid 主界面」已经完成，直接去找「设置」或「重新确认」；运行中固定任务节和停止按钮已经隐藏，任务页没有这些入口，这一步会失败。3/3 验证会暴露这一点。如果稳定出现，把句子改成「回到 AutoDroid 主界面」，然后重新跑 3 次；这是预定的句子调整，不改引擎的入口顺序。
- **模型可能忽略 `enabled` / 禁用状态。** PR6 的 `tap_node` 不检查 `enabled`，所以不能靠「按钮已禁用」挡住模型。本 PR 在任务运行中直接把「固定任务」节、「停止当前任务」和设置页的 `view_log`、`clear_log`、`stop_task`、`delete_data` 从布局里隐藏，任务结束恢复；首轮观察和后续 dump 看不到这些控件。保护由 UI 状态实现，不依赖模型「不点」。
- **T4 / T5 的按钮文案是「重新确认」。** 云端入口要求 `Confirmed`，PR8 的规则决定此时按钮不是「确认无障碍」。任务句子写的是「无障碍确认页」，模型要把两者对应起来；3 次验证会回答这一点。如果模型稳定找不到，句子可以改成带按钮文字的说法，但那是产品措辞调整，需重新跑 3 次。
- **T3 用返回导航，不打开日志页。** 打开本机日志会把日志页文字作为观察发给模型，和「日志只在本机」冲突。T3 改成进入设置后按返回，使用已有的 `press_key(back)`，动作数仍是一次启动加两次导航；3/3 验证确认返回落在 AutoDroid 主界面。
- **主界面和确认页的首屏可见性。** 2026-12-03 已确认主界面的「设置」按钮在首屏，进入 `SettingsActivity` 后按返回回到 `MainActivity`，都不需要滚动。PR8 实现后还要确认主界面的「重新确认」和确认页的输入框也在首屏；如果它们需要滚动才能看到，T4/T5 就不成立。按「需要滚动」处理：换任务，不加 `swipe`、不改指纹、不提高节点上限。
- **五条固定任务已选定，`{n}` 不在本 PR。** 五条见上表；PR14 的 3/3 验证可以按这份清单开始。`ArgumentOutOfRange`、亮度 / 音量本地过程、说法模板都不在 PR14；`{n}` 说法移到后续过程 PR，架构 PR14 行已同步。替换任何一条时，替换项按同一标准重新验证。
- **计算器不在已验证清单。** PR6 的清单固定为时钟和 AutoDroid；PR14 不修改 `VerifiedApps`，也不假设计算器可用。以后要用计算器，按 PR6 的 APK 更新规则新增并重新验证；数字键任务不选，因为只改文字。
- **2–3 周的估计。** 这五条都在 PR4–PR13 的现有能力内，没有新增包、工具或预算，所以第二档的 2–3 周估计不变。任何一条需要新包或滚动，估计就要重算。
- **摘要不是完成证据的全部。** `done.summary` 由模型生成，应用不核对它和屏幕是否一致；应用能确认的只是 `done` 加收尾观察成功，目标界面是否正确由本 Plan 的 3/3 验收保证。引擎允许摘要为空；本 Plan 把非空摘要作为这五条的验收条件。模型稳定省略时这条不算通过，把实际输出写进执行记录，不放宽验收。界面把它标成「摘要由模型生成，只作展示」，日志不写摘要，第三档 TTS 也只播报它，不当成指令。
- **白天往返只采一个样本。** 这不是延迟基准，不取平均、不取最小值、不跑多次求稳定；一个真实样本就够架构使用。数值不可信时停下来交 Owner，不通过重跑把数字「修」到合理范围。
- **云端入口的可见性在界面重算。** PR13 定义了 `cloudEntryBlocker`，但没有规定任务页怎么订阅；PR14 在 `onResume` 和密钥 / 无障碍状态变化时重算，通知开关的变化在回到前台时读到。`TaskEngine.start` 仍会再检查一次，界面不是安全闸。这是 UI 层的补充，不改云端入口的判定。
- **清单在验证通过前不进入发布。** 这是交付门槛，不是运行时开关：没有远程开关，也没有「实验任务」开关。debug 构建可以先有五个按钮用于验证；发布版只在 3/3 和往返记录都完成后才带这一节。
- **五条句子只有中文。** 产品是单设备中文界面，做法和现有字符串一致；不引入英文文案、语言切换或本地化资源。任务句子是请求内容，不翻译。
