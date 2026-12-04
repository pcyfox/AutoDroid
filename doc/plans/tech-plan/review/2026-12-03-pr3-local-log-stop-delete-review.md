# PR3 本机日志、停止标志与删除本机数据 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-02-pr3-local-log-stop-delete.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 3」「数据存放、保留与删除」「可观察性」「停止原因」「数据模型」「设置」；PR7、PR8、PR11、PR13、PR14、PR16 计划；当前 `log/`、`task/`、`data/`、`AutoDroidApp`、`ui/`、`AndroidManifest.xml`、`strings.xml`、`build.gradle.kts` 及 JVM / androidTest；旧评审 `review/2026-12-02-pr3-local-log-stop-delete-review.md` 仅作背景，其 `ATOMIC_MOVE` 必改不成立，本次没有沿用
- 日期：2026-12-03
- 本次没有改方案；没有重跑 Gradle 或设备测试，只做了只读代码 / 文档核对和一条不改变设备状态的 `adb shell` 参数传递实验

## 概览

风险等级：中

方案把架构 PR 3 的三件事收在 `log`、`task`、`data` 和两个设置页里，代码与 Plan 在日志格式、7 天 / 1 MiB 滚动、文件缺失和读写失败规则、`StopController` 的 `UserStop` 标志以及「不调用 `Shell.close()`」上基本一致；旧评审的 `ATOMIC_MOVE` 必改不成立，当前 Plan 与 `moveIntoPlace` 的写法一致。主要问题不在实现崩溃或数据丢失，而在验收和跨 PR 契约：停止日志那一行在按钮已禁用后无法产生，`run-as` 夹具命令写不到应用目录，重装后的 Magisk 授权说明与执行记录冲突；删除范围漏了架构要求的 `files/a11y/confirmation.json`，Plan 还把密钥 / 已验证应用的消费者写成 PR12，`arg` 白名单漏了 `enter` 和 `chars:<n>`。按原文可以合并代码，但不能按原文的检查表宣布 PR3 完成。

## 问题清单

### 删除范围漏掉无障碍确认文件

- 位置：`doc/plans/tech-plan/2026-12-02-pr3-local-log-stop-delete.md` 的「核心目标 2」「删除本机数据」「风险与决策 / Keystore 别名和目录是跨 PR 契约」「界面 / 删除确认文案」「失败判定」
- 问题：架构「数据存放、保留与删除」的数据表（第 613 行）和总述（第 624 行）都要求「删除本机数据」删除 `files/a11y/confirmation.json`，架构 PR Plan / PR 3 的说明（第 1098 行）也写「删除动作清日志、说法文件，以及将来的密钥和无障碍确认结果」。Plan 的 `LocalData` 只有 `LOGS_DIR`、`OPS_LOG_FILE`、`SECRETS_DIR`、`SKILLS_DIR`，`LocalDataEraser.eraseAll()` 只删 `secrets`、`skills`、`logs`，删除确认文案也只列 API 密钥、日志和说法；「删除范围只有这三个固定目录」与架构不符。PR8 Plan 已声明它会在 `LocalData` 加 `A11Y_DIR` / `CONFIRMATION_FILE` 并改 `LocalDataEraser` 删除 `files/a11y`，PR11 Plan 也写了「PR8 另加 a11y」，但 PR3 Plan 没有记录这个交接；按 PR3 Plan 单独实现或验收不会检查 `files/a11y`，PR8 写入后也会漏掉它（除非 PR8 按它的 Plan 补删除），失败判定里的「三个目录」也不会检查它。
- 风险：中；用户按「删除本机数据」后仍保留无障碍确认记录，PR3 的删除目标不完整，跨 PR 契约只在 PR8 一侧定义
- 处理：必须改
- 修复：在 `LocalData` 加 `A11Y_DIR = "a11y"`、`CONFIRMATION_FILE = "confirmation.json"`，`LocalDataEraser.eraseAll()` 加删除 `files/a11y`；或者明确写「PR8 在 `LocalDataEraser` 加 `a11y`，PR3 合并后的删除范围是四个目录」，并同步确认文案、失败判定和 `LocalDataEraserTest`。不要保留「只有这三个固定目录」的绝对说法。

### 停止日志的验收顺序与已禁用的停止按钮冲突

