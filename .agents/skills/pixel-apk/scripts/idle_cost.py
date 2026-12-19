"""Exercise an emulator, then audit package-attributed evidence during forced idle."""
import argparse
import json
import re
import subprocess
import time
from pathlib import Path

def run(*args):
    return subprocess.check_output(args,text=True,stderr=subprocess.STDOUT,timeout=90).strip()

def traffic(body, uid):
    header = re.search(r"^\s*uid rxBytes rxPackets txBytes txPackets\s*$", body, re.M)
    if header:
        for line in body[header.end():].strip().splitlines():
            entry = re.fullmatch(r"\s*(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s*", line)
            if not entry: break
            if int(entry[1]) == uid: return tuple(map(int,entry.groups()[1:]))
        return (0,0,0,0)
    if "NetworkStatsHistory" not in body:
        raise ValueError("No UID network accounting available")
    totals = [0,0,0,0]
    selected = False
    for line in body.splitlines():
        if "ident=" in line:
            selected = bool(re.search(r"\buid="+str(uid)+r"\b.*\btag=0x0\b", line))
        elif selected:
            row = re.search(r"\brb=(\d+) rp=(\d+) tb=(\d+) tp=(\d+)",line)
            if row:
                totals = [v+int(n) for v,n in zip(totals,row.groups())]
            elif line.strip() and not line.strip().startswith("NetworkStatsHistory"): selected = False
    return tuple(totals)


def attributed_events(package,uid,before,after,rules):
    ident=re.compile(r"(?<![\w.])(?:"+re.escape(package)+r"|"+str(uid)+r"|u0a"+str(uid-10000)+r")(?![\w.])")
    events = []
    def record(kind,line):
        events.append({"kind":kind,"record":line.strip(),"allowed":any(p.search(line) for p in rules.get(kind,[]))})
    patterns = {"socket": r".+", "alarm": r"\bAlarm\{", "job": r"^\s*JOB #",
                "lock": r"\b\w*_WAKE_LOCK\b", "service": r"\bServiceRecord\{"}
    for kind,pattern in patterns.items():
        for line in after[kind].splitlines():
            if re.search(pattern,line) and ident.search(line): record(kind,line)
    ids = "(?:"+str(uid)+"|u0a"+str(uid-10000)+")"
    historic = {"alarm":"alarm", "job":"job", "lock":"wake_lock", "wakeup":"wakeupap"}
    old = set(before["wakeup"].splitlines())
    for line in after["wakeup"].splitlines():
        if line in old: continue
        for kind,tag in historic.items():
            if re.search(r"(?<![\w-])\+?"+tag+"="+ids+r"(?=[:\s]|$)",line): record(kind,line)
    previous = traffic(before["network"],uid)
    current = traffic(after["network"],uid)
    delta = [new-old for new,old in zip(current,previous)]
    if min(delta)<0: raise ValueError("UID traffic counters reset during observation")
    if any(delta):
        record("network",f"{package} rxBytes={delta[0]} rxPackets={delta[1]} txBytes={delta[2]} txPackets={delta[3]}")
    return events


def main(package,spec,out):
    if not re.fullmatch(r"[A-Za-z][\w.]*(?:\.[\w]+)+",package): raise ValueError(package)
    adb=["adb","-e","shell"]
    def shell(*args): return run(*adb,*args)
    if "1" not in (shell("getprop","ro.kernel.qemu"),shell("getprop","ro.boot.qemu")): raise ValueError("Disposable emulator required")
    record=shell("cmd","package","list","packages","-U",package)
    uid=int(re.search(r"package:"+re.escape(package)+r" uid:(\d+)(?:\s|$)",record)[1])
    out.mkdir(parents=True,exist_ok=True)
    rules={}
    for kind,pattern in re.findall(r"^Idle allowance: (alarm|job|lock|service|socket|network|wakeup) \| (.+)$",spec.read_text(),re.M):
        rules.setdefault(kind,[]).append(re.compile(pattern))
    def collect():
        dumps={k:shell("dumpsys",*v.split()) for k,v in {
            "alarm":"alarm","job":"jobscheduler","lock":"power","service":"activity services "+package,
            "network":"netstats detail","wakeup":"batterystats --history"}.items()}
        # The kernel socket tables are read as root on the disposable AOSP emulator.
        tables=[shell("cat","/proc/net/"+proto) for proto in ("tcp","tcp6","udp","udp6")]
        dumps["socket"]="\n".join(line for table in tables for line in table.splitlines()[1:] if len(line.split())>7 and line.split()[7]==str(uid))
        for label,body in dumps.items():
            if "Permission Denial" in body or "Can't find service" in body: raise RuntimeError(label+" unavailable")
        return dumps
    shell("monkey","-p",package,"1")
    time.sleep(2)
    shell("input","swipe","300","800","300","350","250")
    shell("input","keyevent","KEYCODE_HOME")
    enabled = shell("dumpsys","deviceidle","enabled","deep") == "1"
    shell("dumpsys","battery","unplug")
    try:
        if not enabled: shell("dumpsys","deviceidle","enable","deep")
        shell("input","keyevent","KEYCODE_SLEEP")
        shell("dumpsys","deviceidle","force-idle")
        if shell("dumpsys","deviceidle","get","deep")!="IDLE": raise ValueError("Doze not active")
        start=time.monotonic()
        before=collect()
        time.sleep(max(0,600-(time.monotonic()-start)))
        after=collect()
        if shell("dumpsys","deviceidle","get","deep")!="IDLE": raise ValueError("Left Doze")
        events=attributed_events(package,uid,before,after,rules)
        for label,records in (("before",before),("after",after)):
            for kind,body in records.items(): (out/(label+"-"+kind+".txt")).write_text(body)
        (out/"result.json").write_text(json.dumps({"uid":uid,"measured_elapsed_s":time.monotonic()-start,"events":events},indent=2))
        if any(not e["allowed"] for e in events): raise SystemExit("Undeclared background evidence; see result.json")
    finally:
        shell("dumpsys","deviceidle","unforce")
        if not enabled: shell("dumpsys","deviceidle","disable","deep")
        shell("dumpsys","battery","reset")
        shell("input","keyevent","KEYCODE_WAKEUP")

if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("package");p.add_argument("spec",type=Path);p.add_argument("out",type=Path)
    args=p.parse_args();main(args.package,args.spec,args.out)
