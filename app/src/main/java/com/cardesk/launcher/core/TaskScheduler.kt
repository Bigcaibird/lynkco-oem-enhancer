package com.cardesk.launcher.core

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 计划任务的真实调度， `TaskScheduler`
 * （开机闹钟、 桌面内调度）。
 *
 * ## 两种条件走两条路
 *
 * - `BOOT_COMPLETE`（开机后）：`AlarmManager.setExact(ELAPSED_REALTIME_WAKEUP, delay + elapsedRealtime())`，
 *   到点由广播接收器 `TaskReceiver` 执行动作，任务 id 通过 intent extra 传递。
 * - `LAUNCH_OPEN`（进入桌面后）：**进程内 Handler** 延迟执行
 *   不走 AlarmManager —— 桌面已经在前台了，用闹钟反而要等广播。
 *   还会跳过「目标就是自己」的自杀任务，延迟 0 时立刻执行。
 *
 * 免激活版不做「未激活 5 秒后重试 ×12」的循环，任务只按自身延迟执行一次。
 */
object TaskScheduler {

    const val EXTRA_TASK_ID = "scheduled_task_id"

    /**
     * 「本次开机」的登记标记：登记那一刻的**墙上时钟**（毫秒）。
     *
     * 用来判断「现在」和「上次登记开机任务时」是不是**同一次开机**。
     */
    private const val KEY_BOOT_MARK_WALL = "sched_task_boot_mark_wall"

    /**
     * 「本次开机」的登记标记：登记那一刻的**开机时长**（`SystemClock.elapsedRealtime`，毫秒）。
     *
     * 设备一重启它就归零，所以它和墙上时钟一对，就能认出「中间重启过」。
     */
    private const val KEY_BOOT_MARK_ELAPSED = "sched_task_boot_mark_elapsed"

    /**
     * 墙上时钟允许的漂移（毫秒）。
     *
     * 同一次开机里：墙上时钟与「开机时长」同步前进 ⇒ 差值为 0；
     * 中间重启过：墙上时钟继续走、开机时长归零 ⇒ 差值 = 重启到现在的间隔。
     */
    private const val BOOT_SESSION_DRIFT_TOLERANCE_MS = 5_000L

    /**
     * 「桌面启动兜底」的窗口：开机后这么多毫秒内，才认为「桌面是刚开机起来的」。
     *
     * 超过这个窗口还去登记开机任务 = 用户在开机很久之后重启了桌面，
     * 那时候再补跑「开机后」任务是错的（它已经在开机那一刻跑过了）。
     */
    const val BOOT_FALLBACK_WINDOW_MS = 120_000L

    /** 桌面内任务的延迟执行器（`TaskScheduler.MAIN_HANDLER`）。 */
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 正在等待的桌面内任务（`TaskScheduler.PENDING_LAUNCH_TASKS`）。 */
    private val pendingLaunch = LinkedHashMap<String, Runnable>()

    /**
     * 开机后的任务：走 AlarmManager。
     *
     * ## 谁调它
     *
     * - [com.cardesk.launcher.BootReceiver] 收到 `BOOT_COMPLETED` 时（**主路径**）；
     * - [scheduleBootTasksOnLauncherStart] 在桌面冷启动时兜底（有些车机不发开机广播）。
     *
     * ## 为什么以前这条任务永远不执行
     *
     * 这个方法以前**全工程没有任何调用点** —— 只有 `scheduleLaunchTasks`
     * 挂在桌面启动上。于是「开机完成后」类任务既没有闹钟、也没有别的触发口，
     * 用户配了也是摆设（这是「自动任务没工作」的第一处硬缺陷）。
     *
     * 现在每次开机都会重新登记一遍闹钟，任务才能**每次开机都跑**。
     */
    fun scheduleBootTasks(context: Context, prefs: Prefs, trigger: String) {
        if (isSameBootSession(prefs)) {
            // 同一次开机已经登记过 —— 再登记一遍只会把触发时间往后推，
            // 而且「桌面启动兜底」紧接着也会来一次（开机广播 + 桌面起来，两个入口）。
            Logx.i(LogTags.TASK, "本次开机已登记过开机任务，跳过", "trigger" to trigger)
            return
        }
        val tasks = ScheduledTasks.load(prefs)
        val selected = tasks.filter { it.enabled && it.condition == ScheduledTasks.COND_BOOT }
        // 排障场景：开机任务「没跑」—— 先看这次到底注册了几条闹钟
        Logx.i(
            LogTags.TASK,
            "注册开机任务闹钟",
            "trigger" to trigger,
            "total" to tasks.size,
            "selected" to selected.size,
        )
        selected.forEach { scheduleBoot(context, it) }
        markBootSession(prefs)
    }

