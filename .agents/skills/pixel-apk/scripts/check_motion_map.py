"""Validate the portable motion map against this copy of the kit and its evidence."""
from pathlib import Path
import argparse
import re
import sys

LABELS = {"measured", "platform", "eye", "fit", "choice", "needs-measurement"}
IDS = {f"MM-{i:02}" for i in range(1,22)}
HEAD = ["id", "situation", "I said", "Google does", "label", "kit answer", "check"]
ANNOTATION = re.compile(r"// motion: (MM-\d\d) (\S+) (\S+)\s*$")
CITE = re.compile(r"(?<![\w/.-])([\w-]+\.md)#(\d+)\b")
# Ignore comments and quoted literals when resolving declarations and class scopes.
LITERALS = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*[\s\S]*?\*/|//[^\n]*')
DECL = re.compile(r"\b(?:class|interface|object|typealias|val|var|fun)\s+(?:<[^<>]+>\s*)?(?:[\w<>?]+\.)?(\w+)")
CONSTANT = re.compile(r"\s*(?:(?:internal|public|private|const|override)\s+)*val\s+\w+")


def validate(skill):
    main = skill/"assets/family-kit/src/main"
    refs = skill/"references"
    main_files = sorted(main.rglob("*.kt"))
    def code(p):
        return LITERALS.sub(" ",p.read_text(encoding="utf8"))
    names = {x for p in main_files for x in DECL.findall(code(p))}
    tests = {}
    for folder in [skill/"assets/family-kit/src/test", skill/"examples/design-lab/src/test"]:
        for p in folder.rglob("*.kt"):
            text = code(p)
            for match in re.finditer(r"\bclass\s+(\w+)[^{]*\{", text):
                depth=1
                end=match.end()
                while end<len(text) and depth:
                    depth += (text[end]=="{")-(text[end]=="}")
                    end+=1
                methods = re.findall(r"\bfun\s+(\w+)\s*\(",text[match.end():end])
                tests.setdefault(match[1],set()).update(methods)
    errors=[]
    gaps=[]
    rows={}
    def citation(file, section):
        p=refs/file
        return p.is_file() and re.search(r"^#{1,6}\s+"+re.escape(section)+r"(?:\.|\s|$)", p.read_text(encoding="utf8"),re.M)
    lines=[s for s in (refs/"motion-map.md").read_text(encoding="utf8").splitlines() if s.lstrip().startswith("|")]
    cells=[[c.strip() for c in line.strip().strip("|").split("|")] for line in lines]
    if (len(cells)<3 or cells[0]!=HEAD or len(cells[1])!=7 or
            any(not re.fullmatch(r":?-{3,}:?",c) for c in cells[1]) or any(len(row)!=7 for row in cells[2:])):
        return ["table: malformed columns or header"], []
    for id_,situation,_,google,label,answers,checks in cells[2:]:
        if id_ in rows: errors.append(f"duplicate: {id_}")
        rows[id_]=situation
        if label not in LABELS: errors.append(f"label: {id_} {label}")
        citations=CITE.findall(google)
        if label in {"measured","eye","fit"} and not citations: errors.append(f"source: {id_} lacks citation")
        for file, section in citations:
            if not citation(file, section): errors.append(f"source: {id_} {file}#{section}")
        def listed(cell,allow):
            if cell in allow: return []
            tokens = [part.strip() for part in cell.split(",")]
            if not all(re.fullmatch(r"`[A-Za-z_][\w.]*`",part) for part in tokens):
                errors.append(f"cell: {id_} {cell}")
                return []
            return [part[1:-1] for part in tokens]
        for name in listed(answers,{"none","planned:Load"}):
            if name not in names: errors.append(f"kit: {id_} {name}")
        for name in listed(checks,{"none","phone"}):
            cls,_,method=name.partition(".")
            if cls not in tests or (method and method not in tests[cls]): errors.append(f"test: {id_} {name}")
        if label=="needs-measurement" or checks=="none": gaps.append((id_,situation,label,checks))
    for id_ in sorted(IDS-rows.keys()): errors.append(f"missing: {id_}")
    for id_ in sorted(rows.keys()-IDS): errors.append(f"unexpected: {id_}")
    for p in main_files:
        lines=p.read_text(encoding="utf8").splitlines()
        for i,line in enumerate(lines):
            note=ANNOTATION.fullmatch(line.strip())
            where=f"{p.name}:{i+1}"
            if p.name=="FamilyMotion.kt" and CONSTANT.match(line) and not (i and ANNOTATION.fullmatch(lines[i-1].strip())):
                errors.append(f"constant: {where} missing label")
            if line.strip().startswith("// motion:") and not note: errors.append(f"annotation: {where}")
            if not note: continue
            row,label,source=note.groups()
            if row not in rows: errors.append(f"row: {where} {row}")
            if label not in LABELS: errors.append(f"annotation-label: {where} {label}")
            elif label in {"measured","eye","fit"}:
                ref=CITE.fullmatch(source)
                if not ref or not citation(*ref.groups()): errors.append(f"annotation-source: {where} {source}")
            elif label=="platform":
                ref = CITE.fullmatch(source)
                linked_entry = ref and ref[1] == "motion-sources.md" and citation(*ref.groups())
                if not linked_entry and not re.fullmatch(r"https?://[^\s]+",source):
                    errors.append(f"annotation-source: {where} {source}")
            elif source!="none": errors.append(f"annotation-source: {where} {source}")
    return errors,gaps


def main(argv=None):
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--skill",type=Path,default=Path(__file__).resolve().parents[1])
    parser.add_argument("--fail-on-gaps",action="store_true")
    args=parser.parse_args(argv)
    try: errors,gaps=validate(args.skill)
    except (OSError,UnicodeError) as exc:
        print(exc,file=sys.stderr)
        return 1
    for message in errors: print(message)
    print("| id | situation | label | check |\n| --- | --- | --- | --- |")
    for row in gaps: print("| "+" | ".join(row)+" |")
    return int(bool(errors) or (args.fail_on_gaps and bool(gaps)))


if __name__=="__main__":
    sys.exit(main())
