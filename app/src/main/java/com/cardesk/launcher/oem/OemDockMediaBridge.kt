package com.cardesk.launcher.oem

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.DockMediaLaunch
import com.cardesk.launcher.core.media.LastTrackStore
import com.cardesk.launcher.core.media.LyricTimeline
import com.cardesk.launcher.core.media.MediaSources
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.TrackInfo
import java.io.ByteArrayOutputStream

/**
 * 820A / E03 原生 Dock 插件（XCSystemUIPlugin）双向媒体状态桥：
 * - 桌面侧订阅 [MusicController]，将当前曲目（歌名、歌手、播放态、包名、72×72 压缩封面）
 *   通过 `com.cardesk.oemdock.DOCK_MEDIA_STATE` 实时广播给 `XCSystemUIPlugin` 的迷你媒体条；
 * - 监听来自插件的 `com.cardesk.oemdock.DOCK_MEDIA_ACTION`：
 *   - `toggle_play`：调用 [MusicController.playPause] 播放/暂停；
 *   - `open_app`：通过 [DockMediaLaunch] 打开当前或默认音乐应用；
 *   - `request_sync`：立即重发当前媒体状态与桌面底栏透明状态。
 */
internal object OemDockMediaBridge {

    const val ACTION_DOCK_MEDIA_STATE = "com.cardesk.oemdock.DOCK_MEDIA_STATE"
    const val ACTION_DOCK_MEDIA_ACTION = "com.cardesk.oemdock.DOCK_MEDIA_ACTION"

    const val EXTRA_TITLE = "title"
    const val EXTRA_ARTIST = "artist"
    const val EXTRA_PLAYING = "playing"
    const val EXTRA_PKG = "pkg"
    const val EXTRA_COVER_JPG = "cover_jpg"
    const val EXTRA_CMD = "cmd"

    const val CMD_TOGGLE_PLAY = "toggle_play"
    const val CMD_OPEN_APP = "open_app"
    const val CMD_REQUEST_SYNC = "request_sync"

    private const val COVER_PX = 72
    private const val COVER_QUALITY = 82

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var started = false
    private var appCtx: Context? = null

    private var lastTitle: String = ""
    private var lastArtist: String = ""
    private var lastPlaying: Boolean = false
    private var lastPkg: String = ""
    private var lastArtworkId: Int = 0
    private var lastCoverBytes: ByteArray? = null

