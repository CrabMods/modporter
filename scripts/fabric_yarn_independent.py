#!/usr/bin/env python3
"""Verify a private, reviewed Yarn H1 plan with JDK 21, Mixin AP and Tiny.

Independent non-release archive only. This never runs an author build,
replaces Loom, invokes a game, admits a handoff or generates a Linux pass.
"""
from __future__ import annotations

import argparse
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import BadZipFile, ZipFile

import fabric_independent_h1 as independent
from fabric.qualified_h1 import (Compiler, MAX_PROFILE, SOURCE, TARGET, checked_bytes, profile_inputs)
from fabric.route import (BUILD, Entry, RECEIPT, Refused, _check_authored_png, decode, digest,
                          inspect, json_object, owned_locale_files, owned_texture_files,
                          packaged_license, packaged_metadata, properties, render_json, require,
                          scan, source_layout, tree_digest)
from fabric.yarn_h1 import (ATLAS, YARN, approval_map, identity, mapping_inputs, profile_check,
                            review_documents, stage, unconditional_clients, verify_roles)
from fabric.yarn_layout import POLICY, project
from fabric_port import publish, write_tree

HERE = Path(__file__).resolve()
TABLE = independent.TOOL.with_name("YarnNamedTable.java")
SELECTORS = TABLE.with_name("YarnSelectors.java")
KIND = "fabric-yarn-independent.v1"
PROTECTED = independent.PROTECTED | {"publication": "NOT_RUN", "resource_reload": "NOT_RUN"}
TOOLS = {k: independent.PINS[k] for k in ("mapping_io", "tiny_remapper", "extensions", "intermediary", "client")}
LOGS = {"logs/" + key + ".log" for key in ("compiler", "mappings", "references", "selectors")}
NAMED_TABLE = "a1b5712b8565f771a014dfcc254a0f52a475b84ab28043a71aabced8abd8f1e6"
MANIFEST = (b"Manifest-Version: 1.0\r\nFabric-Mapping-Namespace: intermediary\r\n"
            b"ModPorter-Build: independent-fabric-yarn-v1\r\nModPorter-Loom-Primary: false\r\n\r\n")


def require_plan(report, name, raw):
    require(report.get("kind") == "fabric-yarn-h1-source-pass.v1" and
            report.get("from") == "fabric@" + SOURCE and report.get("to") == "fabric@" + TARGET and
            report.get("status") == "INTERMEDIATE_ONLY" and report.get("artifact_build") == "NOT_RUN" and
            report.get("effective_target_graph") == "NOT_VERIFIED" and report.get("handoff") == "NOT_ADMITTED" and
            report.get("linux_candidate") == report.get("linux_headless") == "NOT_RUN" and
            report.get("held_sites") == [] and report.get("target_javac_errors_without_processors") == [],
            "requires a clean intermediate plan, not a pass, held rule or incomplete draft")
    require(report.get("source_tree_sha256") == name and report.get("rules_sha256") == identity() and
            report.get("profile_sha256") == digest(raw["profile"]) and
            report.get("sdk_lock_sha256") == digest(raw["sdk"]) and
            report.get("applied_intent_sha256") == (digest(raw["intent"]) if "intent" in raw else None),
            "unbound projection inputs")
    basis = digest(render_json({k: report[k] for k in ("profile_sha256", "rules_sha256")}))
    approvals = approval_map(raw.get("intent"), basis)
    expected = review_documents([v.decode() for v in approvals.values()], basis, approvals)
    require(report.get("review") == expected, "incomplete or unbound approval")
    build = report.get("gradle_projection")
    require(isinstance(build, dict) and build.get("status") == "DECLARATIONS_PROJECTED" and
            build.get("mixin_ap", {}).get("explicit_legacy_ap") is True and
            build.get("primary_task") == "remapJar" and build.get("task_graph") == "NOT_VERIFIED" and
            build.get("actual_variants") == "NOT_RESOLVED" and build.get("archive") == "NOT_BUILT",
            "expected the supported Gradle declaration pass with explicit Mixin AP")
    return approvals


