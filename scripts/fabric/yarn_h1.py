"""Attributed, hash-bound Yarn 1.20.1 -> 1.21.1 source rules.

A pass is not a route. Intermediate drafts never leave the private workspace
or exempt the remaining rules, Gradle owner, AP, packaging or handoff gates.
"""
from __future__ import annotations

import os
from pathlib import Path
import re
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from .qualified_h1 import (ALLOWED_PACKAGE, Compiler, MAX_PROFILE, SOURCE, TARGET,
                           _source_groups, checked_bytes, profile_inputs)
from .route import (BUILD, Entry, decode, digest, inspect, json_object, pin_lock, properties,
                    render_json, require, scan, source_layout, tree_digest)
from .yarn_layout import project as project_layout
from fabric_port import write_tree
from fabric_yarn_classes import TINY, yarn_index
from fabric_yarn_route_preflight import DECLARATION

PROFILE = "fabric-yarn-h1-inputs.v1"
RULES = Path(__file__).resolve().parent / "yarn"
PASSES = ("YarnContract.java", "YarnPass.java", "PayloadPass.java", "FoodPass.java", "DebugPass.java",
          "PositionedPass.java", "AtlasPass.java", "AtlasBounds.java", "AtlasCells.java")
TEMPLATE = "AtlasBridge.java.template"
HUD_CLIENTS = {
    SOURCE: "56b71336d2b4fdffd197f56595b0da93e32a946f78f382a299b8f4b92758bb0f",
    TARGET: "499f6897d1837516680f3114072d8106e11c9adcd933fe5cf051b551089b0c99",
}
YARN = {
    SOURCE: ("1.20.1+build.10", "5444b470f35b892862908bb27314c0b5b325369fd60896d8d809e635d5371bea"),
    TARGET: ("1.21.1+build.3", "4ec570889585cb958b7d3c9dd94ce4064b16ab797dffec152bc8486c59a4010b"),
}
# Use the published Loader and Mixin that participate in each attribution.
LOADER = {
    SOURCE: ("0.16.10", "23557a7d6da3db971a6f9620cb62e7b6e6d1509f5138ebb87529877d2400e568",
             "4631f67da980ae2ac9e6e285a7df4680645e2f37a6a14acc775f97982162c2a2"),
    TARGET: ("0.18.4", "ea300b841949a290641db8c137e3da205462a089a7472d8f1657179fd23bcf4a",
             "e7889fcd185e4199052dcbcf0fe2128581cbf8630aea7feb37429667b1ba49a9"),
}


def identity():
    folder = RULES.parent
    files = [folder / name for name in (
        "route.py", "artifact.py", "qualified_layout.py", "qualified_h1.py", "yarn_h1.py", "yarn_layout.py")]
    files += [folder.parent / name for name in (
        "fabric_port.py", "fabric_yarn_classes.py", "fabric_yarn_route_preflight.py", "fabric_h1_dispatch.py",
        "fabric_sdk_preflight.py")]
    files += [RULES / name for name in (*PASSES, TEMPLATE)]
    return digest(render_json({p.relative_to(folder.parent).as_posix(): digest(p.read_bytes()) for p in files}))


def profile_check(doc, tree, raw_lock):
    require(isinstance(doc, dict) and set(doc) - {"hud_clients", "build_inputs"} == {
        "schema", "kind", "source_tree_sha256", "sdk_lock_sha256", "inputs", "mappings"}
        and doc["kind"] == PROFILE and type(doc["schema"]) is int and doc["schema"] == 1,
        "unrecognized Yarn H1 profile")
    require(tree_digest(tree) == doc["source_tree_sha256"], "source tree differs from reviewed Yarn H1 profile")
    targets, sdk = pin_lock(raw_lock)
    require(sdk == doc["sdk_lock_sha256"] and targets[TARGET]["loader"] == LOADER[TARGET][0],
            "Yarn H1 SDK digest or Loader differs")
    require(isinstance(doc["mappings"], dict) and set(doc["mappings"]) == {SOURCE, TARGET}, "Yarn pair required")
    if "hud_clients" in doc:
        hud = doc["hud_clients"]
        require(isinstance(hud, dict) and set(hud) == HUD_CLIENTS.keys(), "both local client inputs required")
        for version, sha in HUD_CLIENTS.items():
            row = hud[version]
            require(isinstance(row, dict) and set(row) == {"path", "sha256"} and row["sha256"] == sha
                    and isinstance(row["path"], str) and Path(row["path"]).is_absolute(),
                    "unreviewed HUD client")
    facts = inspect(tree)
    require(facts["minecraft"] == SOURCE and facts["mapping_mode"] == "yarn"
            and not facts["has_access_widener"], "requires H1 Yarn without unprojected access changes")
    build = decode(tree, BUILD)
    declarations = list(DECLARATION.finditer(build))
    require(len(declarations) == 1 and build.count("net.fabricmc:yarn:") == 1,
            "requires one supported authored Yarn dependency")
    props = properties(tree)
    authored = declarations[0][2]
    if authored == "$" + "{project.yarn_mappings}":
        authored = props.get("yarn_mappings")
    require(authored == YARN[SOURCE][0] and props.get("loader_version") == LOADER[SOURCE][0],
            "Yarn or Loader differs from the reviewed source platform")
    layout = source_layout(build)
    require(not layout.ambiguous and layout.files(tree, "resources", "fabric.mod.json") == [facts["metadata"]],
            "ambiguous Yarn source or metadata ownership")
    units = _source_groups(tree, layout.java, "Yarn H1")
    require(units == facts["java_sources"], "unattributed Java source roots")
    require(not any(n.endswith((".kt", ".scala", ".groovy")) for n in tree), "unsupported mixed source set")
    return facts, layout, units


