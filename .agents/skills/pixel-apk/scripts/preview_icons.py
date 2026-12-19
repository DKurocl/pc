"""Render the launcher catalogue and check Android's safe region. Requires CairoSVG and Pillow."""
import argparse
from io import BytesIO
from math import hypot
from pathlib import Path
from xml.etree import ElementTree
from xml.sax.saxutils import escape

import cairosvg
from PIL import Image
from family_icons import MARKS, vector

ANDROID = "{http://schemas.android.com/apk/res/android}"


def paint(path):
    xml = ElementTree.fromstring(vector(path, False))
    defs = []
    for i, gradient in enumerate(xml.iter("gradient")):
        attrs = {k.removeprefix(ANDROID): v for k, v in gradient.attrib.items()}
        if attrs["type"] == "linear":
            kind = "linearGradient"
            params = dict(x1=attrs["startX"], y1=attrs["startY"], x2=attrs["endX"], y2=attrs["endY"])
        else:
            kind = "radialGradient"
            params = dict(cx=attrs["centerX"], cy=attrs["centerY"], r=attrs["gradientRadius"])
        coords = " ".join(f'{k}="{v}"' for k, v in params.items())
        defs.append(f'<{kind} id="g{i}" gradientUnits="userSpaceOnUse" {coords}>')
        for offset, key in [(0, "startColor"), (.5, "centerColor"), (1, "endColor")]:
            if key in attrs:
                color = attrs[key]
                opacity = int(color[1:3], 16) / 255 if len(color) == 9 else 1
                defs.append(f'<stop offset="{offset}" stop-color="#{color[-6:]}" stop-opacity="{opacity}"/>')
        defs.append(f'</{kind}>')
    return "".join(defs)


def measure(path):
    svg = f'<svg xmlns="http://www.w3.org/2000/svg" width="432" height="432" viewBox="0 0 108 108"><path fill-rule="evenodd" d="{path}"/></svg>'
    alpha = Image.open(BytesIO(cairosvg.svg2png(bytestring=svg.encode()))).getchannel("A").point(lambda v: 255 if v >= 128 else 0)
    l, t, r, b = alpha.getbbox()
    reach = max(hypot(x + .5 - 216, y + .5 - 216) for y in range(t, b) for x in range(l, r) if alpha.getpixel((x, y)))
    return max(r - l, b - t) / 4, round(reach / 4, 2), max(abs(l + r - 432), abs(t + b - 432)) / 8


def sheet(dest):
    height = 94 + ((len(MARKS) + 3) // 4) * 155
    body = [f'<svg xmlns="http://www.w3.org/2000/svg" width="1184" height="{height}" font-family="DejaVu Sans">',
            f'<rect width="100%" height="100%" fill="#EEF1F8"/><defs>{paint(MARKS["alerts"])}</defs>',
            '<text x="40" y="52" font-size="26" font-weight="bold" fill="#202534">Pixel APK</text>',
            '<text x="1140" y="51" text-anchor="end" font-size="17" fill="#444C65">Launcher  /  Themed icons</text>']
    errors = []
    for i, (name, path) in enumerate(MARKS.items()):
        span, reach, offset = measure(path)
        print(f"{name:<12} {span:5.2f} dp  radius {reach:5.2f}  offset {offset:.2f}")
        if not (48 <= span <= 51 and reach <= 31 and offset <= 1.5):
            errors.append(name)
        x, y = 26 + i % 4 * 288, 78 + i // 4 * 155
        body.append(f'<rect x="{x}" y="{y}" width="268" height="138" rx="24" fill="#E2E7F2"/>')
        for j, (paper, ink) in enumerate([("#FFFFFF", None), ("#D9E3FF", "#233F77"), ("#283453", "#AFC7FF")]):
            body.append(f'<g transform="translate({x + 54 + j * 80},{y + 54}) translate(-36,-36)"><circle cx="36" cy="36" r="36" fill="{paper}"/>')
            for color in ([ink] if ink else ["url(#g0)", "url(#g1)"]):
                body.append(f'<path transform="translate(-18,-18)" d="{path}" fill="{color}" fill-rule="evenodd"/>')
            body.append('</g>')
        body.append(f'<text x="{x + 134}" y="{y + 118}" font-size="16" text-anchor="middle" fill="#262E43">{escape(name.title())}</text>')
    body.append("</svg>")
    cairosvg.svg2png(bytestring="".join(body).encode(), write_to=str(dest))
    if errors:
        raise SystemExit("Review geometry: " + ", ".join(errors))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    sheet(parser.parse_args().output)
