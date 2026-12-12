#!/usr/bin/env python3
"""Build an independent H1 common + Fabric intermediary archive, never a Loom receipt."""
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
import fabric_official_assets as assets
import fabric_official_common as official
from fabric.qualified_h1 import MAX_PROFILE, SOURCE, TARGET, checked_bytes, profile_inputs
from fabric.route import Entry, RECEIPT, Refused, digest, json_object, pin_lock, render_json, require, scan, tree_digest
from fabric_port import publish

HERE = Path(__file__).resolve()
SELECTORS = independent.TOOL.with_name("OfficialSelectors.java")
KIND = "fabric-official-independent.v1"
PROTECTED = dict(independent.PROTECTED, game_entrypoints="NOT_RUN", knot="NOT_RUN")
LOGS = {"logs/fabric.log", "logs/resolve.log", "logs/selectors.log", "logs/assets.json"}
TOOLS = {k: independent.PINS[k] for k in
         ("mapping_io", "tiny_remapper", "extensions", "client", "client_mappings", "intermediary")}
# The runtime modules correspond to the named compile-profile inputs.
# Preserve their complete bytes, names, declaration order and children.
MODULES = {
    "cardinal-components-base": ("6.1.2", "cardinal-components-base-6.1.2.jar",
                                 "78ece555c78aa0e9655d4b90f32efbd6b08066999ccd312ef44ccc1ed326c43c"),
    "cardinal-components-entity": ("6.1.2", "cardinal-components-entity-6.1.2.jar",
                                   "d2623e1e88cce06a028fff36f7291cd10ca0be06814e086cb92ba72400b79efb"),
    "spectrelib": ("0.17.2+1.21", "spectrelib-fabric-0.17.2+1.21.jar",
                   "ff380a45dd85fd4315d23514b8e03108fa3768ce825486e5827a98725df858d5"),
}
LIMITS = (
    "Independent javac/AP/remap on named client API, not a Loom build, graph, dedicated-server or H2 receipt.",
    "Project version annotated with target and producer; declared source timestamp replaces wall-clock build time.",
    "Both Mixin configurations use the same generated refmap, Java 21; Fabric API remains external.",
    "Packs use one target client/data interval. No overlay, filter, DataGen, registry or live reload proof.",
    "Original item tag keys retained, not aliased, including external keys. Other packs can supply different values.",
)


def identity():
    local = (HERE, Path(assets.__file__), Path(independent.__file__), independent.TOOL, SELECTORS,
             HERE.parent / "fabric/catalog.py", HERE.parent / "fabric/effective.py")
    blobs = {p.relative_to(HERE.parent).as_posix(): digest(p.read_bytes()) for p in local}
    return digest(render_json({"producer": blobs, "official_rules": official.identity()}))


def verify_report(report, profile, original, raw):
    targets, sdk = pin_lock(raw["sdk"])
    require(targets[TARGET]["loader"] == "0.18.4" and profile["sdk_lock_sha256"] == sdk and
            profile["kind"] == official.PROFILE and report["kind"] == official.KIND and
            report["from"] == SOURCE and report["to"] == TARGET and report["status"] == "INTERMEDIATE_ONLY" and
            report["rules_sha256"] == official.identity() and report["sdk_lock_sha256"] == sdk and
            report["source_tree_sha256"] == profile["source_tree_sha256"] == tree_digest(original) and
            report["profile_sha256"] == digest(raw["profile"]) and report["review_sha256"] == digest(raw["intent"])
            and report["handoff"] == "NOT_ADMITTED" and report["artifact_build"] == "NOT_RUN" and
            report["linux_candidate"] == report["linux_headless"] == "NOT_RUN" and
            report["effective_target_graph"] == "NOT_VERIFIED", "unverified common + Fabric projection")


