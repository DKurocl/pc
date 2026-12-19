"""Builds one contact sheet from every design gallery render of the apps: the picture a person looks at before a release.

    python3 scripts/gallery_sheet.py <repo root or renders folder> <output.png>

Reads apps/*/build/reports/ui-previews/*.png under a repo root (monorepo layout), or, when the given
folder has no such renders, the *.png files directly inside it (single-app layout, for example
app/build/reports/<app>-gallery). Written by GalleryTest; orders them by name and lays them out in
rows with their names. Needs Pillow. Exit code 1 if there is nothing to show, so a CI
step fails when an app has no renders (a screen that is not rendered is not reviewed).
"""
import sys
from pathlib import Path

from PIL import Image, ImageDraw


def main(root: Path, out: Path) -> int:
    files = sorted(root.glob("apps/*/build/reports/ui-previews/*.png"))
    flat = False
    if not files:
        files = sorted(f for f in root.glob("*.png") if f.resolve() != out.resolve())
        flat = True
    if not files:
        print("No design gallery renders found", file=sys.stderr)
        return 1
    cell_w, per_row = 300, 6
    tiles = []
    for f in files:
        im = Image.open(f).convert("RGB")
        im = im.resize((cell_w, int(im.height * cell_w / im.width)))
        label = f.stem if flat else f.parent.parent.parent.parent.name + "/" + f.stem
        tiles.append((label, im))
    rows = [tiles[i:i + per_row] for i in range(0, len(tiles), per_row)]
    height = sum(max(t[1].height for t in r) + 24 for r in rows)
    sheet = Image.new("RGB", (per_row * (cell_w + 10), height), "white")
    draw = ImageDraw.Draw(sheet)
    y = 0
    for r in rows:
        for i, (name, im) in enumerate(r):
            draw.text((i * (cell_w + 10) + 4, y + 4), name, fill="black")
            sheet.paste(im, (i * (cell_w + 10), y + 20))
        y += max(t[1].height for t in r) + 24
    sheet.save(out)
    print(f"{len(tiles)} screens -> {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main(Path(sys.argv[1]), Path(sys.argv[2])))
