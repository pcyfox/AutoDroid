# AutoDroid 本机日志、停止标志与删除本机数据 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 3 — 本机日志、停止标志、删除本机数据」，以及正文的「数据存放、保留与删除」「可观察性」「停止原因」；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 建立了 `com.autodroid.assistant` 的最小工程，PR2 接入了进程内唯一的 root shell，并在主界面显示 root 和 SELinux 的检查清单。当前主界面只有设备状态和说明文字，没有设置入口、日志、停止控制或数据删除。

PR3 是第一档里第一次把产品状态写到本机文件，也是第一次提供停止入口。它按架构的 PR Plan 依赖 PR1；PR2 与本 PR 可以并行审查，合并时一起进主界面。这个仓库里 PR2 已经合并，PR3 直接接在 `AutoDroidApp`、`MainActivity` 和现有字符串资源上。

2026-12-02 在本机和目标设备上核对到：

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`。`getenforce` 返回 `Enforcing`。
- `com.autodroid.assistant` 已安装，uid 为 10347；Magisk 的 `policies` 表里该 uid 是 `policy=2`，root 已授权。
- 应用私有目录里还没有 `files/`。`adb shell run-as com.autodroid.assistant ls` 能看到 `cache`、`code_cache`，没有应用自己创建的日志或密钥目录。
- `run-as` 可用，debug APK 可以直接读取 `files/logs/ops.jsonl`，不需要另写一个调试界面。
- 当前 `./gradlew :app:testDebugUnitTest` 通过。应用当前的运行时依赖只有 libsu 和协程；清单里只有一个 Activity，没有权限、service、receiver 或 provider。

PR3 不引入新的运行时依赖。日志行用平台自带的 `org.json.JSONObject` 编码和读取时间字段；JVM 测试需要真实的 `org.json` 实现，因此在测试配置里加 `org.json:json:20240303`，这条只进测试 APK。

## 核心目标

1. 本机操作日志按六字段白名单写入 `files/logs/ops.jsonl`，保留 7 天或 1 MiB，先到先滚。设置页能按行查看和清空日志；未捕获异常在同一文件留下一行 `fail:Uncaught:<类名>`，不写异常 message。
2. 停止按钮把进程内的停止标志设为 `UserStop`，后续执行器能观察；按下后留下一条 `stop:UserStop` 日志。删除本机数据清掉日志、将来的密钥文件和说法文件，以及 Keystore 别名；PR8 起加无障碍确认结果，PR16 起加按键说话开关。其他应用私有文件保持不动。

## 核心设计

### 范围

PR3 只做本地持久化、停止标志和删除协调。任务引擎、工具执行、模型请求、通知栏停止、无障碍、输入法和前台服务都留在后续 PR。PR3 的应用代码不执行新的 shell 命令；PR2 的 `getenforce` 探针继续按原样运行。

设置页只放本机日志、停止当前任务和删除本机数据。设备状态继续放在主界面的检查清单里，不在设置页重复。已验证说法和已验证应用两行在 PR7 写入说法文件、PR11 写入检查清单的已验证应用后再加。

### 包与文件

| 包 | 新增内容 | 职责 |
| --- | --- | --- |
| `log` | `LogEvent`、`LogSink`、`LogLine`、`OperationLog`、`UncaughtExceptionLogger` | 行格式、追加、滚动、查看、清空、崩溃行 |
| `task` | `StopReason`、`StopController` | 停止原因和进程内停止标志；PR7 接状态机 |
| `data` | `LocalData`、`KeystoreAliasEraser`、`AndroidKeystoreAliasEraser`、`LocalDataEraser` | 固定路径、Keystore 别名和删除协调 |
| `ui` | `SettingsActivity`、`LogActivity`，修改 `MainActivity` | 设置入口、日志页、停止和删除按钮 |

`data` 是固定路径和删除协调的辅助包，不持有任务状态，也不是新的执行模块。`log` 拥有日志格式和滚动；`task` 拥有停止原因和停止标志。

### 日志行

一行是一个 JSON 对象，UTF-8，以 `\n` 结尾。字段集合固定为下面六个；`arg` 和 `ms` 没有就省略。JSON 对象的字段顺序不参与语义。

| 字段 | 出现 | 内容 | PR3 是否产生 |
| --- | --- | --- | --- |
| `t` | 总是 | `yyyy-MM-dd'T'HH:mm:ssXXX`，例如 `2026-12-02T19:30:00+08:00` | 是 |
| `task` | 总是 | 任务序号；PR3 没有任务，写 0，PR7 从 1 起 | 是 |
| `tool` | 总是 | 工具名；停止行和未捕获行写 `-` | 是，固定 `-` |
| `arg` | 可选 | 节点的 `node:<id>`、按键 `home` / `back` / `recents` / `enter`、已验证包名、亮度或音量整数、`chars:<n>` | 否，PR7、PR13 产生 |
| `result` | 总是 | `ok`、`stop:<原因>`、`fail:<原因>`；未捕获行是 `fail:Uncaught:<类名>` | 是，只有 stop 和 Uncaught |
| `ms` | 可选 | 非负毫秒，只写测到的耗时 | 否，PR7、PR13 产生（含 `model` 行） |

示例：

```json
{"t":"2026-12-02T19:30:00+08:00","task":0,"tool":"-","result":"stop:UserStop"}
{"t":"2026-12-02T19:31:00+08:00","task":0,"tool":"-","result":"fail:Uncaught:java.lang.IllegalStateException"}
{"t":"2026-12-02T19:32:00+08:00","task":1,"tool":"tap_node","arg":"node:4","result":"ok","ms":120}
```

第三行是 PR7 起的工具行，用来说明同一套字段。PR3 不产生工具行。

白名单之外的内容不进入日志：控件正文、XML、截图、shell 的 stdout 和 stderr、`type_text` 正文、异常 message、`reasoning_content`、HTTP 体。`arg` 的每一种写法都由后续 PR 在各自模块内用固定映射生成；`LogRecord` 只有这六个字段，编码器没有写入其他键的入口。

停止行和未捕获行的 `tool` 写 `-`。停止原因直接用枚举名，例如 `stop:UserStop`；失败原因加入后是 `fail:DumpFailed` 这样的字符串。将来 `TrailingObservationFailed` 要带底层原因时，PR7 把底层原因接在 `result` 的同一字符串里，不新增字段。

### 停止原因

`StopReason` 放在 `task` 包，成员名用架构里的写法。枚举常量用 PascalCase，因为常量名直接成为日志里的原因字符串，例如 `UserStop`；PR7 起还有 `NoScreenChange` 和 `DumpFailed`。

```kotlin
enum class StopReason(val isFailure: Boolean) {
    UserStop(false),
}
```

PR3 只定义能生产的 `UserStop`。PR4 到 PR7 在各自的原因开始出现时加入对应成员，`isFailure` 按架构的终态列填。`LogEvent.Terminal` 用这个标志决定 `stop:` 还是 `fail:` 前缀，调用方不需要自己拼字符串；`LogLine` 只负责编码。本 PR 的编码器只拼 `stop:` 或 `fail:` 加枚举名；PR7 的 `TrailingObservationFailed` 要带底层原因时改 `result` 的拼接，不新增字段。

本 PR 的测试覆盖 `UserStop` 的 `stop:UserStop` 和 `Uncaught` 的 `fail:Uncaught:<类名>`。PR7 加入第一个失败原因时补对应的 `fail:<原因>` 测试。

### OperationLog

`OperationLog` 是日志文件的唯一入口，构造参数是日志文件、`Clock` 和 IO 调度器。运行时日志文件是 `files/logs/ops.jsonl`，`Clock` 用 `Clock.systemDefaultZone()`，IO 调度器用 `Dispatchers.IO`。测试用临时目录和 `Clock.fixed`。

追加一条日志的顺序：

1. 用 `OffsetDateTime.now(clock)` 取时间，`LogEvent` 转成 `LogRecord`，`LogLine` 把记录编成一行。
2. 确保 `logs` 目录存在。
3. 常见路径：文件存在、第一行的 `t` 不超过 7 天、文件长度加新行不超过 1 MiB 时，用 `FileOutputStream(file, true)` 直接追加。
4. 任一条件不满足时进入整理：读出全部行，丢掉 `t` 无法解析或超过 7 天的行，再从最旧的行开始丢，直到加上新行不超过 1 MiB，把结果写进同目录的 `ops.jsonl.tmp`，再用 `Files.move` 的 `ATOMIC_MOVE` 替换 `ops.jsonl`。文件系统不支持原子移动时退回 `REPLACE_EXISTING`。
5. 新行始终保留。单行远小于 1 MiB；即使实现出错造出超长行，也只保留这一行，不把它丢掉。

`ops.jsonl.tmp` 与 `ops.jsonl` 同目录。Android/Linux 上 `ATOMIC_MOVE` 走 `rename(2)`，目标已存在时原子替换；`AtomicMoveNotSupportedException` 只在跨文件系统时出现，同目录的整理不会触发它。回退仍保留 `REPLACE_EXISTING` 作为防御。不要先删除 `ops.jsonl` 再移动，删除和移动之间会留下没有日志文件的窗口。

7 天按 `Duration.between(行时间, 当前时间) > Duration.ofDays(7)` 判断。1 MiB 按文件字节数计算，包含每行结尾的 `\n`。这两个数来自架构，不是本机测量值。

读取和滚动：

- `snapshot()` 读出全部行，按同样的 7 天和 1 MiB 规则过滤，返回原始行字符串（不含行尾换行），顺序是文件顺序，从最旧到最新。`LogActivity` 显示时反转成最新在前，不再编码，显示的就是文件里的行。
- 只有完整读入并且过滤真的改变了内容时，才原子写回。文件不存在时返回空列表，不创建 `logs` 目录或 `ops.jsonl`。整次读取或写入抛异常时返回空列表并保留原文件，不写 `ops.jsonl.tmp`。
- `prune()` 在进程启动时调用一次，复用 `snapshot()` 的读取、过滤和写回规则；文件不存在或读取失败时什么都不做。
- `clear()` 删除 `ops.jsonl` 和残留的 `ops.jsonl.tmp`，保留 `logs` 目录，返回是否成功。设置页的清空按钮调用它；失败时显示「清空未完成。」。
- `delete()` 先删 `ops.jsonl` 和残留的 `ops.jsonl.tmp`，再删 `logs` 目录本身；目录本来不存在也算成功，返回是否成功。删除本机数据调用它。
- 读取失败按空日志处理，日志页显示「还没有日志。」；读取失败不写回、不创建文件。写入失败只影响这一行，应用不崩溃，也不改变任何任务结果。日志是可观察性，不参与任务成败判定。
- `append`、`appendBlocking`、`snapshot`、`prune` 自己捕获 IO 异常，不向调用方抛。`clear`、`delete` 捕获 `IOException` 和运行时异常（`CancellationException` 重抛），失败返回 `false`，让设置页和删除协调知道失败。

并发：

- 所有文件操作共用一把 `ReentrantLock`。挂起函数在 `Dispatchers.IO` 上取锁，主线程不做文件 IO。锁只包住普通文件操作，在同一个 `withContext(Dispatchers.IO)` 段里获取和释放，块内不调用挂起函数。
- 未捕获异常走 `appendBlocking()`，在崩溃线程上直接取锁。它用 2 秒的 `tryLock`，拿不到锁就放弃这一行，避免进程退出被日志拖住。`appendBlocking` 只做直接追加，不做整理；崩溃行可以暂时让文件超过 1 MiB，下次启动的 `prune()` 会整理。返回前关闭本次输出流，再调用原来的处理器。
- 不做内存缓存。每次整理最多读写 1 MiB；常见路径只追加一行。这个文件规模和任务的动作次数下，重写成本可以接受，也避免缓存和崩溃路径各留一份状态。

`LogSink` 是停止控制器和未捕获异常处理器依赖的接口，包含 `suspend fun append(event)` 和 `fun appendBlocking(event)` 两个方法。`OperationLog` 实现这个接口，测试用记录事件的假实现。`snapshot()`、`clear()`、`delete()` 留在具体的 `OperationLog` 上，只给日志页和删除协调使用。`append` 和 `appendBlocking` 捕获 IO 异常后返回；`snapshot()` 返回 `List<String>`；`clear()` 和 `delete()` 捕获 IO 和运行时异常后返回 `Boolean`。

### StopController

```kotlin
class StopController(
    private val log: LogSink,
    private val scope: CoroutineScope,
) {
    private val _reason = MutableStateFlow<StopReason?>(null)
    val reason: StateFlow<StopReason?> = _reason.asStateFlow()

    fun request(reason: StopReason): Boolean {
        if (!_reason.compareAndSet(null, reason)) return false
        scope.launch {
            try {
                log.append(LogEvent.Terminal(task = 0, reason = reason))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 日志失败不影响已经设置的停止标志
            }
        }
        return true
    }

    fun clear() {
        _reason.value = null
    }
}
```

- 第一次请求设置原因并返回 `true`，同时投递一条 `stop:<原因>` 或 `fail:<原因>` 日志。重复请求返回 `false`，不再写日志，已经记录的原因保持不变。
- `reason` 是 `StateFlow`，后续执行器读 `reason.value` 或订阅它。`clear()` 留给 PR7 在任务开始时调用；PR3 没有界面入口。
- 停止标志是进程内状态。旋转屏幕和 Activity 重建保持；force-stop 或进程重启清空。日志文件跨进程保留。
- PR3 的停止按钮只用 `UserStop`。PR15 的悬浮球启用后再加入 `EmergencyStop`。
- PR3 不调用 `Shell.close()`。当前没有任务拥有正在执行的命令，PR2 的 `DeviceProbe.check()` 可能正在用同一条 shell；在检查期间关 shell 会把 root 或 SELinux 状态误判成不可用。PR7 的 `TaskEngine.stop()` 在调用线程记原因、置标志，把 `Shell.close()` 投到专用 stop 单线程，再把终态写入投递到 `task` 调度器。
- 停止按钮的界面状态随 `reason` 立即更新，日志行异步追加。PR3 没有任务可停，进程在追加完成前被杀时这一行会丢；停止标志仍然有效。
- `log.append` 自己吞掉 IO 异常；`request` 的 `launch` 再兜一层其他运行时异常，`CancellationException` 重新抛出，避免 `appScope` 的未捕获处理器结束进程。

```mermaid
sequenceDiagram
  actor User as 使用者
  participant UI as SettingsActivity
  participant Stop as StopController
  participant Log as OperationLog
  participant FS as files/logs/ops.jsonl
  User->>UI: 停止当前任务
  UI->>Stop: request(UserStop)
  Stop-->>UI: reason=UserStop
  Stop->>Log: append(Terminal(task=0, UserStop))
  Log->>FS: 追加 stop:UserStop
