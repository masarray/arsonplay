package com.arsonplay.mixer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentYouTubeTest {
    private fun id(index: Int) = "karaoke" + index.toString().padStart(4, '0')
    private fun watch(index: Int) = "https://www.youtube.com/watch?v=${id(index)}"

    @Test fun evictsOldestAndRestoresLatestWatchFromBoundedStorage() {
        val history = RecentYouTube(null)
        repeat(12) { i ->
            assertTrue(history.visit(watch(i)))
            assertTrue(history.title(watch(i), "Track $i"))
        }
        val restored = RecentYouTube(history.encode())
        assertEquals((11 downTo 4).map(::id), restored.newestFirst().map { it.id })
        assertEquals("https://m.youtube.com/watch?v=${id(11)}", restored.lastAddress)
        assertEquals("Track 11", restored.newestFirst().first().label)
    }

    @Test fun linksAndPlaylistParametersDeduplicateToOneVideo() {
        val history = RecentYouTube(null)
        assertTrue(history.visit(watch(1)))
        assertTrue(history.title(watch(1), "Last karaoke"))
        assertTrue(history.visit(watch(2)))
        assertTrue(history.visit("https://youtu.be/${id(1)}?si=private-token&t=15"))
        assertFalse(history.visit(watch(1) + "&list=RDprivate-token"))
        assertFalse(history.title(watch(2), "Late title for previous page"))
        assertEquals(listOf(id(1), id(2)), history.newestFirst().map { it.id })
        assertEquals("Last karaoke", history.newestFirst().first().label)
        assertFalse(history.encode().contains("private-token"))
    }

    @Test fun searchAndForeignPagesNeverReplaceLastVideo() {
        val history = RecentYouTube(null)
        assertNull(history.lastAddress)
        history.visit(watch(7))
        for (url in listOf(
            "https://m.youtube.com/#searching", "https://www.youtube.com/results?search_query=karaoke",
            "https://example.com/watch?v=${id(1)}", "https://youtube.com.example.com/watch?v=${id(1)}",
            "https://www.youtube.com:444/watch?v=${id(1)}", "http://www.youtube.com/watch?v=${id(1)}"
        )) assertFalse(history.visit(url))
        assertEquals(id(7), history.newestFirst().single().id)
    }

    @Test fun longTitlesAndBrokenStorageStayBounded() {
        val history = RecentYouTube(null)
        repeat(8) {
            history.visit(watch(it))
            history.title(watch(it), "x\t\n".repeat(200))
        }
        assertEquals(8, history.encode().lines().size)
        assertTrue(history.encode().length < 880)
        assertEquals(8, RecentYouTube(history.encode()).newestFirst().size)
        assertNull(RecentYouTube("x".repeat(10000)).lastAddress)
    }
}
