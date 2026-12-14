package dev.duskcode.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.duskcode.bridge.*

@Composable internal fun ContextSummary(s: Snapshot, vm: ChatViewModel, policy: Policy, update: (Policy) -> Unit) {
    if (!s.remote || s.messages.count { it.role == "user" } <= 3) return
    var confirm by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    if (request) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Hint(stringResource(R.string.summarizing))
        LaunchedEffect(s.active, s.settings.endpoint, s.settings.remoteModel) {
            try {
                summary = vm.summarize(s).take(12000)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                vm.error = e.message ?: context.uiString(R.string.request_failed)
            } finally { request = false }
        }
    } else {
        OutlinedButton(onClick = { confirm = true }, enabled = s.generating == null) {
            Text(stringResource(R.string.summarize))
        }
    }
    summary?.let { preview ->
        Field(stringResource(R.string.summary_preview), preview, multiline = true) { summary = it.take(12000) }
        val combined = listOf(policy.note, preview).filter { it.isNotBlank() }.joinToString("\n\n")
        if (combined.length > 12000) Hint(stringResource(R.string.notes_long))
        TextButton(enabled = preview.isNotBlank() && combined.length <= 12000, onClick = {
            update(policy.copy(turns = 3, note = combined))
            summary = null
        }) { Text(stringResource(R.string.use_summary)) }
        TextButton(onClick = { summary = null }) { Text(stringResource(R.string.cancel)) }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.summarize)) },
        text = { Text(stringResource(R.string.summary_consent, s.settings.endpoint)) },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } },
        confirmButton = { Button(onClick = { confirm = false; request = true }) { Text(stringResource(R.string.send)) } },
    )
}
