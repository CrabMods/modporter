#!/usr/bin/env python3
"""Construct or embed a reviewed byte-exact Forge 1.19.2 shared compatibility runtime."""
from argparse import ArgumentParser
from hashlib import sha256
from pathlib import Path, PurePosixPath
from tempfile import TemporaryDirectory
from typing import NamedTuple
import json
import os
import re
import subprocess
import tomllib
import zipfile

SDK = "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b"
MAPPING = "4b72682ab9e3b4e1caecdfb1805804cf746579192bae91a82f35ac8e21c8ed51"
FART = "c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"
class Family(NamedTuple):
    source: str
    runtime: str
    short: str
    description: str
    primary: str
    private_names: tuple[str, ...]
    artifact: str

FAMILIES = {
    "predicate": Family(
        "8f7ed1529ef9a614c039eda9ee235772245f3c2ad91ccb6c61178ec065265967",
        "67e2db6f50b004dc6b1ed6021455aefc79627f43fcb647a7a0d0f73915c667ca",
        "predicate", "singleton predicate", "LegacyBlockPredicates", (), "legacy-singleton-predicate"),
    "durability": Family(
        "7618ae489f3f163c65e21fddeb09c2a7cdb4c9d172fcb0e373e9a9e462cd1c2b",
        "37ddfcb0781e4aacc677810c30cb4a07f3debca9b6912b4b83bc512a51463182",
        "durability", "no-player durability", "LegacyItemDamage", ("LegacyItemDamage$Borrowed",), "legacy-no-player-durability"),
}
VERSION = "0.1.0"
OLD_PACKAGE = "com/modporter/compat/forge1192"


def runtime_parts(spec):
    mod_id = f"modporter_forge1192_legacy_{spec.short}_runtime"
    module = f"modporter.forge1192.legacy.{spec.short}"
    api = f"{OLD_PACKAGE}/{spec.short}"
    artifact = {"group": "com.modporter.compat", "artifact": "forge1192-"+spec.artifact}
    nested = f"META-INF/jarjar/modporter-legacy-{spec.short}-runtime.jar"
    return mod_id, module, api, artifact, nested

METADATA = "META-INF/jarjar/metadata.json"
MANIFEST = "META-INF/MANIFEST.MF"
MODS = "META-INF/mods.toml"


def require(ok, why):
    if not ok:
        raise ValueError(why)


def digest(path):
    with path.open("rb") as stream:
        from hashlib import file_digest
        return file_digest(stream, "sha256").hexdigest()


def physical(path):
    path = path.absolute()
    require(path.is_file() and path.resolve(strict=True) == path, f"Requires physical input: {path}")
    return path


def pinned(path, expected):
    path = physical(path)
    require(digest(path) == expected, f"Wrong digest: {path}")
    return path


def new_output(path):
    path = path.absolute()
    require(path.parent.resolve(strict=True) == path.parent and not os.path.lexists(path), "Output must not already exist")
    return path


def zip_bytes(path, entries):
    with zipfile.ZipFile(path, "x", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as out:
        for name, data in sorted(entries.items()):
            info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            info.external_attr = 0o100644 << 16
            out.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)


def load_zip(path):
    require(path.stat().st_size <= 256_000_000, "Input archive exceeds normalized assembly scope")
    result = {}
    total = 0
    with zipfile.ZipFile(path) as jar:
        for entry in jar.infolist():
            name = entry.filename
            parsed = PurePosixPath(name)
            require(not parsed.is_absolute() and ".." not in parsed.parts and "\\" not in name and ":" not in name,
                    "Noncanonical consumer archive path")
            require(entry.file_size <= 96_000_000 and name not in result, "Oversize or duplicate archive entry")
            total += entry.file_size
            require(total <= 500_000_000, "Expanded archive exceeds normalized assembly scope")
            if not entry.is_dir():
                result[name] = jar.read(entry)
    return result


