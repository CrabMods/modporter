#!/usr/bin/env python3
"""Package two independent SRG fixture classes, inspect their links and reject stale variants.

This is a static packaging test. It never accepts or starts a client, a server or a game.
"""
from argparse import ArgumentParser
from hashlib import sha256
import json
from pathlib import Path
import runpy
import subprocess
import sys
import tomllib
from zipfile import ZipFile

SHA = "e6f42a7883c97050aa70642f36ea36b0fb93a94773b923eae417b3ac205506b9"
ROLE = ("writer", "reader")
ACTORS = {
    "writer": "ffb70b37195e313dffb50b88af2f7bd54e81a901e8d36a1d34df187cad0e1b15",
    "reader": "dfd9998832bf5cddb5a819dc7d22619e0499bc18549a72d88e72478c66f143dd",
}
RUNTIME = "modporter_forge1192_legacy_blocknames_runtime"
NESTED = "META-INF/jarjar/modporter-legacy-blocknames-runtime.jar"
META = "META-INF/jarjar/metadata.json"
MODS = "META-INF/mods.toml"


def require(ok, why):
    if not ok:
        raise ValueError(why)


def fixture_metadata(role):
    require(role in ROLE, "Unknown actor")
    text = f'''modLoader="javafml"
loaderVersion="[43,44)"
license="Apache-2.0"
[[mods]]
modId="mp_names_{role}"
version="1.0.0"
displayName="Shared block names fixture {role}"
'''
    if role == "reader":
        text += '''
[[dependencies.mp_names_reader]]
modId="mp_names_writer"
mandatory=true
versionRange="[1.0.0]"
ordering="AFTER"
side="BOTH"
'''
    return text.encode("utf-8")


