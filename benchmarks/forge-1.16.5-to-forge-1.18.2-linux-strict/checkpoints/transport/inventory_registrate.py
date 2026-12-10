#!/usr/bin/env python3
"""List conservative direct object-literal field initializers in an exact mod JAR.

This is a static ABI fixture, not a runtime registry enumeration.
Helper-based registrations, late setup and data/codec-driven entries may not appear.
"""
import argparse
import json
import pathlib
import re
import subprocess
import zipfile

from compare_release_to_donor import RELEASE_SHA, require_sha

BYTECODE = re.compile(r"^\s*\d+:\s+(\w+)\s*(.*?)\s*$")
OBJECT_NAME = re.compile(r"\bString ([a-z0-9_./:-]+)$")
OBJECT_CALL = re.compile(r"\.(?:object):\(Ljava/lang/String;\)L")
FIELD = re.compile(r"\bField (?:[\w/$]+\.)?([\w$]+):([^ ]+)")
METHOD = re.compile(r"\bMethod ([\w/$]+)\.([\w$]+):")

def entries(bytecode):
    in_static = False
    last_name, name, methods = None, None, []
    for line in bytecode.splitlines():
        if line.strip() == "static {};":
            in_static = True
        if not in_static:
            continue
        code = BYTECODE.match(line)
        if not code:
            if line.startswith("  ") and line.strip().endswith(";") and not line.startswith("   ") and line.strip() != "static {};":
                break
            continue
        op, operand = code.groups()
        literal = OBJECT_NAME.search(operand) if op in ("ldc", "ldc_w") else None
        if op.startswith("invoke"):
            if last_name and OBJECT_CALL.search(operand):
                name, methods = last_name, []
            elif name:
                called = METHOD.search(operand)
                if called:
                    methods.append(".".join(called.groups()))
        last_name = literal[1] if literal else None
        if op == "putstatic":
            fld = FIELD.search(operand)
            if name and fld and any(m.endswith((".register", ".simple")) for m in methods):
                yield {"field": fld[1], "descriptor": fld[2], "literal_id": name,
                       "builder_calls": methods}
            name, methods = None, []

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("release", type=pathlib.Path)
    parser.add_argument("--javap", required=True)
    parser.add_argument("--package", required=True)
    args = parser.parse_args()
    require_sha(args.release, RELEASE_SHA)
    prefix = args.package.replace(".", "/") + "/"
    with zipfile.ZipFile(args.release) as f:
        names = sorted(n[:-6].replace("/", ".") for n in f.namelist()
                       if n.startswith(prefix) and n.endswith(".class") and "$" not in n)
    if not names:
        raise ValueError(f"no compiled classes under {args.package}")
    result = {}
    for n in names:
        code = subprocess.run([args.javap, "-p", "-c", "-classpath", str(args.release), n],
                              check=True, text=True, capture_output=True).stdout
        rows = list(entries(code))
        if rows:
            result[n] = rows
    if not result:
        raise ValueError("pinned input produced no direct Registrate field initializers")
    print(json.dumps({"status": "STATIC_EVIDENCE_ONLY", "release_sha256": RELEASE_SHA,
                      "classes_examined": len(names), "classes_matched": len(result),
                      "records": sum(map(len, result.values())), "classes": result},
                     indent=2, sort_keys=True))

if __name__ == "__main__":
    main()
