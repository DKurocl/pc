# Building a screen against a Pixel reference

Start with the screen the user actually needs. Choose a reference app, one interaction and an observable end state. For a settings page this might be the Settings switch thumb at rest and the content visible after Back. A Clock tab and a Settings subpage have different transitions.

## Choose a reference for the whole journey

| User intent | Reference and implementation | Evidence to preserve |
| --- | --- | --- |
| Find an item, inspect it and make a reversible change | Contacts for the entry and search hierarchy. Generate with `--starter directory`. Open the portable recipe with `python scripts/screen_recipe.py directory`. | Check the measured capsule below. Keep the exact query and first visible result when returning. A rename acts on an ID even when the label changes the filter. |
| Inspect or change a preference | Settings. Use the settings and choice recipes, a grouped row and one clear destination. | Capture both switch endpoints, group boundaries, and the previous page during a Back hold. Distinguish system navigation from a click on the toolbar. |
| Adjust an instrument, start or undo an action | Clock for controls, tabs and temporary feedback. Use the instrument or action recipe and wrap its screen in `InstrumentSurfaces { ... }` for the measured dark canvas. | Follow both incoming and outgoing ink. Keep the action accessible while the snackbar is up. Confirm an undo restores the original item. |

For an owner app, the family guide determines the shared defaults. A named Google screen can supply a more specific interaction such as the Contacts entry here. Record which decision follows an owner preference, a measured screen or a kit default. For a long collection choose lazy rows keyed by stable IDs. Keep primary content visible above the IME, restore the query and scroll position after a detail route, and distinguish no results from no saved items. Test an unavailable selection after the data changes. Remove a trailing avatar or action when the app has no account or action there.

For a specific visual target, write down the device, state, screen density, font scale, language, palette and what part of the screen the app owns. Inspect in reading order: window insets, heading and first baseline, leading icon, label wrapping, summary, row joins, action, final row and bottom inset. Compare the root and focused search areas separately. Check large text, TalkBack names, logical traversal and actionable target sizes. Verify IME visibility, IME dismissal before navigation, haptic feedback and presentation deadlines on a physical device when reporting those behaviours. A virtual-clock frame test measures the requested animation geometry.

### Reproduce the Contacts entry

The portable `references/contacts-search.json` holds the median of three original presentation times in the dark Contacts recording. Geometry is in dp and the fixture contains numbers only. At 3 px/dp the surface was 48 dp high with 16 dp gutters. The leading ink occupied 18 x 18 dp. Report the contour, both gutters, icon geometry and the leading word's offset separately. The fixture compares the resting entry. Device names, row styles, dialogs and the active keyboard have different evidence.

```sh
python scripts/new_app.py --root gear --name devices --package ua.olex.devices --title Devices --starter directory
# Run from the generated project:
./gradlew :apps:devices:assembleDebug :apps:devices:testDebugUnitTest
python .agents/skills/pixel-apk/scripts/search_geometry.py apps/devices/build/reports/ui-previews/browse-dark.png --density 3 --reference .agents/skills/pixel-apk/references/contacts-search.json
```

The geometry reader needs Pillow and NumPy. A missing contour or a missing glyph fails the comparison. For whole-screen checks with identical content, use the RGB comparator below. For a named region its JSON also reports signed left, top, width and height differences in dp.

## Choose the implementation

| Screen or action | Reuse | Compiled example to open |
| --- | --- | --- |
| Settings overview and subpage | `PageScaffold`, `FamilyGroup`, `FamilyRow`, `SwitchRow`, `ChoicePage`. Use the group-provided row position. | The Settings tab and unit selector in [CounterApp](../assets/template-monorepo/module/src/main/java/MainActivity.kt) |
| Tabs, primary action and feedback | `FamilyNavBar`, `FamilyFab` and `MessageBar`. Keep the selected tab when the user returns from a detail page. | The Count tab and history in [CounterApp](../assets/template-monorepo/module/src/main/java/MainActivity.kt) |
| Status page with a detail route | `HeroCard`, `StatTile`, `PageHost`. Write the status in words as well as giving it a semantic colour. | `StatusPageDemo` and `StatGridDemo` in [Design Lab](../examples/design-lab/src/main/kotlin/ua/olex/lab/TopicsRound2.kt) |
| Instrument or adjustable value | `DestinationTile`, `FamilyReading`, `FamilySlider`, `FamilyIconSwitch`. Expose units and the enabled state. | `InstrumentControlsDemo` in [Design Lab](../examples/design-lab/src/main/kotlin/ua/olex/lab/TopicsRound2.kt) |
| First load, refresh, unavailable data or retry | `LoadHost`, `LateText`, `FamilyButton`. Preserve cached content during refresh. | `LoadingExample` in [Design Lab](../examples/design-lab/src/main/kotlin/ua/olex/lab/TopicsLoading.kt) |
| Light, dark and 200% text | Render the activity's composable with the same saved state and theme roles. Test wrapping, click targets and the empty state. | [GalleryTest](../assets/template-monorepo/module/src/test/java/GalleryTest.kt) |

