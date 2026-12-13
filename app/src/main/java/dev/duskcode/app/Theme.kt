package dev.duskcode.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

val Sky = Color(0xFF191929)
val Panel = Color(0xFF13131F)
val SurfaceColor = Color(0xFF212133)
val Raised = Color(0xFF2B2B3F)
val Ink = Color(0xFFE5DBCD)
val Secondary = Color(0xFFB9B1A8)
val Muted = Color(0xFF9798AB)
val Amber = Color(0xFFEEAC71)
val Iris = Color(0xFFA090E3)
val Mint = Color(0xFF82CCB0)
val Red = Color(0xFFDB7B83)
val Line = Ink.copy(alpha = .10f)

@Composable fun DuskTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(
        primary = Amber, onPrimary = Panel, background = Sky, onBackground = Ink,
        surface = SurfaceColor, onSurface = Ink, secondary = Iris, outline = Muted,
        onSurfaceVariant = Secondary, error = Red, surfaceContainerHigh = Raised,
    ), content = content)
}

@Composable fun Glyph(id: Int, size: Int, color: Color, modifier: Modifier = Modifier) {
    Icon(painterResource(id), null, modifier.size(size.dp), tint = color)
}

@Composable fun Action(id: Int, label: String, tint: Color = Ink, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(painterResource(id), label, Modifier.size(23.dp), tint) }
}

@Composable fun Brand() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Image(painterResource(R.drawable.mark), null, Modifier.size(28.dp))
        Text(buildAnnotatedString {
            withStyle(SpanStyle(brush = Brush.horizontalGradient(listOf(Amber, Red, Iris)), fontWeight = FontWeight.Bold)) { append("Dusk") }
            withStyle(SpanStyle(color = Secondary)) { append("code") }
        }, fontSize = 21.sp, letterSpacing = (-.5).sp)
    }
}
