# 电视看护 (tv_boot_guard)

海信 VIDAA 电视 (Android 11) 上的看护应用:

1. **开机自启哔哩哔哩** —— 电视开机后延迟 8 秒拉起 `com.xiaodianshi.tv.yst`。
2. **开机计时自动关机** —— 累计亮屏时间到阈值(默认 15 分钟)后关机;
   电视进入待机则计时复位, 下次唤醒重新计满。

## 为什么关机要绕路

`android.permission.SHUTDOWN` 的 protectionLevel 是 `signature|privileged`,
普通签名的应用申请不到, `PowerManager.goToSleep()` 需要的 `DEVICE_POWER` 同理。
因此这里借用系统应用留出的公开入口, 逐级降级:

| 顺序 | 手段 | 说明 |
|------|------|------|
| 1 | 广播 `com.jamdeo.intent.CAN_TV_API_SHUTDOWN` | VIDAA 中间件 `com.jamdeo.tv.service`, 真正关机 |
| 2 | Activity `com.hisense.action.SCREEN_SHUTDOWN` | 海信系统设置的息屏页, 兜底 |
| 3 | `svc power shutdown` / `reboot -p` | 应用身份无权限, 仅作最后尝试 |

前两个入口都是从电视系统 APK 的 manifest 里确认过的: 均为 exported 且不校验权限。

## 构建

不依赖 Gradle, 只用 Android SDK 自带的 `aapt2` / `d8` / `zipalign` / `apksigner`:

```bash
./build.sh            # 产物在 build/tv_boot_guard_1.0.apk
```

编译固定使用 JDK 17 (Android 需要 `android.jar` 作为 bootclasspath, JDK 27 已
不支持 `-source 8`)。可用 `JAVA_HOME_17` 环境变量覆盖路径。

## 安装与授权

```bash
adb connect 192.168.1.168:5555
adb install -r build/tv_boot_guard_1.0.apk
adb shell appops set com.awen.tvguard SYSTEM_ALERT_WINDOW allow   # 允许后台拉起界面
adb shell appops set com.awen.tvguard GET_USAGE_STATS allow       # 允许判断当前前台应用
adb shell am start -n com.awen.tvguard/.MainActivity              # 首次必须手动启动一次
```

首次手动启动是必须的: 处于 stopped 状态的应用收不到开机广播。

## 调试

```bash
adb shell am broadcast -a android.intent.action.BOOT_COMPLETED    # 模拟开机, 不用真的重启
adb shell am start -n com.awen.tvguard/.MainActivity --ei limit_minutes 1   # 临时把阈值改成 1 分钟
adb logcat -s TvGuard
```

## 阈值

默认 15 分钟, 存在 SharedPreferences 里, 可通过上面的 `--ei limit_minutes`
参数或应用界面修改, 不需要重新打包。
