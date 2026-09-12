# 电视看护 (tv_boot_guard)

海信 VIDAA 电视 (Android 11, MT9653) 上的开机看护应用:

1. **开机/唤醒自启哔哩哔哩** —— 冷启动走开机广播, 从待机唤醒走服务自身的状态检测,
   两条路都会把 `com.xiaodianshi.tv.yst` 拉到前台并重试到成功。
2. **后台计时自动关机** —— 只累计亮屏时间, 默认 15 分钟, 到点关机;
   电视进入待机则计时复位, 下次亮屏重新计满。

计时、重试、关机都在后台服务里跑, 前台留给哔哩哔哩。

## 关机阈值

默认 15 分钟, 存在 SharedPreferences, 可在电视上直接改: 打开「电视看护」,
一排档位按钮 (5/10/15/20/30/45/60 分) 加 `-1/+1/+5` 微调, 遥控器方向键走位。
改动后自动重新计时。

命令行改法:

```bash
adb shell am start -n com.awen.tvguard/.MainActivity --ei limit_minutes 3
```

## 为什么关机要绕路

`android.permission.SHUTDOWN` 的 protectionLevel 是 `signature|privileged`,
普通签名的应用申请不到, `PowerManager.goToSleep()` 需要的 `DEVICE_POWER` 同理。
因此借用系统应用留出的公开入口, 逐级降级:

| 顺序 | 手段 | 说明 |
|------|------|------|
| 1 | 广播 `com.jamdeo.intent.CAN_TV_API_SHUTDOWN` | VIDAA 中间件 `com.jamdeo.tv.service`, 实测有效 |
| 2 | Activity `com.hisense.action.SCREEN_SHUTDOWN` | 海信系统设置的息屏页, 兜底 |
| 3 | `svc power shutdown` / `reboot -p` | 应用身份无权限, 仅作最后尝试 |

前两个入口都是从电视系统 APK 的 manifest 里确认过的: 均为 exported 且不校验权限。

## 这台电视上的四个坑 (都踩过了)

1. **ROM 会禁用第三方的开机接收器。**
   第一次开机收到 BOOT_COMPLETED 后 11 秒, `disabledComponents` 里就出现了
   `com.awen.tvguard.BootReceiver`, 之后再也收不到广播。
   解决: 电视上进「小聚助手 → 权限管理 / 启动管理」(`AppStartManagerActivity`),
   把「电视看护」打开 —— ROM 会写它自己的开机白名单, 之后接收器不再被禁用。

2. **Android 10+ 禁止后台启动界面, 判定依据是调用方自己的 targetSdk。**
   targetSdk >= 29 时拉起哔哩哔哩会被 `Abort background activity starts` 拦掉,
   日志里能直接看到。因此把 targetSdk 固定为 28 (见 AndroidManifest.xml)。

3. **`SYSTEM_ALERT_WINDOW` 这个豁免权限每次开机都被 ROM 重置成 `ignore`**,
   靠它走不通, 这也是最终选 targetSdk 28 而不是申请权限的原因。

4. **JobScheduler 周期任务的首次执行是从开机时刻起算的**, 实测开机 963 秒才醒,
   拿它当开机触发会迟到 16 分钟。所以改用「一次性 + `overrideDeadline(0)`」任务
   做开机触发 (实测开机 26~50 秒触发), 周期任务只当看门狗并负责补登记;
   一次性任务执行完会被系统回收, 由服务 tick 每 5 分钟补登记一次。

另外: 自动关机走的是**待机**而不是断电, 用户再按电源键不会发开机广播,
所以服务里专门检测「从待机唤醒」(连续两个 tick 检测不到亮屏, 或 tick 间隔异常)
来重新计时并拉起哔哩哔哩。

5. **ROM 会在待机时回收后台进程。** 实测看护服务被杀过一次(无崩溃日志),
   计时会因此中断。所以到点关机不靠进程活着: 开始计时时同时下一个
   `setExact(ELAPSED_REALTIME)` 闹钟, 由系统托管; 进程被杀也会被闹钟拉起来。
   计时的起点和心跳都写进 SharedPreferences, 服务重启后用心跳判断是"接着计"
   还是"被待机打断, 从头计"。

## 移除开机广告

海信的开机广告**不是安卓应用放的**, 是固件里的原生播放器 (日志 tag `BootAd`,
用 `libbootvideo.so` / `mstar.hardware.bootvideo` HAL 逐帧播), 所以禁用
`com.hisense.service.ad` 没用。素材和开关都在可写分区上, shell 权限就能改:

```bash
# 1. 广告素材改名(13.8 MB, 保留以便回滚)
adb shell mv /bootad/local/misc/third_party_fast_bootvideo.mp4 \
              /bootad/local/misc/third_party_fast_bootvideo.mp4.disabled

# 2. 广告时长属性归零
adb shell setprop persist.sys.video_advert_time 0
adb shell setprop persist.str.video_advert_time 0
```

`/bootad` 是 ext4 且挂载为 rw, `/bootad/local/misc/` 属主是 shell, 所以这两步
不需要 root。改完开机日志变成:

```
BootAd: check /bootad/local/misc/third_party_fast_bootanimation.zip ... failed
BootAd: No bootanimation.zip found.
BootAd: play MovieAnimation: /system/media/default_bootanimation.zip
```

即直接回落到原厂 logo 动画。回滚就是把文件名改回去、属性设回 16103。
注意系统 OTA 或重新启用广告应用后可能被写回来。

## 构建

不依赖 Gradle, 只用 Android SDK 自带的 `aapt2` / `d8` / `zipalign` / `apksigner`:

```bash
./build.sh            # 产物在 build/tv_boot_guard_1.0.apk
```

编译固定使用 JDK 17 (Android 需要 `android.jar` 作为 bootclasspath, JDK 27 已
不支持 `-source 8`)。可用 `JAVA_HOME_17` 环境变量覆盖路径。

## 安装与授权

```bash
adb connect 192.168.1.162:5555
adb install -r build/tv_boot_guard_1.0.apk
adb shell appops set com.awen.tvguard SYSTEM_ALERT_WINDOW allow   # 可选, 与 targetSdk 28 双保险
adb shell appops set com.awen.tvguard GET_USAGE_STATS allow       # 判断哔哩哔哩是否已在前台
adb shell am start -n com.awen.tvguard/.MainActivity              # 首次必须手动启动一次
```

首次手动启动是必须的: 处于 stopped 状态的应用收不到开机广播。
注意 `adb install -r` 会把 appop 重置, 重装后要重新授权。

## 调试

```bash
adb shell am broadcast -a android.intent.action.BOOT_COMPLETED    # 模拟开机(需白名单放行)
adb shell cmd jobscheduler run -f com.awen.tvguard 2002           # 手动跑开机任务
adb logcat -s TvGuard
```

这台电视有两个网络身份: 有线 `90:3c:1d:29:c1:2c` 拿 192.168.1.162,
Wi-Fi `bc:5c:17:06:55:5c` 拿 192.168.1.168, 连的时候注意是哪个。