def materialize_toolchain(doc, source, work):
    require(set(doc) == {"kind", "files", "source_date_epoch"} and doc["kind"] == KIND and
            isinstance(doc["files"], dict) and doc["files"].keys() == TOOLS.keys(),
            "expected the independent Yarn verification toolchain")
    epoch = doc["source_date_epoch"]
    require(type(epoch) is int and 315532800 <= epoch <= 4102444799, "invalid source date epoch")
    paths = {}
    for key, sha in TOOLS.items():
        value = doc["files"][key]
        require(isinstance(value, str) and Path(value).is_absolute(), "expected absolute local tool path")
        paths[key] = work / (key + ".jar")
        paths[key].write_bytes(checked_bytes(value, sha, source, 48 * 1024**2))
    return paths, epoch


def inputs(source, tree, profile, lock, report, tools, work):
    _, _, units = profile_check(profile, tree, lock)
    require(len(units) == report.get("source_java_files") and
            mapping_inputs(profile["mappings"], source, work) == report["mapping_checks"],
            "different Java source ownership or mapping inputs")
    for client in profile.get("hud_clients", {}).values():
        checked_bytes(client["path"], client["sha256"], source, 48 * 1024**2)
    # Only the same three build files may differ; application-derived Java
    # and resource edits never determine dependency coordinates.
    build_edits, declared = project(tree, source, lock, profile["build_inputs"], YARN)
    require(declared == report["gradle_projection"], "different dependency pins or publication roles")
    _, old, game, libs, access = profile_inputs(profile["inputs"], source, work)
    verify_roles(SOURCE, old, access)
    verify_roles(TARGET, game, libs)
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
    return build_edits, (game, *libs), ap


def nested(pins, roles, root):
    selected = {row["after"]: row["after_sha256"] for row in roles if row["role"] == "include"}
    require(len(selected) == sum(row["role"] == "include" for row in roles), "ambiguous include")
    result = {}
    for pair in pins["dependencies"]:
        row = pair["after"]
        gav = row["gav"]
        if gav not in selected:
            continue
        file = row["file"]
        path = Path(file["path"])
        expected = selected.pop(gav)
        require(file["sha256"] == expected and re.fullmatch(r"[A-Za-z0-9._+-]+\.jar", path.name),
                "invalid nested archive name or digest")
        data = checked_bytes(path, expected, root, 8 * 1024**2)
        independent.put(result, "META-INF/jars/" + path.name, data)
    require(not selected, "missing reviewed nested dependency")
    return result


def mixins(tree, layout, facts, refname):
    unconditional_clients(tree, layout, facts, include_optional=True)
    configs, owners = {}, set()
    for row in facts["mixin_declarations"]:
        name = row if isinstance(row, str) else row["config"]
        src, = layout.files(tree, "resources", name)
        doc = json_object(tree[src].contents, name)
        require(set(doc) <= {"required", "package", "client", "server", "mixins", "compatibilityLevel", "injectors"}
                and type(doc.get("required")) is bool, "unreviewed Mixin configuration")
        for side in ("client", "server", "mixins"):
            for short in doc.get(side, []):
                owner = doc["package"].replace(".", "/") + "/" + short
                require(owner not in owners and len(layout.files(tree, "java", owner + ".java")) == 1,
                        "missing or duplicated Mixin owner")
                owners.add(owner)
        configs[src] = render_json(doc | {"refmap": refname})
    require(owners, "no Mixin registrations")
    return configs, owners


def pack_check(data):
    doc = json_object(data, "pack.mcmeta")
    pack = doc.get("pack")
    require(set(doc) == {"pack"} and isinstance(pack, dict) and set(pack) == {"pack_format", "description"}
            and type(pack["pack_format"]) is int and pack["pack_format"] > 0 and isinstance(pack["description"], str),
            "only literal client pack metadata without filters or overlays is supported")
    return pack["pack_format"]


