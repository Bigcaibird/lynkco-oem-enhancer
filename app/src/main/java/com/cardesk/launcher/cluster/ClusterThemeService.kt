package com.cardesk.launcher.cluster

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import com.cardesk.launcher.R
import com.cardesk.launcher.oem.OemTargetProfile
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.oem.OemCardEnhancer
import com.cardesk.launcher.vehicle.VehicleController
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy

/**
 * 820A 仪表主题守护服务（移植自 lynkco-carlink 9 套 1920×720 硬件加速仪表主题）。
 *
 * ## 核心显示约束
 * **仅在车机高德开始向仪表投屏时才叠加显示仪表主题；不投屏时彻底撤下悬浮窗、不占用仪表画面。**
 *
 * ## 判定机制（被动监听，绝不主动抢占仪表）
 * 1. **主信号 — ECARX AdaptAPI `IDimMenuInteraction`**：
 *    订阅 `onChangeNaviMode(mode)` 并定时校验 `getNaviMode()`：
 *    - `NAVI_MODE_FULL (3)` / `NAVI_MODE_AR (4)` ⇒ 仪表已切入高德地图投屏态；
 *    - `NAVI_MODE_OFF (1)` / `NAVI_MODE_SIMPLIFY (2)` ⇒ 退出全屏投屏，立刻拆窗。
 * 2. **来源过滤 — 仅认车机高德、避让 CarLink**：
 *    - 监听 `AUTONAVI_STANDARD_BROADCAST_SEND`（`KEY_TYPE=10019`）：
 *      - 若发送方为 `com.lynkco.carlink` 且 `EXTRA_STATE=8`，判定 CarLink 正在投仪表，本服务自动退让避免双层重叠；
 *      - 若为车机高德首帧就绪（`EXTRA_STATE=8`）则标记高德投屏活跃，收到 `EXTRA_STATE=9` 则清除；
 *    - 要求高德进程（`com.autonavi.*`）存活。
 * 3. **副屏安全筛选**：
 *    - 仅选择 `DISPLAY_CATEGORY_PRESENTATION` 中 `displayId > 0` 的物理仪表屏，
 *      严格排除 `ActivityViewVirtualDisplay` / `PipMirror` 等画中画虚拟屏，绝不会误叠到中控画中画上。
 */
class ClusterThemeService : Service() {