def package_inputs(recipe, original, raw):
    require(set(recipe) == {"kind", "schema", "source_tree_sha256", "projection_sha256",
                            "source_date_epoch", "tools", "modules", "resource_review_sha256", "rules_sha256"} and
            type(recipe["schema"]) is int and recipe["schema"] == 1 and recipe["kind"] == KIND and
            recipe["source_tree_sha256"] == tree_digest(original) and recipe["rules_sha256"] == identity() and
            recipe["projection_sha256"] == digest(raw["projection"]) and
            isinstance(recipe["tools"], dict) and recipe["tools"].keys() == TOOLS.keys() and
            isinstance(recipe["modules"], dict) and recipe["modules"].keys() == MODULES.keys(),
            "incomplete or unexpected packaging recipe")
    require(isinstance(recipe["resource_review_sha256"], str) and re.fullmatch(r"[0-9a-f]{64}", recipe["resource_review_sha256"]),
            "missing independent resource review")
    epoch = recipe["source_date_epoch"]
    require(type(epoch) is int and 315532800 <= epoch <= 4102444799, "invalid reviewed timestamp")
    return epoch


def bundled(recipe, src):
    result = {}
    for key, (version, name, pin) in MODULES.items():
        data = checked_bytes(official.absolute(recipe["modules"][key]), pin, src, 8 * 1024**2)
        with ZipFile(BytesIO(data)) as archive:
            meta = json_object(archive.read("fabric.mod.json"), name)
            require(meta["id"] == key and meta["version"] == version and
                    len(set(archive.namelist())) == len(archive.infolist()) and archive.testzip() is None and
                    all(r["file"] in archive.namelist() for r in meta.get("jars", [])), "invalid embedded module")
        independent.put(result, "META-INF/jars/" + name, data)
    return result


def tool_paths(recipe, src, work):
    paths = {}
    for key, pin in TOOLS.items():
        path = work / (key + (".txt" if key == "client_mappings" else ".jar"))
        path.write_bytes(checked_bytes(official.absolute(recipe["tools"][key]), pin, src, 40 * 1024**2))
        paths[key] = path
    with ZipFile(paths["client"]) as client:
        game = json_object(client.read("version.json"), "target version")
        require(game.get("id") == TARGET and game.get("pack_version") == {"resource": 34, "data": 48},
                "unsupported dual-pack runtime")
    return paths


def processors(libs, paths):
    by_pin = {p.stem: p for p in libs}
    with ZipFile(by_pin[independent.LOADER]) as loader:
        installer = json_object(loader.read("fabric-installer.json"), "Fabric installer")
    pins = [dep["sha256"] for dep in installer["libraries"]["common"]]
    require(len(pins) == len(set(pins)) == 6 and pins[-1] == independent.MIXIN and set(pins) <= by_pin.keys(),
            "missing genuine Loader processor closure")
    with ZipFile(by_pin[independent.MIXIN]) as mixin:
        service = mixin.read("META-INF/services/javax.annotation.processing.Processor").decode("utf-8")
        require(tuple(service.splitlines()) == independent.PROCESSORS, "unverified Mixin processors")
    return (*[by_pin[key] for key in pins], paths["extensions"], paths["mapping_io"])


def verify_cached_profile(environment, src, work):
    """No compilation on exact reuse. Recheck physical inputs by hash."""
    _, _, _, libraries, _ = profile_inputs(environment["inputs"], src, work)
    checked_bytes(official.absolute(environment["mapping_io"]), official.MAPPING_IO, src, 2 * 1024**2)
    for version, pin in official.PAIRS.items():
        for role in ("tiny", "spectre", "fapi"):
            checked_bytes(official.absolute(environment["upstream"][version][role]), pin[role], src, 16 * 1024**2)
    return libraries


def verify_selectors(owners, stage, refmap, tiny):
    report = independent.refmap_check({"mixins": owners}, refmap, tiny)
    shadow, table = set(), {}
    for line in stage.splitlines():
        parts = line.split("\t")
        require(all(parts), "empty independent selector")
        if parts[0] == "FIELD":
            require(len(parts) == 5 and parts[1] in owners and line not in shadow, "foreign shadow")
            shadow.add(line)
        else:
            require(len(parts) == 3, "malformed selector proof")
            owner, key, selected = parts
            group = table.setdefault(owner, {})
            require(owner in owners and key not in group, "duplicate or foreign selector")
            group[key] = selected
    require(shadow == set(tiny.decode("utf-8").splitlines()[1:]) and
            report["member_mappings"] == len(shadow), "incomplete AP shadow map")
    require(table.keys() == owners.keys() and json_object(refmap, "Mixin refmap") ==
            {"mappings": table, "data": {"named:intermediary": table}}, "unresolved or mismatched AP selectors")
    return report | {"selectors": sum(map(len, table.values()))}


