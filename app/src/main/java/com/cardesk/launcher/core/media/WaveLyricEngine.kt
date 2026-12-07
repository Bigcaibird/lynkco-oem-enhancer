package com.cardesk.launcher.core.media

import java.util.Random
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sin

/**
 * 逐字弹跳 / 波浪艺术歌词的纯 Kotlin 物理与排布引擎。
 *
 * 在借鉴 `FoliaLyricView` 视觉语言的基础上修复了其 5 项体验缺陷：
 * 1. **欠阻尼弹性弹簧**：`SPRING = 260 / DAMP = 13.5`（原版 `200 / 26` 接近过阻尼、峰值仅 ~4px），
 *    每字可真实上跃 ~25px 并带 `~1.25×` 弹性过冲回弹；
 * 2. **逐字独立弹簧池（[GlyphSpringPool]）**：每个字符拥有独立 `scale` / `lift` 弹簧状态，
 *    唱到下一字时前字自然完成余震回落，形成连贯的多米诺波浪接力，不再瞬移硬切；
 * 3. **动态呼吸波浪**：在每句确定性双正弦曲线基础上叠加随播放时间缓慢流动的正弦涟漪；
 * 4. **中英文智能字距（[spacingAfter]）**：中文保持 `0.28em` 艺术间距，拉丁字母间收紧至 `0.06em`、
 *    空格两侧 `0.18em`，避免英文歌词被过度拉散而被迫缩成小字；
 * 5. **全链路零逐帧分配**：全部数组复用，60fps 渲染零 GC 抖动。
 */
object WaveLyricEngine {

    const val SPRING = 260f
    const val DAMP = 13.5f
    const val REST_SCALE = 1.0f
    const val KICK_SCALE = 0.55f
    const val KICK_SCALE_V = 10.5f
    const val KICK_LIFT_FACTOR = -7.2f
    const val MAX_TILT_DEG = 12.0f
    const val LETTER_SPACING_CJK_EM = 0.28f
    const val LETTER_SPACING_LATIN_EM = 0.06f
    const val LETTER_SPACING_SPACE_EM = 0.18f
    const val GLOW_RADIUS_EM = 0.95f
    const val RIPPLE_AMP_EM = 0.085f
    const val RIPPLE_SPEED_RAD = 2.4f

    /** 按 Unicode 码点拆分字符（正确处理中文、英文、Emoji）。 */
    fun splitGlyphs(line: String): List<String> {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return emptyList()
        val out = ArrayList<String>(trimmed.length)
        var i = 0
        while (i < trimmed.length) {
            val cp = trimmed.codePointAt(i)
            out.add(String(Character.toChars(cp)))
            i += Character.charCount(cp)
        }
        return out
    }

    /** 中英文智能字距：避免 `0.42em` 统一字距把英文单词拉散缩成小字。 */
    fun spacingAfter(currentGlyph: String, nextGlyph: String?, fontSize: Float): Float {
        if (nextGlyph == null) return 0f
        if (currentGlyph == " " || nextGlyph == " ") return fontSize * LETTER_SPACING_SPACE_EM
        val c1 = currentGlyph[0]
        val c2 = nextGlyph[0]
        val latinPair = c1.code < 0x0250 && c2.code < 0x0250
        return fontSize * if (latinPair) LETTER_SPACING_LATIN_EM else LETTER_SPACING_CJK_EM
    }

    /** 根据当前句擦除进度 `0..1` 计算已浮现字符数（`1..total`）。 */
    fun activeGlyphCount(total: Int, progress: Float): Int {
        if (total <= 0) return 0
        val p = progress.coerceIn(0f, 1f)
        if (p >= 0.995f) return total
        return (p * total).toInt().coerceIn(0, total - 1) + 1
    }

    /** 为整句生成确定性的双正弦 + 微倾角基础波浪偏移（单位：fontSize 倍数）。 */
    fun computeWaveEm(count: Int, seed: Long): FloatArray {
        if (count <= 0) return FloatArray(0)
        val rng = Random(seed)
        val amp1 = 0.14f + rng.nextFloat() * 0.10f
        val amp2 = 0.05f + rng.nextFloat() * 0.06f
        val phase1 = rng.nextFloat() * TWO_PI
        val phase2 = rng.nextFloat() * TWO_PI
        val freq1 = 0.55f + rng.nextFloat() * 0.55f
        val freq2 = 1.15f + rng.nextFloat() * 0.70f
        val tilt = (rng.nextFloat() - 0.5f) * 0.18f
        val out = FloatArray(count)
        for (i in 0 until count) {
            val t = if (count <= 1) 0.5f else i.toFloat() / (count - 1).toFloat()
            val s1 = sin((t * freq1 * TWO_PI + phase1).toDouble()).toFloat() * amp1
            val s2 = sin((t * freq2 * TWO_PI + phase2).toDouble()).toFloat() * amp2
            val linear = (t - 0.5f) * tilt * 2.0f
            out[i] = s1 + s2 + linear
        }
        return out
    }

