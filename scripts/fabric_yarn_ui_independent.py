#!/usr/bin/env python3
"""Verify a private, reviewed Yarn UI pass with JDK 21, Mixin AP and Tiny.

Independent non-release archive only. This never runs an author build,
replaces Loom, invokes a game, admits a handoff or generates a Linux pass.
"""
from __future__ import annotations

import argparse
from io import BytesIO
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import BadZipFile, ZipFile

import fabric_independent_h1 as independent
import fabric_yarn_independent as yarn
from fabric.qualified_h1 import (Compiler, MAX_PROFILE, SOURCE, TARGET, checked_bytes, profile_inputs)
from fabric.route import (BUILD, Entry, RECEIPT, Refused, _check_authored_png, decode, digest,
                          json_object, render_json, require, scan, source_layout, tree_digest)
from fabric.yarn_h1 import unconditional_clients
from fabric.yarn_list import METADATA, mapping_pair, roles
from fabric.yarn_ui import (ACCESS, ACCESS_PIN, EXTRA, MATRIX, RESOURCE_ROOT, contract, identity, stage)
from fabric_port import publish

HERE = Path(__file__).resolve()
SELECTORS = yarn.SELECTORS.with_name("YarnUiSelectors.java")
KIND = "fabric-yarn-ui-independent.v1"
PACKAGE = "fabric-yarn-ui-packaging.v1"
PROTECTED = yarn.PROTECTED | {"client_visual": "NOT_RUN", "author_tasks": "NOT_RUN", "quilt_launch": "NOT_RUN"}
LOGS = yarn.LOGS | {"logs/reversed.log", "logs/access.log"}
MANIFEST = (b"Manifest-Version: 1.0\r\nFabric-Mapping-Namespace: intermediary\r\n"
            b"ModPorter-Build: independent-fabric-yarn-ui-v1\r\nModPorter-Loom-Primary: false\r\n\r\n")
INTERMEDIARY = "7f2f47f01e4977485b41233cab50d1b21f308cbfa1748975c61f9526505567ee"
ACCESS_INTERMEDIARY = "24e9290640a607eb59df9e5cc7c537564620b0c73da75ad893d91b45a95cecfe"
OVERLAY_INTERMEDIARY = {
    "net/minecraft/class_339.class": "4ef327b33e798f228c96693d1e923012153e56ff3d0070ee51a5e39c42e20e91",
    "net/minecraft/class_350.class": "fe499a10185b5385d83d4576a6126664bc7c5421440f4c27aeb30c8f79e4815e",
}
# Reviewed runtime modules from Fabric API 0.116.7+1.21.1. No bundled loader,
# false fallback from Quilt, standalone replacement, or repack of a dependency.
PINS = {
    "fabric-api-base": ("0.4.42+6573ed8c19",
                            "1def6e18f8b56c566b2b3d6ec40d3528457787fcaf09ad093312377b0ff24126"),
    "fabric-key-binding-api-v1": ("1.0.47+0af3f5a719",
                            "e5a4a7d9faf54048e404fa66ea5b748182fc90ccac32c74d2569665858f494d9"),
    "fabric-lifecycle-events-v1": ("2.6.0+0865547519",
                            "010b9a23f98b7ff3fa1566ecd7581b82ccb43f14d9f0c8b00be836c57ec1db92"),
    "fabric-resource-loader-v0": ("1.3.1+5b5275af19",
                            "03c15ff10eb44e6402a8f40ee49d8fec19638c67951cd190184433de3557bff5"),
    "fabric-screen-api-v1": ("2.0.25+8b68f1c719",
                            "404939a0039ec9db0d4157a62a6c6b16452683351fd8a55b163fced4ae66e13c"),
}
EXTRA_PROCESSOR = "com.llamalad7.mixinextras.ap.MixinExtrasAP"


def require_plan(report, name, raw):
    require(report.get("kind") == "fabric-yarn-ui-pass.v1" and report.get("from") == SOURCE
            and report.get("to") == TARGET and report.get("status") == "INTERMEDIATE_ONLY"
            and report.get("intent_accepted") is True and report["review_sha256"] == digest(raw["intent"])
            and report["review_document_utf8"].encode() == raw["intent"]
            and report.get("rules_sha256") == identity() and report["source_tree_sha256"] == name
            and report["profile_sha256"] == digest(raw["profile"]) and report["sdk_lock_sha256"] == digest(raw["sdk"])
            and report["target_javac_errors_without_processors"] == [] and report["handoff"] == "NOT_ADMITTED"
            and report["effective_target_graph"] == "NOT_VERIFIED" and report["artifact_build"] == "NOT_RUN"
            and report["linux_candidate"] == report["linux_headless"] == report["client_visual"] == "NOT_RUN",
            "need the exact signed-off UI intermediate, not an admitted build or review draft")


