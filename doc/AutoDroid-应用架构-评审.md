# AutoDroid 应用架构评审

- 评审对象：`doc/AutoDroid-应用架构.md`（1075 行，状态：草稿）
- 评审日期：2026-12-02
- 评审范围：架构一致性、可实施性、失败语义、分档交付；不评审代码，仓库里还没有代码
- 结论用途：判断这份文档能否直接作为实现依据，以及开工前必须修哪些问题

---

## 结论

这份文档可以作为实现依据。它的非目标、失败语义、停止条件和分档交付比多数架构稿严谨，测量数字也和评估文档对得上。

开工前需要修 6 个 P0 问题，集中在三处：第一档唯一的 WLAN 过程、停止的线程模型、libsu 与输入法回退的具体 API。P1 建议在对应档开工前补齐，P2 是维护性整理。

修完 P0 之后，`doc/AutoDroid-应用架构.md` 可以从「草稿」改成「待实现」。

---

## P0：开工前必须修

| # | 位置 | 问题 | 建议 |
| --- | --- | --- | --- |
| 1 | 46、177、378、391、689–701 | WLAN 开关状态既没有进入观察模型，也没有进入结构指纹 | 加 `checked`、`selected`、`focused` 字段；指纹加 `checked`、`selected`；`OpenWlan` 先读状态再决定是否点击 |
| 2 | 95、680、1003 | `stop()` 投递到 `task` 调度器，无法打断阻塞在 `root` 上的 `exec` | `stop()` 在调用线程同步 `close()`，再投递状态转移 |
| 3 | 339、654、658、940、979 | `Shell.isRoot()` 是实例方法；`setTimeout(15)` 是 shell 启动验证超时，不限制单条命令 | 启动检查用 `Shell.isAppGrantedRoot()`；命令超时由 `RootShell.exec` 自己实现 |
| 4 | 747 | 「输入法服务不导出给其他包」与 Android 要求相反 | 改为 `android:exported="true"`，由 `BIND_INPUT_METHOD` 限制绑定方 |
| 5 | 743–748 | 广播提交后立即切回 Typeless，没有提交回执，可能静默丢字 | 改为受签名权限保护的 Binder 调用并同步返回结果，或等显式回执再切回 |
| 6 | 405、689–701、1033 | 输入法通道写的是焦点输入框，但没有校验传入编号就是焦点节点 | 加 `focused` 字段；输入法通道要求 `nodeId == focusedId` |

### P0-1：第一档唯一的验收路径现在会做反事

第一档完成标准是「打开设置 → 网络 → WLAN」。观察模型的字段只有 `text`、`content-desc`、`resource-id`、`bounds`、`clickable`、`editable`、`password`、`packageName`、`parentId`，没有 `checked`。结构指纹也只比较包名、`resource-id`、`bounds`、`clickable`、`text` 和 `content-desc` 的哈希。三个后果：

- WLAN 开关从关到开时，页面的文字和 bounds 通常不变，指纹相同，`NoScreenChange` 会把成功点击判成失败。
- `OpenWlan` 无条件点开关；如果 WLAN 已经开着，这一下会把它关掉。
- 收尾检查用的是「目标文字」。WLAN 页标题里一直有「WLAN」，无法区分开和关；如果等的是「已连接」，WLAN 开了但没连网时又会误停。

建议：

1. `ScreenNode` 加入 `checked`、`selected`、`focused`；`enabled` 也一并加上，点禁用按钮时能提前拒绝。
2. 结构指纹加入 `checked` 和 `selected`。
3. `OpenWlan` 改成「确保 WLAN 开着」：`checked=true` 跳过点击，`checked=false` 才点，点完要求 `checked=true`。
4. 三步各写一条期望，用包名 + 文字 + 状态表达，替换笼统的「目标文字」。

### P0-2：停止路径的线程归属要写死

`TaskEngine.stop` 从主线程调用，文档写「只投递到 `task` 调度器并关闭 shell」。`task` 调度器上的协程正阻塞在 `RootShell.exec`，而 `exec` 串行在 `root` 调度器。投递到 `task` 的关闭动作要等协程让出才会执行，也就是等 shell 命令自己结束。这和「停止要能打断正在阻塞的 shell」以及「最坏等待 15 秒」对不上。

建议：

1. `stop()` 在调用线程设置原子标志，并同步 `Shell.close()`。
2. 之后才把状态转移投递到 `task` 调度器。
3. `RootShell.exec` 捕获关闭，返回取消结果并标记 `timedOut`。
4. 补测试：假 shell 阻塞 10 秒，1 秒时 stop，断言 1 秒量级进入 `Stopped`。

### P0-3：libsu 的两处 API 用法需要改写

