package com.cardesk.launcher.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaKeyColdStartTest {

    @Test
    fun coldStartPolicyAllowsPlayAndPlayPauseOnly() {
        assertTrue(MediaKeyPolicy.allowsColdStart(MediaKeyPolicy.KEYCODE_MEDIA_PLAY_PAUSE))
        assertTrue(MediaKeyPolicy.allowsColdStart(MediaKeyPolicy.KEYCODE_MEDIA_PLAY))
        assertFalse(MediaKeyPolicy.allowsColdStart(MediaKeyPolicy.KEYCODE_MEDIA_PAUSE))
        assertFalse(MediaKeyPolicy.allowsColdStart(87)) // NEXT
        assertFalse(MediaKeyPolicy.allowsColdStart(88)) // PREVIOUS

        assertTrue(MediaKeyPolicy.allowsColdStartAction(MediaButtonTransport.ACTION_TOGGLE_PLAY))
        assertTrue(MediaKeyPolicy.allowsColdStartAction(MediaButtonTransport.ACTION_PLAY))
        assertFalse(MediaKeyPolicy.allowsColdStartAction(MediaButtonTransport.ACTION_PAUSE))
        assertFalse(MediaKeyPolicy.allowsColdStartAction("stop"))
        assertFalse(MediaKeyPolicy.allowsColdStartAction(MediaButtonTransport.ACTION_NEXT))
        assertFalse(MediaKeyPolicy.allowsColdStartAction(MediaButtonTransport.ACTION_PREVIOUS))
    }

    @Test
    fun routeHandlesColdPlayWhenForegroundAndTargetAvailable() {
        val playPauseDown = MediaKeyRoute.decide(
            MediaKeyRoute.Input(
                keyCode = MediaKeyPolicy.KEYCODE_MEDIA_PLAY_PAUSE,
                action = MediaKeyRoute.KeyAction.DOWN,
                path = MediaKeyRoute.Path.BROADCAST,
                foreground = true,
                canDispatch = true,
                downTimeMs = 1_000L,
                nowMs = 1_005L,
            ),
        )
        assertEquals(MediaKeyRoute.Decision.HANDLE, playPauseDown.decision)

        // Paired UP must be consumed so system does not double-fire
        val playPauseUp = MediaKeyRoute.decide(
            MediaKeyRoute.Input(
                keyCode = MediaKeyPolicy.KEYCODE_MEDIA_PLAY_PAUSE,
                action = MediaKeyRoute.KeyAction.UP,
                path = MediaKeyRoute.Path.BROADCAST,
                foreground = true,
                canDispatch = true,
                lastHandledKeyCode = MediaKeyPolicy.KEYCODE_MEDIA_PLAY_PAUSE,
                downTimeMs = 1_000L,
                lastHandledDownTimeMs = 1_000L,
                lastHandledAtMs = 1_005L,
                nowMs = 1_040L,
            ),
        )
        assertEquals(MediaKeyRoute.Decision.CONSUME, playPauseUp.decision)

        // Cold PAUSE has canDispatch=false -> CONSUME (no launch)
        val coldPause = MediaKeyRoute.decide(
            MediaKeyRoute.Input(
                keyCode = MediaKeyPolicy.KEYCODE_MEDIA_PAUSE,
                action = MediaKeyRoute.KeyAction.DOWN,
                path = MediaKeyRoute.Path.BROADCAST,
                foreground = true,
                canDispatch = false,
                downTimeMs = 2_000L,
                nowMs = 2_005L,
            ),
        )
        assertEquals(MediaKeyRoute.Decision.CONSUME, coldPause.decision)

        // Background launcher must PASS so foreground apps handle their own keys
        val backgroundPlay = MediaKeyRoute.decide(
            MediaKeyRoute.Input(
                keyCode = MediaKeyPolicy.KEYCODE_MEDIA_PLAY_PAUSE,
                action = MediaKeyRoute.KeyAction.DOWN,
                path = MediaKeyRoute.Path.BROADCAST,
                foreground = false,
                canDispatch = true,
                downTimeMs = 3_000L,
                nowMs = 3_005L,
            ),
        )
        assertEquals(MediaKeyRoute.Decision.PASS, backgroundPlay.decision)
    }

    @Test
    fun playTargetTakesOverAllThirdPartyPlayersAndSkipsCarAudio() {
        val thirdParty = listOf(
            SonoraMediaSource.PACKAGE,
            QqBroadcast.PACKAGE,
            "com.netease.cloudmusic.iot",
            "com.luna.music",
            JimuMediaSource.PACKAGE,
        )
        for (pkg in thirdParty) {
            assertEquals(
                "Expected SELECTED_SOURCE for $pkg",
                PlayTarget.NoSessionAction.SELECTED_SOURCE,
                PlayTarget.noSessionAction(pkg),
            )
        }
        assertEquals(
            PlayTarget.NoSessionAction.FALLBACK,
            PlayTarget.noSessionAction("com.tencent.wecarflow"),
        )
        assertEquals(
            PlayTarget.NoSessionAction.FALLBACK,
            PlayTarget.noSessionAction(""),
        )

        val resolved = PlayTarget.resolve(
            currentSourcePkg = "",
            defaultSourcePkg = "",
            rememberedPkg = "",
            defaultPackages = MediaSources.DEFAULT_MUSIC_PACKAGES.filterNot { PlayTarget.isCarAudioPkg(it) },
            isInstalled = { it == SonoraMediaSource.PACKAGE },
        )
        assertEquals(SonoraMediaSource.PACKAGE, resolved)
    }
}