- 位置：同文件「核心验证 / 检查表 / 第二段」的「停止按钮」「停止日志」「进程重启」三行；「界面」的「PR3 里停止按钮按下后一直禁用，进程重启才恢复」
- 问题：按表从上到下，先在「停止按钮」按一次，`StopController.request` 记下 `UserStop`，`SettingsActivity` 立即把按钮设为 `isEnabled = false`。下一行「停止日志」要求「先清空日志，再按停止」，但按钮已禁用，不会触发 `request`；清空后日志是空的，不会出现 `stop:UserStop`。表里的「进程重启」在最后，不能补这一行。执行记录却写「停止日志 ... 恰好一行」，没有记录中间的 `am force-stop` / 重启，检查表与执行记录不一致。
- 风险：中；验收表本身产生不了声称的状态，完成判定可能失真
- 处理：必须改
- 修复：把「停止日志」改成第一次停止的检查（先清空日志，再按停止，同时断言状态和按钮禁用），或者明确在「停止日志」之前插入 `am force-stop` + `am start` 并说明停止标志被清空；「重复停止」「旋转」「进程重启」按新顺序重排，执行记录按新顺序重写。

### `run-as` 夹具命令没有写进应用目录

- 位置：同文件「核心验证 / 检查表 / 第二段」的「删除数据」行；「命令」块的 `sh -c 'echo test > ...'` 三条
- 问题：`adb shell` 把多个参数用空格拼成一条远端命令，远端 `/system/bin/sh` 重新解析；本地单引号在 adb 之前已被本地 shell 去掉。实际远端命令是 `run-as pkg sh -c echo test > files/secrets/api_key.bin`，`>` 由 shell 用户解析，目标相对 `/`（或 shell cwd），不是应用私有目录，`sh -c` 只拿到 `echo` 和 `test`。本机只读实验 `adb shell printf '%s\n' 'a b'` 输出 `anbn`，说明参数没有被 adb 当成一个整体转义。结果 `files/secrets/api_key.bin`、`files/skills/verified_phrases.json`、`files/other.txt` 三个文件都不会出现；`secrets` / `skills` 只剩空目录，删除空目录仍会返回成功，`other.txt` 的保留检查也无法成立。
- 风险：中；删除本机数据的主路径没有被真实夹具验证，验收可能空过
- 处理：必须改
- 修复：把整条远端命令作为一个参数，例如 `adb shell "run-as com.autodroid.assistant sh -c 'echo test > files/secrets/api_key.bin'"`；或改用 `echo test | adb shell run-as com.autodroid.assistant tee files/secrets/api_key.bin`（其余两条同理）从标准输入写。执行删除前先 `adb shell run-as com.autodroid.assistant ls -l files/secrets/api_key.bin files/skills/verified_phrases.json files/other.txt` 确认三个夹具存在。

### `arg` 白名单和工具行来源与架构 / 后续 PR 不一致

- 位置：同文件「日志行」表的 `arg` 行；「示例」第三行的「PR6 起的工具行」；「日志行」表的 `arg` 来源「PR6、PR7、PR11 产生」和 `ms` 来源「PR6、PR7 产生」
- 问题：架构「数据模型」第 622 行规定按键含 `enter`，`type_text` 只记字符数；PR13 Plan 第 586 行和 PR14 Plan 第 351 行把 `type_text` 的 `arg` 写成 `chars:<n>`。PR3 的 `arg` 列表缺 `enter` 和 `chars:<n>`，却列了架构和后续 Plan 都没有的 `a11y:5` / `ime:5`。来源也写错：PR6 Plan 第 430 / 597 行明确 PR6 不写操作日志，PR11 只显示已验证应用，工具行由 PR7 / PR13 写；`ms` 还由 PR13 的 `model` 行产生。按 PR3 的白名单，后续 PR 要么把 `chars:<n>` / `enter` 当成非法，要么写出 PR3 没有的 `arg` 形式。
- 风险：中；六字段白名单的 `arg` 是跨 PR 契约，PR7 / PR13 的 `type_text` 字符数和 `enter` 按键可能无法按 PR3 记录
- 处理：必须改
- 修复：`arg` 行改成 `node:<id>`、按键 `home` / `back` / `recents` / `enter`、已验证包名、亮度 / 音量整数、`chars:<n>`；删掉 `a11y:5` / `ime:5`，除非在后续 Plan 里定义。来源改成 PR7 / PR13（`ms` 也含 PR13 的 `model` 行），示例说明从「PR6 起」改成「PR7 起」。

### 密钥和已验证应用的跨 PR 编号写成 PR12

