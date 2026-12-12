"""Atomic, intent-bound H1 projection of attributed client UI sources.

Only a private intermediate tree: no Gradle scripts, launch, admission, or
distribution. Reviewed inputs are trusted separately from the author tree.
"""
from __future__ import annotations

from pathlib import Path
import re
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from .qualified_h1 import MAX_PROFILE, SOURCE, TARGET, checked_bytes, profile_inputs
from .route import (BUILD, RECEIPT, Entry, decode, digest, json_object, pin_lock,
                    render_json, require, scan, source_layout, tree_digest)
from .yarn_h1 import RULES, YarnCompiler, unconditional_clients
from .yarn_list import (JAVA, LOADERS, METADATA, QUADS, agreement, declarations, mapping_pair, roles,
                        rule_identity as list_identity)
from fabric_port import write_tree

PROFILE = "fabric-yarn-ui-inputs.v1"
WIDGET = RULES / "WidgetProjection.java"
WIDENER = RULES / "ListAccessBridge.java"
ACCESS = "porter-ui.accesswidener"
ACCESS_PIN = "2b0861909ec7377b025167c1593c57c280b3d4461fd0ff6afc1a2007297d5949"
OVERLAY = {
    "net/minecraft/client/gui/widget/ClickableWidget.class":
        "6c6f99eafc0206b5af3c61a41834179ed4de9a5377721394aaa4f0b9a8c44824",
    "net/minecraft/client/gui/widget/EntryListWidget.class":
        "9c64c8be52bf40b9d4dd6fd36e1436a58bfeb2a229aed9c4a6e15ddcea47ec19",
}
EXTRA = "5f3f1313f8b3683c370a63c447c3722c5bc35e9bd16ad32e860ad9c786a60749"
MATRIX = "cac9f22f83a7aa33eebda73c16ff5261e3cb4911b6bafcf4c79ea486099d0c9a"
TEMPLATES = {
    "mixins": ("PorterAllocatorAccess", "PorterBuilderAccess", "PorterCopyrightAccess",
               "PorterInputTime", "PorterTessellatorAccess"),
    "helpers": ("PorterDraw", "PorterGuard", "PorterLegacyButton", "PorterOptions",
                "PorterTickClock", "PorterTimedInput", "PorterToast"),
}
JAVA_ROOT = "src/main/java/"
RESOURCE_ROOT = "src/main/resources/"
# The intent is per source tree and exact affected call, never a global switch.
EFFECTS = {
    "custom-list": "Preserve authored render overrides, row hit exclusion, button and release handling. "
                   "The two extendable method flags affect the loaded client classes, not just the caller. "
                   "Keep the public scrollbar signature; positive scroll requires the same allocator and an "
                   "ended batch, then opens new quads. Reject foreign, active or pending work; zero does not allocate.",
    "stock-list": "Use native list rendering with authored view bounds and old tiled panel, edge and shadow policy.",
    "options": "Retain header/footer, authored option rows, visibility, tab reinitialization and scroll exclusion.",
    "credit": "Read the native title copyright text through an accessor instead of copying localized text.",
    "menu": "Keep the required injection and only used grid locals. For the native server-links alternative "
            "with one feedback, one server-links and no bug button, keep links and route replace to the "
            "authored below-button layout for this opening only. Additional text getters can be observed.",
    "uv": "Preserve raw texture UVs and three button states via a target subclass; the immediate parent changes.",
    "trial": "Prefer the old two-row image. If absent, use the native animated trial sprite; its art, clock "
             "and pack override paths can differ. Retain the original update and visibility predicates.",
    "error": "Prefer the old texture; otherwise use native normal/highlight sprites. Keep transparent "
             "compact UVs transparent, including the existing hover and click path. Preserve independent reads.",
    "background": "Keep screen-owned initial focus, order and a single tiled background. If no old tile "
                  "is installed, use the native dirt tile, including resource-pack overrides.",
    "tile": "Use the installed legacy tile or native dirt, not a flat fill or panorama.",
    "tick": "Use a required single clock-expression hook and preserve the six-tick caret cycle on the "
            "generated input subtype only. Unrelated inputs return the original clock.",
    "toast": "Use the native toast token; keep one stable identity for the authored notification.",
}


def template_files():
    return {(kind, name): RULES / "ui" / kind / (name + ".java.template")
            for kind, names in TEMPLATES.items() for name in names}


