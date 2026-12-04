# Pixel 8 + Magisk + DeepSeek 系统级 AI 助手可行性评估

- 评估对象：`Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md`
- 评估日期：2026-12-01
- 仓库状态：评估当时只有设计，没有对应实现。第 10 节是同一台已连接 Pixel 8 上的命令核对。
- 结论用途：判断这份方案能不能做成日常可用的个人助手，以及哪些承诺需要改掉。
- 文档关系：同日已按本文把初步设计改成收敛后的方案。下面引用的「文档写法」指修订前的文本。

## 1. 结论

方向可行，原文里的成品承诺不可行。

Pixel 8 解锁后安装 Magisk，用 libsu 跑系统命令，再用当前的 DeepSeek 接口做多步工具调用，这条链路能做成一个个人使用的窄场景助手。第一批可靠能力是：打开应用、点按和滑动、系统按键、亮度音量、读取界面文字、对明确的高风险动作做确认。

原文同时承诺的几件事不成立：无权限限制、操作不被第三方应用发现、延迟远低于无障碍方案、覆盖手机上所有手动操作、刷入模块即获得完整系统特权、7–10 天交付成品。这些是产品边界，不是实现时再优化的细节。

按一名熟悉 Android 和 root 的开发者估计：

| 交付物 | 时间 | 能达到的程度 |
| --- | --- | --- |
| 设备通路演示：点击、滑动、打开应用、读出当前界面文字 | 3–5 天 | 可重复的脚本，不接模型 |
| 五个固定任务的云端闭环，例如打开 WLAN、调亮度、打开指定应用并点到某个文字 | 2–3 周 | 个人可用，失败要能停 |
| 带语音、悬浮窗、开机拉起的日常窄助手 | 6–8 周 | 只覆盖明确技能，不覆盖任意应用 |
| 原文描述的成品级全局助手 | 没有可靠工期 | 检测对抗、支付场景、端侧大模型都不在可交付范围内 |

建议把目标改成「个人 Pixel 上的 root 助手，只做系统操作和少数已验证应用」。任意应用的长链路操作、隐藏 root、支付和银行，不进入这个方案。

## 2. 核对过的外部事实

以下结论来自 2026-12-01 仍有效的官方说明，不是文档作者的估计。

