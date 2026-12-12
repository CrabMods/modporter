#!/usr/bin/env python3
"""Offline, attributed official-named common + Fabric Java and entrypoint projection.

The original author tree and both SDKs are independently pinned. Never run
a project build, game, processor or project-supplied tool. No partial export.
"""
from __future__ import annotations

import argparse
from hashlib import sha256
from io import BytesIO
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import BadZipFile, ZipFile

from fabric.qualified_h1 import (ALLOWED_PACKAGE, Compiler, MAX_PROFILE, SOURCE, TARGET, _source_groups,
                                 checked_bytes, profile_inputs)
from fabric.route import (Entry, MOD_ID, PROPERTIES, RECEIPT, Refused, decode, digest, json_object,
                          pin_lock, render_json, require, scan, tree_digest)
from fabric_port import write_tree

HERE = Path(__file__).resolve()
RULES = HERE.parent / "fabric" / "official"
PROFILE = "fabric-official-common-inputs.v1"
KIND = "fabric-official-common-java.v1"
METADATA = "fabric/src/main/resources/fabric.mod.json"
ROLES = ("main", "client", "spectrelib", "cardinal-components-entity")
ROOTS = ("common/src/main/java", "fabric/src/main/java")
PROPERTIES_REQUIRED = {
    "minecraft_version": SOURCE, "fabric_loader_version": "0.14.23", "fabric_version": "0.90.0+1.20.1",
    "parchment_mc_version": SOURCE, "parchment_version": "2023.09.03", "cca_version": "5.2.1",
    "spectrelib_version": "0.13.15+1.20.1", "spectrelib_range": "[0.13.15,0.14)", "fabric_mc_version_range": "1.20.x",
}
# These are upstream APIs, never input projects. Normalized class inventories
# ignore incidental ZIP timestamps, not a single class byte or entry name.
MAPPING_IO = "cf137c7f9049a8d4c0ada8e765180462bf1cda42172300821229ac2d46b6548c"
PAIRS = {
    SOURCE: {
        "game": "faa3277528bfb0e24a917f3e973ad0954546d0353f479f1958b85f3e0e545444",
        "tiny": "1a456dd001e12b66315f579aea3f9261cc441e31d76b90bc96953919423c1993",
        "libraries": "f46ec13182eaeb7d0f9225fa90cfefdbd909eae518dae9c02c319a88350d9809",
        "loader": "f792e5c0838105bda30e57c7ffbb85221d952a7d7da3d65b6d1e38e7061d7f37",
        "mixin": "43d46bce43e1df1210970ce2e8610c4f617bb4173093eae975f7abd4de1bf0fa",
        "spectre": "4b808850da49bc0ddda52dac0d3d838c5ed143beafdf4d8a57e03e915e223855",
        "fapi": "005aed715d6d14e16b8a4f037eff7705c84c399678d3d002edb43899c85be802",
        "revision": "0.90.0",
    },
    TARGET: {
        "game": "a908714d08cb5629684783c601d9b1bfc1bb5efeeb2b94dae6bd893bb54f625c",
        "tiny": "727c1e710146c543e28eb28561cd24689a641fe151adb7697498b186cc7b1c55",
        "libraries": "81ad83e236a8420757099057af57a0ac8a538a180ff9fe60160d5c3812363ca6",
        "loader": "ea300b841949a290641db8c137e3da205462a089a7472d8f1657179fd23bcf4a",
        "mixin": "e7889fcd185e4199052dcbcf0fe2128581cbf8630aea7feb37429667b1ba49a9",
        "spectre": "cb9f14509852e80efb0e4bfbd0e6ee7d58dd5e1881585d48145c11f183dd0e00",
        "fapi": "b1aeaf90a9af7b5fd4069147bfb8b5bd4c66e4756248ae12fed776e2da694a1a",
        "revision": "0.104.0",
    },
}
ACCESS = {
    "fabric-item-group-api-v1": (
        "field net/minecraft/class_7706 field_41059 Lnet/minecraft/class_5321;",
        "field net/minecraft/class_7706 field_40197 Lnet/minecraft/class_5321;",
    ),
    "fabric-transitive-access-wideners-v1": (
        "method net/minecraft/class_5616 method_32144 (Lnet/minecraft/class_2591;Lnet/minecraft/class_5614;)V",
    ),
}
DEPENDENCIES = {
    "common": (
        "compileOnly group: 'org.spongepowered', name: 'mixin', version: '0.8.5'",
        "implementation group: 'com.google.code.findbugs', name: 'jsr305', version: '3.0.1'",
        "implementation group: 'com.illusivesoulworks.spectrelib', name: 'spectrelib-common', version: \"${spectrelib_range}\"",
    ),
    "fabric": (
        'minecraft "com.mojang:minecraft:${minecraft_version}"',
        "mappings(loom.layered {",
        "officialMojangMappings()",
        'parchment("org.parchmentmc.data:parchment-${parchment_mc_version}:${parchment_version}@zip")',
        "})",
        'modImplementation "net.fabricmc:fabric-loader:${fabric_loader_version}"',
        'modImplementation "net.fabricmc.fabric-api:fabric-api:${fabric_version}"',
        "implementation group: 'com.google.code.findbugs', name: 'jsr305', version: '3.0.1'",
        'implementation project(":common")',
        'modImplementation "dev.onyxstudios.cardinal-components-api:cardinal-components-base:${cca_version}"',
        'modImplementation "dev.onyxstudios.cardinal-components-api:cardinal-components-entity:${cca_version}"',
        "modImplementation group: 'com.illusivesoulworks.spectrelib', name: 'spectrelib-fabric', version: \"${spectrelib_range}\"",
        'include "dev.onyxstudios.cardinal-components-api:cardinal-components-base:${cca_version}"',
        'include "dev.onyxstudios.cardinal-components-api:cardinal-components-entity:${cca_version}"',
        "include group: 'com.illusivesoulworks.spectrelib', name: 'spectrelib-fabric', version: \"${spectrelib_version}\"",
    ),
}
CAVEATS = [
    "The analysis covers the pinned common and Fabric roots; Gradle, Parchment parameter names and other loaders not run.",
    "Direct destroy callbacks return their input state, or propagate the delegated return. Original effects, order and omissions remain.",
    "The old public use method is retained. Only SUCCESS/CONSUME are proven; an external override returning another result is refused.",
    "Tooltip bridge passes null to an unused Level slot. A third-party override may observe null; an untyped null call can be ambiguous.",
    "The old one-argument CCA NBT methods remain; registry-aware overloads forward the same tag once.",
    "Mutable channel fields remain public. No project mutation is allowed. A changed ID after registration is explicitly rejected.",
    "Play S2C is registered at the end of main; stable IDs can initialize earlier. The typed receiver already executes on the client.",
    "The config prelaunch key follows its initializer interface. No third-party lookups of the retired key are claimed.",
    "No project ZIP, resources beyond the config key, active graph, runtime, public API compatibility or second hop is certified.",
]


