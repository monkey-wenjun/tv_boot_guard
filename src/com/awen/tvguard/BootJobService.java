package com.awen.tvguard;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.util.Log;

/** 持久化任务的执行体, 醒来后走和开机广播同一个入口。 */
public class BootJobService extends JobService {
    @Override
    public boolean onStartJob(JobParameters params) {
        Log.i(Config.TAG, "持久化任务唤醒, 开机 " + android.os.SystemClock.elapsedRealtime() / 1000 + " 秒");
        BootStartup.handle(this);
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
