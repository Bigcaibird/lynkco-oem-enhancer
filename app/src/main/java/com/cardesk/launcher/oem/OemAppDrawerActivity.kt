package com.cardesk.launcher.oem

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.widget.FrameLayout
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.oem.drawer.OemAppDrawerView
import java.lang.ref.WeakReference

/**
 * 增强应用抽屉宿主 Activity（820A / E03 统一接管原厂 `ecarx.launcher3/.AppPane`）。
 *
 * 保持顶部状态栏与底部原厂空调 Dock 常驻可见，跟随日夜模式无缝切换深浅磨砂玻璃。
 */
class OemAppDrawerActivity : Activity() {

    private var drawerView: OemAppDrawerView? = null
    private lateinit var rootCanvas: FrameLayout
    private var currentNight: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Logx.init(applicationContext)
        liveRef = WeakReference(this)
        OemCardEnhancer.restoreOemSystemBars(this)
        runCatching { com.cardesk.launcher.oem.drawer.Oem820aOptimizer.ensureSafetyCriticalEnabled(applicationContext) }

        currentNight = resolveInitialNight()
        applyStatusBarTheme(currentNight)

        rootCanvas = FrameLayout(this).apply {
            background = createBackdropDrawable(currentNight)
        }
        val view = OemAppDrawerView(
            context = this,
            night = currentNight,
            onClose = { closeToHome() },
            onAppLaunched = { finishAfterLaunch() },
        )
        drawerView = view
        rootCanvas.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(rootCanvas)
        Logx.i(LogTags.DRAWER, "打开增强应用抽屉", "night" to currentNight, "target" to OemTargetProfile.targetId)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_TOGGLE_CLOSE, false) == true) {
            closeToHome()
            return
        }
        drawerView?.reloadApps()
    }

    override fun onResume() {
        super.onResume()
        isForeground = true
        lastResumedAtMs = SystemClock.elapsedRealtime()
        OemCardEnhancer.restoreOemSystemBars(this)
        applyStatusBarTheme(currentNight)
        drawerView?.reloadApps()
    }

    override fun onPause() {
        super.onPause()
        isForeground = false
    }

    override fun onDestroy() {
        isForeground = false
        drawerView?.release()
        drawerView = null
        if (liveRef?.get() === this) liveRef = null
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (drawerView?.dismissModal() == true) return
        closeToHome()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val newNight = (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (newNight != currentNight) {
            currentNight = newNight
            applyStatusBarTheme(currentNight)
            rootCanvas.background = createBackdropDrawable(currentNight)
            drawerView?.updateNightMode(currentNight)
        }
    }

    private fun closeToHome() {
        OemCardEnhancer.returnToOemHome(this)
        finish()
        overridePendingTransition(0, 0)
    }

    private fun finishAfterLaunch() {
        finish()
        overridePendingTransition(0, 0)
    }

    private fun resolveInitialNight(): Boolean {
        val prefs = Prefs(applicationContext)
        if (!prefs.dayNightEnabled) return false
        prefs.lastAppliedNight()?.let { return it }
        return (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    private fun applyStatusBarTheme(night: Boolean) {
        runCatching {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            @Suppress("DEPRECATION")
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
            window.statusBarColor = if (night) 0xFF0A1018.toInt() else 0xFFECF3FA.toInt()
        }
    }

    private fun createBackdropDrawable(night: Boolean): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            if (night) {
                intArrayOf(0xFF08141E.toInt(), 0xFF0B1826.toInt(), 0xFF050A12.toInt())
            } else {
                intArrayOf(0xFFDDEEFF.toInt(), 0xFFEAF4F8.toInt(), 0xFFDCF0EE.toInt())
            },
        )

    companion object {
        const val EXTRA_TOGGLE_CLOSE = "toggle_close"

        @Volatile
        internal var isForeground: Boolean = false

        @Volatile
        internal var lastResumedAtMs: Long = 0L

        @Volatile
        private var liveRef: WeakReference<OemAppDrawerActivity>? = null
    }
}

/**
 * 供 `AppPane.smali` 调用的极薄静态接管桥接（同时支持 820A 与 E03）：
 * - 当设置中「增强应用抽屉」开启时，拦截 `AppPane` 并无闪烁重定向到 [OemAppDrawerActivity]；
 * - 若 [OemAppDrawerActivity] 已在前台（再次点击底栏抽屉键），则切换关闭回原车桌面；
 * - 若设置关闭，直接返回 `false` 放行领克原厂 `AppPane`。
 */
object OemAppDrawerHost {

    private const val DISABLED_FLAG_FILE = "oem_drawer_disabled.flag"

    /** 跨进程同步开关状态（`:appsvr` 中的 `AppPane` 读取文件标记无 SharedPreferences 跨进程缓存延迟）。 */
    @JvmStatic
    fun syncEnabledFlag(ctx: android.content.Context, enabled: Boolean) {
        runCatching {
            val f = java.io.File(ctx.applicationContext.filesDir, DISABLED_FLAG_FILE)
            if (enabled) {
                if (f.exists()) f.delete()
            } else {
                if (!f.exists()) f.writeText("0")
            }
        }
    }

    private fun isEnabledCrossProcess(ctx: android.content.Context): Boolean {
        val flagFile = java.io.File(ctx.filesDir, DISABLED_FLAG_FILE)
        if (flagFile.exists()) return false
        return runCatching { Prefs(ctx).oemEnhancedDrawerEnabled }.getOrDefault(true)
    }

    @Suppress("DEPRECATION")
    private fun isDrawerTopCrossProcess(ctx: android.content.Context): Boolean {
        if (OemAppDrawerActivity.isForeground) return true
        return runCatching {
            val am = ctx.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            val top = am?.getRunningTasks(2)?.firstOrNull { t ->
                val cls = t.topActivity?.className.orEmpty()
                !cls.endsWith(".AppPane")
            }
            top?.topActivity?.className == OemAppDrawerActivity::class.java.name
        }.getOrDefault(false)
    }

    @JvmStatic
    fun maybeRedirectFromAppPane(appPaneActivity: Activity): Boolean {
        val ctx = appPaneActivity.applicationContext ?: appPaneActivity
        if (!isEnabledCrossProcess(ctx)) return false

        val intent = Intent().apply {
            component = ComponentName(ctx.packageName, OemAppDrawerActivity::class.java.name)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            if (isDrawerTopCrossProcess(ctx)) {
                putExtra(OemAppDrawerActivity.EXTRA_TOGGLE_CLOSE, true)
            }
        }
        return runCatching {
            ctx.startActivity(intent)
            runCatching { appPaneActivity.overridePendingTransition(0, 0) }
            runCatching { appPaneActivity.finish() }
            true
        }.getOrElse { e ->
            Logx.w(LogTags.DRAWER, "重定向增强应用抽屉失败，放行原厂 AppPane", e)
            false
        }
    }
}
