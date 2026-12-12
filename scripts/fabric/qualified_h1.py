"""Explicit, source-only H1 projection for an official-mapped convention graph.

This is not a second-hop admission path.  No project build script, annotation
processor, generated class, or game code is executed. Tools are independently
pinned. A preview never gives the producer permission to change semantics.
"""
from __future__ import annotations

import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

from .artifact import _read_artifact
from .qualified_layout import _apply, _lex, _once, _section, project_qualified_layout
from .route import (HASH, RECEIPT, WRAPPER, Entry, Refused, decode, digest, inspect,
                    json_object, pin_lock, properties, render_json, require, scan, shape, tree_digest)

SOURCE = "1.20.1"
TARGET = "1.21.1"
PROFILE = "fabric-qualified-h1-inputs.v1"
RULES = Path(__file__).resolve().parent / "qualified"
TOOLS = (
    # These JARs, unlike the named API inputs, are executed on the tool class path.
    "03d99a74ad1ee5c71334ef67437f4ef4fe3488caa7c96d8645abc73c8e2017d4",  # ASM 9.9
    "42178f3775c9c63f9e5e1446747d29b4eca4d91bd6e75e5c43cfa372a47d38c6",  # ASM tree 9.9
    "4241c14a7727c34feea6507ec801318a3d4a90f070e4525681079fb94ee4c593",  # Gson 2.10.1
    "77440e270b0bc9a249903c5a076c36a722c4886ca4f42675f2903a1c53ed61a5",  # error_prone_annotations 2.36.0
)
PASSES = ("StateContract", "LegacyIdentityStrategy", "StatePropertyRules", "RecordVariantRule")
TEMPLATE = "ImmutableReferenceView.java.template"
NEW_JAVA = """
// Keep unrelated projects on the author's original Java convention.
java.toolchain.languageVersion.set(JavaLanguageVersion.of(21))
tasks.withType(JavaCompile).configureEach {
    options.release.set(21)
}
"""
GRADLE_PIN = "72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f"
ALLOWED_PACKAGE = re.compile(r"[A-Za-z_][A-Za-z_0-9]*(?:\.[A-Za-z_][A-Za-z_0-9]*)+")
SOURCE_PATH = re.compile(r"[A-Za-z0-9_$-]+(?:/[A-Za-z0-9_$-]+)*/[A-Za-z_$][A-Za-z0-9_$]*\.java")
MAX_PROFILE = 256 * 1024


def checked_bytes(path, pin, root, limit):
    require(isinstance(pin, str) and HASH.fullmatch(pin), "supply an independent lowercase SHA-256")
    p = Path(path).absolute()
    require(p.resolve(strict=True) == p and not p.is_relative_to(root),
            "use a canonical, independently held input outside the source")
    raw = _read_artifact(p, limit)
    require(digest(raw) == pin, f"input SHA-256 mismatch: {p.name}")
    return raw


