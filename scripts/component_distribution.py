"""Produce a reproducible offline CLI distribution from the resolved Gradle runtime."""
import argparse
import hashlib
import sys
import json
from pathlib import Path
import os
import re
import subprocess
import tempfile
import zipfile
from components import load, require, SERVICE
import zip_consumer
import zip_sdk


def sha(data):
    return hashlib.sha256(data).hexdigest()


def build(out, version, main, runtime):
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
    # Public command lines work from the extracted ZIP without a source checkout.
    put("modporter.cmd", b"""@echo off
setlocal
set "MP_BASE=%~dp0"
if /i "%~1"=="sdk" goto sdk
if /i "%~1"=="--version" goto sdk
if /i "%~1"=="analyze" goto sdk
if /i "%~1"=="port" goto sdk
if /i "%~1"=="compose" goto sdk
java -cp "%MP_BASE%core\\*;%MP_BASE%lib\\*;%MP_BASE%components\\*" com.modporter.cli.MainKt %*
exit /b %errorlevel%
:sdk
where py.exe >nul 2>&1
if errorlevel 1 goto python
py -3 -IB "%MP_BASE%sdk\\scripts\\zip_sdk.py" %*
exit /b %errorlevel%
:python
python -IB "%MP_BASE%sdk\\scripts\\zip_sdk.py" %*
exit /b %errorlevel%
""".replace(b"\n", b"\r\n"))
    put("modporter", b"""#!/bin/sh
set -eu
base=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
case "${1-}" in
  sdk|--version|port|analyze|compose)
    if command -v python3 >/dev/null 2>&1; then
      exec python3 -IB "$base/sdk/scripts/zip_sdk.py" "$@"
    fi
    exec python -IB "$base/sdk/scripts/zip_sdk.py" "$@"
    ;;
esac
exec java -cp "$base/core/*:$base/lib/*:$base/components/*" com.modporter.cli.MainKt "$@"
""")
    for filename in sdk_files(catalog):
        put("sdk/" + filename, Path(filename).read_bytes())
    for notice in ("LICENSE", "NOTICE"):
        put(notice, Path(notice).read_bytes())
    lock = dict(format=1, api=1, version=version, components=modules,
                files={name: sha(data) for name, data in entries.items()})
    put("components.lock.json", (json.dumps(lock, sort_keys=True, indent=2)+"\n").encode())
    out.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out, "w") as archive:
        for name in sorted(entries):
            info = zipfile.ZipInfo(name)
            info.create_system = 3
            info.external_attr = (0o100755 if name == "modporter" else 0o100644) << 16
            archive.writestr(info, entries[name], compress_type=zipfile.ZIP_DEFLATED, compresslevel=6)


MANDATORY_SDK_LOCK_NOTE = re.compile(
    r"(?:"
    r"\b(?:use|pass|supply|provide|specify|requires?|needs?|must(?:\s+\w+){0,3})\b"
    r"[^.;\n]*(?<![\w-])--sdk-lock(?:-[a-z]+)?\b"
    r"|(?<![\w-])--sdk-lock(?:-[a-z]+)?\b[^.;\n]*\b(?:is\s+required|required|must\s+be\s+(?:supplied|provided|passed|set)|mandatory)\b"
    r")",
    re.IGNORECASE,
)


def validate_sdk_route_notes(catalog):
    """Reject public route notes that instruct users to pass --sdk-lock manually for ZIP auto-SDK routes."""
    for route in sorted(zip_sdk.JDKS):
        edge = catalog.routes.get(route)
        if not edge:
            continue
        note = (edge.get("note") or "").strip()
        if not note:
            continue
        require(
            not MANDATORY_SDK_LOCK_NOTE.search(note),
            f"ZIP auto-SDK route {route} note must not require --sdk-lock: {note!r}",
        )
        if "--sdk-lock" in note.lower():
            require(
                re.search(r"\boptional\b", note, re.IGNORECASE),
                f"ZIP auto-SDK route {route} note mentions --sdk-lock without stating it is optional: {note!r}",
            )


