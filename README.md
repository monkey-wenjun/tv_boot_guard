# 电视看护 (tv_boot_guard)

给家里电视装的一道"门卫"：开机先答题、认字、闯关，通过之后才放行看动画；
看多久、什么时候能看，都由家长在手机上定。海信 VIDAA (Android 11, MT9653) 上实测可用。

> 仓库里的孩子名字是占位符（默认「小宇」）。真名在手机 / 云端配置里填，不进代码，
> 截图里的名字也是后期处理的。

| 认字页（手机拍电视） | 状态页（手机拍电视） |
|---|---|
| ![认字页](docs/screenshots/phone/study.jpg) | ![状态页](docs/screenshots/phone/status.jpg) |

更多界面（720p 模拟器实拍）：`docs/screenshots/2026-12/` —— 开机问答、认字页、
认字闯关（答对/答错）、通关、家长解锁（数学题/密码）。

主要功能:

0. **不开机自启动(2026-12-19, 机主定)** —— 看护不再在开机/待机唤醒时冒出来:
   没有 `BOOT_COMPLETED` 接收器, 持久化任务也撤了, 电视开机/唤醒就是普通地停在
   桌面(2026-12-19 起是 **Aerial** `app.orchard.tv`, 之前是 CleanYourTV `com.gathin.tvhome`)。之前"开机先撞一道启动页"让大人也没法用电视, 所以整条自启
   链路(含 199 巡检写唤醒首屏、180 秒反复顶页面)全部拆掉, 详见下面
   「看护不开机自启动 (2026-12-19)」。
1. **要看得动画得先打开看护** —— 孩子从桌面点「电视看护」→ 答开机三题 → 认字 →
   按"我学会啦" → 看护这时才把 `com.xiaodianshi.tv.yst` 拉到前台。
   他要是直接从桌面点开哔哩哔哩, 由 `AdSkipService`(无障碍服务, 系统开机就绑好,
   不需要应用自启)看到哔哩哔哩的窗口事件就把看护服务叫回来, 下一拍照常拦。
   **拉起之前会等网络真正连通**, 见下面「为什么要等网络」。
0. **开机先问三道题(2026-10-02)** —— 每次进入系统第一屏是 `HabitQuizActivity`:
   ① 请问你今天吃完早饭了吗？ ② 请问你刷牙了吗？ ③ 请问现在到上学时间了吗？
   三道都答「是」才进认字页; 答「没有」就停在那一题, 按钮锁
   `study_wait_seconds`(默认 60 秒)并提示先去把事做了 —— 也就是"回答没有就不允许进入"。
   长按 OK 5 秒是家长入口(直接回桌面, 现在是 Aerial; `Desktop.goHome` 依次试
   Aerial → CleanYourTV → 聚好看, 绝不发裸 `CATEGORY_HOME` 让系统挑中哔哩哔哩)。答的内容会进状态上报, 家长看得到。
   **第③题只在上学时段问**(2026-10-20 修): 之前只看 `school_end`(16 点)不看
   `school_start`, 结果 7 点开机也问, 孩子答"还没到上学时间"这种实话反而被锁 60 秒
   —— 而禁看时段那时还没开始, 压根不该拦。现在只有正落在上学时段里才问第③题,
   时段关掉(`start >= end`)时整天都不问。
0.5 **禁看时段(2026-10-02)** —— 「早上上学以后要上学」+「晚上 20 点以后不许看」,
   默认 **周一到周五 08:30–16:00**(机主 2026-10-20 从 8 点改成 8 点半)和
   **每天 20:00–24:00** 两段禁看, 命中就停在
   提示页("该上学啦 / 该睡觉啦"+倒计时+家长解锁)。时段和"只在工作日生效"都能从
   手机改:

   ```bash
   curl -X POST "http://<电视>:8799/config?token=awen-tv-guard&school_start=8:30&school_end=16&school_weekdays=1&night_start=20&night_end=24"
   # start >= end 表示把这条关掉; 起止写 "16"(整点)或 "8:30"(带分钟)都行
   ```

   家长在提示页上解锁(数学题+密码)后 30 分钟内这两条也不拦 —— 家长自己要看清净。
0.6 **节假日不上学(2026-10-03)** —— 上学那条不只看周几, 还看 `assets/holidays.txt`
   (和手机 ROM 同一份 NateScarlet/holiday-cn 数据, 含调休补课): 法定节假日当天
   不拦、也不弹"该上学啦"; 调休补课的日子(表里 `work`)周末照样算上学日。开机问答
   也跟着少问"上学时间"那道题。表每年国务院发通知后更新: 重新跑
   `awen-rom/scripts/gen-holidays.sh`, 用它生成的
   `vendor/awen/data/holidays.txt` 覆盖本仓库的 `assets/holidays.txt` 再打包。
   自检: `tools/check-holidays.sh`(纯 Java 跑判断逻辑, 有 APK 时顺带确认表打进了包)。
2. **单次计时自动关机** —— 只累计亮屏时间, 默认 15 分钟, **到点立刻弹遮罩提示页
   并倒计时**默认 5 分钟后关机**(2026-10-02 改; 之前是 10 秒), 家长可以在这段时间里
   解锁); 电视进入待机则计时复位, 下次亮屏重新计满。
3. **当日累计上限** —— 同一天里累计亮屏时间默认不超过 30 分钟, 跨过零点自动清零,
   用完同样停在提示页倒计时(2026-10-02 前是直接关机), 用来卡"一天只能看半小时"。

### 到点提示页: 倒计时关机 + 家长解锁 (2026-10-02)

机主原话: "到点了别自动关机, 我自己想用都用不了, 直接停那个页面好了" →
当天又补成 "倒计时 5 分钟关机, 可以输入家长密码解锁, 随机出一道数学题填答案"。

- 到点(单次用完 / 今日用完 / 还在休息间隔 / 唤醒时就不允许看)一律**不再立刻关机**:
  把提示页停在前台, 上面写原因 + `还剩 M:SS 后关机`, 倒计时归零才走原来的关机流程
  (VIDAA 广播 → `svc power shutdown`/`reboot -p` → 海信息屏页)。倒计时长短可配
  (`Prefs.blockCountdownSeconds`, 默认 300 秒)。
- 提示页上有 **家长解锁** 按钮(电视上按遥控器【确定】也行): 先答**一道随机数学题**
  (两位数×一位数 / 三位数加减两位数, 每次换题), 答对再输**家长密码**, 就放行 30 分钟
  (期间不计时、不拦, 也不开始休息间隔)。连错 3 次自动关掉面板, 倒计时继续。
  2026-10-04 修的坑: 这台遥控器**没有数字键**(实测只发方向/频道/星号), 家长只能用
  屏幕键盘 —— 所以【确定】必须先给焦点上的按钮(焦点在数字上=输入这个数字, 在"确定"上
  才提交)。之前一律把【确定】当提交, 焦点压在数字上也输不进去, 面板永远卡在"先填答案"。
  2026-10-08 机主要求"输满就提交": 位数够了(数学题=答案位数 2~3 位, 密码=家长设的
  位数, 默认 4 位)就自动提交, 不用再用方向键挪到「确定」; 位数不够时【确定】照旧可用。
- 家长密码存在 prefs (`parent_password`), 默认 **2468**; 改法:
  `adb shell am start -n com.awen.tvguard/.MainActivity --es parent_password 1234`
  (还有 `--ei parent_pass_minutes 30`、`--ei block_countdown_seconds 300`)。
