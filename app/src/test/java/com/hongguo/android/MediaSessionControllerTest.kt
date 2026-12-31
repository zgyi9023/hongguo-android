// SPDX-License-Identifier: GPL-3.0-only
package com.hongguo.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSessionControllerTest {

    @Test
    fun `episode metadata text carries drama and episode for the car cluster`() {
        assertEquals("大乾毒士 第159集", episodeSessionTitle("大乾毒士", 159))
        assertEquals("大乾毒士", episodeSessionTitle("大乾毒士", 0))
        assertEquals("共220集", episodeSessionSubtitle(220))
        assertEquals("共220集 · 定时 30分钟", episodeSessionSubtitle(220, "定时 30分钟"))
        assertEquals("第 2 / 20 部", episodeSessionSubtitle(0, "第 2 / 20 部"))
        assertEquals("", episodeSessionSubtitle(0))
    }

    @Test
    fun `one physical press arriving via activity and session switches once`() {
        val dedup = MediaCommandDedup(windowMs = 300)
        assertTrue(dedup.tryAcquire(MediaCommand.NEXT, nowMs = 1_000))
        // Same press re-delivered to the session callback moments later is dropped.
        assertFalse(dedup.tryAcquire(MediaCommand.NEXT, nowMs = 1_050))
        // A deliberate second press after the window still goes through.
        assertTrue(dedup.tryAcquire(MediaCommand.NEXT, nowMs = 1_400))
        // Previous is an independent command.
        assertTrue(dedup.tryAcquire(MediaCommand.PREVIOUS, nowMs = 1_410))
    }

    @Test
    fun `play pause and play-pause share one dedup group`() {
        val dedup = MediaCommandDedup(windowMs = 300)
        assertTrue(dedup.tryAcquire(MediaCommand.PLAY_PAUSE, nowMs = 0))
        assertFalse(dedup.tryAcquire(MediaCommand.PAUSE, nowMs = 40))
        assertFalse(dedup.tryAcquire(MediaCommand.PLAY, nowMs = 80))
        assertTrue(dedup.tryAcquire(MediaCommand.PLAY, nowMs = 400))
    }

    @Test
    fun `publish gate throttles metadata and state binder traffic`() {
        val gate = MediaSessionPublishGate()
        val info = MediaSessionInfo(
            title = "剧 第1集", subtitle = "共10集", coverUrl = "https://x/c.jpg",
            playing = true, positionMs = 1_000, durationMs = 60_000, hasNext = true,
        )
        assertTrue(gate.shouldPublishMetadata(info, artworkReady = false))
        assertFalse(gate.shouldPublishMetadata(info, artworkReady = false))
        // Poster arriving re-publishes metadata once.
        assertTrue(gate.shouldPublishMetadata(info, artworkReady = true))
        assertFalse(gate.shouldPublishMetadata(info, artworkReady = true))
        // Episode change re-publishes.
        assertTrue(gate.shouldPublishMetadata(info.copy(title = "剧 第2集"), artworkReady = true))

        assertTrue(gate.shouldPublishState(info, nowMs = 0))
        // Progress ticks following the extrapolation are suppressed.
        assertFalse(gate.shouldPublishState(info.copy(positionMs = 2_000), nowMs = 1_000))
        assertFalse(gate.shouldPublishState(info.copy(positionMs = 4_000), nowMs = 3_000))
        // A seek (position drift) publishes immediately.
        assertTrue(gate.shouldPublishState(info.copy(positionMs = 30_000), nowMs = 4_000))
        // Pause transition publishes immediately.
        assertTrue(gate.shouldPublishState(info.copy(positionMs = 30_500, playing = false), nowMs = 4_500))
        // Slow refresh keeps cluster progress honest while paused.
        assertFalse(gate.shouldPublishState(info.copy(positionMs = 30_500, playing = false), nowMs = 9_000))
        assertTrue(gate.shouldPublishState(info.copy(positionMs = 30_500, playing = false), nowMs = 15_000))
    }

    @Test
    fun `session is active only while playing so a paused app yields wheel and cluster`() {
        val playing = MediaSessionInfo(title = "剧 第1集", subtitle = "共10集", playing = true)
        val paused = playing.copy(playing = false)
        val bufferingToPlay = playing.copy(buffering = true)
        assertTrue(mediaSessionShouldBeActive(playing))
        assertTrue(mediaSessionShouldBeActive(bufferingToPlay))
        assertFalse(mediaSessionShouldBeActive(paused))
    }

    @Test
    fun `next and previous only switch episodes while playing`() {
        val playing = MediaSessionInfo(title = "剧 第1集", subtitle = "共10集", playing = true)
        val paused = playing.copy(playing = false)
        assertTrue(mediaCommandAllowed(MediaCommand.NEXT, playing))
        assertTrue(mediaCommandAllowed(MediaCommand.PREVIOUS, playing))
        // The .20 car conflict: paused 红三方 must not skip when the wheel key is
        // meant for the music app that is actually playing.
        assertFalse(mediaCommandAllowed(MediaCommand.NEXT, paused))
        assertFalse(mediaCommandAllowed(MediaCommand.PREVIOUS, paused))
        assertFalse(mediaCommandAllowed(MediaCommand.NEXT, null))
    }

    @Test
    fun `play and pause are state gated so a toggle-mapped callback cannot invert`() {
        val playing = MediaSessionInfo(title = "剧 第1集", subtitle = "共10集", playing = true)
        val paused = playing.copy(playing = false)
        assertTrue(mediaCommandAllowed(MediaCommand.PAUSE, playing))
        assertFalse(mediaCommandAllowed(MediaCommand.PAUSE, paused))
        assertTrue(mediaCommandAllowed(MediaCommand.PLAY, paused))
        assertFalse(mediaCommandAllowed(MediaCommand.PLAY, playing))
        assertTrue(mediaCommandAllowed(MediaCommand.PLAY_PAUSE, playing))
        assertFalse(mediaCommandAllowed(MediaCommand.PLAY_PAUSE, paused))
        assertTrue(mediaCommandAllowed(MediaCommand.STOP, playing))
        assertTrue(mediaCommandAllowed(MediaCommand.STOP, paused))
        assertFalse(mediaCommandAllowed(MediaCommand.STOP, null))
    }

    @Test
    fun `full player owner wins over feed and service owners`() {
        val owners = listOf(
            MediaOwnerSnapshot(MediaSessionController.OWNER_BIG_SCREEN_FEED, MediaSessionController.PRIORITY_FEED, 3),
            MediaOwnerSnapshot(MediaSessionController.OWNER_BACKGROUND_SERVICE, MediaSessionController.PRIORITY_SERVICE, 4),
            MediaOwnerSnapshot(MediaSessionController.OWNER_TV_PLAYER, MediaSessionController.PRIORITY_PLAYER, 2),
        )
        assertEquals(MediaSessionController.OWNER_TV_PLAYER, pickActiveMediaOwner(owners))
        assertEquals(
            MediaSessionController.OWNER_BIG_SCREEN_FEED,
            pickActiveMediaOwner(owners.filter { it.priority < MediaSessionController.PRIORITY_PLAYER }),
        )
        assertNull(pickActiveMediaOwner(emptyList()))
    }
}