def unconditional_clients(tree, layout, facts, *, include_optional=False):
    directives = facts["mixin_declarations"]
    require(isinstance(directives, list), "malformed mixin registration")
    configs, owners, clients = set(), set(), set()
    for directive in directives:
        if isinstance(directive, str):
            name, env = directive, "*"
        else:
            require(isinstance(directive, dict) and set(directive) == {"config", "environment"},
                    "complex mixin registration")
            name, env = directive["config"], directive["environment"]
        require(isinstance(name, str) and re.fullmatch(r"[A-Za-z0-9_.-]+\.json", name)
                and name not in configs and env in ("client", "server", "*"), "invalid or duplicate mixin config")
        configs.add(name)
        matches = layout.files(tree, "resources", name)
        require(len(matches) == 1, "mixin config must have a single main resource owner")
        config = json_object(tree[matches[0]].contents, name)
        pkg = config.get("package")
        require(isinstance(pkg, str) and ALLOWED_PACKAGE.fullmatch(pkg), "expected literal mixin package")
        injectors = config.get("injectors", {})
        for side in ("mixins", "client", "server"):
            entries = config.get(side, [])
            require(isinstance(entries, list), "invalid mixin list")
            for simple in entries:
                require(isinstance(simple, str) and re.fullmatch(r"[A-Za-z_$][A-Za-z_$0-9]*", simple),
                        "invalid mixin member")
                owner = pkg + "." + simple
                require(owner not in owners, "overlapping mixin registrations")
                owners.add(owner)
                if (include_optional and side == "client" and env == "client"
                        and config.get("required") is False and entries == [simple]
                        and set(config) <= {"package", "client", "compatibilityLevel", "required"}
                        and len(layout.files(tree, "java", owner.replace(".", "/") + ".java")) == 1):
                    # Distinct namespace: never authorize a mandatory selector or debug accessor.
                    clients.add("?" + owner)
                if side == "client" and env != "server" and "plugin" not in config and "parent" not in config \
                        and config.get("required") is True and isinstance(injectors, dict) \
                        and type(injectors.get("defaultRequire")) is int and injectors["defaultRequire"] == 1 \
                        and len(layout.files(tree, "java", owner.replace(".", "/") + ".java")) == 1:
                    clients.add(owner)
    return sorted(clients)


def signatures(target):
    # Intermediary names, enclosing class and descriptors together. In particular,
    # old method_43902 still exists but is now tryParse, not the new .of.
    string = "Ljava/lang/String;"
    pair = "(" + string * 2 + ")"
    resource = "Lnet/minecraft/class_2960;"
    context = "Lnet/minecraft/class_1792$class_9635;" if target else ""
    connection = "Lnet/minecraft/class_8792;" if target else ""
    expected = {
        (2960, "m", pair + resource, "method_43902", "tryParse" if target else "of"),
        (2960, "m", pair + "V", "<init>", "<init>"),
        (332, "m", "(Lnet/minecraft/class_327;Ljava/util/List;IILnet/minecraft/class_8000;)V", "method_51435",
         "drawTooltip"),
        (8001, "f", "Lnet/minecraft/class_8000;", "field_41687", "INSTANCE"),
        (2561, "m", "()Lnet/minecraft/class_5250;", "method_43473", "empty"),
        (2561, "m", "()Lnet/minecraft/class_7417;", "method_10851", "getContent"),
        (1836, "m", "()Z", "method_47370", "isCreative"),
        (1836, "m", "()Z", "method_8035", "isAdvanced"),
        (5684, "m", "(Lnet/minecraft/class_5632;)Lnet/minecraft/class_5684;", "method_32663", "of"),
        (1799, "m", f"({context}Lnet/minecraft/class_1657;Lnet/minecraft/class_1836;)Ljava/util/List;",
         "method_7950", "getTooltip"),
        (3324, "m", f"(Lnet/minecraft/class_2535;Lnet/minecraft/class_3222;{connection})V",
         "method_14570", "onPlayerConnect"),
    }
    expected.update({(332, "m", f"({resource}IIIIII)V", "method_25302", "drawTexture"),
                     (332, "m", f"({resource}IIIFFIIII)V", "method_25291", "drawTexture"),
                     (1060, "m", f"({resource})V", "method_22813", "bindTexture")})
    if target:
        texture = "Lnet/minecraft/class_1044;"
        expected.update({(332, "m", f"({resource}IIIII)V", "method_52707", "drawGuiTexture"),
                         (7764, "f", "Lnet/minecraft/class_1011;", "field_40539", "image"),
                         (1011, "m", "(Ljava/util/function/IntUnaryOperator;)V", "method_51596", "apply"),
                         (8684, "m", f"({resource}Lnet/minecraft/class_3298;)Lnet/minecraft/class_7764;",
                          "loadSprite", "loadSprite"),
                         (4013, "m", "(Lnet/minecraft/class_3300;)V", "method_14491", "reload"),
                         (7948, "m", "(Lnet/minecraft/class_3300;Lnet/minecraft/class_7948$class_7949;)V",
                          "method_47673", "load"),
                         (1060, "m", f"({resource}){texture}", "method_4619", "getTexture"),
                         (1060, "m", f"({resource}{texture}){texture}", "method_34590", "getOrDefault")})
        expected.update({(340, "f", "Z", "field_45988", "showDebugHud"),
                         (310, "m", "()Lnet/minecraft/class_340;", "method_53526", "getDebugHud"),
                         (340, "m", "()Z", "method_53536", "shouldShowDebugHud"),
                         (8828, "f", "Lnet/minecraft/class_8828;", "field_46625", "EMPTY"),
                         (2960, "m", f"({string}){resource}", "method_60654", "of"),
                         (2960, "m", pair + resource, "method_60655", "of"),
                         (9334, "f", "Lnet/minecraft/class_9331;", "field_50074", "HIDE_TOOLTIP")})
    else:
        expected.add((315, "f", "Z", "field_1866", "debugEnabled"))
        expected.add((7417, "f", "Lnet/minecraft/class_7417;", "field_39004", "EMPTY"))
        expected.add((2960, "m", f"({string})V", "<init>", "<init>"))
    return {("net/minecraft/class_" + str(index), *member) for index, *member in expected}


