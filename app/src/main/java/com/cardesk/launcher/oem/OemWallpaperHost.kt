package com.cardesk.launcher.oem

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.cardesk.launcher.core.CardStyle
import com.cardesk.launcher.core.CustomWallpaper
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.Glass
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.VideoWallpaper
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.ui.widget.BackgroundView
import java.io.File

/**
 * 原车桌面壁纸承载层：挂在原厂 `ecarx.launcher3.Launcher` 根视图最底层。
 *
 * - 静态壁纸：复用 CarDesk [BackgroundView]（支持默认日夜渐变、9 套内置预设壁纸、
 *   本地相册/在线导入的日间与夜间静态图片），同时为 [OemScenePageHost] 的毛玻璃卡片提供模糊底图；
 * - 动态壁纸：使用 [TextureView] + 静音循环 [MediaPlayer]（不占独立 SurfaceView 图层，
 *   与高德画中画的 `SurfaceView` 零 Z-order 冲突）。
 */
class OemWallpaperHost(context: Context) : FrameLayout(context) {

    private val prefs = Prefs(context.applicationContext)
    private val bgView = BackgroundView(context)
    private val videoView = TextureView(context).apply {
        visibility = View.GONE
    }
    /**
     * 底部无缝羽化高斯模糊毛玻璃带：
     * - 上半段 `featherH`（80dp，位于原厂底栏 `y=968` 正上方）：模糊壁纸从 0% 平滑渐入至 100%，
     *   同时叠加与 RRO `navibar_bg` 完全同色同透明度的柔顺渐变（日间 `0x00 -> 0xA8 #F2F6FA`，夜间 `0x00 -> 0xB8 #141B26`）；
     * - 下半段 `navH`（112dp，正对原厂 `CarNavigationBar`）：仅绘 100% 模糊壁纸、不重复叠色，
     *   由上方原厂 `CarNavigationBar` 自己绘制 `navibar_bg`，保证 `y=967` 与 `y=968` 像素 100% 连续无断层。
     */
    private val dockGlassStrip = object : View(context) {
        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val srcRect = Rect()
        private val dstRect = RectF()
        private var cachedH = -1f
        private var cachedNight: Boolean? = null

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val density = resources.displayMetrics.density
            val navH = OemTargetProfile.dockHeightDp * density
            val featherH = (h - navH).coerceAtLeast(1f)
            val night = Skin.isNight

            if (cachedH != h || cachedNight != night) {
                cachedH = h
                cachedNight = night
                val stopFeather = (featherH / h).coerceIn(0.05f, 0.95f)
                maskPaint.shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(0x00000000, 0x33FFFFFF, 0x99FFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt()),
                    floatArrayOf(0f, stopFeather * 0.35f, stopFeather * 0.72f, stopFeather, 1f),
                    Shader.TileMode.CLAMP,
                )
                val baseRgb = if (night) 0x00141B26 else 0x00F2F6FA
                val maxA = if (night) 0xB8 else 0xA8
                fun stopColor(frac: Float): Int = ((maxA * frac).toInt().coerceIn(0, 255) shl 24) or baseRgb
                tintPaint.shader = LinearGradient(
                    0f, 0f, 0f, featherH,
                    intArrayOf(
                        stopColor(0f),
                        stopColor(0.08f),
                        stopColor(0.28f),
                        stopColor(0.62f),
                        stopColor(0.88f),
                        stopColor(1f),
                    ),
                    floatArrayOf(0f, 0.20f, 0.44f, 0.68f, 0.88f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }

            // 1. 羽化模糊壁纸底图（y=0..featherH 渐入，y=featherH..h 满幅铺在原厂底栏正下方）
            val backdrop = Glass.backdrop
            if (backdrop != null && !backdrop.isRecycled && backdrop.width > 0 && backdrop.height > 0) {
                val stripH = (backdrop.height * (h / Design.H)).toInt().coerceIn(1, backdrop.height)
                srcRect.set(0, backdrop.height - stripH, backdrop.width, backdrop.height)
                dstRect.set(0f, 0f, w, h)
                val save = canvas.saveLayer(dstRect, null)
                canvas.drawBitmap(backdrop, srcRect, dstRect, bmpPaint)
                canvas.drawRect(dstRect, maskPaint)
                canvas.restoreToCount(save)
            } else if (bgView.width > 0 && bgView.height > 0 && !prefs.videoWallpaperEnabled) {
                // 首帧尚未生成模糊底图时补触发一次异步刷新并安排重绘
                post {
                    bgView.refreshBackdrop()
                    invalidate()
                }
            }

            // 2. 底栏上方 80dp 羽化色罩：精确过渡至与 RRO navibar_bg 一致的透明度，消除 y=968 硬分割线
            canvas.drawRect(0f, 0f, w, featherH, tintPaint)
        }
    }

    private var mediaPlayer: MediaPlayer? = null
    private var videoSurface: Surface? = null
    private var activeVideoPath: String? = null
    private var surfaceAvailable = false
    private var hostResumed = true

