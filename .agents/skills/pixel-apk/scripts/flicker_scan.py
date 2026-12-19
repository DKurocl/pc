"""Offline frame checks shared by Compose films and timestamped phone recordings."""
import argparse
import bisect
import json
import math
from pathlib import Path
import subprocess
import sys


def libraries():
    try:
        import numpy as np
        from PIL import Image
    except ImportError as exc:
        raise ValueError("Install numpy and Pillow for frame analysis") from exc
    return np, Image


def compare(frames, before, after, spec, noise):
    """frames yields (presentation time in milliseconds, normalized RGB array, tag bounds)."""
    np, _ = libraries()
    def distance(a, b):
        return float(np.abs(a - b).mean())

    def ink(frame):
        return float(np.abs(frame - page).mean())

    page = np.asarray(spec["page"], dtype="float32") / 255
    endpoints = distance(before, after)
    minimum_ink = 0.5 * min(ink(before), ink(after))
    maximum = 0.0
    previous = older = None
    previous_step = 0.0
    stable_bounds = {}
    big_steps = 0
    rows = []
    issues = []

    def fail(rule, index, time, value):
        issues.append(dict(rule=rule, frame=index, t_ms=time, value=round(float(value), 6)))

    for index, (time, frame, bounds) in enumerate(frames):
        if not math.isfinite(time) or time < 0 or (rows and time <= rows[-1]["t_ms"]):
            raise ValueError("Frame times must increase")
        if frame.shape != before.shape or frame.shape != after.shape:
            raise ValueError("Frame dimensions differ")
        start = distance(frame, before)
        end = distance(frame, after)
        share = ink(frame)
        progress = start / (start + end) if start + end else 0
        step = distance(frame, previous) if previous is not None else 0
        if index == 0 and start > noise:
            fail("R1", index, time, start)
        if older is not None:
            smaller = min(previous_step, step)
            if smaller > 4 * noise and distance(older, frame) <= 0.25 * smaller:
                fail("R3", index - 1, rows[-1]["t_ms"], smaller)
        if share < minimum_ink:
            fail("R4", index, time, share)
        if time >= spec["settle_ms"] and end > noise:
            fail("R5", index, time, end)
        if endpoints > noise and maximum - progress > (0.15 if spec.get("overshoot", False) else 0.05):
            fail("R6", index, time, maximum - progress)
        maximum = max(maximum, progress)
        if spec["kind"] == "cut":
            if index and step >= 0.9 * endpoints:
                big_steps += 1
            if min(start, end) > 4 * noise:
                fail("R7", index, time, min(start, end))
        for tag in spec.get("stable", []):
            box = bounds.get(tag)
            if not isinstance(box, list) or len(box) != 4 or not all(math.isfinite(v) for v in box):
                raise ValueError(f"Missing or invalid bounds for {tag} at frame {index}")
            initial = stable_bounds.setdefault(tag, box)
            shift = max(abs(a-b) for a,b in zip(initial, box))
            if shift > 0.5:
                fail("R8", index, time, shift)
        rows.append(dict(index=index, t_ms=time, step=step, progress=round(progress, 6), ink=round(share, 6)))
        older, previous, previous_step = previous, frame, step
    if len(rows) < 2:
        raise ValueError("At least two frames required")
    if end > noise:
        fail("R2", index, time, end)
    if spec["kind"] == "cut" and big_steps != 1:
        fail("R7", index, time, big_steps)
    active = [i for i, row in enumerate(rows) if row["step"] > noise]
    if not spec.get("static", False) and max(row["step"] for row in rows) <= 4*noise:
        fail("R0", 0, rows[0]["t_ms"], max(row["step"] for row in rows))
    warnings = []
    if active:
        quiet_start = None
        holds = spec.get("holds", [])
        for i in range(active[0]+1, active[-1]+1):
            row = rows[i]
            if row["step"] <= noise:
                if quiet_start is None: quiet_start = i
                continue
            if quiet_start is not None and i-quiet_start >= 2 and row["step"] > 4*noise:
                if not any(a <= rows[quiet_start]["t_ms"] and rows[i-1]["t_ms"] <= b for a,b in holds):
                    fail("R9", i, row["t_ms"], i-quiet_start)
            quiet_start = None
        if spec.get("video"):
            nominal = float(np.median(np.diff([r["t_ms"] for r in rows])))
            for i in range(active[0]+1,active[-1]+1):
                gap=rows[i]["t_ms"]-rows[i-1]["t_ms"]
                if gap > 2*nominal + 0.001:
                    warnings.append(dict(rule="R9",frame=i,t_ms=rows[i]["t_ms"],gap_ms=gap))
    for row in rows: row["step"]=round(row["step"],6)
    return dict(name=spec["name"], frames=rows, violations=issues, warnings=warnings)


def read_film(folder):
    np, Image = libraries()
    spec = json.loads((folder/"spec.json").read_text(encoding="utf8"))
    records = json.loads((folder/"frames.json").read_text(encoding="utf8"))
    if isinstance(records, dict): records = records["frames"]
    if spec["kind"] not in ("cut", "move") or not math.isfinite(spec["settle_ms"]) or spec["settle_ms"] < 0:
        raise ValueError("Invalid film specification")
    if len(spec["page"]) != 3 or not all(0 <= v <= 255 for v in spec["page"]):
        raise ValueError("Expected an RGB page colour")
    original_size = None
    def load(name):
        nonlocal original_size
        with Image.open(folder/name) as image:
            if original_size is None:
                original_size = image.size
            if image.size != original_size:
                raise ValueError(f"Frame size differs: {name}")
            image = image.convert("RGB")
            image.thumbnail((168, 374), Image.Resampling.BOX)
            return np.asarray(image, dtype="float32") / 255
    def stream():
        for i, record in enumerate(records):
            if record["index"] != i:
                raise ValueError("Frame index out of order")
            yield record["t_ms"], load(f"{i:04}.png"), record["bounds"]
    return compare(stream(), load("before.png"), load("after.png"), spec, 0.002)


