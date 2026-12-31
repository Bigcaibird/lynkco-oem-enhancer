package com.cardesk.launcher.core.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricTimelineHealthTest {

    @Test
    fun rejectsCorruptedLiunianTailCrushedKrc() {
        // 实测捕获的酷狗损坏 KRC 样本（王菲《流年》hash=98df7b21...）：
        // 第 0 行独占 0..266976ms，剩余 23 行挤在最后 1.8 秒（每行 64~104ms）。
        val times = listOf(
            0L, 266976L, 267040L, 267128L, 267192L, 267264L, 267328L, 267416L,
            267480L, 267584L, 267672L, 267776L, 267840L, 267912L, 267976L, 268064L,
            268128L, 268232L, 268320L, 268424L, 268488L, 268592L, 268680L, 268784L,
        )
        val tl = LyricTimeline(times.mapIndexed { i, ms -> LyricLine(ms, "第${i}句") })
        assertFalse(tl.isHealthy())
    }

    @Test
    fun acceptsHealthyLiunianTimeline() {
        val times = listOf(
            26786L, 35319L, 42286L, 46401L, 50904L, 61074L, 69558L, 76575L,
            80603L, 85246L, 94697L, 99068L, 102774L, 111969L, 116236L, 119947L,
            146776L, 155257L, 162325L, 166334L, 170904L, 180502L, 184776L, 188489L,
            197652L, 201915L, 205650L, 214797L, 219066L, 222730L, 231932L, 236198L, 239957L,
        )
        val tl = LyricTimeline(times.mapIndexed { i, ms -> LyricLine(ms, "第${i}句") })
        assertTrue(tl.isHealthy())
    }

    @Test
    fun acceptsBilingualSharedTimestamps() {
        val lines = ArrayList<LyricLine>()
        for (i in 0 until 12) {
            val t = 15_000L + i * 5_000L
            lines.add(LyricLine(t, "Original line $i"))
            lines.add(LyricLine(t, "中文翻译 $i"))
        }
        assertTrue(LyricTimeline(lines).isHealthy())
    }

    @Test
    fun acceptsSongWithLongInstrumentalSolo() {
        val times = (0 until 12).map { 10_000L + it * 4_500L } +
            (0 until 12).map { 165_000L + it * 4_500L }
        val tl = LyricTimeline(times.mapIndexed { i, ms -> LyricLine(ms, "句$i") })
        assertTrue(tl.isHealthy())
    }

    @Test
    fun rejectsGenuineAllZeroUnsyncedLyrics() {
        val tl = LyricTimeline((0 until 20).map { i -> LyricLine(0L, "未同步行$i") })
        assertFalse(tl.isHealthy())
    }

    @Test
    fun rejectsTwoTimestampTailCollapsedLyrics() {
        val lines = mutableListOf(LyricLine(0L, "爱上一个天使的缺点"))
        for (i in 1..23) lines.add(LyricLine(266_976L, "挤尾行$i"))
        assertFalse(LyricTimeline(lines).isHealthy())
    }

    @Test
    fun rejectsHeaderPlusCollapsedBodyLyrics() {
        val lines = mutableListOf(
            LyricLine(0L, "作词：林夕"),
            LyricLine(1_000L, "作曲：陈晓娟"),
            LyricLine(2_000L, "编曲：刘志远"),
        )
        for (i in 0 until 20) lines.add(LyricLine(2_000L, "坍缩正文$i"))
        assertFalse(LyricTimeline(lines).isHealthy())
    }

    @Test
    fun rejectsShortSpanCrushedDistinctTimestamps() {
        val tl = LyricTimeline((0 until 10).map { i -> LyricLine(i * 100L, "压缩行$i") })
        assertFalse(tl.isHealthy())
    }

    @Test
    fun acceptsShortFewLineAndBilingualSnippets() {
        assertTrue(LyricTimeline(listOf(LyricLine(0L, "纯音乐，请欣赏"))).isHealthy())
        val shortBilingual = listOf(10_000L, 15_000L, 20_000L, 25_000L).flatMap { t ->
            listOf(LyricLine(t, "Line $t"), LyricLine(t, "译文 $t"))
        }
        assertTrue(LyricTimeline(shortBilingual).isHealthy())
    }
}
