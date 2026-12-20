# One family: how every owner app looks and moves

Source of truth for Music, Earbuds, VPN, TV, Books, Torrents, Battery, Files, Tools, Alerts, PC and
every later app. It comes from the owner's own verdicts (Design Lab, 2026-11-30) and from what
Android 17's Settings and Google's apps actually do. Where Android has no such thing, the app does
not invent one. Each situation below has exactly one answer; "it depends" is written out as a scenario.

Code for all of it is in the `:family` module (skill `pixel-apk`, `assets/family-kit`). Use the
module; never write a second version of a row, a switch, a bar or an icon.

## 1. Foundations

- **Type**: Google Sans Flex, standard cut (ROND 0), the same in every app (`familyTypography`).
  Body 16 / 14 / 12 (Material scale). Page titles 22 sp **Regular** (as Clock names its tabs and Settings its pages), never large collapsing titles.
- **Colour**: only the wallpaper's Material You roles. Never recolour from album art or a brand colour.
- **Surfaces** (`Surfaces`): dark: page `surfaceContainerLow`, rows and cards `surfaceContainerHighest`,
  controls on rows `surfaceContainerHigh`. Light: page `surfaceContainer`, rows `surfaceBright`,
  controls `surfaceContainerHighest`. Layers are told apart by tone only: no shadows, except a floating
  bar or card (3 to 4 dp).
- **Shape and space**: page gutter 16 dp; rows in a group 2 dp apart; Settings row group outer corners 20 dp, inner
  corners 4 dp; standalone cards 28 dp; row minimum height 72 dp; covers 16 dp radius.
