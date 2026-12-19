package ua.olex.family

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity

import android.window.SplashScreenView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant

/** How far the app has come up after the splash (0 hidden, 1 shown). Read in the draw phase by [Modifier.splashReveal]. */
class RevealState(start: Float = 0f) {
    var value by mutableFloatStateOf(start)
}

/** Fade and raise the page from the 20 dp offset seen on the Pixel Clock launch. */
fun Modifier.splashReveal(state: RevealState): Modifier = graphicsLayer {
    val t = state.value.coerceIn(0f, 1f)
    alpha = FamilyMotion.launchAlpha.transform(t)
    translationY = 20.dp.toPx() * (1f - FamilyMotion.launchPosition.transform(t))
}

/** Hand over the native launch window after its icon motion. A warm launch starts settled. */
object SplashHandoff {
    fun install(activity: Activity, reveal: RevealState) {
        activity.splashScreen.setOnExitAnimationListener { splash ->
            val saver = activity.getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode == true
            if (saver || !ValueAnimator.areAnimatorsEnabled()) { reveal.value = 1f; splash.remove(); return@setOnExitAnimationListener }
            val end = splash.iconAnimationStart?.plus(splash.iconAnimationDuration ?: Duration.ZERO)
            val wait = end?.let { (it.toEpochMilli() - Instant.now().toEpochMilli()).coerceIn(0, FamilyMotion.splashWaitMax) } ?: 0
            splash.postDelayed({ handOver(splash, reveal) }, wait)
        }
    }

    private fun handOver(splash: SplashScreenView, reveal: RevealState) {
        val accelerate = FamilyMotion.platformAccelerate
        val decelerate = FamilyMotion.platformDecelerate
        reveal.value = 0f
        splash.iconView?.animate()?.alpha(0f)?.setDuration(FamilyMotion.splashIcon)?.setInterpolator(accelerate)?.start()
        splash.animate().alpha(0f).setStartDelay(FamilyMotion.splashFadeDelay).setDuration(FamilyMotion.splashFade).setInterpolator(decelerate).withEndAction { splash.remove() }.start()
        revealContent(reveal)
    }

    /** Play the same content handoff when the splash window is supplied by a review scene. */
    fun revealContent(reveal: RevealState) {
        ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = FamilyMotion.revealDelay; duration = FamilyMotion.reveal; interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { reveal.value = it.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(animation: Animator) { reveal.value = 1f } })
            start()
        }
    }
}
