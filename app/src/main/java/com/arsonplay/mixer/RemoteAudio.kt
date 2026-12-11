package com.arsonplay.mixer

import java.io.File
import java.io.IOException
import java.net.URI
import javax.net.ssl.HttpsURLConnection

internal object RemoteAudio {
    class SourceException(message: String) : IOException(message)

    private val redirects = setOf(301, 302, 303, 307, 308)
    private const val maxBytes = 64L * 1024 * 1024

    fun address(text: String): URI? {
        val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
        return uri.takeIf { it.scheme.equals("https", true) && it.host != null && it.userInfo == null }
    }

    fun stage(source: URI, cache: File, audioOnly: Boolean = false, active: () -> Boolean): File {
        val file = File.createTempFile("online-audio-", ".pcm-source", cache)
        try {
            var url = source
            repeat(6) { attempt ->
                checkActive(active)
                val link = url.toURL().openConnection() as HttpsURLConnection
                try {
                    link.instanceFollowRedirects = false
                    link.connectTimeout = 8000
                    link.readTimeout = 5000
                    link.setRequestProperty("Accept", if (audioOnly) "audio/*, application/octet-stream" else "audio/*, application/octet-stream, video/mp4")
                    val status = link.responseCode
                    if (status in redirects && attempt < 5) {
                        val location = link.getHeaderField("Location") ?: throw SourceException("Invalid audio redirect")
                        url = address(url.resolve(location).toString()) ?: throw SourceException("HTTPS audio link required")
                    } else {
                        if (status != 200) throw SourceException("Audio server returned HTTP $status")
                        val contentType = link.contentType.orEmpty().substringBefore(';').lowercase()
                        if (audioOnly && contentType.isNotBlank() && !contentType.startsWith("audio/") && contentType != "application/octet-stream")
                            throw SourceException("Browser mixer requires a direct audio file")
                        if (contentType.startsWith("text/") || contentType.endsWith("/json") ||
                            contentType.endsWith("/mpegurl") || contentType.endsWith("/vnd.apple.mpegurl")) {
                            throw SourceException("Use a direct audio file link")
                        }
                        val length = link.contentLengthLong
                        if (length > maxBytes) throw SourceException("Audio link exceeds 64 MiB")
                        val deadline = System.nanoTime() + 120_000_000_000L
                        var total = 0L
                        link.inputStream.use { input ->
                            file.outputStream().buffered().use { output ->
                                val buffer = ByteArray(32768)
                                while (true) {
                                    checkActive(active)
                                    if (System.nanoTime() >= deadline) throw SourceException("Audio download timed out")
                                    val size = input.read(buffer)
                                    if (size < 0) break
                                    total += size
                                    if (total > maxBytes) throw SourceException("Audio link exceeds 64 MiB")
                                    output.write(buffer, 0, size)
                                }
                            }
                        }
                        if (total == 0L || (length >= 0 && length != total)) throw SourceException("Incomplete audio file")
                        return file
                    }
                } finally {
                    link.disconnect()
                }
            }
            throw SourceException("Too many audio redirects")
        } catch (failure: Exception) {
            file.delete()
            throw failure
        }
    }

    private fun checkActive(active: () -> Boolean) {
        if (!active()) throw InterruptedException()
    }
}
