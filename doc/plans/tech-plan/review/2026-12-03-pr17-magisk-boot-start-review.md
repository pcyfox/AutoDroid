# PR17 Magisk 开机拉起 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-03-pr17-magisk-boot-start.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 17」「首次使用检查」「数据存放、保留与删除」「失败语义」的停止控制表、「安全与隐私」「可观察性」「交付与回滚」「与本机现状的边界」、Key Decisions 17、18 和 R12；`2026-12-02-pr1-minimal-project.md`、`2026-12-03-pr13-tool-gateway-cloud-loop.md`、`2026-12-03-pr15-floating-ball.md`、`2026-12-03-pr16-push-to-talk-tts.md`；当前 `AndroidManifest.xml`、`AutoDroidApp.kt`、`DeviceProbe.kt`、`RootShell.kt`、`OperationLog.kt`；Pixel 8 的只读 `getprop`、`dumpsys user`、`dumpsys trust`、`dumpsys package`、`appops get`、`am help`、`ls -lZ`；AOSP 的 `ActiveServices.java`、`ActivityManager.java`、`ActivityManagerShellCommand.java`
- 日期：2026-12-03
- 本次没有改方案；只做了只读源码、AOSP 和设备核对，没有安装/卸载、没有运行改状态的 `am` / `appops` / `pm` 命令、没有重启、没有运行 Gradle 或测试。

## 概览

风险等级：中

方案把 PR17 收在一个只含 `module.prop` 和 `service.sh` 的仓库外 Magisk 模块：等 `sys.boot_completed=1`、等 `pm path` 可见、一次 `am start-foreground-service`、条件式 `appops` / `pm grant`、固定 token 日志，以及两次开机、两次移除、包缺失和服务缺失两条失败注入的验证。范围、非目标、失败边界和跨 PR 契约总体清楚，可以作为实现依据。按原文实现仍有四处会直接影响验收：SELinux 标签预期与设备实际相反，设备端 `sh -n` 以 shell 身份读不到 `/data/adb`，用户未解锁 / direct boot 路径只有「延迟拉起可接受」但没有等待机制，权限写入的未授予分支没有设备验证。另有一条 PR13 控制器状态的跨 Plan 契约需要补。

## 问题清单

### 模块文件的 SELinux 标签预期与设备实际相反

- 位置：`doc/plans/tech-plan/2026-12-03-pr17-magisk-boot-start.md` 的「安装、更新、移除」第 100–105 行、「风险与决策 / 模块文件的 SELinux 标签」第 455 行、「核心验证 / 静态检查 / 文件属主与权限」第 357 行
- 问题：第 105 行写「期望的 SELinux 标签是 `u:object_r:magisk_file:s0`。实际标签用 `ls -Z` 记录；不一致时按设备实际值记录并按失败处理」。2026-12-03 在 Pixel 8 上只读核对：`/data/adb` 是 `u:object_r:adb_data_file:s0`，`/data/adb/modules` 是 `u:object_r:system_file:s0`；现有模块 `YetAnotherBootloopProtector`、`ViPER4Android-RE-AIDL`、`scene_systemless` 的 `module.prop`、`service.sh` 和子目录都是 `u:object_r:system_file:s0`，这些文件由 Magisk 安装并保留在 `/data/adb/modules`。按第 105 行的规则，手工 `cp` 到 `/data/adb/modules` 的文件如果是 `system_file`，会被判成失败；实现者要么违反 Plan 去 `chcon`，要么删掉本来可用的脚本。第 455 行又说「标签不对且脚本不执行时」才失败，和第 105 行的无条件失败不一致。
- 风险：中；一次正常安装会被 Plan 自己的检查判为失败，PR17 无法按原文验收，也可能诱导实现者做 Plan 明确禁止的 `chcon`。
- 处理：必须改
- 修复：把第 105 行的预期改成设备实际值 `u:object_r:system_file:s0`，或写成「记录实际标签，`system_file` 和 `magisk_file` 都接受」；统一第 455 行：标签只作为记录，只有 `service.sh` 在重启后没有执行（日志没有新的 `boot_script_start`）才判失败；不在脚本或安装步骤里 `chcon`。

### 设备端 `sh -n` 以 shell 身份读不到 `/data/adb`

