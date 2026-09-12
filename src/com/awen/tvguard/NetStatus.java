package com.awen.tvguard;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;
import android.util.Log;

/**
 * 网络就绪判断。
 *
 * 只有"有默认网络 + 系统验证过真的能通外网"才算就绪。这个"验证"标志很关键:
 * 电视刚开机、尤其是从待机唤醒时, 有线网卡会先断开重连, 期间
 * NET_CAPABILITY_VALIDATED 要晚几秒才亮(实测唤醒后网卡断 5~6 秒)。
 * 哔哩哔哩如果在这段窗口里冷启动, 会把"没网"缓存下来并且之后不再自查, 所以
 * 必须等到这个标志才拉起它。
 */
final class NetStatus {
    private NetStatus() {
    }

    static boolean isOnline(Context context) {
        try {
            return queryOnline(context);
        } catch (Exception e) {
            // 权限没给全或 ROM 行为异常时不能让调用方崩掉, 顶多退化成"没网"
            Log.w(Config.TAG, "查询网络状态失败", e);
            return false;
        }
    }

    private static boolean queryOnline(Context context) {
        ConnectivityManager manager =
                (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Network network = manager.getActiveNetwork();
            if (network == null) {
                return false;
            }
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            if (capabilities == null) {
                return false;
            }
            return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        }
        NetworkInfo info = manager.getActiveNetworkInfo();
        return info != null && info.isConnected();
    }

    /** 日志用的网络描述。 */
    static String describe(Context context) {
        try {
            return queryDescribe(context);
        } catch (Exception e) {
            return "查询失败(" + e.getClass().getSimpleName() + ")";
        }
    }

    private static String queryDescribe(Context context) {
        ConnectivityManager manager =
                (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager == null) {
            return "没有 ConnectivityManager";
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Network network = manager.getActiveNetwork();
            NetworkCapabilities capabilities =
                    network == null ? null : manager.getNetworkCapabilities(network);
            if (network == null || capabilities == null) {
                return "没有可用网络";
            }
            String type = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    ? "有线" : (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "Wi-Fi" : "其它");
            return type
                    + (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            ? "/有互联网" : "/无互联网")
                    + (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                            ? "/已验证" : "/未验证");
        }
        NetworkInfo info = manager.getActiveNetworkInfo();
        return info == null ? "没有可用网络" : info.getTypeName() + "/" + info.getState();
    }
}
