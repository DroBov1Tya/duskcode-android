package dev.duskcode.app

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.edit

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.duskcode.bridge.*

@OptIn(ExperimentalLayoutApi::class)
@Composable fun Composer(vm: ChatViewModel, s: Snapshot, show: (Page) -> Unit) {
    val context = LocalContext.current
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun send() {
        vm.execute(Request.Send(vm.draft))
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            val prefs = context.getSharedPreferences("appearance", 0)
            if (!prefs.getBoolean("asked_notifications", false)) {
                prefs.edit { putBoolean("asked_notifications", true) }
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
    var focused by remember { mutableStateOf(false) }
    val border by animateColorAsState(if (focused) Amber.copy(.64f) else Ink.copy(.16f))
    val shape = RoundedCornerShape(22.dp)
    val busy = s.generating != null
    val enabled = busy || vm.draft.isNotBlank()
    val button by animateColorAsState(if (enabled) Amber else Raised)
    val compact = WindowInsets.isImeVisible
    Box(Modifier.fillMaxWidth().padding(12.dp, 4.dp, 12.dp, if (compact) 4.dp else 10.dp)
        .background(SurfaceColor, shape).border(1.dp, border, shape)
        .padding(if (compact) 2.dp else 6.dp).animateContentSize()) {
        BasicTextField(
            value = vm.draft, onValueChange = vm::edit,
            modifier = Modifier.testTag("draft").fillMaxWidth()
                .padding(start = 12.dp, end = if (compact) 48.dp else 10.dp, bottom = if (compact) 0.dp else 48.dp)
                .heightIn(min = 48.dp)
                .onFocusChanged { focused = it.isFocused },
            maxLines = if (compact) 3 else 5, textStyle = TextStyle(color = Ink, fontSize = 16.sp, lineHeight = 22.sp),
            cursorBrush = SolidColor(Amber),
            decorationBox = { input ->
                Box(Modifier.padding(vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
                    if (vm.draft.isEmpty()) Text(stringResource(R.string.ask_code), color = Muted, fontSize = 16.sp)
                    input()
                }
            },
        )
        if (!compact) Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(end = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Action(R.drawable.plus, stringResource(R.string.examples), Secondary) { show(Page.Prompts) }
            Picker(R.drawable.cpu, s.model, Modifier.weight(1.15f)) { show(if (s.remote) Page.Model else Page.Provider) }
            Picker(R.drawable.gauge, s.settings.effort.replaceFirstChar { it.uppercase() }, Modifier.weight(1f)) {
                show(Page.Effort)
            }
        }
        val sendLabel = if (busy) stringResource(R.string.stop) else stringResource(R.string.send)
        IconButton(
                onClick = {
                    when {
                        busy -> vm.execute(Request.Stop)
                        !s.remote -> show(Page.Provider)
                        else -> send()
                    }
                },
                enabled = enabled,
                modifier = Modifier.align(Alignment.BottomEnd).semantics { contentDescription = sendLabel },
            ) {
                Box(Modifier.size(38.dp).background(button, CircleShape), contentAlignment = Alignment.Center) {
                    Crossfade(busy) { stop ->
                        if (stop) Box(Modifier.size(14.dp).background(Panel, RoundedCornerShape(3.dp)))
                        else Glyph(R.drawable.arrow_up, 22, if (enabled) Panel else Muted)
                    }
                }
            }
    }
}

@Composable private fun Picker(icon: Int, label: String, modifier: Modifier, click: () -> Unit) {
    Row(modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = click),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Glyph(icon, 17, Secondary)
        Text(label, Modifier.weight(1f, fill = false), fontSize = 13.sp, color = Ink,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Glyph(R.drawable.caret_down, 12, Muted)
    }
}
