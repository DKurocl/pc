"""Report screen-level Kotlin motion and controls. Use --strict for an exit gate."""
import argparse
from collections import defaultdict
import os
from pathlib import Path
import re
import sys

MESSAGES = {
    "MOT-1":"Use a kit part. If none fits, add it to the kit first.",
    "MOT-2":"Use PageHost for navigation, LoadHost for arriving data and FamilyFab for the FAB.",
    "MOT-3":"Reserve the final size so a change does not move neighbouring content.",
    "MOT-4":"An empty initial value can show Empty before a result. Start in Loading with LoadHost.",
    "MOT-5":"Use SwitchRow, FamilyButton or a full page as specified by FAMILY-STYLE.",
}
RULES = {name:rule for rule,names in {
    "MOT-1":"tween spring keyframes snap",
    "MOT-2":"AnimatedContent Crossfade AnimatedVisibility",
    "MOT-3":"animateContentSize animateDpAsState",
    "MOT-4":"collectAsState stateIn mutableStateOf",
    "MOT-5":"Switch Button OutlinedButton FilledTonalButton TextButton ModalBottomSheet BottomSheetScaffold",
}.items() for name in names.split()}
LEX = re.compile(r'//[^\n]*|/\*|"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|[A-Za-z_][\w]*|\S')
ALLOW = re.compile(r'(?://\s*)family-allow:\s*(MOT-[1-5])\s+(\S[^\n]*?)(?=\s*//\s*family-allow:|$)')


def tokens(text):
    """Drop strings and nested block comments without changing source line numbers."""
    output=[]
    allows=defaultdict(set)
    pos=0
    line=1
    while match:=LEX.search(text,pos):
        line+=text.count("\n",pos,match.start())
        value=match[0]
        end=match.end()
        if value=="/*":
            depth=1
            for marker in re.finditer(r'/\*|\*/',text[end:]):
                depth+=1 if marker[0]=="/*" else -1
                if not depth:
                    end+=marker.end()
                    break
            else: end=len(text)
        elif value.startswith("//"):
            for directive in ALLOW.finditer(value): allows[line].add(directive[1])
        elif value.startswith(('"',"'")):
            output.append(("<literal>",line))
        else: output.append((value,line))
        line+=text.count("\n",match.start(),end)
        pos=end
    return output,allows


def initial_empty(name,seq,start):
    args=[[]]
    stack=[]
    for token,_ in seq[start+1:]:
        if token==")" and not stack: break
        if token=="," and not stack:
            args.append([])
            continue
        args[-1].append(token)
        if token in ("(","{","[","<"): stack.append(token)
        elif token in (")","}","]",">") and stack: stack.pop()
    for index,arg in enumerate(args):
        if "=" in arg[:2]:
            if arg[0] not in ("initial","initialValue","value"): continue
            value=arg[2:]
        elif index==(2 if name=="stateIn" else 0): value=arg
        else: continue
        expr="".join(value)
        if re.fullmatch(r"(?:kotlin\.collections\.)?emptyList(?:<[^()]+>)?\(\)",expr) or (name=="stateIn" and expr=="null"):
            return True
    return False


def scan_text(text):
    seq,allows=tokens(text)
    for i,(name,line) in enumerate(seq[:-1]):
        rule=RULES.get(name)
        if not rule or (i and seq[i-1][0]=="fun"): continue
        j=i+1
        if seq[j][0]=="<":
            depth=1
            j+=1
            while j<len(seq) and depth:
                depth+=(seq[j][0]=="<")-(seq[j][0]==">")
                j+=1
        if j>=len(seq) or seq[j][0] not in ("(","{"): continue
        if rule=="MOT-4" and not initial_empty(name,seq,j): continue
        if rule in allows[line] or rule in allows[line-1]: continue
        yield line,rule,MESSAGES[rule]


def scan(root):
    if not root.is_dir(): raise ValueError(f"Missing repository: {root}")
    for parent,dirs,names in os.walk(root):
        dirs[:]=sorted(d for d in dirs if not d.startswith(".") and d not in ("build","family","test","tests","androidTest","testFixtures","benchmark")
                       and not d.startswith(("androidTest","testDebug","testRelease")))
        for name in sorted(names):
            if name.endswith(".kt"):
                p=Path(parent)/name
                for line,rule,message in scan_text(p.read_text(encoding="utf8")):
                    yield p.relative_to(root).as_posix(),line,rule,message


def main(argv=None):
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("repo",type=Path)
    parser.add_argument("--strict",action="store_true")
    args=parser.parse_args(argv)
    try: hits=list(scan(args.repo))
    except (OSError,UnicodeError,ValueError) as exc:
        print(exc,file=sys.stderr)
        return 2
    for file,line,rule,message in hits: print(f"{file}:{line} {rule} {message}")
    print(f"{len(hits)} findings")
    return int(args.strict and bool(hits))


if __name__=="__main__":
    sys.exit(main())
