package com.cardesk.launcher.oem

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import com.cardesk.launcher.cluster.ClusterLyricsService
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.ScheduledTask
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.ui.SettingsOverlay
import com.cardesk.launcher.ui.dialogs.ColorPickerDialog
import com.cardesk.launcher.ui.dialogs.DialogSheet
import com.cardesk.launcher.ui.dialogs.RestartDialog
import com.cardesk.launcher.ui.dialogs.TaskEditorDialog
import com.cardesk.launcher.ui.dialogs.TaskListDialog
import com.cardesk.launcher.ui.dialogs.UpdateDialog
import com.cardesk.launcher.vehicle.Camera360Link
import com.cardesk.launcher.vehicle.VehicleController

/**
 * 原车桌面增强设置独立入口（桌面图标名称：`LynkScape增强设置`）。
 *
 * 复用 CarDesk 的 [SettingsOverlay]（开启 `oemEnhancedMode = true`），
 * 在独立的全屏横屏 Activity 中提供全部在原车桌面增强环境下可用的车控、方控、
 * 仪表歌词、自动任务、媒体源、局域网传输、云端应用、在线更新、ADB 与系统诊断功能。
 */
class OemSettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var rootCanvas: FrameLayout
    private var settingsOverlay: SettingsOverlay? = null
    private var currentNight: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        applyImmersiveFlags()

        prefs = Prefs(applicationContext)
        ensureBackendReady()

        currentNight = resolveInitialNight()
        rootCanvas = FrameLayout(this).apply {
            setBackgroundColor(if (currentNight) 0xFF0E131B.toInt() else 0xFFEAF0F6.toInt())
        }
        setContentView(rootCanvas)
        mountSettingsOverlay()
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveFlags()
    }

    override fun onBackPressed() {
        val top = rootCanvas.childCount
        if (top > 1) {
            val child = rootCanvas.getChildAt(top - 1)
            if (child is DialogSheet) {
                closeDialog(child)
                return
            }
        }
        finish()
    }

    private fun ensureBackendReady() {
        runCatching {
            OemKeepAliveService.ensureStarted(applicationContext)
            VehicleController.init(applicationContext, prefs)
            Camera360Link.start(applicationContext, prefs)
            MusicController.get().retain(applicationContext, "OemSettingsActivity")
        }
    }

    private fun resolveInitialNight(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun resolvePalette(): Palette {
        val base = if (currentNight) Palettes.night else Palettes.day
        val accent = prefs.accentColor
        return if (accent != 0) base.copy(accent = accent) else base
    }

    private fun mountSettingsOverlay() {
        val pal = resolvePalette()
        Skin.apply(pal, dialogPal = pal, dockOpacity = prefs.dockOpacity)
        rootCanvas.removeAllViews()
        rootCanvas.setBackgroundColor(if (currentNight) 0xFF0E131B.toInt() else 0xFFEAF0F6.toInt())

        val overlay = SettingsOverlay(
            context = this,
            prefs = prefs,
            pal = pal,
            basePal = pal,
            bottomReserve = 112f,
            oemEnhancedMode = true,
        )
        overlay.onClose = { finish() }
        overlay.onApply = { applyLiveSettings() }
        overlay.onToggleDayNight = {
            currentNight = !currentNight
            mountSettingsOverlay()
        }
        overlay.onDefaultMediaSource = { id ->
            prefs.defaultMusicSource = id
            prefs.musicSource = id
            MusicController.get().onDefaultMediaSourceChanged(id)
        }
        overlay.onVehicleSource = {
            VehicleController.reconnect(applicationContext, prefs)
        }
        overlay.onShowTasks = { showTasksDialog(pal) }
        overlay.onEditTask = { task -> showTaskEditorDialog(pal, task) }
        overlay.onShowClusterLyricColor = { slot -> showClusterColorPicker(pal, slot) }
        overlay.onShowUpdate = {
            val dialog = UpdateDialog(this, pal, channel = prefs.updateChannel)
            dialog.onClose = { closeDialog(dialog) }
            showDialog(dialog)
        }
        overlay.onShowRestart = {
            val dialog = RestartDialog(this, pal)
            dialog.onClose = { closeDialog(dialog) }
            showDialog(dialog)
        }
        settingsOverlay = overlay
        rootCanvas.addView(
            overlay,
            FrameLayout.LayoutParams(
                Design.W.toInt(),
                Design.H.toInt(),
            ),
        )
        rootCanvas.post { fitCanvasScale(overlay) }
    }

    private fun fitCanvasScale(view: View) {
        val w = rootCanvas.width.toFloat()
        val h = rootCanvas.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val sx = w / Design.W
        val sy = h / Design.H
        view.pivotX = 0f
        view.pivotY = 0f
        view.scaleX = sx
        view.scaleY = sy
    }

    private fun applyLiveSettings() {
        runCatching {
            Camera360Link.start(applicationContext, prefs)
            ClusterLyricsService.refresh(applicationContext)
        }
    }

    private fun showDialog(dialog: DialogSheet) {
        rootCanvas.addView(
            dialog,
            FrameLayout.LayoutParams(
                Design.W.toInt(),
                Design.H.toInt(),
            ),
        )
        fitCanvasScale(dialog)
    }

    private fun closeDialog(dialog: DialogSheet) {
        rootCanvas.removeView(dialog)
    }

    private fun showTasksDialog(pal: Palette) {
        val dialog = TaskListDialog(this, pal, prefs)
        dialog.onClose = { closeDialog(dialog) }
        dialog.onEdit = { task ->
            closeDialog(dialog)
            showTaskEditorDialog(pal, task)
        }
        dialog.onChange = { }
        showDialog(dialog)
    }

    private fun showTaskEditorDialog(pal: Palette, existing: ScheduledTask?) {
        val dialog = TaskEditorDialog(this, pal, prefs, existing)
        dialog.onClose = { closeDialog(dialog) }
        dialog.onSaved = {
            closeDialog(dialog)
            mountSettingsOverlay()
        }
        showDialog(dialog)
    }

    private fun showClusterColorPicker(pal: Palette, slot: Int) {
        val initial = if (slot == 0) prefs.clusterLyricMainColor else prefs.clusterLyricSubColor
        val title = if (slot == 0) "主歌词颜色" else "副歌词颜色"
        val dialog = ColorPickerDialog(
            context = this,
            pal = pal,
            initial = if (initial != 0) initial else Color.WHITE,
            title = title,
            defaultColor = Color.WHITE,
        )
        dialog.onClose = { closeDialog(dialog) }
        dialog.onPicked = { color ->
            if (slot == 0) prefs.clusterLyricMainColor = color
            else prefs.clusterLyricSubColor = color
            closeDialog(dialog)
            applyLiveSettings()
            mountSettingsOverlay()
        }
        showDialog(dialog)
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveFlags() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
    }
}
