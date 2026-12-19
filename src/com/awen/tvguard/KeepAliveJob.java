package com.awen.tvguard;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.util.List;

/**
 * 看门狗任务: 只为"看护已经在跑"的那段时间保活。
 *
 * 2026-12-19 机主定「看护不要开机自启动」(开机停留在启动界面不行), 所以原来那个
 * {@code setPersisted(true) + overrideDeadline(0)} 的一次性开机任务(2002)整个删掉 ——
 * 它是这台电视上唯一可靠的开机唤醒通道, 留着就等于自启。现在:
 *
 * <ul>
 *   <li>只登记 {@link #JOB_ID_WATCHDOG}(2001), 周期取 JobScheduler 允许的最小值 15 分钟;</li>
 *   <li>**不** {@code setPersisted}: 重启之后任务在册表里就没了, 开机什么都不会起来。
 *       看护改由这两条按需拉起 —— 有人打开它(见 {@link MainActivity}), 或者哔哩哔哩真的
 *       开始放(见 {@link AdSkipService}, 无障碍服务由系统开机绑定, 不需要应用自启);</li>
 *   <li>199 上的巡检守护还是会用 {@code cmd jobscheduler run -f com.awen.tvguard 2001}
 *       补服务, 但那只在这一次开机里看护跑过之后才有意义(任务没登记时它是空操作)。</li>
 * </ul>
 */
final class KeepAliveJob {
    static final int JOB_ID_WATCHDOG = 2001;
    private static final long WATCHDOG_PERIOD_MS = 15 * 60 * 1000L;

    private KeepAliveJob() {
    }

    /** 登记看门狗, 幂等。 */
    static void ensure(Context context) {
        JobInfo job = new JobInfo.Builder(JOB_ID_WATCHDOG,
                new ComponentName(context, KeepAliveJobService.class))
                .setPeriodic(WATCHDOG_PERIOD_MS)
                .build();
        JobScheduler scheduler =
                (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null || isScheduled(scheduler, job.getId())) {
            return;
        }
        int result = scheduler.schedule(job);
        Log.i(Config.TAG, "登记看门狗任务 " + job.getId() + ": "
                + (result == JobScheduler.RESULT_SUCCESS ? "成功" : "失败(" + result + ")"));
    }

    /** 取消登记(家长把看护彻底停掉时用)。 */
    static void cancel(Context context) {
        JobScheduler scheduler =
                (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler != null) {
            scheduler.cancel(JOB_ID_WATCHDOG);
        }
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
