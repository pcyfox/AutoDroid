# AutoDroid 无障碍观察（延后，可选）Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 9 — 无障碍观察（延后，可选）」、Key Decision 21，以及正文的「概述」「总体结构」「屏幕模型」「延迟预算」「风险」（R13）「可观察性」「数据存放、保留与删除」；`Observation`、`ObservationStore`、`ScreenDumper` 以 `doc/plans/tech-plan/2026-12-03-pr4-dump-perception.md` 为准，`SafetyGate`、`withoutNotificationText`、`NODE_LIMIT` 以 `2026-12-03-pr5-safety-gate.md` 为准，服务声明和最小读取接口以 `2026-12-03-pr8-accessibility-confirmation.md` 为准；启动数据来自 PR14 的执行记录；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：AutoDroid Owner（待指定）
- 日期：2026-12-03
- Related Coding Plans：无（本 Plan 只记录延后与启动条件；启动时另写实现 Plan）

## 背景

架构把前两档的观察来源定死为 dump。PR9 不是第二档的前置条件，而是第二档跑通之后的候选优化：只有实测表明 dump 是主要瓶颈，或者坐标点击的成功率不够，才按一次有数据支撑的改动引入。当前版本不实现这条快照观察路径，也不把「快照没有可用节点才 dump」写进主路径。

2026-12-01 到 2026-12-02 的测量让这个优化看起来有希望，但还不足以启动：亮屏锁屏 dump 2.390 秒、2.380 秒，解锁后 launcher 3.460 秒；无障碍读取本身是 10–20 毫秒量级，launcher 30 节点 3–9 毫秒，设置首页 109 节点 6–23 毫秒。设置首页加完整树标志后 109 个节点，接近 dump 的 112 个。这些都是单次测量，不是五条任务的耗时占比和点击成功率；模型往返在本机还没测，PR13 / PR14 也还没交付。因此在 PR14 记录真实数据之前，不能断定 dump 是主要瓶颈。

本机已确认设置 Internet 页的 `com.android.settings:id/switchWidget` 在无障碍树里找不到，加完整树标志后也一样；这类屏幕只能继续 dump，覆盖验证不能把「非空」当成完整界面。

## 启动数据

统计窗口是 PR14 的五条固定任务。T1–T5 每条至少 3 次完整运行，共至少 15 次。T1 没有 `tap_node`，T2–T5 的预期路径各一次，所以 15 次运行按预期是 12 次 `tap_node`；门槛按 12 次写，不再写 30 次。实际执行记录要写总运行数和 `tap_node` 总数，模型多点的运行也计入；样本超过 12 次时按实际总数统计，不能把不同口径混在一起。

合格运行：有终态行，且至少一条 `get_screen` 行。`Completed`、`Stopped`、`Failed` 都算合格运行，分开统计；门槛 B 的停止运行也来自合格运行。只统计目标 Pixel 8（shiba，SDK 37）和构建 `CP3A.261005.005`，不额外限定工作日窗口；PR14 的白天往返按它自己的窗口记录。

| 项 | 定义 |
| --- | --- |
| 指标 A：dump 耗时占比 | 每次合格运行的 dump 占比 = 这次任务里所有 `get_screen` 行的 `ms` 之和 ÷ 从第一条 `get_screen` 行的 `t` 到终态行的 `t`。取所有合格运行占比的中位数；另取所有 `get_screen` 行的 `ms` 中位数。 |
| 指标 B：坐标点击成功率 | 合格运行里 `result=ok` 的 `tap_node` 行中，动作后到达该任务写明的预期界面或预期状态的比例；所有合格运行合计计算。预期界面或状态来自 PR14 的任务定义，不新增运行时字段。 |
| 启动门槛 A（建议值） | `get_screen` 的 `ms` 中位数 ≥ 2000 毫秒，且 dump 占比中位数 ≥ 50%。两个都满足才算 A 成立。 |
| 启动门槛 B（建议值） | 坐标点击成功率（合计）< 90%，且至少 2 次合格运行在同一任务最后一次 `tap_node` 之后以 `NoScreenChange` 或 `RepeatedFailure` 停止。两个都满足才算 B 成立。 |

