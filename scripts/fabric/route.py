"""Conservative Fabric source porting, separate from runtime acceptance."""

from __future__ import annotations

from dataclasses import dataclass
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import stat
import struct
import zlib

JAVA = {"1.20.1": 17, "1.21.1": 21, "26.1.2": 25}
HOPS = {"1.20.1": "1.21.1", "1.21.1": "26.1.2"}
MOD_ID = re.compile(r"[a-z][a-z0-9_-]{1,63}")
PIN = re.compile(r"[0-9]+(?:\.[0-9]+){1,3}")
HASH = re.compile(r"[0-9a-f]{64}")
BASIC_PROPERTY = re.compile(r"([A-Za-z_][A-Za-z0-9_.-]*)[ \t]*=[ \t]*([^\s]+)[ \t]*")
# No mutable Gradle output or trusted provenance sidecar is eligible for transformation.
RECEIPT = ".modporter-fabric-receipt.json"
MOD_FILE = "src/main/resources/fabric.mod.json"
PACK_METADATA = "pack.mcmeta"
CLIENT_PACK_VERSION = {"1.20.1": 15, "1.21.1": 34, "26.1.2": (84, 0)}
MAX_PACK_METADATA = 64 * 1024
SKIP = {".git", ".gradle", "build", "run", "runs", "out", ".idea"}
BUILD = "build.gradle"
SETTINGS = "settings.gradle"
PROPERTIES = "gradle.properties"
WRAPPER = "gradle/wrapper/gradle-wrapper.properties"
REMAP = "net.fabricmc.fabric-loom-remap"
NATIVE = "net.fabricmc.fabric-loom"
# Public Fabric Loader API only; no mod-named conditions or candidate pins.
ENTRYPOINT_API = {
    "main": ("ModInitializer", "onInitialize"),
    "server": ("DedicatedServerModInitializer", "onInitializeServer"),
    "client": ("ClientModInitializer", "onInitializeClient"),
}


class Refused(ValueError):
    """Source does not fit the supported rule or breaks the chain."""


@dataclass(frozen=True)
class Entry:
    contents: bytes
    mode: int


def require(assertion, message):
    if not assertion:
        raise Refused(message)


def digest(data: bytes) -> str:
    return sha256(data).hexdigest()


def tree_digest(tree: dict[str, Entry]) -> str:
    # Explicit name/content lengths and file mode make concatenation unambiguous.
    state = sha256()
    for name, value in sorted(tree.items()):
        if name == RECEIPT:
            continue
        key = name.encode()
        state.update(len(key).to_bytes(8, "big"))
        state.update(key)
        state.update(value.mode.to_bytes(4, "big"))
        state.update(len(value.contents).to_bytes(8, "big"))
        state.update(value.contents)
    return state.hexdigest()


def scan(root: Path) -> dict[str, Entry]:
    require(root.is_dir() and not root.is_symlink(), "source must be a real directory")
    found = {}
    count = total = 0
    def unreadable(error):
        # os.walk otherwise drops an unreadable subtree without notifying
        # the producer, potentially omitting source-owned package assets.
        pathname = error.filename or root
        raise Refused(f"cannot enumerate source directory {pathname}: {error.strerror}") from error

    for current_name, dirs, files in os.walk(root, followlinks=False, onerror=unreadable):
        current = Path(current_name)
        relative = current.relative_to(root)
        if not relative.parts:
            dirs[:] = sorted(d for d in dirs if d not in SKIP)
            files = sorted(f for f in files if f != ".git")
        for name in dirs:
            path = current / name
            require(not path.is_symlink(), f"source contains linked directory: {relative / name}")
        for name in sorted(files):
            path = current / name
            rel = (relative / name).as_posix()
            require("\\" not in rel and "\r" not in rel and "\n" not in rel, f"nonportable source path: {rel!r}")
            mode = path.lstat().st_mode
            require(stat.S_ISREG(mode), f"source contains nonregular file: {rel}")
            count += 1
            total += path.stat().st_size
            require(count <= 100_000 and total <= 512 * 1024**2, "source exceeds snapshot limits")
            found[rel] = Entry(path.read_bytes(), 0o755 if mode & stat.S_IXUSR else 0o644)
    return found


def json_object(data: bytes, label: str) -> dict:
    def check_object(pairs):
        result = {}
        for key, value in pairs:
            require(key not in result, f"{label}: duplicate JSON key {key!r}")
            result[key] = value
        return result

    def reject_constant(value):
        raise Refused(f"{label}: invalid JSON number {value}")

    try:
        result = json.loads(data.decode("utf-8"), object_pairs_hook=check_object, parse_constant=reject_constant)
    except (UnicodeError, json.JSONDecodeError) as err:
        raise Refused(f"{label}: invalid JSON: {err}") from err
    require(isinstance(result, dict), f"{label}: expected a JSON object")
    try:
        json.dumps(result, ensure_ascii=False).encode("utf-8")
    except UnicodeError as err:
        raise Refused(f"{label}: invalid Unicode scalar value") from err
    return result


def render_json(doc) -> bytes:
    return (json.dumps(doc, ensure_ascii=False, indent=2, sort_keys=True) + "\n").encode()


def decode(tree, name):
    require(name in tree, f"missing {name}")
    try:
        return tree[name].contents.decode("utf-8")
    except UnicodeError as err:
        raise Refused(f"{name}: expected UTF-8") from err


def properties(tree):
    result = {}
    for line in decode(tree, PROPERTIES).splitlines():
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        match = BASIC_PROPERTY.fullmatch(line.strip())
        # Inspecting a real mod may expose dynamic grammar; record unknown separately during plan.
        if match is None:
            raise Refused(f"{PROPERTIES}: unsupported property syntax {line!r}")
        key, value = match.groups()
        require(key not in result, f"{PROPERTIES}: duplicate property {key}")
        result[key] = value
    return result


def loader_release_parts(literal):
    """Fabric's common numeric release subset: missing components mean zero."""
    if not isinstance(literal, str) or len(literal) > 43 or not PIN.fullmatch(literal):
        return None
    pieces = literal.split(".")
    if any(len(piece) > 10 for piece in pieces):
        return None
    parts = tuple(int(piece) for piece in pieces)
    if any(part > 2_147_483_647 for part in parts):
        return None
    return parts + (0,) * (4 - len(parts))


def game_exact_prefix(predicate, game):
    # Fabric treats a bare version and =version as the same exact predicate.
    # Admit only the selected coordinate, not author ranges, other releases,
    # or normalized aliases (including trailing zeros).
    if predicate == game:
        return ""
    if predicate == "=" + game:
        return "="
    return None


def loader_manifest_report(props, depends):
    build = props.get("loader_version")
    predicate = depends.get("fabricloader")
    lower = predicate[2:] if isinstance(predicate, str) and predicate.startswith(">=") else None
    build_parts, lower_parts = loader_release_parts(build), loader_release_parts(lower)
    if build_parts is None or lower_parts is None:
        assessment = "UNREVIEWED"
    elif build_parts < lower_parts:
        assessment = "SOURCE_PIN_BELOW_AUTHORED_MINIMUM"
    elif build != lower:
        assessment = "SEPARATE_AUTHORED_MINIMUM_REQUIRES_TARGET_REVIEW"
    else:
        assessment = "MATCHING_REVIEWED_SOURCE_SHAPE"
    return {"build_pin": build, "authored_predicate": predicate, "source_assessment": assessment}


MULTIPROJECT_BLOCKER = (
    "multi-project Gradle source and primary archive ownership require an explicit migration profile"
)
_MODULE_NAME = re.compile(r"[A-Za-z][A-Za-z0-9_-]{0,63}")
_GROOVY_LITERAL = r"""(?:"[^"$\\\r\n]*"|'[^'$\\\r\n]*')"""
_ROOT_NAME = r"""(?:"(?:[A-Za-z0-9_. -]|\$\{[A-Za-z_][A-Za-z0-9_]*\})+"|'[A-Za-z0-9_. -]+')"""
# Match tokens, not stripped source: punctuation or text inside quoted strings
# cannot become Gradle statements by concatenation.
_INCLUDE_ARGUMENT = re.compile(r"""(['"])(:?[A-Za-z][A-Za-z0-9_-]{0,63})\1""")


