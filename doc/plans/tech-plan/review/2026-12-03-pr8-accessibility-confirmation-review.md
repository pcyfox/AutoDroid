# PR8 无障碍三项确认 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-03-pr8-accessibility-confirmation.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR 8」「首次使用检查」「数据存放、保留与删除」「安全与隐私」「设置」「模块」「进程与线程」「API / 接口」「数据模型」「失败语义」，Key Decisions 3、4、21；PR3 的 `LocalData` / `LocalDataEraser`；PR6 的构建号；PR7 的任务页与 `ApiKeyMissing`；PR10 的 `TextInputSession` / `AccessibilityTextInputSession` / `InputChannelUnavailable`；PR11 的 `StatusText` 与删除文案；PR13 的 `CloudEntry` / 前台服务；当前 `AndroidManifest.xml`、`app/build.gradle.kts`、`data/LocalData.kt`、`data/LocalDataEraser.kt`、`AutoDroidApp.kt`、`ui/StatusTexts.kt`、`ui/MainActivity.kt`、`ui/SettingsActivity.kt`、`res/values/strings.xml` 和布局；`android-37.0/android.jar` 的 `javap` 核对 `RoleManager`、`AccessibilityServiceInfo`、`AccessibilityNodeInfo`；只读 adb 核对 `ro.build.display.id` / `ro.build.version.sdk`
- 日期：2026-12-03
- 本次没有改方案；没有跑 Gradle 或设备测试。只做只读 adb 核对（`getprop`）和公开 SDK 的 `javap` 核对，没有安装、卸载、改设置或点开界面。

## 概览

风险等级：高

方案把无障碍服务、三项确认、`files/a11y/confirmation.json` 和检查清单门槛收在一个 PR；服务声明、最小写入接口、文件状态机、固定文案和 `Observation` 边界与架构基本对齐。按原文实现仍有一处高风险平台 API 错误：第 2 项依赖的 `RoleManager.getRoleHolders` 不是公开 SDK API，普通应用无法编译或调用，三项确认无法全真；另有构建号不符时确认页显示旧结果、云端入口验证空转两处中风险问题。服务声明、无运行时权限、无网络、无快照的边界是干净的。

## 问题清单

### `RoleManager.getRoleHolders` 不是公开 API，第 2 项无法落地

- 位置：`doc/plans/tech-plan/2026-12-03-pr8-accessibility-confirmation.md` 的「三项确认 / 第 2 项：launcher 节点」和「关键实现」第 8 条
- 问题：第 2 项用 `RoleManager.getRoleHolders(RoleManager.ROLE_HOME)` 取桌面包名。`android-37.0/android.jar` 的 `javap android.app.role.RoleManager` 只列出 `isRoleAvailable`、`isRoleHeld`、`createRequestRoleIntent`，没有 `getRoleHolders`；AOSP 里它是 `@SystemApi`，需要 `MANAGE_ROLE_HOLDERS`（signature|privileged），普通应用拿不到。`isRoleHeld` 只回答「本应用是否持有」，不能替代。计划又明确「不加 `<queries>`」，而公开的 `PackageManager.resolveActivity` 查 HOME 需要 `<queries>` 的 HOME intent；于是第 2 项没有可执行的取包名路径，`readsLauncherNodes()` 只能恒假，确认文件不会出现三项全真。
- 风险：高；第 2 项无法编译或运行；即使反射调用也会因权限失败；三项确认不能通过，云端入口和中文输入被永久挡住。
- 处理：必须改
- 修复：改成不预取桌面包：启动 HOME 后轮询 `rootInActiveWindow()`，把 `packageName` 非空、不是本应用、不是 `com.android.systemui` 的活动窗口当作桌面，再遍历可见节点；设备检查只把 `bitpit.launcher` 作为预期值记录。若必须预解析，则用 `PackageManager.resolveActivity(Intent(ACTION_MAIN).addCategory(CATEGORY_HOME), MATCH_DEFAULT_ONLY)`，并同时修改「不加 `<queries>`」的边界、加 HOME intent 查询。不要用 `getRoleHolders` 或反射。

### 构建号不符或读失败时，确认页会保留旧构建的「通过」