    /**
     * 桌面冷启动时的开机任务兜底。
     *
     * 有些车机冷启动**不发** `BOOT_COMPLETED`（`BootReceiver` 里也写了这句话），
     * 那时「开机后」任务就永远没人登记。
     * 这里在桌面刚起来（开机 2 分钟内）补登记一次；
     * 开机很久之后用户重启桌面，**不补**（那不是开机那一刻）。
     */
    fun scheduleBootTasksOnLauncherStart(context: Context, prefs: Prefs) {
        val uptime = SystemClock.elapsedRealtime()
        if (uptime > BOOT_FALLBACK_WINDOW_MS) return
        scheduleBootTasks(context, prefs, "桌面启动兜底")
    }

    /**
     * 现在和「上次登记开机任务时」是不是**同一次开机**。
     *
     * 判据：把上次登记时的墙上时钟按开机时长的增量外推，和现在的墙上时钟比。
     *
     * - 同一次开机：两者相等（差值 ≈ 0）⇒ 是；
     * - 中间重启过：开机时长归零、外推值比现在早很多 ⇒ 不是。
     *
     * 只靠 `elapsedRealtime` 比不了 —— 重启后它从小数重新开始，
     * 上一轮登记时的值完全可能比这一轮现在的值还大。
     */
    private fun isSameBootSession(prefs: Prefs): Boolean {
        val wall = prefs.longValue(KEY_BOOT_MARK_WALL, -1L)
        val elapsed = prefs.longValue(KEY_BOOT_MARK_ELAPSED, -1L)
        if (wall < 0L || elapsed < 0L) return false
        val nowElapsed = SystemClock.elapsedRealtime()
        val expectedWall = wall + (nowElapsed - elapsed)
        val drift = System.currentTimeMillis() - expectedWall
        // 漂移为负 = 系统时钟被往回调了，保守当成「同一次开机」（不重复登记）。
        return drift < BOOT_SESSION_DRIFT_TOLERANCE_MS
    }

    /** 记下「本次开机已经登记过开机任务」。 */
    private fun markBootSession(prefs: Prefs) {
        prefs.setLongValue(KEY_BOOT_MARK_WALL, System.currentTimeMillis())
        prefs.setLongValue(KEY_BOOT_MARK_ELAPSED, SystemClock.elapsedRealtime())
    }

    /**
     * 进入桌面后的任务：走进程内 Handler。
     *
     * ## 谁调它
     *
     * [com.cardesk.launcher.oem.OemCardEnhancer.onLauncherResume] ——
     * 原车桌面 Activity 的 `onResume` 钩子，也就是**每次真正回到桌面**。
     *
     * ## 为什么以前这条任务也永远不执行
     *
     * 以前唯一的调用点在 `MainActivity.startLaunchServices` 里，而 `MainActivity`
     * **在成品 APK 里根本没注册成 Activity**（成品是把原车 `ecarx.launcher3.Launcher`
     * 打补丁，HOME 活动是原车那个）。所以这行代码在成品里是死代码。
     */
    fun scheduleLaunchTasks(context: Context, prefs: Prefs) {
        val tasks = ScheduledTasks.load(prefs)
        val selected = tasks.filter { it.enabled && it.condition == ScheduledTasks.COND_LAUNCH }
        // 排障场景：进桌面任务「没跑」—— 先看这次挂了几条进程内延迟
        Logx.i(LogTags.TASK, "注册进桌面任务延迟", "total" to tasks.size, "selected" to selected.size)
        selected.forEach { scheduleLaunch(context, it, restartIfPending = false) }
    }

