"""Independent, non-exporting subpass for attributed Yarn client list sources.

The source and SDK profile are operator-pinned. Never evaluate an author's
Gradle/Ferry script, plugin, processor, source or game's classes here.
"""
from __future__ import annotations

from pathlib import Path
import re
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from .qualified_h1 import MAX_PROFILE, SOURCE, TARGET, _source_groups, checked_bytes, profile_inputs
from .route import (BUILD, PROPERTIES, RECEIPT, Entry, decode, digest, json_object, pin_lock,
                    render_json, require, scan, tree_digest)
from .yarn_h1 import LOADER, RULES, YARN, YarnCompiler, identity
from fabric_port import write_tree
from fabric_yarn_classes import TINY, yarn_index

PROFILE = "fabric-yarn-list-inputs.v1"
JAVA = RULES / "ListProjection.java"
QUADS = RULES / "QuadProjection.java"
# Reviewed JOML 1.10.5 class snapshot for both Matrix4f call paths.
JOML = "a2130027e23dd6b89e10be20c8c1e49b0b917a296fa1d40a5b0767a9939b6cef"
NAMED = {
    # Named client and API class snapshots. Includes only the declared five
    # Fabric modules and the upstream version.json; these are NOT deployable.
    SOURCE: "1ffbcf66b3e78fd0b051709fae014828a8c0003d2c29279bf6210eefcb5e878d",
    TARGET: "c33d5b12255e94d8cb236ca8ef10fe97fed932e216ee56120873381c28cdb2ce",
}
REVISIONS = {
    SOURCE: ("1.20.1+build.2", "0118bff3085da1b6cd9276cd35cfad4e6f7050bd20964f8d5e77381d68c76f2e"),
    TARGET: YARN[TARGET],
}
QUILT = "98246138bbe0adbfdefbb8ea37504230724ed668305105f4e7f69a7be60a935e"
LOADERS = {
    SOURCE: ("0.14.21", "73d8b884e387c5cd1c12e6d67ba3109214b2092ee9274c1b24dd297c726714f4",
             "43d46bce43e1df1210970ce2e8610c4f617bb4173093eae975f7abd4de1bf0fa"),
    TARGET: LOADER[TARGET],
}
MODULES = {"fabric-api-base", "fabric-resource-loader-v0", "fabric-screen-api-v1",
           "fabric-key-binding-api-v1", "fabric-lifecycle-events-v1"}
METADATA = "src/main/resources/fabric.mod.json"


def rule_identity():
    return digest(render_json({"base": identity(), "list": digest(JAVA.read_bytes()),
                               "quads": digest(QUADS.read_bytes()),
                               "driver": digest(Path(__file__).read_bytes())}))


def declarations(tree):
    # This reads literal source-revision declarations only. Display labels may
    # contain spaces/commas. Do not generalize the Gradle release parser or
    # treat remote scripts/local overrides as proof of the effective graph.
    expected = {"minecraft_version": SOURCE, "loader_version": LOADERS[SOURCE][0],
                "fabric_version": "0.83.1+1.20.1", "quilt_loader_version": "0.17.7",
                "yarn_mappings": REVISIONS[SOURCE][0]}
    props = {}
    for row in decode(tree, PROPERTIES).splitlines():
        if not row.strip() or row.lstrip().startswith(("#", "!")):
            continue
        match = re.fullmatch(r"([a-zA-Z0-9_.-]+)=([^\\\r\n]+)", row)
        require(match and match[1] not in props, "nonliteral or repeated property")
        props[match[1]] = match[2]
    require(expected.items() <= props.items(), "unsupported source declarations")
    build = decode(tree, BUILD)
    lines = [line.strip() for line in build.splitlines() if line.strip()]
    dependencies = {
        'minecraft "com.mojang:minecraft:$project.minecraft_version"',
        'mappings "net.fabricmc:yarn:$project.yarn_mappings:v2"',
        'mod "fabric-loader", "net.fabricmc:fabric-loader:$project.loader_version"',
        'compileOnly "org.quiltmc:quilt-loader:$project.quilt_loader_version"',
        *(f'includeMod "fabric-api", fabricApi.module("{m}", project.fabric_version)' for m in MODULES),
    }
    require(lines.count("dependencies {") == 1 and not re.search(r"(?m)/\*|\\|\x00", build),
            "ambiguous authored classpath")
    start = lines.index("dependencies {") + 1
    require(sorted(lines[start:start+len(dependencies)]) == sorted(dependencies)
            and lines[start+len(dependencies):start+len(dependencies)+1] == ["}"]
            and sum("yarn:" in line for line in lines) == 1, "unsupported authored classpath")
    require(sorted(p for p in tree if p.endswith("/fabric.mod.json") or p == "fabric.mod.json") == [METADATA],
            "ambiguous client metadata")
    meta = json_object(tree[METADATA].contents, METADATA)
    require(meta.get("environment") == "client" and "accessWidener" not in meta
            and "jars" not in meta and not any(name.endswith((".kt", ".groovy", ".scala", ".accesswidener"))
                                               for name in tree), "unsupported client layout")
    units = _source_groups(tree, ("src/main/java",), "Yarn lists")
    require(units == sorted(p for p in tree if p.endswith(".java")), "unattributed Java source root")
    return units