def _declared_projects(tree):
    settings = decode(tree, SETTINGS)
    require(len(settings) <= 32 * 1024 and
            not any(path != SETTINGS and path.casefold() in {SETTINGS, SETTINGS + ".kts"} for path in tree),
            "unsupported or ambiguous multi-project Gradle settings")
    # Whitespace outside strings can be removed only after tokenization.
    # Keep inter-token spaces for the complete bounded statement grammar.
    lines = [atoms for line in settings.splitlines() if (atoms := shape(line))]
    require(lines and lines[-1][:2] == ["include", "("],
            "unsupported multi-project Gradle settings; expected one final literal include statement")
    atoms = [atom for line in lines for atom in line]
    include_start = len(atoms) - len(lines[-1])
    cursor = 0

    def consume(*expected):
        nonlocal cursor
        if atoms[cursor:cursor + len(expected)] != list(expected):
            return False
        cursor += len(expected)
        return True

    def need(*expected):
        require(consume(*expected), "unsupported multi-project Gradle settings; expected literal direct includes")

    def literal(pattern):
        nonlocal cursor
        require(cursor < len(atoms) and re.fullmatch(pattern, atoms[cursor]),
                "unsupported literal in multi-project Gradle settings")
        value = atoms[cursor]
        cursor += 1
        return value

    if consume("pluginManagement"):
        need("{", "repositories", "{")
        while not consume("}"):
            if consume("mavenCentral") or consume("gradlePluginPortal"):
                need("(", ")")
            else:
                need("maven", "{")
                if consume("name", "="):
                    literal(_GROOVY_LITERAL)
                need("url", "=")
                literal(r"""(?:"https://[^"$\\\s]+"|'https://[^'$\\\s]+')""")
                need("}")
        need("}")
    if consume("rootProject", ".", "name", "="):
        # Read neither project identity nor interpolation values from Gradle.
        literal(_ROOT_NAME)
    require(cursor == include_start, "unsupported multi-project Gradle settings before literal includes")
    projects = []
    names = set()
    need("include", "(")
    while True:
        name = _INCLUDE_ARGUMENT.fullmatch(literal(_INCLUDE_ARGUMENT))[2].removeprefix(":")
        require(name.casefold() not in names and not WIN_DEVICE.fullmatch(name)
                and name.casefold() not in SKIP | {"buildsrc"},
                "duplicate or nonportable Gradle project name")
        projects.append(name)
        names.add(name.casefold())
        require(len(projects) <= 32, "too many declared Gradle projects")
        if not consume(","):
            break
    need(")")
    require(cursor == len(atoms), "unsupported multi-project Gradle settings after literal includes")
    # Parent paths (not individual project scripts) establish these default directories.
    directories = {path.partition("/")[0] for path in tree if "/" in path}
    require(directories.intersection(projects) == set(projects) and
            sum(name.casefold() in names for name in directories) == len(projects) and
            not any(name in tree for name in projects),
            "missing or ambiguous default Gradle project directory")
    return projects


def _declared_module(tree, descriptor):
    name, _, expected = descriptor.partition("/")
    require(expected == MOD_FILE and _MODULE_NAME.fullmatch(name),
            "missing build.gradle; unsupported Fabric descriptor project path")
    require(not any(path.casefold() in {BUILD, BUILD + ".kts"} for path in tree),
            "ambiguous or unsupported root Gradle build alongside Fabric child")
    projects = _declared_projects(tree)
    require(name in projects, "Fabric descriptor is outside a declared Gradle project")
    child_build = f"{name}/{BUILD}"
    require(not any(path != child_build and path.casefold() in {child_build.casefold(), child_build.casefold() + ".kts"}
                    for path in tree), "ambiguous Fabric child build scripts")
    build = decode(tree, child_build)
    require(len(build) <= 256 * 1024, f"{child_build}: script exceeds static discovery limit")
    # Match only an opening, literal plugin declaration block. Require a line
    # break (or explicit semicolon) between declarations so invalid Groovy
    # cannot masquerade as two sibling statements.
    statements = []
    lines = build.splitlines()
    if lines and shape(lines[0]) == ["plugins", "{"]:
        for line in lines[1:]:
            atoms = shape(line)
            if atoms == ["}"]:
                break
            if atoms:
                statements.append(atoms)
        else:
            raise Refused(f"{child_build}: unfinished plugins block")
    else:
        atoms = shape(lines[0]) if lines else []
        if atoms[:2] == ["plugins", "{"] and atoms[-1:] == ["}"]:
            declarations = atoms[2:-1]
            current = []
            for atom in declarations:
                if atom == ";":
                    require(current, f"{child_build}: unsupported empty plugin declaration")
                    statements.append(current)
                    current = []
                else:
                    current.append(atom)
            if current:
                statements.append(current)
    # Only direct plugin declarations in the opening plugins block are evidence.
    # An arbitrary project body can still change effective sources and output.
    loom = []
    for declaration in statements:
        require(len(declaration) in {2, 4} and declaration[0] == "id"
                and re.fullmatch(_GROOVY_LITERAL, declaration[1]),
                f"{child_build}: unsupported plugin declaration or application qualifier")
        if len(declaration) == 4:
            require(declaration[2] == "version" and re.fullmatch(_GROOVY_LITERAL, declaration[3]),
                    f"{child_build}: unsupported literal plugin version")
        plugin_id = declaration[1][1:-1]
        if plugin_id in {"fabric-loom", REMAP, NATIVE}:
            loom.append(NATIVE if plugin_id == NATIVE else REMAP)
    require(len(loom) == 1, f"{child_build}: expected one literal Fabric Loom plugin")
    return {
        "status": "DECLARED_MODULE_ONLY",
        "settings": SETTINGS,
        "included_projects": [":" + project for project in projects],
        "fabric_project": ":" + name,
        "build_script": child_build,
        "source_output_graph": "UNRESOLVED",
    }, loom[0]


# This is a declaration witness, never a Gradle effective-build proof.
_CONVENTION_TOKENS = re.compile(
    r"""(?P<space>[ \t\r\n]+)|(?P<comment>//[^\r\n]*)|(?P<literal>"(?:[^"\\\r\n]|\\[^\r\n])*"|'(?:[^'\\\r\n]|\\[^\r\n])*')|(?P<identifier>[A-Za-z_$][A-Za-z0-9_$]*)|(?P<number>[0-9]+)|(?P<other>.)"""
)


def _convention_shape(line):
    # Permit complete one-line quoted strings with ordinary escapes. Neither
    # a slashy nor a multi-line string is supported by this declaration scan.
    return [match.group() for match in _CONVENTION_TOKENS.finditer(line)
            if match.lastgroup not in {"space", "comment"}]


_LOCAL_PLUGIN = re.compile(r"[A-Za-z][A-Za-z0-9_-]*(?:\.[A-Za-z0-9][A-Za-z0-9_-]*){0,5}")
_SHARED_BRIDGE = {
    "compile_sources": 'source(project(PROJECT).sourceSets.main.allSource)',
    "copy_resources": 'from project(PROJECT).sourceSets.main.output.resourcesDir',
    "copy_dependency": 'dependsOn project(PROJECT).processResources',
    "compile_dependency": 'implementation project(PROJECT)',
}


