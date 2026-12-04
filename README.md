# AutoDroid

装在一台已 root 的 Pixel 8 上的窄场景系统助手。root shell 负责系统操作、读屏和坐标点击，无障碍服务只向标准 `EditText` 写入中文，DeepSeek Flash 负责少量多步任务。

这是单用户、单设备的个人工具，没有账号体系，也不是多租户服务。没有 root 时助手不可用，不降级成「只能看不能做」。

## 能做什么

一句话：把手机上几条固定的多步操作，变成一次点击或一句话；手机自己看屏幕、自己点，跑完给一句结论，失败给一个明确原因。它只服务这一台 root 过的 Pixel 8，不是通用语音助手。

下面把「全部 PR 做完后」和「现在这版」分开写。全部做完指 PR1–PR17，现在这版到 PR11。

### 全部 PR 做完后

**想开 WLAN。** 点悬浮球，点面板里的「WLAN」；或者按住说「打开 WLAN」。手机自己走「设置 → 网络和互联网 → 互联网」：开关已经开着就不动，关着就点「启用 WLAN」整行；停在 WLAN 页面，记一条日志。这句话走本地说法，不发网络请求，耗时主要来自每次约 2.4–3.5 秒的读屏。

**想让它替你点几步。** 说或选「打开时钟」。助手先读屏，把可点的节点编号和精简文字发给 DeepSeek Flash；模型每轮只回一个动作，比如「启动时钟」，助手执行后再读屏确认，最后说「已打开时钟」。五条固定任务用来证明这条链路能跑通：

| 任务 | 句子                                                    | 终点                  |
| ---- | ------------------------------------------------------- | --------------------- |
| T1   | 打开 AutoDroid 主界面，再打开时钟                       | 时钟主界面            |
| T2   | 打开 AutoDroid 主界面，进入设置                         | AutoDroid 设置页      |
| T3   | 打开 AutoDroid 主界面，进入设置，再按返回               | AutoDroid 主界面      |
| T4   | 打开 AutoDroid 主界面，进入无障碍确认页                 | 无障碍确认页          |
| T5   | 打开 AutoDroid 主界面，在无障碍确认页的输入框里写入晚安 | 输入框里是「晚安」    |

每步要一次读屏加一次模型往返，一条 2–3 步的任务估计要十几秒；模型往返在这台手机上还没测过。它只能点当前屏幕看得见的节点，只能启动已验证的应用（时钟、AutoDroid）和打开系统设置，不能滚动。

**想在输入框里写中文。** 遇到标准输入框时，无障碍服务按 resource-id 和 bounds 找回同一个框，用 `ACTION_SET_TEXT` 写入，再读回逐字比对，比如在确认页写「晚安」。中文不走 `adb input text`，那条路在这台机器上遇到中文会以退出码 255 结束。

**想叫停。** 通知栏有「停止」，悬浮球长按 800 毫秒也能停。停止会关掉 root shell、取消进行中的模型请求、写一条停止原因；旋转屏幕或退到后台不会取消任务。锁屏、密码框、支付字样、通知栏和空壳界面直接停，不上传也不继续点。

**开机就在。** Magisk `service.sh` 在系统启动完成后拉起前台服务，悬浮球可用，但不自动开始任务。

### 现在这版（PR11）

按架构文档的 PR Plan 逐条实现，最新提交为 PR11：PR1–PR8、PR10–PR11 已完成，PR9 只记录了延后决策，PR12–PR17 待实现。安装包没有声明网络权限，云端任务还没有接入。

| 入口                  | 在哪             | 做什么                                                                               |
| --------------------- | ---------------- | ------------------------------------------------------------------------------------ |
| 设备检查清单          | 主界面           | 列出 root、SELinux、构建号、无障碍确认、API 密钥和已验证应用，每一项单独给结论       |
| 运行 WLAN 过程        | 任务页           | 自动走「设置 → 网络和互联网 → 互联网」，按开关状态决定点不点，停在 WLAN 页面并写日志 |
| 无障碍三项确认        | 确认页           | 依次验证与 Scene 共存、能读桌面节点、能向标准输入框写入中文；结果只存本机            |
| 保存或清除 DeepSeek 密钥 | 设置页        | 密钥用 Android Keystore 加密后存进应用私有文件，界面只显示已保存或未保存             |
| 查看日志              | 设置页入口       | 按白名单追加，最新一行在上面；保留 7 天或 1 MiB，先到先滚                            |
| 停止当前任务          | 任务页、设置页   | 关闭 root shell、取消进行中的模型请求，并写一条停止原因                               |
| 删除本机数据          | 设置页           | 清掉密钥、日志、说法、确认结果和语音开关，不卸载应用                                 |

