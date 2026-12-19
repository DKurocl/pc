package ua.olex.family

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.ui.unit.dp

/** Clock section 8 and Settings section 6 of references/google-motion.md. Times are milliseconds. */
internal object FamilyMotion {
    // motion: MM-15 fit motion-sources.md#47
    const val summaryPass = 1000
    // motion: MM-15 fit motion-sources.md#47
    const val summaryTravel = 250
    // motion: MM-15 fit motion-sources.md#47
    val summaryCurve = CubicBezierEasing(.31f, 0f, .59f, 1f)
    // motion: MM-15 choice none
    const val detailsIn = 140
    // motion: MM-15 choice none
    const val detailsOut = 90
    // motion: MM-15 choice none
    fun <T> summarySpring() = spring<T>(dampingRatio = .8f, stiffness = 550f)

    // motion: MM-16 fit motion-sources.md#46
    const val menuOpen = 204
    // motion: MM-16 choice none
    const val menuClose = 100
    // Calculator's visible envelope sampled at 25 ms intervals, normalized to the resting panel.
    // motion: MM-16 fit motion-sources.md#46
    private val menuWidths = floatArrayOf(.575f, .700f, .785f, .856f, .911f, .948f, .978f, .993f, 1f)
    // motion: MM-16 fit motion-sources.md#46
    private val menuHeights = floatArrayOf(.109f, .302f, .548f, .747f, .868f, .933f, .970f, .990f, 1f)
    fun menuExtent(phase: Float, vertical: Boolean): Float {
        // motion: MM-16 fit motion-sources.md#46
        val samples = if (vertical) menuHeights else menuWidths
        // motion: MM-16 fit motion-sources.md#46
        val at = phase.coerceIn(0f, 1f) * samples.lastIndex
        // motion: MM-16 fit motion-sources.md#46
        val i = at.toInt().coerceAtMost(samples.lastIndex - 1)
        return samples[i] + (samples[i + 1] - samples[i]) * (at - i)
    }

    // motion: MM-03 choice none
    const val actionGesture = 360
    // motion: MM-13 fit motion-sources.md#29
    const val switchDuration = 288
    // Median travelled dp at 16 ms intervals, aligned at the 10 dp crossing.
    // motion: MM-13 fit motion-sources.md#29
    private val switchOn = floatArrayOf(0f,0f,.01f,.34f,1.78f,3.42f,5.07f,6.71f,8.36f,10f,11.64f,13.33f,15.21f,16.81f,18.04f,19.02f,19.67f,20f,20f)
    // motion: MM-13 fit motion-sources.md#29
    private val switchOff = floatArrayOf(0f,0f,.27f,.81f,2.01f,3.73f,4.58f,6.31f,8.19f,10f,11.81f,13.62f,15.42f,17.23f,18.49f,19.50f,19.88f,20f,20f)
    fun switchCurve(on: Boolean) = androidx.compose.animation.core.Easing { fraction ->
        // motion: MM-13 fit motion-sources.md#29
        val points = if (on) switchOn else switchOff
        // motion: MM-13 fit motion-sources.md#29
        val at = fraction.coerceIn(0f, 1f) * points.lastIndex
        // motion: MM-13 fit motion-sources.md#29
        val i = at.toInt().coerceAtMost(points.lastIndex - 1)
        (points[i] + (points[i + 1] - points[i]) * (at - i)) / 20f
    }
    // motion: MM-03 choice none
    val actionEasing = androidx.compose.animation.core.LinearEasing
    // motion: MM-03 choice none
    fun repeatGesture(duration: Int, distance: Float) = androidx.compose.animation.core.tween<Float>(
        (duration * distance).toInt().coerceAtLeast(1), easing = actionEasing)

