"""Closed, non-executing projection of a single-project Yarn Gradle build.

Only the SDK, Java release, pinned mod coordinates and removed conventions are
rewritten. Preserve the authored archive roles, exclusions, publication and
resource semantics. A source projection is NOT a resolved target task graph.
"""
from __future__ import annotations

from io import BytesIO
from pathlib import Path
import re
from zipfile import ZipFile

from .qualified_h1 import SOURCE, TARGET, checked_bytes
from .qualified_layout import _ARCHIVES, _apply
from .route import (BUILD, MOD_ID, PROPERTIES, REMAP, ROOT_ADDITION, SETTINGS, WRAPPER,
                    Entry, _CONVENTION_TOKENS, decode, digest, inspect, json_object,
                    packaged_license, packaged_metadata, pin_lock, properties, require,
                    reviewed_primary_archive, settings_policy, shape, source_layout)
from fabric_sdk_preflight import evaluate

JAR = "gradle/wrapper/gradle-wrapper.jar"
POLICY = "game-suffix-archive-license"
STABLE = re.compile(r"[0-9]+(?:\.[0-9]+)+(?:\+[0-9A-Za-z][0-9A-Za-z.-]*)?")
MAVEN = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,125}")
PROPERTY = re.compile(r"\$\{(?:project\.)?([a-z][a-z0-9_]*_version)\}")
MOD_DEP = re.compile(
    r'(modImplementation|modRuntimeOnly|modCompileOnly|modApi|include)\s*(\(?)[ \t]*'
    r'"([A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:([^":\\ ]+))"[ \t]*(\)?)[ \t]*(\{?)')
PLATFORM = (
    'minecraft "com.mojang:minecraft:${project.minecraft_version}"',
    'mappings "net.fabricmc:yarn:${project.yarn_mappings}:v2"',
    'modImplementation "net.fabricmc:fabric-loader:${project.loader_version}"',
)
PLUGIN = re.compile(r"""id\s+(['"])fabric-loom\1\s+version\s+(['"])(\d+\.\d+(?:\.\d+)?(?:-SNAPSHOT)?)\2""")
ROOTS = {"plugins", "repositories", "dependencies", "processResources", "java", "jar", "artifacts", "publishing"}
API_PATH = re.compile(r'include "((?:[a-zA-Z_][a-zA-Z0-9_]*/)+)\*\*"')


def _path(item, root):
    require(isinstance(item, dict) and set(item) == {"path", "sha256"} and
            isinstance(item["path"], str) and isinstance(item["sha256"], str), "expected an external pin")
    path = Path(item["path"])
    require("\0" not in item["path"] and path.is_absolute() and path.resolve(strict=True) == path and
            not path.is_relative_to(root),
            "build inputs must be canonical and external")
    return path


def _member(archive, name):
    rows = [r for r in archive.infolist() if r.filename == name]
    require(len(rows) == 1 and not rows[0].flag_bits & 1 and 0 < rows[0].file_size <= 1024**2,
            f"missing or ambiguous build input: {name}")
    return archive.read(rows[0])


def _module(item, path, version, name, group, sha, root):
    metadata = json_object(checked_bytes(_path(item, root), item["sha256"], root, 1024**2), "module")
    component = metadata.get("component")
    require(isinstance(component, dict) and [component.get(k) for k in ("group", "module", "version")] ==
            [group, name, version] and isinstance(metadata.get("variants"), list), "module identity mismatch")
    uses = set()
    for row in metadata["variants"]:
        require(isinstance(row, dict) and isinstance(row.get("attributes"), dict), "bad module variant")
        attrs = row["attributes"]
        use = attrs.get("org.gradle.usage")
        if (attrs.get("org.gradle.category") != "library" or
                attrs.get("org.gradle.dependency.bundling") != "external" or
                use not in ("java-api", "java-runtime")):
            continue
        files = row.get("files")
        require(use not in uses and attrs.get("org.gradle.libraryelements") == "jar" and
                type(attrs.get("org.gradle.jvm.version")) is int and attrs["org.gradle.jvm.version"] <= 21 and
                isinstance(files, list) and len(files) == 1 and isinstance(files[0], dict) and
                files[0].get("name") == files[0].get("url") == path.name and files[0].get("sha256") == sha,
                "inconsistent or ambiguous module artifact")
        uses.add(use)
    require(uses == {"java-api", "java-runtime"}, "missing module API or runtime artifact")


