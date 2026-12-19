"""Compare an app's family module, portable skill and published style guide."""
import argparse
import os
import sys
from pathlib import Path

SKILL = Path(__file__).resolve().parent.parent
SKILL_PATH = Path(".agents/skills/pixel-apk")
KIT = SKILL / "assets/family-kit"
STYLE = Path("docs/FAMILY-STYLE.md")
TEXT = {".md", ".py", ".sh", ".ps1", ".kts", ".kt", ".xml", ".toml", ".txt",
        ".json", ".yml", ".yaml", ".properties", ".bat", ".gitignore"}


def check_path(path):
    if path.is_symlink() or getattr(path, "is_junction", lambda: False)():
        raise ValueError(f"Linked path requires manual review: {path}")


def files(folder, android_module=False):
    check_path(folder)
    if not folder.exists():
        return {}
    if not folder.is_dir():
        raise ValueError(f"Expected a directory: {folder}")
    result = {}
    for directory, dirs, names in os.walk(folder, onerror=raise_error):
        parent = Path(directory)
        dirs[:] = [d for d in dirs if d != "__pycache__" and
                   not (android_module and parent == folder and d in {"build", ".gradle"})]
        for name in dirs + names:
            check_path(parent / name)
        for name in names:
            path = parent / name
            if path.is_file() and path.suffix != ".pyc":
                result[path.relative_to(folder)] = path
    return result


def raise_error(error):
    raise error


def same(source, target):
    a, b = source.read_bytes(), target.read_bytes()
    if a == b:
        return True
    if source.suffix in TEXT or source.name in {".gitignore", "gradlew"}:
        return a.replace(b"\r\n", b"\n") == b.replace(b"\r\n", b"\n")
    return False


def differences(root):
    if not (root / "settings.gradle.kts").is_file():
        raise ValueError("Expected an app root with settings.gradle.kts")
    for directory in (root / ".agents", root / ".agents/skills", root / "docs"):
        check_path(directory)
    for source, prefix in ((KIT, Path("family")), (SKILL, SKILL_PATH)):
        destination = root / prefix
        if destination == source:
            continue
        if destination.is_relative_to(source) or source.is_relative_to(destination):
            raise ValueError("Source and destination trees overlap")
        expected = files(source)
        actual = files(destination, android_module=prefix == Path("family"))
        for path in sorted(expected.keys() | actual.keys()):
            if path not in expected:
                yield "extra", prefix / path, None
            elif path not in actual:
                yield "missing", prefix / path, expected[path]
            elif not same(expected[path], actual[path]):
                yield "modified", prefix / path, expected[path]
    published = root / STYLE
    check_path(published)
    if not published.is_file():
        yield "missing", STYLE, KIT / STYLE
    elif not same(KIT / STYLE, published):
        yield "modified", STYLE, KIT / STYLE


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("repo", type=Path)
    root = parser.parse_args().repo.resolve()
    changes = list(differences(root))
    for status, path, _ in changes:
        print(status, path.as_posix())
    if not changes:
        print("Already up to date")
    return bool(changes)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError) as exc:
        sys.exit(str(exc))