def resources(original, tree, layout, facts, report, approvals, includes):
    """Every active resource must be owned, never implicitly elided."""
    build = report["gradle_projection"]
    refname = build["mixin_ap"]["refmap"]
    configs, owners = mixins(tree, layout, facts, refname)
    descriptor = facts["metadata"]
    raw = tree[descriptor].contents
    meta = packaged_metadata(json_object(raw, descriptor), raw, descriptor, properties(tree), POLICY)
    require("jars" not in meta and meta["version"] == build["resource_version"] and
            meta["id"] + "-refmap.json" == refname, "unexpected nested jars or resource expansion")
    entries = meta.get("entrypoints")
    require(isinstance(entries, dict) and entries and all(isinstance(row, list) and row for row in entries.values()),
            "unsupported entrypoint collection")
    classes = set()
    for values in entries.values():
        for owner in values:
            require(isinstance(owner, str) and re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)+", owner),
                    "unsupported entrypoint adapter")
            classes.add(owner.replace(".", "/") + ".class")
    if includes:
        meta["jars"] = [{"file": name} for name in sorted(includes)]
    locales = owned_locale_files(tree, layout, facts["mod"])
    textures = owned_texture_files(tree, layout, facts["mod"])
    assets = dict(includes)
    expected_atlas = None
    if ATLAS in approvals:
        scope = json_object(approvals[ATLAS], "client atlas scope")
        expected_atlas = report["hud_atlas"]["resource"]
        require(expected_atlas not in original and expected_atlas in tree and
                json_object(tree[expected_atlas].contents, expected_atlas) ==
                {"sources": [{"type": scope["gui_source"]}]}, "unbound GUI atlas resource")
    pack = None
    for path, item in sorted(tree.items()):
        for base in layout.resources:
            if not path.startswith(base + "/"):
                continue
            name = path[len(base) + 1:]
            if path == descriptor:
                data = render_json(meta)
            elif path in configs:
                data = configs[path]
            elif path == expected_atlas:
                require(name == "assets/minecraft/atlases/gui.json", "unexpected GUI atlas location")
                data = item.contents
            else:
                require(original.get(path) == item, "unaccounted resource mutation")
                data = item.contents
                if name == "pack.mcmeta":
                    pack = pack_check(data)
                elif name == meta.get("icon"):
                    require(name.endswith(".png"), "unsupported icon")
                    _check_authored_png(data, name)
                else:
                    require(path in locales | textures, f"unreviewed resource: {name}")
            independent.put(assets, name, data)
    require("fabric.mod.json" in assets and ("icon" not in meta or meta["icon"] in assets),
            "missing descriptor or icon")
    for name, data in packaged_license(tree, layout, properties(tree), POLICY).items():
        require(tree["LICENSE"] == original["LICENSE"], "license input changed")
        independent.put(assets, name, data)
    return assets, owners, classes, {"languages": len(locales), "textures": len(textures),
                                    "pack_format_as_authored": pack, "nested": sorted(includes)}


def validate_selectors(refmap, owners, rows, tiny):
    # No @Shadow or @Overwrite renames in this independent subset. Empty
    # AP member output is necessary but never sufficient: also require
    # each declared injector/getter and the independently mapped result.
    require(tiny == b"v1\tnamed\tintermediary\n", "unsupported AP member renames")
    checks = {}
    for line in rows.splitlines():
        fields = line.split("\t")
        require(len(fields) == 3 and all(fields), "invalid selector record")
        owner, key, destination = fields
        group = checks.setdefault(owner, {})
        require(owner in owners and key not in group, "foreign or duplicate Mixin selector")
        group[key] = destination
    doc = json_object(refmap, "processor refmap")
    require(owners and checks.keys() == owners and
            doc == {"mappings": checks, "data": {"named:intermediary": checks}},
            "incomplete or incorrect refmap bindings")
    return {"owners": len(checks), "selectors": sum(map(len, checks.values())),
            "refmap_sha256": digest(refmap), "ap_map_sha256": digest(tiny)}


