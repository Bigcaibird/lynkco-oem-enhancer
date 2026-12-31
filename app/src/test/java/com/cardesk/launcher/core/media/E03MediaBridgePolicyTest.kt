package com.cardesk.launcher.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class E03MediaBridgePolicyTest {

    @Test
    fun progressIsNeverPushedWhilePaused() {
        assertFalse(
            MediaBridgePolicy.shouldPushProgress(
                playing = false,
                positionMs = 12_000L,
                lastPushedPositionMs = 10_000L,
                elapsedSinceLastPushMs = 5_000L,
                force = false,
            ),
        )
        assertFalse(
            MediaBridgePolicy.shouldPushProgress(
                playing = false,
                positionMs = 0L,
                lastPushedPositionMs = -1L,
                elapsedSinceLastPushMs = 10_000L,
                force = true,
            ),
        )
    }

    @Test
    fun progressRequiresIntervalAndChangeUnlessForced() {
        // Playing and position unchanged -> skip
        assertFalse(
            MediaBridgePolicy.shouldPushProgress(
                playing = true,
                positionMs = 15_000L,
                lastPushedPositionMs = 15_000L,
                elapsedSinceLastPushMs = 2_000L,
            ),
        )
        // Playing, changed, but under interval -> skip
        assertFalse(
            MediaBridgePolicy.shouldPushProgress(
                playing = true,
                positionMs = 16_000L,
                lastPushedPositionMs = 15_000L,
                elapsedSinceLastPushMs = 500L,
            ),
        )
        // Playing, changed, and >= interval -> push
        assertTrue(
            MediaBridgePolicy.shouldPushProgress(
                playing = true,
                positionMs = 16_000L,
                lastPushedPositionMs = 15_000L,
                elapsedSinceLastPushMs = 1_000L,
            ),
        )
        // Playing + forced (track/state change) -> push immediately
        assertTrue(
            MediaBridgePolicy.shouldPushProgress(
                playing = true,
                positionMs = 0L,
                lastPushedPositionMs = 0L,
                elapsedSinceLastPushMs = 100L,
                force = true,
            ),
        )
    }

    @Test
    fun e03SinglePushArtworkSkipsBluetoothAndLocksFirstArtworkPerSong() {
        // E03 Bluetooth -> empty (aligned with stock XCMedia2 MediaCenterHelper.e())
        assertEquals(
            "",
            MediaBridgePolicy.resolveSinglePushArtwork(
                isE03 = true,
                source = "com.android.bluetooth",
                songKey = "com.android.bluetooth|Song|Artist",
                candidateArtwork = "content://ecarx.launcher3.artwork/cover/bt",
                lockedSongKey = "",
                lockedArtwork = "",
            ),
        )

        // E03 online song: first push uses http:// URI
        val songKey = "com.netease.cloudmusic.iot|武家坡|好感"
        val httpUri = "http://p1.music.126.net/cover.jpg"
        val contentUri = "content://ecarx.launcher3.artwork/cover/netease_wjp"
        assertEquals(
            httpUri,
            MediaBridgePolicy.resolveSinglePushArtwork(
                isE03 = true,
                source = "com.netease.cloudmusic.iot",
                songKey = songKey,
                candidateArtwork = httpUri,
                lockedSongKey = "",
                lockedArtwork = "",
            ),
        )

        // Same song later receives baked content:// URI -> stays locked to first http:// URI
        assertEquals(
            httpUri,
            MediaBridgePolicy.resolveSinglePushArtwork(
                isE03 = true,
                source = "com.netease.cloudmusic.iot",
                songKey = songKey,
                candidateArtwork = contentUri,
                lockedSongKey = songKey,
                lockedArtwork = httpUri,
            ),
        )

        // Next song -> accepts new artwork
        val nextKey = "com.netease.cloudmusic.iot|潮汐|苏也莉"
        assertEquals(
            contentUri,
            MediaBridgePolicy.resolveSinglePushArtwork(
                isE03 = true,
                source = "com.netease.cloudmusic.iot",
                songKey = nextKey,
                candidateArtwork = contentUri,
                lockedSongKey = songKey,
                lockedArtwork = httpUri,
            ),
        )

        // 820A preserves normal artwork updates including Bluetooth
        assertEquals(
            contentUri,
            MediaBridgePolicy.resolveSinglePushArtwork(
                isE03 = false,
                source = "com.android.bluetooth",
                songKey = songKey,
                candidateArtwork = contentUri,
                lockedSongKey = songKey,
                lockedArtwork = httpUri,
            ),
        )
    }

    @Test
    fun playbackStateDedupGuardsAgainstOemIsEqualBug() {
        assertFalse(MediaBridgePolicy.shouldPushPlaybackState("sigA", "sigA", force = false))
        assertTrue(MediaBridgePolicy.shouldPushPlaybackState("sigB", "sigA", force = false))
        assertTrue(MediaBridgePolicy.shouldPushPlaybackState("sigA", "sigA", force = true))
    }

    @Test
    fun systemMediaKeyListenerEnabledOnlyOnE03() {
        assertTrue(OfficialMediaBridge.supportsSystemMediaKeyListenerForTarget("e03"))
        assertFalse(OfficialMediaBridge.supportsSystemMediaKeyListenerForTarget("820a"))
    }
}
