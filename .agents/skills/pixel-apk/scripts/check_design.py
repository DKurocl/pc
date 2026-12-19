"""Verify launcher resources and the app side of the shared Compose and Nano contract."""
import argparse
import json
from pathlib import Path
import re
import sys
from xml.etree import ElementTree as ET

sys.dont_write_bytecode = True
from check_family import SKILL, same
from family_icons import MARKS, resources

ANDROID = "{http://schemas.android.com/apk/res/android}"
TOOLS = "{http://schemas.android.com/tools}"
CLIENT = SKILL / "assets/nano/FamilyNanoClient.kt"
REQUIRED = ("FamilyBrief", "rememberBriefTopic", "NanoSettingsRow", "NanoSettingsPage")


def read(file):
    return file.read_text(encoding="utf8") if file.is_file() else ""


def verify(root, release):
    registry = json.loads(read(root / "apps.json"))
    if not registry or len(set(MARKS.values())) != len(MARKS):
        yield "Expected registered apps and distinct launcher paths"
    names = set()
    used = set()
    for entry in registry:
        name = entry["name"]
        if not re.fullmatch(r"[a-z][a-z0-9-]{0,39}", name) or name in names:
            yield f"Invalid or repeated module {name}"
            continue
        names.add(name)
        module = root / "apps" / name
        main = module / "src/main"
        manifest = ET.parse(main / "AndroidManifest.xml").find("application")
        if manifest is None:
            yield f"{name}: missing application"
            continue
        mark = entry.get("mark")
        if mark is None and not release:
            print(f"{name}: development icon only", file=sys.stderr)
        elif mark not in MARKS:
            yield f"{name}: register a catalogue mark in apps.json"
        else:
            if mark in used:
                yield f"{name}: duplicate launcher mark {mark}"
            used.add(mark)
            expected = resources(mark)
            res = main / "res"
            for key in ("icon", "roundIcon"):
                if manifest.get(ANDROID + key) != "@mipmap/ic_launcher":
                    yield f"{name}: wrong android:{key}"
            for path, contents in expected.items():
                if read(res / path) != contents:
                    yield f"{name}: regenerate {path} with family_icons.py {mark}"
            colours = []
            for file in (module / "src").glob("*/res/*/*"):
                if file.name.startswith("ic_launcher") and file not in {res / p for p in expected}:
                    yield f"{name}: competing launcher resource {file.name}"
                if file.parent.name.startswith("values") and file.suffix == ".xml":
                    for node in ET.parse(file).findall('*[@name="ic_launcher_background"]'):
                        colours.append((file, node.text))
            if colours != [(res / "values/strings.xml", "#FFFFFFFF")]:
                yield f"{name}: use the single white launcher background"
        adapter = main / "java/FamilyNanoClient.kt"
        build = read(module / "build.gradle.kts")
        code = []
        for folder in ("main", "release"):
            for file in sorted((module / "src" / folder).rglob("*")):
                if file.suffix not in {".kt", ".java"} or file == adapter:
                    continue
                text = re.sub(r"/\*.*?\*/|//[^\n]*", "", read(file), flags=re.S)
                code.append(text)
                if re.search(r"androidx\.compose\.material\.icons\b|\bIcon\s*\(|\bImageVector\.Builder\b", text):
                    yield f"{name}/{file.name}: use family Symbol and Glyph"
                if re.search(r"com\.google\.mlkit\.genai\b|\bGeneration\.getClient\s*\(", text):
                    yield f"{name}/{file.name}: only FamilyNanoClient may call ML Kit GenAI"
                if re.search(r'\b(?:fun|class|object)\s+(?:FamilyBrief|FamilyAskPage|FamilySearchField|SummaryLines|NanoSettings(?:Row|Page)|FamilyNanoClient|rememberBriefTopic)\b|"(?:On-device AI|Use on-device AI|Gemini Nano)"', text):
                    yield f"{name}/{file.name}: use shared brief and settings components"
        source = "\n".join(code)
        if re.search(r"\bonAsk\s*=|\bTry asking\b", source) and not re.search(r"\bFamilyAskPage\s*\(", source):
            yield f"{name}: use FamilyAskPage for brief questions"
        if not isinstance(entry.get("nano", False), bool):
            yield f"{name}: nano must be a boolean"
        if entry.get("nano") is True:
            if not adapter.is_file() or not same(CLIENT, adapter):
                yield f"{name}: use the exact shared FamilyNanoClient.kt"
            alias = "libs.genai.prompt" in build and re.search(
                r'genai-prompt\s*=\s*\{\s*module\s*=\s*"com.google.mlkit:genai-prompt",\s*version\s*=\s*"1\.0\.0"', read(root / "gradle/libs.versions.toml"))
            if not alias and '"com.google.mlkit:genai-prompt:1.0.0"' not in build:
                yield f"{name}: use the shared ML Kit version"
            if not any(p.get(ANDROID + "name") == "com.google.mlkit.common.internal.MlKitInitProvider"
                       and p.get(TOOLS + "node") == "remove" for p in manifest.findall("provider")):
                yield f"{name}: disable ML Kit eager initialization"
            if release:
                for call in REQUIRED:
                    if not re.search(r"\b" + call + r"\s*\(", source):
                        yield f"{name}: connect {call} before release"
        elif adapter.exists() or re.search(r"genai-prompt|libs\.genai\.prompt", build) or "FamilyNanoClient" in source:
            yield f"{name}: register optional Nano in apps.json"
    for module in (root / "apps").glob("*/src/main/AndroidManifest.xml"):
        if module.parents[2].name not in names:
            yield f"Unregistered app {module.parents[2].name}"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("--release", action="store_true")
    args = parser.parse_args()
    errors = list(verify(args.root, args.release))
    if errors:
        sys.exit("\n".join(errors))
    print("Launcher, Compose symbols and Nano checks passed")
