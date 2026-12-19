"""Prepare an isolated Design Lab debug application for an on-device paired review."""
import argparse
from pathlib import Path
import shutil
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
LAB = "ua.olex.lab"
REVIEW = LAB + ".blind"


def stage(root, sources):
    app = root / "apps/lab"
    gradle = app / "build.gradle.kts"
    manifest = app / "src/main/AndroidManifest.xml"
    build = gradle.read_text(encoding="utf-8")
    before = 'applicationId = "' + LAB + '"'
    after = 'applicationId = "' + REVIEW + '"'
    if before not in build and after not in build:
        raise ValueError("Expected a generated Design Lab project")
    ET.register_namespace("android", ANDROID[1:-1])
    tree = ET.parse(manifest)
    application = tree.find("application")
    launcher = application.find("activity[intent-filter]") if application is not None else None
    if launcher is None or launcher.get(ANDROID + "name") not in (".MainActivity", LAB + ".BlindActivity"):
        raise ValueError("Expected the Design Lab launcher")
    launcher.set(ANDROID + "name", LAB + ".BlindActivity")
    if application.find("activity[@" + ANDROID + "name='" + LAB + ".BlindSceneActivity']") is None:
        ET.SubElement(application, "activity", {ANDROID + "name": LAB + ".BlindSceneActivity",
                      ANDROID + "exported": "true", ANDROID + "launchMode": "singleTop",
                      ANDROID + "permission": "android.permission.DUMP"})
    kotlin = app / "src/main/kotlin/ua/olex/lab"
    for name in ("BlindActivity.kt", "BlindSceneActivity.kt"):
        shutil.copyfile(sources / name, kotlin / name)
    gradle.write_text(build.replace(before, after), encoding="utf-8")
    tree.write(manifest, encoding="utf-8", xml_declaration=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    stage(parser.parse_args().root, Path(__file__).resolve().parents[1] / "examples/blind-review")