- 提示页锁键: 只放行电源键和面板里要用的键, 其余吞掉; 面板开着时关机倒计时暂停
  (最多 5 分钟, 免得孩子开着面板一直躲)。家长从手机把额度放开、把这一次的休息清掉
  (`tools/clear-cooldown.sh`)、电视待机、或过零点, 都会自动解除停页并照常拉起
  哔哩哔哩。**休息间隔设成 0 分钟时**"这一轮看完了"照常停页, 不会因为"没有休息要求"
  就自己放行(2026-10-04 修的: 以前会每看完一轮闪一下接着看, 单次额度等于白设)。
- 家长自己发起的关机(调试指令 `--ez shutdown_now true`)仍然真关, 那条路不给解锁。

## 界面 (2026-12 重做)

四个界面按 `design/index.html` 重画了一遍（那是个可以直接在浏览器里按方向键试玩的
设计稿，10 屏 1920×1080 画布，含配色/字号/焦点规范）：

| 页面 | 类 | 新版面 |
|------|----|--------|
| 开机问答 | `HabitQuizActivity` | 顶栏 + 问候 + 进度点 + 问题卡；答「没有」时选项变灰、多一条倒计时 |
| 认字页 | `MainActivity.buildGateSection` | 左米字格笔顺 / 右大字+拼音+笔顺药丸+例句 / 底部「我学会啦」行动条 |
| 认字闯关 | `StudyQuizActivity` | 三步进度 + 圆形重听键 + 161dp 大字方块 + 居中的通关页 |
| 到点提示 | `NoticeActivity` | 月亮 + 大字标题 + 大倒计时（mm:ss）+ 次要位置的家长解锁 + 两步面板 |
| 状态页 | `MainActivity.buildStatusSection` | 三张指标卡 + 明细行（含「读音」自检） |

几条硬规则：

- **焦点**：只有遥控器，孩子坐 3 米外。所有可点元素聚焦时换亮色底 + 柠檬描边 +
  放大 1.045，`Ui.candyButton/optionCard/attachFocus` 统一处理。
- **尺寸**：设计稿里的 px 数值 / 2 就是这里的 dp/sp（`Theme.dip` / `Theme.sp`），
  720p 和 1080p 电视上比例一致。
- **选项卡的字号不写死**（1.2.18 改）：「看字选拼音」那一题的选项是 `xióng` / `shěn`
  这种拼音，原来是"超过两个字符就 17sp"，三米外看成一个点（机主反馈"拼音的答题卡
  字体太小"）。现在拼音卡改成横卡（最宽 262dp，按屏宽四等分算），字号用
  `Ui.fitText` 按卡片实宽实高量出来（上限 78sp、下限 44sp）；单个汉字仍是
  161dp 大方块 101sp。
- 界面上的字、按钮逻辑、锁键、计时都没动，只换了画法和排版。
- 截图：`docs/screenshots/phone/`（手机拍电视）+ `docs/screenshots/2026-12/`
  （720p AVD 实拍：habit / study / quiz / quiz-right / pass / unlock-math / unlock-password）。

## 认字页 (每天一个字)

孩子要认的今天的字摆在第一屏, 认完、按"我学会啦"才给看哔哩哔哩。页面上除了大字, 还有:

- **笔顺动画**: 左边一格一笔一笔把字写出来, 正在写的那一笔高亮, 笔尖停在写到的地方;
- **笔画名**: "共 6 画：撇点 撇 横 横撇 竖钩 横"(按笔顺排);
- **拼音 + 声调**: "hǎo　第三声";
- **听读音**: 调系统 TTS 念一遍。电视上没装中文语音包时按钮会变成"电视没有中文语音包",
  不让孩子按了没反应。

字数据不进仓库, 构建前生成一次(见 `tools/hanzi/README.md`, 里面写了数据来源与许可证):

```bash
node tools/hanzi/gen-hanzi.mjs     # 6811 个常用字, 约 19MB → APK 里压到 ~10MB
```

冷门字(家长自己导入的生僻字)没有数据时不显示笔顺块, 只留大字, 不影响认字流程。

笔画多的字(熊 14 画、鹅 12 画)有三个专门的坑, 1.2.18 一起修了:

- **笔画名换成行排**: 原来是一整条 `LinearLayout` 塞进 `HorizontalScrollView`,
  14 个药丸一千多 dp 直接顶出卡片右边界, 而遥控器滚不动(没有焦点可滚) →
  改成 `FlowView`, 一行装不下自己换行; 超过 12 画时药丸字号和左右内边距自动收小。
- **大字按格子实宽缩**: 认字页右边的「熊」以前写死 128sp, 宽字在电视字体里会切边,
  现在格子给到 190dp 并用 `Ui.fitText` 量真实宽度往回缩(下限 88sp)。
- **笔顺动画按实际墨迹缩放**: makemeahanzi 的坐标是字体 em 框, 点画会写到 0~1024
  之外(熊的四点底到 y=-32), 以前按固定 1024 缩放, 笔画会顶出米字格; 现在缩放取
  「墨迹 ∪ 名义方框」, 墨迹中心对到格子中心。

计时、重试、关机都在后台服务里跑, 前台留给哔哩哔哩。

## 看护不开机自启动 (2026-12-19)

机主原话: "电视看护助手不要设置为开机自启动…电视开机停留在启动界面"。
以前开机第一屏必是看护(开机广播 + 持久化任务 + 199 巡检写唤醒首屏 + 180 秒反复顶
页面), 大人想开个电视也得先过一道认字页。现在这些全部拆掉:

| 原来的路 | 现在 |
|---|---|
| `BootReceiver` 收 `BOOT_COMPLETED` | 接收器删掉, 清单里连 `RECEIVE_BOOT_COMPLETED` 都不申请了 |
| `BootJobScheduler` 的持久化一次性任务 2002(`overrideDeadline(0)`, 实测开机 26~50 秒触发) | 删掉。看门狗任务 2001 保留但**不再** `setPersisted`, 重启后不在册 |
| `GuardService.watchBootPage` 开机 180 秒内反复把看护页顶到前台 | 删掉, 服务不再有"顶页面"这件事 |
| 待机唤醒识别到之后 `armGate` + 拉起哔哩哔哩 | 只把这一轮计时归零, 画面不动 |
| 199 巡检把 `settings_startup_source_custom_pkg_key` 写回看护、必要时 `am start` 看护页 | 写回**桌面** `com.gathin.tvhome`; 抢画面那条去掉, 只留补授权 |

电视上的开关(已经这么设了):

```bash
adb shell settings put system settings_startup_source_custom_pkg_key com.gathin.tvhome
adb shell cmd jobscheduler cancel com.awen.tvguard 2001   # 清掉旧版遗留的持久化任务
adb shell cmd jobscheduler cancel com.awen.tvguard 2002
```

看护什么时候才跑: ① 有人打开它(`MainActivity`); ② 哔哩哔哩出现窗口事件
(`AdSkipService.wakeGuard` 顺手 `GuardService.start`)。所以计时、额度、到点提示页、
"按主页键跑掉被抓回"这些**在会话期间照常**, 只是不会再自己冒出来。

代价(知道就好):

- 电视开机后没人打开看护、也没人点开哔哩哔哩时, 199 的巡检**补不起服务**
  (2001 不在册), 手机 App 的局域网模式(直连电视 `:8799`)这时也连不上 —— 走云端
  (`tvguard.awen.me`)那条不受影响, 孩子一开电视/一开看护就都活了。
- 开机时正在放的东西不会被看护接管: 想看动画必须先过看护这一道。
- 想要"开机先认字再给看", 把上面那条 `settings put` 改回 `com.awen.tvguard`
  并恢复旧版 APK 即可(git 历史里 `BootStartup.java` / `BootJobScheduler.java`)。

## 唤醒时不能撞上断网窗口 (关键)