def sdk_files(catalog):
    sdk_routes = {r for r, edge in catalog.routes.items()
                  if any(catalog.packs[p].get("requiresSdkPair") for p in edge["rulePacks"])}
    require(sdk_routes == set(zip_sdk.JDKS), f"Missing or obsolete ZIP SDK recipe: {sdk_routes ^ set(zip_sdk.JDKS)}")
    validate_sdk_route_notes(catalog)
    paths = {"scripts/" + name for name in (
        "zip_sdk.py", "prepare_legacy_sdk.py", "legacy_forge_standalone.py", "legacy_forge_inputs.json",
        "forge1122_standalone.py", "standalone_release_inputs.py", "prepare_forge1165_sdk.py",
        "prepare_forge1182_sdk.py", "prepare_forge1192_sdk.py", "prepare_forge1201_sdk.py",
        "prepare_forge1192_backport_sdk.py")}
    paths.add("gradle/wrapper/gradle-wrapper.jar")
    for route in sdk_routes:
        prefix = f"backends/{route}/"
        paths.add(prefix + "component.json")
        if route in zip_sdk.CROSS_LOADER:
            paths.add("scripts/cross_loader_sdk.py")
        if route.startswith("fabric-") or route in zip_sdk.CROSS_LOADER_FORGE_ROUTES:
            paths.add(prefix + "validation/prepare_sdk.py")
        if route in {"forge-1.12.2-to-forge-1.16.5", "forge-1.16.5-to-forge-1.18.2"}:
            paths.add(prefix + "validation/smoke_runner.py")
    return sorted(paths)


def verify(archive, java, version):
    lock = zip_consumer.inspect(archive, version)
    with zipfile.ZipFile(archive) as z:
        catalog = load()
        for path in sdk_files(catalog):
            require(z.read("sdk/" + path) == Path(path).read_bytes(), f"SDK recipe mismatch: {path}")
        require(zip_consumer.routes(archive) == list(catalog.routes.values()), "ZIP route registry mismatch")
        require(set(lock["components"]) == set(catalog.modules), "Wrong module set")
        with tempfile.TemporaryDirectory(prefix="modporter zip ") as folder:
            folder = str(Path(folder) / "cli")
            zip_consumer.extract(archive, folder, zip_consumer.digest(archive))
            for module, (_, spec) in catalog.modules.items():
                item = lock["components"][module]
                require(item["version"] == spec["version"] and item["api"] == spec["api"] and
                        item["routes"] == [r["id"] for r in spec["routes"]] and item["providers"] == spec["providers"],
                        f"Wrong component identity: {module}")
                with zipfile.ZipFile(Path(folder) / item["jar"]) as jar:
                    require(set(jar.read(SERVICE).decode().split()) == set(spec["providers"].values()),
                            f"Missing service for {module}")
            # Check real launchers in a path with spaces. Do not use a repository SDK or a warm cache.
            launch = zip_consumer.launcher(folder)
            isolated = dict(os.environ, MODPORTER_SDK_CACHE=str(Path(folder).parent / "empty cache"))
            for route in zip_sdk.JDKS:
                item = catalog.routes[route]
                for options in zip_sdk.cold_options(route):
                    outcome = subprocess.run([launch, "sdk", "--from", item["from"], "--to", item["to"],
                                              "--offline", *options],
                                             cwd=folder, env=isolated, capture_output=True, text=True)
                    require(outcome.returncode != 0 and "No prepared SDK" in outcome.stderr
                            and not Path(isolated["MODPORTER_SDK_CACHE"]).exists(),
                            f"Cold offline SDK check failed for {route} {options}: {outcome.stderr}")
            from check_components import SCANS
            for route, scan in SCANS.items():
                path = zip_consumer.backend(folder, route)
                subprocess.run([sys.executable, "-B", f"scripts/verify_{scan}_rule_scope.py", "--jar", str(path)],
                               check=True)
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
    args = p.parse_args()
    if args.main:
        build(args.out, args.version, args.main, args.runtime)
    verify(args.out, args.java, args.version)
    print(f"Verified {args.out.name} {sha(args.out.read_bytes())}")
