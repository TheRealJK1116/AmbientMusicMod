package com.kieronquinn.app.ambientmusicmod.components.nowplaying

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads a file with progress reporting.
 *
 * Uses [HttpURLConnection] rather than the platform [android.app.DownloadManager] because
 * these downloads (source archives, JDKs, SDK packages) run inside the build pipeline, need
 * to survive redirects across hosts (GitHub -> codeload, Adoptium -> GitHub releases) and must
 * report progress into the build log rather than the system notification shade.
 */
object HttpDownloader {

    const val USER_AGENT = "AmbientMusicMod"
    private const val CONNECT_TIMEOUT_MS = 30_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_SIZE = 32 * 1024
    private const val MAX_REDIRECTS = 8

    class DownloadException(message: String, cause: Throwable? = null) : IOException(message, cause)

    /**
     * Downloads [url] to [destination], calling [onProgress] with a `0.0..1.0` fraction when
     * the total size is known. The destination is written to a `.part` file first and moved
     * into place on success, so a failed download never leaves a truncated file behind.
     */
    suspend fun download(
        url: String,
        destination: File,
        onProgress: suspend (Double) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val partFile = File(destination.parentFile, "${destination.name}.part")
        destination.parentFile?.mkdirs()
        partFile.delete()

        var currentUrl = url
        var connection: HttpURLConnection? = null
        try {
            var redirects = 0
            while (true) {
                val next = openFollowingRedirects(currentUrl, redirects)
                redirects = next.redirects
                connection = next.connection
                currentUrl = next.url
                if (next.follow) continue
                break
            }

            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                throw DownloadException("HTTP $responseCode fetching $currentUrl")
            }

            val total = connection.contentLengthLong
            var written = 0L
            connection.inputStream.use { input ->
                partFile.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        written += read
                        if (total > 0) {
                            onProgress((written.toDouble() / total.toDouble()).coerceIn(0.0, 1.0))
                        }
                    }
                }
            }

            if (total > 0 && written != total) {
                throw DownloadException("Truncated download: $written of $total bytes")
            }

            if (destination.exists() && !destination.delete()) {
                throw DownloadException("Unable to replace $destination")
            }
            if (!partFile.renameTo(destination)) {
                throw DownloadException("Unable to move download into place: $destination")
            }
            onProgress(1.0)
            destination
        } catch (e: DownloadException) {
            partFile.delete()
            throw e
        } catch (e: IOException) {
            partFile.delete()
            throw DownloadException("Download failed for $url: ${e.message}", e)
        } finally {
            connection?.disconnect()
        }
    }

    private class Opened(
        val connection: HttpURLConnection,
        val url: String,
        val redirects: Int,
        val follow: Boolean
    )

    /**
     * Opens [url], following cross-host redirects manually - [HttpURLConnection] silently
     * drops the redirect when a host changes and cannot switch between http and https.
     */
    private fun openFollowingRedirects(url: String, redirects: Int): Opened {
        if (redirects > MAX_REDIRECTS) {
            throw DownloadException("Too many redirects for $url")
        }
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", USER_AGENT)
        }
        val code = connection.responseCode
        val location = connection.getHeaderField("Location")
        val isRedirect = code in 300..399 && location != null
        if (isRedirect) {
            connection.disconnect()
            val next = URL(URL(url), location).toExternalForm()
            return Opened(connection, next, redirects + 1, true)
        }
        return Opened(connection, url, redirects, false)
    }
}