海信 ROM 每次从待机恢复都会**先 reset 一次网卡**(`native_reset_ethernet_interface`),
实测要 5~6 秒才恢复; 而它在恢复后 **0.1 秒**就照着
`system` 设置 `settings_startup_source_custom_pkg_key` 去冷启动"上次那个应用"。
如果那个应用是哔哩哔哩, 它就会在没网的状态下启动并把"没网"缓存下来, 之后停在
「加载失败，按OK键重试或检查网络连接」—— 详见 [docs/network-race.md](docs/network-race.md)。

以前的解法是把这一项指向看护(ROM 唤醒先拉看护, 看护等网络稳了再拉哔哩哔哩),
但那正是"开机停留在启动界面"的来源, 2026-12-19 已按机主要求改成指向**桌面**。
断网窗口这条改用被动兜: 看护服务被唤醒/被 `AdSkipService` 叫起来之后,
`GuardService.trackNetwork` 会记下断网窗口, 网络一通就看一眼哔哩哔哩是不是在
没网的时候起来的, 是就重启它一次:

```
ROM 恢复 -> 进桌面(不拉应用) -> 孩子自己点开哔哩哔哩
        -> 若此刻网络未就绪: 看护把"起来过"记下来, NET_CAPABILITY_VALIDATED
           连续 3 秒稳定后重启哔哩哔哩一次
```

这条只能在 adb / 电视自己的设置界面写: 普通应用写 system 设置会被
`SettingsProvider.enforceRestrictedSystemSettingsMutationForCallingPackage` 挡掉
(只放行 `Settings.System.PUBLIC_SETTINGS`, targetSdk > 22 直接抛异常), 所以看护
里只做核对和提示(状态页那行现在显示「唤醒启动项: 电视桌面 ✓」, 还指着看护就标红
提示改回桌面)。

## 关机阈值

两套阈值都放在 SharedPreferences, 可在电视上直接改: 打开「电视看护」, 遥控器
方向键走位。

- **单次**: 默认 15 分钟, 档位 5/10/15/20/30/45/60 分, 加 `-1/+1/+5` 微调。
  改动后自动重新计时(否则从 30 分调到 5 分时会立刻触发关机)。
- **每日累计**: 默认 30 分钟, 档位 15/20/30/45/60/90 分, 加 `-5/+5`, 另有「不限」。
  改它不会影响单次计时, 只会重新登记关机闹钟。界面上有「清零今日累计」。

每日累计只累加真正亮屏的时间, 并且按 tick 上限截断(进程被挂起的那段时间不算),
数值存在 SharedPreferences 里, 待机、进程被杀都不会丢, 只有本地日期跨天时归零。
关机闹钟按"单次剩余"和"当日剩余"里更近的那个登记, 所以进程被杀也关得掉。

命令行改法:

```bash
adb shell am start -n com.awen.tvguard/.MainActivity --ei limit_minutes 3
```

## 观看中按主页键会被抓回来

HOME 是系统级按键, 应用只能吞掉自己界面里的按键 (认字页里连"返回"都进不来),
拦不住遥控器的 HOME。所以走"抓回来"这条路:

```
每个 tick(5 秒) 看一眼前台 -> 不是哔哩哔哩 -> 回桌面 -> killBackgroundProcesses
-> 重新冷启动哔哩哔哩
```

两个必须注意的点 (都是实测踩出来的):

- **前提是 `SYSTEM_ALERT_WINDOW=allow`** (见上面第 3 条坑)。没有它, 那个
  `startActivity` 会被 ROM 静默丢弃, 日志里只有一条 `Abort background activity
  starts`, 表面上"拉起了"其实什么都没发生。
- **拉回之后要压住 25 秒冷却 + 20 秒稳定期**。冷启动的十几秒里前台还挂在桌面上,
  只看一眼就解除冷却会变成"刚拉起来又被杀掉"的循环 (实测每 5 秒杀一次,
  哔哩哔哩永远起不来)。所以 `GuardService` 里要等哔哩哔哩连续待住 20 秒
  才认为拉回成功、允许下一次拉回。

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

> 2026-12-19 看护取消开机自启动之后, 第 1/4/6 条里的"开机第一屏"相关的坑不再是
> 待解决问题, 但它们解释了**为什么**这条路在这台 ROM 上必须绕: 记录留着, 别再往回改。

1. **ROM 会禁用第三方的开机接收器。**
   第一次开机收到 BOOT_COMPLETED 后 11 秒, `disabledComponents` 里就出现了
   `com.awen.tvguard.BootReceiver`, 之后再也收不到广播。
   解决: 电视上进「小聚助手 → 权限管理 / 启动管理」(`AppStartManagerActivity`),
   把「电视看护」打开 —— ROM 会写它自己的开机白名单, 之后接收器不再被禁用。
   (现在看护已不注册 `BootReceiver`, 这一条只作历史保留; 「小聚助手」里那个开关
   关不关都不影响现在的行为。)

2. **后台启动界面会被 ROM 拦掉, 而且这里的判定跟 targetSdk 无关。**
   一般 Android 10+ 的规则是「targetSdk >= 29 才拦」, 所以最初把 targetSdk 固定
   成 28 (见 AndroidManifest.xml)。但实测 (2026-09-12) 这台 ROM 照样拦:
   targetSdk=28 的看护服务发起的 `startActivity` 一样打日志
   `Abort background activity starts from <uid>`, 界面纹丝不动 ——
   表现为「按主页键跑掉了就再也拉不回哔哩哔哩」。
   唯一验证可行的豁免是第 3 条的 `SYSTEM_ALERT_WINDOW`。

3. **`SYSTEM_ALERT_WINDOW` 是让后台能拉起界面的唯一开关, 但会被 ROM 重置。**
   实测 `appops set com.awen.tvguard SYSTEM_ALERT_WINDOW allow` 之后, 上面那条
   `Abort background activity starts` 立刻消失, 按主页键 12 秒内就被抓回哔哩哔哩;
   而在它被复位成 `ignore` 的状态下同一个动作只会打印一条 Abort 日志、什么也不发生。
   ROM 会在开机/重装后把它退回 `ignore`, 所以这条要跟第 1 条的开机白名单一起,
   在每次开机后重新授予 —— 靠 199 上的巡检守护周期补
   (见下节「巡检看门狗」), 长期做法是 root 后用 Magisk `service.sh`
  开机执行一次 `appops set ...`。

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

6. **冷启动(完全断电后再开机)的第一屏要靠 199 上的巡检守护补授权。**
   待机唤醒走的是 ROM 自己的「唤醒首屏」设置(`settings_startup_source_custom_pkg_key`),
   实测会把看护页拉起来; 但冷启动时看护自己发起的 `startActivity` 会被系统
   静默丢掉 —— 日志里只有一条
   `Background activity start ... isBgStartWhitelisted: false`, 电视停在 VIDAA 桌面
   (2026-09-15 08:00 又实测了一次)。根子是 `SYSTEM_ALERT_WINDOW` 被 ROM 复位成
   `ignore`, 而它是"后台能拉起界面"的唯一豁免。看护在开机后 23~50 秒开始顶页面
   (`BOOT_PAGE_WATCH_MS` = 180 秒窗口), 199 上的巡检守护每 10 秒补一次授权
   (见下节), adb 一上线十几秒内就把 allow 补回来, 看护那次重试落在窗口里 ——
   所以冷启动能不能自动进看护页, **取决于 199 上的巡检守护在不在跑**。
   2026-11-08 起不再把看护登记成 HOME: 探针版加过 HOME 过滤器, 结果和
   CleanYourTV (`com.gathin.tvhome`) 抢桌面, 开机弹「把看护助手设为主页」,
   选错还会落到 VIDAA 自带的语音搜索首页。现在看护只保留 LAUNCHER; 系统主页
   2026-10~12 给 CleanYourTV, **2026-12-19 起换成 Aerial**(`app.orchard.tv`)——
   海信这台只认私有属性 `persist.vt.use_home_pkg` / `persist.sys.boot.source_pkg`
   (原值存在 `settings global aerial_vt_home_pkg` / `aerial_boot_source_pkg`,
   Aerial 自己的 `tools/restore.sh` 靠它还原); 看护已不自启, 也就没有"冷启动补顶"了。