def _convention_bridge(tree, ownership):
    """Find literal cross-project source/copy declaration pairs, not effective ownership."""
    build = decode(tree, ownership["build_script"])
    lines = build.splitlines()
    if not lines or shape(lines[0]) != ["plugins", "{"]:
        return None
    plugin_ids = []
    for line in lines[1:]:
        atoms = shape(line)
        if atoms == ["}"]:
            break
        if len(atoms) == 2 and atoms[0] == "id" and re.fullmatch(_GROOVY_LITERAL, atoms[1]):
            plugin_ids.append(atoms[1][1:-1])
    if len(plugin_ids) != len(set(plugin_ids)):
        return None
    available = []
    for plugin in plugin_ids:
        if _LOCAL_PLUGIN.fullmatch(plugin):
            file = f"buildSrc/src/main/groovy/{plugin}.gradle"
            if file in tree:
                available.append(file)
    if len(available) != 1:
        return None
    convention = available[0]
    bootstrap = "buildSrc/build.gradle"
    if bootstrap not in tree or shape(decode(tree, bootstrap)) != shape("plugins { id 'groovy-gradle-plugin' }"):
        return None
    if any(p.casefold() in {"buildsrc/build.gradle.kts", "buildsrc/settings.gradle", "buildsrc/settings.gradle.kts"}
           or (p.casefold() in {bootstrap.casefold(), convention.casefold()} and p not in {bootstrap, convention})
           for p in tree):
        return None
    text = decode(tree, convention)
    if len(text) > 128 * 1024 or "'''" in text or '"""' in text:
        return None
    if re.search(r"\\u+[a-fA-F0-9]{4}", text):
        return None
    atoms = _convention_shape(text)
    # This tokenizer understands line comments and simple quoted literals, not
    # Groovy's slashy/dollar-slashy strings or escaped quote continuations.
    # A package declaration also changes a precompiled script's plug-in ID.
    if any(atom in {"/", "\\", "'", '"', "package"} for atom in atoms):
        return None

    # Inspect only direct statements inside these exact top-level blocks.
    # A match in a comment, a string, nested closure, or duplicate block
    # cannot count. Retain line boundaries, rather than joining Groovy tokens.
    blocks = {
        tuple(shape("tasks.withType(JavaCompile) {")): "compile",
        tuple(shape("dependencies {")): "dependency",
        tuple(shape("processResources {")): "copy",
    }
    bodies = {}
    current = None
    depth = 0
    operators = set(".=+-%*&|^!:?<>~,")
    top_level_flow = {"if", "else", "while", "do", "for", "try", "catch", "finally", "switch",
                      "synchronized", "return", "throw", "assert"}
    delimiters = []
    closes = {")": "(", "]": "[", "}": "{"}
    for line in text.splitlines():
        items = tuple(_convention_shape(line))
        if not items:
            continue
        if depth == 0 and not delimiters and (items[0] in top_level_flow or items[-1] in operators):
            return None  # Unbraced flow or a continued top-level expression.
        if depth == 0 and not delimiters and items in blocks:
            current = blocks[items]
            if current in bodies:
                return None
            bodies[current] = []
        elif depth == 1 and current is not None and items != ("}",):
            bodies[current].append(items)
        for atom in items:
            if atom in closes.values():
                delimiters.append(atom)
            elif atom in closes:
                if not delimiters or delimiters.pop() != closes[atom]:
                    return None
        depth += items.count("{") - items.count("}")
        if depth < 0:
            return None
        if depth == 0:
            current = None
    if depth or delimiters or set(bodies) != set(blocks.values()):
        return None

    matched = []
    for project in ownership["included_projects"]:
        if project == ownership["fabric_project"]:
            continue
        names = ("'" + project + "'", '"' + project + '"')
        def count(block, kind):
            forms = {tuple(shape(_SHARED_BRIDGE[kind].replace("PROJECT", name))) for name in names}
            return sum(stmt in forms for stmt in bodies[block])
        # Compile extra ordering may reference the same project's task as a
        # single literal dependsOn. Dependency block may add a single same-
        # project runtime classes FileCollection. Never infer those outputs.
        def auxiliary(statements, required_form, prefix_form, suffix_form):
            primary = {tuple(shape(_SHARED_BRIDGE[required_form].replace("PROJECT", n))) for n in names}
            extra = [st for st in statements if st not in primary]
            if len(extra) > 1:
                return False
            for st in extra:
                if not any(
                    (front := tuple(shape(prefix_form.replace("PROJECT", n)))) == st[:len(front)]
                    and len(st) == len(front) + 1 + len(suffix_form)
                    and re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*", st[len(front)])
                    and st[len(front) + 1:] == suffix_form for n in names
                ):
                    return False
            return True
        if (len(bodies["copy"]) == 2 and count("copy", "copy_resources") == 1
                and count("copy", "copy_dependency") == 1
                and count("dependency", "compile_dependency") == 1
                and count("compile", "compile_sources") == 1
                and auxiliary(bodies["compile"], "compile_sources", "dependsOn project(PROJECT).", ())
                and auxiliary(bodies["dependency"], "compile_dependency",
                              "runtimeOnly files(project(PROJECT).sourceSets.", (".", "java", ".", "outputDir", ")"))):
            matched.append(project)
    if len(matched) != 1:
        return None
    shared = matched[0]
    return shared, convention


def _convention_resource_evidence(tree, ownership, descriptor, doc):
    try:
        bridge = _convention_bridge(tree, ownership)
    except Refused:
        return None  # An unsupported optional declaration is not a new inspect failure.
    if bridge is None:
        return None
    shared, convention = bridge
    child = ownership["fabric_project"]
    java_roots = [project[1:] + "/src/main/java" for project in (child, shared)]
    resource_roots = [project[1:] + "/src/main/resources" for project in (child, shared)]
    claims = {"fabric.mod.json"}
    if isinstance(doc.get("icon"), str):
        claims.add(doc["icon"])
    elif "icon" in doc:
        return None  # Icon maps are not part of this narrow witness.
    mixins = doc.get("mixins", [])
    if not isinstance(mixins, list) or any(not isinstance(p, str) for p in mixins):
        return None  # Per-environment/config objects need their own admission.
    claims.update(mixins)
    if len(mixins) > 128 or len(claims) > 128:
        return None

    by_name = {}
    for root in resource_roots:
        prefix = root + "/"
        for file in tree:
            if file.startswith(prefix):
                member = file[len(prefix):]
                by_name.setdefault(member.casefold(), []).append((member, file))
    mappings, errors = {}, []
    for member in sorted(claims):
        fragments = member.split("/")
        if len(member) > 260 or any(not re.fullmatch(r"[A-Za-z0-9_-][A-Za-z0-9_.-]*", p)
                                   or p.endswith(".") or WIN_DEVICE.fullmatch(p.split(".", 1)[0])
                                   for p in fragments):
            errors.append(f"invalid declared resource path {member!r}")
            continue
        found = by_name.get(member.casefold(), [])
        if len(found) != 1 or found[0][0] != member:
            errors.append(f"no unique exact resource source across the declared roots for {member!r}")
            continue
        path = found[0][1]
        if member == "fabric.mod.json" and path != descriptor:
            errors.append("selected descriptor has an unexpected source owner")
            continue
        mappings[member] = path
    return {
        "status": "DECLARED_CONVENTION_EDGES_ONLY",
        "convention_script": convention,
        "convention_bootstrap": "buildSrc/build.gradle",
        "shared_project": shared,
        "java_source_candidates": java_roots,
        "resource_source_candidates": resource_roots,
        "resource_declaration_sources": mappings,
        "problems": errors,
        "effective_compile_and_copy": "NOT_VERIFIED",
        "primary_archive": "NOT_VERIFIED",
    }


def inspect(tree):
    """Build/resource shape discovery; never executes the source project's build."""
    props = properties(tree)
    mod_files = sorted(p for p in tree if p == "fabric.mod.json" or p.endswith("/fabric.mod.json"))
    require(len(mod_files) == 1, f"expected one Fabric metadata descriptor, found {mod_files}")
    descriptor = mod_files[0]
    doc = json_object(tree[descriptor].contents, descriptor)
    require(type(doc.get("schemaVersion")) is int and doc["schemaVersion"] == 1,
            f"{descriptor}: unsupported schemaVersion")
    mod_id = doc.get("id")
    require(isinstance(mod_id, str) and MOD_ID.fullmatch(mod_id), f"{descriptor}: invalid mod ID")
    version = props.get("minecraft_version")
    require(version in JAVA, f"unrecognized exact minecraft_version: {version!r}")
    # A child descriptor and literal settings can identify its declaring
    # project, not the effective Java/resources or primary archive owner.
    ownership = None
    if BUILD not in tree and "/" in descriptor and descriptor != MOD_FILE:
        ownership, plugin = _declared_module(tree, descriptor)
    else:
        build = decode(tree, BUILD)
    if ownership is not None:
        mode = "unknown"
    elif "net.fabricmc.fabric-loom-remap" in build or "'fabric-loom'" in build or '"fabric-loom"' in build:
        plugin = REMAP
    elif "net.fabricmc.fabric-loom" in build:
        plugin = NATIVE
    else:
        raise Refused("build does not declare a recognized Fabric Loom plugin")
    if ownership is None:
        mode = ("yarn" if "net.fabricmc:yarn:" in build else
                "mojang-mapped" if "officialMojangMappings()" in build else
                "official-native" if plugin == NATIVE else "unknown")
    entrypoints = doc.get("entrypoints", {})
    require(isinstance(entrypoints, dict), f"{descriptor}: entrypoint map must be an object")
    integrations = sorted(entrypoints)
    dependencies = doc.get("depends", {})
    require(isinstance(dependencies, dict), f"{descriptor}: dependency map must be an object")
    entrypoint_report = {}
    layout_report = {}
    if ownership is not None:
        convention = _convention_resource_evidence(tree, ownership, descriptor, doc)
        if convention is not None:
            ownership["source_output_graph"] = convention["status"]
            ownership["convention_graph"] = convention
        layout_report["gradle_project_ownership"] = ownership
    else:
        layout = source_layout(build)
        if "client" in entrypoints:
            witness, _ = client_initializer_fact(tree, layout, entrypoints["client"])
            entrypoint_report["client_entrypoint"] = witness
        build_shape, with_sources = source_build_policy(layout, version)
        if with_sources:
            layout_report["sources_archive"] = "AUTHOR_DECLARED_DEVELOPMENT_ONLY"
        setting = settings_policy(tree, mod_id)
        if setting == "directory-root-name":
            archive = stable_archive_base(props)
            layout_report["gradle_root_identity"] = {
                "root_name": "DIRECTORY_NAME",
                "declared_archive_base": archive,
                "stable_archive_role": archive is not None and
                                       build_shape in ARCHIVE_PROFILES,
            }
        if layout.declarations or layout.ambiguous:
            layout_report["source_layout"] = {
                "java_roots": list(layout.java), "resource_roots": list(layout.resources),
                "status": "UNREVIEWED" if layout.ambiguous else "LITERAL_APPENDS_DISCOVERED",
            }
    return {
        **layout_report,
        **entrypoint_report,
        **({"declared_breaks": doc["breaks"]} if "breaks" in doc else {}),
        "mod": mod_id,
        "minecraft": version,
        "metadata": descriptor,
        "mapping_mode": mode,
        "loom_plugin": plugin,
        "entrypoint_kinds": integrations,
        "dependencies": sorted(dependencies),
        "loader_requirement": loader_manifest_report(props, dependencies),
        "mixin_declarations": doc.get("mixins", []),
        "has_access_widener": "accessWidener" in doc or "classTweaker" in doc,
        "java_sources": sorted(p for p in tree if p.endswith(".java")),
    }


