# 为什么要等网络: 哔哩哔哩的"无网冷启动"死锁

## 现象

电视从待机唤醒后哔哩哔哩直接显示「加载失败，按OK键重试或检查网络连接」,
网络明明已经好了也不会自己恢复。

## 实测时间线 (2026-09-12, 09:34)

| 时刻 | 事件 | 证据 |
|------|------|------|
| 09:34:52.076 | 电视从待机恢复 | `android.system.suspend@1.0-service: success writing to /sys/power/state` |
| 09:34:53.4 | 网卡断开 | `wechat: ethernet:false`、`NetworkStatusReceiver: state: DISCONNECTED` |
| 09:34:53.1 | VIDAA 的 `AppSwitchManager` 就把哔哩哔哩拉起来了 | `AppSwitchManager: startAppActivity pkgName:com.xiaodianshi.tv.yst` |
| 09:34:54.7 | 哔哩哔哩 MainActivity 创建(冷启动) | `wm_on_create_called: [...MainActivity,performCreate]` |
| 09:34:54.3+ | 它把所有请求都判成"没网" | `chromium: net::ERR_INTERNET_DISCONNECTED`、`okhttp.dns: Unable to resolve host` |
| 09:34:56.9 | 系统在做 DNS 验证 | `resolv: Validation failed` |
| **09:34:58.2** | **网络才真正恢复** | `wechat: ethernet:true`、`hostAddress:192.168.1.162` |
| 09:34:58.7 | 它仍然在做"只用缓存"的请求 | `HTTP 504 Unsatisfiable Request (only-if-cached)` |
| 之后 10 分钟 | 一直不动, 停在错误页 | `uiautomator dump` 拿到 `加载失败，按OK键重试或检查网络连接` |

也就是说: **ROM 在唤醒后 1 秒就把哔哩哔哩冷启动, 而网卡要 5~6 秒后才恢复。**
哔哩哔哩启动时只读一次网络状态并且会缓存下来, 之后即使网络回来了也不再自查。

## 试过没用的办法

- 重新投递 MAIN intent(`FLAG_ACTIVITY_CLEAR_TOP|NEW_TASK`): 它是 `singleTask`
  (manifest 里 `android:launchMode="2"`), 只走 `onNewIntent`, 实测只重跑了
  `yst.splash.cost`, 收藏/推荐页依旧停在错误页。
- 等它自己恢复: 网络恢复后 10 分钟没有任何重试请求。

`am force-stop` + 重新启动后立刻正常(`uiautomator` 变成「多人在看 / 去看全集」),
所以**只有换进程才能恢复**。

## 看护怎么处理

1. **等**: `NetStatus.isOnline()` 要求默认网络同时具备 `NET_CAPABILITY_INTERNET`
   和 `NET_CAPABILITY_VALIDATED`(刚唤醒时后者要晚几秒才亮)。网络没就绪就不拉,
   最多等 2 分钟; 等不到也照拉, 不能把电视一直晾在桌面上。
2. **补**: 拉起之后网络才就绪的, 说明当初是"无网启动", 重启一次进程。
3. **盯**: 服务每个 tick 看一次网络。发现"断网窗口里哔哩哔哩进过前台"
   (`UsageStats` 的 `MOVE_TO_FOREGROUND` 时间戳 >= 断网开始时刻), 网络一恢复就
   重启它 —— 这条覆盖 ROM 自己拉起来的情况, 不依赖是看护拉的。
4. **唤醒直走重启**: 唤醒场景认定哔哩哔哩必定是"无网启动", 等网络就绪后直接重启。

重启手段(普通应用能做的就这么点): 先把桌面叫到前台让哔哩哔哩变成后台进程, 再用
`ActivityManager.killBackgroundProcesses()` 杀掉, 最后重新拉起。屏幕上会闪一下
桌面, 但这是唯一能让它"重新读一次网络"的办法。

## 最终解法: 让 ROM 唤醒时拉起看护, 而不是哔哩哔哩

唤醒日志里有现成的开关:

```
AppSwitchManager: needStartLauncherForStr for startUpSource :2304
AppSwitchManager: switchToAppForSTR for startUpSource :2304
AppSwitchManager: startAppActivity pkgName:com.awen.tvguard
```

这个 "startUpSource" 就是 system 设置 `settings_startup_source_custom_pkg_key`
(出厂/用户遥控器上用过哪个应用就是哪个)。把它改成 `com.awen.tvguard` 之后:

```
10:01:49.70  看护被唤醒拉起(没有可用网络), 等网络就绪后拉起哔哩哔哩
10:01:53.83  网络还没稳定就绪(有线/有互联网/已验证), 再等等
10:01:55.09  网络恢复(有线/有互联网/已验证), 断了 5 秒
10:01:58.85  已拉起哔哩哔哩
10:02:00.87  哔哩哔哩已在前台且网络就绪, 收工        (没有再重启进程)
```

哔哩哔哩完全没碰到断网窗口, 界面直接是正常内容。

### 两个只配当兜底的手段

1. **杀进程**: `killBackgroundProcesses()` 的阈值是 `ProcessList.SERVICE_ADJ = 500`
   (见 AOSP `ActivityManagerService.killBackgroundProcesses`), 而哔哩哔哩常年带着
   前台服务(`dumpsys activity oom` 里是 `fg +50 F/S/FGS`), adj 接近 0, 杀不动。
   实测只有它刚冷启动、前台服务还没起来时才偶尔能杀掉 —— 所以"断网窗口里起来的
   哔哩哔哩"这条恢复路径**不可靠**, 只能当兜底。
2. **重新投递 MAIN intent**: singleTask 只走 onNewIntent, 只重跑 splash, 无效。

另外注意: **ROM 在待机时会 force-stop 第三方应用**(`am_kill ... com.awen.tvguard`,
之后 `stopped=true`、闹钟与任务全部清空)。所以"看护活着监听唤醒"这套在按电源键
待机的场景下根本不成立, 必须靠上面那个 startUpSource 让 ROM 主动把看护拉起来。

### 网络就绪判断为什么要"连续 3 秒"

ROM reset 网卡时会先配一次、再清掉重配, 中间有一瞬间 `NET_CAPABILITY_VALIDATED`
是亮的(实测早 3.5 秒)。只查一次会被骗着在断网窗口里把哔哩哔哩拉起来, 所以
`BilibiliLauncher` 要求连续观察 `NETWORK_SETTLE_MS = 3000ms` 都就绪才动手。