## 巡检看门狗 (无 root 的授权自愈)

上面第 2/3/6 条的根子都是"ROM 开机时复位授权": 复位之后冷启动第一屏进不来、
按主页键抓回失效, 孩子就能绕过认字页。靠人记得每次开机补 `appops` 不现实,
所以 199 上常驻一个巡检守护 —— **cron 那一行只负责保活, 真正干活的是
`daemon` 循环**(每 10 秒一轮):

```
* * * * * /home/wenjun/tv-boot-check/tv-boot-check.sh keepalive-grant >/dev/null 2>&1
```

电视亮屏时它每轮做三件事, 全部幂等:

1. **补授权**: `SYSTEM_ALERT_WINDOW=allow` + `GET_USAGE_STATS=allow`
   (ROM 开机复位 → 十几秒内补回, "抓回哔哩哔哩"和到点提示页才起得来);
2. **写回唤醒启动项**: `settings put system settings_startup_source_custom_pkg_key
   app.orchard.tv` (`HOME_PKG`, 换桌面只改这一个变量) —— 2026-12-19 起写的是**桌面**
   而不是看护(看护不再开机自启),
   ROM 会按"遥控器最近用过的应用"改写它, 周期写回防漂移;
3. **巡检前台**: 看护进程被杀就用 2001 任务补起 GuardService; **不再** `am start`
   把看护页顶到前台(那条按机主要求删掉了, 现在只记一行日志)。

⚠️ 第 3 条里"`am start` 把看护页拉回前台"只在 `keepalive` / `daemon` 下做;
`keepalive-grant` / `daemon-grant` 是**只补授权、不抢画面**(看护服务被杀照样补起,
只是不动屏幕)。机主 2026-10-10 嫌"大人用电视时被抢画面"把整条 cron 注释掉了,
结果 19 天没人补授权: 角标挂不出来、到点提示页的 `startActivity` 被系统按
"Abort background activity starts" 丢弃, 孩子直接超看(2026-10-29)。所以默认改成
`keepalive-grant` —— 抢画面那半句去掉, 补授权这半句留着。

日志只记"真的动了手"的行(同一条消息 5 分钟内不重复, 否则一轮一条会把日志刷爆),
在 199 的 `~/tv-boot-check/run.log`; 排查用
`ssh 199 '~/tv-boot-check/tv-boot-check.sh status'`(守护在不在 + 电视当前授权/
启动项/前台)。

### 为什么改成常驻守护 (2026-09-15)

原来是 `*/2 * * * *` 直接跑一次。问题是冷启动: ROM 要几十秒才把 adbd 拉起来
(实测开机 28 秒), 而看护在开机 23~50 秒就试着顶页面了 —— 那时 appop 还是
`ignore`, 顶不动; 看护自己只盯 `BOOT_PAGE_WATCH_MS` = 180 秒。cron 的最小
粒度是 1 分钟, "adb 上线 → 补授权"落在那 180 秒里纯看运气。改成 10 秒一轮的
守护后, 授权在 adb 上线后十几秒内必被补回, 看护的重试必然成功。
顺带把"按主页键跑掉"的抓回延迟从最多 2 分钟压到十几秒。

### 暂停它的代价 (2026-09-15 早上踩到)

2026-09-14 21:17 为了在电视上连着调试, 把 199 上这两条 cron 一起注释掉了
(`# [PAUSED 20260914-211745] ...`, 备份在 199 的
`~/crontab-backups/crontab.20260914-211745.bak`)。第二天早上开机, 电视就停在
VIDAA 桌面: 授权一直是 `ignore`, 看护在 180 秒窗口里 30 多次"把看护页顶到
前台"全被系统拦掉 (`isBgStartWhitelisted: false`), 直到人按待机再唤醒、走
ROM 的唤醒首屏才把看护页拉起来。**暂停这两条 = 冷启动必坏**, 调试完记得去掉
`# [PAUSED ...]` 前缀恢复, 或者 `crontab ~/crontab-backups/<备份>` 整份还原。

### 这个看门狗踩过的两个坑 (2026-09-13)

1. **cron 的 PATH 里没有 adb, 脚本会静默空跑。** cron 给的 PATH 只有
   `/usr/bin:/bin`, 而 199 上的 adb 在 `/home/wenjun/bin/adb` —— `tv_common.sh`
   里的 `tv_serial()` 直接 `command not found` 拿到空串, 脚本 `exit 0`,
   `run.log` 一直是空的、`SYSTEM_ALERT_WINDOW` 也没补回来, 表现就是
   "开机后按主页键又能绕过认字页"。修法在 `tools/tv-common.sh` 开头把
   `$HOME/bin`、`platform-tools` 等补进 PATH(脚本自己带, 不依赖 crontab 环境)。
   自查: `ssh 199 'ls -l ~/tv-boot-check/run.log'` 应该能看到"补授权/拉页面"以外的
   实际动作日志, 或者手动跑一次看 `appops get ... SYSTEM_ALERT_WINDOW` 是不是 allow。
2. **`am start-foreground-service` 起不来 GuardService。** 它是
   `android:exported="false"`, shell(uid 2000)去起会被拒:
   `Error: Requires permission not exported from uid`。改成走 JobScheduler ——
   看护一直登记着 `setPersisted` 的 2001 任务, `cmd jobscheduler run -f
   com.awen.tvguard 2001` 就能把服务叫回来, 而且不碰屏幕(小孩正看着的时候
   别抢画面)。

## 开机/唤醒自动抓包 (tv-capture, 挂在 199)

"开机后哔哩哔哩很卡 / 停在加载失败页"这类问题只在唤醒那一刻出现, 等人肉连上去
看的时候, 那一刻的日志早被 ROM 那几条每秒刷屏的日志(SPDIF 报错、MQTT 重连、
看门狗心跳)挤掉了。所以 199 上常驻一个抓包脚本: 电视的 adb 一上线就开抓、下线
收工, 每个"场次"一个目录, 只保留最近 10 场。

```
* * * * * /home/wenjun/tv-capture/tv-capture.sh keepalive >/dev/null 2>&1
```

场次目录里三样东西:

- `snapshot.txt` —— 刚上线那一刻的状态: 唤醒启动项 / appops / 被 ROM 禁掉的
  接收器 / uptime / 内存 / 前台应用 / 看护 8799 的状态;
- `timeline.txt` —— 周期采样(uptime、亮灭屏、前台应用、可用内存、看护和哔哩哔哩
  的 pid), 刚上线头 2 分钟每 5 秒一条, 之后每 30 秒一条;
- `logcat.txt` —— main+system+events 三个缓冲区, 已经滤掉上面那几条刷屏的。

```bash
~/tv-capture/tv-capture.sh status   # 看抓到哪些场次、守护在不在
~/tv-capture/tv-capture.sh once     # 手动抓一场(电视下线或 90 秒后退出)
```

全程只读(`get-state` / `dumpsys` / `logcat` / `settings get`), 不动电视任何状态;
单场日志超过 16MB 自动分段。局限: 它只能在 **adb 连得上之后** 才开始抓, 唤醒最初
那几秒(网卡还没恢复时)的 ROM 日志只能靠 logcat 缓冲区里残留的那点。

## 服务端兜底: 199 上的自动关机 (tv-auto-off)

看护 app 自己被卸掉/进程被杀的时候, 电视上就没人管了。所以 199 上还有一份
**纯服务端**的兜底, 每 30 秒轮询一次电视(脚本每分钟跑一次), 由 cron 拉起:

```
* * * * * /home/wenjun/tv-auto-off/tv_auto_off.sh >/dev/null 2>&1
```

- **单次 15 分钟**: 电视处于唤醒态满 15 分钟 → 关机; 待机/断开则计时复位,
  下次开机重新计(`seen_since`)。和看护 app 的"单次 15 分钟"是同一个口径;
- **当日累计 30 分钟**(2026-09-13 新加): 每轮把"距上次检查这段亮屏时间"记到当天
  的账上(`state/daily_date` + `state/daily_used`), 跨零点清零; 到 30 分钟直接关机。
  新的一天第一次记账时, 会先读看护 app 在 `:8799/status` 上报的 `used_ms` 当起点,
  这样两边不会各算各的;
- 和看门狗一样走 `~/bin/adb`(脚本里写死), cron 的 PATH 里没有 adb 也不影响;
- 仓库里这份是 `tools/tv-auto-off.sh`, 部署位置 `199:~/tv-auto-off/tv_auto_off.sh`
  (state/ 与日志留在那边)。查看: `~/tv-auto-off/tv_auto_off.sh status`;
  试跑不关机: `TV_DRY_RUN=1 ./tv_auto_off.sh run`; 立刻关: `./tv_auto_off.sh off-now`。

> 注意: 这个脚本和看护 app 都记"单次/当日", 谁都可能先到点 —— 谁先到谁关,
> 关机走 VIDAA 中间件广播(待机), 幂等, 重复发没有额外副作用。
>
> 2026-09-26 修过一次, 实测结论(都在这天早上验证过):
> - `svc power shutdown` 必失败: shell 没被授予 `android.permission.SHUTDOWN`;
> - 裸 `hsshutdown` 必失败: 它读空属性 `sys.power.mode`, 直接 "Invalid power down mode";
> - 从 adb shell 发中间件广播(上面那张表的第 1 招)**当天没生效** —— 当时电视正在放视频,
>   怀疑"播放中"时中间件不理会待机, 待电视不播时再验一次;
> - **`reboot -p` 真的把电视关掉了**(08:14 生效, 之后电视待机、IP 不再响应), 所以排在第一位;
> - 成功判定也换了: 要 "adb 连着但系统已休眠" 或 "连续离线 30 秒" 才算数 —— 原来是
>   "adb 连不上就算关", 一次 Wi-Fi 抖动就误报成功(9/25 09:52 那次 28 秒后电视又上线)。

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

## 每天先认一个字 (认完才给看)

孩子大班, 在认字。开机/唤醒的第一屏是认字页:

```
                今天要认的字

                     外

            先认一认, 再写一写
        [ 我学会啦，也会写了 ]        ← 遥控器 OK 键, 孩子自己按
   认完这个字就能看 · 今天还可以看 10分26秒
```

- **每天的字由服务端字库轮换**（不是电视自己算）: 打开
  `https://tvguard.awen.me/` 的管理页, 贴入一整串字（任意分隔）, 顺序就是
  "由简到难"的学习顺序; 服务端从锚定日期起**每天取一个**发给电视, 字变了
  电视会自动要求孩子重新认。内置默认字库 423 字(幼儿园大班 → 部编版一年级,
  见 `server/words.go`), 家长随时整库替换或点 ← → 调进度;
- **手动指定只保当天**: 管理页/手机端指定的字第二天自动失效回到轮换
  (早期版本指定的字不清就一直卡着, 这个坑已堵上);
- "今天"以**服务端时钟**为准(`study_date` 配置项), 电视只负责显示 ——
  电视自己断电丢时间/时区不对都不会让字卡住(2.20 起; 更早的版本按 UTC
  取字, 早上 8 点前会重复显示昨天的字, 升 2.20 后消失);
- **整库 + 锚点一起下发, 电视自己算出"今天"**: 服务端的 `/api/config` 除了
  `word`/`study_date`, 还带 `word_start`/`word_offset`/`words`(整库), 电视照
  服务端那套轮换算当天的字。这样**电视关一夜再开也能直接摆对今天的字**, 不用
  先摆一个别处的字、等一分钟后的同步回来再改 —— 2026-09-14 早上实测踩到:
  开机先显示内置表算出来的"午", 同步一到又变成服务端的"一", 而且换字会把
  `study_learned_date` 清掉、孩子还得重认一遍。修法见
  `StudyWords.serverRotationWord` + `todayKey`(取"服务端日期"和"本机日期"里
  较晚的那天);
- **识字配图**(2026-12-10): 认字页大字右边一块 148dp 的圆角图，按字的 Unicode
  码点从 `https://file.awen.me/tvguard/pictures/<码点>.jpg` 取（虫 U+866B -> 866b.jpg），
  取不到就整块隐藏，不挡认字；本地按字缓存。图用 `tools/gen-pictures.py` 生成：
  `python3 tools/gen-pictures.py --word 虫`（豆包网页接口优先，被限流时
  `--engine pollinations` 走免密钥接口，1 张/45 秒；生成后裁掉水印、去 EXIF 再传 COS）；
- **认字闯关三题不重复**(2026-12-10): ①听音选字 ②看字选拼音 ③看拼音选字;
  ①③ 的干扰项优先从"已经认过的字"里挑(`Prefs.learnedWords`, 认完一个字就记一笔),
  历史不够就用最近 30 天的轮换字补(`StudyWords.recentWords`), 不再拿没见过的字凑数;
- **离线也算得出同一个字**: 本机兜底字库和服务器默认那份 423 字完全一致
  (`StudyWords.LIST`), 并且从同一个锚点(2026-09-14)按天顺延 —— 断网几天再恢复,
  不会出现"离线时认过的字, 联网后又来一遍";
- **认字期间不计时**(看护自己的页面一律不计时, 详见下节), 认完点按钮才开哔哩哔哩;
- **每次进入系统都要先过认字页, 不是"当天认过一次就免了"**: 冷启动、待机唤醒、
  家长重新打开看护, 都算一次"进入", 第一屏都摆今天的字, 孩子按了按钮才放行。
  两层状态分开记: `study_learned_date` 记"这个字今天认过没有"(手机端显示用),
  `study_gate_pending` 记"这一轮过没过" —— 每次进入 arm 一次, 按按钮才 clear
  (家长要的就是"当天不管什么时候开机, 进去先认字")。
- **版面按屏幕等比缩放**: 字号是照电视(1920x1080 @320dpi, 短边 540dp)定的,
  换到手机平板上按自己屏幕短边等比缩(夹在 0.6~1.4 倍), 免得手机上一个大字顶掉
  小半个屏。见 `MainActivity.computeUiScale`。
- **按钮倒计时不会被打断**: 服务会把认字页反复顶到前台(每次都走 `onNewIntent`),
  已经在显示同一个字时不再重置倒计时、`onPause`/`onResume` 之间接着走 ——
  否则手机上实测每 5 秒被顶一次, 倒计时永远停在 60 秒。
- **重新武装只认"真进入"**: 冷启动(`BootStartup`)和待机唤醒(`GuardService`)是
  显式武装的; `MainActivity` 只在"从桌面点开"(MAIN + `CATEGORY_LAUNCHER`)时才
  再武装一次。看护服务/看门狗为了把人抓回来发的 `am start`、ROM 自己的各种
  `startActivity`、Activity 被系统重建(重建时拿到的是老 intent)都不算 ——
  否则孩子刚按完"我学会啦"、哔哩哔哩刚起来, 下一秒认字页又回来了(实测 11:04:51
  按完, 11:05 又变成"还没认字", 而且倒计时从头开始)。