- 位置：同 Plan 的「确认文件 / 读取和状态判定」「界面」第 4 条、「关键实现」第 6、11 条
- 问题：`A11yConfirmationStore` 有 `state` 和 `confirmation` 两个流；`refresh()` 只写「按 `confirmationState` 更新两个流」，没有规定解析失败、读失败或构建号不符时把 `confirmation` 置空。`A11yConfirmationActivity` 的 `onCreate` 又只按 `store.confirmation` 填初始三项结果，不观察 `state`。OS 构建号变化后，主界面按 `state` 显示「未确认」是对的，确认页却仍能把旧记录的三项 true 显示成「通过」，和主界面自相矛盾，也违反「构建号不符时三项都显示未检查」的界面规则。
- 风险：中；用户会看到旧构建的三项通过，误以为当前构建已确认；旧记录还会在文件损坏或读失败时继续显示。
- 处理：必须改
- 修复：让 `confirmation` 只表示「当前构建可用的记录」：解析失败、读失败、构建号不符时置 null；或在 store 暴露 `confirmationForCurrentBuild()`，Activity 同时订阅 `state`，非 `Confirmed` / `Failed` 时三行全「未检查」。`A11yConfirmationStoreTest` 加「构建号不符 / 读失败时 `confirmation == null`」，确认页加旧构建记录的界面测试。

### 云端入口的门槛在 PR8 内没有可失败的验证，归属也落在 PR13/PR14 之间

- 位置：同 Plan 的「核心目标」第 2 条、「范围与边界」的「云端入口的门槛状态」、「检查清单与云端门槛」最后两条、「核心验证 / 未确认」；PR13 的「云端入口」「界面」；架构 PR13 / PR14
- 问题：PR8 明确「云端入口本 PR 不画」，PR7 的任务页也没有云端按钮；「未确认」设备检查却要求「任务页没有云端入口」。这个检查在 PR8 里恒真，不能证明 `A11yConfirmationState` 真的被任何入口使用；即使 `state` 永远返回 `Confirmed`，检查也照样通过。PR8 又说「PR13 添加云端入口」，PR13 Plan 明确「PR13 不新增用户可见云端入口」，五条固定任务在 PR14；入口的实际所有者没有统一。
- 风险：中；PR8 可以用一个空转的检查宣布「未确认时入口不出现」，PR13/PR14 可能都以为对方画入口，第二档的云端门槛没有单一验证点。
- 处理：必须改
- 修复：PR8 的目标和验证只写「提供 `A11yConfirmationStore.state` 和检查清单行」，删掉「任务页没有云端入口」或把它移到 PR14 的设备检查；明确 `state` 是 `CloudEntry` 的唯一无障碍输入，PR13 的 `CloudEntryTest` 覆盖 `A11yUnconfirmed`，PR14 画五条固定任务时用 `cloudEntryBlocker` 并验证未确认/失败时入口不出现。PR8 不要新增 `CloudEntry` 或任务页按钮。

### 「记录三项结果」要的桌面包名和节点数没有出口

- 位置：同 Plan 的「核心验证 / 设备运行 / 记录三项结果」和「三项确认 / 第 2 项」
- 问题：`ConfirmationChecks.readsLauncherNodes()` 只返回 Boolean，`A11yRunResult` 只有 `confirmation` 和 `saved`，`lastRun` / 确认页只显示三个布尔；操作日志又明确不写确认结果。设备检查要求记录「第 2 项的桌面包名和可见节点数」，但没有任何 API、界面或日志能产出这两个值。
- 风险：中；这条检查无法按原文执行，第 2 项的通过只剩一个布尔，设备记录缺少计划要求的包名和节点数。
- 处理：建议修
- 修复：在 `A11yRunResult` / `lastRun` 增加不落盘的 `launcherPackage: String?` 和 `visibleNodeCount: Int`，确认页状态区显示，设备检查抄这两个值；或把该检查改成只记录三项布尔和第 2 项通过。两个值都不进 `confirmation.json`、日志或仓库，不读节点文字。

### 服务启用、连接状态和重装后的重新启用没有明确检查

