package com.arsonplay.mixer

import java.net.URI
import java.util.Locale

/** Persisted watch history, oldest first. Storage is only a bounded ID/title list. */
internal class RecentYouTube(saved: String?) {
    data class Video(val id: String, val title: String = "") {
        val address: String get() = "${BrowserAddress.home}watch?v=$id"
        val label: String get() = title.ifBlank { "YouTube · $id" }
    }

    private val videos = ArrayDeque<Video>(limit)
    val lastAddress: String? get() = videos.lastOrNull()?.address

    init {
        saved?.takeIf { it.length <= maxStoredChars }?.lineSequence()?.forEach { line ->
            val id = line.substringBefore('\t')
            if (videoId.matches(id)) add(Video(id, cleanTitle(line.substringAfter('\t', ""))))
        }
    }

    fun newestFirst(): List<Video> = videos.reversed()

    fun visit(address: String): Boolean {
        val id = idFrom(address) ?: return false
        if (videos.lastOrNull()?.id == id) return false
        add(videos.firstOrNull { it.id == id } ?: Video(id))
        return true
    }

    fun title(address: String, title: String): Boolean {
        val previous = videos.lastOrNull() ?: return false
        if (previous.id != idFrom(address)) return false
        val cleaned = cleanTitle(title)
        if (cleaned.isEmpty() || cleaned.equals("YouTube", ignoreCase = true) || cleaned == previous.title) return false
        videos.removeLast()
        videos.addLast(previous.copy(title = cleaned))
        return true
    }

    fun encode(): String = videos.joinToString("\n") { "${it.id}\t${it.title}" }

    private fun add(video: Video) {
        videos.removeAll { it.id == video.id }
        if (videos.size == limit) videos.removeFirst()
        videos.addLast(video)
    }

    private companion object {
        const val limit = 8
        const val maxTitleChars = 96
        const val maxStoredChars = limit * (11 + 2 + maxTitleChars)
        val videoId = Regex("[A-Za-z0-9_-]{11}")
        val watchHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")

        fun cleanTitle(value: String): String =
            value.take(maxTitleChars).map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()

        fun idFrom(value: String): String? {
            if (value.length > 8192) return null
            val uri = runCatching { URI(value) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null ||
                (uri.port != -1 && uri.port != 443)) return null
            val host = uri.host?.lowercase(Locale.ROOT)
            val id = when {
                host in watchHosts && uri.rawPath == "/watch" ->
                    uri.rawQuery?.splitToSequence('&')?.firstOrNull { it.startsWith("v=") }?.substring(2)
                host == "youtu.be" -> uri.rawPath.removePrefix("/")
                else -> null
            }
            return id?.takeIf(videoId::matches)
        }
    }
}
