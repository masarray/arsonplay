package com.arsonplay.mixer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserAddressTest {
    @Test
    fun resolvesWebAddressesAndSearches() {
        assertEquals(BrowserAddress.home, BrowserAddress.resolve(" "))
        assertEquals("https://m.youtube.com/watch?v=123", BrowserAddress.resolve(" m.youtube.com/watch?v=123 "))
        assertEquals("https://example.com/", BrowserAddress.resolve("http://example.com/"))
        assertEquals("https://example.com:8443/", BrowserAddress.resolve("example.com:8443/"))
        assertEquals("https://www.google.com/search?q=live+mixer", BrowserAddress.resolve("live mixer"))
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
