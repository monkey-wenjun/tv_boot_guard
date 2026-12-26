package com.awen.tvguard;

import android.accessibilityservice.AccessibilityService;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 自动跳过哔哩哔哩启动广告。
 *
 * 云视听小电视的启动广告是 MainActivity 里的一层覆盖视图, 不是单独 Activity:
 *   fl_splash (空容器) + controller_view 里的 fl_ad_video / tv_ad("广告") / tv_timer(倒计时)
 * 实测在这一层按一次 BACK 只会收掉广告, 仍然留在首页, 不会退出 App。
 *
 * 检测必须同时看到 fl_splash 和真正的广告标记: 冷启动时 fl_splash 会先以空容器
 * 出现, 只看 fl_splash 就按 BACK 会把正常启动的 App 直接退掉。
 *
 * 这个服务由 adb 在部署时启用, 只订阅哔哩哔哩的窗口事件, 平时不轮询。
 *
 * 第二职责(2026-12-19 加): 看护去掉开机自启动之后, 这里是"孩子自己点开哔哩哔哩"
 * 的唯一钩子 —— 看到哔哩哔哩的窗口事件就把 {@link GuardService} 叫回来干活。
 */
public class AdSkipService extends AccessibilityService {
    /** 同一次广告只按一次 BACK, 避免连续按把 App 退出 */
    private static final long RECHECK_MS = 800L;
    /** 广告消失这么久之后才重新武装, 下次启动还能再跳 */
    private static final long REARM_MS = 5000L;
    /** 事件很密时别每次都遍历整棵树 */
    private static final long CHECK_THROTTLE_MS = 300L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean fired = false;
    private long lastAdAt = 0L;
    private long lastCheckAt = 0L;
    private long lastDiagAt = 0L;
    /** 最近一次"把看护服务叫回来"的时刻, 事件很密, 去重一下 */
    private long lastGuardWakeAt = 0L;
    /** 哔哩哔哩一露头就叫服务, 最短间隔(一个 tick 是 5 秒, 60 秒足够) */
    private static final long GUARD_WAKE_MS = 60_000L;

    private final Runnable recheck = new Runnable() {
        @Override
        public void run() {
            checkAd();
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        Log.i(Config.TAG, "广告跳过服务已连接");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) {
            return;
        }
        CharSequence packageName = event.getPackageName();
        if (packageName == null) {
            return;
        }
        boolean bilibili = Config.BILIBILI_PACKAGE.contentEquals(packageName)
                || Config.BILIBILI_PHONE_PACKAGE.contentEquals(packageName);
        // 2026-12-20: 夸克网盘也在管控名单里(计时/角标/到点停页); 2026-12-26: 腾讯视频
        // 纳入认字门禁。它们没有启动广告可跳, 所以在这里只负责"把服务叫回来",
        // 广告检测仍旧只对着哔哩哔哩。
        boolean watched = bilibili || Config.QUARK_PACKAGE.contentEquals(packageName)
                || Config.TENCENT_PACKAGE.contentEquals(packageName);
        if (!watched) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastCheckAt < CHECK_THROTTLE_MS) {
            return;
        }
        lastCheckAt = now;
        wakeGuard(now);
        if (bilibili) {
            checkAd(packageName.toString());
        }
    }

    /**
     * 哔哩哔哩一露头就把看护服务叫回来。
     *
     * 2026-12-19 看护去掉了开机自启动(不注册 BOOT_COMPLETED、任务也不 persisted),
     * 光靠"孩子打开看护 App"这一条入口不够: 孩子完全可以直接从桌面点开哔哩哔哩。
     * 无障碍服务是系统开机就绑定好的, 不需要应用自启, 所以拿它当"按需唤醒"的钩子 ——
     * 看到哔哩哔哩的窗口事件就起服务, 下一拍 tick 照常拦(认字没做完 / 额度用完 /
     * 禁看时段)。服务起来之后自己会走计时, 这里只负责把它叫起来。
     */
    private void wakeGuard(long now) {
        if (now - lastGuardWakeAt < GUARD_WAKE_MS) {
            return;
        }
        lastGuardWakeAt = now;
        try {
            GuardService.start(this);
            KeepAliveJob.ensure(this);
        } catch (Exception e) {
            Log.w(Config.TAG, "叫回看护服务失败", e);
        }
    }

    private void checkAd() {
        checkAd(null);
    }

    private void checkAd(String fromPackage) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        boolean[] seen = new boolean[2];
        if (root != null) {
            scan(root, seen);
            root.recycle();
        }
        boolean ad = seen[0] && seen[1];
        long now = SystemClock.elapsedRealtime();
        if (root == null) {
            if (now - lastDiagAt >= 5000L) {
                lastDiagAt = now;
                Log.w(Config.TAG, "广告检测: 拿不到窗口内容"
                        + (fromPackage == null ? "" : " (" + fromPackage + ")"));
            }
            return;
        }
        if (seen[0] && !seen[1] && now - lastDiagAt >= 5000L) {
            lastDiagAt = now;
            Log.i(Config.TAG, "广告检测: 看到 fl_splash, 但还没有广告标记");
        }
        if (ad) {
            lastAdAt = now;
            if (!fired) {
                fired = true;
                boolean ok = performGlobalAction(GLOBAL_ACTION_BACK);
                Log.i(Config.TAG, "检测到哔哩哔哩启动广告, 按返回键跳过"
                        + (ok ? "" : " (注入失败)"));
            }
            handler.removeCallbacks(recheck);
            handler.postDelayed(recheck, RECHECK_MS);
        } else if (fired && now - lastAdAt >= REARM_MS) {
            fired = false;
            Log.i(Config.TAG, "广告已结束, 广告跳过重新待命");
        }
    }

    private void scan(AccessibilityNodeInfo node, boolean[] seen) {
        if (node == null || (seen[0] && seen[1])) {
            return;
        }
        String id = node.getViewIdResourceName();
        if (id != null) {
            if (id.endsWith("/fl_splash")) {
                seen[0] = true;
            } else if ((id.endsWith("/fl_ad_video") || id.endsWith("/ll_skip_tip"))
                    && node.isVisibleToUser()) {
                seen[1] = true;
            } else if (id.endsWith("/tv_ad")) {
                CharSequence text = node.getText();
                if (node.isVisibleToUser() && text != null && text.toString().contains("广告")) {
                    seen[1] = true;
                }
            } else if (id.endsWith("/tv_timer")) {
                CharSequence text = node.getText();
                if (node.isVisibleToUser() && text != null && TextUtils.isDigitsOnly(text)) {
                    seen[1] = true;
                }
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            scan(child, seen);
            if (child != null) {
                child.recycle();
            }
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