`Shell.isRoot()` 在 libsu core 6.0.0 里是实例方法。静态入口是 `Shell.isAppGrantedRoot()`，返回 `Boolean?`，可能为 null；`Shell.rootAccess()` 已标记 deprecated。文档在 339、658、940、979 都写成了静态调用，按现文实现会编译不过。启动时的非阻塞检查应写 `Shell.isAppGrantedRoot()`，或在构造 shell 后调用 `shell.isRoot()`。

`Shell.Builder.setTimeout(15)` 的文档含义是「等待 shell 验证的最长时间」，单位秒，默认 20 秒。它不限制单条命令。libsu 的 `Job.exec()` 没有超时参数，`Result.getCode()` 只返回 0–255 或 -1。文档里的 `CommandTimeout`、`ShellResult.timedOut` 和 15 秒停止上限需要 `RootShell.exec` 自己实现：`submit` 加带超时的等待，超时后 `close()` 并返回 `timedOut=true`。这三处要一起改，否则 15 秒的停止语义落不了地。

### P0-4 / P0-5 / P0-6：输入法回退

**导出。** 带 `android.view.InputMethod` intent-filter 的 `InputMethodService` 在 targetSdk 31+ 必须显式声明 `android:exported="true"`。设成 `false` 系统绑不上，输入法不会出现在输入法列表里。`BIND_INPUT_METHOD` 是系统持有的签名权限，导出本身不会把服务开放给第三方。747 那句和 PR 10 的清单都要改。

**提交回执。** 广播提交是异步的，没有返回值。文档的顺序是「绑定 → 广播 → 切回 Typeless」，并在「成功、失败、停止和超时」后切回，但此时无法知道输入法是否已经处理完提交。切回先落地时输入连接被销毁，文字丢失且没有报错。建议绑定一个受签名权限保护的 Binder 接口，`commit(text)` 同步返回结果；或用带显式回执的 ordered broadcast，切回前等回执或超时。补测试：输入法延迟 500 毫秒处理，断言切回发生在提交之后。

**焦点校验。** `type_text` 的参数是编号，但输入法通道只能写进当前焦点的 `InputConnection`。文档只检查「恰好一个输入框处于焦点」，没有检查传入编号就是这个焦点节点。模型可以传搜索框的编号，而文字落进消息框。加入 `focused` 字段后，输入法通道要求 `nodeId == focusedId`，否则回错一次；无障碍通道继续对指定节点做 `ACTION_SET_TEXT`。

---

## P1：对应档开工前补齐

| 位置 | 问题 | 建议 |
| --- | --- | --- |
| 46、1003 | 第一档完成标准要求 `swipe`，工具闭集没有 `swipe`，也没有过程调用它 | 删掉这条标准，或在工具集里加 `swipe` 并写明调用者 |
| 668–680 | 枚举有 `Stopping`，没有终态 `Stopped`；`AwaitingConfirmation` 没有生产者 | 补 `Stopped` 或改名；删掉 `AwaitingConfirmation`，它和「不留空实现」的非目标冲突 |
| 627 | 三个动作写「大约六次观察」；如果动作后复查兼作下一步预检，是四次 | 写明复用规则，让延迟估算与之一致 |
| 337–366 | 终态原因分类不一致：`NoRoot`/`SelinuxNotEnforcing` 是失败，`BuildMismatch`/`ApiKeyMissing` 是停止，四者都是前提条件问题 | 定义一条分类规则，或改成单一终态加 `kind` 字段 |
| 363、408 | 自动亮度错误没有停止原因；`TrailingObservationFailed` 与 `DumpFailed` 重叠 | 加 `AutoBrightnessOn` 或明确映射；收尾原因包住底层原因 |
| 909–910 | 「开放问题：无」后一段列了五项待验证内容；同一段又把三项确认写成「五项确认」 | 改成「待验证门」清单；改回「三项确认」 |
| PR 5、PR 13 | 只有安全闸和 HTTP 客户端有单元测试，状态机没有测试矩阵 | 补转移、终态原因、stop-during-shell、重复观察、过期编号的测试 |
| 875 | 五个云端任务的例子里有「打开 WLAN」，它第一档结束后是本地说法，永远不会走云端 | 选五条非本地任务，第二档开始前写出候选清单和风险；2–3 周估算依赖它们 |
| 836、892 | 进程被杀时如果默认输入法还是 AutoDroid，手机上暂时没有可用键盘 | 给输入法一个最简键盘或「切回 Typeless」入口，或在检查清单写清恢复步骤 |
| 402 | `get_screen` 没有节点数上限，长列表页可能把几百个节点放进一次请求 | 定上限和截断规则，保留 clickable/editable/focused 节点 |
| 675、757 | `TaskTerminal` 未定义；`VerifiedCommand.argv` 是 `List<String>`，`RootShell.exec` 收 `String` | 定义 `TaskTerminal`；改成 `exec(argv)` 或写明转义规则 |
| 589、795、1050 | Android 14+ 的前台服务类型还需要对应的 `FOREGROUND_SERVICE_<TYPE>` 权限 | PR 14 之前定下类型和权限，别留到实现时试 |

