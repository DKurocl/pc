# Pixel observations across Google apps

Count each updated app once per comparable behaviour. Repeated taps improve precision but do not add votes. Use visible navigation, shape and motion evidence to establish the Expressive treatment. When eligibility or the behaviour is ambiguous, record the observation separately. For a system window, launch or predictive Back one verified system path is sufficient. Numeric PTS are measured, interval differences and pixel projections are computed, and attribution or a chosen curve is inferred.

## Switching bottom destinations

| App | What appears on the phone | Method | Clip, seconds |
| --- | --- | --- | --- |
| Clock, Expressive | Alarms disappears and the World clock title replaces it across adjacent samples; actual clock data appears later. | Measured title interval 2.940644 to 2.948256, computed 7.61 ms. Content arrival confirmed by eye. | 153955, 2.94 to 3.05 |
| Clock, same vote | Seven changes of the Alarms/Bedtime title in adjacent decoded frames. Measured intervals span 7.65 to 10.42 ms. The first Bedtime visit loads the body after the title. | Per-frame ink projection and visual inspection. Seven selection changes, four into Bedtime; the rough index counted eight. | 065209, 0.99 to 12.36 |
| Drive | Outgoing file rows visibly lose contrast before the spinner, then data appears on the empty destination. The two effects are distinguishable. | Measured five intermediate frames in outgoing list ROI; computed 47.12 ms between 10% and 90%. Eligibility for the same Expressive navbar is unconfirmed. | 153833, 13.448144 to 13.495267; loading visible to 14.36 |
| Drive, same vote | The supplied text index describes direction-dependent changes. The 7 Dec source MP4 is absent from the provided four inner ZIPs. | By-eye report in supplied index only, no independent measurement. | 065634, 0.89 to 0.98 and 1.36 to 1.51 |
| Contacts | Old list and incoming illustration coexist over multiple frames with a fixed search header. | Measured 13 intermediate frames, computed 125.81 ms. The recording shows the older bar; excluded from Expressive vote. | 153903, 3.446622 to 3.572433 |
| Translate | Search, Saved and live Translate include overlays or mode changes. The floating tool bar is a separate pattern. | By eye; comparable destination pair unverified. | 153314, 2.27 to 10.14 |
| Camera, Recorder, Messages, Settings and Calculator | Captures cover modes, details, a thread, Settings navigation or keys. No additional verified Expressive bottom-destination vote. | Indexed actions, no comparable vote. | 122106, 1.53 to 5.99; 122825, 2.35 to 7.55; 153638, 1.85 to 7.65; 065512, 1.62 to 3.48; 065410, 2.55 to 2.67 |

Decision: **no majority** among distinct verified updated apps. Keep the scaffold's instant root-tab swap. Use PageHost for an animated deeper page. Do not infer a whole-page transition from an incoming list or the pill. The generated app's measured film shows the old body at 16 ms and the new body at 32 ms with no intermediate state; this measures one 16 ms sampling interval.

## Open surfaces, actions and press feedback

| Behaviour | App, clip and time | Evidence | Kit decision |
| --- | --- | --- | --- |
| Alarm edit | Clock 065140, 1.02 to 1.40; 3.30 to 3.68; 7.72 to 7.87; 15.57 to 16.65 | Measured handle and exposed-title contrast. First open handle moves from y=1452 at 1.0723 to 1196 px at 1.4005. During slow dismissal its position follows the drag. Once the sheet is down near the bar the handle cannot be isolated. | No majority for a universal editor curve. Keep the Clock-style item editor as a named recipe. |
| Modal scrim | Clock, same clip, 0 to 3.45 and Settings 065444, 15.52 to 16.20 | Measured stable Clock title luma p98 about 161 to 109: inferred black scrim about 0.32. Dark Settings underlay 44 to 18, computed 0.591 from compressed luma; PNG gives 0.60. | Modal sheet 0.32; system dialog 0.60. Settings and the Clock picker also agree in PNGs 04, 12 and 20. |
| Bedtime | Clock 065209, selections at 0.99424, 4.58746, 8.12051 and 12.34683 | Bed fills immediately. Isolated Z component at three luma thresholds excludes bed and most sparkle. At threshold 135 six-pixel appearance is 176 to 193 ms after fill and disappearance is 727 to 745 ms. | A named Clock glyph. Keep the generic authored-motion rule for other symbols. |
| Swipe, Undo and empty list | Clock 065329, 2.38 to 5.75, 7.63 to 10.33, 12.50 to 16.30 | Measured exposed red-action span and stationary message luma. Both drag directions visible by eye; Undo brings the item back. | No majority. FamilySwipeDelete keeps its directional default and supports bothDirections for this recipe. |
| Menu | Calculator 065410, 2.50 to 2.88, 6.09 to 6.21, 8.13 to 8.24 | Measured 488 by 544 px at 2.581978, 536 by 704 at 2.623222. Full PNG bounds 588 by 780 px. Eight-pixel film analysis grid. | No majority. Retain the existing aperture and use the component-specific 28 dp menu corner. |
| Held presses | Settings row 065444, 2.70 to 4.90; Calculator 065410, 12.07 to 13.20 and 16.50 to 17.10; Clock 065329, 2.38 to 4.76 | Measured dark Settings row luma 44 to 79. Number-key luma 37 to 47, operator 59 to 92. Clock card and Settings light row use the rest/held PNG pairs in lossless-layers.json. | No majority for a common pressed alpha or ripple growth law. Retain per-role treatments. |
| System page and Back | Settings 065512, 1.62 to 3.48 and 7.47 to 8.48 | The light page reveals a dimmed parent and moves while the finger is held. Measured exposed margin near 191 against 239 luma at 8.055 s on the right. Inferred local attenuation about 0.20. Mixed layers and movement prevent a universal alpha fit. | System exception. Retain the verified Settings trajectory. |
| System launch | Clock 153955, 0 to 1.81 | Prior packet-timed launch study in PHONE_CHECKS.md. | System exception. |
| Static sizing, colour and type | Settings 03 to 06 and 20, Calculator 07 to 10, Clock 11 to 19 | Measured PNG bounds and colour. Radius and font fits inferred. PNGs have no PTS. Distinct app/part roles are retained in lossless-parts.json and lossless-type.json. | No majority for a universal app surface, corner or font setting. Use the documented role. |

## Recordings that could settle the remaining majority questions

- One continuous sequence in two other visibly Expressive apps covering the same edit sheet (swipe and Back), item deletion/Undo, held row and anchored menu would distinguish role-specific behaviour from a majority. No additional tab recording requested.

## Later

Translate's floating three-item bar and Drive's multi-action FAB menu.

## Reproduce the comparison

The repository stores each ROI and presentation timestamp under docs/restyle/kit-screens/tab-traces and dec7-motion. Run tests/phone_measure/tab_content.py for an isolated tab interval, bedtime_mark.py for the native-resolution mark, and dec7_motion.py for the five other local recordings. compare_tab_pages.py and compare_dec7_motion.py compare generated kit pixels with numeric observations at the phone timestamps. No reference raster is needed by CI.
