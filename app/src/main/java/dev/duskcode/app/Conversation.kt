package dev.duskcode.app

import androidx.compose.ui.res.stringResource

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import dev.duskcode.bridge.*
import kotlinx.coroutines.launch
import java.time.LocalTime

@Composable fun Conversation(s: Snapshot, modifier: Modifier, list: LazyListState, vm: ChatViewModel) {
    val generating = s.generating == s.active
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (s.messages.isEmpty()) {
            Welcome()
            return@Box
        }
        val scope = rememberCoroutineScope()
        val cache = remember(s.active) { MarkdownCache() }
        val pinching by rememberUpdatedState(LocalPinching.current)
        val bottom = s.messages.size + if (generating) 1 else 0
        // Stay pinned unless the reader has scrolled up to an earlier turn.
        var follow by remember { mutableStateOf(true) }
        LaunchedEffect(list) {
            snapshotFlow { list.isScrollInProgress to list.canScrollForward }.collect { (moving, more) ->
                if (moving || !more) follow = !more
            }
        }
        val viewportEnd by remember(list) { derivedStateOf { list.layoutInfo.viewportEndOffset } }
        // A parsed reply can be taller than the provisional text. Follow only
        // while the reader is at the end, including the final streaming frame.
        LaunchedEffect(list, bottom) {
            snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull { it.index == bottom - 1 }?.size }
                .collect { if (it != null && follow && !pinching && list.canScrollForward && !list.isScrollInProgress) list.scrollToItem(bottom) }
        }
        LaunchedEffect(bottom, s.partial, viewportEnd) {
            if (!pinching && (follow || s.messages.last().role == "user" && s.partial.isBlank() && generating)) {
                list.scrollToItem(bottom)
            }
        }
        LazyColumn(state = list, modifier = Modifier.testTag("messages").fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp)) {
            items(s.messages, key = { it.id }) { message ->
                if (message.role == "user") {
                    val shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)
                    Row(Modifier.fillMaxWidth().padding(start = 32.dp),
                        horizontalArrangement = Arrangement.End) {
                        SelectionContainer {
                            Text(message.content, Modifier.background(Amber.copy(.09f), shape)
                                .border(1.dp, Amber.copy(.16f), shape).padding(15.dp, 11.dp),
                                fontSize = 16.sp, lineHeight = 23.sp)
                        }
                    }
                } else {
                    Answer(message, s, vm, cache)
                }
                MessageActions(message, s, vm)
                if (message.role == "user") AgentActivity(message, s, vm.console)
            }
            if (generating) item {
                if (s.partial.isEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = Iris, strokeWidth = 2.dp)
                        Text(stringResource(R.string.responding, duration(s.elapsed)), Modifier.padding(start = 10.dp), color = Muted, fontSize = 14.sp)
                    }
                } else {
                    Speaker(s.elapsed, true)
                    ResponseText(s.partial, s.settings, vm.console, streaming = true, project = s.project)
                }
            }
            item { Spacer(Modifier.height(4.dp)) }
        }
        AnimatedVisibility(!follow && list.canScrollForward, Modifier.align(Alignment.BottomCenter)) {
            Surface(Modifier.padding(8.dp), shape = CircleShape, color = Raised, shadowElevation = 4.dp) {
                Action(R.drawable.arrow_down, stringResource(R.string.jump_latest)) {
                    scope.launch { list.animateScrollToItem(bottom); follow = true }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun Welcome() {
    if (WindowInsets.isImeVisible) {
        Brand()
        return
    }
    val greeting = when (remember { LocalTime.now().hour }) {
            in 5..10 -> stringResource(R.string.morning)
            in 11..16 -> stringResource(R.string.afternoon)
            in 17..21 -> stringResource(R.string.evening)
            else -> stringResource(R.string.night)
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Image(painterResource(R.drawable.mark), null, Modifier.size(52.dp))
        Spacer(Modifier.height(20.dp))
        Text(greeting, textAlign = TextAlign.Center, fontFamily = FontFamily.Serif,
            fontStyle = FontStyle.Italic, fontSize = 32.sp, lineHeight = 40.sp)
        Spacer(Modifier.height(14.dp))
        Text(stringResource(R.string.welcome), color = Muted,
            textAlign = TextAlign.Center, fontSize = 14.sp, lineHeight = 21.sp)
    }
}

@Composable internal fun duration(ms: Long): String = if (ms < 60000) {
    stringResource(R.string.seconds, ms / 1000, ms / 100 % 10)
} else stringResource(R.string.minutes, ms / 60000, ms / 1000 % 60)

@Composable private fun Speaker(elapsed: Long?, running: Boolean = false) {
    Row(Modifier.heightIn(min = 42.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.mark), null, Modifier.size(23.dp))
        Text(if (elapsed == null) stringResource(R.string.untimed) else if (running) stringResource(R.string.responding, duration(elapsed)) else stringResource(R.string.took, duration(elapsed)), Modifier.padding(horizontal = 8.dp), color = Iris,
            fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

@Composable private fun Answer(message: Message, s: Snapshot, vm: ChatViewModel, cache: MarkdownCache) {
    var expanded by remember(message) { mutableStateOf(false) }
    val angle by animateFloatAsState(if (expanded) 90f else 0f, tween(180))
    Row(Modifier.testTag("detail").clip(RoundedCornerShape(8.dp)).clickable { expanded = !expanded }
        .heightIn(min = 42.dp), verticalAlignment = Alignment.CenterVertically) {
        Speaker(message.elapsed)
        Glyph(R.drawable.caret_right, 14, Muted, Modifier.rotate(angle))
    }
    AnimatedVisibility(expanded) {
        Text(LocalContext.current.messageDetail(message.detail), Modifier.padding(bottom = 10.dp), color = Muted, fontSize = 13.sp)
    }
    Spacer(Modifier.height(4.dp))
    ResponseText(message.content, s.settings, vm.console, cache = cache, project = s.project)
}

private val syntax = Regex("""("[^"\n]*"|\b(?:val|var|by|fun|let|return|if|else|class|fn|import)\b|\b\w+(?=\s*[(\{])|\b\d+\b)""")
internal fun highlight(code: String) = buildAnnotatedString {
    append(code)
    for (match in syntax.findAll(code)) {
        val color = when {
            match.value.startsWith('"') -> Mint
            match.value.first().isDigit() -> Amber
            match.value in listOf("val","var","by","fun","let","return","if","else","class","fn","import") -> Iris
            else -> Color(0xFF9CB7E6)
        }
        addStyle(SpanStyle(color), match.range.first, match.range.last + 1)
    }
}

@Suppress("DEPRECATION")
@Composable internal fun CopyButton(text: String, label: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(1400); copied = false } }
    Action(if (copied) R.drawable.check else R.drawable.copy_simple, label, if (copied) Mint else Muted) {
        clipboard.setText(AnnotatedString(text))
        copied = true
    }
}
