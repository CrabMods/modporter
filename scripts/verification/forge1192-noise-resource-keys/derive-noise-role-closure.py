#!/usr/bin/env python3
"""Materialize only the four provider-owned declaration classes used by this profile."""
from hashlib import sha256
from pathlib import Path
from sys import argv
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

source, destination = map(Path, argv[1:])
expected = "cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2"
with source.open("rb") as f:
    digest = sha256()
    while chunk := f.read(1024 * 1024):
        digest.update(chunk)
if digest.hexdigest() != expected:
    raise ValueError("wrong official 1.20.1 server SRG artifact")
root = "net/minecraft/world/level/levelgen/"
entries = ["DensityFunction.class", "NoiseGeneratorSettings.class", "synth/NormalNoise$NoiseParameters.class", "synth/NormalNoise.class"]
with ZipFile(source) as native, ZipFile(destination, "x") as result:
    for suffix in entries:
        name = root + suffix
        member = native.getinfo(name)
        if not 0 < member.file_size < 125000:
            raise ValueError("invalid native declaration bound")
        result.writestr(ZipInfo(name, (1980, 1, 1, 0, 0, 0)), native.read(member), compress_type=ZIP_DEFLATED)
print(sha256(destination.read_bytes()).hexdigest(), destination.stat().st_size)
