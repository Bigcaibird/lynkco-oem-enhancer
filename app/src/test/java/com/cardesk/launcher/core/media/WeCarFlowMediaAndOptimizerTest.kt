package com.cardesk.launcher.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeCarFlowMediaAndOptimizerTest {

    @Test
    fun `wecarflow declares both favorite and playMode capabilities`() {
        val caps = MediaActions.capsOf(MediaActions.WECARFLOW_PACKAGE, probe = null)
        assertTrue(caps.favorite)
        assertTrue(caps.playMode)
    }

    @Test
    fun `playModeFromState maps repeat and shuffle modes consistently with MediaSessionCompat`() {
        assertEquals(
            MediaActions.PlayMode.REPEAT_ONE,
            MediaActions.playModeFromState(MediaActions.RepeatMode.ONE, MediaActions.ShuffleMode.NONE),
        )
        assertEquals(
            MediaActions.PlayMode.REPEAT_ALL,
            MediaActions.playModeFromState(MediaActions.RepeatMode.ALL, MediaActions.ShuffleMode.NONE),
        )
        assertEquals(
            MediaActions.PlayMode.SHUFFLE,
            MediaActions.playModeFromState(MediaActions.RepeatMode.ALL, MediaActions.ShuffleMode.ALL),
        )
    }

    @Test
    fun `optimizer disable list never includes OEM-coupled red-light components`() {
        val list = WeCarFlowOptimizer.SAFE_DISABLE_COMPONENTS
        assertEquals(11, list.size)
        val forbidden = listOf(
            "FusionService",
            "IntraVrLogicService",
            "MediaPlayService",
            "LastModeService",
            "LastSourceService",
            "MediaPlaybackService",
            "PlayerService",
            "UpdateWidgetService",
            "BootReceiver",
            "FlowReceiver",
            "ControllerReceiver",
            "TAESBootCompleteReceiver",
        )
        for (item in list) {
            for (bad in forbidden) {
                assertFalse("Forbidden component matched: $item ($bad)", item.contains(bad))
            }
        }
    }
}
