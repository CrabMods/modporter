"""Official-named common + Fabric: reviewed closed-subset asset transformation.

The original Gradle declarations select two resource roots and licenses.
This stage consumes the authenticated Java projection, not up-to-date mod
binaries, generated resources, an arbitrary project overlay or a pack ZIP.
"""
from __future__ import annotations

from collections import Counter
import re

import fabric_independent_h1 as independent
import fabric_official_common as official
from fabric.route import (MOD_ID, PROPERTIES, Refused, _check_authored_png, decode, digest, json_object,
                          render_json, require)

ROOTS = ("common/src/main/resources/", "fabric/src/main/resources/", "licenses/")
LEGAL = ("LICENSE", "COPYING", "COPYING.LESSER", "README.md", "CHANGELOG.md")
DIRS = {"recipes": "recipe", "advancements": "advancement", "loot_tables": "loot_table",
        "tags/items": "tags/item", "tags/blocks": "tags/block"}
NAME = re.compile(r"[a-z0-9_.-]+:[a-z0-9_./-]+")
SERVICE = "META-INF/services/"
SOURCE_DATA = re.compile(r"data/([a-z0-9_.-]+)/(tags/items|tags/blocks|recipes|advancements|loot_tables)/"
                         r"([a-z0-9_./-]+)\.json")
JAVA_NAME = re.compile(r"(?:[A-Za-z_][A-Za-z_0-9]*\.)+[A-Za-z_][A-Za-z_0-9]*")
VERSION = re.compile(r"((?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*))\+1\.20\.1")


def rid(value):
    require(isinstance(value, str) and NAME.fullmatch(value) and
            not {"", ".", ".."}.intersection(value.replace(":", "/").split("/")),
            "expected an explicit namespaced data key")
    return value


def fields(obj, needed, optional=()):
    require(isinstance(obj, dict) and set(needed) <= obj.keys() <= set(needed) | set(optional),
            "unsupported data form")
    return obj


def many(values):
    require(isinstance(values, list) and values, "missing data entries")
    return values


def ingredient(value, tags):
    # Alternatives remain alternatives: never flatten one ingredient into
    # multiple required slots, even when there is just one alternative.
    for x in many(value) if isinstance(value, list) else [value]:
        require(isinstance(x, dict) and set(x) in ({"item"}, {"tag"}), "unsupported ingredient")
        if "tag" in x:
            tags.add(rid(x["tag"]))
        else:
            rid(x["item"])


def recipe(row, tags):
    kind = row.get("type")
    if kind == "minecraft:crafting_shapeless":
        fields(row, ("type", "ingredients", "result"), ("group",))
        require(len(many(row["ingredients"])) <= 9, "not a standard crafting grid")
        for item in row["ingredients"]:
            ingredient(item, tags)
    else:
        require(kind == "minecraft:crafting_shaped", "nonstandard recipe")
        fields(row, ("type", "key", "pattern", "result"), ("group",))
        keys, rows = row["key"], many(row["pattern"])
        require(isinstance(keys, dict) and keys and len(rows) <= 3 and
                all(isinstance(x, str) and x.isascii() and x.isprintable() and 1 <= len(x) <= 3 for x in rows) and
                len(set(map(len, rows))) == 1 and set("".join(rows)) - {" "} == keys.keys(),
                "invalid shaped recipe grid")
        for item in keys.values():
            ingredient(item, tags)
    require(isinstance(row.get("group", ""), str), "invalid recipe group")
    result = fields(row["result"], ("item",), ("count",))
    count = result.get("count", 1)
    require(type(count) is int and 1 <= count <= 64, "unsupported output size")
    return row | {"result": {"id": rid(result["item"]), "count": count}}


def item_predicate(value, tags):
    require(isinstance(value, dict) and set(value) in ({"tag"}, {"items"}), "unsupported item predicate")
    if "tag" in value:
        key = rid(value["tag"])
        tags.add(key)
        return {"items": "#" + key}
    ids = [rid(x) for x in many(value["items"])]
    return {"items": ids[0] if len(ids) == 1 else ids}


