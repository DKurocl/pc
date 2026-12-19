"""Compatibility entry point for catalogue artwork. The path selects a mark, never a palette."""
import argparse
from pathlib import Path
import sys

sys.dont_write_bytecode = True
from family_icons import MARKS, write

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("res", type=Path)
    parser.add_argument("--preview", type=Path)
    args = parser.parse_args()
    mark = args.source.parent.name if args.source.name == "color.png" else args.source.stem
    if mark not in MARKS:
        parser.error("Register the original silhouette in assets/icons/marks.json first")
    write(args.res, mark)
    if args.preview:
        from preview_icons import sheet
        sheet(args.preview)
