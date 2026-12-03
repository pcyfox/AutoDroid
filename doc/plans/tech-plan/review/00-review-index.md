# AutoDroid Tech Plan 评审索引（2026-12-03）

- 范围：`doc/plans/tech-plan/` 下 PR1–PR17 共 17 份 Tech Plan。
- 方法：每份 Plan 在独立的子代理上下文里评审，只读 Plan、架构、当前代码和相关邻接 Plan；没有改 Plan、代码或设备状态，没有运行 Gradle、设备测试或重启。
- 产物：每个 Plan 一份 `<plan>-review.md`。PR3 的 2026-12-02 旧评审保留作历史记录；当前 Plan 的新评审是 `2026-12-03-pr3-local-log-stop-delete-review.md`。旧评审里的 `ATOMIC_MOVE` 必改不成立，已由新评审纠正。
- 评审目录被 `.gitignore` 忽略；本次没有产生受版本控制的改动。

## 结论总表

| PR | 结论 | 风险 | 必须改 / 建议修 | 首要问题 |
| --- | --- | --- | --- | --- |
| 1 | 修改后再合并 | 中 | 1 / 2 | `allowBackup=false` 不覆盖 Android 12+ 的 D2D；产物检查依赖 PATH 旧工具 |
| 2 | 修改后再合并 | 中 | 2 / 1 | 缺架构要求的「重新检查设备」；停止关 shell 仍写在调用线程 |
| 3 | 修改后再合并 | 中 | 5 / 3 | 删除范围漏 `files/a11y/confirmation.json`；停止日志验收顺序不可执行；`run-as` 夹具写法错误 |
| 4 | 修改后再合并 | 中 | 1 / 2 | 手工可读性核对与 `connectedDebugAndroidTest` 的顺序相反 |
| 5 | 修改后再合并 | 中 | 3 / 0 | 锁屏去文字在 PR7 的 `Deny` 路径不会执行；通知栏核对命令会打印正文 |
| 6 | 修改后再合并 | 中 | 2 / 5 | `tap_node` 没有观察代次，同号旧编号可点到新节点；音量测试写下限是空操作 |
| 7 | 修改后再合并 | 中 | 5 / 3 | 任务终态后「删除本机数据」一直禁用；去文字顺序；预算用例到不了目标状态 |
| 8 | 禁止合并 | 高 | 3 / 5 | `RoleManager.getRoleHolders` 不是公开 API，第二项确认无法编译/运行 |
| 9 | 禁止合并 | 高 | 8 / 4 | 覆盖验证允许快照缺安全节点仍被放行；30 次点击样本按 PR14 算不出 |
| 10 | 修改后再合并 | 中 | 3 / 4 | 设备测试的服务启用顺序与 connected test 卸载冲突；PR13 的 `type_text` 复查例外未落成分支 |
| 11 | 修改后再合并 | 中 | 5 / 3 | D2D 仍可能带走密钥；删除别名与文件的半完成状态；删除测试会用生产别名 |
| 12 | 禁止合并 | 高 | 2 / 7 | spike 未执行也能算完成；`get_screen` / `launch_app` schema 与 PR13 网关不一致 |
| 13 | 禁止合并 | 高 | 6 / 8 | `type_text` 仍进结构指纹；25 请求与 25 动作 + `done` 的算术矛盾；`get_screen` arguments 严格度 |
| 14 | 禁止合并 | 高 | 3 / 5 | 设置页把删除 / 清空 / 查看日志暴露给模型，Plan 只有「不点」约定 |
| 15 | 修改后再合并 | 中 | 6 / 3 | 空闲悬浮球服务没有启动、保持、停止的调用方；面板不随入口条件刷新 |
| 16 | 禁止合并 | 高 | 4 / 4 | 从悬浮球面板启动 microphone FGS 被 Android 14+ 的 while-in-use 规则禁止 |
| 17 | 修改后再合并 | 中 | 4 / 6 | 模块 SELinux 标签预期与设备实际相反；`sh -n` 以 shell 身份读不到 `/data/adb` |

