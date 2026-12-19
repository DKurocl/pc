# Public motion sources

Read on 2026-12-06. A branch identifies the retrieved public version; licensed source lines below are excerpts. Library defaults and platform window transitions are distinct from measured Google app behaviour. Source line numbers refer to the retrieved file (the Compose test source archive was read by member).

<a id="1"></a>

## 1. StandardMotionTokens

Version androidx-main; read 2026-12-06. MM-02, MM-08, MM-10, MM-11, MM-13. [Source](https://raw.githubusercontent.com/androidx/androidx/androidx-main/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/tokens/StandardMotionTokens.kt)

```text
const val SpringDefaultSpatialDamping = 0.9f
const val SpringDefaultSpatialStiffness = 700.0f
const val SpringFastEffectsDamping = 1.0f
const val SpringFastEffectsStiffness = 3800.0f
const val SpringFastSpatialDamping = 0.9f
const val SpringFastSpatialStiffness = 1400.0f
```

<a id="2"></a>

## 2. ExpressiveMotionTokens

Version androidx-main; read 2026-12-06. MM-02, MM-08, MM-13. [Source](https://raw.githubusercontent.com/androidx/androidx/androidx-main/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/tokens/ExpressiveMotionTokens.kt)

```text
const val SpringDefaultSpatialDamping = 0.8f
const val SpringDefaultSpatialStiffness = 380.0f
const val SpringFastSpatialDamping = 0.6f
const val SpringFastSpatialStiffness = 800.0f
```

<a id="3"></a>

## 3. AnimatedContent

Version androidx-main; read 2026-12-06. MM-01. [Source](https://raw.githubusercontent.com/androidx/androidx/androidx-main/compose/animation/animation/src/commonMain/kotlin/androidx/compose/animation/AnimatedContent.kt)

```text
(fadeIn(animationSpec = tween(220, delayMillis = 90)) +
scaleIn(initialScale = 0.92f, animationSpec = tween(220, delayMillis = 90)))
.togetherWith(fadeOut(animationSpec = tween(90)))
```

<a id="4"></a>

## 4. NavItem

Version androidx-main; read 2026-12-06. MM-02, MM-03. [Source](https://raw.githubusercontent.com/androidx/androidx/androidx-main/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/NavigationItem.kt)

```text
val animatedIndicatorWidth = (totalIndicatorWidth * indicatorAnimationProgress).roundToInt()
animationSpec = MotionSchemeKeyTokens.DefaultSpatial.value(),
alpha = indicatorAnimationProgress()
```

<a id="5"></a>

## 5. ViewNav

Version master; read 2026-12-06. MM-02. [Source](https://raw.githubusercontent.com/material-components/material-components-android/master/lib/java/com/google/android/material/navigation/NavigationBarItemView.java)

```text
R.attr.motionDurationLong2,
private static final float SCALE_X_HIDDEN = .4F;
private static final float ALPHA_FRACTION = 1F / 5F;
return AnimationUtils.lerp(SCALE_X_HIDDEN, SCALE_X_SHOWN, progress);
```

<a id="6"></a>

## 6. MaterialMotion

Version master; read 2026-12-06. MM-02, MM-07. [Source](https://raw.githubusercontent.com/material-components/material-components-android/master/docs/theming/Motion.md)

```text
**?attr/motionDurationLong2** | `500ms`
<item name="motionDurationLong2">450</item>
```

<a id="7"></a>

## 7. OpenEnter

Version android-17.0.0_r2; read 2026-12-06. MM-04. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/res/anim/activity_open_enter.xml)

```text
android:startOffset="50"
android:duration="83" />
android:fromXDelta="96dp"
android:duration="450" />
```

<a id="8"></a>

## 8. OpenExit

Version android-17.0.0_r2; read 2026-12-06. MM-04. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/res/anim/activity_open_exit.xml)

```text
android:fromAlpha="1.0"
android:toAlpha="1.0"
android:toXDelta="-96dp"
android:duration="450" />
```

<a id="9"></a>

## 9. CloseExit

Version android-17.0.0_r2; read 2026-12-06. MM-05. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/res/anim/activity_close_exit.xml)

```text
android:startOffset="35"
android:duration="83" />
android:toXDelta="96dp"
android:duration="450" />
```

<a id="10"></a>

## 10. CloseEnter

Version android-17.0.0_r2; read 2026-12-06. MM-05. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/res/anim/activity_close_enter.xml)

```text
android:fromXDelta="-96dp"
```

<a id="11"></a>

## 11. PredictiveGuide

Version Android Developers; read 2026-12-06. MM-06. [Source](https://developer.android.com/design/ui/mobile/guides/patterns/predictive-back?hl=en)

```text
Exit Scale
100%
90%
which the exiting screen fully fades out and the entering screen starts to fade
in. At the 35% mark, neither screen is showing.
Calculate for required 8dp margin: ((screen width / 20) - 8) dp
110%
```

<a id="12"></a>

## 12. Back

Version android-17.0.0_r2; read 2026-12-06. MM-06. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/libs/WindowManager/Shell/src/com/android/wm/shell/back/CrossActivityBackAnimation.kt)

```text
internal const val MAX_SCALE = 0.85f
internal const val INITIAL_ENTERING_SCALE = 0.95f
val progress = gestureInterpolator.getInterpolation(backEvent.progress)
applyTransform(closingTarget?.leash, currentClosingRect, 1f)
private const val MAX_SCRIM_ALPHA_DARK = 0.8f
```

<a id="13"></a>

## 13. DefaultBack

Version android-17.0.0_r2; read 2026-12-06. MM-06. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/libs/WindowManager/Shell/src/com/android/wm/shell/back/DefaultCrossActivityBackAnimation.kt)

```text
val closingAlpha = max(1f - linearProgress * 5, 0f)
private const val POST_COMMIT_DURATION = 450L
targetClosingRect.offset(currentClosingRect.left + enteringStartOffset, 0f)
private val postCommitInterpolator = Interpolators.EMPHASIZED
```

<a id="14"></a>

## 14. BackInterp

Version android-17.0.0_r2; read 2026-12-06. MM-06. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/java/android/view/animation/BackGestureInterpolator.java)