def pin_lock(raw: bytes):
    """Read target pins chosen by operator. A pin is not evidence that the SDK was run."""
    table = json_object(raw, "Fabric SDK lock")
    require(set(table) == {"schema", "targets"} and type(table["schema"]) is int and table["schema"] == 1,
            "unrecognized Fabric SDK lock format")
    targets = table["targets"]
    require(isinstance(targets, dict) and set(targets) == set(JAVA) - {"1.20.1"}, "lock must name both targets")
    for stage, record in targets.items():
        require(isinstance(record, dict) and set(record) == {"loader", "loom", "gradle", "gradle_sha256", "wrapper_jar_sha256"},
                f"{stage}: incomplete SDK lock")
        require(all(isinstance(record[k], str) and PIN.fullmatch(record[k]) for k in ("loader", "loom", "gradle")),
                f"{stage}: SDK lock versions must be exact release literals")
        require(all(isinstance(record[k], str) and HASH.fullmatch(record[k]) for k in ("gradle_sha256", "wrapper_jar_sha256")),
                f"{stage}: missing distribution/wrapper digest")
        version_tuple = tuple(map(int, record["gradle"].split(".")))
        require(stage != "26.1.2" or version_tuple >= (9, 1), "26.1.2 requires Java 25-capable Gradle")
    return targets, digest(raw)


def shape(s: str):
    # Retain quote contents, match whitespace between tokens only. Do not strip
    # Java's pre-lexing Unicode escapes into apparently ordinary tokens.
    pattern = r"""(?P<space>[ \t\r\n]+)|(?P<comment>//[^\r\n]*)|(?P<literal>"[^"\\\r\n]*"|'[^'\\\r\n]*')|(?P<identifier>[A-Za-z_$][A-Za-z0-9_$]*)|(?P<number>[0-9]+)|(?P<other>.)"""
    require(not re.search(r"\\u+[a-fA-F0-9]{4}", s), "Unicode escapes require language-specific parsing")
    return [m.group() for m in re.finditer(pattern, s)
            if m.lastgroup not in {"space", "comment"}]



VERSION_TOKEN = "${version}"
# The target metadata version is not the Gradle project/archive version.
# Admit this exact author-declared expression, without evaluating Groovy.
RESOURCE_VERSION_BLOCK = """def semver_version = project.mod_version + "+mc" + project.minecraft_version
processResources {
    inputs.property "version", semver_version
    filesMatching("fabric.mod.json") {
        expand "version": semver_version
    }
}
"""
RESOURCE_VERSION_PROJECT = 'version = "mc" + project.minecraft_version + "-" + project.mod_version'
ARCHIVE_NAME = "base.archivesName = project.archives_base_name"
LEGACY_ARCHIVE_NAME = "archivesBaseName = project.archives_base_name"
LICENSE_COPY = '''
jar {
    from("LICENSE") {
        rename { "${it}_${project.base.archivesName.get()}" }
    }
}
'''
LEGACY_LICENSE_COPY = LICENSE_COPY.replace("project.base.archivesName.get()", "project.archivesBaseName")
ARCHIVE_PROFILES = {"game-suffix-archive", "game-suffix-archive-license"}
VERSION_BASE = re.compile(r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)(?:-[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*)?")


def reviewed_semver_base(value):
    return (len(value) <= 128 and VERSION_BASE.fullmatch(value) and
            all(not part.isdigit() or part == "0" or not part.startswith("0")
                for part in value.partition("-")[2].split(".")))


def check_authored_advisories(doc, facts, descriptor):
    """Preserve exact wildcard soft declarations; never evaluate mod selection."""
    excluded = {facts["mod"], "minecraft", "java", "fabricloader", "fabric", "fabric-api",
                *facts["dependencies"]}
    hard_negative = doc.get("breaks", {})
    if isinstance(hard_negative, dict):
        excluded.update(hard_negative)
    seen = set()
    for kind in ("recommends", "conflicts"):
        if kind not in doc:
            continue
        declarations = doc[kind]
        require(isinstance(declarations, dict) and 1 <= len(declarations) <= 16,
                f"{descriptor}: {kind} must be a nonempty, bounded advisory map")
        for mod_id, predicate in declarations.items():
            require(MOD_ID.fullmatch(mod_id) and mod_id not in (excluded | seen)
                    and not mod_id.startswith("fabric-"),
                    f"{descriptor}: {kind} target must be a distinct optional third-party mod: {mod_id!r}")
            require(predicate == "*", f"{descriptor}: {kind} only supports the literal wildcard '*'")
            seen.add(mod_id)


def check_authored_breaks(facts, descriptor):
    """Keep a reviewed strict upper bound unchanged; do not implement the resolver."""
    if "declared_breaks" not in facts:
        return
    clauses = facts["declared_breaks"]
    require(isinstance(clauses, dict) and 1 <= len(clauses) <= 16,
            f"{descriptor}: breaks must be a nonempty, bounded dependency map")
    # These identities have separate Minecraft, Java and Loader version
    # migration rules, or are part of the selected Fabric platform.
    excluded = {facts["mod"], "minecraft", "java", "fabricloader", "fabric", "fabric-api",
                *facts["dependencies"]}
    for mod_id, bound in clauses.items():
        require(MOD_ID.fullmatch(mod_id) and mod_id not in excluded,
                f"{descriptor}: breaks target must be a distinct optional third-party mod: {mod_id!r}")
        # One comparison of ordinary finite version components is the
        # common verified loader subset. Don't approximate wildcard, compound
        # or alternative predicates, or change < to <=.
        version = bound[1:] if isinstance(bound, str) and bound.startswith("<") else ""
        if version and reviewed_semver_base(version):
            components = version.split("-", 1)[0].split(".")
            if all(int(part) <= 2_147_483_647 for part in components):
                continue
        raise Refused(f"{descriptor}: breaks predicate for {mod_id!r} needs one strict semantic version upper bound")


def build_template(stage: str, *, versioned_metadata=False, archive_assignment="", license_copy="",
                   with_sources=False):
    native = stage == "26.1.2"
    java = JAVA[stage]
    plugin = NATIVE if native else REMAP
    dep = "implementation" if native else "modImplementation"
    mapping = "" if native else "    mappings loom.officialMojangMappings()\n"
    version = (RESOURCE_VERSION_PROJECT + "\n" + RESOURCE_VERSION_BLOCK.rstrip("\n")
               if versioned_metadata else "version = project.mod_version")
    archive_line = archive_assignment + "\n" if archive_assignment else ""
    sources_line = "\n    withSourcesJar()" if with_sources else ""
    return f"""plugins {{
    id '{plugin}' version "${{loom_version}}"
}}

dependencies {{
    minecraft "com.mojang:minecraft:${{project.minecraft_version}}"
{mapping}    {dep} "net.fabricmc:fabric-loader:${{project.loader_version}}"
}}

group = project.maven_group
{archive_line}{version}

tasks.withType(JavaCompile).configureEach {{
    options.encoding = 'UTF-8'
    options.release = {java}
}}
java {{
    toolchain.languageVersion = JavaLanguageVersion.of({java}){sources_line}
}}
{license_copy}"""


def source_build_policy(layout, stage):
    """Return the known build shape plus its separately owned source-archive switch."""
    tokens = shape(layout.remaining_build)
    for with_sources in (False, True):
        result = _metadata_build_shape(tokens, stage, with_sources)
        if result is not None:
            return result, with_sources
    return None, False


def _metadata_build_shape(tokens, stage, with_sources):
    def matches(**options):
        return tokens == shape(build_template(stage, with_sources=with_sources, **options))

    if matches():
        return "literal"
    if matches(versioned_metadata=True):
        return "game-suffix"
    assignments = (ARCHIVE_NAME, LEGACY_ARCHIVE_NAME) if stage == "1.20.1" else (ARCHIVE_NAME,)
    copies = (LICENSE_COPY, LEGACY_LICENSE_COPY) if stage == "1.20.1" else (LICENSE_COPY,)
    for assignment in assignments:
        if matches(versioned_metadata=True, archive_assignment=assignment):
            return "game-suffix-archive"
        for copy in copies:
            if matches(versioned_metadata=True, archive_assignment=assignment, license_copy=copy):
                return "game-suffix-archive-license"
    return None


def metadata_build_policy(layout, stage):
    """Return the previously reviewed packaging/source version grammar only."""
    return source_build_policy(layout, stage)[0]


def packaged_metadata(doc, raw, path, props, policy):
    """Project only the reviewed Gradle expansion; the source stays templated."""
    value = props["mod_version"]
    if policy == "literal":
        require(doc.get("version") == value, "literal version and compatible initializer environment required")
        return doc
    require(policy == "game-suffix" or policy in ARCHIVE_PROFILES, "unreviewed Gradle build shape")
    # Gradle expand uses Groovy SimpleTemplateEngine on the *entire* file.
    # A lone, unescaped, ASCII version token and no other template/escape
    # syntax are required for a faithful single-field projection.
    literal = VERSION_TOKEN.encode("ascii")
    rest = raw.replace(literal, b"", 1)
    require(len(raw) <= 256 * 1024 and doc.get("version") == VERSION_TOKEN and raw.count(literal) == 1 and
            raw.isascii() and b"$" not in rest and b"<%" not in rest and b"\\" not in raw,
            f"{path}: reviewed processResources requires a sole unescaped version token")
    require(reviewed_semver_base(value) and props["minecraft_version"] in JAVA,
            f"{path}: version expansion needs a semantic version without existing build metadata")
    return {**doc, "version": value + "+mc" + props["minecraft_version"]}


def settings_template(mod_id):
    return f"""pluginManagement {{
    repositories {{
        maven {{ url = 'https://maven.fabricmc.net/' }}
        mavenCentral()
        gradlePluginPortal()
    }}
}}
rootProject.name = '{mod_id}'
"""


NAMED_REPOSITORY_SETTINGS = """pluginManagement {
    repositories {
        maven {
            name = 'Fabric'
            url = 'https://maven.fabricmc.net/'
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
"""


def settings_policy(tree, mod_id):
    if SETTINGS not in tree:
        return None
    tokens = shape(decode(tree, SETTINGS))
    if tokens == shape(settings_template(mod_id)):
        return "explicit-mod-name"
    if tokens == shape(NAMED_REPOSITORY_SETTINGS):
        return "directory-root-name"
    return None


def stable_archive_base(props):
    name = props.get("archives_base_name", "")
    # A portable archive component, not a path or a classifier override.
    if re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,63}", name) and not WIN_DEVICE.fullmatch(name):
        return name
    return None