合计：6 份禁止合并，11 份修改后再合并，0 份可以合并；必须改 63 条，建议修 65 条。数字大是因为多份 Plan 共享同一批契约问题，下面按根因归并。

## 跨 Plan 阻塞项

### 1. 备份与删除边界（PR1、PR3、PR8、PR11、PR16）

- `allowBackup=false` 只关闭云备份。Android 12+、targetSdk 31+ 的 D2D 迁移仍会带走私有文件，必须用 `android:dataExtractionRules` 的 `<device-transfer>` 排除。PR1 和 PR11 都没有所有者，PR1 的产物检查会把「只有 `allowBackup=false`」判成通过。
- PR3 的删除范围只写 `secrets/`、`skills/`、`logs/`，架构还要求删除 `files/a11y/confirmation.json`。PR8 会加 `A11Y_DIR`，但 PR3 的确认文案和失败判定没有记录这个交接。
- PR16 的 `speech` 开关存在 `SharedPreferences`，当前 `LocalDataEraser` 只删 `filesDir` 子目录，删除本机数据不会清 `shared_prefs/speech.xml`。

### 2. 安全闸、去文字与观察（PR4、PR5、PR7、PR9、PR13）

- PR5 要求 `assess → withoutNotificationText → 按 verdict 处理`；PR7 写成 `Deny` 立即停止，第 4 步去文字在锁屏拒绝路径上不执行。两份 Plan 必须统一到「先判定、再去文字、再存储/停止」。
- PR4 的 `ObservationStore` 在新观察同号时返回新节点；PR6 的 `tap_node` 只判 `node(id)` 是否为 null，没有代次检查，旧编号可能点到新屏幕的同号节点。架构「旧编号不执行」需要一条 generation/observationId 契约。
- PR9 的覆盖验证只把任务目标节点列为必需节点，密码、支付、通知栏、锁屏和 `NodeLimit` 节点可以缺失；快照会在安全闸不知情时被放行。启动 PR9 前必须把安全节点纳入覆盖表并加「dump 有、快照无」的用例。

### 3. 模型协议与工具网关（PR10、PR12、PR13、PR14）

- PR12 的 `get_screen` 无参 schema 允许空 `arguments`，PR13 要求 `argumentsJson` 必须是 `{}`；`launch_app` 的空包名也有同类差异。`ToolDefinitions.names` 与网关自己的名字表也没有单一来源。
- PR13 把 `type_text` 标成 `ActionCompleted(changesScreen=true)`，又在正文说它不参与指纹；`TaskEngineCloudTest` 和 PR14 T5 会按前一条实现成 `NoScreenChange`。需要一个显式的「跳过指纹、无条件替换观察」分支。
- PR12 的 `DeepSeekSpikeTest` 允许无密钥时 `Assume` 跳过，PR12 的失败判定又不把「spike 未执行」算失败；架构要求真实请求 spike 通过后才能合并。
- PR13 的 27 / 25 / 25 预算里，25 个动作需要 25 次请求，`done` 还需要第 26 次请求；`ActionLimit` 和 `ObservationLimit` 在云端循环没有可达生产者。要么调整请求上限，要么明确「25 动作 + done」不可达并删除对应验收。

### 4. 前台服务、权限与入口（PR13、PR14、PR15、PR16、PR17）