    companion object {
        private const val CHANNEL_ID = "cardesk_cluster_theme"
        private const val NOTIF_ID = 4208

        private const val ACTION_APPLY = "com.cardesk.launcher.CLUSTER_THEME_APPLY"
        private const val ACTION_REFRESH = "com.cardesk.launcher.CLUSTER_THEME_REFRESH"
        private const val ACTION_STOP = "com.cardesk.launcher.CLUSTER_THEME_STOP"
        const val ACTION_TEST_PREVIEW = "com.cardesk.launcher.CLUSTER_THEME_TEST"
        const val EXTRA_TEST_ACTIVE = "active"
        const val EXTRA_TEST_THEME = "theme"

        private const val ACTION_AMAP_BROADCAST_SEND = "AUTONAVI_STANDARD_BROADCAST_SEND"
        private const val KEY_TYPE_GUIDE_STATE = 10019
        private const val STATE_FIRST_FRAME_READY = 8
        private const val STATE_EXIT_NAVI = 9
        private const val CARLINK_PKG = "com.lynkco.carlink"

        private const val NAVI_MODE_OFF = 1
        private const val NAVI_MODE_SIMPLIFY = 2
        private const val NAVI_MODE_FULL = 3
        private const val NAVI_MODE_AR = 4

        private const val POLL_DIM_MS = 1_500L
        private const val FEED_TELEMETRY_MS = 300L
        private const val AMAP_HEARTBEAT_VALID_MS = 20_000L

        @Volatile
        private var live: WeakReference<ClusterThemeService>? = null

        /** 当前仪表主题悬浮窗是否正在物理仪表屏上显示（供 ClusterLyricsService 避让互斥）。 */
        @Volatile
        var isThemeOverlayActive: Boolean = false
            private set

        @Volatile
        private var lastReport: String = "未开启"

        /** 当前目标机型是否支持仪表主题（仅 820A 支持，E03 不支持投屏仪表）。 */
        fun isSupported(): Boolean = OemTargetProfile.targetId == "820a"

        /** 按当前偏好启动或停止服务。 */
        fun apply(ctx: Context) {
            val app = ctx.applicationContext ?: ctx
            if (!isSupported() || !Prefs(app).clusterThemeEnabled) {
                live?.get()?.shutdownNow("apply-disabled")
                runCatching { app.stopService(Intent(app, ClusterThemeService::class.java)) }
                isThemeOverlayActive = false
                lastReport = if (!isSupported()) "当前车型不支持仪表投屏" else "未开启"
                return
            }
            val running = live?.get()
            if (running != null) {
                running.onConfigChanged()
                return
            }
            startAction(app, ACTION_APPLY)
        }

        /** 偏好变更（切换主题 / 暗角开关）后立即刷新。 */
        fun refresh(ctx: Context) {
            val app = ctx.applicationContext ?: ctx
            if (!isSupported() || !Prefs(app).clusterThemeEnabled) {
                apply(app)
                return
            }
            val running = live?.get()
            if (running != null) {
                running.onConfigChanged()
            } else {
                startAction(app, ACTION_REFRESH)
            }
        }

        fun stop(ctx: Context) {
            val app = ctx.applicationContext ?: ctx
            live?.get()?.shutdownNow("stop-call")
            runCatching { app.stopService(Intent(app, ClusterThemeService::class.java)) }
            isThemeOverlayActive = false
            lastReport = "未开启"
        }

        fun status(ctx: Context): String {
            if (!isSupported()) return "当前车型不支持仪表投屏"
            val app = ctx.applicationContext ?: ctx
            if (!Prefs(app).clusterThemeEnabled) return "未开启"
            return lastReport
        }

        /** 供诊断快照输出仪表主题完整状态。 */
        fun diagnosticsText(ctx: Context): String {
            val app = ctx.applicationContext ?: ctx
            val prefs = Prefs(app)
            val svc = live?.get()
            val sb = StringBuilder()
            sb.append("supported=").append(isSupported())
                .append(" enabled=").append(prefs.clusterThemeEnabled)
                .append(" theme=").append(prefs.clusterThemeName)
                .append(" vignette=").append(prefs.clusterThemeVignette)
                .append(" overlayActive=").append(isThemeOverlayActive)
                .append('\n')
            sb.append("status=").append(status(app)).append('\n')
            if (svc != null) {
                val disp = svc.pickClusterDisplay()
                val canOverlay = runCatching { Settings.canDrawOverlays(app) }.getOrDefault(false)
                val hbAt = svc.lastAmapBroadcastAtMs
                val hbAge = if (hbAt > 0L) (SystemClock.elapsedRealtime() - hbAt) else -1L
                val allDisplays = runCatching {
                    svc.displayManager?.displays?.joinToString(",") { "${it.name}#${it.displayId}(${it.isValid})" }
                }.getOrNull().orEmpty()
                sb.append("canDrawOverlays=").append(canOverlay)
                    .append(" testPreview=").append(svc.testPreviewActive)
                    .append(" dimMenuAvailable=").append(svc.dimMenuAvailable)
                    .append(" dimNaviMode=").append(svc.dimNaviMode)
                    .append(" amapAlive=").append(svc.isAmapProcessAlive())
                    .append(" amapFirstFrame=").append(svc.amapFirstFrameActive)
                    .append(" lastAmapBroadcastAgeMs=").append(hbAge)
                    .append(" carLinkCasting=").append(svc.carLinkCastingActive)
                    .append(" attachedDisplayId=").append(svc.attachedDisplayId)
                    .append(" clusterDisplay=").append(disp?.let { "${it.name}#${it.displayId}" } ?: "无")
                    .append('\n')
                    .append("allDisplays=").append(allDisplays.ifEmpty { "无" })
            } else {
                sb.append("service=未运行")
            }
            return sb.toString()
        }

        private fun startAction(app: Context, action: String) {
            val intent = Intent(app, ClusterThemeService::class.java).setAction(action)
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) {
                    app.startForegroundService(intent)
                } else {
                    app.startService(intent)
                }
            }.onFailure {
                Logx.w(LogTags.CLUSTER, "启动仪表主题服务失败", it, "action" to action)
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    @Volatile
    private var displayManager: DisplayManager? = null
    private var displayWindows: WindowManager? = null
    private var overlayView: ClusterThemeOverlayView? = null
    @Volatile
    private var attachedDisplayId: Int = -1

    // AdaptAPI IDimMenuInteraction 反射句柄
    private var dimMenuObj: Any? = null
    private var dimMenuCallbackProxy: Any? = null
    @Volatile
    private var dimMenuAvailable: Boolean = false
    private var lastGateLogKey: String = ""

    // 投屏状态信号
    @Volatile
    private var dimNaviMode: Int = NAVI_MODE_OFF
    @Volatile
    private var amapFirstFrameActive: Boolean = false
    @Volatile
    private var lastAmapBroadcastAtMs: Long = 0L
    @Volatile
    private var carLinkCastingActive: Boolean = false
    @Volatile
    private var testPreviewActive: Boolean = false

    private var amapReceiverRegistered: Boolean = false
    private var mediaRetained: Boolean = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            handler.post { reconcile("display-added:$displayId") }
        }

