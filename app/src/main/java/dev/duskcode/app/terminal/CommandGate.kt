package dev.duskcode.app.terminal

import android.content.SharedPreferences
import androidx.compose.runtime.*
import dev.duskcode.app.R
import dev.duskcode.bridge.Command
import dev.duskcode.bridge.Request
import dev.duskcode.bridge.Snapshot

enum class CommandMode(val title: Int, val id: String) {
    Ask(R.string.ask, "ask"),
    Run(R.string.auto_run, "run"),
    Bypass(R.string.bypass, "bypass"),
}

// Only the user's choice is global. Pending commands and results stay in memory.
class CommandGate(private val console: Console, private val prefs: SharedPreferences? = null) {
    private val key = "command_mode"
    var mode by mutableStateOf(
        CommandMode.entries.firstOrNull { it.id == prefs?.getString(key, null) } ?: CommandMode.Ask
    )
        private set
    private var started: Long? = null
    private var submitted: Long? = null
    private var manual by mutableStateOf<Long?>(null)
    private var stopping = false
    private var extended = false
    private var lastExecution: Execution? = null
    private var checked: Long? = null
    private var repeats = 0
    var pause by mutableStateOf<Int?>(null)
        private set

    fun resume(command: Command) {
        if (command.id != checked) return
        if (pause == R.string.checkpoint) extended = true
        repeats = 0
        pause = null
    }

    private fun checkpoint(cmd: Command, steps: Int) {
        if (checked == cmd.id) return
        checked = cmd.id
        val result = console.reviewed?.takeIf { it.first == started }?.second
        if (result != null) {
            val same = lastExecution?.let { it.command == result.command && it.report.code == result.report.code &&
                (result.report.code != 0 || it.output == result.output) } == true
            repeats = if (same) repeats + 1 else 1
            lastExecution = result
        }
        pause = when {
            !extended && steps > 0 && cmd.step > steps -> R.string.checkpoint
            result != null && cmd.text == result.command &&
                repeats >= (if (result.report.code == 0) 6 else 3) -> R.string.repeat_pause
            else -> null
        }
    }

    fun choose(s: Snapshot, choice: CommandMode) {
        if (choice != CommandMode.Ask &&
            (!s.remote || !s.settings.terminalTool || s.generating != null || s.command != null)) return
        prefs?.edit()?.putString(key, choice.id)?.apply()
        mode = choice
    }

    fun revoke() {
        pause = null
        prefs?.edit()?.remove(key)?.apply()
        mode = CommandMode.Ask
    }

    fun stop() {
        pause = null
        stopping = true
        console.cancelTool()
    }

    fun requireReview(command: Command?) {
        manual = command?.id
    }

    fun needsApproval(command: Command): Boolean =
        mode == CommandMode.Ask || manual == command.id ||
            (mode == CommandMode.Run && console.reviewed?.first == command.id)

    fun waiting(command: Command?): Boolean = command != null && !console.runningTool &&
        (pause != null || needsApproval(command))

    // Rust repeats each pending command until it gets one matching ToolResult.
    fun update(s: Snapshot): Request.ToolResult? {
        if (s.generating == null) {
            stopping = false
            extended = false
            started = null
            lastExecution = null
            checked = null
            repeats = 0
            pause = null
        }
        val cmd = s.command ?: return null
        if (stopping || mode == CommandMode.Ask || submitted == cmd.id || manual == cmd.id) return null
        val project = s.projectFor(s.generating)
        if (!s.remote || !s.settings.terminalTool || s.generating == null ||
            cmd.server != s.settings.endpoint || cmd.termux != (project?.termux ?: s.settings.termux) || cmd.root != project?.path.orEmpty()) {
            requireReview(cmd)
            return null
        }
        checkpoint(cmd, s.settings.steps)
        if (pause != null) return null
        if (started != cmd.id) {
            if (console.busy) return null
            started = cmd.id
            console.run(cmd.text, cmd.termux, cmd.timeout, cmd)
            return null
        }
        val result = console.reviewed?.takeIf { it.first == cmd.id }?.second
        if (result == null) {
            if (!console.busy) requireReview(cmd)
            return null
        }
        if (mode != CommandMode.Bypass) return null
        submitted = cmd.id
        return Request.ToolResult(cmd.id, result.output)
    }
}
