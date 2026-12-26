// SPDX-License-Identifier: GPL-3.0-only
package com.hongguo.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EcarxClusterBridgeTest {
    @Test
    fun truncateUtf8KeepsShortText() {
        assertEquals("剧名 第1集", truncateUtf8("剧名 第1集"))
    }

    @Test
    fun truncateUtf8CapsAt70BytesWithoutSplitting() {
        val long = "一二三四五六七八九十".repeat(5) // 50 CJK chars = 150 bytes
        val cut = truncateUtf8(long)
        assertTrue(cut.toByteArray(Charsets.UTF_8).size <= 70)
        assertEquals(23, cut.length) // 23*3=69 bytes
    }

    @Test
    fun clusterInfoMapsAndTruncates() {
        val info = clusterInfoFrom(
            MediaSessionInfo(
                title = "长".repeat(40) + " 第3集",
                subtitle = "共70集",
                album = "",
                coverUrl = "https://example.com/cover.jpg",
                playing = true,
                positionMs = 61_000,
                durationMs = 180_000,
            ),
        )
        assertTrue(info.title.toByteArray(Charsets.UTF_8).size <= 70)
        assertEquals("共70集", info.artist)
        assertTrue(info.album.isNotBlank())
        assertEquals("https://example.com/cover.jpg", info.coverUrl)
        assertTrue(info.playing)
    }

    @Test
    fun getterHeuristicsMapVendorNames() {
        val info = ClusterMediaInfo(
            title = "剧名 第2集", artist = "共70集", album = "剧名",
            coverUrl = "https://example.com/c.jpg", playing = true,
            positionMs = 61_000, durationMs = 180_000,
        )
        assertEquals("剧名 第2集", clusterGetterValue("getTitle", String::class.java, info))
        assertEquals("剧名 第2集", clusterGetterValue("getSongName", String::class.java, info))
        assertEquals("共70集", clusterGetterValue("getArtist", String::class.java, info))
        assertEquals("剧名", clusterGetterValue("getAlbum", String::class.java, info))
        assertEquals("https://example.com/c.jpg", clusterGetterValue("getCoverUrl", String::class.java, info))
        assertEquals("https://example.com/c.jpg", clusterGetterValue("getAlbumArtUri", String::class.java, info))
        assertEquals(180, clusterGetterValue("getDuration", Int::class.javaPrimitiveType!!, info))
        assertEquals(180_000L, clusterGetterValue("getDuration", Long::class.javaPrimitiveType!!, info))
        assertEquals(61, clusterGetterValue("getCurrentPosition", Int::class.javaPrimitiveType!!, info))
        assertEquals(true, clusterGetterValue("isPlaying", Boolean::class.javaPrimitiveType!!, info))
        assertEquals(3, clusterGetterValue("getPlaybackState", Int::class.javaPrimitiveType!!, info))
    }

    @Test
    fun getterDefaultsForUnknownNames() {
        val info = ClusterMediaInfo("t", "a", "al", "", playing = false, 0, 0)
        assertEquals("", clusterGetterValue("getLyric", String::class.java, info))
        assertEquals(0, clusterGetterValue("getWhatever", Int::class.javaPrimitiveType!!, info))
        assertEquals(false, clusterGetterValue("getFlag", Boolean::class.javaPrimitiveType!!, info))
        assertEquals(2, clusterGetterValue("getState", Int::class.javaPrimitiveType!!, info))
    }
}
