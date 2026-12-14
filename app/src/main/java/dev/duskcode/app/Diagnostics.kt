package dev.duskcode.app

import android.content.Context

// Translate only app-defined diagnostics. Never rewrite provider content or command output.
fun Context.diagnostic(message: String): String {
    if (!message.startsWith("dusk.")) return message
    val id = when (message.substringBefore(':')) {
        "dusk.short_history" -> R.string.short_history
        "dusk.invalid_project" -> R.string.project_unavailable
        "dusk.duplicate_project" -> R.string.duplicate_project
        "dusk.invalid_effort" -> R.string.core_invalid_effort
        "dusk.invalid_zoom" -> R.string.core_invalid_zoom
        "dusk.invalid_timeout" -> R.string.core_invalid_timeout
        "dusk.invalid_limits" -> R.string.core_invalid_limits
        "dusk.https_required" -> R.string.core_https_required
        "dusk.invalid_url" -> R.string.core_invalid_url
        "dusk.model_required" -> R.string.core_model_required
        "dusk.busy" -> R.string.core_busy
        "dusk.empty_message" -> R.string.core_empty_message
        "dusk.no_provider" -> R.string.core_no_provider
        "dusk.context_full" -> R.string.core_context_full
        "dusk.interrupted" -> R.string.core_interrupted
        "dusk.finished" -> R.string.core_finished
        "dusk.stale" -> R.string.core_stale
        "dusk.cancelled" -> R.string.core_cancelled
        "dusk.stopped" -> R.string.core_stopped
        "dusk.unavailable" -> R.string.core_unavailable
        "dusk.not_open" -> R.string.core_not_open
        "dusk.crash" -> R.string.core_crash
        "dusk.missing_chat" -> R.string.core_missing_chat
        "dusk.empty_title" -> R.string.core_empty_title
        "dusk.too_large" -> R.string.core_too_large
        "dusk.generation" -> R.string.core_generation
        "dusk.stream_failed" -> R.string.core_stream_failed
        "dusk.server_timeout" -> R.string.core_server_timeout
        "dusk.connection" -> R.string.core_connection
        "dusk.window" -> R.string.core_window
        "dusk.http" -> R.string.core_http
        "dusk.status" -> R.string.core_status
        "dusk.catalog" -> R.string.core_catalog
        "dusk.empty_catalog" -> R.string.core_empty_catalog
        "dusk.empty_response" -> R.string.core_empty_response
        "dusk.unknown_tool" -> R.string.core_unknown_tool
        "dusk.missing_command" -> R.string.core_missing_command
        "dusk.invalid_command" -> R.string.core_invalid_command
        "dusk.result_too_large" -> R.string.core_result_too_large
        else -> return message
    }
    return if (':' in message) uiString(id, message.substringAfter(':')) else uiString(id)
}

// Preserve the metadata already stored by versions through 0.4.
private val oldStats = Regex("""(.*) · (\d+) симв\. · (\d+) ток\.""")

fun Context.messageDetail(detail: String): String {
    if (detail.startsWith("dusk.meter:")) {
        val parts = detail.split(':', limit = 4)
        if (parts.size == 4) return messageDetail(parts[3]) + "\n" + uiString(R.string.reported_usage, parts[1], parts[2])
    }
    if (detail == "Остановлено") return uiString(R.string.core_stopped)
    if (detail.startsWith("dusk.stats:")) {
        val parts = detail.split(':', limit = 4)
        if (parts.size == 4) return uiString(R.string.stats, parts[3], parts[1], parts[2])
    }
    oldStats.matchEntire(detail)?.destructured?.let { (model, chars, tokens) ->
        return uiString(R.string.stats, model, chars, tokens)
    }
    return diagnostic(detail)
}