- 位置：`doc/plans/tech-plan/2026-12-03-pr17-magisk-boot-start.md` 的「关键实现」第 325 行、「核心验证 / 静态检查 / 设备端语法」第 355 行、「核心验证 / 命令」第 416 行
- 问题：三处都写 `adb shell sh -n /data/adb/modules/autodroid_boot/service.sh`（第 416 行带 `-s <pixel-serial>`）。Pixel 8 上 `/data/adb` 是 `drwx------ root root`，`adb shell`（uid 2000）执行 `ls -ld /data/adb` 直接 `Permission denied`；`sh -n` 读不到文件，命令不会以 0 退出。Plan 的其它 `/data/adb` 命令（`mkdir`、`cp`、`ls -lZ`、`rm -rf`、`ls`）都用了 `su -c`，只有这一条漏了。
- 风险：中；设备端语法检查无法执行；实现者可能把它记成失败，或跳过而不记录，违反「安装前 `sh -n`，设备上再 `sh -n`」的验证。
- 处理：必须改
- 修复：改成 `adb -s <pixel-serial> shell su -c 'sh -n /data/adb/modules/autodroid_boot/service.sh'`；第 325、355 行同步。本机静态检查仍保留 `sh -n ../AutoDroid-magisk/autodroid_boot/service.sh`。

### 用户未解锁 / direct boot 路径只有「延迟拉起可接受」，没有机制或设备覆盖

- 位置：`doc/plans/tech-plan/2026-12-03-pr17-magisk-boot-start.md` 的「`service.sh` 序列」第 131–132 行、「风险与决策 / 锁屏用户状态没有本机结论」第 451 行、「核心验证 / 设备检查 / 锁屏阶段」第 368 行、「核心验证 / 条件」第 340 行
- 问题：脚本只等 `sys.boot_completed=1` 和 `pm path`，没有等用户解锁；应用不是 direct-boot aware（`AndroidManifest.xml` 没有 `directBootAware`，PR13 的 `TaskForegroundService` 也没有）。在凭据加密存储未解锁时，PackageManager 不解析非 direct-boot-aware 的服务，`am start-foreground-service` 返回 `Error: Not found; no service started.`；脚本按第 199–203 行写 `start=am_error` / `result=start_failed` 后 `exit 0`，不会重试，解锁后也没有任何东西再拉起服务。第 451 行说「若服务只在解锁后出现，记录为『延迟拉起』；……延迟拉起可接受」，但脚本没有等待或重试，这个分支只有在 Magisk 的 `service.sh` 恰好晚于用户解锁时才可能发生；它不能作为有安全锁设备的通用结论。第 368 行的「锁屏阶段不解锁」在本机也不是「CE 未解锁」：2026-12-03 只读核对 `dumpsys user` 显示 user 0 `State: RUNNING_UNLOCKED`，`dumpsys trust` 显示 `deviceLocked=0`，这台 Pixel 8 没有安全锁，`sys.boot_completed=1` 之前用户存储已可用；因此这次测试只能覆盖「锁屏显示但 CE 已解锁」，不能证明有安全锁的设备。
- 风险：中；在脚本先于解锁执行时，有安全锁的设备会失败，Plan 的「延迟拉起可接受」没有机制，测试设备也无法暴露这条失败；如果实现者把「锁屏时没出现、解锁后出现」当成延迟拉起，可能把一次脚本未执行或被拒绝的情况记成通过。
- 处理：必须改
- 修复：二选一。推荐在序列 4 和 5 之间加一个有上限的等待：`getprop sys.user.0.ce_available` 为 `1`（或 `dumpsys user` 的 user 0 是 `RUNNING_UNLOCKED`）再执行 `am`，上限例如 180 秒，超时写 `result=user_timeout` 并按失败处理；这不新增权限、不启动任务，也不等于 direct boot。若 Owner 决定不加等待，就把第 451 行改成「本机无安全锁，CE 在 boot_completed 前已可用；有安全锁的设备不在本 PR 的验收范围；`am` 在锁屏阶段被拒绝且没有重试就是失败，不记为延迟拉起」，并在第 368 行前记录 `dumpsys user` / `dumpsys trust` 的基线。失败与回滚表补一行「用户未解锁」→ `am` 报错、`result=start_failed`、没有服务、PR17 不算完成。

### 权限写入只验证已允许 / 已授予分支，`POST_NOTIFICATIONS` 未记录