def identity():
    paths = [HERE, HERE.parent / "fabric_port.py", *(RULES / p for p in (
        "OfficialProjection.java", "OfficialTransport.java", "TransitiveAccess.java")),
             *(RULES.parent / p for p in ("__init__.py", "qualified_h1.py", "qualified_layout.py",
                                          "artifact.py", "route.py"))]
    return digest(render_json({p.relative_to(HERE.parent).as_posix(): digest(p.read_bytes()) for p in paths}))


def declarations(tree):
    """Check direct declarations, not the effective Gradle build."""
    props = {}
    for line in decode(tree, PROPERTIES).splitlines():
        if not line.strip() or line.lstrip().startswith(("#", "!")):
            continue
        key, eq, value = line.partition("=")
        require(eq and key and key == key.strip() and key not in props and not line.endswith("\\")
                and re.fullmatch(r"[A-Za-z0-9_./-]+", key), "ambiguous property")
        props[key] = value
    require(PROPERTIES_REQUIRED.items() <= props.items() and MOD_ID.fullmatch(props.get("mod_id", "")),
            "unsupported source dependency declarations")
    for module, expected in DEPENDENCIES.items():
        raw = decode(tree, module + "/build.gradle")
        require(not re.search(r"/\*|\x00|\\u|'''|\"\"\"", raw), "ambiguous project declarations")
        lines = [s.strip() for s in raw.splitlines() if s.strip() and not s.lstrip().startswith("//")]
        require("dependencies {" in lines, "missing declared dependencies")
        offset = lines.index("dependencies {") + 1
        require(lines[offset:offset+len(expected)+1] == [*expected, "}"], "unsupported declared classpath")
        if module == "fabric":
            for item in ('source(project(":common").sourceSets.main.allSource)',
                         'from project(":common").sourceSets.main.resources', "id 'fabric-loom' version '1.7-SNAPSHOT'"):
                require(lines.count(item) == 1, "unreviewed shared source shape")
        else:
            require(lines.count("version(minecraft_version)") == 1, "unreviewed common declaration")

    relevant = sorted(p for p in tree if p.startswith(("common/", "fabric/")))
    require(not any(n.endswith((".kt", ".scala", ".groovy", ".accesswidener", ".class", ".jar", ".kts"))
                    for n in relevant), "unsupported author source")
    files = _source_groups(tree, ROOTS, "official-named modules")
    require(files == [n for n in relevant if n.endswith(".java")] and
            len({n.split("/src/main/java/", 1)[1].casefold() for n in files}) == len(files),
            "duplicate or additional source roots")
    require([n for n in relevant if n.endswith("/fabric.mod.json")] == [METADATA], "ambiguous Fabric descriptor")
    meta = json_object(tree[METADATA].contents, METADATA)
    entry = meta.get("entrypoints")
    require(type(meta.get("schemaVersion")) is int and meta["schemaVersion"] == 1 and meta.get("environment") == "*"
            and isinstance(entry, dict) and set(entry) == set(ROLES) and not
            {"languageAdapters", "accessWidener", "jars"} & meta.keys(), "unreviewed entrypoint graph")
    for name in ROLES:
        value = entry[name]
        require(isinstance(value, list) and len(value) == 1 and isinstance(value[0], str)
                and ALLOWED_PACKAGE.fullmatch(value[0]) and ROOTS[1]+"/"+value[0].replace(".", "/")+".java" in files,
                "missing explicit Fabric implementation: " + name)
    symbols = tuple(entry[key][0] for key in ROLES)
    require(len(set(symbols)) == len(symbols), "multiply owned implementation")
    return files, symbols