def reviewed_version(recipe, original, raw):
    # No Gradle evaluation. Require an independent operator decision about a
    # tag and the non-local module set. This is not a release/version oracle.
    require(set(recipe) == {"kind", "current_tag", "client_intermediary", "modules", "ui_intent_sha256", "scope"}
            and recipe["kind"] == PACKAGE and recipe["ui_intent_sha256"] == digest(raw["intent"])
            and recipe["scope"] == "PRIVATE_INDEPENDENT_CLIENT_CHECK"
            and isinstance(recipe["modules"], dict) and recipe["modules"].keys() == PINS.keys()
            and isinstance(recipe["current_tag"], str)
            and re.fullmatch(r"v(?:0|[1-9][0-9]{0,7})(?:\.(?:0|[1-9][0-9]{0,7})){2}", recipe["current_tag"]),
            "expected exact private UI recipe, stable tag and runtime modules")
    meta, _, _, _, _ = contract(original)
    require(isinstance(meta.get("id"), str) and re.fullmatch(r"[a-z][a-z0-9_-]{1,63}", meta["id"])
            and meta.get("version") == "$version" and original[METADATA].contents.count(b"$") == 1,
            "expected simple id and sole version substitution")
    # Set a distinct, conspicuously diagnostic version. Keep upstream files
    # unchanged. No release/upload/changelog task can be driven by this tool.
    version = recipe["current_tag"][1:] + "+mc" + TARGET + ".independent"
    return meta["id"], version


def require_nonlocal(source):
    for key in ("fabric-api", "fabric-loader"):
        path = source.parent / ("." + key + "-local")
        require(not path.exists() and not path.is_symlink(), "local Gradle dependency override outside reviewed scope")


def reviewed_modules(tree):
    # The only supported includeMod wiring is the non-local module set
    # below. This is a syntax guard, NOT a claim about the Gradle task graph.
    build = decode(tree, BUILD).replace("\r\n", "\n")
    lines = [s.strip() for s in build.splitlines() if s.strip()]
    require(lines.count("dependencies {") == 1 and not any("/*" in s or "*/" in s or "'''" in s
            or '"""' in s for s in lines), "unsupported UI build declarations")
    start = lines.index("dependencies {") + 1
    require("}" in lines[start:], "missing dependency terminator")
    expected = {'minecraft "com.mojang:minecraft:$project.minecraft_version"',
                'mappings "net.fabricmc:yarn:$project.yarn_mappings:v2"',
                'mod "fabric-loader", "net.fabricmc:fabric-loader:$project.loader_version"',
                'compileOnly "org.quiltmc:quilt-loader:$project.quilt_loader_version"'}
    includes = {'includeMod "fabric-api", fabricApi.module("' + k + '", project.fabric_version)' for k in PINS}
    block = lines[start:lines.index("}", start)]
    require(len(block) == len(expected | includes) and set(block) == expected | includes
            and sum(s.count("includeMod") for s in lines) == len(includes), "different runtime module roles")


def package_inputs(doc, source, work):
    result = {}
    def checked(path, pin, size):
        require(isinstance(path, str) and Path(path).is_absolute(), "expected absolute local JAR")
        return checked_bytes(path, pin, source, size)
    inter = work / "access-intermediary.jar"
    inter.write_bytes(checked(doc["client_intermediary"], INTERMEDIARY, 64 * 1024**2))
    for module, (version, pin) in sorted(PINS.items()):
        data = checked(doc["modules"][module], pin, 1024**2)
        with ZipFile(BytesIO(data)) as jar:
            meta = json_object(jar.read("fabric.mod.json"), "runtime module")
            require(meta.get("id") == module and meta.get("version") == version, "incorrect runtime module")
        independent.put(result, "META-INF/jars/" + module + "-" + version + ".jar", data)
    return inter, result