```text
super(0.1f, 0.1f, 0f, 1f);
```

<a id="15"></a>

## 15. BackHelper

Version master; read 2026-12-06. MM-06. [Source](https://raw.githubusercontent.com/material-components/material-components-android/master/lib/java/com/google/android/material/motion/MaterialMainContainerBackHelper.java)

```text
private static final float MIN_SCALE = 0.9f;
progress = interpolateProgress(progress);
float scale = lerp(1, MIN_SCALE, progress);
float availableHorizontalSpace = max(0, (width - MIN_SCALE * width) / 2 - minEdgeGap);
float translationX = lerp(0, availableHorizontalSpace, progress) * (leftSwipeEdge ? 1 : -1);
```

<a id="16"></a>

## 16. BaseBackHelper

Version master; read 2026-12-06. MM-06. [Source](https://raw.githubusercontent.com/material-components/material-components-android/master/lib/java/com/google/android/material/motion/MaterialBackAnimationHelper.java)

```text
private final TimeInterpolator progressInterpolator = new PathInterpolator(0.1f, 0.1f, 0, 1);
```

<a id="17"></a>

## 17. ShellDims

Version android-17.0.0_r2; read 2026-12-06. MM-06, MM-16. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/libs/WindowManager/Shell/res/values/dimen.xml)

```text
<dimen name="starting_surface_exit_animation_window_shift_length">20dp</dimen>
<dimen name="cross_task_back_vertical_margin">8dp</dimen>
<dimen name="cross_activity_back_entering_start_offset">96dp</dimen>
```

<a id="18"></a>

## 18. MdcDims

Version master; read 2026-12-06. MM-06. [Source](https://raw.githubusercontent.com/material-components/material-components-android/master/lib/java/com/google/android/material/motion/res/values/dimens.xml)

```text
<dimen name="m3_back_progress_main_container_min_edge_gap">8dp</dimen>
```

<a id="19"></a>

## 19. GestureSpring

Version android-17.0.0_r2; read 2026-12-06. MM-06. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/java/android/window/BackProgressAnimator.java)

```text
.setStiffness(SpringForce.STIFFNESS_MEDIUM)
.setDampingRatio(SpringForce.DAMPING_RATIO_NO_BOUNCY);
```

<a id="20"></a>

## 20. PhysicsSpring

Version android-17.0.0_r2; read 2026-12-06. MM-06. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/java/com/android/internal/dynamicanimation/animation/SpringForce.java)

