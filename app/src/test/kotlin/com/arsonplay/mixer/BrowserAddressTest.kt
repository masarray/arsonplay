package com.arsonplay.mixer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserAddressTest {
    @Test fun routesOnlyExplicitAudioFileLinks() {
        for (url in listOf("https://example.com/song.MP3", "https://example.com/a.wav?token=abc", "https://example.com/track.flac#play"))
            org.junit.Assert.assertTrue(BrowserAddress.isDirectAudio(url))
        for (url in listOf("https://m.youtube.com/watch?v=123", "https://youtube.com/audio.mp3",
            "https://r1.googlevideo.com/audio.m4a", "https://example.com/video.mp4", "https://example.com/live.m3u8",
            "https://example.com/?name=song.mp3", "https://user@example.com/a.mp3", "http://example.com/a.mp3"))
            assertFalse(BrowserAddress.isDirectAudio(url))
    }

    @Test
    fun resolvesWebAddressesAndSearches() {
        assertEquals(BrowserAddress.home, BrowserAddress.resolve(" "))
        assertEquals("https://m.youtube.com/watch?v=123", BrowserAddress.resolve(" m.youtube.com/watch?v=123 "))
        assertEquals("https://example.com/", BrowserAddress.resolve("http://example.com/"))
        assertEquals("https://example.com:8443/", BrowserAddress.resolve("example.com:8443/"))
        assertEquals("https://www.google.com/search?q=live+mixer", BrowserAddress.resolve("live mixer"))
    }

    @Test fun serviceSuggestionsOpenTheirWebPlayerAndPreserveOrdinarySearch() {
        assertEquals("https://open.spotify.com/", BrowserAddress.resolve("spotify"))
        assertEquals("https://music.apple.com/", BrowserAddress.resolve("Apple Music"))
        assertEquals(BrowserAddress.home, BrowserAddress.resolve("YOUTUBE"))
        assertEquals("https://soundcloud.com/", BrowserAddress.resolve("SoundCloud"))
        assertEquals("https://www.google.com/search?q=spotify+playlist", BrowserAddress.resolve("spotify playlist"))
        assertEquals("https://example.com/", BrowserAddress.resolve("example.com/"))
    }

    @Test fun mixerCheckOriginIsScopedToTheBundledPage() {
        org.junit.Assert.assertTrue(BrowserAddress.mixerPage(BrowserAddress.checkUrl))
        assertFalse(BrowserAddress.mixerPage(BrowserAddress.checkOrigin + "/other.html"))
        assertFalse(BrowserAddress.isDirectAudio(BrowserAddress.checkOrigin + "/tone.wav"))
        assertFalse(BrowserAddress.mixerPage("https://arsonplay-check.invalid.example.org/check.html"))
    }

    @Test fun mixerEligibilityIsRestrictedToSupportedOrigins() {
        org.junit.Assert.assertTrue(BrowserAddress.mixerPage("https://m.youtube.com/watch?v=123"))
        org.junit.Assert.assertTrue(BrowserAddress.mixerPage("https://www.youtube.com:443/"))
        assertFalse(BrowserAddress.mixerPage("https://open.spotify.com/"))
        assertFalse(BrowserAddress.mixerPage("https://m.youtube.com:9999/"))
        assertFalse(BrowserAddress.mixerPage("https://m.youtube.com.example.org/"))
    }

    @Test
    fun keepsNavigationOnHttpsWithNoEmbeddedCredentials() {
        for (value in listOf("file:///etc/passwd", "javascript:alert(1)", "intent://example.com",
            "https://user@example.com", "https://", "http://user@example.com/")) {
            assertNull(BrowserAddress.resolve(value))
            assertFalse(BrowserAddress.isPage(value))
        }
        assertFalse(BrowserAddress.isPage("http://example.com"))
    }
}
