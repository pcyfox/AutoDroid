# PR11 API 密钥存储与检查清单 Tech Plan 评审

- 评审对象：`doc/plans/tech-plan/2026-12-03-pr11-keystore-verified-apps.md`
- 对照：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 11」「首次使用检查」「设置」「数据存放、保留与删除」「API / 接口」「安全与隐私」「风险」R10 / R15、Key Decisions 10 / 15 / 20；`2026-12-02-pr3-local-log-stop-delete.md`、`2026-12-03-pr6-verified-command-executor.md`、`2026-12-03-pr7-tier1-task-engine-wlan.md`、`2026-12-03-pr8-accessibility-confirmation.md`、`2026-12-03-pr12-deepseek-client.md`、`2026-12-03-pr13-tool-gateway-cloud-loop.md`、`2026-12-03-pr16-push-to-talk-tts.md`；当前 `data/LocalData.kt`、`data/KeystoreAliasEraser.kt`、`data/LocalDataEraser.kt`、`ui/SettingsActivity.kt`、`ui/StatusTexts.kt`、`ui/MainActivity.kt`、`AutoDroidApp.kt`、`AndroidManifest.xml`、`app/build.gradle.kts`、`res/values/strings.xml`、布局和 JVM / androidTest；`review/2026-12-02-pr1-minimal-project-review.md` 的 D2D 结论
- 日期：2026-12-03
- 本次没有改方案；没有运行 Gradle、测试或设备，只做只读代码 / 文档核对；Plan 记录的 2026-12-03 设备事实（应用私有目录没有 `files/secrets`）和 StrongBox / TEE 的实际落点没有复核

## 概览

风险等级：中

方案把 PR11 收在 `data` 的密钥文件、`AndroidKeystoreKeyProtector`、`ApiKeyStore` 和设置页 / 检查清单上，文件格式、Keystore 参数、失败状态和测试分层都写得具体，按原文可以实现。主要问题在跨 PR 边界：`allowBackup=false` 被当成完整的备份边界；「删除本机数据」复用 PR3 的先删别名顺序，失败时会留下半删状态；PR7 仍把密钥检查写成 PR11 的改动，而 PR11 / PR13 都说由 PR13 接；检查清单的云端入口条件少写通知栏停止；删除测试也没有写明用临时目录和测试别名。主路径的加密设计本身没有高危缺陷，但上述句子不先对齐，验收会给出错误结论。

## 问题清单

### `allowBackup=false` 不覆盖 Android 12+ 的 D2D，Plan 仍写「密钥不进入备份」

- 位置：`doc/plans/tech-plan/2026-12-03-pr11-keystore-verified-apps.md` 的「密钥文件格式」第 90 行、「内存、日志与明文」第 192 行、「边界」第 257 行
- 问题：PR1 评审已经确认，`android:allowBackup="false"` 只关闭云备份；Android 12+ 的 D2D 迁移会忽略它，除非 `android:dataExtractionRules` 的 `<device-transfer>` 排除私有文件（AOSP `BackupEligibilityRules` 的 `IGNORE_ALLOW_BACKUP_IN_D2D`）。当前 `AndroidManifest.xml` 没有 `dataExtractionRules`，PR1 Plan 也没有补；PR11 第 90 行仍写「`allowBackup=false` 已经在 PR1 固定，密钥不进入备份」，第 192 行又写「R10 的字段白名单和 `allowBackup=false` 继续覆盖这里」。按原文实现，`files/secrets/api_key.bin` 和 `files/logs/ops.jsonl` 会随 D2D 被带走；Keystore 别名不迁移，密钥在另一端不可解，但计划宣称的备份边界不成立，架构 R10 / Key Decision 20 没有落地。PR11 明确写「不改 `allowBackup`」，又没有记录这个缺口由谁补。
- 风险：中；密钥密文、日志和后续说法文件会进入设备间迁移，和「密钥 / 日志不进备份」的产品边界冲突；不是明文泄漏，但 R10 的「备份」一半没有被覆盖。
- 处理：必须改
- 修复：在 PR11 的清单改动里加 `android:dataExtractionRules="@xml/data_extraction_rules"` 和 `res/xml/data_extraction_rules.xml`，在 `<cloud-backup>` 与 `<device-transfer>` 中排除 `file`、`database`、`sharedpref` 等域（至少排除 `file` 域的 `secrets` 和 `logs` 路径）；把第 90 行改成「PR1 固定 `allowBackup`，D2D 由本 PR 补」，第 257 行的「不改 `allowBackup`」改成「不改云备份开关，但补 D2D 排除规则」；在「设备检查 / 清单」和「失败判定」里加一条 `apkanalyzer manifest print` 检查 `dataExtractionRules` 存在。

