package com.advancediptv.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.advancediptv.app.settings.AppSettings

val LocalIsTv = staticCompositionLocalOf { false }
val LocalLang = staticCompositionLocalOf { "he" }

/** Tiny i18n helper: Hebrew is the primary language, English is selectable in settings. */
@Composable @ReadOnlyComposable
fun t(he: String, en: String): String = if (LocalLang.current == "he") he else en

/** NovaStream TV cinematic dark design tokens. */
object NovaColors {
    val Background = Color(0xFF0B0E14)
    val BackgroundSecondary = Color(0xFF101620)
    val Card = Color(0xFF141923)
    val CardElevated = Color(0xFF1B2230)
    val Border = Color(0xFF232B3B)
    val PrimaryCyan = Color(0xFF22D3EE)
    val PrimaryTeal = Color(0xFF14B8A6)
    val AccentGold = Color(0xFFF5B942)
    val TextPrimary = Color(0xFFF3F6FA)
    val TextSecondary = Color(0xFF94A3B8)
    val Error = Color(0xFFEF4444)
    val Success = Color(0xFF10B981)
}

private val accents = mapOf(
    "neon" to NovaColors.PrimaryCyan,
    "cyan" to NovaColors.PrimaryCyan,
    "teal" to NovaColors.PrimaryTeal,
    "gold" to NovaColors.AccentGold,
    "violet" to Color(0xFF9B6BFF),
    "coral" to Color(0xFFFF5A4F),
    "blue" to Color(0xFF4C8DFF),
    "purple" to Color(0xFFB388FF),
    "orange" to Color(0xFFFFA040),
)

val accentNames = listOf(
    "cyan" to ("ציאן" to "Cyan"),
    "teal" to ("טורקיז" to "Teal"),
    "gold" to ("זהב" to "Gold"),
    "neon" to ("ניאון" to "Neon"),
    "violet" to ("סגול ניאון" to "Violet"),
    "coral" to ("אלמוג" to "Coral"),
    "blue" to ("כחול" to "Blue"),
    "purple" to ("סגול" to "Purple"),
    "orange" to ("כתום" to "Orange"),
)

@Composable
fun IptvTheme(st: AppSettings, isTv: Boolean, content: @Composable () -> Unit) {
    val acc = accents[st.accent] ?: NovaColors.PrimaryCyan
    val dark = when (st.theme) { "light" -> false; "system" -> isSystemInDarkTheme(); else -> true }
    val scheme = if (dark) darkColorScheme(
        primary = acc,
        onPrimary = Color(0xFF04141A),
        secondary = NovaColors.AccentGold,
        onSecondary = Color(0xFF1A1204),
        tertiary = NovaColors.PrimaryTeal,
        background = NovaColors.Background,
        onBackground = NovaColors.TextPrimary,
        surface = NovaColors.Card,
        onSurface = NovaColors.TextPrimary,
        surfaceVariant = NovaColors.BackgroundSecondary,
        onSurfaceVariant = NovaColors.TextSecondary,
        outline = NovaColors.Border,
        error = NovaColors.Error,
        surfaceContainer = NovaColors.Card,
        surfaceContainerHigh = NovaColors.CardElevated,
    ) else lightColorScheme(
        primary = NovaColors.PrimaryTeal,
        secondary = NovaColors.AccentGold,
        background = Color(0xFFF6F8FA),
        surface = Color.White,
    )
    CompositionLocalProvider(LocalIsTv provides isTv, LocalLang provides st.language) {
        MaterialTheme(colorScheme = scheme, typography = if (isTv) tvTypography() else Typography(), content = content)
    }
}

/** Cinematic dark backdrop gradient behind all screens. */
val NeonBackdrop = Brush.linearGradient(
    listOf(NovaColors.Background, NovaColors.BackgroundSecondary, Color(0xFF0D1B2A))
)

/** Bigger text for 10-foot Android TV viewing distance. */
private fun tvTypography(): Typography {
    val d = Typography()
    fun s(x: androidx.compose.ui.text.TextStyle) = x.copy(fontSize = x.fontSize * 1.25f, lineHeight = x.lineHeight * 1.25f)
    return d.copy(
        bodyLarge = s(d.bodyLarge),
        bodyMedium = s(d.bodyMedium),
        bodySmall = s(d.bodySmall),
        titleMedium = s(d.titleMedium),
        titleLarge = s(d.titleLarge),
        labelLarge = s(d.labelLarge),
        labelMedium = s(d.labelMedium),
    )
}

/**
 * Click + long-click with a clearly visible focus highlight (D-pad / remote) and smooth scale animation.
 * Preserves full touch support on Samsung Android tablets.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.tv(onClick: () -> Unit, onLong: (() -> Unit)? = null, shape: Shape = RoundedCornerShape(14.dp), enabled: Boolean = true): Modifier {
    var focused by remember { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary
    val scale by animateFloatAsState(if (focused) 1.07f else 1f, label = "focus")
    return this
        .onFocusChanged { focused = it.isFocused }
        .scale(scale)
        .then(
            if (focused) Modifier
                .shadow(18.dp, shape, ambientColor = accent, spotColor = accent)
                .border(2.5.dp, Brush.linearGradient(listOf(accent, NovaColors.AccentGold)), shape)
                .background(accent.copy(alpha = 0.14f), shape)
            else Modifier
        )
        .clip(shape)
        .combinedClickable(enabled = enabled, onClick = onClick, onLongClick = onLong)
}