def profile_inputs(doc, root, directory):
    """Snapshot authenticated class paths. Never let a JAR add another class path."""
    require(isinstance(doc, dict) and set(doc) == {
        "old_api", "new_api", "tools", "libraries", "access_libraries"}, "missing or unknown classpath role")
    budget = 384 * 1024**2
    snapshots, names = {}, {}

    def one(item, role):
        nonlocal budget
        require(isinstance(item, dict) and set(item) == {"path", "sha256"} and
                isinstance(item["path"], str) and Path(item["path"]).is_absolute() and
                item["path"].endswith(".jar") and isinstance(item["sha256"], str)
                and HASH.fullmatch(item["sha256"]), f"invalid {role} classpath input")
        key = item["sha256"]
        read_path = item["path"]
        if key in snapshots:
            require(read_path == names[key], "duplicate digest with ambiguous classpath owner")
            return snapshots[key]
        raw = checked_bytes(read_path, key, root, min(96 * 1024**2, budget))
        budget -= len(raw)
        path = directory / (key + ".jar")
        path.write_bytes(raw)
        with zipfile.ZipFile(path) as jar:
            infos = jar.infolist()
            require(0 < len(infos) < 80_000 and sum(x.file_size for x in infos) < 512 * 1024**2
                    and len({x.filename for x in infos}) == len(infos), "oversized or duplicate classpath entries")
            for entry in infos:
                require(entry.file_size < 32 * 1024**2 and not entry.flag_bits & 1, "unsupported jar entry")
                if entry.filename.upper() == "META-INF/MANIFEST.MF":
                    require(entry.file_size < 512 * 1024 and
                            not re.search(rb"(?im)^class-path:", jar.read(entry).replace(b"\r", b"\n")),
                            "manifest extends pinned classpath")
                if role not in ("old_api", "new_api"):
                    require(not (entry.filename.endswith(".class") and
                                 re.search(r"(?:^|/)net/minecraft/", entry.filename)),
                            "non-API JAR contains named game classes")
            if role in ("old_api", "new_api"):
                version, java = (SOURCE, 17) if role == "old_api" else (TARGET, 21)
                require("version.json" in jar.namelist() and jar.getinfo("version.json").file_size < 64 * 1024,
                        "missing game API version metadata")
                info = json_object(jar.read("version.json"), "game version")
                require(info.get("id") == version and info.get("java_version") == java,
                        f"{role} is not the required {version} named game")
        snapshots[key], names[key] = path, read_path
        return path

    def many(role):
        rows = doc[role]
        require(isinstance(rows, list) and 1 <= len(rows) <= 96, f"invalid {role} list")
        paths = tuple(one(row, role) for row in rows)
        require(len(set(paths)) == len(paths), f"duplicate library in {role}")
        return paths

    tools = many("tools")
    require(tuple(p.stem for p in tools) == TOOLS, "reviewed ASM and Gson toolchain required")
    old, new = one(doc["old_api"], "old_api"), one(doc["new_api"], "new_api")
    libraries, access = many("libraries"), many("access_libraries")
    require(old != new and not {old, new}.intersection(tools + libraries + access), "overlapping API roles")
    require(any(p.stem == "ea300b841949a290641db8c137e3da205462a089a7472d8f1657179fd23bcf4a"
                for p in libraries), "required Fabric Loader API is absent")
    return tools, old, new, libraries, access


def _statement(rows, pattern, label, path=()):
    return _once(rows, lambda r: r.path == path and r.atoms == tuple(shape(pattern)),
                 "unreviewed-build", label)


def _plugin(rows, pattern, label):
    plugins, body = _section(rows, "plugins {", "unreviewed-build", label)
    require(len(body) == 2, f"unexpected additional plugin in {label}")
    return _statement(body, pattern, label, (plugins.offset,))