    // motion: MM-15 choice none
    const val minShow = 200L
    // motion: MM-15 choice none
    const val showAfter = 150L
    // motion: MM-04 platform motion-sources.md#7
    val activityOffset = 96.dp
    // motion: MM-04 platform motion-sources.md#7
    const val activityTravel = 450
    // motion: MM-04 platform motion-sources.md#7
    const val activityFade = 83
    // motion: MM-04 platform motion-sources.md#7
    const val activityOpenFadeDelay = 50
    // motion: MM-05 platform motion-sources.md#9
    const val activityCloseFadeDelay = 35
    // motion: MM-06 platform motion-sources.md#14
    val backGestureCurve by lazy { android.view.animation.PathInterpolator(.1f, .1f, 0f, 1f) }
    // motion: MM-04 platform motion-sources.md#7
    val positionCurve by lazy { android.view.animation.PathInterpolator(android.graphics.Path().apply {
        moveTo(0f, 0f)
        cubicTo(.05f, 0f, .133333f, .06f, .166666f, .4f)
        cubicTo(.208333f, .82f, .25f, 1f, 1f, 1f)
    }) }
    // motion: MM-04 platform motion-sources.md#7
    val activityEasing = androidx.compose.animation.core.Easing { fraction -> positionCurve.getInterpolation(fraction) }
    // Add only the fitted displacement residual to the Android open curve. The
    // coefficients cover 32..144 ms of travel and return smoothly to zero.
    // motion: MM-04 fit motion-sources.md#47
    private val openCorrectionDp = floatArrayOf(0f,2f,3.667f,6.333f,3f,1.333f,1f,0f)
    // motion: MM-04 fit motion-sources.md#47
    val openPosition = androidx.compose.animation.core.Easing { t ->
        // motion: MM-04 fit motion-sources.md#47
        val x = ((t * activityTravel - 32f) / 16f).coerceIn(0f, openCorrectionDp.lastIndex.toFloat())
        // motion: MM-04 fit motion-sources.md#47
        val i = x.toInt().coerceAtMost(openCorrectionDp.lastIndex - 1)
        // motion: MM-04 fit motion-sources.md#47
        val u = x - i
        // motion: MM-04 fit motion-sources.md#47
        val d = openCorrectionDp[i] + (openCorrectionDp[i+1] - openCorrectionDp[i]) * u*u*(3f-2f*u)
        (positionCurve.getInterpolation(t) + d / activityOffset.value).coerceIn(0f, 1f)
    }
    // motion: MM-06 platform motion-sources.md#12
    const val commitStiffness = 200.0
    // motion: MM-06 platform motion-sources.md#12
    const val commitDamping = .75
    // motion: MM-06 platform motion-sources.md#32
    const val commitDurationMs = 450
    // motion: MM-04 eye google-motion.md#6
    val pageOffset = 48.dp
    // motion: MM-04 eye google-motion.md#6
    const val pageTravel = 160
    // motion: MM-04 eye google-motion.md#6
    const val pageFadeIn = 100
    // motion: MM-04 eye google-motion.md#6
    const val pageFadeOut = 80
    // motion: MM-05 eye google-motion.md#6
    const val backFadeIn = 120
    // motion: MM-06 eye google-motion.md#6
    const val backCommit = 130
    private class Curve(x1: Float, y1: Float, x2: Float, y2: Float) {
        // motion: MM-04 platform https://android.googlesource.com/platform/frameworks/support/+/bacd394bc5be186756fbef533089f6bed368a526/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/tokens/MotionTokens.kt
        val compose = CubicBezierEasing(x1, y1, x2, y2)
        // motion: MM-04 platform https://android.googlesource.com/platform/frameworks/support/+/bacd394bc5be186756fbef533089f6bed368a526/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/tokens/MotionTokens.kt
        val platform by lazy { android.view.animation.PathInterpolator(x1, y1, x2, y2) }
    }
    // motion: MM-04 platform https://android.googlesource.com/platform/frameworks/support/+/bacd394bc5be186756fbef533089f6bed368a526/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/tokens/MotionTokens.kt
    private val enter = Curve(0.05f, 0.7f, 0.1f, 1f)
    // motion: MM-04 platform https://android.googlesource.com/platform/frameworks/support/+/bacd394bc5be186756fbef533089f6bed368a526/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/tokens/MotionTokens.kt
    private val exit = Curve(0.3f, 0f, 0.8f, 0.15f)
    // motion: MM-04 platform https://android.googlesource.com/platform/frameworks/support/+/bacd394bc5be186756fbef533089f6bed368a526/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/tokens/MotionTokens.kt
    val decelerate = enter.compose
    // motion: MM-04 platform https://android.googlesource.com/platform/frameworks/support/+/bacd394bc5be186756fbef533089f6bed368a526/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/tokens/MotionTokens.kt
    val platformDecelerate get() = enter.platform
    // motion: MM-04 platform https://android.googlesource.com/platform/frameworks/support/+/bacd394bc5be186756fbef533089f6bed368a526/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/tokens/MotionTokens.kt
    val platformAccelerate get() = exit.platform
    // Fitted in the alpha tween: the first rendered sample also waits for frame dispatch.
    // motion: MM-02 fit google-motion.md#8
    private const val pillAlphaDelay = 12
    // motion: MM-02 fit google-motion.md#8
    fun pillReveal(fresh: Boolean) = androidx.compose.animation.core.tween<Float>(durationMillis = pillFade,
        delayMillis = if (fresh) pillAlphaDelay else 0, easing = androidx.compose.animation.core.LinearEasing)
    // motion: MM-02 fit google-motion.md#8
    const val pillEnterDelay = 28L
    // motion: MM-02 fit google-motion.md#8
    const val pillExitDelay = 6L
    // motion: MM-02 measured google-motion.md#8
    const val pillFade = 40
    // motion: MM-02 fit google-motion.md#8
    val pillSpring = spring<Float>(dampingRatio = 1.2f, stiffness = 2300f)
    // motion: MM-04 platform https://android.googlesource.com/platform/frameworks/support/+/bacd394bc5be186756fbef533089f6bed368a526/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/tokens/MotionTokens.kt
    val accelerate = exit.compose
    // motion: MM-06 fit motion-sources.md#45
    val backCancel = spring<Float>(dampingRatio = 1f, stiffness = 1000f)

