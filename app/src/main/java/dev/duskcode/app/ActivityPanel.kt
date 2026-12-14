package dev.duskcode.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.duskcode.app.terminal.Console
import dev.duskcode.bridge.*

@Composable fun AgentActivity(message: Message, s: Snapshot, console: Console) {
    val cmd = s.command?.takeIf { it.message == message.id && s.generating == s.active }
    val steps = message.actions
    if (cmd == null && steps.isEmpty()) return
    val count = steps.size + if (cmd != null) 1 else 0
    val edits = steps.sumOf { it.report.changes?.files?.size ?: 0 }
    val failed = steps.count { it.stopped || it.report.code != 0 }
    var expanded by rememberSaveable(message.id) { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(shape).background(SurfaceColor)
        .border(1.dp, Line, shape).testTag("activity-${message.id}")) {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (cmd != null) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Iris)
            else Glyph(R.drawable.terminal_window, 18, if (failed > 0) Amber else Mint)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.agent_actions, count), fontWeight = FontWeight.Medium, fontSize = 14.sp)
                if (edits > 0 || failed > 0) Text(if (failed > 0) stringResource(R.string.action_summary, edits, failed) else stringResource(R.string.edit_count, edits),
                    color = if (failed > 0) Amber else Muted, fontSize = 12.sp)
            }
            Glyph(if (expanded) R.drawable.caret_down else R.drawable.caret_right, 16, Secondary)
        }
        if (expanded) {
            var visible by rememberSaveable { mutableIntStateOf(12) }
            if (visible < steps.size) TextButton(onClick = { visible += 12 }) {
                Text(stringResource(R.string.older_steps, steps.size - visible))
            }
            for (i in (steps.size - visible).coerceAtLeast(0) until steps.size) {
                key(i) { StepRow(i + 1, steps[i]) }
            }
        }
        if (cmd != null) {
            val status = when {
                console.reviewed?.first == cmd.id -> R.string.review_pending
                console.runningTool -> R.string.running
                else -> R.string.waiting_command
            }
            Text(stringResource(R.string.step_position, cmd.step, cmd.position, cmd.batch),
                Modifier.padding(12.dp, 4.dp), color = Muted, fontSize = 12.sp)
            Row(Modifier.fillMaxWidth().background(Panel).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(status), color = Iris, fontSize = 13.sp)
                Text(cmd.text, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            }
        }
    }
}

@Composable private fun StepRow(index: Int, step: ActivityStep) {
    var open by rememberSaveable { mutableStateOf(false) }
    val report = step.report
    val status = when {
        step.stopped -> stringResource(R.string.core_stopped)
        report.code == null -> stringResource(R.string.error)
        else -> stringResource(R.string.exit_code, report.code!!)
    }
    HorizontalDivider(color = Line)
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Glyph(if (open) R.drawable.caret_down else R.drawable.caret_right, 14, Muted)
            Column(Modifier.weight(1f)) {
                Text("$index  " + step.command.lineSequence().first(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                Text((if (step.termux) "Termux" else "Android") + " · " + status + " · " + duration(report.elapsed),
                    color = if (report.code == 0 && !step.stopped) Mint else Amber, fontSize = 12.sp)
            }
        }
        if (open) {
            if (step.path.isNotEmpty()) Text(step.path, color = Secondary, fontSize = 13.sp)
            Output(step.command)
            if (step.output.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Box(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) { Output(step.output) }
            }
            Spacer(Modifier.height(8.dp))
        }
        report.changes?.let { ChangesPanel(it) }
    }
}

@Composable fun ChangesPanel(changes: Changes) {
    for (file in changes.files) FilePatch(file)
    if (changes.partial) Hint(stringResource(R.string.diff_partial))
}

@Composable private fun FilePatch(file: FileDiff) {
    var expanded by rememberSaveable(file.path) { mutableStateOf(false) }
    var full by remember(file.patch) { mutableStateOf(false) }
    val kind = when (file.kind) {
        "added" -> R.string.file_added
        "deleted" -> R.string.file_deleted
        else -> R.string.file_modified
    }
    Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Glyph(if (expanded) R.drawable.caret_down else R.drawable.caret_right, 14, Secondary)
        Column(Modifier.weight(1f)) {
            Text(file.path, maxLines = if (expanded) 6 else 1, overflow = TextOverflow.Ellipsis,
                fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            Text(stringResource(kind), color = Muted, fontSize = 12.sp)
        }
        Text("+${file.added}", color = Mint, fontSize = 13.sp)
        Text("−${file.removed}", color = Red, fontSize = 13.sp)
    }
    if (!expanded) return
    val lines = remember(file.patch) { file.patch.trimEnd('\n').lines() }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Panel)) {
        Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Diff", Modifier.weight(1f), color = Secondary)
            CopyButton(file.patch, stringResource(R.string.copy_diff))
        }
        SelectionContainer {
            Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState())) {
                for (line in if (full) lines else lines.take(14)) {
                    val color = when (line.firstOrNull()) {
                        '+' -> Mint
                        '-' -> Red
                        '@' -> Iris
                        else -> Secondary
                    }
                    Text(line, Modifier.background(color.copy(.07f)).padding(8.dp, 1.dp),
                        color = color, fontSize = 13.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
        if (lines.size > 14) TextButton(onClick = { full = !full }) {
            Text(stringResource(if (full) R.string.fold_diff else R.string.show_all))
        }
        if (file.truncated) Hint(stringResource(R.string.diff_truncated))
    }
}

@Composable fun ChangeHistory(s: Snapshot) {
    val steps = remember(s.messages) {
        s.messages.flatMap { it.actions }.withIndex().filter {
            val changes = it.value.report.changes
            changes != null && (changes.files.isNotEmpty() || changes.partial)
        }.asReversed()
    }
    Hint(stringResource(R.string.changes_hint))
    if (steps.isEmpty()) Hint(stringResource(R.string.no_changes))
    else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
        itemsIndexed(steps, key = { _, step -> step.index }) { _, step -> StepRow(step.index + 1, step.value) }
    }
}
