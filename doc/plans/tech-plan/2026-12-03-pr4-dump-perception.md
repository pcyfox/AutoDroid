# AutoDroid dump 感知与屏幕模型 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 4 — dump 感知与屏幕模型」，以及正文的「进程与线程」「模块」「一次任务的时序」「屏幕模型」「API / 接口」（`Observation`、`ScreenNode`、`ObservationStore`）「数据存放、保留与删除」（dump XML）「失败语义」（`DumpFailed`、`HollowDump`）「延迟预算」；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 建立了 `com.autodroid.assistant` 的最小工程，PR2 接入了进程内唯一的 root shell 和 root / SELinux 检查，PR3 加上了本机日志、停止标志和删除本机数据。当前应用能显示设备状态、打开设置、查看和清空日志，但还没有任何读屏代码；`AutoDroidApp` 持有 `appScope`、`deviceProbe`、`operationLog`、`stopController`、`localDataEraser`，主界面没有观察入口。

PR4 是架构里的第一条观察通路。前两档只用 `uiautomator dump`，无障碍快照要等 PR9，而且只在实测表明 dump 是主要瓶颈或坐标点击成功率不够时才引入。PR5 的安全闸、PR6 的 `tap_node`、PR7 的任务引擎都要读 `Observation` / `ScreenNode`，所以 PR4 要先把字段、编号、父编号、临时文件和空壳条件固定下来。PR4 不建任务、不做安全判定、不发网络请求。

2026-12-02 在本机和目标设备上核对到：

- Pixel 8（shiba）系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，root 域是 `u:r:magisk:s0`。root 域 `uiautomator dump` 写入应用缓存目录成功（架构「进程与线程」）。这条只证明了写入，没有证明应用进程随后能读到同一个文件；PR4 要补这一步。
- dump 耗时：亮屏锁屏 2.390 秒和 2.380 秒，解锁后 launcher 3.460 秒；息屏是 14 个无文字节点、5219 字节；锁屏 77 个节点、10 个可点击；launcher 41 个节点、23 个可点击。一次 dump 不能假设同时有状态栏和当前应用。
- 评估把 dump 写到 `/sdcard/ui.xml` 时文件权限是 660。产品不把 dump 放共享存储。
- 当前 `ShellRunner.exec(command, timeoutSec = 15)` 在 `root-shell` 单线程上串行；`ShellResult` 用 `timedOut` 和 `cancelled` 区分超时与 shell 中断。`StopController` 只有 `UserStop`，且不调用 `Shell.close()`，这是 PR3 的边界。
- 当前 JVM 测试用 JUnit 4、`runBlocking` 和假 `ShellRunner`，测试依赖里还有 `org.json:json`；没有 Robolectric，也没有 `unitTests.isReturnDefaultValues`。`android.graphics.Rect` 的构造和方法在本地单元测试里是桩，不能用来断言坐标。这是本 Plan 用纯 Kotlin `Bounds` 承载 `ScreenNode.bounds` 的原因。

PR4 不新增运行时依赖、不申请权限、不加 Activity / service / receiver / provider、不接网络、不接无障碍。

## 核心目标

1. 建立一条从唯一 root shell 到 `Observation` 的本地通路：dump 写到应用缓存目录的固定临时文件，解析出架构列出的全部 `ScreenNode` 字段，节点编号每次观察从 1 起、父编号只留在本地；临时文件在 `finally` 删除、进程启动时清残留；不写 `/sdcard`，不发网络。
2. 把屏幕模型固定成 PR5 到 PR7 可直接使用的契约：`ObservationStore` 只保留当前观察，`replace` 之后旧编号查不到，`currentObservationId()` 返回当前编号或 null；空壳条件由 `isHollow` 唯一表达，`Observation` 不存可以和安全闸结论矛盾的字段。

## 核心设计

### 范围与边界

本 PR 只做 `perception` 包和 `AutoDroidApp` 的启动清理：

- 新增 `Bounds`、`ScreenNode`、`Observation`、`isHollow`、`DumpResult`、`DumpFile`、`DumpParser`、`ScreenDumper`、`ObservationStore`。
- 修改 `AutoDroidApp.onCreate`，在启动时删除上一次残留的 dump 临时文件。
- 新增 JVM 测试和一条设备测试。PR4 没有界面入口，真实 dump 由设备测试驱动。

以下内容不在 PR4：

- **PR5 的安全闸**：锁屏、通知栏、密码、支付、`ScreenUnclear`、`NodeLimit`、`SensitivePassword`、`SensitivePayment`、`SensitiveLockscreen` 都不在 PR4。PR4 只提供 `isHollow` 的纯判定；`HollowDump` 的原因由 PR5 的安全闸返回，终态行由 PR7 写，PR4 不写 `SafetyGate`、`SafetyVerdict`，也不停任务。
- **PR6 的命令目录和执行器**：`tap_node`、`press_key`、`launch_app`、亮度、音量、前台包读取、`open_settings`、`swipe`、`allowsEmptyStdout` 都不在 PR4；`type_text` 属 PR10，`ToolGateway` 和 `screenText` 属 PR13。PR4 的 dump 命令是 `perception` 内的局部常量，不进入 PR6 的命令目录。
- **PR7 的任务引擎与停止原因**：没有 `TaskEngine`、`TaskState`、观察/动作/请求预算、日志和终态映射。PR4 不新增 `StopReason`；`DumpResult.Failed` 和 `isHollow` 是感知层结果，`HollowDump` 的原因由 PR5 返回，`DumpFailed` 由 PR7 映射，终态行都由 PR7 写。
- 无障碍快照、截图、模型、UI、权限、前台服务都不在 PR4。
- 不把从手机拷回的真实 dump XML 放进仓库。单元测试用合成 XML，设备测试在手机上临时生成，跑完删除。

`ScreenNode` 的字段按 API 段一次补齐；`Observation` 只存 `observationId` 和 `nodes`。父编号只留在内存，不进入模型载荷；模型载荷的字段筛选是 PR5 / PR13 的事。

### 包与文件

