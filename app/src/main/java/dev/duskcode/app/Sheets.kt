package dev.duskcode.app

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.duskcode.bridge.*
import java.util.*

@Composable fun Section(title: String) {
    Text(title, Modifier.padding(start = 8.dp, top = 14.dp, bottom = 8.dp),
        fontSize = 13.sp, color = Muted, fontWeight = FontWeight.Medium)
}

@Composable fun Option(
    icon: Int?, title: String, color: Color = Ink, selected: Boolean = false,
    hint: String? = null, modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(if (selected) Amber.copy(.12f) else Color.Transparent)
        .clickable(onClick = onClick).heightIn(min = 52.dp).padding(12.dp, 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (icon != null) Glyph(icon, 21, if (selected) Amber else color)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, color = if (selected) Amber else color, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (hint != null) Text(hint, color = Muted, fontSize = 13.sp)
        }
        if (selected) Glyph(R.drawable.check, 19, Amber)
    }
}

@Composable fun Sheet(page: Page, s: Snapshot, vm: ChatViewModel, jump: (Int) -> Unit, show: (Page?) -> Unit) {
    val title = when (page) {
        Page.Projects -> stringResource(R.string.projects)
        Page.Changes -> stringResource(R.string.changes)
        Page.Navigator -> stringResource(R.string.navigator)
        Page.Model -> stringResource(R.string.model)
        Page.Effort -> stringResource(R.string.effort)
        Page.Context -> stringResource(R.string.context)
        Page.Settings, Page.Provider -> stringResource(R.string.settings)
        Page.Chat -> s.title
        Page.Rename -> stringResource(R.string.chat_title)
        Page.Delete -> stringResource(R.string.delete_question)
        Page.Prompts -> stringResource(R.string.examples)
        Page.Terminal -> stringResource(R.string.terminal)
        Page.Permissions -> stringResource(R.string.permissions)
    }
    fun run(request: Request) = vm.execute(request) { show(null) }
    @Composable fun permissions() {
        Option(R.drawable.terminal_window, stringResource(R.string.permissions), hint = stringResource(vm.commands.mode.title)) {
            show(Page.Permissions)
        }
    }
    key(page) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, bottom = 24.dp)) {
            Text(title, Modifier.padding(start = 6.dp, bottom = 16.dp), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            when (page) {
                Page.Navigator -> MessageIndex(s) { index ->
                    show(null)
                    jump(index)
                }
                Page.Model -> {
                    if (s.remote) {
                        Option(R.drawable.globe, s.model, selected = true, hint = "Chat Completions") { show(Page.Settings) }
                        Models(s.settings.endpoint, null, vm) { model ->
                            run(Request.Configure(s.settings.copy(remoteModel = model), true))
                        }
                    }
                    HorizontalDivider(color = Line)
                    Option(R.drawable.gear_six, stringResource(R.string.setup_provider)) { show(Page.Provider) }
                }
                Page.Effort -> {
                    for (effort in listOf("low", "medium", "high", "xhigh", "max")) {
                        Option(R.drawable.gauge, effort.replaceFirstChar { it.uppercase() },
                            selected = s.settings.effort == effort) {
                            run(Request.Configure(s.settings.copy(effort = effort), s.remote))
                        }
                    }
                    if (s.remote && !s.settings.sendEffort) Hint(stringResource(R.string.effort_disabled))
                }
                Page.Context -> ContextPanel(s, vm, ::run)
                Page.Projects -> Projects(s, vm, show)
                Page.Changes -> ChangeHistory(s)
                Page.Settings, Page.Provider -> SettingsPanel(s, vm, page == Page.Provider) { show(null) }
                Page.Permissions -> CommandPermissions(s, vm.commands, show)
                Page.Terminal -> {
                    permissions()
                    TerminalPanel(s, vm.console, { vm.execute(Request.Stop) }) { show(Page.Settings) }
                }
                Page.Chat -> {
                    Option(R.drawable.folder, stringResource(R.string.projects), hint = s.project?.name) { show(Page.Projects) }
                    Option(R.drawable.diff, stringResource(R.string.changes)) { show(Page.Changes) }
                    if (s.messages.isNotEmpty()) {
                        Option(R.drawable.magnifying_glass, stringResource(R.string.navigator)) { show(Page.Navigator) }
                    }
                    permissions()
                    Option(R.drawable.pencil, stringResource(R.string.rename)) { show(Page.Rename) }
                    Option(R.drawable.gear_six, stringResource(R.string.settings)) { show(Page.Settings) }
                    Option(R.drawable.trash, stringResource(R.string.delete), Red) { show(Page.Delete) }
                }
                Page.Rename -> {
                    val initial = s.title
                    var text by remember { mutableStateOf(initial) }
                    Field(stringResource(R.string.title), text) { text = it.take(80) }
                    Save(text.isNotBlank()) { run(Request.Rename(text)) }
                }
                Page.Delete -> {
                    Text(stringResource(R.string.delete_hint, s.title))
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { show(null) }) { Text(stringResource(R.string.cancel)) }
                        TextButton(onClick = { run(Request.Delete) }) { Text(stringResource(R.string.delete_chat), color = Red) }
                    }
                }
                Page.Prompts -> {
                    for (text in listOf(stringResource(R.string.example_button), stringResource(R.string.example_plan), stringResource(R.string.example_pwd))) {
                        Option(R.drawable.terminal_window, text) {
                            vm.edit(listOf(vm.draft, text).filter { it.isNotBlank() }.joinToString("\n"))
                            show(null)
                        }
                    }
                }
            }
        }
    }
}