def _pinned_mod(row, root, budget):
    require(isinstance(row, dict) and set(row) - {"module"} == {"file", "gav"} and
            isinstance(row["gav"], str) and row["gav"].count(":") == 2, "expected one pinned mod")
    group, name, version = row["gav"].split(":")
    require(MAVEN.fullmatch(group) and MAVEN.fullmatch(name) and ".." not in group and not group.endswith(".")
            and len(version) <= 128 and STABLE.fullmatch(version) and not version.lower().endswith("snapshot"),
            "unstable or dynamic mod coordinate")
    path = _path(row["file"], root)
    sha = row["file"]["sha256"]
    require(path.name.endswith(".jar"), "expected a Fabric mod JAR")
    if "module" in row:
        _module(row["module"], path, version, name, group, sha, root)
    else:
        require(path.name == f"{name}-{version}.jar", "classifier or artifact name requires pinned module metadata")
    raw = checked_bytes(path, sha, root, min(64 * 1024**2, budget))
    with ZipFile(BytesIO(raw)) as z:
        meta = json_object(_member(z, "fabric.mod.json"), "dependency mod descriptor")
    mod = meta.get("id")
    require(isinstance(mod, str) and MOD_ID.fullmatch(mod) and type(meta.get("schemaVersion")) is int and
            meta["schemaVersion"] == 1 and meta.get("version") == version, "dependency id/version mismatch")
    return (group, name, version), mod, len(raw)


def _dependencies(rows, root):
    require(isinstance(rows, list) and len(rows) <= 48, "expected a bounded pinned dependency list")
    result, ids, budget = {}, set(), 256 * 1024**2
    for pair in rows:
        require(isinstance(pair, dict) and set(pair) == {"before", "after"}, "supply both mod coordinates")
        old, original, used = _pinned_mod(pair["before"], root, budget)
        budget -= used
        new, target, used = _pinned_mod(pair["after"], root, budget)
        budget -= used
        game_token = r"(?<![0-9.])" + re.escape(SOURCE) + r"(?![0-9.])"
        require(old[:2] not in result and original not in ids and original == target and old[0] == new[0] and
                new[1] == re.sub(game_token, TARGET, old[1]) and SOURCE not in new[1] and
                (old[0], old[1]) != ("net.fabricmc", "fabric-loader"), "ambiguous or unrelated dependency pair")
        ids.add(original)
        result[old[:2]] = (old[2], new, original, pair["before"]["file"]["sha256"], pair["after"]["file"]["sha256"])
    return result


def _sdk(refs, raw, root, tree):
    require(isinstance(refs, dict) and set(refs) == {"distribution", "marker", "implementation", "dependencies"},
            "expected an authenticated Yarn build profile")
    target = pin_lock(raw)[0][TARGET]
    require(JAR in tree and digest(tree[JAR].contents) == target["wrapper_jar_sha256"] and
            isinstance(refs["distribution"], dict) and
            target["gradle_sha256"] == refs["distribution"].get("sha256"), "wrapper or distribution differs from SDK")
    marker, implementation = refs["marker"], refs["implementation"]
    report = evaluate(raw, _path(refs["distribution"], root), _path(marker, root), marker["sha256"])
    path = _path(implementation, root)
    require(path.name == f"fabric-loom-{target['loom']}.jar", "unexpected plugin implementation")
    raw_loom = checked_bytes(path, implementation["sha256"], root, 64 * 1024**2)
    with ZipFile(BytesIO(raw_loom)) as z:
        role = _member(z, f"META-INF/gradle-plugins/{REMAP}.properties")
        require(role.strip() == b"implementation-class=net.fabricmc.loom.LoomRemapGradlePlugin" and
                "net/fabricmc/loom/LoomRemapGradlePlugin.class" in z.namelist(), "plugin role mismatch")
    report["inputs"]["loom_implementation"].update(state="MATCHES_EXTERNAL_PIN_AND_ROLE", sha256=digest(raw_loom))
    return target, report


