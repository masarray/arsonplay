package com.arsonplay.mixer

import java.net.URI
import java.net.URLEncoder

internal object BrowserAddress {
    const val home = "https://m.youtube.com/"
    const val checkHost = "arsonplay-check.invalid"
    const val checkOrigin = "https://$checkHost"
    const val checkUrl = "$checkOrigin/check.html"

    private val services = linkedMapOf(
        "YouTube" to home,
        "Spotify" to "https://open.spotify.com/",
        "Apple Music" to "https://music.apple.com/",
        "SoundCloud" to "https://soundcloud.com/",
        "Deezer" to "https://www.deezer.com/",
        "TIDAL" to "https://listen.tidal.com/",
        "Bandcamp" to "https://bandcamp.com/"
    )
    val suggestions: List<String> = services.keys.toList()

    val mixerOrigins = setOf("https://m.youtube.com", "https://www.youtube.com", "https://youtube.com", checkOrigin)

    fun mixerPage(address: String): Boolean {
        if (!isPage(address)) return false
        val uri = URI(address)
        return (uri.port == -1 || uri.port == 443) &&
            "https://${uri.host.lowercase()}" in mixerOrigins &&
            (uri.host.lowercase() != checkHost || uri.rawPath == "/check.html")
    }

    fun isPage(value: String): Boolean = runCatching {
        val uri = URI(value)
        uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrEmpty() &&
            uri.userInfo == null && (uri.port == -1 || uri.port in 1..65535)
    }.getOrDefault(false)

    fun resolve(input: String): String? {
        val value = input.trim()
        if (value.isEmpty()) return home
        services.entries.firstOrNull { it.key.equals(value, ignoreCase = true) }?.let { return it.value }
        if (isPage(value)) return value
        if (value.startsWith("http://", ignoreCase = true)) {
            return ("https://" + value.substring(7)).takeIf(::isPage)
        }
        if (scheme.containsMatchIn(value) && !hostWithPort.matches(value)) return null
        val candidate = "https://$value"
        if (isPage(candidate) && URI(candidate).host.contains('.')) return candidate
        return "https://www.google.com/search?q=" + URLEncoder.encode(value, "UTF-8")
    }

    // Only explicit, ordinary audio-file navigation. Never inspect media
    // manifests, page internals, protected tracks or video-service streams.
    fun isDirectAudio(value: String): Boolean {
        if (!isPage(value)) return false
        val uri = URI(value)
        val host = uri.host.lowercase().trimEnd('.')
        if (listOf(checkHost, "youtube.com", "youtu.be", "youtube-nocookie.com", "googlevideo.com")
                .any { host == it || host.endsWith(".$it") }) return false
        val extension = uri.path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return extension in audioExtensions
    }

    private val audioExtensions = setOf("mp3", "wav", "flac", "aac", "m4a", "ogg", "opus", "oga", "aiff")
    private val scheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val hostWithPort = Regex("^[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}:\\d+(?:[/?#].*)?$")
}