    private val mediaListener = object : MusicController.Listener, MusicController.RestoredListener {
        override fun onMediaChanged(track: TrackInfo?) {
            if (track == null) {
                if (lastPlaying) {
                    lastPlaying = false
                    broadcastCurrentState(force = true)
                }
                return
            }
            val title = track.title.trim()
            val artist = track.artist.trim()
            val pkg = track.pkg.trim()
            val playing = track.playing
            val art = track.artwork
            val artId = if (art != null && !art.isRecycled) System.identityHashCode(art) else 0

            val titleChanged = title.isNotEmpty() && title != lastTitle
            val coverChanged = (artId != 0 && artId != lastArtworkId) || (titleChanged && artId == 0 && lastCoverBytes != null)
            val metaChanged = title != lastTitle || artist != lastArtist || playing != lastPlaying || pkg != lastPkg
            if (!metaChanged && !coverChanged) return

            if (title.isNotEmpty()) lastTitle = title
            if (artist.isNotEmpty() || titleChanged) lastArtist = artist
            lastPlaying = playing
            if (pkg.isNotEmpty()) lastPkg = pkg
            if (artId != 0 && art != null && artId != lastArtworkId) {
                lastArtworkId = artId
                lastCoverBytes = encodeCoverThumb(art)
            } else if (titleChanged && artId == 0) {
                lastArtworkId = 0
                lastCoverBytes = null
            }
            broadcastCurrentState(force = true)
        }

        override fun onLyricChanged(timeline: LyricTimeline?, index: Int, wipe: Float) = Unit

        override fun onLastTrackRestored(state: LastTrackStore.State?) {
            if (state == null) return
            if (lastTitle.isEmpty() && state.title.isNotBlank()) {
                lastTitle = state.title.trim()
                lastArtist = state.artist.trim()
                lastPkg = state.packageName.trim()
                lastPlaying = false
                broadcastCurrentState(force = true)
            }
        }
    }

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null || intent.action != ACTION_DOCK_MEDIA_ACTION) return
            val ctx = appCtx ?: context?.applicationContext ?: return
            when (intent.getStringExtra(EXTRA_CMD).orEmpty()) {
                CMD_TOGGLE_PLAY -> {
                    mainHandler.post {
                        runCatching { MusicController.get().playPause("Dock") }
                            .onFailure { Logx.w(LogTags.HOME, "Dock 媒体播放/暂停执行失败", it) }
                    }
                }
                CMD_OPEN_APP -> {
                    val pkgHint = intent.getStringExtra(EXTRA_PKG).orEmpty().ifBlank { lastPkg }
                    mainHandler.post { openMediaApp(ctx, pkgHint) }
                }
                CMD_REQUEST_SYNC -> {
                    broadcastCurrentState(force = true)
                }
            }
        }
    }

    fun start(ctx: Context) {
        if (!OemTargetProfile.usesNativeSystemUiPlugin) return
        val app = ctx.applicationContext
        if (started) {
            broadcastCurrentState(force = true)
            return
        }
        synchronized(this) {
            if (started) return
            started = true
            appCtx = app
            mainHandler.post {
                runCatching {
                    app.registerReceiver(actionReceiver, IntentFilter(ACTION_DOCK_MEDIA_ACTION))
                }.onFailure {
                    Logx.w(LogTags.HOME, "注册 Dock 媒体控制广播接收器失败", it)
                }
                runCatching {
                    MusicController.get().addListener(mediaListener)
                }.onFailure {
                    Logx.w(LogTags.HOME, "订阅 MusicController 失败", it)
                }
                broadcastCurrentState(force = true)
            }
        }
    }

    fun broadcastCurrentState(force: Boolean = false) {
        val ctx = appCtx ?: return
        if (!force && lastTitle.isEmpty()) return
        runCatching {
            val intent = Intent(ACTION_DOCK_MEDIA_STATE).apply {
                putExtra(EXTRA_TITLE, lastTitle)
                putExtra(EXTRA_ARTIST, lastArtist)
                putExtra(EXTRA_PLAYING, lastPlaying)
                putExtra(EXTRA_PKG, lastPkg)
                lastCoverBytes?.let { putExtra(EXTRA_COVER_JPG, it) }
                addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY or Intent.FLAG_RECEIVER_FOREGROUND)
            }
            val sentAsUser = runCatching {
                val userAll = UserHandle::class.java.getField("ALL").get(null) as UserHandle
                ctx.javaClass.getMethod("sendBroadcastAsUser", Intent::class.java, UserHandle::class.java)
                    .invoke(ctx, intent, userAll)
                true
            }.getOrDefault(false)
            if (!sentAsUser) {
                ctx.sendBroadcast(intent)
            }
        }
    }

    private fun openMediaApp(ctx: Context, pkgHint: String) {
        val targetPkg = pkgHint.trim()
        val launched = runCatching {
            if (targetPkg.isNotBlank()) {
                val action = DockMediaLaunch.resolve(targetPkg) { p ->
                    ctx.packageManager.getLaunchIntentForPackage(p) != null
                }
                if (action is DockMediaLaunch.Action.OpenApp) {
                    val launch = ctx.packageManager.getLaunchIntentForPackage(action.pkg)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        ctx.startActivity(launch)
                        return@runCatching true
                    }
                }
            }
            false
        }.getOrDefault(false)
        if (!launched) {
            // 兜底：依次尝试常见音乐应用
            val fallbacks = listOf(
                com.cardesk.launcher.core.media.SonoraMediaSource.PACKAGE,
                "com.tencent.qqmusiccar",
                "com.netease.cloudmusic.iot",
                "com.luna.music.car",
                "com.luna.music",
                "com.tencent.wecarflow",
            )
            for (pkg in fallbacks) {
                val launch = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: continue
                runCatching {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(launch)
                }
                return
            }
        }
    }

    private fun encodeCoverThumb(src: Bitmap): ByteArray? = runCatching {
        val scaled = if (src.width != COVER_PX || src.height != COVER_PX) {
            Bitmap.createScaledBitmap(src, COVER_PX, COVER_PX, true)
        } else {
            src
        }
        val baos = ByteArrayOutputStream(4096)
        scaled.compress(Bitmap.CompressFormat.JPEG, COVER_QUALITY, baos)
        if (scaled !== src) scaled.recycle()
        baos.toByteArray()
    }.getOrNull()
}
