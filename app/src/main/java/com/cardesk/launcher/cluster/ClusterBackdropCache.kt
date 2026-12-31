package com.cardesk.launcher.cluster

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.cos
import kotlin.math.sin

/**
 * Single-active-slot offscreen 1920x720 RGB_565 backdrop cache (~2.7 MB RAM total).
 *
 * Loads WebP backdrops from `assets/cluster_themes/` so OEM patched APKs never collide
 * with host `resources.arsc` drawable IDs.
 */
class ClusterBackdropCache(private val context: Context) {

    private var cachedTheme: ClusterTheme? = null
    private var cachedBitmap: Bitmap? = null

    fun get(theme: ClusterTheme): Bitmap {
        val existing = cachedBitmap
        if (cachedTheme == theme && existing != null && !existing.isRecycled) {
            return existing
        }
        release()
        val bmp = when (theme) {
            ClusterTheme.SCIFI_CYBER,
            ClusterTheme.CYBER_MECHA -> buildCyberBackdrop()
            ClusterTheme.PURE_MINIMAL,
            ClusterTheme.NORDIC_ZEN -> buildNordicBackdrop()
            ClusterTheme.ANIME_POP,
            ClusterTheme.LIQUID_NEBULA -> buildNebulaBackdrop()
            ClusterTheme.TRACK_WTCR,
            ClusterTheme.WTCR_RACING -> decodeAssetWebp("cluster_themes/bg_cluster_wtcr.webp")
            ClusterTheme.SYNTHWAVE_VINYL -> decodeAssetWebp("cluster_themes/bg_cluster_synthwave.webp")
            ClusterTheme.EVA_MECHA -> decodeAssetWebp("cluster_themes/bg_cluster_eva_mecha.webp")
            ClusterTheme.ORIENTAL_INK -> decodeAssetWebp("cluster_themes/bg_cluster_oriental_ink.webp")
            ClusterTheme.GT_TWIN_DIAL -> decodeAssetWebp("cluster_themes/bg_cluster_gt_carbon.webp")
            ClusterTheme.FIGHTER_HUD -> buildFighterBackdrop()
        }
        cachedTheme = theme
        cachedBitmap = bmp
        return bmp
    }

    fun release() {
        cachedBitmap?.let {
            if (!it.isRecycled) it.recycle()
        }
        cachedBitmap = null
        cachedTheme = null
    }