def reviewed_primary_archive(props, policy):
    if policy not in ARCHIVE_PROFILES:
        return None
    basename = stable_archive_base(props)
    require(basename is not None, "implicit Gradle root requires one portable explicit archive base")
    return f"{basename}-mc{props['minecraft_version']}-{props['mod_version']}.jar"


def packaged_license(tree, layout, props, policy):
    """Replay the explicit author's known root LICENSE copy, never author different terms."""
    if policy != "game-suffix-archive-license":
        return {}
    basename = stable_archive_base(props)
    require(basename is not None, "license copy requires a portable archive base")
    license_file = tree.get("LICENSE")
    require(license_file is not None and 0 < len(license_file.contents) <= 256 * 1024,
            "reviewed license copy requires a nonempty root LICENSE within the size limit")
    name = "LICENSE_" + basename
    for root in layout.resources:
        prefix = root + "/"
        require(not any(path.startswith(prefix) and
                        path[len(prefix):].split("/", 1)[0].casefold() == name.casefold()
                        for path in tree),
                f"source resource conflicts with the reviewed root license member: {name}")
    return {name: license_file.contents}


DEFAULT_ROOTS = {"java": "src/main/java", "resources": "src/main/resources"}
ROOT_ADDITION = re.compile(
    r"""^[ \t]*sourceSets\.main\.(java|resources)\.srcDirs[ \t]*\+=[ \t]*'([A-Za-z][A-Za-z0-9_-]*(?:/[A-Za-z0-9][A-Za-z0-9_-]*)*)'[ \t]*(?://[^\r\n]*)?(?:\r?\n|$)"""
)
ROOT_REFERENCE = re.compile(r"^\s*sourceSets\b(?!\s*\.\s*main\s*\.\s*output\b)")
WIN_DEVICE = re.compile(r"(?:con|prn|aux|nul|com[1-9]|lpt[1-9])", re.I)


@dataclass(frozen=True)
class SourceLayout:
    java: tuple[str, ...]
    resources: tuple[str, ...]
    declarations: tuple[str, ...]
    remaining_build: str
    ambiguous: bool = False

    def files(self, tree, kind, suffix):
        return [root + "/" + suffix for root in getattr(self, kind) if root + "/" + suffix in tree]


def source_layout(build: str) -> SourceLayout:
    """Recognize one independent, literal, top-level append per main root.

    The whole build must still match the existing reviewed template after
    removing the matched declarations before applying a port. No general
    Groovy is evaluated or presumed equivalent. For inspection, a complex
    script may have an unreviewed layout even if a literal append is seen.
    """
    if "sourceSets" not in build:
        return SourceLayout((DEFAULT_ROOTS["java"],), (DEFAULT_ROOTS["resources"],), (), build)
    # Block comments and alternate Groovy string grammars are not safely
    # distinguishable by the existing simple template tokenizer.
    tokens = shape(build)
    unsupported = {("/", "*"), ("*", "/"), ("$", "/")}
    if any(pair in unsupported for pair in zip(tokens, tokens[1:])) or "'''" in build or '"""' in build:
        return SourceLayout((DEFAULT_ROOTS["java"],), (DEFAULT_ROOTS["resources"],), (), build, True)
    lines = build.splitlines(keepends=True)
    additions = {}
    keep = []
    declarations = []
    depth = 0
    ambiguous = False
    for line in lines:
        if ROOT_REFERENCE.match(line):
            match = ROOT_ADDITION.fullmatch(line)
            if depth == 0 and match and match[1] not in additions:
                kind, root = match.groups()
                folders = root.split("/")
                if any(WIN_DEVICE.fullmatch(p) for p in folders) or folders[0].lower() in {
                        "build", "gradle", "run", "runs", "out"}:
                    ambiguous = True
                else:
                    additions[kind] = root
                    declarations.append(line)
                    continue
            else:
                ambiguous = True
        keep.append(line)
        # Existing shape tokenizer treats a quoted interpolation as one token.
        depth += sum(1 if atom == "{" else -1 if atom == "}" else 0 for atom in shape(line))
    all_roots = [*DEFAULT_ROOTS.values(), *additions.values()]
    for i, a in enumerate(all_roots):
        for b in all_roots[:i]:
            a1, b1 = a.casefold(), b.casefold()
            if a1 == b1 or a1.startswith(b1 + "/") or b1.startswith(a1 + "/"):
                ambiguous = True
    if depth != 0:
        ambiguous = True
    return SourceLayout(
        tuple([DEFAULT_ROOTS["java"]] + ([additions["java"]] if "java" in additions else [])),
        tuple([DEFAULT_ROOTS["resources"]] + ([additions["resources"]] if "resources" in additions else [])),
        tuple(declarations), "".join(keep), ambiguous,
    )