def mapping_pair(doc, source, work):
    require(isinstance(doc, dict) and set(doc) == REVISIONS.keys(), "paired mapping inputs required")
    owners = {350: "client/gui/widget/EntryListWidget", 4280: "client/gui/widget/AlwaysSelectedEntryListWidget",
              8021: "client/gui/widget/Widget", 339: "client/gui/widget/ClickableWidget", 312: "client/Mouse",
              364: "client/gui/Element", 437: "client/gui/screen/Screen", 2960: "util/Identifier",
              287: "client/render/BufferBuilder", 289: "client/render/Tessellator",
              286: "client/render/BufferRenderer", 290: "client/render/VertexFormats",
              293: "client/render/VertexFormat", 4588: "client/render/VertexConsumer",
              332: "client/gui/DrawContext", 4587: "client/util/math/MatrixStack"}
    output = {}
    for version, (revision, sha) in REVISIONS.items():
        row = doc[version]
        require(isinstance(row, dict) and set(row) == {"path", "sha256"} and row["sha256"] == sha
                and isinstance(row["path"], str) and Path(row["path"]).is_absolute(), "pinned Yarn v2 pair required")
        file = work / (version + "-yarn.jar")
        file.write_bytes(checked_bytes(row["path"], sha, source, 48*1024**2))
        _, indexed = yarn_index(file, sha, version)
        prefix = "net/minecraft/class_"
        require(all(indexed.get(prefix + str(k)) == "net/minecraft/" + name for k, name in owners.items()),
                "unexpected Yarn owner")
        buf, fmt = ("Lnet/minecraft/class_287;", "Lnet/minecraft/class_293;")
        mode = "Lnet/minecraft/class_293$class_5596;"
        out = "Lnet/minecraft/class_4588;"
        built = "Lnet/minecraft/class_9801;" if version == TARGET else "Lnet/minecraft/class_287$class_7433;"
        expected = {
            (289, "m", "()Lnet/minecraft/class_289;", "method_1348", "getInstance"),
            (4588, "m", "(Lorg/joml/Matrix4f;FFF)"+out, "method_22918", "vertex"),
            (4588, "m", ("(DDD)" if version == SOURCE else "(FFF)")+out, "method_22912", "vertex"),
            (4588, "m", "(IIII)"+out, "method_1336", "color"),
            (4588, "m", "(FF)"+out, "method_22913", "texture"),
            (287, "m", "()"+built, "method_1326" if version == SOURCE else "method_60800", "end"),
            (286, "m", "("+built+")V", "method_43433", "drawWithGlobalProgram"),
            (290, "f", fmt, "field_1592", "POSITION"),
            (290, "f", fmt, "field_1576", "POSITION_COLOR"),
            (290, "f", fmt, "field_1575", "POSITION_TEXTURE_COLOR"),
            ("293$class_5596", "f", mode, "field_27382", "QUADS"),
            (332, "m", "()Lnet/minecraft/class_4587;", "method_51448", "getMatrices"),
            (4587, "m", "()Lnet/minecraft/class_4587$class_4665;", "method_23760", "peek"),
            ("4587$class_4665", "m", "()Lorg/joml/Matrix4f;", "method_23761", "getPositionMatrix"),
            (350, "m", "()I", "method_25331", "getMaxScroll"),
            (350, "m", "()I", "method_25329", "getScrollbarX" if version == TARGET else "getScrollbarPositionX"),
            (364, "m", "(DDDD)Z" if version == TARGET else "(DDD)Z", "method_25401", "mouseScrolled"),
            (312, "m", "(JDD)V", "method_1598", "onMouseScroll"),
        }
        if version == SOURCE:
            expected.update({(289, "m", "()"+buf, "method_1349", "getBuffer"),
                             (289, "m", "()V", "method_1350", "draw"),
                             (4588, "m", "()V", "method_1344", "next"),
                             (287, "m", "("+mode+fmt+")V", "method_1328", "begin")})
            expected.add((350, "m", "(I)V", "method_25333", "setLeftPos"))
            for pos, name in enumerate(("top", "bottom", "right", "left"), 19085):
                expected.add((350, "f", "I", "field_" + str(pos), name))
        else:
            expected.add((289, "m", "("+mode+fmt+")"+buf, "method_60827", "begin"))
            expected.update({(339, "m", "()I", "method_55442", "getRight"),
                             (339, "m", "()I", "method_55443", "getBottom"),
                             (8021, "m", "()I", "method_46426", "getX"),
                             (8021, "m", "()I", "method_46427", "getY"),
                             (8021, "m", "(I)V", "method_46421", "setX")})
        wanted = {(prefix + str(k), *rest) for k, *rest in expected}
        hits, owner = [], None
        with ZipFile(file) as jar:
            for line in jar.read(TINY).decode("utf-8").splitlines():
                if line.startswith("c\t"):
                    owner = line.split("\t")[1]
                elif line.startswith(("\tf\t", "\tm\t")):
                    member = owner, *line.split("\t")[1:]
                    if member in wanted:
                        hits.append(member)
        require(len(hits) == len(wanted) and set(hits) == wanted, "ambiguous or missing Yarn members")
        output[version] = {"revision": revision, "sha256": sha, "matched_members": len(hits)}
    return output


