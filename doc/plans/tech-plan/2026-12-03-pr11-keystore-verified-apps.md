# AutoDroid API 密钥存储与检查清单 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 11 — 密钥存储、检查清单的密钥和已验证应用」，以及正文的「首次使用检查」「设置」「数据存放、保留与删除」「API / 接口」「安全与隐私」「风险」R10 / R15、Key Decisions 10 / 15；`LocalData`、`KeystoreAliasEraser`、`LocalDataEraser` 以 `doc/plans/tech-plan/2026-12-02-pr3-local-log-stop-delete.md` 为准，`VerifiedApps` 以 `2026-12-03-pr6-verified-command-executor.md` 为准，检查清单的无障碍行和 `StatusText` 以 `2026-12-03-pr8-accessibility-confirmation.md` 为准；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 到 PR3 已经在 `com.autodroid.assistant` 里落地：进程内唯一的 `RootShell`、`DeviceProbe` 的 root 与 SELinux 检查、六字段本机日志、`StopController` 和删除本机数据。`data` 包现在只有 `LocalData`、`KeystoreAliasEraser` 和 `LocalDataEraser`：`LocalData.KEYSTORE_ALIAS` 是 `autodroid_api_key`，`LocalData.SECRETS_DIR` 是 `secrets`，删除器已经会删这个别名和整个 `files/secrets` 目录。仓库里还没有密钥文件常量、密钥读写代码或密钥界面。主界面只有 root 和 SELinux 两行；设置页只有日志、停止和删除；清单里没有密钥和已验证应用，应用也没有 `INTERNET` 权限。

PR4 到 PR10 目前只有 Tech Plan，代码还没进仓库。PR11 按架构依赖 PR3 和 PR7，另外读 PR6 的 `VerifiedApps` 清单、扩展 PR8 的检查清单。实现顺序是 PR4 → PR5 → PR6 → PR7 → PR8 → PR11；PR6 的清单、PR7 的设置页和 PR8 的 `StatusText` 不存在时，本 PR 不能编译。

架构已经定下密钥的形状，PR11 不另选方案：

- 密钥是 Android Keystore 里不可导出的 AES-256-GCM 密钥，加密应用私有文件 `files/secrets/api_key.bin`。
- 优先 StrongBox，没有则用 TEE；创建时 `setUserAuthenticationRequired(false)`；不调用 `setUnlockedDeviceRequired(true)`；不用 `security-crypto` 的 EncryptedSharedPreferences。
- 运行中的任务直接解密，不弹生物识别或设备凭证。
- 检查清单只看密文文件是否存在，不发网络请求。
- `删除本机数据` 删除密钥文件和 Keystore 别名。
- 已验证应用清单由 PR6 定义并验证两个应用（时钟和 AutoDroid），写进安装包内的只读清单；新增应用要在这台手机上验证后发一版 APK。PR11 只显示清单，不增加包名。

2026-12-03 已确认的设备事实：Pixel 8（shiba，`38291FDJH00BSK`），系统 `CP3A.261005.005`，Android 17 / SDK 37，SELinux `Enforcing`，Magisk 已给 `com.autodroid.assistant` 授权。应用私有目录里还没有 `files/secrets`。本机 Keystore 实际落在 StrongBox 还是 TEE 还没有测过，PR11 的设备测试记录 `KeyInfo.securityLevel`，没有落到 StrongBox 时按 TEE 记录，不把 Pixel 8 的硬件推断当成已验证结果。

## 核心目标

1. 把 API 密钥用 Android Keystore 的 AES-256-GCM 密钥加密后写进 `files/secrets/api_key.bin`：设置页能保存和清除，保存后不明文回显，密钥不进日志、不进界面、不留在常驻内存；清除和 `删除本机数据` 都删掉文件与别名。StrongBox 优先、TEE 兜底，解密不要求用户认证、不弹生物识别，锁屏由安全闸拒绝而不是靠 `setUnlockedDeviceRequired`。
2. 主界面检查清单增加「API 密钥」和「已验证应用」两行：密钥行只按文件是否存在显示已保存或未保存，未保存时用架构的固定说法；已验证应用行只读 PR6 的安装包内清单，显示可用目标数量，为空时用架构的固定说法。云端入口在 PR13 之前不出现，PR13 的 `cloudEntryBlocker` 是唯一入口判定；界面里没有任何添加包名的入口。

## 核心设计

### 范围与依赖

| 本 PR 做 | 本 PR 不做 |
| --- | --- |
| 密钥文件格式、Keystore 保护器、`ApiKeyStore` 的保存 / 读取 / 清除 | DeepSeek 请求、模型客户端、云端循环、网络权限 |
| 设置页的密钥输入、保存、清除和状态文字 | `ApiKeyMissing` 的生产者、`TaskEngine` 改动、云端入口按钮 |
| 检查清单的密钥行和已验证应用行 | 运行时编辑已验证应用清单、扫描已安装应用、`QUERY_ALL_PACKAGES` |
| 删除本机数据里的密钥文件与别名（修改 PR3 的删除器：先删 `secrets` 再删别名） | 说法文件、构建号目录、命令目录的改动 |
| D2D 检查：清单已有 `dataExtractionRules`，`res/xml/data_extraction_rules.xml` 排除五个域 | 云备份开关的改动（PR1 已固定 `allowBackup=false`）和 D2D 配置的重复添加（PR1 已加） |
| 检查清单文案和 `StatusText` 扩展 | 无障碍服务、前台服务、通知、悬浮球、语音 |
| JVM 测试、Keystore 仪器测试、界面状态测试 | 新的运行时依赖、权限、Activity、service、receiver、provider |

依赖关系：

| 依赖 | 用途 | 状态 |
| --- | --- | --- |
| PR3 | `LocalData`、`KeystoreAliasEraser`、`LocalDataEraser`、六字段日志 | 已实现 |
| PR6 | `VerifiedApps` 只读清单 | 只有 Tech Plan，必须先实现 |
| PR7 | `SettingsActivity` 的任务区和设置页结构 | 只有 Tech Plan |
| PR8 | `A11yConfirmationState`、`StatusText` 的无障碍字段 | 只有 Tech Plan，必须先实现 |
| PR12 / PR13 | `ApiKeyStore.load()` 的调用方、云端入口门槛 | 后续 |

PR11 不新增包边界。`data` 继续是本机数据的辅助包：它持有密钥文件和 Keystore 别名，不持有任务状态，也不是新的执行模块。检查清单的界面映射留在 `ui`，`probe` 不新增密钥检查项。

### 包与文件

| 文件 | 内容 | 职责 |
| --- | --- | --- |
| `data/LocalData.kt` | 加 `API_KEY_FILE = "api_key.bin"` | 密钥文件名，和目录、别名放在一处 |
| `data/KeyProtector.kt` | `EncryptedKey`、`KeyProtector` | 加密、解密、删除别名的接口，纯 Kotlin |
| `data/AndroidKeystoreKeyProtector.kt` | `AndroidKeystoreKeyProtector` | Android Keystore 的 AES-256-GCM 实现 |
| `data/ApiKeyStore.kt` | `ApiKeyState`、`ApiKeyStore` | 文件格式、保存、读取、清除、状态 |
| `data/KeystoreAliasEraser.kt` | 不改 | 别名删除，`AndroidKeystoreKeyProtector` 复用 |
| `data/LocalDataEraser.kt` | 修改：`eraseAll()` 先删 `secrets` 再删别名 | 删除本机数据先删密钥文件，成功后才删别名 |
| `AutoDroidApp.kt` | 建 `apiKeyStore`，启动时刷新状态 | 进程级所有权 |
| `ui/StatusTexts.kt` | `StatusText` 加密钥和已验证应用字段 | 检查清单的纯映射 |
| `ui/MainActivity.kt`、`res/layout/activity_main.xml` | 两行和说明文字 | 检查清单 |
| `ui/SettingsActivity.kt`、`res/layout/activity_settings.xml` | 密钥区、已验证应用只读行 | 保存和清除 |
| `res/values/strings.xml` | 新文案和架构的固定说法 | 文案单一来源 |

`AndroidManifest.xml` 的 `android:dataExtractionRules` 和 `res/xml/data_extraction_rules.xml` 由 PR1 的备份边界补丁提供，本 PR 只检查产物，不重复添加。

`ApiKeyStore` 不引用 Android 框架类，JVM 测试可以直接用临时目录和假 `KeyProtector`。`AndroidKeystoreKeyProtector` 才引用 `android.security.keystore`，由设备测试覆盖。

### 密钥文件格式

文件路径是 `files/secrets/api_key.bin`，由 `LocalData.SECRETS_DIR` 和 `LocalData.API_KEY_FILE` 拼出。内容是二进制，不是 JSON，也不是 SharedPreferences：

