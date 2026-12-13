"""Audit one 26.1.2 candidate's actual build, datagen and three native lanes.

This is a per-candidate checkpoint. It does not certify the route's complete
11-case regression or detailed gameplay behavior.
"""
import argparse
from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tomllib
import xml.etree.ElementTree as ET
import zipfile

import verify_dimension_gate as dimensions
import verify_inherited_build as inherited_build
from verify_strict_acceptance import bind_candidate_payload, sha_bytes, tree_manifest
from verify_neo2612_direct_data import (
    data_payload, inspect as inspect_direct_data, legacy_air_entries, loot_entries, source_coverage, source_data_files,
)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def read(path):
    return json.loads(Path(path).read_text(encoding="utf-8-sig"))


def artifact(path):
    path = Path(path)
    require(path.is_file() and not path.is_symlink(), f"Missing or linked artifact: {path}")
    path = path.resolve(strict=True)
    return dict(path=str(path), sha256=sha(path), bytes=path.stat().st_size)


def verify_records(value):
    if isinstance(value, dict):
        if "path" in value and "sha256" in value and Path(value["path"]).is_absolute():
            current = artifact(value["path"])
            require(current["sha256"] == value["sha256"], f"Changed evidence: {value['path']}")
            if "bytes" in value:
                require(current["bytes"] == value["bytes"], f"Changed size: {value['path']}")
        for child in value.values():
            verify_records(child)
    elif isinstance(value, list):
        for child in value:
            verify_records(child)


SCENARIOS = {
    "server": ["target-jar-origin", "dedicated-server-ready-save-stop"],
    "gametest": ["target-jar-origin", "native-gametest-smoke"],
    "client": ["target-jar-origin", "client-world-ready", "creative-inventory-rendered",
               "mod-creative-tabs-all-rows-rendered"],
}
UPSTREAM_GAMETEST_SCENARIOS = ["target-jar-origin", "native-gametest-upstream"]
# Proven-empty expected-content manifest (noItemRegistrations): the client lane asserts zero items natively.
NO_ITEM_CLIENT_SCENARIOS = ["target-jar-origin", "client-world-ready", "creative-inventory-rendered",
                            "target-namespace-registers-no-items"]


def pinned_runtime_dependencies(run):
    """The exact local JARs (file:<path>#sha256=<hex>) the lane's target config put on the runtime classpath."""
    config = Path(run["targetConfig"]["path"]).read_text(encoding="utf-8-sig").splitlines()
    value = next((line.split("=", 1)[1] for line in config if line.startswith("runtimeDependencies=")), "")
    pins = []
    for item in (part.strip() for part in value.split(";")):
        match = re.fullmatch(r"file:(.+)#sha256=([0-9a-f]{64})", item)
        if match:
            pins.append((Path(match.group(1)), match.group(2)))
    return pins


def declared_mod_ids(jar):
    """The JAR's own [[mods]] ids; jar-in-jar mods load from extracted copies with other hashes."""
    with zipfile.ZipFile(jar) as archive:
        if "META-INF/neoforge.mods.toml" not in archive.namelist():
            return []
        document = tomllib.loads(archive.read("META-INF/neoforge.mods.toml").decode("utf-8"))
    return [mod["modId"] for mod in document.get("mods", [])]


def verify_pinned_dependencies(run, harness, lane):
    """Each pinned dependency mod must be loaded by FML from exactly its pinned JAR (the harness's ModList inventory).
    A pinned JAR that declares no mod (a plain library) is on the classpath but has no ModList entry to observe."""
    inventory = {entry["modId"]: entry for entry in harness["target"]["runtimeModJarInventory"]}
    observed = []
    for jar, pinned in pinned_runtime_dependencies(run):
        require(sha(jar) == pinned, f"Pinned runtime dependency changed: {jar}")
        mods = declared_mod_ids(jar)
        for mod_id in mods:
            loaded = inventory.get(mod_id)
            require(loaded is not None and loaded.get("regularJar") is True and loaded.get("sha256") == pinned
                    and os.path.normcase(str(Path(loaded["path"]).resolve())) == os.path.normcase(str(jar.resolve())),
                    f"Pinned runtime dependency {mod_id} was not loaded from its pinned JAR: {lane}")
        observed.append(dict(jar=str(jar), sha256=pinned, modIds=mods, observedInModList=bool(mods)))
    return observed


def verify_gametest_report(directory, run):
    """Smoke mode: the one pinned harness test. Upstream mode: every test derived from the original source
    exactly once on its structure, nothing extra, nothing failed, errored or skipped."""
    tests = ET.parse(directory / "gametest-results.xml").getroot()
    cases = tests.findall(".//testcase")
    require(not any(tests.findall(".//" + name) for name in ("failure", "error", "skipped")),
            "Native GameTest JUnit result has failed or skipped tests")
    classification = read(directory / "gametest-source-classification.json")
    require(classification["scannedFileCount"] > 0, "GameTest source classification scanned nothing")
    verify_records(classification)
    if run.get("gameTestMode", "smoke") == "upstream":
        require(classification["upstreamGameTestsDetected"] is True, "Upstream mode without upstream tests")
        expected = read(directory / "gametest-expected.json")
        require(expected["refused"] is False and expected["tests"], "Expected upstream tests are missing")
        require(classification["expectedTests"]["sha256"] == sha(directory / "gametest-expected.json"),
                "Expected upstream tests differ from the classified set")
        wanted = {test["id"]: test["structure"] for test in expected["tests"]}
        observed = [(case.get("name"), case.get("classname")) for case in cases]
        require(len(observed) == len(set(name for name, _ in observed)) == len(wanted)
                and all(wanted.get(name) == structure for name, structure in observed),
                "Native GameTest report is not exactly the expected upstream tests")
        return UPSTREAM_GAMETEST_SCENARIOS, len(cases)
    require(len(cases) == 1 and cases[0].get("name") == "exact_jar_validation:modporter_smoke",
            "Native GameTest JUnit result differs")
    require(classification["upstreamGameTestsDetected"] is False, "Smoke fallback not justified")
    return SCENARIOS["gametest"], 1


LOG_TIMESTAMP = re.compile(r"^\[[^\[\]]*\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?\] ")
EXTERNAL_MIXIN_REFMAP_RULE = "modporter.external-dependency-dev-mixin-refmap.v1"
EMPTY_TAG_RECIPE_RULE = "modporter.unpopulated-optional-tag-recipe-placement.v1"
MISSING_MODEL_TEXTURE_RULE = "modporter.inherited-1211-missing-model-texture.v1"
EXTRA_FACE_DATA_MODEL_RULE = "modporter.neo2612-extra-face-data-model.v1"
FML_DEV_START = re.compile(r"\[net\.neoforged\.fml\.loading\.FMLLoader/[^\]]*\]: Starting FancyModLoader version \S+ \([A-Z_]+ in DEV\)$")


def _verify_archive_has_missing_refmap(archive_bytes, dep_mod_id, config_name, refmap_name, lane):
    import io
    with zipfile.ZipFile(io.BytesIO(archive_bytes)) as archive:
        names = set(archive.namelist())
        require("META-INF/neoforge.mods.toml" in names and config_name in names,
                f"External dependency {dep_mod_id} lacks {config_name}: {lane}")
        require(refmap_name not in names,
                f"External dependency {dep_mod_id} unexpectedly contains {refmap_name}: {lane}")
        doc = tomllib.loads(archive.read("META-INF/neoforge.mods.toml").decode("utf-8"))
        require(any(isinstance(m, dict) and m.get("modId") == dep_mod_id for m in doc.get("mods", [])),
                f"External dependency JAR does not declare mod {dep_mod_id}: {lane}")
        require(any(isinstance(m, dict) and m.get("config") == config_name for m in doc.get("mixins", [])),
                f"External dependency JAR does not declare mixin config {config_name}: {lane}")
        mixin_doc = json.loads(archive.read(config_name).decode("utf-8-sig"))
        require(isinstance(mixin_doc, dict) and mixin_doc.get("refmap") == refmap_name,
                f"External dependency mixin config {config_name} does not reference {refmap_name}: {lane}")


def verify_external_mixin_refmap_conditions(audit, run, harness, lane, jar_sha, mod_id):
    """Re-verify DEV-only external dependency missing-refmap log entries against candidate & dependency archives."""
    for allowed in audit.get("allowedConditions", []):
        ev = allowed.get("evidence") if isinstance(allowed, dict) else None
        if not isinstance(ev, dict) or ev.get("kind") != "external-dependency-dev-mixin-refmap":
            continue
        require(ev.get("rule") == EXTERNAL_MIXIN_REFMAP_RULE, f"Unsupported external mixin refmap rule: {lane}")
        require(ev.get("targetJarSha256") == jar_sha and ev.get("targetModId") == mod_id,
                f"External mixin refmap evidence names another target JAR or mod: {lane}")
        dep_mod_id = ev.get("depModId")
        config_name = ev.get("mixinConfig")
        refmap_name = ev.get("refmap")
        origin = ev.get("origin")
        require(dep_mod_id and dep_mod_id != mod_id and config_name and refmap_name,
                f"Incomplete external mixin refmap evidence: {lane}")
        game_log = audit.get("gameLog")
        require(game_log is not None and ev.get("gameLogLines"),
                f"External mixin refmap evidence lacks gameLogLines: {lane}")
        game_lines = Path(game_log["path"]).read_text(encoding="utf-8").splitlines()
        require(sum(1 for ln in game_lines if FML_DEV_START.search(ln)) == 1,
                f"External mixin refmap evidence is not from a FML DEV run: {lane}")
        header_re = re.compile(r"^\[([^\]/]+)/([A-Z]+)\] \[([^\]]+)\]: (.*)$")
        expected_msg = f"Reference map '{refmap_name}' for {config_name} could not be read. If this is a development environment you can ignore this message"
        c_match = header_re.fullmatch(LOG_TIMESTAMP.sub("", allowed["text"]))
        require(c_match is not None and c_match.group(1) == "main" and c_match.group(2) == "WARN"
                and c_match.group(3) in ("mixin/", "mixin") and c_match.group(4) == expected_msg,
                f"Malformed console external mixin refmap line: {lane}")
        for n in ev["gameLogLines"]:
            g_match = header_re.fullmatch(LOG_TIMESTAMP.sub("", game_lines[n - 1]))
            require(g_match is not None and g_match.group(1) == "main" and g_match.group(2) == "WARN"
                    and g_match.group(3) in ("mixin/", "mixin") and g_match.group(4) == expected_msg,
                    f"Game log does not reproduce external mixin refmap line: {lane}")

        cand_jar = None
        if harness and harness.get("target") and harness["target"].get("loadedJarPath"):
            p = Path(harness["target"]["loadedJarPath"])
            if p.is_file() and sha(p) == jar_sha:
                cand_jar = p
        require(cand_jar is not None, f"Primary JAR unavailable for external mixin refmap check: {lane}")
        with zipfile.ZipFile(cand_jar) as cand_zip:
            top_names = [n for n in cand_zip.namelist() if not n.startswith("META-INF/jarjar/")]
            require(config_name not in top_names, f"Candidate JAR ships external mixin config {config_name}: {lane}")
            if "META-INF/neoforge.mods.toml" in top_names:
                c_doc = tomllib.loads(cand_zip.read("META-INF/neoforge.mods.toml").decode("utf-8"))
                require(not any(isinstance(m, dict) and m.get("config") == config_name for m in c_doc.get("mixins", [])),
                        f"Candidate JAR declares external mixin config {config_name}: {lane}")
            if origin == "targetJarJar":
                nested_entry = ev.get("nestedEntry", "")
                require(nested_entry.startswith("META-INF/jarjar/") and nested_entry in cand_zip.namelist(),
                        f"Nested dependency JAR {nested_entry} missing from candidate: {lane}")
                nested_bytes = cand_zip.read(nested_entry)
                require(sha_bytes(nested_bytes) == ev.get("nestedSha256"),
                        f"Nested dependency JAR hash changed: {lane}")
                _verify_archive_has_missing_refmap(nested_bytes, dep_mod_id, config_name, refmap_name, lane)
            elif origin == "runtimeModJarInventory":
                dep_sha = ev.get("depJarSha256")
                inventory = harness["target"].get("runtimeModJarInventory", [])
                matches = [entry for entry in inventory if entry.get("modId") == dep_mod_id and entry.get("regularJar") is True]
                require(len(matches) == 1 and matches[0].get("sha256") == dep_sha,
                        f"External dependency {dep_mod_id} not uniquely bound in ModList: {lane}")
                pinned = [p for p, s in (pinned_runtime_dependencies(run) if run else []) if s == dep_sha]
                dep_path = next((p for p in pinned if p.is_file() and sha(p) == dep_sha), None)
                if dep_path is None:
                    inv_p = Path(matches[0].get("path", ""))
                    if inv_p.is_file() and sha(inv_p) == dep_sha:
                        dep_path = inv_p
                require(dep_path is not None, f"External dependency JAR {dep_mod_id} unavailable for readback: {lane}")
                _verify_archive_has_missing_refmap(dep_path.read_bytes(), dep_mod_id, config_name, refmap_name, lane)
            else:
                raise ValueError(f"Unsupported external mixin refmap origin {origin!r}: {lane}")


def _collect_ingredient_tags(node, out):
    if isinstance(node, str):
        if node.startswith("#"):
            out.add(node[1:])
    elif isinstance(node, dict):
        for val in node.values():
            _collect_ingredient_tags(val, out)
    elif isinstance(node, list):
        for item in node:
            _collect_ingredient_tags(item, out)


def verify_empty_tag_recipe_placement_conditions(audit, run, harness, lane, jar_sha, mod_id):
    """Re-verify unpopulated optional item tag recipe warnings against bound JARs and game logs."""
    allowed_threads = re.compile(r"^(?:main|Server thread|Render thread|Worker-Main-\d+)$")
    header_re = re.compile(r"^\[([^\]/]+)/([A-Z]+)\] \[([^\]]+)\]: (.*)$")
    id_re = re.compile(r"^([a-z0-9_.-]+):([a-z0-9_./-]+)$")
    for allowed in audit.get("allowedConditions", []):
        ev = allowed.get("evidence") if isinstance(allowed, dict) else None
        if not isinstance(ev, dict) or ev.get("kind") != "unpopulated-optional-tag-recipe-placement":
            continue
        require(ev.get("rule") == EMPTY_TAG_RECIPE_RULE, f"Unsupported empty-tag recipe rule: {lane}")
        require(ev.get("targetJarSha256") == jar_sha and ev.get("targetModId") == mod_id,
                f"Empty-tag recipe evidence names another target JAR or mod: {lane}")
        recipe_id = ev.get("recipeId", "")
        r_match = id_re.fullmatch(recipe_id)
        require(r_match is not None, f"Invalid empty-tag recipeId {recipe_id!r}: {lane}")
        r_ns, r_path = r_match.groups()
        require(ev.get("recipeEntry") == f"data/{r_ns}/recipe/{r_path}.json",
                f"Unexpected recipeEntry for {recipe_id}: {lane}")
        tag_id = ev.get("emptyTagId", "")
        t_match = id_re.fullmatch(tag_id)
        require(t_match is not None and t_match.group(1) != "minecraft",
                f"Invalid emptyTagId {tag_id!r}: {lane}")
        t_ns, t_path = t_match.groups()
        tag_entry = f"data/{t_ns}/tags/item/{t_path}.json"
        require(ev.get("emptyTagEntry") == tag_entry, f"Unexpected emptyTagEntry for {tag_id}: {lane}")

        game_log = audit.get("gameLog")
        require(game_log is not None and ev.get("gameLogLines"),
                f"Empty-tag recipe evidence lacks gameLogLines: {lane}")
        game_lines = Path(game_log["path"]).read_text(encoding="utf-8").splitlines()
        expected_msg = f"Recipe {recipe_id} can't be placed due to empty ingredients and will be ignored"
        c_match = header_re.fullmatch(LOG_TIMESTAMP.sub("", allowed["text"]))
        require(c_match is not None and allowed_threads.fullmatch(c_match.group(1))
                and c_match.group(2) == "WARN" and c_match.group(3) == "minecraft/RecipeManager"
                and c_match.group(4) == expected_msg,
                f"Malformed console empty-tag recipe line: {lane}")
        for n in ev["gameLogLines"]:
            g_match = header_re.fullmatch(LOG_TIMESTAMP.sub("", game_lines[n - 1]))
            g_logger = g_match.group(3).rstrip("/") if g_match else ""
            require(g_match is not None and allowed_threads.fullmatch(g_match.group(1))
                    and g_match.group(2) == "WARN"
                    and (g_match.group(3) == "minecraft/RecipeManager" or g_logger.endswith(".RecipeManager"))
                    and g_match.group(4) == expected_msg,
                    f"Game log does not reproduce empty-tag recipe line: {lane}")

        origin = ev.get("origin")
        owner_mod = ev.get("ownerModId")
        owner_sha = ev.get("ownerJarSha256")
        inventory = (harness.get("target") or {}).get("runtimeModJarInventory", [])
        cand_jar = None
        if harness and harness.get("target") and harness["target"].get("loadedJarPath"):
            p = Path(harness["target"]["loadedJarPath"])
            if p.is_file() and sha(p) == jar_sha:
                cand_jar = p
        if origin == "target":
            require(cand_jar is not None and owner_mod == mod_id and owner_sha == jar_sha,
                    f"Empty-tag recipe primary JAR unavailable or mismatched: {lane}")
            owner_jar = cand_jar
        elif origin == "runtimeModJarInventory":
            matches = [entry for entry in inventory if entry.get("modId") == owner_mod and entry.get("regularJar") is True]
            require(len(matches) == 1 and matches[0].get("sha256") == owner_sha,
                    f"Empty-tag recipe dependency {owner_mod} not uniquely bound in ModList: {lane}")
            inv_p = Path(matches[0].get("path", ""))
            require(inv_p.is_file() and sha(inv_p) == owner_sha,
                    f"Empty-tag recipe dependency JAR {owner_mod} unavailable for readback: {lane}")
            owner_jar = inv_p
        else:
            raise ValueError(f"Unsupported empty-tag recipe origin {origin!r}: {lane}")

        with zipfile.ZipFile(owner_jar) as owner_zip:
            r_bytes = owner_zip.read(ev["recipeEntry"])
            t_bytes = owner_zip.read(tag_entry)
            require(sha_bytes(r_bytes) == ev.get("recipeSha256"),
                    f"Empty-tag recipe JSON hash changed: {lane}")
            require(sha_bytes(t_bytes) == ev.get("emptyTagSha256"),
                    f"Empty-tag fallback JSON hash changed: {lane}")
            recipe_doc = json.loads(r_bytes.decode("utf-8"))
            tag_doc = json.loads(t_bytes.decode("utf-8"))
            refs = set()
            for field in ("key", "ingredients", "ingredient", "base", "template", "addition"):
                if field in recipe_doc:
                    _collect_ingredient_tags(recipe_doc[field], refs)
            require(tag_id in refs, f"Recipe {recipe_id} no longer references #{tag_id}: {lane}")
            require(tag_doc.get("replace") is False and tag_doc.get("values") == [],
                    f"Tag fallback {tag_entry} is not empty replace=false: {lane}")

        for other in inventory:
            if other.get("regularJar") is not True:
                continue
            other_p = Path(other["path"])
            if other_p.resolve() == owner_jar.resolve():
                continue
            require(other_p.is_file() and sha(other_p) == other["sha256"],
                    f"Other loaded JAR changed during empty-tag recipe readback: {lane}")
            with zipfile.ZipFile(other_p) as other_zip:
                if tag_entry in other_zip.namelist():
                    other_tag = json.loads(other_zip.read(tag_entry).decode("utf-8"))
                    require(other_tag.get("values") == [],
                            f"Other loaded JAR {other.get('modId')} populates {tag_entry}: {lane}")