### P1 补充说明

**终态原因。** 文档把 `NoRoot` 和 `SelinuxNotEnforcing` 归为失败，把 `BuildMismatch` 和 `ApiKeyMissing` 归为停止。这四者都是「前提条件不满足」。建议定义一条规则，例如「停止 = 产品策略或安全边界；失败 = 环境或实现无法完成」，然后按规则重新归类；或者统一成一个终态加 `kind` 字段，界面只读 `kind`。

**五个云端任务。** 第二档的完成标准依赖这五条，2–3 周的估算也依赖它们。文档说「具体五条不改变架构」，这对架构成立，对可行性不成立：五条任务的界面复杂度、是否需要中文输入、是否依赖无障碍确认，都会改变工作量。建议第二档开始前先写候选清单和风险，而不是开工后再选。

**测试。** 状态机是产品核心，有 20 多条转移。PR 5 和 PR 13 的单元测试覆盖安全闸和 HTTP，不覆盖转移。建议加一个纯状态机测试：每条边的进入条件、每个终态原因、停止发生在 shell 阻塞期间、动作后观察替换旧编号、过期编号第一次和第二次的处理。

---

## P2：维护性整理

- **Key Decisions 与正文重复**（938–961）。KD 4、9、13、15 几乎是正文的复写。建议把 KD 改成一行索引，正文保持唯一规范来源；否则两份文字会漂移。
- **参考里的绝对路径**（918–919）。改成仓库相对路径，换机器或分享时不会失效。
- **作者仍写「待定」**。指定 owner，状态从「草稿」改成「待评审」。这份文档已经过了草稿阶段。
- **「第一档不含中文」**（24、46）。本地说法是中文，容易误读。建议改成「不含中文文本输入」。
- **种子请求的例子用「打开 WLAN」**（428）。第二档时它是本地说法，不会到模型。换一条非本地任务，例子才成立。
- **PR 12 标题写「四项检查清单」**（1035）。清单有六行，改成具体项名。
- **R11 写「Scene 已占用按键过滤」**（901）。评估只确认 Scene 的无障碍服务已启用，没有测按键过滤。改成「未测；即使可用也不实现」。
- **锁屏去通知正文没有消费者**（389）。任务停止、日志不上传、界面不显示，这一步目前是死代码；删掉，或说明谁会读它。
- **「应用启停」**（942）。工具集只有 `launch_app`，没有停止应用的工具。删掉「启停」，或补一个使用场景。
- **前台服务类型权限**（589、795、1050）。Android 14+ 需要 `FOREGROUND_SERVICE_<TYPE>`，清单里只写了「前台服务」。在 PR 14 之前定下类型和权限。

---

## 做得好的地方

- 非目标写得具体，并且明确不留接口、空实现和插件点。这比多数架构稿更能约束实现。
- 延迟数字来自本机测量，清楚区分「已测」和「未测」，并拒绝把评估里的 1–3 秒写进产品。
- 安全闸放在第一次注入之前，本地技能和云端任务共用；看不清的界面默认不上传。
- 工具闭集、编号只在一次观察内有效、模型不提交坐标；模型超时不自动重试的理由写得对。
- 命令目录绑定构建号、空 stdout 语义、停止时关闭 shell，这些都是实现时真会踩的坑。
- 日志白名单、`allowBackup=false`、不接崩溃上报，隐私边界清楚。
- 分档交付和 PR 计划可执行，每个 PR 有依赖和完成标准。

---

## 建议的下一步

1. 先改 P0-1（观察字段 + 指纹 + WLAN 幂等）。这是第一档唯一的验收路径。
2. 再改 P0-2 和 P0-3（停止线程 + libsu 超时），补一个 stop-during-shell 测试。
3. 再改 P0-4/5/6（输入法导出、回执、焦点），在 PR 10 之前完成。
4. 把 P1 的终态原因和「待验证门」整理成一页，再开 PR 1。
5. 指定 owner，状态改成「待评审」。

---

## 核对范围

读了 `doc/AutoDroid-应用架构.md`、`doc/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`、`doc/Pixel 8 + Magisk + DeepSeek 系统级AI助手-可行性评估.md`。

用 libsu 6.0.0 的 `Shell.java` 核对了 `isRoot()`、`isAppGrantedRoot()`、`setTimeout` 和 `Job.exec()` 的签名与语义；用 Android 官方文档核对了 `InputMethodService` 的 `exported` 与 `BIND_INPUT_METHOD`。

没有编译工程，也没有在这台 Pixel 上跑命令。WLAN 开关状态、结构指纹和临时文件权限的判断来自文档字段和 `uiautomator` 的节点语义；`am start-foreground-service`、`ime` 命令和前台服务类型仍需在真机上验证。