def processors(libs, tools, extra):
    by_pin = {p.stem: p for p in libs}
    with ZipFile(by_pin[independent.LOADER]) as loader:
        installer = json_object(loader.read("fabric-installer.json"), "Loader installer")
    order = [v["sha256"] for v in installer["libraries"]["common"]]
    require(len(order) == len(set(order)) == 6 and order[-1] == independent.MIXIN
            and set(order) <= by_pin.keys(), "incomplete or conflicting installer closure")
    with ZipFile(by_pin[independent.MIXIN]) as mixin:
        service = mixin.read("META-INF/services/javax.annotation.processing.Processor").decode()
    require(tuple(service.splitlines()) == independent.PROCESSORS, "unexpected Mixin processor list")
    ap = tuple(by_pin[k] for k in order) + (tools["extensions"], tools["mapping_io"])
    require(digest(extra.read_bytes()) == EXTRA, "Loader's MixinExtras changed")
    with ZipFile(extra) as jar:
        require(EXTRA_PROCESSOR.replace(".", "/") + ".class" in jar.namelist(), "missing MixinExtras processor")
    return (*ap, extra)


def validate_selectors(refmap, owners, rows, tiny):
    # Derive the Tiny shadow row independently from the two real classfiles
    # and mapped SDK. The AP is not allowed to attest to its own output.
    checks, shadows = {}, []
    for line in rows.splitlines():
        fields = line.split("\t")
        require(all(fields), "empty selector field")
        if fields[0] == "FIELD":
            require(len(fields) == 5 and fields[1] in owners and fields[2] == "J"
                    and fields[3] != fields[4], "foreign or unsupported Mixin shadow")
            shadows.append(line)
        else:
            require(len(fields) == 3, "invalid selector record")
            owner, key, destination = fields
            group = checks.setdefault(owner, {})
            require(owner in owners and key not in group, "foreign or duplicate Mixin selector")
            group[key] = destination
    require(len(shadows) == 1 and tiny == ("v1\tnamed\tintermediary\n" + shadows[0] + "\n").encode(),
            "missing or inconsistent AP shadow remap")
    doc = json_object(refmap, "processor refmap")
    require(owners and checks.keys() == owners and doc == {"mappings": checks, "data": {"named:intermediary": checks}},
            "incomplete or incorrect refmap bindings")
    return {"owners": len(checks), "selectors": sum(map(len, checks.values())), "shadows": len(shadows),
            "refmap_sha256": digest(refmap), "ap_map_sha256": digest(tiny)}


def check_access(proof, emitted):
    spec = proof["declarations"].encode()
    require(proof.get("namespace") == "intermediary" and proof.get("spec_sha256") == digest(spec)
            == ACCESS_INTERMEDIARY and proof["targets"] == OVERLAY_INTERMEDIARY
            and {p: digest(v.contents) for p, v in emitted.items()} == OVERLAY_INTERMEDIARY,
            "different intermediary access change")
    return spec


def assets(original, tree, layout, version, includes, refname, access):
    initial, config_name, _, _, _ = contract(original)
    meta = json_object(tree[METADATA].contents, METADATA)
    require(meta.get("accessWidener") == ACCESS and meta.get("id") == initial["id"]
            and meta.get("version") == "$version" and not {"jars", "languageAdapters"} & meta.keys()
            and meta["mixins"] == initial["mixins"], "unexpected UI metadata changes")
    active = unconditional_clients(tree, layout, {"mixin_declarations": meta["mixins"]})
    owners = {name.replace(".", "/") for name in active}
    config = json_object(tree[config_name].contents, config_name)
    require(len(config["client"]) == len(owners) > 0 and "refmap" not in config, "existing or ambiguous refmap")
    config["refmap"] = refname

    entries = meta["entrypoints"]
    require(isinstance(entries, dict) and "client" in entries and all(isinstance(v, list) and v for v in entries.values()),
            "expected plain client entrypoints")
    points = set()
    for group in entries.values():
        for name in group:
            require(isinstance(name, str) and re.fullmatch(r"(?:[A-Za-z_][A-Za-z_0-9]*\.)+[A-Za-z_][A-Za-z_0-9]*", name),
                    "expected Java class entrypoint")
            points.add(name.replace(".", "/") + ".class")

    files = {}
    meta["version"] = version
    meta["jars"] = [{"file": path} for path in sorted(includes)]
    for name, blob in includes.items():
        independent.put(files, name, blob)
    independent.put(files, "LICENSE", original["LICENSE"].contents)
    icons, languages = 0, 0
    require(set(original) <= tree.keys(), "dropped original inputs")
    for name, item in sorted(tree.items()):
        if not name.startswith(RESOURCE_ROOT):
            require(not name.startswith("src/") or name.endswith(".java"), "unreviewed resource root")
            continue
        data = item.contents
        path = name.removeprefix(RESOURCE_ROOT)
        if name == METADATA:
            data = render_json(meta)
        elif name == config_name:
            data = render_json(config)
        elif path == ACCESS:
            require(digest(data) == ACCESS_PIN, "named widener changed")
            data = access
        else:
            require(original.get(name) == item, "unreviewed author resource edit")
            require(path.startswith(("assets/", "programmer_art/assets/", "high_contrast/assets/")),
                    "unreviewed resource location")
            if path.endswith(".png"):
                _check_authored_png(data, path)
                icons += 1
            elif "/lang/" in path and path.endswith(".json"):
                obj = json_object(data, path)
                require(all(isinstance(v, str) for v in obj.values()), "expected ordinary translations")
                languages += 1
            else:
                raise Refused("unsupported UI resource: " + path)
        independent.put(files, path, data)
    require(meta["icon"] in files and languages and icons, "missing client assets")
    return files, owners, points, {"translations": languages, "png": icons, "access_sha256": digest(access),
                                  "nested": {k: digest(v) for k, v in includes.items()}}


