package com.cardesk.launcher.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SonoraMediaAdaptationTest {

    @Test
    fun mediaSourcesRecognizeSonora() {
        val source = MediaSources.byId("sonora")
        assertNotNull(source)
        assertEquals("Sonora", source!!.label)
        assertEquals(SonoraMediaSource.BRAND_COLOR, source.brandColor)
        assertEquals(SonoraMediaSource.PACKAGE, MediaSources.PRIMARY_PACKAGES["sonora"])
        assertTrue(MediaSources.DEFAULT_MUSIC_PACKAGES.contains(SonoraMediaSource.PACKAGE))

        assertEquals("Sonora", MediaSources.labelForPackage(SonoraMediaSource.PACKAGE))
        assertEquals("sonora", MediaSources.idForPackage(SonoraMediaSource.PACKAGE))
        assertEquals(listOf(SonoraMediaSource.PACKAGE), MediaSources.packageCandidates("Sonora"))
        assertEquals(listOf(SonoraMediaSource.PACKAGE), MediaSources.iconPackageCandidates("sonora"))
        assertEquals(MediaSourceIconKind.APP, MediaSources.iconKind("sonora"))
    }

    @Test
    fun mediaBridgePolicyAllowsSonora() {
        assertTrue(MediaBridgePolicy.isEligible(SonoraMediaSource.PACKAGE))
        assertTrue(MediaBridgePolicy.isBridgeable(SonoraMediaSource.PACKAGE))
        assertFalse(MediaBridgePolicy.isSelfBridged(SonoraMediaSource.PACKAGE))
        assertFalse(MediaBridgePolicy.isRelayOnly(SonoraMediaSource.PACKAGE))
    }

    @Test
    fun backgroundPlaybackDeclaresSonoraChannel() {
        val channel = BackgroundPlayback.channelOf(SonoraMediaSource.PACKAGE)
        assertNotNull(channel)
        assertTrue(channel!!.hasBrowserService)
        assertEquals(SonoraMediaSource.PLAYBACK_SERVICE, channel.browserServiceClass)
        assertEquals(
            SonoraMediaSource.PLAYBACK_SERVICE,
            BackgroundPlayback.pickBrowserService(
                listOf("com.android.music.MediaPlaybackService", SonoraMediaSource.PLAYBACK_SERVICE),
                SonoraMediaSource.PACKAGE,
            ),
        )
    }

    @Test
    fun sonoraVoiceProtocolConstantsMatch() {
        assertTrue(SonoraMediaSource.isPackage("com.sonora.car"))
        assertFalse(SonoraMediaSource.isPackage("com.sonora.tv"))
        assertFalse(MediaBridgePolicy.isEligible("com.sonora.tv"))
        assertFalse(SonoraMediaSource.isPackage("com.tencent.qqmusiccar"))
        assertEquals("com.sonora.car.ui.MainActivity", SonoraMediaSource.MAIN_ACTIVITY)
        assertEquals("com.sonora.car.action.VOICE_PLAY", SonoraMediaSource.ACTION_VOICE_PLAY)
        assertEquals("com.sonora.car.extra.SEARCH_KEYWORD", SonoraMediaSource.EXTRA_SEARCH_KEYWORD)
    }
}