```text
public static final float STIFFNESS_MEDIUM = 1500f;
public static final float DAMPING_RATIO_NO_BOUNCY = 1f;
```

<a id="21"></a>

## 21. Interp

Version android-17.0.0_r2; read 2026-12-06. MM-02, MM-05, MM-06, MM-07. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/res/interpolator/fast_out_extra_slow_in.xml)

```text
android:pathData="M 0,0 C 0.05, 0, 0.133333, 0.06, 0.166666, 0.4 C 0.208333, 0.82, 0.25, 1, 1, 1"/>
```

<a id="22"></a>

## 22. Container

Version master; read 2026-12-06. MM-07. [Source](https://raw.githubusercontent.com/material-components/material-components-android/master/lib/java/com/google/android/material/transition/MaterialContainerTransform.java)

```text
/* fade= */ new ProgressThresholds(0f, 0.25f),
/* scale= */ new ProgressThresholds(0f, 1f),
/* scaleMask= */ new ProgressThresholds(0f, 1f),
/* shapeMask= */ new ProgressThresholds(0f, 0.75f));
```

<a id="23"></a>

## 23. Menu

Version androidx-main; read 2026-12-06. MM-08. [Source](https://raw.githubusercontent.com/androidx/androidx/androidx-main/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/Menu.kt)

```text
val scaleAnimationSpec = MotionSchemeKeyTokens.FastSpatial.value<Float>()
val alphaAnimationSpec = MotionSchemeKeyTokens.FastEffects.value<Float>()
internal const val ClosedScaleTarget = 0.8f
```

<a id="24"></a>

## 24. Dialog

Version android-17.0.0_r2; read 2026-12-06. MM-09. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/res/anim/dialog_enter.xml)

```text
<scale android:fromXScale="0.9" android:toXScale="1.0"
android:duration="@android:integer/config_activityDefaultDur" />
android:duration="@android:integer/config_activityShortDur" />
```

<a id="25"></a>

## 25. CoreConfig

Version android-17.0.0_r2; read 2026-12-06. MM-09. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/res/values/config.xml)

```text
<integer name="config_activityShortDur">150</integer>
<integer name="config_activityDefaultDur">220</integer>
```

<a id="26"></a>

## 26. Snackbar

Version androidx-main; read 2026-12-06. MM-10. [Source](https://raw.githubusercontent.com/androidx/androidx/androidx-main/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/SnackbarHost.kt)

```text
animation = MotionSchemeKeyTokens.FastEffects.value(),
animation = MotionSchemeKeyTokens.FastSpatial.value(),
val scale = remember { Animatable(if (!visible) 1f else 0.8f) }
```

<a id="27"></a>

## 27. Session

Version android-17.0.0_r2; read 2026-12-06. MM-11. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/graphics/java/android/graphics/drawable/RippleAnimationSession.java)

```text
private static final int ENTER_ANIM_DURATION = 450;
private static final int EXIT_ANIM_DURATION = 375;
private static final TimeInterpolator LINEAR_INTERPOLATOR = new LinearInterpolator();
new PathInterpolator(0.4f, 0f, 0.2f, 1f);
exit.setInterpolator(LINEAR_INTERPOLATOR);
```