def _lines(text):
    require(len(text) <= 128 * 1024 and text.isascii() and not re.search(r"[^ -~\t\r\n]|\\|\r(?!\n)", text),
            "unsupported Gradle script characters")
    offset = 0
    for raw in text.splitlines(keepends=True):
        toks = [t for t in _CONVENTION_TOKENS.finditer(raw) if t.lastgroup not in {"space", "comment"}]
        if toks:
            code = raw[toks[0].start():toks[-1].end()]
            require(not any(t.group() in {"'", '"', "/", "\\", ";"} for t in toks) and
                    not re.search(r"""'''|"{3}""", code), "unsupported Gradle lexeme")
            yield code, offset + toks[0].start()
        offset += len(raw)


def _properties(tree, updates, base):
    result = []
    source = decode(tree, PROPERTIES)
    require(source.isascii() and "\\" not in source and not re.search(r"[^ -~\t\r\n]|\r(?!\n)", source),
            "unsupported Java property syntax")
    known = {"archives_base_name", "maven_group", "mod_version", "org.gradle.parallel", "org.gradle.jvmargs"}
    required = {"archives_base_name", "maven_group", "mod_version"} | updates.keys()
    require(required <= base.keys() <= known | updates.keys() and
            base.get("org.gradle.parallel", "false") in ("true", "false") and
            re.fullmatch(r"-Xmx[1-9][0-9]*[mgMG]", base.get("org.gradle.jvmargs", "-Xmx1G")) and
            MAVEN.fullmatch(base.get("maven_group", "")), "unknown or unbound project properties")
    for line in source.splitlines(keepends=True):
        key = line.partition("=")[0].strip()
        if key in updates:
            start = line.index("=", 0) + 1
            i = line.index(base[key], start)
            line = line[:i] + updates[key] + line[i + len(base[key]):]
        result.append(line)
    return "".join(result).encode("ascii")


def _wrapper(tree, sdk):
    text = decode(tree, WRAPPER)
    required = {"distributionBase": "GRADLE_USER_HOME", "distributionPath": "wrapper/dists",
                "zipStoreBase": "GRADLE_USER_HOME", "zipStorePath": "wrapper/dists"}
    have = {}
    result = []
    require(text.isascii() and not re.search(r"[^ -~\t\r\n]|\r(?!\n)", text), "unsupported wrapper characters")
    for line in text.splitlines(keepends=True):
        plain = line.rstrip("\r\n")
        key, sep, arg = plain.partition("=")
        require(sep and key not in have, "ambiguous wrapper configuration")
        have[key] = arg
        if key == "distributionUrl":
            require(re.fullmatch(r"https\\://services\.gradle\.org/distributions/gradle-8\.\d+(?:\.\d+)?-bin\.zip", arg),
                    "unsupported Gradle wrapper distribution")
            line = line.replace(arg, f"https\\://services.gradle.org/distributions/gradle-{sdk['gradle']}-bin.zip")
        elif key == "distributionSha256Sum":
            require(re.fullmatch("[a-f0-9]{64}", arg), "malformed source distribution checksum")
            line = line.replace(arg, sdk["gradle_sha256"])
        elif key == "networkTimeout":
            require(re.fullmatch(r"[1-9][0-9]{2,5}", arg), "unsupported Gradle wrapper timeout")
        elif key == "validateDistributionUrl":
            require(arg == "true", "disabled distribution validation")
        else:
            require(required.get(key) == arg, "unexpected wrapper property")
        result.append(line)
    require(have.keys() >= required.keys() | {"distributionUrl"}, "incomplete Gradle wrapper")
    if "distributionSha256Sum" not in have:
        sep = "\r\n" if "\r\n" in text else "\n"
        result.append(("" if text.endswith("\n") else sep) + "distributionSha256Sum=" + sdk["gradle_sha256"] + sep)
    return "".join(result).encode("ascii")