def _build(tree, lock, module, bridge):
    projected, layout = project_qualified_layout(tree, TARGET, lock)
    child = module["build_script"]
    common = bridge["shared_project"][1:] + "/build.gradle"
    convention = bridge["convention_script"]
    old_child, old_common = decode(tree, child), decode(tree, common)
    child_rows = _lex(old_child, child)
    rows = _lex(old_common, common, inspect_bindings=False)
    require(not any(t in old_child + old_common for t in
                    ("useLegacyMixinAp", "options.release", "toolchain.languageVersion",
                     "setSourceCompatibility", "setTargetCompatibility", "defaultRefmapName")),
            "ambiguous Java version or mixin configuration")
    child_plugin = _plugin(child_rows, "id 'fabric-loom' version '1.0-SNAPSHOT'", child)
    common_plugin = _plugin(rows, "id 'org.spongepowered.gradle.vanilla' version '0.2.1-SNAPSHOT'", common)
    loom, _ = _section(child_rows, "loom {", "unreviewed-build", child)
    runs, _ = _section(child_rows, "runs {", "unreviewed-build", child, (loom.offset,))
    deps, _ = _section(child_rows, "dependencies {", "unreviewed-build", child)
    _statement(child_rows, "minecraft group: 'com.mojang', name: 'minecraft', version: minecraft_version",
               "game declaration", (deps.offset,))
    _statement(child_rows, "modImplementation group: 'net.fabricmc', name: 'fabric-loader', version: fabric_loader_version",
               "loader declaration", (deps.offset,))
    mappings, body = _section(child_rows, "mappings loom.layered() {", "unreviewed-build", child, (deps.offset,))
    require(len(body) == 1 and body[0].atoms == tuple(shape("officialMojangMappings()")),
            "expected only official named mappings")
    game, body = _section(rows, "minecraft {", "unreviewed-build", common)
    require(len(body) == 1 and body[0].atoms == tuple(shape("version(minecraft_version)")),
            "unreviewed shared game version")
    # The archive replacement is after both edits below. Recheck exact span
    # text before using those original offsets on the projected child.
    child_text = decode(projected, child)
    for row in (child_plugin, runs):
        require(child_text[:row.spans[-1][1]] == old_child[:row.spans[-1][1]],
                "legacy archive replacement precedes selected block")

    def replace(text, row, replacement):
        return row.spans[0][0], row.spans[-1][1], replacement

    def nl(text):
        require("\r" not in text.replace("\r\n", "") and
                ("\r\n" not in text or "\n" not in text.replace("\r\n", "")), "mixed line endings")
        return "\r\n" if "\r\n" in text else "\n"

    def tail(text):
        return NEW_JAVA.replace("\n", nl(text)).encode()

    ap = nl(old_child).join(("mixin {", "        useLegacyMixinAp.set(true)", "    }", "    runs {"))
    child_bytes = _apply(child_text, [
        replace(child_text, child_plugin, "id 'net.fabricmc.fabric-loom-remap' version '1.14.4'"),
        replace(child_text, runs, ap),
    ]) + tail(old_child)
    common_bytes = _apply(old_common, [
        replace(old_common, common_plugin, "id 'org.spongepowered.gradle.vanilla' version '0.2.2'")
    ]) + tail(old_common)
    # The optional author sign task is not selected by remapJar. Keep it and
    # update the removed getter at the same execution point, never read keys.
    writer = decode(projected, convention)
    if "archivePath" in writer:
        matches = list(re.finditer(r"(?m)^[ \t]*path = remapJar\.(archivePath)[ \t]*\r?$", writer))
        require(len(matches) == writer.count("archivePath") == 1, "unreviewed archive provider access")
        edit = matches[0]
        writer = writer[:edit.start(1)] + "archiveFile.get().asFile" + writer[edit.end(1):]
    projected.update({
        child: Entry(child_bytes, tree[child].mode), common: Entry(common_bytes, tree[common].mode),
        convention: Entry(writer.encode(), tree[convention].mode),
    })
    return projected, layout


def _descriptor(tree, facts, bridge, config):
    path = facts["metadata"]
    original = decode(tree, path)
    doc = json_object(tree[path].contents, path)
    props = properties(tree)
    require(facts["minecraft"] == SOURCE and facts["dependencies"] == ["fabricloader", "minecraft"]
            and not facts["has_access_widener"] and not facts["entrypoint_kinds"] and not doc.get("jars")
            and doc.get("version") == "$"+"{version}" and props.get("mod_id") == facts["mod"],
            "unreviewed qualified metadata or integration")
    depends = doc["depends"]
    require(depends.get("minecraft") in (SOURCE, ">=1.20 <1.21") and
            depends.get("fabricloader") == ">=" + props.get("fabric_loader_version", "")
            and props.get("fabric_loader_version") == "0.14.21", "unreviewed platform selectors")
    # Do not reformat third-party metadata; in particular breaks, custom and
    # authored Loader predicates must remain verbatim.
    current = json_quote(depends["minecraft"])
    old = re.compile(r'("minecraft"\s*:\s*)' + re.escape(current))
    rendered, count = old.subn(lambda m: m[1] + json_quote(TARGET), original)
    require(count == 1, "expected one exact game dependency selector")
    doc["depends"]["minecraft"] = TARGET
    require(json_object(rendered.encode(), path) == doc, "unexpected metadata mutation")
    declared = facts["mixin_declarations"]
    owners = bridge["resource_declaration_sources"]
    require(isinstance(declared, list) and declared and all(isinstance(n, str) for n in declared)
            and len(declared) == len(set(declared)) and all(n in owners for n in declared)
            and config in {owners[n] for n in declared}, "mixin config is not a direct active resource")
    packs, members = set(), {}
    for name in declared:
        data = json_object(tree[owners[name]].contents, owners[name])
        package = data.get("package")
        require(isinstance(package, str) and ALLOWED_PACKAGE.fullmatch(package) and package not in packs
                and data.get("required") is True and data.get("injectors") == {"defaultRequire": 1},
                f"ambiguous or optional mixin package: {name}")
        packs.add(package)
        for section in ("client", "mixins", "server"):
            entries = data.get(section, [])
            require(isinstance(entries, list), f"invalid mixin entries: {name}")
            for entry in entries:
                require(isinstance(entry, str) and re.fullmatch(r"[A-Za-z_$][A-Za-z_$0-9]*", entry),
                        "expected simple source-backed mixin class")
                owner = (package+"."+entry).replace(".", "/")
                require(owner not in members, "duplicate active mixin class")
                members[owner] = (section, owners[name], "plugin" in data)
    return {path: Entry(rendered.encode(), tree[path].mode)}, packs, members


