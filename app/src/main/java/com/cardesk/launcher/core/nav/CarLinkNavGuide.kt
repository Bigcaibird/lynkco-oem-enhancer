package com.cardesk.launcher.core.nav

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/**
 * 接收 `lynkco-carlink` 跨进程透传的导航 TBT 数据。
 *
 * 双通道保障：
 * 1. 实时推送：监听 `com.lynkco.carlink.ACTION_NAVI_STATE_CHANGED` 广播（零延迟接收文本 TBT）；
 * 2. 状态同步：`start()` 时及 `ContentObserver(content://com.lynkco.carlink.fusion/navi)` 变更时
 *    通过 `ContentProvider` 主动查询快照，并异步读取 `navi_icon` 位图。
 */
class CarLinkNavGuide(
    private val context: Context,
    private val listener: Listener,
) {
    interface Listener {
        fun onChanged(snapshot: Snapshot?)
    }

    data class Snapshot(
        val navigating: Boolean,
        val distance: String,
        val distanceUnit: String,
        val operation: String,
        val where: String,
        val title1: String,
        val title2: String,
        val appId: Int,
        val directionIconId: Int,
        val hasIcon: Boolean,
        val updatedAtMs: Long,
        val directionIcon: Bitmap? = null,
    ) {
        fun hasContent(): Boolean = navigating && (
            distance.isNotBlank() ||
                operation.isNotBlank() ||
                where.isNotBlank() ||
                title1.isNotBlank() ||
                title2.isNotBlank()
            )
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExec = Executors.newSingleThreadExecutor()

    @Volatile
    private var started = false

    @Volatile
    private var latest: Snapshot? = null

    private var receiverRegistered = false
    private var observerRegistered = false
    private var lastIconUpdatedAtMs = -1L
    private var cachedIcon: Bitmap? = null

    private val naviReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (!started || intent == null) return
            if (intent.action != ACTION_NAVI_STATE_CHANGED) return
            val navigating = intent.getBooleanExtra("navigating", false)
            if (!navigating) {
                publish(null)
                return
            }
            val snap = Snapshot(
                navigating = true,
                distance = intent.getStringExtra("distance").orEmpty(),
                distanceUnit = intent.getStringExtra("distance_unit").orEmpty(),
                operation = intent.getStringExtra("operation").orEmpty(),
                where = intent.getStringExtra("where").orEmpty(),
                title1 = intent.getStringExtra("title1").orEmpty(),
                title2 = intent.getStringExtra("title2").orEmpty(),
                appId = intent.getIntExtra("app_id", 0),
                directionIconId = intent.getIntExtra("direction_icon_id", 0),
                hasIcon = intent.getBooleanExtra("has_icon", false),
                updatedAtMs = intent.getLongExtra("updated_at_ms", System.currentTimeMillis()),
                directionIcon = cachedIcon?.takeIf { !it.isRecycled },
            )
            publish(snap)
            if (snap.hasIcon && snap.updatedAtMs != lastIconUpdatedAtMs) {
                loadIconAsync(snap.updatedAtMs)
            } else if (!snap.hasIcon) {
                cachedIcon = null
                lastIconUpdatedAtMs = -1L
            }
        }
    }

    private val contentObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (started) queryAsync()
        }
    }

    fun start() {
        if (started) return
        started = true
        if (!receiverRegistered) {
            runCatching {
                context.registerReceiver(naviReceiver, IntentFilter(ACTION_NAVI_STATE_CHANGED))
                receiverRegistered = true
            }
        }
        if (!observerRegistered) {
            runCatching {
                context.contentResolver.registerContentObserver(URI_NAVI, false, contentObserver)
                observerRegistered = true
            }
        }
        queryAsync()
    }

    fun stop() {
        if (!started) return
        started = false
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(naviReceiver) }
            receiverRegistered = false
        }
        if (observerRegistered) {
            runCatching { context.contentResolver.unregisterContentObserver(contentObserver) }
            observerRegistered = false
        }
        latest = null
        cachedIcon = null
        lastIconUpdatedAtMs = -1L
    }

    fun current(): Snapshot? = latest?.takeIf { it.hasContent() }

    fun isNavigating(): Boolean = current() != null

    fun toDesktopGuide(): DesktopGuide? {
        val s = current() ?: return null
        return NavGuideModel.buildCarLink(
            distance = s.distance,
            distanceUnit = s.distanceUnit,
            operation = s.operation,
            where = s.where,
            title1 = s.title1,
            title2 = s.title2,
            directionIcon = s.directionIcon,
        )
    }

    private fun queryAsync() {
        ioExec.execute {
            if (!started) return@execute
            val snap = queryProvider()
            if (snap == null || !snap.navigating) {
                cachedIcon = null
                lastIconUpdatedAtMs = -1L
                mainHandler.post { if (started) publish(null) }
                return@execute
            }
            val icon = if (snap.hasIcon) {
                loadIconSync()
            } else {
                cachedIcon = null
                lastIconUpdatedAtMs = -1L
                null
            }
            val withIcon = snap.copy(directionIcon = icon)
            if (icon != null) {
                cachedIcon = icon
                lastIconUpdatedAtMs = snap.updatedAtMs
            }
            mainHandler.post { if (started) publish(withIcon) }
        }
    }

    private fun loadIconAsync(expectedUpdatedAtMs: Long) {
        ioExec.execute {
            if (!started) return@execute
            val bmp = loadIconSync() ?: return@execute
            cachedIcon = bmp
            lastIconUpdatedAtMs = expectedUpdatedAtMs
            mainHandler.post {
                if (!started) return@post
                val cur = latest ?: return@post
                if (cur.navigating) {
                    publish(cur.copy(directionIcon = bmp))
                }
            }
        }
    }

    private fun queryProvider(): Snapshot? = runCatching {
        context.contentResolver.query(URI_NAVI, null, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val navigating = c.getInt(c.getColumnIndexOrThrow("navigating")) == 1
            Snapshot(
                navigating = navigating,
                distance = c.getString(c.getColumnIndexOrThrow("distance")).orEmpty(),
                distanceUnit = c.getString(c.getColumnIndexOrThrow("distance_unit")).orEmpty(),
                operation = c.getString(c.getColumnIndexOrThrow("operation")).orEmpty(),
                where = c.getString(c.getColumnIndexOrThrow("where")).orEmpty(),
                title1 = c.getString(c.getColumnIndexOrThrow("title1")).orEmpty(),
                title2 = c.getString(c.getColumnIndexOrThrow("title2")).orEmpty(),
                appId = c.getInt(c.getColumnIndexOrThrow("app_id")),
                directionIconId = c.getInt(c.getColumnIndexOrThrow("direction_icon_id")),
                hasIcon = c.getInt(c.getColumnIndexOrThrow("has_icon")) == 1,
                updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms")),
            )
        }
    }.getOrNull()

    private fun loadIconSync(): Bitmap? = runCatching {
        context.contentResolver.openFileDescriptor(URI_NAVI_ICON, "r")?.use { pfd ->
            BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor)
        }
    }.getOrNull()

    private fun publish(snap: Snapshot?) {
        val normalized = snap?.takeIf { it.hasContent() }
        latest = normalized
        listener.onChanged(normalized)
    }

    companion object {
        const val CARLINK_PKG = "com.lynkco.carlink"
        private const val AUTHORITY = "com.lynkco.carlink.fusion"
        val URI_NAVI: Uri = Uri.parse("content://$AUTHORITY/navi")
        val URI_NAVI_ICON: Uri = Uri.parse("content://$AUTHORITY/navi_icon")
        const val ACTION_NAVI_STATE_CHANGED = "com.lynkco.carlink.ACTION_NAVI_STATE_CHANGED"
    }
}