| 文件 | 内容 | 职责 |
| --- | --- | --- |
| `perception/ScreenModel.kt` | `Bounds`、`ScreenNode`、`Observation`、`Observation.isHollow()` | 屏幕模型和空壳纯判定 |
| `perception/DumpResult.kt` | `Success`、`Failed`、`Cancelled` | 一次 dump 的感知层结果 |
| `perception/DumpFile.kt` | `NAME`、`inCache(cacheDir)`、`delete(cacheDir)` | 缓存临时文件的固定名字和删除 |
| `perception/DumpParser.kt` | `parse(file): List<ScreenNode>?` | XML 解析、编号、父编号、缺省 |
| `perception/ScreenDumper.kt` | `read(): DumpResult` | 预删除、预创建、执行命令、文件检查、解析、`finally` 删除、`observationId` |
| `perception/ObservationStore.kt` | `replace(next)`、`node(id)`、`currentObservationId()` | 当前观察的唯一持有者 |
| `AutoDroidApp.kt` | 启动清理一行 | 进程启动时删除残留 dump |

`perception` 的模型和解析器不依赖 Android 框架类；`ScreenDumper` 也不依赖 Android 框架类，外部输入只有 `ShellRunner` 和 `cacheDir`。这样 JVM 单元测试不需要 Robolectric，设备测试只验证真实 dump 和 shell。

### dump 命令与临时文件

**位置与名字。** 临时文件是 `cacheDir/ui-dump.xml`，`cacheDir` 取 `Application.cacheDir`，主用户下是 `/data/user/0/com.autodroid.assistant/cache`。不用 `filesDir`，不用 `/sdcard`，不用 `externalCacheDir`。固定名字让启动清理不需要扫描目录，也让残留文件和本次 dump 一一对应。`DumpFile.NAME = "ui-dump.xml"`。

**命令形状。** 命令是一整行：

```text
uiautomator dump <临时文件绝对路径>
```

- 已经在 root shell 里，不再套 `su -c`，不加引号（缓存路径没有空格）。
- 不加 `--compressed`。这个选项没有被本机验证过，而且可能裁掉安全闸要看的节点；架构要求一次 dump 解析出全部字段。需要压缩时另做决定。
- 不重定向 stdout，不用 `cat` 回读；文件由 `uiautomator dump` 自己写。
- 不加 `chmod`、`restorecon` 或别的后置命令作为固定写法。它们只在下面的可读性检查失败时按实际结果追加，最终整行记录在执行记录里。
- 这一行是 `perception` 的局部常量，不是 PR6 的命令目录条目。PR6 的命令目录收 `input`、`settings`、`am` 等已验证命令，dump 留在感知层。

**执行前后的文件和结果。** `ScreenDumper.read()` 按下面的顺序做：

1. 删除上一次残留的 `cacheDir/ui-dump.xml`。删除失败且文件仍存在时返回 `Failed`，不执行命令，避免读到旧 XML。
2. 由应用进程预创建一个空文件，让文件的属主和 SELinux 标签属于应用；root 的 `uiautomator dump` 覆盖同一个 inode。预创建失败时先尝试删除文件，再返回 `Failed`。这一步是为了让应用随后能读和删，不是给 dump 提供目录。
3. `shell.exec("uiautomator dump " + file.absolutePath)`，用默认的 15 秒超时。一次尝试，不轮询，不重试。
4. 结果判定：`cancelled` 为真返回 `Cancelled`；`timedOut` 为真、退出码非 0、文件不存在、文件长度为 0、解析返回 `null`，都返回 `Failed`。退出码为 0 但没有留下可解析文件，也是 `Failed`，和架构「失败语义」一致。
5. 解析成功时返回 `Success(Observation)`。从预创建之后到解析结束都在 `try/finally` 里；成功、失败、取消和异常路径都删除临时文件。删除失败不改变本次结果，下一次 dump 的预删除和下次启动清理会再试。

`stdout` 和 `stderr` 只留在 `ShellResult` 里，不写日志、不写文件、不显示；dump 成功与否看文件和解析，不看 stdout。`timedOut` 在感知层是 `Failed`，到 PR7 映射成 `DumpFailed`，不是 `CommandTimeout`。

**可读性验证。** 应用进程能否读到 root 写出的文件是本 PR 的关键未知。预创建空文件让属主属于应用，正常情况下 root 只做截断和写入；仍要按「核心验证」在设备上核对。核对时先用 `run-as` 建一个空文件，模拟 `ScreenDumper` 的预创建；直接让 root 创建看到的是回退路径。

- `ls -lZ` 看属主、权限和 SELinux 标签；属主必须是应用 uid，标签与父缓存目录一致，先 `ls -Z <cacheDir>` 读父目录 context。
- `run-as com.autodroid.assistant head -c 200 cache/ui-dump.xml` 看应用 uid 能否读。
- `run-as com.autodroid.assistant rm -f cache/ui-dump.xml` 验证应用能删除真实 dump，读取之后执行。
- 设备测试本身是最终判据：`ScreenDumper.read()` 能解析出节点，就说明应用读到了。

如果文件变成 root 所有或应用读不到，按下面的顺序处理，每一步都在设备上复验，并把最终命令记进执行记录：

1. 在 dump 命令后追加 `chmod 0644 <路径>`，解决权限位。
2. 权限位正确但 SELinux 拒绝时，追加 `restorecon <路径>`，必要时用 `chcon` 设成应用缓存标签；`chcon` 前先用 `ls -Z <cacheDir>` 读父目录 context，不把文件移到 `/sdcard`。
3. 两种都不可行时，PR4 保持未完成，记录 `ls -lZ` 和 avc 拒绝，不用「解析 stdout」或共享存储绕过架构。

如果这个构建的 `uiautomator dump` 不接受已经存在的目标文件（预创建失效），改为先删除、让 root 自己创建文件，再按上面的 1、2 处理属主和标签；如果它接受文件但重建了 inode，属主会变成 root，也走同一条 `chmod` / `restorecon` 路径。命令形状仍然是 `uiautomator dump <路径>`，只是文件的创建者变成 root。

### 解析器与节点字段

**解析器选择。** 用 `DocumentBuilderFactory` / `DocumentBuilder` 读文件，遍历 DOM。理由：

- `DocumentBuilderFactory` 在 Android 和 JDK 里都有，不新增依赖；`DocumentBuilder.parse(File)` 直接按 XML 声明的编码读，中文不需要另做解码。
- 当前 dump 是 15–30 KB、约 112 个节点的量级，DOM 的内存和遍历成本远小于一次 2.4–3.5 秒的 dump；PR4 不引入流式解析的额外状态。
- `Xml.newPullParser()` 是 Android 专有，JVM 单元测试会落到桩；`org.xmlpull.v1.XmlPullParserFactory` 要么加测试依赖，要么改到设备上测。DOM 让解析器在 JVM 和 Android 上用同一套代码。

