# Pixel dark surface roles

Two settled, lossless RGB compositor frames per scene; isolated 1344 x 2992 Pixel 10 Pro XL display at 480 dpi; current dark wallpaper palette. Numeric samples only.

| Component | Google RGB | Kit before | Kit after | Largest channel error after | Dynamic role |
| --- | --- | --- | --- | ---: | --- |
| Settings page | #181920 | #121318 | #181920 | 0 | surfaceContainer |
| Settings grouped row | #2a2c34 | #23252e | #2a2c34 | 0 | surfaceBright |
| Settings Back disc | #23252e | #1d1f26 | #23252e | 0 | surfaceContainerHighest |
| Settings Back ink | #a9aab5 | #e4e5f0 | #a9aab5 | 0 | onSurfaceVariant |
| Settings row title | #e4e5f0 | #e4e5f0 | #e4e5f0 | 0 | onSurface |
| Settings checked track | #b9c5ee | #b9c5ee | #b9c5ee | 0 | primary |
| Settings checked thumb | #333f61 | #333f61 | #333f61 | 0 | onPrimary |
| Clock canvas | #0d0e12 | #121318 | #0d0e12 | 0 | surface |
| Clock navigation | #181920 | #181920 | #181920 | 0 | surfaceContainer |
| Clock selected indicator | #353b4d | #353b4d | #353b4d | 0 | secondaryContainer |
| Clock unselected ink | #a9aab5 | #a9aab5 | #a9aab5 | 0 | onSurfaceVariant |
| Clock selected ink | #b9bed5 | #b9bed5 | #b9bed5 | 0 | onSecondaryContainer |
| Clock title | #e4e5f0 | #e4e5f0 | #e4e5f0 | 0 | onSurface |
| Clock inactive alarm card | #15171d | not sampled | #15161c | 1 | midpoint of surfaceContainerLow and surfaceContainer |
| Calculator canvas | #0d0e12 | #121318 | #0d0e12 | 0 | surface |
| Calculator menu surface | #23252e | #1d1f26 | #23252e | 0 | surfaceContainerHighest |
| Calculator menu label | #e4e5f0 | #e4e5f0 | #e4e5f0 | 0 | onSurface |

The original RGB samples were decoded in memory from Android screencap for the explicit virtual SurfaceFlinger display ID. No personal screenshot, UI tree or encoded reference movie is part of this fixture. The adjacent rectangles contain many pixels of each named flat colour. The JSON lists the region and number of matching pixels. The current wallpaper differs from the older recordings.

Use InstrumentSurfaces around Clock and Calculator style screens. Settings uses the default. Nav ink and the Clock indicator already used the measured roles. The inactive alarm card midpoint is inferred from the two nearest dynamic roles and verified independently in a rendered card. The snackbar now takes the measured dark menu tone. Its correspondence to Clock is inferred from the older movie. The standalone editor, all enabled states and every light-theme role have not been compared in lossless sources.

In CI, SurfacePaletteTest renders the core surfaces against the sampled dark colors and changes the active palette while both screen styles are visible. The second palette is synthetic and verifies that a generated app follows a theme change. Absolute phone comparisons above are from one real wallpaper.

The original dark RGB table is from lossless screencap. lossless-parts.json supplies the new PNG flat-fill samples, coordinates and shot number per part. Dark Settings root and light Clock have no new matching still.

## Physical light palette

Measured from shots 03 through 06. lossless-light.json lists twenty named roles, coordinates, RGB and counts of matching pixels. Use the active system palette on the device. The light surface test now injects the captured wallpaper roles. The off outline shares the thumb ink; the cross shares its track colour. The on check shares the track. Search white and dialog field are different surface roles.
