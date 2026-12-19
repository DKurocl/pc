"""Extract measured startup medians and per-journey CPU frame P95 from AndroidX output."""
import argparse
import json
import math
from pathlib import Path

def read_result(folder):
    scores={}
    for f in folder.rglob("*benchmarkData.json"):
        for b in json.loads(f.read_text())["benchmarks"]:
            name=b["name"].split("[")[0]
            if name=="coldStart":
                value=b["metrics"]["timeToInitialDisplayMs"]["median"]
            elif name in {"scroll","tab","sheet","page"}:
                value=b["sampledMetrics"]["frameDurationCpuMs"]["P95"]
            else: continue
            if name in scores and scores[name]!=value: raise ValueError("Duplicate "+name)
            if not math.isfinite(value) or value<=0: raise ValueError(name)
            scores[name]=value
    if set(scores)!={"coldStart","scroll","tab","sheet","page"}: raise ValueError(f"Incomplete measurements: {scores}")
    return scores

if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("folder",type=Path);p.add_argument("output",type=Path);p.add_argument("--main",type=Path)
    a=p.parse_args();actual=read_result(a.folder)
    a.output.write_text(json.dumps(actual,indent=2)+"\n")
    print("measured ms",actual)
    if a.main:
        base=json.loads(a.main.read_text())
        ratios={k:actual[k]/base[k] for k in actual}
        print("computed candidate/main ratios",ratios)
        if any(v>1.15 for v in ratios.values()): raise SystemExit("Regression exceeds 15 percent")
    else: print("Bootstrap: no prior main measurement; regression comparison was not run.")
