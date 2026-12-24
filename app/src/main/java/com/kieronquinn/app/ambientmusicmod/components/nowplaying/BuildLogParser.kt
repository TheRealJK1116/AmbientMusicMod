package com.kieronquinn.app.ambientmusicmod.components.nowplaying

/**
 * Turns raw Gradle output into structured events so the build screen can show a real
 * progress percentage and detect success/failure without scraping the UI layer.
 *
 * Pure Kotlin - unit tested.
 */

sealed class BuildLogEvent {
    /** A `> Task :path` milestone line. */
    data class Task(val path: String) : BuildLogEvent()

    /** A progress fraction in `0.0..1.0` derived from the task just seen. */
    data class Progress(val fraction: Double) : BuildLogEvent()

    /** `BUILD SUCCESSFUL in 1m 2s`. */
    object Success : BuildLogEvent()

    /** `FAILURE: Build failed with an exception` or a `* What went wrong:` block. */
    data class Failure(val reason: String?) : BuildLogEvent()

    /** Anything else - still surfaced in the on-screen log. */
    data class Line(val text: String) : BuildLogEvent()
}

/**
 * Maps task paths to progress milestones.
 *
 * Gradle's task order is stable enough within a single variant that keying off a handful of
 * well-known tasks gives a smooth, monotonic bar; unknown tasks simply nudge the bar forward
 * a little so it never appears frozen.
 */
object BuildProgressMilestones {
    private val ORDERED = listOf(
        ":app:preBuild" to 0.05,
        ":app:generateReleaseResources" to 0.15,
        ":app:mergeReleaseResources" to 0.22,
        ":app:processReleaseManifest" to 0.28,
        ":app:compileReleaseJavaWithJavac" to 0.45,
        ":app:compileReleaseKotlin" to 0.55,
        ":app:kaptGenerateStubsRelease" to 0.40,
        ":app:kspReleaseKotlin" to 0.50,
        ":app:dexBuilderRelease" to 0.70,
        ":app:mergeDexRelease" to 0.76,
        ":app:packageRelease" to 0.88,
        ":app:signRelease" to 0.93,
        ":app:createReleaseApkListingFileRedirect" to 0.95
    )

    /** Never let a single task jump backwards; the bar must be monotonic. */
    fun fractionFor(taskPath: String, current: Double): Double {
        val normalised = if (taskPath.startsWith(":")) taskPath else ":$taskPath"
        val match = ORDERED.firstOrNull { normalised == it.first }
            ?: return (current + 0.01).coerceAtMost(MAX_UNKNOWN_PROGRESS)
        return maxOf(current, match.second)
    }

    const val MAX_UNKNOWN_PROGRESS = 0.95

    /** Tasks that are guaranteed to run for any Android app build - a sanity floor. */
    fun looksLikeAndroidTask(taskPath: String): Boolean {
        return taskPath.contains("assemble") || taskPath.contains("package") ||
            taskPath.contains("compile") || taskPath.contains("dex") ||
            taskPath.contains("ksp") || taskPath.contains("kapt")
    }
}

/**
 * Incremental parser: feed it one line at a time, it hands back the event for that line and
 * keeps the running progress in [progress].
 */
class BuildLogParser {

    var progress: Double = 0.0
        private set

    var failed: Boolean = false
        private set

    private var sawFailureBanner = false

    fun parse(line: String): BuildLogEvent {
        val trimmed = line.trim()

        if (trimmed.startsWith("FAILURE:")) {
            failed = true
            sawFailureBanner = true
            return BuildLogEvent.Failure(trimmed.removePrefix("FAILURE:").trim().ifBlank { null })
        }

        if (trimmed.startsWith("* What went wrong:")) {
            failed = true
            sawFailureBanner = true
            return BuildLogEvent.Failure(null)
        }

        //`* What went wrong:` is followed by an indented explanation - keep the first one.
        if (sawFailureBanner && trimmed.startsWith("*") && !trimmed.startsWith("* What")) {
            sawFailureBanner = false
            return BuildLogEvent.Failure(trimmed.removePrefix("*").trim().ifBlank { null })
        }

        if (trimmed.startsWith("BUILD SUCCESSFUL")) {
            progress = 1.0
            return BuildLogEvent.Success
        }

        if (trimmed.startsWith("BUILD FAILED")) {
            failed = true
            return BuildLogEvent.Failure(trimmed)
        }

        val taskMatch = TASK_REGEX.find(trimmed)
        if (taskMatch != null) {
            val path = taskMatch.groupValues[1]
            progress = BuildProgressMilestones.fractionFor(path, progress)
            return BuildLogEvent.Task(path)
        }

        //`> Task :app:foo` is the common form; also accept the plain `:app:foo` form Gradle
        //prints in the configuration phase.
        if (trimmed.startsWith(":") && trimmed.contains(" UP-TO-DATE").not() && trimmed.length < 120) {
            val candidate = trimmed.substringBefore(' ')
            if (candidate.count { it == ':' } >= 2) {
                progress = BuildProgressMilestones.fractionFor(candidate, progress)
                return BuildLogEvent.Task(candidate)
            }
        }

        return BuildLogEvent.Line(line)
    }

    companion object {
        private val TASK_REGEX = Regex("^>?\\s*Task\\s+(:?[\\w:.\\-]+)")
    }
}
