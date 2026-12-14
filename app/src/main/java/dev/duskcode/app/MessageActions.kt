package dev.duskcode.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.duskcode.bridge.*

@Composable fun MessageActions(message: Message, s: Snapshot, vm: ChatViewModel) {
    val user = message.role == "user"
    var fork by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp),
        horizontalArrangement = if (user) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically) {
        CopyButton(message.content, stringResource(if (user) R.string.copy_message else R.string.copy_response))
        Action(R.drawable.pin, stringResource(if (message.pinned) R.string.unpin else R.string.pin),
            if (message.pinned) Amber else Muted) {
            vm.execute(Request.Pin(s.active, message.id, !message.pinned))
        }
        Action(R.drawable.fork, stringResource(R.string.fork), Muted) { fork = true }
        if (user) {
            Action(R.drawable.pencil, stringResource(R.string.reuse), Muted) {
                vm.edit(listOf(vm.draft, message.content).filter(String::isNotBlank).joinToString("\n"))
            }
        }
    }
    if (fork) {
        val title = stringResource(R.string.branch, s.title.take(60))
        AlertDialog(
            onDismissRequest = { fork = false },
            title = { Text(stringResource(R.string.fork)) },
            text = { Text(stringResource(R.string.fork_hint)) },
            dismissButton = { TextButton(onClick = { fork = false }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = {
                Button(onClick = {
                    fork = false
                    vm.execute(Request.Fork(s.active, message.id, title))
                }) { Text(stringResource(R.string.create_branch)) }
            },
        )
    }
}

@Composable fun MessageIndex(s: Snapshot, jump: (Int) -> Unit) {
    var filter by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    Field(stringResource(R.string.find_messages), query) { query = it }
    val pins = remember(s.messages) { s.messages.count { it.pinned } }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(stringResource(R.string.all_messages), stringResource(R.string.prompts_only),
            stringResource(R.string.pinned_count, pins)).forEachIndexed { i, label ->
            FilterChip(selected = filter == i, onClick = { filter = i }, label = { Text(label) })
        }
    }
    val matches = remember(s.messages, filter, query) {
        s.messages.indices.reversed().filter { index ->
            val m = s.messages[index]
            (filter == 0 || filter == 1 && m.role == "user" || filter == 2 && m.pinned) &&
                m.content.contains(query.trim(), ignoreCase = true)
        }
    }
    if (matches.isEmpty()) Hint(stringResource(R.string.no_messages))
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp).testTag("messageIndex")) {
        items(matches, key = { s.messages[it].id }) { index ->
            val m = s.messages[index]
            val start = (m.content.indexOf(query.trim(), ignoreCase = true) - 32).coerceAtLeast(0)
            val excerpt = m.content.drop(start).take(150).replace('\n', ' ')
            val author = if (m.role == "user") stringResource(R.string.you) else "Duskcode"
            Option(if (m.pinned) R.drawable.pin else null, (if (start > 0) "…" else "") + excerpt,
                hint = "$author · #${index + 1}", color = if (m.pinned) Amber else Ink) { jump(index) }
        }
    }
}
