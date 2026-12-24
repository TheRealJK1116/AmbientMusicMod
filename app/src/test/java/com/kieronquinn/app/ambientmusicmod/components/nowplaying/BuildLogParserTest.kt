package com.kieronquinn.app.ambientmusicmod.components.nowplaying

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildLogParserTest {

    @Test
    fun `task lines drive progress forward monotonically`() {
        val parser = BuildLogParser()
        parser.parse("> Task :app:preBuild")
        val early = parser.progress
        assertTrue(early > 0.0)

        parser.parse("> Task :app:compileReleaseKotlin")
        assertTrue(parser.progress > early)

        parser.parse("> Task :app:packageRelease")
        assertTrue(parser.progress > 0.8)
        assertFalse(parser.failed)
    }

    @Test
    fun `progress never moves backwards`() {
        val parser = BuildLogParser()
        parser.parse("> Task :app:packageRelease")
        val high = parser.progress
        //A configuration-phase line naming an earlier task must not rewind the bar
        parser.parse("> Task :app:preBuild")
        assertTrue(parser.progress >= high)
    }

    @Test
    fun `unknown tasks nudge progress but never reach the end`() {
        val parser = BuildLogParser()
        repeat(50) { parser.parse("> Task :something:entirelyNew") }
        assertTrue(parser.progress > 0.0)
        assertTrue(parser.progress <= BuildProgressMilestones.MAX_UNKNOWN_PROGRESS)
    }

    @Test
    fun `build successful completes the bar`() {
        val parser = BuildLogParser()
        parser.parse("> Task :app:packageRelease")
        val event = parser.parse("BUILD SUCCESSFUL in 2m 14s")
        assertEquals(BuildLogEvent.Success, event)
        assertEquals(1.0, parser.progress, 0.0001)
        assertFalse(parser.failed)
    }

    @Test
    fun `failure banner is detected`() {
        val parser = BuildLogParser()
        val event = parser.parse("FAILURE: Build failed with an exception.")
        assertTrue(event is BuildLogEvent.Failure)
        assertTrue(parser.failed)
    }

    @Test
    fun `what went wrong is reported as a failure`() {
        val parser = BuildLogParser()
        parser.parse("* What went wrong:")
        assertTrue(parser.failed)
    }

    @Test
    fun `build failed without a banner still fails`() {
        val parser = BuildLogParser()
        val event = parser.parse("BUILD FAILED in 3s")
        assertTrue(event is BuildLogEvent.Failure)
        assertTrue(parser.failed)
    }

    @Test
    fun `ordinary output passes through as lines`() {
        val parser = BuildLogParser()
        val event = parser.parse("Downloading https://services.gradle.org/distributions/gradle-8.4-bin.zip")
        assertTrue(event is BuildLogEvent.Line)
        assertFalse(parser.failed)
    }

    @Test
    fun `android task detection recognises the usual suspects`() {
        assertTrue(BuildProgressMilestones.looksLikeAndroidTask(":app:assembleRelease"))
        assertTrue(BuildProgressMilestones.looksLikeAndroidTask(":app:packageRelease"))
        assertTrue(BuildProgressMilestones.looksLikeAndroidTask(":app:compileReleaseKotlin"))
        assertFalse(BuildProgressMilestones.looksLikeAndroidTask(":help"))
    }
}
