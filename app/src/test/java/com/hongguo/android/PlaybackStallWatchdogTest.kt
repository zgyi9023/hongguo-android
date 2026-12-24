package com.hongguo.android

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackStallWatchdogTest {
    private fun sample(
        watchdog: PlaybackStallWatchdog,
        nowMs: Long,
        requestId: Long = 1L,
        positionMs: Long = 10_000,
        bufferedMs: Long = 30_000,
        durationMs: Long = 120_000,
        state: Int = Player.STATE_BUFFERING,
        playWhenReady: Boolean = true,
        isPlaying: Boolean = false,
        seeking: Boolean = false,
        gestureHold: Boolean = false,
        scrubbing: Boolean = false,
    ) = watchdog.onSample(
        nowMs, requestId, positionMs, bufferedMs, durationMs, state,
        playWhenReady, isPlaying, seeking, gestureHold, scrubbing,
    )

    @Test fun leakedScrubbingOutsideDragIsCleared() {
        val watchdog = PlaybackStallWatchdog()
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 0, scrubbing = true))
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 500, scrubbing = true))
        assertEquals(
            PlaybackStallWatchdog.Action.CLEAR_SCRUBBING,
            sample(watchdog, 800, scrubbing = true),
        )
    }

    @Test fun scrubbingDuringDragIsLeftAlone() {
        val watchdog = PlaybackStallWatchdog()
        assertEquals(
            PlaybackStallWatchdog.Action.NONE,
            sample(watchdog, 0, scrubbing = true, seeking = true),
        )
        assertEquals(
            PlaybackStallWatchdog.Action.NONE,
            sample(watchdog, 5_000, scrubbing = true, seeking = true),
        )
    }

    @Test fun frozenPositionWithGrowingBufferEscalatesOncePerStage() {
        val watchdog = PlaybackStallWatchdog()
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 0, bufferedMs = 20_000))
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 4_000, bufferedMs = 26_000))
        assertEquals(
            PlaybackStallWatchdog.Action.SEEK_REFRESH,
            sample(watchdog, 5_100, bufferedMs = 30_000),
        )
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 9_000, bufferedMs = 40_000))
        assertEquals(
            PlaybackStallWatchdog.Action.REBUILD,
            sample(watchdog, 10_200, bufferedMs = 50_000),
        )
        // No further recovery for the same request: never loop.
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 20_000, bufferedMs = 80_000))
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 40_000, bufferedMs = 110_000))
    }

    @Test fun weakNetworkBufferingDoesNotTriggerRecovery() {
        val watchdog = PlaybackStallWatchdog()
        // Buffered stays close to the playhead and grows slowly: genuine weak network.
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 0, bufferedMs = 11_000))
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 6_000, bufferedMs = 12_500))
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 12_000, bufferedMs = 13_500))
    }

    @Test fun pausedOrPlayingOrHeldNeverTriggers() {
        val watchdog = PlaybackStallWatchdog()
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 0, playWhenReady = false))
        assertEquals(
            PlaybackStallWatchdog.Action.NONE,
            sample(watchdog, 10_000, playWhenReady = false),
        )
        assertEquals(
            PlaybackStallWatchdog.Action.NONE,
            sample(watchdog, 20_000, state = Player.STATE_READY, isPlaying = true),
        )
        assertEquals(
            PlaybackStallWatchdog.Action.NONE,
            sample(watchdog, 30_000, gestureHold = true),
        )
        assertEquals(
            PlaybackStallWatchdog.Action.NONE,
            sample(watchdog, 40_000, gestureHold = true),
        )
    }

    @Test fun advancingPositionResetsStallClock() {
        val watchdog = PlaybackStallWatchdog()
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 0))
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 4_000, positionMs = 14_000))
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 8_000, positionMs = 14_000))
        assertEquals(
            PlaybackStallWatchdog.Action.SEEK_REFRESH,
            sample(watchdog, 9_100, positionMs = 14_000, bufferedMs = 40_000),
        )
    }

    @Test fun newRequestResetsRecoveryStages() {
        val watchdog = PlaybackStallWatchdog()
        sample(watchdog, 0)
        assertEquals(PlaybackStallWatchdog.Action.SEEK_REFRESH, sample(watchdog, 5_100))
        assertEquals(PlaybackStallWatchdog.Action.NONE, sample(watchdog, 6_000, requestId = 2))
        assertEquals(
            PlaybackStallWatchdog.Action.SEEK_REFRESH,
            sample(watchdog, 11_100, requestId = 2),
        )
    }
}