def validate_names(source_set, classes, report, folder):
    common = sorted(path.relative_to(folder).as_posix() for path in folder.rglob("*.class"))
    names = sorted(classes)
    comparison = report["independent_no_processors"][TARGET]
    require(len(source_set) == report["java_sources"]["combined"] and
            len(names) == comparison["combined_classes"] and len(common) == comparison["common_classes"]
            and common and set(common) <= set(names) and
            digest(render_json([common, names])) == comparison["output_names_sha256"],
            "AP class closure differs from processor-free compiler")

def produce(staged, snapshot, report, inputs, includes, runner, processors_cp, recipe):
    resources, owners, points, proof = assets.build(staged, tuple(includes))
    for name, blob in includes.items():
        independent.put(resources, name, blob)
    proof_raw = render_json(proof)
    require(len(proof_raw) <= 2 * 1024**2 and digest(proof_raw) == recipe["resource_review_sha256"],
            "resource closure differs from reviewed assets")
    props, refname, epoch = assets.properties(staged), proof["refmap"], recipe["source_date_epoch"]
    sources = sorted(n for n in staged if n.startswith(tuple(root + "/" for root in official.ROOTS))
                     and n.endswith(".java"))
    work = runner.work
    projection = snapshot / "draft"
    require(scan(projection) == {k: staged[k] for k in sources}, "source snapshot changed before processing")
    overlay, game, *libs = inputs
    require(official.fingerprint(overlay) == report["access"][TARGET]["access_overlay_classes_sha256"],
            "access overlay changed")
    mapped, resolution = runner.mapping()
    require(mapped.read_bytes() == (snapshot / (TARGET + ".tiny")).read_bytes(), "inconsistent mappings")
    runner.run("javac", "-proc:none", "-implicit:none", "--release", "21", "-encoding", "UTF-8",
               "-sourcepath", runner.empty, "-processorpath", runner.empty, "-Xlint:all", "-Werror",
               "-cp", runner.toolcp, "-d", work / "tools", SELECTORS)
    folder, classes, log = runner.compile("fabric", projection, sources, (overlay, game, *libs),
                                          processors_cp, refname, mapped)
    require(scan(projection) == {k: staged[k] for k in sources} and
            {path.relative_to(folder).as_posix() for path in folder.rglob("*") if path.is_file()}
            == classes.keys() | {refname}, "unexpected processor output or source edit")
    validate_names(sources, classes, report, snapshot / (TARGET + "-common"))
    require(points | {owner + ".class" for owner in owners} <= classes.keys(), "missing entrypoint or Mixin")
    refmap, tiny = (folder / refname).read_bytes(), (work / "ap.tiny").read_bytes()
    independent.put(resources, refname, refmap)
    manifest = independent.java_manifest({"props": props, "version": assets.version_for(props), "child": "fabric"},
                                         epoch, runner.jvm)
    initial = independent.jar_bytes(classes, epoch)
    remapped, audit = runner.remap(initial, mapped, game, classes, manifest)
    selectors = runner.run("java", "-Xmx600m", "-XX:ActiveProcessorCount=2", "-cp", runner.toolcp,
                           "OfficialSelectors", mapped, game, work / "input.jar", work / "mapped.jar")
    verified = verify_selectors(owners, selectors, refmap, tiny)
    for path, raw in resources.items():
        independent.put(remapped, path, raw)
    final = independent.jar_bytes(remapped, epoch)
    require(len(final) <= 64 * 1024**2, "independent archive exceeds cache limit")
    logs = {"logs/assets.json": Entry(proof_raw, independent.FILE)}
    for key, value in (("fabric", log), ("resolve", resolution + "\n" + audit), ("selectors", selectors)):
        logs["logs/" + key + ".log"] = Entry((value.strip()+"\n").encode(), independent.FILE)
    checks = {"ap": verified, "type_verification": audit, "mapping_sha256": digest(mapped.read_bytes()),
              "named_classes_jar_sha256": digest(initial), "sources": len(sources), "classes": len(classes),
              "entrypoints_and_services": sorted(points), "mixin_owners": owners, "archive_entries": len(remapped),
              "directories": proof["data"]["directories"], "external_item_tags": proof["data"]["external_item_tags"],
              "client_and_licenses": proof["client_and_licenses"], "limitations": LIMITS}
    return final, checks, logs


