"""Compute startup median and CPU frame P95 across repeated Macrobenchmark suites."""
import argparse
import json
import math
from pathlib import Path

JOURNEYS = ("coldStart", "scroll", "tab", "sheet", "page")


def percentile(samples, fraction):
    ordered = sorted(samples)
    index = (len(ordered) - 1) * fraction
    low = math.floor(index)
    return ordered[low] + (ordered[math.ceil(index)] - ordered[low]) * (index - low)


def summarize(files):
    pooled = {key: [] for key in JOURNEYS}
    for file in files:
        found = set()
        for bench in json.loads(file.read_text())["benchmarks"]:
            name = bench["name"].split("[")[0]
            if name not in pooled:
                continue
            if name in found:
                raise ValueError(f"{file}: duplicate {name}")
            found.add(name)
            if name == "coldStart":
                samples = bench["metrics"]["timeToInitialDisplayMs"]["runs"]
            else:
                frames = bench["sampledMetrics"]["frameDurationCpuMs"]["runs"]
                if not frames or not all(frames):
                    raise ValueError(f"{file}: empty frame iteration for {name}")
                samples = [value for iteration in frames for value in iteration]
            if not samples or any(not math.isfinite(x) or x <= 0 for x in samples):
                raise ValueError(f"{file}: invalid {name} samples")
            pooled[name].extend(samples)
        if found != set(JOURNEYS):
            raise ValueError(f"{file}: missing {set(JOURNEYS) - found}")
    return {k: percentile(v, 0.5 if k == "coldStart" else 0.95) for k, v in pooled.items()}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("evidence", type=Path)
    parser.add_argument("--paired", action="store_true")
    args = parser.parse_args()
    root = args.evidence
    candidate = [root / "candidate-1-benchmarkData.json"]
    if args.paired:
        candidate.append(root / "candidate-2-benchmarkData.json")
    scores = summarize(candidate)
    (root / "metrics.json").write_text(json.dumps(scores, indent=2) + "\n")
    print("measured candidate ms", scores)
    if args.paired:
        reference = summarize([root / f"main-{n}-benchmarkData.json" for n in (1, 2)])
        ratios = {key: scores[key] / reference[key] for key in JOURNEYS}
        print("measured same-device main ms", reference)
        print("computed candidate/main ratios", ratios)
        (root / "comparison.json").write_text(json.dumps({"main": reference, "candidate": scores,
                                                          "ratios": ratios}, indent=2) + "\n")
        if any(v > 1.15 for v in ratios.values()):
            raise SystemExit("Regression exceeds 15 percent")
    else:
        print("No measured main revision for this app; regression comparison was not run.")


if __name__ == "__main__":
    main()
