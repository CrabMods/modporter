#!/usr/bin/env python3
"""Audit the opt-in Blocks catalogue from the exact native compilers and published mappings.

Read-only. No game bootstrap, class execution, network requests or SDK rewriting.
Run with Python 3.9+ and the JDK 17 javap. See docs/forge189-to-1122-stock-blocks-cohort.md.
"""
import argparse
import csv
import hashlib
from pathlib import Path
import re
import subprocess
import zipfile

OWNER = "net/minecraft/init/Blocks"
SOURCE = (Path(__file__).resolve().parent.parent / "backends/forge-1.8.9-to-1.12.2/src/main/kotlin"
          / "com/modporter/rules/forge189to1122/ForgeTypedStockBlocksCohortPass.kt")
PINS = {
    "old": "0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192",
    "target": "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec",
    "stable": "a8486671a5e85153773eaac313f8babd1913b41524b45e92d42e6cf019e658eb",
    "config": "e2ddd3a7bb65618ad0de1d8fc0334527e5c346180300d94bfc7d3727b1976b42",
    "snapshot": "b346508f8d25e7b2bcf7484b3b1d2e549be1b8e1ba477665153ea64fd138f50c",
}


def check(condition, message):
    if not condition:
        raise ValueError(message)


def lines(archive, name):
    with zipfile.ZipFile(archive) as inp:
        return inp.read(name).decode("utf-8").splitlines()


def field_maps(args):
    old_pairs = re.findall(r"^FD: " + OWNER + r"/(\w+) " + OWNER + r"/(field_\w+)$",
                           args.stable.read_text(encoding="utf-8"), re.M)
    old = dict(old_pairs)
    check(len(old_pairs) == len(old) == len(set(old.values())) == 198, "Non-unique stable_22 fields")
    names = {r["searge"]: r["name"] for r in csv.DictReader(lines(args.snapshot, "fields.csv"))}
    in_owner = False
    target = {}
    for row in lines(args.config, "config/joined.tsrg"):
        if not row.startswith("\t"):
            in_owner = row.split(" ")[-1] == OWNER
        elif in_owner and len(row.split()) == 2:
            srg = row.split()[-1]
            check(srg not in target, "Duplicate target SRG: " + srg)
            target[srg] = names.get(srg, srg)
    check(len(target) == len(set(target.values())) == 255, "Ambiguous named target fields")
    return old, target


def native_fields(javap, sdk):
    raw = subprocess.check_output([javap, "-J-Duser.language=en", "-J-Duser.country=US",
                                   "-classpath", sdk, "-p", "-s", "-c", OWNER.replace("/", ".")],
                                  encoding="utf-8")
    declarations = {field: kind for kind, field in re.findall(
        r"^  public static final net\.minecraft\.block\.(\w+) (\w+);\n"
        r"    descriptor: Lnet/minecraft/block/\1;$", raw, re.M)}
    body = raw.split("  static {};")
    check(len(body) == 2, "Missing or ambiguous class initializer")
    code = []
    for row in body[1].splitlines():
        insn = re.fullmatch(r"\s*\d+:\s+(\w+)(?:\s+[^/]*)?(?:// (.*))?", row)
        if insn:
            code.append(insn.groups())
        elif re.match(r"\s*\d+:", row):
            raise ValueError("Unrecognized instruction: " + row)
    fields = {}
    for i, (op, arg) in enumerate(code):
        if op != "putstatic" or arg == "Field CACHE:Ljava/util/Set;":
            continue
        match = re.fullmatch(r"Field (\w+):Lnet/minecraft/block/(\w+);", arg)
        check(match is not None, "Unrecognized static write: " + arg)
        field, kind = match.groups()
        check(field not in fields and declarations.get(field) == kind, "Unexpected declaration: " + field)
        j = i - 1
        if code[j][0] == "checkcast":
            check(code[j][1] == "class net/minecraft/block/" + kind, "Wrong cast: " + field)
            j -= 1
        else:
            check(kind == "Block", "Missing subtype cast: " + field)
        check(j >= 1 and code[j] == ("invokestatic", "Method getRegisteredBlock:"
                                      "(Ljava/lang/String;)Lnet/minecraft/block/Block;"),
              "Unrecognized lookup: " + field)
        ldc, literal = code[j - 1]
        check(ldc in ("ldc", "ldc_w") and literal.startswith("String "), "No literal key: " + field)
        fields[field] = (kind, literal[7:])
    check(set(declarations) == set(fields), "Declared fields and initialized fields differ")
    return fields


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in PINS:
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--javap", default="javap")
    args = parser.parse_args()
    for name, pin in PINS.items():
        check(hashlib.sha256(getattr(args, name).read_bytes()).hexdigest() == pin, "Wrong input: " + name)
    stable, snapshot = field_maps(args)
    old = native_fields(args.javap, args.old)
    target = native_fields(args.javap, args.target)
    check(set(old) == set(stable) and len(target) == 254, "Unexpected native owner inventory")
    accepted, held, widened = [], set(), []
    for before, (kind, key) in sorted(old.items()):
        srg = stable[before]
        after = snapshot[srg]
        if target[after] == (kind, key):
            accepted.append(" ".join((before, after, kind, srg, key)))
        else:
            check(kind == "Block" and target[after] == ("BlockDoor", key), "Unexpected drift: " + before)
            held.add(before)
            widened.append(" ".join((before, after, srg, key)))
    source = SOURCE.read_text(encoding="utf-8")
    table = source.split('private val data = """', 1)[1].split('""".trimIndent()', 1)[0]
    doors = source.split("private val changedDoors = setOf(", 1)[1].split(")", 1)[0]
    check([s.strip() for s in table.splitlines() if s.strip()] == accepted, "Production field table differs")
    check(set(re.findall(r'"(\w+)"', doors)) == held, "Production held set differs")
    check((len(accepted), len(held)) == (191, 7), "Unexpected result")
    specialized = SOURCE.with_name("ForgeTypedDoorReads.kt").read_text(encoding="utf-8")
    projected = specialized.split('internal val data = """', 1)[1].split('""".trimIndent()', 1)[0]
    check([s.strip() for s in projected.splitlines() if s.strip()] == widened,
          "Production door projection differs from native selectors")
    print("Verified native Blocks: 198 old, 254 target, 191 exact selections, 7 descriptor changes held by v2.")
    print("Verified narrow door table (not consumer eligibility):",
          hashlib.sha256(("\n".join(widened) + "\n").encode()).hexdigest())
    print("Rows SHA-256:", hashlib.sha256(("\n".join(accepted) + "\n").encode()).hexdigest())


if __name__ == "__main__":
    main()
