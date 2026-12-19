package com.awen.tvguard;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.util.Log;

/**
 * 看门狗任务的执行体: 只把服务叫回来, 不碰屏幕。
 *
 * 开机自启动去掉之后(见 {@link KeepAliveJob}), 这个任务在重启后并不在册, 所以它只在
 * "看护这一阵子确实跑过"的时候负责续命。它绝不会拉起界面 —— 那是以前
 * BootStartup.handle 干的事, 也是"电视开机卡在启动界面"的来源。
 */
public class KeepAliveJobService extends JobService {
    @Override
    public boolean onStartJob(JobParameters params) {
        Log.i(Config.TAG, "看门狗任务唤醒 id=" + params.getJobId()
                + ", 已开机 " + android.os.SystemClock.elapsedRealtime() / 1000 + " 秒");
        GuardService.start(this);
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