def json_quote(value):
    return json.dumps(value)


def _sdk(tree, lock):
    require(lock["loader"] == "0.18.4" and lock["gradle_sha256"] == GRADLE_PIN
            and lock["loom"] == "1.14.4" and lock["gradle"] == "9.2.1",
            "qualified projection needs the reviewed H1 SDK")
    jar = "gradle/wrapper/gradle-wrapper.jar"
    require(jar in tree and digest(tree[jar].contents) == lock["wrapper_jar_sha256"],
            "reviewed wrapper does not match input")
    text = decode(tree, WRAPPER)
    rows = text.splitlines()
    require(len(rows) == 5 and {r for r in rows if not r.startswith("distributionUrl=")} == {
        "distributionBase=GRADLE_USER_HOME", "distributionPath=wrapper/dists",
        "zipStoreBase=GRADLE_USER_HOME", "zipStorePath=wrapper/dists"},
        "unreviewed wrapper properties")
    url = "distributionUrl=https\\://services.gradle.org/distributions/gradle-"
    anchor = url + "7.5.1-bin.zip"
    require(anchor in rows, "unreviewed wrapper distribution")
    nl = "\r\n" if "\r\n" in text else "\n"
    target = text.replace(anchor, url + lock["gradle"] + "-bin.zip" + nl + "distributionSha256Sum="+GRADLE_PIN)
    props = "gradle.properties"
    data = decode(tree, props)
    for key, expected, new in (("minecraft_version", SOURCE, TARGET), ("fabric_loader_version","0.14.21",lock["loader"])):
        pat = re.compile(r"(?m)^"+key+"="+re.escape(expected)+r"(?=\r?$)")
        data, n = pat.subn(key+"="+new, data)
        require(n == 1, f"unreviewed property {key}")
    return {WRAPPER: Entry(target.encode(), tree[WRAPPER].mode), props: Entry(data.encode(), tree[props].mode)}

def _source_groups(tree, roots, role):
    files = [name for name in sorted(tree) if name.endswith(".java") and
             any(name.startswith(r + "/") for r in roots)]
    require(1 <= len(files) <= 2048 and all(SOURCE_PATH.fullmatch(p) and
            len(tree[p].contents) < 2_000_000 and len(p) <= 384 for p in files),
            f"unreviewed {role} Java roots")
    require(len({name.casefold() for name in files}) == len(files), f"duplicate {role} Java owner")
    return files


