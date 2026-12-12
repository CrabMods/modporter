#!/usr/bin/env python3
"""Offline Fabric H1 independent build. Not a Loom task, handoff or acceptance.

Consumes an operator-pinned *existing* projection and its originals, never an
arbitrary upstream archive. The independent recipe reproduces only the
declared compile/resource roles; the actual Gradle graph remains separate.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile
import zlib

from fabric.qualified_h1 import (MAX_PROFILE, PROFILE, TARGET, Compiler, _code_identity, _project_files,
                                 _source_groups, checked_bytes, profile_inputs)
from fabric.qualified_layout import _lex, _section
from fabric.route import (Entry, MOD_ID, RECEIPT, Refused, decode, digest, inspect, json_object,
                          pin_lock, properties, render_json, require, scan, shape, tree_digest)
from fabric_port import publish, write_tree

SOURCE = Path(__file__).resolve()
TOOL = SOURCE.parent / "fabric/independent/IndependentH1.java"
RECIPE = "fabric-independent-intermediary.v1"
LABEL = "INDEPENDENT_INTERMEDIARY_ONLY"
PROJECTION = "fabric-qualified-h1-projection.v1"
RECORD = "independent-build.json"
PROTECTED = {"loom_primary": "NOT_RUN", "effective_gradle_graph": "NOT_VERIFIED",
             "handoff": "NOT_ADMITTED", "linux_candidate": "NOT_RUN", "linux_headless": "NOT_RUN"}
# No processor discovery on the mod/game classpath. All executable inputs
# below are from the named tool's publisher, not user-provided custom plugins.
PINS = {
    "mapping_io": "cf137c7f9049a8d4c0ada8e765180462bf1cda42172300821229ac2d46b6548c",  # 0.8.0
    "tiny_remapper": "32fdef3f97d1fac16fcdab81f965e2fd0886e7dd1477bfd5db4737d3ec85bb34",  # 0.12.0-fat
    "extensions": "23a8ffb25038ba5ddeee30182eb17144e89b9cc5a72c25a9486d0030f9aa4ca6",  # 0.6.0
    "intermediary": "e8bd6a4c39e235ee2dc73063558610775c72a2572fa0c6b32915b149074012a6",  # 1.21.1 v2
    "client": "499f6897d1837516680f3114072d8106e11c9adcd933fe5cf051b551089b0c99",
    "client_mappings": "140c47931cccc8fc9e4c22d7603e2d714d1a953a146f51ea7397d95c955536ec",
    "common_mixin": "ca15a907e4d1f6b38cefed51d7df96a83347dcfb0bc8ced53111519e991d887d",  # 0.8.5
    "common_asm": "1263369b59e29c943918de11d6d6152e2ec6085ce63e5710516f8c67d368e4bc",  # 9.3
    "common_asm_tree": "ae629c2609f39681ef8d140a42a23800464a94f2d23e36d8f25cd10d5e4caff4",
}
LOADER = "ea300b841949a290641db8c137e3da205462a089a7472d8f1657179fd23bcf4a"  # 0.18.4
MIXIN = "e7889fcd185e4199052dcbcf0fe2128581cbf8630aea7feb37429667b1ba49a9"
PROCESSORS = ("org.spongepowered.tools.obfuscation.MixinObfuscationProcessorInjection",
              "org.spongepowered.tools.obfuscation.MixinObfuscationProcessorTargets")
MAPPING_PIN = "727c1e710146c543e28eb28561cd24689a641fe151adb7697498b186cc7b1c55"
VERSION = re.compile(r"[0-9A-Za-z][0-9A-Za-z_.+-]{0,79}")
SAFE = re.compile(r"[A-Za-z0-9_+$.-]+(?:/[A-Za-z0-9_+$.-]+)*")
FILE = 0o644


def expect_shape(text, fragment, role):
    tokens = shape(text)
    required = shape(fragment)
    positions = [i for i in range(len(tokens)) if tokens[i:i+len(required)] == required]
    require(len(positions) == 1, "ambiguous or missing authored "+role)


def reviewed_classpaths(shared_script, loader_script, convention, shared, access, impl):
    """No missing mod/API dependencies hidden behind an unrelated valid mapping."""
    def deps(script, role):
        rows = _lex(script, role, inspect_bindings=False)
        _, body = _section(rows, "dependencies {", "unreviewed-build", role)
        # The reviewed Mixin/ASM/Guava inputs are for specific compile roles.
        # JUnit test-only declarations are not part of this independent recipe.
        return tuple(row.atoms for row in body if not (
            role == "shared" and row.atoms[0] == "testImplementation" and
            row.atoms[-1] != "{" and not {"{", "}", ";"}.intersection(row.atoms)))

    def signatures(*statements):
        return tuple(tuple(shape(line)) for line in statements)

    require(deps(shared_script, "shared") == signatures(
        "compileOnly group: 'org.spongepowered', name: 'mixin', version: '0.8.5'",
        "implementation group: 'org.ow2.asm', name: 'asm-tree', version: '9.3'",
        access+"CompileOnly group: 'com.google.guava', name: 'guava', version: '31.0.1-jre'"),
        "unreviewed shared classpath")
    require(deps(loader_script, "loader") == signatures(
        "minecraft group: 'com.mojang', name: 'minecraft', version: minecraft_version",
        "mappings loom.layered() {",
        "modImplementation group: 'net.fabricmc', name: 'fabric-loader', version: fabric_loader_version"),
        "unreviewed loader classpath")
    require(deps(convention, "convention") == signatures(
        f'implementation project(":{shared}")',
        f'runtimeOnly files(project(":{shared}").sourceSets.{impl}.java.outputDir)'),
        "unreviewed loader convention classpath")
    selectors = ("from", "rename", "filesMatching", "into", "processResources", "dependencies")
    unsupported = {"eachFile", "filesNotMatching", "filter", "exclude", "relocate", "shadowJar",
                   "duplicatesStrategy", "zipTree", "appendix", "include", "fileTree", "afterEvaluate",
                   "archiveClassifier", "withSourcesJar", "setSrcDirs", "setFrom", "configurations"}
    # The optional loader custom.gradle branch has already been proven inert.
    # The second processResources token in the convention is a dependency edge.
    for script, expected in (
            (shared_script, (1, 1, 1, 1, 1, 1)),
            (loader_script, (int("apply" in shape(loader_script)), 0, 2, 0, 1, 1)),
            (convention, (2, 0, 0, 0, 2, 1))):
        tokens = shape(script)
        require(not unsupported.intersection(tokens) and
                tuple(tokens.count(name) for name in selectors) == expected,
                "unreviewed additional packaging or classpath")
    require(not {"doFirst", "doLast"}.intersection(shape(shared_script) + shape(loader_script)) and
            all(shape(convention).count(name) <= 1 for name in ("doFirst", "doLast")),
            "unreviewed extra task mutation")


def reviewed_intent(source, target, doc, owners):
    """Cross-check the approved site against the exact original and replacement bytes."""
    affected = doc.get("affected_sources")
    require(type(doc.get("schema")) is int and doc["schema"] == 1 and
            doc.get("rule") == "fabric.normalized-record-pool.v1" and
            doc.get("selected_behavior") == "pool-normalized-variant-in-shared-canonical-constructor" and
            isinstance(affected, dict) and affected and all(
                p in source and digest(source[p].contents) == pin for p, pin in affected.items()),
            "stale or incompatible source review")
    site = doc["site"].rsplit(".", 1)[0]
    matches = [p for p in affected if p.endswith("/src/main/java/"+site+".java")]
    require(site in owners and len(matches) == 1 and matches[0] in target and
            affected[matches[0]] != doc["replacement_sha256"] == digest(target[matches[0]].contents),
            "reviewed replacement is absent or not active")


def inventory(source, target, lock, config):
    """Derive selected owners from source. Never resolve Gradle using project scripts."""
    changes, layout, graph, aux, _, _, members = _project_files(source, lock, config)
    require(all(target.get(p) == row for p, row in changes.items()), "unexpected projected build script")
    module = inspect(source)["gradle_project_ownership"]
    child = module["fabric_project"][1:]
    shared = graph["shared_project"][1:]
    shared_build = decode(source, shared+"/build.gradle")
    child_build = decode(source, module["build_script"])
    convention = decode(source, graph["convention_script"])
    loader = properties(target)
    version, owner = loader.get("mod_version", ""), loader.get("mod_id", "")
    require(VERSION.fullmatch(version) and MOD_ID.fullmatch(owner) and
            re.fullmatch("[A-Za-z][A-Za-z0-9_]+", child), "unsupported archive coordinates")
    require(loader["minecraft_version"] == TARGET and loader["fabric_loader_version"] == "0.18.4",
            "incorrect target SDK")
    access = aux["access"][0].split("/")[2]
    reviewed_classpaths(shared_build, child_build, convention, shared, access, layout["source_set"])
    expect_shape(shared_build, """
        processResources {
            def buildProps = project.properties.clone()
            filesMatching(['pack.mcmeta']) { expand buildProps }
            into('PREFIX') {
                from sourceSets.PREFIX.output
                rename { String filename -> filename + "_manual" }
            }
        }""".replace("PREFIX", access), "access resource relocation")
    expect_shape(child_build, """
        def versionReplacements = ["version": mod_version]
        processResources {
            inputs.properties(versionReplacements)
            filesMatching("fabric.mod.json") { expand versionReplacements }
        }""", "version expansion")
    expect_shape(convention, """
        String makeVersionSuffix() {
            if (System.getenv("GITHUB_ACTIONS") != null) {
                return "-GH"+System.getenv("GITHUB_RUN_NUMBER");
            } else { return ""; }
        }
        archivesBaseName = "${mod_id}-${mod_version}${makeVersionSuffix()}-" + project.name.toLowerCase()
        jar {
            manifest {
                attributes([
                    'Specification-Title': mod_name, 'Specification-Vendor': mod_author,
                    'Specification-Version': mod_version, 'Implementation-Title': project.name,
                    'Implementation-Version': mod_version, 'Implementation-Vendor': mod_author,
                    'Implementation-Timestamp': new Date().format("yyyy-MM-dd'T'HH:mm:ssZ"),
                    'Timestampe': System.currentTimeMillis(),
                    'Built-On-Java': "${System.getProperty('java.vm.version')} (${System.getProperty('java.vm.vendor')})",
                    'Build-On-Minecraft': minecraft_version
                ])
            }
        }""", "normal archive and manifest")
    # A separate producer must not silently treat arbitrary filters as a
    # straight resource copy. Review new transform shapes before adding them.
    def blocks(script, name):
        rows = _lex(script, "independent build", inspect_bindings=False)
        return sum(not r.path and r.atoms == (name, "{") for r in rows)
    require(blocks(shared_build, "processResources") == blocks(child_build, "processResources") == 1 and
            blocks(convention, "jar") == 2 and blocks(child_build, "jar") == 1,
            "unreviewed copy, filter or archive")
    require("GITHUB_ACTIONS" not in os.environ,
            "independent archives currently support the non-CI authored archive expression only")
    main = _source_groups(target, graph["java_source_candidates"], "Fabric compile")
    common = [p for p in main if p.startswith(shared+"/")]
    require(common and len(main) > len(common), "missing shared or Fabric sources")
    stem = owner + "-" + version + "-" + child.lower()
    return {"stem":stem, "version":version, "owner":owner, "child":child, "shared":shared,
            "props":loader, "manual":access, "mixins":members,
            "resources":graph["resource_declaration_sources"],
            "roots":graph["resource_source_candidates"], "files":{"common":common, **aux, "fabric":main},
            "author_tasks": [layout[k] for k in ("explicit_compile_task", "development_archive_task",
                                                "primary_archive_task")]}


def verify_projection(source, target, document, profile, profile_pin, intent, sdk):
    require(document.get("kind") == PROJECTION and document.get("status") == "SOURCE_PROJECTION_ONLY"
            and document.get("from") == "fabric@1.20.1" and document.get("to") == "fabric@1.21.1"
            and document.get("artifact_build") == "NOT_RUN" and document.get("handoff") == "NOT_ADMITTED"
            and document.get("effective_target_graph") == "NOT_VERIFIED"
            and document.get("linux_candidate") == document.get("linux_headless") == "NOT_RUN",
            "expected an independent source-only projection, not a build or acceptance record")
    require(RECEIPT not in source and RECEIPT not in target and set(source) <= set(target),
            "missing source-owned files or foreign handoff receipt")
    require(profile.get("kind") == PROFILE and type(profile.get("schema")) is int and profile["schema"] == 1
            and profile.get("source_tree_sha256") == document.get("source_tree_sha256") == tree_digest(source)
            and profile.get("sdk_lock_sha256") == document.get("sdk_lock_sha256") == digest(sdk)
            and document.get("projected_tree_sha256") == tree_digest(target)
            and document.get("rules_sha256") == _code_identity() and document.get("profile_sha256") == profile_pin
            and document.get("review_sha256") == digest(intent), "stale source, projection, intent, SDK or rule digest")
    delta = [{"path":p, "after":digest(row.contents), "before":digest(source[p].contents) if p in source else None}
             for p, row in sorted(target.items()) if source.get(p) != row]
    require(delta == document.get("changes"), "unaccounted file in supplied projection")
    info = inventory(source, target, pin_lock(sdk)[0][TARGET], profile["model_config"])
    reviewed_intent(source, target, json_object(intent, "reviewed change"), info["mixins"])
    require(document["scheduled_tasks"] == info["author_tasks"], "mismatched author task selection")
    info["projected_names"] = document["javac_output_names_sha256"]
    info["projected_counts"] = document["javac_21_without_processors"]
    return info



def put(items, name, data):
    require(isinstance(name, str) and len(name) < 360 and SAFE.fullmatch(name)
            and not any(p in (".","..") or p.endswith(".") for p in name.split("/"))
            and name.casefold() not in (p.casefold() for p in items), f"duplicate or unsafe archive path: {name}")
    require(isinstance(data, bytes) and 0 < len(data) <= 8*1024**2, "empty or oversized archive entry")
    items[name] = data


def java_manifest(info, epoch, java):
    props = info["props"]
    when = datetime.fromtimestamp(epoch, timezone.utc)
    data = {"Manifest-Version":"1.0", "Specification-Title":props["mod_name"],
            "Specification-Vendor":props["mod_author"], "Specification-Version":info["version"],
            "Implementation-Title":info["child"], "Implementation-Version":info["version"],
            "Implementation-Vendor":props["mod_author"],
            "Implementation-Timestamp":when.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "Timestampe":str(epoch*1000), "Built-On-Java":java, "Build-On-Minecraft":TARGET,
            "ModPorter-Build":"independent-fabric-javac-ap-tiny", "ModPorter-Loom-Primary":"false",
            "ModPorter-Source-Date-Epoch":str(epoch),
            "Fabric-Loom-Mixin-Remap-Type":"mixin", "Fabric-Jar-Type":"classes",
            "Fabric-Mapping-Namespace":"intermediary", "Fabric-Minecraft-Version":TARGET,
            "Fabric-Tiny-Remapper-Version":"0.12.0", "Fabric-Mixin-Compile-Extensions-Version":"0.6.0",
            "Fabric-Mixin-Version":"0.17.0+mixin.0.8.7", "Fabric-Mixin-Group":"net.fabricmc",
            "Fabric-Loader-Version":"0.18.4"}
    rows = []
    for key, value in data.items():
        require(re.fullmatch(r"[ -~]{1,128}", value), "unsafe or unsupported manifest attribute")
        row = (key+": "+value).encode("ascii")
        while len(row)>70:
            rows.append(row[:70])
            row = b" "+row[70:]
        rows.append(row)
    return b"\r\n".join(rows)+b"\r\n\r\n"


def resources(tree, info):
    inputs, owners, assets = info["resources"], {}, {}
    for p in tree:
        for root in info["roots"]:
            if p.startswith(root+"/"):
                name = p[len(root)+1:]
                require(name not in owners, "overlapping resources")
                owners[name] = p
    require(inputs == owners and "fabric.mod.json" in owners, "unreviewed or missing resource copy")
    doc = json_object(tree[inputs["fabric.mod.json"]].contents, "metadata")
    refmap = info["stem"]+"-refmap.json"
    require(isinstance(doc.get("mixins"), list) and doc["mixins"] and
            len(set(doc["mixins"])) == len(doc["mixins"]) and
            ("icon" not in doc or doc["icon"] in inputs) and
            doc["id"] == info["owner"] and doc["version"] == "${version}" and
            doc["depends"]["minecraft"] == TARGET and set(doc["mixins"]) <= inputs.keys(),
            "stale resource metadata")
    for name, src in sorted(inputs.items()):
        data = tree[src].contents
        if name == "fabric.mod.json":
            old = b'"${version}"'
            require(data.count(b"$") == 1 and data.count(old) == 1, "dynamic metadata expansion")
            data = data.replace(old, b'"'+info["version"].encode()+b'"')
            require(json_object(data, "packaged metadata") == doc | {"version":info["version"]},
                    "non-version metadata change")
        elif name in doc["mixins"]:
            cfg = json_object(data, name)
            require(name.endswith(".mixin.json") and "/" not in name, "unreviewed mixin resource")
            if "refmap" in cfg:
                require(cfg["refmap"] == "${refmap_target}refmap.json" and data.count(b"$") == 1,
                        "foreign refmap or dynamic mixin")
                data = data.replace(b"${refmap_target}refmap.json", refmap.encode())
            else:
                # The local child config without a template still needs
                # the generated refmap, just like a legacy AP build.
                require(src.startswith(info["child"]+"/") and b"$" not in data,
                        "unreviewed shared mixin without a refmap")
                data = render_json(cfg | {"refmap": refmap})
            require(json_object(data, name) == cfg | {"refmap":refmap}, "unowned mixin rewrite")
        else:
            require(name == doc.get("icon") and data.startswith(b"\x89PNG\r\n\x1a\n"),
                    f"unreviewed resource: {name}")
        put(assets, name, data)
    require("LICENSE" in tree and tree["LICENSE"].contents.strip(), "missing author license")
    put(assets, "LICENSE", tree["LICENSE"].contents)
    return assets


def jar_bytes(content, epoch):
    require(0 < len(content) < 4096 and sum(map(len,content.values())) < 48*1024**2, "unexpected bundle size")
    stream = BytesIO()
    with zipfile.ZipFile(stream, "w", allowZip64=False) as z:
        for path in sorted(content, key=lambda p:(p!="META-INF/MANIFEST.MF", p)):
            entry = zipfile.ZipInfo(path, datetime.fromtimestamp(epoch,timezone.utc).timetuple()[:6])
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            z.writestr(entry, content[path], compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    raw = stream.getvalue()
    with zipfile.ZipFile(BytesIO(raw)) as z:
        require(z.testzip() is None and len(z.infolist()) == len(content) and
                all(z.read(p) == data for p, data in content.items()), "archive verification failed")
    return raw


def refmap_check(info, raw, tiny):
    doc = json_object(raw, "named→intermediary refmap")
    mappings = doc.get("mappings")
    require(isinstance(mappings,dict) and mappings and doc.get("data") == {"named:intermediary":mappings}
            and all(isinstance(v,dict) and v for v in mappings.values()) and
            set(mappings) <= info["mixins"].keys() and all(
                isinstance(k, str) and k and isinstance(v, str) and v
                for entries in mappings.values() for k, v in entries.items()),
            "missing or foreign AP refmap owner")
    rows = tiny.decode("utf-8").splitlines()
    require(len(rows)>1 and rows[0] == "v1\tnamed\tintermediary", "missing AP map or wrong namespace")
    seen = set()
    for row in rows[1:]:
        parts = row.split("\t")
        require(len(parts)==5 and all(parts) and parts[0] in ("FIELD", "METHOD")
                and parts[1] in info["mixins"] and tuple(parts[:-1]) not in seen,
                "unowned or duplicate AP member mapping")
        seen.add(tuple(parts[:-1]))
    return {"refmap_owners":len(mappings), "member_mappings":len(seen),
            "refmap_sha256":digest(raw), "ap_map_sha256":digest(tiny)}


def compiled(output, files):
    require(all(p.count("/java/")==1 and p.endswith(".java") for p in files), "ambiguous Java source root")
    expected = {p.split("/java/",1)[1][:-5] for p in files}
    require(len(expected) == len(files), "duplicated classpath owner")
    entries = {}
    for f in sorted(output.rglob("*.class")):
        name = f.relative_to(output).as_posix()
        raw = f.read_bytes()
        require(raw[:8] == b"\xca\xfe\xba\xbe\x00\x00\x00\x41" and name[:-6].split("$",1)[0] in expected
                and not name.startswith(("net/minecraft/", "net/fabricmc/")), f"unowned classfile {name}")
        put(entries,name,raw)
    require(expected and all(p+".class" in entries for p in expected), "missing expected source class")
    return entries


def combine(info, assets, outputs, refmap, manifest):
    classes = set(outputs["fabric"])
    require(set(outputs["common"]) <= classes and
            all(k+".class" in classes for k in info["mixins"]), "incomplete shared class / mixin closure")
    require(not classes & set(outputs["implementation"]) and
            not (classes | set(outputs["implementation"])) & set(outputs["access"]),
            "duplicate or leaked manual class")
    files = dict(assets)
    put(files,"META-INF/MANIFEST.MF",manifest)
    put(files,info["stem"]+"-refmap.json",refmap)
    for name, data in sorted(outputs["access"].items()):
        put(files, info["manual"]+"/"+name+"_manual", data)
    for role in ("implementation", "fabric"):
        for name, data in sorted(outputs[role].items()):
            put(files,name,data)
    return files


class Runner:
    def __init__(self, work, tool_paths):
        self.work = work
        self.empty = work/"empty"
        self.empty.mkdir()
        self.tools = tool_paths
        home = os.environ.get("JAVA_HOME")
        require(home and Path(home).is_absolute() and sys.platform.startswith("linux"),
                "trusted absolute JAVA_HOME on Linux is required")
        self.home = Path(home).resolve(strict=True)
        info = self.run("java", "-XshowSettings:properties", "-version")
        values = dict(re.findall(r"(?m)^\s*(java\.vm\.vendor|java\.vm\.version|java\.version) = ([^\r\n]+)$", info))
        require(values["java.version"].startswith("21.") and self.run("javac", "-version").startswith("javac 21."),
                "requires JDK 21")
        self.jvm = values["java.vm.version"]+" ("+values["java.vm.vendor"]+")"
        self.toolcp = Compiler.path([work/"tools", tool_paths["mapping_io"], tool_paths["tiny_remapper"]])

    def identity(self):
        def sha_file(path):
            h = sha256()
            with path.open("rb") as f:
                for data in iter(lambda:f.read(2**20),b""):
                    h.update(data)
            return h.hexdigest()
        return {"vm":self.jvm, "jdk":{p:sha_file(self.home/p) for p in
                ("release","bin/java","bin/javac","lib/modules","lib/ct.sym","lib/server/libjvm.so")},
                "python":sys.version, "zlib":zlib.ZLIB_RUNTIME_VERSION}

    def run(self, name, *argv):
        # Never inherit CLASSPATH, JVM arguments, compiler flags or the
        # caller's HOME. Only the trusted API/processor paths below are used.
        args = [str(self.home/"bin"/name), *map(str,argv)]
        require(sum(len(os.fsencode(a))+1 for a in args)<120000, "oversized Java invocation")
        env = {"PATH":str(self.home/"bin"), "LANG":"C.UTF-8", "LC_ALL":"C.UTF-8", "TZ":"UTC",
               "HOME":str(self.work)}
        p = subprocess.run(args, cwd=self.work, env=env, stdin=subprocess.DEVNULL,
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=120)
        log = p.stdout.decode("utf-8", "replace").replace(str(self.work), "@work")
        require(p.returncode==0 and not re.search(r"(?im)\b(?:warning|error):",log),
                f"{name} failed or warned:\n"+log[-3500:])
        return log

    def tool(self, mode, *args):
        return self.run("java", "-Xmx1100m", "-XX:ActiveProcessorCount=2", "-Dfile.encoding=UTF-8",
                        "-cp", self.toolcp, "IndependentH1", mode, *args)

    def mapping(self):
        paths = self.tools
        self.run("javac", "-proc:none", "-implicit:none", "-encoding", "UTF-8", "-sourcepath", self.empty,
                 "-processorpath", self.empty, "-Xlint:all", "-Werror",
                 "-classpath", Compiler.path([paths["mapping_io"],paths["tiny_remapper"]]),
                 "-d", self.work/"tools", TOOL)
        dest = self.work/"game.tiny"
        note = self.tool("mappings", paths["client"], paths["client_mappings"], paths["intermediary"], dest)
        require(digest(dest.read_bytes()) == MAPPING_PIN, "native named→intermediary mapping digest mismatch")
        return dest, note.strip()

    def compile(self, stage, root, paths, libraries, processors=(), refmap=None, mapped=None):
        output = self.work/stage
        output.mkdir()
        args = ["-J-Xmx800m", "-J-XX:ActiveProcessorCount=2", "-encoding", "UTF-8", "-implicit:none",
                "--release","21","-g","-sourcepath",self.empty,"-d",output,"-classpath",Compiler.path(libraries)]
        if processors:
            extra = self.work/"ap.tiny"
            args += ["-proc:full", "-processorpath", Compiler.path(processors), "-processor",",".join(PROCESSORS),
                     "-AinMapFileNamedIntermediary="+str(mapped),
                     "-AoutMapFileNamedIntermediary="+str(extra),
                     "-AoutRefMapFile="+str(output/refmap), "-AdefaultObfuscationEnv=named:intermediary"]
        else:
            args += ["-proc:none", "-processorpath",self.empty]
        log = self.run("javac", *args, *(root/p for p in paths))
        if processors:
            require("Annotation Processor Version=0.8.7" in log and "ObfuscationServiceFabric" in log and
                    "Writing named:intermediary output TinyMappings" in log, "genuine Mixin AP output absent")
        return output, compiled(output, paths), log

    def remap(self, initial, mapped, named, expected, manifest):
        dev, inter = self.work/"input.jar", self.work/"mapped.jar"
        dev.write_bytes(initial)
        note = self.tool("remap", dev, inter, mapped, self.work/"ap.tiny", named,
                         self.tools["client"], self.tools["intermediary"])
        require("verified_game_type_references=" in note and "verified_game_member_references=" in note
                and digest(dev.read_bytes()) == digest(initial),
                "failed type inspection or changed named input")
        revised = {}
        with zipfile.ZipFile(inter) as archive:
            for item in archive.infolist():
                if item.is_dir():
                    continue
                name = item.filename
                raw = archive.read(item)
                require(name in expected, "unexpected mapped output")
                if name.endswith(".class"):
                    require(raw[:8] == b"\xca\xfe\xba\xbe\x00\x00\x00\x41", "invalid Java 21 output")
                else:
                    require(raw == expected[name], "remapper changed author resources")
                put(revised, name, raw)
        require(revised.keys() == expected.keys() and revised != expected, "lost entries or no remapping")
        revised["META-INF/MANIFEST.MF"] = manifest
        return revised, note.strip()


def dependencies(src, work, profile, bundle):
    require(set(bundle) == {"schema","kind","files","source_date_epoch"} and type(bundle["schema"]) is int
            and bundle["schema"] == 1 and bundle["kind"] == RECIPE and type(bundle["files"]) is dict
            and bundle["files"].keys() == PINS.keys(), "unexpected independent toolchain profile")
    epoch = bundle["source_date_epoch"]
    require(type(epoch) is int and 315532800<=epoch<=4102444799, "invalid source timestamp")
    toolpaths = {}
    for role, pin in PINS.items():
        value = bundle["files"][role]
        require(isinstance(value,str) and Path(value).is_absolute(), "use absolute pinned tool paths")
        data = checked_bytes(value,pin,src,40*1024**2)
        file = work/(role+(".txt" if role=="client_mappings" else ".jar"))
        file.write_bytes(data)
        toolpaths[role] = file
    _, _, game, libs, access = profile_inputs(profile["inputs"], src, work)
    by_pin = {p.stem:p for p in libs}
    require(LOADER in by_pin, "missing reviewed loader")
    with zipfile.ZipFile(by_pin[LOADER]) as loader_jar:
        installer = json_object(loader_jar.read("fabric-installer.json"), "Fabric installer")
    deps = [p["sha256"] for p in installer["libraries"]["common"]]
    require(set(deps) <= by_pin.keys() and len(set(deps)) == 6 and deps[-1] == MIXIN,
            "missing exact Loader installer dependency")
    supported = tuple(by_pin[k] for k in deps)
    with zipfile.ZipFile(by_pin[MIXIN]) as mixin:
        ensure = mixin.read("META-INF/services/javax.annotation.processing.Processor").decode().splitlines()
        require(tuple(ensure) == PROCESSORS, "unexpected annotation processor list")
    processors = (*supported,toolpaths["extensions"],toolpaths["mapping_io"])
    # Only the exact old API on the shared compile. Fabric's own classes
    # use the new Loader's installer closure, never the old Mixin.
    shared = (game, toolpaths["common_mixin"], toolpaths["common_asm"], toolpaths["common_asm_tree"],
              *(p for p in libs if p not in supported and p.stem!=LOADER))
    return toolpaths, game, shared, access, (game,*libs), processors


def confirm_projection_classes(info, outputs):
    # The real AP may change member names; never silently omit previously
    # compiled data or slip generated classes into the authored class set.
    roles = ("fabric", "access", "implementation")
    names = [sorted(outputs[k]) for k in roles]
    require(digest(render_json(names)) == info["projected_names"] and
            dict(zip(("main", "access", "implementation"), map(len, names))) == info["projected_counts"],
            "class owners differ from the reviewed projection")


def produce(info, target, root, runner, game, shared, access, fabric, ap, epoch):
    mapped, resolution = runner.mapping()
    files = info["files"]
    refname = info["stem"]+"-refmap.json"
    logs, outputs, locations = {}, {}, {}

    def compile_one(stage, cp, processors=()):
        paths = files[stage]
        path, classes, log = runner.compile(stage, root, paths, cp, processors, refname, mapped)
        locations[stage] = path
        outputs[stage] = classes
        logs["logs/"+stage+".log"] = Entry((log.strip()+"\n").encode(), FILE)

    compile_one("common", shared)
    compile_one("access", access)
    compile_one("implementation", (locations["access"], *shared, locations["common"]))
    compile_one("fabric", (*fabric, locations["common"]), ap)
    confirm_projection_classes(info, outputs)
    refmap = (locations["fabric"]/refname).read_bytes()
    tiny = (runner.work/"ap.tiny").read_bytes()
    checks = refmap_check(info, refmap, tiny)
    assets = resources(target, info)
    final_manifest = java_manifest(info, epoch, runner.jvm)
    # No final manifest is present in the transient named input. The final
    # metadata records this producer, not a Loom release or external receipt.
    named = combine(info, assets, outputs, refmap, b"Manifest-Version: 1.0\r\n\r\n")
    initial = jar_bytes(named, epoch)
    inter, audit = runner.remap(initial, mapped, game, named, final_manifest)
    packaged = jar_bytes(inter, epoch)
    # Do not export raw game files or mappings from the temporary workspace.
    summary = {"common_source_count":len(files["common"]), "compile_roles":{
            k:{"sources":len(files[k]), "classes":len(outputs[k]),
               "classes_sha256":digest(render_json({n:digest(v) for n,v in outputs[k].items()}))}
            for k in files}, "named_input_sha256":digest(initial), "source_date_epoch":epoch,
            "mappings_sha256":digest(mapped.read_bytes()), "resolution":resolution,
            "type_verification":audit, "ap":checks, "mixin_owners":len(info["mixins"]),
            "archive_entries":len(inter), "emitted_classes":sum(k.endswith(".class") for k in inter),
            "manual_resources":sum(k.endswith(".class_manual") for k in inter),
            "asset_count":len(assets), "ordinary_build_settings":"non-CI, UTC source timestamp, unsigned",
            "compile_scope":"named client API; independent classpaths, separate shared compile and Fabric AP"}
    return packaged, summary, logs


def check_cache(destination, trusted, fingerprint, name, protected):
    # Do not accept attached sibling JARs or extra inputs masquerading as part
    # of this single-archive receipt. Logs and the archive are re-hashed below.
    require({p.name for p in destination.iterdir()} == {name, RECORD, "logs"} and
            not (destination/"logs").is_symlink() and (destination/"logs").is_dir(),
            "unexpected cached archive layout")
    raw = checked_bytes(destination/RECORD, trusted, protected, MAX_PROFILE)
    data = json_object(raw,"cached independent materialization")
    require(data.get("kind") == RECIPE and data.get("status") == LABEL and
            data.get("inputs_sha256") == fingerprint and data.get("archive",{}).get("name") == name
            and all(data.get(k) == v for k,v in PROTECTED.items()),
            "different producer, source, profile or unsupported reuse evidence")
    require(digest(render_json(data["inputs"])) == fingerprint and
            set(data["logs_sha256"]) == {"logs/"+s+".log" for s in ("common","access","implementation","fabric")},
            "incomplete independent evidence")
    require({"logs/"+p.name for p in (destination/"logs").iterdir()} == set(data["logs_sha256"]),
            "cached log set does not match")
    archive = checked_bytes(destination/name, data["archive"]["sha256"], protected, 64*1024**2)
    require(len(archive)==data["archive"]["bytes"], "different archive size")
    for path, pin in data["logs_sha256"].items():
        checked_bytes(destination/path,pin,protected,2*1024**2)
    return data


def run(args):
    source, selected = args.src.absolute(), args.projected.absolute()
    require(source == source.resolve(strict=True) and selected == selected.resolve(strict=True)
            and not selected.is_relative_to(source) and not source.is_relative_to(selected),
            "need separate canonical source and projected trees")
    destination = args.out.absolute()
    require(destination.parent.resolve(strict=True)==destination.parent and not destination.is_symlink()
            and not any(destination.is_relative_to(p) or p.is_relative_to(destination)
                        for p in (source,selected)), "output overlaps input, contains links or has no parent")
    if args.reuse_receipt_sha256:
        require(destination.is_dir(), "no prior independent output for reuse")
    else:
        require(not destination.exists(), "use a fresh output directory or explicitly pin a previous receipt")
    raw = {}
    for key in ("projection", "intent", "profile", "toolchain"):
        path = getattr(args,key).absolute()
        require(not path.is_relative_to(selected), "do not accept in-project control records")
        raw[key] = checked_bytes(path, getattr(args,"trusted_"+key+"_sha256"), source, MAX_PROFILE)
    profile = json_object(raw["profile"],"profile")
    toolchain = json_object(raw["toolchain"],"independent toolchain")
    report = json_object(raw["projection"],"projection")
    require(not args.lock.absolute().is_relative_to(selected), "SDK lock must be separate")
    sdk = checked_bytes(args.lock, profile["sdk_lock_sha256"], source, MAX_PROFILE)
    original, target = scan(source), scan(selected)
    info = verify_projection(original,target,report,profile,digest(raw["profile"]),raw["intent"],sdk)
    name = info["stem"]+"-independent-intermediary.jar"
    paths = list(toolchain["files"].values())
    for values in profile["inputs"].values():
        paths.extend(row["path"] for row in (values if isinstance(values,list) else [values]))
    require(not any(Path(p).absolute().is_relative_to(selected) for p in paths),
            "independent inputs cannot reside in the projected project")
    with tempfile.TemporaryDirectory(prefix="modporter-indep-") as t:
        work = Path(t).resolve()
        require(not any(work.is_relative_to(p) for p in (source,selected,destination)),
                "temporary work overlaps a project")
        tools, game, shared, access, fabric, ap = dependencies(source,work,profile,toolchain)
        runner = Runner(work,tools)
        identity = {"scheme":RECIPE, "scope":PROTECTED, "jdk_and_runtime":runner.identity(),
                    "control_sha256":{k:digest(data) for k,data in raw.items()},
                    "sdk_lock_sha256":digest(sdk), "source_tree_sha256":tree_digest(original),
                    "projected_tree_sha256":tree_digest(target), "projection_code_sha256":_code_identity(),
                    "independent_code_sha256":{p.name:digest(p.read_bytes()) for p in (SOURCE,TOOL)},
                    "tools_sha256":PINS, "actual_ap_classpath_sha256":[digest(p.read_bytes()) for p in ap]}
        fingerprint = digest(render_json(identity))
        if args.reuse_receipt_sha256:
            data = check_cache(destination, args.reuse_receipt_sha256, fingerprint, name, source)
            require(scan(source)==original and scan(selected)==target, "project changed during evidence reuse")
            return {"mode":"REUSED_EXACT_EVIDENCE", "receipt_sha256":args.reuse_receipt_sha256,
                    "archive":data["archive"], "inputs_sha256":fingerprint, **PROTECTED}
        staged = work/"projected"
        write_tree(staged,target)
        result, measurements, logs = produce(info,target,staged,runner, game,shared,access,fabric,ap,
                                             toolchain["source_date_epoch"])
        require(scan(staged)==target and scan(source)==original and scan(selected)==target,
                "input tree changed during independent build")
        archive = {"name":name, "sha256":digest(result), "bytes":len(result)}
        data = {"kind":RECIPE, "status":LABEL, "inputs":identity, "inputs_sha256":fingerprint,
                "archive":archive, "measurements":measurements, "logs_sha256":{p:digest(e.contents)
                for p,e in logs.items()}, "source_tasks_not_run":info["author_tasks"], **PROTECTED}
        receipt = render_json(data)
        publish(destination, (source,selected),
                {".":logs | {name:Entry(result,FILE), RECORD:Entry(receipt,FILE)}})
        return {"mode":"BUILT_INDEPENDENT", "receipt_sha256":digest(receipt),
                "archive":archive, "inputs_sha256":fingerprint, **PROTECTED}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    for key in ("src", "projected", "lock", "out"):
        parser.add_argument("--"+key, type=Path, required=True)
    for key in ("projection", "intent", "profile", "toolchain"):
        parser.add_argument("--"+key,type=Path,required=True)
        parser.add_argument("--trusted-"+key+"-sha256",required=True)
    parser.add_argument("--reuse-receipt-sha256")
    try:
        sys.stdout.buffer.write(render_json(run(parser.parse_args(argv))))
        return 0
    except (Refused, OSError, ValueError, TypeError, KeyError, AttributeError, IndexError,
            subprocess.TimeoutExpired, zipfile.BadZipFile, RecursionError) as ex:
        print("Independent Fabric compilation refused:",ex,file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