- 位置：`doc/plans/tech-plan/2026-12-03-pr17-magisk-boot-start.md` 的「核心验证 / 条件」第 340 行、「设备检查 / 通知」第 371 行、「设备检查 / 悬浮窗」第 373 行、「设备检查 / 麦克风」第 374 行、「风险与决策 / `appops` / `pm grant`」第 454 行、「失败与回滚」第 292–293 行
- 问题：第 340 行只要求「悬浮窗 appops 已按 PR15 允许；`RECORD_AUDIO` 的当前状态先记录」，第 373 行预期 `allow`，第 374 行只要求「与基线一致」。这只能验证「已允许时幂等重写」和「已授予时 `pm grant`」的正向分支；脚本在未允许 / 未授予时「不写」的隐私承诺没有设备检查。一个把 `appops set` / `pm grant` 放错分支的实现仍可通过现有检查。第 371 行还预期通知栏有 `task` 通知，但第 340 行没有记录 `POST_NOTIFICATIONS` 状态；PR13 只在 `TaskActivity` 第一次打开时请求，若未授予，通知可能只在任务管理器出现，检查会把正常行为判成失败，或反过来没有证明开机没有代授通知权限。
- 风险：中；架构 Key Decision 17 和「交付与回滚」的核心是「开机不新增运行时权限」，只验正向分支会让这条安全 / 隐私承诺停在代码审查，不能排除实现错误。
- 处理：必须改
- 修复：加一次「权限未授予」开机循环：先按 PR15 手工步骤允许悬浮窗并启动过一次，然后 `appops set com.autodroid.assistant SYSTEM_ALERT_WINDOW deny`，确认 `RECORD_AUDIO` 未授予；重启；预期日志 `overlay=not_allowed`、`mic=not_granted`，`appops get` 和 `dumpsys package` 的 `RECORD_AUDIO` / `POST_NOTIFICATIONS` 与基线一致，服务仍启动；恢复 `allow` / 授予后再做正常循环。第 371 行的通知检查按 `POST_NOTIFICATIONS` 状态分支：已授予且通知未关闭才要求通知栏可见；否则只记录任务管理器或 `dumpsys` 是否可见。基线加 `POST_NOTIFICATIONS`。

### 开机拉起绕过了 `TaskForegroundController.start()`，第一次任务路径没有验证

- 位置：`doc/plans/tech-plan/2026-12-03-pr17-magisk-boot-start.md` 的「与 PR13、PR15、PR16 的接口」第 310–311 行、「核心验证 / 设备检查 / 没有任务」第 372 行；`2026-12-03-pr13-tool-gateway-cloud-loop.md` 的「启动、类型与失败」第 350–360 行、「关键实现」`TaskNotificationStatus` 第 459–464 行；`2026-12-03-pr15-floating-ball.md` 的「悬浮窗与进程生命周期」第 91 行、「关键实现」`holdForOverlay` 第 297 行
- 问题：PR13 把 `TaskForegroundController.start()` 定义为进程内唯一入口，`TaskEngine.start` 在分配任务前要求服务 `Ready`；`TaskNotificationStatus` 是进程内 `StateFlow`。PR17 用 `am` 直接启动服务，不经过 `start()`；Plan 只说「服务在 `onStartCommand` 里照常 `startForeground`」，没有说服务是否无条件把状态写成 `Ready`，也没有在设备检查里开机后启动一次任务。如果服务的 `onStartCommand` 只在控制器已经 `Starting` 时写 `Ready`，开机后的 `TaskNotificationStatus` 可能停在 `Idle`；第一次 `TaskEngine.start` 调 `controller.start()` 时可能重复启动、等待超时或返回 `NotificationStopUnavailable`。PR15 的空闲悬浮球模式（`holdForOverlay` / `releaseOverlay`）也依赖控制器在同一进程里被通知；Plan 只检查空闲开机，没有检查开机后跑完一个任务服务是否保持、通知是否回到「空闲」。
- 风险：中；开机拉起本身成功，但第一次任务或任务结束后的进程保持可能失败；跨 PR13 / PR15 的契约没有设备证据。
- 处理：建议修
- 修复：在「接口」段明确：`TaskForegroundService.onStartCommand` 无论启动来自 `TaskForegroundController.start()` 还是 `am`，成功 `startForeground` 后都把 `TaskNotificationStatus` 置为 `Ready`；`TaskForegroundController.start()` 看到服务已经在跑时按 `Ready` 处理，不重复等待。设备检查加一条：开机后打开任务页，启动本地 WLAN 过程，确认任务运行、终态写入、服务在悬浮球开启时仍 `isForeground=true`、通知回到「空闲」；悬浮球关闭时按 PR13 默认停止。这条同时覆盖 PR15 的 `holdForOverlay` 触发。

