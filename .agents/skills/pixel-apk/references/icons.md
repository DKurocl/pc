# Launcher and in-app icons

Use one original, rounded silhouette per product. All launchers use the same white background, axial blue gradient and lilac highlight. The foreground and the monochrome alpha come from the same path with transparent cut-outs. Never draw text, a shadow, a gloss layer or a baked-in mask. Wallpaper tints come from the launcher.

## Generate and verify

- The source is `assets/icons/marks.json`. Only the silhouette varies. Keep old PNGs as references only. Use a unique existing key or add a reviewed absolute Android path to the canonical catalogue. No per-app palette or tracing of other products.
- `new_app.py` selects the slug or an explicit `--mark NAME`. Existing apps register `"mark": "NAME"` in apps.json and run `python3 scripts/family_icons.py NAME <module>/src/main/res` from this skill. Review and retire obsolete density overrides. Both application icons point to `@mipmap/ic_launcher`.
- On a 108 dp canvas target a 50 dp longest side, within 48 to 51 dp. Keep the full shape within a 31 dp radius of centre and its bounding box centre within 1.5 dp on either axis. Use `python3 scripts/preview_icons.py sheet.png` with CairoSVG and Pillow. Inspect light and dark themed masks and the full-colour version at launcher size.
- Run `python3 scripts/check_design.py <repo> --release` and `python3 scripts/check_family.py <repo>`. Missing marks, duplicate assignments, alternate launcher resources and hand-edited output block release.
- Inside Compose use the shared Symbol, Glyph and EntryIcon. Use the kit's selected-state animation, size and colour. Add missing Material Symbols to the kit once. System notification masks, widget assets and illustrations have their own Android contracts.

## Existing reference measurements

Android asks for a logo of at least 48 x 48 dp and at most 66 x 66 dp on the 108 dp canvas [docs:
developer.android.com, Adaptive icons]. Google's own icons, measured on their Play Store artwork
(512 px, the visible 72 dp) on 2026-12-13: the longer side of the shape is 62 to 76% of the visible
square, median 69% (50 dp):

| Icon | Longer side | Icon | Longer side |
|---|---|---|---|
| Clock | 75% | Contacts | 62% |
| Calculator | 72% | Messages | 66% |
| Files | 69% | Calendar | 70% |
| Recorder | 76% | Weather | 68% |
| Phone | 62% | Photos | 68% |
| Meet | 75% | YouTube Music | 69% |
| Camera | 68% | Digital Wellbeing | 75% |