        override fun onDisplayRemoved(displayId: Int) {
            handler.post {
                if (displayId == attachedDisplayId) {
                    detach("display-removed:$displayId")
                }
                reconcile("display-removed:$displayId")
            }
        }

        override fun onDisplayChanged(displayId: Int) {
            handler.post { reconcile("display-changed:$displayId") }
        }
    }

    private val amapCastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_AMAP_BROADCAST_SEND) return
            val senderPkg = intent.getStringExtra("EXTRA_PACKAGE").orEmpty().trim()
            val keyType = intent.getIntExtra("KEY_TYPE", -1)
            val state = if (keyType == KEY_TYPE_GUIDE_STATE) intent.getIntExtra("EXTRA_STATE", -1) else -1
            if (senderPkg == CARLINK_PKG) {
                if (keyType != KEY_TYPE_GUIDE_STATE) return
                when (state) {
                    STATE_FIRST_FRAME_READY -> {
                        if (!carLinkCastingActive) {
                            carLinkCastingActive = true
                            Logx.i(LogTags.CLUSTER, "检测到 CarLink 开始投仪表，增强桌面仪表主题自动退让")
                            handler.post { reconcile("carlink-cast-on") }
                        }
                    }
                    STATE_EXIT_NAVI -> {
                        if (carLinkCastingActive) {
                            carLinkCastingActive = false
                            Logx.i(LogTags.CLUSTER, "检测到 CarLink 结束投仪表，恢复高德仪表主题监听")
                            handler.post { reconcile("carlink-cast-off") }
                        }
                    }
                }
                return
            }
            // 非 CarLink 的高德标准广播：仅在来源为空或高德包名且非退出态（2/9）时刷新存活心跳，
            // 避免退出广播或无关包广播错误续命。
            val fromAmap = senderPkg.isEmpty() ||
                senderPkg.startsWith("com.autonavi.amapauto") ||
                senderPkg.startsWith("com.autonavi.amapautp")
            if (fromAmap && state != STATE_EXIT_NAVI && state != 2) {
                lastAmapBroadcastAtMs = SystemClock.elapsedRealtime()
            }
            if (keyType != KEY_TYPE_GUIDE_STATE) return
            when (state) {
                STATE_FIRST_FRAME_READY -> {
                    amapFirstFrameActive = true
                    if (carLinkCastingActive) {
                        carLinkCastingActive = false
                        Logx.i(LogTags.CLUSTER, "收到车机高德首帧广播，清除残留的 CarLink 退让态", "pkg" to senderPkg)
                    } else {
                        Logx.i(LogTags.CLUSTER, "收到车机高德仪表投屏首帧广播", "pkg" to senderPkg)
                    }
                    handler.post { reconcile("amap-first-frame") }
                }
                STATE_EXIT_NAVI -> {
                    val hadState = amapFirstFrameActive || lastAmapBroadcastAtMs > 0L
                    amapFirstFrameActive = false
                    lastAmapBroadcastAtMs = 0L
                    if (hadState) {
                        Logx.i(LogTags.CLUSTER, "收到车机高德退出导航广播，清除心跳并复检", "pkg" to senderPkg)
                        handler.post { reconcile("amap-exit-navi") }
                    }
                }
            }
        }
    }

    private val dimPollRunnable = object : Runnable {
        override fun run() {
            handler.postDelayed(this, POLL_DIM_MS)
            if (!Prefs(applicationContext).clusterThemeEnabled && !testPreviewActive) {
                shutdownNow("poll-disabled")
                return
            }
            pollDimNaviMode()
            reconcile("poll")
        }
    }

    private val telemetryRunnable = object : Runnable {
        override fun run() {
            if (overlayView == null) return
            feedTelemetry()
            handler.postDelayed(this, FEED_TELEMETRY_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        live = WeakReference(this)
        if (!isSupported()) {
            stopSelf()
            return
        }
        startForegroundCompat()
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        runCatching { displayManager?.registerDisplayListener(displayListener, handler) }
        registerAmapReceiver()
        initDimMenuWatcher()
        handler.post(dimPollRunnable)
        Logx.i(LogTags.CLUSTER, "820A 仪表主题服务已启动（仅高德投屏时显示）")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isSupported()) {
            shutdownNow("unsupported-target")
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                shutdownNow("action-stop")
                return START_NOT_STICKY
            }
            ACTION_TEST_PREVIEW -> {
                val active = intent.getBooleanExtra(EXTRA_TEST_ACTIVE, false)
                val themeArg = intent.getStringExtra(EXTRA_TEST_THEME)
                if (!themeArg.isNullOrBlank()) {
                    Prefs(applicationContext).clusterThemeName = ClusterTheme.fromName(themeArg).name
                }
                testPreviewActive = active
                Logx.i(
                    LogTags.CLUSTER,
                    "仪表主题测试预览切换",
                    "active" to active,
                    "theme" to Prefs(applicationContext).clusterThemeName,
                )
                reconcile("test-preview:$active")
                return START_STICKY
            }
        }
        if (!Prefs(applicationContext).clusterThemeEnabled) {
            shutdownNow("start-disabled")
            return START_NOT_STICKY
        }
        onConfigChanged()
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        detach("service-destroy")
        unregisterDimMenuWatcher()
        unregisterAmapReceiver()
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        releaseMediaIfRetained()
        if (live?.get() === this) live = null
        isThemeOverlayActive = false
        super.onDestroy()
    }

    private fun shutdownNow(reason: String) {
        testPreviewActive = false
        handler.removeCallbacksAndMessages(null)
        detach(reason)
        releaseMediaIfRetained()
        lastReport = "未开启"
        runCatching { stopForeground(true) }
        stopSelf()
    }

    private fun onConfigChanged() {
        val prefs = Prefs(applicationContext)
        if (!prefs.clusterThemeEnabled) {
            shutdownNow("config-disabled")
            return
        }
        overlayView?.let { v ->
            v.setTheme(ClusterTheme.fromName(prefs.clusterThemeName))
            v.setVignetteEnabled(prefs.clusterThemeVignette)
        }
        reconcile("config-changed")
    }

    private fun reconcile(reason: String) {
        val prefs = Prefs(applicationContext)
        if (!prefs.clusterThemeEnabled && !testPreviewActive) {
            detach("$reason:disabled")
            lastReport = "未开启"
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            detach("$reason:no-overlay-perm")
            lastReport = "缺少「显示在其他应用上层」权限"
            logGateChange("no-overlay-perm", "缺少悬浮窗权限，暂不挂载仪表主题")
            return
        }
        val clusterDisplay = pickClusterDisplay()
        if (clusterDisplay == null) {
            detach("$reason:no-cluster-display")
            lastReport = "待机中（未检测到物理仪表副屏）"
            logGateChange("no-cluster-display", "未检测到物理仪表副屏，待机中")
            return
        }
        val shouldShow = shouldDisplayThemeOverlay()
        if (!shouldShow) {
            detach("$reason:not-casting")
            val gateKey = "not-casting:carlink=$carLinkCastingActive:dimAvail=$dimMenuAvailable:mode=$dimNaviMode:ff=$amapFirstFrameActive"
            lastReport = when {
                carLinkCastingActive -> "已退让（CarLink 正在投屏仪表）"
                else -> "待机中（高德未投屏仪表）· ${clusterDisplay.name} ID ${clusterDisplay.displayId}"
            }
            logGateChange(
                gateKey,
                "仪表主题待机/退让",
                "carLink" to carLinkCastingActive,
                "dimAvail" to dimMenuAvailable,
                "dimMode" to dimNaviMode,
                "firstFrame" to amapFirstFrameActive,
                "displayId" to clusterDisplay.displayId,
            )
            return
        }
        lastGateLogKey = "showing:${clusterDisplay.displayId}"
        val theme = ClusterTheme.fromName(prefs.clusterThemeName)
        if (overlayView != null && attachedDisplayId == clusterDisplay.displayId) {
            overlayView?.setTheme(theme)
            overlayView?.setVignetteEnabled(prefs.clusterThemeVignette)
            lastReport = "已显示 · ${theme.label} · ID ${clusterDisplay.displayId}"
            return
        }
        attach(clusterDisplay, theme, prefs.clusterThemeVignette, reason)
    }

    private fun logGateChange(key: String, msg: String, vararg kv: Pair<String, Any?>) {
        if (key == lastGateLogKey) return
        lastGateLogKey = key
        Logx.i(LogTags.CLUSTER, msg, *kv)
    }

    /**
     * 核心闸门：在车机高德运行且未被 CarLink 投仪表占用时，挂载仪表主题到物理仪表屏（HDMI 屏幕）。
     *
     * 实车验证（820A + 高德 9.5 `com.autonavi.amapautp.yh`）：
     * - 仪表硬件自身控制是否将物理 HDMI 副屏切到仪表显示（原厂表盘态不显示 HDMI，切导航投屏态显示 HDMI）；
     * - `IDimMenuInteraction.getNaviMode()` 在实车高德投屏期间全程返回 `1`，且高德 9.5 不一定发 `EXTRA_STATE=8`；
     * - 因此只要高德进程存活且未处于 CarLink 投仪表退让态，即允许将主题层叠在 HDMI 副屏的高德画面之上；
     *   CarLink 开始投仪表或高德退出进程时立刻自动撤下。
     */
    private fun shouldDisplayThemeOverlay(): Boolean {
        if (testPreviewActive) return true
        if (carLinkCastingActive) {
            // 若 CarLink 进程已退出但漏发 state=9，自动清除残留退让态，避免永久锁死。
            if (!com.cardesk.launcher.core.nav.AmapDayNight.isPackageRunning(applicationContext, CARLINK_PKG)) {
                carLinkCastingActive = false
                Logx.i(LogTags.CLUSTER, "检测到 CarLink 进程已退出，自动清除残留退让态")
            } else {
                return false
            }
        }
        val amapAlive = isAmapProcessAlive()
        if (!amapAlive) {
            amapFirstFrameActive = false
            return false
        }
        return true
    }

    private fun attach(display: Display, theme: ClusterTheme, vignette: Boolean, reason: String) {
        detach("reattach:$reason")
        runCatching {
            val dispCtx = createDisplayContext(display)
            val wm = dispCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val view = ClusterThemeOverlayView(dispCtx).apply {
                setTbtMode(false)
                setTheme(theme)
                setVignetteEnabled(vignette)
            }
            val type = if (Build.VERSION.SDK_INT >= 26) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            wm.addView(view, lp)
            displayWindows = wm
            overlayView = view
            attachedDisplayId = display.displayId
            isThemeOverlayActive = true
            lastReport = "已显示 · ${theme.label} · ID ${display.displayId}"
            retainMediaIfNeeded()
            feedTelemetry()
            handler.removeCallbacks(telemetryRunnable)
            handler.postDelayed(telemetryRunnable, FEED_TELEMETRY_MS)
            // 通知仪表歌词服务避让，避免与仪表主题自带媒体区重叠
            runCatching { ClusterLyricsService.refresh(applicationContext) }
            Logx.i(
                LogTags.CLUSTER,
                "高德投屏仪表：已挂载仪表主题层",
                "theme" to theme.name,
                "displayId" to display.displayId,
                "displayName" to display.name,
                "dimNaviMode" to dimNaviMode,
                "reason" to reason,
            )
        }.onFailure { e ->
            detach("attach-failed")
            lastReport = "挂载仪表主题失败：${e.javaClass.simpleName}"
            Logx.w(LogTags.CLUSTER, "挂载仪表主题层失败", e, "displayId" to display.displayId)
        }
    }

    private fun detach(reason: String) {
        handler.removeCallbacks(telemetryRunnable)
        val view = overlayView
        val wm = displayWindows
        val prevId = attachedDisplayId
        overlayView = null
        displayWindows = null
        attachedDisplayId = -1
        val wasActive = isThemeOverlayActive
        isThemeOverlayActive = false
        if (view != null && wm != null) {
            runCatching { wm.removeViewImmediate(view) }
                .onFailure { runCatching { wm.removeView(view) } }
            Logx.i(
                LogTags.CLUSTER,
                "已撤下仪表主题层（恢复原厂仪表）",
                "displayId" to prevId,
                "reason" to reason,
            )
        }
        releaseMediaIfRetained()
        if (wasActive) {
            runCatching { ClusterLyricsService.refresh(applicationContext) }
        }
    }

    private fun pickClusterDisplay(): Display? {
        val dm = displayManager ?: return null
        val presentationDisplays = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
        presentationDisplays.firstOrNull { isValidPhysicalClusterDisplay(it) }?.let { return it }
        // 对齐 lynkco-carlink ClusterDisplayFinder：若 PRESENTATION 分类未列出物理副屏，回退扫描全量 displays。
        return dm.displays.firstOrNull { isValidPhysicalClusterDisplay(it) }
    }

    private fun isValidPhysicalClusterDisplay(d: Display?): Boolean {
        if (d == null || !d.isValid || d.displayId <= 0) return false
        val name = d.name.orEmpty()
        // 严格过滤画中画 ActivityView / PipMirror 创建的虚拟屏，防止主题误叠到中控卡片上
        if (name.contains("ActivityView", ignoreCase = true) ||
            name.contains("PipMirror", ignoreCase = true)
        ) {
            return false
        }
        return true
    }

    @Suppress("DEPRECATION")
    private fun isAmapProcessAlive(): Boolean {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am != null) {
            val procs = runCatching { am.runningAppProcesses }.getOrNull()
            if (procs != null && procs.any { proc ->
                    val name = proc.processName.orEmpty()
                    name.startsWith("com.autonavi.amapauto") || name.startsWith("com.autonavi.amapautp")
                }
            ) {
                return true
            }
            // 820A（Android 9）上 runningAppProcesses 可能看不到三方高德进程，
            // 补充检查 runningTasks（必须 numRunning > 0）与 runningServices（平台签名桌面可读）。
            val tasks = runCatching { am.getRunningTasks(16) }.getOrNull()
            if (tasks != null && tasks.any { t ->
                    val top = t.topActivity?.packageName.orEmpty()
                    val base = t.baseActivity?.packageName.orEmpty()
                    t.numRunning > 0 && (
                        top.startsWith("com.autonavi.amapauto") || top.startsWith("com.autonavi.amapautp") ||
                            base.startsWith("com.autonavi.amapauto") || base.startsWith("com.autonavi.amapautp")
                    )
                }
            ) {
                return true
            }
            val services = runCatching { am.getRunningServices(64) }.getOrNull()
            if (services != null && services.any { s ->
                    val pkg = s.service?.packageName.orEmpty()
                    pkg.startsWith("com.autonavi.amapauto") || pkg.startsWith("com.autonavi.amapautp")
                }
            ) {
                return true
            }
        }
        // 最后兜底：若近 20s 内收到过非退出态的高德标准广播，也认定高德进程存活。
        val hbAt = lastAmapBroadcastAtMs
        return hbAt > 0L && (SystemClock.elapsedRealtime() - hbAt) <= AMAP_HEARTBEAT_VALID_MS
    }

    private fun feedTelemetry() {
        val view = overlayView ?: return
        val vInfo = runCatching { OemCardEnhancer.latestVehicleInfoSnapshot() }.getOrNull()
        val hvac = runCatching { VehicleController.state }.getOrNull()
        val mc = runCatching { MusicController.get() }.getOrNull()
        val track = mc?.track
        val lyricLine = runCatching {
            val tl = mc?.lyric
            val idx = mc?.lyricIndex ?: -1
            if (tl != null && idx >= 0) tl.lineAt(idx).orEmpty() else ""
        }.getOrDefault("")

        fun tireBar(idx: Int): Float? {
            val kpa = vInfo?.tires?.getOrNull(idx) ?: return null
            return if (!kpa.isNaN() && kpa > 10f) kpa / 100f else null
        }

        // 车速直读 AdaptapiSensors 内存缓存（纯 AtomicInteger，零 Binder 开销），
        // 避免高德在前台时 VehicleSignalSampler 5s 后台轮询导致速度弧与 F1 LED 滞后。
        val liveSpeed = runCatching {
            com.cardesk.launcher.vehicle.AdaptapiSensors.carSpeedKmh().takeIf { it >= 0 }
        }.getOrNull() ?: (vInfo?.speedKmh ?: 0)

        val doorsKnown = vInfo != null && (
            vInfo.doorsAllClosed != null ||
                vInfo.doorsClosed?.any { it != null } == true ||
                vInfo.hoodClosed != null ||
                vInfo.trunkClosed != null
            )

        val gwServiceReady = VehicleController.initialized && runCatching {
            VehicleController.gateway.isServiceConnected()
        }.getOrDefault(false)
        val hvacReadable = gwServiceReady || hvac?.power == true

        val avgFuel = vInfo?.avgFuelConsumption?.takeIf { it > 0.0 }
            ?: vInfo?.trip1AvgFuel?.takeIf { it > 0.0 }
        val tripKm = vInfo?.tripKm?.takeIf { it >= 0.0 } ?: vInfo?.trip1Km?.takeIf { it >= 0.0 }
        val tripMin = vInfo?.tripDurationMs?.let { (it / 60_000.0).toInt().takeIf { m -> m >= 0 } }
            ?: vInfo?.trip1DurationMin?.takeIf { it >= 0 }
        val pm25 = vInfo?.pm25Indoor?.takeIf { it > 0 }
        val aqi = vInfo?.aqiIndoor?.takeIf { it > 0 }

        val data = ClusterTelemetryData(
            speedKmh = liveSpeed.toFloat(),
            doorsKnown = doorsKnown,
            doorFlOpen = doorsKnown && vInfo?.doorsClosed?.getOrNull(0) == false,
            doorFrOpen = doorsKnown && vInfo?.doorsClosed?.getOrNull(1) == false,
            doorRlOpen = doorsKnown && vInfo?.doorsClosed?.getOrNull(2) == false,
            doorRrOpen = doorsKnown && vInfo?.doorsClosed?.getOrNull(3) == false,
            hoodOpen = doorsKnown && vInfo?.hoodClosed == false,
            trunkOpen = doorsKnown && vInfo?.trunkClosed == false,
            tireFlBar = tireBar(0),
            tireFrBar = tireBar(1),
            tireRlBar = tireBar(2),
            tireRrBar = tireBar(3),
            driverTempC = if (hvacReadable) hvac?.tempDriver?.takeIf { it in 14f..34f } else null,
            passengerTempC = if (hvacReadable) hvac?.tempPassenger?.takeIf { it in 14f..34f } else null,
            mediaTitle = track?.title.orEmpty(),
            mediaArtist = track?.artist.orEmpty(),
            mediaLyric = lyricLine,
            mediaPlaying = track?.playing == true,
            fuelPercent = vInfo?.fuelPercent?.takeIf { it in 0..100 },
            avgFuelL100 = avgFuel,
            tripKm = tripKm,
            tripMinutes = tripMin,
            odometerKm = vInfo?.odometerKm?.takeIf { it > 0 },
            pm25Indoor = pm25,
            aqiIndoor = aqi,
            batteryVoltage = vInfo?.batteryVoltage?.takeIf { it in 8f..18f },
            batteryEnergyLevel = vInfo?.batteryEnergyLevel,
            hvacPower = hvac?.power == true,
            hvacAuto = hvac?.auto == true,
            hvacAc = hvac?.ac == true,
            hvacFanLevel = hvac?.fanLevel ?: 0,
            driverSeatHeat = hvac?.seatHeatDriver ?: 0,
            passengerSeatHeat = hvac?.seatHeatPassenger ?: 0,
        )
        view.updateTelemetry(data)
    }

    private fun initDimMenuWatcher() {
        runCatching {
            val dimCls = Class.forName("com.ecarx.xui.adaptapi.diminteraction.DimInteraction")
            val dim = dimCls.getMethod("create", Context::class.java).invoke(null, applicationContext) ?: return
            val menu = dimCls.getMethod("getDimMenuInteraction").invoke(dim) ?: return
            dimMenuObj = menu
            dimMenuAvailable = true

            val cbCls = Class.forName(
                "com.ecarx.xui.adaptapi.diminteraction.IDimMenuInteraction\$IDimMenuInteractionCallback",
            )
            val proxy = Proxy.newProxyInstance(cbCls.classLoader, arrayOf(cbCls)) { _, method, args ->
                if (method.name == "onChangeNaviMode" && args != null && args.isNotEmpty()) {
                    val mode = (args[0] as? Int) ?: NAVI_MODE_OFF
                    if (mode != dimNaviMode) {
                        val prev = dimNaviMode
                        dimNaviMode = mode
                        Logx.i(
                            LogTags.CLUSTER,
                            "仪表导航投屏模式变化（IDimMenuInteraction）",
                            "from" to prev,
                            "to" to mode,
                        )
                        handler.post { reconcile("dim-navi-mode:$mode") }
                    }
                }
                null
            }
            menu.javaClass.getMethod("registerDimMenuInteractionCallback", cbCls).invoke(menu, proxy)
            dimMenuCallbackProxy = proxy
            pollDimNaviMode()
            Logx.i(LogTags.CLUSTER, "已接入 IDimMenuInteraction 仪表投屏监听", "initialMode" to dimNaviMode)
        }.onFailure { e ->
            dimMenuAvailable = false
            val cause = e.cause ?: e
            Logx.w(
                LogTags.CLUSTER,
                "IDimMenuInteraction 不可用（将回退高德广播判定）",
                "err" to "${cause.javaClass.simpleName}: ${cause.message}",
            )
        }
    }

    private fun pollDimNaviMode() {
        val menu = dimMenuObj ?: return
        runCatching {
            val mode = menu.javaClass.getMethod("getNaviMode").invoke(menu) as? Int ?: return
            if (mode != dimNaviMode) {
                val prev = dimNaviMode
                dimNaviMode = mode
                Logx.i(
                    LogTags.CLUSTER,
                    "轮询检测到仪表导航投屏模式变化",
                    "from" to prev,
                    "to" to mode,
                )
            }
        }
    }

    private fun unregisterDimMenuWatcher() {
        val menu = dimMenuObj
        val proxy = dimMenuCallbackProxy
        dimMenuObj = null
        dimMenuCallbackProxy = null
        dimMenuAvailable = false
        if (menu != null && proxy != null) {
            runCatching {
                val cbCls = Class.forName(
                    "com.ecarx.xui.adaptapi.diminteraction.IDimMenuInteraction\$IDimMenuInteractionCallback",
                )
                menu.javaClass.getMethod("unregisterDimMenuInteractionCallback", cbCls).invoke(menu, proxy)
            }
        }
    }

    private fun registerAmapReceiver() {
        if (amapReceiverRegistered) return
        runCatching {
            val filter = IntentFilter(ACTION_AMAP_BROADCAST_SEND)
            registerReceiver(amapCastReceiver, filter)
            amapReceiverRegistered = true
        }
    }

    private fun unregisterAmapReceiver() {
        if (!amapReceiverRegistered) return
        runCatching { unregisterReceiver(amapCastReceiver) }
        amapReceiverRegistered = false
    }

    private fun retainMediaIfNeeded() {
        if (mediaRetained) return
        runCatching {
            MusicController.get().retain(applicationContext, "ClusterThemeService")
            mediaRetained = true
        }
    }

    private fun releaseMediaIfRetained() {
        if (!mediaRetained) return
        runCatching { MusicController.get().release("ClusterThemeService") }
        mediaRetained = false
    }

    private fun startForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                    val ch = NotificationChannel(
                        CHANNEL_ID,
                        "仪表主题（高德投屏联动）",
                        NotificationManager.IMPORTANCE_MIN,
                    ).apply {
                        setShowBadge(false)
                        enableLights(false)
                        enableVibration(false)
                    }
                    nm.createNotificationChannel(ch)
                }
            }
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(this, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }
            val notif = builder
                .setSmallIcon(R.drawable.ic_cardesk)
                .setContentTitle("LynkScape 仪表主题")
                .setContentText("高德投屏仪表时自动显示主题")
                .setOngoing(true)
                .build()
            startForeground(NOTIF_ID, notif)
        }
    }
}