解析器不为 DTD 或外部实体做额外配置；dump 由本机 root shell 写出，不来自网络。XML 损坏、根元素不是 `hierarchy`、读文件失败，`DumpParser.parse` 返回 `null`，由 `ScreenDumper` 变成 `Failed`。合法的空 `<hierarchy/>` 返回空列表，随后由 `isHollow` 判成空壳；两者不混在一起。

**遍历与编号。** 从 `document.documentElement` 开始递归：

- 遇到 `<node>` 时，先分配 id，再读属性，再把子元素当作这个节点的子节点递归。这样 id 是文档顺序的前序编号，父节点一定先于子节点。
- 遇到 `hierarchy` 或其他非 `node` 元素时，用当前父编号继续递归；`hierarchy` 本身不是节点，所以它的直接子节点父编号为 null。只遍历元素子节点，文本和注释节点跳过。
- 只处理 `<node>`，不把 `<hierarchy>` 或别的包装元素算成节点。节点数不截断；`NodeLimit` 是 PR5 的安全闸。

**字段映射。** `ScreenNode` 的字段名和数量按架构 API 段，一个不多一个不少；`bounds` 的落地类型见下面的 `Bounds` 说明：

| `ScreenNode` 字段 | XML 属性 | 缺省 / 规则 |
| --- | --- | --- |
| `id: Int` | 无 | 解析顺序 1..N，从 1 起，不重用 |
| `text: String?` | `text` | 缺失或空字符串为 null；不 trim |
| `resourceId: String?` | `resource-id` | 缺失或空字符串为 null |
| `bounds: Bounds` | `bounds`，格式 `[left,top][right,bottom]` | 缺失、格式不对、右小于左或下小于上时为 `Bounds.EMPTY` |
| `clickable: Boolean` | `clickable` | 缺失或不是 `true` 为 false |
| `checkable: Boolean` | `checkable` | 同上 |
| `checked: Boolean` | `checked` | 同上 |
| `editable: Boolean` | `editable`（若有），否则看 `class` | 见下面的规则 |
| `focused: Boolean` | `focused` | 缺失或不是 `true` 为 false |
| `selected: Boolean` | `selected` | 同上 |
| `enabled: Boolean` | `enabled` | 缺失或不是 `true` 为 false |
| `password: Boolean` | `password` | 同上 |
| `packageName: String?` | `package` | 缺失或空字符串为 null |
| `contentDescription: String?` | `content-desc` | 缺失或空字符串为 null |
| `parentId: Int?` | 最近的祖先 `<node>` | 顶层节点为 null |

- `Bounds` 是纯 Kotlin 的不可变值类型，字段是 `left`、`top`、`right`、`bottom`，另有 `width`、`height`、`centerX`、`centerY`、`isEmpty` 和 `EMPTY`。`centerX` 和 `centerY` 用整数除法取 `(left + right) / 2`、`(top + bottom) / 2`。它对应架构 API 段已统一的 `bounds: Bounds`，不是 `android.graphics.Rect`；原因见「风险与决策」。
- 布尔属性只认字符串 `true`（忽略大小写）；`1`、`yes`、空字符串都按 false。真实 dump 里这些属性总是 `true` / `false`，缺省规则只影响残缺输入。
- 字符串属性为空字符串时统一变成 null；`text` 里的空白字符保留，不 trim，避免改掉界面文字。
- `bounds` 用整串匹配 `[left,top][right,bottom]` 解析，允许负坐标，不读 `wm size`，不按屏幕尺寸裁剪。`Bounds` 的 `isEmpty` 是 `width <= 0 || height <= 0`；空 bounds 的节点仍然保留，点击阶段由 PR6 拒绝。
- `index`、`class`、`focusable`、`scrollable`、`long-clickable` 不进入 `ScreenNode`。`index` 完全忽略；它不是观察编号，重复或为 0 都不影响 id。
- 不按 `text`、`package`、`clickable` 过滤节点。不可点击的文字节点也要留给安全闸和模型；包名为空的节点也要保留，交给安全闸的 `ScreenUnclear` 规则。

**`editable` 的规则。** uiautomator 的 `<node>` 目前没有 `editable` 属性。解析器按下面的顺序取：

1. 如果这个构建的 dump 有 `editable` 属性，且值是 `true` 或 `false`，以它为准。
2. 否则看 `class`：`android.widget.EditText`、`android.widget.AutoCompleteTextView`，或以 `EditText` 结尾的类名记为 true；其他类名为 false。

这条只覆盖标准可编辑控件；WebView、自定义编辑器和只接收按键事件的输入框不承诺。`android.widget.AutoCompleteTextView` 覆盖系统设置搜索框这一类控件。2026-12-03 已在设置搜索框核对 `class` 是 `android.widget.EditText`，本 Plan 按这条规则实现。

### 编号与父编号

- 节点编号是感知层在这一次观察里从 1 起分配的整数，按 XML 文档顺序前序递增，正好是 1..N。编号不是 resource-id，也不跨观察稳定。
- 父编号是最近的祖先 `<node>` 的编号；顶层节点的 `parentId` 为 null。因为父节点先编号，父编号一定小于子编号。`tap_node` 以后沿父编号找最近可点击祖先时，只需要这份本地数据，不需要坐标或第二棵树。
- dump 里的 `index` 是同一父节点下的兄弟序号，不是全局编号；解析器不读它。重复的 `index`、`index="0"` 或缺失 `index` 都不会产生重复 id 或 0 号节点。
- `Observation.observationId` 由 `ScreenDumper` 的实例计数器分配，从 1 起，每次成功解析加一；失败、取消和解析失败不消耗编号。它只用于区分内存里的观察，不持久化，不参与 `node(id)` 查找。进程里由 PR7 只建一个 `ScreenDumper`，所以一个进程内的成功观察编号唯一；进程重启后从 1 重新开始，这是内存状态，不是持久契约。
- 编号的有效期由 `ObservationStore.replace` 表达：新观察替换旧的当前观察后，旧编号查不到；如果新观察里恰好有同号节点，`node` 返回新节点。`ScreenNode` 不存 generation、expiry 或 usable 字段。

### 空壳判定

`Observation.isHollow()` 是纯函数：

```kotlin
fun Observation.isHollow(): Boolean =
    nodes.none { node ->
        !node.text.isNullOrEmpty() ||
            !node.contentDescription.isNullOrEmpty() ||
            node.clickable
    }
```