| 偏移 | 长度 | 内容 |
| --- | --- | --- |
| 0 | 1 字节 | 格式版本，当前 `0x01` |
| 1 | 1 字节 | IV 长度 `N`，合法范围 1–32 |
| 2 | `N` 字节 | IV，加密时从 `Cipher.iv` 取 |
| 2 + `N` | 剩余 | AES-GCM 密文，末尾 16 字节是认证标签 |

规则：

- 明文是去掉首尾空白后的 UTF-8 密钥，长度 1–4096 字节。空串和超长直接判保存失败，不做前缀、字符集或格式校验；DeepSeek 以后换密钥格式时不需要改这里。
- 不使用 AAD。只有一个别名和一个文件，GCM 标签已经能在换密钥或改密文时失败，版本字节已经能挡住格式变化；再加一个固定 AAD 只会多一个要同步的常量。
- IV 由 Keystore 在加密时生成，应用读取 `Cipher.iv` 后写进文件。Android Keystore 默认要求随机化加密，调用方自带 IV 的写法不采用。IV 长度写进文件，不假设一定是 12 字节。
- 解密用 `GCMParameterSpec(128, iv)`，标签长度 128 位。文件总长超过 64 KiB、版本不是 `0x01`、IV 长度不在 1–32、剩余不足 16 字节，都按不可读处理，不分配大缓冲区。
- 保存先写同目录的 `api_key.bin.tmp`，再用 `Files.move` 的 `ATOMIC_MOVE` 替换 `api_key.bin`；文件系统不支持原子移动时退回 `REPLACE_EXISTING`，和 PR3 的日志整理、PR7 的说法文件同一套写法。临时文件里也只有密文。
- 文件在应用私有目录，权限由系统按应用 uid 隔离。云备份由 PR1 的 `allowBackup=false` 关闭；Android 12+ 的 D2D 由 `android:dataExtractionRules` 的 `<device-transfer>` 排除，`<cloud-backup>` 和 `<device-transfer>` 都排除 `root`、`file`、`database`、`sharedpref`、`external` 五个域的 `path="."`。PR11 不写外部存储，不提供导出。

### Keystore 密钥

| 项 | 值 |
| --- | --- |
| 别名 | `LocalData.KEYSTORE_ALIAS`，即 `autodroid_api_key` |
| 算法 | AES |
| 密钥长度 | 256 位 |
| 分组模式 | GCM |
| 填充 | 无 |
| 认证标签 | 128 位 |
| 用户认证 | `setUserAuthenticationRequired(false)` |
| 解锁设备要求 | 不调用 `setUnlockedDeviceRequired(true)` |
| StrongBox | 第一次生成时 `setIsStrongBoxBacked(true)` |
| 兜底 | StrongBox 不可用时用 TEE 重新生成 |
| EncryptedSharedPreferences | 不使用，不引入 `security-crypto` |

生成和复用：

1. 保存时先打开 `AndroidKeyStore`，按别名取 `SecretKeyEntry`。取到 AES 密钥就直接用，不重新生成，也不因为这次 StrongBox 不可用而迁移。
2. 别名不存在时生成。第一次带 `setIsStrongBoxBacked(true)`；`KeyGenerator.init` 或 `generateKey` 抛 `StrongBoxUnavailableException` 时，去掉这个标志再生成一次，落到 TEE。两次都失败，保存失败。
3. 解密只取已有别名，不生成。别名不存在直接返回 null，不能因为读取而新建一把密钥把旧文件变成永远解不开的密文。
4. 别名存在但不是 `SecretKeyEntry`，或不是 AES 密钥，按不可用处理：保存失败，不自动删除别名；用户可以用「清除密钥」删掉它再保存。
5. StrongBox 的具体异常类型要在设备上记录。先只捕获 `StrongBoxUnavailableException`；如果 Pixel 8 用 `ProviderException` 报告同一件事，实现时把捕获范围收窄到「只包住这次 StrongBox 尝试」再重试，不吞掉 TEE 的错误。
6. `AndroidKeystoreKeyProtector` 加测试可见的 `forceStrongBoxUnavailable: Boolean = false` 构造参数。为真时第一次生成不触碰 StrongBox，直接走 `StrongBoxUnavailableException` 分支并落到 TEE；生产不传，默认 `false`。仪器测试用这个开关覆盖 TEE 回退；如果实现做不到这个注入口，就把 TEE 分支标成「本机未验证」并写明失败条件，不把它算进已验证结果。

密钥是 Keystore 内的不可导出密钥，`SecretKey.getEncoded()` 应为 null。PR11 不做密钥轮换、迁移或导出；重新保存只换 IV 和密文，别名不变。

### 保存、读取与清除

```kotlin
enum class ApiKeyState { Saved, NotSaved }

data class EncryptedKey(val iv: ByteArray, val ciphertext: ByteArray)

interface KeyProtector {
    fun encrypt(plaintext: ByteArray): EncryptedKey?
    fun decrypt(encrypted: EncryptedKey): ByteArray?
    fun erase(): Boolean
}

class ApiKeyStore(
    private val filesDir: File,
    private val protector: KeyProtector,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    val state: StateFlow<ApiKeyState>
    suspend fun refresh()
    suspend fun save(key: String): Boolean
    suspend fun load(): ByteArray?
    suspend fun clear(): Boolean
}
```

`AndroidKeystoreKeyProtector(alias: String, aliasEraser: KeystoreAliasEraser = AndroidKeystoreAliasEraser(), forceStrongBoxUnavailable: Boolean = false)` 实现接口；生产用 `LocalData.KEYSTORE_ALIAS` 和默认 `false`，测试用测试别名和 `true` 覆盖 TEE 回退。`erase()` 直接调 PR3 的 `KeystoreAliasEraser`，别名本来不存在也算成功。

`state` 初值是 `NotSaved`。`refresh()` 只做一次文件存在判断：`File(filesDir, "${LocalData.SECRETS_DIR}/${LocalData.API_KEY_FILE}").isFile`，不打开、不解密、不查 Keystore、不发网络。文件存在就是 `Saved`，否则 `NotSaved`。这是 Key Decision 10 和架构「检查清单只看密文文件是否存在」的直接实现。私有 `refreshLocked()` 做同一件事但不取锁，供 `save` / `clear` 的持锁段调用；公开 `refresh()` 只在入口用 `withLock` 包住它。

`save(key)` 的顺序：

1. `key.trim()`；空串或 UTF-8 超过 4096 字节返回 false。
2. 明文转字节，调用 `protector.encrypt`；返回 null 就直接判失败并返回 false。明文数组在 `finally` 里清零。
3. 确保 `files/secrets` 目录存在。
4. 写 `api_key.bin.tmp`：版本、IV 长度、IV、密文。写入或关闭失败都删临时文件。
5. 原子替换 `api_key.bin`。替换失败时删临时文件，旧文件保持原样。
6. 在持锁段调用不取锁的 `refreshLocked()` 后返回 true。旧文件在失败路径上不动，所以原来保存的密钥仍可用。

`load()` 的顺序：

1. 文件不存在返回 null。
2. 文件长度超过 64 KiB 返回 null；读失败返回 null。
3. 解析版本、IV 长度、IV 和密文；任何一项不合法返回 null。
4. 调 `protector.decrypt`；别名不存在、密钥类型不对、标签校验失败、Keystore 异常都返回 null，不抛给调用方。
5. 返回明文字节。调用方拥有这份数组，用完自己清零；`ApiKeyStore` 不缓存明文。

`clear()` 的顺序：

1. 删除 `api_key.bin` 和残留的 `api_key.bin.tmp`。目标本来不存在算成功；存在但删不掉就记失败，并且不再删别名，避免留下「文件在、别名没了」的不可用状态。
2. 文件删除成功时才调 `protector.erase()`。别名本来不存在返回 true；删完还在或抛异常都返回 false。
3. 不管前面成功还是失败，都在 `finally` 里调用不取锁的 `refreshLocked()` 一次，再返回「文件删掉且别名删掉」的结果。文件已经删掉但别名删失败时，状态是 `NotSaved`，界面显示清除失败；残留别名不影响使用，`删除本机数据` 还会再删一次。

所有方法在 `ioDispatcher` 上执行，内部用一把 `Mutex` 串行化，主线程不做 Keystore 或文件 IO。公开 `refresh()` 只在入口取一次锁；`save` / `clear` 在持锁段调用不取锁的 `refreshLocked()`，因为 `kotlinx.coroutines.sync.Mutex` 不可重入。`CancellationException` 原样抛出；其他异常一律转成 false 或 null，不写异常 message，不调用 `printStackTrace`。

