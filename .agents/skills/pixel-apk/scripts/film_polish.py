"""Render-level polish checks. The strict CLI exits 1 for actual parity findings."""
from hashlib import sha256
import json
from pathlib import Path

import numpy as np
from PIL import Image
from bar_timing import matches_clock

def exact_stalls(digests, times, holds):
    active=[i for i in range(1,len(digests)) if digests[i]!=digests[i-1]]
    if not active:return []
    return [times[i] for i in range(active[0]+1,active[-1]) if digests[i]==digests[i-1]
            and not any(a<=times[i-1] and times[i]<=b for a,b in holds)]

def overlap(a,b,dx_a,dx_b,alpha_a,alpha_b):
    if min(alpha_a,alpha_b)<=.2:return 0
    # Work in viewport coordinates and clip the translated masks at its edges.
    w=a.shape[1]
    lo=max(0,dx_a,dx_b);hi=min(w,w+dx_a,w+dx_b)
    if hi<=lo:return 0
    return int(np.count_nonzero(a[:,lo-dx_a:hi-dx_a] & b[:,lo-dx_b:hi-dx_b]))

def glyphs(png,boxes):
    with Image.open(png) as im:luma=np.asarray(im.convert("L")).astype(float)
    mask=np.zeros(luma.shape,bool)
    for l,t,r,b in boxes:
        if not (0<=l<r<=luma.shape[1] and 0<=t<b<=luma.shape[0]):raise ValueError(f"Invalid glyph bounds {png}: {l,t,r,b}")
        region=luma[t:b,l:r]
        floor=float(np.percentile(region,15));top=float(region.max())
        if top-floor>28:mask[t:b,l:r]|=region>=(top+floor)/2
    if not mask.any():raise ValueError(f"Missing text ink: {png}")
    return mask

def settled_press(folder, frames, times, digests, duplicates, density):
    # The input fixture releases immediately AFTER the 496 ms capture. A native
    # ripple can finish early on a slower host. Compare to this independent
    # held endpoint, including the size and location of the changed pixels.
    held = times.index(496)
    def image(index):
        with Image.open(folder/f"{index:04}.png") as src:
            return np.asarray(src.convert("RGB"))
    changed = np.any(image(0) != image(held),axis=2)
    y,x = np.nonzero(changed)
    if not len(x):
        return []
    cx = .75*changed.shape[1]
    area = ((56-32)*32 + np.pi*16**2)*density**2
    full = .95*area <= len(x) <= 1.05*area
    inside = (max(abs(x-cx)) <= 28*density+1 and
              y.min() >= 6*density-1 and y.max() <= 38*density+1)
    if not full or not inside or frames[held]["values"]["tab:Next"]["selected"]:
        return []
    return [t for i,t in enumerate(times) if t in duplicates and 0<t<=496
            and digests[i]==digests[held] and not frames[i]["values"]["tab:Next"]["selected"]]


def window_reports(folder):
    files = sorted(folder.glob("*/frames.json"))
    for file in files:
        frames = json.loads(file.read_text())
        times = [r["t_ms"] for r in frames]
        if len(times) < 3 or any(b <= a for a, b in zip(times, times[1:])):
            raise ValueError(f"Invalid window film clock: {file}")
        digests = []
        for row in frames:
            if row["window"]:
                with Image.open(file.parent / row["file"]) as im:
                    digests.append(sha256(im.convert("RGBA").tobytes()).digest())
            else:
                digests.append(None)
        yield {"film": file.parent.name, "duplicate_ms": exact_stalls(digests,times,[]),
               "visible_window_states": len(set(digests)-{None})}


def inspect(root,clock):
    reports=[]
    phone = root.parent / "phone-films"
    for folder in sorted([*root.glob("*/spec.json"),*clock.glob("*/spec.json"),*phone.glob("*/spec.json")]):
        folder=folder.parent
        spec=json.loads((folder/"spec.json").read_text())
        record=json.loads((folder/"frames.json").read_text())
        frames=record["frames"];times=[f["t_ms"] for f in frames]
        if len(times)<3 or any(b<=a for a,b in zip(times,times[1:])):raise ValueError(f"Invalid film clock: {folder.name}")
        images=[folder/f"{i:04}.png" for i in range(len(times))];hashes=[]
        for p in images:
            with Image.open(p) as im:hashes.append(sha256(im.convert("RGB").tobytes()).digest())
        report={"film":folder.name,"duplicate_ms":exact_stalls(hashes,times,spec["holds"])}
        if folder.name=="tab-hold":
            report["settled_press_ms"]=settled_press(folder,frames,times,hashes,report["duplicate_ms"],spec["density"])
        if folder.parent==clock:
            icon="symbol:"+folder.name
            def onset(pred):
                return next((t for t,f in zip(times,frames) if pred(f["values"])),None)
            ink=onset(lambda v:v["tab:Next"]["selected"])
            changed=onset(lambda v:v[icon]["fill"]>.01)
            pill=onset(lambda v:v["tab:Next"]["opacity"]>.04)
            report.update(ink_ms=ink,icon_fill_ms=changed,pill_ms=pill,clock_timing_pass=matches_clock(ink,changed,pill))
        if folder.name in ("page-forward","page-back"):
            first="root" if folder.name=="page-forward" else "Child"
            last="Child" if first=="root" else "root"
            masks={first:glyphs(folder/"before.png",record["before"]["textBounds"]),
                   last:glyphs(folder/"after.png",record["after"]["textBounds"])}
            intersections=[]
            for t,f in zip(times,frames):
                v=f["values"];under=v.get("page:root");top=v.get("page:Child")
                if not under or not top:continue
                density=spec["density"];alpha=top["opacity"]
                hit=overlap(masks["root"],masks["Child"],round(under["offsetXdp"]*density),round(top["offsetXdp"]*density),under["opacity"]*(1-alpha),alpha)
                if hit:intersections.append({"t_ms":t,"glyph_pixels":hit})
            report["text_overlap"]=intersections
        reports.append(report)
    if {v["film"] for v in reports if "clock_timing_pass" in v}!={"alarm","language","hourglass_empty","timer","bedtime"}:raise ValueError("Clock selection films missing")
    if {v["film"] for v in reports if "text_overlap" in v}!={"page-forward","page-back"}:raise ValueError("Missing two-page text coverage")
    reports.extend(window_reports(root.parent / "window-films"))
    names = {r["film"] for r in reports}
    required = {"launch-content","hold-left","hold-right","switch-off","tab-hold","menu","dialog","editor"}
    if not required.issubset(names):
        raise ValueError(f"Missing phone/window films: {sorted(required-names)}")
    return reports

def cli(args):
    reports=inspect(args.films,args.icons)
    for r in reports:print(json.dumps(r))
    args.json.write_text(json.dumps(reports,indent=2)+"\n",encoding="utf8")
    return int(any(r["duplicate_ms"] or r.get("text_overlap") or r.get("clock_timing_pass") is False for r in reports))
