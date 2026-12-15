"""Produce a reproducible offline CLI distribution from the resolved Gradle runtime."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import os
import subprocess
import tempfile
import zipfile
from components import load, require, SERVICE


def sha(data):
    return hashlib.sha256(data).hexdigest()


def build(out, version, main, runtime, producer):
    catalog = load()
    entries = {}
    modules = {}
    def put(name, data):
        require(name.casefold() not in {key.casefold() for key in entries}, f"Duplicate entry {name}")
        entries[name] = data
    put("core/modporter.jar", main.read_bytes())
    for file in sorted(runtime, key=lambda p: p.name):
        require(file.suffix == ".jar" and file.is_file(), f"Not a runtime JAR: {file}")
        with zipfile.ZipFile(file) as archive:
            if SERVICE in archive.namelist():
                providers = set(archive.read(SERVICE).decode().split())
                matches = [(k, v) for k, (_, v) in catalog.modules.items() if set(v["providers"].values()) == providers]
                require(len(matches) == 1, f"Unknown providers in {file.name}")
                name, spec = matches[0]
                for p in providers:
                    require(p.replace(".", "/")+".class" in archive.namelist(), f"Missing provider class {p}")
                path = "components/" + file.name
                require(name not in modules, f"Multiple implementations for {name}")
                modules[name] = dict(api=spec["api"], version=spec["version"], jar=path,
                                     routes=[r["id"] for r in spec["routes"]],
                                     providers=spec["providers"])
            else:
                path = ("core/" if file.name == "engine.jar" or file.name.startswith("engine-") else "lib/") + file.name
        put(path, file.read_bytes())
    require(set(modules) == set(catalog.modules), "Incomplete component assembly")
    put("modporter.cmd", b'@echo off\r\njava -cp "%~dp0core\\*;%~dp0lib\\*;%~dp0components\\*" com.modporter.cli.MainKt %*\r\n')
    put("modporter", b'#!/bin/sh\nset -eu\nbase=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)\nexec java -cp "$base/core/*:$base/lib/*:$base/components/*" com.modporter.cli.MainKt "$@"\n')
    for notice in ("LICENSE", "NOTICE"):
        put(notice, Path(notice).read_bytes())
    lock = dict(format=1, api=1, version=version, producerSha256=sha(producer.read_bytes()), components=modules,
                files={name: sha(data) for name, data in entries.items()})
    put("components.lock.json", (json.dumps(lock, sort_keys=True, indent=2)+"\n").encode())
    out.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out, "w") as archive:
        for name in sorted(entries):
            info = zipfile.ZipInfo(name)
            info.create_system = 3
            info.external_attr = (0o100755 if name == "modporter" else 0o100644) << 16
            archive.writestr(info, entries[name], compress_type=zipfile.ZIP_DEFLATED, compresslevel=6)


def compare_implementation(archive, files, producer):
    def owned(name):
        return name.startswith(("com/modporter/", "rules/", "routes/", "mappings/", "platforms/", "compat/",
                                "modporter/legacy-resolver/", "META-INF/modporter/")) or name == "modporter-version.properties"

    with zipfile.ZipFile(producer) as all_in_one:
        expected = {f.filename for f in all_in_one.infolist() if not f.is_dir() and owned(f.filename)}
        seen = set()
        for name in files:
            if not name.endswith(".jar"):
                continue
            with zipfile.ZipFile(io.BytesIO(archive.read(name))) as part:
                for info in part.infolist():
                    key = info.filename
                    if info.is_dir() or not owned(key):
                        continue
                    require(key not in seen and key in expected and part.read(info) == all_in_one.read(key),
                            f"Duplicate or different packaged implementation: {key}")
                    seen.add(key)
        require(seen == expected, "Incomplete component payload")


def verify(archive, java, producer, version):
    with zipfile.ZipFile(archive) as z:
        lock = json.loads(z.read("components.lock.json"))
        require(lock["format"] == lock["api"] == 1, "Unsupported component API")
        require(version == lock["version"] and lock["producerSha256"] == sha(producer.read_bytes()),
                "Wrong version or producer for this distribution")
        files = lock["files"]
        require(sorted(z.namelist()) == sorted([*files, "components.lock.json"]), "Unexpected distribution contents")
        for name, digest in files.items():
            require(sha(z.read(name)) == digest and "\\" not in name and ":" not in name and
                    name and not name.startswith("/") and ".." not in name.split("/"), f"Invalid entry {name}")
        compare_implementation(z, files, producer)
        catalog = load()
        require(set(lock["components"]) == set(catalog.modules), "Wrong module set")
        with tempfile.TemporaryDirectory(prefix="modporter zip ") as folder:
            z.extractall(folder)
            for module, (_, spec) in catalog.modules.items():
                item = lock["components"][module]
                require(item["version"] == spec["version"] and item["api"] == spec["api"] and
                        item["routes"] == [r["id"] for r in spec["routes"]] and item["providers"] == spec["providers"],
                        f"Wrong component identity: {module}")
                with zipfile.ZipFile(Path(folder) / item["jar"]) as jar:
                    require(set(jar.read(SERVICE).decode().split()) == set(spec["providers"].values()),
                            f"Missing service for {module}")
            cp = os.pathsep.join(str(Path(folder) / d / "*") for d in ["core", "lib", "components"])
            cmd = [java, "-cp", cp, "com.modporter.cli.MainKt", "routes"]
            listing = subprocess.check_output(cmd, cwd=folder, encoding="utf-8")
            for route in catalog.routes:
                require(f"ID: {route};" in listing, f"Missing route {route}")
            if os.name == "nt":
                require(subprocess.check_output([str(Path(folder) / "modporter.cmd"), "routes"], cwd=folder,
                                                encoding="utf8") == listing, "Windows launcher mismatch")
            else:
                script = Path(folder) / "modporter"
                script.chmod(0o755)
                require(subprocess.check_output([script, "routes"], cwd=folder, encoding="utf8") == listing,
                        "CLI launcher mismatch")


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--version")
    p.add_argument("--main", type=Path)
    p.add_argument("--java", default="java")
    p.add_argument("runtime", type=Path, nargs="*")
    p.add_argument("--producer", type=Path)
    args = p.parse_args()
    if args.main and not args.producer:
        args.producer = args.main.with_name(args.main.stem + "-all.jar")
    if not args.producer:
        p.error("--producer is required when verifying an existing archive")
    if args.main:
        build(args.out, args.version, args.main, args.runtime, args.producer)
    verify(args.out, args.java, args.producer, args.version)
    print(f"Verified {args.out.name} {sha(args.out.read_bytes())}")