| 情况 | `save` | `load` | `clear` | 清单状态 |
| --- | --- | --- | --- | --- |
| 文件不存在 | 正常写入 | null | 删残留临时文件、删别名，返回 true | `NotSaved` |
| 文件在、别名不在 | 生成新别名并覆盖文件 | null，不生成别名 | 删文件和别名，返回 true | 清除前仍是 `Saved` |
| 文件头坏、版本不符 | 正常覆盖 | null | 删文件和别名 | 仍是 `Saved` |
| 密文被改、换了别名 | 正常覆盖 | null，标签校验失败 | 删文件和别名 | 仍是 `Saved` |
| 加密失败 | false，旧文件不动 | — | — | 不变 |
| 写临时文件或替换失败 | false，删临时文件，旧文件不动 | — | — | 不变 |
| 删文件失败 | — | — | false，不删别名 | 不变 |
| 删别名失败 | — | — | false，文件已删 | `NotSaved` |

`save` 和 `clear` 都不向界面抛异常；界面只根据 Boolean 和 `state` 显示结果。`load` 的 null 是「现在没有可用密钥」，PR12 / PR13 按未配置处理；PR11 不生产 `ApiKeyMissing`。

### 内存、日志与明文

- 不缓存明文。`load()` 每次从文件和 Keystore 解出一份新数组，调用方（PR12）在构造请求头之后清零；`ApiKeyStore` 不保存它。
- 保存时明文只存在于这次调用的局部变量里。转成字节后加密，字节数组在 `finally` 清零。`key.trim()` 产生的 String 由 JVM 管理，无法可靠清零；应用不把它存进字段、不写日志、不写文件，调用返回后不再引用。这是 Java 字符串的已知限制，不为此自造一套字符串池。
- 设置页的输入框用 `inputType="textPassword"`，加 `importantForAutofill="no"` 和 `saveEnabled="false"`，不显示明文，也不把输入内容写进 Activity 的实例状态。保存成功后立刻清空输入框；保存失败时保留输入，方便重试，但内容只在当前界面里。
- 不显示「查看密钥」按钮，不把已保存的密钥填回输入框，不用 Toast 或状态文字回显。
- 不写操作日志。`log` 的事件只有任务终态和未捕获异常，PR11 不新增事件，也不把密钥、密文、别名或 Keystore 异常 message 写进 `ops.jsonl`、logcat 或崩溃行。R10 的字段白名单、`allowBackup=false` 和 `dataExtractionRules` 继续覆盖这里。
- 不把密钥放进 `Intent`、`Bundle`、广播或剪贴板。粘贴由系统输入法和剪贴板持有，应用不读剪贴板，也不清空系统剪贴板。
- 密钥不出现在 URL 查询参数里；PR12 的请求头也不在 PR11 里实现。

### 检查清单

主界面在 PR8 的无障碍行之后加两行。值始终显示，说明文字只在设备可用时显示：

| 行 | 值 | 说明文字 | 说明显示条件 |
| --- | --- | --- | --- |
| `API 密钥` | `已保存` / `未保存` | 「还没有 API 密钥。已经在本机跑通的说法可以执行。需要模型的任务不可用。」 | 设备可用且 `ApiKeyState.NotSaved` |
| `已验证应用列表` | `%1$d 个可用目标` | 「已验证应用列表里没有可用目标。不能按名字打开应用。」 | 设备可用且数量为 0 |

- 两条说明逐字使用架构「首次使用检查」里的固定说法，不改写、不合并成「部分异常」。
- 设备不是 `Available` 时，root / SELinux 的说明已经说明助手不可用，密钥和应用的说明留空，避免出现「root 不可用」和「本地说法可用」并排的自相矛盾。检查中也不显示这两条说明。
- 密钥行只读 `ApiKeyStore.state`，不看 Keystore、不解密、不发网络。文件损坏但仍在时显示 `已保存`，这是「只看文件在不在」的直接结果；真正用到密钥的 PR12 / PR13 会从 `load()` 得到 null，按未配置处理。若 Owner 要求清单也能发现损坏文件，只能在刷新时做结构检查或解密，那是对 Key Decision 10 的修改，本 Plan 不做。
- 已验证应用行读 `VerifiedApps.packages.size`，这是编译进 APK 的常量，不是状态流。目标数量为 0 时值显示 `0 个可用目标`，说明使用上面的固定说法。
- `StatusText` 在 PR8 的 root、SELinux、无障碍字段之后增加 `apiKey`、`apiKeyDescription`、`verifiedApps`、`verifiedAppsArg`、`verifiedAppsDescription`。`statusTexts(status, a11y, key, verifiedAppCount, packageName)` 返回这些字段，`MainActivity` 只负责设值，不自己拼文案。
- `MainActivity` 用 `combine(deviceProbe.status, a11yConfirmationStore.state, apiKeyStore.state)` 合成一次映射；`VerifiedApps.packages.size` 直接作为参数传入。PR8 尚未合并时，实现顺序不允许先写这一版，不能把无障碍字段临时删掉再补。
- 云端入口本 PR 不画，也不新增入口代码。PR13 的 `cloudEntryBlocker` 是云端入口的唯一判定；PR11 只提供 `ApiKeyStore.state` / `ApiKeyState`，不判断无障碍、通知栏或入口条件。PR7 的任务页只有本地过程按钮和已验证说法，PR11 不添加不能用的占位按钮。

### 已验证应用行

- 数据源是 PR6 的 `exec/VerifiedApps.kt`：安装包内的只读包名清单，固定两个应用（时钟 `com.google.android.deskclock` 和 AutoDroid 自己）。PR11 不复制这份清单，不把包名写进字符串资源，也不在界面里加编辑入口。
- 界面只显示数量，不显示包名或应用名。包名不是给使用者的名字；要在界面上显示「时钟」这类名字，需要 PR6 的清单同时保存显示名，那是修改 PR6 的清单结构，不在 PR11 里做。设置页的「已验证应用」只读行显示同一个数量。
- 清单为空时按 R15 处理：助手仍可用，本地说法仍可执行，`launch_app` 没有目标，主界面显示固定说法。PR11 不用临时加包名的方式消除这个状态；PR6 合并前必须至少保留一个可用包，PR11 的验收会检查安装包里的清单是时钟和 AutoDroid 两个。
- 新增或删除一个应用，必须改 `VerifiedApps`、在这台手机上验证安装、启动和前台包、跑完 PR6 的设备测试，再发一版新 APK。清单没有运行时写入、没有界面编辑、没有扫描全部已安装应用，也没有 `QUERY_ALL_PACKAGES`。这条和命令目录的更新方式一致，也是 PR11 只读显示的原因。
- PR14 的五条任务只引用这份清单，不临时加包名。PR11 不改变 `launch_app` 的执行逻辑，也不把设置加进清单；打开设置走 PR7 的 `open_settings` 命令。

### 设置页

`SettingsActivity` 在「任务」和「数据」之间加一个「API 密钥」区，并在任务区加一行只读的已验证应用：

| 区域 | 控件 | 行为 |
| --- | --- | --- |
| API 密钥 | 输入框 `api_key_input` | 单行、`textPassword`、不自动填充、不保存实例状态；提示「输入 API 密钥」 |
| API 密钥 | 「保存密钥」按钮 | 读输入、去首尾空白；空串显示「密钥不能为空。」；否则调用 `save` |
| API 密钥 | 「清除密钥」按钮 | 先弹确认框「将删除本机保存的 API 密钥，且不能撤销。」；确认后调用 `clear` |
| API 密钥 | 状态文字 `api_key_status` | 初始显示 `已保存` 或 `未保存`；操作后显示结果；失败不显示成功 |
| 任务 | 已验证应用只读行 | 显示 `%1$d 个可用目标`，没有按钮 |

- 保存成功：清空输入框，状态「密钥已保存。」；`save` 内部已经刷新状态，界面读 `state` 即可。保存失败：保留输入，状态「保存未完成。」，不把界面上的输入当成已保存。清除成功：状态「密钥已清除。」；失败「清除未完成。」。清除按钮只在 `state == Saved` 时可用，避免对空状态弹确认框；直接调用 `clear()` 仍然是幂等的。
- 输入框在保存成功后立刻清空；旋转屏幕时按 `saveEnabled=false` 不恢复输入。页面重建后从 `state` 显示 `已保存` / `未保存`，不显示上一次的操作结果。
- 保存、清除、删除数据共用一个页面内的忙碌标志：一项进行中时三个按钮都禁用，避免保存和删除同时改密钥文件。停止当前任务不跟这个标志联动。
- `删除本机数据` 的确认文案已经包含 API 密钥，PR11 不改它；删除完成后调用 `apiKeyStore.refresh()`，再显示「本机数据已删除。」或「删除未完成。」。PR8 给同一段文案加无障碍确认结果时，两个 PR 的文案合并成一句，不各写一句。
- 新增文案：`label_api_key`（「API 密钥」，同时作区标题和清单行标签）、`hint_api_key`、`action_save_key`、`action_clear_key`、`confirm_clear_key`、`status_key_saved`、`status_key_save_failed`、`status_key_empty`、`status_key_cleared`、`status_key_clear_failed`、`label_verified_apps`（设置页的「已验证应用」）、`label_verified_app_list`（检查清单的「已验证应用列表」）、`status_saved`、`status_not_saved`、`status_apps_count`、`api_key_missing_message`、`verified_apps_missing_message`。后两条逐字使用架构的固定说法。
- 设置页不显示密钥、不提供导出、不提供「显示密钥」开关，也没有网络探测按钮。

