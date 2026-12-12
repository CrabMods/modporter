"""Replay a source mod's drop behavior on an isolated, local-only Forge 1.7.10 server."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import time
import zipfile

from verify_world_content import source_drops


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def record(path):
    return {"file": str(path.resolve(strict=True)), "sha256": digest(path)}


def run(args):
    require(re.fullmatch(r"[a-z0-9_.-]+:[a-z0-9_./-]+", args.item), "Invalid item registry ID")
    require(args.original.name.endswith(".jar") and digest(args.original) == args.original_sha256, "Wrong original")
    require(digest(args.source_archive) == args.source_sha256, "Wrong source archive")
    require("eula=true" in args.eula.read_text(encoding="utf8").splitlines(), "Missing existing server agreement")
    require(args.probe.name != args.original.name and args.probe.suffix == ".jar", "Invalid source probe")
    build = json.loads(args.probe.with_suffix(".inputs.json").read_bytes())
    require(build.get("role") == "source-server" and build["probe"] == digest(args.probe), "Wrong probe receipt")
    work = args.output.resolve()
    work.mkdir(exist_ok=False)
    mods = work / "mods"
    mods.mkdir()
    for file in (args.probe, args.original, *args.dependency):
        target = mods / file.name
        require(file.suffix == ".jar" and not target.exists(), "Missing or conflicting dependency")
        with zipfile.ZipFile(file) as jar:
            require(jar.testzip() is None, f"Corrupt input: {file.name}")
        shutil.copyfile(file, target)
        require(digest(file) == digest(target), "Staged input differs")
    shutil.copyfile(args.eula, work / "eula.txt")
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    (work / "server.properties").write_text(
        f"server-ip=127.0.0.1\nserver-port={port}\nlevel-type=FLAT\ngenerate-structures=false\n"
        "level-name=source-drop\nview-distance=4\nonline-mode=true\nallow-nether=false\n"
        "enable-query=false\nenable-rcon=false\nmotd=ModPorter source observation\n", encoding="ascii")
    java = args.java_home.resolve() / "bin" / ("java.exe" if os.name == "nt" else "java")
    cmd = [java, "-Xms128m", "-Xmx1024m", "-XX:ActiveProcessorCount=2", "-Duser.language=en",
           "-Dfile.encoding=UTF-8", "-Djava.io.tmpdir=" + str(work), "-Dmodporter.drop.item=" + args.item,
           "-Dmodporter.drop.sourceSha256=" + args.original_sha256, "-jar", args.forge.resolve(), "nogui"]
    console = work / "server.log"
    with console.open("xb") as out:
        process = subprocess.Popen(cmd, cwd=work, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT)
        try:
            limit = time.monotonic() + args.timeout
            while process.poll() is None and time.monotonic() < limit:
                time.sleep(1)
                raw = console.read_bytes()
                if any(m in raw for m in (b"[ModPorterDrop] PASS ", b"[ModPorterDrop] FAIL ", b"crash report has been saved")):
                    break
        finally:
            if process.poll() is None:
                try:
                    process.communicate(input=b"stop\n", timeout=40)
                except subprocess.TimeoutExpired:
                    process.terminate()
                    process.wait(20)
                    raise
    result = dict(sourceSha256=args.original_sha256, probeSha256=build["probe"], forge=digest(args.forge),
                  item=args.item, serverLog=digest(console), exit=process.returncode,
                  libraries={f.name: digest(f) for f in args.dependency})
    report = work / "result.json"
    report.write_text(json.dumps(result, indent=2) + "\n", encoding="utf8")
    require(process.returncode == 0, "Source server failed")
    lines = console.read_text(encoding="utf8").splitlines()
    require(any("Saving chunks for level" in line for line in lines), "Source world save was not observed")
    records = [line.split("[ModPorterSourceItems] ", 1)[1] for line in lines if "[ModPorterSourceItems] " in line]
    require(len(records) == 1, "Expected one source inventory")
    expected = json.loads(records[0].split(" ", 1)[1])
    trial = dict(sourceSha256=args.original_sha256, original=record(mods / args.original.name),
                 sourceArchive=record(args.source_archive), result=record(report), probe=record(mods / args.probe.name),
                 console=record(console), game=record(work / "logs/fml-server-latest.log"))
    manifest = dict(targetModId=args.item.split(":")[0], expectedRegisteredItemIds=expected,
                    sourceDropTrials={args.item: trial})
    print(json.dumps(source_drops(manifest), indent=2))
    (work / "binding.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("original", "source-archive", "eula", "java-home", "forge", "probe", "output"):
        parser.add_argument("--" + key, type=Path, required=True)
    parser.add_argument("--item", required=True)
    parser.add_argument("--original-sha256", required=True)
    parser.add_argument("--source-sha256", required=True)
    parser.add_argument("--dependency", action="append", type=Path, default=[])
    parser.add_argument("--timeout", type=int, default=165)
    run(parser.parse_args())


if __name__ == "__main__":
    main()
