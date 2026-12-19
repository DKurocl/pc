"""Shuffle ten prepared pairs locally or score a submitted Design Lab answer sheet."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import tempfile

SCENES = ("open", "back", "cancel", "tab", "switch", "menu", "dialog", "snack", "expand", "launch")


def signature(path):
    data = json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-show_streams", "-of", "json", str(path)
    ]))["streams"]
    if len(data) != 1 or data[0]["codec_name"] != "h264" or data[0]["codec_type"] != "video":
        raise ValueError("Expected one silent H.264 stream: " + str(path))
    return tuple(data[0][field] for field in (
        "width", "height", "pix_fmt", "r_frame_rate", "duration", "nb_frames"
    ))


def pack(source, media, key):
    if media.exists() or key.exists() or key.resolve().is_relative_to(media.resolve()):
        raise ValueError("Use new paths and keep the key outside the playback directory")
    scenarios = list(SCENES)
    secrets.SystemRandom().shuffle(scenarios)
    manifest = {"session": secrets.token_hex(16), "pairs": []}
    media.parent.mkdir(parents=True, exist_ok=True)
    key.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=media.parent) as temp:
        stage = Path(temp) / "media"
        stage.mkdir()
        baseline = None
        for i, scene in enumerate(scenarios, 1):
            google = "AB"[secrets.randbelow(2)]
            hashes = {}
            for side in ("A", "B"):
                source_file = source / (scene + ("-reference.mp4" if side == google else "-kit.mp4"))
                info = signature(source_file)
                if baseline is None:
                    baseline = info
                if info != baseline:
                    raise ValueError("Mismatched presentation: " + str(source_file))
                hashes[side] = hashlib.sha256(source_file.read_bytes()).hexdigest()
                shutil.copyfile(source_file, stage / f"{i:02d}-{side.lower()}.mp4")
            if hashes["A"] == hashes["B"]:
                raise ValueError("Identical options for " + scene)
            manifest["pairs"].append({"scene": scene, "google": google, "sha256": hashes})
        (stage / "session.txt").write_text(manifest["session"], encoding="ascii")
        with key.open("x", encoding="utf8") as stream:
            json.dump(manifest, stream, indent=2)
        os.rename(stage, media)


def score(key, sheet):
    truth, answers = (json.loads(path.read_text(encoding="utf8")) for path in (key, sheet))
    picks = answers.get("picks")
    if truth["session"] != answers.get("session") or not isinstance(picks, list) or len(picks) != 10 or any(p not in ("A", "B") for p in picks):
        raise ValueError("Expected ten submitted choices from the same session")
    matches = [row["scene"] for row, pick in zip(truth["pairs"], picks) if row["google"] == pick]
    print(json.dumps({"correct": len(matches), "total": 10, "identified": matches}))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    prepare = commands.add_parser("pack")
    for name in ("source", "media", "key"):
        prepare.add_argument(name, type=Path)
    evaluate = commands.add_parser("score")
    for name in ("key", "sheet"):
        evaluate.add_argument(name, type=Path)
    args = parser.parse_args()
    if args.action == "pack":
        pack(args.source, args.media, args.key)
    else:
        score(args.key, args.sheet)