def _auxiliary(tree, module, bridge, layout):
    """Derive the two ordered auxiliary Java source sets, never flatten them."""
    common = bridge["shared_project"][1:]
    path = common + "/build.gradle"
    rows = _lex(decode(tree, path), path, inspect_bindings=False)
    sets, _ = _section(rows, "sourceSets {", "unreviewed-source-sets", path)
    impl = layout["source_set"]
    graph, _ = _section(rows, impl+" {", "unreviewed-source-sets", path, (sets.offset,))
    _, body = _section(rows, "java {", "unreviewed-source-sets", path, (sets.offset, graph.offset))
    require(len(body) == 1 and len(body[0].atoms) >= 4, "ambiguous auxiliary Java classpath")
    access = body[0].atoms[3]
    require(re.fullmatch("[a-zA-Z][a-zA-Z_0-9]*", access) and access not in {impl, "main", "test"}
            and body[0].atoms == tuple(shape(f"compileClasspath += {access}.output + main.compileClasspath + main.output")),
            "unreviewed auxiliary producer order")
    _, body = _section(rows, access + " {", "unreviewed-source-sets", path, (sets.offset,))
    require(len(body) == 1 and body[0].atoms == ("java",), "unreviewed access output")
    dep, _ = _section(rows, "dependencies {", "unreviewed-source-sets", path)
    _statement(rows, access+"CompileOnly group: 'com.google.guava', name: 'guava', version: '31.0.1-jre'",
               "unreviewed access API", (dep.offset,))
    owned = {bridge["shared_project"][1:], module["fabric_project"][1:]}
    expected = {common: {"main", "test", impl, access}, module["fabric_project"][1:]: {"main"}}
    for name in tree:
        components = name.split("/")
        if len(components) >= 3 and components[0] in owned and components[1] == "src":
            require(components[2] in expected[components[0]], f"unreviewed active source set: {name}")
            if components[2] != "test":
                require(len(components) >= 5 and (components[3] == "resources" and components[2] == "main"
                        or components[3] == "java" and name.endswith(".java")),
                        f"unreviewed source input: {name}")
    return {role: _source_groups(tree, (f"{common}/src/{value}/java",), role)
            for role, value in (("access", access), ("implementation", impl))}


def _code_identity():
    folder = RULES.parent
    names = [folder / "route.py", folder / "artifact.py", folder / "qualified_h1.py",
             folder / "qualified_layout.py", folder.parent / "fabric_h1_projection.py",
             folder.parent / "fabric_port.py", RULES / TEMPLATE,
             *(RULES / (p + ".java") for p in PASSES)]
    return digest(render_json({path.relative_to(folder.parent).as_posix(): digest(path.read_bytes())
                               for path in names}))


class Compiler:
    def __init__(self, work, tools):
        home = os.environ.get("JAVA_HOME")
        require(home and Path(home).is_absolute(), "set JAVA_HOME to a trusted JDK 21")
        self.bin = Path(home).resolve(strict=True) / "bin"
        self.work = work
        self.cp = self.path([work/"tools", *tools])
        self.empty = work / "empty"
        self.empty.mkdir()
        require(self.run("javac", "-version").startswith("javac 21."), "trusted JDK 21 required")
        self.run("javac", "-proc:none", "-implicit:none", "-encoding", "UTF-8", "-sourcepath", self.empty,
                 "-processorpath", self.empty, "-Xlint:all", "-Werror", "-cp", self.path(tools),
                 "-d", work/"tools", *(RULES/(rule+".java") for rule in PASSES))

    @staticmethod
    def path(paths):
        require(all(os.pathsep not in str(p) and not any(x in str(p) for x in "\r\n*")
                    for p in paths), "unsafe classpath separator")
        return os.pathsep.join(map(str, paths))

    def run(self, tool, *args):
        # No inherited JVM, compiler or plugin options. Run tools only, with
        # the immutable application snapshot outside the executable classpath.
        environment = {"PATH": str(self.bin), "LANG": "C.UTF-8", "LC_ALL": "C.UTF-8"}
        if "SystemRoot" in os.environ:
            environment["SystemRoot"] = os.environ["SystemRoot"]
        exe = self.bin / (tool + (".exe" if os.name == "nt" else ""))
        run = subprocess.run([str(exe), *map(str, args)], stdin=subprocess.DEVNULL, env=environment,
                             cwd=self.work, capture_output=True, timeout=60)
        require(run.returncode == 0, f"{tool} refused: " + run.stderr[:2048].decode(errors="replace"))
        return run.stdout.decode("utf-8")

    def rule(self, name, *args):
        return self.run("java", "-XX:ActiveProcessorCount=2", "-Xmx768m", "-Dfile.encoding=UTF-8",
                        "-cp", self.cp, name, *args)

    def compile(self, role, tree, files, path):
        output = self.work / (role + "-classes")
        output.mkdir()
        # Only relative bounded Java names come from the source tree. No
        # argument file, compiler flags, generated project code or active AP.
        names = [tree/name for name in files]
        require(sum(len(str(p)) + 1 for p in names) < (24000 if os.name == "nt" else 120000),
                "input exceeds reviewed javac argument limit")
        self.run("javac", "-J-Xmx768m", "-J-XX:ActiveProcessorCount=2", "-encoding", "UTF-8",
                 "-proc:none", "-implicit:none", "--release", "21", "-processorpath", self.empty,
                 "-sourcepath", self.empty, "-classpath", self.path(path), "-d", output, *names)
        classes = sorted(str(p.relative_to(output).as_posix()) for p in output.rglob("*.class"))
        require(classes, f"no target classes for {role}")
        return output, classes