def mapping_inputs(mapping, source, work):
    result = {}
    for version, (revision, sha) in YARN.items():
        item = mapping[version]
        require(isinstance(item, dict) and set(item) == {"path", "sha256"} and item["sha256"] == sha
                and isinstance(item["path"], str) and Path(item["path"]).is_absolute(),
                "exact pinned Yarn v2 archive required")
        path = work / (version + "-yarn.jar")
        path.write_bytes(checked_bytes(item["path"], sha, source, 48 * 1024**2))
        _, classes = yarn_index(path, sha, version)
        target = version == TARGET
        owners = {1060: "client/texture/TextureManager", 315: "client/option/GameOptions", 340: "client/gui/hud/DebugHud", 310: "client/MinecraftClient",
                  2561: "text/Text", 7417: "text/TextContent", 5250: "text/MutableText",
                  2960: "util/Identifier", 5684: "client/gui/tooltip/TooltipComponent", 1799: "item/ItemStack",
                  8000: "client/gui/tooltip/TooltipPositioner", 8001: "client/gui/tooltip/HoveredTooltipPositioner",
                  5348: "text/StringVisitable", 332: "client/gui/DrawContext", 327: "client/font/TextRenderer",
                  3324: "server/PlayerManager", 1657: "entity/player/PlayerEntity",
                  2535: "network/ClientConnection", 3222: "server/network/ServerPlayerEntity",
                  5632: "item/tooltip/TooltipData" if target else "client/item/TooltipData",
                  1836: "item/tooltip/TooltipType" if target else "client/item/TooltipContext"}
        if target:
            owners.update({1011: "client/texture/NativeImage", 7764: "client/texture/SpriteContents",
                           8684: "client/texture/SpriteOpener", 4013: "resource/SynchronousResourceReloader",
                           7948: "client/texture/atlas/AtlasSource", 3300: "resource/ResourceManager",
                           3298: "resource/Resource", 1044: "client/texture/AbstractTexture"})
            owners.update({8828: "text/PlainTextContent", "1792$class_9635": "item/Item$TooltipContext", 8792: "server/network/ConnectedClientData",
                           9334: "component/DataComponentTypes", 9331: "component/ComponentType"})
        require(all(classes.get("net/minecraft/class_" + str(k)) == "net/minecraft/" + name
                    for k, name in owners.items()), "unexpected Yarn declaring class")
        expected, found = signatures(target), set()
        with ZipFile(path) as jar:
            owner = None
            for line in jar.read(TINY).decode("utf-8").splitlines():
                if line.startswith("c\t"):
                    owner = line.split("\t")[1]
                elif line.startswith(("\tm\t", "\tf\t")):
                    row = owner, *line.split("\t")[1:]
                    if row in expected:
                        require(row not in found, "duplicate Yarn member")
                        found.add(row)
        require(found == expected, "reviewed member absent in Yarn mapping")
        result[version] = {"revision": revision, "sha256": sha, "owners": len(owners), "members": len(found)}
    return result


def verify_roles(version, api, dependencies):
    _, loader, mixin = LOADER[version]
    tokens = {
        "net/fabricmc/loader/api/FabricLoader.class": loader,
        "org/spongepowered/asm/mixin/Mixin.class": mixin,
        "org/spongepowered/asm/mixin/injection/At.class": mixin,
        "org/spongepowered/asm/mixin/injection/Inject.class": mixin,
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.class": mixin,
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.class": mixin,
    }
    seen = set()
    for path in (api, *dependencies):
        with ZipFile(path) as jar:
            for name in jar.namelist():
                if name.endswith(".class"):
                    if name in tokens:
                        require(name not in seen and path.stem == tokens[name], "ambiguous Loader or Mixin owner")
                        seen.add(name)
                    if name.startswith("META-INF/versions/"):
                        require(path.stem == loader or not any("/" + prefix in name for prefix in (
                            "net/minecraft/", "org/spongepowered/", "net/fabricmc/loader/")),
                            "versioned overlay on reviewed API")
    require(seen == tokens.keys(), "missing exact Loader or Mixin library")


