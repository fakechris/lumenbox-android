package com.lumenopen.lumenbox.app.ui

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.lumenopen.lumenbox.me.TextSize
import com.lumenopen.lumenbox.me.ThemeMode

/**
 * How the app looks, kept across restarts (`INV-2763`): the theme follows the system or is forced
 * light or dark, and the text size multiplies the system's own font scale — it never replaces it.
 * The two choices live in `SharedPreferences`; the state holds them as Compose state, so a chip's
 * tap recomposes the activity's `MeTheme` at once.
 */
class MeAppearanceState(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var themeMode by mutableStateOf(
        runCatching { ThemeMode.valueOf(prefs.getString(THEME_KEY, null) ?: "") }
            .getOrDefault(ThemeMode.SYSTEM),
    )
        private set

    var textSize by mutableStateOf(
        runCatching { TextSize.valueOf(prefs.getString(TEXT_KEY, null) ?: "") }
            .getOrDefault(TextSize.STANDARD),
    )
        private set

    fun chooseTheme(mode: ThemeMode) {
        themeMode = mode
        prefs.edit().putString(THEME_KEY, mode.name).apply()
    }

    fun chooseTextSize(size: TextSize) {
        textSize = size
        prefs.edit().putString(TEXT_KEY, size.name).apply()
    }

    private companion object {
        const val PREFS_NAME = "me_appearance"
        const val THEME_KEY = "themeMode"
        const val TEXT_KEY = "textSize"
    }
}

internal val LumenBoxLightColors = lightColorScheme(
    background = Color.White,
    onBackground = Color(0xFF171B21),
    surface = Color.White,
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFDAE0E3),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F8FA),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEDF0F3),
    surfaceContainerHighest = Color(0xFFE1E6EA),
    surfaceVariant = Color(0xFFEDF0F3),
    surfaceTint = Color.Transparent,
    onSurface = Color(0xFF171B21),
    onSurfaceVariant = Color(0xFF525E68),
    primary = Color(0xFF006B59),
    primaryContainer = Color(0xFFC8EFE5),
    onPrimaryContainer = Color(0xFF003D33),
    secondary = Color(0xFF455F59),
    secondaryContainer = Color(0xFFE7F4F0),
    onSecondaryContainer = Color(0xFF00594A),
    outline = Color(0xFF727C84),
    outlineVariant = Color(0xFFDAE0E3),
)

/**
 * The activity's theme (`INV-2763`): the app's own choice of light and dark beside the system's,
 * and the app's text size multiplied onto the system's font scale, laid out again at once.
 */
@Composable
fun MeTheme(appearance: MeAppearanceState?, content: @Composable () -> Unit) {
    val dark = when (appearance?.themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        else -> isSystemInDarkTheme()
    }
    MaterialTheme(colorScheme = if (dark) darkColorScheme() else LumenBoxLightColors) {
        val density = LocalDensity.current
        val fontScale = appearance?.textSize?.fontScale(density.fontScale) ?: density.fontScale
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, fontScale),
            content = content,
        )
    }
}