def _parse_variant_props(text):
    props = {}
    for part in str(text or "").split(","):
        part = part.strip()
        if not part:
            continue
        k, sep, v = part.partition("=")
        if sep:
            props[k.strip()] = v.strip()
    return props


def _variant_key_covers(variant_key, state_props):
    v_props = _parse_variant_props(variant_key)
    return all(state_props.get(k) == v for k, v in v_props.items())


def _collect_blockstate_model_refs(node, out):
    if isinstance(node, dict):
        m = node.get("model")
        if isinstance(m, str):
            out.add(m if ":" in m else f"minecraft:{m}")
    elif isinstance(node, list):
        for item in node:
            _collect_blockstate_model_refs(item, out)


def _migrate_1211_face_data(data):
    if not isinstance(data, dict):
        return None
    if not set(data.keys()).issubset({"color", "block_light", "sky_light", "ambient_occlusion"}):
        return None
    block = data.get("block_light", 0)
    sky = data.get("sky_light", 0)
    if (not isinstance(block, int) or isinstance(block, bool)
            or not isinstance(sky, int) or isinstance(sky, bool)
            or block != sky or block not in (0, 15)):
        return None
    out = {}
    if "color" in data:
        out["color"] = data["color"]
    if block != 0:
        out["light_emission"] = block
    if "ambient_occlusion" in data:
        out["ambient_occlusion"] = data["ambient_occlusion"]
    return out


def _migrate_1211_model_faces(model):
    if not isinstance(model, dict):
        return None
    result = dict(model)
    elements = model.get("elements")
    if isinstance(elements, list):
        new_elements = []
        for el in elements:
            if not isinstance(el, dict):
                new_elements.append(el)
                continue
            m_el = dict(el)
            if "neoforge_data" in el:
                conv = _migrate_1211_face_data(el["neoforge_data"])
                if conv is None:
                    return None
                m_el["neoforge_data"] = conv
            faces = el.get("faces")
            if isinstance(faces, dict):
                m_faces = {}
                for side, face in faces.items():
                    if isinstance(face, dict) and "neoforge_data" in face:
                        f_conv = _migrate_1211_face_data(face["neoforge_data"])
                        if f_conv is None:
                            return None
                        m_face = dict(face)
                        m_face["neoforge_data"] = f_conv
                        m_faces[side] = m_face
                    else:
                        m_faces[side] = face
                m_el["faces"] = m_faces
            new_elements.append(m_el)
        result["elements"] = new_elements
    for nested_key in ("children", "perspectives"):
        nested = model.get(nested_key)
        if isinstance(nested, dict):
            m_nested = {}
            for nk, child in nested.items():
                if isinstance(child, dict):
                    m_child = _migrate_1211_model_faces(child)
                    if m_child is None:
                        return None
                    m_nested[nk] = m_child
                else:
                    m_nested[nk] = child
            result[nested_key] = m_nested
    base = model.get("base")
    if isinstance(base, dict):
        m_base = _migrate_1211_model_faces(base)
        if m_base is None:
            return None
        result["base"] = m_base
    return result


def verify_missing_model_texture_conditions(audit, harness, lane, jar_sha, mod_id):
    """Re-verify dynamic inherited 1.21.1 ModelManager missing-texture pairs against JARs and logs."""
    header_re = re.compile(r"^\[([^\]/]+)/([A-Z]+)\] \[([^\]]+)\]: (.*)$")
    id_re = re.compile(r"^([a-z0-9_.-]+):([a-z0-9_./-]+)$")
    for allowed in audit.get("allowedConditions", []):
        ev = allowed.get("evidence") if isinstance(allowed, dict) else None
        if not isinstance(ev, dict) or ev.get("kind") != "inherited-1211-missing-model-texture":
            continue
        require(lane == "client", f"Missing-texture evidence is only valid on client lane: {lane}")
        require(ev.get("rule") == MISSING_MODEL_TEXTURE_RULE, f"Unsupported missing-model-texture rule: {lane}")
        require(ev.get("targetJarSha256") == jar_sha and ev.get("targetModId") == mod_id,
                f"Missing-model-texture evidence names another target JAR or mod: {lane}")
        model_id = ev.get("model", "")
        tex_id = ev.get("texture", "")
        m_match = id_re.fullmatch(model_id)
        t_match = id_re.fullmatch(tex_id)
        require(m_match is not None and m_match.group(1) == mod_id and t_match is not None,
                f"Invalid model or texture identifier in missing-model-texture evidence: {lane}")
        m_ns, m_path = m_match.groups()
        t_ns, t_path = t_match.groups()
        tex_entry = f"assets/{t_ns}/textures/{t_path}.png"
        require(ev.get("absentEntries") == [tex_entry], f"Unexpected absentEntries in missing-model-texture evidence: {lane}")

        loaded_jar = ev.get("loadedJar") or {}
        jar_path = Path(loaded_jar.get("path", ""))
        require(jar_path.is_file() and sha(jar_path) == jar_sha == loaded_jar.get("sha256"),
                f"Primary JAR readback differs for missing-model-texture evidence: {lane}")

        baseline_ref = ev.get("baselineLog") or {}
        baseline_path = Path(baseline_ref.get("path", ""))
        require(baseline_path.is_file() and sha(baseline_path) == baseline_ref.get("sha256"),
                f"Missing or changed 1.21.1 baseline log in missing-model-texture evidence: {lane}")
        log_path = audit.get("logPath")
        game_log = audit.get("gameLog")
        require(log_path and Path(log_path).is_file() and game_log and Path(game_log["path"]).is_file(),
                f"Missing console or game log for missing-model-texture evidence: {lane}")
        console_lines = Path(log_path).read_text(encoding="utf-8").splitlines()
        game_lines = Path(game_log["path"]).read_text(encoding="utf-8").splitlines()
        baseline_lines = baseline_path.read_text(encoding="utf-8").splitlines()

        ch_n, ct_n = int(ev["consoleHeaderLine"]), int(ev["consoleTextureLine"])
        gh_n, gt_n = int(ev["gameLogHeaderLine"]), int(ev["gameLogTextureLine"])
        bh_n, bt_n = int(ev["baselineHeaderLine"]), int(ev["baselineTextureLine"])
        c_match = header_re.fullmatch(LOG_TIMESTAMP.sub("", console_lines[ch_n - 1]))
        g_match = header_re.fullmatch(LOG_TIMESTAMP.sub("", game_lines[gh_n - 1]))
        b_match = header_re.fullmatch(LOG_TIMESTAMP.sub("", baseline_lines[bh_n - 1]))
        require(c_match is not None and c_match.group(2) == "WARN" and c_match.group(3) == "minecraft/ModelManager"
                and c_match.group(4) == f"Missing textures in model {model_id}:",
                f"Console header mismatch for missing-model-texture evidence: {lane}")
        require(ct_n > ch_n and console_lines[ct_n - 1].startswith("    ") and console_lines[ct_n - 1].strip() == tex_id,
                f"Console texture line mismatch for missing-model-texture evidence: {lane}")
        require(g_match is not None and g_match.group(1) == c_match.group(1) and g_match.group(2) == "WARN"
                and (g_match.group(3) == "net.minecraft.client.resources.model.ModelManager/" or g_match.group(3).rstrip("/").endswith(".ModelManager"))
                and g_match.group(4) == f"Missing textures in model {model_id}:",
                f"Game log header mismatch for missing-model-texture evidence: {lane}")
        require(gt_n > gh_n and game_lines[gt_n - 1].startswith("    ") and game_lines[gt_n - 1].strip() == tex_id,
                f"Game log texture line mismatch for missing-model-texture evidence: {lane}")

        b_model = ev.get("baselineModel", "")
        b_atlas_tex = ev.get("baselineAtlasTexture", "")
        require(b_match is not None and b_match.group(2) == "WARN"
                and (b_match.group(3) == "minecraft/ModelManager" or b_match.group(3).rstrip("/").endswith(".ModelManager"))
                and b_match.group(4) == f"Missing textures in model {b_model}:",
                f"Baseline header mismatch for missing-model-texture evidence: {lane}")
        require(bt_n > bh_n and baseline_lines[bt_n - 1].startswith("    ")
                and baseline_lines[bt_n - 1].strip() == b_atlas_tex
                and b_atlas_tex.endswith(f":{tex_id}") and id_re.fullmatch(b_atlas_tex.split(":", 2)[0] + ":" + b_atlas_tex.split(":", 2)[1]) is not None,
                f"Baseline texture line mismatch for missing-model-texture evidence: {lane}")

        resources = ev.get("resources") or []
        require(len(resources) > 0, f"Missing resources proof for missing-model-texture evidence: {lane}")
        resource_bytes = {}
        with zipfile.ZipFile(jar_path) as archive:
            names = set(archive.namelist())
            require(tex_entry not in names, f"Target JAR defines missing texture {tex_entry}: {lane}")
            for r in resources:
                raw = archive.read(r["entry"])
                in_path = Path(r["input"]["path"])
                in_raw = in_path.read_bytes()
                migrated_rule = r.get("migratedRule")
                if migrated_rule is None:
                    require(sha_bytes(raw) == r["sha256"] == sha_bytes(in_raw) == r["input"]["sha256"],
                            f"Resource {r['entry']} changed or differs from 1.21.1 input: {lane}")
                else:
                    require(migrated_rule == EXTRA_FACE_DATA_MODEL_RULE
                            and r["entry"].startswith(f"assets/{m_ns}/models/") and r["entry"].endswith(".json"),
                            f"Unsupported resource migration rule {migrated_rule!r} for {r['entry']}: {lane}")
                    require(sha_bytes(raw) == r["sha256"] and sha_bytes(in_raw) == r["input"]["sha256"]
                            and r["sha256"] != r["input"]["sha256"],
                            f"Migrated model resource hashes invalid for {r['entry']}: {lane}")
                    jar_doc = json.loads(raw.decode("utf-8"))
                    in_doc = json.loads(in_raw.decode("utf-8"))
                    migrated_in = _migrate_1211_model_faces(in_doc)
                    require(migrated_in is not None and migrated_in != in_doc and migrated_in == jar_doc,
                            f"Model {r['entry']} differs beyond ExtraFaceData migration: {lane}")
                resource_bytes[r["entry"]] = raw

            model_entry = f"assets/{m_ns}/models/{m_path}.json"
            require(model_entry in resource_bytes, f"Model {model_entry} missing from checked resources: {lane}")
            cur_entry = model_entry
            seen_models = set()
            found_tex = False
            while cur_entry and cur_entry not in seen_models:
                seen_models.add(cur_entry)
                require(cur_entry in resource_bytes, f"Parent model {cur_entry} missing from checked resources: {lane}")
                m_doc = json.loads(resource_bytes[cur_entry].decode("utf-8"))
                textures = m_doc.get("textures") or {}
                if isinstance(textures, dict):
                    for tv in textures.values():
                        if isinstance(tv, str) and not tv.startswith("#"):
                            norm = tv if ":" in tv else f"minecraft:{tv}"
                            if norm == tex_id:
                                found_tex = True
                                break
                if found_tex:
                    break
                parent = m_doc.get("parent")
                if isinstance(parent, str):
                    p_norm = parent if ":" in parent else f"minecraft:{parent}"
                    p_ns, p_path = p_norm.split(":", 1)
                    cur_entry = f"assets/{p_ns}/models/{p_path}.json" if p_ns == m_ns else None
                else:
                    cur_entry = None
            require(found_tex, f"Model {model_entry} does not reference {tex_id}: {lane}")

            if b_model != model_id:
                bm_match = re.fullmatch(rf"{re.escape(m_ns)}:([a-z0-9_./-]+)#([a-z0-9_=,]*)", b_model)
                require(bm_match is not None, f"Baseline model {b_model} cannot link to {model_id}: {lane}")
                b_block, b_props = bm_match.groups()
                bs_entry = f"assets/{m_ns}/blockstates/{b_block}.json"
                require(bs_entry in resource_bytes, f"Blockstate {bs_entry} missing from checked resources: {lane}")
                bs_doc = json.loads(resource_bytes[bs_entry].decode("utf-8"))
                state_props = _parse_variant_props(b_props)
                links = False
                variants = bs_doc.get("variants")
                if isinstance(variants, dict):
                    for vk, vv in variants.items():
                        if _variant_key_covers(vk, state_props):
                            refs = set()
                            _collect_blockstate_model_refs(vv, refs)
                            if model_id in refs:
                                links = True
                                break
                multipart = bs_doc.get("multipart")
                if not links and isinstance(multipart, list):
                    for case in multipart:
                        if isinstance(case, dict) and "apply" in case:
                            refs = set()
                            _collect_blockstate_model_refs(case["apply"], refs)
                            if model_id in refs:
                                links = True
                                break
                require(links, f"Blockstate {bs_entry} variant {b_props!r} does not reference {model_id}: {lane}")

        inventory = (harness.get("target") or {}).get("runtimeModJarInventory", [])
        for other in inventory:
            if other.get("regularJar") is not True:
                continue
            other_p = Path(other["path"])
            if other_p.resolve() == jar_path.resolve():
                continue
            require(other_p.is_file() and sha(other_p) == other["sha256"],
                    f"Other loaded JAR changed during missing-model-texture check: {lane}")
            with zipfile.ZipFile(other_p) as other_zip:
                require(tex_entry not in other_zip.namelist(),
                        f"Other loaded JAR {other.get('modId')} defines {tex_entry}: {lane}")