def read_video(args):
    np, _ = libraries()
    if not (0 <= args.start < args.to) or (args.settle_ms is not None and args.settle_ms < 0):
        raise ValueError("Invalid video window or settle time")
    info = json.loads(subprocess.check_output(["ffprobe", "-v", "error", "-select_streams", "v:0",
        "-show_entries", "stream=width,height:packet=pts_time", "-of", "json", str(args.file)]))
    stream = info["streams"][0]
    pts = sorted(float(p["pts_time"]) for p in info["packets"])
    lo, hi = bisect.bisect_left(pts, args.start), bisect.bisect_right(pts, args.to)
    if hi-lo < 2:
        raise ValueError("Selected window contains fewer than two packets")
    filters = []
    width,height=stream["width"],stream["height"]
    if args.crop:
        x,y,w,h = map(int,args.crop.split(","))
        if min(x,y)<0 or min(w,h)<1 or x+w>width or y+h>height:
            raise ValueError("Crop outside video")
        filters.append(f"crop={w}:{h}:{x}:{y}:exact=1")
        width,height = w,h
    scale = min(1,168/width,374/height)
    width,height = max(1,round(width*scale)),max(1,round(height*scale))
    filters.append(f"scale={width}:{height}:flags=area")
    times = [(t-pts[lo])*1000 for t in pts[lo:hi]]
    # Decode every packet to validate count. Spool only the selected uncompressed frames on disk.
    import tempfile
    with tempfile.TemporaryFile() as clip:
        command = ["ffmpeg","-nostdin","-v","error","-noautorotate","-i",str(args.file),"-map","0:v:0","-vf",
                   ",".join(filters),"-fps_mode","passthrough","-f","rawvideo","-pix_fmt","rgb24","pipe:1"]
        size = width*height*3
        with subprocess.Popen(command,stdout=subprocess.PIPE) as process:
            count=0
            while True:
                raw=process.stdout.read(size)
                if not raw: break
                if len(raw)!=size: raise ValueError("Incomplete decoded frame")
                if lo<=count<hi: clip.write(raw)
                count+=1
            if process.wait()!=0 or count!=len(pts):
                raise ValueError(f"Decoded {count} frames for {len(pts)} packets")
        def read(i):
            clip.seek(i*size)
            return np.frombuffer(clip.read(size),dtype="uint8").reshape(height,width,3).astype("float32")/255
        before,after=read(0),read(len(times)-1)
        page=np.median(before[:,:max(1,width//30),:],axis=(0,1))*255
        spec=dict(video=True,name=args.file.name,kind=args.kind,page=page,settle_ms=times[-1] if args.settle_ms is None else args.settle_ms)
        report=compare(((t,read(i),{}) for i,t in enumerate(times)),before,after,spec,0.006)
        report["first_packet_index"]=lo
        return report


def main(argv=None):
    parser=argparse.ArgumentParser(description=__doc__)
    commands=parser.add_subparsers(dest="command",required=True)
    polish=commands.add_parser("polish")
    polish.add_argument("films",type=Path)
    polish.add_argument("icons",type=Path)
    polish.add_argument("--json",type=Path,required=True)
    film=commands.add_parser("film")
    film.add_argument("folders",type=Path,nargs="+")
    video=commands.add_parser("video")
    video.add_argument("file",type=Path)
    video.add_argument("--from",dest="start",type=float,required=True)
    video.add_argument("--to",type=float,required=True)
    video.add_argument("--crop")
    video.add_argument("--kind",choices=["move","cut"],default="move")
    video.add_argument("--settle-ms",type=float)
    for mode in (film,video): mode.add_argument("--json",type=Path)
    args=parser.parse_args(argv)
    try:
        if args.command=="polish":
            from film_polish import cli
            return cli(args)
        if args.command=="video": reports=[read_video(args)]
        else:
            folders=[]
            for path in args.folders:
                if (path/"spec.json").is_file(): folders.append(path)
                else:
                    children=sorted(p.parent for p in path.glob("*/spec.json"))
                    if not children: raise ValueError(f"No films in {path}")
                    folders.extend(children)
            reports=[read_film(path) for path in folders]
        for report in reports:
            print(f"{report['name']}: {len(report['frames'])} frames, {len(report['violations'])} violations")
            for warning in report["warnings"]:
                print("R9 warning frame {frame} at {t_ms:.3f} ms: packet gap {gap_ms:.3f} ms".format(**warning))
            for issue in report["violations"]:
                print("{rule} frame {frame} at {t_ms:.3f} ms ({value})".format(**issue))
            if args.command=="video":
                for row in report["frames"]:
                    print("frame {index} at {t_ms:.3f} ms step {step:.6f}".format(**row))
        if args.json: args.json.write_text(json.dumps(reports,indent=2)+"\n",encoding="utf8")
        return int(any(r["violations"] for r in reports))
    except (ValueError,KeyError,IndexError,TypeError,OSError,subprocess.SubprocessError) as exc:
        print(f"Invalid input: {exc}",file=sys.stderr)
        return 2


if __name__=="__main__":
    sys.exit(main())