class YarnCompiler(Compiler):
    """Share the isolated tool runner, not the official-mapped source passes."""

    def __init__(self, work, tools):
        home = os.environ.get("JAVA_HOME")
        require(home and Path(home).is_absolute(), "set JAVA_HOME to a trusted JDK 21")
        self.bin = Path(home).resolve(strict=True) / "bin"
        self.work = work
        self.cp = self.path([work / "tools", *tools])
        self.empty = work / "empty"
        self.empty.mkdir()
        require(self.run("javac", "-version").startswith("javac 21."), "trusted JDK 21 required")
        self.run("javac", "--release", "21", "-proc:none", "-implicit:none", "-encoding", "UTF-8",
                 "-sourcepath", self.empty, "-processorpath", self.empty, "-Xlint:all", "-Werror",
                 "-cp", self.path(tools), "-d", work / "tools", *(RULES / f for f in PASSES))


def payload_client(metadata, layout, tree):
    """Client registration must already be in one active, ordinary entrypoint."""
    entries = metadata.get("entrypoints")
    depends = metadata.get("depends")
    if not (type(metadata.get("schemaVersion")) is int and metadata["schemaVersion"] == 1
            and metadata.get("environment") == "*" and isinstance(entries, dict)
            and not {"main", "server", "preLaunch"} & entries.keys()
            and not {"languageAdapters", "jars"} & metadata.keys()
            and isinstance(depends, dict) and isinstance(depends.get("fabric-api"), str)
            and depends["fabric-api"].strip()):
        return None
    client = entries.get("client")
    if (isinstance(client, list) and len(client) == 1 and isinstance(client[0], str)
            and ALLOWED_PACKAGE.fullmatch(client[0])
            and len(layout.files(tree, "java", client[0].replace(".", "/") + ".java")) == 1):
        return client[0]
    return None


def add_payload_main(raw, owner):
    """Only insert the primary registration; retain author formatting and all keys."""
    original = json_object(raw, "fabric.mod.json")
    entries = original.get("entrypoints")
    require(ALLOWED_PACKAGE.fullmatch(owner) and isinstance(entries, dict)
            and "main" not in entries and entries, "invalid new payload initializer")
    # Exact token, one occurrence. Reparsing the output also rejects a nested
    # or escaped spelling, including similar text embedded in a string.
    markers = list(re.finditer(rb'"entrypoints"\s*:\s*\{([ \t\r\n]*)', raw))
    require(len(markers) == 1, "ambiguous entrypoint object")
    marker = markers[0]
    insert = b'"main": ["' + owner.encode("ascii") + b'"],' + marker.group(1)
    result = raw[:marker.end()] + insert + raw[marker.end():]
    require(json_object(result, "staged metadata") == original | {
        "entrypoints": entries | {"main": [owner]}
    }, "metadata changed beyond the common initializer")
    return result


def apply_payloads(compiler, tree, layout, facts, evidence, pristine, draft, paths, old, new, old_cp, new_cp):
    """Join an entire sender/receiver family, never one side of the wire."""
    candidates = evidence["payloadCandidates"]
    if not candidates:
        return {}, {"status": "NOT_APPLICABLE"}

    def held(reason):
        evidence["held"].extend(dict(site, reason=reason) for site in candidates)
        return {}, {"status": "HELD", "reason": reason}

    meta = facts["metadata"]
    metadata = json_object(tree[meta].contents, meta)
    client = payload_client(metadata, layout, tree)
    if not client:
        return held("play S2C requires a unique client initializer and unambiguous common registration")
    if len(candidates) != 1:
        return held("multiple play S2C packet constructors require a closed-family proof")
    out = compiler.work / "typed"
    raw = compiler.rule("PayloadPass", pristine, draft, out, paths, old, new, old_cp, new_cp, client)
    report = json_object(raw.encode("utf-8"), "play S2C pass")
    if set(report) == {"held"} and isinstance(report["held"], str):
        return held(report["held"])
    require(set(report) == {"channels", "sites", "mainClass", "mainPath", "targetErrors", "handlers"}
            and all(isinstance(report[k], list) for k in ("channels", "sites", "handlers", "targetErrors"))
            and report["channels"] and report["sites"], "invalid payload witness")
    owner, main = report["mainClass"], report["mainPath"]
    require(isinstance(owner, str) and ALLOWED_PACKAGE.fullmatch(owner) and isinstance(main, str)
            and main.casefold() not in {p.casefold() for p in tree}, "common initializer collision")
    generated = scan(out)
    require(generated.keys() == set(facts["java_sources"]) | {main}
            and layout.files(tree | generated, "java", owner.replace(".", "/") + ".java") == [main],
            "unexpected play S2C outputs")
    paths_changed = {s["path"] for s in report["sites"]}
    require({n for n in generated if n != main and generated[n].contents != tree[n].contents} == paths_changed
            and all(generated[n].contents for n in paths_changed | {main}),
            "unwitnessed or missing play S2C edit")
    channels, handlers = report["channels"], report["handlers"]
    fields = {ch["field"] for ch in channels}
    require(len(fields) == len(channels) == len(handlers) == len({ch["id"] for ch in channels})
            and {h["field"] for h in handlers} == fields
            and all(ch["id"].split(":", 1)[0] == metadata.get("id") for ch in channels),
            "payload identifiers must be uniquely owned by this project")
    edits = {n: Entry(generated[n].contents, tree[n].mode) for n in paths_changed}
    edits[main] = Entry(generated[main].contents, 0o644)
    edits[meta] = Entry(add_payload_main(tree[meta].contents, owner), tree[meta].mode)
    _source_groups(tree | edits, layout.java, "typed payload")
    evidence["targetErrors"] = report.pop("targetErrors")
    return edits, report | {
        "status": "ATTRIBUTED", "clientClass": client, "resource": meta,
        "wire": {"direction": "play-s2c", "floats": 1, "maxBytes": 1048576, "ignoreTrailing": True},
        "scheduling": "one client.execute by the target Fabric API before the typed receiver",
    }


