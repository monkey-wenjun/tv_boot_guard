package com.awen.tvguard;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.util.List;

/**
 * 持久化开机任务。
 *
 * setPersisted(true) 的任务由系统在重启后自动恢复, 不依赖应用收到任何广播,
 * 所以它是这台电视上唯一可靠的开机唤醒通道。周期取 JobScheduler 允许的最小值
 * 15 分钟: 平时每次醒来只是空转一下, 顺便兼作前台服务被系统杀掉后的看门狗。
 */
final class BootJobScheduler {
    private static final int JOB_ID = 2001;
    private static final long PERIOD_MS = 15 * 60 * 1000L;

    private BootJobScheduler() {
    }

    /** 幂等: 已经在册就不重复登记, 避免把周期计时重置掉。 */
    static void ensureScheduled(Context context) {
        JobScheduler scheduler =
                (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) {
            return;
        }
        if (isScheduled(scheduler)) {
            return;
        }
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(context, BootJobService.class))
                .setPersisted(true)
                .setPeriodic(PERIOD_MS)
                .build();
        int result = scheduler.schedule(job);
        Log.i(Config.TAG, "登记持久化开机任务: "
                + (result == JobScheduler.RESULT_SUCCESS ? "成功" : "失败(" + result + ")"));
    }

    private static boolean isScheduled(JobScheduler scheduler) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return false;
        }
        List<JobInfo> pendingJobs = scheduler.getAllPendingJobs();
        if (pendingJobs == null) {
            return false;
        }
        for (JobInfo job : pendingJobs) {
            if (job.getId() == JOB_ID) {
                return true;
            }
        }
        return false;
    }
}
