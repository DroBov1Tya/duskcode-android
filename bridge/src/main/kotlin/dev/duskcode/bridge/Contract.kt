package dev.duskcode.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable data class Project(val id: Long, val name: String, val path: String, val termux: Boolean, val note: String)
@Serializable data class Policy(val turns: Int, val threshold: Int, val note: String)
@Serializable data class FileDiff(
    val path: String, val kind: String, val added: Int, val removed: Int, val patch: String, val truncated: Boolean,
)
@Serializable data class Changes(val files: List<FileDiff>, val partial: Boolean)
@Serializable data class Report(val elapsed: Long, val code: Int?, val changes: Changes?)
@Serializable data class ActivityStep(
    val command: String, val termux: Boolean, val path: String, val output: String, val stopped: Boolean, val report: Report,
)
@Serializable data class Chat(val id: Long, val title: String, val project: Long? = null)
@Serializable data class Message(val role: String, val content: String, val detail: String, val elapsed: Long?,
    val id: Long, val pinned: Boolean, val actions: List<ActivityStep> = emptyList())

@Serializable data class MarkdownRun(
    val text: String, val bold: Boolean, val italic: Boolean, val strike: Boolean,
    val code: Boolean, val link: String?,
)

@Serializable data class MarkdownBlock(
    val kind: String, val runs: List<MarkdownRun>, val marker: String, val indent: Int,
    val quote: Boolean, val level: Int, val language: String,
    val rows: List<List<List<MarkdownRun>>>,
)
@Serializable data class Command(val id: Long, val text: String, val server: String, val termux: Boolean, val timeout: Int,
    val root: String = "", val message: Long = 0,
    val step: Long = 1, val position: Int = 1, val batch: Int = 1)
@Serializable data class Usage(val system: Int, val tools: Int, val history: Int, val mcp: Int,
    val project: Int, val note: Int, val reserve: Int, val omitted: Int, val pinned: Int, val draft: Int, val live: Int) {
    val total get() = system + tools + history + mcp + project + note + live + draft
}

@Serializable data class Settings(
    val effort: String,
    val prompt: String,
    val sendEffort: Boolean,
    val rememberProvider: Boolean,
    val endpoint: String,
    val remoteModel: String,
    val autoLimit: Int,
    val limitSource: String,
    val zoom: Int,
    val stream: Boolean,
    val outputLimit: Int,
    val timeout: Int,
    val termux: Boolean,
    val terminalTool: Boolean,
    val commandTimeout: Int,
    val steps: Int,
    val wrapCode: Boolean,
)

@Serializable data class Snapshot(
    val active: Long,
    val projects: List<Project>,
    val policy: Policy,
    val chats: List<Chat>,
    val messages: List<Message>,
    val settings: Settings,
    val usage: Usage,
    val remote: Boolean,
    val hasKey: Boolean,
    val generating: Long?,
    val partial: String,
    val elapsed: Long,
    val command: Command?,
    val error: String?,
) {
    fun projectFor(chat: Long?): Project? {
        val id = chats.firstOrNull { it.id == chat }?.project ?: return null
        return projects.firstOrNull { it.id == id }
    }
    val project get() = projectFor(active)
    val shell get() = project?.termux ?: settings.termux
    val root get() = project?.path.orEmpty()
}

