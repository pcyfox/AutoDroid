# PR4 dump 感知与屏幕模型 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-03-pr4-dump-perception.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「进程与线程」「模块」「屏幕模型」「数据存放、保留与删除」「失败语义」「延迟预算」「API / 接口」「PR Plan / PR 4」；`2026-12-03-pr5-safety-gate.md`、`2026-12-03-pr6-verified-command-executor.md`、`2026-12-03-pr7-tier1-task-engine-wlan.md`、`2026-12-03-pr10-text-target-resolution.md`、`2026-12-03-pr13-tool-gateway-cloud-loop.md`；当前 `AutoDroidApp.kt`、`exec/RootShell.kt`、`ShellRunner.kt`、`ShellResult.kt`、`ui/MainActivity.kt`、`AndroidManifest.xml`、`app/build.gradle.kts`；设备只读核对（Pixel 8 `CP3A.261005.005`、`getenforce`、`u:r:magisk:s0`、`cache/probe.xml` 的属主 / 标签 / `run-as head`、`restorecon -n -v`）
- 日期：2026-12-03
- 本次没有改方案；没有运行 Gradle 或测试，只做了只读代码 / 文档核对和只读 `adb`（`su -c id/ls`、`run-as head`、`restorecon -n`），没有修改设备

## 概览

风险等级：中

方案把 PR4 收在 `perception` 包和 `AutoDroidApp` 一行启动清理里。dump 文件契约（`cacheDir/ui-dump.xml`、预删除、应用预创建、`finally` 删除、启动清理、不写 `/sdcard`、不解析 stdout）与架构一致；`ScreenNode` 的 15 个字段、`Bounds`、1..N 前序编号、`parentId`、`observationId` 生命周期与 API 段一致；`isHollow` 只有 PR4 一份定义，PR5 复用；`ScreenDumper.read()` 的 suspend、15 秒 `RootShell` 超时、`cancelled` / `timedOut` 映射、`finally` 删除和不依赖 `task` 也都符合边界。主要问题在验收和设备条件：手工可读性核对在命令块里的位置与检查表顺序相反，且「后面的设备测试」在命令块中已经先跑完；另外几处跨 PR 归属写错，预创建属主 / 标签的检查只记录不判定。设备上已有的 root 属主 `cache/probe.xml` 能被 `run-as` 读出，说明「应用读 root 写出的文件」这条关键未知比 Plan 写的更接近可解；应用删除 root 属主残留没有在本次只读核对中验证，Plan 的启动清理检查覆盖了这一步。

## 问题清单

### 手工可读性核对与 `connectedDebugAndroidTest` 的顺序自相矛盾

- 位置：`doc/plans/tech-plan/2026-12-03-pr4-dump-perception.md` 的「核心验证 / 检查表」的「命令与可读性」「真实 dump」「启动清理」三行，「核心验证 / 命令」的第一段、第二段和「命令形状和可读性单独核对」段，「核心验证 / 条件」
- 问题：检查表把「命令与可读性」放在「真实 dump」之前；命令块却在第一段先执行 `./gradlew :app:connectedDebugAndroidTest`（结束后应用会被卸载），第二段重装、重新授权并做启动清理检查，最后才执行 `run-as touch`、root `uiautomator dump`、`ls -lZ` 和 `run-as head`。紧接着写「核对完删掉这份文件，让后面的设备测试从干净状态开始」，但命令块后面已经没有设备测试。按检查表顺序执行与按命令块顺序执行会得到不同的顺序；手工核对是 Plan 里唯一直接验证 `cacheDir/ui-dump.xml` 由应用读出的步骤，不能靠后或省略。条件里也没有写「设备已解锁、亮屏、通知栏收起、`MainActivity` 在前台」；`ScreenDumperDeviceTest` 要断言 `AutoDroid` 标题和「设置」按钮，锁屏、息屏或通知栏覆盖时 dump 取不到这些节点，测试会失败。
- 风险：中；验收顺序不可复现，执行记录可能把设备测试和手工可读性核对混在一起，锁屏 / 息屏下设备测试会失败而误判 PR4
- 处理：必须改
- 修复：二选一，并保持检查表与命令块一致：把手工 `run-as touch`、root dump、`ls -lZ`、`run-as head` 和删除移动到第一段 `connectedDebugAndroidTest` 之前（第一次安装并授权后），删掉文件再跑设备测试；或者把手工核对明确改成设备测试后的独立核对，删掉「让后面的设备测试从干净状态开始」这句话，并把检查表的「命令与可读性」移到「真实 dump」之后。无论哪种，都在「条件」补上「设备已解锁、亮屏、通知栏收起，`MainActivity` 在前台」。