def main():
    parser = ArgumentParser(description=__doc__)
    for key in ("helper", "runtime", "writer", "reader", "out"):
        parser.add_argument("--" + key, type=Path, required=True)
    args = parser.parse_args()
    require(args.helper.is_file() and args.helper.stat().st_size < 65_536 and
            sha256(args.helper.read_bytes()).hexdigest() ==
            "6d88bc5278e1437f3ccb7baf912e558735ad70622a580c605d04bc29c6fc21c5",
            "Use the pinned helper accompanying this test")
    api = runpy.run_path(str(args.helper))
    base = args.out.absolute()
    base.mkdir(exist_ok=False)
    require(base.resolve(strict=True) == base, "A fresh physical output directory is required")
    require(api["digest"](args.runtime) == SHA, "Expected the reviewed runtime build")
    with ZipFile(args.runtime) as jar:
        require(jar.testzip() is None and len(jar.namelist()) == 6, "Incomplete runtime")
        require(tomllib.loads(jar.read(MODS).decode())["license"] == "Apache-2.0", "Wrong runtime license")
        notices = {"META-INF/" + name: jar.read("META-INF/" + name) for name in ("LICENSE", "NOTICE")}
    physical = [args.helper, args.runtime, args.writer, args.reader]
    snapshot = {p: api["digest"](p) for p in physical}
    checks = []

    def run(tag, command, *argv, reject=None):
        process = subprocess.run([sys.executable, "-B", str(args.helper), command, *map(str, argv)],
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=False)
        with (base / (tag + ".log")).open("xb") as log:
            log.write(process.stdout)
        if reject is None:
            require(process.returncode == 0, "Failed: " + tag)
        else:
            require(process.returncode != 0 and reject.encode() in process.stdout,
                    "Unsafe acceptance or unrelated failure: " + tag)
        checks.append((tag, process.returncode, sha256(process.stdout).hexdigest()))
        return process.stdout

    def package(tag, role, jar, reject=None, shared=args.runtime):
        dst = base / (tag + ".jar")
        run(tag, "package", "--family", "blocknames", "--consumer", jar, "--mod-id", "mp_names_" + role,
            "--runtime", shared, "--output", dst, reject=reject)
        require(dst.is_file() == (reject is None), "Wrong publication state")
        return dst

    packed, bare = {}, {}
    for role in ROLE:
        raw_class = getattr(args, role)
        require(raw_class.is_file() and raw_class.stat().st_size < 1_048_576, "Expected one mapped class")
        key = f"proof/blocknames/{role}/{role.title()}.class"
        payload = raw_class.read_bytes()
        require(sha256(payload).hexdigest() == ACTORS[role], "Not the reviewed SRG fixture class")
        raw = {key: payload, MODS: fixture_metadata(role), **notices}
        jar = bare[role] = base / ("bare-" + role + ".jar")
        api["zip_bytes"](jar, raw)
        links = set()
        owner, _ = api["class_owners"](raw[key], links)
        expect = {(name, desc) for name, desc in api["BLOCK_NAME_LINKS"]
                  if name == (b"read" if role == "reader" else b"assign")}
        require(owner + b".class" == key.encode() and links == expect and links, "Wrong typed link profile")
        ready = packed[role] = package("ok-" + role, role, jar)
        data = api["load_zip"](ready)
        require(set(data) == {MODS, key, NESTED, META, *notices} and data[key] == raw[key] and
                all(data[k] == v for k, v in notices.items()),
                "Outer code or member set changed")
        with ZipFile(ready) as archive:
            require(archive.testzip() is None, "Invalid container CRC")
        require(sha256(data[NESTED]).hexdigest() == SHA, "Embedded runtime changed")
        expected = tomllib.loads(raw[MODS].decode())
        expected.setdefault("dependencies", {}).setdefault("mp_names_" + role, []).append({
            "modId": RUNTIME, "mandatory": True, "versionRange": "[0.1.0]", "ordering": "AFTER", "side": "BOTH"})
        require(tomllib.loads(data[MODS].decode()) == expected, "Changed existing dependency")
        require(json.loads(data[META]) == {"jars": [{
            "identifier": {"group": "com.modporter.compat", "artifact": "forge1192-legacy-block-names"},
            "version": {"range": "[0.1.0]", "artifactVersion": "0.1.0"},
            "path": NESTED, "isObfuscated": True}]}, "Wrong JarJar identity or transform flag")
        package("duplicate-" + role, role, ready, "Embedded shared runtime")
        package("wrong-id-" + role, "writer" if role == "reader" else "reader", jar, "matching independent")
        run("bare-" + role, "audit", "--consumer", jar, reject="UNSATISFIED_RUNTIME")

    def mutate(tag, source, field, change):
        row = api["load_zip"](source)
        before = row[field]
        row[field] = change(before)
        require(before != row[field], "Mutation did not exercise its target")
        filename = base / (tag + "-invalid.jar")
        api["zip_bytes"](filename, row)
        return filename

    result = json.loads(run("both", "audit", "--consumer", packed["reader"], "--consumer", packed["writer"]))
    require(result["status"] == "accepted" and result["findings"] == [] and
            result["verifiedFamilies"] == {"blocknames": {"mp_names_" + r: SHA for r in ROLE}},
            "Both consumers must reference exactly the same runtime")
    run("mixed", "audit", "--consumer", packed["reader"], "--consumer", bare["writer"],
        reject="UNSATISFIED_RUNTIME")
    bad_runtime = base / "wrong-sha.jar"
    bad_runtime.write_bytes(args.runtime.read_bytes() + b"x")
    package("wrong-runtime", "reader", bare["reader"], "Wrong digest", bad_runtime)
    member = "proof/blocknames/reader/Reader.class"
    descriptor = b"(Lnet/minecraft/world/level/block/Block;)Lnet/minecraft/resources/ResourceLocation;"

    def bad(data):
        return data.replace(descriptor, descriptor.replace(b"Block;", b"Other;"))

    stale = mutate("old-call", bare["reader"], member, bad)
    package("old-call", "reader", stale, "Unknown block names method descriptor")
    for tag, field, change, expected in [
        ("stale", member, bad, "Unknown block names method descriptor"),
        ("flip", NESTED, lambda data: data + b"x", "RUNTIME_DIGEST_MISMATCH"),
        ("required", MODS, lambda data: data.replace(b"mandatory=true", b"mandatory=false"),
         "RUNTIME_DEPENDENCY_MISMATCH"),
        ("flag", META, lambda data: data.replace(b"true", b"false"), "RUNTIME_METADATA_MISMATCH"),
    ]:
        altered = mutate(tag, packed["reader"], field, change)
        run(tag, "audit", "--consumer", packed["writer"], "--consumer", altered, reject=expected)

    mixed = api["load_zip"](bare["reader"])
    mixed["META-INF/versions/17/" + member] = mixed[member]
    extra = base / "input-multiple-views.jar"
    api["zip_bytes"](extra, mixed)
    package("multiple-views", "reader", extra, "single class view")
    alias = api["load_zip"](bare["reader"])
    alias["META-INF/embedded/copy.jar"] = args.runtime.read_bytes()
    extra = base / "input-aliased.jar"
    api["zip_bytes"](extra, alias)
    package("aliased", "reader", extra, "runtime already nested")
    require(snapshot == {p: api["digest"](p) for p in physical}, "Input changed")
    print(json.dumps({"stage": "packaging-only", "jobs": checks,
                      "runtime": SHA, "bundles": {r: api["digest"](packed[r]) for r in ROLE}},
                     sort_keys=True))


if __name__ == "__main__":
    main()