```

### 未捕获异常

`AutoDroidApp.onCreate` 在初始化日志之后安装 `UncaughtExceptionLogger`。它保存原来的默认处理器，异常发生时：

1. 用 `appendBlocking` 写一行 `LogEvent.Uncaught(task = 0, exceptionClass = throwable.javaClass.name)`。调用 `appendBlocking` 的代码用 `try/catch (Throwable)` 包住，确保原处理器一定执行；`appendBlocking` 自身捕获 IO 异常。
2. 无论日志写入成功还是失败，都调用原来的处理器。原来的处理器为空时直接返回。
3. 日志只带异常类名。异常 message、堆栈和界面文字都不进日志。

示例行：

```json
{"t":"2026-12-02T19:31:00+08:00","task":0,"tool":"-","result":"fail:Uncaught:java.lang.IllegalStateException"}
```

### 删除本机数据

固定路径和 Keystore 别名放在 `data/LocalData.kt`：

```kotlin
object LocalData {
    const val KEYSTORE_ALIAS = "autodroid_api_key"
    const val LOGS_DIR = "logs"
    const val OPS_LOG_FILE = "ops.jsonl"
    const val SECRETS_DIR = "secrets"
    const val SKILLS_DIR = "skills"
}
```

`KeystoreAliasEraser` 是一个只有一个方法的接口：`fun erase(alias: String): Boolean`。`AndroidKeystoreAliasEraser` 打开 `AndroidKeyStore`，别名不存在时返回 `true`，存在时调用 `deleteEntry` 并复查别名已经消失。PR3 不创建密钥；删除动作现在就能删掉将来 PR11 写入的别名。

`LocalDataEraser.eraseAll()` 在 `Dispatchers.IO` 上依次做：

1. 调用 `KeystoreAliasEraser.erase(LocalData.KEYSTORE_ALIAS)`。
2. 删除 `files/secrets` 目录，覆盖将来的 `api_key.bin`。
3. 删除 `files/skills` 目录，覆盖将来的 `verified_phrases.json`。
4. 调用 `OperationLog.delete()` 删除 `files/logs` 目录。

PR11 合并时把第 1、2 步改成先删 `files/secrets`，成功后再删 Keystore 别名；文件删除失败时不删别名。其余步骤和「每一步都继续」的规则不变。

每一步都继续执行，异常按该步失败处理；`OperationLog.delete()` 返回 `false` 时也按该步失败处理。最后返回是否全部成功。PR3 合并时三个目录都按「先删目录里的内容，再删目录」处理；`secrets` 和 `skills` 里的文件、`logs` 里的 `ops.jsonl` 和 `ops.jsonl.tmp` 都要删掉。目录本来不存在算成功。PR3 合并时删除范围是这三个固定子目录；PR8 在 `LocalData` 加 `A11Y_DIR` / `CONFIRMATION_FILE`，并在 `LocalDataEraser` 加删除 `files/a11y`；PR16 在 `LocalDataEraser` 加清 `SharedPreferences` 的 `speech`，恢复默认关闭；最终是四个目录加一个偏好。`files/` 本身和其他文件都不动，删除本机数据只删应用私有文件，不依赖备份开关。测试会放一个无关的 `files/other.txt`，删除后它仍然存在。

PR11 必须使用 `LocalData.KEYSTORE_ALIAS` 和 `LocalData.SECRETS_DIR` 创建密钥；PR7 必须使用 `LocalData.SKILLS_DIR` 创建说法文件。任何一处换了别名或目录，删除动作就会漏掉对应数据。PR16 的按键说话开关存在 `SharedPreferences`，不在四个固定目录里；PR16 按上面的交接清 `speech`。

删除本机数据不卸载应用，不撤销 Magisk 授权，不改 Typeless，不禁用 Scene，不动证书桥和 Play Integrity Fork。删除动作也不清进程内的停止标志；停止标志是内存里的任务状态，不属于本机文件数据。

### 界面

主界面在检查清单的说明文字下面加一个「设置」按钮，点击打开 `SettingsActivity`。主界面的 root 和 SELinux 行保持 PR2 的样子。

`SettingsActivity` 用 `ScrollView` 包一个垂直 `LinearLayout`，标题是「设置」，下面按顺序放：

| 区域 | 控件 | 行为 |
| --- | --- | --- |
| 本机日志 | 「查看日志」按钮 | 打开 `LogActivity` |
| 本机日志 | 「清空日志」按钮 | 弹确认框，确认后调用 `OperationLog.clear()` |
| 本机日志 | 状态文字 | 成功「日志已清空。」；失败「清空未完成。」 |
| 任务 | 「停止当前任务」按钮 | 调用 `StopController.request(UserStop)` |
| 任务 | 状态文字 | 没有原因时「没有正在执行的任务。」；有原因时「已请求停止：<原因>。」 |
| 数据 | 「删除本机数据」按钮 | 弹确认框，确认后调用 `LocalDataEraser.eraseAll()` |
| 数据 | 状态文字 | 成功「本机数据已删除。」；失败「删除未完成。」 |

清空、停止、删除各用一个独立的 `TextView`，互不覆盖；停止状态只跟随 `reason` 变化。

`SettingsActivity` 订阅 `stopController.reason`。原因不为空时停止按钮禁用，状态文字显示原因名。PR3 里停止按钮按下后一直禁用，进程重启才恢复；PR7 在任务开始时调用 `clear()`。

清空日志的确认文案是「将删除全部本机日志，且不能撤销。」删除数据的确认文案是「将删除 API 密钥、本机日志、已验证说法、无障碍确认结果（PR8 起）和按键说话开关（PR16 起），且不能撤销。不会卸载应用，也不会撤销 Magisk 授权。」两个操作都用平台 `AlertDialog`，不引入 AppCompat。

`LogActivity` 用「本机日志」标题加一个平台 `ListView`。`onResume` 读取 `OperationLog.snapshot()` 返回的原始行字符串，把行反转成最新在前，交给 `ArrayAdapter`；空列表时 `ListView` 显示「还没有日志。」。每行是原始 JSONL，原样显示，不解析、不补字段。日志页只读，清空按钮在设置页。

### 启动与线程

`AutoDroidApp` 的 `filesDir` 在属性初始化阶段还不可用，日志、停止控制器和删除器放在 `onCreate` 里用 `lateinit` 初始化，顺序如下：

1. `super.onCreate()`。
2. 建 `OperationLog`，路径是 `files/logs/ops.jsonl`。
3. 建 `StopController(operationLog, appScope)`。
4. 建 `LocalDataEraser(filesDir, operationLog, AndroidKeystoreAliasEraser(), LocalData.KEYSTORE_ALIAS)`。
5. 安装未捕获异常处理器。
6. `appScope.launch { operationLog.prune() }`。
7. `appScope.launch { deviceProbe.check() }`。

`prune()` 和 `deviceProbe.check()` 并发启动，各自切到 IO 和 `root-shell` 调度器。主线程只建对象和启动协程。设置页、日志页的协程在 `onDestroy` 取消；停止标志和日志在进程级对象里，Activity 重建不重建它们。

### 边界

- PR3 不引入 `TaskState`、`TaskEngine`、工具网关、模型客户端或通知栏停止。停止标志是给 PR7 的接口，不是可运行的任务停止。
- PR3 的应用代码不执行 `input`、`settings`、`am`、`uiautomator` 或 `setenforce`。PR2 的 `getenforce` 探针保持只读。
- PR3 不创建 API 密钥、不匹配说法、不维护已验证应用列表。删除动作只清这些将来的固定目录。
- PR3 不申请权限，不加 service、receiver、provider 或前台服务，不发网络请求，不上传日志。
- 日志只有 `files/logs/ops.jsonl` 一份，没有第二张调试日志表，也没有 logcat 截图或指标后端。

## 关键实现

1. 新建 `task/StopReason.kt`，本 PR 只有 `UserStop(false)`。其余原因随 PR4 到 PR7 的生产者加入。
2. 新建 `log/LogEvent.kt`、`log/LogSink.kt`、`log/LogLine.kt`、`log/OperationLog.kt`、`log/UncaughtExceptionLogger.kt`。`LogEvent` 先有 `Terminal(task, reason)` 和 `Uncaught(task, exceptionClass)` 两个成员；`LogRecord` 用 `internal`，只含六个字段。`OperationLog` 的 `append`、`appendBlocking`、`snapshot`、`prune` 捕获 IO 异常；`snapshot` 返回 `List<String>`；`clear`、`delete` 捕获 IO 和运行时异常后返回 `Boolean`。
3. 新建 `task/StopController.kt`，按上面的 `StateFlow`、`compareAndSet`、`request`、`clear` 实现。
4. 新建 `data/LocalData.kt`、`data/KeystoreAliasEraser.kt`、`data/LocalDataEraser.kt`。`KeystoreAliasEraser` 接口和 `AndroidKeystoreAliasEraser` 实现都放在 `KeystoreAliasEraser.kt` 这一个文件里。
5. 改 `AutoDroidApp.kt`：`appScope` 保持属性；`operationLog`、`stopController`、`localDataEraser` 改成 `lateinit`，在 `onCreate` 里初始化；安装异常处理器；启动 `prune()` 和 `deviceProbe.check()`。
6. 改 `ui/MainActivity.kt` 和 `res/layout/activity_main.xml`：加「设置」按钮，点击打开 `SettingsActivity`。
7. 新建 `ui/SettingsActivity.kt`、`res/layout/activity_settings.xml`、`ui/LogActivity.kt`、`res/layout/activity_log.xml`、`res/layout/item_log_line.xml`。设置页按上面的区域和文案实现；日志页用 `ListView`，行布局用等宽字体。
8. 改 `res/values/strings.xml`，加入标题、按钮、状态、确认框和空日志文案。改 `AndroidManifest.xml`，加两个 `android:exported="false"` 的 Activity，不加入 intent-filter、权限、service、receiver 或 provider。
9. 改 `app/build.gradle.kts`，在 `dependencies` 加 `testImplementation("org.json:json:20240303")`。运行时不加新依赖；Android 自带 `org.json`。
10. 加 JVM 测试：
    - `log/LogLineTest.kt`：`UserStop` 和 `Uncaught` 各断言一条完整 JSON 字符串；`Terminal` 和 `Uncaught` 的完整字段；`task`、`tool`、`result` 的值；`arg` / `ms` 为空的省略；JSON 解析回来的字段一致。
    - `log/OperationLogTest.kt`：追加两行；读取顺序；7 天前的行被删（用两个固定时钟，或先按行格式写入 8 天前的行，再用「现在」的时钟追加）；`snapshot()` 写回过滤结果；`snapshot()` 返回原始行字符串；文件不存在时 `snapshot()` 返回空且不创建 `logs` 或 `ops.jsonl`；读取失败时原字节不变；底层写入抛 IO 异常时 `append` 正常返回；`clear()` / `delete()` 遇到非 IO 运行时异常时返回 `false`，不向调用方抛；接近 1 MiB 的文件追加后不超过上限且保留最新行；第一行时间无法解析时重新整理；`clear()` 删文件并返回 `true`；`delete()` 删目录并返回 `true`，目录不存在也返回 `true`；无关文件不动。
    - `task/StopControllerTest.kt`：第一次请求返回 `true` 并产生一条 `Terminal`；第二次返回 `false` 且不重复写；`clear()` 后可再次请求；`LogSink.append` 抛 `IOException` 时 `request()` 仍返回 `true`，异常不传播。
    - `log/UncaughtExceptionLoggerTest.kt`：异常 message 含一段构造的界面文字时，日志只有类名；原处理器被调用；日志写入失败（包括 `appendBlocking` 抛 `Throwable`）也继续调用原处理器。
    - `data/LocalDataEraserTest.kt`：用临时根目录和假的 `KeystoreAliasEraser`；先往 `secrets/api_key.bin`、`skills/verified_phrases.json`、`logs/ops.jsonl` 放文件，删除后三个非空目录都不存在；`other.txt` 保留；别名传给假实现；某一步失败时返回 `false` 且继续删其余目标；某一步抛非 IO 运行时异常时也按该步失败处理并继续。
11. 加设备测试 `data/AndroidKeystoreAliasEraserTest.kt`：在 `AndroidKeyStore` 里生成一个测试别名的 AES 密钥，确认别名存在，调用 `erase` 后不存在，再调用一次仍返回 `true`。测试不碰生产别名。
12. 构建、跑 JVM 测试和设备测试，按下面的验证表检查。

文件结构：

```text
app/src/main/java/com/autodroid/assistant/
├── AutoDroidApp.kt                 （修改）
├── log/
│   ├── LogEvent.kt
│   ├── LogSink.kt
│   ├── LogLine.kt
│   ├── OperationLog.kt
│   └── UncaughtExceptionLogger.kt
├── task/
│   ├── StopReason.kt
│   └── StopController.kt
├── data/
│   ├── LocalData.kt
│   ├── KeystoreAliasEraser.kt
│   └── LocalDataEraser.kt
└── ui/
    ├── MainActivity.kt              （修改）
    ├── SettingsActivity.kt
    ├── LogActivity.kt
    └── StatusTexts.kt               （不改）