@Composable fun Settings.windowDescription() = when {
    autoLimit <= 0 -> stringResource(R.string.window_unknown)
    limitSource == "family" -> stringResource(R.string.window_estimate, autoLimit.pretty())
    else -> stringResource(R.string.server_limit, autoLimit.pretty())
}

private fun Int.pretty() = String.format(Locale.US, "%,d", this).replace(',', ' ')

@Composable private fun ContextPanel(s: Snapshot, vm: ChatViewModel, run: (Request) -> Unit) {
    val usage = vm.estimate ?: s.usage
    val parts = listOf(
        Triple(stringResource(R.string.system_instruction), usage.system, Amber),
        Triple(stringResource(R.string.tools), usage.tools, Mint),
        Triple("MCP", usage.mcp, Muted),
        Triple(stringResource(R.string.history), usage.history, Iris),
        Triple(stringResource(R.string.project_instructions), usage.project, Mint),
        Triple(stringResource(R.string.chat_notes), usage.note, Amber),
        Triple(stringResource(R.string.tool_results), usage.live, Secondary),
        Triple(stringResource(R.string.draft), usage.draft, Red),
    )
    val total = usage.total
    Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(total.pretty(), fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = if (s.settings.autoLimit > 0 && total > s.settings.autoLimit) Red else Ink)
        Text(if (s.settings.autoLimit > 0) stringResource(R.string.tokens_limit, s.settings.autoLimit.pretty()) else stringResource(R.string.tokens), color = Secondary)
    }
    Row(Modifier.testTag("usageBar").padding(6.dp, 18.dp).fillMaxWidth().height(10.dp).clip(CircleShape).background(Raised)) {
        for ((_, value, color) in parts) {
            if (value > 0) Spacer(Modifier.weight(value.toFloat()).fillMaxHeight().background(color))
        }
    }
    for ((label, count, color) in parts) {
        Row(Modifier.fillMaxWidth().padding(6.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).background(color, CircleShape))
            Text(label, Modifier.weight(1f).padding(start = 10.dp))
            Text(count.pretty(), color = Secondary)
        }
    }
    Hint(s.settings.windowDescription())
    if (s.settings.autoLimit > 0) {
        val free = s.settings.autoLimit - total - usage.reserve
        Text(stringResource(R.string.tokens_available, free.pretty(), usage.reserve.pretty()),
            color = if (free < 0) Red else Mint, fontSize = 14.sp)
    }
    Hint(stringResource(R.string.context_selection, usage.omitted, usage.pinned))
    val meter = s.messages.lastOrNull { it.role == "assistant" }?.detail?.takeIf { it.startsWith("dusk.meter:") }?.split(':', limit = 4)
    if (meter?.size == 4) Hint(stringResource(R.string.reported_usage, meter[1], meter[2]))
    var policy by remember(s.active, s.policy) { mutableStateOf(s.policy) }
    Section(stringResource(R.string.context_history))
    listOf(0, 10, 3, -1).forEach { turns ->
        val title = when (turns) {
            0 -> stringResource(R.string.all_history)
            -1 -> stringResource(R.string.pins_only)
            else -> stringResource(R.string.last_turns, turns)
        }
        Option(null, title, selected = policy.turns == turns) { policy = policy.copy(turns = turns) }
    }
    Toggle(stringResource(R.string.auto_trim), policy.threshold > 0) {
        policy = policy.copy(threshold = if (it) 85 else 0)
    }
    if (policy.threshold > 0) {
        Hint(stringResource(R.string.trim_at, policy.threshold))
        Slider(policy.threshold.toFloat(), { policy = policy.copy(threshold = it.toInt()) },
            valueRange = 50f..95f, steps = 8)
    }
    ContextSummary(s, vm, policy) { policy = it }
    Field(stringResource(R.string.chat_notes), policy.note, multiline = true) { policy = policy.copy(note = it.take(12000)) }
    Hint(stringResource(R.string.context_policy_hint))
    Save(policy != s.policy) { run(Request.Context(s.active, policy)) }
    Hint(stringResource(R.string.context_hint))
}

@Composable fun Hint(text: String) {
    Text(text, Modifier.padding(6.dp, 10.dp), color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
}

@Composable fun Field(
    label: String, value: String, multiline: Boolean = false,
    type: KeyboardType = KeyboardType.Text, edit: (String) -> Unit,
) {
    OutlinedTextField(value, edit, Modifier.fillMaxWidth().padding(vertical = 5.dp),
        label = { Text(label) }, singleLine = !multiline, maxLines = if (multiline) 6 else 1,
        shape = RoundedCornerShape(14.dp), keyboardOptions = KeyboardOptions(keyboardType = type),
        visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation() else VisualTransformation.None)
}

@Composable fun Toggle(title: String, enabled: Boolean, update: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { update(!enabled) }.padding(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 15.sp)
        Switch(enabled, onCheckedChange = null)
    }
}

@Composable fun Save(enabled: Boolean, click: () -> Unit) {
    Button(onClick = click, enabled = enabled, modifier = Modifier.padding(top = 16.dp).fillMaxWidth().height(50.dp)) {
        Text(stringResource(R.string.save))
    }
}