### `appops get` 的 `*allow*` 不是「明确 allow」，退出码也没有处理

- 位置：`doc/plans/tech-plan/2026-12-03-pr17-magisk-boot-start.md` 的「`service.sh` 序列」第 133 行、核心序列第 181–186 行、说明第 220 行、权限段第 265 行
- 问题：第 133 行说「只接受明确的 `allow`」，第 220 行说「只接受包含 `allow` 的输出」，代码是 `case "$overlay_state" in *allow*)`。Pixel 8 上实际格式是 `SYSTEM_ALERT_WINDOW: allow; time=+...`，未设置时是 `No operations.` 加 `Default mode: default`；`*allow*` 对当前输出能工作，但它也会匹配任何包含 `allow` 的行（例如 `Default mode: allow`），并且脚本不检查 `appops get` 的退出码。若命令失败但输出含 `allow`，脚本会执行 `appops set`；虽然当前 `SYSTEM_ALERT_WINDOW` 的默认模式是 `default`，这条不是当前的权限提升，但和第 133 行的「明确」不一致。
- 风险：中；条件式权限写入的解析不够严格，未来默认模式或输出变化时可能把「未允许」判成「已允许」。
- 处理：建议修
- 修复：只匹配 `SYSTEM_ALERT_WINDOW: allow` 前缀（允许后面跟 `;` 或行尾），例如 `case "$overlay_state" in "SYSTEM_ALERT_WINDOW: allow"|"SYSTEM_ALERT_WINDOW: allow;"*) ...`；先检查 `appops get` 退出码，非 0 或空输出按 `not_allowed`。设备检查记录三种实际输出：`No operations. Default mode: default`、`SYSTEM_ALERT_WINDOW: deny; ...`、`SYSTEM_ALERT_WINDOW: allow; ...`。

### 模块没有版本化位置

- 位置：`doc/plans/tech-plan/2026-12-03-pr17-magisk-boot-start.md` 的「背景」第 11 行、「模块位置与文件」第 44 行、「关键实现」第 317 行、「风险与决策 / 模块版本手工维护」第 458 行
- 问题：Plan 明确模块在应用仓库外、不进 `doc/`、不提交到应用仓库，但没有说这个目录是否是独立 git 仓库、有没有远端或备份；唯一的「版本」是 `module.prop` 的 `version` / `versionCode` 手工值。`AutoDroid-magisk/autodroid_boot/` 目前也不存在（只读核对 `../AutoDroid-magisk` 不存在）。一个开机关键脚本没有历史、没有可追溯的源，`versionCode` 无法证明设备上的文件对应哪次修改。
- 风险：中；模块丢失或手改后无法回滚 / 对比；`versionCode` 只是元数据，不是版本控制。
- 处理：建议修
- 修复：在「模块位置与文件」写明源的真源：在 `../AutoDroid-magisk` 初始化独立 git 仓库并提交 `autodroid_boot/module.prop`、`autodroid_boot/service.sh`，或明确它是本地未纳入版本控制的产物并给出备份路径；实施记录写 commit hash 或文件 sha256，不把设备输出贴进仓库。

### 进程被杀 / 通知停止后不拉起没有设备验证

- 位置：`doc/plans/tech-plan/2026-12-03-pr17-magisk-boot-start.md` 的「`service.sh` 序列」第 225 行、「与 PR13 的接口」第 310 行、「失败与回滚」第 297 行、「设备检查」第 362–380 行
- 问题：Plan 的核心行为是「脚本启动后立即退出，进程消失后不再拉起」，并说通知上的「停止」是使用者手动结束开机保持进程的入口。设备检查只验证「移除模块后不再拉起」，没有验证模块仍在时：点通知「停止」→ 服务停止、进程可被回收、脚本没有再次执行；或 `am force-stop` / `kill` 进程 → 没有新的 `boot_script_start`、没有服务被重新拉起。一个把 `service.sh` 写成重试循环或让 Magisk 重新执行脚本的实现仍可能通过「移除后不再拉起」。
- 风险：中；用户停止可能被脚本重新拉起，或脚本在进程被杀后留下常驻 root 循环；这是 Plan 明确排除的行为，但没有设备证据。
- 处理：建议修
- 修复：在第一次开机检查后加一条：点通知「停止」或 `am force-stop com.autodroid.assistant`，等 10–30 秒，确认 `pidof` 为空、`dumpsys` 没有 `TaskForegroundService`、日志没有新的 `boot_script_start`；再按一次正常重启，确认脚本仍只拉起一次。若 Owner 要求进程被杀后保持，另开有上限的重试设计，不在本 Plan 加 `while true`。

