package dev.duskcode.app

import androidx.compose.ui.res.stringResource

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.duskcode.app.terminal.Termux
import dev.duskcode.bridge.*
import kotlinx.coroutines.*

@Composable fun Models(endpoint: String, key: String?, vm: ChatViewModel, select: (String) -> Unit) {
    val context = LocalContext.current
    androidx.compose.runtime.key(endpoint, key) {
        val scope = rememberCoroutineScope()
        var choices by remember { mutableStateOf(emptyList<ModelInfo>()) }
        var status by remember { mutableStateOf("") }
        var loading by remember { mutableStateOf(false) }
        TextButton(enabled = !loading && endpoint.isNotBlank(), onClick = {
            scope.launch {
                loading = true
                status = context.uiString(R.string.checking)
                try {
                    choices = vm.models(endpoint, key)
                    status = context.uiString(R.string.models_count, choices.size)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    status = e.message.orEmpty()
                } finally { loading = false }
            }
        }) { Text(stringResource(R.string.load_models)) }
        if (status.isNotEmpty()) Hint(context.diagnostic(status))
        if (choices.isNotEmpty()) {
            var query by remember { mutableStateOf("") }
            if (choices.size > 6) Field(stringResource(R.string.find_model), query) { query = it }
            Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                choices.filter { it.id.contains(query, true) }.forEach { model ->
                    Option(R.drawable.cpu, model.id, hint = model.limit?.let { stringResource(R.string.model_window, it) }) { select(model.id); choices = emptyList(); status = "" }
                }
            }
        }
    }
}

@Composable private fun TermuxAccess() {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(Termux.granted(context)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LifecycleResumeEffect(Unit) {
        granted = Termux.granted(context)
        onPauseOrDispose {}
    }
    if (!Termux.installed(context)) {
        Hint(stringResource(R.string.termux_missing))
    } else {
        Hint(stringResource(R.string.termux_setup))
        if (!granted) {
            TextButton(onClick = { permission.launch(Termux.permission) }) { Text(stringResource(R.string.request_termux)) }
            TextButton(onClick = {
                context.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}")))
            }) { Text(stringResource(R.string.android_permissions)) }
        } else Text(stringResource(R.string.android_granted), color = Mint)
    }
}

