# AutoDroid Magisk 开机拉起 Tech Plan

- Requirement：`doc/架构/V1.0/AutoDroid-应用架构.md` 的「PR Plan / PR 17 — Magisk service.sh 开机拉起」，以及正文的「交付与回滚」（第三档完成标准、Magisk 模块、回滚顺序）、「失败语义」的停止控制表、「安全与隐私」、「可观察性」、「与本机现状的边界」和 Key Decisions 17、18；`TaskForegroundService`、`TaskForegroundController`、通知和 `startForeground` 以 `doc/plans/tech-plan/2026-12-03-pr13-tool-gateway-cloud-loop.md` 为准，悬浮窗 `appops` 和进程生命周期以 `2026-12-03-pr15-floating-ball.md` 为准，`RECORD_AUDIO` 状态和 `SpeechForegroundService` 以 `2026-12-03-pr16-push-to-talk-tts.md` 为准；`pm grant` 的「只在已授予时幂等重写」由本 Plan 执行、以架构 R12 / Key Decision 17 为准，PR16 只声明权限、不定义 `pm grant`；上游为 `doc/设计/V1.0/Pixel 8 + Magisk + DeepSeek 系统级AI助手-初步设计.md` 的「12. 开机拉起」
- Owner：待定
- Related Coding Plans：无（本 Plan 合并关键实现）

## 背景

PR1 到 PR3 已经在 `com.autodroid.assistant` 里落地：进程内唯一的 `RootShell`、`DeviceProbe` 的 root 与 SELinux 检查、六字段本机日志、`StopController`、`LocalDataEraser`，以及主界面、设置和日志三个界面。当前 `AndroidManifest.xml` 只有 `MainActivity`、`SettingsActivity`、`LogActivity` 三个 Activity，没有权限、`service`、`receiver` 或 `provider`。PR4 到 PR16 目前只有 Tech Plan，代码还没进仓库；`TaskForegroundService` 由 PR13 定义，`SYSTEM_ALERT_WINDOW` 由 PR15 加入，`RECORD_AUDIO`、`SpeechForegroundService` 和麦克风前台类型由 PR16 加入。

仓库里还没有 Magisk 模块。`doc/` 只有架构、初步设计和可行性评估，没有 `module.prop` 或 `service.sh`。PR17 新建的模块放在应用仓库外，不随 APK 安装，也不进 `doc/`。

2026-12-03 在本机和目标设备上核对到的事实：

- Pixel 8（shiba），系统 `CP3A.261005.005`，Android 17 / SDK 37，SELinux `Enforcing`；root 域是 `u:r:magisk:s0`。Magisk Alpha `0972f67d-alpha`（versionCode 31100）已在 Superuser 页给应用授权。
- 从 Magisk `service.sh` 用 `am start-foreground-service` 拉起普通应用的前台服务，这台手机上还没有实测；架构 R12 把这条列为风险。
- `TaskForegroundService` 的 `startForeground` 还没有本机结论，由 PR13 验证；失败则第二档不算完成，PR17 也不能用这个服务做开机拉起。
- `appops set` 的 op 名和输出、`pm grant` 的权限行格式还没有本机记录；模块文件在 `/data/adb/modules` 下的 SELinux 标签已核对为 `u:object_r:system_file:s0`，`system_file` / `magisk_file` 都接受。这些仍按「核心验证」逐条记录。

PR17 只做一件事：让开机后的进程出现，并且不自动开始任务。它不改应用代码、不改清单、不加权限、不加第二个服务，也不把开机脚本变成特权入口。

## 核心目标

1. 在应用仓库外新建一个 Magisk 模块，只包含 `module.prop` 和 `service.sh`。脚本等 `sys.boot_completed=1`，等 user 0 的 CE 存储可用，等 `pm path com.autodroid.assistant` 能看到包，再用 `am start-foreground-service` 拉起 PR13 的 `TaskForegroundService`；服务在系统时限内 `startForeground`。悬浮球开启时该服务进入空闲悬浮球模式并保持进程，任务结束后也不停止。开机只拉起进程，`TaskEngine` 保持 `Idle`，不发送任务句子、不请求模型、不打开麦克风；脚本不创建悬浮窗，悬浮球是否出现由应用进程按 PR15 决定。
2. 脚本的每个等待都有上限，成功和失败都只写固定 token 的本机日志，模块可以单独安装、更新、移除。验证覆盖两次开机拉起、两次移除后不再拉起、一次权限未授予开机循环、包缺失和服务缺失两种失败注入；`startForeground` 失败或开机路径验证不过时，删除脚本，第三档不算完成。

## 核心设计

### 范围与边界

| 本 PR 做                                                                 | 本 PR 不做                                                                 |
| ------------------------------------------------------------------------ | -------------------------------------------------------------------------- |
| 应用仓库外的新 Magisk 模块目录，`module.prop` 和 `service.sh`             | 改 `app/` 下的 Kotlin、资源、Gradle 或 `AndroidManifest.xml`               |
| 等 `sys.boot_completed=1` 和 `pm path` 可见，再 `am start-foreground-service` | 新权限、`RECEIVE_BOOT_COMPLETED`、新 `service`、`receiver`、`provider`     |
| 条件式 `appops get` / `appops set`、`pm grant`，只在已经授予时执行         | 用脚本第一次授予悬浮窗、麦克风或其他权限                                   |
| 固定 token 的本机日志和手工设备验证                                       | 自动开始任务、把任务句子或过程名传给服务、调用 `TaskEngine.start`          |
| 移除模块后不残留开机路径                                                 | 脚本启动 Activity、创建悬浮窗、启动语音、请求模型                          |
| 失败时删除脚本，第三档不算完成                                           | 改系统分区、改 SELinux、改其他 Magisk 模块、`setenforce 0`                  |
| 每次开机最多一次启动尝试                                                 | 常驻重试循环、无限重试、后台 `&`、`nohup`、`while true`                    |
| 本机手工检查                                                             | CI、GitHub Actions、仪器测试或新的 Gradle 任务                             |

### 模块位置与文件

模块放在应用仓库外的一个固定目录，便于单独复制和回滚：

```text
/Users/pcy/Data/Projects/AutoDroid-magisk/
└── autodroid_boot/
    ├── module.prop
    └── service.sh
```

版本化位置就是上面的固定目录：源文件只放这里，版本记录只有 `module.prop` 的 `version` 和 `versionCode`，每次改 `service.sh` 两者一起加一。本 PR 不引入新的版本记录机制（不加 git 子模块、CI 或自动生成脚本）；目录是否独立 git 仓库、远端和备份由 Owner 在该目录外决定，Plan 只固定路径和版本字段。

设备上的位置是 `/data/adb/modules/autodroid_boot/`，目录名与 `module.prop` 的 `id` 相同。模块只有这两个文件：

- 没有 `system/`、`vendor/`、`product/` 覆盖，没有 `sepolicy.rule`、`post-fs-data.sh`、`uninstall.sh`、`zygisk/` 或 `META-INF/`。
- 没有 APK、没有 `base.apk`、没有 `priv-app` 目录。应用仍用 `adb install` 或系统安装器单独安装，模块不安装、不更新、不卸载应用。
- 不改本机已有的 Magisk 模块。安装前后只记录 `/data/adb/modules` 的目录名，用于确认没有动到别的模块。
- 不依赖 ViPER4Android、Yet Another Bootloop Protector、Busybox、MMRL 或 Zygisk；不读 Scene、默认输入法、证书桥或 Play Integrity Fork，也不改这些模块和设置。