### Requirement 把 `pm grant` 归给 PR16，PR16 没有这条契约

- 位置：`doc/plans/tech-plan/2026-12-03-pr17-magisk-boot-start.md` 的 Requirement 第 3 行、「与 PR13、PR15、PR16 的接口」第 313 行；`2026-12-03-pr16-push-to-talk-tts.md` 的「麦克风前台服务与权限」第 166–215 行、「设置」第 248–249 行
- 问题：Requirement 写「麦克风 `pm grant` 和麦克风前台服务以 `2026-12-03-pr16-push-to-talk-tts.md` 为准」。PR16 的 Plan 定义的是 `RECORD_AUDIO` 运行时权限请求、`SpeechForegroundService` 和麦克风前台类型，没有定义 `pm grant` 命令；`pm grant` 的规则在架构 R12 / Key Decision 17 / 「交付与回滚」。PR17 的 `pm grant` 实现本身和架构一致，但引用了一个不拥有这条契约的 Plan；如果以后 PR16 改权限申请方式，PR17 的 `pm grant` 不会跟着改。
- 风险：低；契约来源错位，跨 Plan 维护时容易漏。
- 处理：建议修
- 修复：Requirement 改成「`RECORD_AUDIO` 的状态和 `SpeechForegroundService` 以 PR16 为准；`pm grant` 的『只在已授予时幂等重写』以架构 R12 / Key Decision 17 为准」；或在 PR16 的 Plan 补一句它只定义权限申请、不定义 `pm grant`，让来源唯一。

### 审计记录只写命令名，没有最终 `am` / `appops` 整行

- 位置：`doc/plans/tech-plan/2026-12-03-pr17-magisk-boot-start.md` 的「`service.sh` 序列」第 140 行、「关键实现」第 333 行、「核心验证 / 命令」第 399–440 行
- 问题：第 140 行说「具体整行在设备上核对后再定稿，尤其是 `am` 的 `--user` 选项、`appops get` 的输出格式和 `dumpsys package` 的权限行」；第 333 行的实施记录只写「命令名」。最终用的是 `am start-foreground-service --user 0 -n ...` 还是去掉 `--user`，`appops get` 匹配哪一行，审计记录不会留下；设备上的模块版本和服务行为无法和一次具体命令对应。
- 风险：低；可追溯性不足，跨构建号复现时只能靠 Plan 的候选行。
- 处理：建议修
- 修复：实施记录增加「最终 `am` 整行（含或去掉 `--user 0`）、`appops get` / `appops set` / `pm grant` 整行、`module.prop` 的 `versionCode`」；不贴 `dumpsys` / `logcat` 原文，只贴命令和固定 token。

## 正向亮点