- 没有任何非空 `text`、没有任何非空 `contentDescription`，并且没有任何 `clickable` 节点时为 true。空字符串算没有；空白字符算有文字，因为架构说的是「没有任何 text」，解析器不 trim。
- 无文字图标只要有一个 `clickable` 节点，就不是空壳；只有文字或只有 content-desc 的界面也不是空壳。
- `Observation` 不存 `usable` 或 `hollow` 字段，空壳结论只能从当前节点集合算出来，不会和 PR5 的安全闸结论矛盾。
- PR4 不把 `isHollow` 变成 `StopReason`，也不停任务。PR5 的安全闸在判定顺序的第 1 步调用它并返回 `Deny(StopReason.HollowDump)`；PR5 必须复用这一个函数，不另写一份空壳判断。`HollowDump` 的终态行由 PR7 写；PR4 的测试覆盖空壳规则，不覆盖 `HollowDump` 的终态行。

### ObservationStore

`ObservationStore` 按架构 API 段的三个方法实现：

```kotlin
class ObservationStore {
    fun replace(next: Observation)
    fun node(id: Int): ScreenNode?
    fun currentObservationId(): Long?
}
```

- 内部只有一个当前 `Observation?`。`replace` 直接换成新观察，不保留历史，不合并节点，不做校验。
- `node(id)` 只在当前观察的 `nodes` 里按 id 线性查找；找不到返回 null。解析器产生的节点列表里没有 0 或负数编号，所以 `node(0)` 和 `node(-1)` 返回 null。它不计算中心点，不做可点击祖先查找，不抛异常。
- `currentObservationId()` 返回当前观察的 `observationId`；没有当前观察时返回 null。PR6 的 `tapNode` 先用它核对调用方传的观察编号，不一致返回 `NodeIdExpired`，不解析节点、不读前台包、不发 `input tap`。
- `replace` 之后，旧观察里有、新观察里没有的编号返回 null；新旧观察同号时返回新节点。这就是「编号有效期」的全部实现，不需要额外的过期标记。
- 没有 `clear()`、generation 或锁。PR13 的 `ToolGateway` 和 PR7 的 `TaskEngine` 在 `task` 调度器上单线程使用它；PR4 的测试直接调用。PR4 不把它挂到 `AutoDroidApp` 或界面上，PR7 创建并持有实例。

`ObservationStore` 放在 `perception`，因为它和 `Observation` / `ScreenNode` 是同一组屏幕模型 API；持有实例的是任务引擎，不是感知层自己。

### 线程与取消

- `ScreenDumper.read()` 是 `suspend fun`。它只从 `task` 调度器或测试协程调用，不从主线程调用；PR4 没有界面，PR7 的任务引擎负责这个约束。解析在调用线程上完成，不新开调度器；dump 的 2.4–3.5 秒是主要耗时，解析不另设线程池。
- `shell.exec` 自己切到 `root-shell` 单线程，解析回到调用线程。`root-shell` 仍然只有 `RootShell` 一个使用者，没有第二条 shell。
- `read()` 不调用 `ensureRootShell()`。没有 root 时 `RootShell.exec` 返回 `exitCode = -1`，`read()` 按 `Failed` 处理；PR7 只在设备检查通过后进入观察，PR4 的设备测试先断言 root 可用。
- 停止时 `StopController` 在调用线程记下原因，PR7 在专用单线程 IO 上调用 `Shell.close()`，不等当前命令结束（PR3 / PR7 的边界，PR4 不实现）。正在等待的 `exec` 返回 `cancelled = true`、`timedOut = false`；`read()` 返回 `DumpResult.Cancelled`，不解析，`finally` 删除临时文件。PR7 按已经记录的 `UserStop` / `EmergencyStop` 进入停止，不把这次取消记成 `DumpFailed`。
- `cancelled` 也可能是 shell 自己退出造成的，不一定有停止原因。PR7 在拿到 `Cancelled` 后看 `StopController.reason`：有原因按停止，没有原因按 `DumpFailed`。PR4 不读 `StopController`，避免 `perception` 依赖 `task`。
- 协程取消时 `RootShell.exec` 重新抛出 `CancellationException`；`read()` 不捕获，`finally` 仍然删除临时文件。`timedOut` 由 `RootShell` 关闭 shell 并返回，`read()` 映射成 `Failed`；下一次 `exec` 会重建 shell。
- 单条命令的 15 秒是 `RootShell.exec` 的默认值，PR4 不传更短的超时，也不为 dump 另设轮询。

### 启动清理

`AutoDroidApp.onCreate` 在 `super.onCreate()` 之后、启动 `prune()` 和 `deviceProbe.check()` 之前，调用一次 `DumpFile.delete(cacheDir)`。它只删 `cacheDir/ui-dump.xml` 一个固定文件，不扫描缓存目录，不动其他文件。

- 删除是同步的普通文件操作。一个文件的开销可以忽略，主线程不做 shell、不做解析。
- 删除失败返回 false，启动继续，不写日志、不崩溃。下一次 dump 的预删除会再试；如果那时还删不掉，那次 dump 返回 `Failed`，不会解析旧 XML。
- 这一步覆盖 shell 在 dump 中途被关闭、进程在解析前被杀、`finally` 没机会执行的情况。文件可能是 root 写的，也可能是应用预创建的空文件；应用拥有缓存目录，按目录写权限删除，真机上按「核心验证」核对 root 属主的残留文件也能删掉。
- 启动清理不接 `LocalDataEraser`。「删除本机数据」清的是密钥、日志、说法和无障碍确认结果；dump 是解析期间的临时文件，按数据表单独走 `finally` 和启动清理。

## 关键实现

1. 新建 `perception/ScreenModel.kt`：
   - `data class Bounds(left, top, right, bottom)`，带 `width`、`height`、`centerX`、`centerY`、`isEmpty` 和 `EMPTY`。
   - `data class ScreenNode`，字段按上表，`bounds` 用 `Bounds`。
   - `data class Observation(observationId: Long, nodes: List<ScreenNode>)`。
   - `fun Observation.isHollow(): Boolean`。