模块独立于应用版本：应用升级不需要重装模块，模块升级也不需要重装应用。只有包名或服务类名变化时，才必须同时更新 `service.sh`。

### `module.prop`

`module.prop` 只写评估确认的六个字段。不写 `api`、`updateJson`、`minMagisk` 或其他字段。

```properties
id=autodroid_boot
name=AutoDroid Boot Start
version=1.0
versionCode=1
author=AutoDroid
description=Starts the AutoDroid task foreground service after boot. Does not start a task.
```

| 字段          | 值                 | 规则                                                                 |
| ------------- | ------------------ | -------------------------------------------------------------------- |
| `id`          | `autodroid_boot`   | 必须与目录名一致；小写字母、数字、下划线，不含空格                   |
| `name`        | `AutoDroid Boot Start` | Magisk 模块列表里显示的名字                                      |
| `version`     | `1.0`              | 模块自己的版本，不跟应用 `versionName` 绑定                          |
| `versionCode` | `1`                | 整数；每次改 `service.sh` 都加一，便于在设备上分清用的是哪一版       |
| `author`      | `AutoDroid`        | 产品名，不写个人身份                                                   |
| `description` | 上面的英文一行     | 说明只拉起服务、不开始任务；不写营销文案                               |

`versionCode` 从 1 开始。第一次安装后每次改脚本，`version` 和 `versionCode` 一起加；`module.prop` 不改的脚本修改不单独发版，直接覆盖并记录。

### 安装、更新、移除

安装前应用已经装好，`TaskForegroundService` 已在清单里，悬浮窗 appops 已按 PR15 的手工步骤允许。模块不负责这些前置条件。

安装：

```bash
adb -s <pixel-serial> shell rm -rf /data/local/tmp/autodroid_boot
adb -s <pixel-serial> push ../AutoDroid-magisk/autodroid_boot /data/local/tmp/autodroid_boot
adb -s <pixel-serial> shell su -c 'mkdir -p /data/adb/modules/autodroid_boot'
adb -s <pixel-serial> shell su -c 'cp /data/local/tmp/autodroid_boot/module.prop /data/local/tmp/autodroid_boot/service.sh /data/adb/modules/autodroid_boot/'
adb -s <pixel-serial> shell su -c 'chown 0:0 /data/adb/modules/autodroid_boot/module.prop /data/adb/modules/autodroid_boot/service.sh'
adb -s <pixel-serial> shell su -c 'chmod 0644 /data/adb/modules/autodroid_boot/module.prop'
adb -s <pixel-serial> shell su -c 'chmod 0755 /data/adb/modules/autodroid_boot/service.sh'
adb -s <pixel-serial> shell su -c 'ls -lZ /data/adb/modules/autodroid_boot'
adb -s <pixel-serial> reboot
```

- 文件属主是 `root:root`，`module.prop` 是 `0644`，`service.sh` 是 `0755`。Magisk 用 `sh` 执行 `service.sh`，可执行位不是唯一条件，但保持标准权限。
- 期望的 SELinux 标签是设备实际值 `u:object_r:system_file:s0`；记录实际标签时 `system_file` 和 `magisk_file` 都接受，不在脚本或安装步骤里做 `chcon` 或策略修改。标签只作为记录，只有重启后脚本没有执行（日志没有新的 `boot_script_start`）才判失败。
- 不用 `modules_update`，不用 `magisk --install-module`，也不通过 Magisk 应用安装。直接写入 `modules` 目录，重启后生效。
- 安装前先 `am force-stop com.autodroid.assistant`，确保重启后看到的进程不是安装前留下的。

更新：重复上面的 `push` 和 `cp`，覆盖两个文件；改过 `service.sh` 就把 `version` / `versionCode` 加一；重启后生效。更新不碰应用，不碰其他模块。

移除：

```bash
adb -s <pixel-serial> shell su -c 'rm -rf /data/adb/modules/autodroid_boot'
adb -s <pixel-serial> reboot
adb -s <pixel-serial> shell su -c 'ls /data/adb/modules'
```

- 先移除模块，再卸载应用。顺序反了会让脚本每次开机等满 `pm path` 的上限，虽然不会死循环，但会留下一个没有目标的开机脚本。
- 也可以只删 `service.sh` 保留 `module.prop`，开机路径同样清空；但 Magisk 模块列表里会留下空模块，最终仍要删整个目录。交付和回滚按删除整个目录处理。
- 不改其他模块目录，不用 `magisk --remove-modules`，不撤销应用的 Magisk 授权，不改 SELinux。

### `service.sh` 序列

Magisk 在 late_start service 阶段执行 `service.sh`；脚本不依赖这个时机，仍自己等 `sys.boot_completed=1`。脚本只做下面九步，顺序固定。所有等待都有次数上限，跑完就退出，不在后台留下进程。

| 步骤 | 条件或动作                                                                 | 上限 / 次数                              | 失败时                                       |
| ---- | -------------------------------------------------------------------------- | ---------------------------------------- | -------------------------------------------- |
| 1    | `#!/system/bin/sh`，设置 `PATH`，`umask 077`                                | 无                                       | 语法错误由 `sh -n` 在安装前拦住               |
| 2    | 打开 `/data/local/tmp/autodroid_boot.log`；超过 64 KiB 先清空；写 `boot_script_start` | 无                                       | 写不了也继续，设备检查会看到没有日志           |
| 3    | 等 `getprop sys.boot_completed` 等于 `1`                                   | 180 次，每次 `sleep 1`，最多约 180 秒     | 写 `result=boot_timeout`，退出                |
| 4    | 等 user 0 的凭据加密存储可用：`getprop sys.user.0.ce_available` 为 `true`（或 `1`），或 `dumpsys user` 含 `RUNNING_UNLOCKED` | 180 次，每次 `sleep 1`，最多约 180 秒 | 写 `result=user_timeout`，退出                |
| 5    | 等 `pm path com.autodroid.assistant` 输出以 `package:` 开头                 | 120 次，每次 `sleep 1`，最多约 120 秒     | 写 `result=package_timeout`，退出             |
| 6    | 读 `appops get com.autodroid.assistant SYSTEM_ALERT_WINDOW`，只匹配明确的 `allow`，并检查退出码 | 一次                                     | 写 `overlay=not_allowed`，继续                |
| 7    | 读 `dumpsys package` 里 `android.permission.RECORD_AUDIO: granted=true`      | 一次                                     | 写 `mic=not_granted`，继续                    |
| 8    | `am start-foreground-service --user 0 -n com.autodroid.assistant/com.autodroid.assistant.task.TaskForegroundService` | 一次                                     | 写 `start=am_error` 或 `start=am_missing`，退出 |
| 9    | 写 `result=done`，退出                                                      | 无                                       | 无                                           |

最坏情况是 180 秒加 180 秒加 120 秒，再加几条命令的时间，约 8 分钟。脚本不在这之后继续等，也不重试。

核心序列如下。具体整行在设备上核对后再定稿，尤其是 `am` 的 `--user` 选项、`appops get` 的输出格式和 `dumpsys package` 的权限行：

