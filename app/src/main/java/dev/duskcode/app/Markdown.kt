package dev.duskcode.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.*
import dev.duskcode.app.terminal.Console
import dev.duskcode.bridge.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.conflate

// Bound the history kept in RAM while scrolling. Stream partials are never cached.
internal class MarkdownCache : android.util.LruCache<String, List<MarkdownBlock>>(180_000) {
    override fun sizeOf(key: String, value: List<MarkdownBlock>) = key.length + value.size * 32 + 1
}

@Composable internal fun ResponseText(
    raw: String, settings: Settings, console: Console, streaming: Boolean = false, cache: MarkdownCache? = null, project: Project? = null,
) {
    val latest by rememberUpdatedState(raw)
    // Keep the previous rendered frame during streaming. Skip superseded partials
    // without cancelling an active JNI call on every token or pinch.
    val initial = remember { cache?.get(raw) }
    val blocks by produceState(initial) {
        val bridge = Bridge()
        snapshotFlow { latest }.conflate().collect { source ->
            value = try {
                cache?.get(source) ?: bridge.markdown(source).also { cache?.put(source, it) }
            }
            catch (e: Exception) {
                if (e is CancellationException) throw e
                emptyList()
            }
        }
    }
    Column(Modifier.fillMaxWidth().testTag("markdown"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (blocks.isNullOrEmpty()) {
            SelectionContainer { Text(raw, fontSize = 16.sp, lineHeight = 23.sp) }
        }
        for (block in blocks.orEmpty()) {
            val quote = if (!block.quote) Modifier else Modifier
                .drawBehind { drawLine(Iris, Offset.Zero, Offset(0f, size.height), 4.dp.toPx()) }
                .padding(start = 12.dp)
            Row(Modifier.fillMaxWidth().padding(start = (block.indent * 14).dp).then(quote)) {
                if (block.marker.isNotEmpty()) {
                    Text(block.marker, Modifier.padding(end = 8.dp), color = if (block.marker == "☑") Mint else Iris,
                        fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 23.sp)
                }
                when (block.kind) {
                    "rule" -> HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Line)
                    "code" -> CodeCard(block, settings, console, streaming, project)
                    "table" -> MarkdownTable(block.rows)
                    else -> {
                        val size = when (block.level) { 1 -> 24; 2 -> 21; 3 -> 19; else -> 16 }
                        SelectionContainer {
                            Text(remember(block.runs) { styled(block.runs) },
                                fontSize = size.sp, lineHeight = (size + 7).sp,
                                color = if (block.quote) Secondary else Ink,
                                fontWeight = if (block.level > 0) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
            }
        }
    }
}

internal fun styled(runs: List<MarkdownRun>): AnnotatedString = buildAnnotatedString {
    for (run in runs) {
        val start = length
        append(run.text)
        val decoration = when {
            run.link != null && run.strike -> TextDecoration.combine(listOf(TextDecoration.LineThrough, TextDecoration.Underline))
            run.link != null -> TextDecoration.Underline
            run.strike -> TextDecoration.LineThrough
            else -> null
        }
        addStyle(SpanStyle(
            fontWeight = if (run.bold) FontWeight.Bold else null,
            fontStyle = if (run.italic) FontStyle.Italic else null,
            textDecoration = decoration,
            fontFamily = if (run.code) FontFamily.Monospace else null,
            fontSize = if (run.code) 0.91.em else TextUnit.Unspecified,
            color = when { run.code -> Amber; run.link != null -> Iris; else -> androidx.compose.ui.graphics.Color.Unspecified },
        ), start, length)
        run.link?.let { addLink(LinkAnnotation.Url(it), start, length) }
    }
}

@Composable private fun MarkdownTable(rows: List<List<List<MarkdownRun>>>) {
    val widths = remember(rows) {
        List(rows.maxOfOrNull { it.size } ?: 0) { col ->
            val chars = rows.maxOf { row -> row.getOrNull(col)?.sumOf { it.text.length } ?: 0 }
            (chars.coerceIn(7, 26) * 8 + 28).dp
        }
    }
    SelectionContainer {
        Column(Modifier.clip(RoundedCornerShape(10.dp)).background(Panel).horizontalScroll(rememberScrollState())) {
            rows.forEachIndexed { i, cells ->
                Row(Modifier.background(if (i == 0) Raised else if (i % 2 == 0) SurfaceColor else Panel)) {
                    cells.forEachIndexed { col, runs ->
                        Text(remember(runs) { styled(runs) }, Modifier.width(widths[col]).padding(10.dp, 8.dp),
                            fontSize = 14.sp, lineHeight = 20.sp,
                            fontWeight = if (i == 0) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
    }
}

private val shells = setOf("sh", "bash", "shell", "zsh", "console", "fish")

@Composable private fun CodeCard(block: MarkdownBlock, settings: Settings, console: Console, streaming: Boolean, project: Project?) {
    val termux = project?.termux ?: settings.termux
    val code = remember(block.runs) { block.runs.joinToString("") { it.text }.removeSuffix("\n") }
    val lang = block.language.ifBlank { "code" }
    var wrap by rememberSaveable(settings.wrapCode) { mutableStateOf(settings.wrapCode) }
    var open by rememberSaveable { mutableStateOf(true) }
    var confirm by remember(code) { mutableStateOf(false) }
    var result by remember(code) { mutableStateOf<String?>(null) }
    var running by remember(code) { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(Panel).border(1.dp, Line, shape)) {
        Row(Modifier.fillMaxWidth().background(SurfaceColor).padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clickable { open = !open }.heightIn(min = 44.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(if (open) R.drawable.caret_down else R.drawable.caret_right, 15, Muted)
                Text(lang, Modifier.padding(start = 5.dp), maxLines = 1, fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp, color = Secondary)
            }
            if (!streaming && lang.lowercase() in shells && code.isNotBlank() && code.length <= 8192) {
                IconButton(onClick = { confirm = true }, enabled = !console.busy) {
                    Icon(androidx.compose.ui.res.painterResource(R.drawable.play),
                        stringResource(R.string.run_block), Modifier.size(19.dp),
                        tint = if (console.busy) Muted else Mint)
                }
            }
            Action(R.drawable.wrap, stringResource(R.string.wrap), if (wrap) Amber else Muted) { wrap = !wrap }
            CopyButton(code, stringResource(R.string.copy_code))
        }
        if (open) SelectionContainer {
            Text(remember(code) { highlight(code) },
                (if (wrap) Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState())).padding(14.dp),
                fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 21.sp)
        }
        if (running && console.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = { console.cancel() }) {
                Text(stringResource(if (termux) R.string.stop_waiting else R.string.stop))
            }
        }
        result?.let { output ->
            HorizontalDivider(color = Line)
            SelectionContainer {
                Text(output, Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                    fontFamily = FontFamily.Monospace, color = Mint, fontSize = 13.sp)
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.run_question)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (termux) "Termux · bash" else "Android · sh", color = Amber)
                project?.let { Text(it.path, color = Mint) }
                SelectionContainer { Text(code, Modifier.padding(vertical = 12.dp), fontFamily = FontFamily.Monospace) }
                Hint(stringResource(R.string.review_command))
            }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            Button(enabled = !console.busy, onClick = {
                confirm = false
                running = true
                result = null
                console.run(code, termux, settings.commandTimeout, root = project?.path.orEmpty(), onFinish = {
                    running = false
                    result = it?.output
                })
            }) { Text(stringResource(R.string.run)) }
        }
    )
}
