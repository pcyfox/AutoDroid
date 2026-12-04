# PR2 进程内 root shell 与不可用状态 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-02-pr2-root-shell-unavailable.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR 2」「进程与线程」「失败语义」「延迟预算」「首次使用检查」「Key Decisions」；PR3/PR7 的停止边界；`app/src/main/java/com/autodroid/assistant/` 的 `exec/RootShell.kt`、`exec/ShellRunner.kt`、`exec/ShellResult.kt`、`probe/DeviceProbe.kt`、`probe/DeviceStatus.kt`、`ui/MainActivity.kt`、`ui/StatusTexts.kt`、`AutoDroidApp.kt`、`res/values/strings.xml`、`res/layout/activity_main.xml`、`AndroidManifest.xml`；JVM/设备测试；libsu `core-6.0.0.aar` 的 `Shell`、`Shell.Builder`、`BuilderImpl`、`ShellImpl`、`MainShell`、`ResultFuture`、`JobTask`、`StreamGobbler` 字节码；Pixel 8 只读 `adb` 事实
- 日期：2026-12-03
- 本次没有改方案；用只读 `adb` 核对了 Pixel 8 的 `ro.build.display.id`、SDK、`getenforce`、`su --mount-master -c id` 和 Magisk `policies`，未重跑构建、测试或界面

## 概览

风险等级：中

计划把 PR2 收在进程内唯一 root shell、四态设备探针和固定检查清单上；libsu 6.0.0 的 Builder、超时、回退、`isRoot()`、`close()` 与重建设施和当前代码基本对得上，Pixel 8 的构建号、SELinux 和 root 域也核对通过。主要问题不是做多了，而是少做了当前架构在 2026-12-03 加进 PR2 的「重新检查设备」，以及停止关 shell 的线程仍写成调用线程；另外检查没有锁住 `Checking` 初值和真正的运行中取消。按启动路径可以讲通，但按当前架构的 PR2 验收还不完整。

## 问题清单

### 「重新检查设备」缺失，`check()` 也没有重入语义

- 位置：`doc/plans/tech-plan/2026-12-02-pr2-root-shell-unavailable.md` 的「DeviceProbe」「主界面」与「风险与决策」
- 问题：计划写「界面不提供重试按钮；授权后需要 force-stop 应用进程再重新启动」，并在风险里把「PR2 不提供应用内重新检查」当成已确认决定。当前架构的 PR 2 说明明确要求「提供『重新检查设备』，先把 `Shell.close()` 投到专用 IO 关掉缓存的非 root shell，再重跑探针」；「首次使用检查」还写「重新检查先 `Shell.close()`……否则……必须杀进程才能恢复」。架构状态行也写着「PR2 的重新检查待补」。计划与当前架构在这条用户路径上相反。计划里的 `DeviceProbe.check()` 只在最后写 `_status`，不在开始时置 `Checking`；如果按架构补重新检查，界面会在最多约 30–45 秒的构建期间继续显示旧的 `NoRoot`/`SelinuxNotEnforcing`，而架构要求「清单先显示『正在检查设备』」。计划也没有给「关闭缓存 sh」定义入口，只在风险里写「以后加重新检查要先 close()」。
- 风险：中；使用者在应用运行期间去 Magisk 授权后仍必须 force-stop 才能恢复，架构 PR2 的验收项没有对应机制和检查；`check()` 被 PR7 每个任务重跑时，`Checking` 状态也不会出现。
- 处理：必须改
- 修复：按架构补回「重新检查设备」：`MainActivity`/设备状态页提供入口；点击时在专用 IO（或 PR7 的 `stop` 单线程）`close()` 缓存 shell，先把状态置 `Checking`，再重跑 `deviceProbe.check()`，并防止并发重复检查。`DeviceProbe.check()` 开头置 `_status.value = Checking`，不要只靠构造初值。若确实要推迟，必须同步改架构 PR 2 条目和「重新检查待补」的状态，并把本计划标成 PR2 未完成，不能只在风险里写「已确认」。补一条 JVM 测试：先 `NoRoot`，再授权，重新检查期间看到 `Checking`，最后 `Available`。