def cached(destination, receipt_sha, owner, trusted, name):
    require(destination.resolve(strict=True) == destination and
            {p.name for p in destination.iterdir()} == {independent.RECORD, name, "logs"},
            "invalid independent archive directory")
    record = checked_bytes(destination / independent.RECORD, receipt_sha, owner, MAX_PROFILE)
    data = json_object(record, "independent official receipt")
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


def preview(original, report, source, intent, intent_pin):
    """Read-only resource view, no SDK replay or JAR output. Package paths
    and expected runtime pins are constants, never substitute artifacts."""
    official.declarations(original)
    require(official.consent(report, intent, intent_pin, source)["status"] == "INTERMEDIATE_ONLY",
            "resource preview requires approved Java scope")
    tree = dict(original)
    tree[official.METADATA] = official.config_key(original[official.METADATA])
    require(any(r["path"] == official.METADATA and r["before"] == digest(original[official.METADATA].contents)
                and r["after"] == digest(tree[official.METADATA].contents) for r in report["changes"]),
            "stale entrypoint change")
    names = tuple("META-INF/jars/" + name for _, name, _ in MODULES.values())
    _, _, _, details = assets.build(tree, names)
    return {"mode": "RESOURCE_PREVIEW", "rules_sha256": identity(), "review": details,
            "resource_review_sha256": digest(render_json(details)), **PROTECTED}