def verify_inherited_log_conditions(audit, lane, jar_sha, mod_id, harness=None):
    """A line allowed as an inherited 1.21.1 resource defect (modporter.inherited-1211-resource-defect.v1) names this
    lane's JAR and mod, resources identical to their 1.21.1 input, and the same timestamp-free line in the lane's game
    log and the 1.21.1 baseline log (both re-hashed by verify_records)."""
    for allowed in audit.get("allowedConditions", []):
        evidence = allowed.get("evidence") if isinstance(allowed, dict) else None
        if not isinstance(evidence, dict) or evidence.get("kind") != "inherited-1211-resource-defect":
            continue
        primary = evidence.get("targetJarSha256") == jar_sha and evidence.get("targetModId") == mod_id
        if not primary:
            require(harness is not None and evidence.get("loadedJarOrigin") == "runtimeModJarInventory",
                    f"Inherited resource evidence names another JAR or mod: {lane}")
            inventory = harness["target"].get("runtimeModJarInventory", [])
            matches = [entry for entry in inventory if entry["modId"] == evidence.get("targetModId")]
            require(len(matches) == 1 and matches[0].get("regularJar") is True
                    and matches[0].get("sha256") == evidence.get("targetJarSha256"),
                    f"Inherited dependency is not uniquely bound in ModList: {lane}")
            loaded = matches[0]
            jar = Path(loaded["path"])
            bound = evidence.get("loadedJar") or {}
            require(os.path.normcase(str(jar.resolve())) == os.path.normcase(str(Path(bound.get("path", "")).resolve()))
                    and sha(jar) == bound.get("sha256") == loaded["sha256"]
                    and loaded["modId"] in declared_mod_ids(jar),
                    f"Inherited dependency JAR readback differs: {lane}")
            resources = evidence.get("resources") or []
            absent_entries = evidence.get("absentEntries") or []
            with zipfile.ZipFile(jar) as archive:
                names = set(archive.namelist())
                for resource in resources:
                    require(hashlib.sha256(archive.read(resource["entry"])).hexdigest() == resource["sha256"]
                            == sha(resource["input"]["path"]), f"Inherited dependency resource changed: {lane}")
                for entry in absent_entries:
                    require(entry.startswith("assets/") and entry not in names,
                            f"Inherited dependency JAR defines absent entry {entry}: {lane}")
            for other in inventory:
                if other.get("regularJar") is not True or Path(other["path"]).resolve() == jar.resolve():
                    continue
                require(sha(other["path"]) == other["sha256"], f"Other loaded JAR changed: {lane}")
                with zipfile.ZipFile(other["path"]) as archive:
                    other_names = set(archive.namelist())
                    require(not any(resource["entry"] in other_names for resource in resources),
                            f"Inherited resource is also provided by another loaded JAR: {lane}")
                    require(not any(entry in other_names for entry in absent_entries),
                            f"Inherited absent entry is provided by another loaded JAR: {lane}")
        else:
            absent_entries = evidence.get("absentEntries") or []
            resources_list = evidence.get("resources") or []
            loaded_jar = evidence.get("loadedJar") or {}
            if loaded_jar.get("path"):
                jar_path = Path(loaded_jar["path"])
                require(sha(jar_path) == jar_sha == loaded_jar.get("sha256"),
                        f"Primary JAR readback differs for inherited resource evidence: {lane}")
                with zipfile.ZipFile(jar_path) as archive:
                    names = set(archive.namelist())
                    for resource in resources_list:
                        require(sha_bytes(archive.read(resource["entry"])) == resource["sha256"]
                                == sha(resource["input"]["path"]),
                                f"Primary inherited resource {resource['entry']} changed or differs from 1.21.1 input: {lane}")
                    for entry in absent_entries:
                        require(entry.startswith("assets/") and entry not in names,
                                f"Candidate JAR defines absent entry {entry}: {lane}")
        resources = evidence.get("resources") or []
        absent_entries = evidence.get("absentEntries") or []
        require((resources or absent_entries) and all(r["sha256"] == r["input"]["sha256"] for r in resources),
                f"Inherited resource evidence has a resource that differs from its 1.21.1 input: {lane}")
        game_log = audit.get("gameLog")
        require(game_log is not None and evidence.get("gameLogLines") and evidence.get("baselineLines"),
                f"Inherited resource evidence lacks its game-log or baseline lines: {lane}")
        game = Path(game_log["path"]).read_text(encoding="utf-8").splitlines()
        baseline = Path(evidence["baselineLog"]["path"]).read_text(encoding="utf-8").splitlines()
        rename = evidence.get("platformThreadRename")
        event_rename = evidence.get("platformEventRename")
        id_re = re.compile(r"^([a-z0-9_.-]+):([a-z0-9_./-]+)$")
        if event_rename is not None:
            require(isinstance(event_rename, dict), f"Malformed platformEventRename: {lane}")
            ev_rule = event_rename.get("rule")
            if ev_rule == "vanilla-1211-modelbakery-missing-item-model-to-2612-modelmanager":
                item_match = id_re.fullmatch(str(event_rename.get("item", "")))
                require(item_match is not None, f"Invalid platformEventRename item: {lane}")
                ev_ns, ev_path = item_match.groups()
                require(f"assets/{ev_ns}/items/{ev_path}.json" in absent_entries
                        and f"assets/{ev_ns}/models/item/{ev_path}.json" in absent_entries,
                        f"Missing absentEntries proof for ModelBakery item rename: {lane}")
            elif ev_rule == "vanilla-1211-blockstatemodelloader-missing-variant-to-2612-modelmanager":
                blk_match = id_re.fullmatch(str(event_rename.get("block", "")))
                require(blk_match is not None and blk_match.group(1) == evidence.get("targetModId"),
                        f"Invalid platformEventRename block: {lane}")
                b_ns, b_path = blk_match.groups()
                v_props = str(event_rename.get("variant", ""))
                bs_entry = f"assets/{b_ns}/blockstates/{b_path}.json"
                require(any(r.get("entry") == bs_entry for r in resources)
                        and (evidence.get("loadedJar") or {}).get("path"),
                        f"Missing checked blockstate resource {bs_entry}: {lane}")
                with zipfile.ZipFile(Path(evidence["loadedJar"]["path"])) as archive:
                    bs_doc = json.loads(archive.read(bs_entry).decode("utf-8"))
                require(isinstance(bs_doc, dict) and "multipart" not in bs_doc
                        and isinstance(bs_doc.get("variants"), dict),
                        f"Blockstate {bs_entry} is not a pure variants JSON: {lane}")
                s_props = _parse_variant_props(v_props)
                require(not any(_variant_key_covers(vk, s_props) for vk in bs_doc["variants"]),
                        f"Blockstate {bs_entry} already covers variant {v_props!r}: {lane}")
            elif ev_rule == "vanilla-1211-spriteloader-texture-mip-limit-to-2612-atlas-drop":
                import struct
                atlas_match = id_re.fullmatch(str(event_rename.get("atlas", "")))
                tex_match = id_re.fullmatch(str(event_rename.get("texture", "")))
                require(atlas_match is not None and tex_match is not None
                        and tex_match.group(1) == evidence.get("targetModId"),
                        f"Invalid platformEventRename atlas/texture: {lane}")
                t_ns, t_path = tex_match.groups()
                clean_path = t_path[:-4] if t_path.lower().endswith(".png") else t_path
                tex_entry = f"assets/{t_ns}/textures/{clean_path}.png"
                exp_w = int(event_rename["width"])
                exp_h = int(event_rename["height"])
                b_from = int(event_rename["baselineFromMip"])
                from_mip = int(event_rename["fromMip"])
                to_mip = int(event_rename["toMip"])
                min_pot = int(event_rename["minPowerOfTwo"])
                require(0 <= to_mip < b_from <= from_mip and (1 << to_mip) == min_pot,
                        f"Invalid miplevel math in platformEventRename: {lane}")
                require(any(r.get("entry") == tex_entry for r in resources)
                        and (evidence.get("loadedJar") or {}).get("path"),
                        f"Missing checked texture resource {tex_entry}: {lane}")
                with zipfile.ZipFile(Path(evidence["loadedJar"]["path"])) as archive:
                    png = archive.read(tex_entry)
                require(len(png) >= 24 and png[:8] == b"\x89PNG\r\n\x1a\n" and png[12:16] == b"IHDR",
                        f"Invalid PNG header for {tex_entry}: {lane}")
                w, h = struct.unpack(">II", png[16:24])
                require(w == exp_w and h == exp_h and min(w & -w, h & -h) == min_pot,
                        f"PNG dimensions {w}x{h} do not match SpriteLoader evidence: {lane}")
            else:
                raise ValueError(f"Unsupported platformEventRename rule {ev_rule!r}: {lane}")

        def baseline_text(line):
            # A pinned platform thread rename (a vanilla 26.1.2 thread name for the same code) applies to the thread only.
            text = LOG_TIMESTAMP.sub("", line)
            if rename and text.startswith(f"[{rename['from']}/"):
                text = f"[{rename['to']}/" + text[len(rename["from"]) + 2:]
            if event_rename is not None:
                ev_rule = event_rename.get("rule")
                if ev_rule == "vanilla-1211-modelbakery-missing-item-model-to-2612-modelmanager":
                    ev_ns, ev_path = str(event_rename["item"]).split(":", 1)
                    old_console = (f" [minecraft/ModelBakery]: Unable to load model: '{ev_ns}:item/{ev_path}' "
                                   f"referenced from: {ev_ns}:item/{ev_path}: java.io.FileNotFoundException: "
                                   f"{ev_ns}:models/item/{ev_path}.json")
                    old_game = (f" [net.minecraft.client.resources.model.ModelBakery/]: Unable to load model: '{ev_ns}:item/{ev_path}' "
                                f"referenced from: {ev_ns}:item/{ev_path}: java.io.FileNotFoundException: "
                                f"{ev_ns}:models/item/{ev_path}.json")
                    if text.endswith(old_console):
                        text = text[:-len(old_console)] + f" [minecraft/ModelManager]: Missing item model for location {ev_ns}:{ev_path}"
                    elif text.endswith(old_game):
                        text = text[:-len(old_game)] + f" [net.minecraft.client.resources.model.ModelManager/]: Missing item model for location {ev_ns}:{ev_path}"
                elif ev_rule == "vanilla-1211-blockstatemodelloader-missing-variant-to-2612-modelmanager":
                    b_ns, b_path = str(event_rename["block"]).split(":", 1)
                    v_props = str(event_rename.get("variant", ""))
                    old_console = (f" [minecraft/BlockStateModelLoader]: Exception loading blockstate definition: "
                                   f"'{b_ns}:blockstates/{b_path}.json' missing model for variant: '{b_ns}:{b_path}#{v_props}'")
                    old_game = (f" [net.minecraft.client.resources.model.BlockStateModelLoader/]: Exception loading blockstate definition: "
                                f"'{b_ns}:blockstates/{b_path}.json' missing model for variant: '{b_ns}:{b_path}#{v_props}'")
                    bracket = f"[{v_props}]" if v_props else ""
                    if text.endswith(old_console):
                        text = text[:-len(old_console)] + f" [minecraft/ModelManager]: Missing model for variant: 'Block{{{b_ns}:{b_path}}}{bracket}'"
                    elif text.endswith(old_game):
                        text = text[:-len(old_game)] + f" [net.minecraft.client.resources.model.ModelManager/]: Missing model for variant: 'Block{{{b_ns}:{b_path}}}{bracket}'"
                elif ev_rule == "vanilla-1211-spriteloader-texture-mip-limit-to-2612-atlas-drop":
                    t_id = str(event_rename["texture"])
                    w, h = int(event_rename["width"]), int(event_rename["height"])
                    b_from, from_mip = int(event_rename["baselineFromMip"]), int(event_rename["fromMip"])
                    to_mip, min_pot = int(event_rename["toMip"]), int(event_rename["minPowerOfTwo"])
                    atlas = str(event_rename["atlas"])
                    old_console = f" [minecraft/SpriteLoader]: Texture {t_id} with size {w}x{h} limits mip level from {b_from} to {to_mip}"
                    old_game = f" [net.minecraft.client.renderer.texture.SpriteLoader/]: Texture {t_id} with size {w}x{h} limits mip level from {b_from} to {to_mip}"
                    if text.endswith(old_console):
                        text = text[:-len(old_console)] + f" [minecraft/SpriteLoader]: {atlas}: dropping miplevel from {from_mip} to {to_mip}, because of minimum power of two: {min_pot}"
                    elif text.endswith(old_game):
                        text = text[:-len(old_game)] + f" [net.minecraft.client.renderer.texture.SpriteLoader/]: {atlas}: dropping miplevel from {from_mip} to {to_mip}, because of minimum power of two: {min_pot}"
            return text
        if evidence.get("baselineFormat") == "console":
            log_path = audit.get("logPath")
            require(log_path and audit.get("logSha256") and sha(log_path) == audit["logSha256"],
                    f"Inherited console evidence lacks verified console log: {lane}")
            console_lines = evidence.get("consoleLines")
            require(console_lines and len(evidence["gameLogLines"]) >= len(console_lines)
                    and len(evidence["baselineLines"]) >= max(len(evidence["gameLogLines"]), len(console_lines)),
                    f"Inherited resource evidence lacks matching console/baseline line counts: {lane}")
            console = Path(log_path).read_text(encoding="utf-8").splitlines()
            console_texts = {LOG_TIMESTAMP.sub("", console[n - 1]) for n in console_lines}
            baseline_texts = {baseline_text(baseline[n - 1]) for n in evidence["baselineLines"]}
            require(len(console_texts | baseline_texts) == 1,
                    f"Inherited resource line is not verbatim in the 1.21.1 baseline: {lane}")
            header_re = re.compile(r"^\[([^\]/]+)/([A-Z]+)\] \[([^\]]+)\]: (.*)$")
            c_match = header_re.fullmatch(next(iter(console_texts)))
            require(c_match is not None and "/" in c_match.group(3),
                    f"Malformed console log event header for inherited resource: {lane}")
            c_thread, c_level, c_logger, c_msg = c_match.groups()
            simple_class = c_logger.split("/", 1)[1]
            for n in evidence["gameLogLines"]:
                g_match = header_re.fullmatch(LOG_TIMESTAMP.sub("", game[n - 1]))
                require(g_match is not None and g_match.group(1) == c_thread and g_match.group(2) == c_level
                        and g_match.group(3).endswith(f".{simple_class}/") and g_match.group(4) == c_msg,
                        f"Game log event does not match inherited console event: {lane}")
        else:
            require(len(evidence["baselineLines"]) >= len(evidence["gameLogLines"]),
                    f"Inherited resource evidence lacks its game-log or baseline lines: {lane}")
            texts = {LOG_TIMESTAMP.sub("", game[n - 1]) for n in evidence["gameLogLines"]} \
                | {baseline_text(baseline[n - 1]) for n in evidence["baselineLines"]}
            require(len(texts) == 1, f"Inherited resource line is not verbatim in the 1.21.1 baseline: {lane}")


def verify_entity_overlays(harness, dependencies, content, integrations):
    """Tie the registered description providers to the mob seen on both sides."""
    requested = set(integrations) & {"jade", "theoneprobe"}
    loaded = {mid for dep in dependencies if dep["observedInModList"] for mid in dep["modIds"]}
    require(requested and requested <= loaded, "Entity overlay dependency was not loaded")
    evidence = harness.get("entityOverlayEvidence")
    subject = content.get("observations", {}).get("MOB/golems:golem", {})
    require(isinstance(evidence, dict) and evidence.get("entity") == "golems:golem"
            and evidence.get("material") == "golems:coal" and subject.get("clientLoaded") is True
            and subject.get("uuid") and evidence.get("uuid") == subject["uuid"],
            "The overlay must describe the observed coal golem")
    providers = evidence.get("providers")
    require(isinstance(providers, dict) and set(providers) == requested, "Missing or unexpected entity overlay")
    if "jade" in requested:
        jade = providers["jade"]
        require(isinstance(jade, dict) and jade.get("uid") == "golems:jade_entity_provider"
                and type(jade.get("rows")) is int and jade["rows"] > 0, "Missing Jade golem tooltip")
    if "theoneprobe" in requested:
        top = providers["theoneprobe"]
        require(isinstance(top, dict) and top.get("uid") == "golems" and isinstance(top.get("rows"), dict)
                and all(type(top["rows"].get(mode)) is int and top["rows"][mode] > 0 for mode in ("NORMAL", "EXTENDED")),
                "Missing normal or extended The One Probe golem description")
    return evidence


def verify_botania_block_provider(harness, dependencies):
    loaded = {mid for dependency in dependencies if dependency["observedInModList"] for mid in dependency["modIds"]}
    require({"botania", "patchouli"} <= loaded, "Botania provider proof requires both pinned mods")
    botania = harness.get("botaniaBlockProvider")
    require(isinstance(botania, dict) and botania.get("passed") is True
            and botania.get("provider") == "botania:dirt_rod",
            "Missing Construction Wand block provider evidence")
    expected_counts = {"manaBefore": 150, "availableBefore": 2, "stoneRemaining": 1, "manaAfterStone": 150,
                       "dirtRemaining": 0, "manaAfterDirt": 75, "availableAfter": 0}
    boundary = botania.get("boundary")
    require(isinstance(boundary, dict) and all(type(boundary.get(k)) is int and boundary[k] == v
            for k, v in {"nativeAt75": 0, "nativeAt76": 1, "wandAt76": 1}.items()),
            "Missing comparison to native Botania at the one-use mana threshold")
    require(all(type(botania.get(k)) is int and botania[k] == v for k, v in expected_counts.items()),
            "Incorrect Botania block count, unsupported block result, or mana consumption")
    return botania