def config_key(row):
    original = json_object(row.contents, METADATA)
    require(isinstance(original.get("entrypoints"), dict) and set(original["entrypoints"]) == set(ROLES),
            "unknown config entrypoint shape")
    pattern = rb'"spectrelib"(?=\s*:)'
    require(len(re.findall(pattern, row.contents)) == 1, "ambiguous config key spelling")
    data = re.sub(pattern, b'"spectrelib-config"', row.contents)
    expected = {"spectrelib-config" if k == "spectrelib" else k: v for k, v in original["entrypoints"].items()}
    require(json_object(data, METADATA) == original | {"entrypoints": expected}, "config consumer differs")
    return Entry(data, row.mode)


def fingerprint(path):
    state = sha256()
    with ZipFile(path) as jar:
        names = sorted(n for n in jar.namelist() if n.endswith(".class") and n.split("/")[-1] != "module-info.class")
        require(names and len(set(names)) == len(names), "invalid class inventory")
        for name in names:
            state.update(name.encode() + b"\0" + sha256(jar.read(name)).digest())
    return state.hexdigest()


def classpath(version, game, libraries):
    pin = PAIRS[version]
    require(fingerprint(game) == pin["game"] and len(libraries) >= 3
            and fingerprint(libraries[0]) == pin["libraries"], "unverified named game or dependency inventory")
    keys = [p.stem for p in libraries]
    require(keys.count(pin["loader"]) == keys.count(pin["mixin"]) == 1, "unreviewed Loader or Mixin")
    seen = set()
    for path in (game, *libraries):
        with ZipFile(path) as jar:
            for item in jar.namelist():
                if not item.endswith(".class") or item.split("/")[-1] == "module-info.class":
                    continue
                require(item not in seen, "duplicate classpath owner")
                seen.add(item)
                if item.startswith("META-INF/versions/"):
                    require(not re.search(r"/(net/(?:minecraft|fabricmc)/|org/(?:ladysnake|spongepowered|joml)/|"
                                          r"dev/onyxstudios/|com/illusivesoulworks/|com/mojang/)", item)
                            or path.stem == pin["loader"], "unreviewed SDK multi-release class")
                if item.startswith(("net/fabricmc/", "org/spongepowered/", "org/ladysnake/",
                                    "dev/onyxstudios/cca/", "com/illusivesoulworks/spectrelib/")):
                    require(path == libraries[0] or path.stem in {pin["loader"], pin["mixin"]},
                            "unexpected dependency class owner")