### 停止关 shell 的线程与当前架构和 PR7 相反

- 位置：同文件「RootShell」第 3 步
- 问题：计划写「停止入口（PR3/PR7 接入）在调用线程 `Shell.close()`」。当前架构的「进程与线程」「失败语义」「延迟预算」都要求 `stop()` 在调用线程只记原因、置标志，把 `Shell.close()` 投到专用的单线程 `IO`，主线程立即返回；PR7 也定义了 `ShellCloser` 和专用 `stop` 调度器，`TaskEngine.stop()` 不在主线程关 shell。PR3 的停止按钮只设标志，不调用 `Shell.close()`；计划写「PR3/PR7 接入」会把 PR3 的边界也带错。
- 风险：中；按这句话实现会在停止时阻塞主线程，和架构「主线程立即返回」及 PR7 的 `ShellCloser` 契约冲突，停止/紧急停止的界面响应会变差。
- 处理：必须改
- 修复：改成「停止入口（PR7 接入）在调用线程记录原因并置停止标志，把 `Shell.close()` 投到专用 stop/IO 单线程；`exec` 返回 `cancelled = true`、`timedOut = false`」。PR3 只设停止标志，不关 shell。`exec` 现有的 `!shell.isAlive()` / `JOB_NOT_EXECUTED` 判据可以保留。

### 检查没有覆盖 `Checking` 初值和真正的运行中取消

- 位置：同文件「关键实现」第 7、9 条和「核心验证」；`app/src/test/java/com/autodroid/assistant/probe/DeviceProbeTest.kt`、`app/src/test/java/com/autodroid/assistant/ui/StatusTextsTest.kt`、`app/src/androidTest/java/com/autodroid/assistant/exec/RootShellTest.kt`
- 问题：`DeviceProbeTest` 的 7 条覆盖 `NoRoot`、`Available`、`Permissive`、`timedOut`、`cancelled`、非 0 和空 stdout，但没有一条断言 `DeviceProbe(...).status.value == Checking`；`StatusTextsTest.checking` 只检查资源 id 映射。执行记录也承认 `Checking` 没有在真机上截到，靠 `MainActivity` 的订阅实现保证。`DeviceProbe` 的初值或 `check()` 开头状态若被改坏，现有测试仍全绿。设备测试 `externalCloseCancelsRunningCommandAndNextCommandRebuilds` 先 `ensureRootShell()`，再等 `Shell.getCachedShell()?.isAlive()` 为真；这个 shell 在 `ensureRootShell()` 之后本来就已经 alive，随后的 `delay(1000)` 只是猜测 `sleep 20` 已经提交。关闭如果发生在命令真正开始执行之前（已经入队但还没执行，或 `exec` 还没 enqueue），这次调用仍可能通过 `shellDied()` / `JOB_NOT_EXECUTED` 返回 `cancelled = true`，测试照样通过，没有证明「正在跑的任务因流关闭结束」这条路径。
- 风险：中；PR2 的 `Checking` 和取消语义可以验证全绿而实际目标已坏；PR7 的停止取消依赖这条路径。
- 处理：建议修
- 修复：加 JVM 测试：`DeviceProbe` 构造后 `status.value == Checking`，假 `ensureRootShell` 挂起时仍为 `Checking`。设备测试不要用 `delay` 猜提交，改成可观察的提交标记，例如 `exec("touch <cacheDir>/started; sleep 20")`，轮询该文件存在后再 `close()`，并断言文件存在且结果为 `cancelled`；这样命令没跑起来时测试会失败。`StatusTextsTest` 继续只做资源映射，不替代状态测试。

## 正向亮点