CLASS_NAME = re.compile(r"(?:[a-zA-Z_][a-zA-Z0-9_]*\.)+[a-zA-Z_][a-zA-Z0-9_]*")


def client_initializer_fact(tree, layout, values):
    if not (type(values) is list and len(values) == 1 and isinstance(values[0], str) and CLASS_NAME.fullmatch(values[0])):
        return {"state": "UNSUPPORTED_DECLARATION"}, "client: expected one literal default-adapter initializer"
    class_name = values[0]
    report = {"class": class_name, "state": "AMBIGUOUS_SOURCE_LAYOUT"}
    if layout.ambiguous:
        return report, "client: source-root declaration remains unreviewed"
    paths = layout.files(tree, "java", class_name.replace(".", "/") + ".java")
    if len(paths) != 1:
        return report | {"state": "OWNER_UNRESOLVED", "owners": paths}, "client: expected one active Java initializer owner"
    path = paths[0]
    report |= {"source": path, "state": "OWNER_REQUIRES_REVIEW"}
    package, owner = class_name.rsplit(".", 1)
    def template(modifier):
        return f"""package {package};
import net.fabricmc.api.ClientModInitializer;
public {modifier}class {owner} implements ClientModInitializer {{
    @Override
    public void onInitializeClient() {{
    }}
}}
"""
    try:
        actual = shape(decode(tree, path))
    except Refused:
        return report, "client: initializer source requires SDK-backed Java/API migration"
    expected = [shape(template(modifier)) for modifier in ("", "final ")]
    if actual not in expected:
        return report, "client: initializer requires SDK-backed Java/API migration"
    return report | {"state": "LITERAL_EMPTY_LOADER_OWNER"}, None


def active_file(layout, tree, kind, suffix, missing):
    matches = layout.files(tree, kind, suffix)
    require(len(matches) == 1, missing if not matches else f"duplicate main {kind} output path: {suffix}")
    return matches[0]


def _owned_main_resources(tree, layout, mod_id, family, suffix):
    """Identify unique case-portable owners in the declared main resource roots."""
    published = {}
    prefixes = [(root, f"{root}/assets/{mod_id}/{family}/") for root in layout.resources]
    for path in sorted(tree):
        folded = path.casefold()
        for root, prefix in prefixes:
            if not folded.startswith(prefix.casefold()) or not folded.endswith(suffix):
                continue
            rel = path[len(root) + 1:]
            portable = rel.casefold()
            require(portable not in published, f"duplicate main resources output path: {rel}")
            published[portable] = (path, prefix)
            break
    return published.values()


def owned_locale_files(tree, layout, mod_id):
    """Admit only uniquely placed, byte-preserved public language tables."""
    require(not layout.ambiguous, "language files need reviewed main resource roots")
    allowed = set()
    for path, prefix in _owned_main_resources(tree, layout, mod_id, "lang", ""):
        locale = path[len(prefix):]
        require(path.startswith(prefix) and re.fullmatch(r"[a-z]{2,3}_[a-z0-9]{2,8}\.json", locale),
                f"unsupported or nonportable language path: {path}")
        raw = tree[path].contents
        require(len(raw) <= 1024**2, f"{path}: language table exceeds its size limit")
        try:
            table = json_object(raw, path)
        except RecursionError as err:
            raise Refused(f"{path}: language table must be flat") from err
        require(all(mod_id in key.split(".") and isinstance(value, str)
                    for key, value in table.items()),
                f"{path}: expected a flat string table with mod namespace in translation keys")
        allowed.add(path)
    return allowed


TEXTURE_PNG_LIMIT = 4 * 1024**2  # same as the existing handoff per-member limit


def _check_authored_png(raw, path):
    # This checks PNG framing only, not image decoding, rendering, or assets
    # referenced by unknown Java, shader or model code. Never unzip pixels.
    bad = f"{path}: invalid or unsupported authored PNG framing"
    require(45 <= len(raw) <= TEXTURE_PNG_LIMIT, f"{path}: texture PNG outside size limit")
    require(raw.startswith(b"\x89PNG\r\n\x1a\n"), bad)
    pos, chunks, image_data = 8, 0, False
    view = memoryview(raw)
    while pos + 12 <= len(raw):
        size, kind = struct.unpack_from(">I4s", view, pos)
        end = pos + 12 + size
        chunks += 1
        require(chunks <= 4096 and end <= len(raw) and
                re.fullmatch(rb"[A-Za-z]{4}", kind), bad)
        expected_crc = struct.unpack_from(">I", view, end - 4)[0]
        require(zlib.crc32(view[pos + 4:end - 4]) == expected_crc, bad)
        if pos == 8:
            require(kind == b"IHDR" and size == 13, bad)
            w, h, depth, color, compression, filters, interlace = struct.unpack_from(">IIBBBBB", view, 16)
            depth_by_color = {0: (1, 2, 4, 8, 16), 2: (8, 16), 3: (1, 2, 4, 8), 4: (8, 16), 6: (8, 16)}
            require(0 < w < 2**31 and 0 < h < 2**31 and depth in depth_by_color.get(color, ())
                    and compression == filters == 0 and interlace in (0, 1), bad)
        else:
            require(kind != b"IHDR", bad)
        if kind == b"IDAT" and size:
            image_data = True
        if kind == b"IEND":
            require(size == 0 and end == len(raw) and image_data, bad)
            return
        pos = end
    raise Refused(bad)


def owned_texture_files(tree, layout, mod_id):
    """Admit only ordinary PNGs in the authored namespace; never rewrite bytes."""
    require(not layout.ambiguous, "texture files need reviewed main resource roots")
    allowed = set()
    for path, prefix in _owned_main_resources(tree, layout, mod_id, "textures", ".png"):
        relative = path[len(prefix):]
        require(path.startswith(prefix) and
                re.fullmatch(r"(?:[a-z0-9_-]+/)*[a-z0-9_-]+\.png", relative),
                f"unsupported or nonportable texture path: {path}")
        _check_authored_png(tree[path].contents, path)
        allowed.add(path)
    return allowed


def client_pack_document(tree, layout, source):
    """Classic, explicit own-version client pack metadata, excluding overlays and data."""
    # Includes case aliases rooted in any of the active resource source roots.
    paths = [name for name in tree if any(
        name.casefold() == f"{root}/{PACK_METADATA}".casefold() for root in layout.resources)]
    if not paths:
        return None
    require(len(paths) == 1 and any(paths[0] == root + "/" + PACK_METADATA for root in layout.resources),
            "pack.mcmeta needs one uniquely spelled active main resource owner")
    path = paths[0]
    payload = tree[path].contents
    require(len(payload) <= MAX_PACK_METADATA, f"{path}: pack metadata exceeds its size limit")
    try:
        doc = json_object(payload, path)
    except RecursionError as error:
        raise Refused(f"{path}: pack metadata exceeds the supported shape") from error
    pack = doc.get("pack")
    require(set(doc) == {"pack"} and isinstance(pack, dict)
            and set(pack) == {"description", "pack_format"} and isinstance(pack["description"], str),
            f"{path}: only a single-format client resource pack with a literal description is reviewed")
    require(type(pack["pack_format"]) is int and pack["pack_format"] == CLIENT_PACK_VERSION[source],
            f"{path}: author declared pack_format does not match the {source} client resource-pack format; review compatibility before changing it")
    return path, pack["description"]


def migrate_client_pack_metadata(tree, layout, source, target, owned_assets, descriptor_icon):
    selected = client_pack_document(tree, layout, source)
    if selected is None:
        return None
    path, description = selected
    active = []
    for name in tree:
        for root in layout.resources:
            if name.startswith(root + "/"):
                relative = name[len(root) + 1:]
                if relative.casefold().startswith(("assets/", "data/")):
                    active.append(name)
    require(active and set(active) <= owned_assets | descriptor_icon,
            f"{path}: migration requires reviewed client assets only, with no data packs or unsupported resource layouts")
    version = CLIENT_PACK_VERSION[target]
    fmt = {"pack_format": version} if type(version) is int else {
        "min_format": list(version), "max_format": list(version)
    }
    return path, render_json({"pack": {"description": description, **fmt}})


