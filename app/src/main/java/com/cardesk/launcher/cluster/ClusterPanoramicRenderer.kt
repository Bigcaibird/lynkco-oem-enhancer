package com.cardesk.launcher.cluster

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.cardesk.launcher.cluster.ClusterGeometry820A.BOTTOM_DOCK_BOTTOM
import com.cardesk.launcher.cluster.ClusterGeometry820A.BOTTOM_DOCK_LEFT
import com.cardesk.launcher.cluster.ClusterGeometry820A.BOTTOM_DOCK_RIGHT
import com.cardesk.launcher.cluster.ClusterGeometry820A.BOTTOM_DOCK_TOP
import com.cardesk.launcher.cluster.ClusterGeometry820A.CANVAS_H
import com.cardesk.launcher.cluster.ClusterGeometry820A.MAX_SPEED_KMH
import com.cardesk.launcher.cluster.ClusterGeometry820A.PANO_RIGHT_BOTTOM
import com.cardesk.launcher.cluster.ClusterGeometry820A.PANO_RIGHT_LEFT
import com.cardesk.launcher.cluster.ClusterGeometry820A.PANO_RIGHT_RIGHT
import com.cardesk.launcher.cluster.ClusterGeometry820A.PANO_RIGHT_TOP
import com.cardesk.launcher.cluster.ClusterGeometry820A.SHOULDER_BOTTOM
import com.cardesk.launcher.cluster.ClusterGeometry820A.SHOULDER_LEFT_L
import com.cardesk.launcher.cluster.ClusterGeometry820A.SHOULDER_LEFT_R
import com.cardesk.launcher.cluster.ClusterGeometry820A.SHOULDER_RIGHT_L
import com.cardesk.launcher.cluster.ClusterGeometry820A.SHOULDER_RIGHT_R
import com.cardesk.launcher.cluster.ClusterGeometry820A.SHOULDER_TOP
import com.cardesk.launcher.cluster.ClusterGeometry820A.SPEED_ARC_CX
import com.cardesk.launcher.cluster.ClusterGeometry820A.SPEED_ARC_CY
import com.cardesk.launcher.cluster.ClusterGeometry820A.SPEED_ARC_RADIUS
import com.cardesk.launcher.cluster.ClusterGeometry820A.SPEED_ARC_START_DEG
import com.cardesk.launcher.cluster.ClusterGeometry820A.SPEED_ARC_SWEEP_DEG
import com.cardesk.launcher.cluster.ClusterGeometry820A.ZONE_B_ACCENT_Y
import com.cardesk.launcher.cluster.ClusterGeometry820A.ZONE_B_LEFT
import com.cardesk.launcher.cluster.ClusterGeometry820A.ZONE_B_RIGHT
import com.cardesk.launcher.cluster.ClusterGeometry820A.ZONE_F_BOTTOM
import com.cardesk.launcher.cluster.ClusterGeometry820A.ZONE_F_LEFT
import com.cardesk.launcher.cluster.ClusterGeometry820A.ZONE_F_RIGHT
import com.cardesk.launcher.cluster.ClusterGeometry820A.ZONE_F_STRIP_BOTTOM
import com.cardesk.launcher.cluster.ClusterGeometry820A.ZONE_F_STRIP_TOP
import com.cardesk.launcher.cluster.ClusterGeometry820A.ZONE_F_TOP
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/**
 * 4 套全景大地图差异化仪表渲染器（科幻 / 极简 / 二次元 / 运动），纯硬件加速矢量绘制：
 * - 不绘制全屏不透明底图（省 2.7MB 显存，高德 3D 实时地图横贯 1204px 全景视野）；
 * - 严格遵守 `dim-geometry.json` v3.0 物理异形屏与 A/B/D/E/F/G/H 原厂叠层（0px 重叠）；
 * - Zone C（TBT 区）完全开放给实时地图；
 * - 全程复用预分配 Paint / Path / Shader / RectF，行车 20fps 零 GC 抖动。
 */