def verify_lane(directory, lane, jar_sha, mod_id):
    directory = Path(directory).resolve(strict=True)
    run = read(directory / "validation-run.json")
    require(run["passed"] is True and run["lane"] == lane, f"Failed/wrong lane: {lane}")
    scenarios = SCENARIOS[lane]
    if lane == "gametest" and run.get("gameTestMode", "smoke") == "upstream":
        scenarios = UPSTREAM_GAMETEST_SCENARIOS
    baseline = read(directory / "original-source-baseline.json")
    no_items = baseline["expectedContentManifest"].get("noItemRegistrations") is True
    require(baseline["originalSourceVerified"] is True
            and baseline["originalSource"].get("noItemRegistrations", False) is no_items
            and run.get("noItemRegistrations", False) is no_items,
            f"Zero-item manifest claim differs between baseline and run: {lane}")
    if no_items:
        require(baseline["expectedRegisteredItemCount"] == 0
                and baseline["originalSource"]["derivedRegisteredItemIds"] in ([], None)
                and baseline["originalSource"]["noItemRegistrationCompleteness"]["otherJvmSourceCount"] == 0,
                f"Zero-item baseline is not a complete proof: {lane}")
        if lane == "client":
            scenarios = NO_ITEM_CLIENT_SCENARIOS
    require(all(v == 0 and not isinstance(v, bool) for v in run["exitResults"].values()
                if v is not None), f"Nonzero exit result: {lane}")
    verify_records(run)
    harness = read(directory / "harness.json")
    session = read(directory / "runtime-session.json")
    audit = read(directory / "log-audit.json")
    require(session["passed"] is True and session["runtimeExitValidated"] is True
            and session["harnessValidated"] is True and session["exitCode"] == 0,
            f"Native session did not exit successfully: {lane}")
    require(session["sessionId"] == harness["sessionId"]
            and session["harnessReceiptSha256"] == sha(directory / "harness.json"),
            f"Session/harness binding differs: {lane}")
    require(harness["allScenariosPassed"] is True and harness["failedCount"] == 0
            and harness["cleanupFailureCount"] == 0 and harness["processStartCount"] == 1
            and harness["worldLoadCount"] == 1, f"Incomplete native topology/scenarios: {lane}")
    require(harness["requestedScenarios"] == harness["observedScenarios"] == scenarios
            and harness["scenarioCount"] == len(scenarios), f"Wrong scenarios: {lane}")
    require(all(s["passed"] is True and s["cleanupPassed"] is True
                and s["unexecuted"] is False for s in harness["scenarios"]),
            f"Failed scenario or cleanup: {lane}")
    require(harness["target"]["modId"] == mod_id
            and harness["target"]["jarSha256"] == jar_sha
            and harness["target"]["originIsExpectedRegularJar"] is True,
            f"Wrong loaded JAR: {lane}")
    require(audit.get("runtimeWarningPolicy") == "verified-upstream-and-vanilla.v2",
            f"Runtime log audit predates the functional warning policy: {lane}")
    require(audit["passed"] is True and audit["findingCount"] == 0, f"Strict log failure: {lane}")
    dependencies = verify_pinned_dependencies(run, harness, lane)
    jei = None
    config = Path(run["targetConfig"]["path"]).read_text(encoding="utf-8-sig").splitlines()
    integrations = next((row.split("=", 1)[1].split(";") for row in config if row.startswith("runtimeIntegrations=")), [])
    botania = None
    if lane == "gametest" and mod_id == "constructionwand" and "botania" in integrations:
        botania = verify_botania_block_provider(harness, dependencies)
    if lane == "client" and "jei" in integrations:
        require(any("jei" in dependency["modIds"] and dependency["observedInModList"] for dependency in dependencies),
                "JEI feature evidence requires a verified, loaded JEI JAR")
        jei = harness.get("jeiFeatureEvidence", {})
        observed = jei.get("visibleTargetItemIds", [])
        expected = read(directory / "expected-content-manifest.json")["expectedRegisteredItemIds"]
        require(jei.get("passed") is True and observed and observed == sorted(set(observed))
                and set(observed) <= set(expected), "JEI feature evidence does not prove visible target items")
    verify_records(harness)
    verify_records(audit)
    import vanilla_sound_evidence
    import verify_gametest_warnings
    verify_gametest_warnings.verify(audit, lane, directory)
    vanilla_sound_evidence.verify_audit(audit, harness, directory)
    verify_inherited_log_conditions(audit, lane, jar_sha, mod_id, harness)
    verify_missing_model_texture_conditions(audit, harness, lane, jar_sha, mod_id)
    verify_external_mixin_refmap_conditions(audit, run, harness, lane, jar_sha, mod_id)
    verify_empty_tag_recipe_placement_conditions(audit, run, harness, lane, jar_sha, mod_id)
    snapshot = read(directory / "harness-source-manifest.json")
    require(run["harnessSource"]["unchanged"] is True
            and run["harnessSource"]["beforeRootSha256"] == run["harnessSource"]["afterRootSha256"]
            == snapshot["rootSha256"], f"Harness drift: {lane}")
    canonical = "".join(f"{f['path']}|{f['bytes']}|{f['sha256']}\n" for f in snapshot["files"])
    require(hashlib.sha256(canonical.encode()).hexdigest() == snapshot["rootSha256"],
            "Source manifest digest is inconsistent")
    require(len(snapshot["files"]) == snapshot["fileCount"], "Source manifest count differs")
    source_root = Path(snapshot["projectRoot"]).resolve()
    excluded = {"build", ".gradle", ".minecraft-mod-testing", ".modporter", ".agents"}
    # Prune top-level runtime trees before walking. Each one can contain many complete Gradle builds and saves.
    live_paths = set()
    pending = [source_root]
    while pending:
        parent = pending.pop()
        for path in parent.iterdir():
            if parent == source_root and path.name in excluded and path.is_dir():
                continue
            require(not path.is_symlink() and not getattr(path, "is_junction", lambda: False)(),
                    f"Linked validation input: {path}")
            if path.is_dir():
                pending.append(path)
            elif parent != source_root or path.name not in {"AGENTS.md", "mod-build.ps1", "mod-build.cmd"}:
                live_paths.add(path.relative_to(source_root).as_posix())
    require(live_paths == {f["path"] for f in snapshot["files"]}, "Harness source file set changed")
    for file in snapshot["files"]:
        path = Path(snapshot["projectRoot"]) / file["path"]
        require(path.resolve().is_relative_to(Path(snapshot["projectRoot"]).resolve()),
                "Source manifest path escapes")
        require(sha(path) == file["sha256"] and path.stat().st_size == file["bytes"],
                f"Harness file changed after run: {path}")
    if lane == "client" and no_items:
        manifest = read(directory / "expected-content-manifest.json")
        require(manifest.get("noItemRegistrations") is True and manifest["expectedRegisteredItemIds"] == [],
                "Sealed client manifest is not the proven-empty manifest")
        trace = read(directory / "client-creative-render-trace.json")
        verify_records(trace)
        require(trace["sessionId"] == harness["sessionId"] and trace["targetModId"] == mod_id,
                "Creative trace session or target differs")
        for flag in ("registeredItemSetExactMatch", "noItemRegistrations", "targetNamespaceAbsentFromCreativeTabs",
                     "nativeScreenCloseObserved", "mousePositionRestored", "inventoryBaselineRestored"):
            require(trace[flag] is True, f"Zero-item creative trace invariant failed: {flag}")
        require(trace["expectedRegisteredItemIds"] == [] and trace["observedRegisteredItemIds"] == []
                and trace["tabs"] == [] and trace["screenshots"] == [] and trace["screenshotCount"] == 0,
                "Zero-item client lane observed target content")
        require(read(directory / "pristine-world-post-run.json")["passed"] is True,
                "Original saved-world fixture changed")
        for flag in ("naturalExitRequested", "nativeOverworldSaveObserved",
                     "integratedServerStoppedEventObserved", "serverPlayerStateRestored", "noItemRegistrations"):
            require(harness[flag] is True, f"Client state/save/exit missing: {flag}")
        require(harness["expectedRegisteredItemCount"] == harness["observedRegisteredItemCount"] == 0
                and harness["creativeTargetStackCount"] == harness["targetSlotCount"] == 0
                and harness["screenshotCount"] == 0,
                "Zero-item client lane counted target content")
        require(not (directory / "screenshots").exists() or not list((directory / "screenshots").glob("*.png")),
                "Zero-item client lane wrote screenshots")
    elif lane == "client":
        trace = read(directory / "client-creative-render-trace.json")
        verify_records(trace)
        require(trace["sessionId"] == harness["sessionId"] and trace["targetModId"] == mod_id,
                "Creative trace session or target differs")
        for flag in ("registeredItemSetExactMatch", "occupiedSlotCoverageExact", "targetSlotCoverageExact",
                     "registeredDefaultGuiModelCoverageExact",
                     "nativeScreenCloseObserved", "mousePositionRestored", "inventoryBaselineRestored"):
            require(trace[flag] is True, f"Creative trace invariant failed: {flag}")
        expected_ids = trace["expectedRegisteredItemIds"]
        partition_lists = [
            trace["displayedDefaultItemIds"],
            trace["displayedCustomStackItemIds"],
            trace["searchTabOnlyItemIds"],
            trace["untabbedRegisteredItemIds"],
        ]
        partition_sets = [set(items) for items in partition_lists]
        for items, seen in zip(partition_lists, partition_sets):
            require(len(items) == len(seen), "Creative item partition contains duplicate IDs")
        require(sum(len(s) for s in partition_sets) == len(set().union(*partition_sets)),
                "Creative item partition lists are not pairwise disjoint")
        require(expected_ids == sorted(expected_ids) and sorted(set().union(*partition_sets)) == expected_ids,
                "Creative item partition does not equal expectedRegisteredItemIds")
        for screenshot in trace["screenshots"]:
            require(screenshot["asynchronousReadbackComplete"] is True
                    and screenshot["renderFramePostObserved"] is True
                    and screenshot["decodedPng"]["fullyDecoded"] is True,
                    "Incomplete native framebuffer capture")
        require(read(directory / "pristine-world-post-run.json")["passed"] is True,
                "Original saved-world fixture changed")
        for flag in ("naturalExitRequested", "nativeOverworldSaveObserved",
                     "integratedServerStoppedEventObserved", "serverPlayerStateRestored"):
            require(harness[flag] is True, f"Client state/save/exit missing: {flag}")
        require(harness["expectedRegisteredItemCount"] == harness["observedRegisteredItemCount"]
                == harness.get("registeredDefaultGuiModelVerifiedCount") == len(expected_ids) > 0,
                "Registered item GUI model verification count incomplete")
        require(harness.get("registeredDefaultGuiModelCoverageExact") is True,
                "Registered item default GUI model coverage invariant failed")
        require(harness["creativeTargetStackCount"] > 0,
                "Client creative tabs recorded no target stacks")
        require(harness["occupiedSlotCount"] == harness["occupiedSlotIconEvidenceCount"] > 0
                and harness["targetSlotCount"] == harness["targetSlotIconEvidenceCount"] > 0
                and harness["occupiedSlotIconExceptionCount"] == harness["targetSlotIconExceptionCount"] == 0,
                "Client icon coverage incomplete")
        require(len(list((directory / "screenshots").glob("*.png"))) == harness["screenshotCount"] > 0,
                "Client screenshot set incomplete")
    elif lane == "gametest":
        verified, test_count = verify_gametest_report(directory, run)
        require(verified == scenarios, "GameTest mode and scenarios differ")
    else:
        require(harness["nativeOverworldSaveObserved"] is True
                and harness["serverStoppedEventObserved"] is True,
                "Server save or normal stop not observed")
    # Report the platform and development-only conditions this lane's log audit allowed.
    notes = {}
    for allowed in audit.get("allowedConditions", []):
        note = allowed.get("note") or (allowed.get("evidence") or {}).get("note")
        if note:
            notes.setdefault(allowed["conditionId"], dict(conditionId=allowed["conditionId"], note=note, lines=[]))["lines"].append(allowed["line"])
    result = dict(passed=True, receipt=artifact(directory / "validation-run.json"), pinnedRuntimeDependencies=dependencies,
                  sourceSha256=snapshot["rootSha256"], processStartCount=1, worldLoadCount=1,
                  scenarioCount=len(scenarios), unknownLogFindingCount=0, logConditionNotes=list(notes.values()))
    if lane == "client":
        result["dimensionVisits"] = dimensions.verify_sealed_client(run, jar_sha)
        if mod_id == "golems" and set(integrations) & {"jade", "theoneprobe"}:
            result["entityOverlayEvidence"] = verify_entity_overlays(
                harness, dependencies, result["dimensionVisits"]["worldContent"], integrations)
    if botania is not None:
        result["botaniaBlockProvider"] = botania
    if jei is not None:
        result["jeiIngredientVisibility"] = jei
    return result


ARCHIVE_SCHEMA = "modporter.route-archive.v1"
ARCHIVE_MANIFEST = "META-INF/MANIFEST.MF"
SIMPLE_RELOCATOR = "com.github.jengelman.gradle.plugins.shadow.relocation.SimpleRelocator"
PACKAGE = re.compile(r"[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*")
LICENSE_FILE = re.compile(r"(?i)(?:licen[cs]e|copying)(?:\.[A-Za-z0-9]+)?")
# License material by name: license, licence or copying anywhere in a file or directory name, in any case
# (LICENSE, TEMPLATE_LICENSE.txt, LICENSE-ASSETS.txt, ASSETS_LICENSE.txt, ASSET_LICENSE, licenses/, COPYING.LESSER).
LICENSE_NAMED = re.compile(r"(?i)licen[cs]e|copying")
# ModPorter's own license-named root entry: the support license it writes for generated Apache-2.0 support sources
# (Neo2612ProvenancePass), byte for byte the producer JAR's META-INF/modporter/LICENSE.
SUPPORT_LICENSE_ROOT = "MODPORTER-LICENSES"
SUPPORT_LICENSE_FILE = "neoforge-26.1.2/Apache-2.0.txt"
SUPPORT_LICENSE_RESOURCE = "META-INF/modporter/LICENSE"
# No-root-license carry-over (lead decision, library round 6B): an input without a primary root license file
# (LICENSE_FILE) is accepted only when the candidate carries exactly that state; nothing is waived and no license text is
# ever written.
LICENSE_CARRY_OVER_RULE = "modporter.inherited-no-root-license.v1"
LICENSE_CARRY_OVER_NOTE = "inherited: upstream has no root license file; declared license carried unchanged"
MODS_TOML_SOURCES = ("src/main/resources/META-INF/neoforge.mods.toml", "src/main/templates/META-INF/neoforge.mods.toml")
SHIPPED_RESOURCE_ROOTS = ("src/main/resources", "src/generated/resources")
ROUTE_ROOT = Path(__file__).resolve().parents[1] / "backends/neoforge-1.21.1-to-neoforge-26.1.2"
VALIDATION_SCRIPTS = ROUTE_ROOT / "validation/scripts"
RELOCATED_CLASS_CHECK = VALIDATION_SCRIPTS / "RelocatedClassCheck.java"
DATAGEN_APPLICABILITY = VALIDATION_SCRIPTS / "datagen_applicability.py"
DATAGEN_LOG_AUDIT = VALIDATION_SCRIPTS / "datagen_log_audit.py"
DATAGEN_EQUIVALENCE = VALIDATION_SCRIPTS / "datagen_equivalence.py"
AIR_LOOT_TEMPLATE = ROUTE_ROOT / "src/main/resources/rules/neoforge1211to2612/LegacyAirLootItem.java.template"
TRIM_PATTERN_BINDINGS = AIR_LOOT_TEMPLATE.parent / "vanilla-trim-patterns.json"
# Generated replicas of 1.21.1 library datagen helpers (Neo2612LibraryDatagen; with datagen-contracts.json): a candidate
# holding one is judged by its output.
DATAGEN_REPLICA_SOURCES = ("LegacyRecipeHelpers.java", "LegacyRecipeProvider.java", "LegacyCookingRecipes.java", "LegacyDatagenDefaults.java", "LegacySmithingTrimRecipes.java")


def datagen_replicas(module):
    """The generated 1.21.1 datagen helper replicas and contract manifest of a candidate module (relative paths)."""
    found = sorted(p.relative_to(module).as_posix() for name in DATAGEN_REPLICA_SOURCES
                   for p in (module / "src/main/java/com/modporter/generated").glob(f"*/v2612/datagen/{name}"))
    manifest = module / "src/main/resources/META-INF/modporter/datagen-contracts.json"
    return found + ([manifest.relative_to(module).as_posix()] if manifest.is_file() else [])


def verify_datagen_equivalence(report_path, module, input_root, datagen):
    """The recipe and loot table JSON comparison with the 1.21.1 data run (modporter.datagen-equivalence.v1), re-derived:
    the baseline record copy, the candidate's generated files (the ones the datagen evidence binds) and the input."""
    import importlib.util
    spec = importlib.util.spec_from_file_location("datagen_equivalence", DATAGEN_EQUIVALENCE)
    equivalence = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(equivalence)
    report = read(report_path)
    require(report.get("schema") == equivalence.SCHEMA and report["passed"] is True, "Datagen equivalence did not pass")
    record = Path(report["baseline"]["record"])
    require(sha(record) == report["baseline"]["recordSha256"], "Datagen baseline record changed")
    generated = module / "src/generated/resources"
    require(Path(report["candidate"]["root"]).resolve() == generated.resolve(), "Datagen equivalence compared another tree")
    derived = equivalence.run(record, generated, equivalence.tree_digest(input_root), module, AIR_LOOT_TEMPLATE, input_root, TRIM_PATTERN_BINDINGS)
    require(derived["passed"] is True and derived["candidate"]["files"] == report["candidate"]["files"]
            and derived["baseline"]["files"] == report["baseline"]["files"]
            and derived["carried"] == report.get("carried")
            and derived["supportContracts"] == report.get("supportContracts", []), "Datagen equivalence does not re-derive")
    for name, expected in derived["candidate"]["files"].items():
        require(datagen["files"].get(name) == expected, f"Compared file is not the data run's output: {name}")
    for name, expected in (derived["carried"] or {}).get("files", {}).items():
        require((datagen.get("carried") or {}).get(name) == expected, f"Compared carried file is not a checked/packaged output: {name}")
    return dict(rule=equivalence.SCHEMA, report=artifact(report_path), baselineRecord=artifact(record),
                comparedCount=derived["comparedCount"], rules=derived["rules"], supportContracts=derived["supportContracts"], dependency=artifact(DATAGEN_EQUIVALENCE))


