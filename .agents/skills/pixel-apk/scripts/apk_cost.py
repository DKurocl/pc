"""Gate the actual unsigned release APK against the measured Design Lab reference."""
import argparse
import json
from pathlib import Path
import zipfile

def check(apk):
    ref=json.loads((Path(__file__).resolve().parents[1]/"references/apk-budget.json").read_text())
    with zipfile.ZipFile(apk) as archive:
        if archive.testzip() or not {"classes.dex","resources.arsc"} <= set(archive.namelist()):
            raise ValueError("Invalid release APK")
    actual=apk.stat().st_size
    limit=ref["computed_max_bytes"]
    print(f"measured release bytes={actual}, computed limit={limit}, difference={actual-limit}")
    if actual>limit: raise SystemExit(1)

if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("apk",type=Path)
    check(p.parse_args().apk)