def compile_ap(runner, sources, cp, processors, refname, raw, reverse=False):
    work = runner.work
    output = work / ("reversed" if reverse else "fabric")
    tiny = work / ("reversed.tiny" if reverse else "ap.tiny")
    output.mkdir()
    log = runner.run("javac", "-J-XX:ActiveProcessorCount=2", "-J-Xmx640m", "--release", "21",
                     "-encoding", "UTF-8", "-g", "-implicit:none", "-proc:full", "-sourcepath", runner.empty,
                     "-processorpath", Compiler.path(processors), "-processor",
                     ",".join((EXTRA_PROCESSOR, *independent.PROCESSORS)),
                     "-AinMapFileNamedIntermediary=" + str(raw), "-AoutMapFileNamedIntermediary=" + str(tiny),
                     "-AoutRefMapFile=" + str(output / refname), "-AdefaultObfuscationEnv=named:intermediary",
                     "-cp", Compiler.path(cp), "-d", output, *(work / "app" / p for p in sorted(sources)))
    classes = independent.compiled(output, sources)
    inventory = {p.relative_to(output).as_posix() for p in output.rglob("*") if p.is_file()}
    require(inventory == classes.keys() | {refname}, "unexpected compiler output")
    return (classes, (output / refname).read_bytes(), tiny.read_bytes()), log


def produce(original, tree, version, refname, includes, runner, snapshot, ap, inter, epoch):
    work, root, projection = runner.work, runner.work / "app", runner.work / "stage"
    tools, game, libs = snapshot
    loader = next(p for p in libs if p.stem == independent.LOADER)
    access_log = runner.run("java", "-XX:ActiveProcessorCount=2", "-Xmx256m", "-cp",
                            Compiler.path([projection / "tools", *tools, loader]),
                            "ListAccessBridge", "intermediary", inter, work / "inter-access")
    access = check_access(json_object(access_log.encode(), "access proof"), scan(work / "inter-access"))
    layout = source_layout(decode(tree, BUILD))
    files, owners, points, details = assets(original, tree, layout, version, includes, refname, access)
    sources = yarn.compile_tree(tree, layout, root)
    named, raw, table_log = runner.tables(projection / (TARGET + "-yarn.jar"))
    runner.run("javac", "-proc:none", "-implicit:none", "--release", "21", "-encoding", "UTF-8",
               "-sourcepath", runner.empty, "-processorpath", runner.empty, "-Xlint:all", "-Werror",
               "-cp", runner.toolcp, "-d", work / "tools", SELECTORS)
    primary = (projection / "access", game)
    first, log = compile_ap(runner, sources, (*primary, *libs, ap[-1]), ap, refname, raw)
    second, reversed_log = compile_ap(runner, sources, (*primary, libs[-1], *libs[:-1], ap[-1]), ap, refname, raw, True)
    require(first == second and scan(root) == sources, "different Fabric/Quilt classpath results or mutated sources")
    classes, refmap, tiny = first
    require({m + ".class" for m in owners} | points <= classes.keys(), "missing Mixin/entrypoint class")
    independent.put(files, refname, refmap)
    # Only project classes are remapped. No embedded JAR is repacked and
    # neither SDK overlays nor tooling are ever copied into the archive.
    remapped, audit = runner.remap(independent.jar_bytes(classes, epoch), named, game, classes, MANIFEST)
    selectors = runner.command("YarnUiSelectors", named, game, work / "input.jar", work / "mapped.jar")
    proof = validate_selectors(refmap, owners, selectors, tiny)
    for key, data in files.items():
        independent.put(remapped, key, data)
    result = independent.jar_bytes(remapped, epoch)
    require(len(result) <= 64 * 1024**2, "independent archive exceeds cache limit")
    logs = {f"logs/{k}.log": Entry((value.strip() + "\n").encode(), independent.FILE)
            for k, value in {"compiler": log, "reversed": reversed_log, "access": access_log,
                             "mappings": table_log, "selectors": selectors, "references": audit}.items()}
    summary = {"sources": len(sources), "classes": len(classes), "entries": len(remapped), "resources": details,
               "loader_order": "SAME_CLASSES_REFMAP_AND_SHADOWS",
               "named_classes": digest(render_json({p: digest(v) for p, v in classes.items()})),
               "intermediary_classes": digest(render_json({p: digest(remapped[p]) for p in classes})),
               "mappings_sha256": yarn.NAMED_TABLE, "verified_references": audit, "ap": proof,
               "scope": "private client; independent assembly, no author tasks, launch or visuals"}
    return result, summary, logs