<a id="28"></a>

## 28. Fab

Version androidx-main; read 2026-12-06. MM-12. [Source](https://raw.githubusercontent.com/androidx/androidx/androidx-main/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/FloatingActionButton.kt)

```text
val sizeAnimationSpec = MotionSchemeKeyTokens.FastSpatial.value<Float>()
val opacityAnimationSpec = MotionSchemeKeyTokens.FastEffects.value<Float>()
animationSpec = MotionSchemeKeyTokens.FastSpatial.value(),
```

<a id="29"></a>

## 29. Switch

Version androidx-main; read 2026-12-06. MM-13. [Source](https://raw.githubusercontent.com/androidx/androidx/androidx-main/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/Switch.kt)

```text
val animationSpec = MotionSchemeKeyTokens.FastSpatial.value<Float>()
```

<a id="30"></a>

## 30. ViewSlider

Version master; read 2026-12-06. MM-14. [Source](https://raw.githubusercontent.com/material-components/material-components-android/master/lib/java/com/google/android/material/slider/BaseSlider.java)

```text
private static final int DEFAULT_LABEL_ANIMATION_ENTER_DURATION = 83;
private static final int DEFAULT_LABEL_ANIMATION_EXIT_DURATION = 117;
```

<a id="31"></a>

## 31. Progress

Version androidx-main; read 2026-12-06. MM-15. [Source](https://raw.githubusercontent.com/androidx/androidx/androidx-main/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/ProgressIndicator.kt)

```text
internal const val CircularAnimationProgressDuration = 6000
internal const val CircularAnimationAdditionalRotationDuration = 300
```

<a id="32"></a>

## 32. ShellTimes

Version android-17.0.0_r2; read 2026-12-06. MM-16. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/libs/WindowManager/Shell/res/values/config.xml)

```text
<integer name="starting_window_app_reveal_icon_fade_out_duration">133</integer>
<integer name="starting_window_app_reveal_anim_delay">83</integer>
<integer name="starting_window_app_reveal_anim_duration">266</integer>
```

<a id="33"></a>

## 33. Edge

Version android-17.0.0_r2; read 2026-12-06. MM-17. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/java/android/widget/EdgeEffect.java)

```text
private static final double NATURAL_FREQUENCY = 24.657;
private static final double DAMPING_RATIO = 0.98;
```

<a id="34"></a>

## 34. Pull

Version androidx-main; read 2026-12-06. MM-18. [Source](https://raw.githubusercontent.com/androidx/androidx/androidx-main/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/pulltorefresh/PullToRefresh.kt)

```text
public val PositionalThreshold: Dp = 80.dp
private const val DragMultiplier = 0.5f
```

<a id="35"></a>

## 35. AdaptiveRate

Version Android Developers; read 2026-12-06. MM-19. [Source](https://developer.android.com/develop/ui/views/animations/adaptive-refresh-rate?hl=en)

```text
REQUESTED_FRAME_RATE_CATEGORY_NORMAL: Indicates a middle frame rate suitable for animations that don't require higher frame rates, or don't benefit from high smoothness. This is normally 60 Hz or close to it.
```

<a id="36"></a>

## 36. Perfetto

Version Android Developers; read 2026-12-06. MM-19. [Source](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-metrics?hl=en)

```text
frameOverrunMs: the amount of time a given frame misses its deadline by.
```

<a id="37"></a>

## 37. Haptic

Version android-17.0.0_r2; read 2026-12-06. MM-20. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/vibrator/HapticFeedbackVibrationProvider.java)

```text
case HapticFeedbackConstants.SCROLL_TICK:
case HapticFeedbackConstants.SEGMENT_TICK:
return VibrationEffect.get(VibrationEffect.EFFECT_TICK);
```

<a id="38"></a>

## 38. Animator

Version android-17.0.0_r2; read 2026-12-06. MM-21. [Source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/java/android/animation/ValueAnimator.java)

```text
public static boolean areAnimatorsEnabled() {
return !(sDurationScale == 0);
```

<a id="39"></a>

## 39. AospMotion

Version android17-release; read 2026-12-06. MM-19. [Source](https://android.googlesource.com/platform/platform_testing/+/android17-release/libraries/motion/src/platform/test/motion/RecordedMotion.kt)

```text
* @param screenshots screenshot of the animation per `frameId` in [timeSeries].
timeSeries.frameIds.zip(screenshots) { frameId, bitmap ->
```

<a id="40"></a>

## 40. ComposeTestSources

Version 1.12.1; read 2026-12-06. MM-19. [Source](https://dl.google.com/dl/android/maven2/androidx/compose/ui/ui-test-android/1.12.1/ui-test-android-1.12.1-sources.jar)

```text
private const val DefaultFrameDelay = 16_000_000L
```

<a id="41"></a>

## 41. TestAnimations

Version Android Developers; read 2026-12-06. MM-19. [Source](https://developer.android.com/develop/ui/compose/animation/testing?hl=en)

```text
the specified duration. Rather, it rounds it up to the nearest duration that is
a multiple of the frame duration.</p>
```

<a id="42"></a>

## 42. Authored motion registry

FamilyMotion.kt holds the instantiated springs, interpolators and durations for the family. The named gesture and symbol tokens are kit choices. The Settings Activity tokens use sections 7 to 10 and 21. The Back fling constants use sections 12, 13 and 19. The 2300 stiffness with damping 1.2 is inferred from the Clock width fit. Built-in Material components may use their library's own default motion scheme. The check_kit_physics.py gate rejects a second spring or cubic constructor and inline numeric durations at animation call sites. Physical release timing cannot be recovered from a token.

<a id="43"></a>

## 43. Clock icon envelopes

Measured at 120 Hz using PTS and thresholded cumulative glyph change. Globe 2.5 to 97.5 percent spans 15..366 ms and 15..391 ms relative to label selection. Hourglass spans 24..367 ms on two visits. Stopwatch spans 34..494 ms with a 58 ms threshold sensitivity. The critical spring gives the smallest glyph-change residual for the hourglass and globe. The stopwatch fit is less discriminating. The starting 384, 368 and 496 ms animator durations ended visibly early on the kit glyphs. The render-fit durations are 432, 404 and 568 ms. They are inferred and assessed against the visible glyph motion, independently of the animation timer. Cumulative change cannot establish overshoot direction. Alarm and bedtime use the Material Symbol's fill change; the supplied visits do not establish an independent signed rotation for either.

The five glyph masters come from Material Symbols Outlined, Apache-2.0, upstream material-design-icons commit 10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7. Run family-kit/tools/morph_data.py with the upstream font, destination ClockMorphData.kt, and --clock. Keep the matching .codepoints file beside the font. No Clock artwork enters this process.

The first physical blind round exposed a collapsing world-clock silhouette. The language symbol now keeps its 800-unit rim fixed and projects moving meridians. Its initial 400 ms timeline is inferred from the two visible 366 and 391 ms optical endpoints. The rendered glyph and the animation timer are measured separately.

In the subsequent bar film the stopwatch reached the early high-speed part before Clock. At 101 ms from label selection the old normalized optical motion was .240 and the phone trace was .076. The revised 542 ms hand sweep uses two joined monotone cubic segments. Alternating PTS from the single stopwatch recording guided the initial curve fit. Its early control points were then adjusted against the rendered glyph, so this recording is calibration evidence. The 60 Hz film reaches the 2.5 and 97.5 percent landmarks at 32 and 496 ms (phone 33.67 and 493.96 ms). Whole-curve RMS falls from .0750 to .0182. The hourglass still uses the original curve.

The explicit globe geometry keeps a fixed rim and latitude strokes and projects three meridians over 424 ms. The stroke widths and perspective are inferred from optical coverage. At a local midpoint threshold two original visits both have median settled area 2035 px and peak areas 2203 and 2205 px. The revised kit film gives 2030 and 2207 px. All 157 reference samples and 43 kit frames keep a 60 x 60 px silhouette. No foreground mask or original artwork is distributed. The optical start still occurs at 32 ms (phone 15.39 and 14.72 ms). The 384 ms finish lies between the two measured endpoints (366.11 and 390.60 ms). Such an interval exceeds the width of a single common +/-8.33 ms endpoint tolerance.

<a id="44"></a>

## 44. Clock launch

The recording 203212 gives 132.8 ms between the last full ring and contrast below two percent. The first reliable title has a vertical offset of 18.67 dp. The open Android Shell resource values are 133 ms icon fade, 83 ms reveal delay and 266 ms reveal duration (section 32). The kit uses those times and a 20 dp initial Y offset. Timing of the whole launch window relative to the icon is inferred. A Compose content film verifies the renderer at the View animator's sampled fractions. It does not measure the platform compositor or time-to-first-frame.

With the 83 ms delay and 266 ms duration fixed, separate fits to title translation and contrast give (.185, 0, .179, .978) and (.057, .019, .841, 1). Alternating reliable phone PTS were held out for validation. Maximum held-out model residual before 60 Hz sampling: 0.70 dp and 0.050 contrast. The existing general page deceleration was much faster at the start. These fitted curves describe this observed launch and do not identify the private app implementation.

<a id="45"></a>

## 45. Back cancellation

Measured from Settings 203119, the return from 1 to 90 percent takes 117, 125 and 125 ms. Observed maximum scale after returning was 1.00011. A critically damped unit-mass response with stiffness 1000 gives a 118 ms interval between those thresholds. It describes the visible return; the screen recording cannot separate finger reversal from release. Full left and right synthetic callbacks are filmed at 448 dp and use the captured window geometry. B1 and B2 commits retain their independent replay.

## 46. Calculator overflow reveal

Measured with a 3 px/dp connected surface contour on the original Pixel recording. After the first visible geometry sample the panel reaches 588 x 780 px in 201 ms. The largest width and height equal the settled dimensions. The paired default Expressive popup overshot by 11 and 14 px. The kit uses bounded interpolation of the measured width and height and a 204 ms linear timeline. The brief entry gain and 100 ms reverse are inferred. The Material anchor determines the pivot and popup placement.

## 47. Settings page open displacement

Measured from settings-open.txt using two independent shifted reference images and their foreground contribution. Compare both X coordinates at the same six reliable PTS after the half-alpha crossing. Computed correction to Android 17 horizontal travel: residual knots in dp every 16 ms between 32 and 144 ms, zero outside that interval. The same correction drives both layers. These coefficients are fitted to this recording; opacity and reverse retain the platform clock.

## 48. Clock Bedtime Z

Measured on clip 065209: the last disappearance times of the small Z were 734.05, 735.12, 727.50 and 745.06 ms after the filled bed appeared. Inferred duration: 744 ms for the gesture envelope. Computed capture correction: one 16 ms Compose frame (first tween sample after selection). The corrected generated film first shows the mark at 192 ms and loses it at 736 ms. Use the calibrated film clock for this correction; the phone itself uses variable PTS. [Numeric Z measurements](https://github.com/DKurocl/pixel-apk/blob/51e244d/docs/restyle/kit-screens/dec7-motion/bedtime.csv) and [matching-time comparison](https://github.com/DKurocl/pixel-apk/blob/51e244d/tests/phone_measure/compare_dec7_motion.py).

## 47. Inline brief

The owner's two Weather reveals at 14.917 s and 18.667 s show a rightward colour crest at one width per second. Widths 480 and 288 px share a wavelength and differ by a third of a period. The next clock moves 33 px with no reversal in about 250 ms. The curve is a fit to sampled frames. The 1 s minimum, tap spring and detail fade are kit choices. Actual inference can be slower. The reference contains no tap on the chevron.