def identity():
    files = [WIDGET, WIDENER, *template_files().values()]
    return digest(render_json({"base": list_identity(), "driver": digest(Path(__file__).read_bytes()),
                               "implementation": {p.relative_to(RULES).as_posix(): digest(p.read_bytes())
                                                  for p in files}}))


def contract(tree):
    meta = json_object(tree[METADATA].contents, METADATA)
    directives = meta.get("mixins")
    require(type(meta.get("schemaVersion")) is int and meta["schemaVersion"] == 1
            and meta.get("environment") == "client" and "accessWidener" not in meta
            and not {"jars", "languageAdapters"} & meta.keys()
            and isinstance(directives, list) and len(directives) == 1
            and isinstance(directives[0], str), "expected one ordinary client mixin registration")
    layout = source_layout(decode(tree, BUILD))
    require(not layout.ambiguous and layout.java == (JAVA_ROOT[:-1],)
            and layout.resources == (RESOURCE_ROOT[:-1],), "ambiguous client roots")
    require(not any(name.startswith(JAVA_ROOT+"com/llamalad7/mixinextras/") for name in tree),
            "source shadows the UI extension library")
    active = unconditional_clients(tree, layout, {"mixin_declarations": directives})
    path = RESOURCE_ROOT + directives[0]
    config = json_object(tree[path].contents, path)
    package = config["package"]
    require(active and set(config) <= {"required", "minVersion", "package", "compatibilityLevel", "client", "injectors"}
            and isinstance(config.get("client"), list) and len(active) == len(config["client"])
            and config["injectors"] == {"defaultRequire": 1}
            and config.get("compatibilityLevel") in ("JAVA_16", "JAVA_17"), "unsupported client mixin policy")
    helpers = package.rsplit(".", 1)[0] + ".porter_121"
    require(package != helpers and not any(p.startswith(JAVA_ROOT + helpers.replace(".", "/") + "/") for p in tree),
            "helper package collision")
    require(RESOURCE_ROOT + ACCESS not in tree, "existing access declaration")
    # No inference about compound predicates, exclusions, earlier Java or loader requirements.
    deps = meta.get("depends")
    require(isinstance(deps, dict) and "java" not in deps, "unsupported runtime dependencies")
    for dep, version in (("minecraft", SOURCE), ("fabricloader", LOADERS[SOURCE][0])):
        value = deps.get(dep)
        low = re.fullmatch(r">=(\d{1,4}\.\d{1,4}\.\d{1,4})-?", value) if isinstance(value, str) else None
        require(low and tuple(map(int, low[1].split("."))) <= tuple(map(int, version.split("."))),
                "unsupported original version predicate")
    return meta, path, config, helpers, active


def support(tree, package, helpers):
    sources = {}
    for (kind, symbol), path in template_files().items():
        namespace = package if kind == "mixins" else helpers
        java = path.read_text(encoding="utf-8")
        body = java.replace("@MIXINS@", package).replace("@HELPERS@", helpers)
        name = JAVA_ROOT + namespace.replace(".", "/") + "/" + symbol + ".java"
        require(name not in tree and name not in sources
                and body.startswith("package " + namespace + ";"), "support source collision")
        sources[name] = Entry(body.encode(), 0o644)
    return sources


def tools_for(work, tools, new, new_libs):
    loader = next(f for f in new_libs if f.stem == LOADERS[TARGET][1])
    compiler = YarnCompiler(work, tools)
    isolated = compiler.path((work / "tools", *tools, loader))
    compiler.run("javac", "--release", "21", "-proc:none", "-implicit:none", "-encoding", "UTF-8",
                 "-sourcepath", compiler.empty, "-processorpath", compiler.empty, "-Xlint:all", "-Werror",
                 "-cp", isolated, "-d", work / "tools", JAVA, QUADS, WIDGET, WIDENER)
    overlay = work / "access"
    raw = compiler.run("java", "-XX:ActiveProcessorCount=2", "-Xmx256m", "-cp", isolated,
                       "ListAccessBridge", "named", new, overlay)
    proof = json_object(raw.encode(), "Loader projection")
    require(proof["namespace"] == "named" and proof["spec_sha256"] == digest(proof["declarations"].encode())
            == ACCESS_PIN and proof["targets"] == OVERLAY
            and {p: digest(v.contents) for p, v in scan(overlay).items()} == OVERLAY,
            "unexpected native access change")
    with ZipFile(loader) as jar:
        extra = jar.read("META-INF/jars/mixinextras-fabric-0.5.0.jar")
    require(digest(extra) == EXTRA, "Loader's nested MixinExtras changed")
    library = work / (EXTRA + ".jar")
    require(not library.exists(), "unexpected second MixinExtras owner")
    library.write_bytes(extra)
    return compiler, overlay, library, proof