- 位置：同文件「背景」的「PR7 写入说法文件、PR12 写入检查清单的已验证应用」；「删除本机数据」的「将来 PR12 写入的别名」「PR12 必须使用 ... 创建密钥」；「风险与决策 / Keystore 别名和目录是跨 PR 契约」的「PR12 必须用 ...」
- 问题：架构 PR Plan 表是 PR11「密钥存储、检查清单的密钥和已验证应用」，PR12「DeepSeek 客户端」；PR11 Plan 第 3 / 58 / 96 / 146 行明确由 PR11 加 `API_KEY_FILE`、用 `LocalData.SECRETS_DIR` / `KEYSTORE_ALIAS` 创建和显示密钥，PR12 Plan 只消费 `ApiKeyStore.load()`。PR3 把这些都写成 PR12，密钥 / 别名和已验证应用契约的消费者指错一个 PR；按 PR3 检查，PR11 的实现不会被要求遵守这个契约。
- 风险：中；跨 PR 数据契约的编号错位，密钥 / 别名和已验证应用可能没有按 PR3 的常量实现
- 处理：必须改
- 修复：把所有密钥 / 别名和「已验证应用」的 PR12 改成 PR11；「已验证说法」仍是 PR7；`PR12` 只保留 DeepSeek 客户端相关引用。`arg` 来源里的 PR11 去掉（见上一条）。

### 重装后的 Magisk 授权说明与执行记录冲突

- 位置：同文件「核心验证 / 条件」「检查表 / 第二段」的「按当时的 uid 在 Magisk 超级用户页重新授权」；「命令」块注释
- 问题：执行记录第 465 行说这台手机会直接拒绝新的 su 弹窗，实际用 `magisk --sqlite` 写入 `uid=10349|policy=2`；Plan 的检查表和条件仍只写超级用户页。重装后按 Plan 操作可能拿不到 root，后续「主界面 root 可用」检查失败；检查表和执行记录不一致。
- 风险：中；验收步骤不可复现
- 处理：建议修
- 修复：在条件和第二段开头写两步：`dumpsys package ... | grep userId=` 记录 uid；先试 Magisk 超级用户页，若本机拒绝新 su 弹窗，按执行记录用 `magisk --sqlite` 写入 `uid=<uid>|policy=2`，再用一条只读 su 命令确认。把 sqlite 方法从「偏差与记录」提升到检查表。

### `clear` / `delete` 的异常捕获范围小于 Plan 文字

- 位置：同文件「OperationLog」的「clear、delete 捕获异常并返回 false」；「删除本机数据」的「每一步都继续执行，异常按该步失败处理」；「风险与决策 / 日志写入失败不改变任务结果」
- 问题：代码 `OperationLog.clear` / `delete` 只 catch `IOException`；`LocalDataEraser.deleteTree` 也只 catch `IOException`，`runStep` 只包住 keystore。`SecurityException` 等运行时异常会从 `SettingsActivity` 的 `scope.launch` 逃出；该 scope 没有 `CoroutineExceptionHandler`，会落到 `UncaughtExceptionLogger` 并结束进程。Plan 写「异常按该步失败处理」「clear / delete 捕获异常」，比代码宽。
- 风险：低；权限 / SELinux 异常时清空或删除可能崩溃，而不是显示「未完成」
- 处理：建议修
- 修复：把 `clear` / `delete` 的 catch 扩到 `Exception`（保留 `CancellationException` 重抛），`deleteTree` 用 `runStep` 包住；或把 Plan 文字改成「只保证 IO 异常」，并在设置页协程加 `CoroutineExceptionHandler` 显示失败。`LocalDataEraserTest` 加一条非 IO 异常用例。

### PR7 会替换 StopController 的构造和日志写者，PR3 Plan 没有记录

- 位置：同文件「StopController」「LogSink」「关键实现 3」；PR7 Plan 第 252 / 314 / 465 行
- 问题：PR3 Plan 把 `StopController(log, scope)` 定义为第一次 `request` 投递一条 `task: 0` 的停止行；PR7 Plan 明确去掉 `log` / `scope`，改由 `TaskEngine.terminate` 按任务序号写唯一终态行，并说 PR3 的 `StopControllerTest` 会改成只断言标志。PR3 Plan 的「PR7 接管停止入口后，任务里的停止行按任务序号写」没有说明 `StopController` 停止写日志，PR7 实现若只加任务行而不删 PR3 的投递，同一次停止会出现 `task: 0` 和 `task: N` 两行。
- 风险：中；跨 PR 的停止行写者有两个，任务终态可能出现两行
- 处理：建议修
- 修复：在 `StopController` 一节加一句「PR7 去掉 `log` / `scope`，停止行由 `TaskEngine` 写；PR3 的 `StopControllerTest` 改为只断言标志」，与 PR7 Plan 对齐。

## 正向亮点

