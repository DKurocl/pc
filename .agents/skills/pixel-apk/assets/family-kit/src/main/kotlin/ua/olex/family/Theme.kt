@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ua.olex.family

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

/** Google Sans Flex: weight and optical size follow each style; [round] is the ROND axis (0 = the family's standard cut). */
private fun flex(style: TextStyle, round: Float): TextStyle {
    val weight = style.fontWeight ?: FontWeight.Normal
    val size = if (style.fontSize.isSp) style.fontSize.value else 14f
    // One entry per weight, so asking for Medium or Bold anywhere really gets that weight of the variable font.
    fun entry(w: FontWeight) = Font(R.font.google_sans_flex, weight = w, variationSettings = FontVariation.Settings(
        FontVariation.weight(w.weight), FontVariation.Setting("opsz", size.coerceIn(6f, 144f)), FontVariation.Setting("ROND", round)))
    val weights = listOf(FontWeight.Light, FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold)
    return style.copy(fontFamily = FontFamily(weights.map(::entry)), fontWeight = weight)
}

/** The family's type: Google Sans Flex on every Material style; the same in every app. */
fun familyTypography(round: Float = 0f): Typography = Typography().let { t ->
    fun f(s: TextStyle) = flex(s, round)
    Typography(
        displayLarge = f(t.displayLarge), displayMedium = f(t.displayMedium), displaySmall = f(t.displaySmall),
        headlineLarge = f(t.headlineLarge), headlineMedium = f(t.headlineMedium), headlineSmall = f(t.headlineSmall),
        titleLarge = f(t.titleLarge), titleMedium = f(t.titleMedium), titleSmall = f(t.titleSmall),
        bodyLarge = f(t.bodyLarge), bodyMedium = f(t.bodyMedium), bodySmall = f(t.bodySmall),
        labelLarge = f(t.labelLarge), labelMedium = f(t.labelMedium), labelSmall = f(t.labelSmall),
        displayLargeEmphasized = f(t.displayLargeEmphasized), displayMediumEmphasized = f(t.displayMediumEmphasized),
        displaySmallEmphasized = f(t.displaySmallEmphasized), headlineLargeEmphasized = f(t.headlineLargeEmphasized),
        headlineMediumEmphasized = f(t.headlineMediumEmphasized), headlineSmallEmphasized = f(t.headlineSmallEmphasized),
        titleLargeEmphasized = f(t.titleLargeEmphasized), titleMediumEmphasized = f(t.titleMediumEmphasized),
        titleSmallEmphasized = f(t.titleSmallEmphasized), bodyLargeEmphasized = f(t.bodyLargeEmphasized),
        bodyMediumEmphasized = f(t.bodyMediumEmphasized), bodySmallEmphasized = f(t.bodySmallEmphasized),
        labelLargeEmphasized = f(t.labelLargeEmphasized), labelMediumEmphasized = f(t.labelMediumEmphasized),
        labelSmallEmphasized = f(t.labelSmallEmphasized),
    )
}

/** Material 3 Expressive with the wallpaper's colours, Google Sans Flex and the expressive springs, in every owner app. */
@Composable
fun FamilyTheme(round: Float = 0f, motion: MotionScheme = MotionScheme.expressive(), dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val context = LocalContext.current
    // Robolectric's wallpaper palette has the wrong tones (its containers come out mid-grey, where a Pixel's are light in the
    // light theme), so a render would judge colours that no phone shows. Renders take Material's own expressive scheme instead:
    // the same tone structure as the wallpaper's, only another hue. A phone always gets the wallpaper's colours.
    val renders = android.os.Build.FINGERPRINT == "robolectric"
    val colors = when {
        renders -> if (dark) androidx.compose.material3.darkColorScheme() else androidx.compose.material3.expressiveLightColorScheme()
        dark -> dynamicDarkColorScheme(context)
        else -> dynamicLightColorScheme(context)
    }
    val typography = androidx.compose.runtime.remember(round) { familyTypography(round) }
    MaterialExpressiveTheme(colorScheme = colors, motionScheme = motion, typography = typography) {
        CompositionLocalProvider(LocalFamilyDark provides dark, LocalPowerSave provides rememberPowerSave(),
            LocalAnimationsDisabled provides rememberAnimationsDisabled(), content = content)
    }
}

internal val LocalFamilyDark = androidx.compose.runtime.compositionLocalOf { false }
/** Host override for Remove animations in rendered previews and tests. */
val LocalAnimationsDisabled = androidx.compose.runtime.compositionLocalOf { false }

internal val decorationOff: Boolean
    @Composable get() = LocalPowerSave.current || LocalAnimationsDisabled.current

@Composable
private fun rememberAnimationsDisabled(): Boolean {
    val context = LocalContext.current
    var disabled by remember { mutableStateOf(!android.animation.ValueAnimator.areAnimatorsEnabled()) }
    DisposableEffect(context) {
        val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { disabled = !android.animation.ValueAnimator.areAnimatorsEnabled() }
        }
        context.contentResolver.registerContentObserver(android.provider.Settings.Global.getUriFor(
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        observer.onChange(false)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return disabled
}

private val LocalInstrumentSurfaces = staticCompositionLocalOf { false }

/** Clock and Calculator use a deeper dark canvas than Settings on the same Pixel palette. */
@Composable
fun InstrumentSurfaces(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalInstrumentSurfaces provides true, content = content)
}

object Surfaces {
    val page: Color @Composable get() =
        if (LocalFamilyDark.current && LocalInstrumentSurfaces.current) MaterialTheme.colorScheme.surface
        else MaterialTheme.colorScheme.surfaceContainer

    val card: Color @Composable get() {
        val colors = MaterialTheme.colorScheme
        return if (LocalFamilyDark.current && LocalInstrumentSurfaces.current)
            androidx.compose.ui.graphics.lerp(colors.surfaceContainerLow, colors.surfaceContainer, .5f)
        else colors.surfaceBright
    }

    val control: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainerHighest
}

object UiTokens {
    val pageGutter = 16.dp
    val rowGap = 2.dp
    val rowOuterCorner = 20.dp
    val outerCorner = 28.dp
    val innerCorner = 4.dp
    val rowMinHeight = 72.dp
    val sectionTitleGap = 8.dp
    // Fitted Display subpage baselines, relative to the block after its 8 dp content inset.
    val sectionBaselineFromTop = 30.dp
    val sectionBaselineToGroup = (49f / 3f).dp
}

/** Battery Saver: decoration that costs power stops while it is on. Provided by [FamilyTheme]. */
val LocalPowerSave = staticCompositionLocalOf { false }

/** Tests and design galleries draw dialogs and sheets inline (a real window is missed by a capture). */
val LocalInline = staticCompositionLocalOf { false }

@Composable
fun rememberPowerSave(): Boolean {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var on by remember { mutableStateOf(power?.isPowerSaveMode == true) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { on = power?.isPowerSaveMode == true }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    return on
}
