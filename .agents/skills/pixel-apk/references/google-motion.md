# Google motion, measured: bottom bar, pages, Back, expand, menus (Clock, Play Store, Settings, Contacts, Messages, Calculator, Recorder)

Source: a screen recording of Google Clock and Google Play Store on the owner's Pixel 10 Pro XL, 4 Dec 2026, 1344 x 2992, 120 Hz,
variable frame rate (use each frame's PTS, never frame index / 120). Density 3.0, derived from the nav indicator being 32 dp = 96 px.
The tables below publish measurements from the source recordings.

Everything below says how it was known: **measured** (pixels per frame), **read by eye** (from frames 8 to 17 ms apart, about 15 degrees),
or **not measured**. Do not tighten a number past its row.

## 1. A tab change does not animate the page (measured, two apps)

- Clock, World clock to Timers: the page is replaced in **one frame**. No fade, no scale, no slide, no stagger.
- Play Store, Apps to Games: also one frame. The new page arrives with grey skeleton blocks that fill with content later; that is loading, not a transition.
- All of the motion is in the bottom bar. So a tab page does not get a fade-through, a staggered entrance or an arrival animation.
  (Alerts did, until this note: fade-through 90 ms out, 210 ms in from 96 %.)
- Not measured: how a page deeper than a tab (Settings and back, Predictive Back) moves in these apps. They are not in the recording.

## 2. The indicator pill (measured; timing superseded by section 8)

Section 8 re-measured the bar every frame from the ink change and is the rule. The numbers below were taken from the tap in the first
recording and are kept for the record.


- Size **56 x 32 dp** (164 x 96 px), the M3 Expressive indicator. Alerts and the old `:family` bar draw 64 x 32.
- Colours in the recording (a dark, blue tinted scheme): page `#0B0C11`, bar `#15191F`, pill `#394554`, selected icon `#B3BED3`.
  Use the theme's roles (`secondaryContainer`, `onSecondaryContainer`), not these numbers.
- The bar is 88 dp from its top to the screen bottom: 64 dp of bar plus the gesture inset.
- Opening, tap at 0: the pill is **not** a full capsule scaled from the centre. It starts at about the icon's own width (12 dp) at full
  height and grows **sideways**. Width in dp: +14 ms 15, +31 23, +47 26, +64 34, +82 39, +98 47, +115 48, +133 49, +148 51, +182 52, +198 53, then 55.
  About 90 % at +100 ms, 98 % at +200 ms.
- **No overshoot** was found in the width (monotonic). An earlier note in this repo said "a touch past its width"; that was not supported.
  It fits a critically damped spring: `spring(dampingRatio = 1f, stiffness = 900f to 1500f)`. Reading, not Google's constant.
- The pill that is let go shrinks and fades in about 70 ms, before the new one is half open.
- Ink (icon and label) of the chosen tab changes colour **in the first frame after the tap**; only the pill and the icon motion take time.

## 3. The icon (measured for one icon, read by eye)

Hourglass (Timers), tap at 0, in this order:

| t after tap | what happens |
|---|---|
| +8 ms | starts turning |
| about +90 ms | at 90 degrees |
| about +170 to +200 ms | at 180 degrees (the glyph is symmetric) |
| to about +300 ms | settles with a wobble of about 8 degrees either way |
| about +200 to +300 ms | **the sand in the lower bulb fills**, after the turn, as its own part |

- The fill is not a cross-fade from outline to solid. It is a part of the glyph that grows once the glyph has finished its main move.
- The whole thing is about **350 ms**, and it overlaps the pill's growth, so the eye reads it as one gesture.
- World clock (globe), Alarms: the inner lines of the globe fill quickly while the pill is still growing. No larger move.
- Not measured: the bell, map, bolt, history and stopwatch gestures. Their timing here is unconfirmed.

## 4. What this means for an owner app (superseded by section 8)

1. Tab pages change at once. Motion budget goes to the bar.
2. Pill: 56 x 32 dp, grows sideways from the icon's width at full height, about 200 ms, critically damped, no overshoot; the old one goes in about 70 ms.
3. Ink changes colour at once.
4. Each icon's gesture is one move of about 350 ms whose fill belongs to the move (the part that fills does so at the end of it), never a separate
   fade that starts at a fixed delay.
5. The label weight change in the bar was not seen in the recording; do not rely on it.

## 5. How this was measured (to repeat for another recording)

1. `ffprobe -show_entries frame=best_effort_timestamp_time` gives each frame's real time. The file is variable frame rate.
2. `ffmpeg -ss T -t D -vsync passthrough -vf crop=...` writes every frame of a window; tile them with a time label (Pillow).
3. Pill width: per frame, the horizontal extent of pixels that differ from the bar colour on the row through the icon centre.
4. Density: a known size (the 32 dp indicator) over its pixel height.
5. Say in the note which numbers are measured and which are read by eye.

## 6. Second recording, 5 Dec 2026: seven apps (measured from PTS, 120 Hz)

Which app to copy: Settings, Clock and Messages are on the newest style. Contacts mixes old and new (its tabs still fade through,
and its pages jump as content loads). Recorder is old (a flat settings list without blocks, plain fades). Calculator and Camera are
special cases. Where they disagree, copy Settings, then Clock.

| Element | What Google does |
|---|---|
| Tab change | Clock: the page is cut in one frame; the content may fill in about 30 ms later. Contacts (old): fade out about 120 ms, fade in about 200 ms. Copy Clock. |
| Haptic on a tab | Not visible in video; the owner feels none in Google's apps. Give none. |
| Open a deeper page (Settings) | Measured on seven opens: both pages move horizontally, with a 96 dp separation in the mixed frames. See [the two-layer measurements](pixel-measurements.md#2-settings-navigation). |
| Predictive Back (Settings) | At full hold the scale was .851 on either edge of this Pixel. The centre moved +25.32 dp from the left edge and -0.10 dp from the right. After release the previous page continues to settle for roughly 450 ms. [Phone measurements](pixel-measurements.md#2-settings-navigation) |
| Expand in place (Clock alarm) | The alarm card and its bottom editor show two distinct corner outlines as the editor rises. [Phone measurements](pixel-measurements.md#3-launch-press-and-controls) |
| Menu (overflow) | Grows from the anchor's corner down and toward the start, items fade in as it opens, about 150 ms. |
| Dialog | Scrim and dialog fade in with a small scale, about 120 ms. |
| Snackbar | Fades in about 70 ms; the FAB lifts above it on a spring in about 100 ms. |
| Press (Calculator key, rows) | Ripple from the touch point with the platform sparkle in about 60 ms; lighter while held; fades about 300 ms after release. The key keeps its shape. |
| Extended FAB (Messages) | Scroll down: "Start chat" drops its label to a round button; scroll up: the label returns. |

Layout read from stills (newest apps):

1. Every row is its own block: Settings row groups measure 20 dp outside, with 4 dp inner corners and 2 dp gaps. Independent Clock timer cards measure 28 dp. See google-spacing.md.
2. Section title: small primary text above the group.
3. Top bar: title about 22 sp regular (Clock tabs, Settings pages); back in a round tonal button. A root may put a search pill with the
   avatar there instead (Settings, Contacts, Messages). No 28 sp or larger titles.
4. Coloured round icons only on the Settings root; deeper pages use plain icons or none.
5. Switch with a check in its thumb; a split row (text and chevron, a short divider, then the switch) where the row also opens a page.
6. Buttons are tonal pills ("Edit", "Save"); a destructive one is an error-tonal pill.

The rule that follows: transitions that only swap content are short (80 to 200 ms); only a change of shape (the pill, a card growing)
takes about 300 ms.

## 7. Bar icons, second recording (Clock and Contacts, measured every frame)

Look at the icon at full size (crop about 100 px around it) and every frame: at 40 px a one pixel move per frame is invisible, which is
how the globe's turn was first missed.

1. The icon changes from outline to filled at once: complete within one or two frames. Letting go: outlined at once, no move.
2. Every Clock icon then makes one calm move, no wind up, no squash, no bounce:
   - Globe: turns about its upright axis. The rim stays; the meridians run from right to left, one merges into the rim at about 120 ms
     and another at about 205 ms while new ones come in from the right. Two meridian spacings, about 90 degrees, so the end looks like
     the start. Pace (meridian positions per frame): still to about 40 ms, gathering to 120 ms, fastest 120 to 220 ms, a long stop at
     about 420 ms. Material's standard curve (0.2, 0, 0, 1) after a 40 ms wait matches it.
   - Stopwatch: the hand sweeps clockwise about 450 ms and stops.
   - Hourglass: turns over (about 180 degrees in 170 to 200 ms, a small wobble to about 300 ms), the sand fills.
   - Bed: a small z rises over it from about 200 ms.
3. Contacts (older bar): person, Highlights and bookmark do not move after the fill (0 pixels change per frame).
4. The pill starts about 60 to 80 ms after the tap and grows as in section 2.

The family kit follows Clock (`MorphIcons`): fill at once, then about 450 ms on that pace. Alerts: the bell rings twice, the map turns
once about its upright axis like the globe, the bolt drops onto its point and back, the clock hand runs one turn, the history hands run
one turn back. Icons without a move of their own (home, search and others) only fill, for now.

## 8. The bottom bar, every frame (Clock, 5 Dec 2026, 120 Hz): the rule

Four tab changes in Clock (Alarms to World clock, to Timers, to Stopwatch, to Bedtime) were cut out of the recording at full
resolution and measured per frame: pill width on three rows (4 px from its top, its middle, 5 px from its bottom), pill colour
inside it, label and icon colour, label size. All four agree within one frame. Time 0 is the frame in which the ink changes.

Geometry (3 px per dp, measured on a still frame, from the bar's top edge):

| Part | Clock | Rule |
|---|---|---|
| Bar | 64 dp, then the gesture inset (88 dp to the screen bottom) | same |
| Pill | 56 x 32 dp, corners fully round, its top 6 dp from the bar's top | same |
| Icon | 24 dp, **Material Symbols Outlined** wght 400 (square line ends and corners), centred in the pill | Outlined, never Rounded |
| Label | Google Sans Flex, **11 sp**, weight about 450, optical size 11, tracking about 0.17 sp; cap height 26 px; baseline 52.3 dp from the bar's top | same (fitted on all five labels, widths within 4 px) |
| Label weight | the same in both states (box size identical before and after) | no weight change |
| Colours | chosen icon and label in one ink (the pill's on colour), the others in one grey | `onSecondaryContainer` / `onSurfaceVariant` |

Motion:

| t (ms) | What happens |
|---|---|
| 0 | Both tabs change ink in one frame: the new icon is filled and coloured, its label coloured; the old icon is outlined and grey. No haptic. |
| +17 to +26 | The old pill starts to fade. It keeps its width (56, then 55, 54, 52 dp) and is gone at +58: about 40 ms, narrowing a tenth. |
| +26 | The new pill shows: about the icon's width, faint and full height. A later high-contrast frame resolves the contour as the full pill scaled horizontally. See [the Pixel outline](pixel-measurements.md#1-clock-navigation). |
| +26 to +66 | It fades in to full colour while it grows sideways. |
| width | +66 32 dp, +75 36, +84 41, +93 44, +101 46, +109 47, +118 49, +127 50, +143 53, +159 54, +185 55.7, +193 56. No overshoot. |
| +100 | The icon's own move starts (stopwatch hand, hourglass turn); see section 7. |
| press | The platform ripple, with its sparkle, spreads in the full 56 x 32 pill shape (visible outside the still-growing pill), lifting the pill colour about 14 levels by +200 ms and fading slowly. No grey underlay before the choice. |

In the current 16 ms Robolectric film the first old fade and the first visible new pill measure +32 ms from selection ink. Clock's new pill measures +26 ms, so the computed error is +6 ms against an 8.33 ms phone frame. Icon fill changes with the ink. Optical gesture onset is checked separately against each available Clock trace. Linear interpolation at the twelve recorded widths gives 6/12 within 1 dp at matched first-visible age. At matched movement age (kit +32 ms, fitted Clock +30 ms) 12/12 are within 1 dp. CI prints both tables.

How to check a bar against this (do it for every bar change):

1. Render the bar at density 3 (`qualifiers = "w448dp-...-xxhdpi"`) with Clock's five labels and compare a still frame with the
   recording crop row by row: pill top and bottom, label cap top and baseline, every label's width. Within 1 to 4 px is the bar.
2. Consecutive captures with autoAdvance disabled add zero virtual time. The default advanceTimeBy rounds upward to whole 16 ms frames. Read the before image, advance by frame and capture again. [Measured calibration CSV in the Scaffold artifact](https://github.com/DKurocl/pixel-apk/actions/runs/47666664065).