- 范围收得紧：只新建仓库外的 `module.prop` 和 `service.sh`，不改应用代码、清单、Gradle、资源，不加权限、`RECEIVE_BOOT_COMPLETED`、service、receiver、provider，不新增任务状态、停止原因或第二个前台服务；明确不碰已有 Magisk 模块、不 `setenforce 0`、不 `magiskpolicy`、不 `mount`、不 `resetprop`、不改系统分区。
- 最小特权与隐私边界清楚：脚本只调用固定命令，`am` 的目标组件固定，不传 action / extras / 任务句子；`appops set` 只在已 `allow` 时幂等重写，`pm grant` 只在已 `granted=true` 时幂等执行，明确不在开机第一次授予悬浮窗或麦克风；`POST_NOTIFICATIONS` 不由脚本授予；不打开麦克风、不建悬浮窗、不启动 Activity、不请求模型。
- 失败语义完整：每个等待都有次数上限，最坏约 5 分钟；成功和失败都以 `exit 0` 结束，只写固定 token；没有 `while true`、`nohup`、后台 `&`，不留下常驻 root 循环；包缺失、服务缺失、`am` 缺失、`startForeground` 失败和移除模块都有明确处理；验证失败就删除脚本、第三档不算完成，和架构「交付与回滚」一致。
- 跨 Plan 契约写得具体：`TaskForegroundService` 的完整组件名、PR13 的 `specialUse` / 通知 / 停止动作、PR15 的 `appops` 和空闲悬浮球模式、PR16 的 `RECORD_AUDIO` 和 `SpeechForegroundService` 都写清了谁定义、谁消费；模块在仓库外没有构建期检查，也明确要求每次安装和应用升级后 `dumpsys package` 核对组件。
- 验证覆盖了主要失败面：两次开机拉起、两次移除、包缺失和服务缺失注入、基线、`getprop sys.boot_completed`、`dumpsys activity services`、通知、`logcat`、悬浮窗 / 麦克风、`getenforce`、日志和「没有任务」的 `ops.jsonl` 检查都在表里；失败判定把「移除后仍拉起」「`isForeground` 不是 true」「日志出现原文」列为不算完成。
- 对平台未知项没有写成事实：`am start-foreground-service` 从 Magisk 拉起、`exported=false` 的服务、`startForeground`、`appops get` / `pm grant` 的格式和模块 SELinux 标签都标为待核对，并给了失败时的停点。AOSP 的 `ActivityManager.checkComponentPermission` 对 root / system 放行 `exported=false`，`ActiveServices.shouldAllowFgsWhileInUsePermissionLocked` 把 `ROOT_UID` / `SHELL_UID` 归为 system，说明这两条风险可能低于 Plan 的最坏假设；但按 Plan 的要求，重启实测仍是最终证据。

## 可选改进（非阻塞）

- 模块目录在 macOS 上可能有 `.DS_Store`；第 351 行的 `find ... -maxdepth 2 -type f` 会把 `.DS_Store` 算成第三个文件。建议检查时排除 `.DS_Store`，或在 Plan 里写明模块目录不放进 Finder。
- `boot_timeout` 和 `start=am_missing` 两条分支没有设备注入；`boot_timeout` 难以稳定制造，可以只做代码审查，或记录「未注入」。`startForeground` 失败也不在设备上强行制造，这条已由失败判定覆盖。
- 第 377、379 行的「重启；等 60 秒」短于脚本最坏 5 分钟的等待；建议先等 `sys.boot_completed=1` 再等一个固定观察窗（例如 60 秒），或直接以 `ls` 确认模块已删除为准，避免在脚本还没轮到执行时误判「没有新行」。
- `dumpsys activity services` 的 `isForeground` / `foregroundServiceType` 字段名、`dumpsys notification --noredact` 是否支持、`ls -Z` 输出和 `pm disable` 的组件写法都写了「按设备实际核对」；建议把核对后的整行和预期字段写进实施记录，减少下一次复现的歧义。
- `dumpsys package` 的 `RECORD_AUDIO: granted=true` 在多用户设备上可能来自另一个用户；本 PR 明确单用户，可以不改，但值得在 Plan 里写一句「只看 User 0 段」。
- `pm grant` 对已经授予的权限可能改写权限 flags，不只是无操作；如果 Owner 要求严格幂等，可以在已 `granted=true` 时跳过写入，只记录 `mic=granted`。当前 Plan 的「幂等重写」在状态上成立，但 flags 可能变化。
- 第 109 行的「更新」只写了重复 `push` / `cp`，验证没有单独跑一次「只更新 `service.sh` / `versionCode`，不重装应用，重启后日志仍正常」；如果 Owner 把「更新」算进核心目标，建议加一条最小更新检查，或把「更新」从目标 2 的措辞里降为安装的一种。
- `module.prop` 的 `description` 是英文，而模块列表和文档主要是中文；不是错误，但可以统一语言，避免模块列表里出现两种语言。

## 合并建议

修改后再合并

方案的范围、失败边界和跨 Plan 契约已经足够清楚，但模块 SELinux 标签与设备实际相反、设备端 `sh -n` 以 shell 身份不可读、解锁 / direct boot 路径没有等待机制、权限写入只验正向分支这四条会直接影响开机路径能否按 Plan 验收；先修这四条，再补 PR13 控制器状态和进程停止后的设备检查，才能按本 Plan 实现。
