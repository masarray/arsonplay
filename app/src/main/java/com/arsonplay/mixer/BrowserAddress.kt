package com.arsonplay.mixer

import java.net.URI
import java.net.URLEncoder

internal object BrowserAddress {
    const val home = "https://m.youtube.com/"

    fun isPage(value: String): Boolean = runCatching {
        val uri = URI(value)
        uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrEmpty() &&
            uri.userInfo == null && (uri.port == -1 || uri.port in 1..65535)
    }.getOrDefault(false)

    fun resolve(input: String): String? {
        val value = input.trim()
        if (value.isEmpty()) return home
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
        if (listOf("youtube.com", "youtu.be", "youtube-nocookie.com", "googlevideo.com")
                .any { host == it || host.endsWith(".$it") }) return false
        val extension = uri.path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return extension in audioExtensions
    }

    private val audioExtensions = setOf("mp3", "wav", "flac", "aac", "m4a", "ogg", "opus", "oga", "aiff")
    private val scheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val hostWithPort = Regex("^[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}:\\d+(?:[/?#].*)?$")
}