def cached(destination, receipt_sha, owner, trusted, name):
    require(destination.resolve(strict=True) == destination and
            {p.name for p in destination.iterdir()} == {independent.RECORD, name, "logs"},
            "invalid independent archive directory")
    record = checked_bytes(destination / independent.RECORD, receipt_sha, owner, MAX_PROFILE)
    data = json_object(record, "independent Yarn UI receipt")
    require(data.get("kind") == KIND and data.get("status") == independent.LABEL and
            data.get("inputs_sha256") == trusted == digest(render_json(data["inputs"])) and
            data.get("archive", {}).get("name") == name and all(data.get(k) == v for k, v in PROTECTED.items()),
            "different inputs, toolchain or promoted independent receipt")
    expected = data.get("logs_sha256")
    folder = destination / "logs"
    require(isinstance(expected, dict) and expected.keys() == LOGS and not folder.is_symlink() and
            folder.is_dir() and {"logs/" + p.name for p in folder.iterdir()} == LOGS, "invalid log inventory")
    for path, sha in expected.items():
        checked_bytes(destination / path, sha, owner, 2 * 1024**2)
    archive = data["archive"]
    raw = checked_bytes(destination / name, archive["sha256"], owner, 64 * 1024**2)
    require(len(raw) == archive["bytes"], "archive size mismatch")
    return archive


