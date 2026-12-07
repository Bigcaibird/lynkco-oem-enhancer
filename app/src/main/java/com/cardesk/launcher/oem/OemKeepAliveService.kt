package com.cardesk.launcher.oem

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log

/**
 * 方案 A 极轻量保活前台服务：
 * 切换原厂 `:appsvr` 应用抽屉或其他 App 时，将 `ecarx.launcher3` 主进程保活在
 * `PERCEPTIBLE` 优先级，防止低内存清理（LMK / AppPolicyManager）`SIGKILL` 主进程导致
 * `ActivityView` 虚拟屏被释放、高德地图被系统甩回主屏全屏。
 */
class OemKeepAliveService : Service() {

    override fun onCreate() {
        super.onCreate()
        startForegroundCompat()
        Log.i(TAG, "OemKeepAliveService created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat() {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "原车桌面增强保活",
                    NotificationManager.IMPORTANCE_MIN,
                ).apply {
                    setShowBadge(false)
                    setSound(null, null)
                }
                nm.createNotificationChannel(ch)
            }
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }
            val iconId = applicationInfo.icon.takeIf { it != 0 }
                ?: android.R.drawable.sym_def_app_icon
            val n = builder
                .setSmallIcon(iconId)
                .setContentTitle("桌面画中画与车控增强运行中")
                .setOngoing(true)
                .build()
            startForeground(NOTIFY_ID, n)
        }.onFailure {
            Log.w(TAG, "startForeground failed", it)
        }
    }

    companion object {
        private const val TAG = "OemKeepAliveService"
        private const val CHANNEL_ID = "oem_launcher_keepalive"
        private const val NOTIFY_ID = 754

        fun ensureStarted(context: Context) {
            val app = context.applicationContext
            runCatching {
                val intent = Intent(app, OemKeepAliveService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(intent)
                } else {
                    app.startService(intent)
                }
            }.onFailure {
                Log.w(TAG, "ensureStarted failed", it)
            }
        }
    }
}
