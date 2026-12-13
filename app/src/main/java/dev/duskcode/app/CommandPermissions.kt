package dev.duskcode.app

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import dev.duskcode.app.terminal.CommandGate
import dev.duskcode.app.terminal.CommandMode
import dev.duskcode.bridge.Snapshot

@Composable fun CommandPermissions(s: Snapshot, gate: CommandGate, show: (Page?) -> Unit) {
    if (!s.remote || !s.settings.terminalTool) {
        if (gate.mode != CommandMode.Ask) {
            Option(null, stringResource(R.string.reset_permissions)) { gate.revoke(); show(null) }
        }
        Hint(stringResource(R.string.setup_tools))
        Option(R.drawable.gear_six, stringResource(R.string.settings)) { show(Page.Settings) }
        return
    }
    val shell = if (s.shell) "Termux" else "Android"
    val owner = if (s.shell) "Termux" else "Duskcode"
    var confirm by remember(s.active, s.settings.endpoint, s.model, shell, s.generating) {
        mutableStateOf<CommandMode?>(null)
    }
    Text("$shell · ${s.model}", color = Mint)
    Hint(stringResource(R.string.permissions_scope))
    Option(null, stringResource(CommandMode.Ask.title), selected = gate.mode == CommandMode.Ask,
        hint = stringResource(R.string.ask_hint)) {
        gate.revoke()
        show(null)
    }
    if (s.generating != null) {
        Hint(stringResource(R.string.wait_turn))
        return
    }
    Option(null, stringResource(CommandMode.Run.title), selected = gate.mode == CommandMode.Run,
        hint = stringResource(R.string.run_hint)) {
        if (gate.mode != CommandMode.Run) confirm = CommandMode.Run
    }
    Option(null, stringResource(CommandMode.Bypass.title), color = Red, selected = gate.mode == CommandMode.Bypass,
        hint = stringResource(R.string.bypass_hint)) {
        if (gate.mode != CommandMode.Bypass) confirm = CommandMode.Bypass
    }
    confirm?.let { choice ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(R.string.enable_mode, stringResource(choice.title))) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(s.settings.endpoint, color = Amber)
                    Hint(stringResource(R.string.permission_risks, owner))
                    Text(if (choice == CommandMode.Bypass)
                        stringResource(R.string.bypass_risks)
                    else stringResource(R.string.run_risks))
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = {
                Button(onClick = {
                    gate.choose(s, choice)
                    confirm = null
                    show(null)
                }) { Text(stringResource(R.string.enable_all)) }
            },
        )
    }
}
