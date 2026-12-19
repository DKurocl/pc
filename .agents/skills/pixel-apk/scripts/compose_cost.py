"""Report unstable public composable parameters from Compose compiler reports."""
import argparse
import re
from pathlib import Path

def findings(root):
    files = sorted(root.rglob("*-composables.txt"))
    if not files:
        raise ValueError("Missing compiler composable reports: " + str(root))
    issues = set()
    for file in files:
        owner = None
        for line in file.read_text().splitlines():
            match = re.search(r"\bfun ([\w.]+)\(", line)
            if match:
                owner = match[1]
            elif owner and (m := re.match(r"\s*unstable (\w+):", line)):
                issues.add(f"{owner}.{m[1]}")
            if line.strip() == ")":
                owner = None
    return sorted(issues)

if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("reports",type=Path)
    parser.add_argument("--baseline",type=Path)
    args=parser.parse_args()
    result=findings(args.reports)
    print("Compiler-reported unstable parameters:", *result, sep="\n")
    allowed=set(args.baseline.read_text().splitlines()) if args.baseline else set()
    if set(result)-allowed: raise SystemExit(1)
