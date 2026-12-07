package com.cardesk.launcher

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log

/**
 * 原厂桌面（`ecarx.launcher3`）与 CarDesk 单 APK 融合的极薄运行时胶水层。
 *
 * 运行原则：
 * 1. 独立安装（包名非 `ecarx.launcher3`）时完全静默，零副作用；
 * 2. 融合安装（包名为 `ecarx.launcher3`）时：
 *    - 原厂 `ecarx.launcher3.app.App`、`:appsvr`（`AppPane` / `AppPaneService`）、
 *      `LauncherProvider`、`StartupReceiver` 与 `BaseActivity` 的 `EAS_LAUNCH_BAT_*`
 *      开机广播均保持原样运行；
 *    - `ecarx.launcher3.Launcher` 在 `onResume` / `onNewIntent` 末尾调用本类钩子，
 *      在融合模式开启且未触发熔断时，无动画转发到同包内的 [MainActivity]；
 *    - 连续 [CRASH_TRIP_LIMIT] 次未能在启动后标记稳定则自动熔断，回退显示原厂桌面，
 *      防止异常导致车机黑屏。
 */
object FusedHost {

    private const val TAG = "CardeskFusedHost"
    private const val OEM_PACKAGE = "ecarx.launcher3"
    private const val OEM_LAUNCHER_CLASS = "ecarx.launcher3.Launcher"
    private const val PREFS_NAME = "cardesk_fused_host"
    private const val KEY_ENABLED = "fused_enabled"
    private const val KEY_UNSTABLE_STREAK = "unstable_streak"
    private const val KEY_LAST_ATTEMPT_MS = "last_attempt_ms"

    private const val CRASH_TRIP_LIMIT = 3
    private const val CRASH_WINDOW_MS = 30_000L
    private const val REDIRECT_DEBOUNCE_MS = 250L

    const val ACTION_FUSED_MODE = "ecarx.launcher3.ACTION_FUSED_MODE"
    const val EXTRA_ENABLED = "enabled"
    const val EXTRA_SIMULATE_CRASH = "simulateCrash"

    @Volatile
    private var lastRedirectUptimeMs = 0L

    @Volatile
    private var crashHandlerInstalled = false

    @Volatile
    private var cardeskForeground = false

    /** 每次切回原车桌面清空 policy_control 时递增，供 LauncherView 感知并强制重应用策略。 */
    @Volatile
    @JvmField
    var policyResetVersion = 0

    @JvmStatic
    fun isFusedRuntime(context: Context): Boolean =
        context.packageName == OEM_PACKAGE

