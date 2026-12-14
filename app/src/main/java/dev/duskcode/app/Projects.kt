package dev.duskcode.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.*
import dev.duskcode.app.terminal.validPath
import dev.duskcode.bridge.*
import kotlinx.coroutines.*

@Composable fun Projects(s: Snapshot, vm: ChatViewModel, show: (Page?) -> Unit) {
    var editor by remember { mutableStateOf<Project?>(null) }
    var forget by remember { mutableStateOf<Project?>(null) }
    val scope = rememberCoroutineScope()
    val busy = s.generating != null || vm.console.busy
    val project = editor
    fun apply(request: Request) = vm.execute(request) { show(null) }
    if (busy) Hint(stringResource(R.string.projects_busy))
    if (project != null) {
        var name by remember { mutableStateOf(project.name) }
        var path by remember { mutableStateOf(project.path) }
        var termux by remember { mutableStateOf(project.termux) }
        var note by remember { mutableStateOf(project.note) }
        var checking by remember { mutableStateOf(false) }
        var failure by remember { mutableStateOf<String?>(null) }
        val fresh = project.id == 0L
        Field(stringResource(R.string.project_name), name) { name = it.take(80) }
        if (fresh) {
            Toggle(stringResource(R.string.project_termux), termux) { termux = it }
            Hint(if (termux) "Termux · ~/" else "Android · files/workspace/")
            Field(stringResource(R.string.project_path), path) { path = it.take(300) }
            Hint(stringResource(R.string.project_path_hint))
        } else Text((if (termux) "Termux · ~/" else "Android · ") + path, color = Mint)
        Field(stringResource(R.string.project_instructions), note, multiline = true) { note = it.take(12000) }
        Hint(stringResource(R.string.instructions_hint))
        failure?.let { Text(it, color = Red) }
        Save(!busy && !checking && name.isNotBlank() && validPath(path.trim())) {
            scope.launch {
                checking = true
                try {
                    if (fresh) vm.console.prepare(path.trim(), termux)
                    apply(Request.SaveProject(s.active, Project(project.id, name.trim(), path.trim(), termux, note)))
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    failure = e.message
                } finally { checking = false }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { editor = null }, enabled = !checking) { Text(stringResource(R.string.cancel)) }
            if (!fresh) TextButton(onClick = { forget = project }, enabled = !busy) {
                Text(stringResource(R.string.forget_project), color = Red)
            }
        }
    } else {
        Hint(stringResource(R.string.project_scope))
        Option(R.drawable.plus, stringResource(R.string.add_project), Amber, modifier = Modifier.testTag("addProject")) {
            if (!busy) editor = Project(0, "", "", s.settings.termux, "")
        }
        Option(R.drawable.terminal_window, stringResource(R.string.no_project), selected = s.project == null) {
            if (!busy) apply(Request.Attach(s.active, null))
        }
        for (p in s.projects) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Option(R.drawable.folder, p.name, selected = s.project?.id == p.id,
                    hint = (if (p.termux) "Termux · ~/" else "Android · ") + p.path,
                    modifier = Modifier.weight(1f)) {
                    if (!busy) apply(Request.Attach(s.active, p.id))
                }
                Action(R.drawable.pencil, stringResource(R.string.edit_project), Secondary) { editor = p }
            }
        }
        HorizontalDivider(color = Line)
        Option(R.drawable.diff, stringResource(R.string.changes)) { show(Page.Changes) }
        Option(R.drawable.terminal_window, stringResource(R.string.terminal)) { show(Page.Terminal) }
    }
    forget?.let { p ->
        AlertDialog(onDismissRequest = { forget = null },
            title = { Text(stringResource(R.string.forget_project)) },
            text = { Text(stringResource(R.string.forget_hint, p.name)) },
            dismissButton = { TextButton(onClick = { forget = null }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = { TextButton(onClick = { apply(Request.ForgetProject(p.id)) }) {
                Text(stringResource(R.string.forget_project), color = Red)
            } })
    }
}