TOOLTIP = "fabric.yarn-tooltip-mutable-tail.v1"
FOOD = "fabric.yarn-food-component-values.v1"
DEBUG = "fabric.yarn-debug-raw-switch.v1"
ATLAS = "fabric.yarn-hud-atlas.v1"
BUNDLE = "fabric.yarn-project-intent.v1"


def approval_map(data, basis):
    """A multi-rule document is a bundle of exact reviews, never a mode flag."""
    if data is None:
        return {}
    doc = json_object(data, "Yarn project intent")
    require(type(doc.get("schema")) is int and doc["schema"] == 1
            and doc.get("basis_sha256") == basis, "stale Yarn intent basis")
    if doc.get("kind") == BUNDLE:
        rows = doc.get("review_documents_utf8")
        require(set(doc) == {"kind", "schema", "basis_sha256", "review_documents_utf8"}
                and isinstance(rows, list) and 2 <= len(rows) <= 4 and all(isinstance(s, str) for s in rows)
                and render_json(doc) == data, "not a canonical Yarn project intent")
    else:
        rows = [data.decode("utf-8")]
    result = {}
    for value in rows:
        raw = value.encode("utf-8")
        part = json_object(raw, "Yarn review")
        rule = part.get("rule")
        require(isinstance(rule, str) and rule in (TOOLTIP, FOOD, DEBUG, ATLAS) and rule not in result
                and part.get("basis_sha256") == basis and len(raw) <= 65536, "unknown, stale or repeated review")
        result[rule] = raw
    require(list(result) == [k for k in (TOOLTIP, FOOD, DEBUG, ATLAS) if k in result], "noncanonical review order")
    return result


def acceptance_for(reviews, rule, work):
    if rule not in reviews:
        return ()
    path = work / rule
    path.write_bytes(reviews[rule])
    return path, digest(reviews[rule])


def review_documents(impacts, basis, supplied):
    docs = {}
    for s in impacts:
        raw = s.encode("utf-8")
        doc = json_object(raw, "project impact")
        rule = doc.get("rule")
        require(isinstance(rule, str) and rule in (TOOLTIP, FOOD, DEBUG, ATLAS) and rule not in docs
                and doc.get("basis_sha256") == basis and len(raw) <= 65536, "duplicate or unbound effect")
        docs[rule] = {"review_document_utf8": s, "review_sha256": digest(raw), "rule": rule,
                      "applied": rule in supplied}
    require(all(rule in docs and docs[rule]["review_document_utf8"].encode("utf-8") == raw
                for rule, raw in supplied.items()), "approval contains a missing, stale or unmatched effect")
    return list(docs.values())


def add_debug_accessor(tree, layout, facts, owner, accessor):
    return _add_client_accessor(tree, layout, facts, owner, accessor, "ModPorterRawDebug")


def _add_client_accessor(tree, layout, facts, owner, accessor, prefix):
    """Append to the same mandatory client list, never to a common or soft config."""
    package, _, simple = owner.rpartition(".")
    p, _, name = accessor.rpartition(".")
    require(package == p and ALLOWED_PACKAGE.fullmatch(accessor)
            and re.fullmatch(prefix + r"[0-9a-f]{12}", name), "unexpected generated accessor")
    found = []
    for item in facts["mixin_declarations"]:
        base = item["config"] if isinstance(item, dict) else item
        path, = layout.files(tree, "resources", base)
        raw = tree[path].contents
        doc = json_object(raw, path)
        if doc.get("package") != package:
            continue
        require(all(name not in doc.get(part, []) for part in ("client", "mixins", "server")),
                "accessor already present")
        clients = doc.get("client", [])
        if simple not in clients:
            continue
        require(owner in unconditional_clients(tree, layout, facts), "missing mandatory client owner")
        starts = list(re.finditer(rb'"client"\s*:\s*\[([ \t\r\n]*)', raw))
        require(len(starts) == 1, "ambiguous client array")
        i = raw.find(b"]", starts[0].end())
        require(i >= 0, "unfinished client array")
        at = len(raw[:i].rstrip())
        updated = raw[:at] + b',' + starts[0].group(1) + b'"' + name.encode() + b'"' + raw[at:]
        require(json_object(updated, path) == doc | {"client": clients + [name]},
                "accessor changed unrelated Mixin settings")
        found.append((path, Entry(updated, tree[path].mode)))
    require(len(found) == 1, "ambiguous Mixin registration")
    return found[0]


