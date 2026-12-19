package com.example.docscanner.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.example.docscanner.R

/** Monochrome palette. Everything reads from here, so light/dark switches in one place. */
object Pal {
    var dark by mutableStateOf(false)
    val bg: Color get() = if (dark) Color(0xFF000000) else Color(0xFFFFFFFF)
    val surf: Color get() = if (dark) Color(0xFF111111) else Color(0xFFF5F5F5)
    val surfHi: Color get() = if (dark) Color(0xFF1E1E1E) else Color(0xFFE9E9E9)
    val text: Color get() = if (dark) Color(0xFFF5F5F5) else Color(0xFF0A0A0A)
    val textLo: Color get() = if (dark) Color(0xFF8C8C8C) else Color(0xFF6B6B6B)
    val accent: Color get() = if (dark) Color(0xFFF5F5F5) else Color(0xFF0A0A0A)
    val onAccent: Color get() = if (dark) Color(0xFF0A0A0A) else Color(0xFFFFFFFF)
    val outline: Color get() = if (dark) Color(0xFF2A2A2A) else Color(0xFFE2E2E2)
    val viewerBg: Color get() = if (dark) Color(0xFF0C0C0C) else Color(0xFFEDEDED)
    val danger: Color get() = if (dark) Color(0xFFFF6B63) else Color(0xFFB3261E)
}

// Kept for older references (splash etc.)
val NpcPaper: Color get() = Pal.bg
val NpcCard: Color get() = Pal.surf
val NpcInk: Color get() = Pal.text
val NpcMuted: Color get() = Pal.textLo
val NpcAccent: Color get() = Pal.accent

val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
    Font(R.font.inter_bold, FontWeight.ExtraBold)
)

@Composable
fun NpcTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    if (Pal.dark != dark) Pal.dark = dark
    val scheme = if (dark) darkColorScheme(
        primary = Pal.accent, onPrimary = Pal.onAccent, secondary = Pal.accent, onSecondary = Pal.onAccent,
        background = Pal.bg, onBackground = Pal.text, surface = Pal.surf, onSurface = Pal.text,
        surfaceVariant = Pal.surfHi, onSurfaceVariant = Pal.textLo, outline = Pal.outline
    ) else lightColorScheme(
        primary = Pal.accent, onPrimary = Pal.onAccent, secondary = Pal.accent, onSecondary = Pal.onAccent,
        background = Pal.bg, onBackground = Pal.text, surface = Pal.surf, onSurface = Pal.text,
        surfaceVariant = Pal.surfHi, onSurfaceVariant = Pal.textLo, outline = Pal.outline
    )
    MaterialTheme(colorScheme = scheme) {
        ProvideTextStyle(TextStyle(fontFamily = Inter, letterSpacing = (-0.1).sp)) { content() }
    }
}