- 命令本身失败的 `tap_node` 不进入点击成功率；按现有 `CommandFailed` / `CommandTimeout` 处理，那是执行器或构建问题。
- 指标 B 的「到达预期界面或状态」用动作后的下一次观察或人工屏幕确认记录，与 PR14 任务表的动作后界面对比；`ops.jsonl` 只提供点击次数和 `result=ok`。记录不写控件文字、XML 或截图。
- 指标 A 的分母是任务耗时的下界：第一条 `get_screen` 之前还有检查设备和说法匹配，但那一段不在日志里，所以算出的占比略偏高；贴近 50% 时先增加样本，不直接按四舍五入过线。
- 度量汇总和启动/取消决定都写进本 Plan 的执行记录；PR14 只提供五条任务的运行数据，不承担 PR9 的记录义务。

## 安全约束

- 快照必须覆盖安全节点：`password=true` 的节点、命中支付词表的 `text` / `contentDescription`、`element:lockscreen`、通知栏标记（`notification_stack_scroller` / `expandableNotificationRow`）、每屏的 `packageName` 集合和节点总数。任何一项在 dump 里有、快照里缺，这一屏记 `dump-only`，运行时缺一个返回 `Incomplete` 并回退一次 `ScreenDumper.read()`；缺一个就不能当成 `Success` 交给 `SafetyGate`。
- 覆盖验证先用只读的 `readRaw()`（或等价的仪器读取入口）直接取快照，再产出覆盖表；生产读取器只在覆盖表之后写。生产读取器遇到未知屏幕、`dump-only`、缺必需节点或服务断开都返回 `Incomplete` / `Unavailable`，调用方用一次 dump，不新增停止原因。
- 覆盖表按构建号绑定，只能存 resource-id；没有 resource-id 的必需节点直接让这一屏记 `dump-only`。覆盖表不存 XML、控件文字或截图；如果以后要存最小页面标记，必须在启动时的实现 Plan 里写清存放位置和删除方式。
- 安全闸仍是终局：快照观察被 `SafetyGate` 拒绝时按原因停止，不为「换一个来源再看看」回退 dump。

## Owner 和退出条件

- Owner：AutoDroid Owner（待指定）。Owner 未指定前，两个门槛都是「建议值」，不能当成已确认的验收标准。
- 启动决定由 Owner 在本 Plan 的执行记录里写明：日期、构建、A/B 的原始数字、覆盖结论和决定；没有这条记录就不启动。
- 启动时另写一份实现 Plan，写文件表、读取器、覆盖表、测试和回退；本 Plan 不承载这些细节。
- 退出条件：PR14 的执行记录完成后 30 天内没有启动或取消决定，PR9 标记为取消；重新评估需要新的 Plan，不在这份文件里续写。

## 不做的事

- 不写代码，不改 `AndroidManifest.xml`、`res/xml/accessibility_service_config.xml` 或无障碍服务的两个完整树标志；不加权限、service、进程、前台服务、停止原因、任务状态或日志字段。
- 不把快照变成第二档主路径：PR10–PR14 不依赖 PR9，第二档验收继续 dump-only，`get_screen` 仍走 dump。
- 不改 PR10 的 `type_text` 目标映射；不做无障碍点击、手势、滚动、按键注入、文本写入或截图。
- 不把「快照可用」变成任务开始、云端入口或中文输入的前置条件；不重复三项确认，不配置或关闭 Scene。
- 不在本 Plan 里写测试表、启动后验证表或回退表；这些只在启动后的实现 Plan 里出现。

## 执行记录

执行日期：2026-12-03。执行环境：Pixel 8（shiba，`38291FDJH00BSK`），系统 `CP3A.261005.005`，SDK 37。

### 实现

无代码改动。本 Plan 只记录延后决定；按「不做的事」一节，没有修改 `AndroidManifest.xml`、无障碍服务配置、`TaskEngine`、`StopReason`、`type_text` 目标映射或任何感知代码。

### 验证结果

| 检查 | 结果 |
| --- | --- |
| 代码改动 | `git status --short` 无源码改动；PR10–PR14 的计划仍以 dump 为唯一观察来源 |
| 启动门槛 A | 未评估：PR14 的五条固定任务尚未实现，没有 dump 耗时占比和 `get_screen` 中位数样本 |
| 启动门槛 B | 未评估：没有 15 次合格运行和 `tap_node` 成功率数据 |
| Owner 决定 | 无：Owner 未指定，两个门槛仍是建议值 |

### 偏差与记录

- PR4–PR8 已落地，感知仍只有 dump；PR9 不进入本轮实施，等 PR14 执行记录出来后再由 Owner 按门槛决定「启动」或「取消」。
- 退出条件（PR14 执行记录完成后 30 天内没有决定即取消）仍然有效，本轮不触发。