def run(args):
    src, out = args.src.absolute(), args.out.absolute()
    require(src.resolve(strict=True) == src and out.parent.resolve(strict=True) == out.parent and
            not out.is_symlink() and not src.is_relative_to(out) and not out.is_relative_to(src),
            "use separate canonical source and output paths")
    require(out.is_dir() if args.reuse_receipt_sha256 else not out.exists(),
            "use a fresh output or explicitly pin the existing receipt")
    raw = {}
    for key in ("profile", "projection", "toolchain", "intent", "packaging"):
        limit = 900 * 1024 if key == "projection" else MAX_PROFILE
        raw[key] = checked_bytes(getattr(args, key), getattr(args, "trusted_" + key + "_sha256"), src, limit)
    require_nonlocal(src)
    original = scan(src)
    require(RECEIPT not in original, "unexpected handoff record")
    profile = json_object(raw["profile"], "Yarn profile")
    tools = json_object(raw["toolchain"], "independent tools")
    raw["sdk"] = checked_bytes(args.lock, profile["sdk_lock_sha256"], src, MAX_PROFILE)
    report = json_object(raw["projection"], "Yarn reviewed plan")
    require_plan(report, tree_digest(original), raw)
    reviewed_modules(original)
    recipe = json_object(raw["packaging"], "private UI packaging recipe")
    module, version = reviewed_version(recipe, original, raw)
    name, refname = module + "-" + version + ".jar", module + "-refmap.json"
    with TemporaryDirectory(prefix="modporter-yarn-ui-independent-") as temp:
        work = Path(temp).resolve()
        require(not work.is_relative_to(src) and not work.is_relative_to(out), "overlapping temporary workspace")
        paths, epoch = yarn.materialize_toolchain(tools, src, work)
        inter, includes = package_inputs(recipe, src, work)
        runner = yarn.YarnRunner(work, paths)
        code = (HERE, Path(independent.__file__), independent.TOOL, yarn.HERE, yarn.TABLE, yarn.SELECTORS, SELECTORS)
        projection = work / "stage"
        projection.mkdir()
        if args.reuse_receipt_sha256:
            # Validate physical profile bytes even on cache hits. This costs
            # reads, not a Java project compile or a repeated selector run.
            require(mapping_pair(profile["mappings"], src, projection) == report["mappings"], "mapping drift")
            support, old, game, libs, old_libs = profile_inputs(profile["inputs"], src, projection)
            require({SOURCE: roles(SOURCE, old, old_libs), TARGET: roles(TARGET, game, libs, matrix=MATRIX)}
                    == report["loader_overlaps"], "changed loader closure")
            with ZipFile(next(p for p in libs if p.stem == independent.LOADER)) as jar:
                (projection / (EXTRA + ".jar")).write_bytes(jar.read("META-INF/jars/mixinextras-fabric-0.5.0.jar"))
        else:
            # No externally supplied projected source is accepted.
            staged, replay = stage(src, args.lock, args.profile, args.trusted_profile_sha256, projection,
                                   args.intent, args.trusted_intent_sha256)
            require(render_json(replay) == raw["projection"] and tree_digest(staged) == report["intermediate_tree_sha256"],
                    "producer replay differs from approved intermediate")
            def local(row):
                p = projection / (row["sha256"] + ".jar")
                require(digest(p.read_bytes()) == row["sha256"], "snapshot changed")
                return p
            inputs = profile["inputs"]
            support = [local(item) for item in inputs["tools"]]
            game = local(inputs["new_api"])
            libs = [local(item) for item in inputs["libraries"]]
        ap = processors(libs, paths, projection / (EXTRA + ".jar"))
        stamp = {"scheme": KIND, "scope": PROTECTED, "jdk_and_runtime": runner.identity(),
                 "control_sha256": {k: digest(v) for k, v in raw.items()},
                 "source_tree_sha256": tree_digest(original), "projected_tree_sha256": report["intermediate_tree_sha256"],
                 "projection_code_sha256": identity(), "verification_code_sha256": {p.name: digest(p.read_bytes()) for p in code},
                 "tools_sha256": yarn.TOOLS, "access_client_sha256": INTERMEDIARY,
                 "modules_sha256": {p: digest(b) for p, b in includes.items()}, "ap_classpath_sha256": [digest(p.read_bytes()) for p in ap]}
        key = digest(render_json(stamp))
        if args.reuse_receipt_sha256:
            archive = cached(out, args.reuse_receipt_sha256, src, key, name)
            require_nonlocal(src)
            require(scan(src) == original, "source changed during evidence reuse")
            return {"mode": "REUSED_EXACT_EVIDENCE", "receipt_sha256": args.reuse_receipt_sha256,
                    "archive": archive, "inputs_sha256": key, **PROTECTED}
        data, checks, logs = produce(original, staged, version, refname, includes, runner,
                                     (support, game, libs), ap, inter, epoch)
        require_nonlocal(src)
        require(scan(src) == original and stamp["projection_code_sha256"] == identity() and
                stamp["verification_code_sha256"] == {p.name: digest(p.read_bytes()) for p in code},
                "producer or source changed during independent build")
        archive = {"name": name, "sha256": digest(data), "bytes": len(data)}
        receipt = render_json({"kind": KIND, "status": independent.LABEL, "inputs": stamp, "inputs_sha256": key,
                               "archive": archive, "measurements": checks,
                               "logs_sha256": {path: digest(log.contents) for path, log in logs.items()}, **PROTECTED})
        require(len(receipt) <= MAX_PROFILE, "oversized receipt")
        publish(out, (src,), {".": logs | {name: Entry(data, independent.FILE),
                                          independent.RECORD: Entry(receipt, independent.FILE)}})
        return {"mode": "BUILT_INDEPENDENT", "receipt_sha256": digest(receipt), "archive": archive,
                "inputs_sha256": key, **PROTECTED}


def main(argv=None):
    cli = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    for key in ("src", "lock", "out"):
        cli.add_argument("--" + key, type=Path, required=True)
    for key in ("profile", "projection", "toolchain", "intent", "packaging"):
        cli.add_argument("--" + key, type=Path, required=True)
        cli.add_argument("--trusted-" + key + "-sha256", required=True)
    cli.add_argument("--reuse-receipt-sha256")
    try:
        sys.stdout.buffer.write(render_json(run(cli.parse_args(argv))))
        return 0
    except (Refused, OSError, ValueError, TypeError, KeyError, AttributeError, IndexError,
            subprocess.TimeoutExpired, BadZipFile, RecursionError, StopIteration) as ex:
        print("Independent Yarn UI verification refused:", ex, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