@Serializable sealed interface Request {
    @Serializable @SerialName("saveProject") data class SaveProject(val chat: Long, val project: Project) : Request
    @Serializable @SerialName("attach") data class Attach(val chat: Long, val project: Long?) : Request
    @Serializable @SerialName("forgetProject") data class ForgetProject(val id: Long) : Request
    @Serializable @SerialName("context") data class Context(val chat: Long, val policy: Policy) : Request
    @Serializable @SerialName("summarize") data class Summarize(val chat: Long, val endpoint: String, val model: String) : Request
    @Serializable @SerialName("estimate") data class Estimate(val chat: Long, val text: String) : Request
    @Serializable @SerialName("diff") data class Diff(
        val before: Map<String, String>, val after: Map<String, String>, val partial: Boolean,
    ) : Request
    @Serializable @SerialName("open") data class Open(val path: String, val plugins: String) : Request
    @Serializable @SerialName("poll") data object Poll : Request
    @Serializable @SerialName("markdown") data class Markdown(val text: String) : Request
    @Serializable @SerialName("pin") data class Pin(val chat: Long, val id: Long, val pinned: Boolean) : Request
    @Serializable @SerialName("fork") data class Fork(val chat: Long, val id: Long, val title: String) : Request
    @Serializable @SerialName("count") data class Count(val text: String) : Request
    @Serializable @SerialName("new") data object New : Request
    @Serializable @SerialName("select") data class Select(val id: Long) : Request
    @Serializable @SerialName("rename") data class Rename(val text: String) : Request
    @Serializable @SerialName("delete") data object Delete : Request
    @Serializable @SerialName("configure") data class Configure(
        val settings: Settings, val remote: Boolean, val key: String? = null,
    ) : Request
    @Serializable @SerialName("send") data class Send(val text: String) : Request
    @Serializable @SerialName("catalogLimit") data class CatalogLimit(val endpoint: String, val model: String, val limit: Int) : Request
    @Serializable @SerialName("zoom") data class Zoom(val percent: Int) : Request
    @Serializable @SerialName("models") data class Models(val endpoint: String, val key: String?) : Request
    @Serializable @SerialName("toolResult") data class ToolResult(val id: Long, val output: String, val report: Report? = null, val incremental: Boolean = false) : Request
    @Serializable @SerialName("stop") data object Stop : Request
}

private object Native {
    init { System.loadLibrary("dusk_mobile") }
    @JvmStatic external fun exchange(input: String): String
}

@Serializable private data class Receipt(val chat: Long, val message: Long, val live: Int, val action: ActivityStep)
@Serializable private data class Progress(val live: Int = 0, val partial: String = "", val elapsed: Long = 0, val command: Command? = null, val snapshot: Snapshot? = null)

@Serializable data class ModelInfo(val id: String, val limit: Int?)

interface ChatBridge {
    suspend fun summarize(s: Snapshot): String
    suspend fun estimate(chat: Long, text: String): Usage
    suspend fun execute(request: Request): Snapshot
    suspend fun submit(current: Snapshot, request: Request.ToolResult): Snapshot
    suspend fun poll(current: Snapshot): Snapshot
    suspend fun models(endpoint: String, key: String?): List<ModelInfo>
}

class Bridge : ChatBridge {
    private val json = Json { classDiscriminator = "op" }

    private suspend inline fun <reified T> call(request: Request): T = withContext(Dispatchers.IO) {
        json.decodeFromString<T>(Native.exchange(json.encodeToString(request)))
    }

    suspend fun diff(request: Request.Diff): Changes = call(request)
    override suspend fun summarize(s: Snapshot): String = call(Request.Summarize(s.active, s.settings.endpoint, s.settings.remoteModel))
    override suspend fun estimate(chat: Long, text: String): Usage = call(Request.Estimate(chat, text))
    suspend fun markdown(text: String): List<MarkdownBlock> = call(Request.Markdown(text))
    override suspend fun execute(request: Request): Snapshot = call(request)
    override suspend fun submit(current: Snapshot, request: Request.ToolResult): Snapshot {
        val receipt = call<Receipt>(request.copy(incremental = true))
        if (receipt.chat != current.active) return current.copy(command = null)
        return current.copy(command = null, usage = current.usage.copy(live = receipt.live),
            messages = current.messages.map { m ->
                if (m.id == receipt.message) m.copy(actions = m.actions + receipt.action) else m
            })
    }
    override suspend fun poll(current: Snapshot): Snapshot {
        val change = call<Progress>(Request.Poll)
        return change.snapshot ?: current.copy(
            partial = if (current.active == current.generating) change.partial else "",
            elapsed = change.elapsed, command = change.command, error = null,
            usage = if (current.active == current.generating) current.usage.copy(live = change.live) else current.usage,
        )
    }

    override suspend fun models(endpoint: String, key: String?): List<ModelInfo> = call(Request.Models(endpoint, key))
    suspend fun count(text: String): Int = call(Request.Count(text))
}