### 启动与线程

`AutoDroidApp.onCreate` 在 PR3 的对象之后加：

1. `apiKeyStore = ApiKeyStore(filesDir, AndroidKeystoreKeyProtector(LocalData.KEYSTORE_ALIAS), Dispatchers.IO)`，字段是 `lateinit var`，和 `operationLog`、`localDataEraser` 同风格。
2. 安装未捕获异常处理器之后，`appScope.launch { apiKeyStore.refresh() }` 和 `prune()`、`deviceProbe.check()` 并发启动。`refresh()` 只做一次文件存在判断。
3. `MainActivity` 订阅三个状态流；`SettingsActivity` 用自己的界面作用域调用 `refresh`、`save`、`clear`。界面销毁时取消界面作用域；密钥操作不依赖界面生命周期，已经完成的写入仍留在文件里，重新进入设置页时按 `state` 显示。
4. 保存和清除内部用 `Mutex` 串行；同一时间只有一个密钥操作。Keystore 和文件 IO 都不在主线程；`state` 的写入是线程安全的。
5. 旋转或退到后台不改变密钥文件；设置页重建后重新读 `state`。进程被杀时保存可能没完成，目标文件要么是旧的、要么不存在，临时文件由下一次保存或清除处理。

### 边界

- 不实现模型客户端、DeepSeek 请求、云端循环、`RequestingModel` / `ExecutingTool` 的转移；不申请 `INTERNET` 权限。
- 不新增 `StopReason`，不生产 `ApiKeyMissing`，不改 `TaskEngine`。PR11 只提供 `ApiKeyStore.state` / `load()`；PR13 的 `CloudEntry` 和 `TaskEngine.start` 接密钥检查。PR7 的未命中路径仍按它自己的占位停止。
- 不添加云端入口、任务页按钮或设置页的「测试密钥」入口；PR11 的保存不验证密钥是否被 DeepSeek 接受。
- 不改 `VerifiedApps` 的内容和类型，不做运行时编辑、扫描或 `QUERY_ALL_PACKAGES`；不新增 `<queries>`。
- 不改 `VerifiedPhrases`、说法文件格式、构建号校验或命令目录。架构 PR11 条目里「说法文件不再存构建号」已经在 PR7 处理，本 PR 不重复。
- 不新增 Activity、service、receiver、provider、权限或运行时依赖；不改 `allowBackup` 云备份开关，检查 PR1 的 `dataExtractionRules` D2D 排除。
- 不把密钥写进日志、崩溃行、SharedPreferences、数据库、缓存目录或外部存储；不接入崩溃上报。
- 不改变 PR3 的删除范围：`LocalDataEraser` 仍只删 `logs`、`secrets`、`skills`（PR8 另加 `a11y`），`files/` 下的其他文件不动；只把 `secrets` 与别名的删除顺序改成先文件后别名。

## 关键实现

1. 改 `data/LocalData.kt`：加 `const val API_KEY_FILE = "api_key.bin"`，KDoc 说明它放在 `SECRETS_DIR` 下，写入和删除都用这个常量。
2. 确认 `app/src/main/AndroidManifest.xml` 已由 PR1 带 `android:dataExtractionRules="@xml/data_extraction_rules"`，`app/src/main/res/xml/data_extraction_rules.xml` 已存在且 `<cloud-backup>` 和 `<device-transfer>` 都排除 `root`、`file`、`database`、`sharedpref`、`external` 五个域的 `path="."`；本 PR 不重复添加，只按产物检查验收。
3. 新建 `data/KeyProtector.kt`：`data class EncryptedKey(val iv: ByteArray, val ciphertext: ByteArray)` 和 `interface KeyProtector`。三个方法都不向调用方抛异常；`erase()` 的注释写明别名本来不存在也算成功。
4. 新建 `data/AndroidKeystoreKeyProtector.kt`：
   - 构造参数 `alias: String`、`aliasEraser: KeystoreAliasEraser = AndroidKeystoreAliasEraser()`、`forceStrongBoxUnavailable: Boolean = false`（仅测试传 `true`，生产默认 `false`）；
   - `encrypt` 取或生成密钥，`Cipher.getInstance("AES/GCM/NoPadding")`，`init(ENCRYPT_MODE, key)`，读 `cipher.iv`，返回 IV 和 `doFinal` 的密文；
   - `decrypt` 只取已有密钥，`init(DECRYPT_MODE, key, GCMParameterSpec(128, iv))`，失败返回 null；
   - 私有 `getOrCreateKey` 按 StrongBox → TEE 两次生成，`getExistingKey` 不生成；`forceStrongBoxUnavailable` 为真时跳过第一次 StrongBox 尝试并走 TEE 分支；
   - `erase` 调 `aliasEraser.erase(alias)`；
   - StrongBox 那次生成只捕获 `StrongBoxUnavailableException`；其余 Keystore 异常按失败返回 null 或 false，不保留 message。设备若用 `ProviderException` 报告 StrongBox 不可用，按「风险与决策」里那条处理，不在这里吞掉所有 `ProviderException`。
5. 新建 `data/ApiKeyStore.kt`：
   - `ApiKeyState`、`ApiKeyStore`；
   - 私有常量 `VERSION = 0x01`、`MAX_KEY_BYTES = 4096`、`MAX_FILE_BYTES = 64 * 1024`；
   - `secretFile`、`tempFile` 由 `filesDir` 加 `LocalData` 常量拼出；
   - `refresh`、`save`、`load`、`clear` 按上面的顺序实现，全部 `withContext(ioDispatcher)`，用 `Mutex`；公开 `refresh` 只在入口取锁，`save` / `clear` 的持锁段调用不取锁的 `refreshLocked()`；
   - `save` 的明文数组在 `finally` 清零；`load` 不缓存；
   - 文件头解析写成私有纯函数，便于 JVM 测试覆盖版本、IV 长度和截断。
6. 改 `data/LocalDataEraser.kt`：`eraseAll()` 先删 `files/secrets`，成功后再删 Keystore 别名；文件删除失败时不删别名。删除范围仍是 `logs`、`secrets`、`skills`（PR8 另加 `a11y`）。
7. 改 `AutoDroidApp.kt`：加 `lateinit var apiKeyStore`，在 `onCreate` 建对象，`appScope.launch { apiKeyStore.refresh() }`；字段 `private set`。
8. 改 `ui/StatusTexts.kt`：`StatusText` 加 `apiKey`、`apiKeyDescription`、`verifiedApps`、`verifiedAppsArg`、`verifiedAppsDescription`；`statusTexts` 加 `key: ApiKeyState` 和 `verifiedAppCount: Int` 参数；说明文字按「设备可用」规则填。
9. 改 `ui/MainActivity.kt`、`res/layout/activity_main.xml`、`res/values/strings.xml`：加两行、两条说明和值；`combine` 三个状态流；行标签和值用新字符串；固定说法逐字复制。
10. 改 `ui/SettingsActivity.kt`、`res/layout/activity_settings.xml`、`res/values/strings.xml`：加密钥区、输入框、保存 / 清除按钮、状态文字和只读的已验证应用行；`onResume` 刷新状态；保存 / 清除 / 删除共用一个忙碌标志；删除后刷新密钥状态。
11. 加 JVM 测试：
   - `data/ApiKeyStoreTest.kt`：保存 / 读取 / 覆盖 / 清除、幂等、缺文件、坏版本、截断、错密钥、加密失败、写失败、空串和超长、文件里没有明文、状态只按文件存在；加一条「`save` / `clear` 在超时内返回，持锁段不调用公开 `refresh()`」；
   - `data/LocalDataEraserTest.kt`：改用 `LocalData.API_KEY_FILE`，加一条「保存后的密钥文件随 `secrets` 目录删除」，再加一条「先删 `secrets` 再删别名；`secrets` 删除失败时 `erase` 调用 0 次」；
   - `ui/StatusTextsTest.kt`：密钥已保存 / 未保存、应用数量 0 / 2、设备可用 / 不可用、检查中，断言资源 id 和参数。
