#!/usr/bin/env python3
"""Rebuild the reviewed Registrate 1.19 compiler artifact; no dependency downloads."""
from pathlib import Path
import hashlib, subprocess, sys, zipfile

if len(sys.argv)!=8:
    raise SystemExit("usage: <new output jar> <jdk17 java> <FART all jar> <original Registrate jar> <SRG-to-official TSRG> <Forge universal jar> <Minecraft joined SRG jar>")
output, java, fart, publisher, mapping, forge, minecraft = (Path(p).resolve() for p in sys.argv[1:])
pins={
    fart:"c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679",
    publisher:"138ae96c73ce9d73521a773c79f5376201ea363037365d0d6cf8e2fa67f339a2",
    mapping:"4b72682ab9e3b4e1caecdfb1805804cf746579192bae91a82f35ac8e21c8ed51",
    forge:"a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75",
    minecraft:"81e0cd298805651b982b3db3e024b22692b1d4ec426eeafb3e8bdb03f0be08e9",
}

def sha(p):
    with p.open("rb") as f:
        return hashlib.file_digest(f,"sha256").hexdigest()

if output.exists() or not output.parent.is_dir() or not java.is_file():
    raise SystemExit("Specify an unused output and a JDK 17 java executable")
for p,pin in pins.items():
    if not p.is_file() or sha(p)!=pin:
        raise SystemExit(f"Publisher/derived input does not match reviewed SHA-256: {p}")
subprocess.run([str(java),"-Xmx340m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-jar",str(fart),
    "--input",str(publisher),"--output",str(output),"--map",str(mapping),"--threads","1",
    "--lib",str(forge),"--lib",str(minecraft)],check=True,timeout=100)
expected="b63fc673560f464e3bbb4bea8030efbea3ab0320f403ae9ffc97800e1bb7988e"
with zipfile.ZipFile(output) as z:
    if z.testzip() is not None or b"FMLModType: GAMELIBRARY" not in z.read("META-INF/MANIFEST.MF"):
        raise SystemExit("Not a valid compiled Registrate game library")
if sha(output)!=expected:
    raise SystemExit("Producer output is not the reviewed named artifact; do not authorize it")
print(expected,output)