def build(args):
    spec = FAMILIES[args.family]
    MOD_ID, MODULE, API, _, _ = runtime_parts(spec)
    java = physical(args.java)
    javac = physical(java.with_name("javac"))
    sdk = pinned(args.named_sdk, SDK)
    bridge = pinned(args.mapping, MAPPING)
    fart = pinned(args.fart, FART)
    source = pinned(args.source, spec.source)
    final = new_output(args.output)
    raw = physical(args.compile_manifest).read_bytes()
    require(len(raw) <= 65_536, "Compile manifest exceeds scope")
    cp = [sdk]
    for line in raw.decode("utf-8").splitlines():
        sha, row = line.split("\t")
        require(re.fullmatch("[0-9a-f]{64}", sha), "Invalid compile manifest digest")
        jar = pinned(Path(row), sha)
        require(jar not in cp and len(cp) < 161, "Duplicate or excessive compiler operands")
        cp.append(jar)
    expected_classes = {f"{API}/{name}.class" for name in (spec.primary, *spec.private_names)}
    with TemporaryDirectory(prefix="forge1192-shared-legacy-predicate-") as temporary:
        tmp = Path(temporary)
        classes = tmp / "classes"
        classes.mkdir()
        subprocess.run([str(javac), "--release", "17", "-proc:none", "-g:none", "-cp", os.pathsep.join(map(str, cp)),
                        "-d", str(classes), str(source)], check=True)
        named = tmp / "named.jar"
        zip_bytes(named, {f.relative_to(classes).as_posix(): f.read_bytes() for f in classes.rglob("*.class")})
        srg = tmp / "srg.jar"
        subprocess.run([str(java), "-Xmx455m", "-jar", str(fart), "--input", str(named), "--output", str(srg),
                        "--map", str(bridge), "--reverse", "--threads", "2", "--lib", str(sdk)], check=True)
        content = {k: val for k, val in load_zip(srg).items() if k.endswith(".class")}
        require(set(content) == expected_classes, "Shared runtime class set changed")
        content[MANIFEST] = f"Manifest-Version: 1.0\r\nAutomatic-Module-Name: {MODULE}\r\n\r\n".encode()
        content[MODS] = f'''modLoader="lowcodefml"
loaderVersion="[1,)"
license="MIT"
[[mods]]
modId="{MOD_ID}"
version="{VERSION}"
displayName="ModPorter Forge 1.19.2 legacy {spec.description} runtime"
displayTest="IGNORE_ALL_VERSION"
[[dependencies.{MOD_ID}]]
modId="forge"
mandatory=true
versionRange="[43.5.0]"
ordering="NONE"
side="BOTH"
'''.encode()
        staged = tmp / "ready.jar"
        zip_bytes(staged, content)
        require(digest(staged) == spec.runtime, "Reviewed runtime bytes did not reproduce")
        with final.open("xb") as dest:
            dest.write(staged.read_bytes())
    print(f"{spec.runtime}  {final}")


def package(args):
    spec = FAMILIES[args.family]
    MOD_ID, _, API, ARTIFACT, NESTED = runtime_parts(spec)
    base = physical(args.consumer)
    shared = pinned(args.runtime, spec.runtime)
    final = new_output(args.output)
    files = load_zip(base)
    require(not any(re.fullmatch(r"META-INF/[^/]+\.(?:SF|RSA|DSA|EC)", name, re.I) for name in files),
            "Signed archives cannot be repackaged by this tool")
    require(NESTED not in files and not any(n.startswith(API+"/") or
            n.startswith(OLD_PACKAGE+"/"+spec.primary) for n in files), "Embedded shared runtime already occupies the consumer")
    require(any(f"{API}/{spec.primary}".encode() in val for n, val in files.items() if n.endswith(".class")),
            "No compiled shared helper reference in consumer")
    raw = files[MODS].decode("utf-8")
    config = tomllib.loads(raw)
    require(re.fullmatch("[a-z][a-z0-9_]{1,63}", args.mod_id) and args.mod_id != MOD_ID and
            [m["modId"] for m in config.get("mods", [])] == [args.mod_id],
            "A single matching independent Forge modId is required")
    dependency = {"modId": MOD_ID, "mandatory": True, "versionRange": f"[{VERSION}]",
                  "ordering": "AFTER", "side": "BOTH"}
    matches = [r for r in config.get("dependencies", {}).get(args.mod_id, []) if r.get("modId") == MOD_ID]
    require(not matches or matches == [dependency], "Consumer already declares a different shared runtime dependency")
    if not matches:
        raw = raw.rstrip("\r\n") + f'''
[[dependencies.{args.mod_id}]]
modId="{MOD_ID}"
mandatory=true
versionRange="[{VERSION}]"
ordering="AFTER"
side="BOTH"
'''
        tomllib.loads(raw)
    metadata = json.loads(files.get(METADATA, b'{"jars":[]}'))
    require(isinstance(metadata, dict) and isinstance(metadata.get("jars"), list), "Wrong existing JarJar metadata")
    require(not any(r.get("identifier") == ARTIFACT or r.get("path") == NESTED for r in metadata["jars"]),
            "Existing JarJar path or runtime identity conflicts")
    metadata["jars"].append({"identifier": ARTIFACT,
                              "version": {"range": f"[{VERSION}]", "artifactVersion": VERSION},
                              "path": NESTED, "isObfuscated": True})
    files.update({MODS: raw.encode(), METADATA: json.dumps(metadata, separators=(",", ":"), sort_keys=True).encode(),
                  NESTED: shared.read_bytes()})
    zip_bytes(final, files)
    print(f"{digest(final)}  {final}")


def main():
    cli = ArgumentParser(description=__doc__)
    cmd = cli.add_subparsers(dest="command", required=True)
    b = cmd.add_parser("build")
    for flag in ("java", "named-sdk", "mapping", "fart", "source", "compile-manifest", "output"):
        b.add_argument("--"+flag, type=Path, required=True)
    p = cmd.add_parser("package")
    for flag in ("consumer", "runtime", "output"):
        p.add_argument("--"+flag, type=Path, required=True)
    p.add_argument("--mod-id", required=True)
    for subparser in (b,p):
        subparser.add_argument("--family", choices=FAMILIES, default="predicate")
    args = cli.parse_args()
    (build if args.command == "build" else package)(args)


if __name__ == "__main__":
    main()