@Composable private fun Segment(labels: List<String>, current: Int, choose: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).padding(4.dp)) {
        labels.forEachIndexed { index, label ->
            val selected = index == current
            Surface(onClick = { choose(index) }, modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp), color = if (selected) Raised else Color.Transparent) {
                Box(Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                    Text(label, color = if (selected) Amber else Secondary, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable fun SettingsPanel(s: Snapshot, vm: ChatViewModel, connect: Boolean, close: () -> Unit) {
    var prefs by remember { mutableStateOf(s.settings) }
    var remote by remember { mutableStateOf(s.remote || connect) }
    var key by remember { mutableStateOf<String?>(null) }
    var steps by remember { mutableStateOf(prefs.steps.toString()) }
    var output by remember { mutableStateOf(prefs.outputLimit.toString()) }
    var expanded by remember { mutableIntStateOf(if (connect) 1 else -1) }
    val activity = androidx.activity.compose.LocalActivity.current
    var language by remember { mutableStateOf(activity?.let { AppLanguage.current(it) }.orEmpty()) }
    val sections = listOf(
        R.drawable.magnifying_glass to stringResource(R.string.appearance),
        R.drawable.globe to stringResource(R.string.provider_model),
        R.drawable.pencil to stringResource(R.string.system_prompt),
        R.drawable.gauge to stringResource(R.string.limits),
        R.drawable.terminal_window to stringResource(R.string.terminal_tools),
    )
    sections.forEachIndexed { index, (icon, label) ->
        val hint = when (index) {
            0 -> stringResource(R.string.chat_zoom, prefs.zoom)
            1 -> if (remote) prefs.remoteModel.ifEmpty { "Chat Completions" } else stringResource(R.string.disconnected)
            2 -> if (prefs.prompt.isEmpty()) stringResource(R.string.disabled) else stringResource(R.string.characters, prefs.prompt.length)
            3 -> stringResource(R.string.auto_context)
            else -> (if (prefs.termux) "Termux" else "Android") + (if (prefs.terminalTool) " · ${stringResource(vm.commands.mode.title)}" else stringResource(R.string.manual_suffix))
        }
        Option(icon, label, color = if (expanded == index) Amber else Ink, hint = hint) {
            expanded = if (expanded == index) -1 else index
        }
        AnimatedVisibility(expanded == index) {
            Column(Modifier.fillMaxWidth().padding(6.dp)) {
                when (index) {
                    0 -> {
                        Section(stringResource(R.string.language))
                        Segment(listOf(stringResource(R.string.system_language), "English", stringResource(R.string.language_ru)),
                            AppLanguage.tags.indexOf(language)) { language = AppLanguage.tags[it] }
                        Section(stringResource(R.string.text_size))
                        val presets = listOf(82, 100, 125)
                        Segment(listOf(stringResource(R.string.small), stringResource(R.string.medium), stringResource(R.string.large)), presets.indexOf(prefs.zoom)) {
                            prefs = prefs.copy(zoom = presets[it])
                        }
                        Text(stringResource(R.string.sample_message), Modifier.padding(10.dp), fontSize = (16 * prefs.zoom / 100f).sp)
                        Hint(stringResource(R.string.zoom_hint))
                        Toggle(stringResource(R.string.wrap), prefs.wrapCode) { prefs = prefs.copy(wrapCode = it) }
                    }
                    1 -> {
                        Toggle(stringResource(R.string.custom_provider), remote) { remote = it }
                        if (remote) {
                            Field("Base URL · https://…/v1", prefs.endpoint, type = KeyboardType.Uri) {
                                if (prefs.endpoint != it.trim()) key = null
                                prefs = prefs.copy(endpoint = it.trim())
                            }
                            Field(stringResource(R.string.model_id), prefs.remoteModel) { prefs = prefs.copy(remoteModel = it.trim()) }
                            Field(if (key == null && s.hasKey && prefs.endpoint == s.settings.endpoint) stringResource(R.string.key_memory) else stringResource(R.string.api_key),
                                key.orEmpty(), type = KeyboardType.Password) { key = it }
                            Toggle(stringResource(R.string.remember_provider), prefs.rememberProvider) { prefs = prefs.copy(rememberProvider = it) }
                            if (prefs.rememberProvider) Hint(stringResource(R.string.key_stored))
                            else Hint(stringResource(R.string.key_temporary))
                            Hint(stringResource(R.string.provider_disclosure))
                            Models(prefs.endpoint, key, vm) { prefs = prefs.copy(remoteModel = it) }
                            Toggle(stringResource(R.string.stream), prefs.stream) { prefs = prefs.copy(stream = it) }
                            Toggle(stringResource(R.string.send_effort), prefs.sendEffort) { prefs = prefs.copy(sendEffort = it) }
                        } else Hint(stringResource(R.string.offline_hint))
                    }
                    2 -> {
                        Field(stringResource(R.string.system_instruction), prefs.prompt, multiline = true) { prefs = prefs.copy(prompt = it) }
                        Hint(stringResource(R.string.prompt_scope))
                    }
                    3 -> {
                        Hint(stringResource(R.string.auto_limit) + if (prefs.remoteModel == s.settings.remoteModel && prefs.endpoint == s.settings.endpoint) prefs.windowDescription() else stringResource(R.string.after_save))
                        Field(stringResource(R.string.output_limit), output, type = KeyboardType.Number) { output = it.filter(Char::isDigit).take(7) }
                        Hint(stringResource(R.string.server_wait, prefs.timeout))
                        Slider(prefs.timeout.toFloat(), { prefs = prefs.copy(timeout = it.toInt()) }, valueRange = 5f..600f)
                    }
                    4 -> {
                        Segment(listOf("Android", "Termux"), if (prefs.termux) 1 else 0) { prefs = prefs.copy(termux = it == 1) }
                        s.project?.let { Hint(stringResource(R.string.project_override, it.name, if (s.shell) "Termux" else "Android")) }
                        if (prefs.termux || s.project?.termux == true) TermuxAccess()
                        else Hint(stringResource(R.string.android_shell))
                        Toggle(stringResource(R.string.allow_tools), prefs.terminalTool) { prefs = prefs.copy(terminalTool = it) }
                        Hint(stringResource(R.string.permissions_path))
                        Field(stringResource(R.string.command_budget), steps, type = KeyboardType.Number) {
                            steps = it.filter { digit -> digit in '0'..'9' }.take(6)
                        }
                        Segment(listOf("100", "500", stringResource(R.string.no_limit)),
                            listOf("100", "500", "0").indexOf(steps)) { steps = listOf("100", "500", "0")[it] }
                        Hint(stringResource(R.string.command_budget_hint))
                        val context = LocalContext.current
                        Option(R.drawable.gear_six, stringResource(R.string.agent_channel),
                            hint = stringResource(R.string.agent_hint)) {
                            context.startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName))
                        }
                        Hint(stringResource(R.string.command_wait, prefs.commandTimeout))
                        Slider(prefs.commandTimeout.toFloat(), { prefs = prefs.copy(commandTimeout = it.toInt()) }, valueRange = 1f..300f)
                        Option(R.drawable.cpu, stringResource(R.string.agent_battery),
                            hint = stringResource(R.string.agent_battery_hint)) {
                            context.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                ("package:" + context.packageName).toUri()))
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = Line)
    }
    Save(output.isNotEmpty() && steps.isNotEmpty()) {
        vm.execute(Request.Configure(prefs.copy(steps = steps.toInt(), outputLimit = output.toInt()), remote, key)) {
            close()
            activity?.let { AppLanguage.apply(it, language) }
        }
    }
}
