package dev.duskcode.app.background

import android.content.Context
import android.content.Intent
import androidx.annotation.MainThread
import dev.duskcode.app.R
import dev.duskcode.app.terminal.CommandGate
import dev.duskcode.bridge.Snapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

internal data class Progress(val id: String, val step: Long = 0, val waiting: Boolean = false)

// The service sees only display state. Neither the prompt nor tool I/O goes into an intent.
@MainThread
internal class AgentRuns(private val context: Context) {
    private val current = MutableStateFlow<Progress?>(null)
    val progress = current.asStateFlow()
    var visible = false
    var lastChat: Long? = null
        private set
    var result: Int? = null
        private set
    private var cancel: (() -> Unit)? = null
    private var warn: ((Int) -> Unit)? = null

    fun begin(stop: () -> Unit, warning: (Int) -> Unit) {
        if (current.value != null) return
        result = null
        lastChat = null
        cancel = stop
        warn = warning
        current.value = Progress(UUID.randomUUID().toString())
        try {
            checkNotNull(context.startForegroundService(Intent(context, AgentService::class.java)))
        } catch (_: RuntimeException) {
            unavailable()
        }
    }

    fun reflect(state: Snapshot?, gate: CommandGate) {
        val run = current.value ?: return
        if (state?.generating == null) {
            if (!visible && lastChat != null) {
                result = if (state != null && state.error == null) R.string.agent_done else R.string.agent_failed
            }
            return finish()
        }
        lastChat = state.generating
        val cmd = state.command
        current.value = run.copy(step = cmd?.step ?: run.step, waiting = gate.waiting(cmd))
    }

    fun stop(id: String?, timeout: Boolean = false) {
        if (id == null || current.value?.id != id) return
        val stop = cancel
        if (timeout) warn?.invoke(R.string.agent_timeout)
        finish()
        stop?.invoke()
    }

    fun unavailable() {
        warn?.invoke(R.string.agent_unavailable)
        finish()
    }

    fun finish() {
        cancel = null
        warn = null
        current.value = null
    }
}
