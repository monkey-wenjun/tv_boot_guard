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
        if (packageName == null
                || (!Config.BILIBILI_PACKAGE.contentEquals(packageName)
                && !Config.BILIBILI_PHONE_PACKAGE.contentEquals(packageName))) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastCheckAt < CHECK_THROTTLE_MS) {
            return;
        }
        lastCheckAt = now;
        checkAd(packageName.toString());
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
