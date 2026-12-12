"""Extract seven proof-only call sites from the same authentic MCP archives as build.py."""
from argparse import ArgumentParser
import csv
from hashlib import sha256
from io import StringIO
from pathlib import Path
import re
from zipfile import ZipFile

MCP = "b346508f8d25e7b2bcf7484b3b1d2e549be1b8e1ba477665153ea64fd138f50c"
CONFIG = "e2ddd3a7bb65618ad0de1d8fc0334527e5c346180300d94bfc7d3727b1976b42"
BINDINGS = "06cc88491236f5e98131196e01b76d578573df194043c679724ecd5c14a5eb22"


def extract(fields, config):
    for file, expected in ((fields, MCP), (config, CONFIG)):
        if sha256(file.read_bytes()).hexdigest() != expected:
            raise ValueError("Not the pinned MCP input")
    with ZipFile(fields) as z:
        names = {
            r["searge"]: r["name"]
            for member in ("fields.csv", "methods.csv")
            for r in csv.DictReader(StringIO(z.read(member).decode("utf-8")))
        }
    with ZipFile(config) as z:
        lines = z.read("config/joined.tsrg").decode("utf-8").splitlines()
    classes = dict(line.split() for line in lines if not line.startswith("\t"))
    wanted = {
        "net/minecraft/init/Bootstrap": {"register"},
        "net/minecraft/init/Items": {"COAL", "DYE"},
        "net/minecraft/item/ItemStack": {"getAnimationsToGo", "setAnimationsToGo", "getCount", "splitStack"},
    }
    owner = None
    data = []
    for line in lines:
        cols = line.split()
        if not line.startswith("\t"):
            owner = cols[1]
            continue
        name = names.get(cols[-1])
        if name not in wanted.get(owner, ()):
            continue
        desc = "Lnet/minecraft/item/Item;" if len(cols) == 2 else re.sub(
            r"L([^;]+);", lambda m: "L" + classes.get(m[1], m[1]) + ";", cols[1])
        data.append(" ".join((owner, name, desc, cols[-1])))
    result = ("\n".join(sorted(data)) + "\n").encode("ascii")
    if len(data) != 7 or sha256(result).hexdigest() != BINDINGS:
        raise ValueError("Wrong or ambiguous proof mappings")
    return result


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    for key in ("mcp", "tsrg", "output"):
        parser.add_argument("--" + key, required=True, type=Path)
    args = parser.parse_args()
    data = extract(args.mcp, args.tsrg)
    with args.output.open("xb") as out:
        out.write(data)