- **页面跟着状态走**: `MainActivity` 每 3 秒刷一次, 发现"认字页该摆着但没摆着"
  就切过去(唤醒时服务比页面晚一步察觉, 靠这条兜)。
- **手机上试流程也能跳哔哩哔哩**: 拉起的目标是 `com.xiaodianshi.tv.yst`(云视听小
  电视); 装到手机/平板时如果没这个包, 自动退回 `tv.danmaku.bili`(手机上那个哔哩
  哔哩, manifest 的 `<queries>` 里登记过), 两个都没装才打"没找到哔哩哔哩"并把
  原因写到状态里。见 `BilibiliLauncher.targetPackage`。
- **按钮倒计时**: 页面出现后按钮锁 `study_wait` 秒(默认 60, 手机端可改, 0=不用等),
  等待中显示灰色渐变 + `我学会啦（还要等 42 秒）` 且不可点/不可聚焦; 到点变绿色渐变
  + `我学会啦，也会写了`, 这时按遥控器 OK 才生效。
- **认字页锁键**: 除了确定键和电源/待机键, 其它按键(返回/菜单/方向…)全部吞掉 ——
  否则小孩按一下返回就退回桌面, 门槛等于没有。进了哔哩哔哩之后本应用不在前台,
  遥控器自然恢复正常。实现见 `MainActivity.dispatchKeyEvent`。

## 计时规则: 进了"在看电视"的应用才走表

看护自己的界面、桌面、设置页……**都不计时**; 只有前台落在
`GuardService.isWatched()` 认的几个包上才开始累计单次和每日用量, 离开就暂停
(日志里打 "离开观看应用, 暂停计时"):

| 包 | 算计时 | 抢画面(跑掉抓回) | 认字门禁 | 到点停提示页 |
|---|---|---|---|---|
| `com.xiaodianshi.tv.yst`(云视听小电视) | ✅ | ✅ | ✅ | ✅ |
| `tv.danmaku.bili`(手机版兜底) | ✅ | ✅ | ✅ | ✅ |
| `com.quark.yun.tv`(夸克网盘) | ✅ | ❌ 不抓 | ✅ | ✅ |
| `com.ktcp.video`(腾讯视频 TV 版/云视听极光) | ❌ 暂不计时 | ❌ 不抓 | ✅ | ❌ |

夸克是 2026-12-20 机主加的("电视之前的倒计时不显示, 我希望夸克网盘也显示"):
之前孩子改用夸克放片, 右上角角标干脆不出现、时长也完全不走。根子在两处, 少一处都不行:

1. `res/xml/accessibility_service_config.xml` 的 `android:packageNames` 只写了哔哩哔哩,
   夸克的窗口事件根本不会送到 `AdSkipService` → 服务连醒都不会醒
   (`pidof com.awen.tvguard` 是空的);
2. `GuardService` 的判断只有"前台是哔哩哔哩"才计时/挂角标。

**夸克仍不抓画面**: 按主页键跑掉不往回抓 —— 夸克是大人也在用的 App, 从它上面抢画面
就是 2026-10-10「切信号源被拉回」那一类毛病。

**认字门禁 (2026-12-26 机主定)**: 哔哩哔哩、夸克网盘、腾讯视频(`com.ktcp.video`)都先过
认字页; 触发时记下是哪个 App(`gate_return_package`), 认完回到那个 App, 不再一律拉哔哩哔哩。
桌面/设置等非门禁 App 不弹认字页。腾讯视频只纳入认字门禁, 暂不计时/不挂倒计时角标。

到点就关机, **不再等这一集播完** —— 原来的"这一集还在播就等等"已删除。现在到点先弹
遮罩提示页 (`NoticeActivity`, 全屏不透明: 原因 + 大字"N 秒后关机" + 今日剩余),
倒计时 `SHUTDOWN_COUNTDOWN_SECONDS`(10 秒)走完立刻逐级尝试待机。删掉的旧行为有两个
毛病: 20 分钟宽限在屏幕上就是"又一轮计时", 而且那段等待不计入每日额度(2026-09-30 修)。

关机顺序也是 2026-09-30 调的: 倒计时走完把提示页换成大字"正在关机…"并一直顶在前面,
然后按 **VIDAA 广播 → shell 硬关机(svc power shutdown / reboot -p) → 海信息屏** 试。
原来海信息屏排第二, 它会把画面清成一张黑页盖住提示页(实测 19:13/19:21 两次都是),
所以降级成兜底 —— 它只在前面两招都判"还亮着"时才用。

## 改时间只能在手机上 (电视端只看不改)

### 云端配置服务(已部署在 192.168.1.199:8790)

手机写配置 → 内网服务器 `tvguard-server` → 电视每分钟来拉一次。全部在内网,
不经过公网。

| 位置 | 内容 |
|------|------|
| 服务器 | `192.168.1.199:8790`（systemd 单元 `tvguard`，二进制 `/opt/tvguard/tvguard-server`） |
| 对外地址 | `https://tvguard.awen.me`（DNS 指向 192.168.1.199；.199 上的 nginx 用现有 `*.awen.me` 通配证书终结 TLS, 再转发到 127.0.0.1:8790） |
| 口令 | 服务器 `/etc/tvguard.env`（600）：`TVGUARD_ADMIN_TOKEN`(手机用) / `TVGUARD_DEVICE_TOKEN`(电视用) |
| 本机副本 | `~/.config/tvguard/cloud.env`（600，机主自己看） |
| 数据 | `/var/lib/tvguard/data.json`（配置 + 电视上报的状态） |

部署方式（照 blog-api 那套：本机编译 → scp → systemd）：

```bash
cd server && ./build.sh linux/amd64      # 交叉编译单文件静态二进制
# 家里这台（199，端口 8790，带豆包语音凭据）：
TVGUARD_KEEP_TOKENS=1 ./deploy-with-env.sh   # KEEP_TOKENS 不要省，否则 token 会换掉、电视要重新配
# 服务器上 sudo 要密码，脚本会停下来等你在终端里输

# 只换二进制、不碰 token/凭据（改一行后台文案时用这条就够）：
scp server/tvguard-server 199:/tmp/ && \
  ssh 199 'sudo install -m 755 /tmp/tvguard-server /opt/tvguard/tvguard-server && sudo systemctl restart tvguard'
```

接口（`?format=text` 给两端 App 用，默认 JSON）：

```bash
GET  /api/config       电视读配置        POST /api/config      手机写配置(需 ADMIN)
POST /api/state        电视上报状态      GET  /api/state       手机读电视状态
GET  /api/words        字库+进度(ADMIN)  POST /api/words       整库替换(?default=1 恢复内置)
POST /api/word_shift?delta=±N          轮换进度前进/后退(ADMIN)
GET  /healthz          存活探测          GET  /                管理后台网页
```

管理页(`GET /`)是单页 HTML(Tailwind 走官方 Play CDN, 浏览器加载), 功能:
今日的字(大字+进度+←→+手动指定)、字库导入/恢复默认、观看额度、电视状态。
口令输入一次存本机 localStorage, 之后请求走 `X-TvGuard-Token` 头。

令牌放 `?token=` 或 `X-TvGuard-Token` 头里都行；服务端日志只记 `方法 + 路径 + 来源 IP`，
**不记 query**（里面有 token）。

两端 App 一律把令牌放 `X-TvGuard-Token` 头里(不放 URL)；tvguard 站点还额外
`access_log off`，避免前置代理把 query 里的令牌写进访问日志。

### ssh 到 199

199（`linux-199`，家里的 Fedora 主机）现在**只用公钥**，不用 TOTP：

```bash
ssh 199 'hostname'                     # ~/.ssh/config 里配了端口 65422 + id_ed25519_win200
scp 文件 199:/tmp/                      # 同上
ssh 199 'sudo -n systemctl status tvguard'   # sudo 仍要密码：交互执行，或让机主自己敲
```

