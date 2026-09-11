package com.awen.tvguard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** 开机广播: 启动计时服务, 并把哔哩哔哩拉到前台。 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "null" : intent.getAction();
        Log.i(Config.TAG, "收到开机广播: " + action);
        GuardService.start(context);
        BilibiliLauncher.launchDelayed(context);
    }
}