- PR16 从悬浮球面板启动 `microphone` 类型 FGS，依赖 `SYSTEM_ALERT_WINDOW` 的后台启动豁免；Android 14+ 的 while-in-use 规则不允许在应用没有可见 Activity 时创建麦克风 FGS。需要产品决定：把语音入口放回可见 Activity，或去掉 app 侧麦克风 FGS。
- PR13、PR14、PR16 都声明会请求 `POST_NOTIFICATIONS`，没有共享「已经请求过」的标记，和 PR13 的「只请求一次，不反复弹框」冲突。
- PR15 的 `FloatingBallController` 没有 `TaskForegroundController` 参数，`holdForOverlay()` / `releaseOverlay()` 没有调用方；PR17 又用 `am start-foreground-service` 绕过 `TaskForegroundController.start()`。空闲悬浮球模式的启动、保持、停止需要一个所有者。
- PR8 的 `RoleManager.getRoleHolders(ROLE_HOME)` 不在公开 SDK；`android.jar` 只暴露 `isRoleAvailable`、`isRoleHeld`、`createRequestRoleIntent`。第二项确认改用 `isRoleHeld` 或 `Settings.Secure` 的 home 组件。
- 云端入口的绘制者不一致：PR8 说 PR13，PR13 说 PR14，PR11 只暴露密钥状态；PR8 的「任务页没有云端入口」在 PR8 阶段还是空检查。

### 5. 日志与跨 PR 编号（PR3、PR7、PR13、PR14）

- PR3 的 `arg` 白名单缺 `enter` 和 `chars:<n>`，却列了架构和后续 Plan 都没有的 `a11y:5` / `ime:5`；`ms` 的来源也漏了 PR13 的 `model` 行。
- PR3 把密钥和已验证应用的消费者写成 PR12；架构和 PR11 都归 PR11，PR12 是 DeepSeek 客户端。
- PR3 的 `StopController(log, scope)` 会在第一次 `request` 写 `task: 0` 行；PR7 明确去掉 `log` / `scope`，由 `TaskEngine.terminate` 按任务序号写唯一终态行。需要写清 PR7 删除旧写者，避免两行。
- PR7 的任务终态会保留，PR3 的 `SettingsActivity` 又在 `state != Idle` 时禁用「删除本机数据」；任务结束后删除入口永远不可用。

### 6. 验收与设备路径（PR2、PR4、PR6、PR8、PR10、PR14、PR17）

- PR2 缺架构要求的「重新检查设备」，并写「授权后 force-stop」；架构 PR2 条目明确要求先 `Shell.close()` 缓存 shell 再重跑探针。
- PR4 的检查表把手工可读性核对放在设备测试之前，命令块却先跑 `connectedDebugAndroidTest`（会卸载应用），最后才做手工核对，并写「让后面的设备测试从干净状态开始」；两处顺序需要统一。
- PR6 的设备测试把音量写到范围下限；本机当前媒体音量就是 0，读回 0 不能证明 `--set` 生效。
- PR10 的设备测试要求无障碍服务已启用，但命令块把 `adb install -r` 放在 connected test 之后；干净设备上测试会全部得到 `InputChannelUnavailable`。
- PR14 的 T2 / T3 进入 `SettingsActivity`，该页有「查看日志」「清空日志」「删除本机数据」「停止当前任务」；PR6 的 `tap_node` 不检查 `enabled`，Plan 的「不点」只是模型约定。一次误点可能不可逆地删掉密钥、日志和确认文件。
- PR17 的 `adb shell sh -n /data/adb/modules/.../service.sh` 以 shell 身份读不到 `drwx------ root root` 的 `/data/adb`；必须用 `su -c`。模块文件的 SELinux 标签在该机是 `u:object_r:system_file:s0`，不是 Plan 写的 `magisk_file`。

### 7. PR9 与 PR14 的样本口径

- PR9 要求至少 30 次 `tap_node`；PR14 的 T1 没有 `tap_node`，T2–T5 各一次，15 次运行最多 12 次，不是 30。
- PR9 的 2 次 `NoScreenChange` / `RepeatedFailure` 停止运行不在「每条 3 次完整运行」的 3/3 里；「合格运行」没有定义。
- PR9 的启动后验证用系统设置首页和 WLAN 页，PR14 的五条任务只经过任务页、AutoDroid 主界面 / 设置页、时钟主界面和无障碍确认页。两处屏幕清单需要对齐。

