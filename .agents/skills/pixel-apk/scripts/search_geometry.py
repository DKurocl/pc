"""Measure a settled Contacts-style search entry in an opaque screenshot, in dp.

The reference and candidate may use different opaque palettes. Measure the leading
icon and the first word only; an account avatar or different trailing label is allowed.
"""
import argparse
import json
from pathlib import Path

import numpy as np
from PIL import Image


def measure(pixels, density):
    if not np.isfinite(density) or density <= 0:
        raise ValueError("A positive display density is required")
    rgb = np.asarray(pixels, dtype=np.float32)
    height, width = rgb.shape[:2]
    if rgb.ndim != 3 or rgb.shape[2] != 3 or width / density < 200:
        raise ValueError("Expected an opaque RGB phone viewport")
    # Compare the central fill to the two exterior gutters. Skip the status
    # clock and the leading content. Select the first continuous wide surface.
    band = rgb[:min(height, round(220*density))]
    outside = np.median(band[:, :max(1, round(3*density))], axis=1)
    fill = np.median(band[:, width//2:width*2//3], axis=1)
    contrast = np.max(np.abs(fill - outside), axis=1)
    active = contrast >= 6
    edges = np.flatnonzero(np.diff(np.r_[False, active, False]))
    spans = [(a,b) for a,b in zip(edges[::2], edges[1::2]) if (b-a)/density >= 30]
    if not spans:
        raise ValueError("Search surface not visible")
    top,bottom = spans[0]
    y = (top+bottom)//2
    paper = fill[y]
    bg = outside[y]
    def edge_x(yy):
        # Classify the boundary halfway between the surrounding and fill colours.
        row = rgb[yy]
        inside = np.sum((row-(paper+bg)/2)*(paper-bg), axis=1)>0
        xs = np.flatnonzero(inside)
        if len(xs)==0: raise ValueError("Empty search contour")
        return int(xs[0]), int(xs[-1]+1)
    left,right = edge_x(y)
    def ink(x0,x1):
        area = rgb[top:bottom, x0:x1]
        points = np.max(np.abs(area-paper),axis=2) > max(28,float(contrast[y])*.8)
        ys,xs = np.where(points)
        if not len(xs): raise ValueError("Missing search ink")
        return x0+min(xs),top+min(ys),x0+max(xs)+1,top+max(ys)+1
    icon = ink(left+round(8*density),left+round(46*density))
    label = ink(left+round(46*density),left+round(85*density))
    lq,rq=edge_x(top+max(1,round((bottom-top)/4)))
    return {k:round(float(v)/density,3) for k,v in {
        "left_gutter":left,"right_gutter":width-right,"height":bottom-top,
        "corner_inset_quarter_height":lq-left,"icon_left":icon[0]-left,
        "icon_width":icon[2]-icon[0],"icon_height":icon[3]-icon[1],
        "icon_center_y":(icon[1]+icon[3]-top-bottom)/2,
        "label_left":label[0]-left,"label_top":label[1]-top}.items()}


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("png",type=Path)
    parser.add_argument("--density",type=float,required=True)
    parser.add_argument("--reference",type=Path)
    args=parser.parse_args()
    with Image.open(args.png) as im:
        if im.convert("RGBA").getchannel("A").getextrema() != (255,255):
            parser.error("A composited screen is required")
        measured=measure(im.convert("RGB"),args.density)
    if not args.reference:
        print(json.dumps(measured,indent=2))
        return 0
    ref=json.loads(args.reference.read_text(encoding="utf8"))
    if measured.keys()!=ref["geometry_dp"].keys(): raise ValueError("Reference feature inventory differs")
    passed=True
    for key,value in measured.items():
        delta=value-ref["geometry_dp"][key]
        ok=abs(delta)<=ref["tolerance_dp"]
        passed &= ok
        print(f"{'PASS' if ok else 'FAIL'} {key}: {value:.3f} dp, delta {delta:+.3f} dp")
    return 0 if passed else 1


if __name__=="__main__":
    raise SystemExit(main())
