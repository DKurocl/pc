"""Summarize real Android gfxinfo frame durations; exclude flagged samples."""
import csv
import sys
from pathlib import Path

def analyze(text):
    records=[]
    for block in text.split("---PROFILEDATA---")[1::2]:
        for r in csv.DictReader(block.strip().splitlines()):
            if int(r["Flags"])==0:
                begin,end=int(r["IntendedVsync"]),int(r["FrameCompleted"])
                if 0<begin<end<2**63-1: records.append(end-begin)
    if not records: raise ValueError("No valid measured frame")
    slow=sum(v>8_300_000 for v in records)
    print(f"measured frames={len(records)} over 8.3 ms={slow}; computed fraction={slow/len(records):.4%}")
    return slow*100<=len(records)

if __name__=="__main__":
    sys.exit(not analyze(Path(sys.argv[1]).read_text(encoding="utf-8-sig")))