```sh
#!/system/bin/sh
PATH=/system/bin:/system/xbin
export PATH
umask 077

PACKAGE=com.autodroid.assistant
SERVICE_COMPONENT="$PACKAGE/$PACKAGE.task.TaskForegroundService"
LOG=/data/local/tmp/autodroid_boot.log
BOOT_WAIT_TRIES=180
USER_WAIT_TRIES=180
PACKAGE_WAIT_TRIES=120

log() { echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$LOG"; }

[ -f "$LOG" ] && [ "$(wc -c < "$LOG")" -gt 65536 ] && : > "$LOG"
log "boot_script_start"

i=0
while [ "$i" -lt "$BOOT_WAIT_TRIES" ]; do
  [ "$(getprop sys.boot_completed)" = "1" ] && break
  i=$((i + 1))
  sleep 1
done
[ "$(getprop sys.boot_completed)" = "1" ] || { log "result=boot_timeout waited=$i"; exit 0; }
log "boot_ready waited=$i"

i=0
user_state=
while [ "$i" -lt "$USER_WAIT_TRIES" ]; do
  ce_available=$(getprop sys.user.0.ce_available)
  if [ "$ce_available" = "1" ] || [ "$ce_available" = "true" ]; then
    user_state=ready
    break
  fi
  if dumpsys user 2>/dev/null | grep -q 'RUNNING_UNLOCKED'; then
    user_state=ready
    break
  fi
  i=$((i + 1))
  sleep 1
done
[ "$user_state" = "ready" ] || { log "result=user_timeout waited=$i"; exit 0; }
log "user_ready waited=$i"

i=0
package_path=
while [ "$i" -lt "$PACKAGE_WAIT_TRIES" ]; do
  package_path=$(pm path "$PACKAGE" 2>/dev/null)
  case "$package_path" in package:*) break ;; esac
  i=$((i + 1))
  sleep 1
done
case "$package_path" in
  package:*) log "package_ready waited=$i" ;;
  *) log "result=package_timeout waited=$i"; exit 0 ;;
esac

overlay_state=$(appops get "$PACKAGE" SYSTEM_ALERT_WINDOW 2>/dev/null)
overlay_exit=$?
overlay_mode=$(printf '%s\n' "$overlay_state" | sed -n 's/^SYSTEM_ALERT_WINDOW: \([a-zA-Z]*\).*/\1/p' | head -n 1)
if [ "$overlay_exit" -eq 0 ] && [ "$overlay_mode" = "allow" ]; then
  appops set "$PACKAGE" SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1
  appops_exit=$?
  if [ "$appops_exit" -eq 0 ]; then
    log "overlay=allow"
  else
    log "overlay=write_failed"
  fi
else
  log "overlay=not_allowed"
fi

if dumpsys package "$PACKAGE" 2>/dev/null | grep -q 'android.permission.RECORD_AUDIO: granted=true'; then
  pm grant "$PACKAGE" android.permission.RECORD_AUDIO >/dev/null 2>&1
  grant_exit=$?
  if [ "$grant_exit" -eq 0 ]; then
    log "mic=granted"
  else
    log "mic=grant_failed"
  fi
else
  log "mic=not_granted"
fi

if command -v am >/dev/null 2>&1; then
  am_output=$(am start-foreground-service --user 0 -n "$SERVICE_COMPONENT" 2>&1)
  am_exit=$?
  case "$am_output" in
    *Error*|*error*|*Exception*)
      log "start=am_error exit=$am_exit"
      log "result=start_failed"
      exit 0 ;;
    *) log "start=submitted exit=$am_exit" ;;
  esac
else
  log "start=am_missing"
  log "result=start_failed"
  exit 0
fi

log "result=done"
exit 0
```

几点说明：

- `getprop`、`pm`、`appops`、`dumpsys`、`am` 都在 `/system/bin`。`PATH` 先指到系统目录，避免 Magisk 的 busybox 里同名命令行为不同。
- `pm path` 找不到包时可能没有输出，也可能退出 0；循环只认 `package:` 开头的输出，不认退出码。
- `appops get` 只匹配 `SYSTEM_ALERT_WINDOW: allow`（后面可以跟 `;` 或行尾），并先检查 `appops get` 的退出码；非 0、`default`、`deny`、空输出都按未允许处理。未允许时脚本不写 `appops set`；已允许时只做一次幂等重写，`appops set` 非 0 时写 `overlay=write_failed`，不把它记成 `overlay=allow`。
- `dumpsys package` 的权限行按 Android 17 的实际输出核对。找不到 `RECORD_AUDIO` 或 `granted=true` 时只写 `mic=not_granted`，不调用 `pm grant`。已授予时执行一次 `pm grant` 并检查退出码，非 0 写 `mic=grant_failed`。语音不是开机的前提，没有麦克风权限也继续启动服务。
- `am` 只调用一次。`--user 0` 是候选；设备上的 `am` 不接受这个选项时去掉，默认当前用户就是 0。`-n` 用完整类名，不用 `.task.TaskForegroundService` 简写，减少展开歧义。
- 不传 `-a`、`--es`、`--ei` 或其他 extras。服务收到的启动意图没有动作、没有任务句子、没有过程名，`TaskEngine` 不会因此开始任务。
- 脚本不检查 `startForeground` 是否成功。系统会在 5 秒内抛出 `ForegroundServiceDidNotStartInTimeException` 或让服务崩溃；设备检查读 `dumpsys activity services` 和 `logcat` 判断，脚本只负责提交启动。
- 脚本不写 `while true`，不后台运行，不 `nohup`，不 `&`，启动后立即退出。进程消失后不再拉起；架构里的「可以再拉起来」是许可，不是本 PR 的要求，常驻重试循环 会留下一个长期 root shell 循环，不在本 PR 范围。
- 所有处理过的失败都以 `exit 0` 结束，结果写在日志里。Magisk 不根据退出码重试 `service.sh`；日志是唯一信号。

### 目标组件与清单同步

脚本启动的是 PR13 的 `TaskForegroundService`，完整组件名：

```text
com.autodroid.assistant/com.autodroid.assistant.task.TaskForegroundService
```

清单里的声明由 PR13 写成：

```xml
<service
    android:name=".task.TaskForegroundService"
    android:exported="false"
    android:foregroundServiceType="specialUse"
    android:stopWithTask="false">
</service>
```

同步规则只有一条：`service.sh` 里的 `PACKAGE` 和 `SERVICE_COMPONENT` 是两个常量，任何改包名、改服务类名或移动服务包的 PR，都必须在同一次改动里更新这两个常量。模块在应用仓库外，没有构建期检查，所以每次安装和每次应用升级后都做一次组件核对：

```bash
adb -s <pixel-serial> shell dumpsys package com.autodroid.assistant | grep -A 3 TaskForegroundService
```

`dumpsys package` 里能看到服务名，`am` 能解析同一个完整类名，才算同步。组件对不上时：

- 服务类不存在或改名：`am` 输出 `Error` 或 `Exception`，脚本写 `start=am_error`，不启动任何东西。不回退到 `am startservice`，也不改成启动 Activity。
- 包没安装：`pm path` 等待超时，脚本写 `result=package_timeout`，不安装应用，不重试。
- 包在但服务被禁用：`am` 报错，按服务缺失处理。
- 服务启动但 `startForeground` 失败：脚本看不出来；设备检查看到服务不是 `isForeground=true`、`logcat` 有前台服务异常，按失败处理，删除脚本。

