# PR3 本机日志、停止标志与删除本机数据 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-02-pr3-local-log-stop-delete.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的 PR 3、数据存放、可观察性、停止原因、数据模型；当前 `AutoDroidApp`、`MainActivity`、清单和 `app/build.gradle.kts`
- 日期：2026-12-02
- 本次没有改方案，也没有重跑设备和测试

## 概览

风险等级：中

方案收在架构 PR 3 的三件事上：白名单日志、进程内停止标志、按固定目录删除本机数据。和已合并的 PR2 接得上，也没有把任务引擎或 `Shell.close()` 提前做进来。按原文实现时，日志整理会在文件已存在时失败，读失败有机会把日志写没，普通写入失败会把应用带进崩溃。检查表的顺序还会在界面验收做到一半时把应用卸掉。

范围已经够小。7 天和 1 MiB 的整理是这项结果需要的机制，不必再砍一层缓存或第二套日志。

## 问题清单

### 整理时的移动少了替换选项

- 位置：`doc/plans/tech-plan/2026-12-02-pr3-local-log-stop-delete.md` 的「OperationLog」第 4 步
- 问题：整理把结果写入 `ops.jsonl.tmp`，再 `Files.move` 加 `ATOMIC_MOVE` 换上 `ops.jsonl`。进入整理的时候目标文件已经存在。Java `Files.move` 在没有 `REPLACE_EXISTING` 时，目标存在会抛 `FileAlreadyExistsException`。`ATOMIC_MOVE` 不包含替换。异常若被当成这一行写入失败吞掉，过期行和超出 1 MiB 的行都会留在文件里。
- 风险：中；7 天和 1 MiB 滚动在常见路径上不发生
- 处理：必须改
- 修复：第一次移动同时带上 `ATOMIC_MOVE` 和 `REPLACE_EXISTING`。只有抛出 `AtomicMoveNotSupportedException` 时，再只用 `REPLACE_EXISTING` 移一次。不要先删掉 `ops.jsonl` 再移动。`snapshot()` 的写回走同一条移动。

### 文件不存在或整文件读失败时不能写回

- 位置：同文件「读取和滚动」
- 问题：`snapshot()` 在过滤改变了内容时原子写回。文件不存在、目录还没有、整次读取抛 IO 异常，都不是「过滤改变了内容」。原文把读取失败定义成空日志。实现若把空结果写回去，一次读失败会清掉 `ops.jsonl`，启动时的 `prune()` 也可能把还没有的文件创建出来。清空和删除的验收要求文件或目录不存在。
- 风险：中；日志被误删，或清空之后又出现空文件
- 处理：必须改
- 修复：补上这三条。文件不存在时 `snapshot()` 返回空列表，不创建 `logs` 和 `ops.jsonl`。整次读取或写入抛异常时保持原文件，不写 `ops.jsonl.tmp`。只有完整读入之后，过期行、无法解析的行或体积裁剪真的改了内容，才原子写回。`OperationLogTest` 加两条：文件不存在时 `snapshot()` 后路径仍不存在；读取失败时原字节还在。

### 普通写入失败会走进未捕获处理器

- 位置：同文件「OperationLog」末尾、「未捕获异常」、`StopController` 的 `scope.launch`
- 问题：写入失败约定为只丢掉这一行，应用不崩溃。`StopController.request` 在 `appScope` 上启动 `log.append`。`appScope` 是 `SupervisorJob + Dispatchers.Main.immediate`，子协程抛出的异常会进默认未捕获处理器。PR3 又把这个处理器换成 `UncaughtExceptionLogger`，它会再写一行并调用原来的系统处理器。系统处理器结束进程。磁盘满、整理移动失败、`append` 往外抛，都会让一次停止按钮变成崩溃，并多出一行 `fail:Uncaught`。现有测试只覆盖未捕获处理器自己写入失败后仍调用原处理器，没有覆盖普通 `append`。
- 风险：中；停止按钮在日志 IO 失败时杀掉进程，并多写一行崩溃日志
- 处理：必须改
- 修复：`OperationLog.append`、`appendBlocking`、`snapshot`、`prune`、`clear`、`delete` 自己捕获 IO 异常并返回，不向外抛。`StopController` 的 `launch` 里再包一层捕获，避免协程失败进入 `UncaughtExceptionLogger`。补一条测试：追加时底层写入抛 IO 异常，调用方正常返回，假的未捕获处理器不被调用。

