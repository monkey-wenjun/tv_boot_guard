package com.awen.tvguard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 关机闹钟的接收者。
 *
 * 海信 ROM 会在待机时回收后台进程, 实测看护服务被杀过一次, 那样计时就断了。
 * 闹钟由系统托管、不依赖进程存活, 所以到点一定能把应用拉起来执行关机。
 */
public class GuardAlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Log.i(Config.TAG, "关机闹钟到点, 拉起看护服务");
        GuardService.start(context);
    }
}
