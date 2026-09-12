package com.awen.tvguard;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.util.List;

/**
 * 持久化开机任务, 两个任务配合使用。
 *
 * setPersisted(true) 的任务由系统在重启后自动恢复, 不依赖应用收到任何广播,
 * 所以它是这台电视上唯一可靠的开机唤醒通道:
 *
 * - {@link #JOB_ID_BOOT} 一次性任务, overrideDeadline(0) 让它在开机后尽快执行,
 *   用来保证哔哩哔哩及时出现在前台。
 * - {@link #JOB_ID_WATCHDOG} 周期任务, 取 JobScheduler 允许的最小周期 15 分钟。
 *   它负责给下次开机重新登记上面那个一次性任务(一次性任务执行完就被系统回收了),
 *   顺便兼作前台服务被系统杀掉后的看门狗。
 *
 * 注意: 周期任务的首次执行是从开机时刻起算的 —— 实测开机后 963 秒才醒, 所以
 * 绝不能拿它当开机触发的唯一通道。
 */
final class BootJobScheduler {
    static final int JOB_ID_WATCHDOG = 2001;
    private static final int JOB_ID_BOOT = 2002;
    private static final long WATCHDOG_PERIOD_MS = 15 * 60 * 1000L;

    private BootJobScheduler() {
    }

    /** 两个任务一起登记, 幂等。 */
    static void ensureAll(Context context) {
        ensureWatchdog(context);
        ensureBootJob(context);
    }

    /** 周期看门狗。 */
    static void ensureWatchdog(Context context) {
        JobInfo job = new JobInfo.Builder(JOB_ID_WATCHDOG,
                new ComponentName(context, BootJobService.class))
                .setPersisted(true)
                .setPeriodic(WATCHDOG_PERIOD_MS)
                .build();
        schedule(context, job);
    }

    /** 开机后尽快执行的一次性任务。 */
    static void ensureBootJob(Context context) {
        JobInfo job = new JobInfo.Builder(JOB_ID_BOOT,
                new ComponentName(context, BootJobService.class))
                .setPersisted(true)
                .setOverrideDeadline(0)
                .build();
        schedule(context, job);
    }

    private static void schedule(Context context, JobInfo job) {
        JobScheduler scheduler =
                (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) {
            return;
        }
        if (isScheduled(scheduler, job.getId())) {
            return;
        }
        int result = scheduler.schedule(job);
        Log.i(Config.TAG, "登记持久化任务 " + job.getId() + ": "
                + (result == JobScheduler.RESULT_SUCCESS ? "成功" : "失败(" + result + ")"));
    }

    private static boolean isScheduled(JobScheduler scheduler, int jobId) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return false;
        }
        List<JobInfo> pendingJobs = scheduler.getAllPendingJobs();
        if (pendingJobs == null) {
            return false;
        }
        for (JobInfo job : pendingJobs) {
            if (job.getId() == jobId) {
                return true;
            }
        }
        return false;
    }
}
