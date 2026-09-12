package com.awen.tvguard;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.util.Log;

/** 持久化任务的执行体, 醒来后走和开机广播同一个入口。 */
public class BootJobService extends JobService {
    @Override
    public boolean onStartJob(JobParameters params) {
        Log.i(Config.TAG, "持久化任务唤醒 id=" + params.getJobId()
                + ", 开机 " + android.os.SystemClock.elapsedRealtime() / 1000 + " 秒");
        BootStartup.handle(this);
        // 一次性任务执行完就被系统回收, 由周期任务负责给下次开机补登记
        if (params.getJobId() == BootJobScheduler.JOB_ID_WATCHDOG) {
            BootJobScheduler.ensureBootJob(this);
        }
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