class _Build:
    """Parse complete statements, not substrings of arbitrary executable Groovy."""

    def __init__(self, tree, sdk, pins, mappings):
        self.source = decode(tree, BUILD)
        self.props = properties(tree)
        require(self.props.get("yarn_mappings") == mappings[SOURCE][0], "unexpected authored mapping pin")
        self.sdk, self.pins = sdk, pins
        self.rows = list(_lines(self.source))
        self.at = 0
        self.edits, self.dependencies = [], []
        self.updates = {"minecraft_version": TARGET, "yarn_mappings": mappings[TARGET][0],
                        "loader_version": sdk["loader"]}
        self.owners = set(self.updates) | {"mod_version"}
        self.roles = set()
        self.names = set()
        self.uses = set()
        self.api = None

    def pop(self):
        require(self.at < len(self.rows), "incomplete Gradle statement list")
        value = self.rows[self.at]
        self.at += 1
        return value

    def is_next(self, pattern):
        return self.at < len(self.rows) and shape(self.rows[self.at][0]) == shape(pattern)

    def expect(self, *patterns):
        for pattern in patterns:
            require(self.is_next(pattern), f"expected a single supported Gradle statement: {pattern}")
            self.pop()

    def edit(self, line, old, new):
        code, pos = line
        require(code.count(old) == 1, "ambiguous build span")
        i = pos + code.index(old)
        self.edits.append((i, i + len(old), new))

    def plugins(self):
        line = self.pop()
        plugin = PLUGIN.fullmatch(line[0])
        require(plugin, "expected a literal Fabric Loom plugin")
        self.edit(line, "fabric-loom", REMAP)
        self.edit(line, plugin[3], self.sdk["loom"])
        self.expect("id 'maven-publish'", "}")

    def repositories(self):
        while not self.is_next("}"):
            code = self.pop()[0]
            require(re.fullmatch(r'maven\s*\{\s*url\s+"https://[A-Za-z0-9.-]+(?:/[A-Za-z0-9_.-]*)*"\s*}', code)
                    or shape(code) == shape("mavenCentral()"), "unreviewed repository declaration")
        self.expect("}")

    def dependency(self):
        line = self.pop()
        match = MOD_DEP.fullmatch(line[0])
        require(match and bool(match[2]) == bool(match[5]), "unreviewed dependency statement")
        role, literal = match[1], match[3]
        group, name, version = literal.split(":")
        key = (group, name)
        require(key in self.pins and (role, key) not in self.roles, "missing pin or duplicate dependency role")
        old, new, mod, before, after = self.pins[key]
        prop = PROPERTY.fullmatch(version)
        if prop:
            symbol = prop[1]
            require(symbol not in self.owners and self.props.get(symbol) == old or
                    (symbol, key) in self.uses, "unbound or shared dependency version property")
            self.owners.add(symbol)
            self.uses.add((symbol, key))
            self.updates[symbol] = new[2]
        else:
            require(old == version, "authored dependency version differs from the selected source")
        updated = ":".join((new[0], new[1], version if prop else new[2]))
        if updated != literal:
            self.edit(line, literal, updated)
        excludes = []
        if match[6]:
            require(role != "include" and match[2], "unreviewed exclusion scope")
            while not self.is_next("}"):
                rule = re.fullmatch(r'exclude\(\s*group:\s*"([A-Za-z0-9_.-]+)"\s*\)', self.pop()[0])
                require(rule and rule[1] not in excludes, "ambiguous dependency exclusion")
                excludes.append(rule[1])
            self.expect("}")
        self.roles.add((role, key))
        self.names.add(key)
        self.dependencies.append({"role": role, "before": ":".join((*key, old)), "after": ":".join(new),
                                  "id": mod, "before_sha256": before, "after_sha256": after, "exclude": excludes})

    def deps(self):
        remaining = list(PLATFORM)
        while not self.is_next("}"):
            for pattern in remaining:
                if self.is_next(pattern):
                    self.pop()
                    remaining.remove(pattern)
                    break
            else:
                self.dependency()
        self.expect("}")
        require(not remaining and self.names == self.pins.keys(), "missing platform role or unused mod pin")

    def process(self, opening, refmap):
        self.expect('inputs.property "version", semver_version', 'filesMatching("fabric.mod.json") {',
                    'expand "version": semver_version', "}", "}")
        if refmap:
            newline = "\r\n" if "\r\n" in self.source else "\n"
            block = ("loom {", "    mixin {", "        useLegacyMixinAp.set(true)",
                     f'        defaultRefmapName.set("{refmap}")', "    }", "}", "", opening[0])
            self.edit(opening, opening[0], newline.join(block))

    def api_archive(self, declaration):
        task = re.fullmatch(r"task\s+([A-Za-z][A-Za-z0-9_]*Jar)\(type:\s*Jar,\s*dependsOn:\s*classes\)\s*\{", declaration)
        require(task and task[1] not in {"sourcesJar", "remapJar", "remapSourcesJar", "javadocJar", "shadowJar"},
                "unknown auxiliary Jar task")
        classifier = re.fullmatch(r'archiveClassifier\.set\s+"([a-z][a-z0-9_-]*)"', self.pop()[0])
        require(classifier and classifier[1] not in {"dev", "sources"}, "ambiguous Jar classifier")
        self.expect("from sourceSets.main.output")
        include = API_PATH.fullmatch(self.pop()[0])
        require(include, "unreviewed API Jar include")
        self.api = {"task": task[1], "classifier": classifier[1], "include": include[1] + "**"}
        self.expect("}")

    def publish(self):
        require(self.api, "missing auxiliary Jar before publication")
        self.expect("publications {", "mavenJava(MavenPublication) {", "groupId = group")
        require(self.is_next("artifactId = archivesBaseName"), "publication archive binding")
        self.edit(self.pop(), "archivesBaseName", _ARCHIVES + ".get()")
        self.expect("artifact(remapJar) {", "builtBy remapJar", "}", "artifact(sourcesJar) {",
                    "builtBy remapSourcesJar", "}", f"artifact({self.api['task']})", "}", "}")
        if self.is_next("repositories {"):
            self.expect("repositories {", "maven {",
                        'url = project.findProperty("maven.url") ?: System.getenv("MAVEN_URL")',
                        "credentials {",
                        'username = project.findProperty("maven.user") ?: System.getenv("MAVEN_USER")',
                        'password = project.findProperty("maven.password") ?: System.getenv("MAVEN_PASSWORD")',
                        "}", "}", "}")
        self.expect("}")

    def project(self, refmap):
        self.expect("plugins {")
        self.plugins()
        for attr in ("sourceCompatibility", "targetCompatibility"):
            require(self.is_next(f"{attr} = JavaVersion.VERSION_17"), "missing source/target Java 17 binding")
            line = self.pop()
            self.edit(line, attr, "java." + attr)
            self.edit(line, "VERSION_17", "VERSION_21")
        self.expect("group = project.maven_group")
        require(self.is_next("archivesBaseName = project.archives_base_name"), "missing base archive assignment")
        line = self.pop()
        self.edit(line, line[0], _ARCHIVES + ".set(project.archives_base_name)")
        self.expect('version = "mc" + project.minecraft_version + "-" + project.mod_version',
                    'def semver_version = project.mod_version + "+mc" + project.minecraft_version')
        while self.at < len(self.rows) and ROOT_ADDITION.fullmatch(self.rows[self.at][0]):
            self.pop()
        required = (ROOTS - {"plugins"}) | {"compile", "classifier"}
        while self.at < len(self.rows):
            opening = self.pop()
            code = opening[0]
            role = "classifier" if code.startswith("task ") else next(
                (k for k in ROOTS if shape(code) == [k, "{"]), "compile")
            require(role in required, "duplicate or unrecognized Gradle block")
            required.remove(role)
            if role == "repositories":
                self.repositories()
            elif role == "dependencies":
                self.deps()
            elif role == "processResources":
                self.process(opening, refmap)
            elif role == "java":
                self.expect("withSourcesJar()", "}")
            elif role == "compile":
                require(shape(code) == shape("tasks.withType(JavaCompile).configureEach {"), "unknown Java task")
                self.expect('it.options.encoding = "UTF-8"')
                require(self.is_next("it.options.release = 17"), "missing Java release assignment")
                self.edit(self.pop(), "17", "21")
                self.expect("}")
            elif role == "classifier":
                self.api_archive(code)
            elif role == "jar":
                self.expect('from("LICENSE") {')
                require(self.is_next('rename { "${it}_${project.archivesBaseName}" }'), "license rename binding")
                self.edit(self.pop(), "project.archivesBaseName", _ARCHIVES + ".get()")
                self.expect("}", "}")
            elif role == "artifacts":
                require(self.api and "java" not in required, "archive tasks not yet bound")
                self.expect("archives sourcesJar", "archives " + self.api["task"], "}")
            elif role == "publishing":
                self.publish()
        require(not required, "incomplete Gradle graph declarations")
        return _apply(self.source, self.edits)


