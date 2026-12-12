#!/usr/bin/env python3
"""Check the real caller separately from the block-key bridge. Strict by default."""
import argparse
from hashlib import sha256
from pathlib import Path

STAGES = ["PREINITIALIZATION", "INITIALIZATION", "POSTINITIALIZATION", "AVAILABLE"]


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def check(path):
    raw = path.read_bytes()
    lines = raw.decode("utf-8").splitlines()
    require(len(lines) == 7745, "wrong row count")
    for phase, label in enumerate(STAGES):
        section = lines[phase*106:(phase+1)*106]
        require(section[0] == label and section[-1] == "orphan=NULL:null", label + " / missing reverse dereference")
        for i, locale in enumerate(("en-US", "tr-TR")):
            group = section[1+i*52:1+(i+1)*52]
            require(all(s.startswith(locale + "/") for s in group), label + " / wrong locale")
            require(group[0] == locale + "/null=NULL:null", "null input")
            require(locale + "/STONE=/false/false/0/none" in group, "unexpected uppercase lookup")
            require(any(s.startswith(locale + "/minecraft:STONE=minecraft:air/true/false/0/") for s in group),
                    "explicit missing key did not resolve to air")
    numbers = lines[424:4577]
    for i, row in enumerate(numbers, -2):
        require(row.startswith("number/" + str(i) + "="), "numeric order")
    states = lines[4577:]
    for i, row in enumerate(states):
        key, value = row.split("=", 1)
        require(key == "state/%d/%d" % divmod(i, 16), "state order")
    print(path.name, len(lines), sha256(raw).hexdigest())
    return lines


def row(block, label, input_meta, output_meta):
    key = "minecraft:" + label
    suffix = ":" + str(output_meta) if output_meta else ""
    equals = str(input_meta == output_meta).lower()
    reverse = str(not output_meta or output_meta == input_meta).lower()
    return ("state/%d/%d=%s:%d/false/true/%d/true,%s%s,%d,%s,true,%s" %
            (block, input_meta, key, input_meta, input_meta, key, suffix, output_meta, equals, reverse))


def verify(left, right, drift):
    old, target = check(left), check(right)
    expected = list(old)
    for n in range(16):
        for block, label, legacy, modern in (
            (132, "tripwire", n, n & 13),
            (137, "command_block", n & 1, ((n & 7) % 6) | (n & 8)),
        ):
            pos = 4577 + block * 16 + n
            require(old[pos] == row(block, label, n, legacy), "legacy state oracle")
            if drift:
                expected[pos] = row(block, label, n, modern)
    differences = [(n, a, b) for n, (a, b) in enumerate(zip(old, target)) if a != b]
    for n, a, b in differences:
        require(n >= 4577 and a.split(",", 1)[0] == b.split(",", 1)[0], "key projection differs")
    require(target == expected and len(differences) == (20 if drift else 0),
            str(len(differences)) + " complete caller rows differ")
    print("KEYS_MATCH", len(target), "METADATA_DIFFERENCES", len(differences),
          "FULL_CALLER_HOLD" if drift else "CAPTURED_CALLERS_EQUAL")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("old", type=Path)
    parser.add_argument("target", type=Path)
    parser.add_argument("--verify-unmigrated-metadata", action="store_true",
                        help="Require the exact 20 known metadata differences, not strict caller equality.")
    args = parser.parse_args()
    verify(args.old, args.target, args.verify_unmigrated_metadata)