### 「删除本机数据」先删别名再删目录，失败会留下「文件在、别名没了」，Plan 却写两条路径最终状态一致

- 位置：Plan 的「保存、读取与清除 / clear()」第 166-169 行、「风险与决策 / 清除先删文件、再删别名」第 427 行；`app/src/main/java/com/autodroid/assistant/data/LocalDataEraser.kt:26-29`
- 问题：`LocalDataEraser.eraseAll()` 当前先 `keystore.erase(alias)`，再 `deleteTree(files/secrets)`。如果删 `secrets` 失败，或进程在两步之间被杀，结果是「`api_key.bin` 还在、别名已经没了」；`ApiKeyStore.load()` 返回 null，`refresh()` 仍按文件存在显示 `Saved`。PR11 的 `clear()` 特意改成先删文件再删别名，但「删除本机数据」仍然复用 PR3 的删除器，且 Plan 第 427 行写「两条路径的最终状态一致」。这条在失败路径上不成立；用户只看到「删除未完成」，清单却显示「已保存」。Plan 的表格「删文件失败 → 不删别名」只覆盖 `clear()`，没有覆盖 `LocalDataEraser`。
- 风险：中；用户按「删除本机数据」后可能留下一个无法解密、但清单显示已保存的密钥文件；删除功能的部分失败与检查清单口径互相矛盾。不是明文泄漏，但会误导使用者，且跨 PR 删除契约只在一侧修了顺序。
- 处理：必须改
- 修复：二选一并写清。首选把 `LocalDataEraser.eraseAll()` 的顺序改成先删 `secrets` 再删别名（需要 PR3 同意并同步 PR3 的 Plan / `LocalDataEraserTest`）；或者让 `LocalDataEraser` 调用 `ApiKeyStore.clear()` 的同一套「先文件后别名」逻辑。若两种都不做，就把第 427 行改成「`clear()` 避免半删；`删除本机数据` 仍可能留下文件在、别名没了，失败后必须重试或修复」，并在设备检查 / 失败判定里加这条状态。

### PR7 仍写 PR11 接入 `TaskEngine` 的密钥检查，PR11 / PR13 都写 PR13 接，跨 PR 契约没有单一所有者

- 位置：Plan 的「边界」第 251 行、「风险与决策 / PR11 不生产 ApiKeyMissing」第 435 行；`2026-12-03-pr7-tier1-task-engine-wlan.md` 第 103 / 461 行；`2026-12-03-pr13-tool-gateway-cloud-loop.md` 第 383-385 行
- 问题：PR7 的 Plan 写「PR11 把『恒为假』换成真实的密钥检查」，即 PR11 要改 `TaskEngine`；PR11 的「边界」和「风险与决策」写「不生产 `ApiKeyMissing`、不改 `TaskEngine`」，PR13 又写 `TaskEngine.start` 在 `CheckingDevice` 里按 `KeyMissing` 停 `ApiKeyMissing`。PR11 的「三处说法一致」只覆盖 PR8 / PR13，没有处理 PR7 这句。按 PR11 实现，PR7 的未命中路径在 PR13 之前仍无条件停 `ApiKeyMissing`，即使密钥已保存；按 PR7 实现，PR11 又要改 `TaskEngine`，违反自己的范围。
- 风险：中；PR11 的实现者可能被 PR7 要求去改 `TaskEngine`，或者 PR13 实现者以为 PR11 已经改过而漏改；密钥已保存时未命中路径的行为在两个 PR 之间没有确定答案。
- 处理：必须改
- 修复：明确唯一所有者并同步三份 Plan。建议保留 PR11 的范围，把 PR7 第 103 / 461 行改成「PR11 只提供 `ApiKeyStore.state` / `load()`；`TaskEngine` 的密钥检查由 PR13 的 `CloudEntry` 接入，PR13 之前未命中仍按占位停 `ApiKeyMissing`」；如果 Owner 要 PR11 接入，则把 `TaskEngine` 改动加进 PR11 的范围，并从 PR13 的 `CloudEntry` 里删掉重复的密钥检查。PR11 第 435 行的「三处说法一致」要改成点名 PR7 的这句已同步，或直接删掉这句断言。

### 检查清单的云端入口条件少写通知栏停止