def _checked_overlay(inputs, directories, roots, packages):
    pending = {}
    for folder in directories:
        candidate = scan(folder)
        require(candidate, "source pass returned no changes")
        for path, row in candidate.items():
            require(path not in pending and SOURCE_PATH.fullmatch(path)
                    and any(path.startswith(p+"/") for p in roots), "overlapping or unowned source edit")
            if path in inputs:
                require(inputs[path].contents != row.contents, "empty source edit")
            else:
                java = path.split("/src/main/java/", 1)[1]
                require(java.endswith("/modporter/compat/ImmutableReferenceView.java")
                        and not any(java.startswith(x.replace(".", "/") + "/") for x in packages),
                        "unreviewed helper placement or mixin package overlap")
                require(not any(p.casefold().endswith("/" + java.casefold()) for p in inputs),
                        "source-owned helper class collision")
            pending[path] = Entry(row.contents, inputs[path].mode if path in inputs else 0o644)
    return pending


def _project_files(tree, sdk, config):
    facts = inspect(tree)
    module = facts.get("gradle_project_ownership") or {}
    bridge = module.get("convention_graph")
    require(bridge and not bridge["problems"] and not facts["entrypoint_kinds"],
            "unique convention-owned H1 graph required")
    require(RECEIPT not in tree and not any("modporter-qualified" in p.casefold() for p in tree),
            "unexpected prior projection or handoff receipt")
    built, layout = _build(tree, sdk, module, bridge)
    resources, packs, members = _descriptor(tree, facts, bridge, config)
    auxiliary = _auxiliary(tree, module, bridge, layout)
    originals = _source_groups(tree, bridge["java_source_candidates"], "original main")
    active = [p.split("/src/main/java/")[1][:-5] for p in originals]
    require(len(set(active)) == len(active) and set(members).issubset(active), "duplicate or absent direct mixin source")
    return _sdk(tree, sdk) | built | resources, layout, bridge, auxiliary, originals, packs, members


def _check_shadow(sites, members):
    rows = [line[7:] for line in sites.splitlines() if line.startswith("SHADOW ")]
    require(len(rows) == 1 and rows[0] in members and members[rows[0]][0] == "mixins",
            "property shadow must belong to one active common mixin")


def _review(impact):
    # Rendered JSON is sorted, so parsing and reserializing an embedded
    # object would lose byte identity. Keep the exact LF-terminated UTF-8.
    raw = impact.encode("utf-8")
    json_object(raw, "impact")
    return {"status": "REVIEW_REQUIRED", "review_document_utf8": impact, "review_sha256": digest(raw)}