PR17 的前置条件是 PR13 的服务能在没有任务时启动并构造通知，并且 PR15 已让它在悬浮球开启时保持空闲模式。它现在的职责是任务通知和停止，不持有 shell、不生成观察、不发模型请求；`onStartCommand` 不能调用 `TaskEngine.start`。如果实现时服务只允许在任务启动后构造通知，或者无任务时 `TaskStateTexts` 没有「空闲」文案，先改 PR13 / PR15，不能在本 PR 加第二个服务或另一套通知。

### 权限、SELinux 与 root

- Magisk 执行 `service.sh` 的身份是 root，域是 `u:r:magisk:s0`，与设备上 `adb shell su` 的域相同。脚本里的 `am` 是 Binder 调用，服务最终以 `com.autodroid.assistant` 的 uid 和它自己的 SELinux 域运行。root 在这里只提交启动，并幂等重写已经存在的 appops/权限；它不能把清单里没有的 `specialUse` 类型或通知权限变出来，`startForeground` 仍按应用清单和系统规则判定。
- 悬浮窗用 `appops`，不用 `pm grant`。脚本先读 `appops get` 并检查退出码，只有输出精确匹配 `SYSTEM_ALERT_WINDOW: allow` 时才执行一次 `appops set ... allow`；这一步不改变状态，只是把已有的允许再写一遍。读到 `default`、`deny`、空或 `appops get` 非 0 时，脚本不授权，只写 `overlay=not_allowed`；`appops set` 非 0 写 `overlay=write_failed`。第一次允许悬浮窗仍然是 PR15 的手工安装步骤，不是开机脚本的职责。
- 麦克风用 `pm grant`，只在 `RECORD_AUDIO` 已经 `granted=true` 时执行，并检查退出码。`RECORD_AUDIO` 由 PR16 声明和申请；PR17 只做幂等重写，不在开机时第一次授予。已经授予时 `pm grant` 在状态上是幂等的，非 0 写 `mic=grant_failed`；没有授予时脚本不调用，避免开机自动给应用加权限。语音不是开机的前提，PR16 没有安装时脚本也照常跑。
- 不写 `setenforce 0`，不写 `magiskpolicy --live`、`supolicy`、`sepolicy.rule`，不 `mount -o rw` 系统分区，不写 `system/`、`vendor/`、`product/`，不 `resetprop`，不改其他模块目录。
- 脚本不是特权来源：命令是固定的，目标组件是固定的，没有交互输入，没有对外暴露 shell，没有改 su 策略，没有给应用新增 Android 权限。应用自己的 root shell 来自 Magisk 的 Superuser 授权，和这个脚本无关；删掉脚本不会撤销授权，卸载应用也不会自动删脚本。
- 脚本会触发应用的正常启动流程，包括 `AutoDroidApp.onCreate` 里的 `DeviceProbe.check()` 和 `RootShell` 建立。这是「打开应用」同样会发生的事，不是脚本额外给的权限。Magisk 没有给应用授权时，探针按 `NoRoot` 处理，不重试。
- 开机后 `getenforce` 必须仍是 `Enforcing`；设备检查记录这一行。

### 日志

日志固定写到 `/data/local/tmp/autodroid_boot.log`，不写进应用私有目录，也不写进模块目录：

- 放在模块外面，删掉模块后旧日志还在，可以用来证明「移除后没有再开机拉起」。
- `umask 077`，文件属主 root，权限 0600；`adb shell cat` 读不到时用 `su -c cat`。
- 每次启动先检查大小，超过 64 KiB 直接清空；不按天滚动，不做第二份日志。
- 一行一个事件，只有时间戳和固定 token：`boot_script_start`、`boot_ready`、`user_ready`、`package_ready`、`overlay=allow`、`overlay=not_allowed`、`overlay=write_failed`、`mic=granted`、`mic=not_granted`、`mic=grant_failed`、`start=submitted`、`start=am_error`、`start=am_missing`、`result=done`、`result=start_failed`、`result=boot_timeout`、`result=user_timeout`、`result=package_timeout`。
- 不写 `dumpsys`、`am`、`pm` 的原始输出，不写通知正文、任务句子、屏幕文字、包路径、UID、序列号或密钥。日志不是应用的 `ops.jsonl`，不进任务页，不上传，也不作为第二套产品事件流。
- 一次开机最多一组行；移除模块后重启，最后一行的时间戳不变，也没有新的 `boot_script_start`。

### 失败与回滚

| 情况                         | 脚本行为                                      | 设备上的表现                                             | 处理                                                               |
| ---------------------------- | --------------------------------------------- | -------------------------------------------------------- | ------------------------------------------------------------------ |
| `sys.boot_completed` 不到 1  | 180 秒后写 `result=boot_timeout`，退出        | 没有进程、没有服务                                       | 记录；重启再试一次；仍失败则删脚本，不开机拉起                     |
| user 0 存储未解锁            | 180 秒后写 `result=user_timeout`，退出        | 没有进程、没有服务                                       | 记录；有安全锁设备检查锁屏后重试；仍失败则删除脚本，不绕过解锁       |
| 包不可见                     | 120 秒后写 `result=package_timeout`，退出     | 没有进程、没有服务                                       | 确认应用已安装；应用不装时不保留模块                               |
| 服务类缺失或被禁用           | `am` 报错，写 `start=am_error`，退出          | 没有服务；`dumpsys` 看不到 `TaskForegroundService`       | 核对清单和组件名；不换成 `am startservice` 或 Activity              |
| `am` 命令不存在              | 写 `start=am_missing`，退出                   | 没有服务                                                 | 检查系统 `am`；不改用别的启动方式                                  |
| `startForeground` 失败       | 脚本已提交启动，写 `start=submitted`          | 服务不是 `isForeground=true`，或进程崩溃，`logcat` 有异常 | 按架构失败处理：删除脚本，第三档不算完成；不换 FGS 类型、不绕过限制 |
| 悬浮窗未允许                 | 写 `overlay=not_allowed`，不授权，继续启动    | 进程和服务在，悬浮球不出现；设置页显示「未允许」         | 按 PR15 手工步骤先允许，再重测；不接受脚本自动授权                  |
| 悬浮窗已允许但重写失败       | 写 `overlay=write_failed`，继续               | 服务启动；悬浮窗状态可能仍是 `allow`                     | 记录并核对 `appops get` / `appops set`；不把写入失败记成已允许       |
| 麦克风未授予                 | 写 `mic=not_granted`，不授权，继续启动        | 进程和服务在，语音入口不可用                             | 语音不是开机前提；要语音就在应用设置里授予                          |
| 麦克风已授予但 `pm grant` 失败 | 写 `mic=grant_failed`，继续                  | 权限状态不变                                             | 记录；语音不是开机前提，不影响服务拉起                              |
| 模块被移除                   | 没有脚本执行                                  | 开机后没有进程、没有服务、日志没有新行                   | 回滚完成                                                           |
| 应用已卸载但模块还在         | 每次开机等满 120 秒（另加 user 等待），写 `result=package_timeout` | 没有服务，脚本在开机后多运行约 2 分钟以上                  | 先删模块再卸载应用；发现顺序反了就先删模块                         |
| 脚本语法错误                 | Magisk 执行失败，没有日志或只有 shell 错误    | 没有进程、没有服务                                       | 安装前 `sh -n`；设备上再 `su -c 'sh -n ...'`；修好后重装            |