2. 新建 `perception/DumpResult.kt`：`sealed interface DumpResult`，成员为 `data class Success(val observation: Observation)`、`data object Failed`、`data object Cancelled`。
3. 新建 `perception/DumpFile.kt`：`object DumpFile`，含 `const val NAME = "ui-dump.xml"`、`fun inCache(cacheDir: File): File`、`fun delete(cacheDir: File): Boolean`。`delete` 在文件不存在时返回 true，删除后复查 `exists()`。
4. 新建 `perception/DumpParser.kt`：`object DumpParser`，含 `fun parse(file: File): List<ScreenNode>?`。用 `DocumentBuilderFactory` 建 DOM，按上面的递归规则编号和读属性；根不是 `hierarchy`、XML 损坏、读文件失败返回 null；空 `hierarchy` 返回空列表。
5. 新建 `perception/ScreenDumper.kt`：构造参数 `shell: ShellRunner`、`cacheDir: File`；`suspend fun read(): DumpResult` 按「dump 命令与临时文件」的五步执行；实例内保存 `observationId` 计数器。
6. 新建 `perception/ObservationStore.kt`：按上面的三个方法实现，内部只有一个当前观察。
7. 修改 `AutoDroidApp.kt`：在 `onCreate` 里加一行启动清理，位置在 `operationLog` / `stopController` / `localDataEraser` 初始化之后、两个 `appScope.launch` 之前。
8. 新建 JVM 测试：
   - `perception/DumpParserTest.kt`：完整字段、空字符串和缺省、bounds、嵌套和多个顶层节点、重复/零 `index`、`editable` 规则、中文和实体、坏 XML、空 `hierarchy`、错误根元素。
   - `perception/ScreenDumperTest.kt`：假 `ShellRunner` 的成功、非 0、超时、取消、无文件、空文件、坏 XML；预创建和预删除；两次连续成功；`DumpFile` 的残留清理和无关文件不动。
   - `perception/ObservationStoreTest.kt`：替换前后的编号查找、旧编号、0 和负数、同号返回新节点、替换两次只保留最后一次、无观察时 `currentObservationId()` 为 null、替换后返回新编号。
   - `perception/HollowTest.kt`：空列表、无文字/无 desc/无 clickable、只有 clickable 图标、只有文字、只有 content-desc、空白文字、14 个无文字节点的合成集合。
9. 新建设备测试 `perception/ScreenDumperDeviceTest.kt`：用 `RootShell` 和 `targetContext.cacheDir`，先断言 `RootShell.ensureRootShell()`，启动 `MainActivity`，连续 `read()` 两次，断言成功、编号、父编号、标题和设置按钮、文件已删除、`observationId` 递增。
10. 构建、跑 JVM 测试、跑设备测试，按「核心验证」检查。

文件结构：

```text
app/src/main/java/com/autodroid/assistant/
├── AutoDroidApp.kt                 （修改：启动清理）
└── perception/
    ├── ScreenModel.kt
    ├── DumpResult.kt
    ├── DumpFile.kt
    ├── DumpParser.kt
    ├── ScreenDumper.kt
    └── ObservationStore.kt

app/src/test/java/com/autodroid/assistant/perception/
├── DumpParserTest.kt
├── ScreenDumperTest.kt
├── ObservationStoreTest.kt
└── HollowTest.kt

app/src/androidTest/java/com/autodroid/assistant/perception/
└── ScreenDumperDeviceTest.kt
```

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，Magisk 已给 `com.autodroid.assistant` 授权。
- JDK 17、SDK Platform 37.0、Gradle wrapper 9.3.1、AGP 9.1.1。
- 使用 debug APK，`run-as` 可读应用私有目录。
- 设备已解锁、亮屏，通知栏已收起，`MainActivity` 在前台；手工可读性核对在 `connectedDebugAndroidTest` 之前执行。
- `connectedDebugAndroidTest` 结束后 Gradle 会卸载应用。设备测试前先安装、查 uid、在 Magisk 授权；跑完后重装并按当时 uid 重新授权，再做启动清理检查。

### 检查表

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 构建 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` | `BUILD SUCCESSFUL`；JVM 测试全部通过；只出现已有的 D8 API 37 警告 |
| 运行时依赖 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | 仍只有 libsu、协程及其传递依赖；没有新增 XML 解析库、Robolectric、AppCompat、Compose |
| 清单 | `apkanalyzer manifest print`、`aapt2 dump permissions` | 仍是现有的三个 Activity（`MainActivity`、`SettingsActivity`、`LogActivity`）；没有新权限、service、receiver、provider；min/target 37；`allowBackup=false` |
| 字段解析 | `DumpParserTest` 用合成 XML 逐字段断言 | text、contentDescription、resourceId、bounds、clickable、checkable、checked、editable、focused、selected、enabled、password、packageName、parentId 都按上表映射 |
| 缺省 | `DumpParserTest` 省略属性、给空字符串、给坏 bounds | 字符串为 null，布尔为 false，bounds 为 `Bounds.EMPTY`；节点仍然保留 |
| 编号与父编号 | `DumpParserTest` 用三层嵌套和两个顶层节点 | id 正好是 1..N，父编号指向最近的祖先节点，顶层为 null，父编号小于子编号 |
| 重复/零 index | `DumpParserTest` 写重复的 `index` 和 `index="0"` | id 仍是 1..N 且唯一，没有 0 号节点；`index` 不影响结果 |
| 坏 XML | `ScreenDumperTest` 让假 shell 写出不闭合的 XML | `read()` 返回 `Failed`，文件被删除，不抛到调用方 |
| 命令失败 | `ScreenDumperTest` 假 shell 返回非 0、超时，或不写文件、写空文件 | 非 0、超时、无文件、空文件都返回 `Failed`；文件被删除 |
| 取消 | `ScreenDumperTest` 假 shell 返回 `cancelled` | `read()` 返回 `Cancelled`，不解析；文件被删除 |
| 空壳 | `HollowTest` 用合成节点集合 | 无文字、无 content-desc、无 clickable 为 true；只有一个 clickable 图标为 false；只有文字或只有 content-desc 为 false |
| 存储 | `ObservationStoreTest` 替换两次观察 | `replace` 前查不到；无观察时 `currentObservationId()` 为 null；替换后返回新编号；替换后旧编号为 null；同号返回新节点；0 和负数为 null |
| 残留清理 | `ScreenDumperTest` 先放 `ui-dump.xml` 和 `other.txt`，再调用 `DumpFile.delete` | dump 文件不存在，`other.txt` 保留；文件本来不存在也返回 true |
| 连续两次 | `ScreenDumperTest` 连续调用两次 `read()` | 两次都成功；文件每次都被预删除或覆盖，结束后不存在；`observationId` 为 1、2 |
| 命令与可读性 | 检查 `ScreenDumper` 的命令常量；在 `connectedDebugAndroidTest` 之前，设备上按「命令」段执行一次 `uiautomator dump <cache>/ui-dump.xml`，看 `ls -lZ`，再 `run-as ... head` 和 `run-as ... rm -f` | 整行只有 `uiautomator dump <cache>/ui-dump.xml`，没有 `su -c`、`--compressed`、重定向；退出 0，文件存在，应用 uid 可读；属主是应用 uid，标签与父缓存目录一致；应用能删除真实 dump；记录权限、context 和最终整行命令 |
| 真实 dump | `./gradlew :app:connectedDebugAndroidTest` | `ScreenDumperDeviceTest` 通过；连续 `read()` 两次都成功，节点非空，id 1..N，父编号有效，能找到 `AutoDroid` 标题和 `设置` 按钮，按钮 bounds 非空，`observationId` 为 1、2，文件每次结束后不存在 |
| 启动清理 | 用 root 在 cache 建 `ui-dump.xml`，`am force-stop` 后重新启动，再 `ls` | 文件不存在；没有崩溃；其他缓存文件不动 |
| 无共享存储 | 检查应用代码和 `run-as ls -R cache` | dump 只写 `cache/ui-dump.xml`；没有写 `/sdcard`；没有截图 |
| 真实 XML 不入库 | `git status --short`，检查 `app/src/test` 和 `app/src/androidTest` 的资源 | 仓库里没有设备 dump XML；测试输入都是手写合成 XML |
| 无网络/无障碍 | 清单权限、依赖和代码检查 | 没有 `INTERNET` 权限，没有网络客户端；没有无障碍 service，没有 `AccessibilityService` 类 |
| 停止原因边界 | 检查 `task/StopReason.kt` 和 `perception` 的 import | 仍只有 `UserStop`；`perception` 不引用 `task` 包 |
| 回归 | 重装后打开应用、设置、日志页 | PR2 的 root / SELinux 状态、PR3 的设置、日志、停止、删除仍正常；没有新崩溃 |

### 命令

```bash
# 第一段：构建、JVM 测试和安装包检查
./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath

# 设备测试前先安装、查 uid，并在 Magisk 给这个 uid 授权
adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <pixel-serial> shell dumpsys package com.autodroid.assistant | grep userId=

# 手工可读性核对，必须在 connectedDebugAndroidTest 之前完成
adb -s <pixel-serial> shell am start -W -n com.autodroid.assistant/.ui.MainActivity
adb -s <pixel-serial> shell 'su --mount-master -c "ls -Z /data/user/0/com.autodroid.assistant/cache"'
adb -s <pixel-serial> shell run-as com.autodroid.assistant rm -f cache/ui-dump.xml
adb -s <pixel-serial> shell run-as com.autodroid.assistant touch cache/ui-dump.xml
adb -s <pixel-serial> shell 'su --mount-master -c "uiautomator dump /data/user/0/com.autodroid.assistant/cache/ui-dump.xml"'
adb -s <pixel-serial> shell 'su --mount-master -c "ls -lZ /data/user/0/com.autodroid.assistant/cache/ui-dump.xml"'
adb -s <pixel-serial> shell run-as com.autodroid.assistant head -c 200 cache/ui-dump.xml
adb -s <pixel-serial> shell run-as com.autodroid.assistant rm -f cache/ui-dump.xml

# 设备测试
./gradlew :app:connectedDebugAndroidTest