```

测试文件：

```text
app/src/test/java/com/autodroid/assistant/
├── log/LogLineTest.kt
├── log/OperationLogTest.kt
├── log/UncaughtExceptionLoggerTest.kt
├── task/StopControllerTest.kt
└── data/LocalDataEraserTest.kt

app/src/androidTest/java/com/autodroid/assistant/
└── data/AndroidKeystoreAliasEraserTest.kt
```

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`。
- `com.autodroid.assistant` 已安装并授权。重装后 uid 可能变化，先 `dumpsys package ... | grep userId=` 记录 uid；优先在 Magisk 超级用户页授权，若本机直接拒绝新的 su 请求（没有弹窗），按执行记录用 `magisk --sqlite` 写入 `uid=<uid>|policy=2`，再用一条只读 su 命令确认。
- JDK 17、SDK Platform 37.0、Gradle wrapper 9.3.1、AGP 9.1.1。
- 使用 debug APK，`run-as` 可读应用私有目录。
- `connectedDebugAndroidTest` 结束后 Gradle 会卸载应用。检查表分两段：第一段跑构建、JVM 测试、安装包检查和设备测试；第二段从重新安装和按当时 uid 授权开始，再做界面和日志检查。

### 检查表

#### 第一段：构建、JVM 测试与安装包

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 构建 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` | `BUILD SUCCESSFUL`；JVM 测试全部通过；只出现已有的 D8 API 37 警告 |
| 运行时依赖 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | 仍只有 libsu、协程及其传递依赖；没有 `org.json:json`、AppCompat、Compose |
| 清单 | `apkanalyzer manifest print`、`aapt2 dump permissions` | 三个 Activity：`MainActivity` 导出，`SettingsActivity` 和 `LogActivity` 不导出；无权限、service、receiver、provider；min/target 37；`allowBackup=false` |
| 7 天滚动 | `OperationLogTest` 用两个固定时钟（或先按行格式写入 8 天前的行，再用「现在」的时钟追加） | 旧行被删，新行保留；`snapshot()` 也会删掉过期行并写回 |
| 1 MiB 滚动 | `OperationLogTest` 直接构造接近 1 MiB 的合法行，追加一行 | 文件长度不超过 `1024 * 1024` 字节；最新行在文件里；最旧的行被丢 |
| Keystore 别名 | `./gradlew :app:connectedDebugAndroidTest` | `AndroidKeystoreAliasEraserTest` 通过；测试别名删除后 `containsAlias` 为假；重复删除返回 `true`；跑完应用已卸载 |

#### 第二段：重装后的设备验收

先执行 `adb install -r` 重装，按当时的 uid 授权：优先走 Magisk 超级用户页，本机拒绝新 su 弹窗时用 `magisk --sqlite` 写入 `uid=<uid>|policy=2`，再用一条只读 su 命令确认；然后做下面的检查。

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 启动与回归 | 重装后打开应用 | 主界面仍显示 root「可用」、SELinux「Enforcing」；底部出现「设置」按钮；没有崩溃 |
| 停止日志（第一次停止） | 设置 → 清空日志 → 确认，再按「停止当前任务」，等 1 秒；执行 `adb shell run-as com.autodroid.assistant cat files/logs/ops.jsonl` | 状态变为「已请求停止：UserStop。」；停止按钮禁用；恰好一行 `stop:UserStop`；`task` 为 0，`tool` 为 `-`，没有 `arg` 和 `ms`；`t` 是带偏移的秒级时间；没有崩溃 |
| 重复停止 | 再次点击停止（按钮已禁用）；回到主界面再进设置 | 日志仍是一行；状态仍是 `UserStop`；按钮仍禁用 |
| 旋转 | 在设置页旋转屏幕 | 状态和按钮禁用状态保持；日志文件不变 |
| 进程重启 | `am force-stop` 后重新打开 | 设置页状态回到「没有正在执行的任务。」，按钮可用；日志行仍在 |
| 日志页 | 设置 → 查看日志 | 显示原始 JSONL，最新在前；字段只有 `t`、`task`、`tool`、`result`；空文件显示「还没有日志。」 |
| 清空日志 | 设置 → 清空日志 → 确认 | 状态「日志已清空。」；`files/logs/ops.jsonl` 不存在；日志页空 |
| 删除数据 | 进程重启后按钮已恢复；再按一次停止生成一条日志（停止标志会再次置 `UserStop`）。用 `run-as` 建 `files/secrets/api_key.bin`、`files/skills/verified_phrases.json`、`files/other.txt`，先 `ls -l` 确认三个夹具；设置 → 删除本机数据 → 确认 | 状态「本机数据已删除。」；`files/logs`、`files/secrets`、`files/skills` 都不存在；`files/other.txt` 仍在；日志页空 |
| 未捕获异常 | 启动应用后 `adb shell am crash com.autodroid.assistant` | 日志多一行 `fail:Uncaught:<类名>`；行里没有异常 message 或界面文字；应用按系统默认处理器退出 |
| 字段白名单 | 把 `ops.jsonl` 拉到本机，逐行 `json.loads` 检查键集合 | 每行的键都在 `t`、`task`、`tool`、`arg`、`result`、`ms` 之内；没有控件正文、XML、stdout 或 stderr |
| 无关写入 | 检查应用私有目录和 `logcat` | 应用只写 `files/logs/ops.jsonl` 和整理时的临时文件；没有写到共享存储；没有日志上传 |

### 命令

```bash
# 第一段：构建、JVM 测试、依赖和清单检查
./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath

# 设备测试会卸载应用；跑完按当时 uid 在 Magisk 里重新授权
./gradlew :app:connectedDebugAndroidTest

# 第二段：重装后的设备验收
adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <pixel-serial> shell dumpsys package com.autodroid.assistant | grep userId=
adb -s <pixel-serial> shell am force-stop com.autodroid.assistant
adb -s <pixel-serial> shell am start -W -n com.autodroid.assistant/.ui.MainActivity

adb -s <pixel-serial> shell run-as com.autodroid.assistant cat files/logs/ops.jsonl
adb -s <pixel-serial> shell run-as com.autodroid.assistant ls -R files

adb -s <pixel-serial> shell run-as com.autodroid.assistant mkdir -p files/secrets files/skills
adb -s <pixel-serial> shell "run-as com.autodroid.assistant sh -c 'echo test > files/secrets/api_key.bin'"
adb -s <pixel-serial> shell "run-as com.autodroid.assistant sh -c 'echo test > files/skills/verified_phrases.json'"
adb -s <pixel-serial> shell "run-as com.autodroid.assistant sh -c 'echo keep > files/other.txt'"
adb -s <pixel-serial> shell run-as com.autodroid.assistant ls -l files/secrets/api_key.bin files/skills/verified_phrases.json files/other.txt