12. 加仪器测试：
    - `data/AndroidKeystoreKeyProtectorTest.kt`：测试别名的 AES-256-GCM 往返、`KeyInfo`（AES / GCM / 无填充 / 不要求认证）、`getEncoded()` 为 null、`KeyInfo.securityLevel`、`erase` 幂等；加一条 `forceStrongBoxUnavailable = true` 的 TEE 回退用例，断言第二次生成不带 StrongBox 标志并成功；
    - `data/ApiKeyStoreDeviceTest.kt`：真实 Keystore 加临时目录的保存 / 读取 / 清除；文件字节不含明文；坏密文、缺别名、错别名各返回 null 且不崩溃；缺别名用例删除测试别名后调用 `save("new-key")`，断言生成新别名、`load()` 返回新密钥、旧密文被替换；
    - `data/ApiKeyDeletionDeviceTest.kt`：用 `TemporaryFolder` 或 `cacheDir` 下的临时根目录、临时 `OperationLog`、`AndroidKeystoreAliasEraser()` 和 `TEST_ALIAS` 构造自己的 `LocalDataEraser`；测试别名保存后调用它的 `eraseAll()`，文件、目录和别名都消失，`other.txt` 也放在临时根目录；不使用 `AutoDroidApp.localDataEraser` 或生产 `filesDir`；
    - `ui/SettingsKeyUiTest.kt`：用现有 `androidx.test.ext:junit` 的 `ActivityScenarioRule` 启动设置页，空输入显示「密钥不能为空。」，输入测试值保存后状态为「密钥已保存。」、输入框为空、文件存在，再启动主界面断言密钥行是「已保存」；先 `refresh()`，再把 `Assume` 放在 `try/finally` 之前；只有 `Assume` 通过才进入 `finally` 调 `clear()` 的块；不新增测试依赖。
13. 构建、跑 JVM 测试和仪器测试，按「核心验证」逐条检查；设备测试结束后重装应用、按当时 uid 在 Magisk 重新授权，再做界面和 PR3 回归。

文件结构：

```text
app/src/main/java/com/autodroid/assistant/
├── AutoDroidApp.kt                 （修改）
├── data/
│   ├── ApiKeyStore.kt
│   ├── AndroidKeystoreKeyProtector.kt
│   ├── KeyProtector.kt
│   ├── KeystoreAliasEraser.kt      （不改）
│   ├── LocalData.kt                （修改：API_KEY_FILE）
│   └── LocalDataEraser.kt          （修改：先删 secrets 再删别名）
└── ui/
    ├── MainActivity.kt             （修改：两行）
    ├── SettingsActivity.kt         （修改：密钥区）
    └── StatusTexts.kt              （修改：密钥和应用字段）
```

测试文件：