- 位置：同 Plan 的「核心验证 / 条件」和「设备运行 / 服务可见、三项确认、服务未启用」；「命令」
- 问题：设备检查只打开系统设置的无障碍列表看「出现 AutoDroid 文字输入」，这是「已安装」不是「已启用」；没有一条只读命令确认 `enabled_accessibility_services` 含本服务，也没有正向确认服务已连接。`connectedDebugAndroidTest` 结束会卸载应用，命令注释只写重装后按 uid 重新授权 Magisk，没有写重新启用无障碍服务；重装后直接跑「三项确认」会得到服务未连接。
- 风险：中；测试者可能把「可见」当成「已启用」，或在重装后把服务未连接误判成产品失败；服务连接状态没有独立的设备证据。
- 处理：建议修
- 修复：在条件/命令表加：`adb -s <serial> shell settings get secure enabled_accessibility_services`（应含 `com.autodroid.assistant/.exec.TextInputService`）、`settings get secure accessibility_enabled` 和 `adb shell dumpsys accessibility | grep -i -A2 autodroid`；把「重装后重新在系统设置启用 AutoDroid 无障碍」写进 `connectedDebugAndroidTest` 之后的步骤，并记录服务已连接的证据。

### 「PR6 已确认 Build.DISPLAY」与 PR6 计划矛盾

- 位置：同 Plan 的「确认文件 / 字段表」`build` 行；PR6 的「构建号」和「风险与决策 / Build.DISPLAY」
- 问题：PR8 写「PR6 已确认它与 `getprop ro.build.display.id` 相等」，PR6 Plan 明确写「`Build.DISPLAY` 还没有在应用里核对」，只有设备测试计划，没有执行记录。只读 adb 只能核对 `ro.build.display.id` 为 `CP3A.261005.005`，不能核对 App 内 `Build.DISPLAY`。另外 `app/build.gradle.kts` 没有打开 `buildConfig`；计划用的是 `android.os.Build.DISPLAY`，不是 `BuildConfig`，实现时不要写成 `BuildConfig.DISPLAY`。
- 风险：低；如果 `Build.DISPLAY` 与 prop 不等，确认文件的构建号会误判，PR8 还会把一个未做的检查写成已完成。
- 处理：建议修
- 修复：改成「PR6 的设备测试会确认 `Build.DISPLAY` 与 `getprop ro.build.display.id` 相等；PR8 用 `android.os.Build.DISPLAY`，若 PR6 发现不等，按 PR6 的 fallback 用 `getprop` 的值」，或在 PR8 的设备检查里加一条实际读 `Build.DISPLAY` 的测试。

### 「失败映射成 InputChannelUnavailable」与 PR10 的细分冲突

- 位置：同 Plan 的「最小写入接口」最后一条
- 问题：PR10 的表把连接断开、没有活动窗口、找不到/多个候选、`performAction` false、`refresh` false 映射成 `InputChannelUnavailable`，而 `TargetNotEditable`、`EmptyBounds`、`TextWriteMismatch` 是工具错误；PR8 写成「失败映射成 `InputChannelUnavailable`」，会把 PR10 的细分压成一条停止原因，PR13 的 `ToolError` 映射会丢掉 `TargetNotEditable` / `TextWriteMismatch`。
- 风险：低到中；下游实现可能把可重试的工具错误当成 `InputChannelUnavailable` 立即停止，和 PR10 / PR13 的表不一致。
- 处理：建议修
- 修复：按 PR10 的表改写：PR8 只暴露 `isConnected` / `rootInActiveWindow` / `setText`；PR10 把通道类失败映射成 `InputChannelUnavailable`，把不可编辑、空 bounds、读回不一致映射成各自的 `ExecError`；PR13 只把 `InputChannelUnavailable` 映射成 `StopReason.InputChannelUnavailable`。

### `A11yConfirmationRunner.running` 没有写明复位

- 位置：同 Plan 的「关键实现」第 7 条和「界面」第 5 条
- 问题：`start()` 只用 `scope.launch { lastRun.value = run() }` 描述启动，没有写 `running` 何时置真、何时置假。`run()` 在 `isReady()` 为假时返回 null，服务在 `start()` 之后断开也可能走这条；如果 `running` 只在 `run()` 正常结束时复位，确认页的按钮会一直「确认中…」禁用，第二次 `start()` 一直 `AlreadyRunning`。
- 风险：低；一次服务中途断开可能让用户在当前进程内无法重试确认，只能杀进程。
- 处理：建议修
- 修复：`start()` 的 launch 里 `running.value = true`，`try { lastRun.value = run() } finally { running.value = false }`；加一条 runner 测试：start 后服务断开 / `run()` 返回 null，`running` 回到 false，第二次 `start()` 可再次进入。