def transitive(data, revision):
    """Select only real, transitive, public-access declarations, never an author overlay."""
    selections = []
    with ZipFile(BytesIO(data)) as outer:
        for module, wanted in ACCESS.items():
            path = f"META-INF/jars/{module}-{revision}.jar"
            require(outer.namelist().count(path) == 1, "missing access module")
            with ZipFile(BytesIO(outer.read(path))) as inner:
                meta = json_object(inner.read("fabric.mod.json"), module)
                require(meta.get("id") == module and isinstance(meta.get("accessWidener"), str)
                        and inner.namelist().count(meta["accessWidener"]) == 1, "unowned access declaration")
                rows = inner.read(meta["accessWidener"]).decode().splitlines()
                require(rows and rows[0].split() == ["accessWidener", "v2", "intermediary"], "wrong access namespace")
                lines = [" ".join(t.split()) for t in rows[1:]]
                for rule in wanted:
                    entry = "transitive-accessible " + rule
                    require(lines.count(entry) == 1, "absent or duplicate transitive access")
                    selections.append(entry)
    return "\n".join(selections) + "\n"


class Runner(Compiler):
    def __init__(self, work, tools, mappings, loader):
        home = os.environ.get("JAVA_HOME")
        require(home and Path(home).is_absolute(), "set JAVA_HOME to a trusted JDK 21")
        self.bin = Path(home).resolve(strict=True) / "bin"
        self.work, self.empty = work, work / "empty"
        self.empty.mkdir()
        require(self.run("javac", "-version").startswith("javac 21."), "trusted JDK 21 required")
        require(mappings.stem == MAPPING_IO and loader.stem == PAIRS[TARGET]["loader"], "unverified access tools")
        self.cp = self.path([work / "tools", *tools, mappings, loader])
        self.run("javac", "--release", "21", "-proc:none", "-implicit:none", "-encoding", "UTF-8",
                 "-sourcepath", self.empty, "-processorpath", self.empty, "-Xlint:all", "-Werror",
                 "-cp", self.path([*tools, mappings, loader]), "-d", work / "tools",
                 *(RULES / p for p in ("OfficialProjection.java", "OfficialTransport.java", "TransitiveAccess.java")))

    def classes(self, role, directory, files, cp, java):
        require(files and sum(len(str(directory / f)) + 1 for f in files) < (23500 if os.name == "nt" else 115000),
                "source list too long")
        out = self.work / role
        out.mkdir()
        self.run("javac", "-J-XX:ActiveProcessorCount=2", "-J-Xmx650m", "--release", str(java),
                 "-encoding", "UTF-8", "-proc:none", "-implicit:none", "-processorpath", self.empty,
                 "-sourcepath", self.empty, "-classpath", self.path(cp), "-d", out, *(directory / p for p in files))
        names = sorted(f.relative_to(out).as_posix() for f in out.rglob("*.class"))
        require(names, "no output classes")
        return names


def absolute(raw):
    require(isinstance(raw, str) and Path(raw).is_absolute(), "absolute path required")
    return raw