def scoped_family(rule, compiler, basis, tree, layout, facts, evidence, pristine, paths, old, new,
                  old_cp, new_cp, active, impacts, reviews):
    """Review the original graph. Apply only the explicitly accepted family to the live draft."""
    food = rule == FOOD
    pass_name = "FoodPass" if food else "DebugPass"
    candidates = evidence["foodCandidates" if food else "debugCandidates"]
    if not candidates:
        return {"status": "NOT_APPLICABLE"}
    source = {name: tree[name] for name in _source_groups(tree, layout.java, "Yarn family")}
    before = compiler.work / (pass_name + "-before")
    after = compiler.work / (pass_name + "-after")
    current = compiler.work / (pass_name + "-paths")
    write_tree(before, source)
    current.write_text("".join(name + "\n" for name in sorted(source)), encoding="utf-8")
    approval = acceptance_for(reviews, rule, compiler.work)
    extra = () if food else (active,)
    out = compiler.rule(pass_name, pristine, before, after, paths, current, old, new, old_cp, new_cp,
                        basis, *extra, *approval)
    report = json_object(out.encode("utf-8"), pass_name)
    if set(report) == {"held"} and isinstance(report["held"], str):
        require(not approval, "held family cannot consume an approval")
        evidence["held"].extend(dict(site, reason=report["held"]) for site in candidates)
        return {"status": "HELD", "reason": report["held"]}
    required = {"sites"} if food else {"owner", "path", "mixin", "getter"}
    require(set(report) == required | {"intent", "targetErrors"} and isinstance(report["intent"], str)
            and isinstance(report["targetErrors"], list), "incomplete rule witness")
    impacts.append(report.pop("intent"))
    doc = json_object(impacts[-1].encode("utf-8"), "family scope")
    require(doc.get("rule") == rule, "unexpected application rule")
    if not approval:
        require(not after.exists() and not report["targetErrors"], "unapproved family produced an output")
        evidence["held"].extend(dict(site, reason="review required: " + rule) for site in candidates)
        return {"status": "REVIEW_REQUIRED"}
    generated = scan(after)
    if food:
        require(report["sites"] == doc["sites"] and generated.keys() == source.keys(),
                "unexpected food projection")
        changed = {s["path"] for s in report["sites"]}
        require(len(changed) == 2 and changed == doc["application_sources"].keys()
                and all(digest(source[n].contents) == doc["application_sources"][n] for n in changed),
                "food value ownership or input changed")
    else:
        path, accessor, owner = report["path"], report["mixin"], report["owner"]
        require(owner == doc["client_mixin"] and owner in unconditional_clients(tree, layout, facts)
                and accessor + "#" + report["getter"] + "()" == doc["client_accessor"]
                and path.casefold() not in {p.casefold() for p in tree}
                and layout.files(generated, "java", accessor.replace(".", "/") + ".java") == [path]
                and generated.keys() == source.keys() | {path}, "unexpected debug accessor")
        changed = {doc["source_read"]["path"]}
        config, entry = add_debug_accessor(tree, layout, facts, owner, accessor)
        tree[path] = Entry(generated[path].contents, 0o644)
        tree[config] = entry
        require(accessor in unconditional_clients(tree, layout, facts), "accessor is not a mandatory client mixin")
        report["resource"] = config
    require(changed == {n for n in source if source[n].contents != generated[n].contents}
            and all(generated[n].contents for n in changed), "family produced missing or unrelated Java edits")
    for name in changed:
        tree[name] = Entry(generated[name].contents, source[name].mode)
    evidence["targetErrors"] = report.pop("targetErrors")
    return report | {"status": "ATTRIBUTED"}


def add_hud_initializer(raw, client, helper):
    """Append to the unique existing client array; preserve author bytes outside it."""
    doc = json_object(raw, "fabric.mod.json")
    entries = doc.get("entrypoints")
    require(isinstance(entries, dict) and entries.get("client") == [client]
            and ALLOWED_PACKAGE.fullmatch(helper) and helper != client, "unexpected HUD client registration")
    arrays = list(re.finditer(rb'"client"\s*:\s*\[([ \t\r\n]*)', raw))
    require(len(arrays) == 1, "ambiguous HUD entrypoint")
    end = raw.find(b"]", arrays[0].end())
    require(end >= 0, "unterminated HUD entrypoint")
    at = len(raw[:end].rstrip())
    result = raw[:at] + b',' + arrays[0].group(1) + b'"' + helper.encode("ascii") + b'"' + raw[at:]
    require(json_object(result, "new HUD entrypoint") == doc | {
        "entrypoints": entries | {"client": [client, helper]}
    }, "HUD changes unrelated metadata")
    return result


def hud_owners(original, layout, facts):
    """Derive the unique owner pair from registrations, never from a mod name."""
    metadata = facts["metadata"]
    doc = json_object(original[metadata].contents, metadata)
    namespace = doc.get("id")
    client = payload_client(doc, layout, original)
    candidates = unconditional_clients(original, layout, facts)
    if not (client and isinstance(namespace, str) and re.fullmatch(r"[a-z][a-z0-9_-]{1,63}", namespace)
            and namespace not in {"minecraft", "fabricloader", "java"}
            and len({name.rpartition(".")[0] for name in candidates}) == 1):
        return None
    anchor = candidates[0]
    root = metadata.removesuffix("/fabric.mod.json")
    if root not in layout.resources or "." not in client or "." not in anchor:
        return None
    suffix = digest((client + "\n" + anchor).encode())[:12]
    helper = client.rpartition(".")[0] + ".ModPorterHud" + suffix
    accessor = anchor.rpartition(".")[0] + ".ModPorterHudPixels" + suffix
    resource = "modporter/hud_" + suffix
    for r in layout.resources:
        if any(name.casefold().startswith((r + "/" + path).casefold()) for name in original for path in (
                "assets/minecraft/atlases/gui.json", "assets/minecraft/textures/gui/icons.png",
                "assets/" + namespace + "/textures/gui/sprites/" + resource)):
            return None

    def java_root(owner):
        path = owner.replace(".", "/") + ".java"
        unit, = layout.files(original, "java", path)
        return unit.removesuffix("/" + path)

    settings = [client.rpartition(".")[0], anchor.rpartition(".")[0], namespace,
                suffix, java_root(client), java_root(anchor)]
    return (client, anchor, helper, accessor, namespace + ":" + resource,
            root + "/assets/minecraft/atlases/gui.json", settings)


