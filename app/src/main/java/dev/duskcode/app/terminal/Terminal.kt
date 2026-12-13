package dev.duskcode.app.terminal

import dev.duskcode.app.R
import dev.duskcode.app.uiString

import android.content.Context
import kotlinx.coroutines.*
import dev.duskcode.bridge.Report
import android.os.SystemClock

data class Execution(val command: String, val output: String, val termux: Boolean,
    val report: Report = Report(0, null, null), val root: String = "")
data class ShellResult(val code: Int?, val text: String)

class Terminal(internal val context: Context) {
    private val directory = context.filesDir.resolve("workspace")

    suspend fun prepare(root: String, termux: Boolean) = withContext(Dispatchers.IO) {
        require(validPath(root))
        check(shell(enterProject(root, create = true) + "pwd", termux, 10).code == 0) {
            context.uiString(R.string.project_unavailable)
        }
    }

    suspend fun execute(command: String, termux: Boolean, timeout: Int, root: String = ""): Execution =
        tracked(root, termux) {
            val start = SystemClock.elapsedRealtime()
            val result = try {
                require(command.isNotBlank() && command.length <= 8192) { context.uiString(R.string.command_size) }
                shell(enterProject(root) + command, termux, timeout)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ShellResult(null, context.uiString(R.string.execution_error, e.message))
            }
            val output = result.code?.let { context.uiString(R.string.exit_output, it, result.text) } ?: result.text
            Execution(command, output, termux, Report(SystemClock.elapsedRealtime() - start, result.code, null), root)
        }

    internal suspend fun shell(command: String, termux: Boolean, timeout: Int, limit: Int = 32768): ShellResult =
        if (termux) Termux.run(context, command, timeout, limit)
        else withContext(Dispatchers.IO) { local(command, timeout, limit) }

    // A new non-interactive shell per command. Android app permissions apply.
    private suspend fun local(command: String, timeout: Int, limit: Int): ShellResult = coroutineScope {
        directory.mkdirs()
        val builder = ProcessBuilder("/system/bin/sh", "-c", command)
            .directory(directory).redirectErrorStream(true)
        builder.environment().apply {
            clear()
            put("PATH", "/system/bin:/system/xbin")
            put("HOME", directory.absolutePath)
            put("TMPDIR", context.cacheDir.absolutePath)
        }
        val process = builder.start()
        process.outputStream.close()
        val output = StringBuilder()
        val reader = process.inputStream.bufferedReader()
        val chunk = CharArray(2048)
        val end = android.os.SystemClock.elapsedRealtime() + timeout * 1000L
        try {
            while (true) {
                ensureActive()
                if (android.os.SystemClock.elapsedRealtime() > end) return@coroutineScope ShellResult(null, context.uiString(R.string.timed_out, output))
                if (reader.ready()) {
                    val read = reader.read(chunk)
                    if (read < 0) break
                    output.append(chunk, 0, read)
                    if (output.length > limit) return@coroutineScope ShellResult(null, context.uiString(R.string.output_capped, output.take(limit)))
                } else if (!process.isAlive) {
                    if (!reader.ready()) break
                } else delay(20)
            }
            ShellResult(process.waitFor(), output.toString())
        } finally {
            if (process.isAlive) process.destroyForcibly()
            reader.close()
        }
    }
}
