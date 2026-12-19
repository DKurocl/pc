"""Print the kit rules and compiled Kotlin example for a screen in a generated Pixel app."""

import argparse
import re
from pathlib import Path

SKILL = Path(__file__).resolve().parents[1]
COUNTER = "assets/template-monorepo/module/src/main/java/MainActivity.kt"
LAB = "examples/design-lab/src/main/kotlin/ua/olex/lab/"
ROUND_TWO = LAB + "TopicsRound2.kt"

# Each selector must identify one block in the compiled example. Keep code in Kotlin.
RECIPES = {
    "directory": (
        "Contacts-style search, list, device details, rename and Undo",
        ("Searchable directories",),
        "assets/starters/directory/src/main/java/MainActivity.kt",
        "internal fun DeviceDirectory(",
    ),
    "shell": (
        "App shell, tabs, Back and messages",
        ("2.", "5."),
        COUNTER,
        "internal fun CounterApp(",
    ),
    "settings": (
        "Settings group, switch and detail row",
        ("3.", "4."),
        COUNTER,
        "1 -> {",
    ),
    "choice": (
        "Choice page and content modes",
        ("4.",),
        COUNTER,
        "if (shown != null) {",
    ),
    "status": (
        "Status, severity and detail navigation",
        ("Status and detail pages",),
        ROUND_TWO,
        "private fun StatusPageDemo(",
    ),
    "instrument": (
        "Instrument tile, readout, slider and switch",
        ("Instruments and launcher grids",),
        ROUND_TWO,
        "internal fun InstrumentControlsDemo(",
    ),
    "motion": (
        "Author a symbol for an app action",
        ("Authoring motion for an app action",),
        LAB + "ReferenceMark.kt",
        ("internal fun ReferenceMarkDemo(", "internal fun ReferenceMarkSymbol("),
    ),
    "statistics": (
        "Readings, units and alerts",
        ("Status and detail pages",),
        ROUND_TWO,
        "private fun StatGridDemo(",
    ),
    "action": (
        "Primary, tonal, outlined and text buttons",
        ("6.",),
        ROUND_TWO,
        "private fun ButtonsDemo(",
    ),
    "loading": (
        "First load, refresh, failure and retry",
        ("8.",),
        LAB + "TopicsLoading.kt",
        "internal fun LoadingExample(",
    ),
}


def guide_sections(text, prefixes):
    sections = re.split(r"(?=^## )", text, flags=re.MULTILINE)
    for prefix in prefixes:
        matches = [s for s in sections if s.startswith("## " + prefix)]
        if len(matches) != 1:
            raise ValueError(
                f"Expected one family guide section beginning with {prefix}"
            )
        yield matches[0].rstrip()


def example(text, selector):
    lines = text.splitlines()
    matches = [i for i, line in enumerate(lines) if line.lstrip().startswith(selector)]
    if len(matches) != 1:
        raise ValueError(f"Expected one Kotlin block beginning with {selector}")
    start = matches[0]
    prefix = lines[start][: len(lines[start]) - len(lines[start].lstrip())]
    for i in range(start + 1, len(lines)):
        if lines[i] == prefix + "}" or lines[i].startswith(prefix + "} else"):
            return start + 1, "\n".join(
                line.removeprefix(prefix) for line in lines[start:i]
            ) + "\n}"
    raise ValueError(f"Missing end of Kotlin block beginning with {selector}")


def recipe(name):
    title, prefixes, path, selector = RECIPES[name]
    text = (SKILL / path).read_text(encoding="utf8")
    selectors = (selector,) if isinstance(selector, str) else selector
    blocks = [example(text, marker) for marker in selectors]
    line = blocks[0][0]
    snippet = "\n\n".join(block for _, block in blocks)
    guide = (SKILL / "references/family-style.md").read_text(encoding="utf8")
    sections = "\n\n".join(guide_sections(guide, prefixes))
    return f"# {title}\n\n{sections}\n\n## Kotlin example\n\n{path}:{line}\n\n```kotlin\n{snippet}\n```\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("screen", choices=RECIPES, nargs="?")
    args = parser.parse_args()
    if args.screen:
        try:
            print(recipe(args.screen))
        except (OSError, ValueError) as error:
            parser.error(str(error))
    else:
        for name, (title, *_) in RECIPES.items():
            print(f"{name:12s} {title}")


if __name__ == "__main__":
    main()
