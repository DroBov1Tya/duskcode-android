package dev.duskcode.app

import androidx.compose.ui.res.stringResource

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.duskcode.bridge.*
import dev.duskcode.app.terminal.CommandMode
import kotlinx.coroutines.launch

enum class Page { Model, Effort, Context, Settings, Provider, Chat, Rename, Delete, Prompts, Terminal, Permissions, Navigator, Projects, Changes }

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Workspace(vm: ChatViewModel) {
    val s = vm.state
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var page by remember { mutableStateOf<Page?>(null) }
    fun show(value: Page?) { focus.clearFocus(); page = value }
    fun closeDrawer() { scope.launch { drawer.close() } }
    BackHandler(drawer.isOpen) { closeDrawer() }
    Surface(Modifier.fillMaxSize(), color = Sky) {
        if (s == null) {
            Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            val transcript = key(s.active) { rememberLazyListState() }
            ModalNavigationDrawer(
                drawerState = drawer,
                drawerContent = {
                    ModalDrawerSheet(drawerContainerColor = Panel, modifier = Modifier.width(324.dp)) {
                        Drawer(s, onSelect = { vm.execute(it); closeDrawer() },
                            open = { closeDrawer(); show(it) }, close = ::closeDrawer)
                    }
                },
            ) {
                Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                    Header(s, vm.estimate ?: s.usage, vm.commands.mode, onMenu = {
                        focus.clearFocus()
                        scope.launch { drawer.open() }
                    }, show = ::show)
                    HorizontalDivider(color = Line)
                    Column(Modifier.weight(1f).widthIn(max = 800.dp).fillMaxWidth().align(Alignment.CenterHorizontally)) {
                        key(s.active) {
                            ZoomChat(s.settings.zoom, Modifier.weight(1f), { vm.execute(Request.Zoom(it)) }) {
                                Conversation(s, Modifier.fillMaxSize(), transcript, vm)
                            }
                        }
                        s.command?.takeUnless(vm.commands::needsApproval)?.let { cmd ->
                            Row(Modifier.fillMaxWidth().clickable { show(Page.Terminal) }.padding(18.dp, 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Glyph(R.drawable.terminal_window, 17, Amber)
                                Text(cmd.text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty(),
                                    Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                    fontSize = 13.sp, color = Secondary)
                            }
                        }
                        Composer(vm, s, ::show)
                    }
                }
            }
            s.command?.let { command ->
                val pause = vm.commands.pause
                if (pause != null) CommandCheckpoint(command, pause, vm)
                else if (vm.commands.needsApproval(command)) key(command.id) { Approval(command, vm) }
            }
            page?.let { current ->
                val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ModalBottomSheet(
                    onDismissRequest = { show(null) }, sheetState = sheet,
                    containerColor = SurfaceColor, contentColor = Ink, tonalElevation = 0.dp,
                    dragHandle = { BottomSheetDefaults.DragHandle(color = Muted.copy(.45f)) },
                ) {
                    Sheet(current, s, vm, jump = { index ->
                        scope.launch { transcript.animateScrollToItem(index) }
                    }) { destination ->
                        if (destination != null) show(destination)
                        else scope.launch {
                            sheet.hide()
                            show(null)
                        }
                    }
                }
            }
        }
        vm.error?.let { message ->
            AlertDialog(
                title = { Text(stringResource(R.string.error)) }, text = { Text(LocalContext.current.diagnostic(message)) },
                onDismissRequest = { vm.error = null; if (s == null) vm.retry() },
                confirmButton = {
                    TextButton(onClick = { vm.error = null; if (s == null) vm.retry() }) {
                        Text(if (s == null) stringResource(R.string.retry) else stringResource(R.string.close))
                    }
                },
            )
        }
    }
}

