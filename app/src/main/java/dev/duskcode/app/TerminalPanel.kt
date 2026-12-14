package dev.duskcode.app

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import dev.duskcode.app.terminal.Console
import dev.duskcode.bridge.*

@Composable internal fun Output(text: String) {
    SelectionContainer {
        Text(text, Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(10.dp)).padding(12.dp),
            fontSize = 14.sp, fontFamily = FontFamily.Monospace, lineHeight = 19.sp, color = Ink)
    }
}

@Composable fun TerminalPanel(s: Snapshot, console: Console, stopTool: () -> Unit, settings: () -> Unit) {
    val prefs = s.settings
    Text(if (s.shell) "Termux · bash · ~" else "Android · sh · files/workspace", color = Mint)
    s.project?.let { Text(it.path, color = Amber) }
    Hint(stringResource(R.string.shell_hint))
    TextButton(enabled = !console.busy, onClick = {
        console.checkFiles(s.shell, prefs.commandTimeout, s.root)
    }) { Text(stringResource(R.string.check_files)) }
    val scroll = rememberScrollState()
    LaunchedEffect(console.history.lastOrNull()) { scroll.scrollTo(scroll.maxValue) }
    Column(Modifier.heightIn(max = 280.dp).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (item in console.history) {
            Text((if (item.termux) "termux" else "android") + " $ " + item.command,
                color = Amber, fontFamily = FontFamily.Monospace)
            Output(item.output)
            item.report.changes?.let { ChangesPanel(it) }
        }
    }
    OutlinedTextField(console.draft, { console.draft = it.take(8192) }, Modifier.fillMaxWidth().testTag("command"),
        label = { Text(stringResource(R.string.command)) }, placeholder = { Text("pwd && ls -la") }, maxLines = 5)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = settings) { Text(stringResource(R.string.environment)) }
        Button(enabled = console.busy || console.draft.isNotBlank(), onClick = {
            if (console.runningTool) stopTool()
            else if (console.busy) console.cancel()
            else {
                console.run(console.draft, s.shell, prefs.commandTimeout, root = s.root)
                console.draft = ""
            }
        }) { Text(if (!console.busy) stringResource(R.string.execute) else if (s.shell) stringResource(R.string.stop_waiting) else stringResource(R.string.stop)) }
    }
}

@Composable fun Approval(cmd: Command, vm: ChatViewModel) {
    val console = vm.console
    val result = console.reviewed?.takeIf { it.first == cmd.id }?.second
    fun stop() { vm.execute(Request.Stop) }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (result == null) stringResource(R.string.run_question) else stringResource(R.string.send_question)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (cmd.termux) stringResource(R.string.termux_home) else stringResource(R.string.android_rights), color = Amber)
                if (cmd.root.isNotEmpty()) Text(cmd.root, color = Mint)
                Text(cmd.server, color = Secondary)
                Text(stringResource(R.string.step_position, cmd.step, cmd.position, cmd.batch), color = Muted)
                Spacer(Modifier.height(12.dp))
                Output(cmd.text)
                if (result != null) {
                    Hint(stringResource(R.string.review_output))
                    Output(result.output)
                    result.report.changes?.let { ChangesPanel(it) }
                } else Hint(stringResource(R.string.review_command))
            }
        },
        dismissButton = { TextButton(onClick = ::stop) { Text(stringResource(R.string.end_request)) } },
        confirmButton = {
            Button(enabled = !console.busy, onClick = {
                if (result == null) console.run(cmd.text, cmd.termux, cmd.timeout, cmd)
                else vm.execute(Request.ToolResult(cmd.id, result.output))
            }) { Text(if (console.busy) stringResource(R.string.running) else if (result == null) stringResource(R.string.run) else stringResource(R.string.send)) }
        },
    )
}

@Composable fun CommandCheckpoint(cmd: Command, reason: Int, vm: ChatViewModel) {
    AlertDialog(onDismissRequest = {},
        title = { Text(stringResource(R.string.paused)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(reason, cmd.step - 1))
                Hint(stringResource(R.string.step_position, cmd.step, cmd.position, cmd.batch))
                Output(cmd.text)
                Hint(stringResource(R.string.resume_hint))
            }
        },
        dismissButton = { TextButton(onClick = { vm.execute(Request.Stop) }) { Text(stringResource(R.string.stop)) } },
        confirmButton = { Button(onClick = { vm.commands.resume(cmd) }) { Text(stringResource(R.string.resume_turn)) } })
}