    private fun decodeAssetWebp(assetPath: String): Bitmap {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
            inScaled = false
        }
        return runCatching {
            context.assets.open(assetPath).use { input ->
                BitmapFactory.decodeStream(input, null, opts)
            }
        }.getOrNull() ?: buildNebulaBackdrop()
    }

    private fun createCanvasBitmap(): Pair<Bitmap, Canvas> {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.RGB_565)
        return bmp to Canvas(bmp)
    }

    private fun buildFighterBackdrop(): Bitmap {
        val (bmp, c) = createCanvasBitmap()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        p.shader = LinearGradient(
            0f, 0f, 0f, H.toFloat(),
            intArrayOf(Color.rgb(6, 22, 16), Color.rgb(10, 34, 24), Color.rgb(5, 16, 12)),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)

        p.shader = RadialGradient(
            350f, 340f, 380f,
            intArrayOf(Color.argb(95, 34, 197, 94), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP,
        )
        c.drawCircle(350f, 340f, 380f, p)
        p.shader = RadialGradient(
            1560f, 360f, 400f,
            intArrayOf(Color.argb(115, 34, 197, 94), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP,
        )
        c.drawCircle(1560f, 360f, 400f, p)
        p.shader = null

        p.style = Paint.Style.STROKE
        p.color = Color.argb(52, 74, 222, 128)
        p.strokeWidth = 2f
        var r = 130f
        while (r <= 960f) {
            c.drawCircle(960f, 380f, r, p)
            r += 95f
        }
        p.color = Color.argb(28, 74, 222, 128)
        p.strokeWidth = 1.4f
        for (deg in 0 until 360 step 30) {
            val rad = Math.toRadians(deg.toDouble())
            c.drawLine(960f, 380f, 960f + (cos(rad) * 980f).toFloat(), 380f + (sin(rad) * 980f).toFloat(), p)
        }
        var y = 110f
        while (y < 620f) {
            c.drawLine(0f, y, W.toFloat(), y, p)
            y += 18f
        }

        drawOemReadabilityScrim(c, 0.38f, 0.30f)
        return bmp
    }

    private fun buildCyberBackdrop(): Bitmap {
        val (bmp, c) = createCanvasBitmap()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        p.shader = LinearGradient(
            0f, 0f, 0f, H.toFloat(),
            intArrayOf(
                Color.rgb(12, 8, 30),
                Color.rgb(34, 14, 62),
                Color.rgb(58, 16, 86),
                Color.rgb(14, 10, 36),
            ),
            floatArrayOf(0f, 0.40f, 0.54f, 1f),
            Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)

        p.shader = RadialGradient(
            360f, 320f, 420f,
            intArrayOf(Color.argb(115, 0, 225, 255), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP,
        )
        c.drawCircle(360f, 320f, 420f, p)
        p.shader = RadialGradient(
            1540f, 350f, 460f,
            intArrayOf(Color.argb(135, 244, 63, 148), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP,
        )
        c.drawCircle(1540f, 350f, 460f, p)
        p.shader = null

        val horizonY = 380f
        p.style = Paint.Style.STROKE
        p.color = Color.argb(175, 244, 63, 148)
        p.strokeWidth = 2.6f
        c.drawLine(0f, horizonY, W.toFloat(), horizonY, p)

        for (i in 1..12) {
            val t = (i / 12f) * (i / 12f)
            val gy = horizonY + t * (H - horizonY)
            p.color = Color.argb(65 + (t * 110).toInt(), 0, 240, 255)
            p.strokeWidth = 1.2f + t * 1.4f
            c.drawLine(0f, gy, W.toFloat(), gy, p)
        }
        for (k in -14..14) {
            val topX = 960f + k * 72f
            val botX = 960f + k * 255f
            p.color = if (k % 2 == 0) Color.argb(115, 0, 240, 255) else Color.argb(110, 244, 63, 148)
            p.strokeWidth = 1.6f
            c.drawLine(topX, horizonY, botX, H.toFloat(), p)
        }
        p.color = Color.argb(65, 0, 240, 255)
        p.strokeWidth = 2f
        c.drawLine(80f, 185f, 260f, 185f, p)
        c.drawLine(260f, 185f, 310f, 235f, p)
        p.color = Color.argb(65, 244, 63, 148)
        c.drawLine(1620f, 190f, 1820f, 190f, p)
        c.drawLine(1570f, 240f, 1620f, 190f, p)

        drawOemReadabilityScrim(c, 0.42f, 0.34f)
        return bmp
    }

    private fun buildNordicBackdrop(): Bitmap {
        val (bmp, c) = createCanvasBitmap()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        p.shader = LinearGradient(
            0f, 0f, W.toFloat(), H.toFloat(),
            intArrayOf(Color.rgb(8, 22, 46), Color.rgb(12, 36, 68), Color.rgb(7, 18, 38)),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)

        p.shader = RadialGradient(
            420f, 210f, 520f,
            intArrayOf(Color.argb(115, 56, 189, 248), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP,
        )
        c.drawCircle(420f, 210f, 520f, p)
        p.shader = RadialGradient(
            1420f, 240f, 560f,
            intArrayOf(Color.argb(110, 45, 212, 191), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP,
        )
        c.drawCircle(1420f, 240f, 560f, p)
        p.shader = RadialGradient(
            980f, 560f, 520f,
            intArrayOf(Color.argb(80, 99, 102, 241), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP,
        )
        c.drawCircle(980f, 560f, 520f, p)
        p.shader = null

        drawStarlight(c, count = 110, seedInit = 1337)
        drawOemReadabilityScrim(c, 0.34f, 0.26f)
        return bmp
    }

    private fun buildNebulaBackdrop(): Bitmap {
        val (bmp, c) = createCanvasBitmap()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        p.shader = LinearGradient(
            0f, 0f, 0f, H.toFloat(),
            intArrayOf(Color.rgb(11, 20, 56), Color.rgb(18, 16, 54), Color.rgb(14, 10, 38)),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)

        val clouds = arrayOf(
            floatArrayOf(680f, 180f, 560f),
            floatArrayOf(1340f, 380f, 560f),
            floatArrayOf(920f, 440f, 460f),
            floatArrayOf(1540f, 170f, 440f),
            floatArrayOf(280f, 380f, 400f),
        )
        val cloudColors = intArrayOf(
            Color.argb(135, 38, 165, 255),
            Color.argb(145, 168, 72, 255),
            Color.argb(115, 34, 224, 248),
            Color.argb(105, 236, 72, 185),
            Color.argb(95, 28, 118, 220),
        )
        for (i in clouds.indices) {
            val (cx, cy, cr) = clouds[i]
            p.shader = RadialGradient(cx, cy, cr, intArrayOf(cloudColors[i], Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, cr, p)
        }
        p.shader = null

        val ribbonSpecs = arrayOf(
            Triple(-55f, Color.rgb(56, 212, 255), 54f),
            Triple(10f, Color.rgb(192, 102, 255), 48f),
            Triple(65f, Color.rgb(244, 114, 206), 36f),
            Triple(-20f, Color.rgb(200, 244, 255), 22f),
        )
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        val path = Path()
        for ((offset, rgb, baseW) in ribbonSpecs) {
            path.reset()
            var first = true
            var x = -40f
            while (x <= W + 60f) {
                val y = 350f + offset +
                    sin(x * 0.0034 + offset * 0.015).toFloat() * 140f +
                    cos(x * 0.0019).toFloat() * 60f
                if (first) {
                    path.moveTo(x, y)
                    first = false
                } else {
                    path.lineTo(x, y)
                }
                x += 32f
            }
            p.color = Color.argb(36, Color.red(rgb), Color.green(rgb), Color.blue(rgb))
            p.strokeWidth = baseW * 2.2f
            c.drawPath(path, p)
            p.color = Color.argb(72, Color.red(rgb), Color.green(rgb), Color.blue(rgb))
            p.strokeWidth = baseW * 1.1f
            c.drawPath(path, p)
            p.color = Color.argb(135, Color.red(rgb), Color.green(rgb), Color.blue(rgb))
            p.strokeWidth = baseW * 0.42f
            c.drawPath(path, p)
        }

        drawStarlight(c, count = 175, seedInit = 42)
        drawOemReadabilityScrim(c, 0.36f, 0.28f)
        return bmp
    }

    private fun drawStarlight(c: Canvas, count: Int, seedInit: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        var seed = seedInit
        for (i in 0 until count) {
            seed = (seed * 1103515245 + 12345) and 0x7FFFFFFF
            val sx = (seed % W).toFloat()
            seed = (seed * 1103515245 + 12345) and 0x7FFFFFFF
            val sy = (seed % H).toFloat()
            seed = (seed * 1103515245 + 12345) and 0x7FFFFFFF
            val sr = if (seed % 5 == 0) 2.2f else 1.2f
            val sa = 95 + (seed % 145)
            p.color = Color.argb(sa, 225, 242, 255)
            c.drawCircle(sx, sy, sr, p)
        }
    }

    private fun drawOemReadabilityScrim(c: Canvas, leftAlpha: Float, rightAlpha: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(
            0f, 0f, 520f, 0f,
            intArrayOf(Color.argb((255 * leftAlpha).toInt(), 5, 8, 15), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, 520f, H.toFloat(), p)

        p.shader = LinearGradient(
            W.toFloat(), 0f, 1700f, 0f,
            intArrayOf(Color.argb((255 * rightAlpha).toInt(), 5, 8, 15), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP,
        )
        c.drawRect(1700f, 0f, W.toFloat(), H.toFloat(), p)

        p.shader = LinearGradient(
            0f, 96f, 0f, 168f,
            intArrayOf(Color.TRANSPARENT, Color.argb(105, 5, 8, 15), Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(650f, 96f, 1360f, 168f, p)
    }

    companion object {
        private const val W = 1920
        private const val H = 720
    }
}