@Composable private fun Header(
    s: Snapshot, usage: Usage, mode: CommandMode, onMenu: () -> Unit, show: (Page) -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).heightIn(min = 58.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Action(R.drawable.list, stringResource(R.string.chat_list), onClick = onMenu)
        Column(Modifier.weight(1f).testTag("chatMenu").clip(RoundedCornerShape(10.dp)).clickable { show(Page.Chat) }.padding(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.title, Modifier.weight(1f, fill = false), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(5.dp))
                Glyph(R.drawable.caret_down, 13, Muted)
            }
            val status = when {
                s.remote && s.settings.terminalTool && mode != CommandMode.Ask -> stringResource(mode.title) + if (s.shell) " · Termux" else " · Android"
                s.remote -> stringResource(R.string.https)
                else -> stringResource(R.string.no_server)
            }
            Text(status + (s.project?.let { " · " + it.name } ?: ""), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = when (mode) {
                CommandMode.Ask -> Muted
                CommandMode.Run -> Amber
                CommandMode.Bypass -> Red
            })
        }
        if (s.messages.isNotEmpty()) {
            Action(R.drawable.magnifying_glass, stringResource(R.string.navigator), Secondary) { show(Page.Navigator) }
        }
        val limit = s.settings.autoLimit
        val ratio = if (limit > 0) usage.total.toFloat() / limit else 0f
        val progress by animateFloatAsState(ratio.coerceIn(0f, 1f), tween(200))
        val color = when { ratio >= .9f -> Red; ratio >= .7f -> Amber; else -> Iris }
        val contextLabel = stringResource(R.string.context)
        IconButton(onClick = { show(Page.Context) }, modifier = Modifier.semantics { contentDescription = contextLabel }) {
            Box(contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(34.dp)) {
                    val stroke = Stroke(2.4.dp.toPx(), cap = StrokeCap.Round)
                    drawCircle(Raised, style = stroke)
                    if (limit > 0) drawArc(color, -90f, maxOf(8f, progress * 360f), false, style = stroke)
                }
                Text(if (limit == 0) "—" else if (ratio < .01f && ratio > 0) "<1%" else "${(ratio * 100).toInt().coerceAtMost(100)}%",
                    color = Ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable private fun Drawer(s: Snapshot, onSelect: (Request) -> Unit, open: (Page) -> Unit, close: () -> Unit) {
    var filter by remember { mutableStateOf("") }
    var projectFilter by remember(s.projects) { mutableStateOf<Long?>(null) }
    Column(Modifier.fillMaxHeight().imePadding().padding(horizontal = 14.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 6.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Brand()
            Action(R.drawable.x, stringResource(R.string.close_menu), onClick = close)
        }
        Option(R.drawable.plus, stringResource(R.string.new_chat), color = Amber, modifier = Modifier.testTag("newChat")) { filter = ""; onSelect(Request.New) }
        Option(R.drawable.folder, stringResource(R.string.projects), hint = s.project?.name,
            modifier = Modifier.testTag("projects")) { open(Page.Projects) }
        BasicTextField(
            filter, { filter = it }, singleLine = true, textStyle = TextStyle(color = Ink, fontSize = 15.sp),
            cursorBrush = SolidColor(Amber),
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).background(SurfaceColor, RoundedCornerShape(12.dp)),
        ) { field ->
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(R.drawable.magnifying_glass, 19, Muted)
                Spacer(Modifier.width(10.dp))
                Box { if (filter.isEmpty()) Text(stringResource(R.string.search), color = Muted, fontSize = 15.sp); field() }
            }
        }
        if (s.projects.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item { FilterChip(selected = projectFilter == null, onClick = { projectFilter = null },
                    label = { Text(stringResource(R.string.all_messages)) }) }
                items(s.projects, key = { it.id }) { project ->
                    FilterChip(selected = projectFilter == project.id, onClick = { projectFilter = project.id },
                        label = { Text(project.name, maxLines = 1) })
                }
            }
        }
        Section(stringResource(R.string.recent))
        val chats = s.chats.filter { (projectFilter == null || it.project == projectFilter) &&
            (it.title.contains(filter, ignoreCase = true) ||
            s.projectFor(it.id)?.name?.contains(filter, ignoreCase = true) == true) }
        LazyColumn(Modifier.weight(1f)) {
            if (chats.isEmpty()) item { Text(stringResource(R.string.no_chats), Modifier.padding(12.dp), color = Muted) }
            items(chats, key = { it.id }) { chat ->
                Option(null, chat.title.ifBlank { stringResource(R.string.new_chat) }, selected = chat.id == s.active,
                    hint = if (s.generating == chat.id) stringResource(R.string.generating) else s.projectFor(chat.id)?.name) {
                    filter = ""
                    onSelect(Request.Select(chat.id))
                }
            }
        }
        HorizontalDivider(color = Line)
        Option(R.drawable.terminal_window, stringResource(R.string.terminal)) { open(Page.Terminal) }
        Option(R.drawable.gear_six, stringResource(R.string.settings)) { open(Page.Settings) }
    }
}