任务页还有已经收录的说法按钮，收录的是本机上跑通过的说法。任务页没有自由输入框；自然句子、悬浮球、按键说话、TTS 和开机拉起都还没有入口。

### 明确不做的事

支付、银行、锁屏密码和验证码界面上的自动操作；隐藏 root；替换默认输入法；端侧大模型；截图工具；静默安装、卸载、删除或发送；用音量加电源做紧急停止。开放式任务也不在范围内：它只覆盖已验证的应用、页面和短导航，不会替你在任意 App 里操作。

## 构建与测试

环境要求：

- JDK 17
- Android SDK Platform 37（Android 17）
- Android SDK 路径通过 `ANDROID_HOME` 或 `local.properties` 里的 `sdk.dir` 提供
- Gradle 9.3.1 由 wrapper 下载，Android Gradle Plugin 9.1.1

```bash
# 构建 debug APK
./gradlew assembleDebug

# JVM 单元测试
./gradlew testDebugUnitTest

# 设备测试，需要连接已 root 并已授权的 Pixel 8
./gradlew connectedDebugAndroidTest

# 安装
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

首次打开后，先确认检查清单里的 root 和 SELinux；再去系统设置启用无障碍服务，并完成应用内的三项确认。API 密钥可以现在保存，云端任务要等 PR12–PR13 接入后才可用。

## 目录结构

| 路径                                                   | 内容                                                 |
| ------------------------------------------------------ | ---------------------------------------------------- |
| `app/src/main/java/com/autodroid/assistant/ui`         | 主界面、任务、设置、日志、无障碍确认                 |
| `app/src/main/java/com/autodroid/assistant/task`       | 任务状态机、预算、停止控制                           |
| `app/src/main/java/com/autodroid/assistant/skill`      | 本地过程与已验证说法                                 |
| `app/src/main/java/com/autodroid/assistant/perception` | dump、屏幕模型、观察存储、结构指纹                   |
| `app/src/main/java/com/autodroid/assistant/safety`     | 安全闸、锁屏脱敏、支付词                             |
| `app/src/main/java/com/autodroid/assistant/exec`       | root shell、命令目录、执行器、文本输入               |
| `app/src/main/java/com/autodroid/assistant/probe`      | 设备探针与无障碍确认                                 |
| `app/src/main/java/com/autodroid/assistant/data`       | API 密钥存储与本机数据删除                           |
| `app/src/main/java/com/autodroid/assistant/log`        | 本机操作日志                                         |
| `app/src/test`、`app/src/androidTest`                  | 单元测试与设备测试                                   |
| `doc`                                                  | 架构文档、初步设计、可行性评估和每个 PR 的 Tech Plan |

## 数据与隐私

- API 密钥由 Android Keystore 中不可导出的密钥加密后写入应用私有文件，界面只显示已保存或未保存，不回显明文
- 操作日志写入 `files/logs/ops.jsonl`，保留 7 天或 1 MiB，先到先滚；只记录白名单字段，不记录界面原文
- 已验证说法和无障碍确认结果同样存放在应用私有目录
- 「删除本机数据」删除密钥文件与 Keystore 别名、日志、已验证说法、无障碍确认结果和语音开关，不卸载应用，也不撤销 Magisk 授权
- `allowBackup="false"` 配合 `dataExtractionRules`，同时排除云备份和设备间迁移的全部私有域
- 当前版本没有网络权限，不会向 `api.deepseek.com` 发送任何内容；接入模型后，发送范围仍以安全闸放行的精简控件文本为限

## 文档

- [AutoDroid 应用整体架构](doc/架构/V1.0/AutoDroid-应用架构.md)：进程、模块、状态机、停止原因、工具协议和 PR Plan 的准绳
- [初步设计](doc/设计/V1.0/Pixel%208%20+%20Magisk%20+%20DeepSeek%20系统级AI助手-初步设计.md)
- [可行性评估](doc/设计/V1.0/Pixel%208%20+%20Magisk%20+%20DeepSeek%20系统级AI助手-可行性评估.md)
- [每个 PR 的 Tech Plan](doc/plans/tech-plan/) 与 [评审记录](doc/plans/tech-plan/review/)