def environment(raw, source, work):
    require(isinstance(raw, dict) and set(raw) == {"inputs", "mapping_io", "upstream"},
            "unreviewed environment fields")
    tools, old, new, new_libs, old_libs = profile_inputs(raw["inputs"], source, work)
    cp = {SOURCE: (old, old_libs), TARGET: (new, new_libs)}
    for version, (game, libraries) in cp.items():
        classpath(version, game, libraries)
    mappings = work / (MAPPING_IO + ".jar")
    mappings.write_bytes(checked_bytes(absolute(raw["mapping_io"]), MAPPING_IO, source, 2 * 1024**2))
    runner = Runner(work, tools, mappings, next(p for p in new_libs if p.stem == PAIRS[TARGET]["loader"]))
    require(isinstance(raw["upstream"], dict) and raw["upstream"].keys() == PAIRS.keys(), "both APIs required")
    paths, proof = {}, {}
    for version, pin in PAIRS.items():
        names = raw["upstream"][version]
        require(isinstance(names, dict) and set(names) == {"tiny", "spectre", "fapi"}, "missing access inputs")
        inputs = {role: checked_bytes(absolute(path), pin[role], source, 16 * 1024**2) for role, path in names.items()}
        game, libraries = cp[version]
        tiny = work / (version + ".tiny")
        spec = work / (version + "-common.jar")
        rules = work / (version + "-access.txt")
        overlay = work / (version + "-access.jar")
        tiny.write_bytes(inputs["tiny"])
        spec.write_bytes(inputs["spectre"])
        rules.write_text(transitive(inputs["fapi"], pin["revision"]), encoding="UTF-8")
        lines = runner.rule("TransitiveAccess", tiny, rules, game, overlay)
        support = tuple(t for t in libraries[1:] if t.stem != pin["loader"])
        paths[version] = {"common": (game, spec, *support), "fabric": (overlay, game, *libraries)}
        proof[version] = {"game_api_classes_sha256": pin["game"], "dependency_classes_sha256": pin["libraries"],
                          "transitive_access": lines.splitlines(), "access_overlay_classes_sha256": fingerprint(overlay)}
    return runner, paths, proof


def bind_services(tree, proof):
    rows = proof["registryServices"]
    require(isinstance(rows, list) and len(rows) == len(set(rows)), "unreviewed registry providers")
    for row in rows:
        face, sep, provider = row.partition("=")
        require(sep and ALLOWED_PACKAGE.fullmatch(face) and ALLOWED_PACKAGE.fullmatch(provider),
                "invalid registry service")
        name = "src/main/resources/META-INF/services/" + face
        require(decode(tree, "fabric/" + name).strip() == provider and "common/" + name not in tree,
                "unverified effect registry service")


def consent(report, intent, sha, source):
    require((intent is None) == (sha is None), "supply both intent and its independent pin")
    proposal = render_json({"kind": "fabric-official-common-scope.v1", "schema": 1,
                            **{k: report[k] for k in (
                                "source_tree_sha256", "intermediate_tree_sha256", "profile_sha256", "sdk_lock_sha256",
                                "rules_sha256", "bindings", "registry_services", "changes", "caveats")}})
    require(len(proposal) < MAX_PROFILE, "oversized project review")
    if intent is None:
        return {"status": "REVIEW_REQUIRED", "review_document_utf8": proposal.decode(),
                "review_sha256": digest(proposal)}
    require(checked_bytes(intent, sha, source, MAX_PROFILE) == proposal, "intent does not cover this project")
    return {"status": "INTERMEDIATE_ONLY", "review_sha256": digest(proposal)}