回滚顺序：

1. 有任务在跑就先停止任务（任务页、通知栏或悬浮球）。
2. 删除 `/data/adb/modules/autodroid_boot`，或至少删除 `service.sh`。
3. 重启，确认没有 `autodroid_boot` 目录、没有 `TaskForegroundService`、日志没有新行。
4. 再卸载 `com.autodroid.assistant`。
5. 需要时删除 `/data/local/tmp/autodroid_boot.log`。

不撤销 Magisk 对应用的授权，不改其他模块，不切换默认输入法，不禁用 Scene，不碰证书桥和 Play Integrity Fork。

### 与 PR13、PR15、PR16 的接口

- PR13：`TaskForegroundService` 是唯一目标。脚本绕过 `TaskForegroundController.start()` 直接 `am` 启动服务；服务在 `onStartCommand` 里照常 `startForeground`，通知正文来自 `TaskStateTexts` 的「空闲」。没有任务时，通知上的「停止」按 PR13 的规则直接返回并 `stopSelf()`，这是使用者手动结束开机保持进程的入口，不产生任务、不写终态。PR17 不新增停止控制；第三档的紧急停止仍是 PR15 的悬浮球。
- PR13 在任务终态后默认调用 `TaskForegroundController.stop()` 停服务；PR15 在悬浮球开启且权限允许时让控制器进入空闲悬浮球模式，任务结束后不停止，服务继续持有进程。PR17 只负责开机拉起这个服务并让它进入同一模式，不新增应用代码；服务何时停止由使用者的「停止」动作或悬浮窗权限撤销决定。
- PR15：悬浮窗权限用 `appops`。脚本只读状态并在已经是 `allow` 时幂等重写，不创建窗口、不调用 `am start` 启动 Activity。悬浮球由应用进程里的 `FloatingBallController` 在 `AutoDroidApp.onCreate` 后挂上；脚本只负责让进程出现。开机时设备若还在锁屏，球可能到解锁后才可见，按设备检查记录。
- PR16：`RECORD_AUDIO` 由 PR16 声明和申请，`SpeechForegroundService` 不由脚本启动。PR17 只在 `RECORD_AUDIO` 已授予时幂等 `pm grant`（并检查退出码），不打开麦克风、不建识别器、不朗读。语音不是开机的前提，PR16 未实现时模块仍可工作。

## 关键实现

1. 在应用仓库外建目录 `/Users/pcy/Data/Projects/AutoDroid-magisk/autodroid_boot/`，只放 `module.prop` 和 `service.sh`；不把模块文件放进 `AutoDroid/`，也不提交到应用仓库。

2. 写 `module.prop`：六个字段按上表，`id=autodroid_boot` 与目录名一致，`version=1.0`、`versionCode=1`。不写 `api` 或其他字段。

3. 写 `service.sh`：按「`service.sh` 序列」的八步和核心序列实现；常量 `PACKAGE`、`SERVICE_COMPONENT`、`LOG`、两个等待上限放在文件顶部；`SERVICE_COMPONENT` 旁写一行注释说明必须与 `AndroidManifest.xml` 的 `.task.TaskForegroundService` 一致。

4. 本地静态检查：`sh -n service.sh`；有 `shellcheck` 就跑一遍，没有就记录「未安装，跳过」；检查目录里只有两个文件、没有 `.apk`；检查 `module.prop` 只有六个键、`id` 与目录名一致；检查脚本没有 `setenforce`、`magiskpolicy`、`supolicy`、`mount`、`resetprop`、`pm install`、`am start `（启动 Activity）、`input`、`uiautomator`、`screencap`、`SpeechRecognizer`、`http`、`curl`、`wget`、`while true`、`nohup`，也没有以 `&` 结尾的后台命令（`&&` 和 `2>&1` 不算）。

5. 安装到设备：按「安装、更新、移除」的 `push`、`cp`、`chown`、`chmod` 执行；`ls -lZ` 记录属主、权限和 SELinux 标签；在设备上再跑一次 `adb shell su -c 'sh -n /data/adb/modules/autodroid_boot/service.sh'`，确认 Android 的 `sh` 能解析。

6. 做第一次开机验证：先 `am force-stop com.autodroid.assistant`，记录 `pidof`、`ops.jsonl` 行数和最后几行、悬浮窗 appops、麦克风权限、通知列表、日志最后一行；`adb reboot`；等 `sys.boot_completed=1`；按「核心验证」逐条检查进程、服务、通知、无任务、日志、`getenforce`。

7. 做移除验证：`rm -rf /data/adb/modules/autodroid_boot`，重启，确认没有 `autodroid_boot` 目录、没有进程和服务、日志没有新的 `boot_script_start`；然后重新安装，再做一次开机验证；第二次拉起通过后再移除一次，确认仍不再拉起。

8. 做失败注入：临时把 `PACKAGE` 改成一个不存在的包名，重启，确认 120 秒后写 `result=package_timeout` 且没有进程；恢复后临时 `pm disable` 服务组件，重启，确认 `start=am_error` 且没有服务；每次恢复脚本、重启并确认正常拉起。`startForeground` 失败不在设备上强行制造，按 PR13 的 JVM 假状态测试和本 Plan 的失败判定处理。

9. 把安装、两次开机、两次移除、失败注入、恢复的结果写进本 Plan 的实施记录（实施后追加），只写通过/失败、固定 token 和命令；审计记录必须写完整 `am start-foreground-service` 整行（含或去掉 `--user 0` 的最终写法）、`appops get` / `appops set` 和 `pm grant` 整行、`module.prop` 的 `versionCode`，不粘贴 `dumpsys`、`logcat`、`ops.jsonl` 或通知原文；不提交模块文件，不提交设备输出。

## 核心验证

### 条件

- Pixel 8（shiba）已连接，系统 `CP3A.261005.005`，SDK 37，SELinux `Enforcing`，Magisk 已给 `com.autodroid.assistant` 授权。
- PR4 到 PR15 已按各自 Plan 实现并合并；PR16 若已合并，按它的麦克风权限状态记录，未合并也不阻止 PR17。`TaskForegroundService` 在清单里，`startForeground` 在 PR13 已验证；悬浮窗 appops 已按 PR15 允许；`RECORD_AUDIO` 和 `POST_NOTIFICATIONS` 的当前状态先记录，授予或不授予都不阻止开机拉起。应用重装后 appops 和运行时权限可能重置，验证前按 PR15 / PR16 重新设置并记录。
- 应用已安装（debug APK 即可），`run-as` 可读 `files/`；设备已解锁，通知栏收起；验证前先 `am force-stop`，确保开机后看到的进程来自脚本。目标设备按单用户验证，`--user 0` 就是设备主人；多用户不在本 PR 范围。
- 模块文件在本机 `/Users/pcy/Data/Projects/AutoDroid-magisk/autodroid_boot/`；设备上的 `adb shell su` 可用。
- 不假设 CI：本 Plan 不新增 Gradle 任务、仪器测试或 GitHub Actions，所有检查由实现者在本机与设备上手工执行并记录。

### 静态检查

