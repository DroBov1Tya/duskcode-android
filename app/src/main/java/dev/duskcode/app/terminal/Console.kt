package dev.duskcode.app.terminal

import android.content.Context
import androidx.compose.runtime.*
import dev.duskcode.bridge.Command
import kotlinx.coroutines.*

class Console(context: Context, private val scope: CoroutineScope) {
    private val terminal = Terminal(context)
    suspend fun prepare(root: String, termux: Boolean) = terminal.prepare(root, termux)
    val history = mutableStateListOf<Execution>()
    var draft by mutableStateOf("")
    private var job by mutableStateOf<Job?>(null)
    var runningTool by mutableStateOf(false)
        private set
    val busy get() = job != null
    var reviewed by mutableStateOf<Pair<Long, Execution>?>(null)
        private set

    fun run(text: String, termux: Boolean, seconds: Int, request: Command? = null, root: String = "", onFinish: ((Execution?) -> Unit)? = null) {
        launch(request, onFinish) { terminal.execute(text, termux, seconds, request?.root ?: root) }
    }

    fun checkFiles(termux: Boolean, seconds: Int, root: String = "") {
        launch(null) { terminal.checkWorkspace(termux, seconds, root) }
    }

    private fun launch(request: Command?, onFinish: ((Execution?) -> Unit)? = null, action: suspend () -> Execution) {
        if (busy) return
        runningTool = request != null
        var completed: Execution? = null
        val task = scope.launch(start = CoroutineStart.LAZY) {
            val execution = action()
            completed = execution
            history.add(execution)
            if (history.size > 20) history.removeAt(0)
            if (request != null) reviewed = request.id to execution
        }
        job = task
        // Also clear busy if cancelled before the coroutine body starts.
        task.invokeOnCompletion {
            runningTool = false
            job = null
            onFinish?.invoke(completed)
        }
        task.start()
    }

    fun cancelTool() { if (runningTool) cancel() }
    fun cancel() { job?.cancel() }
}
