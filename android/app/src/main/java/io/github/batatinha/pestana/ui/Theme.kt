package io.github.batatinha.pestana.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.batatinha.pestana.R

/**
 * Reading themes. Each one is tuned for long reading at arm's length:
 * no pure white on pure black except the high-contrast theme, chords in a
 * warm hue that separates from lyrics without shouting, tabs in a calm tone.
 */
@Immutable
data class ReadingTheme(
    val id: String,
    /** Display name (string resource); `id` is what is stored. */
    @StringRes val name: Int,
    val dark: Boolean,
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val text: Color,
    val muted: Color,
    val chord: Color,
    val header: Color,
    val tab: Color,
    val line: Color,
    val good: Color,
)

object Themes {
    val Dark = ReadingTheme(
        "dark", R.string.theme_dark, true,
        bg = Color(0xFF121316), surface = Color(0xFF1B1D21), surface2 = Color(0xFF25282D),
        text = Color(0xFFE6E3DC), muted = Color(0xFF8D9098), chord = Color(0xFFF5B556),
        header = Color(0xFF9DB8E8), tab = Color(0xFFA9C9A4), line = Color(0xFF2E3137), good = Color(0xFF6FD08C),
    )
    val Light = ReadingTheme(
        "light", R.string.theme_light, false,
        bg = Color(0xFFFBFAF6), surface = Color(0xFFF1EFE9), surface2 = Color(0xFFE6E3DB),
        text = Color(0xFF1E1F22), muted = Color(0xFF6B6E75), chord = Color(0xFFC2410C),
        header = Color(0xFF2F5DA8), tab = Color(0xFF3B6B47), line = Color(0xFFDDD9CF), good = Color(0xFF2E8B57),
    )
    val Sepia = ReadingTheme(
        "sepia", R.string.theme_sepia, false,
        bg = Color(0xFFF4ECD8), surface = Color(0xFFEADFC6), surface2 = Color(0xFFDDD0B3),
        text = Color(0xFF3B2F24), muted = Color(0xFF7D6B57), chord = Color(0xFFB4320C),
        header = Color(0xFF6B4E2E), tab = Color(0xFF55603A), line = Color(0xFFD6C8A8), good = Color(0xFF4E7D3A),
    )
    val Paper = ReadingTheme(
        "paper", R.string.theme_paper, false,
        bg = Color(0xFFEDEDEA), surface = Color(0xFFE2E2DE), surface2 = Color(0xFFD5D5D0),
        text = Color(0xFF111111), muted = Color(0xFF555555), chord = Color(0xFFB3261E),
        header = Color(0xFF222222), tab = Color(0xFF333333), line = Color(0xFFC8C8C2), good = Color(0xFF1F6F3F),
    )
    val Night = ReadingTheme(
        "night", R.string.theme_night, true,
        bg = Color(0xFF17130F), surface = Color(0xFF211B15), surface2 = Color(0xFF2C241C),
        text = Color(0xFFD9C9AE), muted = Color(0xFF8E7F69), chord = Color(0xFFE8964A),
        header = Color(0xFFC9A36B), tab = Color(0xFFB0A57E), line = Color(0xFF352C22), good = Color(0xFFA7C46A),
    )
    val Amoled = ReadingTheme(
        "amoled", R.string.theme_amoled, true,
        bg = Color(0xFF000000), surface = Color(0xFF0E0E0F), surface2 = Color(0xFF1A1A1C),
        text = Color(0xFFDCDCDC), muted = Color(0xFF85878C), chord = Color(0xFFFFB547),
        header = Color(0xFF8FB3F0), tab = Color(0xFF9CCB95), line = Color(0xFF222225), good = Color(0xFF63D383),
    )
    val Contrast = ReadingTheme(
        "contrast", R.string.theme_contrast, true,
        bg = Color(0xFF000000), surface = Color(0xFF111111), surface2 = Color(0xFF222222),
        text = Color(0xFFFFFFFF), muted = Color(0xFFBDBDBD), chord = Color(0xFFFFE600),
        header = Color(0xFF4DE8FF), tab = Color(0xFF9CFF9C), line = Color(0xFF444444), good = Color(0xFF00FF88),
    )