- 位置：Plan 的「检查清单」第 213 行；`doc/架构/V1.0/AutoDroid-应用架构.md` 第 213 行；PR13 Plan 第 372-379 行
- 问题：架构和 PR13 的入口条件是三项：密钥已保存、无障碍 `Confirmed`、通知栏停止可用（`POST_NOTIFICATIONS` 已授予且通知开关 / 渠道未挡）。PR11 第 213 行只写「`ApiKeyStore.state == Saved` 是密钥那一半；另一半是 PR8 的 `A11yConfirmationState.Confirmed`。两者都为真之前，云端入口不出现」，漏掉通知栏停止。PR11 自己不画入口，但这句话会被当成 PR13 的契约；按它实现，密钥和无障碍都满足时就会画出入口，绕过通知栏停止。
- 风险：中；云端入口可能在通知栏停止不可用时出现，违反架构第 213 行和 PR13 的 `cloudEntryBlocker`；PR11 的 Plan 与 PR13 的判定顺序不一致。
- 处理：必须改
- 修复：把第 213 行改成「PR13 的 `cloudEntryBlocker` 是唯一入口判定；本 PR 只提供 `ApiKeyState`，不画入口」，或把三项条件都写全（密钥、无障碍、通知栏停止含 `POST_NOTIFICATIONS`）；与 PR13 的 `CloudEntryBlocker` 枚举和判定顺序对齐。

### `ApiKeyDeletionDeviceTest` 没有写明临时目录和测试别名，可能删掉生产别名和真实数据

- 位置：Plan 的「关键实现」第 290 行、「核心验证 / 仪器测试」第 365 行、「风险与决策 / 测试别名和生产别名分开」第 436 行
- 问题：`ApiKeyDeletionDeviceTest` 写「用测试别名保存后调用 `LocalDataEraser.eraseAll()`」，但没有写这个 `LocalDataEraser` 用临时 `filesDir`、临时 `OperationLog` 和测试别名；`LocalDataEraser.eraseAll()` 会删掉传入 `filesDir` 下的 `secrets`、`skills`、`logs`。如果测试复用 `AutoDroidApp.localDataEraser` 或生产 `filesDir`，它会删掉使用者的真实密钥文件、Keystore 别名、日志和说法文件。Plan 的「测试别名和生产别名分开」第 436 行只点名 `AndroidKeystoreKeyProtectorTest`、`ApiKeyStoreDeviceTest` 和 `SettingsKeyUiTest`，漏了这个删除测试；条件里的「设备没有已保存的真实密钥」只是人工前提，测试代码没有 `Assume`。同理，`SettingsKeyUiTest` 的 `Assume` 如果放进 `try/finally`，跳过路径也会执行 `clear()`，删掉真实密钥。
- 风险：中；在已有真实密钥的设备上跑删除测试会丢真实密钥和本机数据，违反 Plan 自己写的「不清除使用者的真实密钥」。
- 处理：必须改
- 修复：在 Plan 里写死：`ApiKeyDeletionDeviceTest` 用 `TemporaryFolder` / `cacheDir` 下的临时根目录、临时 `OperationLog`、`AndroidKeystoreAliasEraser()` 和 `TEST_ALIAS` 构造自己的 `LocalDataEraser`；`other.txt` 也放临时根目录；绝不使用 `AutoDroidApp.localDataEraser` 或生产 `filesDir`。`SettingsKeyUiTest` 的 `Assume` 必须放在 `try/finally` 之前，只有 `Assume` 通过才进入会调用 `clear()` 的块。把这个测试加进「测试别名和生产别名分开」的清单。

### `save()` / `clear()` 在持锁段里调用 `refresh()`，Kotlin `Mutex` 不可重入会自锁

- 位置：Plan 的「保存、读取与清除」第 156 行（save 第 6 步）、第 169 行（clear 的 `finally`）、第 171 行（所有方法共用一把 `Mutex`）
- 问题：`save` 第 6 步在 `Mutex` 保护的实现里调用 `refresh()`，`clear` 第 3 步在 `finally` 里调用 `refresh()`；第 171 行又说所有方法共用一把 `Mutex`。`kotlinx.coroutines.sync.Mutex` 不可重入；如果 `refresh()` 也走 `withLock`，`save` / `clear` 会自锁，设置页一直显示忙碌，密钥操作永远不返回。
- 风险：中；按字面实现，保存和清除都会挂起；设备检查的「保存」「清除」会卡住，用户无法完成密钥操作。
- 处理：建议修
- 修复：Plan 明确 `save` / `clear` 在持锁段里调用一个不取锁的私有 `refreshLocked()`（或直接更新 `_state`），公开的 `refresh()` 只在入口取锁；或者把 `Mutex` 只包住文件 / Keystore 段，`state` 用单独的函数更新。