def configure(tree, used, access, bindings):
    meta, path, config, helpers, active = contract(tree)
    pkg = config["package"]
    mixins = sorted(set(used) & set(TEMPLATES["mixins"]))
    require(mixins and not set(mixins) & set(config["client"]), "overlapping generated clients")
    # Never add an injection to an authored class that is not registered.
    registered = {JAVA_ROOT + c.replace(".", "/") + ".java" for c in active}
    require(all(site["path"] in registered for site in bindings if site["rule"] == "ui.capture-grid-prefix"),
            "menu callback is not a required client mixin")
    config["client"].extend(mixins)
    meta["accessWidener"] = ACCESS
    meta["depends"].update({"java": ">=21", "fabricloader": ">=" + LOADERS[TARGET][0], "minecraft": TARGET})
    return {path: Entry(render_json(config), tree[path].mode),
            METADATA: Entry(render_json(meta), tree[METADATA].mode),
            RESOURCE_ROOT + ACCESS: Entry(access["declarations"].encode(), 0o644)}


def authorize(expected, source, path=None, pin=None):
    require((path is None) == (pin is None), "both the reviewed intent file and its independent digest are required")
    if path is None:
        return False
    actual = checked_bytes(path, pin, source, MAX_PROFILE)
    require(actual == expected, "stale or inexact UI compatibility intent")
    return True


