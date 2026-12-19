# Google parity: what separated "MD3" from "a Pixel app"

Learned on Alerts (v1 of 1 Dec 2026 against v65 of 4 Dec 2026). The owner's test is not "is it Material 3" but "could Google have shipped it". Source: before and after screenshots of `now` and `classes`, the owner's two outside reviews, and the commits 75d2d35 to 64b22c6.

## Before and after (what changed the impression most)

| Area | First version | Now |
|---|---|---|
| Cards | One flat colour per state (solid red, plum), big rounded blocks with no inner structure | Hero card in a container tone with a shape badge, one bold line, grouped rows below with 4 dp inner corners |
| Rows | Icon at the left of every row, including rows that only inform | Icon only where a row opens another page; info rows are plain text |
| Lists | Time inside the summary text line | Time as its own left column, title, then summary |
| Tabs | Dark filled pill and grey-blue palette | Dynamic-colour container pill, one more calm tone per surface |
| Top bar | Refresh and settings as two heavy filled buttons | One quiet tonal action; refresh happens by pulling and on resume |
| Settings | One long page of switches and radios | List of sections with coloured discs, one page each, shared-axis slide both ways |
| Choices | Dialog | A page; picking marks only, Back closes |
| Back | Closes the app from subpages | Predictive Back: page below visible, the generated kit reaches a full-hold scale of .85. See [the device reference](pixel-measurements.md#2-settings-navigation) |
| Widget | One size, grey when unknown | Two sizes, state icon, colours never grey, generated picker preview |
| Feedback | Toast | Snackbar above the bottom bar |

## Rules that came out of it (apply to every owner app)

1. **State colour is a container tone, never a saturated slab.** Red only for an alert, in a container tone in light and a deep red in dark. Amber for partial. Unknown is never grey, use the accent pair.
2. **No transparency on text.** Use `onSurface`, `onSurfaceVariant` or `outline`. Disabled rows change tone, not alpha, and still say why.
3. **An icon means "opens a page".** Info rows have none. Heroes are 28 dp, inner row corners 4 dp, outer 20 dp. No press shape on rows.
4. **Every page is reached through one stack.** Subpages of a tab and overlays share the same Back and the same transition. A second private `route` inside a tab silently disables Back (this broke Power in 3ff5c2b). If a tab host handles Back for its own pages, tell the kit (`LocalBackHost` false).
5. **Predictive Back needs the page below.** Keep it alive with a saveable state holder per key, or scroll and open sections are lost on return. Cancel must animate drag and lift together, never snap one. Do not reset a "skip slide" flag with a delay.
6. **Back goes inside before it goes out.** Close a map list or a chosen area first, then the page, then the app.
7. **Selection pages never close themselves.** Picking marks the row; Back closes.
8. **Touch targets are 48 dp**, including week arrows and wrapped chips, with vertical spacing between wrapped rows.
9. **TalkBack can press every tab.** Tab items need a semantic `onClick`, not only a gesture detector.
10. **Polling lives in `repeatOnLifecycle(STARTED)`.** A `LaunchedEffect(Unit)` loop keeps running with the app in the background. Throttle resume refreshes of scraped sources (minutes, not seconds); a receiver wraps its work in try/catch.
11. **Widgets:** resizable down to one row (`minResizeWidth/Height`), root id `@android:id/background`, a sized RemoteViews map, a generated preview (`setWidgetPreview`, API 35+) published once per versionCode, glyph drawables taken from Material Symbols Outlined (not the 2018 Material Icons), a dark-mode colour set that does not glow pastel.
12. **Tiles and shortcuts:** one icon per state, active only for what is really on; Rounded glyphs.
13. **Language:** one language in one list. Do not mix Cyrillic names and transliteration in the same screen.
14. **A kit exception is written down** (map bottom sheet, overflow dropdown) in `docs/FAMILY-STYLE.md`, not left implicit.

## Colour: what is dynamic and what is fixed (Battery, Alerts)

- Dynamic (the wallpaper's palette): heroes without a state, tabs, bars, rows, tiles, buttons.
- Fixed, because it means something: **green** good, calm or charging; **amber** saving or partial; **red** danger, hot, nearly empty.
  Light and dark tones are separate (dark is a deep container with a bright ink). A wallpaper can hand the palette any hue, red included,
  so "all is well" must never come from the dynamic palette.
- Android's own mapping for a battery: green charging, amber Battery Saver, red at 15 % or less or too hot, otherwise neutral.
- A state is also said in words and an icon. Widgets carry the same pairs as fixed resources (light and night files).
- The kit has them as `Status.good() / warn() / bad()` (`Tones.kt`), each with paper, ink, accent, onAccent.

## How to check (and what not to claim)

- Render every screen and a film of the Predictive Back and the tab switch (Robolectric), look at the contact sheet, compare with the previous release's sheet side by side. This is how the list above was found.
- A review from another model is a source of claims, not of facts: verify each against the code first. Several claims were true (Dialog in the choice page), some were wrong; a grep that missed one is not proof it is absent.
- Renders are not a phone. Report separately: motion, splash, haptics, Predictive Back feel and the widget in a real launcher are unverified until the owner or an emulator shows them.
- Lint failures stop the release silently (the widget layout stopped CI for two commits). Run lint on resource changes before pushing a design commit.

## Not adopted, with the reason

Glance for widgets (RemoteViews gives the same result and is already sized), Navigation 3 (the saveable holder gives the same Back behaviour with less risk). Revisit only if a screen needs real multi-pane navigation.