### 「StrongBox 优先、TEE 兜底」没有能失败的检查

- 位置：Plan 的「核心目标 1」第 27 行、「Keystore 密钥」第 108-115 行、「核心验证 / 仪器测试」第 360 行、「设备检查 / StrongBox / TEE」第 388 行
- 问题：核心目标写「StrongBox 优先、TEE 兜底」，机制里有两次生成；但测试只读 `KeyInfo.securityLevel` 并记录实际值。Pixel 8 有 StrongBox 时，第一次生成成功，TEE 分支永远不执行；如果 `StrongBoxUnavailableException` 捕获错、或第二次生成没去掉 `setIsStrongBoxBacked`，测试仍然通过。Plan 自己也说 StrongBox 的异常类型还没核对，但没有强制走 TEE 的测试或注入点。
- 风险：中；TEE 兜底可能是死代码；在没有 StrongBox 的设备或 StrongBox 临时不可用时保存直接失败，而「TEE 兜底」被当成已验证结果。
- 处理：建议修
- 修复：给 `AndroidKeystoreKeyProtector` 加一个测试可见的生成器 / `KeyStore` 注入口，或加一个只用于测试的 `forceStrongBoxUnavailable` 开关；用 JVM / 仪器测试断言第一次抛 `StrongBoxUnavailableException` 后第二次的 `KeyGenParameterSpec` 不含 StrongBox，并断言生成成功。若不做注入，就在 Plan 里把 TEE 分支标成「本机未验证」，写明失败条件和 Owner，而不是把它算进核心目标 1 的已验证结果。

### 缺别名后的「重新保存」只有设备检查行，没有仪器测试断言

- 位置：Plan 的「核心验证 / 设备检查 / 缺别名」第 386 行、「核心验证 / 仪器测试」第 362 行
- 问题：设备检查第 386 行写「缺别名 ... 重新保存生成新别名并覆盖」，但仪器测试表第 362 行的「缺别名和错别名」只断言 `load` 返回 null、`containsAlias` 仍为假，没有保存新密钥。状态表第 176 行的「文件在、别名不在 → save 生成新别名并覆盖」因此没有对应的仪器测试；如果 `save` 在别名缺失时错误地复用或拒绝，现有测试不会失败。
- 风险：低；缺别名后的恢复路径没有被真实验证，设备检查表声称的行为没有对应断言。
- 处理：建议修
- 修复：在 `ApiKeyStoreDeviceTest` 的缺别名用例里，删除测试别名后调用 `save("new-key")`，断言 `containsAlias` 为真、`load()` 返回新密钥、旧密文被替换；把设备检查第 386 行的「重新保存」移到这张测试表。

## 正向亮点

