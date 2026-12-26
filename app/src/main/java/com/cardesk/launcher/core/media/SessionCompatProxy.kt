package com.cardesk.launcher.core.media

import android.media.session.MediaController
import android.media.session.MediaSession
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ResultReceiver
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.util.concurrent.ConcurrentHashMap

/**
 * 零三方依赖的 **`MediaSessionCompat` 代理**。
 *
 * ## 为什么需要它
 *
 * Android 9/10 的原生 Framework `MediaController` / `PlaybackState` **不包含**
 * `repeatMode` / `shuffleMode` 的读写入口；而像 Sonora（Media3）和原厂爱趣听
 * （`com.tencent.wecarflow`）这类基于 AndroidX `MediaSessionCompat` 的播放器：
 *
 * - **读取**：通过 `GET_EXTRA_BINDER` 拿到 `IMediaSession` extraBinder，
 *   调用 `getRepeatMode`（code 37）/ `getShuffleMode`（code 47）；
 * - **下发**：AndroidX `ExtraSession` 的 `setRepeatMode`/`setShuffleMode` 事务会直接抛
 *   `AssertionError`，官方 `MediaControllerCompat.TransportControlsApi21` 实际是通过标准
 *   `sendCustomAction` 下发 `android.support.v4.media.session.action.SET_REPEAT_MODE` /
 *   `SET_SHUFFLE_MODE`。
 *
 * 本工程坚持零三方运行时依赖（不引入 `androidx.media`），因此直接复用上述协议读写。
 */
internal object SessionCompatProxy {

    private const val COMMAND_GET_EXTRA_BINDER =
        "android.support.v4.media.session.command.GET_EXTRA_BINDER"
    private const val EXTRA_BINDER =
        "android.support.v4.media.session.EXTRA_BINDER"
    private const val DESCRIPTOR =
        "android.support.v4.media.session.IMediaSession"

    private const val ACTION_SET_REPEAT_MODE =
        "android.support.v4.media.session.action.SET_REPEAT_MODE"
    private const val ACTION_SET_SHUFFLE_MODE =
        "android.support.v4.media.session.action.SET_SHUFFLE_MODE"
    private const val ARGUMENT_REPEAT_MODE =
        "android.support.v4.media.session.action.ARGUMENT_REPEAT_MODE"
    private const val ARGUMENT_SHUFFLE_MODE =
        "android.support.v4.media.session.action.ARGUMENT_SHUFFLE_MODE"

    /** `IMediaSession.Stub` 只读查询事务码（与 androidx.media / support-media-compat 一致）。 */
    private const val TRANSACTION_GET_REPEAT_MODE = 37
    private const val TRANSACTION_GET_SHUFFLE_MODE = 47

    private const val MAX_CACHE_SIZE = 16

    private val binderCache = ConcurrentHashMap<MediaSession.Token, IBinder>()
    private val inFlight = ConcurrentHashMap.newKeySet<MediaSession.Token>()
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 获取已缓存且存活的 `IMediaSession` Binder；未命中时顺手异步拉取一次。
     */
    fun peekOrRequest(
        controller: MediaController?,
        onReady: ((IBinder) -> Unit)? = null,
    ): IBinder? {
        val c = controller ?: return null
        val token = runCatching { c.sessionToken }.getOrNull() ?: return null
        val cached = binderCache[token]
        if (cached != null) {
            if (cached.isBinderAlive) return cached
            binderCache.remove(token, cached)
        }
        requestBinderAsync(c, token, onReady)
        return null
    }

    /**
     * 确保拿到 `IMediaSession` Binder；已缓存则立即回调，否则异步握手后回调。
     */
    fun ensureBinder(
        controller: MediaController?,
        onReady: (IBinder) -> Unit,
    ) {
        val cached = peekOrRequest(controller, onReady)
        if (cached != null) onReady(cached)
    }