    /**
     * 安装 CarDesk 异常兜底处理器（仅融合运行态生效，幂等）：
     * 一旦 CarDesk 发生未捕获异常，立即关闭融合模式（持久化）、收起全局 Dock 并拉起原车桌面，
     * 再移交系统默认异常处理器，确保车机绝不黑屏或重启死循环。
     */
    @JvmStatic
    fun installCrashFallback(context: Context) {
        if (!isFusedRuntime(context) || crashHandlerInstalled) return
        synchronized(this) {
            if (crashHandlerInstalled) return
            val appCtx = context.applicationContext
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                if (shouldFallbackForCrash(throwable)) {
                    Log.e(TAG, "uncaught exception in CarDesk on thread=${thread.name}; falling back to OEM Launcher", throwable)
                    runCatching {
                        setFusedModeEnabled(appCtx, false)
                        stopCardeskOverlayServices(appCtx)
                        val intent = Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_HOME)
                            component = ComponentName(OEM_PACKAGE, OEM_LAUNCHER_CLASS)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        }
                        val pi = PendingIntent.getActivity(
                            appCtx,
                            9901,
                            intent,
                            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_UPDATE_CURRENT,
                        )
                        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                        if (am != null) {
                            am.setExact(
                                AlarmManager.ELAPSED_REALTIME,
                                SystemClock.elapsedRealtime() + 400L,
                                pi,
                            )
                            Log.i(TAG, "scheduled OEM Launcher relaunch in 400ms via AlarmManager")
                        } else {
                            appCtx.startActivity(intent)
                        }
                    }.onFailure {
                        Log.e(TAG, "crash fallback schedule OEM failed", it)
                    }
                }
                previous?.uncaughtException(thread, throwable)
            }
            crashHandlerInstalled = true
            Log.i(TAG, "installed CarDesk crash fallback handler")
        }
    }

    private fun shouldFallbackForCrash(throwable: Throwable?): Boolean {
        if (cardeskForeground) return true
        var cur = throwable
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur.stackTrace.any { it.className.startsWith("com.cardesk.launcher.") }) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    @JvmStatic
    fun isFusedModeEnabled(context: Context): Boolean {
        if (!isFusedRuntime(context)) return false
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return sp.getBoolean(KEY_ENABLED, true)
    }

    @JvmStatic
    fun setFusedModeEnabled(context: Context, enabled: Boolean) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply {
                if (enabled) {
                    putInt(KEY_UNSTABLE_STREAK, 0)
                }
            }
            .commit()
        Log.i(TAG, "setFusedModeEnabled($enabled)")
    }

    /**
     * 供 [MainActivity.onResume] 调用：确认 CarDesk 已正常拉起并进入前台，清零熔断计数。
     * 若此前处于原厂桌面模式、用户从原厂应用列表手动点开 CarDesk，则自动恢复融合模式。
     */
    @JvmStatic
    fun markCardeskStable(context: Context) {
        if (!isFusedRuntime(context)) return
        cardeskForeground = true
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val wasDisabled = !sp.getBoolean(KEY_ENABLED, true)
        val streak = sp.getInt(KEY_UNSTABLE_STREAK, 0)
        if (wasDisabled || streak != 0) {
            sp.edit()
                .putBoolean(KEY_ENABLED, true)
                .putInt(KEY_UNSTABLE_STREAK, 0)
                .apply()
            Log.i(TAG, "markCardeskStable: restored fused=$wasDisabled, reset streak=$streak")
        }
    }

    /**
     * 供 `ecarx.launcher3.Launcher.onResume()` 末尾调用。
     */
    @JvmStatic
    fun onOemLauncherResume(activity: Activity) {
        redirectIfNeeded(activity, fromNewIntent = false)
    }

    /**
     * 供 `ecarx.launcher3.Launcher.onNewIntent(Intent)` 末尾调用。
     */
    @JvmStatic
    fun onOemLauncherNewIntent(activity: Activity, intent: Intent?) {
        redirectIfNeeded(activity, fromNewIntent = true)
    }

    /**
     * 显式切回原厂桌面（关闭融合模式、收起 CarDesk 全局 Dock 并拉起 `ecarx.launcher3.Launcher`）。
     */
    @JvmStatic
    fun switchToOemLauncher(context: Context) {
        if (!isFusedRuntime(context)) return
        cardeskForeground = false
        setFusedModeEnabled(context, false)
        stopCardeskOverlayServices(context)
        runCatching {
            val intent = Intent(Intent.ACTION_MAIN).apply {
                component = ComponentName(OEM_PACKAGE, OEM_LAUNCHER_CLASS)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            }
            context.startActivity(intent)
            if (context is Activity) {
                context.overridePendingTransition(0, 0)
            }
        }.onFailure {
            Log.e(TAG, "switchToOemLauncher failed", it)
        }
    }

    private fun stopCardeskOverlayServices(context: Context) {
        val appCtx = context.applicationContext
        policyResetVersion++
        runCatching {
            appCtx.stopService(
                Intent(appCtx, com.cardesk.launcher.core.dock.GlobalDockService::class.java)
            )
            Log.i(TAG, "stopped GlobalDockService for OEM Launcher mode")
        }.onFailure {
            Log.w(TAG, "stop GlobalDockService failed", it)
        }
        // 即使 GlobalDockService 当时未运行，也主动清空 policy_control 让原车 Dock 默认显示
        Thread {
            runCatching {
                com.cardesk.launcher.core.dock.GlobalDockPolicyGate.restore(appCtx)
            }.onFailure {
                Log.w(TAG, "restore OEM dock policy failed", it)
            }
        }.apply {
            name = "cardesk-fused-restore-oem-bars"
            isDaemon = true
            start()
        }
    }

    /**
     * 资源 ID 动态解析：融合打包会合并 `resources.arsc` 并重新分配 drawable ID，
     * 优先按资源名查找当前包内 ID，独立包则直接命中或回落编译期 [fallbackId]。
     */
    @JvmStatic
    fun drawableId(context: Context, name: String, fallbackId: Int): Int {
        val resolved = context.resources.getIdentifier(name, "drawable", context.packageName)
        return if (resolved != 0) resolved else fallbackId
    }

    private fun redirectIfNeeded(activity: Activity, fromNewIntent: Boolean) {
        if (!isFusedRuntime(activity)) return
        if (!isFusedModeEnabled(activity)) {
            Log.i(TAG, "fused mode disabled; staying on OEM Launcher")
            return
        }
        val now = SystemClock.uptimeMillis()
        if (!fromNewIntent && now - lastRedirectUptimeMs < REDIRECT_DEBOUNCE_MS) {
            return
        }
        if (isCircuitTripped(activity)) {
            Log.w(TAG, "circuit breaker tripped; falling back to OEM Launcher")
            return
        }
        lastRedirectUptimeMs = now
        recordLaunchAttempt(activity)
        runCatching {
            val intent = Intent(activity, MainActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                addCategory(Intent.CATEGORY_HOME)
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            activity.startActivity(intent)
            activity.overridePendingTransition(0, 0)
            Log.i(TAG, "redirected OEM Launcher -> CarDesk MainActivity (fromNewIntent=$fromNewIntent)")
        }.onFailure {
            Log.e(TAG, "redirect to CarDesk MainActivity failed; staying on OEM Launcher", it)
        }
    }

    private fun isCircuitTripped(context: Context): Boolean {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val streak = sp.getInt(KEY_UNSTABLE_STREAK, 0)
        val lastMs = sp.getLong(KEY_LAST_ATTEMPT_MS, 0L)
        if (streak < CRASH_TRIP_LIMIT) return false
        return System.currentTimeMillis() - lastMs < CRASH_WINDOW_MS
    }

    private fun recordLaunchAttempt(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastMs = sp.getLong(KEY_LAST_ATTEMPT_MS, 0L)
        val prevStreak = if (now - lastMs < CRASH_WINDOW_MS) sp.getInt(KEY_UNSTABLE_STREAK, 0) else 0
        sp.edit()
            .putInt(KEY_UNSTABLE_STREAK, prevStreak + 1)
            .putLong(KEY_LAST_ATTEMPT_MS, now)
            .commit()
    }

    /**
     * 调试与快捷切换广播：
     * `adb shell am broadcast -a ecarx.launcher3.ACTION_FUSED_MODE --ez enabled false`
     * 可一键在「CarDesk 融合模式 ↔ 原厂桌面模式」之间切换。
     */
    class ModeSwitchReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action != ACTION_FUSED_MODE) return
            if (intent.getBooleanExtra(EXTRA_SIMULATE_CRASH, false)) {
                Log.w(TAG, "ModeSwitchReceiver: triggering simulated CarDesk crash for fallback verification")
                throw RuntimeException("Simulated CarDesk crash for OEM fallback test")
            }
            val enabled = intent.getBooleanExtra(EXTRA_ENABLED, true)
            setFusedModeEnabled(context, enabled)
            if (!enabled) {
                stopCardeskOverlayServices(context)
            }
            val target = if (enabled) {
                Intent(context, MainActivity::class.java).apply {
                    action = Intent.ACTION_MAIN
                    addCategory(Intent.CATEGORY_HOME)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                }
            } else {
                Intent(Intent.ACTION_MAIN).apply {
                    component = ComponentName(OEM_PACKAGE, OEM_LAUNCHER_CLASS)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                }
            }
            runCatching { context.startActivity(target) }
                .onFailure { Log.e(TAG, "ModeSwitchReceiver startActivity failed", it) }
        }
    }
}
