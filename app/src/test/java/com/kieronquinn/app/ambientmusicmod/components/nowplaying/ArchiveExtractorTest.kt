package com.kieronquinn.app.ambientmusicmod.components.nowplaying

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveExtractorTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun zipOf(entries: List<Pair<String, ByteArray?>>): ByteArrayInputStream {
        val out = java.io.ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                if (content != null) zip.write(content)
                zip.closeEntry()
            }
        }
        return ByteArrayInputStream(out.toByteArray())
    }

    @Test
    fun `strips the single top level folder github adds`() {
        val zip = zipOf(
            listOf(
                "NowPlaying-main/" to null,
                "NowPlaying-main/gradlew" to "#!/bin/sh".toByteArray(),
                "NowPlaying-main/overlay/" to null,
                "NowPlaying-main/overlay/build.gradle.kts" to "plugins {}".toByteArray()
            )
        )
        val destination = temp.newFolder("extracted")
        val root = ArchiveExtractor.extract(zip, destination)

        //extract() hands back the stripped top-level folder, i.e. the project root
        assertEquals(File(destination, "NowPlaying-main").canonicalFile, root)
        assertTrue(File(root, "gradlew").exists())
        assertTrue(File(root, "overlay/build.gradle.kts").exists())
    }

    @Test
    fun `keeps the destination when there is no single top level folder`() {
        val zip = zipOf(listOf("gradlew" to "#!/bin/sh".toByteArray()))
        val destination = temp.newFolder("flat")
        val root = ArchiveExtractor.extract(zip, destination)
        assertEquals(destination.canonicalFile, root)
        assertTrue(File(root, "gradlew").exists())
    }

    @Test(expected = ArchiveExtractor.ArchiveException::class)
    fun `rejects zip slip entries escaping the destination`() {
        val zip = zipOf(listOf("../../evil.txt" to "pwned".toByteArray()))
        ArchiveExtractor.extract(zip, temp.newFolder("slip"))
    }

    @Test(expected = ArchiveExtractor.ArchiveException::class)
    fun `rejects absolute paths`() {
        val zip = zipOf(listOf("/etc/passwd" to "pwned".toByteArray()))
        ArchiveExtractor.extract(zip, temp.newFolder("absolute"))
    }

    @Test
    fun `nested legitimate paths are written inside the destination`() {
        val zip = zipOf(
            listOf(
                "repo/" to null,
                "repo/a/" to null,
                "repo/a/b.txt" to "content".toByteArray()
            )
        )
        val destination = temp.newFolder("nested")
        val root = ArchiveExtractor.extract(zip, destination)
        val written = File(root, "a/b.txt")
        assertTrue(written.exists())
        assertEquals("content", written.readText())
        //Nothing may land outside the destination
        val outside = File(destination.parentFile, "evil.txt")
        assertTrue(!outside.exists())
    }
}