class YarnRunner(independent.Runner):
    def tables(self, yarn):
        cp = Compiler.path((self.tools["mapping_io"], self.tools["tiny_remapper"]))
        self.run("javac", "-proc:none", "-implicit:none", "-encoding", "UTF-8", "-sourcepath", self.empty,
                 "-processorpath", self.empty, "-Xlint:all", "-Werror", "-cp", cp,
                 "-d", self.work / "tools", independent.TOOL, TABLE, SELECTORS)
        named, verified = self.work / "named.tiny", self.work / "verified-owners.jar"
        log = self.command("YarnNamedTable", self.tools["client"], yarn, self.tools["intermediary"], named, verified)
        require(digest(named.read_bytes()) == NAMED_TABLE, "independent Yarn reversal mismatch")
        self.tools["intermediary"] = verified
        raw = self.work / "published.tiny"
        with ZipFile(yarn) as z:
            raw.write_bytes(z.read("mappings/mappings.tiny"))
        return named, raw, log

    def command(self, name, *argv):
        return self.run("java", "-Xmx900m", "-XX:ActiveProcessorCount=2", "-Dfile.encoding=UTF-8",
                        "-cp", self.toolcp, name, *argv)


def compile_tree(tree, layout, work):
    # Normalize only the temporary source root. Keep package paths, method
    # bodies and every Java unit. Never treat the mod or its dependencies as
    # annotation processors.
    require(not layout.ambiguous, "ambiguous Java roots")
    sources = {}
    for path, entry in sorted(tree.items()):
        if path.endswith(".java"):
            names = [path[len(base) + 1:] for base in layout.java if path.startswith(base + "/")]
            require(len(names) == 1 and "$" not in names[0] and "java" not in names[0].split("/") and
                    re.fullmatch(r"(?:[A-Za-z_][A-Za-z0-9_]*/)+[A-Za-z_][A-Za-z0-9_]*\.java", names[0]),
                    "unowned or ambiguous Java class")
            key = "src/java/" + names[0]
            require(key not in sources, "multiple sources for one class")
            sources[key] = entry
    require(sources, "no Java sources")
    write_tree(work, sources)
    return sources


def produce(original, tree, report, approvals, includes, runner, cp, processors, epoch):
    work = runner.work
    root = work / "application"
    layout = source_layout(decode(tree, BUILD))
    assets, owners, entrypoints, details = resources(original, tree, layout, inspect(tree), report, approvals, includes)
    sources = compile_tree(tree, layout, root)
    refname = report["gradle_projection"]["mixin_ap"]["refmap"]
    named, raw, table_log = runner.tables(work / (TARGET + "-yarn.jar"))
    output, classes, log = runner.compile("fabric", root, sorted(sources), cp, processors, refname, raw)
    require(scan(root) == sources, "Java files changed during compilation")
    files = {p.relative_to(output).as_posix() for p in output.rglob("*") if p.is_file()}
    require(files == classes.keys() | {refname} and {m + ".class" for m in owners} | entrypoints <= classes.keys(),
            "unexpected compiler output or missing Mixin/entrypoint class")
    refmap = (output / refname).read_bytes()
    including = dict(assets)
    independent.put(including, refname, refmap)
    independent.put(including, "META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\r\n\r\n")
    for path, data in classes.items():
        independent.put(including, path, data)
    initial = independent.jar_bytes(including, epoch)
    remapped, audit = runner.remap(initial, named, cp[0], including, MANIFEST)
    selectors = runner.command("YarnSelectors", named, cp[0], work / "input.jar", work / "mapped.jar")
    ap = validate_selectors(refmap, owners, selectors, (work / "ap.tiny").read_bytes())
    result = independent.jar_bytes(remapped, epoch)
    require(len(result) <= 64 * 1024**2, "independent archive exceeds cache limit")
    logs = {f"logs/{k}.log": Entry((value.strip() + "\n").encode(), independent.FILE)
            for k, value in {"compiler": log, "mappings": table_log, "selectors": selectors,
                             "references": audit}.items()}
    summary = {"sources": len(sources), "classes": len(classes), "entries": len(remapped), "resources": details,
               "named_classes": digest(render_json({p: digest(v) for p, v in classes.items()})),
               "intermediary_classes": digest(render_json({p: digest(remapped[p]) for p in classes})),
               "mappings_sha256": NAMED_TABLE, "verified_references": audit, "ap": ap,
               "scope": "single project; named client API, Mixin AP, independent remap; no author tasks"}
    return result, summary, logs