def advancement(row, rewarded, tags):
    fields(row, ("parent", "criteria", "requirements", "rewards"))
    criteria = row["criteria"]
    require(row["parent"] == "minecraft:recipes/root" and isinstance(criteria, dict) and criteria,
            "unsupported advancement")
    values = many(fields(row["rewards"], ("recipes",))["recipes"])
    rewarded.update(rid(key) for key in values)
    seen = set()
    for group in many(row["requirements"]):
        for name in many(group):
            require(isinstance(name, str) and name in criteria, "unknown advancement criterion")
            seen.add(name)
    require(seen == criteria.keys(), "unused advancement criterion")
    changed = {}
    for key, value in criteria.items():
        fields(value, ("trigger", "conditions"))
        if value["trigger"] == "minecraft:recipe_unlocked":
            target = rid(fields(value["conditions"], ("recipe",))["recipe"])
            require(target in values, "unreviewed recipe unlock")
            changed[key] = value
        else:
            require(value["trigger"] == "minecraft:inventory_changed", "unreviewed advancement trigger")
            items = many(fields(value["conditions"], ("items",))["items"])
            changed[key] = value | {"conditions": {"items": [item_predicate(v, tags) for v in items]}}
    return row | {"criteria": changed}


def loot(row):
    require(fields(row, ("type", "pools"))["type"] == "minecraft:block", "unsupported loot type")
    for pool in many(row["pools"]):
        fields(pool, ("rolls", "entries", "conditions"))
        require(type(pool["rolls"]) is int and pool["rolls"] == 1 and
                pool["conditions"] == [{"condition": "minecraft:survives_explosion"}],
                "unsupported loot pool")
        for item in many(pool["entries"]):
            fields(item, ("type", "name"), ("functions", "conditions"))
            require(item["type"] == "minecraft:item", "unsupported loot entry")
            rid(item["name"])
            if "functions" in item:
                # CopyNameFunction still reads Nameable.getCustomName().
                # copy_components is not equivalent for a Nameable with a
                # separate field and no component provider.
                require(item["functions"] == [{"function": "minecraft:copy_name", "source": "block_entity"}],
                        "unsupported loot function")
            if "conditions" in item:
                for cond in many(item["conditions"]):
                    fields(cond, ("condition", "block", "properties"))
                    require(cond["condition"] == "minecraft:block_state_property" and
                            isinstance(cond["properties"], dict) and cond["properties"] and
                            all(isinstance(v, str) for v in cond["properties"].values()),
                            "unsupported loot condition")
                    rid(cond["block"])


def data_files(entries):
    output, trace = {}, []
    recipes, rewarded, declared, referenced = set(), set(), set(), set()
    counts = Counter()
    for name, raw in sorted(entries.items()):
        spec = SOURCE_DATA.fullmatch(name)
        require(spec, "unreviewed data root: " + name)
        namespace, mode, subpath = spec.groups()
        key = rid(namespace + ":" + subpath)
        path = f"data/{namespace}/{DIRS[mode]}/{subpath}.json"
        record = json_object(raw, name)
        if mode == "recipes":
            result = render_json(recipe(record, referenced))
            recipes.add(key)
        elif mode == "advancements":
            result = render_json(advancement(record, rewarded, referenced))
        elif mode == "loot_tables":
            loot(record)
            result = raw
        else:
            fields(record, ("replace", "values"))
            require(type(record["replace"]) is bool, "unsupported tag merge policy")
            for item in many(record["values"]):
                rid(item)
            if mode == "tags/items":
                declared.add(key)
            result = raw
        independent.put(output, path, result)
        counts[DIRS[mode]] += 1
        trace.append({"input": name, "output": path, "before": digest(raw), "after": digest(result)})
    require(rewarded <= recipes, "advancement awards a missing recipe")
    return output, {"moved": trace, "directories": dict(counts), "rewarded": sorted(rewarded),
                    "external_item_tags": sorted(referenced - declared)}


def pack(raw, name):
    original = json_object(raw, "pack.mcmeta")
    obj = fields(original, ("pack",))["pack"]
    fields(obj, ("description", "pack_format"))
    require(obj["description"] == "${mod_name} resources" and type(obj["pack_format"]) is int
            and 1 <= obj["pack_format"] <= 15, "unreviewed pack manifest")
    # One Fabric jar, one pack.mcmeta, both target pack types. The game
    # checks that the declared format is inside the supported interval.
    return render_json({"pack": {"description": name + " resources", "pack_format": 34,
                                 "supported_formats": {"min_inclusive": 34, "max_inclusive": 48}}})