    /** 在基础波浪上叠加随播放时间缓慢流动的呼吸涟漪（单位：fontSize 倍数）。 */
    fun liveWaveEm(baseWaveEm: FloatArray, index: Int, timeSec: Float): Float {
        if (index !in baseWaveEm.indices) return 0f
        val count = baseWaveEm.size
        val t = if (count <= 1) 0.5f else index.toFloat() / (count - 1).toFloat()
        val ripple = sin((t * TWO_PI * 1.15f - timeSec * RIPPLE_SPEED_RAD).toDouble()).toFloat() * RIPPLE_AMP_EM
        return baseWaveEm[index] + ripple
    }

    /** 计算第 `index` 个字在动态波浪曲线上的局部切线倾角（度，限制在 `±12°`）。 */
    fun tangentAngleDeg(
        waveEm: FloatArray,
        index: Int,
        fontSize: Float,
        glyphWidth: Float,
        spacing: Float,
        timeSec: Float = 0f,
    ): Float {
        if (waveEm.size <= 1 || index !in waveEm.indices) return 0f
        val prevIdx = if (index == 0) 0 else index - 1
        val nextIdx = if (index == waveEm.size - 1) index else index + 1
        val prev = liveWaveEm(waveEm, prevIdx, timeSec)
        val next = liveWaveEm(waveEm, nextIdx, timeSec)
        val dy = (next - prev) * fontSize
        val dx = maxOf(fontSize * 0.45f, glyphWidth + spacing).coerceAtLeast(1f)
        val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        return deg.coerceIn(-MAX_TILT_DEG, MAX_TILT_DEG)
    }

    /**
     * 逐字独立二阶弹簧池：每个字符独立完成弹出、过冲与回落，
     * 避免原版单弹簧导致前一个字被瞬间硬切归位。
     */
    class GlyphSpringPool {
        private var count = 0
        private var scale = FloatArray(0)
        private var scaleV = FloatArray(0)
        private var lift = FloatArray(0)
        private var liftV = FloatArray(0)
        private var kicked = BooleanArray(0)
        private var lastStepMs: Long = 0L

        fun reset(glyphCount: Int) {
            count = glyphCount.coerceAtLeast(0)
            scale = FloatArray(count) { REST_SCALE }
            scaleV = FloatArray(count)
            lift = FloatArray(count)
            liftV = FloatArray(count)
            kicked = BooleanArray(count)
            lastStepMs = 0L
        }

        /** 触发下标 `0..upToIndex` 内尚未弹跳过的字符（跳过纯空格）。 */
        fun kickUpTo(upToIndex: Int, glyphs: List<String>, fontSize: Float) {
            if (count <= 0) return
            val end = upToIndex.coerceAtMost(count - 1)
            for (i in 0..end) {
                if (!kicked[i]) {
                    kicked[i] = true
                    if (glyphs.getOrNull(i)?.isBlank() == true) continue
                    scale[i] = KICK_SCALE
                    scaleV[i] = KICK_SCALE_V
                    lift[i] = 0f
                    liftV[i] = fontSize * KICK_LIFT_FACTOR
                }
            }
        }

        fun scaleAt(index: Int): Float = if (index in 0 until count) scale[index] else REST_SCALE

        fun liftAt(index: Int): Float = if (index in 0 until count) lift[index] else 0f

        fun isSpringing(): Boolean {
            for (i in 0 until count) {
                if (
                    abs(scale[i] - REST_SCALE) > 0.015f ||
                    abs(scaleV[i]) > 0.12f ||
                    abs(lift[i]) > 0.5f ||
                    abs(liftV[i]) > 6.0f
                ) {
                    return true
                }
            }
            return false
        }

        fun step(nowMs: Long) {
            if (count <= 0) return
            val dt = if (lastStepMs == 0L) {
                0.016f
            } else {
                ((nowMs - lastStepMs).coerceAtLeast(1L) / 1000f).coerceAtMost(0.032f)
            }
            lastStepMs = nowMs

            for (i in 0 until count) {
                if (!kicked[i]) continue
                val sAcc = (REST_SCALE - scale[i]) * SPRING - scaleV[i] * DAMP
                scaleV[i] += sAcc * dt
                scale[i] += scaleV[i] * dt
                if (scale[i] < 0.2f) {
                    scale[i] = 0.2f
                    scaleV[i] = 0f
                }

                val lAcc = (0f - lift[i]) * SPRING - liftV[i] * DAMP
                liftV[i] += lAcc * dt
                lift[i] += liftV[i] * dt

                if (abs(scale[i] - REST_SCALE) < 0.01f && abs(scaleV[i]) < 0.08f) {
                    scale[i] = REST_SCALE
                    scaleV[i] = 0f
                }
                if (abs(lift[i]) < 0.4f && abs(liftV[i]) < 5.0f) {
                    lift[i] = 0f
                    liftV[i] = 0f
                }
            }
        }
    }

    private const val TWO_PI = 6.2831855f
}
