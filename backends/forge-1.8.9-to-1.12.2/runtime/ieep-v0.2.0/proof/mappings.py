#!/usr/bin/env python3
"""Resolve only the ten MCP/SRG members referenced by this isolated consumer."""
import argparse
import csv
import hashlib
import io
from pathlib import Path
import re
from zipfile import ZipFile


def resource(file, expected, name):
    data = file.read_bytes()
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError(f"Unexpected input: {file.name}")
    with ZipFile(io.BytesIO(data)) as zip_file:
        return zip_file.read(name).decode()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("config", type=Path)
    parser.add_argument("snapshot", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    config = resource(args.config, "e2ddd3a7bb65618ad0de1d8fc0334527e5c346180300d94bfc7d3727b1976b42",
                      "config/joined.tsrg")
    methods = resource(args.snapshot, "b346508f8d25e7b2bcf7484b3b1d2e549be1b8e1ba477665153ea64fd138f50c",
                       "methods.csv")
    named = {row["searge"]: row["name"] for row in csv.DictReader(io.StringIO(methods))}
    classes = {row.split()[0]: row.split()[1] for row in config.splitlines() if not row.startswith("\t")}
    entity = "net/minecraft/entity/Entity"
    world = "net/minecraft/world/World"
    wanted = {
        entity: {"entityInit", "readEntityFromNBT", "writeEntityToNBT", "readFromNBT", "writeToNBT"},
        world: {"createChunkProvider", "isChunkLoaded"},
        "net/minecraft/init/Bootstrap": {"register"},
        "net/minecraft/nbt/NBTTagCompound": {"setInteger", "getInteger"},
    }
    owner_map = {entity: "sample/Consumer$Actor", world: "check/entry/LoaderEntry$NoChunks"}
    entries = []
    current = None
    for row in config.splitlines():
        words = row.split()
        if not row.startswith("\t"):
            current = words[1]
        elif len(words) == 3 and current in wanted and named.get(words[2]) in wanted[current]:
            desc = re.sub("L([^;]+);", lambda m: "L" + classes.get(m[1], m[1]) + ";", words[1])
            entries.append((owner_map.get(current, current), named[words[2]], desc, words[2]))
    encoded = "".join(" ".join(item) + "\n" for item in sorted(entries)).encode()
    if hashlib.sha256(encoded).hexdigest() != "ee50bd719f85c31d1cb16e3eda7fa3741fd48ededd72c2b8f3c35cc5574ba36e":
        raise ValueError("Unexpected fixture member mapping")
    with args.output.open("xb") as target:
        target.write(encoded)


if __name__ == "__main__":
    main()