| 检查             | 命令                                                                 | 预期                                                                 |
| ---------------- | -------------------------------------------------------------------- | -------------------------------------------------------------------- |
| 脚本语法         | `sh -n ../AutoDroid-magisk/autodroid_boot/service.sh`                                                   | 退出 0                                                               |
| shellcheck       | `command -v shellcheck && shellcheck ../AutoDroid-magisk/autodroid_boot/service.sh`                     | 没有 error；未安装就记录跳过，不因此判定失败                         |
| 模块结构         | `find ../AutoDroid-magisk/autodroid_boot -maxdepth 2 -type f`        | 只有 `module.prop` 和 `service.sh`；没有 APK、`system/`、`sepolicy.rule` |
| `module.prop`    | `cut -d= -f1 ../AutoDroid-magisk/autodroid_boot/module.prop`                                            | 恰好六行：`id`、`name`、`version`、`versionCode`、`author`、`description`；`id` 的值是 `autodroid_boot`；`versionCode` 是整数；没有 `api` |
| 禁用命令         | `grep -n -e setenforce -e magiskpolicy -e supolicy -e mount -e resetprop -e 'pm install' -e 'am start ' -e input -e uiautomator -e screencap -e SpeechRecognizer -e http -e curl -e wget -e 'while true' -e nohup ../AutoDroid-magisk/autodroid_boot/service.sh` | 没有匹配；`am start-foreground-service` 不算 `am start `（后面是 `-foreground`） |
| 后台符号         | `grep -nE '&[[:space:]]*$' ../AutoDroid-magisk/autodroid_boot/service.sh`                               | 没有匹配；`&&` 和 `2>&1` 不算后台运行                                   |
| 设备端语法       | `adb shell su -c 'sh -n /data/adb/modules/autodroid_boot/service.sh'` | 退出 0                                                               |
| 服务不启动任务   | 审查 `TaskForegroundService.onStartCommand` 和 `TaskEngine.start` 的调用点 | 服务只做 `startForeground`、通知和 `ACTION_STOP`；没有 `TaskEngine.start`、没有任务句子 |
| 文件属主与权限   | `adb shell su -c 'ls -lZ /data/adb/modules/autodroid_boot'`          | `root:root`；`0644` / `0755`；标签记录为 `u:object_r:system_file:s0` 或 `magisk_file`，不因此判失败 |
| 其他模块未变     | 安装前后 `adb shell su -c 'ls /data/adb/modules'`                    | 只多出 `autodroid_boot`，其他目录名不变                               |

### 设备检查

正常开机循环做两次；权限未授予循环单独做一次。每一次都从 `am force-stop com.autodroid.assistant` 开始，记录基线，再重启。

| 检查             | 操作                                                                 | 预期                                                                                                   |
| ---------------- | -------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------ |
| 基线             | `pidof`、`wc -l files/logs/ops.jsonl`、`tail -n 5`、`appops get`、`dumpsys package` 的 `RECORD_AUDIO` 和 `POST_NOTIFICATIONS`、`getprop sys.user.0.ce_available`、`dumpsys user`、日志最后一行、`dumpsys notification` 里的 AutoDroid 通知 | 进程为空；记录行数和最后一行；悬浮窗、麦克风、通知权限和 user 0 的 CE 状态已知；日志最后一行时间戳已知     |
| 重启             | `adb reboot`；`adb wait-for-device`；轮询 `getprop sys.boot_completed` | `sys.boot_completed=1`                                                                                  |
| user 状态        | 重启后查 `getprop sys.user.0.ce_available` 和 `dumpsys user`         | 记录 user 0 是否 `RUNNING_UNLOCKED`；正常循环日志应有 `user_ready`                                       |
| 锁屏阶段         | 不解锁，先查 `pidof` 和 `dumpsys activity services`                  | 记录进程和服务是否已经出现；若没有，记录为「解锁前未出现」；脚本在有安全锁设备上会等 CE 解锁，不把这一条单独判失败 |
| 服务与进程       | 解锁后再查 `pidof com.autodroid.assistant` 和 `dumpsys activity services com.autodroid.assistant` | 进程存在；`TaskForegroundService` 存在且 `isForeground=true`，类型是 `specialUse`；没有崩溃              |
| 前台服务时限     | `logcat -d -b crash`，以及过滤 `TaskForegroundService` 的主日志      | 没有 `ForegroundServiceDidNotStartInTimeException`、`SecurityException` 或 `ForegroundServiceStartNotAllowedException` |
| 停止后不拉起     | 开机拉起后点通知「停止」，等 60 秒；再 `am force-stop com.autodroid.assistant`，等 60 秒 | 进程和服务都不自动恢复；日志没有新的 `boot_script_start`；脚本没有常驻循环或重试；需要时由下一次开机重新拉起 |
| 通知             | `dumpsys notification --noredact` 过滤 `com.autodroid.assistant`      | `POST_NOTIFICATIONS` 已授予且系统通知未关闭时：渠道 `task`、通知 id 1、标题「AutoDroid 任务」、正文「空闲」、动作「停止」，没有任务句子、摘要或屏幕文字；未授予或关闭时只记录任务管理器 / `dumpsys` 是否可见，不判失败 |
| 没有任务         | 打开任务页；再看 `ops.jsonl` 行数和 `tail`                            | 任务页「空闲」；`ops.jsonl` 没有新的 `task:` 行，也没有模型、观察或动作行；通知正文仍是「空闲」；`operationLog.prune()` 可能减少旧行，行数变化不算新任务 |
| 悬浮窗           | `appops get com.autodroid.assistant SYSTEM_ALERT_WINDOW`；解锁后看屏幕；设置页看「悬浮窗」 | `allow`；脚本日志 `overlay=allow`；解锁后悬浮球出现（PR15）；脚本没有创建窗口的代码                       |
| 麦克风           | `dumpsys package com.autodroid.assistant` 的 `RECORD_AUDIO`；`dumpsys activity services` 里 `SpeechForegroundService` | 权限状态与基线一致；脚本日志 `mic=granted` 或 `mic=not_granted`；没有 `SpeechForegroundService`，没有麦克风指示 |
| SELinux          | `getenforce`                                                          | `Enforcing`                                                                                             |
| 日志             | `adb shell su -c 'cat /data/local/tmp/autodroid_boot.log'`            | 本次开机有 `boot_script_start`、`boot_ready`、`user_ready`、`package_ready`、`overlay=...`、`mic=...`、`start=submitted`、`result=done`；没有 `start_failed`、`am_missing`、`timeout`、`am_error`、`overlay=write_failed` 或 `mic=grant_failed` |
| 移除后重启       | `rm -rf /data/adb/modules/autodroid_boot`；重启；等 60 秒            | `ls /data/adb/modules` 没有 `autodroid_boot`；`pidof` 为空；`dumpsys` 没有 `TaskForegroundService`；日志最后一行时间戳不变，没有新的 `boot_script_start` |
| 第二次拉起       | 重新安装模块；重启；按上面的服务、通知、无任务、日志检查重跑          | 与第一次一致；说明结果可重复                                                                             |
| 第二次移除       | 再 `rm -rf` 模块；重启；等 60 秒                                      | 同第一次移除：没有目录、没有进程、没有服务、日志没有新行                                                   |

两次开机拉起和两次移除都通过后，重新安装模块并保持安装状态；下一次开机会按已验证的路径拉起。若 Owner 要求交付时不装模块，按「失败与回滚」的步骤删除。

### 权限未授予开机循环

先完成一次正常循环，确认悬浮窗 `allow`、`RECORD_AUDIO` 已授予，并记下 `POST_NOTIFICATIONS` 的基线。然后：

