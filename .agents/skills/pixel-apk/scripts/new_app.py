import argparse
import json
import re
import shutil
import sys
import tempfile
import hashlib
import os
from contextlib import contextmanager

sys.dont_write_bytecode = True
from check_family import SKILL, SKILL_PATH
from family_icons import MARKS, write as write_icon
from pathlib import Path
from xml.sax.saxutils import escape

p = argparse.ArgumentParser()
p.add_argument("--root", type=Path, required=True)
p.add_argument("--name", required=True)
p.add_argument("--title", required=True)
p.add_argument("--package", required=True)
p.add_argument("--starter", choices=("counter", "directory"), default="counter", help="Initial screen flow for the new module")
p.add_argument("--offset", type=int, default=0)
p.add_argument("--mark", choices=sorted(MARKS), help="Catalogue symbol. Defaults to the app slug.")
p.add_argument("--nano", action="store_true", help="Include the optional ML Kit client. UI opt-in remains required.")
a = p.parse_args()
mark = a.mark or (a.name if a.name in MARKS else None)
if not re.fullmatch(r"[a-z][a-z0-9-]{0,39}", a.name):
    p.error("Invalid module slug")
if not re.fullmatch(r"[a-z][a-z0-9]*(\.[a-z][a-z0-9]*)+", a.package):
    p.error("Invalid package name")
if not 0 <= a.offset < 2100000000 or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9 &-]{0,59}", a.title):
    p.error("Invalid offset or app title")

# Kotlin files use this name directly in their package declaration.
kotlin_keywords = set("as break class continue do else false for fun if in interface is null object package return super this throw true try typealias typeof val var when while".split())
if kotlin_keywords.intersection(a.package.split(".")):
    p.error("Package segments must be valid unquoted Kotlin identifiers")


@contextmanager
def registry_lock(root):
    # A local OS lock is released even if the generator is killed. It also covers first initialization.
    key = hashlib.sha256(os.fsencode(os.path.normcase(str(root)))).hexdigest()
    with (Path(tempfile.gettempdir()) / ("pixel-apk-" + key + ".lock")).open("a+b") as lock:
        if os.name == "nt":
            import msvcrt
            if lock.tell() == 0:
                lock.write(b"0")
                lock.flush()
            lock.seek(0)
            msvcrt.locking(lock.fileno(), msvcrt.LK_LOCK, 1)
        else:
            import fcntl
            fcntl.flock(lock, fcntl.LOCK_EX)
        yield


template = Path(__file__).resolve().parent.parent / "assets" / "template-monorepo"
root = a.root.resolve()
registry = root / "apps.json"
module = root / "apps" / a.name
with registry_lock(root):
    if not registry.exists():
        if root.exists() and any(root.iterdir()):
            p.error("Initialize in an empty directory or use an existing pixel-apk monorepo")
        if root.is_relative_to(SKILL):
            p.error("Generate outside the source skill")
        shutil.copytree(template / "project", root, dirs_exist_ok=True)
        shutil.copytree(SKILL, root / SKILL_PATH, ignore=shutil.ignore_patterns("__pycache__", "*.pyc"))
    # Every app starts on the owner's shared look: the :family module (theme, rows, switches, morphing
    # icons, haptics, splash handoff) and its rules, copied once into the monorepo.
    kit = template.parent / "family-kit"
    if not (root / "family").exists():
        shutil.copytree(kit, root / "family")
        (root / "docs").mkdir(exist_ok=True)
        shutil.copy(kit / "docs" / "FAMILY-STYLE.md", root / "docs" / "FAMILY-STYLE.md")
    apps = json.loads(registry.read_text(encoding="utf-8"))
    if module.exists() or any(x["name"] == a.name or x["package"] == a.package for x in apps):
        p.error("App slug or package already exists")
    if mark and any(x.get("mark", x["name"]) == mark for x in apps):
        p.error("This launcher mark is already assigned. Choose a different silhouette.")
    shutil.copytree(template / "module", module)
    if a.starter == "directory":
        shutil.copytree(SKILL / "assets/starters/directory", module, dirs_exist_ok=True)
    for path in module.rglob("*"):
        if path.is_file():
            value = path.read_text(encoding="utf-8")
            for old, new in {"@PACKAGE@": a.package, "@TITLE@": escape(a.title), "@OFFSET@": str(a.offset)}.items():
                value = value.replace(old, new)
            path.write_text(value, encoding="utf-8")
    entry = {"name": a.name, "package": a.package, "offset": a.offset}
    if mark:
        write_icon(module / "src/main/res", mark)
        entry["mark"] = mark
    else:
        print("Development icon only. Register an original path in assets/icons/marks.json before release.", file=sys.stderr)
    if a.nano:
        entry["nano"] = True
        shutil.copyfile(SKILL / "assets/nano/FamilyNanoClient.kt", module / "src/main/java/FamilyNanoClient.kt")
        build = module / "build.gradle.kts"
        build.write_text(build.read_text().replace("dependencies {", 'dependencies {\n    implementation("com.google.mlkit:genai-prompt:1.0.0")', 1))
        manifest = module / "src/main/AndroidManifest.xml"
        manifest.write_text(manifest.read_text().replace("<manifest ", '<manifest xmlns:tools="http://schemas.android.com/tools" ', 1)
            .replace("</application>", '    <provider android:name="com.google.mlkit.common.internal.MlKitInitProvider" tools:node="remove" />\n    </application>'))
        with (module / "DECISIONS.md").open("a", encoding="utf8") as decisions:
            decisions.write("\nLibrary: com.google.mlkit:genai-prompt:1.0.0 | Optional on-device selection of a verified topic.\n")
    apps.append(entry)
    tmp = registry.with_suffix(".tmp")
    tmp.write_text(json.dumps(apps, indent=2) + "\n", encoding="utf-8")
    tmp.replace(registry)
    print(module)