adb -s <pixel-serial> shell am crash com.autodroid.assistant
```

字段白名单可以在把日志拉到本机后检查：

```bash
adb -s <pixel-serial> shell run-as com.autodroid.assistant cat files/logs/ops.jsonl > /tmp/ops.jsonl
python3 - <<'PY'
import json

allowed = {"t", "task", "tool", "arg", "result", "ms"}
for line in open("/tmp/ops.jsonl", encoding="utf-8"):
    record = json.loads(line)
    assert set(record) <= allowed, record
print("ok")
PY
```

### 失败判定

构建或 JVM 测试失败、运行时多出 `org.json:json`、清单出现新权限或额外组件、停止按钮没有设置停止标志、重复停止写出第二行日志、停止行不是 `stop:UserStop`、旋转丢失停止标志、force-stop 后停止标志仍在、日志跨进程丢失、7 天或 1 MiB 规则不成立、日志行出现六字段之外的键、日志包含控件正文或异常 message、日志 IO 失败导致进程崩溃、读取失败后 `ops.jsonl` 被清空或重新创建、清空或删除失败却显示成功、删除后 `files/logs`、`files/secrets`、`files/skills` 仍有残留（PR8 起还包括 `files/a11y`，PR16 起还包括按键说话开关未清除）、无关文件被删、Keystore 测试失败、PR2 的 root 或 SELinux 状态回归，任一条出现，PR3 都不算完成。

## 风险与决策

- **停止标志与 shell。** PR3 的停止按钮只设置停止标志，不调用 `Shell.close()`。当前没有任务拥有命令，PR2 的探针可能正在用同一条 shell；在检查期间关 shell 会把 root 或 SELinux 误判成不可用。PR7 的 `TaskEngine.stop()` 在调用线程记原因、置标志，把 `Shell.close()` 投到专用 stop 单线程，并接上同一个 `StopController`。这条边界来自 PR3 的「停止按钮作用于标志本身」。
- **停止后的 shell 状态。** PR3 的停止按钮不调用 `Shell.close()`，这条由代码审查确认。PR3 的停止按钮不触发 `DeviceProbe.check()`，停止后主界面的 root/SELinux 仍是上一次检查的结果，不能用来判断当前 shell 是否仍存活；shell 生命周期在 PR7 的任务停止测试里覆盖。
- **任务序号 0。** PR3 没有任务，停止行和未捕获行写 `task: 0`。PR7 从 1 开始编号，任务开始时调用 `clear()`；有任务时的未捕获行读当前任务序号。日志页不解释这个数，原样显示。
- **停止原因只放本 PR 能生产的值。** PR3 只有 `UserStop`。PR4 到 PR7 加入各自原因时只填 `isFailure`；PR7 的 `TrailingObservationFailed` 需要把底层原因接进 `result`，到那时改拼接，不新增字段。这样本 PR 不维护没有生产者的枚举成员，也不和架构的停止原因表形成第二份需要同步的清单。
- **Keystore 别名和目录是跨 PR 契约。** PR11 必须用 `LocalData.KEYSTORE_ALIAS` 和 `LocalData.SECRETS_DIR`，PR7 必须用 `LocalData.SKILLS_DIR`。任何一处换名，删除本机数据都会漏掉对应数据。PR3 的删除器合并时只认这三个固定目录，不扫描整个 `files/`；PR8 加 `files/a11y`，PR16 加 `speech` 偏好，最终是四个目录加一个偏好。
- **日志页原样显示 JSONL。** 每行只有六个字段，显示原始行就能保证不补字段、不泄漏额外内容。日志页用 `ListView`，1 MiB 上限下不需要把整份日志塞进一个 `TextView`。
- **日志写入失败不改变任务结果。** 日志是可观察性，不是任务门。`append`、`appendBlocking`、`snapshot`、`prune` 捕获 IO 异常后返回，停止按钮和启动探针不因日志失败崩溃；`clear`、`delete` 捕获 IO 和运行时异常后返回 `Boolean`，删除协调和设置页据此显示失败。写入失败时这一行丢失，下一次追加继续；停止标志、删除结果和 PR2 的探针状态都不受日志 IO 影响。
- **`clear` / `delete` 的异常范围是已合并后的补丁。** 已提交的 `OperationLog.clear` / `delete` 与 `LocalDataEraser.deleteTree`（`791bafa`）只捕获 `IOException`；本 Plan 要求扩到运行时异常并返回 `false`，`OperationLogTest` 和 `LocalDataEraserTest` 各补非 IO 异常用例。按本 Plan 验收前先补这处。
- **崩溃路径是尽力而为。** `appendBlocking` 用 2 秒 `tryLock`，拿不到锁就放弃；拿不到锁或写入失败都继续调用原处理器。崩溃路径只直接追加，不做整理。日志里只有异常类名，没有 message 和堆栈。
- **停止日志是异步投递。** 停止标志和界面先更新，日志行随后写入；PR3 没有任务，进程在写入前被杀时这一行会丢。PR7 接管停止入口后，任务里的停止行按任务序号写；PR3 的 `task: 0` 行只属于当前这个没有任务的设置页。
- **删除动作与 Activity 生命周期。** 清空和删除从设置页的协程启动；旋转会取消未完成的协程，用户再次点击可以重试。删除动作是幂等的，重复执行不会扩大范围。
- **删除数据与运行中的任务。** PR3 没有任务；PR7 接入后需要决定任务运行期间是否禁用删除，或先停止再删。这个决定不在 PR3 里提前写死。
- **`filesDir` 不能在属性初始化阶段读取。** `Application` 的属性初始化发生在 `attachBaseContext` 之前；`operationLog`、`stopController`、`localDataEraser` 放在 `onCreate` 里用 `lateinit` 建，避免启动时拿不到 `filesDir`。
- **测试依赖版本。** `org.json:json:20240303` 已在 Maven Central 确认存在。如果构建环境解析不到，记录实际错误并换成可用的版本，不改运行时依赖。
- **设备测试会卸载应用。** `connectedDebugAndroidTest` 结束后包被卸载，重装后 uid 可能变化；重新安装后按当时的 uid 授权：优先走 Magisk 超级用户页，本机拒绝新 su 弹窗时用 `magisk --sqlite` 写入 `uid=<uid>|policy=2`，再跑界面检查。

交付位置：`doc/plans/tech-plan/2026-12-02-pr3-local-log-stop-delete.md`。本地稿，尚未提交。

## 执行记录

执行日期：2026-12-02。执行环境：Pixel 8（shiba，`38291FDJH00BSK`），系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`；JDK 17、Gradle wrapper 9.3.1、AGP 9.1.1。重装后 uid 为 10349，Magisk `policies` 中 `policy=2`。所有改动在工作区，未提交。