Run `python scripts/screen_recipe.py` for the available screen types. For example, `python scripts/screen_recipe.py instrument` prints the relevant guide section and the current Kotlin example with its source line. Both work offline in a newly generated app.

Use the [family guide](family-style.md) for dimensions and component choices. The [motion map](motion-map.md) connects each interaction to its implementation and evidence.

## Compare the rendered screen

Capture an opaque, lossless PNG of each settled surface. Use the same density, font, font scale, language, system bars, state and dynamic palette when comparing complete screens. For different content or screen sizes, compare a named region with the same dimensions at both origins. Include surrounding space to detect a component that moved. Comparing a translated crop tests its appearance only. Phone video compression and wallpaper differences can change RGB values even when geometry agrees.

Run from the skill directory. Pillow is the image dependency used by the gallery. The first command tests an entire screen. The second illustrates a 168 x 96 px region with an independent origin in each image. Substitute actual coordinates obtained from the captures.

```sh
python scripts/compare_screen.py reference.png app.png --json
python scripts/compare_screen.py reference.png app.png --region tab 40 220 64 300 168 96 --json
```

The generated gallery writes semantic bounds alongside its screenshots of Settings and History. Use the following from the generated app root with `<module>` replaced by its slug. This checks that switching content within the History tab preserves the location, extent and pixels of the bottom bar.

```sh
python .agents/skills/pixel-apk/scripts/compare_screen.py apps/<module>/build/reports/ui-previews/history-total-light.png apps/<module>/build/reports/ui-previews/history-entries-light.png --region-from bottom-bar --json
```

The sidecar is `<image-stem>.regions.json`. It contains `size_px` as width and height, `density` as pixels per dp, and a `regions` object with named [x, y, width, height] rectangles relative to the screenshot. Both sizes and densities must agree for a layout comparison. A changed rectangle fails the named check even when its pixels match at the new origin. Export additional stable nodes from the screen's gallery the same way.

By default every RGB channel must match. The JSON gives the number of changed pixels, their bounding rectangle in the candidate, the maximum channel difference and the mean absolute error per channel. Coordinates are pixels from the top left, with exclusive right and bottom bounds. Multiple `--region` arguments are checked separately. Exit 0 means every selected region meets the stated limits, 1 means a measured difference, and 2 means incompatible input. The tool emits numbers and keeps both images local.

For compressed or anti-aliased references, first measure repeat captures of the same state. Pass explicit `--channel-tolerance` and `--max-changed-percent` only when that control supports them. Record the limits, both sources, the region and the worst difference. Keep a changed-state or shifted control to verify that the comparison still detects the defect of interest. A blank region cannot establish that a switch, glyph or text was rendered.

## Compare the gesture

Clock ink, pill width, content motion and Shadow or scrim opacity are separate signals. For films use the [frame checks](flicker-check.md) and the [Pixel measurements](pixel-measurements.md). Read original timestamps, match the display configuration, and compare the two layers of a Back gesture separately. Keep the candidate's fitted values distinct from measurements of a target device. A passed screenshot comparison describes the chosen state and region. State coverage for dark mode, large text, committed gestures and cancelled gestures separately.

## Generated app film and storage proof

For a tabbed app, adapt GalleryTest.appTabFilm from the counter starter to the label of one real incoming tab. Run the app module's test and then scripts/app_bar.py on build/reports/app-tab-film. The capture records the app's cropped tab and virtual times. Report common label origin and first visible origin; retain missing widths when the capsule is transparent. The family test alone reads its pre-visibility spring. Distinguish an app-level result from an inherited component check. For a directory edit, PersistenceTest runs the actual MainActivity and verifies its normal storage again after recreation.