def apply_atlas(compiler, basis, tree, layout, facts, evidence, pristine, paths, old, new, old_cp, new_cp,
                impacts, reviews, original, folder, clients):
    candidates = evidence["atlasCandidates"]
    if not candidates:
        return {"status": "NOT_APPLICABLE"}

    def held(reason):
        require(ATLAS not in reviews, "unverified HUD sheet cannot consume a review")
        evidence["held"].extend(dict(site, reason=reason) for site in candidates)
        return {"status": "HELD", "reason": reason}

    if clients is None:
        return held("HUD sheet requires both pinned local client archives")
    owners = hud_owners(original, layout, facts)
    if owners is None or len(candidates) != 1:
        return held("ambiguous HUD sheet, resource ownership or client registrations")
    client, anchor, helper, accessor, key, atlas, settings = owners
    metadata = facts["metadata"]
    updated = add_hud_initializer(tree[metadata].contents, client, helper)
    config, registration = _add_client_accessor(tree, layout, facts, anchor, accessor, "ModPorterHudPixels")
    source = {n: tree[n] for n in _source_groups(tree, layout.java, "HUD atlas")}
    before, after = compiler.work / "hud-before", compiler.work / "hud-after"
    current, ownership = compiler.work / "hud-paths", compiler.work / "hud-owners"
    write_tree(before, source)
    current.write_text("".join(n + "\n" for n in sorted(source)), encoding="utf-8")
    ownership.write_text("".join(s + "\n" for s in settings), encoding="utf-8")
    jars = []
    for version, sha in HUD_CLIENTS.items():
        jar = compiler.work / ("hud-" + version + ".jar")
        jar.write_bytes(checked_bytes(clients[version]["path"], sha, folder, 64 * 1024**2))
        jars.append(jar)
    approval = acceptance_for(reviews, ATLAS, compiler.work)
    out = compiler.rule("AtlasPass", pristine, before, after, paths, current, old, new, old_cp, new_cp,
                        basis, ownership, *jars, RULES / TEMPLATE, *approval)
    report = json_object(out.encode("utf-8"), "attributed HUD sheet")
    if set(report) == {"held"} and isinstance(report["held"], str):
        return held(report["held"])
    require(set(report) == {"intent", "targetErrors", "sites", "helper", "mixin", "getter"}
            and isinstance(report["intent"], str) and isinstance(report["targetErrors"], list),
            "incomplete HUD witness")
    impact = report.pop("intent")
    doc = json_object(impact.encode(), "HUD scope")
    require(doc.get("rule") == ATLAS and doc["sites"] == report["sites"] and doc["sites"]
            and helper == doc["client_entrypoint"] == report["helper"] and key == doc["gui_source"]
            and accessor == report["mixin"] and accessor + "#" + report["getter"] + "()" == doc["client_accessor"]
            and doc["source_client_sha256"] == HUD_CLIENTS[SOURCE]
            and doc["target_client_sha256"] == HUD_CLIENTS[TARGET]
            and all(n in original and digest(original[n].contents) == sha
                    for n, sha in doc["application_sources"].items()), "unexpected HUD scope or stale source")
    impacts.append(impact)
    if not approval:
        require(not after.exists() and not report["targetErrors"], "unapproved HUD output")
        evidence["held"].extend(dict(site, reason="review required: " + ATLAS) for site in candidates)
        return {"status": "REVIEW_REQUIRED"}

    generated = scan(after)
    bridge = settings[4] + "/" + helper.replace(".", "/") + ".java"
    mixin = settings[5] + "/" + accessor.replace(".", "/") + ".java"
    changed = {s["path"] for s in report["sites"]}
    require(generated.keys() == source.keys() | {bridge, mixin}
            and not {n.casefold() for n in tree} & {n.casefold() for n in (bridge, mixin, atlas)}
            and layout.files(generated, "java", helper.replace(".", "/") + ".java") == [bridge]
            and layout.files(generated, "java", accessor.replace(".", "/") + ".java") == [mixin]
            and digest(generated[bridge].contents) == doc["template_result_sha256"]
            and changed <= doc["application_sources"].keys()
            and changed == {n for n in source if source[n].contents != generated[n].contents}
            and all(generated[n].contents for n in changed | {bridge, mixin}), "unexpected HUD projection")
    for n in changed:
        tree[n] = Entry(generated[n].contents, source[n].mode)
    for n in (bridge, mixin):
        tree[n] = Entry(generated[n].contents, 0o644)
    tree[metadata] = Entry(updated, tree[metadata].mode)
    tree[config] = registration
    tree[atlas] = Entry(render_json({"sources": [{"type": key}]}), 0o644)
    require(accessor in unconditional_clients(tree, layout, facts), "missing required SpriteContents accessor")
    evidence["targetErrors"] = report.pop("targetErrors")
    return report | {"status": "ATTRIBUTED", "resource": atlas, "config": config}