def check_authored_contributors(doc, path):
    """Preserve discrete Fabric contributors, never infer or merge authors."""
    if "contributors" not in doc:
        return
    label = f"{path}: contributors"
    people = doc["contributors"]
    require(isinstance(people, list) and len(people) <= 256,
            f"{label} must be a bounded list of Fabric people")
    for person in people:
        if isinstance(person, str):
            require(0 < len(person) <= 256, f"{label}: invalid person name")
            continue
        require(isinstance(person, dict) and {"name"} <= person.keys() <= {"name", "contact"}
                and isinstance(person["name"], str) and 0 < len(person["name"]) <= 256,
                f"{label}: expected a literal name and optional contact object")
        if "contact" in person:
            contact = person["contact"]
            require(isinstance(contact, dict) and len(contact) <= 32 and all(
                0 < len(key) <= 128 and isinstance(value, str) and len(value) <= 2048
                for key, value in contact.items()), f"{label}: expected literal string contact fields")


def blockers(tree, facts):
    if "gradle_project_ownership" in facts:
        # Do not feed a child build or guessed resource roots to the
        # single-project migration/receipt rules.
        ownership = facts["gradle_project_ownership"]
        bridge = ownership.get("convention_graph")
        reasons = [MULTIPROJECT_BLOCKER]
        if bridge is not None:
            reasons.append(f"declared Gradle source/copy bridge {ownership['fabric_project']} <- "
                           f"{bridge['shared_project']}; effective task input/output and archive still unverified")
            reasons.extend(bridge["problems"])
        return reasons
    layout = source_layout(decode(tree, BUILD))
    reasons = []
    for flag, detail in [
        (layout.ambiguous or facts["metadata"] not in layout.files(tree, "resources", "fabric.mod.json"),
         "nonstandard source set needs an explicit shipping layout"),
        (facts["mapping_mode"] == "yarn", "Yarn sources need verified named/official mappings and per-use checks"),
        (facts["mixin_declarations"], "Mixin targets/refmaps need route-specific native checks"),
        (facts["has_access_widener"], "access widener/class tweaker needs namespace and member validation"),
        (set(facts["dependencies"]) - {"fabricloader", "minecraft", "java"}, "additional dependencies need pinned target compatibility"),
        (set(facts["entrypoint_kinds"]) - set(ENTRYPOINT_API), "unsupported entrypoint kinds need a loader/API-specific adapter"),
    ]:
        if flag:
            reasons.append(detail)
    if "client" in facts["entrypoint_kinds"]:
        descriptor = facts["metadata"]
        doc = json_object(tree[descriptor].contents, descriptor)
        _, problem = client_initializer_fact(tree, layout, doc["entrypoints"]["client"])
        if problem:
            reasons.append(problem)
    try:
        check_authored_breaks(facts, facts["metadata"])
    except Refused as err:
        reasons.append(str(err))
    # Authors may compile on a newer Loader than
    # their own published compatibility floor. Do not treat that distinction
    # as a proven runtime guarantee, or silently replace the authored value.
    if facts["loader_requirement"]["source_assessment"] != "MATCHING_REVIEWED_SOURCE_SHAPE":
        reasons.append({
            "UNREVIEWED": "Fabric Loader build pin and authored minimum need a single reviewed numeric >= requirement",
            "SOURCE_PIN_BELOW_AUTHORED_MINIMUM": "source Fabric Loader build pin is below the authored minimum",
            "SEPARATE_AUTHORED_MINIMUM_REQUIRES_TARGET_REVIEW": "independent authored Fabric Loader minimum needs target compatibility review",
        }[facts["loader_requirement"]["source_assessment"]])
    descriptor = facts["metadata"]
    descriptor_doc = json_object(tree[descriptor].contents, descriptor)
    try:
        check_authored_contributors(descriptor_doc, descriptor)
    except Refused as err:
        reasons.append(str(err))
    try:
        check_authored_advisories(descriptor_doc, facts, descriptor)
    except Refused as err:
        reasons.append(str(err))
    platform_depends = descriptor_doc.get("depends", {})
    source = facts["minecraft"]
    if game_exact_prefix(platform_depends.get("minecraft"), source) is None:
        reasons.append(f"source manifest needs explicit reviewed minecraft dependency {source!r} or {'=' + source!r}")
    java_requirement = ">=" + str(JAVA[source])
    if platform_depends.get("java") != java_requirement:
        reasons.append(f"source manifest needs explicit reviewed java dependency {java_requirement!r}")
    profile = metadata_build_policy(layout, facts["minecraft"])
    if profile is None:
        reasons.append("unreviewed Gradle build shape")
    setting = settings_policy(tree, facts["mod"])
    if setting is None:
        reasons.append("unreviewed Gradle settings layout")
    elif setting == "directory-root-name" and (profile not in ARCHIVE_PROFILES or
                                                stable_archive_base(properties(tree)) is None):
        reasons.append("implicit Gradle root requires one portable explicit archive base and reviewed build binding")
    elif setting != "directory-root-name" and profile in ARCHIVE_PROFILES:
        reasons.append("explicit archive binding needs the reviewed named-repository settings profile")
    if profile == "game-suffix-archive-license":
        try:
            packaged_license(tree, layout, properties(tree), profile)
        except Refused as err:
            reasons.append(str(err))
    return reasons