- 范围和架构 PR 3 一致：六字段白名单、`files/logs/ops.jsonl`、7 天 / 1 MiB、停止按钮只设标志并写 `stop:UserStop`、删除别名 / 目录 / 日志；没有提前做任务引擎、通知栏停止、无障碍或 `Shell.close()`。
- 日志滚动和失败路径写得很实：`snapshot()` 的文件不存在、读取失败、写回失败规则，`appendBlocking` 的直接追加 / 2 秒 `tryLock`，`StopController` 对日志异常的二次兜底，`UncaughtExceptionLogger` 对 `Throwable` 的兜底，都有对应代码和 JVM 测试；旧评审的日志丢失 / 停止按钮崩溃问题在 append 路径上已经解决。
- `ATOMIC_MOVE` 的写法正确：同目录 `ATOMIC_MOVE` 加 `REPLACE_EXISTING`，`AtomicMoveNotSupportedException` 时退回 `REPLACE_EXISTING`，不先删除正式文件；`OperationLog.moveIntoPlace` 与 Plan 一致，旧评审的 `FileAlreadyExistsException` 必改不成立。
- 停止标志的语义清楚：本 PR 只有 `UserStop`，`StateFlow` + `compareAndSet`，重复请求不写第二行，旋转保持、进程重启清空，删除数据不清停止标志，且不调用 `Shell.close()`；和架构 PR3 的边界一致。
- 删除数据只碰 `LocalData` 的别名和固定目录，`files/other.txt` 的无关文件测试、Keystore 假实现、`AndroidKeystoreAliasEraserTest` 都覆盖了边界；运行时不加 `org.json`，两个新 Activity `exported=false`。
- 设备测试已经按 `connectedDebugAndroidTest` 会卸载应用拆成两段，第二段从重装和按当时 uid 授权开始，旧评审的验收顺序问题已修正（Magisk 具体授权方式仍有上面的问题）。
- JVM 测试 25 条新增 / 36 条总数与代码一致；7 天用例用「先写 8 天前的行，再用固定现在时钟追加」的可复现做法，文件不存在、读取失败、写入失败、未捕获处理器、重复停止、Plan 里的三个删除目录都有能产生目标状态的用例。

## 可选改进（非阻塞）

- 「`AtomicMoveNotSupportedException` 只在跨文件系统时出现」说得太绝对。它表示 provider 不支持原子移动，跨文件系统是常见原因，不是唯一原因；回退已经覆盖，建议改成「同目录的 Android / Linux 文件系统通常走 `rename(2)`，失败时退回 `REPLACE_EXISTING`」。
- 「`org.json:json:20240303` 只进测试 APK」不准确：`testImplementation` 只进 JVM 单元测试 classpath，不进 `androidTest` 的测试 APK。建议写成「只进 JVM 单元测试，不进运行时和 androidTest」。
- 白名单 Python 脚本只断言 `set(record) <= allowed`，一行 `{}` 也会通过；Plan 的字段表说 `t`、`task`、`tool`、`result` 总是出现。建议加 `required <= set(record) <= allowed`，并补 `arg` 形式 / `ms` 非负检查（本 PR 没有 `arg` / `ms`，可留到 PR13）。
- 执行记录和「交付位置」还写「所有改动在工作区，未提交」「本地稿，尚未提交」，但 `git log` 已有 `791bafa PR3: add local log, stop flag, and data deletion` 和 `79fe59c docs: add PR3 local log tech plan`，架构表也写「已完成并提交」；建议把状态改成实际提交号。`StatusTexts.kt （不改）` 也不完全准确：PR3 提交给它和 `RootShell.kt` / `DeviceProbe.kt` 补了 KDoc 注释，行为未变，建议标成「仅注释」。
- `OperationLogTest.snapshotReadFailureKeepsOriginalBytes` 用 POSIX 权限置空制造读失败，在 root 或非 POSIX 环境会失效；`appendReturnsWhenWriteFails` 只覆盖 fast append，没覆盖整理路径的写失败。建议在测试名或注释里写明前提，或改用「路径是目录」制造 `IOException`，并补一条整理路径的写失败。
- 「1 MiB 滚动」的预期写「文件长度不超过 `1024 * 1024`」，但 Plan 又允许「实现出错造出超长行时只保留这一行」，此时文件会超过 1 MiB；建议把绝对上限限定为「正常单行」，或把超长行单列为边界。
- 「日志页」那一行同时要求「显示原始 JSONL」和「空文件显示『还没有日志。』」，但此时日志里已有一行停止记录；空状态是在「清空日志」之后。建议把空状态检查移到「清空日志」行，并明确清空后要重新进入日志页。

## 合并建议

修改后再合并

没有高风险的实现缺陷，但停止日志、`run-as` 夹具和 Magisk 授权三处验收不能按原文复现，删除范围漏了 `files/a11y/confirmation.json`，跨 PR 的 PR 编号、`arg` 白名单和 `StopController` 写者也需先对齐；改完这些句子再合并。