### 8. 其他单点契约

- 架构的 `<queries>` 要求列出已验证应用包名、`RecognitionService` 和 `TTS_SERVICE`；PR6 和 PR11 明确不加 `<queries>`，PR16 只加两条 speech / TTS 查询，包名清单没有实现者。
- PR6 把 `AutoBrightnessOn` / `BrightnessOutOfRange` / `VolumeOutOfRange` 的生产者写成 PR7；PR7 只跑 `OpenWlan`，PR14 也排除亮度 / 音量，`ArgumentOutOfRange` 没有生产者。
- PR6 的 `CommandFailed` 已在任务失败表里；PR13 的风险段把它说成「PR6 写成可重试工具错误」，这是假冲突，不需要改 PR6。

## 建议处理顺序

1. 先定数据边界：PR1/PR11 的 D2D `dataExtractionRules`、PR3/PR8/PR16 的删除范围。这是唯一会直接丢密钥或留敏感文件的一组。
2. 再定停止与安全顺序：PR5/PR7 的去文字顺序、PR7/PR3 的终态与删除按钮、PR4/PR6/PR13 的观察代次。它们决定任务能不能安全停下。
3. 然后定协议与预算：PR12/PR13 的 `get_screen` / `launch_app` schema、`type_text` 指纹例外、27 / 25 / 25 的可达性。改完再评审 PR10/PR13/PR14 的动作路径。
4. 最后定第三档服务链：PR13/PR15/PR16/PR17 的前台服务所有者、麦克风 while-in-use、开机拉起和权限写入。这里需要一次真机重启和一次跨应用悬浮球验证。
5. PR8 的 `RoleManager`、PR2 的「重新检查设备」、PR4 的验收顺序、PR9 的样本口径可以并行修，不阻塞前面的契约决定。

## 备注

- 评审中的「设备已核对」只覆盖只读命令：`getprop`、`getenforce`、`id`、`dumpsys`、`ls -Z`、`appops get`、`restorecon -n`、`android.jar` 的公开 API。没有重跑构建、安装、设备测试或重启。
- 单份评审的完整证据、修复句和正向亮点在对应 `*-review.md` 里；本索引只做归并，不替代单份评审。

## 2026-12-03 核实后的处置

本节覆盖下面的原始结论；总表保留评审当时的判断，逐 PR 的最终处置以本节和已修改的 Plan 为准。

- 索引条数与单份评审一致：17 份、63 条必须改、65 条建议修、6 份禁止合并。
- 逐条核实后：约 45 条完全成立，17 条部分成立，1 条按原文不成立（PR13 把 `type_text` 当成无法实现的阻塞项；Plan 已写例外，缺的是显式字段和观察替换测试）。
- 修订后的门禁：PR8、PR16 维持禁止合并；PR12、PR13、PR14 降为修改后再合并；PR9 维持延后并缩为决策备忘；PR1–PR3 已合并，转为补丁；PR4 需修验收顺序并补 `ObservationStore.currentObservationId()` 接口，可按修改后合并。
- 评审需要修正的主要判断：PR14 的 `delete_data` 已被 PR7 在任务运行中禁用；PR12 的 Plan 已写 spike 通过前不合并，缺的是失败判定；PR3 的 a11y 删除已由 PR8 接手；PR9 的 30 次样本可通过增加运行达到，真正的冲突是 15 次固定样本；PR1 的产物检查是建议修；PR7 的预算评审算术有误；PR5 的 dump XML 是单行，`grep` 的泄漏范围比评审说的大。
- 已按处置修改 17 份 Plan 和架构；代码只补了 PR1 的 `dataExtractionRules` 清单和资源。PR2 的「重新检查设备」、PR11 的 eraser 顺序、PR8/PR16 的删除扩展仍按对应 Plan 作为后续代码补丁。
