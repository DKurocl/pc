"""Update an app from the canonical toolkit. Extra files require a migration decision."""
import argparse
import os
import shutil
import sys
import tempfile
from pathlib import Path

sys.dont_write_bytecode = True
from check_family import differences


def sync(root):
    changes = list(differences(root))
    extras = [path for status, path, _ in changes if status == "extra"]
    if extras:
        for path in extras:
            print("extra", path.as_posix(), file=sys.stderr)
        raise ValueError("Move app-owned files to their module or promote them into the kit before syncing.")
    for _, path, source in changes:
        target = root / path
        target.parent.mkdir(exist_ok=True, parents=True)
        with tempfile.NamedTemporaryFile(dir=target.parent, delete=False) as file:
            temp = Path(file.name)
        try:
            shutil.copy2(source, temp)
            os.replace(temp, target)
        finally:
            temp.unlink(missing_ok=True)
        print(path.as_posix())
    if not changes:
        print("Already up to date")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("repo", type=Path)
    try:
        sync(parser.parse_args().repo.resolve())
    except (OSError, ValueError) as exc:
        sys.exit(str(exc))