- DeepSeek 官方模型表只列了 `deepseek-flash`（DeepSeek-V4.1-Flash-1017）和 `deepseek-v4-pro`（DeepSeek-V4-Pro-0813）。两者都支持工具调用。视觉只在 `deepseek-flash` 上。思考模式默认开启。带工具的请求必须把每一轮的 `reasoning_content` 原样带回，否则接口返回 400。来源：[定价](https://api-docs.deepseek.com/quick_start/pricing)、[视觉](https://api-docs.deepseek.com/guides/vision)、[思考模式](https://api-docs.deepseek.com/guides/thinking_mode)。
- 单张图片计费有上限，约 1024 token。截图压到 200KB 影响的是上传体积，不是视觉 token 的主要变量。`detail: low` 会先缩到 512×512，适合「这是什么界面」，不适合读小字和精确坐标。
- 峰值时段是周一到周五 UTC 01:00–04:00 和 06:00–10:00，也就是北京时间工作日 09:00–12:00 和 14:00–18:00。助手最常被使用的时间正好是峰值。Flash 峰值价格是输入 0.30 美元 / 百万 token、输出 1.20 美元 / 百万 token（缓存未命中）。费用不是这个方案的障碍，思考模式的延迟才是。
- 这台手机跑的是 Magisk Alpha `0972f67d-alpha`，versionCode 31100，与上游 Magisk v31.1（2026-10-24）同一提交。上游取消了运行时的 root 授权弹窗，超级用户权限要事先在 Superuser 页授予，并删除了「隐藏 Magisk 应用」的重打包功能。作者写明：在 Android 上把一个已安装的包真正藏起来，几乎做不到。这个 Alpha 另外把 `libzygisk.so` 改名为 `heapprofd_client.so`，改名不是隐藏方案。来源：[Magisk changelog](https://github.com/topjohnwu/Magisk/blob/master/docs/changes.md)。
- Magisk 30.7 已单独适配 Android 16 QPR2 的 sepolicy 和 Zygisk。文档把平台写成 Android 14。Pixel 8 从 2023-10 起有 7 年系统更新，2026 年底仍在更新窗口内。方案要按 Android 16 以及更新版本会继续变化来设计。
- Android 13 及以后，Play Integrity 的 `meets-device-integrity` 要求硬件证明启动状态，要求锁定的 bootloader 和认证过的系统镜像。解锁并 root 的 Pixel 不能通过正当方式拿到 DEVICE 或 STRONG。来源：[Play Integrity 变更说明](https://developer.android.com/google/play/integrity/improvements)。
- `signature|privileged` 权限即使放进 `priv-app`，也必须出现在 `/system/etc/permissions/privapp-permissions-*.xml`。Pixel 开启了这项强制。只把 APK 放进 `system/priv-app` 不会得到这些权限。来源：[特权权限白名单](https://source.android.com/docs/core/permissions/perms-allowlist)。
- `android.permission.INJECT_EVENTS` 是 `signature` 权限，跟平台证书绑定。第三方 priv-app 拿不到。输入注入必须走 shell 或 root 进程里的 `input`，或者走输入子系统，不能靠 priv-app 身份直接注入。
- libsu 当前版本是 6.0.0。文档锁定的 5.2.0 和示例里的 `Shell.Builder` 写法与上游 README 一致，能用。来源：[libsu](https://github.com/topjohnwu/libsu)。

## 3. 分项评估

| 模块 | 判断 | 说明 |
| --- | --- | --- |
| libsu 统一执行 shell | 可行 | 事先在 Magisk 31 里授权。命令放在协程里。示例代码的结构可用 |
| `input tap` / `input swipe` / `input keyevent` | 可行，能力有边界 | 日常点击和系统按键够用。事件来自虚拟设备，应用可以识别。中文输入不走这条路 |
| 直接写 `/dev/input/eventX` | 单独立项，不进第一版 | 这台手机的触摸范围与 1080×2400 重合，root 能打开节点，shell 被 SELinux 拒绝。协议仍是多点 Type B |
| 打开应用、`pm` 安装卸载、亮度音量 | 可行 | 命令格式会随系统季度版本变化，要在目标系统上逐条验证 |
| Wi-Fi、蓝牙、飞行模式、定时开关机 | 定时开关机不可行，其余未测完 | `cmd wifi status` 能读到已启用、已连接。Wi-Fi、蓝牙、飞行模式的开关这次没测。全局设置里没有定时开关机项 |
| `uiautomator dump` | 可行，作为感知主路径偏慢 | adb shell 不需要 su。这台手机亮屏锁屏约 2.4 秒，launcher 约 3.5 秒。息屏时命令成功，只有 14 个没有文字的节点 |
| 截图加视觉模型 | 可行，只做兜底 | 用 `deepseek-flash`，不要用文档里的 `deepseek-vl`。`deepseek-v4-pro` 不收图片。坐标误差要靠本地吸附到控件中心 |
| DeepSeek 工具闭环 | 可行，示例不能直接用 | 模型名、默认思考模式、`reasoning_content` 回传都要改。步数上限 10 偏小 |
| 本地关键词规则覆盖 80% 指令 | 不成立 | 固定说法可以覆盖一小批技能。自然句子做不到这个比例 |
| 中文文本输入 | 按当前设计不可行 | `input text` 遇到中文在 `sendText` 里空指针，退出码 255。原因是 `KeyCharacterMap.getEvents` 对无法映射的字符返回 null，与有没有焦点输入框无关。英文退出码 0 只说明命令没崩 |
| Magisk 模块开机拉起、授予运行时权限 | 可行 | `service.sh` 要改启动方式和授权命令。这是保活手段，不是特权的来源 |
| 放进 priv-app 即获得系统特权 | 不成立 | 缺少权限白名单，也拿不到平台签名权限 |
| 前台服务常驻 | 可行 | Android 14 起麦克风前台服务有类型要求和麦克风指示。做不到无提示监听 |
| Porcupine 加 Pixel 音频 DSP，待机小于 1%/小时 | 不成立 | 第三方应用进不了 Pixel 的低功耗热词通道。功耗数字没有测量条件 |
| Zygisk 无痕注入、隐藏 root | 不作为方案的一部分 | Magisk 作者已说明包隐藏基本做不到。支付和游戏检测是持续对抗 |
| Tensor G3 跑 ONNX 小模型做意图分类 | 有条件可行 | 1.5B 蒸馏模型可以做分类。它不会自动用上 G3 的 NPU。它不能接管界面操作 |
| 端侧 7B | 不适合 Pixel 8 | Pixel 8 内存是 8GB。7B 量化权重大约 4GB 以上，再加系统和上下文，会把整机拖进交换 |
| 7–10 天成品 | 不成立 | 这段时间只够设备通路演示 |

## 4. 设计里可以保留的部分

这些决定是对的，后续方案建议留着。

1. 简单技能本地执行，复杂任务才进模型。固定指令不该等网络。
2. 先拿结构化界面，截图只在结构不够时使用。视觉 token 有上限，费用可控，延迟和坐标误差仍然更高。
3. 工具参数做白名单，安装、卸载、删除、发送、支付前要人确认。
4. 步数上限、超时、紧急停止。上限建议按「观察一次加动作一次」来算，15–25 轮比 10 轮更接近真实任务。
5. 操作日志留在本机。界面内容会离开手机，密钥加密解决不了这件事，日志至少让事后能看清执行了什么。
6. 执行通道收成一个进程内的 root shell。libsu 的用法符合上游的当前写法。

## 5. 会卡住成品的问题

### 5.1 整条链路的时间不在触摸注入上

文档用「`input` 大约 30–50ms，写输入设备小于 10ms」论证 root 方案远快于无障碍。这台手机上的测量是：

1. dump 界面：亮屏锁屏 2.39 秒，解锁后的 launcher 3.46 秒。息屏时命令也成功，但只有 14 个没有文字的节点。
2. 模型往返：不开启思考时通常 1–3 秒。默认思考模式往往更长，而且输出 token 按思考内容计费。这一项没有在这台手机上调用接口。
3. `input keyevent` 三次分别是 90、120、100 毫秒。一次设定为 250 毫秒的滑动，命令总时间是 330 毫秒。

无障碍服务的节点事件和 `performAction` 是进程内调用，感知侧通常更快。两种方案的体感都由模型决定。把工程量花在 `/dev/input` 上，改变不了任务要十几秒甚至更久这个事实。

锁屏亮屏时 dump 会成功，而且树里包含通知行。息屏时的成功结果不能交给模型。安全输入框和动画中的失败，这次没有复现，实现时仍要当成失败分支。

写到 `/sdcard/ui.xml` 可以成功。这次生成的文件权限是 660，不是全局可读。界面 XML 仍不应留在共享存储，解析完即删。

### 5.2 中文输入没有通路

工具列表里有 `send_text`，执行层没有对应实现。这台 Android 17 上，`input text 'hello'` 和 `input text 'a b'` 退出码为 0，`input text '你'` 与 `input text 'hi你'` 在 `InputShellCommand.sendText` 里抛出 NullPointerException，退出码 255。平台实现是 `KeyCharacterMap.getEvents`：字符无法映射成按键时返回 null，随后对数组取长度。空指针发生在注入之前，有没有焦点输入框都不影响这个失败。英文退出码 0 只说明命令没有崩溃，当时没有焦点输入框，不能据此认为字符已经进入某个 EditText。

文档把「Hook 输入法」放在可选的 Zygisk 扩展里。对一个中文语音助手，输入是主路径。可选扩展意味着「给张三发一条中文消息」做不到。

可行替代，按推荐顺序：

1. 无障碍 `ACTION_SET_TEXT`，能写 Unicode，也按控件点击，不依赖坐标。
2. 随应用安装一个专用输入法，用广播把文本送进当前输入框。
3. Zygisk 钩住输入法。能做，维护成本高，不进第一版。

第 1 种会使用无障碍服务。文档为了「不申请无障碍、不被发现」把这条路排除了。这个取舍让点击和中文输入都变差，又没有换来真正的不可检测。见 5.3。

### 5.3 不可检测不成立

`input` 注入的触摸事件来自虚拟输入设备，`MotionEvent.getDeviceId()` 为 -1 的情况可以被应用看到。银行、游戏和部分社交应用会用这个区分手指和注入。

root 本身另外可见：

- 解锁的 bootloader 过不了 Android 13 以后的 DEVICE integrity。
- Magisk 31 不再提供应用隐藏。官方结论是包级别的隐藏基本做不到。
- Zygisk、挂载点和 `su` 仍有各自的检测面。隐藏模块是持续对抗，不是模块里的一项功能。

因此「不会被第三方应用检测」不能写进方案。能稳定服务的是不检查这些信号的系统界面和普通应用。支付、银行、Google 钱包、部分游戏从一开始就排除。文档第八节把这一点写成避坑提示，它实际是日常使用的前提：这台手机不再是一台能刷卡支付的股票 Pixel。

### 5.4 priv-app 模块给不出文档写的特权

模块目录只有 APK、`service.sh` 和几行 sepolicy，缺 `privapp-permissions` XML。在 Pixel 的强制模式下，`signature|privileged` 权限不会被授予。

即便补上白名单，平台签名权限仍然没有，包括 `INJECT_EVENTS`。点击能力来自 root shell 里的 `input`，不是来自 priv-app 身份。

`sepolicy.rule` 的几行规则也对不上执行路径。libsu 的命令跑在 Magisk 的 su 域，不跑在 `priv_app` 域。给 `priv_app` 放行 `su_exec` 和 `input_device`，不会让这些 shell 命令获得文档注释里的能力。规则本身还缺 `ioctl`、`getattr` 等访问输入设备通常需要的权限。

「必要时临时放宽 SELinux」会把整机策略降成 permissive。这会扩大检测面，也扩大误操作的破坏范围。不采用。

`service.sh` 里的启动方式在 Android 14 及以后不够：

- 后台服务要使用 `am start-foreground-service`，服务再在时限内调用 `startForeground`。普通应用用 `am startservice` 拉起后台服务会被系统拒绝。这条没有在这台手机的 Magisk 脚本里实测，开机脚本仍走前台服务这条受支持的路径。
- `SYSTEM_ALERT_WINDOW` 用 `appops set` 授予，`pm grant` 对它不可靠。
- 脚本运行时包可能还没被包管理器扫描到，要等包出现再授权和启动。
- 麦克风前台服务要声明 `foregroundServiceType=microphone`。系统会显示麦克风指示。

开机拉起和运行时权限授予，用一个普通应用加 Magisk 的 `service.sh` 就能做。第一版不需要把 APK 做成 priv-app。

### 5.5 模型选型停在旧名字上，示例闭环跑不起来

文档中的三个名字与当前接口的对应关系：

| 文档中的名字 | 当前情况 |
| --- | --- |
| `deepseek-chat` | 不在官方模型表内 |
| `deepseek-reasoner` | 不在官方模型表内。旧的 reasoner 曾经明确不支持函数调用 |
| `deepseek-vl` | 没有这个接口名。视觉由 `deepseek-flash` 承担 |

当前可用的搭配：

- 逐步执行用 `deepseek-flash`，关闭思考模式，控制每步延迟。
- 只有在先做规划、不立刻点屏幕时，才打开思考模式。
- 复杂推理用 `deepseek-v4-pro`。它不接受图片，不能拿来看截图。
- 思考模式一旦和工具一起使用，必须回传 `reasoning_content`。文档示例没有这一字段，第二轮会 400。

示例代码还有三处不能编译或会在运行时崩溃：

- `baseUrl` 被写成了 Markdown 链接文本。官方 OpenAI 格式的 base URL 是 `https://api.deepseek.com`，完整路径是 `https://api.deepseek.com/v1/chat/completions`。会自己补 `/v1` 的 SDK 不要再加一遍。设计锁定的 `openai-client:3.8.0` 不会补 `/v1`，host 要写成以斜杠结尾的 `https://api.deepseek.com/v1/`。3.8.0 也不能关闭思考模式，也不能回传 `reasoning_content`。后续 4.x 才暴露这个字段。逐步执行不能留在 3.8.0。
- 工具参数从接口回来是 JSON 字符串。`function.arguments["x"] as Int` 会失败。
- 坐标直接交给模型。模型读到的是文字化的控件树，再输出像素，误差会落在点偏和点到相邻控件上。工具应接受「文字」或 `resource-id`，由本地解析 bounds 后取中心点点击。

10 步上限按「打开微信、找到联系人、输入中文、发送、确认」来数偏紧。每一轮如果先观察再动作，10 轮在进入目标页面之前就会用完。上限要有，同时要把「观察」和「动作」分开计数，并在界面没变化时停止，而不是把同一种失败点击重复到上限。

### 5.6 感知和安全条款之间互相矛盾

「检测到密码、支付、锁屏就改为本地执行」需要一个能看懂界面的本地执行器。文档里的本地能力是关键词规则，不是界面代理。敏感界面上的复杂指令没有本地执行者。

这一条应改成：本地规则先看界面里有没有密码框、支付字样或锁屏；命中后停止上传，并停止后续自动点击，只告诉用户需要本人操作。不要承诺「本地继续做完」。

「核心逻辑不依赖 root」也与正文相反。界面 dump、点击、截图和系统设置都走 root。root 是这条方案的核心依赖。可以依赖，但要在方案里写明：没有 root 时助手不可用。

API 密钥放进 EncryptedSharedPreferences 是对的。`security-crypto:1.1.0-alpha06` 是旧的 alpha，AndroidX 已经不建议新代码继续用 EncryptedSharedPreferences 这套封装。密钥存储用当前稳定做法即可。它解决不了另一件更大的事：控件树和截图里有聊天、验证码、姓名和照片，这些会进入 DeepSeek 的请求。上传前的本地过滤要先于任何模型调用，并且默认拒绝看不清的界面，而不是默认上传。

### 5.7 像素 8 专属优化里有三项没有着落

- 「调用 Tensor G3 加速 ONNX」：G3 的 NPU 不对普通 ONNX Runtime 模型开放。AICore 面向系统认可的模型。1.5B 分类可以在 CPU 上跑，加速说法去掉。DeepSeek 的 1.5B 是蒸馏分类/推理小模型，不是界面代理。
- 「音频 DSP，待机小于 5mA / 1% 电量每小时」：Pixel 的低功耗热词只服务系统助手。Porcupine 走应用自己的麦克风，并且商用需要 Picovoice 的许可。第一版用系统 `SpeechRecognizer`，用户按悬浮球或按键说话。唤醒词等主链路稳定后再测电量，不把功耗数字写进设计。
- 「轻点背面唤醒」：如果系统手势里还能选择「打开应用」，可以把助手设成目标。这是系统设置，不是应用内集成，也不该占开发时间。
- 刷新率设成 120Hz 不会让 `input swipe` 更跟手。滑动时长由命令参数决定。
- 分辨率不要写死 1080×2400。用户改过显示大小后，点击坐标要以 `wm size` 和控件 bounds 为准。

## 6. 工期对照

原文的 7–10 天把这些事放在了一起：新工程、root 执行、界面解析、模型闭环、语音唤醒、识别和合成、悬浮窗、Magisk 特权模块、保活、SELinux。其中模块特权和唤醒词的前提不成立，剩下的集成也无法在这段时间里做稳。

按第 1 节的表格拆开之后，第一段 3–5 天的演示是可信的。它的完成标准建议写死，避免「能点一下」被当成助手已经可用：

- 在 Magisk 31 上事先授予 root，应用内不再等待授权弹窗。
- 从协程调用 tap、swipe、keyevent、启动应用、设置亮度。
- dump 界面并解析出 text、resource-id、bounds、clickable。
- 不接模型，用本地代码完成「打开设置，进入网络，打开 WLAN」这一条。
- dump 失败、命令失败、界面 3 秒内没有出现目标文字，都要停并留下日志。

这一条跑通之后，再接 `deepseek-flash`。语音和 Magisk 开机脚本放在五个固定任务稳定之后。

## 7. 建议改成的方案

目标句改成：在个人已 root 的 Pixel 8 上，用 root shell 做系统操作，用无障碍做控件点击和中文输入，用 DeepSeek Flash 处理少量多步任务。不隐藏 root，不操作系统认定的敏感界面，不承诺操控任意应用。

第一版工具只留这些：

| 工具 | 行为 |
| --- | --- |
| `get_screen` | 返回精简后的可见、可点击控件，每项带本地编号，不带原始 XML |
| `tap_node` | 参数是编号。本地计算中心点并点击 |
| `type_text` | 通过无障碍或专用输入法输入 Unicode |
| `press_key` | home、back、recents 等白名单按键 |
| `launch_app` | 包名必须在本机已安装列表中 |
| `set_brightness` / `set_volume` | 整数范围校验 |
| `done` | 模型声明结束，本地再读一次界面做记录 |

截图工具可以后加。加上时用 `deepseek-flash`，图片 `detail` 用 `low`，除非这一步就是在读小字。

明确不做：

- priv-app、自定义 sepolicy、`setenforce 0`
- 写 `/dev/input`
- Zygisk
- 端侧 7B、Ollama
- 离线热词和 DSP
- 定时开关机
- 支付、银行、锁屏密码、验证码界面的自动操作
- 读取其他应用的私有数据库。短信和通话记录如果要做，走已经授予的内容提供者权限，并单独告知用户

无障碍和 root 的分工：无障碍负责看见控件、点击控件、写入文字；root 负责设置、应用启停、截图和 dump 的兜底。只保留 root 也能做演示，中文输入和点击成功率会明显更差。文档把无障碍排除出去的理由（更快、不被发现、没有权限限制）在核对后都不成立，所以混合方案是更可行的结构。

## 8. 文档事实勘误

便于改设计时直接对照。

| 位置 | 文档写法 | 核对结果 |
| --- | --- | --- |
| 依赖说明 | libsu 是 Google 官方推荐的 root 框架 | libsu 作者是 topjohnwu，随 Magisk 生态使用。与 Google 无关 |
| 依赖版本 | libsu 5.2.0 | 可用。当前发布是 6.0.0 |
| 模型 | `deepseek-chat`、`deepseek-reasoner`、`deepseek-vl` | 当前接口是 `deepseek-flash` 与 `deepseek-v4-pro`。视觉只在 flash |
| 示例 | `baseUrl` 写成 Markdown，参数强转，不回传思考内容，客户端锁在 `openai-client:3.8.0` | 不能作为可运行代码。直接调用的路径是 `https://api.deepseek.com/v1/chat/completions` |
| 模块 | `module.prop` 的 `api=27.0` | 模块安装不读这个字段。有效字段是 id、name、version、versionCode、author、description |
| 模块 | APK 放进 priv-app 即获得特权 | 还需要权限白名单。平台签名权限仍然没有 |
| 集成 | 启动时向 Magisk 弹窗并永久授权 | Magisk 31 没有这个弹窗，要事先授权 |
| 集成 | Zygisk 隐藏 root，完全无痕迹 | 与 Magisk 31 的发布说明相反 |
| 设备能力 | 定时开关机 | Pixel 原生存储没有这项 |
| 设备能力 | 音频 DSP 低功耗唤醒 | 第三方应用走不到这条硬件路径 |
| 安全 | 核心逻辑不依赖 root | 感知和执行都依赖 root |
| 避坑 | Android 14 的 dump 必须 root | 这台 Android 17 上，adb shell 不经 su 就能 dump。普通应用身份仍然不行 |
| 工期 | 7–10 天成品级 | 只够第 6 节的设备通路演示 |

## 9. 评估边界

第 2 节依据设计文档、DeepSeek 官方接口文档、Magisk 官方更新说明、Android 特权权限文档和 Play Integrity 文档。第 10 节是 2026-12-01 在已连接的 Pixel 8 上执行的只读和短时命令。没有编译或安装文中的 APK，没有调用 DeepSeek 接口，没有查询 Play Integrity 的在线裁决。

测试期间把 `stay_on_while_plugged_in` 从 0 临时改成 USB 供电常亮，测完写回 0。上滑解开了当时的滑动锁屏，用来确认 launcher 的界面树，没有输入密码。临时文件已删除。结束时手机是息屏、Doze、锁屏状态。

## 10. 真机核对

连接设备：`38291FDJH00BSK`，Pixel 8（shiba）。

### 10.1 系统与 root

| 项目 | 实测 |
| --- | --- |
| 系统 | Android 17，SDK 37，构建 `CP3A.261005.005`，安全补丁 2026-10-05 |
| 启动状态 | `ro.boot.verifiedbootstate=orange`，`ro.boot.flash.locked=0` |
| SELinux | Enforcing |
| 特权权限白名单 | `ro.control_privapp_permissions=enforce` |
| 内存 | MemTotal 7,754,764 kB，测量时 MemAvailable 2,158,272 kB |
| 屏幕 | 物理 1080×2400，密度 420。顶部挖孔约 132px，圆角半径约 104。面板模式含 60Hz 和 120Hz |
| 刷新率设置 | `settings get system peak_refresh_rate` 和 `min_refresh_rate` 都是 null，系统设置列表里没有这两个键 |
| Magisk | Alpha `0972f67d-alpha:MAGISK:R`，versionCode 31100，与上游 v31.1 同一提交。Zygisk 开启，该构建把 `libzygisk.so` 改名为 `heapprofd_client.so`。Denylist 未强制 |
| su | adb shell 已事先授权。`su -c id` 为 `uid=0`，上下文 `u:r:magisk:s0` |
| 已启用模块 | 证书桥 v5.1.2、ViPER4Android RE 2.1.2、Yet Another Bootloop Protector 8.138、Busybox NDK 1.36.1、MagiskFrida 17.27.4、Scene 附加模块 v1.4.0、Vector v2.2 |
| 已安装但停用 | Play Integrity Fork v19 |
| 已有 root 授权 | shell（uid 2000）、Scene（`com.omarea.vtools`）、MMRL（`com.dergoogler.mmrl`） |
| 无障碍 | 已启用 Scene 辅助服务。系统报告已安装无障碍服务 9 个。这次 dump 没有被它挡住 |
| 前台桌面 | 解锁后焦点是 `bitpit.launcher/.ui.HomeActivity` |
| 输入法窗口 | 存在 `com.typeless.mobile` 的输入法窗口，测量时不可见 |
| 定时开关机 | `settings list global` 中没有 rtc、定时开机相关项 |
| 轻点背面 | 输入设备里有 `cs40l26_input`。设置项里没有名为 columbus 的开关。`double_tap_to_wake=1` |

这台手机上的事先授权就是当前行为，不存在修订前设计里的启动弹窗。su 跑在 `magisk` 域，不跑在 `priv_app` 域。给 `priv_app` 写的 sepolicy 覆盖不到这些命令。Alpha 对 zygisk 库的改名不是隐藏方案。

Play Integrity Fork 在本机是停用的，bootloader 是 orange。这次没有做在线完整性请求。

内存余量约 2.1GB。7B 量化模型不适合放进这台正在使用的手机。

### 10.2 感知

`uiautomator dump` 由 adb shell 直接执行即可，不需要 su。息屏时 shell 和 root 各成功一次，XML 都是 5219 字节、14 个节点、没有文字，内容哈希相同。

亮屏且锁屏时连续两次：

| 次数 | 耗时 | 大小 | 节点 | 可点击 | 有文字 | 有 content-desc | 密码框 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | 2.390 秒 | 29,381 字节 | 77 | 10 | 8 | 11 | 0 |
| 2 | 2.380 秒 | 29,381 字节 | 77 | 10 | 8 | 11 | 0 |

77 个节点全部属于 `com.android.systemui`。资源 id 里有 `element:lockscreen`、`notification_stack_scroller`、`expandableNotificationRow`、`android:id/title`、`android:id/text`。文字属性的字节数大于字符数，说明树里有中文。锁屏 dump 会把通知内容带出来。这里不摘录那些文字。

上滑后 `isKeyguardShowing=false`，焦点进入 bitpit launcher。这一次 dump 耗时 3.460 秒，15,578 字节，41 个节点，23 个可点击，没有密码框，包名只有 `bitpit.launcher`。这次结果里没有 SystemUI 节点。感知层不能假设一次 dump 同时包含状态栏和当前应用。

截图：`screencap -p` 在 shell 和 root 下都能执行。息屏图约 15KB，亮屏锁屏图为 1080×2400 PNG，3,344,791 字节，其中一次采集耗时 1.660 秒。把同一张图缩到宽 720、JPEG 质量 70，得到 720×1600、235,944 字节，高于设计里的 200KB 上限。

### 10.3 执行

| 命令 | 结果 |
| --- | --- |
| `input keyevent KEYCODE_SHIFT_LEFT` | 0.090 秒、0.120 秒、0.100 秒 |
| `input swipe 540 1800 540 700 250` | 0.330 秒，随后锁屏解除 |
| `input text 'hello'`、`input text 'a b'` | 退出码 0，标准错误为空 |
| `input text '你'`、`input text 'hi你'` | 退出码 255，`InputShellCommand.sendText` 空指针 |
| `cmd wifi status` | 能读到已启用、已连接。没有切换开关 |
| `settings get system screen_brightness` | 能读。没有写入，避免改动自动亮度 |

触摸屏是 `/dev/input/event3`，名字 `goodix_ts0`。`ABS_MT_POSITION_X` 为 0–1079，`ABS_MT_POSITION_Y` 为 0–2399，与屏幕像素一致。同时有 `ABS_MT_SLOT`（0–9）、`ABS_MT_TRACKING_ID`、`ABS_MT_PRESSURE`。这是标准多点协议，不是写两个坐标就能完成点击。

节点权限是 `crw-rw---- root input`，SELinux 类型 `input_device`。shell 在 `input` 组里，但 `dd` 打开写入被拒绝。同一个空写入经 `su` 成功。root 域已经能打开设备，不需要再把 SELinux 改成 permissive。空写入没有注入触摸帧。

其他输入设备：`gpio_keys`、`STM VL53L1 proximity sensor`、`goodix_fingerprint`、`cs40l26_input`。写事件节点时必须认准 `goodix_ts0`。

### 10.4 对原结论的影响

真机结果支持第 1 节的判断，并收紧三处说法。

- 感知耗时按这台手机计为 2.4–3.5 秒一次 dump，再加 0.1 秒量级的按键命令。它比设计文档里的 30–50 毫秒点击慢一个数量级以上。
- 中文 `input text` 不是悄悄丢字，而是整条命令以空指针失败。
- adb shell 已经能 dump 和截图。root 仍是普通应用身份做这些事的途径，但「Android 14 必须 root 才能 dump」不能写成这台手机的现状。

第一版仍按第 7 节收敛：语义点击、中文输入不走 `input text`、不上 priv-app、不写 `/dev/input`。这台手机上的 Scene 无障碍服务已经开着，后续如果改用无障碍读取界面，要先确认它和 Scene 能否同时启用。