- **Icons**: Material Symbols Outlined (the cut Google's own apps use: square line ends and corners), wght 400, FILL 0 at rest and FILL 1 when chosen or on.
- **No idle animation.** Everything moves because the user did something; nothing loops. In Battery
  Saver decoration snaps (`LocalPowerSave`).

## 2. Every page: one top bar

`FamilyTopBar` / `PageScaffold`. Keep the title on the left and show Back on child pages.
Use `HeaderAction` for Back, actions and overflow. Each symbol is 24 dp on a 40 dp tonal disc.
Adjacent 48 dp touch targets give the discs an 8 dp gap. Press feedback stays inside the disc.
Use the same height, type and tones on each page and keep the bar still during scroll.
PageHost handles predictive Back. Set `android:enableOnBackInvokedCallback="true"` on the application so Android 13 to 15 deliver gesture progress and cancellation.
Not used: large titles under the bar, centred titles, bare back arrows, different title sizes.

### Inline details

Use `val disclosure = rememberDisclosure(open)` with `disclosure.Chevron()` and
`disclosure.Content { ... }`. Let the content stay composed during closing. Expose the state on
the toggle. If the viewport has to move, follow `disclosure.progress` until the user scrolls.
Do not start an independent scroll animation. Verify a second tap midway and reduced motion.

## 3. Settings: the hierarchy decides the icon

| Where the row is | Icon | Component |
|---|---|---|
| Top level of an app's settings or a home of sections (Display, Battery, Storage, Network) | Filled symbol in a **coloured disc** of a fixed Settings hue, 40 dp | `FamilyRow(leading = AccentDisc(..))` |
| An entry that opens a deeper page (inside Network: Internet, Hotspot) | A bare **light-grey icon**, no container, no colour | `FamilyRow(leading = EntryIcon(..))` |
| A setting itself (a switch, a choice) | **No icon** | `FamilyRow` |

- A row is a title and at most **one grey summary line**. A value is never shown on the right side.
  To change it the user opens a page. No chevrons.
- A press is the system ripple and nothing else; rows never change shape.
- Groups: `FamilyGroup` with a primary-colour small title (`GroupTitle`), rows 2 dp apart.

## 4. Choosing: the scenario picks the control

| Situation | Control |
|---|---|
| On or off | `SwitchRow` (Pixel switch: check when on, cross when off, always on the row's vertical centre) |
| The one on/off a whole page depends on | `MainSwitchBar` at the top of that page |
| One of a few options in settings | A row whose summary is the current option; tapping opens **its own page of radio rows** (`ChoicePage`). Picking only marks it; the page closes with Back, never by itself |
| A list of options in a dialog in the middle of the screen | Avoid; the owner dislikes it. Only for a rare confirmation with 2 choices |
| A mode of the content being viewed (Today, Week, Month; 2 to 4 short labels) | Connected button group (`ConnectedChoice`, M3 Expressive); the options not chosen sit on the control tone so the group shows on the light page |
| A filter of a feed or a mood (any number, may scroll) | `FamilyChip`: a pill that squares when chosen; symbols play their gesture (`MotionSymbol` / `MorphSymbol`) |
| A number | A slider on its own page, with the number rolling above it (`RollingNumber`) |
| Search | A filled pill search field, with a mic when voice is supported |

## 5. Navigation

- **Bottom bar** (`FamilyNavBar`), 3 to 5 destinations, full width or floating (`floating = true`) by
  the app's choice, the same in every screen of the app. Its timing target is Clock's bar, measured every frame (the skill's
  `google-motion.md` section 8 has the numbers): 64 dp plus the inset; a 56 x 32 dp pill 6 dp from the top; 24 dp
  **Material Symbols Outlined** icons (never Rounded); an 11 sp Google Sans Flex label, no weight change. On a tap both
  tabs change ink in one frame and nothing vibrates; the old pill fades in about 40 ms keeping its width; the new one
  shows at the icon's width at +26 ms, fades in and grows sideways to 56 dp by about 190 ms; the platform ripple with its
  sparkle fills the pill's shape; no grey underlay; pills never slide; interruptible.
  The harness draws every 16 ms. For the observed start and shape differences, see google-motion.md section 8.
- **Tab icons** (`MorphSymbol`): the fill changes at once (one frame) both ways. Only an icon whose object acts then makes
  one calm move of its own, as Clock's do (a hand sweeps, a bell rings); nothing moves on letting go. Never one shared
  scale animation and never a cross-fade. Before a release, look at every frame of a new move at full size.
- **Transitions.** Use a cut for tab content. The selected icon, ink and indicator supply the motion.
  Use the shared `PageHost` for a page hierarchy. Regular page changes follow the Android Activity XML: both pages move together, 96 dp apart, with a fade on the top page. Predictive Back follows the measured Settings commit.
  On the reference Pixel, Settings moves both Activity surfaces on open. A full Back hold scales the closing page
  to about .85 and a committed gesture settles over about 450 ms. The generator includes the two physical gesture replays in the family tests. See the portable skill's `references/pixel-measurements.md` for the two layers and both edges.

## 6. Buttons and the main action

- Buttons are `FamilyButton` (`ButtonKind` PRIMARY, TONAL, OUTLINED, TEXT): the Expressive ones, round, squaring a little while pressed,
  with the family tick. Primary filled, secondary tonal, third outlined, low text. A button with a symbol is 52 dp tall.
  Never `Button(...)` written in a screen: the shape, the press and the haptic come from the one part.
- **FAB** (`FamilyFab`): only on a page with one clear main action. Extended, icon and a short word, bottom
  right above the bar or the mini player. It collapses to the icon while the page scrolls down and
  expands when it scrolls up. Never over content or other controls. No main action: no FAB. Never a
  Large FAB.

## 7. Lists, shelves, players

- Cover radius 16 dp. A song row: 52 dp cover, title (titleSmall), artist (bodySmall, grey), more button.
- A shelf shows about **2.4 cards** (the next one peeks): card width = (width - 16 - 12) / 2.4, 12 dp apart.
- A section header: title with a chevron; tapping it opens the full list.
- A card or tile under the finger dips in fast and returns with one soft, small overshoot (`cardPress`).
- Mini player: a floating card with the cover on the left. Seek bar: wavy while playing, flat when paused.
  Transport: a big tonal play, other buttons plain.

## 8. Progress and loading

| Situation | What the screen shows |
| --- | --- |
| First request | Start in `Load.Loading`. `LoadHost` draws static skeleton blocks from the first frame in a bounded slot matching the final rows. |
| Cached or already resolved | Start in `Load.Ready(value)` and draw the value immediately. |
| Refresh | Keep the old value with `Load.Ready(value, refreshing = true)`. After showAfter (150 ms, choice) the indicator overlays the content. Once visible, indicators and initial skeletons stay at least minShow (200 ms, choice). |
| Explicit empty result | Send `Load.Empty` and show `EmptyState` with a relevant action when available. |
| Failed request | Send `Load.Failed(message, retry)`. Cached content stays with a message. Without content the failed state offers Retry. |
| Secondary field | Use `LateText` inside the resolved content. Pending reserves one line, Known fills it, explicit Unavailable shows its label. |
| Busy button | Pass `busy` on every render, including false at rest. The same icon slot holds the delayed small indicator and the result icon. |
| Playback or file progress | Wavy linear for playback (flat when paused). Flat linear with round ends for a file or download, also in its notification. |

In a screen, expose a flow of `Load<T>` from the owner of the request, starting from cache when available.
Collect it once and give `LoadHost` the screen's `Messages`, a bounded modifier, and skeleton, empty and content slots.
Keep late fields inside content and key the host by entity when the same screen can switch to another one.

## 9. Dialogs, sheets, empty states

- **No bottom sheets.** Use a full-screen page (it has the top bar and Back). Dialogs only for a short
  confirmation or one input: corner 28 dp.
- An empty page: a cookie shape with a symbol, a title, one line, one action.

## 10. Motion

Every motion value has a source label and a row in `references/motion-map.md`. Reuse the part in that row.

- Open and return through `PageHost`, using the shared-axis travel and fades in section 5. A press on an icon: it presses in,
  the fill and weight change (`Symbol`). Add or remove in a list: a stiff spring (differences were not
  noticed). Numbers roll digit by digit, tight (`RollingNumber`, spacing -2 %).
- The start: the launcher icon plays its gesture, then the icon settles and the whole splash fades on the
  RenderThread while the page fades up (`SplashHandoff`). Nothing flies across the screen.
- Haptics: the family vocabulary (`Haptics`): tick for a choice, toggle on/off, confirm, like, play, pause.

## 11. Never

Material default switches; large or centred titles; value text on the right of a row; chevrons in
settings; inline radio groups or dropdowns for settings; bottom sheets; coloured discs below the top
level; one shared animation for all tab icons; shapes that change under a pressed row; shadows for
layers; any animation that loops while nothing happens.

Never show an empty state before the first result, a skeleton for an already available value, or Unavailable for a field still pending.

## 12. Still open (owner to decide)

Settings search placement; snackbars versus rows' own notes; widgets and Quick Settings tiles in the kit;
container transform for cards (Clock grows an alarm card in place in about 300 ms).

## 13. How a new screen is checked

1. It is built from `:family` parts only.
2. A design gallery render of it (light, dark, 200 % font) is looked at and attached to the report.
3. Anything the kit does not have is added to the kit and the Lab first, then used.
4. Its transitions pass the flicker scan. Run the film and video commands in `references/flicker-check.md` and report any remaining findings.
5. Its motion values come from the kit. `check_motion.py` reports no findings and `check_motion_map.py` validates `references/motion-map.md`.

## Status and detail pages

Use `HeroCard` for the current state and `StatTile` for a labelled reading. Use `Status.good()`,
`Status.warn()` and `Status.bad()` for semantic status colours, with a visible description and the matching ink.
Use `PageHost` for a hierarchy with predictive Back and saved state. Route keys must have stable, unique string forms. A `PageScaffold` page keeps the place the user scrolled to
(`rememberKeptScroll`): when its content is short for a moment, as while data reloads, it goes back there once the content is tall
enough again, instead of staying at the top. A page that scrolls by itself uses `rememberKeptScroll` for its own scroll too.
Use `StatGrid` for several labelled readings on one page: `StatTile`s two to a row, 2 dp apart, 28 dp corners outside the grid and 4 dp between tiles,
a lone last tile spanning the width. Never build a row of tiles by hand.

## Instruments and launcher grids

Use `DestinationTile` for a tool or section in a grid, `FamilyReading` for a primary live value and
its caption, `FamilySlider` for a named setting with a spoken value, and `FamilyIconSwitch` for a
large primary on/off action. Readings reflow when rolling digits would exceed the available width.

For a number the user changes live from a group (a remote's volume) use `SliderRow`: the title and rolling value on one
line, the slider under it, in the row's own shape. A number set once and left still gets its own page. For media
transport use `MediaTransport`: Previous and Next plain, Play or Pause a big tonal button, each with the family haptic.
For a remote touchpad use `TouchpadSurface`: a card that reports each finger raw (`Touch`), the hint in its middle
while nothing touches it; the app turns touches into moves, clicks and scrolls. For typed text use `FamilyTextField`, the
filled field that hands back the whole value with its cursor.

FamilyReading uses a HeroCard. Pass good with a spoken status such as Level. ConnectedChoice stacks labels when equal-width segments would split them. PageScaffold reserves space for a stateful FAB at every font size so it cannot cover another control. The stacked choice uses the same radio rows as ChoicePage.

For PageHost, exercise Back before the forward transition finishes, cancel the gesture and then commit Back. The parent must have one active saved-state provider throughout.

## Searchable directories

Use the directory starter for a collection searched by name or type. The root entry follows the measured Contacts capsule at rest: 16 dp side gutters, 48 dp minimum height, 24 dp leading symbol. Use a stable item ID for navigation. Keep browse and results scroll positions separately. Open the keyboard on explicit search, preserve the query on return from details, and route a missing or deleted item back to the collection. For a changed name, Save and Undo update the same ID. See references/screen-reference.md in the portable skill for the scope of the physical reference.

Use FamilyIconFab for a single fixed icon action on a Clock-style tool. The measured footprint is 80 dp square and the corner is 24 dp. FamilyFab remains the action with a label that collapses during scroll.

Settings rows use a 16 sp medium title on a 20 sp line without extra tracking, followed by a 14 sp body summary on a 20 sp line. The first two ink baselines follow the measured Display row. Keep the 72 dp minimum and allow wrapped text to grow.

Use FamilyChoiceDialog for a short Settings-style radio list. Use FamilyDialog for text entry and ordinary decisions. The 18 sp choice title and 27 dp minimum screen insets come from the Pixel choice-dialog capture. Text entry retains the standard Material headline with accessible system scaling.

On a dark Settings screen use the default Surfaces: surfaceContainer for the canvas, surfaceBright for grouped rows and surfaceContainerHighest for header controls. In a Clock or Calculator style tool wrap its PageHost in InstrumentSurfaces so the canvas takes surface and inactive instrument cards use the tone between surfaceContainerLow and surfaceContainer. Use the live wallpaper roles. A capture of another wallpaper cannot supply reusable RGB literals. See references/pixel-surfaces.md.

## Authoring motion for an app action

Pick one detail that carries the meaning and give each action one gesture. In the torch, the thumb closes the circuit and rays appear. In Set zero, the punch seats against a fixed ruler. Keep the hit target and spoken label on the parent control.

Use `StateSymbol` for a persistent condition or `ActionSymbol` for a confirmed event. Take the duration and curve from the family motion tokens. A second tap reverses from the current pose. With Remove animations, draw the settled result immediately. Save the underlying value across recreation and start restored artwork at rest.

Run `python scripts/screen_recipe.py motion` for the compiled example. Film the real control at its final size, interrupt it with a second tap, then test Remove animations and recreation. Label original gesture timing as an authored choice.

## Editing an item

Open FamilyItemEditor for edits that end in Delete or Save. Use inline expand for read-only details. For an alarm, keep the selected days and draft time in the caller, use 48 dp editor rows, and open FamilyTimePickerDialog for the dial.

Use FamilySwipeDelete on a keyed item and provide an undo message. Shot 14 measures a 55 px clear gap above the FAB (computed 18.33 dp at density 3). Pass the appropriate bottom inset to MessageHost when overlaying a FAB.

## Live system theme

Use FamilyTheme() with the system default. Add an app preference only when its SPEC requests it, with System as its initial value.
The scaffold activity handles uiMode so Compose recomputes the palette in place. Keep page, scroll, drafts and open surfaces outside theme-dependent keys.

## Destination changes

Selecting a bottom destination swaps its root content immediately. Independently animate its navigation glyph and pill, and present a delayed list through the normal loading state.
Use PageHost for a deeper page and for predictive Back. Follow the app counts and exceptions in references/google-median.md. For the Clock-style alarm recipe, FamilySwipeDelete(bothDirections = true) supports either edge.

## Shared launcher and on-device UI

Register a unique mark in apps.json. Use the family_icons.py vector generator for adaptive and themed layers, and Symbol with Glyph inside the app. Follow references/icons.md in the portable skill.
For an optional brief use FamilyBrief, rememberBriefTopic, NanoSettingsRow and NanoSettingsPage. Use FamilyAskPage for questions and FamilySearchField for search. Follow references/nano.md. All copy and data come from the app. The kit owns the reveal, expansion, controls and optional ML Kit client.
Run check_family.py and check_design.py with the release flag on the design check. Change the shared implementation in pixel-apk first and sync each consumer. Keep the same behaviour across Codex and Claude.