### 设备测试会卸掉正在验收的应用

- 位置：同文件「条件」「检查表」「命令」
- 问题：条件里写了 `connectedDebugAndroidTest` 先跑，跑完重装并重新授权，再做界面检查。检查表把 Keystore 那一行放在停止、旋转、清空、删除之后，未捕获异常又排在 Keystore 之后。按表从上到下做，界面检查会在应用被测试任务卸载之后继续，或者未捕获异常跑在已经卸掉的包上。重装后 uid 会变，Magisk 授权也要重做。
- 风险：中；验收顺序本身会让后续检查失去对象，完成标准失真
- 处理：必须改
- 修复：检查表改成两段。第一段是构建、运行时依赖、清单、`connectedDebugAndroidTest`。写明跑完应用已卸载。第二段从重装和按当时 uid 重新授权开始，再做启动、停止、日志、清空、删除、未捕获异常和字段白名单。命令块保持先设备测试、后重装。

## 正向亮点

- 范围和架构 PR 3 一致：白名单六字段、`files/logs/ops.jsonl`、7 天或 1 MiB、停止按钮只作用于标志并写 `stop:UserStop`、删除密钥文件、说法目录和日志。
- 没有调用 `Shell.close()`。PR2 的 `DeviceProbe.check()` 可能正在用同一条 shell，这个边界写清楚了。
- `StopReason` 本 PR 只放 `UserStop`。`isFailure` 对应架构终态表里的「失败」，停止类原因用 `stop:`，未捕获异常不塞进这个枚举。
- 删除只碰 `LocalData` 里的别名和三个目录，并用 `files/other.txt` 守住其余私有文件。不扫整个 `files/`，也不清进程内停止标志。
- 运行时不加 `org.json` 依赖，测试包才加。日志页原样显示 JSONL。两个新 Activity 不导出，不增权限和组件。
- 当前代码和方案里的起点一致：`appScope` 已在 `onCreate` 里启动 `deviceProbe.check()`，清单只有 `MainActivity`，`allowBackup` 已是 false。

## 可选改进（非阻塞）

- 7 天测试要能造出两个时间。一个 `Clock.fixed` 写出来的两行时间相同，删不掉「8 天前」的行。用两个固定时钟先后写同一文件，或先按行格式把旧行写入文件，再用「现在」的时钟追加。
- 锁只放在 `withContext(Dispatchers.IO)` 里面的普通代码块里，块内不再调用挂起函数。崩溃线程的 `tryLock` 依赖这把锁会在同一段 IO 里放开。
- `appendBlocking` 返回前关掉这次的输出流，再调用原来的处理器。原来的处理器会结束进程；字节还留在 Java 缓冲里时，这一行会丢。进程退出不必为断电再做 `fsync`。崩溃路径拿到锁之后若要整理最多 1 MiB，退出会被拖住。本 PR 可以约定崩溃追加只走直接追加，整理留给下次启动的 `prune()`。
- 清空、停止、删除各用各的状态文字。停止那一行只跟着 `reason` 变。三个结果共用一块文字时，后一次收集会盖住前一次结果。
- 「后续加成员不改编码器」改成：本 PR 的编码器只拼 `stop:` 或 `fail:` 加枚举名。`TrailingObservationFailed` 要带底层原因，这是 PR7 对 `result` 的扩展，到那时改编码器，仍然不新增字段。
- `UncaughtExceptionLogger` 里的 `task = 0` 只代表本 PR 没有任务。PR7 有任务序号之后，崩溃行读当前任务序号。
- 停止之后再看一次主界面的 root 和 SELinux，确认按钮没有把探针用的 shell 关掉。
- `LogLineTest` 对 `stop:UserStop` 和未捕获那一行各断言一条完整字符串。来回解析锁不住 Android `org.json` 和测试用 `org.json:json` 的字节差异。设备上的 `am crash` 没有界面文字，message 不进日志仍以 JVM 那条测试为准。
- 已验证说法、已验证应用两行的归属写成 PR7 和 PR12。PR7 写说法文件，PR12 写检查清单里的已验证应用。

## 合并建议

修改后再合并

四条必须改都落在日志滚动、写入失败和验收顺序上，按原文实现会丢日志、把停止按钮做成崩溃，或在错误的安装状态下宣布完成。改完这些句子就可以按这份合并 Plan 实现，不必再拆一份 Coding Plan。