    // Existing kit fits. The audit distinguishes these values from frame measurements.
    // motion: MM-11 platform motion-sources.md#1
    val cardDown = spring<Float>(dampingRatio = 0.9f, stiffness = 1400f)
    // motion: MM-11 choice none
    val cardUp = spring<Float>(dampingRatio = 0.66f, stiffness = 380f)
    // motion: MM-03 choice none
    const val symbolPress = 90
    // motion: MM-03 choice none
    val symbolRelease = spring<Float>(dampingRatio = 0.5f, stiffness = 700f)
    // motion: MM-03 choice none
    const val symbolFill = 320
    // motion: MM-03 choice none
    const val symbolUnfill = 200
    // motion: MM-11 choice none
    val choiceOut = androidx.compose.animation.core.tween<Float>(90, easing = androidx.compose.animation.core.FastOutLinearInEasing)
    // motion: MM-11 choice none
    val choiceIn = androidx.compose.animation.core.tween<Float>(210, delayMillis = 90, easing = androidx.compose.animation.core.LinearOutSlowInEasing)
    // motion: MM-16 platform motion-sources.md#32
    const val splashIcon = 133L
    // motion: MM-16 fit motion-sources.md#44
    const val splashFadeDelay = 0L
    // motion: MM-16 fit motion-sources.md#44
    const val splashFade = 133L
    // motion: MM-16 platform motion-sources.md#32
    const val revealDelay = 83L
    // motion: MM-16 platform motion-sources.md#32
    const val reveal = 266L
    // motion: MM-03 choice none
    const val morphEnter = 380
    // motion: MM-03 choice none
    const val morphLeave = 300
    // motion: MM-03 choice none
    const val gestureNotifications = 500
    // motion: MM-03 choice none
    const val gestureRadar = 650
    // motion: MM-03 choice none
    const val gestureEmojiObjects = 520
    // motion: MM-03 choice none
    const val gestureSchool = 600
    // motion: MM-03 choice none
    const val gestureBarChart = 620
    // motion: MM-03 choice none
    const val gestureSettings = 420
    // motion: MM-03 choice none
    const val gestureExplore = 450
    // motion: MM-03 choice none
    const val gestureSync = 450
    // motion: MM-03 choice none
    const val gestureDownload = 420
    // motion: MM-03 choice none
    const val gestureBattery = 520
    // motion: MM-03 choice none
    const val gestureBolt = 420
    // motion: MM-03 choice none
    const val gestureShield = 500
    // motion: MM-03 platform motion-sources.md#1
    val standard = CubicBezierEasing(.2f, 0f, 0f, 1f)
    // motion: MM-03 choice none
    const val instant = 0
    // motion: MM-03 choice none
    const val symbolNote = 600
    // motion: MM-03 choice none
    const val symbolSleep = 760
    // motion: MM-03 choice none
    const val symbolFocus = 760
    // motion: MM-03 choice none
    const val symbolRain = 820
    // motion: MM-03 choice none
    const val symbolFavourite = 720
    // motion: MM-03 choice none
    const val symbolCommute = 680
    // motion: MM-03 choice none
    const val symbolWorkout = 720
    // motion: MM-03 choice none
    const val symbolParty = 760
    // motion: MM-03 choice none
    const val symbolRelax = 820
    // motion: MM-03 choice none
    const val symbolHappy = 700
    // motion: MM-03 choice none
    const val symbolEnergy = 560
    // motion: MM-03 choice none
    const val symbolSmart = 760
    // motion: MM-03 choice none
    const val symbolSearch = 620
    // motion: MM-03 choice none
    const val symbolQueue = 640
    // motion: MM-03 choice none
    const val symbolHome = 560
    // motion: MM-15 choice none
    const val busyAnnounce = 700
    // motion: MM-15 choice none
    const val busyPoll = 100
    // motion: MM-15 choice none
    const val busyTimeout = 8000
    // motion: MM-16 choice none
    const val splashWaitMax = 900L
    // motion: MM-03 fit motion-sources.md#43
    const val globeDuration = 424
    // The renderer samples the first tween frame one display tick after selection.
    // Fit the early optical pose, then rejoin the measured whole-turn trajectory.
    // motion: MM-03 fit motion-sources.md#43
    val globeTurn = androidx.compose.animation.core.keyframes<Float> {
        durationMillis = globeDuration
        .041f at 0
        .1f at (globeDuration / 10)
    }
    // motion: MM-03 fit motion-sources.md#43
    const val timerDuration = 404
    // Inferred gesture duration from four Bedtime visits in 065209.
    // motion: MM-03 fit motion-sources.md#48
    const val bedtimeMarkDuration = 744
    // Computed compensation of one calibrated Compose film frame.
    // motion: MM-03 fit motion-sources.md#48
    const val bedtimePhaseLead = 16
    // Inferred duration fitted to the stopwatch sweep.
    // motion: MM-03 fit motion-sources.md#43
    const val stopwatchDuration = 542
    // motion: MM-03 fit motion-sources.md#43
    val stopwatchSweep by lazy { android.view.animation.PathInterpolator(android.graphics.Path().apply {
        moveTo(0f, 0f)
        cubicTo(.082f, .097f, .201f, .012f, .298f, .404f)
        cubicTo(.436f, .873f, .680f, .953f, 1f, 1f)
    }) }
    // motion: MM-03 fit motion-sources.md#43
    fun clockProgress(t: Float): Float {
        // motion: MM-03 fit motion-sources.md#43
        val u = t.coerceIn(0f, 1f) * 6f
        return ((1f - (1f + u) * kotlin.math.exp(-u)) / (1f - 7f * kotlin.math.exp(-6f))).coerceIn(0f, 1f)
    }
    // motion: MM-16 fit motion-sources.md#44
    val launchPosition = CubicBezierEasing(.185f, 0f, .179f, .978f)
    // motion: MM-16 fit motion-sources.md#44
    val launchAlpha = CubicBezierEasing(.057f, .019f, .841f, 1f)
}