| 检查             | 操作                                                                 | 预期                                                                                                   |
| ---------------- | -------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------ |
| 撤销授权         | `am force-stop`；`appops set com.autodroid.assistant SYSTEM_ALERT_WINDOW deny`；`pm revoke com.autodroid.assistant android.permission.RECORD_AUDIO`；确认 `RECORD_AUDIO` 未授予 | `appops get` 为 `deny`；`dumpsys package` 的 `RECORD_AUDIO` 为 `granted=false`；`POST_NOTIFICATIONS` 与基线一致 |
| 重启与进程       | 重启，等 `sys.boot_completed=1`，再查 `pidof` 和 `dumpsys activity services` | 进程和 `TaskForegroundService` 仍出现且 `isForeground=true`；服务拉起不依赖这两个权限                     |
| 日志与权限       | 读 `/data/local/tmp/autodroid_boot.log`；再查 `appops get`、`dumpsys package` 的 `RECORD_AUDIO` 和 `POST_NOTIFICATIONS` | 日志有 `overlay=not_allowed`、`mic=not_granted`、`start=submitted`、`result=done`；权限仍是 `deny` / 未授予；`POST_NOTIFICATIONS` 与基线一致，脚本没有代授 |
| 恢复             | `appops set ... allow`；在应用设置或 `pm grant` 恢复麦克风；重启 | 日志回到 `overlay=allow`、`mic=granted`；正常拉起                                                     |

这一循环只验证脚本「未授予时不写」的分支；不允许脚本在开机时第一次授予悬浮窗或麦克风。

### 失败注入

| 注入             | 方法                                                                 | 预期                                                                                     | 恢复                                   |
| ---------------- | -------------------------------------------------------------------- | ---------------------------------------------------------------------------------------- | -------------------------------------- |
| 包缺失           | 临时把 `service.sh` 的 `PACKAGE` 改成 `com.autodroid.assistant.absent`；重启 | 120 秒后日志写 `result=package_timeout`；没有进程、没有服务；开机不受影响                   | 改回 `com.autodroid.assistant`；重启   |
| 服务缺失         | `pm disable com.autodroid.assistant/.task.TaskForegroundService`；重启 | `am` 报错，日志写 `start=am_error`；没有服务；没有回退到 `am startservice` 或 Activity      | `pm enable` 同一组件；重启             |
| 语法错误（可选） | 临时在 `service.sh` 加一行错误语法；重启                             | Magisk 日志有 shell 错误；没有进程、没有服务；设备检查能看到失败                           | 恢复脚本；`sh -n`；重启                |
| 移除             | `rm -rf` 模块；重启                                                   | 没有 `autodroid_boot`、没有进程、没有服务、日志没有新行                                    | 需要时重新安装                         |

包缺失和服务缺失各做一次即可；`startForeground` 失败不在设备上强行制造，PR13 的 `TaskForegroundControllerTest` 已用假状态覆盖启动失败，本 PR 只验证成功路径和「不是前台就判失败」的检查。

`pm disable` 的组件写法在 Android 17 上按设备 `pm` 帮助核对；如果只接受包名，就改成禁用整个包、验证 `am` 报错后再 `pm enable` 恢复。两种写法都只用于失败注入，不进入 `service.sh`。

### 命令

以下命令在应用仓库根目录执行，模块目录是它的同级 `../AutoDroid-magisk/autodroid_boot/`。

```bash
# 本地静态检查
sh -n ../AutoDroid-magisk/autodroid_boot/service.sh
command -v shellcheck && shellcheck ../AutoDroid-magisk/autodroid_boot/service.sh
find ../AutoDroid-magisk/autodroid_boot -maxdepth 2 -type f
cut -d= -f1 ../AutoDroid-magisk/autodroid_boot/module.prop

# 安装
adb -s <pixel-serial> shell rm -rf /data/local/tmp/autodroid_boot
adb -s <pixel-serial> push ../AutoDroid-magisk/autodroid_boot /data/local/tmp/autodroid_boot
adb -s <pixel-serial> shell su -c 'mkdir -p /data/adb/modules/autodroid_boot'
adb -s <pixel-serial> shell su -c 'cp /data/local/tmp/autodroid_boot/module.prop /data/local/tmp/autodroid_boot/service.sh /data/adb/modules/autodroid_boot/'
adb -s <pixel-serial> shell su -c 'chown 0:0 /data/adb/modules/autodroid_boot/module.prop /data/adb/modules/autodroid_boot/service.sh'
adb -s <pixel-serial> shell su -c 'chmod 0644 /data/adb/modules/autodroid_boot/module.prop'
adb -s <pixel-serial> shell su -c 'chmod 0755 /data/adb/modules/autodroid_boot/service.sh'
adb -s <pixel-serial> shell su -c 'ls -lZ /data/adb/modules/autodroid_boot'
adb -s <pixel-serial> shell su -c 'sh -n /data/adb/modules/autodroid_boot/service.sh'

# 开机检查
adb -s <pixel-serial> shell am force-stop com.autodroid.assistant
adb -s <pixel-serial> reboot
adb -s <pixel-serial> wait-for-device
adb -s <pixel-serial> shell getprop sys.boot_completed
adb -s <pixel-serial> shell getprop sys.user.0.ce_available
adb -s <pixel-serial> shell dumpsys user | grep RUNNING_UNLOCKED
adb -s <pixel-serial> shell pm path com.autodroid.assistant
adb -s <pixel-serial> shell pidof com.autodroid.assistant
adb -s <pixel-serial> shell dumpsys activity services com.autodroid.assistant | grep -A 12 TaskForegroundService
adb -s <pixel-serial> shell dumpsys notification --noredact | grep -A 20 com.autodroid.assistant
adb -s <pixel-serial> shell appops get com.autodroid.assistant SYSTEM_ALERT_WINDOW
adb -s <pixel-serial> shell dumpsys package com.autodroid.assistant | grep -A 3 RECORD_AUDIO
adb -s <pixel-serial> shell dumpsys package com.autodroid.assistant | grep -A 3 POST_NOTIFICATIONS
adb -s <pixel-serial> shell getenforce
adb -s <pixel-serial> shell logcat -d -b crash
adb -s <pixel-serial> shell su -c 'cat /data/local/tmp/autodroid_boot.log'
adb -s <pixel-serial> shell run-as com.autodroid.assistant tail -n 5 files/logs/ops.jsonl

# 移除
adb -s <pixel-serial> shell su -c 'rm -rf /data/adb/modules/autodroid_boot'
adb -s <pixel-serial> reboot
adb -s <pixel-serial> shell su -c 'ls /data/adb/modules'
```

`dumpsys` 的字段名、`notification --noredact` 是否支持、`logcat -b crash` 的段名、`ls -Z` 的输出在 Android 17 上按设备实际核对。命令只用来判断通过/失败，不把完整输出贴进 Plan 或提交到仓库。

### 失败判定