def cached(destination, receipt_sha, owner, trusted, name):
    require(destination.resolve(strict=True) == destination and
            {p.name for p in destination.iterdir()} == {independent.RECORD, name, "logs"},
            "invalid independent archive directory")
    record = checked_bytes(destination / independent.RECORD, receipt_sha, owner, MAX_PROFILE)
    data = json_object(record, "independent Yarn receipt")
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
    require((args.intent is None) == (args.trusted_intent_sha256 is None), "pair intent and digest")
    for key in ("profile", "projection", "toolchain", "intent"):
        path = getattr(args, key)
        if path is not None:
            limit = 900 * 1024 if key == "projection" else MAX_PROFILE
            raw[key] = checked_bytes(path, getattr(args, "trusted_" + key + "_sha256"), src, limit)
    original = scan(src)
    require(RECEIPT not in original, "unexpected handoff record")
    profile = json_object(raw["profile"], "Yarn profile")
    tools = json_object(raw["toolchain"], "independent tools")
    raw["sdk"] = checked_bytes(args.lock, profile["sdk_lock_sha256"], src, MAX_PROFILE)
    report = json_object(raw["projection"], "Yarn reviewed plan")
    approvals = require_plan(report, tree_digest(original), raw)
    build = report["gradle_projection"]
    with TemporaryDirectory(prefix="modporter-yarn-independent-") as temp:
        work = Path(temp).resolve()
        require(not work.is_relative_to(src) and not work.is_relative_to(out), "overlapping temporary workspace")
        paths, epoch = materialize_toolchain(tools, src, work)
        edits, cp, ap = inputs(src, original, profile, raw["sdk"], report, paths, work)
        includes = nested(profile["build_inputs"], build["dependency_roles"], src)
        runner = YarnRunner(work, paths)
        code = (HERE, Path(independent.__file__), independent.TOOL, TABLE, SELECTORS)
        stamp = {"scheme": KIND, "scope": PROTECTED, "jdk_and_runtime": runner.identity(),
                 "control_sha256": {k: digest(v) for k, v in raw.items()},
                 "source_tree_sha256": tree_digest(original), "projected_tree_sha256": report["intermediate_tree_sha256"],
                 "projection_code_sha256": identity(), "verification_code_sha256": {p.name: digest(p.read_bytes()) for p in code},
                 "tools_sha256": TOOLS, "ap_classpath_sha256": [digest(p.read_bytes()) for p in ap]}
        key = digest(render_json(stamp))
        name = build["projected_primary_name"].removesuffix(".jar") + "-independent.jar"
        if args.reuse_receipt_sha256:
            archive = cached(out, args.reuse_receipt_sha256, src, key, name)
            require(scan(src) == original, "source changed during evidence reuse")
            return {"mode": "REUSED_EXACT_EVIDENCE", "receipt_sha256": args.reuse_receipt_sha256,
                    "archive": archive, "inputs_sha256": key, **PROTECTED}
        # Bind to a newly replayed, in-memory producer result, never a writable
        # exported tree or a caller-provided first-hop JAR.
        projection = work / "stage"
        projection.mkdir()
        staged, replay = stage(src, args.lock, args.profile, args.trusted_profile_sha256, projection,
                               args.intent, args.trusted_intent_sha256)
        require(render_json(replay) == render_json(report) and tree_digest(staged) == stamp["projected_tree_sha256"]
                and all(staged[p] == entry for p, entry in edits.items()), "producer replay differs from pinned plan")
        data, checks, logs = produce(original, staged, report, approvals, includes, runner, cp, ap, epoch)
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
    for key in ("profile", "projection", "toolchain", "intent"):
        cli.add_argument("--" + key, type=Path, required=key != "intent")
        cli.add_argument("--trusted-" + key + "-sha256", required=key != "intent")
    cli.add_argument("--reuse-receipt-sha256")
    try:
        sys.stdout.buffer.write(render_json(run(cli.parse_args(argv))))
        return 0
    except (Refused, OSError, ValueError, TypeError, KeyError, AttributeError, IndexError,
            subprocess.TimeoutExpired, BadZipFile, RecursionError) as ex:
        print("Independent Yarn verification refused:", ex, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
