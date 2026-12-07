package com.cardesk.launcher.oem

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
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
import com.cardesk.launcher.core.Glass
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.VideoWallpaper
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
    /** 底部 112px 极简毛玻璃高斯模糊条：垫在原厂透明导航栏（CarNavigationBar）正下方。 */
    private val dockGlassStrip = object : View(context) {
        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 1f
        }
        private val srcRect = Rect()
        private val dstRect = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val backdrop = Glass.backdrop
            if (backdrop != null && !backdrop.isRecycled && backdrop.width > 0 && backdrop.height > 0) {
                val stripH = (backdrop.height * (h / 1080f)).toInt().coerceIn(1, backdrop.height)
                srcRect.set(0, backdrop.height - stripH, backdrop.width, backdrop.height)
                dstRect.set(0f, 0f, w, h)
                canvas.drawBitmap(backdrop, srcRect, dstRect, bmpPaint)
            }
            tintPaint.color = if (Skin.isNight) 0x55121822 else 0x66F5F8FC
            canvas.drawRect(0f, 0f, w, h, tintPaint)
            strokePaint.color = if (Skin.isNight) 0x33FFFFFF else 0x33000000
            canvas.drawLine(0f, 0.5f, w, 0.5f, strokePaint)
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
        addView(
            videoView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        val dockH = (112f * resources.displayMetrics.density + 0.5f).toInt()
        addView(
            dockGlassStrip,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dockH, Gravity.BOTTOM),
        )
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