### 跨 PR 的 `type_text`、`ToolGateway`、模型载荷和 `HollowDump` 终态归属写错

- 位置：同文件「范围与边界」的「PR6 的命令目录和执行器」和「模型载荷的字段筛选是 PR5 / PR6 的事」；「空壳判定」的「`HollowDump` 的终态由 PR5 的安全闸给出」；「ObservationStore」的「PR6 的 `ToolGateway` 和 PR7 的 `TaskEngine`」
- 问题：`type_text` 在 PR10（PR6 Plan 明确不做），`ToolGateway` 在 PR13（PR6 只做 `CommandExecutor`），模型载荷的精简字段由 PR13 的 `tool/ScreenText.kt` / `screenText(observation)` 负责；PR5 只返回 `Deny(HollowDump)` 原因，终态行由 PR7 的 `TaskEngine` 写。类型本身没有冲突，PR5 / PR6 / PR7 / PR10 / PR13 对 `ScreenNode`、`Bounds`、`ObservationStore` 的消费也一致；但 Plan 把消费者指到没有这些职责的 PR，容易让 PR6 提前做 `type_text` 或网关，或让 `parentId`、bounds、password、packageName 的载荷过滤无人负责。
- 风险：中；跨 PR 契约的生产者 / 消费者错位，可能导致重复实现或字段泄漏
- 处理：建议修
- 修复：改成「`type_text` 属 PR10；`ToolGateway` 和 `screenText` 属 PR13；PR5 只返回原因，PR7 写终态」；「PR6 的命令目录和执行器」只保留 `tap_node`、`press_key`、`launch_app`、亮度、音量、前台包读取；模型载荷筛选明确写 PR13 的 `screenText`，并注明 `parentId`、bounds、password、packageName 不进入载荷。

### 预创建属主 / 标签和 fallback 的验收只记录、不判定

- 位置：同文件「dump 命令与临时文件」第 2 步；「可读性验证」；「核心验证 / 命令与可读性」；「启动清理」
- 问题：核心设计让应用预创建空文件，目的是让属主和 SELinux 标签属于应用、root 覆盖同一 inode；但手工核对的预期只有「退出 0，文件存在，应用 uid 可读」，只「记录属主、权限、标签」，没有要求属主是应用 uid 或标签与父缓存目录一致。若 `uiautomator dump` 重建 inode 变成 root 属主，应用仍可能读到（设备上已有 root 属主 `cache/probe.xml` 被 `run-as head` 读出的证据），这条检查仍会通过，但 Plan 的预创建前提没有被验证；`chcon` 一步也只说「设成应用缓存标签」，没有说明如何取得 `s0:c93,c257,c512,c768` 这类 MLS 类别。`restorecon -n -v` 在 magisk 域可以算出正确标签，实际 relabel 权限还未验证；Plan 有「两种兜底都不行就停」的停止条件，不会静默降级，这一点是对的。
- 风险：中；预创建 / 同 inode 的核心假设可能被 root 属主文件「能读」掩盖；启动清理对 root 属主 `ui-dump.xml` 的删除只由另一条 `echo` 检查覆盖，`uiautomator` 实际写出的文件没有单独验证删除
- 处理：建议修
- 修复：在手工核对里加预期：`ls -lZ` 的属主是应用 uid（例如 `u0_aNNN`），标签与 `cache` 目录一致；若允许 root 属主作为可接受回退，明确写「root 属主 + 0644 + 应用可读可删」也算通过，并记录 `chmod` / `restorecon` 的最终整行。`run-as head` 之后加一次 `run-as rm -f cache/ui-dump.xml`，验证应用能删除 `uiautomator` 实际写出的文件，而不只是启动清理里的 `echo` 文件。`chcon` 前先用 `ls -Z` 读父缓存目录的实际 context，或用 `restorecon` 计算，不猜标签。

## 正向亮点

