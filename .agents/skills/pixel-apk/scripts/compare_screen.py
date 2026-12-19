"""Compare two opaque UI screenshots or the same component at two known locations."""

import argparse
import json
import math
from pathlib import Path

from PIL import Image, ImageChops, ImageStat


def screenshot(path):
    with Image.open(path) as source:
        image = source.convert("RGBA")
    if image.getchannel("A").getextrema() != (255, 255):
        raise ValueError(
            f"{path.name} contains transparency. Capture the composited screen."
        )
    return image.convert("RGB")


def crop(image, x, y, w, h):
    if min(x, y) < 0 or min(w, h) < 1 or x + w > image.width or y + h > image.height:
        raise ValueError(
            f"Region {(x, y, w, h)} outside screenshot of size {image.size}"
        )
    return image.crop((x, y, x + w, y + h))


def named_bounds(path, image, names):
    sidecar = path.with_suffix(".regions.json")
    meta = json.loads(sidecar.read_text(encoding="utf8"))
    if not isinstance(meta, dict) or meta.get("size_px") != list(image.size):
        raise ValueError(f"{sidecar.name} does not match the screenshot size")
    density = meta.get("density")
    if type(density) not in (int, float) or not math.isfinite(density) or density <= 0:
        raise ValueError(f"Invalid density in {sidecar.name}")
    available = meta.get("regions")
    if not isinstance(available, dict):
        raise ValueError(f"Missing regions in {sidecar.name}")
    result = {}
    for name in names:
        rect = available.get(name)
        if (
            not isinstance(rect, list)
            or len(rect) != 4
            or any(type(v) != int for v in rect)
        ):
            raise ValueError(f"Missing or invalid region {name!r} in {sidecar.name}")
        x, y, w, h = rect
        if (
            min(x, y) < 0
            or min(w, h) < 1
            or x + w > image.width
            or y + h > image.height
        ):
            raise ValueError(f"Out-of-bounds region {name!r} in {sidecar.name}")
        result[name] = rect
    return density, result


def compare(reference, candidate, regions, channel_tolerance, max_changed_percent):
    if not regions:
        if reference.size != candidate.size:
            raise ValueError(
                "Screen sizes differ. Supply matched component regions in pixels."
            )
        regions = [("screen", 0, 0, 0, 0, *reference.size)]
    results = []
    names = set()
    for name, rx, ry, cx, cy, w, h in regions:
        if name in names or not name.strip():
            raise ValueError(f"Expected a unique, non-empty region name: {name!r}")
        names.add(name)
        rx, ry, cx, cy, w, h = map(int, (rx, ry, cx, cy, w, h))
        delta = ImageChops.difference(
            crop(reference, rx, ry, w, h), crop(candidate, cx, cy, w, h)
        )
        red, green, blue = delta.split()
        peak = ImageChops.lighter(ImageChops.lighter(red, green), blue)
        mask = peak.point(lambda value: 255 if value > channel_tolerance else 0)
        changed = mask.histogram()[255]
        bounds = mask.getbbox()
        results.append(
            {
                "name": name,
                "reference_xy": [rx, ry],
                "candidate_xy": [cx, cy],
                "size_px": [w, h],
                "changed_pixels": changed,
                "pixels": w * h,
                "changed_percent": changed * 100 / (w * h),
                "max_channel_delta": peak.getextrema()[1],
                "mean_abs_rgb": ImageStat.Stat(delta).mean,
                "candidate_changed_bounds_xyxy": [
                    cx + bounds[0],
                    cy + bounds[1],
                    cx + bounds[2],
                    cy + bounds[3],
                ]
                if bounds
                else None,
                "passed": changed * 100 <= max_changed_percent * w * h,
            }
        )
    return {
        "channel_tolerance": channel_tolerance,
        "max_changed_percent": max_changed_percent,
        "passed": all(row["passed"] for row in results),
        "regions": results,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=Path)
    parser.add_argument("candidate", type=Path)
    selection = parser.add_mutually_exclusive_group()
    selection.add_argument(
        "--region",
        action="append",
        nargs=7,
        metavar=("NAME", "REF_X", "REF_Y", "APP_X", "APP_Y", "WIDTH", "HEIGHT"),
    )
    selection.add_argument(
        "--region-from",
        action="append",
        metavar="NAME",
        help="Check a named region and its position using adjacent .regions.json files",
    )
    parser.add_argument(
        "--channel-tolerance",
        type=int,
        default=0,
        help="Allowed per-channel RGB difference (0..255)",
    )
    parser.add_argument(
        "--max-changed-percent",
        type=float,
        default=0,
        help="Allowed percentage beyond channel tolerance",
    )
    parser.add_argument(
        "--json", action="store_true", help="Print a numeric report to stdout"
    )
    args = parser.parse_args()
    if (
        not 0 <= args.channel_tolerance <= 255
        or not math.isfinite(args.max_changed_percent)
        or not 0 <= args.max_changed_percent <= 100
    ):
        parser.error("Channel tolerance must be 0..255 and percentage 0..100")
    try:
        reference, candidate = screenshot(args.reference), screenshot(args.candidate)
        if args.region_from:
            names = args.region_from
            if len(names) != len(set(names)) or any(not name.strip() for name in names):
                raise ValueError("Expected unique, non-empty region names")
            ref_density, original = named_bounds(args.reference, reference, names)
            app_density, actual = named_bounds(args.candidate, candidate, names)
            if reference.size != candidate.size or ref_density != app_density:
                raise ValueError(
                    "Named layout comparison requires the same viewport and density"
                )
            rows = []
            for name in names:
                rx, ry, w, h = original[name]
                cx, cy, cw, ch = actual[name]
                if (w, h) == (cw, ch):
                    row = compare(
                        reference,
                        candidate,
                        [(name, rx, ry, cx, cy, w, h)],
                        args.channel_tolerance,
                        args.max_changed_percent,
                    )["regions"][0]
                else:
                    row = {"name": name, "passed": False}
                row.update(
                    reference_bounds_xywh=original[name],
                    candidate_bounds_xywh=actual[name],
                    delta_dp=dict(zip(("left", "top", "width", "height"), (
                        (v - r) / ref_density for r, v in zip(original[name], actual[name])
                    ))),
                )
                row["passed"] = row["passed"] and original[name] == actual[name]
                rows.append(row)
            result = {
                "channel_tolerance": args.channel_tolerance,
                "max_changed_percent": args.max_changed_percent,
                "passed": all(row["passed"] for row in rows),
                "regions": rows,
            }
        else:
            result = compare(
                reference,
                candidate,
                args.region,
                args.channel_tolerance,
                args.max_changed_percent,
            )
    except (OSError, ValueError, Image.DecompressionBombError) as error:
        parser.error(str(error))
    if args.json:
        print(json.dumps(result, indent=2))
    else:
        for row in result["regions"]:
            status = "PASS" if row["passed"] else "DIFF"
            if row.get("reference_bounds_xywh") != row.get("candidate_bounds_xywh"):
                print(
                    f"DIFF {row['name']}: bounds {row['reference_bounds_xywh']} -> {row['candidate_bounds_xywh']}, delta dp {row['delta_dp']}"
                )
            if "pixels" not in row:
                continue
            print(
                f"{status} {row['name']}: {row['changed_pixels']}/{row['pixels']} px "
                f"({row['changed_percent']:.4f}%), max RGB delta {row['max_channel_delta']}, "
                f"candidate bounds {row['candidate_changed_bounds_xyxy']}"
            )
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
