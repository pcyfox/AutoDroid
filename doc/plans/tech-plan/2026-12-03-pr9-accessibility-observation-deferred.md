# AutoDroid 无障碍观察（延后，可选） Tech Plan

- Requirement：`doc/AutoDroid-应用架构.md` 的「PR Plan / PR 9 — 无障碍观察（延后，可选）」、Key Decision 21，以及正文的「概述」「总体结构」「一次任务的时序」「屏幕模型」「工具与模型协议」（`get_screen`）「延迟预算」「风险」（R13）「可观察性」「数据存放、保留与删除」；`ScreenNode`、`Observation`、`ObservationStore`、`ScreenDumper` 以 `doc/plans/tech-plan/2026-12-03-pr4-dump-perception.md` 为准，服务声明和最小写入接口以 `doc/plans/tech-plan/2026-12-03-pr8-accessibility-confirmation.md` 为准，观察边界以 `doc/plans/tech-plan/2026-12-03-pr5-safety-gate.md` 为准；上游为 `doc/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 只记录延后与启动条件，不合并实现）

## 背景

架构把前两档的观察来源定死为 dump。PR9 不是第二档的前置条件，而是第二档跑通之后的候选优化：只有实测表明 dump 是主要瓶颈，或者坐标点击的成功率不够，才按一次有数据支撑的改动引入。当前版本不实现这条快照观察路径，也不把「快照没有可用节点才 dump」写进主路径。

2026-12-01 到 2026-12-02 的测量让这个优化看起来有希望，但还不足以启动：

- 亮屏锁屏 dump 2.390 秒、2.380 秒，解锁后 launcher 3.460 秒；一次 10 步的云端任务大约 30 秒以上。整段是否由 dump 主导，要看 PR14 的实测。
- 无障碍读取本身是 10–20 毫秒量级：取活动窗口并遍历，launcher 30 节点 3–9 毫秒，设置首页 109 节点 6–23 毫秒。
- 设置首页不加完整树标志时只有 33 个节点，加 `flagIncludeNotImportantViews` 和 `flagRetrieveInteractiveWindows` 后 109 个，接近 dump 的 112 个；键盘弹出时 `rootInActiveWindow` 仍是应用窗口，不是输入法窗口。
- 同一次实测里，设置 WLAN 页的「启用 WLAN」开关在 dump 里是 `android.widget.Switch`（`checked` 可读），无障碍树里两个窗口都找不到它，加完整树标志后也一样。这是 R13，也是本 Plan 把逐屏覆盖放在启动条件里的原因。

这些数字来自单次测量，不是五条任务的耗时占比和点击成功率。模型往返在本机还没测；在 PR14 记录真实往返之前，不能断定 dump 是主要瓶颈。PR13 才会出现完整的云端循环，PR14 才会跑五条固定任务并记录白天往返。PR4、PR5 和 PR8 目前也只有 Tech Plan，代码还没进仓库。因此本版不做快照，先把「什么数据会改变决定」写清楚。

本 Plan 不是实现承诺。未启动时，它不产生代码、不产生服务配置改动，也不改变 PR10 的 `type_text` 目标映射。

## 核心目标

1. 本版保持延后：第二档继续用 dump-only 跑通五条任务，仓库不加快照代码、不给无障碍服务加两个完整树标志、不改 PR10，也不把「快照可用」变成任务、云端入口或中文输入的前置条件。
2. 把启动写成可判定条件：PR14 跑完后用 dump 耗时占比和坐标点击成功率判断是否有必要，再用逐屏覆盖、回退行为和 Owner 决定做门槛；启动后快照只替换第二档云端循环观察调用点的生产者，仍走同一个 `Observation`、`SafetyGate`、`ObservationStore` 和日志，不成为第二条主路径。

## 核心设计

### 本版的状态与边界

- PR9 在架构的 PR 表里仍是「延后，按实测」。它不按编号顺序执行：PR10 到 PR14 先做，PR9 等到 PR14 的数据再判断；PR10 到 PR14 不依赖 PR9。
- PR13 的 `get_screen` 在第二档仍走 dump，PR9 不参与第二档验收；启动是第二档之后的独立改动。
- 本 Plan 不修改架构文档，也不修改 PR10；本版不写代码、不改 `AndroidManifest.xml` 或 `res/xml/accessibility_service_config.xml`、不新增权限、service、进程、前台服务、状态、停止原因或日志字段。
- 本版唯一交付是这份 Plan。启动后在 Plan 末尾追加执行记录；不启动时在 PR14 的执行记录里写一行结论，说明指标没有过门槛。
- 启动范围默认只覆盖第二档云端循环的观察调用点；第一档本地过程仍直接调用 `ScreenDumper`，不经过快照读取器。要把快照用到第一档，另做一次数据评估，不在本 Plan 的默认范围里。这条默认范围需 Owner 确认。
- 下面说的「启动 PR9」指开始实现这条快照路径，不是启动应用或启用无障碍服务。
- 架构说 PR9「延后或取消」。本 Plan 选延后：数据不够就一直不启动，效果等同取消，但不提前写死「永远不做」。

### 启动度量

统计窗口是 PR14 的五条固定任务。每条至少跑 3 次完整运行，共至少 15 次；其中至少 30 次已执行的 `tap_node`。只统计目标 Pixel 8（shiba，Android 17 / SDK 37）在工作日 09:00–12:00、14:00–18:00 的运行，构建是 `CP3A.261005.005`。样本不足就继续跑，不降低样本或阈值。

| 项 | 定义 |
| --- | --- |
| 指标 A：dump 耗时占比 | 每次运行的 dump 占比 = 这次任务里所有 `get_screen` 行的 `ms` 之和 ÷ 从第一条 `get_screen` 行的 `t` 到终态行的 `t`。取所有合格运行占比的中位数；另取所有 `get_screen` 行的 `ms` 中位数。 |
| 指标 B：坐标点击成功率 | 日志里 `result=ok` 的 `tap_node` 行中，动作后到达该任务写明的预期界面或预期状态（例如 `checked` 变化）的比例；所有合格运行合计计算。预期界面或状态来自 PR14 的任务定义，不新增运行时字段。 |
| 建议门槛 A | `get_screen` 的 `ms` 中位数 ≥ 2000 毫秒，且 dump 占比中位数 ≥ 50%。两个都满足才算 A 成立。 |
| 建议门槛 B | 坐标点击成功率（合计）< 90%，且至少 2 次任务运行在同一任务最后一次 `tap_node` 之后以 `NoScreenChange` 或 `RepeatedFailure` 停止。两个都满足才算 B 成立。 |

这两组数字是建议值。架构只写「dump 是主要瓶颈」和「坐标点击成功率不够」，没有给数值；Owner 确认前，它们只作为评估门槛，不是已确认的决定。命令本身失败的 `tap_node` 不进入点击成功率；那是执行器或构建问题，按现有 `CommandFailed` / `CommandTimeout` 处理。

记录分三层，不新增日志字段：

1. 原始行在 `files/logs/ops.jsonl`。`get_screen` 行有 `ms`，`tap_node` 行有 `ms`，终态行有 `result`；任务号把同一次运行的行串起来。字段仍是 `t`、`task`、`tool`、`arg`、`result`、`ms`。
2. 汇总写在 PR14 的 Tech Plan 执行记录里：每条任务的运行次数、`get_screen` 次数、中位 dump 毫秒、任务耗时下界的中位数、dump 占比、`tap_node` 次数、到达预期界面或状态的次数、点击成功率、终态原因分布。表里不写控件文字、XML 或截图。
3. 启动决定写在本 Plan 启动后的执行记录里：日期、构建、A/B 的原始数字、覆盖结论、Owner 的决定。不启动时，PR14 的执行记录写一行「PR9 未启动：指标未过门槛」。

任务页上的「最近一次 dump 耗时」和「最近一次模型往返耗时」只是实时视图，不是这份统计的来源。统计只用日志行。

指标 A 的分母是任务耗时的下界：第一条 `get_screen` 之前还有检查设备和说法匹配，但那一段不在日志里，所以算出的占比略偏高。记录里写明这一点；如果结果贴近 50%，先增加样本，不把略高的数字当成已过门槛。

决定由 Owner 做，当前 Owner 待定。实现者只负责按上面的口径汇总，不按阈值自动开工；Owner 没有明确决定时保持未启动。

### 启动条件

触发只是必要条件，不是充分条件。下面五条全部成立才启动：

| 条件 | 要求 |
| --- | --- |
| 触发 | A 或 B 成立。两组都成立时，先解决对任务完成影响更大的那一项，不合并成一次大改。 |
| 覆盖 | 快照在造成 A/B 的屏幕上通过逐屏覆盖验证。如果瓶颈屏幕是 `dump-only`（例如 WLAN 页），启动解决不了测得的问题，不启动。 |
| 回退 | 服务断开、树不完整和 dump 也失败的分支在设备上验证通过；回退不新增停止原因。 |
| 决定 | Owner 在记录里写明启动决定、日期、构建和两个指标。没有写明就不启动。 |
| 顺序 | PR10 到 PR14 已交付，PR9 不改变它们的验收；PR9 不因编号小就插到 PR10 前面。 |

### 逐屏覆盖验证

覆盖验证是启动前的人工/设备检查，不是运行时猜。步骤固定：

1. **列屏。** 从 PR14 的五条任务路径里列出每一次 `get_screen` 和 `tap_node` 所在的屏幕，记录前台包名和一个稳定的页面标记（标题文字或 resource-id）。同一屏的不同状态（开关开/关、键盘弹出/收起）分开列。
2. **同状态双采。** 在同一构建、同一屏幕、没有动画的状态下，用 `ScreenDumper` 取一次 dump，再用快照读取器取一次快照。记录先后顺序、键盘状态和两次读取之间屏幕有没有变化；变了就重来。
3. **列必需节点。** 对每一步，列出任务真正要用的节点：目标节点的 resource-id，或 text / content-description；它最近的可点击祖先；任务会读的 `checked` / `enabled`。这些就是这一屏的必需节点。
4. **逐项比对。** 快照必须包含每一个必需节点，身份一致，bounds 非空，bounds 中心落在 dump 对应节点的 bounds 内（或四边差不超过在设备上确认过的容差）；任务用到的 `clickable`、`checked`、`enabled`、`editable`、`packageName` 必须一致。少一个必需节点，这一屏就是 `dump-only`。
5. **给结论。** 结论只有两种：`snapshot-ok`（快照可用）和 `dump-only`（这一屏只用 dump）。只有全部必需节点都在，才是 `snapshot-ok`。节点数相等、树非空、看起来差不多，都不算完整。记录屏名、构建、dump 节点数、快照节点数、缺失的必需节点、bounds 差、结论和时间；不把 XML 或控件文字放进仓库。
6. **运行时再查一次。** 快照读取器按当前屏幕查覆盖表。表里没有这一屏，或结论是 `dump-only`，返回 `Incomplete`，调用方用 dump；结论是 `snapshot-ok` 时，读完快照还要再核对必需节点，少一个也返回 `Incomplete` 并用 dump。覆盖表是允许清单，不是提示。
7. **WLAN 反例。** 设置 Internet 页的 `com.android.settings:id/switchWidget` 是必需节点。2026-12-02 的无障碍树在活动窗口和另一个窗口里都没有它，加两个完整树标志后也没有；这一屏是已知反例，如果五条任务经过它，按协议记成 `dump-only`，即使不经过，也不把它当成快照可用的例子。以后构建若把开关放进无障碍树，重新跑这套协议再改表，不猜。

覆盖表按构建号绑定，和命令目录一样。构建号不符时快照路径整体停用，走 dump；不把旧构建的覆盖结论搬到新构建上。

### 可选设计草图

启动后从无障碍节点生成和 PR4 相同的 `Observation`。复用与新增分开列：

| 复用 | 来源 | 用途 |
| --- | --- | --- |
| `ScreenNode`、`Observation`、bounds 类型、`isHollow` | PR4 | 同一个屏幕模型和空壳判定，不新建快照专用类型 |
| `ObservationStore`、`observationId`、父编号规则 | PR4 | 同一个当前观察和编号有效期 |
| `ScreenDumper` | PR4 | 回退来源，以及所有 `dump-only` 屏幕的唯一来源 |
| `TextInputService`、`AccessibilityTextInput.isConnected()`、`rootInActiveWindow()` | PR8 | 同一个无障碍服务；不新建第二个 service，也不建第二个进程 |
| `SafetyGate`、`withoutNotificationText`、`NODE_LIMIT` | PR5 | 同一套安全判定、锁屏去文字和节点上限；快照不绕过闸门 |
| `TaskEngine` 的观察调用点、观察预算、`get_screen` 日志行 | PR7 / PR13 | 同一个状态机和事件流；不改状态、工具或预算 |

| 新增 | 说明 |
| --- | --- |
| 服务配置的两个标志 | 在现有 `TextInputService` 使用的 `res/xml/accessibility_service_config.xml` 里加 `flagIncludeNotImportantViews` 和 `flagRetrieveInteractiveWindows`；保留 `flagReportViewIds`、`canRetrieveWindowContent="true"` 和现有事件类型 |
| 快照读取器 | 建议命名 `AccessibilitySnapshotReader`，放在 `perception`；读节点、填 `ScreenNode`、从 1 起编号、保留父编号 |
| 快照结果 | 建议 `SnapshotResult`：`Success(observation)`、`Unavailable`（服务不可用）、`Incomplete`（树不完整或屏幕未验证） |
| 覆盖表 | 建议 `SnapshotCoverage`，构建号绑定的只读表；每屏记必需节点和 `snapshot-ok` / `dump-only` |
| 测试 | JVM 的字段映射、结果分支、覆盖表和安全闸对照；设备上的覆盖、回退和五条任务 |

具体行为：

- **服务。** 只改现有服务的配置，不新增 service、不申请普通权限。`onAccessibilityEvent` 仍为空，快照由任务在需要观察时主动读，不靠事件回调攒树。服务未连接时返回 `Unavailable`，不崩、不等待。
- **节点映射。** 字段和 PR4 一样：`id`、`text`、`resourceId`、`bounds`、`clickable`、`checkable`、`checked`、`editable`、`focused`、`selected`、`enabled`、`password`、`packageName`、`contentDescription`、`parentId`。不新增 `source`、`class` 或 `visible` 字段。`observationId` 仍由感知层的一个计数器分配，快照和 dump 共用，不建第二个计数器。
- **窗口。** 先读 `rootInActiveWindow()`；只有覆盖表要求的必需节点在活动窗口里找不到时，才用 `getWindows()` 读其他交互窗口，合并成一份节点列表。合并后的观察仍只算一次，仍过安全闸和 `NodeLimit`。是否按 `isVisibleToUser` 过滤，按逐屏对照 dump 的结果决定并写进覆盖表，不在运行时猜。
- **调用点。** 只改第二档云端循环的观察调用点：先调用快照读取器；读取器按当前屏幕查覆盖表，`snapshot-ok` 返回 `Success`，`dump-only`、不认识的屏幕或缺必需节点返回 `Incomplete`，服务断开返回 `Unavailable`。调用方只在 `Success` 时使用快照，其余情况调用一次 `ScreenDumper.read()`。之后仍是 `SafetyGate.assess`、`withoutNotificationText`、`ObservationStore.replace`、预算和日志，顺序不变。第一档本地过程仍直接调用 `ScreenDumper`。
- **PR10。** 不改。`type_text` 仍按当前观察里的 resource-id、bounds 和 text 在无障碍树里找回节点，仍只做 `ACTION_SET_TEXT`；快照只改变 `ScreenNode` 从哪来，不改变目标映射，也不新增点击。

### 回退与失败

| 情况 | 结果 | 行为 |
| --- | --- | --- |
| 服务未连接，或 `rootInActiveWindow()` 为 null，或读取抛异常 | `Unavailable` | 调用方用 `ScreenDumper.read()` 一次；任务继续，不新增停止原因 |
| 快照树非空，但屏幕不在覆盖表里 | `Incomplete` | 用 dump；不把「有节点」当成可用 |
| 快照树非空，但少一个必需节点 | `Incomplete` | 用 dump；这一屏的下一次运行仍按表判断，不临时猜 |
| 必需节点的 bounds 为空，或所有节点都没有包名 | `Incomplete` | 用 dump；不把缺字段的节点交给安全闸 |
| 快照是空壳 | `Incomplete` | 用 dump 再判一次；dump 也空壳才按 `HollowDump` 停止 |
| dump 也失败 | `DumpFailed` | 保持现有失败语义；不再回头试快照，不重试 |
| 安全闸拒绝快照观察 | 现有的 `SensitivePassword`、`SensitivePayment`、`SensitiveLockscreen`、`ScreenUnclear`、`NodeLimit` | 直接按原因停止；不为了「换一个来源再看看」而回退 dump。安全判定是终局，不是来源可用性问题 |
| 服务在任务中途断开 | 下一次观察 `Unavailable` | 下一次用 dump；任务能继续就继续，不崩、不补一次快照 |
| 同一屏频繁回退 | 覆盖表改成 `dump-only` | 在启动后的设备验证记录里，三次运行里回退两次就停用这一屏的快照，不让回退变成常态 |

预算和指纹的边界：

- 回退只产生一次观察。快照尝试失败后那次 dump 成功，观察预算只加一次；两次都失败时按现有失败路径处理，不把失败尝试记成观察。
- 日志仍只有 `get_screen` 一行和现有的 `ms`。快照成功时 `ms` 是快照耗时，回退时 `ms` 是那次 dump 的耗时；失败快照的等待时间算在任务总耗时里，不单列字段。来源由覆盖表和 `ms` 量级判断，日志不加 `source`。
- 结构指纹只在同一来源的连续观察之间比较。来源记在观察调用点的局部状态，不进 `ScreenNode` 或日志。快照和 dump 的节点集合可能不同，跨来源比较会把来源差异当成界面变化；跨来源那一步不判 `NoScreenChange`，`RepeatedFailure` 仍是同一目标第二次就停的后盾。这是有意的边界，需 Owner 确认。

### 为什么不成为第二主路径

- **一个契约。** 快照填的是同一个 `ScreenNode`，产出的是同一个 `Observation`，进的是同一个 `ObservationStore`，过的是同一个 `SafetyGate`。没有 `SnapshotObservation`、`SnapshotStore` 或第二套安全规则。
- **一次观察一个来源。** 快照和 dump 不在同一步同时使用，也不把两棵树合并成一份「更全」的观察；回退是替换，不是追加。预算、编号、日志都只记一次。
- **dump 仍是默认和回退。** 第一档继续只用 dump，本地过程不经过快照读取器；第二档验收时也只用 dump。快照只在第二档完成、数据过门槛、Owner 决定之后，替换已验证屏幕的生产者；未验证屏幕和 `dump-only` 屏幕仍走 dump。
- **没有运行时开关。** 不走设置项、不按任务挑来源、不远程切换。覆盖表是构建号绑定的只读表，来源由屏幕和表决定。
- **可拆除。** 如果快照路径删掉之后，状态机、工具、日志和安全闸都不用改，它就只是观察生产者；如果删不掉，说明它已经长成第二条主路径，设计错了。

### 非目标

- 不做无障碍点击：不调用 `ACTION_CLICK`、`performAction`、手势、滚动或按键注入。
- 不做文本写入：`ACTION_SET_TEXT` 仍只属于 PR8 / PR10 的文本通路；快照读取器只读。
- 不依赖云端：快照不联网、不要 API 密钥、不改模型协议，也不改变 `get_screen` 的工具结果形状。
- 不改 PR10 的 `type_text` 目标映射：resource-id、bounds、text 找回节点的规则不变。
- 不新增权限、service、进程、前台服务、麦克风、悬浮窗或截图。
- 不新增停止原因、工具、任务状态或日志字段。
- 不把「快照可用」变成任务开始、云端入口或中文输入的前置条件。
- 不改变第一档和第二档验收时的 dump-only 决定。
- 不建立时钟 resource-id 列表；没有同一次本机 dump 记下的具体 id 就保持为空。

## 关键实现

本版没有实现。以下只在启动后做，顺序固定；覆盖表没做出来之前不写读取器。

| 顺序 | 改动 | 约束 |
| --- | --- | --- |
| 1 | 按「逐屏覆盖验证」跑完五条任务的屏幕，产出覆盖表 | 先有表，再有代码；WLAN 页按 `dump-only` 记 |
| 2 | 在现有 `TextInputService` 的配置里加两个标志 | 不加权限、不加 service、不加进程；PR8 的 `TextInputServiceConfigTest` 里两个标志为假的断言改成真 |
| 3 | 新建 `perception/AccessibilitySnapshotReader.kt`（建议名）和 `SnapshotResult` | 复用 `ScreenNode`、bounds 类型和父编号规则；编号从 1 起；和 dump 共用一个 `observationId` 计数器 |
| 4 | 新建 `perception/SnapshotCoverage.kt`（建议名） | 构建号绑定；每屏记必需节点和 `snapshot-ok` / `dump-only`；不存 XML 或控件文字 |
| 5 | 改第二档云端循环的观察调用点 | 先试快照；只有 `Success` 用快照，`Unavailable` / `Incomplete` 调一次 `ScreenDumper.read()`；第一档本地过程不改；不改 `TaskState`、工具、预算、日志字段 |
| 6 | JVM 测试和设备测试 | 字段映射、结果分支、覆盖表、安全闸对照、WLAN 回退、服务开关、五条任务 |
| 7 | 核对 PR10 | `type_text` 的文件和目标映射不动；没有点击、没有 `input text` |

## 核心验证

### 本版（未启动）验收

在 PR4 到 PR8 实现后开始执行；涉及 PR10 和 PR14 的行等对应 PR 交付后补跑。PR9 未启动时，这些检查必须仍然通过：

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 无快照代码 | 搜索 `AccessibilitySnapshotReader`、`SnapshotCoverage`、`SnapshotResult`、`getWindows`、`flagIncludeNotImportantViews`、`flagRetrieveInteractiveWindows` | `app/src/main` 里没有这些符号；`getWindows` 只允许出现在测试或 PR8 的说明里 |
| 观察来源唯一 | 读任务引擎的观察调用点和 `perception` | 每次观察都调用 `ScreenDumper.read()`；没有按屏分支、没有第二来源 |
| 服务配置 | `aapt2 dump xmltree --file res/xml/accessibility_service_config.xml app-debug.apk` | `accessibilityFlags` 只有 `flagReportViewIds`；没有两个完整树标志；没有点击、手势、按键过滤 |
| 服务回调 | 读 `exec/TextInputService.kt` | `onAccessibilityEvent` 为空；不读事件、不攒节点、不生成 `Observation` |
| 日志 | 拉 `files/logs/ops.jsonl` | 只有 `t`、`task`、`tool`、`arg`、`result`、`ms`；没有 `source`、`snapshot` 或节点文字 |
| PR10 | 对比 PR10 的文件和 `type_text` 映射 | 没有改动；仍按 resource-id、bounds、text 找回节点，仍只做 `ACTION_SET_TEXT` |
| 第一档 | 跑 WLAN 过程 | 全程 dump，终态 `Completed`；没有快照调用 |
| 第二档 | PR14 的五条任务 | 全程 dump；没有快照调用；日志和验收标准不变 |
| 清单 | `apkanalyzer manifest print`、`aapt2 dump permissions` | 没有新增权限、service、receiver、provider、前台服务 |
| 状态 | 架构 PR 表、本 Plan 和代码 | PR9 仍是「延后，按实测」；没有代码提交；本 Plan 没有执行记录 |

### 启动后验证

只有启动后才执行。覆盖验证是第一步，后面才是代码和设备测试：

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 覆盖表 | 按「逐屏覆盖验证」跑五条任务的屏幕 | 每屏有 `snapshot-ok` 或 `dump-only`；WLAN 页按已知反例处理，不记成 `snapshot-ok`；表里没有 XML 或控件文字 |
| 字段映射 | JVM 测试用合成的无障碍节点 | 15 个 `ScreenNode` 字段都对；父编号指对；多个顶层节点、多个窗口都能编号；空字段按 PR4 规则处理 |
| 结果分支 | JVM 测试假的服务和节点树 | 未连接为 `Unavailable`；空树、缺必需节点、未知屏幕为 `Incomplete`；完整树为 `Success` |
| 覆盖表分支 | JVM 测试构建号不符、未知屏幕、`dump-only`、`snapshot-ok` | 构建号不符全部走 dump；未知和 `dump-only` 返回 `Incomplete`；只有 `snapshot-ok` 返回 `Success` |
| 安全闸 | 用同一组合成节点分别构造 dump 和快照观察 | `SafetyGate.assess` 的原因一致；锁屏去文字后都不含 `android:id/title` 和 `android:id/text`；节点上限仍按全部节点算 |
| 服务配置 | 设备上查 `AccessibilityManager.getInstalledAccessibilityServiceList()` | 两个完整树标志都在；`flagReportViewIds` 还在；没有点击、手势、按键过滤 |
| 设置首页 | 同屏取 dump 和快照 | 快照约 109 个节点，dump 约 112 个；必需节点齐全；`Success` |
| WLAN 页 | 同屏取 dump 和快照 | 快照缺 `com.android.settings:id/switchWidget`；`Incomplete`；回退 dump；WLAN 过程仍 `Completed` |
| 服务断开 | 在系统设置里停用 AutoDroid 无障碍，再跑一条不需要 `type_text` 的任务 | 每次观察 `Unavailable`，用 dump；任务完成；不崩、不新增停止原因 |
| 服务恢复 | 重新启用后再跑同一条任务 | 已验证屏幕用快照，`ms` 在 10–20 毫秒量级；`dump-only` 屏幕用 dump，`ms` 在 2.4–3.5 秒量级；两种都能完成 |
| 第一档不回退 | 跑 WLAN 过程 | 全程 dump；没有快照调用；终态 `Completed` |
| 五条任务 | PR14 的五条任务各跑至少 3 次 | 终态和只用 dump 时一致；观察次数不因回退翻倍；日志字段不变；没有新的终态原因 |
| 安全拒绝 | 在密码页跑一条云任务；JVM 用合成节点让快照观察含 password=true | 两者都返回 `SensitivePassword`；快照路径不回退 dump；任务停止 |
| 点击和写入 | 代码检查和设备操作 | 快照路径没有 `ACTION_CLICK`、`performAction`、手势、按键、`ACTION_SET_TEXT` 或 `input text` |
| PR10 回归 | 在标准 `EditText` 上跑 `type_text` | 中文写入仍成功；`InputChannelUnavailable` 的分支不变；目标映射没改 |

启动后的失败判定：覆盖表缺屏或把 WLAN 页记成 `snapshot-ok`、非空被当成完整、缺必需节点仍继续、服务断开时崩溃或停任务、回退把观察预算加两次、日志多出字段、快照路径出现点击或文本写入、PR10 映射被改、第一档或第二档的 dump-only 验收被改、出现新的权限或 service，任一条出现，PR9 都不算启动成功，回到 dump-only。

## 风险与决策

- **两个门槛是建议值。** 架构只写「主要瓶颈」和「成功率不够」，没有数字。本 Plan 建议 dump 占比 ≥ 50% 且中位 dump ≥ 2000 毫秒、点击成功率 < 90% 且至少 2 次任务因点击后的停止原因失败；样本是每条任务 3 次、共 15 次、至少 30 次 `tap_node`。这些都要 Owner 确认，确认前不启动。
- **覆盖表是建议的实现方式。** 架构只要求逐屏验证覆盖，没有规定表结构。本 Plan 用构建号绑定的只读表加运行时必需节点复查，原因是运行时无法证明一棵树完整；没有表，代码只能靠「非空」猜，这正是 R13 要避免的。如果 Owner 更愿意只做一次性人工验证，那就要接受未知屏幕无法在运行时挡住，本 Plan 不推荐。
- **WLAN 页在本机构建上是 `dump-only`。** 两个窗口都没有 `switchWidget`，加完整树标志后也没有。以后构建若把开关放进无障碍树，重新跑协议再改表；不猜 id，也不把这一屏的失败当成读取器 bug。
- **服务是用户可关闭的。** 断开就回退 dump，不把快照变成前置。云端入口仍由 PR8 的 `confirmation.json` 和密钥决定；快照不参与这个门槛。
- **Scene 冲突不新增检查。** PR9 不重复三项确认，也不读、不配置、不关闭 Scene。服务断开时按 `Unavailable` 回退；这不会让任务停，只会让这一步变慢。
- **模型往返可能才是瓶颈。** 如果 PR14 的模型往返比 dump 长很多，指标 A 的占比会低，A 不成立；这种情况下快照省下的几秒不是主要问题，不启动。指标 B 也只看点击后的界面结果，不把模型错误算成点击失败。
- **占比有轻微偏高。** 分母从第一条 `get_screen` 开始，少了检查设备到第一次观察的一小段，所以算出的 dump 占比略高。记录里写明；贴近门槛时增加样本，不直接按四舍五入过线。
- **PR9 的编号不等于执行顺序。** PR9 排在 PR10 前面，但启动数据来自 PR13/PR14；本 Plan 明确 PR9 延后到第二档之后，PR10 到 PR14 不依赖它。这是架构 PR 表里的顺序歧义，不改表。
- **架构写「延后或取消」。** 本 Plan 选延后，但默认不启动；数据一直不过门槛就等同取消，不写占位代码，也不留空实现。
- **跨来源指纹不比较。** 快照和 dump 的节点集合可能不同，跨来源比较会误判 `NoScreenChange`。本 Plan 只在同一来源的连续观察之间比较，跨来源那一步靠 `RepeatedFailure` 兜底。这条需 Owner 确认。
- **快照失败没有新停止原因。** 服务断开、树不完整都是内部回退；只有 dump 也失败才是 `DumpFailed`。这样不扩停止原因表，也不让模型或界面看到「快照失败」这种实现细节。
- **启动后 PR8 的配置测试要改。** PR8 断言两个完整树标志为假，那是 PR8 的边界；PR9 启动后这两个断言要改成真。这是 PR8 明确留给 PR9 的扩展点，不是回归。PR10 的文件和目标映射仍不动。