应用代码、清单、Gradle 或资源有任何改动；新增权限、`RECEIVE_BOOT_COMPLETED`、`service`、`receiver`、`provider`；模块里出现 APK、`system/`、`sepolicy.rule` 或其他模块文件；脚本启动 Activity、开始任务、传任务句子、调用 `TaskEngine.start`、请求模型、打开麦克风、启动 `SpeechForegroundService`、创建悬浮窗；脚本在未授予时执行 `appops set` 或 `pm grant`；脚本在 `user_timeout` 后仍继续启动服务；脚本使用 `setenforce 0`、`magiskpolicy`、`supolicy`、`mount`、`resetprop` 或改其他模块；出现无限循环、后台 `&`、`nohup`、常驻重试；`am` 使用 `startservice` 或启动 Activity 作为回退；组件名与清单不一致；两次开机解锁后有一次没有 `isForeground=true`；`logcat` 有前台服务启动异常；服务停止或进程被杀后脚本又自动拉起；移除模块后仍能开机拉起；日志出现通知正文、屏幕文字、包路径、UID、序列号或密钥；把 `dumpsys`、`logcat`、`ops.jsonl` 原文提交到仓库；新增 CI 或仪器测试；PR13 / PR15 / PR16 回归。任一条出现，PR17 都不算完成。

## 风险与决策

- **PR13 的服务能否在没有任务时启动，实现时要核对。** PR13 的 Plan 只写 `TaskEngine.start` 通过 `TaskForegroundController.start()` 启动服务；PR17 是从外部用 `am` 启动，没有任务。服务的 `onStartCommand` 按 PR13 的职责只 `startForeground` 和更新通知，不启动任务；PR15 又规定了悬浮球开启时的空闲模式，所以服务必须能在 `Idle` 构造通知。若实现只允许在任务启动后构造通知，先改 PR13 / PR15，不能在本 PR 加第二个服务或另一套通知。
- **开机后会出现任务通知的空闲状态。** 用 `TaskForegroundService` 做开机保持进程，服务没有任务时通知正文是「空闲」；PR15 在悬浮球开启时又让服务在任务结束后保持，所以这条通知会一直留到使用者按「停止」或撤销悬浮窗权限。这是第三档新增的用户可见行为，架构「交付与回滚」和「前台服务」段已经写明复用任务服务保持进程。本 Plan 接受这条通知，因为它仍是一个 `specialUse` 前台服务，没有第二个常驻服务。以后要改成无通知，需要另开应用层改动，不能在脚本里换一个组件。
- **第一次任务结束后，前台服务仍保持。** PR15 已把 PR13 的 `TaskForegroundController` 扩展为空闲悬浮球模式：悬浮球开启且权限允许时，任务终态后不 `stopSelf`，服务继续持有进程，通知正文回到「空闲」。PR17 只负责开机拉起这个服务；不再需要应用层保持，也不在脚本里做额外动作。
- **锁屏用户状态没有本机结论。** `sys.boot_completed=1` 可以在用户解锁之前成立；应用不是 direct-boot aware，`AutoDroidApp.onCreate` 会碰 `filesDir`，在凭据加密存储未解锁时可能启动失败或崩溃。脚本在 `boot_completed` 之后、`pm path` 之前等 user 0 的 CE 存储可用（`sys.user.0.ce_available` 为 `true`/`1` 或 `dumpsys user` 含 `RUNNING_UNLOCKED`），上限 180 秒，超时写 `result=user_timeout` 并按失败处理。设备检查会在锁屏阶段和解锁后各看一次；若服务在解锁后才出现，记录为「延迟拉起」，脚本本身已经等过；若 `am` 被拒绝且不会自动重试，PR17 不算完成。本 PR 不做 direct boot、不加 `directBootAware` 或新权限；解锁等待是脚本内的有界等待。
- **`am start-foreground-service` 从 Magisk 拉起前台服务未实测。** 架构 R12 已把它列为风险。可能遇到后台前台服务限制、`am` 语法差异或服务被拒绝；`TaskForegroundService` 是 `exported=false`，root 的 `am` 是否被允许启动也要实测。失败时脚本只写日志，不换 `am startservice`、不换 FGS 类型、不 `setenforce 0`；按第三档失败处理，删除脚本。设备检查里的 `ForegroundServiceStartNotAllowedException` 和 `ForegroundServiceDidNotStartInTimeException` 是明确的失败信号。
- **组件名靠手工同步。** 模块在应用仓库外，没有构建期检查。包名或 `TaskForegroundService` 改名后，脚本会 `am` 失败。本 Plan 用文件顶部两个常量和每次安装/升级后的 `dumpsys package` 核对来降低风险；不在应用里加自动生成脚本的构建步骤，也不把模块放进仓库。
- **`appops` / `pm grant` 的格式和「已授予」解释。** `appops get` 的输出、`dumpsys package` 的权限行在 Android 17 上要按设备核对。本 Plan 只在已经允许/已经授予时幂等重写，**不**在开机时第一次授予；`appops get` 精确匹配 `SYSTEM_ALERT_WINDOW: allow` 并检查退出码，`appops set` / `pm grant` 也检查退出码。脚本不读取、不授予 `POST_NOTIFICATIONS`；设备检查记录它的基线，并据此决定是否要求通知栏可见。架构「交付与回滚」和 Key Decision 17 已改成允许「已允许时幂等的 `appops set`、已授予时幂等的 `pm grant`」，开机不新增运行时权限；本 Plan 的条件式 `pm grant` 与之一致。只读的 `getprop`、`pm path`、`dumpsys` 不算授权动作。
- **模块文件的 SELinux 标签。** 手工 `cp` 到 `/data/adb/modules` 的标签按设备实际记录；设备实际是 `u:object_r:system_file:s0`，`system_file` 和 `magisk_file` 都接受。本 Plan 不手工 `chcon`、不改策略；只有重启后 `service.sh` 没有执行（日志没有新的 `boot_script_start`）才按第三档失败处理并删除脚本，标签本身不作为失败判定。
- **不实现进程消失后的再次拉起。** 架构写「脚本可以在进程消失后把服务再拉起来」，用的是「可以」。本 Plan 不做常驻重试：常驻循环会留下长期 root shell，和「没有无限循环」冲突。设备检查包含「点通知停止 / `am force-stop` 后等 60 秒」，预期进程和服务都不自动恢复，日志没有新的 `boot_script_start`。再次拉起需要单独设计有上限的重试或应用层 `START_STICKY`，不在开机脚本里加 `while true`。
- **`POST_NOTIFICATIONS` 由 PR13 声明和请求，PR16 只读状态。** 前台服务能启动，但通知权限或系统通知开关关闭时，通知可能只在任务管理器里出现，通知栏里没有「停止」。开机脚本不能授予运行时权限，所以开机后的空闲通知也受使用者是否已授予该权限影响。PR17 不申请、不代授，只在设备检查里记录通知是否可见。
- **模块版本手工维护，没有 CI。** `versionCode` 每次改脚本手动加一；模块不自动更新，应用升级也不会更新模块。包名或服务名变化时必须人工同步脚本；没有 GitHub Actions 或 Gradle 任务替这件事兜底。
- **开机等待会占用一个 root 进程最多约 8 分钟。** 等待有上限，不是常驻；最坏是 boot 180 秒 + user 180 秒 + package 120 秒。应用没安装且模块没删时，每次开机都会等满 2 分钟的 package 等待；有安全锁且一直不解锁时会先等满 user 180 秒。回滚顺序要求先删模块再卸载应用，正是为了避免这种情况。
- **模块不提供应用安装。** 模块没有 APK，不能代替 `adb install`；应用没安装时脚本只等待并退出。应用升级、签名变化、卸载都不会被模块感知，模块只认包名和服务名。