    private fun requestBinderAsync(
        controller: MediaController,
        token: MediaSession.Token,
        onReady: ((IBinder) -> Unit)?,
    ) {
        if (onReady == null && !inFlight.add(token)) return
        val receiver = object : ResultReceiver(mainHandler) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                inFlight.remove(token)
                val binder = runCatching { resultData?.getBinder(EXTRA_BINDER) }.getOrNull()
                if (binder != null && binder.isBinderAlive) {
                    if (binderCache.size >= MAX_CACHE_SIZE) {
                        binderCache.entries.removeIf { !it.value.isBinderAlive }
                        if (binderCache.size >= MAX_CACHE_SIZE) binderCache.clear()
                    }
                    binderCache[token] = binder
                    onReady?.invoke(binder)
                }
            }
        }
        runCatching {
            controller.sendCommand(COMMAND_GET_EXTRA_BINDER, null, receiver)
        }.onFailure {
            inFlight.remove(token)
        }
    }

    /** 读取 `IMediaSession.getRepeatMode()`；拿不到返回 null。 */
    fun getRepeatMode(controller: MediaController?): Int? {
        val binder = peekOrRequest(controller) ?: return null
        return getRepeatMode(binder)
    }

    fun getRepeatMode(binder: IBinder): Int? =
        transactGetInt(binder, TRANSACTION_GET_REPEAT_MODE)

    /** 读取 `IMediaSession.getShuffleMode()`；拿不到返回 null。 */
    fun getShuffleMode(controller: MediaController?): Int? {
        val binder = peekOrRequest(controller) ?: return null
        return getShuffleMode(binder)
    }

    fun getShuffleMode(binder: IBinder): Int? =
        transactGetInt(binder, TRANSACTION_GET_SHUFFLE_MODE)

    /**
     * 通过标准 `MediaControllerCompat` 协议下发播放模式（顺序 / 单曲 / 随机）。
     *
     * 直接走 `sendCustomAction(ACTION_SET_REPEAT_MODE / ACTION_SET_SHUFFLE_MODE)`，
     * 避免触发 AndroidX `ExtraSession` 的 `AssertionError`。
     */
    fun sendPlayMode(
        context: android.content.Context,
        controller: MediaController?,
        mode: MediaActions.PlayMode,
    ): Boolean {
        val c = controller ?: return false
        val ok = when (mode) {
            MediaActions.PlayMode.REPEAT_ONE -> {
                val s = sendCompatIntAction(context, c, ACTION_SET_SHUFFLE_MODE, ARGUMENT_SHUFFLE_MODE, MediaActions.ShuffleMode.NONE)
                val r = sendCompatIntAction(context, c, ACTION_SET_REPEAT_MODE, ARGUMENT_REPEAT_MODE, MediaActions.RepeatMode.ONE)
                s || r
            }
            MediaActions.PlayMode.REPEAT_ALL -> {
                val s = sendCompatIntAction(context, c, ACTION_SET_SHUFFLE_MODE, ARGUMENT_SHUFFLE_MODE, MediaActions.ShuffleMode.NONE)
                val r = sendCompatIntAction(context, c, ACTION_SET_REPEAT_MODE, ARGUMENT_REPEAT_MODE, MediaActions.RepeatMode.ALL)
                s || r
            }
            MediaActions.PlayMode.SHUFFLE ->
                sendCompatIntAction(context, c, ACTION_SET_SHUFFLE_MODE, ARGUMENT_SHUFFLE_MODE, MediaActions.ShuffleMode.ALL)
        }
        Logx.i(
            LogTags.MEDIA,
            "MediaSessionCompat 下发播放模式",
            "pkg" to (c.packageName ?: ""),
            "mode" to mode.name,
            "ok" to ok,
        )
        return ok
    }

    private fun sendCompatIntAction(
        context: android.content.Context,
        controller: MediaController,
        action: String,
        argKey: String,
        value: Int,
    ): Boolean {
        val args = Bundle().apply { putInt(argKey, value) }
        return SessionProxy.sendCustomAction(context, controller, action, args)
    }

    private fun transactGetInt(binder: IBinder, code: Int): Int? {
        if (!binder.isBinderAlive) return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            if (!binder.transact(code, data, reply, 0)) return null
            reply.readException()
            reply.readInt()
        } catch (_: Throwable) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }
}