# 第二段：重装并重新授权后做启动清理检查
adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <pixel-serial> shell dumpsys package com.autodroid.assistant | grep userId=
adb -s <pixel-serial> shell 'su --mount-master -c "echo leftover > /data/user/0/com.autodroid.assistant/cache/ui-dump.xml"'
adb -s <pixel-serial> shell am force-stop com.autodroid.assistant
adb -s <pixel-serial> shell am start -W -n com.autodroid.assistant/.ui.MainActivity
adb -s <pixel-serial> shell 'su --mount-master -c "ls -l /data/user/0/com.autodroid.assistant/cache/ui-dump.xml"'
```

`ls -lZ` 的属主是应用 uid、标签与父缓存目录一致，`run-as` 能读出 XML 开头并能删掉真实 dump，才算命令和文件通路可用。核对通过后再跑 `connectedDebugAndroidTest`，最后做启动清理检查。

### 失败判定

构建或 JVM 测试失败、运行时多出 XML 解析库或 Robolectric、清单出现新权限或组件、字段缺失或默认值不对、id 不是 1..N 或出现 0/重复、父编号指错、坏 XML 没有返回 `Failed`、只有 clickable 的无文字图标被当成空壳、空壳被当成可用、`ObservationStore` 在替换后仍能查到旧编号、`currentObservationId()` 在无观察时不为 null 或替换后不更新、dump 文件留在缓存、启动清理没删掉残留、应用读不到或删不掉 root 写出的文件、真实 dump 的属主不是应用 uid 或标签与父缓存目录不一致、写到了 `/sdcard`、发了网络请求、接了无障碍、PR2 或 PR3 的功能回归，任一条出现，PR4 都不算完成。

### 延迟与预算

PR4 不新增延迟目标。dump 的 2.4–3.5 秒来自架构的测量，单条命令继续用 `RootShell` 的 15 秒超时；PR4 不设更短的 dump 轮询，也不把解析时间写成产品预算。设备测试可以记录一次 `read()` 的实际耗时供 PR7 参考，但不设断言阈值。

## 风险与决策

- **dump 命令和文件可读性尚未在本机验证。** 架构只确认了 root 域能写应用缓存目录，没有确认应用随后能读到、删除这个文件。本 Plan 用「应用预创建空文件，root 覆盖同一 inode」让属主和标签属于应用；如果 dump 重建了 inode 或应用仍然读不到，按 `chmod`、`restorecon` 的顺序补命令。设备上核对 `ls -lZ`、`run-as head` 和 `run-as rm`；两种兜底都不行就停，不用 `/sdcard` 或 stdout 绕过架构。这是本 PR 的主要未验证项。
- **`editable` 在 dump 里没有对应属性。** 架构要求 `ScreenNode.editable`，但 uiautomator 的 `<node>` 目前只有 `class`，没有 `editable`。2026-12-03 在设置搜索框验证：`class` 是 `android.widget.EditText`、`focused=true`、`text=test`。本 Plan 采用「有 `editable` 属性就用它，否则按 `EditText` / `AutoCompleteTextView` / 以 `EditText` 结尾的类名判 true」。WebView 和自定义编辑器不承诺；少报比多报安全，多报会让 PR10 的 `type_text` 去写一个不是标准输入框的节点，按 `InputChannelUnavailable` 或写入失败停止。
- **`bounds: Bounds` 的落地类型已定。** 架构 API 段已从 `bounds: Rect` 改成 `bounds: Bounds`，采用本 Plan 在 `perception` 里的纯 Kotlin 值类型，原因是当前 JVM 单元测试不能构造 `android.graphics.Rect`，而解析器的编号、父编号、缺省和空壳都需要在 JVM 上测。解析器测试不再需要设备或 Robolectric；`android.graphics.Rect` 不再是候选。
- **空壳判定的归属。** 架构的 PR4 条目提到空壳规则，「屏幕模型」和 API 段又写明空壳由安全闸按节点集合判断。本 Plan 把规则做成 `perception` 的纯函数 `isHollow`，PR5 的安全闸调用它并返回 `HollowDump` 原因、PR7 写终态行；`Observation` 不存结论，`DumpResult` 不设 `Hollow` 分支。这样只有一份判定，不会出现感知层说空壳、安全闸说可用的矛盾。
- **`StopReason` 不在 PR4 增加。** PR3 的计划按 PR4–PR7 的生产者加入停止原因。PR4 的感知层不依赖 `task` 包，`DumpResult.Failed` 和 `isHollow` 留在 `perception`；`HollowDump` 的原因由 PR5 的安全闸返回（终态行由 PR7 写），`DumpFailed` 由 PR7 的任务映射生产。这样 `perception` 不依赖状态机，代价是枚举成员晚一个 PR 出现，行为不变。分层按这个选择实现。
- **`ObservationStore` 放在 `perception`。** 架构把它和 `Observation` / `ScreenNode` 放在同一段 API 里；本 Plan 照此放在 `perception`，由 PR6、PR7 和 PR13 在 `task` 调度器上单线程使用。如果实现时认为它属于 `task`，移动类不改变行为；PR4 不在 `AutoDroidApp` 里挂实例。
- **DOM 的内存和解析时间没有单独测量。** dump 是 15–30 KB、约 112 个节点的量级，DOM 在这个规模下不是瓶颈；PR4 不设节点上限，`NodeLimit` 在 PR5 的安全闸。若以后遇到很长的列表页，先看实际文件大小和安全闸的节点上限，不预先在解析器里截断。
- **不加 `--compressed`。** 这个选项没有被本机验证过，而且可能裁掉安全闸要看的节点。需要压缩时先在这台手机上对比压缩前后的节点集合，再另做决定。
- **启动清理只删一个固定文件。** 它不扫描缓存目录，也不接 `LocalDataEraser`。如果 root 写的残留文件应用删不掉，第一次 dump 的预删除也会失败并返回 `Failed`；这是可见的失败，不静默解析旧 XML。
- **PR4 没有界面。** dump 通路由 JVM 测试和设备测试驱动，PR7 才把它接到任务页。这样 PR4 可以独立审查，不把任务引擎或安全闸提前做进来。

## 执行记录

执行日期：2026-12-03。执行环境：Pixel 8（shiba，`38291FDJH00BSK`），系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，root 域 `u:r:magisk:s0`；JDK 17、Gradle wrapper 9.3.1、AGP 9.1.1。手工核对时应用 uid 为 10349，设备测试卸载重装后为 10351，两次都在 Magisk `policies` 写入 `policy=2`。改动在工作区，随后提交。

### 实现

- `perception`：`ScreenModel.kt`（`Bounds`、`ScreenNode` 15 字段、`Observation`、`isHollow`）、`DumpResult.kt`（`Success` / `Failed` / `Cancelled`）、`DumpFile.kt`（`ui-dump.xml`、`inCache`、`delete`）、`DumpParser.kt`（DOM 前序编号、父编号、字段缺省、`editable` 规则）、`ScreenDumper.kt`（预删除、预创建、`uiautomator dump`、文件检查、解析、`finally` 删除、观察编号）、`ObservationStore.kt`（`replace` / `node` / `currentObservationId`）。
- `AutoDroidApp.onCreate`：`localDataEraser` 初始化之后、两个 `appScope.launch` 之前调用 `DumpFile.delete(cacheDir)`，只删固定文件。
- 测试：`DumpParserTest` 15 条、`ScreenDumperTest` 11 条、`ObservationStoreTest` 6 条、`HollowTest` 7 条；设备测试 `ScreenDumperDeviceTest` 1 条。
- 未改清单、未加依赖、未加权限或组件；`perception` 不 import `task`。

### 验证结果

| 检查 | 实际命令 | 实际结果 |
| --- | --- | --- |
| 构建 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` | `BUILD SUCCESSFUL in 3s`；只有已有的 D8 API 37 警告 |
| JVM 测试 | 同上，读 `app/build/test-results/testDebugUnitTest/*.xml` | 75 条全部通过：原有 36 条，新增 `DumpParserTest` 15、`ScreenDumperTest` 11、`ObservationStoreTest` 6、`HollowTest` 7；0 失败、0 跳过 |
| 运行时依赖 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | 仍只有 kotlin-stdlib 2.2.10、libsu 6.0.0、coroutines-android 1.8.0 及传递依赖 |
| 清单 | `aapt2 dump permissions`、`aapt2 dump badging`、`aapt2 dump xmltree --file AndroidManifest.xml` | 无权限；三个 Activity（`MainActivity` 导出，`SettingsActivity`、`LogActivity` 不导出）；无 service / receiver / provider；min/target 37；`allowBackup=false`，`dataExtractionRules=@0x7f040000` |
| 安装与授权 | `adb -s 38291FDJH00BSK install -r app/build/outputs/apk/debug/app-debug.apk`；`dumpsys package` 读 `appId=10349`；`magisk --sqlite` 写 `uid=10349\|policy=2` | 安装成功；`SELECT * FROM policies` 返回 `uid=10349\|policy=2\|until=0\|logging=1\|notification=1` |
| 手工可读性（设备测试前） | `su --mount-master -c "ls -ldZ .../cache"` | `drwxrws--x 2 u0_a349 u0_a349_cache u:object_r:app_data_file:s0:c93,c257,c512,c768` |
| 预创建 | `run-as ... rm -f cache/ui-dump.xml`；`run-as ... touch cache/ui-dump.xml`；`run-as ... ls -lZ cache/ui-dump.xml` | `-rw-rw-rw- 1 u0_a349 u0_a349_cache u:object_r:app_data_file:s0:c93,c257,c512,c768 0` |
| root dump | `su --mount-master -c "uiautomator dump /data/user/0/com.autodroid.assistant/cache/ui-dump.xml"` | `UI hierchary dumped to: /data/user/0/com.autodroid.assistant/cache/ui-dump.xml` |
| dump 文件属主与标签 | `su --mount-master -c "ls -lZ .../cache/ui-dump.xml"` | `-rw-rw-rw- 1 u0_a349 u0_a349_cache u:object_r:app_data_file:s0:c93,c257,c512,c768 5689 ...`；属主仍是应用 uid，标签与父缓存目录一致，root 覆盖了预创建的同一 inode |
| 应用读取 | `run-as com.autodroid.assistant head -c 200 cache/ui-dump.xml` | 输出以 `<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation="0">` 开头，`package="com.autodroid.assistant"` |
| 应用删除真实 dump | `run-as com.autodroid.assistant rm -f cache/ui-dump.xml`；`su --mount-master -c "ls -l .../cache/ui-dump.xml"` | 删除成功；`ls` 返回 `No such file or directory` |
| 最终命令形状 | 查看 `ScreenDumper.DUMP_COMMAND` | 整行是 `uiautomator dump <cacheDir>/ui-dump.xml`；没有 `su -c`、`--compressed`、重定向或后置命令；未追加 `chmod` / `restorecon` |
| 设备测试 | `./gradlew :app:connectedDebugAndroidTest` | `Starting 5 tests on Pixel 8 - 17`，5/5 通过、0 失败；`ScreenDumperDeviceTest.consecutiveDumpsProduceObservations` 耗时 7.578 秒，两次 `read()` 都成功，`observationId` 为 1、2，id 为 1..N，父编号有效，找到 `AutoDroid` 标题和 `settings` 按钮且 bounds 非空，每次结束后文件不存在；跑完应用已卸载 |
| 重装与再授权 | `install -r`；`dumpsys package` 读 `appId=10351`；`magisk --sqlite` 写 `uid=10351\|policy=2` | 安装成功；授权行写入并回读一致 |
| 启动清理 | root `echo leftover > .../cache/ui-dump.xml`（属主 `root u0_a351_cache`，`-rw-r--r--`，9 字节）；`am force-stop`；`am start -W MainActivity`；`su -c "ls -l .../cache/ui-dump.xml"` | 文件不存在（`No such file or directory`）；启动 `Status: ok`，`TotalTime: 328`；没有崩溃；`run-as ls -lR cache` 为空 |
| 回归：主界面 | `uiautomator dump` 后读 text | `AutoDroid`、`设备状态`、`root` `可用`、`SELinux` `Enforcing`、`设置` |
| 回归：设置页 | 点「设置」后 dump | `本机日志`、`查看日志`、`清空日志`、`任务`、`停止当前任务`、`没有正在执行的任务。`、`数据`、`删除本机数据` |
| 回归：日志页 | 点「查看日志」后 dump | 标题 `本机日志`，内容 `还没有日志。`；`topResumedActivity` 为 `.ui.LogActivity` |
| 无共享存储 | `run-as ... ls -lR cache`；`ls -l /sdcard/ui*.xml` | 应用缓存只有过临时 `cache/ui-dump.xml`，核对后缓存为空；`/sdcard` 上没有本 PR 写出的 dump（`/sdcard/ui.xml` 是 2026-11-26 评估留下的旧文件，时间戳早于本 PR） |
| 无网络/无障碍 | grep `INTERNET`、`AccessibilityService`、`HttpURLConnection`、`/sdcard`、`externalCacheDir` | `app/src/main` 内均无匹配 |
| 停止原因边界 | `task/StopReason.kt`；grep `perception` 的 import | 仍只有 `UserStop`；`perception` 没有 `com.autodroid.assistant.task` 的 import |
| 真实 XML 不入库 | `git status --short` | 新增的只有 `.kt` 文件，没有 XML 资源或设备 dump |