def mixins(raw, refname, owners):
    obj = fields(json_object(raw, "mixin config"),
                 ("required", "minVersion", "package", "compatibilityLevel", "mixins", "client", "server", "injectors"),
                 ("refmap",))
    require(obj.get("refmap", "${refmap_target}refmap.json") == "${refmap_target}refmap.json"
            and obj["compatibilityLevel"] == "JAVA_17" and obj["required"] is True and
            obj["minVersion"] == "0.8" and obj["injectors"] == {"defaultRequire": 1} and
            type(obj["injectors"]["defaultRequire"]) is int and
            isinstance(obj["package"], str) and JAVA_NAME.fullmatch(obj["package"]),
            "unsupported Mixin config")
    before = len(owners)
    for side in ("mixins", "client", "server"):
        require(isinstance(obj[side], list), "expected Mixin list")
        for name in obj[side]:
            require(isinstance(name, str) and re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", name),
                    "unreviewed Mixin owner")
            fqn = (obj["package"] + "." + name).replace(".", "/")
            require(fqn not in owners, "repeated Mixin owner")
            owners[fqn] = side
    require(len(owners) > before, "empty Mixin config")
    return render_json(obj | {"compatibilityLevel": "JAVA_21", "refmap": refname})

def properties(tree):
    """Only the declared keys used by the resource templates (no eval)."""
    names = {"version", "mod_id", "mod_name", "mod_author", "license", "issue_tracker", "mod_description"}
    out = {}
    for line in decode(tree, PROPERTIES).splitlines():
        if not line.strip() or line.lstrip().startswith(("#", "!")):
            continue
        key, eq, value = line.partition("=")
        if key not in names:
            continue
        require(eq and key not in out and value.strip() == value and value and "$" not in value and
                (key == "mod_description" or "\\" not in value) and "\\" not in value.replace("\\n", "")
                and value.isprintable(), "ambiguous resource property")
        out[key] = value.replace("\\n", "\n")
    require(set(out) == names and MOD_ID.fullmatch(out["mod_id"]) and VERSION.fullmatch(out["version"]),
            "missing or unreviewed resource properties")
    return out


def version_for(props):
    match = VERSION.fullmatch(props["version"])
    require(match, "unknown project version")
    return match[1] + "+1.21.1.modporter.independent"