def stage(source, lock, profile, trusted, work, intent=None, intent_sha=None):
    """In-memory candidate; never write author sources or deliver a preview as a project."""
    require(source.absolute() == source.resolve(strict=True), "canonical source root required")
    source = source.resolve()
    raw = checked_bytes(profile, trusted, source, MAX_PROFILE)
    doc = json_object(raw, "official common profile")
    require(set(doc) == {"schema", "kind", "source_tree_sha256", "sdk_lock_sha256", "environment"}
            and doc["kind"] == PROFILE and type(doc["schema"]) is int and doc["schema"] == 1,
            "unrecognized common + Fabric profile")
    tree = scan(source)
    require(RECEIPT not in tree and tree_digest(tree) == doc["source_tree_sha256"], "unreviewed source tree")
    targets, sdk = pin_lock(checked_bytes(lock, doc["sdk_lock_sha256"], source, MAX_PROFILE))
    require(targets[TARGET]["loader"] == "0.18.4", "wrong H1 Loader")
    units, owners = declarations(tree)
    shared = [n for n in units if n.startswith("common/")]
    code = identity()
    runner, cp, evidence = environment(doc["environment"], source, work)
    start, draft = work / "original", work / "draft"
    write_tree(start, {n: tree[n] for n in units})
    files = work / "files.txt"
    files.write_text("".join(p + "\n" for p in units), encoding="utf-8")
    value = runner.rule("OfficialProjection", start, draft, files, runner.path(cp[SOURCE]["fabric"]),
                        runner.path(cp[TARGET]["fabric"]), *owners)
    proof = json_object(value.encode(), "official API binding report")
    require(proof.get("targetErrors") == 0 and not proof.get("diagnostics"),
            "unresolved target projection: " + str(proof.get("diagnostics"))[:640])
    bind_services(tree, proof)
    generated = scan(draft)
    require(generated.keys() == set(units) and all(row.contents for row in generated.values()),
            "incomplete projection")
    staged = dict(tree)
    witnessed = {row["path"] for row in proof["sites"]}
    require(witnessed <= generated.keys(), "unowned binding")
    for name in units:
        if generated[name].contents != tree[name].contents:
            require(name in witnessed, "unwitnessed source mutation")
            staged[name] = Entry(generated[name].contents, tree[name].mode)
    staged[METADATA] = config_key(tree[METADATA])
    counts = {}
    for version, directory, java in ((SOURCE, start, 17), (TARGET, draft, 21)):
        common = runner.classes(version + "-common", directory, shared, cp[version]["common"], java)
        combined = runner.classes(version + "-fabric", directory, units, cp[version]["fabric"], java)
        require(set(common) <= set(combined), "common compilation missing from Fabric")
        counts[version] = {"java": java, "common_classes": len(common), "combined_classes": len(combined),
                           "output_names_sha256": digest(render_json([common, combined]))}
    require(tree == scan(source) and code == identity(), "inputs changed during projection")
    result = {"kind": KIND, "schema": 1, "from": SOURCE, "to": TARGET, "source_tree_sha256": tree_digest(tree),
              "sdk_lock_sha256": sdk, "profile_sha256": trusted, "rules_sha256": code, "access": evidence,
              "bindings": proof["sites"], "registry_services": proof["registryServices"],
              "intermediate_tree_sha256": tree_digest(staged), "caveats": CAVEATS,
              "changes": [{"path": name, "before": digest(tree[name].contents),
                           "after": digest(staged[name].contents)} for name in sorted(staged) if tree[name] != staged[name]],
              "java_sources": {"common": len(shared), "combined": len(units)}, "independent_no_processors": counts,
              "effective_target_graph": "NOT_VERIFIED", "artifact_build": "NOT_RUN", "handoff": "NOT_ADMITTED",
              "linux_candidate": "NOT_RUN", "linux_headless": "NOT_RUN"}
    result.update(consent(result, intent, intent_sha, source))
    require(len(render_json(result)) < 2 * MAX_PROFILE, "oversized preview")
    return (staged if result["status"] == "INTERMEDIATE_ONLY" else None), result


def main(argv=None):
    cli = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    for name in ("src", "lock", "profile"):
        cli.add_argument("--" + name, type=Path, required=True)
    cli.add_argument("--trusted-profile-sha256", required=True)
    cli.add_argument("--intent", type=Path)
    cli.add_argument("--trusted-intent-sha256")
    args = cli.parse_args(argv)
    try:
        with TemporaryDirectory(prefix="modporter-official-common-") as tmp:
            _, report = stage(args.src, args.lock, args.profile, args.trusted_profile_sha256,
                              Path(tmp).resolve(), args.intent, args.trusted_intent_sha256)
            sys.stdout.buffer.write(render_json(report))
        return 0
    except (Refused, OSError, ValueError, TypeError, KeyError, BadZipFile, subprocess.SubprocessError,
            RecursionError, StopIteration) as err:
        print("Fabric official Java projection refused:", err, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
