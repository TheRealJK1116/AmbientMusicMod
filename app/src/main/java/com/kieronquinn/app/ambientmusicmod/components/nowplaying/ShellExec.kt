package com.kieronquinn.app.ambientmusicmod.components.nowplaying

import android.os.ParcelFileDescriptor
import com.kieronquinn.app.ambientmusicmod.repositories.ShizukuServiceRepository
import com.kieronquinn.app.ambientmusicmod.repositories.ShizukuServiceRepository.ShizukuServiceResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader

/**
 * Client half of `IShellProxy.exec`: runs commands with shell privileges and streams their
 * output back as a [Flow].
 *
 * Shell privileges are not optional here - Android 10+ blocks `exec()` of files inside an
 * app's own data directory, so the JDK, Gradle wrapper and build inputs used by the Now
 * Playing build are staged under `/data/local/tmp` and can only be run as the shell user.
 * The same restriction means shell cannot read the app's own files either, which is what the
 * `stdin` parameter is for: the app hands over an open read-end and the child process pulls
 * the bytes itself.
 */
class ShellExec(
    private val shizukuServiceRepository: ShizukuServiceRepository
) {

    class ShellException(message: String, cause: Throwable? = null) : IOException(message, cause)

    companion object {
        /**
         * Appended as the final line of every `exec` stream by `ShizukuService`, carrying the
         * process exit code. Deliberately ugly so it can never collide with real tool output.
         */
        const val RESULT_MARKER = "<<<AMM-SHELL-EXIT:"
    }

    /** A single event from a running command. */
    sealed class ShellEvent {
        /** One line of combined stdout/stderr. */
        data class Line(val text: String) : ShellEvent()

        /** The command finished; nothing further will be emitted. */
        data class Exit(val exitCode: Int) : ShellEvent()
    }

    /**
     * Starts [command] and emits its output line by line, terminating with [ShellEvent.Exit].
     *
     * @param workingDirectory directory to run in, or null for the default
     * @param environment extra environment entries merged over the inherited environment
     * @param stdin open read-end to wire to the child's stdin, or null for an empty stdin
     */
    fun exec(
        command: List<String>,
        workingDirectory: File? = null,
        environment: Map<String, String> = emptyMap(),
        stdin: ParcelFileDescriptor? = null
    ): Flow<ShellEvent> = flow {
        if (command.isEmpty()) {
            throw ShellException("No command specified")
        }
        val response = shizukuServiceRepository.runWithService { proxy ->
            proxy.exec(
                command.toTypedArray(),
                environment.map { (key, value) -> "$key=$value" }.toTypedArray(),
                workingDirectory?.absolutePath,
                stdin
            )
        }
        val descriptor = when (response) {
            is ShizukuServiceResponse.Success -> response.result
            is ShizukuServiceResponse.Failed -> throw ShellException(
                "Shizuku unavailable (${response.reason.name})"
            )
        } ?: throw ShellException("Shizuku service did not return a process")

        var exitCode: Int? = null
        try {
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.startsWith(RESULT_MARKER)) {
                        exitCode = parseExitCode(line)
                        break
                    }
                    emit(ShellEvent.Line(line))
                }
            }
        } catch (e: IOException) {
            //A dropped pipe (service died mid-build) surfaces here rather than as a fake exit
            if (exitCode == null) {
                throw ShellException("Command output stream ended unexpectedly", e)
            }
        }
        emit(ShellEvent.Exit(exitCode ?: -1))
    }.flowOn(Dispatchers.IO)

    /**
     * Runs [command] to completion, collecting every line into the returned [ShellResult].
     * Use for short commands (keytool, sdkmanager, file moves) where the log is not streamed
     * to the UI.
     */
    suspend fun execCapture(
        command: List<String>,
        workingDirectory: File? = null,
        environment: Map<String, String> = emptyMap(),
        stdin: ParcelFileDescriptor? = null
    ): ShellResult {
        val output = StringBuilder()
        var exitCode = -1
        exec(command, workingDirectory, environment, stdin).collect { event ->
            when (event) {
                is ShellEvent.Line -> {
                    if (output.isNotEmpty()) output.append('\n')
                    output.append(event.text)
                }
                is ShellEvent.Exit -> exitCode = event.exitCode
            }
        }
        return ShellResult(exitCode, output.toString())
    }

    /**
     * Copies a file the app can read into a location the shell user can read, by handing the
     * open file to `cat` over stdin. This is the only way to populate `/data/local/tmp` -
     * neither side can read the other's storage directly.
     */
    suspend fun pushFile(local: File, remotePath: String): ShellResult = withContext(Dispatchers.IO) {
        if (!local.exists()) {
            throw ShellException("Nothing to push: $local does not exist")
        }
        val stdin = ParcelFileDescriptor.open(local, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            val parent = remotePath.substringBeforeLast('/', "")
            //One round trip: creating the directory in a separate exec doubles the cost when
            //pushing a whole source tree file by file
            val script = if (parent.isNotEmpty()) {
                "mkdir -p \"$parent\" && cat > \"$remotePath\""
            } else {
                "cat > \"$remotePath\""
            }
            execCapture(
                listOf("sh", "-c", script),
                stdin = stdin
            ).also { result ->
                if (!result.isSuccess) {
                    throw ShellException(
                        "Failed to write $remotePath (exit ${result.exitCode})"
                    )
                }
            }
        } finally {
            try {
                stdin.close()
            } catch (e: Exception) {
                //No-op - the service may already have closed its copy
            }
        }
    }

    /** Deletes a staged file, ignoring "already gone". */
    suspend fun delete(remotePath: String) {
        execCapture(listOf("rm", "-f", remotePath))
    }

    /**
     * Reads a file back out of shell storage as Base64.
     *
     * This is the only direction that works: shell cannot write to app storage, and piping
     * raw bytes through `execCapture`'s String output would corrupt them. `base64` ships
     * with Android's toybox.
     */
    suspend fun pullBase64(remotePath: String): String {
        val result = execCapture(listOf("sh", "-c", "base64 \"$remotePath\""))
        if (!result.isSuccess) {
            throw ShellException(
                "Unable to read back $remotePath (exit ${result.exitCode})"
            )
        }
        //toybox wraps at 76 columns; the decoded payload must be whitespace-free
        val encoded = result.output.replace(Regex("\\s"), "")
        if (encoded.isEmpty()) {
            throw ShellException("$remotePath is empty or unreadable")
        }
        return encoded
    }

    /** True when [path] exists on the shell side (used to skip re-downloading inputs). */
    suspend fun exists(remotePath: String): Boolean {
        return execSuccessful(listOf("test", "-e", remotePath))
    }

    /** Convenience for the common "did it work?" question. */
    suspend fun execSuccessful(
        command: List<String>,
        workingDirectory: File? = null,
        environment: Map<String, String> = emptyMap()
    ): Boolean = execCapture(command, workingDirectory, environment).isSuccess

    internal fun parseExitCode(markerLine: String): Int {
        return markerLine
            .removePrefix(RESULT_MARKER)
            .removeSuffix(">>>")
            .trim()
            .toIntOrNull() ?: -1
    }
}

/** Result of a completed command. */
data class ShellResult(
    val exitCode: Int,
    val output: String
) {
    val isSuccess: Boolean get() = exitCode == 0

    /** The last few lines - what a failure message should show. */
    fun tail(lines: Int = 20): String {
        return output.lines()
            .dropWhile { it.isBlank() }
            .takeLast(lines)
            .joinToString("\n")
    }
}