- 文件格式写得具体且最小：版本字节、IV 长度、IV、GCM 密文，无 AAD，64 KiB 上限，先写同目录 `.tmp` 再原子替换；失败路径保留旧文件、删除临时文件，状态表覆盖文件 / 别名 / 坏头 / 错密钥。`Files.move` 的 `ATOMIC_MOVE` 描述没有重复「目标存在会抛 `FileAlreadyExistsException`」的错误说法，回退 `REPLACE_EXISTING` 的写法也正确。
- Keystore 参数和边界明确：AES-256-GCM、128 位标签、`setUserAuthenticationRequired(false)`、不调用 `setUnlockedDeviceRequired`、StrongBox 优先 TEE 兜底、不使用 `security-crypto`；`load()` 在别名缺失时只返回 null、不生成新密钥，避免把旧密文变成永远解不开的数据。
- 安全 UI 和明文处理完整：`textPassword`、`importantForAutofill="no"`、`saveEnabled="false"`，不显示 / 不回填 / 不导出 / 不写 Toast；保存明文只在局部变量并在 `finally` 清零，`ApiKeyStore` 不缓存；不写 `ops.jsonl`、logcat、崩溃行、Intent、Bundle 或剪贴板；保存不向 DeepSeek 发探测请求，失败 / 超长 / 空串的输入有明确状态；非空且未超长的密钥不做前缀 / 字符集校验，坏密钥仍显示 `已保存`，PR11 不假装验证过，符合 Key Decision 10。
- 跨 PR 常量和只读边界守得住：`LocalData.SECRETS_DIR` / `KEYSTORE_ALIAS` 和 PR3 一致，新增 `API_KEY_FILE` 放在同一处；`LocalDataEraser` 不改；`VerifiedApps` 只读、不复制包名、不加 `QUERY_ALL_PACKAGES` / `<queries>`；`StatusText` 在 PR8 字段之后扩展；不画云端入口，不生产 `ApiKeyMissing`，不实现 DeepSeek / 云端循环 / TTS，不加权限、组件或运行时依赖。
- 测试分层正确：JVM 用假 `KeyProtector` 覆盖文件格式、状态和失败路径，仪器测试用真实 Keystore 覆盖 test alias 的往返、`KeyInfo`、`erase` 幂等、文件字节不含明文、缺别名 / 错别名不生成新别名；`SettingsKeyUiTest` 有 `Assume` 跳过已有真实密钥的意图，`ApiKeyStore` 的 `state` 只按文件存在刷新，和 Key Decision 10 一致。
- 固定说法逐字使用架构文本；设备检查覆盖 `run-as` 读取密钥文件、`strings` / `grep -a` 找明文、`ops.jsonl` 和 logcat 搜索、进程重启、旋转、清除、文件损坏、缺别名、删除数据和 PR2/PR3/PR7/PR8 回归，失败判定也覆盖了主要安全边界。

## 可选改进（非阻塞）

- 「设备检查 / 清单」只写了 `apkanalyzer manifest print`、`aapt2 dump permissions`，命令块没有这两条；PR1 评审已发现裸 `aapt2` 会指向旧 build-tools、`apkanalyzer` 不在 PATH。建议写成 `$ANDROID_HOME/build-tools/37.0.0/aapt2` 和 `$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer`，并补进命令块。
- 检查清单行的标签用「API 密钥」，架构「首次使用检查」的项名是「密钥已保存」。建议清单行用「密钥已保存」、设置区仍用「API 密钥」，或同步改架构的项名，避免同一项两个名字。
- 「设备检查 / 已验证应用」只写「两个包」，建议写成「时钟和 AutoDroid，且不含计算器」，和 PR6 的 `VerifiedAppsTest`（计算器不进清单）对齐；PR11 本身不复制清单，这条只是验收措辞。
- `ApiKeyState` 初值是 `NotSaved`，`refresh()` 又在 `AutoDroidApp` 里异步启动；冷启动时密钥行可能先显示「未保存」再变成「已保存」。建议加一个 `Checking` / unknown 状态，或在构造 `ApiKeyStore` 时做一次廉价的存在检查，避免主界面短暂给出错误状态。
- `clear()` 文件已删、别名删失败时状态是 `NotSaved`，清除按钮只在这种状态之外可用，用户无法从设置页重试别名清理；另外清除成功后输入框没有说是否清空。建议保留「别名存在但文件不存在」的可重试状态，或在删除失败时提示用「删除本机数据」再清一次，并在清除成功后清空输入框。
- `SettingsKeyUiTest` 用 `ActivityScenarioRule`，但没有写如何等待 `save` / `clear` 的协程和 `StateFlow`；建议用 `waitForIdleSync()` 加对 `state` / 文件的轮询（带超时），并补一条清除按钮的界面断言，避免测试只在保存成功时通过。
- 架构「首次使用检查」有构建号行，`statusTexts` 只接收 `DeviceStatus` / 无障碍 / 密钥 / 应用数量，没有构建号输入；如果 PR7 的 `BuildMismatch` 与密钥行同屏，密钥说明里的「已经在本机跑通的说法可以执行」可能和构建号停用矛盾。建议在 PR7 / PR11 之间补一个 build-verified 输入，或明确密钥说明只在构建号已通过时显示。
- `LocalDataEraser.deleteTree` 目前只捕获 `IOException`，非 IO 异常可能从设置页协程逃出；PR3 评审已经提过，PR11 的「删除本机数据」会继承这条路径。建议在 PR11 的设置页协程加 `CoroutineExceptionHandler`，或在 Plan 里记录这个继承风险。

## 合并建议

修改后再合并

主路径的加密和文件格式可以按 Plan 实现，但 D2D 备份边界、删除别名顺序、PR7 / PR11 / PR13 的密钥检查所有者必须先写清；否则按原文实现会在设备迁移、部分删除和云端入口上留下错误状态。