def project(source, lock_path, profile_path, trusted, intent_path=None, intent_sha=None):
    from fabric_port import write_tree
    source = source.absolute()
    require(source.resolve(strict=True) == source, "source must be a canonical rooted directory")
    require((intent_path is None) == (intent_sha is None), "supply the reviewed intent and digest together")
    profile_raw = checked_bytes(profile_path, trusted, source, MAX_PROFILE)
    profile = json_object(profile_raw, "qualified input profile")
    require(set(profile) == {"schema", "kind", "source_tree_sha256", "sdk_lock_sha256", "inputs", "model_config"}
            and type(profile["schema"]) is int and profile["schema"] == 1 and profile["kind"] == PROFILE
            and isinstance(profile["model_config"], str), "invalid qualified H1 profile")
    lock_raw = checked_bytes(lock_path, profile["sdk_lock_sha256"], source, MAX_PROFILE)
    sdk = pin_lock(lock_raw)[0][TARGET]
    tree = scan(source)
    require(tree_digest(tree) == profile["source_tree_sha256"], "not the independently reviewed source tree")
    cfg = profile["model_config"]
    builds, layout, graph, auxiliary, originals, packages, members = _project_files(tree, sdk, cfg)
    intent = None if intent_path is None else checked_bytes(intent_path, intent_sha, source, MAX_PROFILE)
    with tempfile.TemporaryDirectory(prefix="modporter-fabric-h1-") as tmp:
        work = Path(tmp).resolve()
        require(not work.is_relative_to(source), "temporary directory must be outside project")
        tools, old, new, libs, access = profile_inputs(profile["inputs"], source, work)
        compiler = Compiler(work, tools)
        pristine = work / "input"
        write_tree(pristine, tree)
        listing = work / "main.list"
        listing.write_text("".join(str(pristine / p)+"\n" for p in originals), encoding="utf-8")
        common = (pristine, listing, compiler.path((old, *libs)))
        # A class present in main is not necessarily a live mixin. The app
        # cannot supply this list: derive it from the exact active resource
        # owners before any source edit, excluding conditional registrations.
        clients = work / "unconditional-client.list"
        clients.write_text("".join(m+"\n" for m, (section, _, plugin) in sorted(members.items())
                                   if section == "client" and not plugin), encoding="utf-8")
        arguments = (*common, old, new, work/"original-classes", pristine/cfg, clients)
        result = {
            "kind": "fabric-qualified-h1-projection.v1", "from": "fabric@"+SOURCE, "to": "fabric@"+TARGET,
            "source_tree_sha256": tree_digest(tree), "sdk_lock_sha256": digest(lock_raw),
            "profile_sha256": digest(profile_raw), "rules_sha256": _code_identity(),
            "scheduled_tasks": [layout[k] for k in (
                "explicit_compile_task", "development_archive_task", "primary_archive_task")],
            "artifact_build": "NOT_RUN", "effective_target_graph": "NOT_VERIFIED",
            "handoff": "NOT_ADMITTED", "linux_candidate": "NOT_RUN", "linux_headless": "NOT_RUN",
        }
        if intent is None:
            impact = compiler.rule("RecordVariantRule", *arguments)
            return None, result | _review(impact)
        accepted = work / "review.json"
        accepted.write_bytes(intent)
        record, identity, state = (work / role for role in ("record", "identity", "state"))
        applied = compiler.rule("RecordVariantRule", *arguments, accepted, intent_sha, record)
        require(applied.startswith("APPLIED fabric.normalized-record-pool.v1 " + intent_sha + " "),
                "record application not bound to reviewed impact")
        compiler.rule("LegacyIdentityStrategy", *common, identity)
        state_sites = compiler.rule("StatePropertyRules", *common, state, RULES/TEMPLATE)
        _check_shadow(state_sites, members)
        edits = _checked_overlay(tree, [identity, state, record], graph["java_source_candidates"], packages)
        target = tree | builds | edits
        root = work / "projected"
        write_tree(root, target)
        files = _source_groups(target, graph["java_source_candidates"], "projected main")
        compiled, main = compiler.compile("main", root, files, (new, *libs))
        require(all(m+".class" in main for m in members), "missing projected mixin classes")
        first, support = compiler.compile("access", root, auxiliary["access"], access)
        _, impl = compiler.compile("implementation", root, auxiliary["implementation"], (first, compiled, new, *libs))
        require(not set(impl).intersection(main), "class output collision")
        require(scan(pristine) == tree and scan(root) == target, "source changed while projecting")
        result.update({
            "status": "SOURCE_PROJECTION_ONLY", "review_sha256": digest(intent),
            "javac_21_without_processors": {"main": len(main), "access": len(support), "implementation": len(impl)},
            "javac_output_names_sha256": digest(render_json([main, support, impl])),
            "projected_tree_sha256": tree_digest(target),
            "changes": [{"path": name, "before": digest(tree[name].contents) if name in tree else None,
                         "after": digest(target[name].contents)} for name in sorted(edits | builds)],
            "caveats": ["target build and same-JAR runtime evidence remain external",
                        "unchanged runtime Loader predicate is not a tested support range",
                        "shared sources and wrapper are projected for the selected Fabric branch only",
                        "non-selected projects retained; not build targets; no cross-loader compatibility claim"],
        })
        return target, result