### 偏差与记录

- **`dumpsys package` 不再输出 `userId=`。** Android 17 上该行是 `appId=10349`，按 Plan 的 `grep userId=` 取不到 uid；改用 `grep -o 'appId=[0-9]*'`。数值仍是应用 uid，授权写法不变。
- **`uiautomator dump` 没有重建 inode。** 预创建后 root 写出 5689 字节，属主仍是 `u0_a349`，标签与 `cache` 目录相同，权限 666；应用 `head` 能读、`rm` 能删真实 dump，所以没有追加 `chmod` 或 `restorecon`。最终命令就是 `uiautomator dump <cacheDir>/ui-dump.xml`，手工核对时外面套了 `su --mount-master -c`。
- **手工核对时 `run-as touch` 抢在命令前完成。** 这台机拒绝新的 su 弹窗，执行前用 `magisk --sqlite` 写 `uid=10349|policy=2`，root 命令才能直接跑。
- **设备测试用 `ActivityScenario` 启动 `MainActivity`。** `ActivityScenario` 来自 `androidx.test:core`，由已有的 `androidx.test.ext:junit` 传递进来，没有新增依赖。启动后 `waitForIdleSync()` 再等 1500 毫秒，确保首帧布局完成，dump 能取到标题和设置按钮。失败信息只写结果类型、节点数、编号和 resource-id，不打印 text 或 XML。
- **`DumpParser` 设了无输出的 `ErrorHandler`。** 坏 XML 仍然抛异常并返回 null，只是不让 JDK 默认处理器往 stderr 打印；返回值和 Plan 一致。
- **启动清理验证用的是 root 属主残留。** `echo leftover` 建出的文件属主是 `root`、标签没有 MLS 类别，应用仍按目录权限删掉了；这比只验证应用自己的预创建文件更强。
- **`/sdcard/ui.xml` 未删除。** 它是 2026-11-26 评估留下的旧文件，不属于本 PR 的写入，也不在启动清理范围。
- **`doc/plans/tech-plan/README.txt` 在工作期间被外部改动。** 新增了第（4）条「完成后锁屏或关机」；本 PR 不把它纳入提交，只按它执行锁屏。