    /** 按条件分发（任务编辑器保存后调用）。 */
    fun schedule(context: Context, task: ScheduledTask) {
        // 排障场景：保存任务后到底走了闹钟还是进程内延迟
        Logx.i(
            LogTags.TASK,
            "任务调度分发",
            "id" to task.id,
            "condition" to task.condition,
            "action" to task.action,
            "delaySeconds" to task.delaySeconds,
        )
        if (!ScheduledTasks.isStartupCondition(task.condition)) {
            cancel(context, task.id)
            return
        }
        if (task.condition == ScheduledTasks.COND_LAUNCH) {
            scheduleLaunch(context, task)
        } else {
            // 「开机完成后」类任务：保存时先挂一条闹钟（相当于「设备已经开好了，
            // 补跑一次」），**每次开机**还会由 [scheduleBootTasks] 重新登记 ——
            // 只靠保存时这一条，闹钟是一次性的，跑完就没了，下次开机不会再跑。
            scheduleBoot(context, task)
        }
    }

    /** 开机闹钟。 */
    private fun scheduleBoot(context: Context, task: ScheduledTask) {
        if (task.id.isBlank()) {
            Logx.w(LogTags.TASK, "注册开机闹钟失败：任务 id 为空")
            return
        }
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        if (am == null) {
            // 排障场景：拿不到 AlarmManager，闹钟根本注册不了
            Logx.w(LogTags.TASK, "注册开机闹钟失败：拿不到 AlarmManager", "id" to task.id)
            return
        }
        val trigger = SystemClock.elapsedRealtime() + task.delaySeconds.coerceAtLeast(0) * 1000L
        val pi = pendingIntent(context, task.id)
        // 精确闹钟在 Android 12+ 需要额外授权，这里记录到底用的哪条路径
        var exact = true
        var failed = false
        runCatching {
            //  是 **API 31** 才有的方法，
            // 本项目 compileSdk 29（一致）编不到 —— 用反射问一次。
            val canExact = if (Build.VERSION.SDK_INT < 31) {
                true
            } else {
                runCatching {
                    AlarmManager::class.java.getMethod("canScheduleExactAlarms")
                        .invoke(am) as? Boolean ?: true
                }.getOrDefault(true)
            }
            if (!canExact) {
                exact = false
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi)
            }
        }.onFailure {
            failed = true
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi)
        }
        // 排障场景：开机任务没触发 —— 看这条确认闹钟注册成功、延迟是多少、是精确还是非精确
        Logx.i(
            LogTags.TASK,
            "已注册开机任务闹钟",
            "id" to task.id,
            "condition" to task.condition,
            "target" to task.target,
            "delaySeconds" to task.delaySeconds,
            "exact" to exact,
            "fallback" to failed,
        )
    }

    /**
     * 桌面内调度
     * 目标是自己的任务跳过；延迟 0 立刻执行；否则 post 到进程内 Handler。
     *
     * @param restartIfPending 已在等待中的任务要不要重新计时。
     *        任务编辑器保存后要重新计时（延迟可能改了）；
     *        「回到桌面」这条路上**不重新计时** —— 用户在延迟窗口内来回切两次，
     *        任务被一次次往后推就永远等不到。
     */
    private fun scheduleLaunch(
        context: Context,
        task: ScheduledTask,
        restartIfPending: Boolean = true,
    ) {
        if (task.id.isBlank()) {
            Logx.w(LogTags.TASK, "注册进桌面延迟失败：任务 id 为空")
            return
        }
        if (task.target.isNotBlank() && task.target == context.packageName) {
            // 排障场景：任务是「打开桌面自己」会被跳过，看起来像没跑
            Logx.i(
                LogTags.TASK,
                "跳过进桌面任务：目标是桌面自身",
                "id" to task.id,
                "target" to task.target,
            )
            return
        }
        if (!restartIfPending && isPending(task.id)) {
            Logx.i(
                LogTags.TASK,
                "进桌面任务已在等待中，不重复计时",
                "id" to task.id,
                "target" to task.target,
            )
            return
        }
        cancelPending(task.id)
        val delayMs = task.delaySeconds.coerceAtLeast(0) * 1000L
        if (delayMs <= 0L) {
            Logx.i(
                LogTags.TASK,
                "进桌面任务立即执行",
                "id" to task.id,
                "condition" to task.condition,
                "target" to task.target,
            )
            executeTask(context, task)
            return
        }
        val runnable = Runnable {
            synchronized(pendingLaunch) { pendingLaunch.remove(task.id) }
            val current = ScheduledTasks.load(Prefs(context)).firstOrNull { it.id == task.id }
            if (current == null) {
                // 排障场景：延迟到期但任务已经被删了
                Logx.w(LogTags.TASK, "进桌面任务到期：任务已不存在", "id" to task.id)
                return@Runnable
            }
            if (!current.enabled || current.condition != ScheduledTasks.COND_LAUNCH) {
                // 排障场景：延迟到期但任务被停用/改了条件
                Logx.i(
                    LogTags.TASK,
                    "进桌面任务到期：已停用或条件已变更，跳过",
                    "id" to task.id,
                    "enabled" to current.enabled,
                    "condition" to current.condition,
                )
                return@Runnable
            }
            Logx.i(
                LogTags.TASK,
                "进桌面任务触发",
                "id" to task.id,
                "condition" to current.condition,
                "action" to current.action,
                "target" to current.target,
                "delaySeconds" to current.delaySeconds,
            )
            executeTask(context, current)
        }
        synchronized(pendingLaunch) { pendingLaunch[task.id] = runnable }
        mainHandler.postDelayed(runnable, delayMs)
        // 排障场景：进桌面任务「没跑」—— 看这条确认延迟是否挂上了
        Logx.i(
            LogTags.TASK,
            "已注册进桌面任务延迟",
            "id" to task.id,
            "target" to task.target,
            "delaySeconds" to task.delaySeconds,
        )
    }

    fun cancel(context: Context, taskId: String) {
        val hadPending = cancelPending(taskId)
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        if (am == null) {
            Logx.w(LogTags.TASK, "取消任务失败：拿不到 AlarmManager", "id" to taskId)
            return
        }
        am.cancel(pendingIntent(context, taskId))
        // 排障场景：删任务后旧闹钟还在不在 —— 看这条确认已取消
        Logx.i(LogTags.TASK, "已取消任务调度", "id" to taskId, "hadPending" to hadPending)
    }

    private fun cancelPending(taskId: String): Boolean {
        val runnable = synchronized(pendingLaunch) { pendingLaunch.remove(taskId) } ?: return false
        mainHandler.removeCallbacks(runnable)
        return true
    }

    /** 这条任务是不是已经在等延迟了。 */
    private fun isPending(taskId: String): Boolean =
        synchronized(pendingLaunch) { pendingLaunch.containsKey(taskId) }

    /**
     * 执行任务动作
     * 打开应用 / 打开链接 / 开热点 / 关热点。
     */
    fun executeTask(context: Context, task: ScheduledTask) {
        when (task.action) {
            ScheduledTasks.ACTION_URL -> {
                if (task.target.isNotBlank()) {
                    val ok = runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(task.target))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }.isSuccess
                    // 排障场景：打开链接失败（多半是 URL 非法或没有能处理的 App）
                    if (ok) {
                        Logx.i(LogTags.TASK, "任务执行成功：打开链接", "id" to task.id, "target" to task.target)
                    } else {
                        Logx.w(LogTags.TASK, "任务执行失败：打开链接", "id" to task.id, "target" to task.target)
                    }
                } else {
                    Logx.w(LogTags.TASK, "任务执行失败：打开链接但地址为空", "id" to task.id)
                }
            }
            ScheduledTasks.ACTION_HOTSPOT_ON,
            ScheduledTasks.ACTION_HOTSPOT_OFF,
            -> HotspotController.executeTaskAction(context, task)
            ScheduledTasks.ACTION_APP -> {
                if (task.target.isBlank()) {
                    Logx.w(LogTags.TASK, "任务执行失败：目标应用为空", "id" to task.id)
                    return
                }
                val launch = context.packageManager.getLaunchIntentForPackage(task.target)
                if (launch == null) {
                    // 排障场景：目标应用被卸载了
                    Logx.w(LogTags.TASK, "任务执行失败：目标应用无启动入口", "id" to task.id, "target" to task.target)
                    return
                }
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val ok = runCatching { context.startActivity(launch) }.isSuccess
                if (ok) {
                    Logx.i(LogTags.TASK, "任务执行成功：打开应用", "id" to task.id, "target" to task.target)
                } else {
                    Logx.w(LogTags.TASK, "任务执行失败：打开应用", "id" to task.id, "target" to task.target)
                }
            }
            else -> AutomationEngine.executeAction(context, task)
        }
    }

    private fun pendingIntent(context: Context, taskId: String): PendingIntent {
        val intent = Intent(context, TaskReceiver::class.java)
            .setAction(TaskReceiver.ACTION_FIRE)
            .setData(android.net.Uri.parse("cardesk://task/$taskId"))
            .putExtra(EXTRA_TASK_ID, taskId)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getBroadcast(context, taskId.hashCode(), intent, flags)
    }
}