### 实现

- `log`：`LogEvent`、`LogSink`、`LogLine`、`OperationLog`、`UncaughtExceptionLogger`。六字段行，7 天或 1 MiB，快速追加和同目录原子替换；`append`、`appendBlocking`、`snapshot`、`prune` 吞掉 IO 异常；崩溃路径 2 秒 `tryLock` 后只追加。
- `task`：`StopReason.UserStop`、`StopController`。`StateFlow` 加 `compareAndSet`，不调用 `Shell.close()`。
- `data`：`LocalData`、`KeystoreAliasEraser`、`AndroidKeystoreAliasEraser`、`LocalDataEraser`。只删别名 `autodroid_api_key` 和 `logs`、`secrets`、`skills`。
- 界面：主界面「设置」；`SettingsActivity` 查看、清空、停止、删除；`LogActivity` 用 `ListView` 按原始 JSONL 显示，最新在前。两个 Activity `exported=false`。
- 测试依赖 `org.json:json:20240303`。JVM 测试 25 条新增，设备测试新增 `AndroidKeystoreAliasEraserTest`。

### 验证结果

| 检查 | 结果 |
| --- | --- |
| 构建 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` 为 `BUILD SUCCESSFUL`；只出现已有的 D8 API 37 警告 |
| JVM 测试 | 36 条全部通过：原有 11 条，新增 `LogLineTest` 4、`OperationLogTest` 11、`UncaughtExceptionLoggerTest` 2、`StopControllerTest` 4、`LocalDataEraserTest` 4 |
| 运行时依赖 | `debugRuntimeClasspath` 仍只有 kotlin-stdlib、libsu 6.0.0、coroutines-android 1.8.0 及其传递依赖；没有 `org.json:json`、AppCompat、Compose |
| 清单 | 三个 Activity：`MainActivity` 导出，`SettingsActivity` 和 `LogActivity` 不导出；无权限、service、receiver、provider；min/target 37；`allowBackup=false` |
| 设备测试 | `./gradlew :app:connectedDebugAndroidTest` 在 Pixel 8 上 4 条全部通过，含 `AndroidKeystoreAliasEraserTest`；跑完应用已卸载 |
| 启动 | 重装并授权 uid 10349 后，主界面 root「可用」、SELinux「Enforcing」，有「设置」 |
| 停止 | 状态变为「已请求停止：UserStop。」，按钮禁用；再次点击和重新进入设置都不增加日志 |
| 停止日志 | `files/logs/ops.jsonl` 恰好一行 `{"t":"2026-12-02T20:29:12+08:00","task":0,"tool":"-","result":"stop:UserStop"}` |
| 旋转 | 设置页旋转后停止状态和按钮禁用保持，日志文件不变；随后恢复原来的旋转设置 |
| 进程重启 | force-stop 后状态回到「没有正在执行的任务。」，按钮可用，日志行仍在 |
| 日志页 | 原始 JSONL，含 `stop:UserStop` 和 `"task":0`；清空后显示「还没有日志。」 |
| 清空 | 状态「日志已清空。」，`ops.jsonl` 不存在 |
| 删除 | 状态「本机数据已删除。」；`files/logs`、`files/secrets`、`files/skills` 不存在；`files/other.txt` 内容仍是 `keep` |
| 未捕获异常 | `am crash` 后日志一行为 `fail:Uncaught:android.app.RemoteServiceException$CrashedByAdbException`；行内没有 `shell-induced crash`；logcat 出现 `FATAL EXCEPTION`，进程被系统杀掉 |
| 字段白名单 | 停止行和崩溃行的键都在 `t`、`task`、`tool`、`result` 内，没有 `arg`、`ms` |
| 无关写入 | 应用只留下 `files/logs/ops.jsonl`；没有 `ops.jsonl.tmp`，没有写到共享存储 |

### 偏差与记录

- **日志行按固定字段顺序拼接。** `org.json:json:20240303` 的 `JSONObject.toString()` 走 `HashMap`，键顺序和 Android 的插入顺序不同。`JSONStringer.object()` 在两个库上的方法描述也不一样，JVM 测试会 `NoSuchMethodError`。编码改用 `JSONObject.quote` 按 `t`、`task`、`tool`、`arg`、`result`、`ms` 拼接。真机上的停止行和方案示例一致。
- **重装后的 root 授权写进 Magisk 数据库。** `connectedDebugAndroidTest` 卸载应用后 uid 从 10347 变为 10349。这台手机会直接拒绝新的 su 弹窗，所以用 `magisk --sqlite` 写入 `uid=10349|policy=2`，效果和超级用户页勾选相同。
- **确认框按钮用「确定」和「取消」。** 方案规定了确认正文，没有规定按钮文字。
- **验收结束后私有目录里还留着崩溃那一行。** 测试夹具 `files/other.txt` 已删掉。`files/logs/ops.jsonl` 仍是 `am crash` 写下的那一行。

按计划的失败判定逐条核对后，构建、JVM 测试、设备测试和重装后的界面、日志、清空、删除、崩溃行都达到预期。改动尚未提交。
