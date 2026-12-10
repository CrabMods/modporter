"""Conservative Fabric source porting, separate from runtime acceptance."""

from __future__ import annotations

from dataclasses import dataclass
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import stat

JAVA = {"1.20.1": 17, "1.21.1": 21, "26.1.2": 25}
HOPS = {"1.20.1": "1.21.1", "1.21.1": "26.1.2"}
MOD_ID = re.compile(r"[a-z][a-z0-9_-]{1,63}")
PIN = re.compile(r"[0-9]+(?:\.[0-9]+){1,3}")
HASH = re.compile(r"[0-9a-f]{64}")
BASIC_PROPERTY = re.compile(r"([A-Za-z_][A-Za-z0-9_.-]*)[ \t]*=[ \t]*([^\s]+)[ \t]*")
# No mutable Gradle output or trusted provenance sidecar is eligible for transformation.
RECEIPT = ".modporter-fabric-receipt.json"
MOD_FILE = "src/main/resources/fabric.mod.json"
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
    for current_name, dirs, files in os.walk(root, followlinks=False):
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
    build = decode(tree, BUILD)
    if "net.fabricmc.fabric-loom-remap" in build or "'fabric-loom'" in build or '"fabric-loom"' in build:
        plugin = REMAP
    elif "net.fabricmc.fabric-loom" in build:
        plugin = NATIVE
    else:
        raise Refused("build does not declare a recognized Fabric Loom plugin")
    mode = ("yarn" if "net.fabricmc:yarn:" in build else
            "mojang-mapped" if "officialMojangMappings()" in build else
            "official-native" if plugin == NATIVE else "unknown")
    entrypoints = doc.get("entrypoints", {})
    require(isinstance(entrypoints, dict), f"{descriptor}: entrypoint map must be an object")
    integrations = sorted(entrypoints)
    dependencies = doc.get("depends", {})
    require(isinstance(dependencies, dict), f"{descriptor}: dependency map must be an object")
    return {
        "mod": mod_id,
        "minecraft": version,
        "metadata": descriptor,
        "mapping_mode": mode,
        "loom_plugin": plugin,
        "entrypoint_kinds": integrations,
        "dependencies": sorted(dependencies),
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



def build_template(stage: str):
    native = stage == "26.1.2"
    java = JAVA[stage]
    plugin = NATIVE if native else REMAP
    dep = "implementation" if native else "modImplementation"
    mapping = "" if native else "    mappings loom.officialMojangMappings()\n"
    return f"""plugins {{
    id '{plugin}' version "${{loom_version}}"
}}

dependencies {{
    minecraft "com.mojang:minecraft:${{project.minecraft_version}}"
{mapping}    {dep} "net.fabricmc:fabric-loader:${{project.loader_version}}"
}}

group = project.maven_group
version = project.mod_version

tasks.withType(JavaCompile).configureEach {{
    options.encoding = 'UTF-8'
    options.release = {java}
}}
java {{
    toolchain.languageVersion = JavaLanguageVersion.of({java})
}}
"""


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


def blockers(tree, facts):
    reasons = []
    for flag, detail in [
        (facts["metadata"] != MOD_FILE, "nonstandard source set needs an explicit shipping layout"),
        (facts["mapping_mode"] == "yarn", "Yarn sources need verified named/official mappings and per-use checks"),
        (facts["mixin_declarations"], "Mixin targets/refmaps need route-specific native checks"),
        (facts["has_access_widener"], "access widener/class tweaker needs namespace and member validation"),
        (set(facts["dependencies"]) - {"fabricloader", "minecraft", "java"}, "additional dependencies need pinned target compatibility"),
        (set(facts["entrypoint_kinds"]) - set(ENTRYPOINT_API), "unsupported entrypoint kinds need a loader/API-specific adapter"),
    ]:
        if flag:
            reasons.append(detail)
    if shape(decode(tree, BUILD)) != shape(build_template(facts["minecraft"])):
        reasons.append("unreviewed Gradle build shape")
    if SETTINGS not in tree or shape(decode(tree, SETTINGS)) != shape(settings_template(facts["mod"])):
        reasons.append("unreviewed Gradle settings layout")
    return reasons


def prepare(tree, target: str, lock_raw: bytes):
    facts = inspect(tree)
    source = facts["minecraft"]
    require(HOPS.get(source) == target, f"no direct Fabric route for {source} -> {target}")
    targets, lock_sha = pin_lock(lock_raw)
    reasons = blockers(tree, facts)
    require(not reasons, "; ".join(reasons))
    lock = targets[target]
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
    require(set(raw_prop) == expected, "build properties outside the reviewed minimal Loom shape")
    require(all(PIN.fullmatch(raw_prop[k]) for k in ("loader_version", "loom_version")),
            "source Loader/Loom must be exact release property literals")
    require(re.fullmatch(r"[A-Za-z][A-Za-z0-9_.-]*", raw_prop["maven_group"]) and
            re.fullmatch(r"[0-9][A-Za-z0-9.+_-]*", raw_prop["mod_version"]), "invalid group/version")
    wrapper_jar = "gradle/wrapper/gradle-wrapper.jar"
    require(wrapper_jar in tree and digest(tree[wrapper_jar].contents) == lock["wrapper_jar_sha256"],
            "existing wrapper JAR is not reviewed for this target lock")

    doc = json_object(tree[MOD_FILE].contents, MOD_FILE)
    require(set(doc) <= {"schemaVersion", "id", "version", "name", "description", "authors", "contact",
                         "license", "icon", "environment", "entrypoints", "depends"}, "unreviewed Fabric metadata fields")
    require(doc.get("environment", "*") in ("*", "server") and doc.get("version") == raw_prop["mod_version"],
            "only literal version and common or dedicated-server environment are supported")
    depends = doc.get("depends")
    expected_depends = {"minecraft": source, "fabricloader": ">=" + raw_prop["loader_version"], "java": ">=" + str(JAVA[source])}
    require(depends == expected_depends, "source manifest dependencies need exact version and matching Java/loader")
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
        entrypoint = "src/main/java/" + class_name.replace(".", "/") + ".java"
        require(entrypoint not in entrypoint_paths, "one Java owner cannot stand for several initializer kinds")
        entrypoint_paths.add(entrypoint)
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

    allowed = {BUILD, SETTINGS, PROPERTIES, WRAPPER, wrapper_jar, "gradlew", "gradlew.bat", MOD_FILE,
               "LICENSE", "LICENSE.md", "README.md", ".gitignore", ".gitattributes"} | entrypoint_paths
    if "icon" in doc:
        icon = doc["icon"]
        require(isinstance(icon, str) and re.fullmatch(r"assets/[a-z0-9_-]+(?:/[a-z0-9_/-]+)?\.png", icon)
                and all(icon.split("/")), "unreviewed metadata icon")
        packaged = "src/main/resources/" + icon
        require(packaged in tree, "declared metadata icon missing from packaged resources")
        allowed.add(packaged)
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
    doc["depends"] = {"minecraft": target, "fabricloader": ">=" + lock["loader"], "java": ">=" + str(JAVA[target])}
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
    replacement = {BUILD: build_template(target).encode(), MOD_FILE: render_json(doc),
                   PROPERTIES: props_text.encode(), WRAPPER: wrapper.encode()}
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