## 正向亮点

- 服务声明和配置是最小正确的：`exported="true"` 加 `BIND_ACCESSIBILITY_SERVICE`、`canRetrieveWindowContent=true`、`flagReportViewIds`，不声明 `flagIncludeNotImportantViews` / `flagRetrieveInteractiveWindows` / `canPerformGestures` / 按键过滤，不加 `<uses-permission>`、`INTERNET`、前台服务或第二进程；和架构「无障碍只写文字、观察只走 dump」一致。
- 2026-12-02 的预验证被明确写成「没有落盘」，PR8 仍要在本机记录完整结果；没有把预验证当成 PR8 的验证，这一点符合架构「首次使用检查」。
- 确认文件的字段、构建号优先、损坏/缺失不删除、重新确认整份覆盖、原子写与回退、删除本机数据、无日志/无网络，和架构「数据模型」「数据存放、保留与删除」对齐；两条固定说法逐字使用架构文案。
- 下游契约清楚：`AccessibilityTextInput` 只有 `isConnected` / `rootInActiveWindow` / `setText`，PR10 的 `AccessibilityTextInputSession` 正是包这层；PR8 不实现目标映射，`InputChannelUnavailable` 留给 PR10/PR13，PR13 只做网关映射。
- 线程与生命周期写得具体：服务回调只改 `@Volatile` 引用，store 在 IO 上读写，runner 在 `appScope` 主线程上跑，Activity 只订阅不取消 runner；确认流程不依赖 `ShellRunner`，没有 dump / input / shell / `settings` / `am` / `dumpsys`。
- 验证覆盖了服务配置、清单、失败状态、删除数据、服务未启用和回归；JSON 核对脚本只查键和类型，不打印节点文字，符合隐私约束。范围表把 `Observation` / `ScreenNode` / `ObservationStore` / dump / 点击 / 手势 / 按键 / 通知 / 前台服务 / 模型都列为不做，no-go 规则写得具体。

## 可选改进（非阻塞）

- `confirmedAt` 用 `OffsetDateTime.now(clock).truncatedTo(SECONDS).toString()` 时，秒为 0 会输出 `10:00+08:00` 而不是例子里的 `10:00:00+08:00`；`OffsetDateTime.parse` 和 Python `fromisoformat` 都接受，但若格式要逐字固定，改用固定 formatter 或在文案里写「秒可省略」。
- 确认页说明写「读取一次桌面节点」，第 2 项实际最多轮询 5 秒；改成「读取桌面节点（最多 5 秒）」更准确。
- `confirm_delete_data` 的文案改成同时列出无障碍确认结果，但设备检查只验证 `files/a11y` 不存在，没有验证确认框文案；加一条 UI 检查或在 PR11 合并文案时一起测。
- PR3 的跨 PR 契约只点名 PR7 的 `SKILLS_DIR` 和 PR12 的 `KEYSTORE_ALIAS` / `SECRETS_DIR`，没有写 PR8 的 `A11Y_DIR`；PR8 已经自己加，建议在 PR8 里写明「PR3 的删除器当前只删三个目录，a11y 是本 PR 新增的第四项」，避免后续实现者以为 PR3 已覆盖。
- 计划只按 `Build.DISPLAY` 失效，所以同 OS 构建上的应用升级不会让确认失效；这与架构「构建号不符按未确认」一致。若产品希望应用升级后重新确认，需要把 app versionCode 写进文件，这是架构变更，当前不改。
- `TextInputServiceConfigTest` 只查 `flags` / `capabilities` / `eventTypes`，没有查 `loadDescription` / `loadLabel`；可以加一条断言服务描述包含「读取」和「写入」、不含「点击」，把「系统设置里描述正确」的手工检查补成自动检查。
- 主界面启动时 `A11yConfirmationStore.state` 先以 `Unconfirmed` 出现，`refresh()` 完成后才更新；文件读取是毫秒级，计划接受这个短暂闪烁。若界面测试把它当成失败，记录这是已知边界。

## 合并建议

禁止合并

第 2 项依赖的 `RoleManager.getRoleHolders` 不是公开 API，按原文无法编译或运行，三项确认不能全真；构建号不符时确认页显示旧结果和云端入口验证空转也需要先修正。