```text
app/src/test/java/com/autodroid/assistant/
├── data/ApiKeyStoreTest.kt
├── data/LocalDataEraserTest.kt     （修改）
└── ui/StatusTextsTest.kt           （修改）

app/src/androidTest/java/com/autodroid/assistant/
├── data/AndroidKeystoreKeyProtectorTest.kt
├── data/ApiKeyStoreDeviceTest.kt
├── data/ApiKeyDeletionDeviceTest.kt
└── ui/SettingsKeyUiTest.kt
```

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`。
- PR3 已合并；PR6、PR7、PR8 已按各自 Plan 实现并合并，`VerifiedApps.packages` 有两个包，`SettingsActivity` 和 `StatusText` 的无障碍字段在位。
- Magisk 已给 `com.autodroid.assistant` 授权；`connectedDebugAndroidTest` 结束后应用会被卸载，重装后按当时 uid 重新授权。
- JDK 17、SDK Platform 37.0、Gradle wrapper 9.3.1、AGP 9.1.1；debug APK，`run-as` 可读应用私有目录。
- 设备没有已保存的真实密钥。仪器界面测试用 `Assume` 跳过已有密钥的状态，不清除使用者的真实密钥；`ApiKeyDeletionDeviceTest` 不依赖这个前提，它用临时根目录、临时 `OperationLog` 和测试别名构造自己的删除器。

### JVM 测试

| 测试 | 覆盖 | 预期 |
| --- | --- | --- |
| `ApiKeyStoreTest` 保存与读取 | 假 `KeyProtector`（JCE AES-GCM，内存密钥）加临时目录 | `save` 返回 true；文件存在；`load` 逐字节等于原密钥；`state` 为 `Saved`；没有 `.tmp` 残留 |
| `ApiKeyStoreTest` 覆盖 | 连续保存两个不同密钥 | 第二次覆盖后 `load` 返回第二个；文件只有一个；旧密文不出现 |
| `ApiKeyStoreTest` 清除与幂等 | 保存后 `clear`；再 `clear`；文件本来不存在时 `clear` | 第一次删除文件和别名并返回 true；第二次返回 true；`state` 为 `NotSaved`；假 protector 的 `erase` 被调用 |
| `ApiKeyStoreTest` 清除失败 | 把 `api_key.bin` 做成非空目录；再让假 protector 的 `erase` 返回 false | 删文件失败时返回 false 且不调用 `erase`；别名删除失败时返回 false，文件已删、状态为 `NotSaved` |
| `ApiKeyStoreTest` 缺文件 | 空目录 `load`、`refresh` | `load` 为 null；`state` 为 `NotSaved`；不创建目录或文件 |
| `ApiKeyStoreTest` 坏文件 | 版本改成 2、IV 长度 0、长度不足、随机字节、超过 64 KiB | `load` 全部为 null，不抛异常；`state` 仍按文件存在返回 `Saved`（记录这是清单口径） |
| `ApiKeyStoreTest` 错密钥 | 用密钥 A 的假 protector 保存，用密钥 B 的 store 读取 | `load` 为 null；不崩溃；文件不被改写 |
| `ApiKeyStoreTest` 失败路径 | 假 protector 加密返回 null；目录不可写；临时文件替换失败 | `save` 返回 false；旧文件内容不变；`.tmp` 被删；`state` 不变 |
| `ApiKeyStoreTest` 输入校验 | `""`、`"   "`、4097 字节、带首尾空白的正常密钥 | 空串和超长返回 false；正常密钥去空白后写入，`load` 返回去空白后的字节 |
| `ApiKeyStoreTest` 文件格式 | 检查保存后的文件 | 第 0 字节为 1；第 1 字节是 IV 长度；总长等于 2 + IV 长度 + 明文长度 + 16；文件字节里找不到明文字节 |
| `ApiKeyStoreTest` Mutex 重入 | `save` / `clear` 的持锁段调用不取锁的 `refreshLocked()` | `save` / `clear` 在超时内返回，不自锁；`state` 正确更新 |
| `LocalDataEraserTest` 常量 | 用 `LocalData.SECRETS_DIR` / `API_KEY_FILE` 写密钥文件后再删除 | `secrets` 目录不存在；别名传给假 eraser；无关文件保留 |
| `LocalDataEraserTest` 删除顺序 | 临时目录里的 `secrets` 删除失败，再让删除成功；假 eraser 记录调用 | 删除失败时 `erase` 调用 0 次、`secrets` 仍在；删除成功时先删 `secrets` 再调用 `erase` |
| `StatusTextsTest` 密钥行 | `Saved` / `NotSaved` × `Available` / `NoRoot` / `Checking` | 值分别是 `status_saved` / `status_not_saved`；只有 `Available` + `NotSaved` 时说明是 `api_key_missing_message`；其余说明为 null |
| `StatusTextsTest` 应用行 | 数量 0、1、3 × 设备状态 | 值是 `status_apps_count`，参数等于数量；只有 `Available` + 0 时说明是 `verified_apps_missing_message`；其他说明为 null |

### 仪器测试

| 测试 | 覆盖 | 预期 |
| --- | --- | --- |
| `AndroidKeystoreKeyProtectorTest` 往返 | 测试别名 `autodroid_api_key_test`，不碰生产别名 | 同一明文加密再解密逐字节相等；两次加密的 IV 不同；`erase` 后别名不存在，再 `erase` 返回 true |
| `AndroidKeystoreKeyProtectorTest` 密钥属性 | 生成后读 `KeyStore.getKey` 和 `KeyFactory` 的 `KeyInfo` | 算法 AES；`blockModes` 含 GCM；`encryptionPaddings` 含 NONE；`isUserAuthenticationRequired` 为 false；`userAuthenticationValidityDurationSeconds` 为 -1；`getEncoded()` 为 null；`securityLevel` 是 `STRONGBOX` 或 `TRUSTED_ENVIRONMENT`，记录实际值 |
| `AndroidKeystoreKeyProtectorTest` TEE 回退 | 构造时 `forceStrongBoxUnavailable = true` | 第一次生成走 StrongBox 失败分支，第二次生成不带 `setIsStrongBoxBacked` 并成功；`securityLevel` 是 `TRUSTED_ENVIRONMENT`；生产默认路径不变 |
| `ApiKeyStoreDeviceTest` 真实往返 | 临时根目录 + 测试别名 | `save` 后文件存在，字节里没有明文；`load` 等于原密钥；`clear` 后文件和别名都不存在，重复 `clear` 为 true |
| `ApiKeyStoreDeviceTest` 坏密文 | 用 `run-as` 或测试代码把文件改成随机字节；再保存一个新密钥 | 第一次 `load` 为 null，不崩溃；第二次 `save` 成功，`load` 返回新密钥 |
| `ApiKeyStoreDeviceTest` 缺别名和错别名 | 保存后删测试别名；用另一个测试别名的 store 读同一个文件；再对缺别名文件 `save("new-key")` | 两种读取都返回 null；解密没有生成新别名（`containsAlias` 仍为假）；重新 `save` 生成新别名、`load()` 返回新密钥、旧密文被替换 |
| `ApiKeyDeletionDeviceTest` 删除整合 | `TemporaryFolder` / `cacheDir` 的临时根目录、临时 `OperationLog`、`AndroidKeystoreAliasEraser()`、`TEST_ALIAS` 构造自己的 `LocalDataEraser`；测试别名保存后调用 `eraseAll()`，`other.txt` 放临时根目录 | `files/secrets` 不存在；测试别名不存在；`other.txt` 保留；日志目录删除；不使用 `AutoDroidApp.localDataEraser` 或生产 `filesDir` |
| `SettingsKeyUiTest` 保存流程 | `ActivityScenarioRule` 启动设置页；空输入；输入 `sk-test-not-a-real-key` 后保存 | 空输入显示「密钥不能为空。」；保存后状态「密钥已保存。」，输入框为空，`files/secrets/api_key.bin` 存在；主界面密钥行是「已保存」；`Assume` 在 `try/finally` 之前，只有未保存密钥时才进入 `finally` 清除测试密钥 |

`SettingsKeyUiTest` 先 `refresh()`，再用 `Assume.assumeTrue(apiKeyStore.state.value == NotSaved)` 跳过已有真实密钥的设备，不覆盖使用者的密钥；`Assume` 必须放在 `try/finally` 之前，跳过路径不能执行 `clear()`。测试保存的值是明显的假值，不发任何网络请求。

### 设备检查

| 检查 | 操作 | 预期 |
| --- | --- | --- |
| 构建与单元测试 | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` | `BUILD SUCCESSFUL`；JVM 测试全部通过；只出现已有的 D8 API 37 警告 |
| 依赖 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | 仍只有 libsu、协程及其传递依赖；没有 `androidx.security:security-crypto`、AppCompat、Compose |
| 清单 | `apkanalyzer manifest print`、`aapt2 dump permissions` | 仍然没有权限、service、receiver、provider；没有新增 Activity；`allowBackup=false`；`dataExtractionRules="@xml/data_extraction_rules"`；没有 `INTERNET` |
| D2D 规则 | `aapt2 dump xmltree --file res/xml/data_extraction_rules.xml app/build/outputs/apk/debug/app-debug.apk` | `<cloud-backup>` 和 `<device-transfer>` 都排除 `root`、`file`、`database`、`sharedpref`、`external` 五个域的 `path="."` |
| 首次打开 | 重装并授权后打开应用 | 检查清单显示 `API 密钥 未保存` 和架构的固定说法；`已验证应用` 显示两个可用目标；root / SELinux / 无障碍行不回归 |
| 保存 | 设置 → API 密钥 → 输入假密钥 → 保存密钥 | 状态「密钥已保存。」；输入框清空；`files/secrets/api_key.bin` 存在；主界面密钥行变成 `已保存`，说明消失；没有网络请求 |
| 文件内容 | `adb shell run-as com.autodroid.assistant ls -l files/secrets`、`cat files/secrets/api_key.bin` 拉到本机后用 `strings` / `grep -a` 找假密钥 | 只有 `api_key.bin`，没有 `.tmp`；文件是二进制，找不到假密钥的 ASCII；文件大小等于 2 + IV 长度 + 明文长度 + 16 |
| 明文不进日志 | 保存前后各看一次 `files/logs/ops.jsonl`，并在 logcat 里搜假密钥 | `ops.jsonl` 没有新增密钥相关行；logcat 找不到假密钥或异常 message |
| 进程重启 | `am force-stop` 后重新打开 | 密钥行仍是 `已保存`；设置页状态是 `已保存`；输入框为空 |
| 旋转 | 保存后在设置页旋转 | 输入框为空；状态从文件显示 `已保存`；密钥文件不变 |
| 清除 | 设置 → 清除密钥 → 确认；再直接调用一次 `clear()`（按钮已禁用，幂等由仪器测试覆盖） | 第一次状态「密钥已清除。」，文件不存在，主界面回到 `未保存` 并显示固定说法；第二次 `clear()` 返回 true，不崩溃 |
| 清空后保存 | 清除后重新保存另一个假密钥 | 成功覆盖，`load` 返回新值；旧密文不残留 |
| 文件损坏 | 保存后用 `run-as` 把 `api_key.bin` 改成随机字节；打开应用；再保存 | 应用不崩溃；清单仍显示 `已保存`（Key Decision 10 只看文件存在），仪器测试的 `load` 返回 null；重新保存后恢复正常。这条结果记进执行记录，不改清单口径 |
| 删除本机数据 | 保存密钥、保留日志和说法文件；设置 → 删除本机数据 → 确认 | 状态「本机数据已删除。」；`files/secrets`、`files/logs`、`files/skills` 不存在；根目录无关文件保留；主界面密钥行 `未保存`。删除器先删 `secrets` 再删别名；失败路径由 `LocalDataEraserTest` 覆盖，别名的删除由 `ApiKeyDeletionDeviceTest` 用测试别名覆盖 |
| StrongBox / TEE | `AndroidKeystoreKeyProtectorTest` 读 `KeyInfo.securityLevel`，并跑 `forceStrongBoxUnavailable = true` 用例 | 记录实际值；Pixel 8 上优先 `STRONGBOX`；强制用例确认第二次生成不带 StrongBox 标志、落到 `TRUSTED_ENVIRONMENT`；两种都不改变文件格式和行为。注入口实现不了时，TEE 分支标「本机未验证」并写失败条件 |
| 不弹生物识别 | 读 `KeyInfo.isUserAuthenticationRequired`；保存后在锁屏状态下跑一次 `load`（仪器测试能跑就记录，不能跑就记录限制） | 属性为 false；`load` 不出现生物识别、PIN 或设备凭证提示；锁屏被安全策略拒绝时不影响密钥本身 |
| 无网络 | `aapt2 dump permissions`；在生产代码里搜 `DeepSeek`、`http`、`INTERNET` | 没有 `INTERNET` 权限；生产代码没有 URL、HTTP 客户端或 DeepSeek 字符串 |
| 已验证应用 | 读 `VerifiedApps.packages`；检查主界面和设置页 | 两个包；界面只显示数量；没有添加包名的按钮或输入框；清单为空的分支由 `StatusTextsTest` 覆盖 |
| 云端入口 | 打开任务页和设置页 | 没有云端按钮、没有「测试密钥」；密钥已保存也不会出现新入口 |
| 回归 | 主界面、日志页、设置页的查看 / 清空 / 停止 / 删除 | PR2 的 root / SELinux、PR3 的日志和删除、PR7 的任务入口、PR8 的无障碍行都正常；删除数据仍只删固定目录 |

### 命令

```bash
# 构建、JVM 测试、依赖和清单
./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath
aapt2 dump xmltree --file res/xml/data_extraction_rules.xml app/build/outputs/apk/debug/app-debug.apk

# 设备测试会卸载应用；跑完重装并按当时 uid 在 Magisk 重新授权
adb -s <pixel-serial> install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:connectedDebugAndroidTest

# 密钥文件与明文检查
adb -s <pixel-serial> shell run-as com.autodroid.assistant ls -l files/secrets
adb -s <pixel-serial> shell run-as com.autodroid.assistant cat files/secrets/api_key.bin > /tmp/api_key.bin
strings /tmp/api_key.bin
grep -a "sk-test-not-a-real-key" /tmp/api_key.bin

# 进程和日志
adb -s <pixel-serial> shell am force-stop com.autodroid.assistant
adb -s <pixel-serial> shell am start -W -n com.autodroid.assistant/.ui.MainActivity
adb -s <pixel-serial> shell run-as com.autodroid.assistant cat files/logs/ops.jsonl
adb -s <pixel-serial> logcat -d | grep "sk-test-not-a-real-key"
```

### 失败判定

构建或 JVM 测试失败、运行时多出依赖或权限、清单出现新增组件、清单缺 `dataExtractionRules` 或 D2D 规则没有排除五个域、密钥文件里能找到明文、保存成功但文件不存在、清除成功但文件或别名仍在、清除失败却显示成功、缺文件或坏密文导致崩溃、`load` 在缺别名或错别名时生成新密钥、清单在密钥操作时发网络请求或解密、密钥写进日志 / logcat / 界面、保存后回显密钥、`setUserAuthenticationRequired` 为真、调用 `setUnlockedDeviceRequired`、引入 `security-crypto`、`VerifiedApps` 被运行时改写或界面出现包名编辑入口、删除数据漏掉密钥文件或别名、删除测试使用生产 `filesDir` 或 `AutoDroidApp.localDataEraser`、云端入口在 PR13 之前出现、PR3 / PR7 / PR8 功能回归，任一条出现，PR11 都不算完成。