def verify_datagen_log_audit(datagen, project, source_module, jars, input_root=None):
    """The data run's log audit (modporter.datagen-log-audit.v1) re-derives unchanged from the run's log, the candidate and
    the pinned known log conditions, and no built JAR provides, requires or ships a development dependency whose WARN
    line it allowed (or holds that line's evidence strings). A control data run (modporter.datagen-control-run.v1) the
    evidence names re-derives with it: its record, plan, generated project and log."""
    import importlib.util
    spec = importlib.util.spec_from_file_location("datagen_log_audit", DATAGEN_LOG_AUDIT)
    log_audit = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(log_audit)
    control = datagen.get("controlRun")
    if control is not None:
        require(sha(control["path"]) == control["sha256"], "Datagen control run record changed")
    derived = json.loads(json.dumps(log_audit.audit(project, source_module or "", datagen["runtimeLog"],
                                                    control_run=None if control is None else control["path"],
                                                    input_root=input_root)))
    require(derived["passed"] is True and derived["findingCount"] == 0, "Datagen log audit has findings")
    record = datagen.get("logAudit")
    if record is None:
        # Evidence written before the log audit existed: valid only for a log with no allowed line.
        require(derived["allowedConditionCount"] == 0, "Datagen evidence has no log audit for its allowed lines")
        return dict(rule=log_audit.RULE, audit=None, allowedConditionCount=0, devDependencies=[],
                    dependency=artifact(DATAGEN_LOG_AUDIT))
    require(sha(record["path"]) == record["sha256"], "Datagen log audit changed")
    stored = read(record["path"])
    policy = stored.get("policy", {})
    require(policy.get("sha256") == derived["policy"]["sha256"]
            and artifact(policy["path"])["sha256"] == policy["sha256"], "Datagen log audit policy changed")
    # An isolated adapter runs an exact copy of the reviewed policy. Re-derive against the canonical
    # bytes, binding the copy above, and normalize only its location; every policy field and finding stays exact.
    relocated = dict(stored, policy=dict(policy, path=derived["policy"]["path"]))
    require(relocated == derived, "Datagen log audit does not re-derive")
    require(datagen.get("runtimeAllowedConditionCount") == derived["allowedConditionCount"],
            "Datagen allowed-line count drifted")
    return dict(rule=log_audit.RULE, audit=artifact(record["path"]), allowedConditionCount=derived["allowedConditionCount"],
                devDependencies=log_audit.verify_not_shipped(derived, [Path(j) for j in jars]),
                controlRun=None if control is None else dict(rule=log_audit.CONTROL_RULE, record=artifact(control["path"]),
                                                             passed=derived["controlRun"]["passed"]),
                dependency=artifact(DATAGEN_LOG_AUDIT))


def verify_datagen_not_applicable(datagen, project, input_root, source_module, input_jar=None, candidate_jar=None):
    """A declared data run recorded as not applicable (modporter.datagen-not-applicable.v1): its run passed, and the
    proof re-derives unchanged from the candidate, the 1.21.1 input and the run's own log."""
    import importlib.util
    spec = importlib.util.spec_from_file_location("datagen_applicability", DATAGEN_APPLICABILITY)
    applicability = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(applicability)
    record = datagen.get("notApplicable") or {}
    rule = record.get("rule")
    require(rule in (applicability.RULE, applicability.RETAINED_RULE), "Not-applicable datagen names no known rule")
    require(len(datagen["dataRuns"]) == 1 and datagen["generatedJsonCount"] == 0 and datagen["files"] == {}
            and sha(datagen["buildFile"]["path"]) == datagen["buildFile"]["sha256"], "No-datagen claim drifted")
    require(datagen["passed"] is True and datagen["runtimeWarnErrorFatalCount"] == 0, "Datagen failed")
    require(sha(datagen["runtimeLog"]) == datagen["runtimeLogSha256"], "Datagen identity drift")
    require(read(datagen["receipt"])["passed"] is True, "Datagen command failed")
    proof_path = Path(record["proof"]["path"])
    require(sha(proof_path) == record["proof"]["sha256"], "Datagen applicability proof changed")
    retained = rule == applicability.RETAINED_RULE
    derived = json.loads(json.dumps(applicability.prove(project, input_root, source_module or "", datagen["runtimeLog"],
                                                      allow_retained=retained)))
    require(derived["proven"] is True and read(proof_path) == derived, "Datagen applicability proof does not re-derive")
    result = dict(rule=rule, proof=artifact(proof_path), dependency=artifact(DATAGEN_APPLICABILITY))
    if retained:
        require(input_jar is not None and candidate_jar is not None, "Retained data needs both exact archive files")
        files = derived["retainedInput"]["files"]
        for label, path in (("1.21.1 input", input_jar), ("26.1.2 candidate", candidate_jar)):
            with zipfile.ZipFile(path) as archive:
                names = Counter(archive.namelist())
                for name, expected in files.items():
                    require(names[name] == 1 and hashlib.sha256(archive.read(name)).hexdigest() == expected,
                            f"{label} archive did not retain exactly one version of {name}")
        result["retainedInput"] = dict(fileCount=len(files), inputArchive=artifact(input_jar),
                                       candidateArchive=artifact(candidate_jar))
    return result


# Task types route-archive.init.gradle may disable in the canonical build: source-format lint only.
LINT_TASK_TYPES = frozenset({
    "org.gradle.api.plugins.quality.Checkstyle", "org.gradle.api.plugins.quality.Pmd",
    "org.gradle.api.plugins.quality.CodeNarc", "com.github.spotbugs.snom.SpotBugsTask",
    "net.minecraftforge.licenser.tasks.LicenseCheck", "org.cadixdev.gradle.licenser.tasks.LicenseCheck",
    "net.minecrell.gradle.licenser.tasks.LicenseCheck", "com.diffplug.gradle.spotless.SpotlessCheck",
})
LINT_EXCLUSION_REASON = "source-format lint is outside the accepted 1.21.1 baseline's build standard"
INHERITED_TASK_FAILURE_REASON = (
    "non-core build task or unit test task whose failure also occurs on the accepted 1.21.1 input while its 1.21.1 assemble passes"
)
FORBIDDEN_INHERITED_TASK_NAMES = frozenset({
    "assemble", "jar", "shadowJar", "modporterRouteArchive", "classes", "testClasses",
    "processResources", "processTestResources", "compileJava", "compileTestJava",
    "compileKotlin", "compileTestKotlin", "modDevApiElements",
})
FORBIDDEN_INHERITED_TASK_TYPES = frozenset({
    *LINT_TASK_TYPES,
    "org.gradle.api.tasks.compile.AbstractCompile",
    "org.jetbrains.kotlin.gradle.tasks.AbstractKotlinCompileTool",
    "org.gradle.language.jvm.tasks.ProcessResources",
    "org.gradle.api.tasks.bundling.AbstractArchiveTask",
})


def module_directory(project, source_module):
    """The candidate's mod project: the root, or the --source-module subproject inside it."""
    if not source_module:
        return project
    require(re.fullmatch(r"[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)*", source_module) and ".." not in source_module.split("/"),
            f"Source module is not a plain project path: {source_module}")
    canonical_project = Path(project).resolve(strict=True)
    module = (canonical_project / source_module).resolve(strict=True)
    require(module.is_dir() and module.is_relative_to(canonical_project), f"Source module escapes the candidate: {source_module}")
    return module


def gradle_path(source_module):
    return ":" + source_module.replace("/", ":") if source_module else ":"


def same_path(left, right):
    return os.path.normcase(str(Path(left).resolve())) == os.path.normcase(str(Path(right).resolve()))


def license_files(root):
    return {path.name: path for path in Path(root).iterdir() if path.is_file() and LICENSE_FILE.fullmatch(path.name)}


def verify_input_licenses(project, input_root):
    """The input's root license files (LICENSE, LICENSE.txt, COPYING, ...) are the candidate's, byte for byte."""
    expected = license_files(input_root)
    actual = license_files(project)
    require(expected, "The 1.21.1 input has no root license file")
    require(sorted(expected) == sorted(actual)
            and all(expected[name].read_bytes() == actual[name].read_bytes() for name in expected),
            "Input license changed")
    return sorted(expected)


def entry_files(path):
    """Relative POSIX path -> bytes of every file a root entry holds ("" for the entry itself when it is a file)."""
    path = Path(path)

    def linked(entry):
        return entry.is_symlink() or (hasattr(entry, "is_junction") and entry.is_junction())

    require(not linked(path), f"Linked license entry refused: {path}")
    if path.is_file():
        return {"": path.read_bytes()}
    files = {}
    for child in sorted(path.rglob("*")):
        require(not linked(child), f"Linked license entry refused: {child}")
        if child.is_file():
            files[child.relative_to(path).as_posix()] = child.read_bytes()
    return files


def file_records(name, files):
    return [dict(path=f"{name}/{relative}" if relative else name, sha256=hashlib.sha256(data).hexdigest())
            for relative, data in sorted(files.items())]


def verify_root_license_files(project, input_root, support_license=None):
    """Every root file or directory of the 1.21.1 input whose name contains license, licence or copying (any position, any
    case) is the candidate's, byte for byte, whether or not a primary license file exists, and the candidate adds none.
    The one generated exception is ModPorter's support license: support_license is the producer JAR's
    SUPPORT_LICENSE_RESOURCE when the provenance declares Apache-2.0 support sources, and the candidate's
    SUPPORT_LICENSE_ROOT is then the input's tree (if any) plus exactly SUPPORT_LICENSE_FILE with those bytes."""
    def named(root):
        return {entry.name: entry for entry in Path(root).iterdir() if LICENSE_NAMED.search(entry.name)}

    inputs, candidates = named(input_root), named(project)
    records = []
    for name in sorted(set(inputs) | set(candidates)):
        if name == SUPPORT_LICENSE_ROOT and name in candidates and support_license is not None:
            require(name not in inputs or inputs[name].is_dir(), f"The 1.21.1 input's {name} is not a directory")
            expected = entry_files(inputs[name]) if name in inputs else {}
            require(expected.get(SUPPORT_LICENSE_FILE, support_license) == support_license,
                    f"The 1.21.1 input's {name}/{SUPPORT_LICENSE_FILE} is not ModPorter's support license")
            expected[SUPPORT_LICENSE_FILE] = support_license
            require(candidates[name].is_dir() and entry_files(candidates[name]) == expected,
                    f"The candidate's {name} is not the 1.21.1 input's tree plus ModPorter's support license")
            records.append(dict(name=name, kind="directory", generatedSupportLicense=SUPPORT_LICENSE_FILE,
                                files=file_records(name, expected)))
            continue
        require(name in inputs, f"The candidate root adds license material the 1.21.1 input does not have: {name}")
        require(name in candidates, f"Root license material {name} of the 1.21.1 input is not carried into the candidate")
        expected = entry_files(inputs[name])
        require(inputs[name].is_dir() == candidates[name].is_dir() and entry_files(candidates[name]) == expected,
                f"Root license material {name} differs from the 1.21.1 input")
        records.append(dict(name=name, kind="directory" if inputs[name].is_dir() else "file", files=file_records(name, expected)))
    return records


def root_listing(root):
    """Every root entry of a tree: files with their SHA-256, everything else by name."""
    return [dict(name=entry.name, kind="file", sha256=sha(entry)) if entry.is_file() else dict(name=entry.name, kind="directory")
            for entry in sorted(Path(root).iterdir(), key=lambda entry: entry.name)]