def stage(source, lock_path, profile_path, trusted, work, intent_path=None, intent_sha=None):
    """Return the transformed Java snapshot and the rule report to the next pass."""
    require(source.absolute() == source.resolve(strict=True), "use a canonical source tree")
    source = source.resolve()
    require((intent_path is None) == (intent_sha is None), "supply intent and SHA-256 together")
    raw = checked_bytes(profile_path, trusted, source, MAX_PROFILE)
    doc = json_object(raw, "Yarn H1 input profile")
    lock = checked_bytes(lock_path, doc.get("sdk_lock_sha256"), source, MAX_PROFILE)
    tree = scan(source)
    facts, layout, units = profile_check(doc, tree, lock)
    clients = unconditional_clients(tree, layout, facts, include_optional=True)
    mappings = mapping_inputs(doc["mappings"], source, work)
    tools, old, new, new_libs, old_libs = profile_inputs(doc["inputs"], source, work)
    verify_roles(SOURCE, old, old_libs)
    verify_roles(TARGET, new, new_libs)
    compiler = YarnCompiler(work, tools)
    source_files = {name: tree[name] for name in units}
    pristine, draft = work / "original", work / "draft"
    write_tree(pristine, source_files)
    paths = work / "files"
    paths.write_text("".join(name + "\n" for name in units), encoding="utf-8")
    active = work / "active"
    active.write_text("".join(owner + "\n" for owner in clients), encoding="utf-8")
    rules = identity()
    basis = digest(render_json({"profile_sha256": trusted, "rules_sha256": rules}))
    accepted = checked_bytes(intent_path, intent_sha, source, 256 * 1024) if intent_path is not None else None
    reviews = approval_map(accepted, basis)
    approval = acceptance_for(reviews, TOOLTIP, work)
    result = compiler.rule("YarnPass", pristine, paths, old, new, compiler.path((old, *old_libs)),
                           compiler.path((new, *new_libs)), draft, active, basis, *approval)
    evidence = json_object(result.encode("utf-8"), "Yarn attributed pass")
    require(set(evidence) == {"sites", "held", "targetErrors", "impacts", "payloadCandidates",
                              "foodCandidates", "debugCandidates", "positioners", "atlasCandidates"}
            and all(isinstance(v, list) for v in evidence.values()), "invalid pass output")
    impacts = evidence["impacts"]
    require(len(impacts) <= 1 and (not approval or len(impacts) == 1 and digest(
        impacts[0].encode("utf-8")) == approval[1]), "ambiguous tooltip scope or stale intent")
    generated = scan(draft)
    require(generated.keys() == source_files.keys(), "unexpected Java output set")
    staged = dict(tree)
    witnessed = {site["path"] for site in evidence["sites"]}
    for name in units:
        before, after = tree[name], generated[name]
        if before.contents != after.contents:
            require(name in witnessed and after.contents, "unwitnessed Java mutation")
            staged[name] = Entry(after.contents, before.mode)
    packet_edits, packet = apply_payloads(
        compiler, staged, layout, facts, evidence, pristine, draft, paths, old, new,
        compiler.path((old, *old_libs)), compiler.path((new, *new_libs)))
    staged.update(packet_edits)
    families = [scoped_family(rule, compiler, basis, staged, layout, facts, evidence, pristine, paths,
                              old, new, compiler.path((old, *old_libs)), compiler.path((new, *new_libs)),
                              active, impacts, reviews) for rule in (FOOD, DEBUG)]
    atlas = apply_atlas(compiler, basis, staged, layout, facts, evidence, pristine, paths, old, new,
                        compiler.path((old, *old_libs)), compiler.path((new, *new_libs)), impacts, reviews,
                        tree, source, doc.get("hud_clients"))
    docs = review_documents(impacts, basis, reviews)
    build = None
    if "build_inputs" in doc:
        changed, build = project_layout(staged, source, lock, doc["build_inputs"], YARN)
        staged.update(changed)
    require(tree_digest(scan(source)) == doc["source_tree_sha256"], "source changed during attribution")
    changes = [{"path": name, "before": digest(tree[name].contents) if name in tree else None,
                "after": digest(staged[name].contents)} for name in sorted(staged) if tree.get(name) != staged[name]]
    diagnostic = {
        "kind": "fabric-yarn-h1-source-pass.v1", "from": "fabric@" + SOURCE, "to": "fabric@" + TARGET,
        "status": "REVIEW_REQUIRED" if any(not row["applied"] for row in docs) else "INTERMEDIATE_ONLY",
        "source_tree_sha256": doc["source_tree_sha256"], "rules_sha256": rules,
        "sdk_lock_sha256": digest(lock), "profile_sha256": trusted, "mapping_checks": mappings,
        "review": docs, "applied_intent_sha256": intent_sha, "source_java_files": len(units),
        "intermediate_tree_sha256": tree_digest(staged), "changes": changes, "bindings": evidence["sites"],
        "play_s2c": packet, "food": families[0], "debug": families[1],
        "positioned_tooltips": evidence["positioners"], "hud_atlas": atlas,
        "held_sites": evidence["held"], "target_javac_errors_without_processors": evidence["targetErrors"],
        "remaining_gates": ["complete API and behavior projection", "full target graph, AP, archive, and runtime"],
        "artifact_build": "NOT_RUN", "effective_target_graph": "NOT_VERIFIED", "handoff": "NOT_ADMITTED",
        "linux_candidate": "NOT_RUN", "linux_headless": "NOT_RUN",
    }
    if build is not None:
        diagnostic["gradle_projection"] = build
    require(len(render_json(diagnostic)) <= 900 * 1024, "Yarn pass report exceeds provider limits")
    return staged, diagnostic


def plan(source, lock_path, profile_path, trusted, intent_path=None, intent_sha=None):
    with TemporaryDirectory(prefix="modporter-fabric-yarn-") as tmp:
        _, summary = stage(source, lock_path, profile_path, trusted, Path(tmp).resolve(), intent_path, intent_sha)
    return summary
