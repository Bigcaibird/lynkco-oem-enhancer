package com.cardesk.launcher.oem

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import com.cardesk.launcher.core.CardLayout
import com.cardesk.launcher.core.CardStyle
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SceneQuickControls
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.media.LyricLayout
import com.cardesk.launcher.core.media.LyricTimeline
import com.cardesk.launcher.core.media.MediaActions
import com.cardesk.launcher.core.media.MediaSources
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.TrackInfo
import com.cardesk.launcher.ui.pages.ScenePage
import com.cardesk.launcher.vehicle.HvacIds
import com.cardesk.launcher.vehicle.HvacState
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.VehicleInfo

/**
 * 原车桌面「壁纸卡片页」宿主：直接移植 CarDesk 的完整 [ScenePage] 桌面卡片引擎
 * （快捷应用、媒体卡与歌词、快捷车控卡、胎压/续航/3D 车况卡、中央歌词、壁纸切换圆点、
 * 卡片拖动排序与样式透明度/圆角/配色），挂载为原厂 `Workspace` 的独立整屏页面。
 */
class OemScenePageHost(context: Context) : FrameLayout(context),
    MusicController.Listener,
    MusicController.ActionStateListener {

    private val prefs = Prefs(context.applicationContext)
    private val scenePage = ScenePage(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var attached = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!attached) return
            scenePage.invalidate()
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private var latestVehicleInfo: VehicleInfo = VehicleInfo()

    private val hvacObserver: (HvacState) -> Unit = { state ->
        post {
            scenePage.bind(latestVehicleInfo, state, prefs.wallpaper)
            scenePage.invalidate()
        }
    }

    fun updateVehicleInfo(info: VehicleInfo) {
        latestVehicleInfo = info
        post {
            scenePage.bind(info, VehicleController.state, prefs.wallpaper)
            scenePage.invalidate()
        }
    }

    init {
        // 严禁设置 String tag：OEM Workspace.mapOverItems() 会将 CellLayout 子 View 的 tag 强转为 ItemInfo。
        setBackgroundColor(Color.TRANSPARENT)
        clipChildren = false
        clipToPadding = false
        scenePage.cardShadowEnabled = false
        addView(
            scenePage,
            LayoutParams(Design.W.toInt(), Design.H.toInt()),
        )
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            fitScale()
        }
        wireSceneCallbacks()
        reloadStyleAndLayout()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        MusicController.get().addListener(this)
        VehicleController.addObserver(hvacObserver)
        reloadStyleAndLayout()
        fitScale()
        mainHandler.removeCallbacks(tickRunnable)
        mainHandler.postDelayed(tickRunnable, 1000L)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        attached = false
        mainHandler.removeCallbacks(tickRunnable)
        MusicController.get().removeListener(this)
        VehicleController.removeObserver(hvacObserver)
    }

    fun reloadStyleAndLayout() {
        val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val basePal = if (night) Palettes.night else Palettes.day
        val accent = prefs.accentColor
        val pal = if (accent != 0) basePal.copy(accent = accent) else basePal
        val cardPal = CardStyle.apply(
            base = pal,
            color = prefs.cardColor,
            opacity = prefs.cardOpacity,
            radius = prefs.cardRadius,
            dockOpacity = prefs.dockOpacity,
        )
        CardStyle.applyRadius(prefs.cardRadius)
        Skin.apply(cardPal, dialogPal = pal, dockOpacity = prefs.dockOpacity)

        val layoutStore = CardLayout.PrefsStore(prefs)
        scenePage.layoutStore = layoutStore
        scenePage.cardLayout = CardLayout.normalize(layoutStore.load() ?: CardLayout.DEFAULT)
        scenePage.carModel = prefs.carModel
        scenePage.showCenterLyric = prefs.sceneLyricEnabled
        scenePage.lyricScale = prefs.sceneLyricScalePct / 100f
        scenePage.lyricLineGapScale = prefs.sceneLyricLineGapPct / 100f
        scenePage.lyricOffsetX = prefs.sceneLyricOffsetX.toFloat()
        scenePage.lyricOffsetY = prefs.sceneLyricOffsetY.toFloat()
        scenePage.lyricLayout = LyricLayout.fromKey(prefs.sceneLyricLayout)
        val ctrlStore = SceneQuickControls.PrefsStore(prefs)
        scenePage.quickControls = SceneQuickControls.normalize(ctrlStore.load())
        scenePage.refreshQuickControls()
        scenePage.refreshQuickApps()
        scenePage.bind(latestVehicleInfo, VehicleController.state, prefs.wallpaper)
        syncTrack(MusicController.get().track)
        scenePage.invalidate()
    }

    private fun fitScale() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        // ScenePage 底部 965..1080 原为 CarDesk 自带 Dock 预留区；
        // 按 965px 做严格 1:1 等比缩放并关闭卡片外阴影，彻底消除底部切断感与纵向压缩。
        val usableH = 965f
        val s = minOf(w / Design.W, h / usableH)
        scenePage.pivotX = 0f
        scenePage.pivotY = 0f
        scenePage.scaleX = s
        scenePage.scaleY = s
        scenePage.translationX = (w - Design.W * s) / 2f
        scenePage.translationY = 0f
    }

    private fun wireSceneCallbacks() {
        scenePage.onCardLayoutChanged = { slots ->
            CardLayout.PrefsStore(prefs).save(slots)
        }
        scenePage.onOpenDrawer = {
            runCatching {
                context.startActivity(
                    Intent().setComponent(ComponentName("ecarx.launcher3", "ecarx.launcher3.AppPane"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
        scenePage.onOpenNav = {
            val pkgs = listOf("com.autonavi.amapautp.yh", "com.autonavi.amapauto", "com.autonavi.amapautolite")
            val hit = pkgs.firstOrNull { p ->
                runCatching { context.packageManager.getLaunchIntentForPackage(p) != null }.getOrDefault(false)
            }
            if (hit != null) launchApp(hit)
        }
        scenePage.onOpenMusic = {
            val pkg = MusicController.get().track?.pkg?.takeIf { it.isNotBlank() } ?: "com.tencent.qqmusiccar"
            launchApp(pkg)
        }
        scenePage.onPlayPause = { MusicController.get().playPause("壁纸卡片页") }
        scenePage.onMediaNext = { MusicController.get().next() }
        scenePage.onMediaPrev = { MusicController.get().previous() }
        scenePage.onFavoriteToggle = { MusicController.get().toggleFavorite() }
        scenePage.onSeatHeat = { VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, true) }
        scenePage.onSeatVent = { VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, false) }
        scenePage.onMaxFan = { VehicleController.toggleMaxFan() }
        scenePage.onOpen360 = { trigger360() }
        scenePage.onOpenVehicle = { OemCardEnhancer.openVehicleDetail(context) }
        scenePage.onOpenVehicleStatus = { OemCardEnhancer.openVehicleDetail(context) }
        scenePage.onOpenHvac = { OemCardEnhancer.openEnhancedSettings(context) }
        scenePage.onConfigureQuickApps = { OemCardEnhancer.openEnhancedSettings(context) }
        scenePage.onConfigureQuickControls = { OemCardEnhancer.openEnhancedSettings(context) }
        scenePage.onOpenApp = { pkg, _ -> launchApp(pkg) }
        scenePage.onWallpaperDot = { index ->
            prefs.wallpaper = index
            prefs.wallpaperCustom = false
            prefs.wallpaperDefaultDayNight = false
            prefs.videoWallpaperEnabled = false
            OemCardEnhancer.refreshWallpaperAndCards()
        }
    }

    override fun onMediaChanged(track: TrackInfo?) {
        post { syncTrack(track) }
    }

    override fun onLyricChanged(timeline: LyricTimeline?, index: Int, wipe: Float) {
        post {
            if (timeline != null && !timeline.isEmpty) {
                if (index in timeline.lines.indices) {
                    scenePage.setLyricWindow(timeline.lines.map { it.text }, index)
                    scenePage.lyricWipe = wipe
                } else {
                    scenePage.setLyricWindow(emptyList(), -1)
                    scenePage.lyricPrev = ""
                    scenePage.lyricCurrent = timeline.lines[0].text
                    scenePage.lyricNext = timeline.lines.getOrNull(1)?.text ?: ""
                    scenePage.lyricWipe = 0f
                }
            } else {
                scenePage.setLyricWindow(emptyList(), -1)
                scenePage.lyricPrev = ""
                scenePage.lyricCurrent = MusicController.get().lyricState
                scenePage.lyricNext = ""
                scenePage.lyricWipe = 0f
            }
            scenePage.invalidate()
        }
    }

    override fun onActionStateChanged(
        favorite: MediaActions.FavoriteState,
        playMode: MediaActions.PlayModeState,
    ) {
        post {
            scenePage.favoriteState = favorite
            scenePage.invalidate()
        }
    }

    private fun syncTrack(track: TrackInfo?) {
        if (track == null || track.title.isBlank()) {
            scenePage.mediaTitle = "暂无播放"
            scenePage.mediaArtist = ""
            scenePage.mediaPlaying = false
            scenePage.mediaArtwork = null
            scenePage.mediaPositionMs = 0L
            scenePage.mediaDurationMs = 0L
            scenePage.mediaSource = "通用音乐"
            scenePage.mediaSourceId = "generic"
            scenePage.invalidate()
            return
        }
        scenePage.mediaTitle = track.title
        scenePage.mediaArtist = track.artist
        scenePage.mediaPlaying = track.playing
        scenePage.mediaArtwork = track.artwork?.takeIf { !it.isRecycled }
        scenePage.mediaPositionMs = track.positionMs
        scenePage.mediaDurationMs = track.durationMs
        scenePage.musicPackage = track.pkg
        scenePage.mediaSource = MediaSources.labelForPackage(track.pkg)
        scenePage.mediaSourceId = MediaSources.idForPackage(track.pkg)
        scenePage.invalidate()
    }

    private fun launchApp(pkg: String) {
        runCatching {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    private fun trigger360() {
        val candidates = listOf(
            ComponentName("com.ecarx.avm", "com.ecarx.avm.MainActivity"),
            ComponentName("com.geely.avm", "com.geely.avm.MainActivity"),
        )
        for (cn in candidates) {
            val ok = runCatching {
                context.startActivity(Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
            if (ok) return
        }
        runCatching {
            context.sendBroadcast(Intent("ecarx.intent.action.OPEN_AVM"))
            Toast.makeText(context, "已发送 360 环影请求", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val TAG_SCENE_PAGE_HOST = "cardesk_oem_scene_page_host"
    }
}