## 风险与决策

- **清单只看文件在不在，发现了损坏文件也不改口径。** 这是 Key Decision 10 和架构「检查清单只看密文文件是否存在」的直接要求。文件头坏、密文被改、别名丢失时清单仍可能显示 `已保存`，真正使用密钥的 `load()` 返回 null，PR12 / PR13 按未配置处理。若 Owner 希望清单也发现损坏，只能在 `refresh()` 里做结构检查或解密，那会改变已确认的决策，本 Plan 不擅自加。
- **StrongBox 的异常类型还没有在本机核对。** 先按 Android 文档捕获 `StrongBoxUnavailableException` 并回退 TEE；Pixel 8 如果抛 `ProviderException` 或别的类型，设备测试记录异常类名，再把捕获范围限制在 StrongBox 那次尝试内重试。不能为了兜底吞掉所有 `ProviderException`，否则 TEE 的真实错误也会被当成「没有 StrongBox」。TEE 回退本身由 `forceStrongBoxUnavailable` 的仪器测试覆盖，不依赖 Pixel 8 是否真的有 StrongBox；如果注入口实现不了，这条分支按「本机未验证」记录，并写清失败条件。
- **加密 IV 由 Keystore 生成，不自己传。** Android Keystore 默认要求随机化加密，调用方自带的 IV 会被拒绝；本 Plan 用 `Cipher.iv` 并把它写进文件。IV 长度也写进文件，避免假设所有设备都是 12 字节。
- **不用 AAD。** 一个别名对应一个文件，GCM 标签已经能在换密钥或改密文时失败，版本字节已经能挡住格式变化；再加固定 AAD 只会多一个要同步的常量。若以后出现第二个密钥文件，再在格式版本 2 里加 AAD。
- **备份边界是 `allowBackup` 加 `dataExtractionRules`。** `allowBackup=false` 只关闭云备份；Android 12+ 的 D2D 由 `<device-transfer>` 控制。PR1 固定云备份开关并补清单属性和 `res/xml/data_extraction_rules.xml`，PR11 只检查，`<cloud-backup>` 与 `<device-transfer>` 都排除五个域的 `path="."`。删除本机数据只删应用私有文件，不依赖备份开关。
- **清除先删文件、再删别名，`删除本机数据` 使用同一顺序。** `ApiKeyStore.clear()` 与 `LocalDataEraser.eraseAll()` 都先删 `files/secrets`，成功后才删别名；文件删除失败时不删别名，避免留下「文件在、别名没了」的不可用状态。文件删掉后别名删失败只会留下无害的孤儿别名，`删除本机数据` 会再清一次。`LocalData` 的常量仍是唯一来源。
- **Java 字符串不能可靠清零。** 输入框的内容转成 String 后交给 `save`，字节数组会清零，String 由 GC 管理。应用不把它存进字段、不写日志 / 文件 / 界面，调用结束就不再引用。这是 JVM 的限制，不为此自造字符数组池或加密字符串类型。
- **保存不确认覆盖，清除要确认。** 保存是使用者的明确动作，旧密钥被原子替换；清除会删掉唯一一份密钥，用和清空日志、删除数据一致的确认框。保存失败时旧密钥仍在，界面显示「保存未完成。」，不假装成功。
- **已验证应用只显示数量，不显示应用名。** PR6 的 `VerifiedApps` 只有包名；显示「时钟」这类名字需要 PR6 同时保存显示名，属于修改 PR6 的清单结构。数量已经能回答「有没有可用目标」，空列表的固定说法按架构显示。若 Owner 要求显示名字，在 PR6 的清单里加 `displayName`，PR11 只渲染，不在界面里硬编码名字。
- **R15 由 PR6 兜底，PR11 只显示。** 清单为空时助手仍可用，`launch_app` 没有目标，主界面显示固定说法。PR11 不用临时加包名的方式消除这个状态；PR6 合并前必须至少保留一个可用包，PR11 的验收检查安装包里的清单是时钟和 AutoDroid 两个。
- **新增应用必须发新 APK。** 清单是安装包内的只读表，没有运行时写入、界面编辑、扫描全部应用或 `QUERY_ALL_PACKAGES`。改清单、在本机验证安装 / 启动 / 前台包、跑设备测试、发版，和命令目录的更新方式一致。
- **PR11 不生产 `ApiKeyMissing`，也不改任务引擎。** PR7 的未命中路径仍是它自己的占位；PR11 只提供 `ApiKeyStore.state` / `load()`。PR7 的 Plan 已同步为「PR11 提供状态，PR13 接入」；PR13 的 `CloudEntry` 接任务页入口、无障碍/通知栏条件（通知栏条件含 `POST_NOTIFICATIONS`）和 `ApiKeyMissing`。
- **`ApiKeyStore` 放在 `data`。** 它持有本机密钥文件和 Keystore 别名，不持有任务状态；`probe` 仍只做 root、SELinux、构建号和无障碍确认。不新建 `security` 包，避免模块表之外多一个包边界。
- **测试别名和生产别名分开。** `AndroidKeystoreKeyProtectorTest`、`ApiKeyStoreDeviceTest` 和 `ApiKeyDeletionDeviceTest` 用 `autodroid_api_key_test`，不碰 `autodroid_api_key`。`ApiKeyDeletionDeviceTest` 用临时根目录、临时 `OperationLog` 和自己的 `LocalDataEraser`，不使用 `AutoDroidApp.localDataEraser` 或生产 `filesDir`。`SettingsKeyUiTest` 为了走真实设置页使用生产别名，`Assume` 放在 `try/finally` 之前，只有未保存密钥时才进入 `finally` 清除测试值。`connectedDebugAndroidTest` 结束会卸载应用，测试密钥和别名一起消失。
- **设备测试会卸载应用。** 重装后 uid 可能变化，按当时 uid 在 Magisk 超级用户页重新授权，再做界面和 PR3 回归。
- **`files/secrets` 目录和别名是跨 PR 契约。** PR11 必须用 `LocalData.SECRETS_DIR`、`LocalData.API_KEY_FILE`、`LocalData.KEYSTORE_ALIAS`；任何一处换名，`删除本机数据` 都会漏掉密钥。PR11 调整 `LocalDataEraser` 的删除顺序，不改变它删除的目录集合，并加测试确认它覆盖新文件。
- **文件大小上限是防御值，不是密钥格式。** 4096 字节足够任何 DeepSeek 密钥，64 KiB 文件上限防止损坏文件被整份读进内存；两者都不校验密钥前缀，供应商换格式不需要改这里。
- **清单说明只在设备可用时显示。** root 或 SELinux 不可用时，助手整体不可用，密钥和应用的固定说法会显得自相矛盾；值仍显示，说明留空，和 PR8 的无障碍行同一规则。

## 执行记录

执行日期：2026-12-03。执行环境：Pixel 8（shiba，`38291FDJH00BSK`），系统 `CP3A.261005.005`，Android 17 / SDK 37，SELinux `Enforcing`；JDK 17、Gradle wrapper 9.3.1、AGP 9.1.1。起始 HEAD `6b9fbc8`（PR10 已推送）；PR4–PR8、PR10 已合并，PR9 延后。最终重装 uid 为 10391，Magisk `policies` 中 `policy=2`。

### 实现

- `data`：新增 `KeyProtector` / `EncryptedKey`、`AndroidKeystoreKeyProtector`、`ApiKeyStore`；`LocalData` 增加 `API_KEY_FILE`；`LocalDataEraser` 改为先删 `files/secrets` 再删 Keystore 别名，文件删不掉时不删别名。
- `AndroidKeystoreKeyProtector`：AES-256-GCM、256 位、128 位标签、`setUserAuthenticationRequired(false)`、不调用 `setUnlockedDeviceRequired`；别名存在就复用，解密只取已有别名；第一次生成用 StrongBox，失败只在这段尝试里回退 TEE。
- `ApiKeyStore`：文件格式为版本、IV 长度、IV、GCM 密文；明文去首尾空白，1–4096 字节；文件上限 64 KiB；先写同目录 `.tmp` 再 `ATOMIC_MOVE` 替换，不支持时退回 `REPLACE_EXISTING`；一把 `Mutex` 串行化，公开 `refresh()` 取锁、内部 `refreshLocked()` 不取锁；状态只看密文文件是否存在。
- 进程：`AutoDroidApp` 建 `apiKeyStore`，启动时异步 `refresh()`。
- 界面：主界面在无障碍行后加「API 密钥」「已验证应用列表」两行和说明；`StatusText` 加密钥和已验证应用字段；设置页在任务与数据之间加密钥输入、保存、清除、状态文字，并在任务区加只读的已验证应用数量；`strings.xml` 集中全部新文案。
- 测试：新增 JVM `ApiKeyStoreTest` 15 条，扩充 `LocalDataEraserTest` 3 条、`StatusTextsTest` 1 条；新增仪器测试 `AndroidKeystoreKeyProtectorTest` 3 条、`ApiKeyStoreDeviceTest` 4 条、`ApiKeyDeletionDeviceTest` 1 条、`SettingsKeyUiTest` 1 条。
- 未改 `AndroidManifest.xml`、`data_extraction_rules.xml`、`VerifiedApps`、`TaskEngine`、依赖和权限。

