package com.kieronquinn.app.ambientmusicmod.components.nowplaying

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Extracts the source archive GitHub hands out for a repository
 * (`<repo>-<ref>/...` inside a zip).
 *
 * Two properties matter and are unit tested:
 *
 *  - **Zip-slip protection**: an entry whose name escapes the destination directory is
 *    rejected rather than written outside it.
 *  - **Single top-level directory stripping**: GitHub wraps every archive in one folder, so
 *    the project root (the directory containing `gradlew`) is returned directly, ready to
 *    be handed to Gradle.
 */
object ArchiveExtractor {

    class ArchiveException(message: String, cause: Throwable? = null) : IOException(message, cause)

    /**
     * Extracts [zip] into [destination] and returns the project root - the single top-level
     * directory GitHub added, or [destination] itself if the archive had none.
     */
    @Throws(ArchiveException::class)
    fun extract(zip: InputStream, destination: File): File {
        if (!destination.exists() && !destination.mkdirs()) {
            throw ArchiveException("Unable to create extraction directory: $destination")
        }
        val destinationPath = destination.canonicalFile
        val topLevelNames = LinkedHashSet<String>()

        ZipInputStream(zip.buffered()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                try {
                    val target = resolveSafely(destinationPath, entry)
                    if (entry.isDirectory) {
                        target.mkdirs()
                        recordTopLevel(topLevelNames, entry.name)
                        continue
                    }
                    target.parentFile?.mkdirs()
                    target.outputStream().use { output ->
                        input.copyTo(output)
                    }
                    recordTopLevel(topLevelNames, entry.name)
                } catch (e: ArchiveException) {
                    throw e
                } catch (e: Exception) {
                    throw ArchiveException("Failed to extract ${entry.name}", e)
                } finally {
                    input.closeEntry()
                }
            }
        }

        //GitHub archives always contain exactly one top-level directory - strip it so callers
        //get the project root (the folder holding gradlew) rather than NowPlaying-main/.
        if (topLevelNames.size == 1) {
            val only = File(destinationPath, topLevelNames.first())
            if (only.isDirectory) return only
        }
        return destinationPath
    }

    private fun recordTopLevel(into: MutableSet<String>, entryName: String) {
        val normalised = entryName.trimStart('/', '\\').replace('\\', '/')
        if (normalised.isEmpty()) return
        val firstSegment = normalised.substringBefore('/')
        //Ignore absolute/parent entries entirely - resolveSafely has already rejected them.
        if (firstSegment == "." || firstSegment == "..") return
        into.add(firstSegment)
    }

    /**
     * Resolves an entry against the destination, refusing anything that would land outside
     * it (the classic "zip slip" vulnerability) or use an absolute path.
     */
    @Throws(ArchiveException::class)
    internal fun resolveSafely(destination: File, entry: ZipEntry): File {
        val name = entry.name.replace('\\', '/')
        if (name.isBlank()) {
            throw ArchiveException("Archive contains an entry with an empty name")
        }
        if (name.startsWith("/") || name.matches(Regex("^[A-Za-z]:/.*"))) {
            throw ArchiveException("Archive entry uses an absolute path: $name")
        }
        val target = File(destination, name).canonicalFile
        val destinationPath = destination.canonicalPath
        if (target.path != destinationPath && !target.path.startsWith(destinationPath + File.separator)) {
            throw ArchiveException("Archive entry escapes the destination directory: $name")
        }
        return target
    }
}