def roles(version, api, dependencies, *, matrix=JOML):
    require(api.stem == NAMED[version], "unsupported named client API")
    _, loader, mixin = LOADERS[version]
    keys = [p.stem for p in dependencies]
    require(all(keys.count(s) == 1 for s in (loader, mixin, QUILT)) and keys[-1] == QUILT,
            "need the pinned client loaders in Fabric-first order")
    require(keys.count(matrix) == 1, "pinned matrix input required")
    seen, shared = {}, set()
    for jar in (api, *dependencies):
        with ZipFile(jar) as z:
            for item in z.namelist():
                if not item.endswith(".class") or item.split("/")[-1] == "module-info.class":
                    continue
                require(not item.startswith("META-INF/versions/") or not any(
                    part in item for part in ("/net/minecraft/", "/net/fabricmc/", "/org/quiltmc/",
                                              "/org/spongepowered/", "/org/joml/")) or jar.stem == loader,
                    "unreviewed version overlay")
                if item.startswith("org/joml/"):
                    require(jar.stem == matrix, "shadowed matrix implementation")
                if item.startswith(("org/quiltmc/", "org/spongepowered/", "net/fabricmc/")):
                    require(jar.stem in {api.stem, loader, mixin, QUILT}, "shadowed SDK class")
                if item in seen:
                    require(seen[item] == loader and jar.stem == QUILT and item.startswith("net/fabricmc/"),
                            "unexpected duplicate class owner")
                    shared.add(item)
                else:
                    seen[item] = jar.stem
    require(len(shared) == (78 if version == SOURCE else 75)
            and seen.get("net/fabricmc/loader/api/FabricLoader.class") == loader
            and seen.get("org/spongepowered/asm/mixin/Mixin.class") == mixin
            and seen.get("org/quiltmc/loader/api/QuiltLoader.class") == QUILT, "client SDK shadow set changed")
    return len(shared)


def agreement(left, right):
    require(left == right, "Fabric/Quilt order changes the attributed draft or diagnostics")
    return left