def resource_roles(tree):
    """Verify the direct declarations only; no claim of executing Gradle."""
    child = decode(tree, "fabric/build.gradle")
    root = decode(tree, "build.gradle")
    # A publisher may contain a multiline message outside the build block.
    # Never execute, inspect its values or accept resource selectors there.
    quote = '"' * 3
    if quote in root:
        pieces = root.split(quote)
        require(len(pieces) == 3 and pieces[0].rstrip().endswith("final String message =") and
                not re.search(r"\b(?:jar|sourceSets|processResources|tasks|from|filesMatching)\b", pieces[1]),
                "ambiguous publisher literals")
        root = pieces[0] + '""' + pieces[2]
    for code in (root, child):
        require(not re.search(r"/\*|\\u|'''|" + '"""' +
                              r"|\b(?:exclude|rename|filter|eachFile|filesNotMatching|shadowJar|"
                              r"zipTree|afterEvaluate|relocate|setSrcDirs|setIncludes|setExcludes|"
                              r"into|withType\s*\(\s*Copy|doFirst)\b", code),
                "unreviewed resource processing")
    def lines(body):
        return [s.strip() for s in body.splitlines() if s.strip() and not s.lstrip().startswith("//")]
    block = lines("""
sourceSets {
    main {
        resources {
            srcDirs += '../licenses'
        }
    }
}
processResources {
    from project(":common").sourceSets.main.resources
    inputs.property "version", project.version
    filesMatching("fabric.mod.json") {
        expand 'version': project.version, 'fabric_mc_version_range': project.fabric_mc_version_range, 'license': project.license,
                'mod_id': project.mod_id, 'mod_author': project.mod_author, 'mod_description': project.mod_description,
                'mod_name': project.mod_name, 'issue_tracker': project.issue_tracker
    }
    filesMatching("pack.mcmeta") {
        expand 'mod_name': project.mod_name
    }
    filesMatching('*.mixins.json') {
        expand "refmap_target": "${archivesBaseName}-"
    }
}
""")
    main = lines(child)
    require("sourceSets {" in main and main.count('archivesBaseName = "${mod_id}-fabric"') == 1,
            "unsupported Fabric package layout")
    index = main.index(block[0])
    require(main[index:index + len(block)] == block and
            not re.search(r"\b(?:sourceSets|resources|srcDirs?|processResources|filesMatching|expand|jar|from)\b",
                          "\n".join(main[:index] + main[index+len(block):]).replace(
                              'source(project(":common").sourceSets.main.allSource)', "").replace(".jar", "").replace(
                              "from components.java", "")),
            "unexpected resource input or transform")
    root_lines = lines(root)
    require("jar {" in root_lines and root_lines.count("jar {") == 1, "missing package declarations")
    at = root_lines.index("jar {")
    declared = [f'from(rootProject.file("{name}"))' for name in LEGAL]
    require(root_lines[at+1:at+len(declared)+3] ==
            ['archiveClassifier.set("slim")', *declared, "manifest {"] and
            [x for x in root_lines if re.search(r"\b(?:from|sourceSets|srcDirs?|processResources|filesMatching|expand)\b", x)]
            == declared * 2, "unexpected archive inputs")
    manifest = lines("""
manifest {
    attributes([
        'Specification-Title'     : mod_name,
        'Specification-Vendor'    : mod_author,
        'Specification-Version'   : project.jar.archiveVersion,
        'Implementation-Title'    : project.name,
        'Implementation-Version'  : project.jar.archiveVersion,
        'Implementation-Vendor'   : mod_author,
        'Implementation-Timestamp': new Date().format("yyyy-MM-dd'T'HH:mm:ssZ"),
        'Timestampe'              : System.currentTimeMillis(),
        'Built-On-Java'           : "${System.getProperty('java.vm.version')} (${System.getProperty('java.vm.vendor')})",
        'Build-On-Minecraft'      : minecraft_version
    ])
}
}
""")
    offset = at + len(declared) + 2
    require(root_lines[offset:offset + len(manifest)] == manifest and
            sum(bool(re.search(r"\b(?:manifest|attributes)\b", x)) for x in root_lines) == 2 and
            not any(re.search(r"\b(?:manifest|attributes|withType\s*\(\s*Jar)\b", x) for x in main) and
            [x for x in main if re.search(r"\binclude\b", x)] ==
            [x for x in official.DEPENDENCIES["fabric"] if x.startswith("include ")],
            "unreviewed manifest or nested dependencies")
    require(all(k in tree and tree[k].contents for k in LEGAL), "missing declared legal or readme file")
    for key in tree:
        if key.startswith(("common/", "fabric/")):
            require(key in ("common/build.gradle", "fabric/build.gradle") or key.startswith(ROOTS)
                    or (key.startswith(tuple(p + "/" for p in official.ROOTS)) and key.endswith(".java")),
                    "extra archive input: " + key)


def descriptor(row, props, nested):
    doc = json_object(row, official.METADATA)
    fields(doc, ("schemaVersion", "id", "version", "name", "description", "authors", "contact",
                 "license", "icon", "environment", "entrypoints", "mixins", "depends"), ("custom",))
    templated = {"id": "${mod_id}", "version": "${version}", "name": "${mod_name}",
                 "description": "${mod_description}", "authors": ["${mod_author}"],
                 "contact": {"issues": "${issue_tracker}"}, "license": "${license}",
                 "icon": "${mod_id}_icon.png"}
    require(templated.items() <= doc.items() and type(doc["schemaVersion"]) is int and
            doc["schemaVersion"] == 1 and doc["environment"] == "*" and
            isinstance(doc["entrypoints"], dict) and set(doc["entrypoints"]) ==
            {"main", "client", "spectrelib-config", "cardinal-components-entity"},
            "unexpected descriptor fields")
    deps = doc["depends"]
    require(deps == {"fabricloader": ">=0.14", "fabric-api": "*", "minecraft": "${fabric_mc_version_range}",
                     "java": ">=17", "cardinal-components-base": "*", "cardinal-components-entity": "*"},
            "unreviewed source constraints")
    if "custom" in doc:
        for key in many(fields(doc["custom"], ("cardinal-components",))["cardinal-components"]):
            rid(key)
    for config in many(doc["mixins"]):
        require(isinstance(config, str) and re.fullmatch(r"[a-z0-9_.-]+\.mixins\.json", config),
                "unexpected Mixin descriptor")
    require(len(set(doc["mixins"])) == len(doc["mixins"]), "duplicate Mixin descriptor")
    doc.update({"version": version_for(props), "id": props["mod_id"], "name": props["mod_name"],
                "description": props["mod_description"], "authors": [props["mod_author"]],
                "contact": {"issues": props["issue_tracker"]}, "license": props["license"],
                "icon": props["mod_id"] + "_icon.png", "jars": [{"file": p} for p in nested],
                "depends": deps | {"minecraft": official.TARGET, "java": ">=21", "fabricloader": ">=0.15.11",
                                   "fabric-api": ">=0.104.0+1.21.1"}})
    require(b"${" not in render_json(doc), "unexpanded descriptor value")
    return doc