### 验证结果

| 检查 | 实际命令 | 实际结果 |
| --- | --- | --- |
| 构建与 JVM | `./gradlew :app:clean :app:assembleDebug :app:testDebugUnitTest` | `BUILD SUCCESSFUL`；JVM 335 条全部通过；只出现已有的 D8 API 37 警告（compileSdk 37 不支持） |
| 新增 JVM 测试 | 解析 `app/build/test-results/testDebugUnitTest` | `ApiKeyStoreTest` 15 条、`LocalDataEraserTest` 7 条、`StatusTextsTest` 7 条，0 失败 0 跳过 |
| 运行时依赖 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | 仍只有 kotlin-stdlib、libsu 6.0.0、coroutines-android 1.8.0 及传递依赖；没有 `security-crypto`、AppCompat、Compose |
| 清单 | `apkanalyzer manifest print`、`aapt2 dump permissions`、`aapt2 dump badging` | 仍是原来的 5 个 Activity 和 1 个无障碍 service；无权限、receiver、provider；无 `INTERNET`；`allowBackup=false`；`dataExtractionRules` 指向 `res/xml/data_extraction_rules.xml`；min/target 37 |
| D2D 规则 | `aapt2 dump xmltree --file res/xml/data_extraction_rules.xml app/build/outputs/apk/debug/app-debug.apk` | `<cloud-backup>` 与 `<device-transfer>` 都排除 `root`、`file`、`database`、`sharedpref`、`external` 五个域的 `path="."` |
| Keystore 仪器测试 | `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=...AndroidKeystoreKeyProtectorTest` | 3/3 通过；`KeyInfo.securityLevel` 为 2（`STRONGBOX`），`forceStrongBoxUnavailable=true` 时为 1（`TRUSTED_ENVIRONMENT`）；`getEncoded()` 为 null，算法 AES、GCM、无填充、`isUserAuthenticationRequired=false` |
| 保存读取清除仪器测试 | 同上，`ApiKeyStoreDeviceTest`、`ApiKeyDeletionDeviceTest`、`SettingsKeyUiTest` | 6/6 通过：真实 Keystore 往返、密文不含明文、坏密文返回 null、缺别名不生成、重新保存恢复、临时目录删除器同时删文件和测试别名、设置页保存流程不跳过 |
| 全套仪器测试 | `./gradlew :app:connectedDebugAndroidTest` | 43 条中 42 条通过。唯一失败是 `SafetyGateDeviceTest` 要求设备处于锁屏；首轮设备已解锁且重装后未重新授权。锁屏并在 Magisk 按新 uid 授权后单跑该测试 1/1 通过，属环境前提，不是 PR11 回归 |
| 首次打开 | 重装、按 uid 10391 授权后打开 | root「可用」、SELinux「Enforcing」、无障碍「未确认」；密钥「未保存」并显示固定说法；已验证应用「2 个可用目标」 |
| 保存 | 设置页输入临时假密钥并保存 | 状态「密钥已保存。」；输入框清空；`files/secrets/api_key.bin` 47 字节；主界面「已保存」且说明消失；无网络请求 |
| 文件格式与明文 | `run-as cat files/secrets/api_key.bin` 到本机后 `xxd`、`strings`、`grep -a` | 首字节 `01`，第二字节 `0c`；总长等于 2 + 12 + 明文长度 + 16；`strings` / `grep -a` 均找不到临时假密钥 |
| 日志与 logcat | `run-as cat files/logs/ops.jsonl`；`logcat --pid=<app pid>` | 保存没有生成 `ops.jsonl`；应用进程 logcat 对假密钥 0 命中。全局 logcat 的唯一命中是 adbd 记录手工 `input text` 命令本身，不是应用输出 |
| 进程重启 | `am force-stop` 后重新打开 | 主界面密钥行仍「已保存」；设置页状态「已保存」、输入框为空、清除按钮可用 |
| 旋转 | 设置页切到横屏再恢复 | 输入框为空、状态「已保存」；密钥文件大小不变 |
| 清除 | 设置页「清除密钥」并确认；`grep -a` Keystore 数据库 | 状态「密钥已清除。」；`api_key.bin` 不存在；生产别名 `autodroid_api_key` 不在 Keystore 数据库；主界面回到「未保存」并显示固定说法；仪器测试覆盖第二次 `clear()` 返回 true |
| 文件损坏 | `run-as` 把密钥文件改成无效内容后打开应用，再保存 | 应用不崩溃；清单仍显示「已保存」（Key Decision 10 只看文件存在）；重新保存后文件恢复为 49 字节，主界面恢复「已保存」 |
| 删除本机数据 | 保存密钥、放回日志 / 说法 / 无障碍文件和无关文件，设置页删除 | 状态「本机数据已删除。」；`files/secrets`、`files/logs`、`files/skills`、`files/a11y` 均不存在；`files/other.txt` 保留；生产别名从 Keystore 数据库消失；主界面密钥行「未保存」 |
| 无生物识别 | 读 `KeyInfo`；仪器测试中直接加密解密 | `isUserAuthenticationRequired=false`，`userAuthenticationValidityDurationSeconds=0`；全程没有 PIN、生物识别或设备凭证提示 |
| 已验证应用 | 读 `VerifiedApps.packages`；主界面和设置页 | 仍是时钟和 AutoDroid 两个；界面只显示数量；没有添加包名、改动清单或 `QUERY_ALL_PACKAGES` |
| 云端入口 | 任务页、设置页 | 没有云端按钮、没有「测试密钥」，密钥保存前后都不出现新入口 |
| 回归 | 主界面、设置页、任务页、日志页、全套仪器测试 | 主界面 root / SELinux / 无障碍行正常；设置页查看 / 清空 / 停止 / 删除正常；任务页空闲和 WLAN 过程入口正常；日志页为空时显示「还没有日志。」；43 条仪器测试中 42 条通过（唯一失败见下条，锁屏重跑通过） |
| 设备清理 | `run-as ls -la files`；`rmdir files/secrets`；Keystore 数据库复查 | 临时假密钥已清除；`files` 目录为空、没有 `files/secrets`；生产别名不存在；本机临时导出文件已删除 |

### 偏差与记录

- **`KeyInfo.userAuthenticationValidityDurationSeconds` 实际为 0，不是 Plan 写的 -1。** 设备在 `isUserAuthenticationRequired=false` 时返回 0，仪器测试按实际值断言。这不改变「不要求认证」的结论。
- **StrongBox 的 `ProviderException` 捕获只在 StrongBox 那次尝试内。** Plan 先写只捕获 `StrongBoxUnavailableException`；实现额外捕获同一段里的 `ProviderException`，范围仍只包住第一次生成，TEE 和其他 Keystore 错误不被吞掉。Pixel 8 上 StrongBox 直接成功，未实际触发这个异常分支；TEE 回退由 `forceStrongBoxUnavailable=true` 覆盖。
- **测试读 `KeyInfo` 用 `SecretKeyFactory`。** 设备上 `KeyFactory.getInstance("AES", "AndroidKeyStore")` 报 `NoSuchAlgorithmException`，按 `KeyInfo` 文档改用 `SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore")`。这只影响测试，不影响生产代码。
- **全套仪器测试的一条失败是环境前提。** `SafetyGateDeviceTest` 不自己锁屏，第一次跑时设备已解锁，锁屏节点不存在；同一轮重装后新 uid 也还没在 Magisk 授权。锁屏并授权后单跑通过；PR11 的 9 条仪器测试和其余 33 条均通过。
- **`clear()` 只删文件，不删 `files/secrets` 目录。** 清除后目录留空；这是 Plan 的顺序（删 `api_key.bin` 和 `.tmp`）的结果。验证结束用 `run-as rmdir files/secrets` 恢复到验证前状态；`删除本机数据` 会连目录一起删除。
- **手工输入假密钥会出现在 adbd 日志里。** adbd 记录 `input text` 命令本身；应用进程 logcat 对假密钥 0 命中，`ops.jsonl` 未新增密钥行。执行记录不保留密钥内容。
- **设备测试会卸载应用。** 每次 `connectedDebugAndroidTest` 后按当时的 uid 重装并写 Magisk `policies`；最终 uid 10391。
