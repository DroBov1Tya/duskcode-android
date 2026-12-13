package dev.duskcode.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

internal val LocalPinching = compositionLocalOf { false }

@Composable fun ZoomChat(saved: Int, modifier: Modifier, save: (Int) -> Unit, content: @Composable () -> Unit) {
    // pointerInput lives across saves. Keep one state object for its entire lifetime.
    var percent by remember { mutableFloatStateOf(saved.toFloat()) }
    var pinching by remember { mutableStateOf(false) }
    var label by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val persist by rememberUpdatedState(save)
    LaunchedEffect(saved) {
        if (!pinching) percent = saved.toFloat()
    }
    LaunchedEffect(pinching) {
        if (!pinching) { delay(800); label = false }
    }
    Box(modifier.fillMaxWidth().testTag("zoomArea").pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } >= 2) {
                    pinching = true
                    label = true
                    val ratio = event.calculateZoom()
                    if (ratio.isFinite()) percent = (percent * ratio).coerceIn(65f, 200f)
                }
                if (pinching) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            if (pinching) {
                pinching = false
                percent = percent.roundToInt().toFloat()
                persist(percent.toInt())
            }
        }
    }) {
        CompositionLocalProvider(LocalPinching provides pinching,
            LocalDensity provides Density(density.density, density.fontScale * percent / 100f)) {
            content()
        }
        AnimatedVisibility(label, Modifier.align(Alignment.TopCenter).padding(top = 12.dp)) {
            Surface(color = Raised, shape = CircleShape, shadowElevation = 6.dp) {
                Text("${percent.roundToInt()}%", Modifier.testTag("zoom").padding(horizontal = 14.dp, vertical = 6.dp), color = Amber)
            }
        }
    }
}