internal class ClusterPanoramicRenderer {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val boldText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.DEFAULT_BOLD
    }
    private val italicText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
    }
    private val regularText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.DEFAULT
    }
    private val monoText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    private val path = Path()
    private val rect = RectF()
    private val arcRect = RectF(
        SPEED_ARC_CX - SPEED_ARC_RADIUS,
        SPEED_ARC_CY - SPEED_ARC_RADIUS,
        SPEED_ARC_CX + SPEED_ARC_RADIUS,
        SPEED_ARC_CY + SPEED_ARC_RADIUS,
    )
    private val innerArcRect = RectF(
        SPEED_ARC_CX - (SPEED_ARC_RADIUS - 14f),
        SPEED_ARC_CY - (SPEED_ARC_RADIUS - 14f),
        SPEED_ARC_CX + (SPEED_ARC_RADIUS - 14f),
        SPEED_ARC_CY + (SPEED_ARC_RADIUS - 14f),
    )

    private val dash10_6 = DashPathEffect(floatArrayOf(10f, 6f), 0f)
    private val dash3_9 = DashPathEffect(floatArrayOf(3f, 9f), 0f)

    // 预分配各风格左侧轻雾化渐变（仅柔和承托 Zone D/E/F，绝不遮挡 x>=520 的主地图）
    private val scifiLeftFade = LinearGradient(
        0f, 0f, 530f, 0f,
        intArrayOf(Color.argb(242, 5, 6, 20), Color.argb(180, 9, 10, 31), Color.TRANSPARENT),
        floatArrayOf(0f, 0.80f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val minimalLeftFade = LinearGradient(
        0f, 0f, 520f, 0f,
        intArrayOf(Color.argb(222, 11, 18, 29), Color.argb(145, 14, 23, 38), Color.TRANSPARENT),
        floatArrayOf(0f, 0.74f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val animeLeftFade = LinearGradient(
        0f, 0f, 536f, 0f,
        intArrayOf(Color.argb(238, 26, 11, 38), Color.argb(170, 27, 16, 48), Color.TRANSPARENT),
        floatArrayOf(0f, 0.78f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val trackLeftFade = LinearGradient(
        0f, 0f, 535f, 0f,
        intArrayOf(Color.argb(246, 11, 12, 16), Color.argb(195, 11, 12, 16), Color.TRANSPARENT),
        floatArrayOf(0f, 0.82f, 1f),
        Shader.TileMode.CLAMP,
    )

    private val animeArcGrad = LinearGradient(
        SPEED_ARC_CX - SPEED_ARC_RADIUS, SPEED_ARC_CY,
        SPEED_ARC_CX + SPEED_ARC_RADIUS, SPEED_ARC_CY,
        intArrayOf(0xFFFF5E9C.toInt(), 0xFFC084FC.toInt(), 0xFF22E5FF.toInt()),
        floatArrayOf(0f, 0.55f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val animeRailGrad = LinearGradient(
        ZONE_B_LEFT, 0f, ZONE_B_RIGHT, 0f,
        intArrayOf(0xFFFF5E9C.toInt(), 0xFFC084FC.toInt(), 0xFF22E5FF.toInt()),
        floatArrayOf(0f, 0.5f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val trackArcGrad = LinearGradient(
        SPEED_ARC_CX - SPEED_ARC_RADIUS, SPEED_ARC_CY,
        SPEED_ARC_CX + SPEED_ARC_RADIUS, SPEED_ARC_CY,
        intArrayOf(0xFF00B4D8.toInt(), 0xFFFACC15.toInt(), 0xFFFF4500.toInt()),
        floatArrayOf(0f, 0.48f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val minimalPillGrad = LinearGradient(
        0f, BOTTOM_DOCK_TOP, 0f, BOTTOM_DOCK_BOTTOM,
        intArrayOf(Color.argb(42, 255, 255, 255), Color.argb(18, 241, 245, 249)),
        null,
        Shader.TileMode.CLAMP,
    )

    fun draw(
        canvas: Canvas,
        theme: ClusterTheme,
        telemetry: ClusterTelemetryData,
        displayedSpeedKmh: Float,
        vignetteEnabled: Boolean,
    ) {
        when (theme) {
            ClusterTheme.SCIFI_CYBER -> drawScifiCyber(canvas, telemetry, displayedSpeedKmh, vignetteEnabled)
            ClusterTheme.PURE_MINIMAL -> drawPureMinimal(canvas, telemetry, displayedSpeedKmh, vignetteEnabled)
            ClusterTheme.ANIME_POP -> drawAnimePop(canvas, telemetry, displayedSpeedKmh, vignetteEnabled)
            ClusterTheme.TRACK_WTCR -> drawTrackWtcr(canvas, telemetry, displayedSpeedKmh, vignetteEnabled)
            else -> drawScifiCyber(canvas, telemetry, displayedSpeedKmh, vignetteEnabled)
        }
    }

    // ==================== 1. 科幻 · 赛博全息舱 ====================

    private fun drawScifiCyber(
        canvas: Canvas,
        t: ClusterTelemetryData,
        speedKmh: Float,
        vignetteEnabled: Boolean,
    ) {
        val cyan = 0xFF00F0FF.toInt()
        val magenta = 0xFFFF2A85.toInt()
        val darkCard = Color.argb(162, 6, 12, 28)

        if (vignetteEnabled) {
            fill.shader = scifiLeftFade
            canvas.drawRect(0f, 0f, 530f, CANVAS_H, fill)
            fill.shader = null
        }

        // 外圈虚线全息轨道 + 28 段独立发光能量砖速度弧
        stroke.color = Color.argb(65, 0, 240, 255)
        stroke.strokeWidth = 1.4f
        stroke.pathEffect = dash10_6
        canvas.drawCircle(SPEED_ARC_CX, SPEED_ARC_CY, 198f, stroke)
        stroke.pathEffect = null

        val segCount = 28
        val activeSegs = ((speedKmh / MAX_SPEED_KMH).coerceIn(0f, 1f) * segCount).toInt()
        val rIn = 168f
        val rOut = 190f
        for (i in 0 until segCount) {
            val a1 = Math.toRadians((SPEED_ARC_START_DEG + SPEED_ARC_SWEEP_DEG * (i.toFloat() / segCount) + 1.2f).toDouble())
            val a2 = Math.toRadians((SPEED_ARC_START_DEG + SPEED_ARC_SWEEP_DEG * ((i + 1f) / segCount) - 1.2f).toDouble())
            path.reset()
            path.moveTo(SPEED_ARC_CX + (rIn * cos(a1)).toFloat(), SPEED_ARC_CY + (rIn * sin(a1)).toFloat())
            path.lineTo(SPEED_ARC_CX + (rOut * cos(a1)).toFloat(), SPEED_ARC_CY + (rOut * sin(a1)).toFloat())
            path.lineTo(SPEED_ARC_CX + (rOut * cos(a2)).toFloat(), SPEED_ARC_CY + (rOut * sin(a2)).toFloat())
            path.lineTo(SPEED_ARC_CX + (rIn * cos(a2)).toFloat(), SPEED_ARC_CY + (rIn * sin(a2)).toFloat())
            path.close()
            fill.color = when {
                i < activeSegs -> if (i < 7) Color.argb(242, 0, 240, 255) else Color.argb(242, 255, 42, 133)
                i >= segCount - 5 -> Color.argb(85, 255, 42, 133)
                else -> Color.argb(38, 0, 240, 255)
            }
            canvas.drawPath(path, fill)
        }

        // Zone B 激光承托轨（严格保持在 y=ZONE_B_ACCENT_Y=162，绝不侵入 Zone B 104..159）
        stroke.color = Color.argb(215, 0, 240, 255)
        stroke.strokeWidth = 2f
        canvas.drawLine(505f, ZONE_B_ACCENT_Y, PANO_RIGHT_RIGHT, ZONE_B_ACCENT_Y, stroke)

        // 左肩部全息油耗标签 [512..664, 114..152]
        chamferRect(path, SHOULDER_LEFT_L, SHOULDER_TOP, SHOULDER_LEFT_R, SHOULDER_BOTTOM, tr = 10f)
        fill.color = Color.argb(200, 5, 12, 28)
        canvas.drawPath(path, fill)
        stroke.color = cyan
        stroke.strokeWidth = 1.3f
        canvas.drawPath(path, stroke)
        fill.color = magenta
        canvas.drawRect(SHOULDER_LEFT_L, SHOULDER_TOP, SHOULDER_LEFT_L + 5f, SHOULDER_BOTTOM, fill)
        monoText.textAlign = Paint.Align.LEFT
        monoText.textSize = 12f
        monoText.color = cyan
        canvas.drawText("FUEL", 525f, 138f, monoText)
        monoText.textSize = 19f
        monoText.color = Color.WHITE
        canvas.drawText(fmtDecimal(t.avgFuelL100), 564f, 140f, monoText)
        monoText.textSize = 11f
        monoText.color = 0xFF94A3B8.toInt()
        canvas.drawText("L/100", 608f, 138f, monoText)

        // 右肩部全息行程/PM2.5/电瓶标签 [1356..1712, 114..152]
        chamferRect(path, SHOULDER_RIGHT_L, SHOULDER_TOP, SHOULDER_RIGHT_R, SHOULDER_BOTTOM, tl = 10f)
        fill.color = Color.argb(200, 5, 12, 28)
        canvas.drawPath(path, fill)
        stroke.color = cyan
        stroke.strokeWidth = 1.3f
        canvas.drawPath(path, stroke)
        fill.color = magenta
        canvas.drawRect(SHOULDER_RIGHT_R - 5f, SHOULDER_TOP, SHOULDER_RIGHT_R, SHOULDER_BOTTOM, fill)
        monoText.textSize = 13f
        monoText.color = cyan
        val rightShoulder = fitText(monoText, formatRightShoulderLine(t, " // "), 326f)
        canvas.drawText(rightShoulder, 1372f, 139f, monoText)

        // Zone F 四角全息瞄准框 + 下方缝隙门盖/油量状态条
        drawCornerBrackets(canvas, ZONE_F_LEFT - 4f, ZONE_F_TOP - 4f, ZONE_F_RIGHT + 4f, ZONE_F_BOTTOM + 4f, 22f, cyan, 2f)
        val doorWarn = t.anyDoorOrLidOpen()
        path.reset()
        path.moveTo(ZONE_F_LEFT, ZONE_F_STRIP_TOP)
        path.lineTo(ZONE_F_RIGHT, ZONE_F_STRIP_TOP)
        path.lineTo(ZONE_F_RIGHT - 8f, ZONE_F_STRIP_BOTTOM)
        path.lineTo(ZONE_F_LEFT + 8f, ZONE_F_STRIP_BOTTOM)
        path.close()
        fill.color = if (doorWarn) Color.argb(215, 120, 16, 36) else Color.argb(206, 5, 12, 28)
        canvas.drawPath(path, fill)
        stroke.color = when {
            doorWarn -> 0xFFFF4D6D.toInt()
            !t.doorsKnown -> 0xFF64748B.toInt()
            else -> magenta
        }
        stroke.strokeWidth = 1.3f
        canvas.drawPath(path, stroke)
        monoText.textAlign = Paint.Align.CENTER
        monoText.textSize = 13f
        monoText.color = when {
            doorWarn -> Color.WHITE
            !t.doorsKnown -> 0xFF94A3B8.toInt()
            else -> cyan
        }
        val statusBarText = when {
            doorWarn -> "⚠ ${t.doorSummaryText()}"
            !t.doorsKnown -> "◇ 门盖检测中 · FUEL ${fmtFuelPct(t.fuelPercent)}"
            else -> "◈ HULL SEALED · 四门全闭 · FUEL ${fmtFuelPct(t.fuelPercent)}"
        }
        canvas.drawText(fitText(monoText, statusBarText, 302f), (ZONE_F_LEFT + ZONE_F_RIGHT) * 0.5f, 604f, monoText)
        monoText.textAlign = Paint.Align.LEFT

        // 右翼三张 45° 切角透明全息切片 [1456..1712, 174..606]
        // Slice 1: Audio + Lyric [174..292]
        chamferRect(path, PANO_RIGHT_LEFT, 174f, PANO_RIGHT_RIGHT, 292f, tl = 18f, br = 14f)
        fill.color = darkCard
        canvas.drawPath(path, fill)
        stroke.color = cyan
        stroke.strokeWidth = 1.6f
        canvas.drawPath(path, stroke)
        path.reset()
        path.moveTo(PANO_RIGHT_LEFT, 192f)
        path.lineTo(PANO_RIGHT_LEFT + 18f, 174f)
        path.lineTo(PANO_RIGHT_LEFT + 28f, 174f)
        path.lineTo(PANO_RIGHT_LEFT, 202f)
        path.close()
        fill.color = magenta
        canvas.drawPath(path, fill)
        monoText.textSize = 11f
        monoText.color = magenta
        canvas.drawText(if (t.mediaPlaying) "SYNC // AUDIO" else "AUDIO // IDLE", 1484f, 197f, monoText)
        boldText.textSize = 19f
        boldText.color = Color.WHITE
        canvas.drawText(fitText(boldText, formatMediaHeading(t), 226f), 1472f, 226f, boldText)
        regularText.textSize = 14f
        regularText.color = 0xFF7DD3FC.toInt()
        canvas.drawText(fitText(regularText, t.mediaLyric.ifBlank { "等待同步歌词…" }, 226f), 1472f, 250f, regularText)
        val eqHeights = if (t.mediaPlaying) floatArrayOf(12f, 16f, 8f, 18f, 12f, 14f, 9f, 15f, 11f) else floatArrayOf(4f, 4f, 4f, 4f, 4f, 4f, 4f, 4f, 4f)
        for (i in eqHeights.indices) {
            fill.color = if (i % 4 == 3) magenta else cyan
            canvas.drawRect(1472f + i * 10f, 278f - eqHeights[i], 1478f + i * 10f, 278f, fill)
        }

        // Slice 2: TPMS with Laser Callout Lines [304..468]
        chamferRect(path, PANO_RIGHT_LEFT, 304f, PANO_RIGHT_RIGHT, 468f, tr = 14f, bl = 14f)
        fill.color = darkCard
        canvas.drawPath(path, fill)
        stroke.color = cyan
        stroke.strokeWidth = 1.6f
        canvas.drawPath(path, stroke)
        monoText.textSize = 11f
        monoText.color = cyan
        canvas.drawText("CHASSIS // TPMS BAR", 1472f, 326f, monoText)
        chamferRect(path, 1564f, 344f, 1604f, 448f, tl = 10f, tr = 10f, bl = 10f, br = 10f)
        fill.color = Color.argb(28, 0, 240, 255)
        canvas.drawPath(path, fill)
        stroke.color = cyan
        stroke.strokeWidth = 1.8f
        canvas.drawPath(path, stroke)
        drawLaserTire(canvas, 1560f, 368f, 1538f, 360f, t.tireFlBar, alignRight = true, cyan, magenta)
        drawLaserTire(canvas, 1608f, 368f, 1630f, 360f, t.tireFrBar, alignRight = false, cyan, magenta)
        drawLaserTire(canvas, 1560f, 422f, 1538f, 430f, t.tireRlBar, alignRight = true, cyan, magenta)
        drawLaserTire(canvas, 1608f, 422f, 1630f, 430f, t.tireRrBar, alignRight = false, cyan, magenta)

        // Slice 3: Thermal / Climate [480..606]
        chamferRect(path, PANO_RIGHT_LEFT, 480f, PANO_RIGHT_RIGHT, PANO_RIGHT_BOTTOM, br = 14f)
        fill.color = darkCard
        canvas.drawPath(path, fill)
        stroke.color = magenta
        stroke.strokeWidth = 1.5f
        canvas.drawPath(path, stroke)
        monoText.textSize = 11f
        monoText.color = magenta
        canvas.drawText("CABIN // THERMAL", 1472f, 502f, monoText)
        boldText.textSize = 29f
        boldText.color = if (t.hvacPower) Color.WHITE else 0xFF94A3B8.toInt()
        canvas.drawText("${fmtTemp(t.driverTempC)} / ${fmtTemp(t.passengerTempC)}", 1472f, 546f, boldText)
        regularText.textSize = 13f
        regularText.color = 0xFF94A3B8.toInt()
        canvas.drawText(fitText(regularText, formatHvacSub(t), 226f), 1472f, 582f, regularText)
    }

    private fun drawLaserTire(
        canvas: Canvas,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        bar: Float?,
        alignRight: Boolean,
        normalCol: Int,
        warnCol: Int,
    ) {
        val col = tireStatusColor(bar, normalCol, warnCol)
        stroke.color = col
        stroke.strokeWidth = 1.3f
        path.reset()
        path.moveTo(x0, y0)
        path.lineTo((x0 + x1) * 0.5f, y0)
        path.lineTo(x1, y1)
        canvas.drawPath(path, stroke)
        boldText.textAlign = if (alignRight) Paint.Align.RIGHT else Paint.Align.LEFT
        boldText.textSize = 22f
        boldText.color = if (col == normalCol) Color.WHITE else col
        canvas.drawText(fmtTire(bar), if (alignRight) x1 - 4f else x1 + 4f, y1 + 8f, boldText)
        boldText.textAlign = Paint.Align.LEFT
    }

    // ==================== 2. 极简 · 纯净全景呼吸 ====================

    private fun drawPureMinimal(
        canvas: Canvas,
        t: ClusterTelemetryData,
        speedKmh: Float,
        vignetteEnabled: Boolean,
    ) {
        if (vignetteEnabled) {
            fill.shader = minimalLeftFade
            canvas.drawRect(0f, 0f, 520f, CANVAS_H, fill)
            fill.shader = null
        }

        // 3.5px 铂金极细单线速度圆环 + 柔光指针点
        val prevCap = stroke.strokeCap
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.color = Color.argb(38, 255, 255, 255)
        stroke.strokeWidth = 3.5f
        canvas.drawArc(arcRect, SPEED_ARC_START_DEG, SPEED_ARC_SWEEP_DEG, false, stroke)

        val sweep = SPEED_ARC_SWEEP_DEG * (speedKmh / MAX_SPEED_KMH).coerceIn(0f, 1f)
        if (sweep > 0.5f) {
            stroke.color = Color.WHITE
            stroke.strokeWidth = 4.5f
            canvas.drawArc(arcRect, SPEED_ARC_START_DEG, sweep, false, stroke)
        }
        val tipRad = Math.toRadians((SPEED_ARC_START_DEG + sweep).toDouble())
        val vx = SPEED_ARC_CX + (SPEED_ARC_RADIUS * cos(tipRad)).toFloat()
        val vy = SPEED_ARC_CY + (SPEED_ARC_RADIUS * sin(tipRad)).toFloat()
        fill.color = Color.argb(72, 255, 255, 255)
        canvas.drawCircle(vx, vy, 9f, fill)
        fill.color = Color.WHITE
        canvas.drawCircle(vx, vy, 4.5f, fill)
        stroke.strokeCap = prevCap

        // Zone F 极淡 1px 融合细框 + 单行油耗/油量微字
        rect.set(ZONE_F_LEFT, ZONE_F_TOP, ZONE_F_RIGHT, ZONE_F_BOTTOM)
        stroke.color = Color.argb(58, 255, 255, 255)
        stroke.strokeWidth = 1.2f
        canvas.drawRoundRect(rect, 6f, 6f, stroke)
        regularText.textAlign = Paint.Align.CENTER
        regularText.textSize = 13f
        regularText.color = Color.argb(200, 241, 245, 249)
        canvas.drawText(
            "油量 ${fmtFuelPct(t.fuelPercent)}  ·  ${fmtDecimal(t.avgFuelL100)} L/100km",
            (ZONE_F_LEFT + ZONE_F_RIGHT) * 0.5f,
            604f,
            regularText,
        )
        regularText.textAlign = Paint.Align.LEFT

        // 右半屏 100% 零卡片！仅底部一条 62px 液态磨砂药丸条 [524..1704, 546..608]
        rect.set(BOTTOM_DOCK_LEFT, BOTTOM_DOCK_TOP, BOTTOM_DOCK_RIGHT, BOTTOM_DOCK_BOTTOM)
        fill.color = Color.argb(176, 12, 18, 28)
        canvas.drawRoundRect(rect, 31f, 31f, fill)
        fill.shader = minimalPillGrad
        canvas.drawRoundRect(rect, 31f, 31f, fill)
        fill.shader = null
        stroke.color = Color.argb(72, 255, 255, 255)
        stroke.strokeWidth = 1.1f
        canvas.drawRoundRect(rect, 31f, 31f, stroke)

        // Segment 1: Music + Lyric
        fill.color = Color.argb(36, 255, 255, 255)
        canvas.drawCircle(560f, 577f, 18f, fill)
        boldText.textAlign = Paint.Align.CENTER
        boldText.textSize = 16f
        boldText.color = Color.WHITE
        canvas.drawText("♪", 560f, 583f, boldText)
        boldText.textAlign = Paint.Align.LEFT
        boldText.textSize = 16f
        canvas.drawText(fitText(boldText, formatMediaHeading(t), 268f), 590f, 573f, boldText)
        regularText.textSize = 13f
        regularText.color = Color.argb(210, 226, 232, 240)
        canvas.drawText(fitText(regularText, t.mediaLyric.ifBlank { "等待播放媒体…" }, 268f), 590f, 594f, regularText)

        stroke.color = Color.argb(46, 255, 255, 255)
        stroke.strokeWidth = 1f
        canvas.drawLine(870f, 563f, 870f, 591f, stroke)

        // Segment 2: 4-Wheel TPMS + Doors
        boldText.textSize = 15f
        boldText.color = Color.WHITE
        canvas.drawText("${fmtTire(t.tireFlBar)}  ${fmtTire(t.tireFrBar)}", 896f, 574f, boldText)
        regularText.textSize = 15f
        regularText.color = Color.argb(190, 226, 232, 240)
        canvas.drawText("${fmtTire(t.tireRlBar)}  ${fmtTire(t.tireRrBar)}", 896f, 594f, regularText)
        regularText.textSize = 12f
        regularText.color = Color.argb(145, 226, 232, 240)
        canvas.drawText("bar", 974f, 584f, regularText)
        val doorWarn = t.anyDoorOrLidOpen()
        fill.color = when {
            doorWarn -> 0xFFFF4D6D.toInt()
            !t.doorsKnown -> 0xFF64748B.toInt()
            else -> 0xFF4ADE80.toInt()
        }
        canvas.drawCircle(1024f, 577f, 4.5f, fill)
        regularText.textSize = 14f
        regularText.color = when {
            doorWarn -> 0xFFFF8FA3.toInt()
            !t.doorsKnown -> 0xFF94A3B8.toInt()
            else -> 0xFFF8FAFC.toInt()
        }
        val minDoorLabel = when {
            doorWarn -> "车门未关"
            !t.doorsKnown -> "门盖 --"
            else -> "门盖全闭"
        }
        canvas.drawText(minDoorLabel, 1036f, 582f, regularText)

        canvas.drawLine(1136f, 563f, 1136f, 591f, stroke)

        // Segment 3: Climate + Air/HVAC sub
        boldText.textSize = 18f
        boldText.color = if (t.hvacPower) Color.WHITE else Color.argb(175, 203, 213, 225)
        canvas.drawText("${fmtTemp(t.driverTempC)} / ${fmtTemp(t.passengerTempC)}", 1162f, 576f, boldText)
        regularText.textSize = 12f
        regularText.color = Color.argb(185, 226, 232, 240)
        val seg3Sub = if (t.pm25Indoor != null && t.pm25Indoor > 0) {
            "PM2.5 ${t.pm25Indoor} · ${formatHvacSub(t)}"
        } else {
            formatHvacSub(t)
        }
        canvas.drawText(fitText(regularText, seg3Sub, 260f), 1162f, 595f, regularText)

        canvas.drawLine(1434f, 563f, 1434f, 591f, stroke)

        // Segment 4: Trip + 820A-friendly Power/Odometer
        boldText.textSize = 16f
        boldText.color = Color.WHITE
        canvas.drawText(fitText(boldText, "${fmtTripKm(t.tripKm)}  ${fmtTripMin(t.tripMinutes)}", 224f), 1460f, 576f, boldText)
        regularText.textSize = 12f
        regularText.color = Color.argb(185, 226, 232, 240)
        canvas.drawText(fitText(regularText, formatMinimalSeg4Sub(t), 224f), 1460f, 595f, regularText)
    }

    // ==================== 3. 二次元 · 霓虹电音痛车 ====================

    private fun drawAnimePop(
        canvas: Canvas,
        t: ClusterTelemetryData,
        speedKmh: Float,
        vignetteEnabled: Boolean,
    ) {
        val pink = 0xFFFF5E9C.toInt()
        val cyan = 0xFF22E5FF.toInt()
        val violet = 0xFFC084FC.toInt()
        val cardFill = Color.argb(218, 24, 12, 38)

        if (vignetteEnabled) {
            fill.shader = animeLeftFade
            canvas.drawRect(0f, 0f, 536f, CANVAS_H, fill)
            fill.shader = null
        }

        // 白边粉→青动漫能量槽 + 顶端四角星芒 + 菱形刻度
        val prevCap = stroke.strokeCap
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.color = Color.argb(62, 255, 192, 224)
        stroke.strokeWidth = 16f
        canvas.drawArc(arcRect, SPEED_ARC_START_DEG, SPEED_ARC_SWEEP_DEG, false, stroke)

        val sweep = SPEED_ARC_SWEEP_DEG * (speedKmh / MAX_SPEED_KMH).coerceIn(0f, 1f)
        if (sweep > 0.5f) {
            stroke.color = Color.argb(235, 255, 255, 255)
            stroke.strokeWidth = 18f
            canvas.drawArc(arcRect, SPEED_ARC_START_DEG, sweep, false, stroke)
            stroke.shader = animeArcGrad
            stroke.strokeWidth = 12f
            canvas.drawArc(arcRect, SPEED_ARC_START_DEG, sweep, false, stroke)
            stroke.shader = null
        }
        stroke.strokeCap = prevCap

        val tipRad = Math.toRadians((SPEED_ARC_START_DEG + sweep).toDouble())
        drawStar4(canvas, SPEED_ARC_CX + (SPEED_ARC_RADIUS * cos(tipRad)).toFloat(), SPEED_ARC_CY + (SPEED_ARC_RADIUS * sin(tipRad)).toFloat(), 13f, Color.WHITE)
        for (spd in 0..240 step 40) {
            val rad = Math.toRadians((SPEED_ARC_START_DEG + SPEED_ARC_SWEEP_DEG * (spd / MAX_SPEED_KMH)).toDouble())
            drawDiamond(
                canvas,
                SPEED_ARC_CX + ((SPEED_ARC_RADIUS - 18f) * cos(rad)).toFloat(),
                SPEED_ARC_CY + ((SPEED_ARC_RADIUS - 18f) * sin(rad)).toFloat(),
                3.5f, 6.5f,
                if (spd <= 80) pink else cyan,
            )
        }

        // Zone B 渐变下划线 + 左右撞色斜切贴纸
        stroke.shader = animeRailGrad
        stroke.strokeWidth = 3.5f
        canvas.drawLine(ZONE_B_LEFT, ZONE_B_ACCENT_Y, ZONE_B_RIGHT, ZONE_B_ACCENT_Y, stroke)
        stroke.shader = null

        drawSkewSticker(canvas, SHOULDER_LEFT_L, SHOULDER_TOP, 658f, SHOULDER_BOTTOM, 10f, pink, cardFill)
        boldText.textSize = 12f
        boldText.color = 0xFFFF8EC0.toInt()
        canvas.drawText("✦ 油耗", 524f, 139f, boldText)
        boldText.textSize = 19f
        boldText.color = Color.WHITE
        canvas.drawText(fmtDecimal(t.avgFuelL100), 570f, 141f, boldText)
        boldText.textSize = 12f
        boldText.color = cyan
        canvas.drawText("L", 616f, 139f, boldText)

        drawSkewSticker(canvas, SHOULDER_RIGHT_L, SHOULDER_TOP, 1706f, SHOULDER_BOTTOM, 10f, cyan, cardFill)
        boldText.textSize = 14f
        boldText.color = Color.WHITE
        canvas.drawText(fitText(boldText, "★ ${formatRightShoulderLine(t, "  ✦ ")}", 324f), 1372f, 139f, boldText)

        // Zone F 双层贴纸框 + 萌系门盖胶囊
        rect.set(ZONE_F_LEFT - 2f, ZONE_F_TOP - 2f, ZONE_F_RIGHT + 2f, ZONE_F_BOTTOM + 2f)
        stroke.color = pink
        stroke.strokeWidth = 2.4f
        canvas.drawRoundRect(rect, 10f, 10f, stroke)
        rect.set(ZONE_F_LEFT - 5f, ZONE_F_TOP - 5f, ZONE_F_RIGHT - 1f, ZONE_F_BOTTOM - 1f)
        stroke.color = Color.argb(210, 255, 255, 255)
        stroke.strokeWidth = 1.4f
        canvas.drawRoundRect(rect, 10f, 10f, stroke)

        val doorWarn = t.anyDoorOrLidOpen()
        rect.set(172f, ZONE_F_STRIP_TOP, 492f, ZONE_F_STRIP_BOTTOM)
        fill.color = if (doorWarn) Color.argb(230, 165, 20, 62) else cardFill
        canvas.drawRoundRect(rect, 12.5f, 12.5f, fill)
        stroke.color = when {
            doorWarn -> Color.WHITE
            !t.doorsKnown -> 0xFF64748B.toInt()
            else -> cyan
        }
        stroke.strokeWidth = 1.8f
        canvas.drawRoundRect(rect, 12.5f, 12.5f, stroke)
        boldText.textAlign = Paint.Align.CENTER
        boldText.textSize = 13f
        boldText.color = if (!t.doorsKnown && !doorWarn) 0xFFCBD5E1.toInt() else Color.WHITE
        val animeDoorText = when {
            doorWarn -> "⚠ ${t.doorSummaryText()}"
            !t.doorsKnown -> "◇ 门盖检测中 · 油量 ${fmtFuelPct(t.fuelPercent)}"
            else -> "✦ 四门全闭 OK!   ♥ 油量 ${fmtFuelPct(t.fuelPercent)}"
        }
        canvas.drawText(fitText(boldText, animeDoorText, 298f), 332f, 604f, boldText)
        boldText.textAlign = Paint.Align.LEFT

        // 右翼三张撞色双层斜切贴纸卡 [1448..1712]
        // Card 1: Pop Music + Lyric
        drawSkewSticker(canvas, 1448f, 170f, 1706f, 282f, 10f, pink, cardFill)
        rect.set(1468f, 178f, 1546f, 198f)
        fill.color = pink
        canvas.drawRoundRect(rect, 10f, 10f, fill)
        boldText.textAlign = Paint.Align.CENTER
        boldText.textSize = 11f
        boldText.color = Color.WHITE
        canvas.drawText("♪ NOW PLAY", 1507f, 192f, boldText)
        boldText.textAlign = Paint.Align.LEFT
        boldText.textSize = 19f
        boldText.color = Color.WHITE
        canvas.drawText(fitText(boldText, formatMediaHeading(t), 220f), 1468f, 228f, boldText)
        boldText.textSize = 14f
        boldText.color = cyan
        canvas.drawText(fitText(boldText, "✦ " + t.mediaLyric.ifBlank { "等待音乐响起…" }, 220f), 1468f, 256f, boldText)

        // Card 2: Cute Chibi TPMS
        drawSkewSticker(canvas, 1448f, 298f, 1706f, 468f, 10f, cyan, cardFill)
        rect.set(1468f, 308f, 1546f, 328f)
        fill.color = cyan
        canvas.drawRoundRect(rect, 10f, 10f, fill)
        boldText.textAlign = Paint.Align.CENTER
        boldText.textSize = 11f
        boldText.color = 0xFF0F172A.toInt()
        canvas.drawText("★ 胎压检查", 1507f, 322f, boldText)
        val (tpmsStatusLabel, tpmsStatusColor) = animeTpmsStatus(t, pink)
        boldText.textAlign = Paint.Align.RIGHT
        boldText.textSize = 13f
        boldText.color = tpmsStatusColor
        canvas.drawText(tpmsStatusLabel, 1684f, 322f, boldText)
        boldText.textAlign = Paint.Align.LEFT

        rect.set(1556f, 340f, 1602f, 446f)
        fill.color = Color.argb(60, 255, 94, 156)
        canvas.drawRoundRect(rect, 20f, 20f, fill)
        stroke.color = Color.WHITE
        stroke.strokeWidth = 2.2f
        canvas.drawRoundRect(rect, 20f, 20f, stroke)
        rect.set(1564f, 362f, 1594f, 384f)
        fill.color = Color.argb(190, 34, 229, 255)
        canvas.drawRoundRect(rect, 8f, 8f, fill)

        drawAnimeTire(canvas, 1546f, 352f, 1538f, 370f, t.tireFlBar, true, pink)
        drawAnimeTire(canvas, 1604f, 352f, 1620f, 370f, t.tireFrBar, false, pink)
        drawAnimeTire(canvas, 1546f, 410f, 1538f, 428f, t.tireRlBar, true, pink)
        drawAnimeTire(canvas, 1604f, 410f, 1620f, 428f, t.tireRrBar, false, pink)

        // Card 3: Candy Climate
        drawSkewSticker(canvas, 1448f, 484f, 1706f, 600f, 10f, violet, cardFill)
        rect.set(1468f, 494f, 1534f, 514f)
        fill.color = violet
        canvas.drawRoundRect(rect, 10f, 10f, fill)
        boldText.textAlign = Paint.Align.CENTER
        boldText.textSize = 11f
        boldText.color = Color.WHITE
        canvas.drawText("♥ 空调", 1501f, 508f, boldText)
        boldText.textAlign = Paint.Align.RIGHT
        boldText.textSize = 12f
        boldText.color = cyan
        canvas.drawText(if (t.hvacAuto) "AUTO" else if (t.hvacPower) "ON" else "OFF", 1684f, 508f, boldText)
        boldText.textAlign = Paint.Align.LEFT
        boldText.textSize = 28f
        boldText.color = if (t.hvacPower) Color.WHITE else 0xFF94A3B8.toInt()
        canvas.drawText("${fmtTemp(t.driverTempC)} / ${fmtTemp(t.passengerTempC)}", 1468f, 552f, boldText)
        boldText.textSize = 13f
        boldText.color = 0xFFFBCFE8.toInt()
        canvas.drawText(fitText(boldText, "${formatHvacSub(t)} ♥", 220f), 1468f, 582f, boldText)
    }

    private fun drawAnimeTire(
        canvas: Canvas,
        bx: Float,
        by: Float,
        tx: Float,
        ty: Float,
        bar: Float?,
        alignRight: Boolean,
        warnPink: Int,
    ) {
        val col = tireStatusColor(bar, 0xFF4ADE80.toInt(), warnPink)
        rect.set(bx, by, bx + 8f, by + 22f)
        fill.color = col
        canvas.drawRoundRect(rect, 4f, 4f, fill)
        stroke.color = Color.WHITE
        stroke.strokeWidth = 1f
        canvas.drawRoundRect(rect, 4f, 4f, stroke)
        boldText.textAlign = if (alignRight) Paint.Align.RIGHT else Paint.Align.LEFT
        boldText.textSize = 21f
        boldText.color = if (col == 0xFF4ADE80.toInt()) Color.WHITE else warnPink
        canvas.drawText(fmtTire(bar), tx, ty, boldText)
        boldText.textAlign = Paint.Align.LEFT
    }

    // ==================== 4. 运动 · 领克 WTCR 赛道遥测 ====================

    private fun drawTrackWtcr(
        canvas: Canvas,
        t: ClusterTelemetryData,
        speedKmh: Float,
        vignetteEnabled: Boolean,
    ) {
        val orange = 0xFFFF5500.toInt()
        val yellow = 0xFFFACC15.toInt()
        val cyan = 0xFF00B4D8.toInt()
        val green = 0xFF22C55E.toInt()
        val panelFill = Color.argb(212, 10, 11, 16)

        if (vignetteEnabled) {
            fill.shader = trackLeftFade
            canvas.drawRect(0f, 0f, 535f, CANVAS_H, fill)
            fill.shader = null
        }

        // 粗犷双轨竞技弧（领克蓝→黄→红橙）+ 内圈虚线标尺
        stroke.color = Color.argb(34, 255, 255, 255)
        stroke.strokeWidth = 20f
        canvas.drawArc(arcRect, SPEED_ARC_START_DEG, SPEED_ARC_SWEEP_DEG, false, stroke)
        val sweep = SPEED_ARC_SWEEP_DEG * (speedKmh / MAX_SPEED_KMH).coerceIn(0f, 1f)
        if (sweep > 0.5f) {
            stroke.shader = trackArcGrad
            stroke.strokeWidth = 18f
            canvas.drawArc(arcRect, SPEED_ARC_START_DEG, sweep, false, stroke)
            stroke.shader = null
        }
        stroke.color = Color.argb(175, 255, 85, 0)
        stroke.strokeWidth = 2f
        stroke.pathEffect = dash3_9
        canvas.drawArc(innerArcRect, SPEED_ARC_START_DEG, SPEED_ARC_SWEEP_DEG, false, stroke)
        stroke.pathEffect = null

        // F1 换挡 LED 灯珠阵（紧贴 Zone B 下沿 2px 呼吸缝 y=161..167，0 km/h 时不误亮）
        val litLeds = if (speedKmh <= 0.5f) {
            0
        } else {
            ((speedKmh / 180f).coerceIn(0f, 1f) * 18f).toInt().coerceAtLeast(1)
        }
        for (i in 0 until 18) {
            val lx = 690f + i * 35f
            val baseCol = when {
                i < 6 -> green
                i < 12 -> yellow
                else -> 0xFFEF4444.toInt()
            }
            fill.color = if (i < litLeds) baseCol else Color.argb(52, Color.red(baseCol), Color.green(baseCol), Color.blue(baseCol))
            rect.set(lx, 161f, lx + 24f, 167f)
            canvas.drawRoundRect(rect, 2f, 2f, fill)
        }

        // 左肩部 AVG FUEL
        fill.color = Color.argb(224, 12, 13, 18)
        canvas.drawRect(SHOULDER_LEFT_L, SHOULDER_TOP, 662f, SHOULDER_BOTTOM, fill)
        stroke.color = Color.argb(165, 255, 85, 0)
        stroke.strokeWidth = 1.4f
        canvas.drawRect(SHOULDER_LEFT_L, SHOULDER_TOP, 662f, SHOULDER_BOTTOM, stroke)
        fill.color = orange
        canvas.drawRect(SHOULDER_LEFT_L, SHOULDER_TOP, SHOULDER_LEFT_L + 5f, SHOULDER_BOTTOM, fill)
        boldText.textSize = 10f
        boldText.color = 0xFF94A3B8.toInt()
        canvas.drawText("AVG FUEL", 526f, 130f, boldText)
        italicText.textSize = 19f
        italicText.color = Color.WHITE
        canvas.drawText("${fmtDecimal(t.avgFuelL100)} L/100", 526f, 149f, italicText)

        // 右肩部 TRIP | VOLT | PM2.5
        fill.color = Color.argb(224, 12, 13, 18)
        canvas.drawRect(SHOULDER_RIGHT_L, SHOULDER_TOP, SHOULDER_RIGHT_R, SHOULDER_BOTTOM, fill)
        stroke.color = Color.argb(165, 0, 180, 216)
        stroke.strokeWidth = 1.4f
        canvas.drawRect(SHOULDER_RIGHT_L, SHOULDER_TOP, SHOULDER_RIGHT_R, SHOULDER_BOTTOM, stroke)
        fill.color = cyan
        canvas.drawRect(SHOULDER_RIGHT_L, SHOULDER_TOP, SHOULDER_RIGHT_L + 5f, SHOULDER_BOTTOM, fill)
        italicText.textSize = 14f
        italicText.color = Color.WHITE
        canvas.drawText(fitText(italicText, formatRightShoulderLine(t, "  |  "), 328f), 1372f, 140f, italicText)

        // Zone F 赛用方框 + 下方底盘锁定状态条
        stroke.color = orange
        stroke.strokeWidth = 2f
        canvas.drawRect(ZONE_F_LEFT - 3f, ZONE_F_TOP - 3f, ZONE_F_RIGHT + 3f, ZONE_F_BOTTOM + 3f, stroke)
        fill.color = cyan
        canvas.drawRect(ZONE_F_LEFT - 3f, ZONE_F_TOP - 3f, ZONE_F_LEFT + 37f, ZONE_F_TOP + 1f, fill)

        val doorWarn = t.anyDoorOrLidOpen()
        fill.color = if (doorWarn) Color.argb(228, 135, 16, 24) else Color.argb(228, 12, 13, 18)
        canvas.drawRect(ZONE_F_LEFT, ZONE_F_STRIP_TOP, ZONE_F_RIGHT, ZONE_F_STRIP_BOTTOM, fill)
        stroke.color = Color.argb(60, 255, 255, 255)
        stroke.strokeWidth = 1f
        canvas.drawRect(ZONE_F_LEFT, ZONE_F_STRIP_TOP, ZONE_F_RIGHT, ZONE_F_STRIP_BOTTOM, stroke)
        fill.color = when {
            doorWarn -> 0xFFEF4444.toInt()
            !t.doorsKnown -> 0xFF64748B.toInt()
            else -> green
        }
        canvas.drawRect(ZONE_F_LEFT, ZONE_F_STRIP_TOP, ZONE_F_LEFT + 6f, ZONE_F_STRIP_BOTTOM, fill)
        italicText.textSize = 13f
        italicText.color = if (!t.doorsKnown && !doorWarn) 0xFF94A3B8.toInt() else Color.WHITE
        val wtcrDoorText = when {
            doorWarn -> "⚠ ${t.doorSummaryText()}"
            !t.doorsKnown -> "CHASSIS · 门盖检测中"
            else -> "CHASSIS LOCK · 四门全闭"
        }
        canvas.drawText(fitText(italicText, wtcrDoorText, 212f), 184f, 604f, italicText)
        italicText.textAlign = Paint.Align.RIGHT
        italicText.color = yellow
        canvas.drawText("FUEL ${fmtFuelPct(t.fuelPercent)}", 484f, 604f, italicText)
        italicText.textAlign = Paint.Align.LEFT

        // 右翼 F1 赛用大色块四轮胎压矩阵 [1456..1712, 170..386]
        fill.color = panelFill
        canvas.drawRect(PANO_RIGHT_LEFT, PANO_RIGHT_TOP, PANO_RIGHT_RIGHT, 386f, fill)
        stroke.color = Color.argb(48, 255, 255, 255)
        stroke.strokeWidth = 1.2f
        canvas.drawRect(PANO_RIGHT_LEFT, PANO_RIGHT_TOP, PANO_RIGHT_RIGHT, 386f, stroke)
        fill.color = orange
        canvas.drawRect(PANO_RIGHT_LEFT, PANO_RIGHT_TOP, PANO_RIGHT_RIGHT, PANO_RIGHT_TOP + 4f, fill)
        italicText.textSize = 12f
        italicText.color = orange
        canvas.drawText("TYRE PRESSURE // BAR", 1470f, 196f, italicText)
        boldText.textAlign = Paint.Align.RIGHT
        boldText.textSize = 12f
        boldText.color = cyan
        canvas.drawText("WTCR", 1698f, 196f, boldText)
        boldText.textAlign = Paint.Align.LEFT

        drawF1TireTile(canvas, 1470f, 210f, "FL 左前", t.tireFlBar)
        drawF1TireTile(canvas, 1590f, 210f, "FR 右前", t.tireFrBar)
        drawF1TireTile(canvas, 1470f, 296f, "RL 左后", t.tireRlBar)
        drawF1TireTile(canvas, 1590f, 296f, "RR 右后", t.tireRrBar)

        // Pit-Radio Media [396..492]
        fill.color = panelFill
        canvas.drawRect(PANO_RIGHT_LEFT, 396f, PANO_RIGHT_RIGHT, 492f, fill)
        stroke.color = Color.argb(42, 255, 255, 255)
        stroke.strokeWidth = 1.2f
        canvas.drawRect(PANO_RIGHT_LEFT, 396f, PANO_RIGHT_RIGHT, 492f, stroke)
        fill.color = cyan
        canvas.drawRect(PANO_RIGHT_LEFT, 396f, PANO_RIGHT_LEFT + 4f, 492f, fill)
        boldText.textSize = 11f
        boldText.color = cyan
        canvas.drawText("RADIO // MEDIA", 1472f, 418f, boldText)
        boldText.textSize = 19f
        boldText.color = Color.WHITE
        canvas.drawText(fitText(boldText, formatMediaHeading(t), 226f), 1472f, 446f, boldText)
        regularText.textSize = 13f
        regularText.color = 0xFFCBD5E1.toInt()
        canvas.drawText(fitText(regularText, t.mediaLyric.ifBlank { "等待同步歌词…" }, 226f), 1472f, 472f, regularText)

        // Cabin Climate [502..606]
        fill.color = panelFill
        canvas.drawRect(PANO_RIGHT_LEFT, 502f, PANO_RIGHT_RIGHT, PANO_RIGHT_BOTTOM, fill)
        stroke.color = Color.argb(42, 255, 255, 255)
        stroke.strokeWidth = 1.2f
        canvas.drawRect(PANO_RIGHT_LEFT, 502f, PANO_RIGHT_RIGHT, PANO_RIGHT_BOTTOM, stroke)
        fill.color = yellow
        canvas.drawRect(PANO_RIGHT_LEFT, 502f, PANO_RIGHT_LEFT + 4f, PANO_RIGHT_BOTTOM, fill)
        boldText.textSize = 11f
        boldText.color = yellow
        canvas.drawText(if (t.hvacAuto) "CLIMATE // AUTO" else "CLIMATE // HVAC", 1472f, 524f, boldText)
        italicText.textSize = 29f
        italicText.color = if (t.hvacPower) Color.WHITE else 0xFF94A3B8.toInt()
        canvas.drawText("${fmtTemp(t.driverTempC)} / ${fmtTemp(t.passengerTempC)}", 1472f, 564f, italicText)
        boldText.textSize = 13f
        boldText.color = 0xFF94A3B8.toInt()
        canvas.drawText(fitText(boldText, formatHvacSub(t), 226f), 1472f, 590f, boldText)
    }

    private fun drawF1TireTile(canvas: Canvas, x: Float, y: Float, label: String, bar: Float?) {
        val col = tireStatusColor(bar, 0xFF22C55E.toInt(), 0xFFFACC15.toInt())
        rect.set(x, y, x + 108f, y + 74f)
        fill.color = Color.argb(44, Color.red(col), Color.green(col), Color.blue(col))
        canvas.drawRoundRect(rect, 4f, 4f, fill)
        stroke.color = col
        stroke.strokeWidth = 1.8f
        canvas.drawRoundRect(rect, 4f, 4f, stroke)
        boldText.textSize = 11f
        boldText.color = col
        canvas.drawText(label, x + 10f, y + 19f, boldText)
        italicText.textAlign = Paint.Align.CENTER
        italicText.textSize = 33f
        italicText.color = if (col == 0xFF22C55E.toInt()) Color.WHITE else col
        canvas.drawText(fmtTire(bar), x + 54f, y + 58f, italicText)
        italicText.textAlign = Paint.Align.LEFT
    }

    // ==================== 几何与格式化工具 ====================

    private fun chamferRect(
        out: Path,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        tl: Float = 0f,
        tr: Float = 0f,
        br: Float = 0f,
        bl: Float = 0f,
    ) {
        out.reset()
        out.moveTo(l + tl, t)
        out.lineTo(r - tr, t)
        if (tr > 0f) out.lineTo(r, t + tr)
        out.lineTo(r, b - br)
        if (br > 0f) out.lineTo(r - br, b)
        out.lineTo(l + bl, b)
        if (bl > 0f) out.lineTo(l, b - bl)
        out.lineTo(l, t + tl)
        out.close()
    }

    private fun drawSkewSticker(
        canvas: Canvas,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        skew: Float,
        shadowColor: Int,
        fillColor: Int,
    ) {
        // 错位彩色硬投影
        path.reset()
        path.moveTo(l + skew + 6f, t + 6f)
        path.lineTo(r + 6f, t + 6f)
        path.lineTo(r - skew + 6f, b + 6f)
        path.lineTo(l + 6f, b + 6f)
        path.close()
        fill.color = shadowColor
        canvas.drawPath(path, fill)

        // 主体斜切卡片 + 粗白描边
        path.reset()
        path.moveTo(l + skew, t)
        path.lineTo(r, t)
        path.lineTo(r - skew, b)
        path.lineTo(l, b)
        path.close()
        fill.color = fillColor
        canvas.drawPath(path, fill)
        stroke.color = Color.WHITE
        stroke.strokeWidth = 2.3f
        canvas.drawPath(path, stroke)
    }

    private fun drawCornerBrackets(
        canvas: Canvas,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        arm: Float,
        color: Int,
        width: Float,
    ) {
        stroke.color = color
        stroke.strokeWidth = width
        path.reset()
        path.moveTo(l, t + arm); path.lineTo(l, t); path.lineTo(l + arm, t)
        path.moveTo(r - arm, t); path.lineTo(r, t); path.lineTo(r, t + arm)
        path.moveTo(l, b - arm); path.lineTo(l, b); path.lineTo(l + arm, b)
        path.moveTo(r - arm, b); path.lineTo(r, b); path.lineTo(r, b - arm)
        canvas.drawPath(path, stroke)
    }

    private fun drawStar4(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        path.reset()
        path.moveTo(cx, cy - r)
        path.quadTo(cx, cy, cx + r, cy)
        path.quadTo(cx, cy, cx, cy + r)
        path.quadTo(cx, cy, cx - r, cy)
        path.quadTo(cx, cy, cx, cy - r)
        path.close()
        fill.color = color
        canvas.drawPath(path, fill)
    }

    private fun drawDiamond(canvas: Canvas, cx: Float, cy: Float, rx: Float, ry: Float, color: Int) {
        path.reset()
        path.moveTo(cx, cy - ry)
        path.lineTo(cx + rx, cy)
        path.lineTo(cx, cy + ry)
        path.lineTo(cx - rx, cy)
        path.close()
        fill.color = color
        canvas.drawPath(path, fill)
    }

    private fun tireStatusColor(bar: Float?, normalCol: Int, warnCol: Int): Int {
        if (bar == null) return 0xFF64748B.toInt()
        return when {
            bar < 1.95f || bar > 3.0f -> 0xFFEF4444.toInt()
            bar < 2.15f || bar > 2.8f -> warnCol
            else -> normalCol
        }
    }

    private fun fmtTire(bar: Float?): String =
        if (bar == null) "--" else String.format(Locale.US, "%.1f", bar)

    private fun fmtTemp(tempC: Float?): String =
        if (tempC == null) "--°" else String.format(Locale.US, "%.1f°", tempC)

    private fun fmtDecimal(v: Double?): String =
        if (v == null || v.isNaN() || v <= 0.0) "--" else String.format(Locale.US, "%.1f", v)

    private fun fmtTripKm(km: Double?): String =
        if (km == null || km.isNaN() || km < 0.0) "-- km" else String.format(Locale.US, "%.1fkm", km)

    private fun fmtTripMin(min: Int?): String =
        if (min == null || min < 0) "-- min" else "${min}min"

    private fun fmtInt(v: Int?): String =
        if (v == null || v < 0) "--" else v.toString()

    private fun fmtFuelPct(pct: Int?): String =
        if (pct == null || pct !in 0..100) "--%" else "$pct%"

    private fun fmtVolt(v: Float?): String =
        if (v == null || v.isNaN() || v <= 0f) "--V" else String.format(Locale.US, "%.1fV", v)

    private fun animeTpmsStatus(t: ClusterTelemetryData, warnPink: Int): Pair<String, Int> {
        val list = listOfNotNull(t.tireFlBar, t.tireFrBar, t.tireRlBar, t.tireRrBar)
        if (list.isEmpty()) return "检测中" to 0xFF94A3B8.toInt()
        if (list.any { it < 1.95f || it > 3.0f }) return "胎压异常!" to 0xFFEF4444.toInt()
        if (list.any { it < 2.15f || it > 2.8f }) return "注意胎压" to warnPink
        return "元气满满!" to 0xFF4ADE80.toInt()
    }

    /**
     * 820A 实车自适应右肩部信息行：
     * - 820A 无电瓶电压传感器（恒 null），不强制挂 `--V`，优先用实车 100% 可读的「总里程」或「蓄电池电量状态」替代；
     * - PM2.5 仅在 `> 0` 时展示（过滤低配车占位值 0）。
     */
    private fun formatRightShoulderLine(t: ClusterTelemetryData, sep: String): String {
        val parts = ArrayList<String>(3)
        parts.add("行程 ${fmtTripKm(t.tripKm)}")
        if (t.pm25Indoor != null && t.pm25Indoor > 0) {
            parts.add("PM2.5 ${t.pm25Indoor}")
        } else if (t.odometerKm != null && t.odometerKm > 0) {
            parts.add("总里程 ${t.odometerKm}km")
        }
        when {
            t.batteryVoltage != null -> parts.add(fmtVolt(t.batteryVoltage))
            t.batteryEnergyLevel != null -> parts.add(if (t.batteryEnergyLevel > 0) "电瓶 正常" else "电瓶 偏低")
            t.odometerKm != null && t.odometerKm > 0 && parts.none { it.startsWith("总里程") } ->
                parts.add("总里程 ${t.odometerKm}km")
        }
        return parts.joinToString(sep)
    }

    private fun formatMinimalSeg4Sub(t: ClusterTelemetryData): String {
        val parts = ArrayList<String>(2)
        when {
            t.batteryVoltage != null -> parts.add("电瓶 ${fmtVolt(t.batteryVoltage)}")
            t.batteryEnergyLevel != null -> parts.add(if (t.batteryEnergyLevel > 0) "蓄电池正常" else "蓄电池偏低")
            t.odometerKm != null && t.odometerKm > 0 -> parts.add("总里程 ${t.odometerKm}km")
        }
        if (t.pm25Indoor != null && t.pm25Indoor > 0) {
            parts.add("空气${aqiLabel(t.pm25Indoor)}")
        } else if (t.odometerKm != null && t.odometerKm > 0 && parts.none { it.startsWith("总里程") }) {
            parts.add("总里程 ${t.odometerKm}km")
        }
        return if (parts.isEmpty()) "车况正常" else parts.joinToString(" · ")
    }

    private fun aqiLabel(pm25: Int?): String = when {
        pm25 == null || pm25 <= 0 -> "--"
        pm25 <= 35 -> "优"
        pm25 <= 75 -> "良"
        else -> "偏高"
    }

    private fun formatMediaHeading(t: ClusterTelemetryData): String = when {
        t.mediaTitle.isNotBlank() && t.mediaArtist.isNotBlank() -> "${t.mediaTitle} · ${t.mediaArtist}"
        t.mediaTitle.isNotBlank() -> t.mediaTitle
        else -> "暂无播放媒体"
    }

    private fun formatHvacSub(t: ClusterTelemetryData): String {
        val parts = ArrayList<String>(4)
        if (!t.hvacPower) {
            parts.add("空调已关")
        } else {
            if (t.hvacFanLevel > 0) parts.add("风量 ${t.hvacFanLevel}")
            if (t.hvacAc) parts.add("A/C")
        }
        if (t.driverSeatHeat > 0) parts.add("主驾热${t.driverSeatHeat}")
        if (t.passengerSeatHeat > 0) parts.add("副驾热${t.passengerSeatHeat}")
        return if (parts.isEmpty()) "待机" else parts.joinToString(" · ")
    }

    /** 按 Paint 实际像素宽度截断文本，杜绝中英文混排或全角长串越界溢出。 */
    private fun fitText(paint: Paint, text: String, maxWidthPx: Float): String {
        if (text.isEmpty() || maxWidthPx <= 0f) return ""
        if (paint.measureText(text) <= maxWidthPx) return text
        val ellipsis = "…"
        val ellW = paint.measureText(ellipsis)
        val avail = (maxWidthPx - ellW).coerceAtLeast(0f)
        val count = paint.breakText(text, true, avail, null)
        return if (count <= 0) ellipsis else text.substring(0, count) + ellipsis
    }
}
