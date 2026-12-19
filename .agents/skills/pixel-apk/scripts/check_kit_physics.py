"""Check that authored motion uses the documented FamilyMotion registry."""
import argparse
from pathlib import Path
import re
from check_motion import tokens

BUILDERS = {"spring", "CubicBezierEasing", "PathInterpolator", "SpringSpec", "FloatSpringSpec", "SpringForce"}
TIMED = {"tween", "keyframes", "delay", "setDuration", "setStartDelay", "postDelayed", "TweenSpec", "snap"}
DURATION = re.compile(r"(?:duration(?:Ms|Millis)?|startDelay|delayMillis|onMs|offMs)", re.I)

def findings(source):
    seq, _ = tokens(source)
    for i, (name, line) in enumerate(seq[:-1]):
        j = i + 1
        if seq[j][0] == "<":
            while j < len(seq) and seq[j][0] not in {">", "("}: j += 1
            if j < len(seq) and seq[j][0] == ">": j += 1
        if j >= len(seq): continue
        if DURATION.fullmatch(name):
            k=j
            if seq[k][0] == ":":
                k+=2
            if k+1 < len(seq) and seq[k][0] == "=" and seq[k+1][0].isdigit():
                yield line, name
        if name not in BUILDERS | TIMED or seq[j][0] != "(": continue
        if i and seq[i-1][0] in {"fun","import"}: continue
        if name in BUILDERS:
            yield line, name
            continue
        depth=1
        for value,_ in seq[j+1:]:
            if value == "(":depth+=1
            if value == ")":depth-=1
            if not depth:break
            if value.isdigit():
                yield line,name
                break

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kit",type=Path,default=Path(__file__).resolve().parents[1]/"assets/family-kit")
    args=parser.parse_args()
    folder=args.kit/"src/main/kotlin/ua/olex/family"
    if not (folder/"FamilyMotion.kt").is_file():raise SystemExit("Missing FamilyMotion registry")
    issues=[(p.name,line,name) for p in sorted(folder.rglob("*.kt"))
            if p != folder/"FamilyMotion.kt" for line,name in findings(p.read_text(encoding="utf8"))]
    for name,line,item in issues:print(f"{name}:{line} move {item} to FamilyMotion")
    print(f"{len(issues)} unregistered motion constructors or timing literals")
    return int(bool(issues))

if __name__=="__main__":raise SystemExit(main())