    val all = listOf(Dark, Light, Sepia, Paper, Night, Amoled, Contrast)

    @Composable
    fun resolve(id: String): ReadingTheme = when (id) {
        "auto" -> if (isSystemInDarkTheme()) Dark else Light
        else -> all.firstOrNull { it.id == id } ?: Dark
    }
}

/** Optional chord colour chosen by the user: name (string resource) to (light, dark) pair; stored by index. */
object ChordColors {
    val all = listOf(
        R.string.color_from_theme to null,
        R.string.color_orange to (Color(0xFFC2410C) to Color(0xFFFFA94D)),
        R.string.color_blue to (Color(0xFF1D4ED8) to Color(0xFF7AB0FF)),
        R.string.color_red to (Color(0xFFB91C1C) to Color(0xFFFF7A7A)),
        R.string.color_green to (Color(0xFF15803D) to Color(0xFF6EE7A0)),
        R.string.color_purple to (Color(0xFF7E22CE) to Color(0xFFC9A6FF)),
    )

    fun apply(t: ReadingTheme, index: Int): ReadingTheme {
        val pair = all.getOrNull(index)?.second ?: return t
        return t.copy(chord = if (t.dark) pair.second else pair.first)
    }
}

/** Optional lyric colour: (light, dark) pairs. */
object LyricColors {
    val all = listOf(
        R.string.color_from_theme to null,
        R.string.color_max_contrast to (Color(0xFF000000) to Color(0xFFFFFFFF)),
        R.string.color_soft_gray to (Color(0xFF44474D) to Color(0xFFB9BCC2)),
        R.string.color_night_blue to (Color(0xFF1E2A44) to Color(0xFFC9D6F0)),
        R.string.color_sepia to (Color(0xFF4A3A2A) to Color(0xFFE3D2B4)),
        R.string.color_moss_green to (Color(0xFF2F3E2B) to Color(0xFFCFE0C3)),
    )

    fun apply(t: ReadingTheme, index: Int): ReadingTheme {
        val pair = all.getOrNull(index)?.second ?: return t
        return t.copy(text = if (t.dark) pair.second else pair.first)
    }
}

val LocalReading = staticCompositionLocalOf { Themes.Dark }

@Composable
fun PestanaTheme(t: ReadingTheme, content: @Composable () -> Unit) {
    val scheme = if (t.dark) {
        darkColorScheme(
            primary = t.chord, onPrimary = t.bg, secondary = t.header, onSecondary = t.bg,
            background = t.bg, onBackground = t.text, surface = t.bg, onSurface = t.text,
            surfaceVariant = t.surface, onSurfaceVariant = t.muted, surfaceContainer = t.surface,
            surfaceContainerHigh = t.surface2, surfaceContainerHighest = t.surface2, surfaceContainerLow = t.surface,
            outline = t.line, outlineVariant = t.line, secondaryContainer = t.surface2, onSecondaryContainer = t.text,
            primaryContainer = t.surface2, onPrimaryContainer = t.chord,
        )
    } else {
        lightColorScheme(
            primary = t.chord, onPrimary = t.bg, secondary = t.header, onSecondary = t.bg,
            background = t.bg, onBackground = t.text, surface = t.bg, onSurface = t.text,
            surfaceVariant = t.surface, onSurfaceVariant = t.muted, surfaceContainer = t.surface,
            surfaceContainerHigh = t.surface2, surfaceContainerHighest = t.surface2, surfaceContainerLow = t.surface,
            outline = t.line, outlineVariant = t.line, secondaryContainer = t.surface2, onSecondaryContainer = t.text,
            primaryContainer = t.surface2, onPrimaryContainer = t.chord,
        )
    }
    val base = Typography()
    val type = base.copy(
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
    androidx.compose.runtime.CompositionLocalProvider(LocalReading provides t) {
        MaterialTheme(colorScheme = scheme, typography = type, content = content)
    }
}

val SectionLabel = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp)