def run(args):
    source = args.src.absolute()
    require(source.resolve(strict=True) == source, "use a canonical source")
    code = identity()
    raw = {}
    for key in ("profile", "projection", "intent"):
        raw[key] = checked_bytes(getattr(args, key), getattr(args, "trusted_" + key + "_sha256"), source, MAX_PROFILE)
    original = scan(source)
    require(RECEIPT not in original, "handoff not an original")
    profile = json_object(raw["profile"], "official projection profile")
    raw["sdk"] = checked_bytes(args.lock, profile["sdk_lock_sha256"], source, MAX_PROFILE)
    report = json_object(raw["projection"], "common + Fabric projection")
    verify_report(report, profile, original, raw)
    if args.preview_assets:
        require(not any((args.out, args.packaging, args.trusted_packaging_sha256, args.reuse_receipt_sha256)),
                "preview cannot build or reuse")
        return preview(original, report, source, args.intent, digest(raw["intent"]))
    require(args.out and args.packaging and args.trusted_packaging_sha256, "missing packaging recipe or output")
    out = args.out.absolute()
    require(out.parent.resolve(strict=True) == out.parent and not out.is_symlink() and
            not out.is_relative_to(source) and not source.is_relative_to(out), "overlapping destination")
    require(out.is_dir() if args.reuse_receipt_sha256 else not out.exists(), "use a fresh output or pin exact reuse")
    raw["packaging"] = checked_bytes(args.packaging, args.trusted_packaging_sha256, source, MAX_PROFILE)
    recipe = json_object(raw["packaging"], "common + Fabric recipe")
    package_inputs(recipe, original, raw)
    props = assets.properties(original)
    name = props["mod_id"] + "-fabric-" + assets.version_for(props) + ".jar"
    require(code == identity(), "producer changed while reading inputs")
    with TemporaryDirectory(prefix="modporter-official-independent-") as tmp:
        work = Path(tmp).resolve()
        require(not work.is_relative_to(source) and not work.is_relative_to(out), "temporary workspace overlaps")
        includes = bundled(recipe, source)
        paths = tool_paths(recipe, source, work)
        runner = independent.Runner(work, paths)
        snapshot = work / "stage"
        snapshot.mkdir()
        inputs = profile["environment"]["inputs"]
        if args.reuse_receipt_sha256:
            libs = verify_cached_profile(profile["environment"], source, snapshot)
        else:
            staged, replay = official.stage(source, args.lock, args.profile, digest(raw["profile"]), snapshot,
                                            args.intent, digest(raw["intent"]))
            require(render_json(replay) == raw["projection"] and tree_digest(staged) == report["intermediate_tree_sha256"],
                    "official replay differs from reviewed intermediate")
            def local(row):
                path = snapshot / (row["sha256"] + ".jar")
                require(digest(path.read_bytes()) == row["sha256"], "classpath snapshot changed")
                return path
            libs = [local(row) for row in inputs["libraries"]]
            cp = [snapshot / (TARGET + "-access.jar"), local(inputs["new_api"]), *libs]
        ap = processors(libs, paths)
        stamp = {"scheme": KIND, "scope": PROTECTED, "jdk_and_runtime": runner.identity(),
                 "control_sha256": {k: digest(v) for k, v in raw.items()}, "code_sha256": code,
                 "source_tree_sha256": tree_digest(original), "projected_tree_sha256": report["intermediate_tree_sha256"],
                 "tools_sha256": TOOLS, "modules_sha256": {k: digest(v) for k, v in includes.items()},
                 "ap_classpath_sha256": [digest(p.read_bytes()) for p in ap]}
        key = digest(render_json(stamp))
        if args.reuse_receipt_sha256:
            archive = cached(out, args.reuse_receipt_sha256, source, key, name)
            require(code == identity() and scan(source) == original, "producer or source changed during reuse")
            return {"mode": "REUSED_EXACT_EVIDENCE", "receipt_sha256": args.reuse_receipt_sha256,
                    "archive": archive, "inputs_sha256": key, **PROTECTED}
        data, checks, logs = produce(staged, snapshot, report, cp, includes, runner, ap, recipe)
        require(code == identity() and scan(source) == original, "producer or source changed during build")
        require(set(logs) == LOGS and all(0 < len(log.contents) <= 2 * 1024**2 for log in logs.values()),
                "incomplete independent logs")
        archive = {"name": name, "sha256": digest(data), "bytes": len(data)}
        receipt = render_json({"kind": KIND, "status": independent.LABEL, "inputs": stamp, "inputs_sha256": key,
                               "archive": archive, "measurements": checks,
                               "logs_sha256": {k: digest(v.contents) for k, v in logs.items()}, **PROTECTED})
        require(len(receipt) <= MAX_PROFILE, "oversized receipt")
        publish(out, (source,), {".": logs | {name: Entry(data, independent.FILE),
                                             independent.RECORD: Entry(receipt, independent.FILE)}})
        return {"mode": "BUILT_INDEPENDENT", "receipt_sha256": digest(receipt), "archive": archive,
                "inputs_sha256": key, **PROTECTED}


def main(argv=None):
    cli = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    for key in ("src", "lock"):
        cli.add_argument("--" + key, type=Path, required=True)
    for key in ("profile", "projection", "intent"):
        cli.add_argument("--" + key, type=Path, required=True)
        cli.add_argument("--trusted-" + key + "-sha256", required=True)
    cli.add_argument("--out", type=Path)
    cli.add_argument("--preview-assets", action="store_true")
    cli.add_argument("--packaging", type=Path)
    cli.add_argument("--trusted-packaging-sha256")
    cli.add_argument("--reuse-receipt-sha256")
    try:
        sys.stdout.buffer.write(render_json(run(cli.parse_args(argv))))
        return 0
    except (Refused, OSError, ValueError, TypeError, KeyError, AttributeError, IndexError,
            subprocess.TimeoutExpired, BadZipFile, RecursionError, StopIteration) as ex:
        print("Independent common + Fabric verification refused:", ex, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