- libsu 6.0.0 的关键事实与计划一致：`FLAG_MOUNT_MASTER` 为 2，`BuilderImpl.start()` 先试 `su --mount-master`、再试 `su`、最后回落 `sh`；每次 `ShellImpl` 构造用 Builder 的 `timeout` 等 `id`/`uid=0`；`Shell.Result.JOB_NOT_EXECUTED` 为 -1；`Shell.close()` 把状态置 -1 后 `MainShell.getCached()` 会清缓存并允许重建。这些不是凭记忆，已对照 `core-6.0.0.aar` 字节码。
- Pixel 8（shiba）、`CP3A.261005.005`、SDK 37、SELinux `Enforcing`、Magisk `0972f67d-alpha` 与计划一致；`su --mount-master -c id` 返回 `uid=0(root) ... context=u:r:magisk:s0`，Magisk `policies` 里当前安装 uid 10349 有 `policy=2`（计划里的 10347 是 12-02 的 uid，计划已写明重装会变）。计划明确说 `id` 不证明 `--mount-master`，这个 caveat 是对的。
- `RootShell` 用单线程 `root-shell` 调度器，`ensureRootShell()` 和 `exec()` 都 `withContext(dispatcher)`，主线程只启动 `appScope` 协程；`exec` 用 `enqueue` 加 `Future.get(15s)`，超时 `Shell.close()`，下一条命令重建；`!isAlive()` / `JOB_NOT_EXECUTED` 归为 `cancelled`。当前代码与计划的核心路径一致。
- 四态 `DeviceProbe`、`StatusTexts` 纯映射和 `MainActivity` 只绑定三个 `TextView` 的分层清楚；`strings.xml` 的 root/SELinux 固定说法与架构逐字一致，`Available` 说明为空，`NoRoot` 用 `%1$s` 传包名。
- 范围没有扩大：应用自身只执行 `getenforce`，没有通过 shell 做点击、`settings put`、`am start`、`setenforce`，没有日志或文件输出；7 条 JVM 探针测试、4 条文案测试和 3 条设备测试覆盖了主要成功与失败路径。

## 可选改进（非阻塞）

- `exec` 的 15 秒从 `future.get()` 才开始，不含前面的 `Shell.getShell()`。没有缓存 shell 时，libsu 每次构建尝试最多等 15 秒，三次最多约 45 秒；PR4 的 `read()` 明确不先 `ensureRootShell()`，如果 shell 已被关闭，这次调用可能先等构建再等命令。建议在计划/`ShellRunner` 注释里写清 15 秒只覆盖已拿到 shell 后的命令，或让 `exec` 的计时覆盖构建，并在 PR4/PR6 的契约里复核。待验证。
- `Shell.isAppGrantedRoot()` 的说法偏绝对：有 `su` 但还没确认 root 时返回 null；没有 `su` 时返回 false；一次失败构建调用 `setConfirmedRootState(false)` 之后也返回 false。计划只用它说明「不能单独判定」，不影响当前设计，但建议改成「有 su 但未确认时返回 null；没有 su 时返回 false」。
- 「未授权时检查中……最多约 30 秒」的上限不准确：`su --mount-master`、`su`、`sh` 三次构建尝试各自受 15 秒 Builder 超时约束，极端情况下是约 45 秒，不是 30 秒。写成「通常约 30 秒；`sh` 也超时则最多约 45 秒」更稳。
- 执行记录写「所有改动在工作区，未提交」「本地稿，尚未提交」，但 PR2 代码在 `bddbbe5`、计划在 `aacee1a` 已提交。若这是 12-02 的时点记录，建议改成「当时未提交」，避免和当前仓库状态冲突。
- 「未授权」验收写「Magisk 弹窗出现时点拒绝」；本机 Magisk Alpha 对新 su 请求直接拒绝，没有弹窗，执行记录也写了这一点。检查表可以改成「有弹窗则点拒绝；本机直接拒绝则记录拒绝」，让步骤和实际设备一致。
- `Checking` 的说明文字用「正在检查设备…」，架构正文写「正在检查设备」。省略号是文案细节，不影响状态；若要逐字对齐固定说法，可统一。

## 合并建议

修改后再合并

两个中风险必须改都落在当前架构和 PR7 已经写明的行为上：补回「重新检查设备」并把 `check()` 做成可重入，把停止关 shell 的线程改到专用 IO/stop 线程；再补上 `Checking` 和运行中取消的验证。改完这些句子，这份合并 Plan 才能按当前架构验收。