    init {
        tag = TAG_WALLPAPER_HOST
        setBackgroundColor(Color.BLACK)
        addView(
            bgView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        bgView.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            val nw = r - l
            val nh = b - t
            if (nw > 0 && nh > 0 && (nw != oldR - oldL || nh != oldB - oldT || Glass.backdrop == null)) {
                bgView.refreshBackdrop()
                dockGlassStrip.postInvalidate()
                postDelayed({ dockGlassStrip.invalidate() }, 250L)
            }
        }
        addView(
            videoView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        val dockDp = OemTargetProfile.dockHeightDp
        if (dockDp > 0f) {
            val stripH = ((dockDp + 80f) * resources.displayMetrics.density + 0.5f).toInt()
            addView(
                dockGlassStrip,
                LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, stripH, Gravity.BOTTOM),
            )
        }
        videoView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                surfaceAvailable = true
                videoSurface?.release()
                videoSurface = Surface(surface)
                startOrUpdateVideo()
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                applyCenterCropTransform()
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                surfaceAvailable = false
                releasePlayer()
                videoSurface?.release()
                videoSurface = null
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
        refresh()
    }

    fun refresh() {
        val night = isNightMode()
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

        bgView.palette = pal
        bgView.wallpaper = prefs.wallpaper
        bgView.defaultDayNight = prefs.wallpaperDefaultDayNight && !prefs.wallpaperCustom
        if (prefs.wallpaperCustom && CustomWallpaper.has(context)) {
            val bmp = CustomWallpaper.loadForMode(context, night)
            bgView.custom = bmp != null
            bgView.customUsesNightAsset = CustomWallpaper.usesDedicatedNight(context, night)
            bgView.customBitmap = bmp
        } else {
            bgView.custom = false
            bgView.customUsesNightAsset = false
            bgView.customBitmap = null
        }

        val wantVideo = prefs.videoWallpaperEnabled && VideoWallpaper.has(context)
        if (wantVideo) {
            bgView.videoPassthrough = false
            videoView.visibility = View.VISIBLE
            startOrUpdateVideo()
        } else {
            videoView.visibility = View.GONE
            releasePlayer()
            bgView.videoPassthrough = false
        }
        bgView.refreshBackdrop()
        bgView.invalidate()
        dockGlassStrip.invalidate()
        postDelayed({
            if (bgView.width > 0 && bgView.height > 0) bgView.refreshBackdrop()
            dockGlassStrip.invalidate()
            val bd = Glass.backdrop
            Logx.i(
                LogTags.HOME,
                "壁纸与Dock羽化刷新",
                "night" to night,
                "custom" to bgView.custom,
                "video" to wantVideo,
                "backdrop" to if (bd != null && !bd.isRecycled) "${bd.width}x${bd.height}" else "null",
                "stripH" to dockGlassStrip.height,
            )
        }, 300L)
    }

    fun onHostResume() {
        hostResumed = true
        if (prefs.videoWallpaperEnabled && VideoWallpaper.has(context)) {
            videoView.visibility = View.VISIBLE
            val mp = mediaPlayer
            if (mp != null) {
                runCatching { if (!mp.isPlaying) mp.start() }
            } else {
                startOrUpdateVideo()
            }
        }
    }

    fun onHostPause() {
        hostResumed = false
        runCatching {
            mediaPlayer?.let { if (it.isPlaying) it.pause() }
        }
    }

    fun release() {
        releasePlayer()
        videoSurface?.release()
        videoSurface = null
    }

    private fun startOrUpdateVideo() {
        if (!prefs.videoWallpaperEnabled || !VideoWallpaper.has(context)) {
            releasePlayer()
            return
        }
        if (!surfaceAvailable || videoSurface == null) return
        val file = resolveVideoFile() ?: run {
            releasePlayer()
            return
        }
        if (activeVideoPath == file.absolutePath && mediaPlayer != null) {
            if (hostResumed) runCatching { mediaPlayer?.start() }
            return
        }
        releasePlayer()
        runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setSurface(videoSurface)
                isLooping = true
                setVolume(0f, 0f)
                setOnVideoSizeChangedListener { _, _, _ -> applyCenterCropTransform() }
                setOnPreparedListener { player ->
                    applyCenterCropTransform()
                    if (hostResumed) player.start()
                }
                setOnErrorListener { _, what, extra ->
                    Log.w(TAG, "video wallpaper error: what=$what extra=$extra")
                    releasePlayer()
                    true
                }
                prepareAsync()
            }
            mediaPlayer = mp
            activeVideoPath = file.absolutePath
            Log.i(TAG, "starting OEM video wallpaper: ${file.name}")
        }.onFailure {
            Log.w(TAG, "failed to start video wallpaper", it)
            releasePlayer()
        }
    }

    private fun applyCenterCropTransform() {
        val mp = mediaPlayer ?: return
        val vw = videoView.width.toFloat()
        val vh = videoView.height.toFloat()
        val mw = mp.videoWidth.toFloat()
        val mh = mp.videoHeight.toFloat()
        if (vw <= 0f || vh <= 0f || mw <= 0f || mh <= 0f) return
        val scaleX: Float
        val scaleY: Float
        val videoRatio = mw / mh
        val viewRatio = vw / vh
        if (videoRatio > viewRatio) {
            scaleX = videoRatio / viewRatio
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = viewRatio / videoRatio
        }
        val m = Matrix()
        m.setScale(scaleX, scaleY, vw / 2f, vh / 2f)
        videoView.setTransform(m)
    }

    private fun releasePlayer() {
        activeVideoPath = null
        mediaPlayer?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        mediaPlayer = null
    }

    private fun resolveVideoFile(): File? {
        val night = isNightMode()
        val target = VideoWallpaper.videoFile(context, night)
        if (target.exists() && target.length() > 0L) return target
        val fallback = VideoWallpaper.dayFile(context)
        return fallback.takeIf { it.exists() && it.length() > 0L }
    }

    private fun isNightMode(): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    companion object {
        private const val TAG = "OemWallpaperHost"
        const val TAG_WALLPAPER_HOST = "cardesk_oem_wallpaper_host"
    }
}