def build(tree, module_paths):
    resource_roles(tree)
    props = properties(tree)
    meta = descriptor(tree[official.METADATA].contents, props, module_paths)
    refname = props["mod_id"] + "-fabric-refmap.json"
    owners, points, services = {}, set(), {}
    for role, values in meta["entrypoints"].items():
        require(len(many(values)) == 1 and isinstance(values[0], str) and JAVA_NAME.fullmatch(values[0]),
                "nonstandard entrypoint: " + role)
        points.add(values[0].replace(".", "/") + ".class")
    files, data, counts = {}, {}, Counter()
    for name in LEGAL:
        independent.put(files, name, tree[name].contents)
    for name, item in sorted(tree.items()):
        root = next((r for r in ROOTS if name.startswith(r)), None)
        if not root:
            continue
        raw = item.contents
        path = name[len(root):]
        if root == "licenses/":
            require(re.fullmatch(r"[A-Za-z0-9_.-]+/(?:COPYING|LICENSE)(?:\.[a-zA-Z]+)?", path),
                    "unexpected license input")
            counts["bundled_licenses"] += 1
        elif name == official.METADATA:
            raw = render_json(meta)
        elif path == "pack.mcmeta":
            raw = pack(raw, props["mod_name"])
        elif path in meta["mixins"]:
            raw = mixins(raw, refname, owners)
        elif path.startswith(SERVICE):
            contract = path[len(SERVICE):]
            impl = raw.decode("utf-8").strip()
            require(JAVA_NAME.fullmatch(contract) and JAVA_NAME.fullmatch(impl), "unreviewed service provider")
            services[contract] = impl
            points.update(value.replace(".", "/") + ".class" for value in (contract, impl))
        elif path.startswith("data/"):
            independent.put(data, path, raw)
            continue
        elif path.startswith("assets/") or path == meta["icon"]:
            require(path == meta["icon"] or re.fullmatch(r"assets/[a-z0-9_.-]+/[a-z0-9_./-]+", path),
                    "invalid client resource path")
            if path.endswith(".png"):
                _check_authored_png(raw, path)
                counts["png"] += 1
            elif path.endswith(".json"):
                obj = json_object(raw, path)
                if "/lang/" in path:
                    require(all(isinstance(v, str) for v in obj.values()), "non-string locale")
                    counts["lang"] += 1
                counts["client_json"] += 1
            else:
                raise Refused("unsupported client resource type: " + path)
        else:
            raise Refused("unreviewed resource: " + path)
        independent.put(files, path, raw)
    require({meta["icon"], *meta["mixins"], "pack.mcmeta", "fabric.mod.json"} <= files.keys() and
            counts["bundled_licenses"] and services and counts["client_json"] and data,
            "incomplete common + Fabric resources")
    converted, proof = data_files(data)
    for name, content in converted.items():
        independent.put(files, name, content)
    edits = {p: digest(files[p]) for p in ("fabric.mod.json", "pack.mcmeta", *meta["mixins"])}
    return files, owners, points, {"data": proof, "client_and_licenses": dict(counts), "services": services,
                                   "processed_templates": edits,
                                   "refmap": refname, "descriptor": meta}