def prepare(tree, target: str, lock_raw: bytes):
    facts = inspect(tree)
    source = facts["minecraft"]
    require(HOPS.get(source) == target, f"no direct Fabric route for {source} -> {target}")
    targets, lock_sha = pin_lock(lock_raw)
    reasons = blockers(tree, facts)
    require(not reasons, "; ".join(reasons))
    lock = targets[target]
    exact_target_loader = loader_release_parts(lock["loader"])
    author_loader = loader_release_parts(facts["loader_requirement"]["authored_predicate"][2:])
    require(exact_target_loader is not None, f"{target}: target Loader is outside the reviewed numeric release subset")
    require(exact_target_loader >= author_loader, f"{target}: target Loader is below the authored minimum")
    previous = None
    if source == "1.21.1":
        require(RECEIPT in tree, "second hop requires an actual first-hop Fabric output")
        previous = json_object(tree[RECEIPT].contents, RECEIPT)
        require(previous.get("schema") == 1 and previous.get("from") == "fabric@1.20.1"
                and previous.get("to") == "fabric@1.21.1" and previous.get("mod") == facts["mod"],
                "first-hop receipt has the wrong route or mod")
        require(previous.get("target_tree_sha256") == tree_digest(tree),
                "first-hop artifact bytes or file modes changed")
        require(previous.get("lock_sha256") == lock_sha, "SDK lock differs from first-hop lock")
    else:
        require(RECEIPT not in tree, "unexpected Fabric receipt on original source")
    raw_prop = properties(tree)
    expected = {"minecraft_version", "loader_version", "loom_version", "maven_group", "mod_version"}
    if settings_policy(tree, facts["mod"]) == "directory-root-name":
        expected.add("archives_base_name")
    require(set(raw_prop) == expected, "build properties outside the reviewed minimal Loom shape")
    require(all(PIN.fullmatch(raw_prop[k]) for k in ("loader_version", "loom_version")),
            "source Loader/Loom must be exact release property literals")
    require(re.fullmatch(r"[A-Za-z][A-Za-z0-9_.-]*", raw_prop["maven_group"]) and
            re.fullmatch(r"[0-9][A-Za-z0-9.+_-]*", raw_prop["mod_version"]), "invalid group/version")
    wrapper_jar = "gradle/wrapper/gradle-wrapper.jar"
    require(wrapper_jar in tree and digest(tree[wrapper_jar].contents) == lock["wrapper_jar_sha256"],
            "existing wrapper JAR is not reviewed for this target lock")

    layout = source_layout(decode(tree, BUILD))
    require(all(root not in tree for root in (*layout.java, *layout.resources)),
            "a declared main source root is a file")
    meta_path = active_file(layout, tree, "resources", "fabric.mod.json", "missing active Fabric metadata")
    raw_metadata = tree[meta_path].contents
    policy, with_sources = source_build_policy(layout, source)
    doc = json_object(raw_metadata, meta_path)
    require(set(doc) <= {"schemaVersion", "id", "version", "name", "description", "authors", "contributors", "contact",
                         "license", "icon", "environment", "entrypoints", "depends", "breaks",
                         "recommends", "conflicts"},
            "unreviewed Fabric metadata fields")
    environment = doc.get("environment", "*")
    has_client = "client" in facts["entrypoint_kinds"]
    require(environment in (("*", "client") if has_client else ("*", "server")),
            "literal version and compatible initializer environment required")
    packaged_metadata(doc, raw_metadata, meta_path, raw_prop, policy)
    require(environment != "client" or "server" not in facts["entrypoint_kinds"],
            "dedicated-server entrypoint cannot be declared by a client-only mod")
    depends = doc.get("depends")
    prefix = game_exact_prefix(depends.get("minecraft"), source)
    expected_depends = {"minecraft": (prefix or "") + source, "fabricloader": ">=" + raw_prop["loader_version"],
                        "java": ">=" + str(JAVA[source])}
    require(prefix is not None and depends == expected_depends,
            "source manifest dependencies need exact version and matching Java/loader")
    ep = doc.get("entrypoints")
    require(isinstance(ep, dict) and ep and set(ep) <= set(ENTRYPOINT_API),
            "expected literal supported Fabric Loader entrypoints")
    entrypoint_paths = set()
    for kind, values in sorted(ep.items()):
        require(isinstance(values, list) and len(values) == 1, f"{kind}: expected one literal initializer")
        class_name = values[0]
        require(isinstance(class_name, str) and re.fullmatch(r"(?:[a-zA-Z_]\w*\.)+[a-zA-Z_]\w*", class_name)
                and class_name.isascii(), f"{kind}: expected an unambiguous fully qualified entrypoint")
        package, owner = class_name.rsplit(".", 1)
        entrypoint = active_file(layout, tree, "java", class_name.replace(".", "/") + ".java",
                                 f"{kind}: entrypoint missing from the declared main Java roots")
        require(entrypoint not in entrypoint_paths, "one Java owner cannot stand for several initializer kinds")
        entrypoint_paths.add(entrypoint)
        if kind == "client":
            # The discovery/port preflight already certified this exact owner;
            # preserve its class modifiers, method and client Loader role.
            continue
        api, method = ENTRYPOINT_API[kind]
        # Prove this exact Loader-API grammar without guessing arbitrary Java ownership.
        require(shape(decode(tree, entrypoint)) == shape(
            f"""package {package};
import net.fabricmc.api.{api};
public final class {owner} implements {api} {{
    @Override
    public void {method}() {{
    }}
}}
"""), f"{kind}: initializer requires SDK-backed Java/API migration")

    allowed = {BUILD, SETTINGS, PROPERTIES, WRAPPER, wrapper_jar, "gradlew", "gradlew.bat", meta_path,
               "LICENSE", "LICENSE.md", "README.md", ".gitignore", ".gitattributes"} | entrypoint_paths
    descriptor_icon = set()
    if "icon" in doc:
        icon = doc["icon"]
        require(isinstance(icon, str) and re.fullmatch(r"assets/[a-z0-9_-]+(?:/[a-z0-9_/-]+)?\.png", icon)
                and all(icon.split("/")), "unreviewed metadata icon")
        packaged = active_file(layout, tree, "resources", icon,
                               "declared metadata icon missing from packaged resources")
        descriptor_icon.add(packaged)
    owned_assets = owned_locale_files(tree, layout, facts["mod"]) | owned_texture_files(tree, layout, facts["mod"])
    pack = migrate_client_pack_metadata(tree, layout, source, target, owned_assets, descriptor_icon)
    allowed |= owned_assets | descriptor_icon
    if pack is not None:
        allowed.add(pack[0])
    if previous is not None:
        allowed.add(RECEIPT)
    unknown = sorted(set(tree) - allowed)
    require(not unknown, "unreviewed files in exact shipping shape: " + ", ".join(unknown[:24]))
    require(WRAPPER in tree and "gradlew" in tree and "gradlew.bat" in tree, "complete pinned wrapper required")
    props_new = dict(raw_prop, minecraft_version=target, loom_version=lock["loom"], loader_version=lock["loader"])
    props_text = decode(tree, PROPERTIES)
    for k, v in props_new.items():
        if raw_prop[k] != v:
            props_text, n = re.subn(rf"(?m)^([ \t]*{re.escape(k)}[ \t]*=[ \t]*)[^\s]+(?=[ \t]*\r?$)",
                                    lambda m: m[1] + v, props_text)
            require(n == 1, f"cannot rewrite {k} exactly once")
    doc["depends"] = {"minecraft": prefix + target, "fabricloader": ">=" + lock["loader"], "java": ">=" + str(JAVA[target])}
    wrapper = decode(tree, WRAPPER)
    supported_wrapper = {"distributionBase", "distributionPath", "distributionUrl", "networkTimeout",
                         "validateDistributionUrl", "zipStoreBase", "zipStorePath", "distributionSha256Sum"}
    wrapper_fields = {}
    for line in wrapper.splitlines():
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        prop = BASIC_PROPERTY.fullmatch(line)
        require(prop is not None, "invalid or continued wrapper property")
        key, value = prop.groups()
        require(key in supported_wrapper and key not in wrapper_fields,
                f"unreviewed or repeated wrapper property: {key}")
        require(not value.endswith("\\"), f"continued wrapper property: {key}")
        wrapper_fields[key] = value
    old_url = wrapper_fields.get("distributionUrl", "")
    require(re.fullmatch(r"https\\?://services\.gradle\.org/distributions/gradle-[0-9.]+-bin\.zip", old_url),
            "unreviewed Gradle distribution URL")
    require("distributionSha256Sum" not in wrapper_fields or HASH.fullmatch(wrapper_fields["distributionSha256Sum"]),
            "invalid wrapper distribution pin")
    for k in ("distributionBase", "zipStoreBase"):
        require(wrapper_fields.get(k, "GRADLE_USER_HOME") == "GRADLE_USER_HOME", f"unreviewed wrapper base: {k}")
    for k in ("distributionPath", "zipStorePath"):
        require(wrapper_fields.get(k, "wrapper/dists") == "wrapper/dists", f"unreviewed wrapper path: {k}")
    wrapper_fields["distributionUrl"] = "https\\://services.gradle.org/distributions/gradle-" + lock["gradle"] + "-bin.zip"
    wrapper_fields["distributionSha256Sum"] = lock["gradle_sha256"]
    wrapper = "".join(f"{key}={value}\n" for key, value in wrapper_fields.items())
    # Raw supported lines survive unchanged; defaults stay present, and no
    # source or resource is copied/relocated between directory roots.
    declarations = "".join(line if line.endswith("\n") else line + "\n" for line in layout.declarations)
    out_build = build_template(target, versioned_metadata=(policy != "literal"),
                               archive_assignment=ARCHIVE_NAME if policy in ARCHIVE_PROFILES else "",
                               license_copy=LICENSE_COPY if policy == "game-suffix-archive-license" else "",
                               with_sources=with_sources)
    rendered_metadata = render_json(doc)
    if policy != "literal":
        packaged_metadata(doc, rendered_metadata, meta_path, props_new, policy)
    replacement = {BUILD: (out_build + declarations).encode(), meta_path: rendered_metadata,
                   PROPERTIES: props_text.encode(), WRAPPER: wrapper.encode()}
    if pack is not None:
        replacement[pack[0]] = pack[1]
    output = {k: v for k, v in tree.items() if k != RECEIPT}
    for path, data in replacement.items():
        output[path] = Entry(data, tree[path].mode)
    receipt = {
        "schema": 1,
        "kind": "fabric-source-migration",
        "from": "fabric@" + source,
        "to": "fabric@" + target,
        "mod": facts["mod"],
        "source_tree_sha256": tree_digest(tree),
        "target_tree_sha256": tree_digest(output),
        "previous_receipt_sha256": digest(tree[RECEIPT].contents) if previous is not None else None,
        "lock_sha256": lock_sha,
        "changes": {p: {"before_sha256": digest(tree[p].contents), "after_sha256": digest(b)}
                    for p, b in sorted(replacement.items()) if tree[p].contents != b},
        "build": "NOT_RUN",
        "native_runtime": "NOT_RUN",
        "strict": "NOT_VERIFIED",
    }
    output[RECEIPT] = Entry(render_json(receipt), 0o644)
    return output, receipt
