#!/usr/bin/env python3
"""Prepare the pinned named SDK and SRG mapping from verified original artifacts, offline."""
from argparse import ArgumentParser
from hashlib import sha256
import csv
import os
from pathlib import Path
import re
import sys
from shutil import copyfile
from subprocess import CalledProcessError, run
from tempfile import TemporaryDirectory
from zipfile import ZipFile

sys.dont_write_bytecode = True
from build import ASM_SHA256, HERE, MAPPINGS_SHA256, SDK_SHA256, tool_env, verified

PINS = {
    "forge": "bd8314729d787e35164476d75afb337afb9783917e4f6fa1f77f049adba22f2d",
    "server": "fe1f9274e6dad9191bf6e6e8e36ee6ebc737f373603df0946aafcded0d53167e",
    "mcp_config": "e2ddd3a7bb65618ad0de1d8fc0334527e5c346180300d94bfc7d3727b1976b42",
    "mcp_snapshot": "b346508f8d25e7b2bcf7484b3b1d2e549be1b8e1ba477665153ea64fd138f50c",
    "asm": ASM_SHA256,
    "launchwrapper": "57f402b626d16cc2705bf2a37add7adbb074f0ca3b3102fa6e23aa303dae682f",
    "lzma": "0c3085cb93c3ef95d731c274b6f2dd195aa0405fe9328d69cab7f5e899d5e124",
    "commons_io": "cc6a41dc3eaacc9e440a6bd0d2890b20d36b4ee408fe2d67122f328bb6e01581",
}

def compose(config, snapshot):
    with ZipFile(config) as source:
        lines = source.read("config/joined.tsrg").decode("utf-8").splitlines()
    with ZipFile(snapshot) as source:
        names = [
            {row["searge"]: row["name"] for row in csv.DictReader(source.read(filename).decode("utf-8").splitlines())}
            for filename in ("fields.csv", "methods.csv")
        ]
    classes = dict(line.split() for line in lines if line and not line.startswith("\t"))
    out = []
    seen = set()
    for line in filter(None, lines):
        tokens = line.split()
        if not line.startswith("\t"):
            named = tokens[1]
            out.append(f"{named} {named}")
            seen.clear()
            continue
        srg = tokens[-1]
        if len(tokens) == 2:
            key = (names[0].get(srg, srg),)
        elif len(tokens) == 3:
            desc = re.sub(r"L([^;]+);", lambda m: "L" + classes.get(m[1], m[1]) + ";", tokens[1])
            key = (names[1].get(srg, srg), desc)
        else:
            raise ValueError("Invalid MCP config mapping row")
        if key in seen:
            raise ValueError("Ambiguous MCP snapshot mapping")
        seen.add(key)
        out.append("\t" + " ".join((*key, srg)))
    return ("\n".join(out) + "\n").encode("utf-8")

def prepare(args):
    pins = {label: verified(getattr(args, label), digest, label) for label, digest in PINS.items()}
    root = args.output_dir.absolute()
    sdk = root / "forge-2859-named-sdk.jar"
    mappings = root / "snapshot-20171003-to-srg.tsrg"
    for out in (sdk, mappings):
        if os.path.lexists(out):
            raise FileExistsError(f"Refuse to overwrite {out}")
    data = compose(pins["mcp_config"], pins["mcp_snapshot"])
    if sha256(data).hexdigest() != MAPPINGS_SHA256:
        raise ValueError("Derived named-to-SRG mapping differs from the pin")
    with TemporaryDirectory(prefix=".forge1122-verified-sdk-", dir=root) as tmp:
        stage = Path(tmp)
        packaged_forge = stage / "verified-forge-universal.jar"
        copyfile(pins["forge"], packaged_forge)
        verified(packaged_forge, PINS["forge"], "staged Forge universal")
        staged_sdk = stage / "named.jar"
        staged_map = stage / "named-to-srg.tsrg"
        env = tool_env()
        env.update(MODPORTER_STOCK_FORGE=str(packaged_forge), MODPORTER_STOCK_SERVER=str(pins["server"]),
                   MODPORTER_MCP_SNAPSHOT=str(pins["mcp_snapshot"]), MODPORTER_NAMED_EXPORT=str(staged_sdk))
        jdk = args.java_home.resolve(strict=True) / "bin"
        # Force an isolated Log4j configuration: this is bytecode preparation, not a server launch.
        log4j = stage / "log4j.xml"
        log4j.write_text("<?xml version='1.0'?><Configuration><Loggers><Root level='warn'/></Loggers></Configuration>\n",
                         encoding="ascii")
        cp = os.pathsep.join(str(p) for p in (packaged_forge, *(pins[k] for k in ("server", "asm", "launchwrapper", "lzma", "commons_io"))))
        run([jdk / "jjs", "-scripting", "-J-Xmx290m", "-J-Dlog4j.configurationFile=" + log4j.as_uri(),
             "-cp", cp, HERE / "prepare-sdk.js"], env=env, cwd=stage, check=True)
        verified(staged_sdk, SDK_SHA256, "derived named Forge SDK")
        staged_map.write_bytes(data)
        os.link(staged_sdk, sdk)
        try:
            os.link(staged_map, mappings)
        except OSError:
            if os.path.lexists(sdk) and sdk.stat(follow_symlinks=False).st_ino == staged_sdk.stat().st_ino:
                sdk.unlink()  # Remove only the file this preparation just linked.
            raise
    print(f"{SDK_SHA256}  {sdk}")
    print(f"{MAPPINGS_SHA256}  {mappings}")

if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    for key in ("java-home", "output-dir", *(k.replace("_", "-") for k in PINS)):
        parser.add_argument("--" + key, type=Path, required=True)
    try:
        prepare(parser.parse_args())
    except (OSError, ValueError, CalledProcessError) as exc:
        parser.exit(1, f"{exc}\n")