def stage(source, lock_path, profile_path, trusted, work, intent_path=None, intent_pin=None):
    """Never return the draft, even privately, until its exact change envelope was reviewed."""
    require(source.absolute() == source.resolve(strict=True), "canonical source root required")
    source = source.resolve()
    require(not work.resolve().is_relative_to(source) and work.resolve() == work and not any(work.iterdir()),
            "use a fresh private work directory")
    raw = checked_bytes(profile_path, trusted, source, MAX_PROFILE)
    doc = json_object(raw, "UI inputs")
    require(set(doc) == {"schema", "kind", "source_tree_sha256", "sdk_lock_sha256", "inputs", "mappings"}
            and type(doc["schema"]) is int and doc["schema"] == 1 and doc["kind"] == PROFILE, "invalid UI profile")
    tree = scan(source)
    require(RECEIPT not in tree and tree_digest(tree) == doc["source_tree_sha256"], "unreviewed UI source")
    rules = identity()
    lock = checked_bytes(lock_path, doc["sdk_lock_sha256"], source, MAX_PROFILE)
    targets, sdk = pin_lock(lock)
    require(targets[TARGET]["loader"] == LOADERS[TARGET][0], "loader lock differs")
    units = declarations(tree)
    _, _, config, helpers, _ = contract(tree)
    package = config["package"]
    pool = support(tree, package, helpers)
    mappings = mapping_pair(doc["mappings"], source, work)
    tools, old, new, new_libs, old_libs = profile_inputs(doc["inputs"], source, work)
    overlaps = {SOURCE: roles(SOURCE, old, old_libs), TARGET: roles(TARGET, new, new_libs, matrix=MATRIX)}
    for item in new_libs:
        with ZipFile(item) as jar:
            require(not any(n.endswith(".class") and "com/llamalad7/mixinextras/" in n for n in jar.namelist()),
                    "unexpected MixinExtras owner")
    compiler, overlay, extra, access = tools_for(work, tools, new, new_libs)
    pristine, paths = work / "original", work / "files"
    templates, names = work / "support", work / "names"
    authored = {p: tree[p] for p in units}
    write_tree(pristine, authored)
    write_tree(templates, pool)
    paths.write_text("".join(p+"\n" for p in units), encoding="utf-8")
    names.write_text("".join(p+"\n" for p in sorted(pool)), encoding="utf-8")

    def project(order):
        def cp(libs):
            return libs if order == "fabric" else (libs[-1], *libs[:-1])

        draft = work / ("draft-" + order)
        old_cp = compiler.path((old, *cp(old_libs)))
        new_cp = compiler.path((overlay, new, *cp(new_libs), extra))
        output = compiler.rule("WidgetProjection", pristine, paths, old, new, old_cp, new_cp,
                               draft, overlay, templates, names, package, helpers)
        result = json_object(output.encode(), "UI projection")
        proof = result["bindings"]
        used = result["support"]
        features = result["features"]
        require(set(proof) == {"sites", "targetErrors", "review"} and not proof["targetErrors"]
                and all(isinstance(row, list) for row in proof.values()) and proof["sites"]
                and features == sorted(set(features)) and "custom-list" in features and set(features) <= EFFECTS.keys(),
                "incomplete or unsupported attributed UI")
        additions = {p: v for p, v in pool.items() if Path(p).stem in used}
        require(used == sorted(Path(p).stem for p in additions), "unknown UI dependency")
        projected = scan(draft)
        require(projected.keys() == authored.keys() | additions.keys()
                and all(projected[p] == v for p, v in additions.items()), "unexpected support or Java output")
        witnessed = {row["path"] for row in proof["sites"]}
        require(witnessed <= authored.keys(), "unknown authoring path")
        staged = {**tree, **additions, **configure(tree, used, access, proof["sites"])}
        for name in units:
            if authored[name].contents != projected[name].contents:
                require(name in witnessed and projected[name].contents, "unwitnessed Java edit")
                staged[name] = Entry(projected[name].contents, authored[name].mode)
        return staged, result

    staged, result = agreement(project("fabric"), project("quilt"))
    require(scan(pristine) == authored and scan(templates) == pool and tree == scan(source) and rules == identity(),
            "inputs changed during UI projection")
    proof = result["bindings"]
    envelope = {
        "schema": 1, "kind": "fabric-yarn-ui-intent.v1", "from": SOURCE, "to": TARGET,
        "source_tree_sha256": doc["source_tree_sha256"], "intermediate_tree_sha256": tree_digest(staged),
        "sdk_lock_sha256": sdk, "profile_sha256": trusted, "rules_sha256": rules,
        "access": access, "support": result["support"], "nested_mixinextras_sha256": EXTRA,
        "decisions": {name: EFFECTS[name] for name in result["features"]},
        "changes": [{"path": name, "before": digest(tree[name].contents) if name in tree else None,
                     "after": digest(staged[name].contents)} for name in sorted(staged) if tree.get(name) != staged[name]],
        "bindings": proof["sites"], "review": proof["review"],
        "scope": "ALLOW_PRIVATE_UI_INTERMEDIATE_ONLY",
    }
    expected = render_json(envelope)
    require(len(expected) <= MAX_PROFILE, "oversized review envelope")
    allowed = authorize(expected, source, intent_path, intent_pin)
    report = {
        "schema": 1, "kind": "fabric-yarn-ui-pass.v1", "from": SOURCE, "to": TARGET,
        "source_tree_sha256": doc["source_tree_sha256"], "intermediate_tree_sha256": tree_digest(staged),
        "sdk_lock_sha256": sdk, "profile_sha256": trusted, "rules_sha256": rules,
        "mappings": mappings, "loader_overlaps": overlaps, "classpath_order_comparison": "MATCH",
        "java_files": len(units), "added_java_files": len(result["support"]),
        "review_document_utf8": expected.decode(), "review_sha256": digest(expected),
        "intent_accepted": allowed, "target_javac_errors_without_processors": proof["targetErrors"],
        "status": "INTERMEDIATE_ONLY" if allowed else "REVIEW_REQUIRED",
        "effective_target_graph": "NOT_VERIFIED", "artifact_build": "NOT_RUN", "client_visual": "NOT_RUN",
        "handoff": "NOT_ADMITTED", "linux_candidate": "NOT_RUN", "linux_headless": "NOT_RUN",
    }
    return staged if allowed else None, report


def plan(source, lock, profile, trusted, intent=None, intent_sha=None):
    with TemporaryDirectory(prefix="modporter-fabric-yarn-ui-") as tmp:
        _, report = stage(source, lock, profile, trusted, Path(tmp).resolve(), intent, intent_sha)
    return report