def _refmap(tree, facts, layout):
    if not facts["mixin_declarations"]:
        return None
    name = facts["mod"] + "-refmap.json"
    require(not layout.files(tree, "resources", name), "authored resource collides with refmap")
    for item in facts["mixin_declarations"]:
        key = item if isinstance(item, str) else item["config"]
        matches = layout.files(tree, "resources", key)
        require(len(matches) == 1 and "refmap" not in json_object(tree[matches[0]].contents, key),
                "do not overwrite existing refmap bindings")
    return name


def project(tree, root, lock, refs, mappings):
    """Called only after validated Yarn input, registrations and attributed passes."""
    sdk, preflight = _sdk(refs, lock, root, tree)
    facts = inspect(tree)
    layout = source_layout(decode(tree, BUILD))
    require(facts["minecraft"] == SOURCE and facts["mapping_mode"] == "yarn" and not layout.ambiguous and
            settings_policy(tree, facts["mod"]) and not any(
                p.startswith(("buildSrc/", "build-logic/", "gradle/init.d/")) or
                p.endswith((".gradle", ".gradle.kts", ".versions.toml")) and p not in (BUILD, SETTINGS)
                for p in tree), "unreviewed build ownership")
    refmap = _refmap(tree, facts, layout)
    build = _Build(tree, sdk, _dependencies(refs["dependencies"], root), mappings)
    edits = {BUILD: build.project(refmap), WRAPPER: _wrapper(tree, sdk),
             PROPERTIES: _properties(tree, build.updates, build.props)}
    output = {p: Entry(raw, tree[p].mode) for p, raw in edits.items()}
    result = tree | output
    after = inspect(result)
    props = properties(result)
    target_layout = source_layout(decode(result, BUILD))
    require(props == build.props | build.updates and facts["mod"] == after["mod"] and
            after["minecraft"] == TARGET and after["loom_plugin"] == REMAP and after["mapping_mode"] == "yarn" and
            not target_layout.ambiguous and layout.java == target_layout.java and layout.resources == target_layout.resources,
            "staged platform or source root mismatch")
    descriptor = after["metadata"]
    raw = result[descriptor].contents
    metadata = packaged_metadata(json_object(raw, descriptor), raw, descriptor, props, POLICY)
    license_files = packaged_license(result, target_layout, props, POLICY)
    return output, {
        "rule": "fabric-yarn-single-project-archives.v1", "status": "DECLARATIONS_PROJECTED",
        "preflight": preflight, "wrapper_jar_sha256": sdk["wrapper_jar_sha256"],
        "loader": sdk["loader"], "mappings": props["yarn_mappings"], "release": 21,
        "dependency_roles": build.dependencies,
        "mixin_ap": {"refmap": refmap, "explicit_legacy_ap": refmap is not None},
        "resource_version": metadata["version"], "authored_descriptor_predicates": "UNCHANGED",
        "authored_pack_metadata": "UNCHANGED", "license_members": sorted(license_files),
        "projected_primary_name": reviewed_primary_archive(props, POLICY), "primary_task": "remapJar",
        "auxiliary": build.api, "sources_built_by": "remapSourcesJar",
        "publication": "AUTHORED_DECLARATIONS_ONLY", "actual_variants": "NOT_RESOLVED",
        "task_graph": "NOT_VERIFIED", "archive": "NOT_BUILT",
    }
