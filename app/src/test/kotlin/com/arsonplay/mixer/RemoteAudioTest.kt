package com.arsonplay.mixer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteAudioTest {
    @Test fun preservesSignedQueryOnDirectHttpsLink() {
        val url = "https://media.example.org/a%20b.wav?signature=a%2Bb"
        assertEquals(url, RemoteAudio.address("  $url  ").toString())
    }

    @Test fun rejectsInsecureOrAmbiguousAddresses() {
        for (link in listOf("http://example.org/audio.wav", "file:///track.wav",
            "https://me@example.org/track.wav", "https:/track.wav", "track.wav", "//example.org/a.wav")) {
            assertNull(link, RemoteAudio.address(link))
        }
    }
}