- dump / 文件契约与架构逐条对齐：`cacheDir/ui-dump.xml`、固定名字、预删除、应用预创建、root 写同一 inode、`finally` 删除、启动清理、不写 `/sdcard`、不读 stdout / stderr、不提交真实 XML；设备上已有 root 属主 `cache/probe.xml` 被 `run-as head` 读出，`restorecon -n -v` 能从 magisk 域算出 `app_data_file:s0:c93,c257,c512,c768`，`ls -lZ`、`head -c`、`su --mount-master -c` 也都可用，关键未知比 Plan 写的更接近可解。
- 屏幕模型与 API 段精确一致：`ScreenNode` 15 个字段一个不多一个不少，`Bounds` 是 `perception` 的纯 Kotlin 值类型；真实 dump 没有 `editable` 属性而有 `android.widget.EditText`，支持按 class 推导的规则；编号 1..N 前序、父编号只留本地、`observationId` 不持久化；`Observation` 没有 `usable`，`isHollow` 只有 PR4 一份定义，PR5 明确复用。
- 线程与取消边界写对了：`read()` 是 suspend 且只在 `task` 或测试协程调用，不调用 `ensureRootShell()`；单条命令 15 秒；`cancelled` 映射 `Cancelled`，`timedOut` 映射 `Failed`，到 PR7 才是 `DumpFailed`；`finally` 删除覆盖成功、失败、取消和异常；`perception` 不依赖 `task`。
- 验证和范围控制得较实：JVM 测试用假 `ShellRunner` 和合成 XML，覆盖成功、非 0、超时、取消、无文件、空文件、坏 XML、编号、父编号、空壳和存储替换；设备测试在 `connectedDebugAndroidTest` 卸载应用后安排重装和重新授权；`run-as` 和 `su --mount-master` 的引号写法正确，`ls -lZ` / `head -c` 能用；没有新增运行时依赖、权限、组件、网络或无障碍。
- 简洁性没有明显问题：`DumpFile`、`DumpParser`、`ScreenDumper`、`DumpResult`、`ObservationStore` 都对应架构条目或 PR5 / PR6 / PR7 / PR10 / PR13 的直接消费面，没有把安全闸、任务引擎、工具网关或界面提前做进来。

## 可选改进（非阻塞）

- `perception.ScreenDumper` 依赖 `exec.ShellRunner`，而 PR6 的 `exec` 又依赖 `perception.ScreenNode` / `ObservationStore`，包级出现 `exec <-> perception` 循环；如果模块边界要求无环，可把 `ShellRunner` 抽到中立包，或在 `perception` 定义只含 `exec(command)` 的窄接口，但不影响本 PR 行为。
- `ScreenDumperTest` 覆盖的是 `ShellResult.cancelled`，没有覆盖协程 `CancellationException` 时 `finally` 删除临时文件；可加一条 `runBlocking` + `async` / `cancel` 的用例，或把「协程取消」从 Plan 的行为承诺里收窄。
- `DumpParser` 没有关闭 DTD / 外部实体。dump 由本机 root 写出且应用没有 `INTERNET`，风险低；仍可顺手设置 `disallow-doctype-decl` / `external-general-entities=false`，减少对解析器默认行为的依赖。
- `Bounds.centerX` / `centerY` 用整数除法，负数坐标向零截断；`android.graphics.Rect.centerX()` 向负无穷取整。PR6 点击中心时可能在同一负 bounds 上差 1 像素；若要严格对齐，用 `Math.floorDiv` 或写明允许的差异。
- `ScreenDumperDeviceTest` 断言标题和「设置」按钮时可能把节点文字带进失败信息；建议像 PR5 / PR10 一样写明失败信息只写编号、resource-id、计数和 bounds，不打印 text、contentDescription 或 XML。
- 启动清理检查用 `ls -l` 判断文件不存在，`ls` 对缺失文件返回非 0；建议用 `test -e` 或明确把 `ls: No such file` 当作预期输出，避免把检查脚本的非 0 退出码当成失败。
- 设备上已有的 `cache/probe.xml` 是 root 属主的旧 dump，本 Plan 的固定名字启动清理不会删它；它是评估残留而不是产品文件，验收前可单独清掉，不必扩大启动清理为目录扫描。

## 合并建议

修改后再合并

实现类型、dump 文件契约和 `perception` / `exec` / `task` 边界都能按原文落地，`ScreenNode`、`Bounds`、`ObservationStore` 和 `isHollow` 也与 PR5 / PR6 / PR7 / PR10 / PR13 一致；但手工可读性核对与 `connectedDebugAndroidTest` 的顺序、设备条件按原文自相矛盾，验收前需要先把检查表和命令块改成同一个可执行顺序。