（`ov-ssh` / `ov-scp` 那套 TOTP 工具只剩 aliyun 还在用，199 不需要。）

电视上的界面**一个可点的控件都没有**, 只显示:

```
电视看护
小宇 今天还可以看 18分45秒        ← 剩余不多变黄, 用完变红
单次 15分00秒 · 每日 30分00秒 · 今日已用 11分14秒
屏幕: 亮屏 / 状态: … / 唤醒启动项: 电视看护 ✓
时间只能由家长手机上的「电视看护」修改
```

新人名改 `Config.WATCHER_NAME` 即可。小孩在电视上无法改时间, 遥控器也没有入口。

### 读音不响 / 一个字都不念 (2026-12)

读音和造句都走云端（`/api/voice`、`/api/sentence`），电视这边只做缓存。**这条链路
以前是静音降级的**：口令没配、HTTP 403、TTS 挂了，电视上就是安安静静一个字不念，
界面上完全看不出来。现在把原因留在了两个地方：

```bash
curl "http://<电视>:8799/status?token=awen-tv-guard" | grep -E 'cloud|voice'
# cloud=已配置 / cloud=没配
# voice=正常（缓存 16 条） / 没配云端 / HTTP 403 / 下载出错 / 播放失败
```

电视状态页（家长能看到的那个只读页）最后一行也有「读音」，内容一样。

- `cloud=没配`：App 的云端地址/口令丢了（重装、清数据、换服务器之后最常见）。
  一条命令写回去（口令从 `~/.config/secrets/tvguard-admin-token.txt` 读，只经
  curl 的 stdin，不进 argv/日志）：

  ```bash
  tools/tv-cloud.sh                 # 默认 192.168.1.128:5555（无线 adb）
  tools/tv-cloud.sh 192.168.1.162   # 换局域网地址
  # 写进电视的是 http://192.168.1.199:8790（局域网直连，不依赖 DNS/证书）
  # 想走域名: TVGUARD_CLOUD_URL=https://tvguard.awen.me tools/tv-cloud.sh
  ```

  写完等一分钟，电视会自己拉配置，`voice` 变「正常」。
- `voice=HTTP 403`：服务器不认这台电视的口令 → 同上，重新写一次。
- `voice=HTTP 503`：服务器在，但豆包语音没配/额度用完了 —— 先在本机验证：

  ```bash
  curl -sS -o /tmp/v.wav -w '%{http_code} %{content_type}\n' \
       -H "X-Tv-Guard-Token: $TOKEN" "https://tvguard.awen.me/api/voice?w=千"
  ```

  200 + `audio/wav` 说明服务端没问题，回去查电视的 `cloud`。
- `voice=下载出错 / 播放失败`：网络或这台 ROM 的解码问题，看 `adb logcat | grep TvGuard`。

2026-12 这次就是第一种：服务端记录显示电视从 11-28 09:01 起就没再上报过，prefs 里
的 `cloud_url/cloud_token` 丢了。服务端 TTS 一直是好的（现场用生僻字「龘」合成了
86 KB WAV 验证）。

### 手机端 (phone/)

`phone/` 是家长端 App(包名 `com.awen.tvguard.remote`), 装完打开就是这个流程:
填电视地址(默认 `192.168.1.162`, 有线口) → 自动读出当前设置 → 改「单次上限」
和「每日上限(0=不限)」→ 点「保存到电视」。还有一个「今日清零」。

```bash
./phone/build.sh 1.0          # 产物 phone/build/tv_guard_remote_1.0.apk
adb install -r phone/build/tv_guard_remote_1.0.apk
```

手机和电视要在同一个局域网(手机连 Wi-Fi 那段就行, 实测手机 192.168.1.179
能直接连电视 192.168.1.162)。

### 电视端的接口 (RemoteConfigServer)

看护服务活着的时候在 **8799** 端口开一个极小的 TCP 服务, 返回 `key=value` 纯文本,
不引任何第三方库:

```bash
TOKEN=awen-tv-guard
curl "http://192.168.1.162:8799/status?token=$TOKEN"
curl -X POST "http://192.168.1.162:8799/config?token=$TOKEN&session=20&daily=45&cooldown=30"
curl -X POST "http://192.168.1.162:8799/config?token=$TOKEN&word=山"   # 指定今天的字
curl -X POST "http://192.168.1.162:8799/config?token=$TOKEN&word="     # 取消指定, 回到随机
curl -X POST "http://192.168.1.162:8799/today/reset?token=$TOKEN"
```

`/status` 会返回 `character=`(今天的字)、`custom_word=`(家长指定的字, 空=随机)、
`learned_today=`、`cooldown_left_ms=` 等, 手机端就是照着它显示的。

`token` 对不上直接拒绝(就一串常量, 挡同网段随手乱改的东西)。改单次额度会顺带
重新计时, 只改每日额度则只重新登记关机闹钟。

## 在电脑上遥控电视 (scrcpy)

