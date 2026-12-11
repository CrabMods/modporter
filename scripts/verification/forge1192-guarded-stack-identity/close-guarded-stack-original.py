"""Emit the selected original compiler classpath, never a game runtime classpath."""
import hashlib
import sys
from pathlib import Path

if len(sys.argv) != 4:
    raise SystemExit("usage: close-guarded-stack-original.py STOCK_47.3_INSTALL NAMED_JAR FRESH_TSV")
stock, named, out = (Path(x).resolve() for x in sys.argv[1:])
lib = stock / "libraries"
skip = {
    lib / "net/minecraft/server/1.20.1-20230612.114412/server-1.20.1-20230612.114412-srg.jar",
    lib / "net/minecraftforge/forge/1.20.1-47.3.0/forge-1.20.1-47.3.0-server.jar",
    lib / "net/minecraftforge/forge/1.20.1-47.3.0/forge-1.20.1-47.3.0-universal.jar",
}

def sha(file):
    with file.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

assert sha(named) == "524ec8f803eeb9997860e82ac234a65714845bdccf73ad59626cf9ae2fa0eaef"
all_jars = set(lib.rglob("*.jar"))
assert skip <= all_jars
inputs = [named, *sorted(all_jars - skip)]
assert len(inputs) == 94 and all(x.is_file() and x.resolve() == x for x in inputs)
with out.open("x", encoding="utf8") as stream:
    for path in inputs:
        print(sha(path), path, sep="\t", file=stream)