def stage(source, lock_path, profile_path, trusted, work):
    """Internal only: return draft to the next rule and a non-admitting public report."""
    require(source.absolute() == source.resolve(strict=True), "canonical source root required")
    source = source.resolve()
    raw = checked_bytes(profile_path, trusted, source, MAX_PROFILE)
    doc = json_object(raw, "Yarn list inputs")
    require(set(doc) == {"schema", "kind", "source_tree_sha256", "sdk_lock_sha256", "inputs", "mappings"}
            and type(doc["schema"]) is int and doc["schema"] == 1 and doc["kind"] == PROFILE, "invalid profile")
    tree = scan(source)
    require(RECEIPT not in tree and tree_digest(tree) == doc["source_tree_sha256"], "unreviewed source")
    lock = checked_bytes(lock_path, doc["sdk_lock_sha256"], source, MAX_PROFILE)
    targets, sdk = pin_lock(lock)
    require(targets[TARGET]["loader"] == LOADERS[TARGET][0], "loader lock differs")
    units = declarations(tree)
    mappings = mapping_pair(doc["mappings"], source, work)
    tools, old, new, new_libs, old_libs = profile_inputs(doc["inputs"], source, work)
    overlaps = {SOURCE: roles(SOURCE, old, old_libs), TARGET: roles(TARGET, new, new_libs)}
    rules = rule_identity()
    compiler = YarnCompiler(work, tools)
    compiler.run("javac", "--release", "21", "-proc:none", "-implicit:none", "-encoding", "UTF-8",
                 "-sourcepath", compiler.empty, "-processorpath", compiler.empty, "-Xlint:all", "-Werror",
                 "-cp", compiler.cp, "-d", work / "tools", JAVA, QUADS)
    pristine, paths = work / "original", work / "files"
    write_tree(pristine, {p: tree[p] for p in units})
    paths.write_text("".join(p+"\n" for p in units), encoding="utf-8")

    def project(order):
        def cp(api, libs):
            return compiler.path((api, *libs) if order == "fabric" else (api, libs[-1], *libs[:-1]))

        draft = work / ("draft-" + order)
        output = compiler.rule("ListProjection", pristine, paths, old, new, cp(old, old_libs),
                               cp(new, new_libs), draft)
        proof = json_object(output.encode(), "list bindings")
        require(set(proof) == {"sites", "targetErrors", "review"}
                and all(isinstance(values, list) for values in proof.values()), "unexpected attribution")
        generated = scan(draft)
        require(generated.keys() == set(units), "unexpected Java output set")
        staged = dict(tree)
        witnessed = {row["path"] for row in proof["sites"]}
        for name in units:
            if tree[name].contents != generated[name].contents:
                require(name in witnessed and generated[name].contents, "unwitnessed mutation")
                staged[name] = Entry(generated[name].contents, tree[name].mode)
        return staged, proof

    staged, proof = agreement(project("fabric"), project("quilt"))
    require(tree == scan(source) and rules == rule_identity(), "inputs changed during projection")
    report = {
        "schema": 1, "kind": "fabric-yarn-list-pass.v1", "from": SOURCE, "to": TARGET,
        "source_tree_sha256": doc["source_tree_sha256"], "intermediate_tree_sha256": tree_digest(staged),
        "sdk_lock_sha256": sdk, "profile_sha256": trusted, "rules_sha256": rules,
        "mappings": mappings, "loader_overlaps": overlaps, "classpath_order_comparison": "MATCH",
        "java_files": len(units), "bindings": proof["sites"], "review": proof["review"],
        "changes": [{"path": p, "before": digest(tree[p].contents), "after": digest(staged[p].contents)}
                    for p in units if staged[p] != tree[p]],
        "target_javac_errors_without_processors": proof["targetErrors"], "status": "INTERMEDIATE_ONLY",
        "effective_target_graph": "NOT_VERIFIED", "artifact_build": "NOT_RUN",
        "handoff": "NOT_ADMITTED", "linux_candidate": "NOT_RUN", "linux_headless": "NOT_RUN",
    }
    require(len(render_json(report)) <= 900*1024, "review report too large")
    return staged, report


def plan(source, lock, profile, trusted):
    with TemporaryDirectory(prefix="modporter-fabric-yarn-list-") as tmp:
        _, report = stage(source, lock, profile, trusted, Path(tmp).resolve())
    return report