def upstream_license_material(checkout, commit):
    """The pinned upstream commit's root entry names and the blob bytes of every file under a license-named root entry
    (git ls-tree / cat-file at the commit), with the checkout at exactly that commit."""
    require(isinstance(commit, str) and re.fullmatch(r"[0-9a-f]{40}", commit), f"Upstream pin is not a full commit id: {commit!r}")

    def git(*arguments):
        result = subprocess.run(["git", "-C", str(checkout), "--no-optional-locks", *arguments], capture_output=True,
                                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        require(result.returncode == 0,
                f"git {' '.join(arguments)} failed in {checkout}: {result.stderr.decode('utf-8', 'replace').strip()}")
        return result.stdout

    require(git("rev-parse", "--verify", "HEAD^{commit}").decode("utf-8").strip().lower() == commit,
            "The upstream checkout is not at its pinned commit")
    names = sorted(name for name in git("ls-tree", "-z", "--name-only", commit).decode("utf-8").split("\0") if name)
    blobs = {}
    for record in git("ls-tree", "-r", "-z", "--full-tree", commit).decode("utf-8").split("\0"):
        if not record:
            continue
        meta, path = record.split("\t", 1)
        mode, kind, obj = meta.split()
        if not LICENSE_NAMED.search(path.split("/")[0]):
            continue
        require(kind == "blob" and mode in ("100644", "100755"), f"Upstream root license material is not a plain file: {path}")
        blobs[path] = git("cat-file", "blob", obj)
    return names, blobs


def upstream_autocrlf_blob(checkout, commit, path):
    """Working-tree bytes Git's core.autocrlf=true checkout filter produces for <commit>:<path> (respecting .gitattributes)."""
    result = subprocess.run(
        ["git", "-C", str(checkout), "--no-optional-locks", "-c", "core.autocrlf=true",
         "cat-file", "--filters", f"--path={path}", f"{commit}:{path}"],
        capture_output=True,
        creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
    )
    require(result.returncode == 0,
            f"git cat-file --filters failed for {path} in {checkout}: {result.stderr.decode('utf-8', 'replace').strip()}")
    return result.stdout


def toml_root_string(text, key, origin):
    """The one top-level `key = "..."` of a mods.toml source. Templates may hold ${...} where TOML allows none (table
    headers), so only the lines before the first table header are read, and only a one-line string without escapes."""
    found = []
    for number, line in enumerate(text.splitlines(), 1):
        if re.match(r"\s*\[", line):
            break
        if re.match(rf"\s*{re.escape(key)}\s*=", line):
            match = re.fullmatch(rf"\s*{re.escape(key)}\s*=\s*(?:\"([^\"\\]*)\"|'([^']*)')\s*(?:#.*)?", line)
            require(match, f"{origin}:{number}: {key} is not a one-line string without escapes")
            found.append((match.group(1) if match.group(1) is not None else match.group(2), number, line.strip()))
    require(len(found) == 1, f"{origin}: expected exactly one top-level {key}, found {len(found)}")
    return found[0]


def gradle_property_entries(path, name):
    """The entries of one key in a gradle.properties file, read as java.util.Properties reads a plain key=value line
    (ISO-8859-1, continuation lines followed); a matching line with an escape or a continuation fails closed."""
    entries = []
    continued = False
    for number, raw in enumerate(Path(path).read_bytes().decode("iso-8859-1").splitlines(), 1):
        line = raw.lstrip(" \t\f")
        trailing = len(line) - len(line.rstrip("\\"))
        if continued:
            continued = trailing % 2 == 1
            continue
        if not line or line[0] in "#!":
            continue
        continued = trailing % 2 == 1
        key = re.match(r"[^=:\s]*", line).group(0)
        if key != name:
            continue
        require("\\" not in line and line.isascii(), f"{path}:{number}: {name} uses an escape, a continuation or non-ASCII text")
        entries.append((re.sub(r"^[ \t\f]*[=:]?[ \t\f]*", "", line[len(key):], count=1), number, raw.strip()))
    return entries


def declared_license(root, module, label):
    """A project's declared license and its source chain: the top-level license of its one neoforge.mods.toml source,
    resolved through the root gradle.properties when the value is exactly one ${property} placeholder."""
    root, module = Path(root), Path(module)
    sources = [module / relative for relative in MODS_TOML_SOURCES if (module / relative).is_file()]
    require(len(sources) == 1, f"The {label} needs exactly one neoforge.mods.toml source, found {len(sources)}")
    value, number, line = toml_root_string(sources[0].read_text(encoding="utf-8"), "license", str(sources[0]))
    chain = [dict(path=str(sources[0]), line=number, text=line)]
    placeholder = re.fullmatch(r"\$\{([A-Za-z0-9_.-]+)\}", value)
    if placeholder is None:
        require("${" not in value, f"The {label}'s declared license is a partial template: {value}")
        return value, chain
    name = placeholder.group(1)
    properties = root / "gradle.properties"
    require(properties.is_file(), f"The {label} declares license ${{{name}}} without a root gradle.properties")
    entries = gradle_property_entries(properties, name)
    require(len(entries) == 1, f"{properties}: expected exactly one {name} entry, found {len(entries)}")
    if not same_path(module, root) and (module / "gradle.properties").is_file():
        require(not gradle_property_entries(module / "gradle.properties", name),
                f"{module / 'gradle.properties'} redefines {name}; the declared license is ambiguous")
    value, number, line = entries[0]
    chain.append(dict(path=str(properties), line=number, text=line))
    return value, chain


def archive_declared_license(archive_path):
    """The license a built JAR ships: the top-level license of its META-INF/neoforge.mods.toml."""
    with zipfile.ZipFile(archive_path) as archive:
        require("META-INF/neoforge.mods.toml" in archive.namelist(), f"{archive_path} ships no META-INF/neoforge.mods.toml")
        value = tomllib.loads(archive.read("META-INF/neoforge.mods.toml").decode("utf-8")).get("license")
    require(isinstance(value, str), f"{archive_path} ships no top-level license string")
    return value


def verify_license_carry_over(project, input_root, module, input_module, jar, input_archive, mod_id,
                              upstream_checkout=None, upstream_commit=None):
    """modporter.inherited-no-root-license.v1: the 1.21.1 input root has no primary license file (LICENSE_FILE), and the
    candidate carries exactly that state. Every condition is re-derived:
    1. no primary license file at the input root, nor at the pinned upstream commit's root when that checkout is given,
       and every file under a license-named entry of that upstream root is in the input, byte for byte;
    2. no primary license file at the candidate root either (its license-named root material is the input's, byte for
       byte: verify_root_license_files, which runs for every candidate);
    3. the declared license, recorded verbatim with its source chain, is the same string in the input, in the candidate,
       in the 1.21.1 build output's mods.toml and in the candidate JAR's;
    4. every license file the 1.21.1 build output archive ships (a non-class entry with a license-named path component)
       is this input's resource and is in the candidate JAR, byte for byte.
    No license text is written; the receipt records the note LICENSE_CARRY_OVER_NOTE."""
    require(not license_files(input_root), "The 1.21.1 input has a primary root license file; the carry-over does not apply")
    input_entries = root_listing(input_root)
    upstream = None
    if upstream_checkout is not None or upstream_commit is not None:
        require(upstream_checkout is not None and upstream_commit is not None,
                "The upstream proof needs both the pinned checkout and its commit")
        names, blobs = upstream_license_material(upstream_checkout, upstream_commit)
        primary = sorted(name for name in names if LICENSE_FILE.fullmatch(name))
        require(not primary, f"The pinned upstream commit has a primary root license file: {primary}")
        upstream_files = []
        for path, data in sorted(blobs.items()):
            local = Path(input_root) / path
            require(local.is_file(),
                    f"Root license material {path} of the pinned upstream commit is not in the 1.21.1 input byte for byte")
            local_bytes = local.read_bytes()
            if local_bytes == data:
                upstream_files.append(dict(path=path, sha256=hashlib.sha256(data).hexdigest()))
            else:
                smudged = upstream_autocrlf_blob(upstream_checkout, upstream_commit, path)
                require(local_bytes == smudged,
                        f"Root license material {path} of the pinned upstream commit is not in the 1.21.1 input byte for byte")
                upstream_files.append(dict(
                    path=path,
                    sha256=hashlib.sha256(data).hexdigest(),
                    inputSha256=hashlib.sha256(local_bytes).hexdigest(),
                    checkoutFilter="core.autocrlf=true",
                ))
        upstream = dict(checkout=str(Path(upstream_checkout).resolve()), commit=upstream_commit, rootEntries=names,
                        licenseFiles=upstream_files)
    candidate_entries = root_listing(project)
    require(not license_files(project), "The candidate root adds a primary license file the 1.21.1 input does not have")
    declared, input_chain = declared_license(input_root, input_module, "1.21.1 input")
    candidate_declared, candidate_chain = declared_license(project, module, "candidate")
    require(candidate_declared == declared,
            f"The candidate declares license {candidate_declared!r}, the 1.21.1 input {declared!r}")
    require(input_archive is not None,
            "The no-root-license carry-over needs the 1.21.1 build output archive (--input-archive)")
    require(mod_id in declared_mod_ids(input_archive), f"The 1.21.1 build output archive does not declare {mod_id}")
    shipped_input = archive_declared_license(input_archive)
    require(shipped_input == declared, f"The 1.21.1 build output ships license {shipped_input!r}, its source declares {declared!r}")
    shipped_candidate = archive_declared_license(jar)
    require(shipped_candidate == declared, f"The candidate JAR ships license {shipped_candidate!r}, not {declared!r}")
    carried = []
    with zipfile.ZipFile(input_archive) as baseline, zipfile.ZipFile(jar) as candidate:
        candidate_names = set(candidate.namelist())
        for name in sorted(baseline.namelist()):
            if name.endswith(("/", ".class")) or not any(LICENSE_NAMED.search(part) for part in name.split("/")):
                continue
            data = baseline.read(name)
            resources = [Path(input_module) / root / name for root in SHIPPED_RESOURCE_ROOTS]
            require(any(resource.is_file() and resource.read_bytes() == data for resource in resources),
                    f"License file {name} of the 1.21.1 build output is not this input's resource")
            require(name in candidate_names and candidate.read(name) == data,
                    f"License file {name} of the 1.21.1 build output is not carried byte-identical")
            carried.append(dict(path=name, sha256=hashlib.sha256(data).hexdigest()))
    return dict(rule=LICENSE_CARRY_OVER_RULE, note=LICENSE_CARRY_OVER_NOTE,
                inputRoot=dict(path=str(Path(input_root).resolve()), entries=input_entries), upstream=upstream,
                candidateRootEntries=[entry["name"] for entry in candidate_entries],
                declaredLicense=declared, inputDeclaration=input_chain, candidateDeclaration=candidate_chain,
                inputArchive=artifact(input_archive), shippedLicense=dict(inputArchive=shipped_input, candidate=shipped_candidate),
                carriedLicenseFiles=carried)


def manifest_attributes(data):
    """Main-section attributes of a JAR manifest (continuation lines joined)."""
    lines = []
    for line in data.decode("utf-8").replace("\r\n", "\n").replace("\r", "\n").split("\n"):
        if not line:
            break
        if line.startswith(" ") and lines:
            lines[-1] += line[1:]
        else:
            lines.append(line)
    attributes = {}
    for line in lines:
        name, separator, value = line.partition(": ")
        require(separator and name not in attributes, f"Malformed archive manifest line: {line}")
        attributes[name] = value
    return attributes


def excluded_lint_tasks(export, build_log):
    """The canonical build's disabled tasks: each a source-format lint type, and skipped in this build's log."""
    excluded = export.get("excludedLintTasks")
    require(isinstance(excluded, list), "Archive record does not list the build's excluded lint tasks")
    records = []
    for task in excluded:
        require(task.get("type") in LINT_TASK_TYPES, f"Excluded build task is not source-format lint: {task}")
        require(re.fullmatch(r":[A-Za-z0-9._:-]*", task.get("path", "")), f"Excluded build task path is not literal: {task}")
        require(re.search(rf"(?m)^> Task {re.escape(task['path'])} SKIPPED\s*$", build_log),
                f"Excluded lint task was not skipped in the build: {task['path']}")
        records.append(dict(path=task["path"], type=task["type"], reason=LINT_EXCLUSION_REASON))
    require(len({record["path"] for record in records}) == len(records), "Excluded lint tasks repeat")
    return records

def inherited_excluded_build_tasks(export, proof_path, build_log, input_root, input_module, source_module):
    """Non-core build tasks skipped only when proven to also fail on the accepted 1.21.1 input."""
    excluded = export.get("inheritedExcludedTasks") or []
    require(isinstance(excluded, list), "Archive record has malformed inheritedExcludedTasks")
    if not excluded:
        require(proof_path is None, "Inherited build tasks proof provided without excluded tasks")
        return []
    require(proof_path is not None, "Excluded non-lint build tasks require --inherited-build-tasks proof")
    proof = read(proof_path)
    require(proof.get("schema") == inherited_build.SCHEMA, "Wrong inherited build tasks schema")
    for key in ("inputBuildScript", "assembleLog", "probeLog", "tasksLog"):
        ref = proof.get(key, {})
        require(isinstance(ref, dict) and ref.get("path") and Path(ref["path"]).is_absolute()
                and ref.get("sha256") and ref.get("bytes"), f"Missing sealed inherited evidence: {key}")
    verify_records(proof)
    require(same_path(proof["inputRoot"], input_root) and proof.get("sourceModule") == gradle_path(source_module),
            "Inherited build tasks proof names another input or module")
    build_script = Path(proof["inputBuildScript"]["path"]).resolve()
    require(same_path(build_script.parent, input_module) and build_script.name in ("build.gradle", "build.gradle.kts"),
            "Inherited build tasks proof names another build script")
    assemble_log = Path(proof["assembleLog"]["path"]).read_text(encoding="utf-8-sig")
    require("BUILD SUCCESSFUL" in assemble_log and not re.search(r"(?m)^> Task .* FAILED\s*$", assemble_log),
            "Accepted 1.21.1 input assemble did not pass in inherited build tasks proof")
    records = []
    seen = set()
    for task in excluded:
        path = task.get("path", "")
        task_type = task.get("type", "")
        require(re.fullmatch(r":[A-Za-z0-9._:-]*", path), f"Inherited excluded task path is not literal: {task}")
        require(path.rsplit(":", 1)[-1] not in FORBIDDEN_INHERITED_TASK_NAMES
                and task_type not in FORBIDDEN_INHERITED_TASK_TYPES,
                f"Task is not eligible for inherited 1.21.1 exclusion: {task}")
        require(path not in seen, f"Inherited excluded tasks repeat: {path}")
        seen.add(path)
        require(re.search(rf"(?m)^> Task {re.escape(path)} SKIPPED\s*$", build_log),
                f"Inherited excluded task was not skipped in candidate build: {path}")
        records.append(dict(path=path, type=task_type, reason=INHERITED_TASK_FAILURE_REASON))
    require(sorted(proof.get("tasks") or []) == sorted(seen), "Inherited build tasks proof task set differs from archive record")
    classpath = proof.get("inputTestClasspath")
    wiring = re.findall(r"(?m)^MODPORTER_INPUT_TEST_CLASSPATH (\S+)$",
                        Path(proof["tasksLog"]["path"]).read_text(encoding="utf-8-sig"))
    require(wiring == ([proof["sourceModule"]] if classpath else []),
            "Upstream test classpath does not match its recorded module")
    if classpath:
        require(classpath.get("module") == proof["sourceModule"]
                and proof["sourceModule"].rstrip(":") + ":test" in seen,
                "Upstream test classpath requires a matching failed test task")
        hook = Path(__file__).resolve().parents[1] / "backends/neoforge-1.21.1-to-neoforge-26.1.2/validation/scripts/strict-failures.init.gradle"
        require(same_path(classpath["initScript"]["path"], hook)
                and classpath["initScript"]["sha256"] == sha(hook), "Changed upstream test classpath hook")
        script = Path(classpath["candidateBuildScript"]["path"])
        require(same_path(script.parent, export["projectDir"]) and script.name in ("build.gradle", "build.gradle.kts")
                and "// modporter-test-modding-classpath" in script.read_text(encoding="utf-8-sig").splitlines(),
                "Candidate lacks the corresponding ModDevGradle test classpath wiring")
    tasks_log = Path(proof["tasksLog"]["path"])
    inherited_build.compare(Path(proof["probeLog"]["path"]), tasks_log, sorted(seen),
                            {task["path"] for task in excluded if task["type"] == "org.gradle.api.tasks.testing.Test"},
                            Path(export["projectDir"]) if export.get("projectDir") else None,
                            tasks_log.parent / "inherited-1211-probe" / (source_module or ""))
    return records


def candidate_archive(export_path, module, source_module):
    """The archive the mod project's build ships, named by its route-archive.init.gradle record."""
    export = read(export_path)
    require(export.get("schema") == ARCHIVE_SCHEMA and export.get("project") == gradle_path(source_module)
            and same_path(export["projectDir"], module), "Archive record names another project")
    archive = Path(export["archive"]["path"]).resolve(strict=True)
    require(same_path(archive.parent, module / "build/libs") and archive.is_file() and not archive.is_symlink(),
            "Candidate archive is not in the mod project's build/libs")
    require(sha(archive) == export["archive"]["sha256"], "Candidate archive changed after its build")
    return export, archive


def relocations_of(shadow):
    relocations = []
    for relocation in shadow["relocations"]:
        require(relocation["type"] == SIMPLE_RELOCATOR and not relocation["includes"] and not relocation["excludes"]
                and relocation["rawString"] is False, f"Shadow relocation is not modeled: {relocation}")
        require(PACKAGE.fullmatch(relocation["pattern"]) and PACKAGE.fullmatch(relocation["shadedPattern"]),
                f"Shadow relocation is not a package prefix: {relocation}")
        relocations.append((relocation["pattern"], relocation["shadedPattern"]))
    return relocations


def unrelocated_name(name, relocations):
    """The input entry name a Shadow archive entry was relocated from (the name itself when no prefix applies)."""
    match = re.match(r"META-INF/versions/\d+/", name)
    prefix = match.group(0) if match else ""
    rest = name[len(prefix):]
    for pattern, shaded in relocations:
        shaded_path = shaded.replace(".", "/") + "/"
        if rest.startswith(shaded_path):
            return prefix + pattern.replace(".", "/") + "/" + rest[len(shaded_path):]
    return name


def source_root_of(path, relative_path):
    """The source root directory a copy-spec file was visited from (its path minus its relative path)."""
    return Path(path).parents[len(relative_path.split("/")) - 1]


def account_shadow_archive(archive, export, module, own_entries, java, evidence):
    """Every entry of a Shadow archive comes from a recorded input of that exact build.

    The record (route-archive.init.gradle) lists each file the shadowJar copy specs consumed and the exact dependency
    files it shadowed, with hashes; all are re-hashed here. An archive entry is accounted for when it is byte-identical
    to a recorded source file whose relative path it ends with, or to the entry of a shadowed dependency with the same
    name, in both cases after undoing a declared relocation of its path; a class that a relocation rewrote must render
    exactly like its input class with only the declared relocations applied (RelocatedClassCheck.java, JDK 25
    java.lang.classfile). The manifest must be the archive task's effective manifest. Every compiled class and resource
    of the mod project must be a recorded source and present exactly once. Anything else fails, as do transformers
    and relocation options this accounting does not model.
    """
    shadow = export["shadow"]
    require(not shadow["transformers"], f"Shadow resource transformers are not modeled: {shadow['transformers']}")
    relocations = relocations_of(shadow)
    dependencies = []
    for dependency in shadow["includedDependencies"]:
        path = Path(dependency["path"])
        require(path.is_file() and sha(path) == dependency["sha256"], f"Shadowed dependency changed: {path}")
        dependencies.append(path)
    by_name = {}
    own_sources = {}
    roots = [(module / "build/classes/java/main").resolve(), (module / "build/resources/main").resolve()]
    for source in shadow["sources"]:
        path = Path(source["path"])
        require(path.is_file() and sha(path) == source["sha256"], f"Shadow source changed: {path}")
        if any(same_path(path, dependency) for dependency in dependencies):
            continue
        source_root = source_root_of(path, source["relativePath"])
        by_name.setdefault(source["relativePath"], []).append(("file", str(source_root), source["relativePath"], source["sha256"]))
        if any(same_path(path, root / source["relativePath"]) for root in roots):
            own_sources[source["relativePath"]] = str(source_root)
    missing_own = sorted(set(own_entries) - set(own_sources))
    require(not missing_own, f"Compiled mod outputs are not shadowJar sources: {missing_own[:5]}")
    dependency_entries = {}
    for dependency in dependencies:
        with zipfile.ZipFile(dependency) as jar:
            for info in jar.infolist():
                if not info.is_dir():
                    dependency_entries.setdefault(info.filename, []).append(
                        ("jar", str(dependency), info.filename, sha_bytes(jar.read(info))))

    def origins(name):
        found = list(dependency_entries.get(name, []))
        parts = name.split("/")
        for index in range(len(parts)):
            found += by_name.get("/".join(parts[index:]), [])
        return found

    counts = Counter()
    pending = {}
    with zipfile.ZipFile(archive) as jar:
        infos = [info for info in jar.infolist() if not info.is_dir()]
        names = Counter(info.filename for info in infos)
        duplicates = sorted(name for name, count in names.items() if count > 1)
        require(not duplicates, f"Archive holds duplicate entries: {duplicates[:5]}")
        for info in infos:
            name = info.filename
            if name == ARCHIVE_MANIFEST:
                require(manifest_attributes(jar.read(info)) == export["manifest"],
                        "Archive manifest is not the archive task's effective manifest")
                counts["manifest"] += 1
                continue
            digest = sha_bytes(jar.read(info))
            original = unrelocated_name(name, relocations)
            candidates = origins(original)
            if any(candidate[3] == digest for candidate in candidates):
                counts["identical" if original == name else "relocatedPath"] += 1
                continue
            classes = [candidate for candidate in candidates if name.endswith(".class")]
            require(classes, f"Archive entry has no recorded shadow input: {name}")
            pending[name] = classes
        for name, expected in own_entries.items():
            require(names[name] == 1, f"Candidate must contain compiled main entry exactly once: {name}")
            require(sha_bytes(jar.read(name)) == expected or name in pending,
                    f"Candidate compiled main payload differs: {name}")
    report_path = evidence / "relocated-class-check.json"
    report = None
    if pending:
        require(java is not None, "Relocated classes need --java for RelocatedClassCheck.java")
        work = evidence / "relocated-class-check.tsv"
        require(not work.exists() and not report_path.exists(), "Refusing to overwrite relocated-class evidence")
        lines = [f"R\t{pattern}\t{shaded}" for pattern, shaded in relocations]
        for name, candidates in sorted(pending.items()):
            lines += [f"C\t{archive}\t{name}\t{candidate[1]}\t{candidate[2]}" for candidate in candidates]
        work.write_text("\n".join(lines) + "\n", encoding="utf-8")
        import subprocess
        completed = subprocess.run([str(java), str(RELOCATED_CLASS_CHECK), "--work", str(work), "--output", str(report_path)],
                                   capture_output=True, text=True)
        require(report_path.is_file(), f"RelocatedClassCheck failed: {completed.stderr[-2000:]}")
        report = read(report_path)
        equivalent = {entry["entry"] for entry in report["entries"] if entry["equivalent"]}
        unexplained = sorted(set(pending) - equivalent)
        require(not unexplained, "Archive classes differ from their inputs beyond the declared relocations: "
                + "; ".join(next((entry["entry"] + ": " + entry.get("difference", "")) for entry in report["entries"]
                                 if entry["entry"] == name) for name in unexplained[:5]))
        for name in own_entries:
            if name in pending:
                require(name in equivalent and any(entry["equivalent"] and entry["entry"] == name
                                                   and same_path(entry["input"], own_sources[name]) and entry["inputEntry"] == name
                                                   for entry in report["entries"]),
                        f"Candidate compiled main payload differs: {name}")
        counts["relocatedClass"] = len(pending)
    return dict(entries=sum(names.values()), identical=counts["identical"], relocatedPath=counts["relocatedPath"],
                relocatedClass=counts["relocatedClass"], manifest=counts["manifest"],
                relocations=[dict(pattern=pattern, shadedPattern=shaded) for pattern, shaded in relocations],
                minimize=shadow["minimize"], shadowedDependencies=[artifact(path) for path in dependencies],
                relocatedClassCheck=artifact(report_path) if report is not None else None)


def platform_declaration(declaration):
    """ModDevGradle declares the game platform (Minecraft and NeoForge) in its modDev* configurations."""
    return declaration.split(":", 1)[0].startswith("modDev")


def dependency_origin(dependency):
    """('platform'|'module'|'project'|'file', key, origin) of one shadowed dependency file of a route archive record."""
    origins = dependency.get("origins") or []
    require(origins, f"Shadowed dependency has no recorded origin: {dependency['path']}")
    first = origins[0]
    require(all({k: v for k, v in o.items() if k != "configuration"} == {k: v for k, v in first.items() if k != "configuration"}
                for o in origins), f"Shadowed dependency has conflicting origins: {dependency['path']}")
    if first["kind"] == "file":
        if first["declaredIn"] and all(platform_declaration(name) for name in first["declaredIn"]):
            return "platform", "file:" + Path(dependency["path"]).name, first
        return "file", Path(dependency["path"]).name, first
    if first["kind"] == "module":
        if first["reachedFrom"] and all(platform_declaration(name) for name in first["reachedFrom"]):
            return "platform", first["module"], first
        return "module", first["module"], first
    require(first["kind"] == "project", f"Unknown shadowed dependency origin: {first}")
    return "project", first["project"], first


def attribute_archive(export, archive):
    """Every entry of a Shadow archive with the inputs it can come from: (kind, key) pairs, kind own/module/project/
    file/platform/manifest. An input holds the entry when it has the same name (after undoing a declared relocation)
    with the same bytes; a class also by name alone, since a relocation rewrites classes (account_shadow_archive
    proves those). Own sources also match under a copy-spec destination prefix, then with the same bytes only."""
    shadow = export["shadow"]
    require(shadow is not None, "Baseline comparison needs Shadow archive records")
    relocations = relocations_of(shadow)
    dependency_paths = set()
    dependency_hashes = {}
    by_name = {}
    origins = {}
    for dependency in shadow["includedDependencies"]:
        kind, key, origin = dependency_origin(dependency)
        origins[(kind, key)] = origin
        dependency_paths.add(os.path.normcase(str(Path(dependency["path"]))))
        hashes = dependency_hashes.setdefault((kind, key), {})
        with zipfile.ZipFile(dependency["path"]) as jar:
            for info in jar.infolist():
                if not info.is_dir():
                    digest = sha_bytes(jar.read(info))
                    by_name.setdefault(info.filename, set()).add(((kind, key), digest))
                    hashes[info.filename] = digest
    # Copy-spec sources by source root. A root whose every file is byte-identical to the same entry of exactly one
    # shadowed dependency is that dependency expanded (Shadow copies included dependencies as zip trees); every
    # other root is the mod project's own (outputs, packaged licenses, the generated manifest).
    roots = {}
    for source in shadow["sources"]:
        if os.path.normcase(str(Path(source["path"]))) not in dependency_paths:
            root = os.path.normcase(str(source_root_of(Path(source["path"]), source["relativePath"])))
            roots.setdefault(root, {})[source["relativePath"]] = source["sha256"]
    own = {}
    for root, files in roots.items():
        matches = [key for key, entries in dependency_hashes.items()
                   if all(entries.get(name) == digest for name, digest in files.items())]
        require(len(matches) <= 1, f"Source tree matches several shadowed dependencies: {root}")
        for name, digest in files.items():
            own.setdefault(name, set()).add((matches[0] if matches else ("own", "sources"), digest))
    attributed = {}
    with zipfile.ZipFile(archive) as jar:
        for info in jar.infolist():
            if info.is_dir():
                continue
            name = info.filename
            if name == ARCHIVE_MANIFEST:
                attributed[name] = {("manifest", "")}
                continue
            data = sha_bytes(jar.read(info))
            original = unrelocated_name(name, relocations)
            by_class = name.endswith(".class")
            keys = {key for key, digest in by_name.get(original, set()) | own.get(original, set())
                    if digest == data or by_class}
            parts = original.split("/")
            for index in range(1, len(parts)):
                keys |= {key for key, digest in own.get("/".join(parts[index:]), set()) if digest == data}
            require(keys, f"Archive entry has no recorded input: {name}")
            attributed[name] = keys
    return attributed, origins


def platform_driven(module, baseline, candidate):
    """A shadowed module whose version differs only because the 1.21.1 platform's own dependency set raised it.

    In the baseline graph the candidate's version was requested by a declaration of the mod's own build, every request
    for any other version came only through the platform's (modDev*) declarations, and Gradle's conflict resolution
    selected the platform's version; in the candidate graph the module is not requested through the platform."""
    own_request = any(request["requested"] == f"{module}:{candidate['version']}"
                      and any(not platform_declaration(name) for name in request["reachedFrom"])
                      for request in baseline["requests"])
    platform_requests = [request for request in baseline["requests"] if request["requested"] != f"{module}:{candidate['version']}"]
    platform_only = bool(platform_requests) and all(
        request["reachedFrom"] and all(platform_declaration(name) for name in request["reachedFrom"])
        for request in platform_requests)
    conflict = any(reason.lower().startswith("conflict") for reason in baseline["selectionReasons"])
    candidate_clean = not any(platform_declaration(name) for request in candidate["requests"] for name in request["reachedFrom"])
    return own_request and platform_only and conflict and candidate_clean


def compare_baseline_archive(baseline_export, candidate_export, candidate_archive_path):
    """The candidate's Shadow archive against the accepted 1.21.1 build's own archive, platform entries excluded.

    Both archives are attributed to their recorded inputs. Entries only the game platform (ModDevGradle's modDev*
    declarations) supplies are left out of the 1.21.1 archive; the candidate may hold none. Every remaining name
    difference must come from the mod project's own outputs, a project of the build, or a shadowed module whose version
    changed for a platform-driven resolution reason (platform_driven); anything else fails.
    """
    baseline_archive = Path(baseline_export["archive"]["path"])
    require(baseline_archive.is_file() and sha(baseline_archive) == baseline_export["archive"]["sha256"],
            "Baseline archive changed after its build")
    baseline, baseline_origins = attribute_archive(baseline_export, baseline_archive)
    candidate, candidate_origins = attribute_archive(candidate_export, candidate_archive_path)
    platform_only = sorted(name for name, keys in baseline.items() if all(kind == "platform" for kind, _ in keys))
    candidate_platform = sorted(name for name, keys in candidate.items() if any(kind == "platform" for kind, _ in keys))
    require(not candidate_platform, f"Candidate archive holds platform entries: {candidate_platform[:5]}")
    clean = {name: keys for name, keys in baseline.items() if name not in set(platform_only)}
    only_baseline = sorted(set(clean) - set(candidate))
    only_candidate = sorted(set(candidate) - set(clean))
    groups = {}
    for side, names, attribution in (("onlyBaseline", only_baseline, clean), ("onlyCandidate", only_candidate, candidate)):
        for name in names:
            keys = {key for key in attribution[name] if key[0] != "platform"}
            require(len({kind for kind, _ in keys}) == 1, f"Archive difference has no single origin: {name} {sorted(keys)}")
            kind = next(iter(keys))[0]
            group = groups.setdefault((kind, ",".join(sorted(key for _, key in keys))), {"onlyBaseline": [], "onlyCandidate": []})
            group[side].append(name)
    explained = []
    for (kind, key), names in sorted(groups.items()):
        entry = dict(origin=kind, key=key, onlyBaseline=names["onlyBaseline"], onlyCandidate=names["onlyCandidate"])
        if kind in ("own", "project"):
            entry["reason"] = ("the mod project's own outputs differ between the builds" if kind == "own"
                               else "a project of the build produces different outputs")
        elif kind == "module":
            require(("module", key) in baseline_origins and ("module", key) in candidate_origins,
                    f"Shadowed module set changed: {key}")
            before, after = baseline_origins[("module", key)], candidate_origins[("module", key)]
            require(before["version"] != after["version"], f"Shadowed module {key} differs at the same version")
            require(platform_driven(key, before, after),
                    f"Shadowed module {key} changed version {before['version']} -> {after['version']} without a platform-driven reason")
            entry.update(reason="platform-driven resolution change", baselineVersion=before["version"],
                         candidateVersion=after["version"], baselineSelectionReasons=before["selectionReasons"],
                         baselineRequests=before["requests"], candidateSelectionReasons=after["selectionReasons"],
                         candidateRequests=after["requests"])
        else:
            require(False, f"Archive difference from {kind} {key} is not explained: {(names['onlyBaseline'] + names['onlyCandidate'])[:5]}")
        explained.append(entry)
    baseline_modules = {key for kind, key in baseline_origins if kind == "module"}
    candidate_modules = {key for kind, key in candidate_origins if kind == "module"}
    require(baseline_modules == candidate_modules, f"Shadowed module set changed: {sorted(baseline_modules ^ candidate_modules)}")
    return dict(baselineArchive=artifact(baseline_archive), baselineEntries=len(baseline), platformEntriesExcluded=len(platform_only),
                comparedBaselineEntries=len(clean), candidateEntries=len(candidate),
                commonEntries=len(set(clean) & set(candidate)), onlyBaseline=len(only_baseline), onlyCandidate=len(only_candidate),
                differences=explained,
                platformRule="entries only the game platform supplies: file dependencies or modules reached only through "
                             "ModDevGradle's modDev* declarations")

def strip_gradle_comments(text):
    """Strip // line and /* block */ comments while preserving quoted string literals."""
    out = []
    index = 0
    length = len(text)
    while index < length:
        char = text[index]
        if char in ('"', "'"):
            quote = text[index:index + 3] if text[index:index + 3] == char * 3 else char
            out.append(quote)
            index += len(quote)
            while index < length:
                if len(quote) == 1 and text[index] == "\\" and index + 1 < length:
                    out.append(text[index:index + 2])
                    index += 2
                elif text.startswith(quote, index):
                    out.append(quote)
                    index += len(quote)
                    break
                else:
                    out.append(text[index])
                    index += 1
        elif text.startswith("//", index):
            newline = text.find("\n", index)
            if newline == -1:
                break
            out.append("\n")
            index = newline + 1
        elif text.startswith("/*", index):
            end = text.find("*/", index + 2)
            index = length if end == -1 else end + 2
        else:
            out.append(char)
            index += 1
    return "".join(out)


def extract_gradle_exclude_literals(build_text):
    """Literal string arguments passed to Gradle exclude(...) calls after stripping comments."""
    cleaned = strip_gradle_comments(build_text)
    patterns = []
    for match in re.finditer(r"\bexclude\s*(?:\(([^)]*)\)|([\"'][^\"'\r\n]+[\"']))", cleaned):
        body = match.group(1) if match.group(1) is not None else match.group(2)
        for literal in re.findall(r"""(?:"([^"\\]*)"|'([^'\\]*)')""", body):
            value = literal[0] or literal[1]
            if value:
                patterns.append(value)
    return patterns


def gradle_exclude_matches(pattern, relative_path):
    """Match a relative path against a Gradle/Ant exclude pattern (exact file or directory subtree)."""
    normalized = pattern.strip().lstrip("/").rstrip("/")
    if not normalized:
        return False
    segments = [seg for seg in normalized.split("/") if seg]
    regex_parts = ["^"]
    for idx, seg in enumerate(segments):
        if seg == "**":
            regex_parts.append("(?:.+/)?" if idx + 1 < len(segments) else ".*")
        else:
            escaped = "".join("[^/]*" if ch == "*" else "[^/]" if ch == "?" else re.escape(ch) for ch in seg)
            regex_parts.append(escaped + ("/" if idx + 1 < len(segments) and segments[idx + 1] != "**" else ""))
    regex_parts.append("$")
    compiled = re.compile("".join(regex_parts))
    path_parts = relative_path.strip("/").split("/")
    return any(compiled.match("/".join(path_parts[:end])) for end in range(1, len(path_parts) + 1))


def verify_generated_resources(module, input_module, datagen, export, archive):
    """Verify every datagen file against disk and exact JAR, allowing only inherited 1.21.1 resource excludes."""
    excluded_gen = export.get("excludedGeneratedResources")
    if excluded_gen is None:
        excluded_gen = []
    require(isinstance(excluded_gen, list)
            and all(isinstance(item, str) for item in excluded_gen)
            and len(excluded_gen) == len(set(excluded_gen))
            and excluded_gen == sorted(excluded_gen),
            "Archive excludedGeneratedResources must be a sorted unique string list")
    excluded_set = set(excluded_gen)
    generated_files = set(datagen["files"])
    require(excluded_set <= generated_files,
            f"Archive excludedGeneratedResources names non-datagen files: {sorted(excluded_set - generated_files)[:5]}")
    archive_names = set(archive.namelist())
    if excluded_set:
        build_scripts = [input_module / name for name in ("build.gradle", "build.gradle.kts")
                         if (input_module / name).is_file()]
        require(build_scripts, f"1.21.1 input has no build script to justify excluded generated resources: {input_module}")
        input_excludes = {pat for script in build_scripts
                          for pat in extract_gradle_exclude_literals(script.read_text(encoding="utf-8"))}
        candidate_excludes = set(export.get("resourceExcludes") or [])
        inherited = {
            pat for pat in (input_excludes & candidate_excludes)
            if not any(part == ".cache" or part.startswith(".cache") for part in pat.strip("/").split("/") if part)
        }
        require(inherited, "Excluded generated resources have no inherited sourceSets.main.resources exclude from 1.21.1")
        for name in excluded_gen:
            require(any(gradle_exclude_matches(pat, name) for pat in inherited),
                    f"Generated resource excluded without matching 1.21.1 exclude: {name}")
            require(name not in archive_names,
                    f"Generated resource listed as excluded is unexpectedly packaged in JAR: {name}")
    for name, expected_sha in datagen["files"].items():
        require(sha(module / "src/generated/resources" / name) == expected_sha,
                f"Generated resource on disk differs from datagen evidence: {name}")
        if name in excluded_set:
            continue
        require(name in archive_names and hashlib.sha256(archive.read(name)).hexdigest() == expected_sha,
                f"Generated resource not bound to exact JAR: {name}")
    return excluded_gen


def verify_carried(project, provenance, datagen, archive):
    """Carried accepted 1.21.1 outputs of skipped data generator statements (provenance carriedDataOutputs).

    The datagen evidence must list exactly the provenance record; each file is absent from the 26.1.2 data run's
    output and bound to its carried resource root and to the exact JAR.
    """
    record = provenance.get("carriedDataOutputs")
    carried = datagen.get("carried") or {}
    require((record is None and not carried) or (record is not None and datagen.get("carriedRoot") == record["root"]
            and {f["path"]: f["sha256"] for f in record["files"]} == carried),
            "Carried data generator outputs differ from provenance")
    for name, expected_sha in carried.items():
        carried_file = project / record["root"] / name
        require(name not in datagen["files"] and carried_file.is_file() and name in archive.namelist()
                and sha(carried_file) == expected_sha
                and hashlib.sha256(archive.read(name)).hexdigest() == expected_sha,
                f"Carried resource not bound to exact JAR: {name}")
    return len(carried)


# Reviewed source-hygiene wrapper. It runs the checker, propagates its exit code
# and then invokes gradlew.bat with the supplied tasks. It emits no ModPorter marker.
HYGIENE_ENTRY = {
    "mod-build.ps1": "886aea0bc054c22d2a053f094b493557f2bd3c682c1f8cbe7471cd87eec79b40",
    "scripts/check_public_tree.py": "e0211ea8be99abfaea8dee3400d2b3ac830c553f57e35b4491aa3a85dca1cb8c",
}


def canonical_build_evidence(project, source, log):
    require("BUILD SUCCESSFUL" in log and not re.search(r"(?m)^> Task .* FAILED\s*$", log)
            and not re.search(r"(?m)^BUILD FAILED\b", log), "Canonical candidate build did not pass")
    if not (project / "mod-build.ps1").is_file():
        return {"entry": "gradle-wrapper"}
    if "modporter_build=passed profile=public command=build" in log:
        return {"entry": "public-build"}
    for name, digest in HYGIENE_ENTRY.items():
        for root in (project, source):
            path = root / name
            require(path.is_file() and not path.is_symlink() and sha(path) == digest,
                    "Canonical candidate build did not pass: unverified build entry")
    lines = log.splitlines()
    marker = "Source hygiene passed: no internal reports or local runtime files."
    require(lines and lines[0] == marker and lines.count(marker) == 1,
            "Missing canonical source hygiene evidence")
    tasks = [line for line in lines if line.startswith("> Task ")]
    for task in (":check", ":build", ":modporterRouteArchive"):
        require(tasks.count("> Task " + task) == 1, f"Missing canonical task {task}")
    require(tasks.index("> Task :check") < tasks.index("> Task :build") < tasks.index("> Task :modporterRouteArchive")
            and log.rindex("> Task :modporterRouteArchive") < log.rindex("BUILD SUCCESSFUL"),
            "Canonical build tasks out of order")
    return {"entry": "source-hygiene-gradle", "inputs": dict(HYGIENE_ENTRY)}


def verified_shared_resources(source, inventory):
    """Only include entire resource trees recorded by the loader's copy task and bound to its Java inputs."""
    root = source.resolve(strict=True)
    java = {entry["path"].split("/src/main/java/", 1)[0]
            for entry in inventory.get("sharedCompileSources", []) if "/src/main/java/" in entry["path"]}
    files = {}
    for record in inventory.get("sharedResourceSources", []):
        rel = Path(record["path"])
        module, sep, name = rel.as_posix().partition("/src/main/resources/")
        require(sep and name and not rel.is_absolute() and ".." not in rel.parts and module in java,
                "Shared resource input is not owned by an admitted project")
        path = root / rel
        require(path.is_file() and path.resolve(strict=True) == path and path not in files and
                sha(path) == record["sha256"], f"Shared resource changed, linked or duplicated: {rel}")
        files[path] = root / module / "src/main/resources"
    roots = sorted(set(files.values()))
    actual = {path for tree in roots for path in tree.rglob("*") if path.is_file()}
    require(set(files) == actual, "Incomplete shared resource input inventory")
    return roots


def verify_direct_resources(report_path, direct_export_path, direct_build_log, module, input_module, source_module,
                            archive_task, shared_roots=()):
    """Re-derive the exact direct artifact and require all source-packaged recipe and loot paths."""
    report = read(report_path)
    direct = Path(report["jar"]["path"]).resolve(strict=True)
    require(report["passed"] is True and report == inspect_direct_data(direct, module / "MODPORTER-PROVENANCE.json"),
            "Direct resource inventory does not re-derive")
    export = read(direct_export_path)
    require(export["schema"] == "modporter.route-archive.v1" and export.get("buildWithoutDatagen") is True
            and export["project"] == gradle_path(source_module) and same_path(export["projectDir"], module)
            and export["archiveTask"] == archive_task and export["archive"]["sha256"] == report["jar"]["sha256"],
            "Archive built without datagen does not bind the candidate")
    require("BUILD SUCCESSFUL" in direct_build_log.read_text(encoding="utf-8-sig"),
            "Direct assembly did not pass")
    source_excludes = {
        pattern for script in (input_module / "build.gradle", input_module / "build.gradle.kts") if script.is_file()
        for pattern in extract_gradle_exclude_literals(script.read_text(encoding="utf-8"))
    }
    inherited = source_excludes & set(export.get("resourceExcludes") or ())
    source_roots = [input_module / "src/main/resources", input_module / "src/generated/resources", *shared_roots]
    required, excluded, missing = source_coverage(
        source_roots, report["files"],
        lambda name: any(gradle_exclude_matches(pattern, name) for pattern in inherited))
    require(not missing, f"Direct JAR dropped source data resources: {missing[:12]}")
    converted_air = 0
    mod_id = read(module / "MODPORTER-PROVENANCE.json")["candidate"]["modId"]
    with zipfile.ZipFile(direct) as jar:
        for name, paths in source_data_files(source_roots).items():
            if name.split("/")[2] != "loot_table" or name in excluded:
                continue
            inputs = [list(legacy_air_entries(read(path))) for path in paths]
            if not any(inputs):
                continue
            require(all(entries == inputs[0] for entries in inputs), f"Conflicting source AIR loot: {name}")
            expected = [entry.get("weight", 1) for entry in inputs[0]]
            observed = [entry.get("weight", 1) for entry in loot_entries(json.loads(jar.read(name)))
                        if entry.get("type") == f"{mod_id}:modporter_legacy_air"]
            require(observed == expected, f"Direct JAR lost or changed the selection weight of an AIR loot entry: {name}")
            converted_air += len(expected)
    return direct, dict(report=artifact(report_path), archiveRecord=artifact(direct_export_path),
                        buildLog=artifact(direct_build_log), sourceCount=len(required), excluded=excluded,
                        convertedAirEntries=converted_air)


def verify_native_direct_data(server_lane, direct, direct_data):
    """Require the dedicated server to observe every inventoried entry from the exact direct JAR."""
    directory = Path(server_lane).resolve(strict=True)
    harness = read(directory / "harness.json")
    origin = harness["scenarios"][0]
    evidence = directory / "native-data-readback.json"
    require(origin["details"]["nativeDataReadback"] == artifact(evidence), "Native data readback is not bound to the server lane")
    runtime = read(evidence)
    require(runtime["schema"] == "modporter.native-data-readback.v1"
            and runtime["candidateJarSha256"] == sha(direct) and runtime["failures"] == [],
            "Server data readback failed or is for another JAR")
    files = runtime["files"]
    require({name: entry["sha256"] for name, entry in files.items()} == read(direct_data["report"]["path"])["files"],
            "The server readback and the packaged data inventory differ")
    require(all(isinstance(entry["loaded"], bool) and entry["conditionMatched"] is entry["loaded"]
                for entry in files.values()), "Server did not load all resources with satisfied conditions")
    return dict(receipt=artifact(evidence), loaded=sum(entry["loaded"] for entry in files.values()),
                inactiveByCondition=sum(not entry["loaded"] for entry in files.values()))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("candidate", "input", "producer", "build-log", "datagen-evidence",
                 "server", "gametest", "client", "receipt", "archive-export", "direct-data",
                 "direct-archive-export", "direct-build-log"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--source-module", default="")
    parser.add_argument("--java", type=Path)
    parser.add_argument("--baseline-archive-export", type=Path)
    parser.add_argument("--datagen-equivalence", type=Path)
    # No-root-license carry-over evidence: the 1.21.1 build output archive, and the pinned upstream checkout and commit.
    parser.add_argument("--input-archive", type=Path)
    parser.add_argument("--inherited-build-tasks", type=Path)
    parser.add_argument("--upstream-source", type=Path)
    parser.add_argument("--upstream-commit")
    args = parser.parse_args()
    require(not args.receipt.exists(), "Refusing to overwrite sealed acceptance")
    project = args.candidate.resolve(strict=True)
    module = module_directory(project, args.source_module)
    provenance = read(module / "MODPORTER-PROVENANCE.json")
    mod_id = provenance["candidate"]["modId"]
    export, jar = candidate_archive(args.archive_export, module, args.source_module)
    _, _, packaged_data_findings = data_payload(jar)
    require(not packaged_data_findings, f"Post-datagen archive has incompatible data: {packaged_data_findings[:12]}")
    require(sha(args.producer) == provenance["generator"]["jarSha256"], "Candidate producer drifted")
    build_log = args.build_log.read_text(encoding="utf-8-sig")
    # The canonical entry is mandatory when the candidate has one; otherwise its Gradle wrapper built it.
    build_entry = canonical_build_evidence(project, args.input, build_log)
    excluded_lint = excluded_lint_tasks(export, build_log)
    inherited_excluded = inherited_excluded_build_tasks(
        export, args.inherited_build_tasks, build_log, args.input.resolve(strict=True),
        module_directory(args.input.resolve(strict=True), args.source_module), args.source_module,
    )
    classes, _ = tree_manifest(module / "build/classes/java/main")
    resources, _ = tree_manifest(module / "build/resources/main")
    require(not any('.cache' in Path(n).parts for n in resources), "Datagen cache packaged")
    if export["shadow"] is None:
        with zipfile.ZipFile(jar) as archive:
            require(manifest_attributes(archive.read(ARCHIVE_MANIFEST)) == export["manifest"],
                    "Archive manifest is not the archive task's effective manifest")
        bind_candidate_payload(jar, {**classes, **resources})
        accounting = None
    else:
        accounting = account_shadow_archive(jar, export, module, {**classes, **resources}, args.java, args.receipt.parent)
    baseline_comparison = None
    if args.baseline_archive_export is not None:
        require(export["shadow"] is not None, "Baseline archive comparison needs a Shadow candidate archive")
        baseline_comparison = compare_baseline_archive(read(args.baseline_archive_export), export, jar)
        baseline_comparison["baselineRecord"] = artifact(args.baseline_archive_export)
    for source in provenance["generatedSupportSources"]:
        require(sha(module / source["path"]) == source["sha256"], "Generated support changed")
    input_module = module_directory(args.input.resolve(strict=True), args.source_module)
    support_license = None
    if provenance.get("supportLicense") == "Apache-2.0":
        with zipfile.ZipFile(args.producer) as producer_jar:
            support_license = producer_jar.read(SUPPORT_LICENSE_RESOURCE)
    root_licenses = verify_root_license_files(project, args.input.resolve(strict=True), support_license)
    if license_files(args.input):
        licenses, license_carry_over = verify_input_licenses(project, args.input), None
    else:
        licenses = []
        license_carry_over = verify_license_carry_over(project, args.input.resolve(strict=True), module, input_module, jar,
                                                       args.input_archive, mod_id, args.upstream_source, args.upstream_commit)
    inventory = read(project / ".modporter/source-sdk/inventory-current.json")
    require(inventory.get("module", ":") == gradle_path(args.source_module), "Source inventory names another module")
    for source in inventory["sourceFiles"]:
        require(sha(input_module / source["path"]) == source["sha256"], "Original Java input changed")
    shared_sources = inventory.get("sharedCompileSources", [])
    for source in shared_sources:
        relative = Path(source["path"])
        shared_input = (args.input / relative).resolve(strict=True)
        require(not relative.is_absolute() and ".." not in relative.parts
                and shared_input.is_relative_to(args.input.resolve(strict=True))
                and shared_input.suffix == ".java" and sha(shared_input) == source["sha256"],
                "Shared Java input changed or escaped its source build")
    shared_roots = verified_shared_resources(args.input, inventory)
    datagen = read(args.datagen_evidence)
    require(Path(datagen["candidate"]).resolve() == project, "Datagen identity drift")
    not_applicable = None
    log_audit = None
    if datagen.get("applicable", True) is False:
        if datagen["dataRuns"]:
            # A declared data run proven inapplicable: re-derived from the candidate, the input and the run's log.
            not_applicable = verify_datagen_not_applicable(datagen, project, args.input.resolve(strict=True),
                                                           args.source_module, args.input_archive, jar)
            log_audit = verify_datagen_log_audit(datagen, project, args.source_module, [jar],
                                                 input_root=args.input.resolve(strict=True))
        # No data run (or one proven inapplicable): bound to the exact build script.
        require(datagen["passed"] is True and datagen["generatedJsonCount"] == 0
                and sha(datagen["buildFile"]["path"]) == datagen["buildFile"]["sha256"]
                and Path(datagen["buildFile"]["path"]).resolve().parent == module, "No-datagen claim drifted")
        require(provenance.get("carriedDataOutputs") is None, "Carried data generator outputs without a data run")
    else:
        require(datagen["passed"] is True and datagen["runtimeWarnErrorFatalCount"] == 0,
                "Datagen failed")
        require(sha(datagen["runtimeLog"]) == datagen["runtimeLogSha256"], "Datagen identity drift")
        require(len(datagen["files"]) == datagen["generatedJsonCount"] > 0, "No generated output")
        with zipfile.ZipFile(jar) as archive:
            excluded_generated = verify_generated_resources(module, input_module, datagen, export, archive)
            verify_carried(module, provenance, datagen, archive)
        require(read(datagen["receipt"])["passed"] is True, "Datagen command failed")
        log_audit = verify_datagen_log_audit(datagen, project, args.source_module, [jar],
                                             input_root=args.input.resolve(strict=True))
    replicas = datagen_replicas(module)
    equivalence = None
    if args.datagen_equivalence is not None:
        require(datagen.get("applicable", True) is not False, "Datagen equivalence without an applicable data run")
        equivalence = verify_datagen_equivalence(args.datagen_equivalence, module, input_module, datagen)
    else:
        require(not replicas or datagen.get("applicable", True) is False,
                f"Replicated 1.21.1 datagen helpers need the comparison with the 1.21.1 data run: {replicas}")
    direct_jar, direct_data = verify_direct_resources(args.direct_data, args.direct_archive_export, args.direct_build_log,
                                                     module, input_module, args.source_module, export["archiveTask"], shared_roots)
    lanes = {lane: verify_lane(getattr(args, lane), lane, sha(direct_jar), mod_id) for lane in SCENARIOS}
    direct_data["native"] = verify_native_direct_data(args.server, direct_jar, direct_data)
    require(len({v["sourceSha256"] for v in lanes.values()}) == 1, "Native harness differs between lanes")
    dependencies = [artifact(Path(__file__).with_name(name)) for name in
                    ("verify_strict_acceptance.py", "verify_neo2612_direct_data.py", "verify_dimension_gate.py",
                     "verify_gametest_warnings.py")]
    dependencies.extend(artifact(path) for path in (dimensions.HARNESS, dimensions.POLICY,
                        dimensions.HARNESS.with_name("ModPorterContentGate.java"), Path(dimensions.content.__file__)))
    if accounting is not None and accounting["relocatedClassCheck"] is not None:
        dependencies.append(artifact(RELOCATED_CLASS_CHECK))
    if not_applicable is not None:
        dependencies.append(not_applicable["dependency"])
    if log_audit is not None:
        dependencies.append(log_audit.pop("dependency"))
    if equivalence is not None:
        dependencies.append(equivalence.pop("dependency"))
    excluded_generated = [] if datagen.get("applicable", True) is False else excluded_generated
    result = dict(schema="modporter.neo2612-candidate-strict-checkpoint.v1", passed=True,
                  target="neoforge@26.1.2", modId=mod_id, candidate=artifact(direct_jar),
                  sourceModule=gradle_path(args.source_module), archiveTask=export["archiveTask"],
                  excludedBuildTasks=excluded_lint,
                  inheritedExcludedBuildTasks=inherited_excluded,
                  inheritedBuildEvidence=({"proof": artifact(args.inherited_build_tasks),
                                           "records": read(args.inherited_build_tasks),
                                           "verifier": artifact(inherited_build.__file__)}
                                          if inherited_excluded else None),
                  archiveRecord=artifact(args.archive_export), archiveAccounting=accounting,
                  postDatagenBuild=artifact(jar), directData=direct_data,
                  baselineArchiveComparison=baseline_comparison,
                  inputLicenses=licenses, rootLicenseFiles=root_licenses, licenseCarryOver=license_carry_over,
                  producer=artifact(args.producer), buildEntry=build_entry,
                  upstreamJavaFilesUnchanged=len(inventory["sourceFiles"]) + len(shared_sources),
                  upstreamSharedResourcesUnchanged=len(inventory.get("sharedResourceSources", [])),
                  compiledClassEntries=len(classes), packagedResourceEntries=len(resources),
                  generatedJsonCount=datagen["generatedJsonCount"],
                  excludedGeneratedJsonCount=len(excluded_generated),
                  datagenNotApplicable=None if not_applicable is None else
                  {key: value for key, value in not_applicable.items() if key != "dependency"},
                  datagenLogAudit=log_audit,
                  datagenEquivalence=equivalence, datagenReplicas=replicas,
                  carriedJsonCount=len(datagen.get("carried") or {}), lanes=lanes,
                  buildLog=artifact(args.build_log), datagenEvidence=artifact(args.datagen_evidence),
                  verifier=artifact(__file__),
                  verifierDependencies=dependencies,
                  scope="Per-candidate strict checkpoint; route-wide strict11 and detailed item behavior remain separate")
    args.receipt.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
