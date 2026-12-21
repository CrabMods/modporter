#!/usr/bin/env python3
"""Build the offline unpatched MCP 20210309 geometry controls. This is not ForgeGradle."""
import argparse
import csv
import hashlib
import io
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile


INPUTS = {
    "client": "00b5ebbc33e95ea88c1ab80601599c9827e9aa861d93ccc2cfcbbfd996e86263",
    "server": "58f329c7d2696526f948470aa6fd0b45545039b64cb75015e64c12194b373da6",
    "config": "80216a0f4ae79d81a5e11ceccaa97582a1f6a2cf079b7703b88a99a26547b342",
    "snapshot": "10f594cba619b5380e78886adfa9c5dc453106abb7ab0f19db9ee320b3cd57e7",
    "renamer": "9b3e6709f542915a91b784068591159430d4e1ab8d6e35dfd9a1d69545f16682",
}
OUTPUTS = {
    "stock.tsrg": "8764f68f7dd88cd31c6c4ebff1d01bc2ce75da975569ccc7b57cfbe774e8bb50",
    "client-stock.jar": "b4905b126c0ed1ef97b2f1f92ed48af00c2c157b5c740f4531b617d4d558ce48",
    "server-stock.jar": "a886f3e7f1403de0d017109188430e70400d03a32e8256c6ffc80945de05f4d5",
}


def check(file, expected):
    digest = hashlib.sha256(file.read_bytes()).hexdigest()
    if digest != expected:
        raise ValueError(f"Different input or projection: {file} {digest}")
    print(digest, file.name)


def mapping(config, snapshot):
    names = {}
    with ZipFile(snapshot) as archive:
        for kind in ("methods", "fields"):
            data = archive.read(kind + ".csv").decode("utf-8")
            for row in csv.DictReader(io.StringIO(data)):
                if names.setdefault(row["searge"], row["name"]) != row["name"]:
                    raise ValueError("Duplicate, conflicting MCP entry")
    with ZipFile(config) as archive:
        rows = archive.read("config/joined.tsrg").decode("utf-8").splitlines()
    result = []
    for row in rows:
        if row.startswith("\t"):
            start, member = row.rsplit(" ", 1)
            row = start + " " + names.get(member, member)
        result.append(row)
    data = ("\n".join(result) + "\n").encode("utf-8")
    if hashlib.sha256(data).hexdigest() != OUTPUTS["stock.tsrg"]:
        raise ValueError("Mapping projection differs")
    return data


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in INPUTS:
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--java", type=Path, help="Temurin 8u514-b01 java executable")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--verify-only", action="store_true", help="Verify receipts without re-running the renamer")
    args = parser.parse_args()
    for name, digest in INPUTS.items():
        check(getattr(args, name), digest)
    data = mapping(args.config, args.snapshot)
    if args.verify_only:
        for name, digest in OUTPUTS.items():
            check(args.out / name, digest)
        return
    if args.java is None or not args.java.is_file() or args.out.exists() or args.out.is_symlink():
        parser.error("Supply --java and a new --out directory")
    with TemporaryDirectory(dir=args.out.parent) as temporary:
        dest = Path(temporary) / "projection"
        dest.mkdir()
        tsrg = dest / "stock.tsrg"
        tsrg.write_bytes(data)
        for side, heap in (("client", 430), ("server", 820)):
            target = dest / (side + "-stock.jar")
            subprocess.run([str(args.java.resolve()), "-XX:ActiveProcessorCount=1", "-XX:+UseSerialGC",
                            f"-Xmx{heap}m", "-jar", str(args.renamer), "--threads", "1",
                            "--input", str(getattr(args, side)), "--map", str(tsrg),
                            "--output", str(target), "--strip-sigs"], check=True)
        for name, digest in INPUTS.items():
            check(getattr(args, name), digest)
        for name, digest in OUTPUTS.items():
            check(dest / name, digest)
        dest.rename(args.out)


if __name__ == "__main__":
    main()
