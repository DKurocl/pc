package ua.olex.family

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** A card tone with its text and an accent for bars and shapes drawn on it. */
class StatusColors(val paper: Color, val ink: Color, val accent: Color, val onAccent: Color)

/**
 * Colours that mean something, as Android's own: green is good or charging, amber is saving or partial, red is danger or low.
 * They are fixed, the same on every wallpaper, because a wallpaper can hand the dynamic palette any hue, red included, and "all is well"
 * must never come out red. Everything that is not a state (the heroes of Health or Drain, tabs, bars) stays dynamic.
 * Each has a light and a dark tone; a bright slab at night is wrong, so dark tones are deep containers with a bright ink.
 */
object Status {
    private val goodLight = StatusColors(Color(0xFFC9F0D6), Color(0xFF00210F), Color(0xFF1B6C3E), Color.White)
    private val goodDark = StatusColors(Color(0xFF123F29), Color(0xFFCDF4DA), Color(0xFF7ADBA0), Color(0xFF00391F))
    private val warnLight = StatusColors(Color(0xFFFFDEA6), Color(0xFF271900), Color(0xFF7A5900), Color.White)
    private val warnDark = StatusColors(Color(0xFF5A4300), Color(0xFFFFDFA0), Color(0xFFF5BF48), Color(0xFF402D00))
    private val badLight = StatusColors(Color(0xFFF9DEDC), Color(0xFF410E0B), Color(0xFFB3261E), Color.White)
    private val badDark = StatusColors(Color(0xFF8C1D18), Color(0xFFFFDAD6), Color(0xFFFFB4AB), Color(0xFF690005))

    @Composable private fun dark() = LocalFamilyDark.current
    @Composable fun good(): StatusColors = if (dark()) goodDark else goodLight
    @Composable fun warn(): StatusColors = if (dark()) warnDark else warnLight
    @Composable fun bad(): StatusColors = if (dark()) badDark else badLight
}