`tools/tv-remote.sh` 用 [scrcpy](https://github.com/Genymobile/scrcpy) 把电视镜像到
电脑上, 然后用鼠标键盘当遥控器。scrcpy 是 Genymobile 官方项目(Apache-2.0), 从
Arch 官方仓库装即可:

```bash
sudo pacman -S scrcpy
tools/tv-remote.sh                 # 自动找电视(先有线后 Wi-Fi)并启动
tools/tv-remote.sh --max-size 1280 # 额外参数原样传给 scrcpy
TV_SERIAL=192.168.1.168:5555 tools/tv-remote.sh   # 指定走 Wi-Fi 那台
```

遥控键位(scrcpy 官方映射, `MOD` = Alt):

| 想按 | 按键 |
|------|------|
| 方向/确定 | `↑` `↓` `←` `→` / `Enter` |
| 主页 / 返回 / 菜单 / 电源 | `MOD`+`h` / `MOD`+`b` / `MOD`+`m` / `MOD`+`p` |
| 音量加 / 减 | `MOD`+`↑` / `MOD`+`↓` |
| 最近任务 / 关屏 / 退出 | `MOD`+`s` / `MOD`+`o` / `MOD`+`q` |

注意 scrcpy 的 `Esc` 发的是 `KEYCODE_ESCAPE`(不是返回), 返回要用 `MOD`+`b`;
电视上真正的"确定"是 `DPAD_CENTER`, 而 scrcpy 只发得出 `KEYCODE_ENTER`, 有些
界面不认 —— 这时用 `tools/tv-key.sh` 补:

```bash
tools/tv-key.sh ok        # 发 DPAD_CENTER
tools/tv-key.sh back
tools/tv-key.sh vol+
tools/tv-key.sh 26        # 也可以直接给 keycode
```

实测镜像正常: 哔哩哔哩在前台时用
`scrcpy --no-audio --no-playback --record=x.mp4 --time-limit=6` 录 6 秒, 得到
1920x1080、2.8 MB、平均亮度 90/255 的真实画面。注意 **adb 自带的 `screencap`
在这种状态下会返回 0 字节**(桌面上就正常), 所以要抓画面/看文字请用 scrcpy,
要看界面文字用 `uiautomator dump`。

## 构建

不依赖 Gradle, 只用 Android SDK 自带的 `aapt2` / `d8` / `zipalign` / `apksigner`:

```bash
./build.sh 1.1        # 产物在 build/tv_boot_guard_1.1.apk
```

编译固定使用 JDK 17 (Android 需要 `android.jar` 作为 bootclasspath；JDK 21 编出来的
class 会让 d8 直接崩)。`build.sh` 会自动在 `~/.local/share/mise/installs/java/temurin-17*`
和 `/usr/lib/jvm/java-17*` 里找，也可以用 `JAVA_HOME_17` 指定。

## 安装与授权

```bash
adb connect 192.168.1.162:5555
adb install -r build/tv_boot_guard_1.1.apk
adb shell appops set com.awen.tvguard SYSTEM_ALERT_WINDOW allow   # 必须: 没有它看护无法把哔哩哔哩拉回前台
adb shell appops set com.awen.tvguard GET_USAGE_STATS allow       # 判断哔哩哔哩是否已在前台
# 自动跳过 B 站启动广告用无障碍服务; tools/deploy-apk.sh 会把它追加到
# settings secure 里已有的服务列表并打开 accessibility_enabled, 不要手工覆盖整串
# 关键一步: 唤醒时让 ROM 拉起看护(而不是哔哩哔哩), 见「唤醒时不能撞上断网窗口」
adb shell settings put system settings_startup_source_custom_pkg_key com.awen.tvguard
adb shell am start -n com.awen.tvguard/.MainActivity              # 首次必须手动启动一次
```

首次手动启动是必须的: 处于 stopped 状态的应用收不到开机广播。
注意 `adb install -r` 会把 appop 重置, 重装后要重新授权。

## 调试

```bash
adb shell am broadcast -a android.intent.action.BOOT_COMPLETED    # 模拟开机(需白名单放行)
adb shell cmd jobscheduler run -f com.awen.tvguard 2002           # 手动跑开机任务
# 手动走一遍"等网络 -> 重启哔哩哔哩"(服务 exported=false, 只能经界面转发):
adb shell am start -n com.awen.tvguard/.MainActivity --ez restart_bilibili true
adb logcat -s TvGuard
```

### 先确认不是笔记本在关机 (踩过)

这台开发机上有个 systemd 用户服务 `hisense-tv-autopoweroff.service`, 它每轮询
15 秒检查一次电视是否在开机态, **只要电视持续开机满 10 分钟就发一个电源键**
(`adb shell input keyevent 26`) 让它待机 —— 看起来完全像"电视自己会待机"。

识别方法: 电视端 `logcat -b events` 里待机前会先后出现
`intercept_power [ACTION_DOWN,1,0]` 和 `power_sleep_requested`, 而更早 0.2 秒有一个
`app_process`(scontext=`u:r:shell:s0`) 刚起来 —— 那就是 adb 注入的 `input`。
本机的证据在 `~/.cache/hisense-tv-autopoweroff/hisense-tv-autopoweroff.log`。

调试看护时把它停掉:

```bash
systemctl --user disable --now hisense-tv-autopoweroff.service
```

看哔哩哔哩当前是什么状态(它设了 `FLAG_SECURE`, 截屏拿不到图, 但 UI 树能读):

```bash
adb shell 'uiautomator dump /data/local/tmp/ui.xml && cat /data/local/tmp/ui.xml' \
  | grep -o 'text="[^"]*"' | sort -u
# 正常: 多人在看 / 去看全集 ...    异常: 加载失败，按OK键重试或检查网络连接
```

这台电视有两个网络身份: 有线 `90:3c:1d:29:c1:2c` 拿 192.168.1.162,
Wi-Fi `bc:5c:17:06:55:5c` 拿 192.168.1.168, 连的时候注意是哪个。

## 2026-10-10: 临时撤掉看护; 修「切信号源被拉回」

机主要求（原话）: "电视的 adb 退出下程序 199 的自动关机也先去了"、
"设置下切信号源不要在拉起来了"。当时电视停在信号源(HDMI,
`com.jamdeo.tv.livetv/LiveTvActivity`)上, 一切过去就被看护页/认字页顶回来。

### 撤掉了哪几只"手"（都能恢复）

| 位置 | 现在 | 恢复 |
|---|---|---|
| 199 cron 保活 | 2026-10-29 恢复，换成 `keepalive-grant`（只补授权、不抢画面）；改前的 crontab 备份在 `199:~/crontab-backups/crontab.20261029-100135.before-grant.bak` | 要它继续抢画面: 把 `keepalive-grant` 改回 `keepalive`; 要全关: 注释掉那一行 |
| 199 巡检守护 | 在跑（grant-only，pid 见 `~/tv-boot-check/state/pid`） | `kill $(cat ~/tv-boot-check/state/pid)`（记得连 cron 一起关，否则一分钟内被 keepalive 拉回） |
| 电视看护进程 | `am force-stop com.awen.tvguard` | `am start -n com.awen.tvguard/.MainActivity` |
| 电视唤醒首屏 | `settings_startup_source_custom_pkg_key` = `com.jamdeo.tv.vod`（原来是 `com.awen.tvguard`） | 改回 `com.awen.tvguard` |

没动的两只（本来就是关的）: 199 上 `tv-auto-off` 那条 cron 早就注释着（10-03 的
crontab 备份里就是注释状态）; 本机 `hisense-tv-autopoweroff`（让人以为「电视自己会
待机」的那只）自 2026-09-12 起就是 disabled。

### 代码修复（已构建 `dist/tv_boot_guard_1.2.3.apk`，**还没装到电视**）

`GuardService`: 家长解锁放行（数学题 + 密码，默认 30 分钟）期间不再抢画面 ——
认字页那支拉回、哔哩哔哩那支拉回、冷启动兜底顶页面、待机唤醒拉哔哩哔哩, 四处都加了
`parentPassActive()`。以前放行只让 `PlayGate` 放行(不弹提示页/不倒计时), 拉回逻辑没看
放行状态 —— 家长自己解锁后切 HDMI 照样被拽回来, 就是这次投诉的根因。

还没做、要机主定的两件:

- 「切到物理信号源就永不拉回」这种一刀切豁免会让小孩按遥控器的信号源键绕开看护
  （2026-10-03 做过一版, 一小时后正因为"孩子能跑掉"回滚了）, 所以这次只做"家长放行
  期间不抢";
- 放行期间「今日累计用完 / 禁看时段」那两道仍会弹提示页并倒计时关机, 要不要一并放行。

## 自动跳过哔哩哔哩启动广告 (2026-11-08)

云视听小电视的启动广告是 `MainActivity` 里的一层覆盖视图, 按一次 BACK 只收掉广告,
不会退出 App。广告视图里同时有这些标记:

- `fl_splash` —— 启动闪屏容器;
- `fl_ad_video` / `tv_ad`(文字「广告」) / `tv_timer`(倒计时秒数) —— 真正的广告内容。

`AdSkipService` 是一个只订阅哔哩哔哩包名的无障碍服务: 同时看到 `fl_splash` 和真实
广告标记才发一次 `GLOBAL_ACTION_BACK`, 同一次广告不重复按, 广告消失 5 秒后重新待命。
只看 `fl_splash` 会误伤正常冷启动(空容器先出现), 所以两个条件缺一不可。

服务声明在 `android:process=":adskip"` 独立进程里: 看护的提示页/认字页再卡, 也不会
堵住无障碍回调。`tools/deploy-apk.sh` 会把
`com.awen.tvguard/com.awen.tvguard.AdSkipService` 追加进
`settings get secure enabled_accessibility_services` 并打开 `accessibility_enabled`,
不会覆盖电视上原有的 7 个系统无障碍服务。

这台 ROM **冷启动时会把第三方无障碍服务从列表里清掉**(和 SYSTEM_ALERT_WINDOW 一样),
所以 199 上的 `tools/tv-boot-check.sh` 每轮巡检也会把它追加回去; 部署 APK 后如果
马上重启电视, 等巡检 10 秒左右即可恢复。

## 许可

MIT，见 [LICENSE](LICENSE)。这是给自家电视写的工具，按现状提供；
换一台电视 / 换一个 ROM 时，关机、拉起、锁键这些都得重新验证（见上面各节踩过的坑）。
