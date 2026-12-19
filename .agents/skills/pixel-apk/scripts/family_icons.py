"""Deterministic Android launcher drawables. Only path geometry varies per product."""
import argparse
import json
from pathlib import Path
import re

MARKS = json.loads((Path(__file__).resolve().parents[1] / "assets/icons/marks.json").read_text())
COMMON = '''<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
'''
LINEAR = '''<gradient android:type="linear" android:startX="37" android:startY="79"
                android:endX="64" android:endY="29" android:startColor="#215EFA"
                android:centerColor="#508FFF" android:endColor="#86C9FF" />'''
LIGHT = '''<gradient android:type="radial" android:centerX="33" android:centerY="31"
                android:gradientRadius="37" android:startColor="#C1A3FF" android:endColor="#00AD98FF" />'''


def vector(path, themed):
    if not re.fullmatch(r"[MLHVQCAZ0-9., -]+", path):
        raise ValueError("Expected an absolute Android path")
    shape = f'<path android:fillType="evenOdd" android:pathData="{path}"'
    body = shape + ' android:fillColor="#FF000000" />' if themed else '\n    '.join(
        f'''{shape}>
        <aapt:attr name="android:fillColor">
            {gradient}
        </aapt:attr>
    </path>''' for gradient in (LINEAR, LIGHT))
    return f'''<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
    {body}
</vector>
'''


def resources(mark):
    return {"mipmap-anydpi/ic_launcher.xml": COMMON,
            "drawable/ic_launcher_foreground.xml": vector(MARKS[mark], False),
            "drawable/ic_launcher_monochrome.xml": vector(MARKS[mark], True)}


def write(res, mark):
    strings = res / "values/strings.xml"
    text, count = re.subn(r'(<color name="ic_launcher_background">)[^<]*(</color>)',
                          r"\1#FFFFFFFF\2", strings.read_text(encoding="utf8"))
    if count != 1:
        raise ValueError("Expected an ic_launcher_background colour in values/strings.xml")
    for name, contents in resources(mark).items():
        dest = res / name
        dest.parent.mkdir(exist_ok=True, parents=True)
        dest.write_text(contents, encoding="utf8")
    strings.write_text(text, encoding="utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mark", choices=sorted(MARKS))
    parser.add_argument("res", type=Path)
    args = parser.parse_args()
    write(args.res, args.mark)
