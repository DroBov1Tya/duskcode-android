package dev.duskcode.app

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.duskcode.bridge.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ChatViewModel internal constructor(
    application: Application,
    private val bridge: ChatBridge,
    permissions: android.content.SharedPreferences?,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(
        application, Bridge(), application.getSharedPreferences("terminal_permissions", 0)
    )

    private val runs = (application as DuskApplication).runs
    private val vault = dev.duskcode.app.credentials.ProviderVault(application)
    val console = dev.duskcode.app.terminal.Console(application, viewModelScope)
    val commands = dev.duskcode.app.terminal.CommandGate(console, permissions)
    suspend fun summarize(s: Snapshot) = bridge.summarize(s)
    suspend fun models(endpoint: String, key: String?) = bridge.models(endpoint, key)
    private var discovery: Job? = null
    private fun discoverWindow(s: Snapshot) {
        discovery?.cancel()
        val settings = s.settings
        if (!s.remote || settings.limitSource == "server") return
        discovery = viewModelScope.launch {
            try {
                val model = models(settings.endpoint, null).firstOrNull { it.id == settings.remoteModel }
                model?.limit?.let { execute(Request.CatalogLimit(settings.endpoint, model.id, it)) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Some compatible endpoints only implement Chat Completions.
            }
        }
    }
    private val serial = Mutex()
    private val drafts = mutableStateMapOf<Long, String>()
    private var poll: Job? = null
    private var recount: Job? = null
    var state by mutableStateOf<Snapshot?>(null)
        private set
    var error by mutableStateOf<String?>(null)
    var estimate by mutableStateOf<Usage?>(null)
        private set
    val draft get() = drafts[state?.active] ?: ""
    private val open = Request.Open(
        application.filesDir.resolve("dusk.db").absolutePath,
        application.applicationInfo.nativeLibraryDir,
    )

    init { retry() }
    fun retry() = execute(open)

    fun edit(text: String) {
        val chat = state?.active ?: return
        drafts[chat] = text
        recount?.cancel()
        if (text.isBlank()) {
            estimate = null
        } else {
            recount = viewModelScope.launch {
                delay(150)
                try {
                    estimate = bridge.estimate(chat, text)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    estimate = null
                }
            }
        }
    }

    private suspend fun exchange(request: Request): Snapshot {
        if (request is Request.ToolResult) {
            val result = console.reviewed?.takeIf { it.first == request.id }?.second
            return bridge.submit(checkNotNull(state), request.copy(report = result?.report))
        }
        return bridge.execute(request)
    }

    private suspend fun applyRequest(request: Request): Snapshot {
        val previous = state
        val command = if (request is Request.Configure && !request.remote) {
            request.copy(settings = request.settings.copy(rememberProvider = false))
        } else request
        if (command is Request.Configure && command.settings.rememberProvider &&
            command.key == null && previous?.hasKey == true && !previous.settings.rememberProvider) {
            error(getApplication<Application>().uiString(R.string.reenter_key))
        }
        val next = exchange(command)
        if (command is Request.Open && next.settings.rememberProvider && !next.remote) {
            return try {
                val key = vault.restore(next.settings.endpoint)
                bridge.execute(Request.Configure(next.settings, true, key))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                error = getApplication<Application>().uiString(R.string.restore_failed)
                bridge.execute(Request.Configure(next.settings.copy(rememberProvider = false), false))
            }
        }
        if (command is Request.Configure) {
            try {
                if (next.settings.rememberProvider) {
                    if (command.key != null || previous?.settings?.rememberProvider != true ||
                        previous.settings.endpoint != next.settings.endpoint) {
                        vault.save(next.settings.endpoint, command.key.orEmpty())
                    }
                } else if (previous?.settings?.rememberProvider == true) vault.clear()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                error = getApplication<Application>().uiString(R.string.key_failed)
                return bridge.execute(Request.Configure(next.settings.copy(rememberProvider = false), false))
            }
        }
        return next
    }

    private suspend fun publish(next: Snapshot) {
        state = next
        next.error?.let { error = it }
        val result = commands.update(next) ?: return
        try {
            val resumed = exchange(result)
            state = resumed
            resumed.error?.let { error = it }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            commands.requireReview(next.command)
            error = e.message ?: getApplication<Application>().uiString(R.string.output_failed)
        }
    }

    fun execute(request: Request, success: () -> Unit = {}) {
        if (request == Request.Stop) {
            commands.stop()
            runs.finish()
        }
        viewModelScope.launch {
            serial.withLock {
                try {
                    val old = state?.active
                    if (request is Request.Send && state?.generating == null) {
                        runs.begin({ execute(Request.Stop) }) { error = getApplication<Application>().uiString(it) }
                    }
                    val next = applyRequest(request)
                    val previous = state
                    if (previous?.generating != null && next.generating == null) console.cancelTool()
                    publish(next)
                    if (request is Request.Open || request is Request.Configure &&
                        (previous?.remote != next.remote || previous.settings.endpoint != next.settings.endpoint ||
                            previous.settings.remoteModel != next.settings.remoteModel || request.key != null)) {
                        discoverWindow(next)
                    }
                    if (request == Request.Delete && old != null) drafts.remove(old)
                    if (old != next.active || request is Request.Context || request is Request.Pin ||
                        request is Request.SaveProject || request is Request.Attach || request is Request.ForgetProject ||
                        request is Request.Configure) {
                        estimate = null
                        edit(draft)
                    }
                    if (request is Request.Send && draft == request.text) edit("")
                    success()
                    if (next.generating != null && poll?.isActive != true) observeTurn()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    error = e.message ?: getApplication<Application>().uiString(R.string.request_failed)
                } finally {
                    runs.reflect(state, commands)
                }
            }
        }
    }

    private fun observeTurn() {
        poll = viewModelScope.launch {
            while (state?.generating != null) {
                // No JNI polling while Rust is blocked on a human decision.
                if (commands.waiting(state?.command)) {
                    runs.reflect(state, commands)
                    snapshotFlow { commands.waiting(state?.command) }.first { !it }
                    runs.reflect(state, commands)
                }
                delay(if (runs.visible) 75L else 250L)
                serial.withLock {
                    val current = state ?: return@launch
                    if (current.generating == null) return@launch
                    try {
                        publish(bridge.poll(current))
                        runs.reflect(state, commands)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        commands.requireReview(current.command)
                        error = e.message
                        runs.finish()
                        execute(Request.Stop)
                        return@launch
                    }
                }
            }
        }
    }
}
