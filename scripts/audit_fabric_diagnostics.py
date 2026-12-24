"""Strict functional-blocking, evidence-bound diagnostic verifier for Fabric H1 & H2 routes.

Schema: modporter.fabric-diagnostic-audit.v3

Policy:
- Re-reads RAW console and game logs (plus optional gametest log) and verifies SHA-256 digests and
  exact line-by-line agreement with every receipt. Overwritten logs/latest.log is resolved ONLY
  via a hash-verified immutable sibling <stem>.game.log copy without mutating archived receipts.
- Reject new, aggravated or unverified diagnostics. Record pre-existing vanilla warnings
  only with pinned assets and matching occurrences in both independent control logs.
- Unknown diagnostics always block Strict.
- Separate environmental notices from verified pre-existing warnings.
  1. env-vanilla-server-offline-mode: exact 4-line offline-mode banner on server control match.
  2. env-vanilla-client-offline-chat-key: exact offline dev missing Services public key notice
     on Render thread matching offline vanilla client control.
  3. env-vanilla-server-overload: exact vanilla Server thread / WARN / MinecraftServer logger
     full line "Can't keep up! Is the server overloaded? Running <N>ms or <M> ticks behind".
  4. env-vanilla-empty-sound: "Unable to play empty soundEvent: minecraft:<id>" where pinned
     vanilla sounds.json has "sounds": [] with zero mod overrides and equal console/game counts.
- JEI/REI controls can NEVER exempt missing optional interfaces, ClassNotFoundException, mixin
  target failures, shader/OpenGL anomalies, or missing model/texture warnings.

Exits 0 ONLY when every lane has strictPassed == True (0 errors, 0 fatals, 0 blocking attributed
diagnostics, 0 blocking unknown diagnostics, exitCode == 0, and no JEI warning in JEI lane).
"""
from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import sys
import zipfile


TS_PREFIX = re.compile(r"^\[[^\[\]]*\d{2}:\d{2}:\d{2}(?:\.\d+)?\]\s*")
LINE_NUM_PREFIX = re.compile(r"^L\d+:\s*")
ANSI_ESCAPE_RX = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
# Bracketed severity tags: standard [thread/LEVEL], threadless [LEVEL], or [LEVEL/tag]
BRACKET_FATAL_RX = re.compile(r"(?:/FATAL\]|\[(?:FATAL|Fatal)(?:/[^\]\s]*)?\])")
BRACKET_ERROR_RX = re.compile(r"(?:/(?:ERROR|SEVERE)\]|\[(?:ERROR|Error|SEVERE|Severe)(?:/[^\]\s]*)?\])")
BRACKET_WARN_RX = re.compile(r"(?:/(?:WARN|WARNING)\]|\[(?:WARN|Warn|WARNING|Warning)(?:/[^\]\s]*)?\])")

# Non-standard leading severity prefixes (optionally preceded by ISO date, HH:MM:SS, and/or [...] tokens)
_LEAD = (
    r"^\s*"
    r"(?:\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2}(?:[.,]\d+)?\s+)?"
    r"(?:\d{2}:\d{2}:\d{2}(?:[.,]\d+)?\s+)?"
    r"(?:\[[^\[\]]*\]\s*)*"
)
PREFIX_FATAL_RX = re.compile(_LEAD + r"(?:FATAL(?:\s*[:\-]|\s+\S)|Fatal(?:\s+error)?\s*:)")
PREFIX_ERROR_RX = re.compile(_LEAD + r"(?:(?:ERROR|SEVERE)(?:\s*[:\-]|\s+\S)|(?:Error|Severe)\s*:)")
PREFIX_WARN_RX = re.compile(_LEAD + r"(?:(?:WARN|WARNING)(?:\s*[:\-]|\s+\S)|(?:Warn|Warning)\s*:)")

# INFO/DEBUG/TRACE wrapped payload check (e.g. STDOUT/STDERR printing "WARNING: ..." or "ERROR: ...")
INFO_HDR_RX = re.compile(
    r"^\s*(?:\[[^\[\]]*\]\s*)*\[[^/\[\]]+/(?:INFO|DEBUG|TRACE)\](?:\s*\[[^\[\]]*\])?:\s*(.*)$"
)
PAYLOAD_FATAL_RX = re.compile(r"^\s*FATAL\s*[:\-]")
PAYLOAD_ERROR_RX = re.compile(r"^\s*(?:ERROR|SEVERE)\s*[:\-]")
PAYLOAD_WARN_RX = re.compile(r"^\s*(?:WARN|WARNING)\s*[:\-]")

CLIENT_HARD_ERROR_RX = re.compile(
    r"(MixinApplyError|MixinTransformerError|NoClassDefFoundError|NoSuchMethodError|"
    r"Exception in thread|\[ModPorterProbe\] FAIL|\[ModPorterDimensions\] FAIL|"
    r"\[ModPorterContent\] FAIL|^\s*Caused by:|^\s*(?:[a-zA-Z0-9_.$]+(?:Exception|Error): ))"
)
SERVER_HARD_ERROR_RX = re.compile(
    r"(MixinApplyError|MixinTransformerError|NoClassDefFoundError|NoSuchMethodError|"
    r"Exception in thread|No key layers in MapLike|^\s*Caused by:|^\s*(?:[a-zA-Z0-9_.$]+(?:Exception|Error): ))"
)

# Exact non-functional environmental noise matchers (WARN level ONLY)
_TS_HDR = r"^\[(?:\d{2}:\d{2}:\d{2}|\d{2}[A-Za-z]{3}\d{4} \d{2}:\d{2}:\d{2}\.\d{3})\] "
VANILLA_OVERLOAD_RX = re.compile(
    _TS_HDR
    + r"\[Server thread/WARN\] "
    + r"\[(?:minecraft/MinecraftServer|net\.minecraft\.server\.MinecraftServer/?)\]: "
    + r"Can't keep up! Is the server overloaded\? Running \d+ms or \d+ ticks behind$"
)
OFFLINE_BANNER_LINES = frozenset({
    "**** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!",
    "The server will make no attempt to authenticate usernames. Beware.",
    "While this makes the game possible to play without internet access, it also opens up the ability for hackers to connect with any username they choose.",
    'To change this, set "online-mode" to "true" in the server.properties file.',
})
OFFLINE_SERVER_THREAD_RX = re.compile(
    _TS_HDR
    + r"\[Server thread/WARN\](?: \[(?:minecraft/(?:DedicatedServer|MinecraftServer)|net\.minecraft\.server\.(?:dedicated\.DedicatedServer|MinecraftServer)/?|net\.minecraft\.class_3176)\])?:\s*(.+)$"
)
OFFLINE_CHAT_KEY_RX = re.compile(
    _TS_HDR
    + r"\[Render thread/WARN\](?: \[(?:minecraft/ClientPacketListener|net\.minecraft\.client\.multiplayer\.ClientPacketListener/?)\])?:\s*"
    + r"(Ignoring chat session from [A-Za-z0-9_]{1,32} due to missing Services public key)$"
)
EMPTY_SOUND_LINE_RX = re.compile(
    _TS_HDR
    + r"\[[^/\[\]]+/WARN\](?: \[[^\[\]]+\])?:\s*"
    + r"Unable to play empty soundEvent:\s*(minecraft:[a-z0-9_./-]+)$"
)
VANILLA_1211_MISSING_SOUND_RX = re.compile(
    _TS_HDR
    + r"\[Render thread/WARN\] \[(?:net\.minecraft\.class_1140|minecraft/SoundManager|net\.minecraft\.client\.sounds\.SoundManager/?)\]: "
    + r"Missing sound for event: (minecraft:[a-z0-9_./-]+)$"
)
VANILLA_1211_SHADER_SAMPLER_RX = re.compile(
    _TS_HDR
    + r"\[Render thread/WARN\] \[(?:net\.minecraft\.class_5944|minecraft/ShaderInstance|net\.minecraft\.client\.renderer\.ShaderInstance/?)\]: "
    + r"Shader ([a-z0-9_./-]+) could not find sampler named ([A-Za-z0-9_]+) in the specified shader program\.$"
)
POLICY_NAME = "verified-upstream-and-vanilla.v2"

# Functional attribution matchers (ALWAYS BLOCKING — attribution ONLY!)
OPT_JEI_ERR_RX = re.compile(
    r"Error loading class: mezz/jei/fabric/platform/RenderHelper \(java\.lang\.ClassNotFoundException:"
)
OPT_JEI_TARGET_RX = re.compile(
    r"@Mixin target mezz\.jei\.fabric\.platform\.RenderHelper was not found "
    r"appleskin\.jei\.mixins\.json:JEIRenderHelperMixin"
)
AMECS_ERR_RX = re.compile(
    r"Error loading class: de/siphalor/amecs/key_modifiers/impl/AmecsKeyModifiersEarlyInit "
    r"\(java\.lang\.ClassNotFoundException:"
)
MISSING_SOUND_RX = re.compile(r"Missing sound for event:\s*(minecraft:[a-z0-9_./-]+)")
SHADER_SAMPLER_RX = re.compile(r"Shader .+ could not find sampler named .+ in the specified shader program\.")
REI_RELOAD_RACE_RX = re.compile(
    r"\[REI\] (?:Trying to start reload plugins of stage .+ but found \d+ existing reload task\(s\)!|"
    r"Found \d+ existing reload task\(s\) after trying to terminate them!)"
)
HARD_FUNCTIONAL_RX = re.compile(
    r"(ClassNotFoundException|NoClassDefFoundError|@Mixin target .+ was not found|"
    r"Missing model|Missing textures? in model|Unable to load model|"
    r"Shader .+ could not find|OpenGL (?:error|warning)|GL_INVALID)"
)


def strip_line(raw: str) -> str:
    return LINE_NUM_PREFIX.sub("", raw).strip()


def normalize_for_control(raw: str) -> str:
    return TS_PREFIX.sub("", strip_line(raw)).strip()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def sha1_file(path: Path) -> str:
    h = hashlib.sha1()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def pre_world_boundary_line(text: str) -> int | None:
    for idx, ln in enumerate(text.splitlines(), 1):
        if "[ModPorterDimensions] BEGIN " in ln or "[ModPorterContent] BEGIN " in ln:
            return idx
    return None


def line_number_of(diag_entry: str) -> int:
    m = re.match(r"^L(\d+):\s*", diag_entry)
    return int(m.group(1)) if m else 0


def strip_glsl_comments_and_uniform_decl(src: str, sampler: str) -> str:
    no_block = re.sub(r"/\*.*?\*/", "", src, flags=re.S)
    no_line = re.sub(r"//[^\n]*", "", no_block)
    return re.sub(rf"\buniform\s+\S+\s+{re.escape(sampler)}\s*;", "", no_line)


def load_target_vanilla_1211_bundle(
    *,
    receipt: dict,
    control_receipt: dict,
    assets_dir: Path | None,
    client_jar: Path | None,
) -> dict | None:
    if receipt.get("mc") != "1.21.1" or str(receipt.get("assetIndex")) != "17":
        return None
    if control_receipt.get("mc") != "1.21.1" or str(control_receipt.get("assetIndex")) != "17":
        return None
    if control_receipt.get("exitCode") != 0:
        return None
    if receipt.get("assetIndexSha256") != control_receipt.get("assetIndexSha256"):
        return None
    if not assets_dir or not assets_dir.is_dir() or not client_jar or not client_jar.is_file():
        return None
    idx_path = assets_dir / "indexes" / "17.json"
    if not idx_path.is_file():
        return None
    idx_sha256 = sha256_file(idx_path)
    if idx_sha256 != receipt.get("assetIndexSha256"):
        return None
    idx_data = json.loads(idx_path.read_text(encoding="utf-8"))
    snd_info = idx_data.get("objects", {}).get("minecraft/sounds.json")
    if not isinstance(snd_info, dict) or not snd_info.get("hash"):
        return None
    snd_sha1 = str(snd_info["hash"])
    snd_obj = assets_dir / "objects" / snd_sha1[:2] / snd_sha1
    if not snd_obj.is_file() or sha1_file(snd_obj) != snd_sha1:
        return None
    snd_sha256 = sha256_file(snd_obj)
    sounds_data = json.loads(snd_obj.read_text(encoding="utf-8"))
    if not isinstance(sounds_data, dict):
        return None
    return {
        "mc": "1.21.1",
        "assetIndex": "17",
        "assetIndexSha256": idx_sha256,
        "soundsObjectSha1": snd_sha1,
        "soundsSha256": snd_sha256,
        "soundsKeys": set(sounds_data.keys()),
        "clientJar": client_jar,
        "clientJarSha256": sha256_file(client_jar),
    }


def prove_vanilla_1211_missing_sound(event_id: str, bundle: dict, mod_jars: list[Path]) -> dict | None:
    bare = event_id.split(":", 1)[1] if ":" in event_id else ""
    if not bare or bare in bundle["soundsKeys"]:
        return None
    for jar in mod_jars:
        if not jar.is_file():
            continue
        with zipfile.ZipFile(jar) as zf:
            for zinfo in zf.infolist():
                if zinfo.filename == "assets/minecraft/sounds.json" or zinfo.filename.endswith("/assets/minecraft/sounds.json"):
                    try:
                        data = json.loads(zf.read(zinfo.filename).decode("utf-8"))
                    except Exception:
                        return None
                    if not isinstance(data, dict) or bare in data:
                        return None
    needle = bare.encode("utf-8")
    hit_class = None
    with zipfile.ZipFile(bundle["clientJar"]) as zf:
        for name in sorted(zf.namelist()):
            if name.endswith(".class") and needle in zf.read(name):
                hit_class = name
                break
    if hit_class is None:
        return None
    return {
        "kind": "verified-vanilla-1.21.1-missing-sound-event",
        "event": event_id,
        "mc": bundle["mc"],
        "assetIndex": bundle["assetIndex"],
        "assetIndexSha256": bundle["assetIndexSha256"],
        "soundsObjectSha1": bundle["soundsObjectSha1"],
        "soundsSha256": bundle["soundsSha256"],
        "clientJarSha256": bundle["clientJarSha256"],
        "registeredInClass": hit_class,
        "modOverrideAbsent": True,
    }


def prove_vanilla_1211_unused_shader_sampler(shader: str, sampler: str, bundle: dict, mod_jars: list[Path]) -> dict | None:
    json_entry = f"assets/minecraft/shaders/core/{shader}.json"
    with zipfile.ZipFile(bundle["clientJar"]) as zf:
        names = set(zf.namelist())
        if json_entry not in names:
            return None
        json_bytes = zf.read(json_entry)
        try:
            doc = json.loads(json_bytes.decode("utf-8"))
        except Exception:
            return None
        samplers = doc.get("samplers") if isinstance(doc, dict) else None
        if not isinstance(samplers, list) or not any(isinstance(s, dict) and s.get("name") == sampler for s in samplers):
            return None
        v_name = doc.get("vertex")
        f_name = doc.get("fragment")
        if not isinstance(v_name, str) or not isinstance(f_name, str):
            return None
        v_entry = f"assets/minecraft/shaders/core/{v_name}.vsh"
        f_entry = f"assets/minecraft/shaders/core/{f_name}.fsh"
        if v_entry not in names or f_entry not in names:
            return None
        v_bytes = zf.read(v_entry)
        f_bytes = zf.read(f_entry)
    for jar in mod_jars:
        if not jar.is_file():
            continue
        with zipfile.ZipFile(jar) as zf:
            for zname in zf.namelist():
                for target_entry in (json_entry, v_entry, f_entry):
                    if zname == target_entry or zname.endswith("/" + target_entry):
                        return None
    v_body = strip_glsl_comments_and_uniform_decl(v_bytes.decode("utf-8", errors="replace"), sampler)
    f_body = strip_glsl_comments_and_uniform_decl(f_bytes.decode("utf-8", errors="replace"), sampler)
    token_rx = re.compile(rf"\b{re.escape(sampler)}\b")
    if token_rx.search(v_body) or token_rx.search(f_body):
        return None
    return {
        "kind": "verified-vanilla-1.21.1-unused-shader-sampler",
        "shader": shader,
        "sampler": sampler,
        "mc": bundle["mc"],
        "assetIndex": bundle["assetIndex"],
        "assetIndexSha256": bundle["assetIndexSha256"],
        "clientJarSha256": bundle["clientJarSha256"],
        "shaderJsonSha256": hashlib.sha256(json_bytes).hexdigest(),
        "vertexShaderSha256": hashlib.sha256(v_bytes).hexdigest(),
        "fragmentShaderSha256": hashlib.sha256(f_bytes).hexdigest(),
        "modOverrideAbsent": True,
    }


def classify_log_severity(ln: str, *, server: bool = False) -> str | None:
    plain = ANSI_ESCAPE_RX.sub("", ln)
    hard_err_rx = SERVER_HARD_ERROR_RX if server else CLIENT_HARD_ERROR_RX
    if BRACKET_FATAL_RX.search(plain) or PREFIX_FATAL_RX.match(plain):
        return "FATAL"
    if BRACKET_ERROR_RX.search(plain) or PREFIX_ERROR_RX.match(plain) or hard_err_rx.search(plain):
        return "ERROR"
    if BRACKET_WARN_RX.search(plain) or PREFIX_WARN_RX.match(plain):
        return "WARN"
    m_info = INFO_HDR_RX.match(plain)
    if m_info:
        body = m_info.group(1)
        if PAYLOAD_FATAL_RX.match(body):
            return "FATAL"
        if PAYLOAD_ERROR_RX.match(body):
            return "ERROR"
        if PAYLOAD_WARN_RX.match(body):
            return "WARN"
    return None


def collect_diagnostics(text: str, *, server: bool = False) -> dict[str, list[str]]:
    errors: list[str] = []
    fatals: list[str] = []
    warns: list[str] = []
    for idx, ln in enumerate(text.splitlines(), 1):
        sev = classify_log_severity(ln, server=server)
        if sev == "FATAL":
            fatals.append(f"L{idx}: {ln}")
        elif sev == "ERROR":
            errors.append(f"L{idx}: {ln}")
        elif sev == "WARN":
            warns.append(f"L{idx}: {ln}")
    return {"errors": errors, "fatals": fatals, "warns": warns}


def resolve_game_log(receipt: dict, receipt_path: Path) -> tuple[Path, str]:
    expected_sha = receipt.get("gameLogSha256")
    if not expected_sha or not re.fullmatch(r"[0-9a-f]{64}", expected_sha):
        raise ValueError(f"Missing or invalid gameLogSha256 in {receipt_path}")
    raw_game = receipt.get("gameLog") or ""
    game_path = Path(raw_game) if raw_game else None
    if game_path and game_path.is_file() and sha256_file(game_path) == expected_sha:
        return game_path, "direct"

    if game_path and game_path.name == "latest.log" and receipt_path.name.endswith(".console.receipt.json"):
        stem = receipt_path.name[: -len(".console.receipt.json")]
        sibling = receipt_path.with_name(f"{stem}.game.log")
        if sibling.is_file() and sha256_file(sibling) == expected_sha:
            return sibling, "archived-sibling-copy"
        if sibling.is_file():
            raise ValueError(
                f"Archived sibling game log SHA-256 mismatch for {receipt_path.name}: "
                f"expected {expected_sha}, got {sha256_file(sibling)}"
            )
        raise ValueError(
            f"Live gameLog overwritten ({raw_game}) and required archived sibling {sibling.name} is missing"
        )
    raise ValueError(f"Game log missing or SHA-256 mismatch for {receipt_path}: {raw_game}")


def verify_and_read_raw_logs(receipt: dict, receipt_path: Path, *, kind: str, label: str) -> dict:
    console_path = Path(receipt["consoleLog"])
    if not console_path.is_file():
        raise SystemExit(f"[audit] Missing console log for {label}: {console_path}")
    if sha256_file(console_path) != receipt.get("consoleLogSha256"):
        raise SystemExit(f"[audit] Console log SHA-256 mismatch for {label}: {console_path}")
    game_path, resolution = resolve_game_log(receipt, receipt_path)

    console_text = console_path.read_text(encoding="utf-8", errors="replace")
    game_text = game_path.read_text(encoding="utf-8", errors="replace")
    c_diag = collect_diagnostics(console_text, server=(kind == "server"))
    g_diag = collect_diagnostics(game_text, server=(kind == "server"))

    if c_diag["errors"] != receipt.get("consoleErrors") or g_diag["errors"] != receipt.get("gameErrors"):
        raise SystemExit(f"[audit] {label} re-parsed raw ERROR lines disagree with receipt")
    if c_diag["fatals"] != receipt.get("consoleFatals") or g_diag["fatals"] != receipt.get("gameFatals"):
        raise SystemExit(f"[audit] {label} re-parsed raw FATAL lines disagree with receipt")
    if c_diag["warns"] != receipt.get("consoleWarns") or g_diag["warns"] != receipt.get("gameWarns"):
        raise SystemExit(f"[audit] {label} re-parsed raw WARN lines disagree with receipt")

    gametest_diag = {"errors": [], "fatals": [], "warns": []}
    gametest_path_str = None
    gt_raw = receipt.get("gametestLog")
    if gt_raw:
        gt_path = Path(gt_raw)
        if not gt_path.is_file():
            raise SystemExit(f"[audit] Missing gametestLog for {label}: {gt_path}")
        if receipt.get("gametestLogSha256") and sha256_file(gt_path) != receipt["gametestLogSha256"]:
            raise SystemExit(f"[audit] gametestLog SHA-256 mismatch for {label}: {gt_path}")
        gametest_diag = collect_diagnostics(gt_path.read_text(encoding="utf-8", errors="replace"), server=True)
        gametest_path_str = str(gt_path)

    return {
        "consolePath": str(console_path),
        "consoleSha256": receipt["consoleLogSha256"],
        "consoleText": console_text,
        "gamePath": str(game_path),
        "gameResolution": resolution,
        "gameSha256": receipt["gameLogSha256"],
        "gameText": game_text,
        "gametestPath": gametest_path_str,
        "console": c_diag,
        "game": g_diag,
        "gametest": gametest_diag,
    }


def load_vanilla_empty_sounds(assets_dir: Path, asset_index: str) -> set[str]:
    idx_path = assets_dir / "indexes" / f"{asset_index}.json"
    if not idx_path.is_file():
        return set()
    idx_data = json.loads(idx_path.read_text(encoding="utf-8"))
    sounds_info = idx_data.get("objects", {}).get("minecraft/sounds.json")
    if not sounds_info:
        return set()
    h = sounds_info["hash"]
    obj_path = assets_dir / "objects" / h[:2] / h
    if not obj_path.is_file():
        return set()
    sounds = json.loads(obj_path.read_text(encoding="utf-8"))
    return {
        f"minecraft:{k}"
        for k, v in sounds.items()
        if isinstance(v, dict) and v.get("sounds") == []
    }


def load_mod_sound_overrides(mod_jars: list[Path]) -> set[str]:
    overrides: set[str] = set()
    for jar in mod_jars:
        if not jar.is_file():
            continue
        with zipfile.ZipFile(jar) as zf:
            for info in zf.infolist():
                if info.filename == "assets/minecraft/sounds.json" or info.filename.endswith(
                    "/assets/minecraft/sounds.json"
                ):
                    data = json.loads(zf.read(info.filename).decode("utf-8"))
                    overrides.update(f"minecraft:{k}" for k in data.keys())
    return overrides


def mod_jar_id(jar: Path) -> str | None:
    if not jar.is_file():
        return None
    try:
        with zipfile.ZipFile(jar) as zf:
            if "fabric.mod.json" not in zf.namelist():
                return None
            meta = json.loads(zf.read("fabric.mod.json").decode("utf-8"))
            val = meta.get("id")
            return str(val) if val is not None else None
    except Exception:
        return None


def is_target_mod(entry: dict, mods_dir: Path | None, target_mod_id: str) -> bool:
    if target_mod_id.lower() in entry["name"].lower():
        return True
    if mods_dir is not None:
        mid = mod_jar_id(mods_dir / entry["name"])
        if mid and mid.lower() == target_mod_id.lower():
            return True
    return False


def verify_staged_mod_hashes(rec: dict, base_dir: Path, label: str) -> dict[str, str]:
    mods_dir = base_dir / "mods"
    result: dict[str, str] = {}
    for m in rec.get("mods", []):
        name = m["name"]
        expected = m["sha256"].lower()
        jar = mods_dir / name
        if not jar.is_file():
            raise SystemExit(f"[audit] Missing staged mod JAR for {label}: {jar}")
        actual = sha256_file(jar).lower()
        if actual != expected:
            raise SystemExit(
                f"[audit] Mod JAR SHA-256 mismatch for {label}/{name}: expected {expected}, got {actual}"
            )
        result[name] = expected
    return result


def prove_optional_jei_mixin_in_target_jar(mod_jars: list[Path], target_mod_id: str) -> dict:
    for jar in mod_jars:
        if not jar.is_file():
            continue
        with zipfile.ZipFile(jar) as zf:
            if "fabric.mod.json" not in zf.namelist():
                continue
            fmj = json.loads(zf.read("fabric.mod.json").decode("utf-8"))
            if fmj.get("id") != target_mod_id:
                continue
            mixin_entries = fmj.get("mixins", [])
            cfg_names: list[str] = []
            for el in mixin_entries:
                if isinstance(el, str):
                    cfg_names.append(el)
                elif isinstance(el, dict) and isinstance(el.get("config"), str):
                    cfg_names.append(el["config"])
            if "appleskin.jei.mixins.json" not in cfg_names:
                return {"proved": False, "reason": "appleskin.jei.mixins.json not declared in fabric.mod.json"}
            if "appleskin.jei.mixins.json" not in zf.namelist():
                return {"proved": False, "reason": "appleskin.jei.mixins.json missing from target JAR"}
            cfg = json.loads(zf.read("appleskin.jei.mixins.json").decode("utf-8"))
            required = cfg.get("required", True)
            client_mixins = cfg.get("client", [])
            if required is False and "JEIRenderHelperMixin" in client_mixins:
                return {
                    "proved": True,
                    "jar": jar.name,
                    "jarSha256": sha256_file(jar),
                    "mixinConfig": "appleskin.jei.mixins.json",
                    "required": False,
                    "plugin": cfg.get("plugin"),
                    "mixin": "JEIRenderHelperMixin",
                }
            return {
                "proved": False,
                "reason": f"Unexpected appleskin.jei.mixins.json: required={required}, client={client_mixins}",
            }
    return {"proved": False, "reason": f"Target mod '{target_mod_id}' JAR not found in lane mods"}


def prove_jei_amecs_mixin(mod_jars: list[Path]) -> dict:
    for jar in mod_jars:
        if "jei" not in jar.name.lower() or "mezz_config" in jar.name.lower():
            continue
        with zipfile.ZipFile(jar) as zf:
            if "jei.mixins.json" not in zf.namelist():
                return {"proved": False, "reason": f"jei.mixins.json missing from {jar.name}"}
            cfg = json.loads(zf.read("jei.mixins.json").decode("utf-8"))
            listed = list(cfg.get("mixins", [])) + list(cfg.get("client", [])) + list(cfg.get("server", []))
            if "AmecsKeyModifiersEarlyInitMixin" in listed:
                return {
                    "proved": True,
                    "jar": jar.name,
                    "jarSha256": sha256_file(jar),
                    "mixinConfig": "jei.mixins.json",
                    "mixin": "AmecsKeyModifiersEarlyInitMixin",
                }
            return {"proved": False, "reason": f"AmecsKeyModifiersEarlyInitMixin not in {jar.name}!/jei.mixins.json"}
    return {"proved": False, "reason": "No JEI JAR found in lane mods"}


def verify_client_control_env(
    target_rec: dict,
    control_rec: dict,
    label: str,
    target_mod_id: str,
    require_same_non_target_mods: bool,
    *,
    target_path: Path | None = None,
    control_path: Path | None = None,
) -> dict:
    if control_rec.get("exitCode") != 0:
        raise SystemExit(f"[audit] Control '{label}' did not exit 0: {control_rec.get('exitCode')}")
    if target_path is not None and control_path is not None:
        if target_path.resolve() == control_path.resolve():
            raise SystemExit(f"[audit] Control '{label}' cannot be the tested receipt itself")
    ctrl_dir = Path(control_rec["gameDir"]).resolve()
    tgt_dir = Path(target_rec["gameDir"]).resolve()
    if ctrl_dir == tgt_dir:
        raise SystemExit(f"[audit] Control '{label}' cannot share gameDir with tested lane: {ctrl_dir}")
    if Path(control_rec["consoleLog"]).resolve() == Path(target_rec["consoleLog"]).resolve():
        raise SystemExit(f"[audit] Control '{label}' cannot share consoleLog with tested lane")
    ctrl_raw = verify_and_read_raw_logs(control_rec, control_path or ctrl_dir / "control.receipt.json", kind="client", label=f"control:{label}")
    tgt_game_p, _ = resolve_game_log(target_rec, target_path or tgt_dir / "lane.receipt.json")
    if Path(ctrl_raw["gamePath"]).resolve() == tgt_game_p.resolve():
        raise SystemExit(f"[audit] Control '{label}' cannot share gameLog with tested lane")
    ctrl_c_txt = Path(ctrl_raw["consolePath"]).read_text(encoding="utf-8", errors="replace")
    ctrl_g_txt = Path(ctrl_raw["gamePath"]).read_text(encoding="utf-8", errors="replace")
    for tok in ("[ModPorterProbe] VANILLA_CONTROL_OK", "[ModPorterProbe] PASS mode=control reload=false"):
        if tok not in ctrl_c_txt or tok not in ctrl_g_txt:
            raise SystemExit(f"[audit] Control '{label}' logs missing required marker: {tok!r}")
    if "[ModPorterProbe] FAIL" in ctrl_c_txt or "[ModPorterProbe] FAIL" in ctrl_g_txt:
        raise SystemExit(f"[audit] Control '{label}' logs contain [ModPorterProbe] FAIL")
    ctrl_hashes = verify_staged_mod_hashes(control_rec, ctrl_dir, f"control:{label}")
    tgt_hashes = verify_staged_mod_hashes(target_rec, tgt_dir, f"lane:{label}")

    for m in control_rec.get("mods", []):
        if is_target_mod(m, ctrl_dir / "mods", target_mod_id):
            raise SystemExit(
                f"[audit] Control '{label}' must NOT contain target mod '{target_mod_id}', found {m['name']}"
            )
    for field in ("mc", "loader", "dataVersion", "assetIndex", "assetIndexSha256", "launchFlags"):
        if target_rec.get(field) != control_rec.get(field):
            raise SystemExit(
                f"[audit] Control '{label}' mismatch on '{field}': "
                f"lane={target_rec.get(field)!r} vs control={control_rec.get(field)!r}"
            )
    if target_rec.get("jvmFlags", []) != control_rec.get("jvmFlags", []):
        raise SystemExit(
            f"[audit] Control '{label}' mismatch on 'jvmFlags': "
            f"lane={target_rec.get('jvmFlags', [])!r} vs control={control_rec.get('jvmFlags', [])!r}"
        )
    if require_same_non_target_mods:
        expected_non_target = {
            m["name"]: tgt_hashes[m["name"]]
            for m in target_rec.get("mods", [])
            if not is_target_mod(m, tgt_dir / "mods", target_mod_id)
        }
        if ctrl_hashes != expected_non_target:
            raise SystemExit(
                f"[audit] Control '{label}' non-target mod SHA-256 map mismatch:\n"
                f"  control={ctrl_hashes}\n  lane_non_target={expected_non_target}"
            )
        if target_rec.get("stagedConfigs", []) != control_rec.get("stagedConfigs", []):
            raise SystemExit(
                f"[audit] Control '{label}' stagedConfigs mismatch:\n"
                f"  control={control_rec.get('stagedConfigs', [])}\n  lane={target_rec.get('stagedConfigs', [])}"
            )
    return {
        "verified": True,
        "targetModAbsent": True,
        "sameEnvFields": True,
        "sameNonTargetModHashes": require_same_non_target_mods,
        "controlModCount": len(ctrl_hashes),
        "controlHadErrorsOrFatals": (control_rec.get("errorCount", 0) != 0 or control_rec.get("fatalCount", 0) != 0),
    }


def verify_server_control_env(
    target_rec: dict,
    control_rec: dict,
    label: str,
    target_mod_id: str,
    *,
    target_path: Path | None = None,
    control_path: Path | None = None,
) -> dict:
    if not control_rec.get("reachedDone"):
        raise SystemExit(f"[audit] Server control '{label}' did not reach Done")
    if control_rec.get("exitCode") != 0:
        raise SystemExit(f"[audit] Server control '{label}' exited {control_rec.get('exitCode')}")
    if target_path is not None and control_path is not None:
        if target_path.resolve() == control_path.resolve():
            raise SystemExit(f"[audit] Server control '{label}' cannot be the tested receipt itself")
    ctrl_dir = Path(control_rec["runDir"]).resolve() if control_rec.get("runDir") else Path(control_rec["consoleLog"]).resolve().parent
    tgt_dir = Path(target_rec["runDir"]).resolve() if target_rec.get("runDir") else Path(target_rec["consoleLog"]).resolve().parent
    if ctrl_dir == tgt_dir:
        raise SystemExit(f"[audit] Server control '{label}' cannot share runDir with tested server: {ctrl_dir}")
    if Path(control_rec["consoleLog"]).resolve() == Path(target_rec["consoleLog"]).resolve():
        raise SystemExit(f"[audit] Server control '{label}' cannot share consoleLog with tested server")
    ctrl_raw = verify_and_read_raw_logs(control_rec, control_path or ctrl_dir / "control.receipt.json", kind="server", label=f"server-control:{label}")
    tgt_game_p, _ = resolve_game_log(target_rec, target_path or tgt_dir / "server.receipt.json")
    if Path(ctrl_raw["gamePath"]).resolve() == tgt_game_p.resolve():
        raise SystemExit(f"[audit] Server control '{label}' cannot share gameLog with tested server")
    if bool(target_rec.get("restart", False)) != bool(control_rec.get("restart", False)):
        raise SystemExit(
            f"[audit] Server control '{label}' restart mismatch: "
            f"server={bool(target_rec.get('restart', False))} vs control={bool(control_rec.get('restart', False))}"
        )
    ctrl_hashes = verify_staged_mod_hashes(control_rec, ctrl_dir, f"server-control:{label}")
    tgt_hashes = verify_staged_mod_hashes(target_rec, tgt_dir, f"server:{label}")

    for m in control_rec.get("mods", []):
        if is_target_mod(m, ctrl_dir / "mods", target_mod_id):
            raise SystemExit(
                f"[audit] Server control '{label}' must NOT contain target mod '{target_mod_id}', found {m['name']}"
            )
    for field in ("serverJar", "serverJarSha256", "levelType"):
        if target_rec.get(field) != control_rec.get(field):
            raise SystemExit(
                f"[audit] Server control '{label}' mismatch on '{field}': "
                f"server={target_rec.get(field)!r} vs control={control_rec.get(field)!r}"
            )
    if target_rec.get("jvmFlags", []) != control_rec.get("jvmFlags", []):
        raise SystemExit(
            f"[audit] Server control '{label}' mismatch on 'jvmFlags': "
            f"server={target_rec.get('jvmFlags', [])!r} vs control={control_rec.get('jvmFlags', [])!r}"
        )
    expected_non_target = {
        m["name"]: tgt_hashes[m["name"]]
        for m in target_rec.get("mods", [])
        if not is_target_mod(m, tgt_dir / "mods", target_mod_id)
    }
    if ctrl_hashes != expected_non_target:
        raise SystemExit(
            f"[audit] Server control '{label}' non-target mod SHA-256 map mismatch:\n"
            f"  control={ctrl_hashes}\n  server_non_target={expected_non_target}"
        )
    return {
        "verified": True,
        "targetModAbsent": True,
        "sameServerJarSha256": True,
        "sameLevelType": True,
        "sameNonTargetModHashes": True,
        "controlModCount": len(ctrl_hashes),
        "controlHadErrorsOrFatals": (control_rec.get("errorCount", 0) != 0 or control_rec.get("fatalCount", 0) != 0),
    }


def warn_sets_by_source(rec: dict) -> dict[str, set[str]]:
    return {
        "console": {normalize_for_control(ln) for ln in rec.get("consoleWarns", [])},
        "game": {normalize_for_control(ln) for ln in rec.get("gameWarns", [])},
    }


def error_sets_by_source(rec: dict) -> dict[str, set[str]]:
    return {
        "console": {normalize_for_control(ln) for ln in rec.get("consoleErrors", [])},
        "game": {normalize_for_control(ln) for ln in rec.get("gameErrors", [])},
    }


def classify_diagnostic_line(
    *,
    kind: str,
    source: str,
    level: str,
    raw_line: str,
    launch_flags: list[str],
    vanilla_warns: dict[str, set[str]],
    vanilla_errors: dict[str, set[str]],
    ext_warns: dict[str, set[str]],
    ext_errors: dict[str, set[str]],
    srv_warns: dict[str, set[str]],
    srv_errors: dict[str, set[str]],
    proved_empty_sounds: set[str],
    empty_sound_counts_match: dict[str, bool],
    has_jei: bool,
    opt_jei_proof: dict | None,
    jei_amecs_proof: dict | None,
    lane_name: str,
    vanilla_bundle: dict | None = None,
    mod_jars: list[Path] | None = None,
    is_preworld: bool = False,
    four_way_count: int = 0,
    sound_proof_cache: dict[str, dict | None] | None = None,
    shader_proof_cache: dict[tuple[str, str], dict | None] | None = None,
) -> dict:
    clean = strip_line(raw_line)
    norm = normalize_for_control(raw_line)

    # ERROR and FATAL ALWAYS block Strict (upstream/control match is attribution ONLY)
    if level == "FATAL":
        return {
            "source": source, "level": level, "line": clean,
            "origin": "UNKNOWN_FATAL", "disposition": "blocking_unknown", "strictBlocking": True,
        }
    if level == "ERROR":
        if kind == "server" and norm in srv_errors.get(source, set()):
            return {
                "source": source, "level": level, "line": clean,
                "origin": "attributed-server-control-error", "disposition": "blocking_attributed_functional", "strictBlocking": True,
            }
        if kind == "client" and norm in vanilla_errors.get(source, set()):
            return {
                "source": source, "level": level, "line": clean,
                "origin": "attributed-vanilla-control-error", "disposition": "blocking_attributed_functional", "strictBlocking": True,
            }
        if kind == "client" and norm in ext_errors.get(source, set()):
            return {
                "source": source, "level": level, "line": clean,
                "origin": f"attributed-external-control-error:{lane_name}", "disposition": "blocking_attributed_functional", "strictBlocking": True,
            }
        return {
            "source": source, "level": level, "line": clean,
            "origin": "UNKNOWN_ERROR", "disposition": "blocking_unknown", "strictBlocking": True,
        }

    # --- WARN level ---
    # 1. Exact non-functional vanilla server overload scheduling notice (applies to server, integrated server, gametest)
    if VANILLA_OVERLOAD_RX.match(clean):
        return {
            "source": source, "level": level, "line": clean,
            "origin": "env-vanilla-server-overload", "disposition": "allowed_environmental_noise", "strictBlocking": False,
        }

    # 2. Exact vanilla offline-mode server banner (online-mode=false, matched in server control)
    if kind == "server":
        m_off = OFFLINE_SERVER_THREAD_RX.match(clean)
        if m_off and m_off.group(1) in OFFLINE_BANNER_LINES and norm in srv_warns.get(source, set()):
            return {
                "source": source, "level": level, "line": clean,
                "origin": "env-vanilla-server-offline-mode", "disposition": "allowed_environmental_noise", "strictBlocking": False,
            }
        if norm in srv_warns.get(source, set()):
            return {
                "source": source, "level": level, "line": clean,
                "origin": "attributed-vanilla-server-control-functional", "disposition": "blocking_attributed_functional", "strictBlocking": True,
            }
        return {
            "source": source, "level": level, "line": clean,
            "origin": "UNKNOWN_WARN", "disposition": "blocking_unknown", "strictBlocking": True,
        }

    # 3. Client-side exact offline dev-mode missing Services public key notice
    if kind == "client":
        m_chat = OFFLINE_CHAT_KEY_RX.match(clean)
        if (
            m_chat
            and ("--offlineDeveloperMode" in launch_flags or "--disableChat" in launch_flags)
            and norm in vanilla_warns.get(source, set())
        ):
            return {
                "source": source, "level": level, "line": clean,
                "origin": "env-vanilla-client-offline-chat-key", "disposition": "allowed_environmental_noise", "strictBlocking": False,
            }

    # 4. Pinned vanilla empty sound event (sounds == [], unoverridden, equal console & game counts)
    m_snd = EMPTY_SOUND_LINE_RX.match(clean)
    if m_snd:
        snd_id = m_snd.group(1)
        if snd_id in proved_empty_sounds and empty_sound_counts_match.get(snd_id, False):
            return {
                "source": source, "level": level, "line": clean,
                "origin": f"env-vanilla-empty-sound:{snd_id}", "disposition": "allowed_environmental_noise", "strictBlocking": False,
            }

    # 4b. verified-upstream-and-vanilla.v2 pre-world MC 1.21.1 vanilla proofs (4-way exact count equality)
    if kind == "client" and source in ("console", "game") and vanilla_bundle is not None and is_preworld and four_way_count > 0:
        m_ms = VANILLA_1211_MISSING_SOUND_RX.match(clean)
        if m_ms:
            ev_id = m_ms.group(1)
            cache = sound_proof_cache if sound_proof_cache is not None else {}
            if ev_id not in cache:
                cache[ev_id] = prove_vanilla_1211_missing_sound(ev_id, vanilla_bundle, mod_jars or [])
            proof = cache[ev_id]
            if proof is not None:
                return {
                    "source": source, "level": level, "line": clean,
                    "origin": f"verified-vanilla-1.21.1:missing-sound-event:{ev_id}",
                    "disposition": "verified_preexisting_vanilla",
                    "strictBlocking": False,
                    "evidence": {**proof, "countPerLog": four_way_count},
                }
        m_sh = VANILLA_1211_SHADER_SAMPLER_RX.match(clean)
        if m_sh:
            sh_name, samp_name = m_sh.group(1), m_sh.group(2)
            cache = shader_proof_cache if shader_proof_cache is not None else {}
            key = (sh_name, samp_name)
            if key not in cache:
                cache[key] = prove_vanilla_1211_unused_shader_sampler(sh_name, samp_name, vanilla_bundle, mod_jars or [])
            proof = cache[key]
            if proof is not None:
                return {
                    "source": source, "level": level, "line": clean,
                    "origin": f"verified-vanilla-1.21.1:unused-shader-sampler:{sh_name}:{samp_name}",
                    "disposition": "verified_preexisting_vanilla",
                    "strictBlocking": False,
                    "evidence": {**proof, "countPerLog": four_way_count},
                }

    # 5. Functional attributions (ALWAYS BLOCKING — NEVER EXEMPT!)
    if HARD_FUNCTIONAL_RX.search(norm):
        if AMECS_ERR_RX.search(norm) and norm in ext_warns.get(source, set()) and jei_amecs_proof and jei_amecs_proof.get("proved"):
            return {
                "source": source, "level": level, "line": clean,
                "origin": "attributed-dependency-functional:jei-amecs-mixin", "disposition": "blocking_attributed_functional", "strictBlocking": True,
            }
        if (OPT_JEI_ERR_RX.search(norm) or OPT_JEI_TARGET_RX.search(norm)) and (not has_jei) and opt_jei_proof and opt_jei_proof.get("proved"):
            return {
                "source": source, "level": level, "line": clean,
                "origin": "attributed-upstream-optional-mixin:appleskin-jei", "disposition": "blocking_attributed_functional", "strictBlocking": True,
            }
        if SHADER_SAMPLER_RX.search(norm) and norm in vanilla_warns.get(source, set()):
            return {
                "source": source, "level": level, "line": clean,
                "origin": "attributed-vanilla-functional:shader-sampler", "disposition": "blocking_attributed_functional", "strictBlocking": True,
            }
        if norm in vanilla_warns.get(source, set()):
            return {
                "source": source, "level": level, "line": clean,
                "origin": "attributed-vanilla-control-functional", "disposition": "blocking_attributed_functional", "strictBlocking": True,
            }
        if norm in ext_warns.get(source, set()):
            return {
                "source": source, "level": level, "line": clean,
                "origin": f"attributed-external-control-functional:{lane_name}", "disposition": "blocking_attributed_functional", "strictBlocking": True,
            }
        return {
            "source": source, "level": level, "line": clean,
            "origin": "UNKNOWN_FUNCTIONAL_WARN", "disposition": "blocking_unknown", "strictBlocking": True,
        }

    if MISSING_SOUND_RX.search(norm) and norm in vanilla_warns.get(source, set()):
        return {
            "source": source, "level": level, "line": clean,
            "origin": "attributed-vanilla-functional:missing-sound", "disposition": "blocking_attributed_functional", "strictBlocking": True,
        }
    if REI_RELOAD_RACE_RX.search(norm) and norm in ext_warns.get(source, set()):
        return {
            "source": source, "level": level, "line": clean,
            "origin": "attributed-dependency-functional:rei-reload-race", "disposition": "blocking_attributed_functional", "strictBlocking": True,
        }
    if norm in vanilla_warns.get(source, set()):
        return {
            "source": source, "level": level, "line": clean,
            "origin": "attributed-vanilla-control-functional", "disposition": "blocking_attributed_functional", "strictBlocking": True,
        }
    if norm in ext_warns.get(source, set()):
        return {
            "source": source, "level": level, "line": clean,
            "origin": f"attributed-external-control-functional:{lane_name}", "disposition": "blocking_attributed_functional", "strictBlocking": True,
        }
    return {
        "source": source, "level": level, "line": clean,
        "origin": "UNKNOWN_WARN", "disposition": "blocking_unknown", "strictBlocking": True,
    }


def _empty_sound_count_map(console_warns: list[str], game_warns: list[str]) -> dict[str, bool]:
    cc: Counter[str] = Counter()
    gc: Counter[str] = Counter()
    for ln in console_warns:
        m = EMPTY_SOUND_LINE_RX.match(strip_line(ln))
        if m:
            cc[m.group(1)] += 1
    for ln in game_warns:
        m = EMPTY_SOUND_LINE_RX.match(strip_line(ln))
        if m:
            gc[m.group(1)] += 1
    return {k: (cc[k] > 0 and cc[k] == gc[k]) for k in set(cc) | set(gc)}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--hop", required=True)
    ap.add_argument("--control-receipt", type=Path, default=None)
    ap.add_argument("--server-control-receipt", type=Path, default=None)
    ap.add_argument("--server-receipt", action="append", default=[], help="name=server_receipt_json_path")
    ap.add_argument("--lane", action="append", default=[], help="name=receipt_json_path")
    ap.add_argument("--lane-control", action="append", default=[], help="lane_name=control_receipt_json_path")
    ap.add_argument("--server-lane-control", action="append", default=[], help="server_lane_name=control_receipt_json_path")
    ap.add_argument("--target-mod-id", default="appleskin")
    ap.add_argument("--assets-dir", type=Path, default=None)
    ap.add_argument("--asset-index", default="")
    ap.add_argument("--client-jar", type=Path, default=None)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--no-fail-exit", action="store_true", help="Write audit JSON and exit 0 even when Strict is blocked")
    args = ap.parse_args()

    if not args.lane and not args.server_receipt:
        raise SystemExit("[audit] At least one --lane or --server-receipt is required")

    vanilla_ctrl_path = args.control_receipt.resolve(strict=True) if args.control_receipt else None
    vanilla_ctrl = json.loads(vanilla_ctrl_path.read_text(encoding="utf-8")) if vanilla_ctrl_path else None
    vanilla_warns = warn_sets_by_source(vanilla_ctrl) if vanilla_ctrl else {"console": set(), "game": set()}
    vanilla_warn_counts = (
        {
            "console": Counter(normalize_for_control(ln) for ln in vanilla_ctrl.get("consoleWarns", [])),
            "game": Counter(normalize_for_control(ln) for ln in vanilla_ctrl.get("gameWarns", [])),
        }
        if vanilla_ctrl
        else {"console": Counter(), "game": Counter()}
    )
    vanilla_errors = error_sets_by_source(vanilla_ctrl) if vanilla_ctrl else {"console": set(), "game": set()}

    lane_controls: dict[str, tuple[Path, dict]] = {}
    for spec in args.lane_control:
        lname, raw_p = spec.split("=", 1)
        p = Path(raw_p).resolve(strict=True)
        lane_controls[lname] = (p, json.loads(p.read_text(encoding="utf-8")))
    srv_lane_controls: dict[str, tuple[Path, dict]] = {}
    for spec in args.server_lane_control:
        lname, raw_p = spec.split("=", 1)
        p = Path(raw_p).resolve(strict=True)
        srv_lane_controls[lname] = (p, json.loads(p.read_text(encoding="utf-8")))

    vanilla_empty = (
        load_vanilla_empty_sounds(args.assets_dir, args.asset_index)
        if args.assets_dir and args.asset_index
        else set()
    )

    jei_lane_has_jei_warn = False
    audit_lanes: list[dict] = []
    total_errors = 0
    total_fatals = 0
    total_warns = 0
    total_allowed_noise = 0
    total_verified_preexisting = 0
    total_blocking_attributed = 0
    total_blocking_unknown = 0

    for spec in args.lane:
        name, raw_path = spec.split("=", 1)
        rpath = Path(raw_path).resolve(strict=True)
        rec = json.loads(rpath.read_text(encoding="utf-8"))
        if vanilla_ctrl is None:
            raise SystemExit(f"[audit] --control-receipt is required when auditing client lane '{name}'")

        raw_info = verify_and_read_raw_logs(rec, rpath, kind="client", label=name)
        vanilla_verify = verify_client_control_env(
            rec, vanilla_ctrl, f"vanilla:{name}", args.target_mod_id, require_same_non_target_mods=False,
            target_path=rpath, control_path=vanilla_ctrl_path,
        )

        ext_ctrl_info = lane_controls.get(name)
        ext_ctrl_verify = None
        ext_warns: dict[str, set[str]] = {"console": set(), "game": set()}
        ext_errors: dict[str, set[str]] = {"console": set(), "game": set()}
        ext_ctrl_path_str = None
        ext_ctrl_sha = None
        if ext_ctrl_info is not None:
            ep, erec = ext_ctrl_info
            ext_ctrl_verify = verify_client_control_env(
                rec, erec, f"ext:{name}", args.target_mod_id, require_same_non_target_mods=True,
                target_path=rpath, control_path=ep,
            )
            ext_warns = warn_sets_by_source(erec)
            ext_errors = error_sets_by_source(erec)
            ext_ctrl_path_str = str(ep)
            ext_ctrl_sha = sha256_file(ep)

        mods = [m["name"] for m in rec.get("mods", [])]
        has_jei = any("jei" in m.lower() and "mezz_config" not in m.lower() for m in mods)
        game_dir = Path(rec["gameDir"])
        mod_paths = [game_dir / "mods" / m for m in mods if (game_dir / "mods" / m).is_file()]
        overridden_sounds = load_mod_sound_overrides(mod_paths)
        proved_empty_sounds = vanilla_empty - overridden_sounds
        opt_jei_proof = (
            prove_optional_jei_mixin_in_target_jar(mod_paths, args.target_mod_id)
            if (not has_jei and args.target_mod_id == "appleskin")
            else None
        )
        jei_amecs_proof = prove_jei_amecs_mixin(mod_paths) if has_jei else None
        snd_counts_match = _empty_sound_count_map(raw_info["console"]["warns"], raw_info["game"]["warns"])
        boundaries = {
            "console": pre_world_boundary_line(raw_info["consoleText"]),
            "game": pre_world_boundary_line(raw_info["gameText"]),
        }
        preworld_counts = {
            "console": Counter(
                normalize_for_control(ln)
                for ln in raw_info["console"]["warns"]
                if boundaries["console"] is None or line_number_of(ln) < boundaries["console"]
            ),
            "game": Counter(
                normalize_for_control(ln)
                for ln in raw_info["game"]["warns"]
                if boundaries["game"] is None or line_number_of(ln) < boundaries["game"]
            ),
        }
        vanilla_bundle = load_target_vanilla_1211_bundle(
            receipt=rec,
            control_receipt=vanilla_ctrl,
            assets_dir=args.assets_dir,
            client_jar=args.client_jar,
        )
        sound_proof_cache: dict[str, dict | None] = {}
        shader_proof_cache: dict[tuple[str, str], dict | None] = {}

        entries = []
        counts: Counter[str] = Counter()
        for src in ("console", "game", "gametest"):
            for lvl, bucket in (("FATAL", "fatals"), ("ERROR", "errors"), ("WARN", "warns")):
                for ln in raw_info[src][bucket]:
                    norm_ln = normalize_for_control(ln)
                    is_pre = src in ("console", "game") and (
                        boundaries[src] is None or line_number_of(ln) < boundaries[src]
                    )
                    four_way = (
                        preworld_counts["console"][norm_ln]
                        if (
                            preworld_counts["console"][norm_ln] > 0
                            and preworld_counts["console"][norm_ln]
                            == preworld_counts["game"][norm_ln]
                            == vanilla_warn_counts["console"][norm_ln]
                            == vanilla_warn_counts["game"][norm_ln]
                        )
                        else 0
                    )
                    item = classify_diagnostic_line(
                        kind="client", source=src, level=lvl, raw_line=ln,
                        launch_flags=list(rec.get("launchFlags", [])),
                        vanilla_warns=vanilla_warns, vanilla_errors=vanilla_errors,
                        ext_warns=ext_warns, ext_errors=ext_errors,
                        srv_warns={"console": set(), "game": set()},
                        srv_errors={"console": set(), "game": set()},
                        proved_empty_sounds=proved_empty_sounds,
                        empty_sound_counts_match=snd_counts_match,
                        has_jei=has_jei,
                        opt_jei_proof=opt_jei_proof,
                        jei_amecs_proof=jei_amecs_proof,
                        lane_name=name,
                        vanilla_bundle=vanilla_bundle,
                        mod_jars=mod_paths,
                        is_preworld=is_pre,
                        four_way_count=four_way,
                        sound_proof_cache=sound_proof_cache,
                        shader_proof_cache=shader_proof_cache,
                    )
                    if has_jei and (OPT_JEI_ERR_RX.search(item["line"]) or OPT_JEI_TARGET_RX.search(item["line"])):
                        jei_lane_has_jei_warn = True
                    entries.append(item)
                    counts[item["origin"]] += 1

        err_n = sum(1 for x in entries if x["level"] == "ERROR")
        fat_n = sum(1 for x in entries if x["level"] == "FATAL")
        wrn_n = sum(1 for x in entries if x["level"] == "WARN")
        allowed_n = sum(1 for x in entries if x["disposition"] == "allowed_environmental_noise")
        preexisting_items = [x for x in entries if x["disposition"] == "verified_preexisting_vanilla"]
        preexisting_n = len(preexisting_items)
        blk_attr = sum(1 for x in entries if x["disposition"] == "blocking_attributed_functional")
        blk_unk = sum(1 for x in entries if x["disposition"] == "blocking_unknown")
        strict_ok = (rec["exitCode"] == 0 and err_n == 0 and fat_n == 0 and blk_attr == 0 and blk_unk == 0)

        total_errors += err_n
        total_fatals += fat_n
        total_warns += wrn_n
        total_allowed_noise += allowed_n
        total_verified_preexisting += preexisting_n
        total_blocking_attributed += blk_attr
        total_blocking_unknown += blk_unk

        audit_lanes.append({
            "lane": name,
            "kind": "client",
            "receipt": str(rpath),
            "receiptSha256": sha256_file(rpath),
            "consoleLog": raw_info["consolePath"],
            "gameLogResolved": raw_info["gamePath"],
            "gameLogResolution": raw_info["gameResolution"],
            "gametestLog": raw_info["gametestPath"],
            "vanillaControlVerification": vanilla_verify,
            "externalControlReceipt": ext_ctrl_path_str,
            "externalControlReceiptSha256": ext_ctrl_sha,
            "externalControlVerification": ext_ctrl_verify,
            "optionalJeiMixinProof": opt_jei_proof,
            "jeiAmecsMixinProof": jei_amecs_proof,
            "exitCode": rec["exitCode"],
            "strictPassed": strict_ok,
            "errorCount": err_n,
            "fatalCount": fat_n,
            "warnCount": wrn_n,
            "allowedNoiseCount": allowed_n,
            "verifiedPreexistingCount": preexisting_n,
            "preexistingVerified": preexisting_items,
            "blockingAttributedCount": blk_attr,
            "blockingUnknownCount": blk_unk,
            "originSummary": dict(counts),
            "blockingSamples": [x for x in entries if x["strictBlocking"]][:25],
            "entries": entries,
        })

    srv_ctrl_path = args.server_control_receipt.resolve(strict=True) if args.server_control_receipt else None
    srv_ctrl = json.loads(srv_ctrl_path.read_text(encoding="utf-8")) if srv_ctrl_path else None
    srv_warns = warn_sets_by_source(srv_ctrl) if srv_ctrl else {"console": set(), "game": set()}
    srv_errors = error_sets_by_source(srv_ctrl) if srv_ctrl else {"console": set(), "game": set()}

    for spec in args.server_receipt:
        name, raw_path = spec.split("=", 1)
        rpath = Path(raw_path).resolve(strict=True)
        rec = json.loads(rpath.read_text(encoding="utf-8"))
        if name in srv_lane_controls:
            cur_ctrl_path, cur_ctrl = srv_lane_controls[name]
        else:
            cur_ctrl_path, cur_ctrl = srv_ctrl_path, srv_ctrl
        if cur_ctrl is None or cur_ctrl_path is None:
            raise SystemExit(f"[audit] --server-control-receipt or --server-lane-control is required when auditing server receipt '{name}'")
        cur_srv_warns = warn_sets_by_source(cur_ctrl)
        cur_srv_errors = error_sets_by_source(cur_ctrl)
        raw_info = verify_and_read_raw_logs(rec, rpath, kind="server", label=name)
        srv_verify = verify_server_control_env(
            rec, cur_ctrl, name, args.target_mod_id,
            target_path=rpath, control_path=cur_ctrl_path,
        )

        entries = []
        counts: Counter[str] = Counter()
        for src in ("console", "game", "gametest"):
            for lvl, bucket in (("FATAL", "fatals"), ("ERROR", "errors"), ("WARN", "warns")):
                for ln in raw_info[src][bucket]:
                    item = classify_diagnostic_line(
                        kind="server", source=src, level=lvl, raw_line=ln,
                        launch_flags=[],
                        vanilla_warns={"console": set(), "game": set()},
                        vanilla_errors={"console": set(), "game": set()},
                        ext_warns={"console": set(), "game": set()},
                        ext_errors={"console": set(), "game": set()},
                        srv_warns=cur_srv_warns,
                        srv_errors=cur_srv_errors,
                        proved_empty_sounds=set(),
                        empty_sound_counts_match={},
                        has_jei=False,
                        opt_jei_proof=None,
                        jei_amecs_proof=None,
                        lane_name=name,
                    )
                    entries.append(item)
                    counts[item["origin"]] += 1

        err_n = sum(1 for x in entries if x["level"] == "ERROR")
        fat_n = sum(1 for x in entries if x["level"] == "FATAL")
        wrn_n = sum(1 for x in entries if x["level"] == "WARN")
        allowed_n = sum(1 for x in entries if x["disposition"] == "allowed_environmental_noise")
        blk_attr = sum(1 for x in entries if x["disposition"] == "blocking_attributed_functional")
        blk_unk = sum(1 for x in entries if x["disposition"] == "blocking_unknown")
        strict_ok = (rec["exitCode"] == 0 and err_n == 0 and fat_n == 0 and blk_attr == 0 and blk_unk == 0)

        total_errors += err_n
        total_fatals += fat_n
        total_warns += wrn_n
        total_allowed_noise += allowed_n
        total_blocking_attributed += blk_attr
        total_blocking_unknown += blk_unk

        audit_lanes.append({
            "lane": name,
            "kind": "server",
            "receipt": str(rpath),
            "receiptSha256": sha256_file(rpath),
            "consoleLog": raw_info["consolePath"],
            "gameLogResolved": raw_info["gamePath"],
            "gameLogResolution": raw_info["gameResolution"],
            "gametestLog": raw_info["gametestPath"],
            "serverControlReceipt": str(cur_ctrl_path),
            "serverControlReceiptSha256": sha256_file(cur_ctrl_path),
            "serverControlVerification": srv_verify,
            "exitCode": rec["exitCode"],
            "strictPassed": strict_ok,
            "errorCount": err_n,
            "fatalCount": fat_n,
            "warnCount": wrn_n,
            "allowedNoiseCount": allowed_n,
            "verifiedPreexistingCount": 0,
            "preexistingVerified": [],
            "blockingAttributedCount": blk_attr,
            "blockingUnknownCount": blk_unk,
            "originSummary": dict(counts),
            "blockingSamples": [x for x in entries if x["strictBlocking"]][:25],
            "entries": entries,
        })

    passed = (
        all(l["strictPassed"] for l in audit_lanes)
        and total_fatals == 0
        and total_errors == 0
        and total_blocking_attributed == 0
        and total_blocking_unknown == 0
        and not jei_lane_has_jei_warn
    )

    out = {
        "schema": "modporter.fabric-diagnostic-audit.v3",
        "policy": POLICY_NAME,
        "hop": args.hop,
        "targetModId": args.target_mod_id,
        "passed": passed,
        "controlReceipt": str(vanilla_ctrl_path) if vanilla_ctrl_path else None,
        "controlReceiptSha256": sha256_file(vanilla_ctrl_path) if vanilla_ctrl_path else None,
        "serverControlReceipt": str(srv_ctrl_path) if srv_ctrl_path else None,
        "serverControlReceiptSha256": sha256_file(srv_ctrl_path) if srv_ctrl_path else None,
        "jeiWarnSeenInJeiLane": jei_lane_has_jei_warn,
        "totalFatals": total_fatals,
        "totalErrors": total_errors,
        "totalWarns": total_warns,
        "totalAllowedNoise": total_allowed_noise,
        "totalVerifiedPreexisting": total_verified_preexisting,
        "totalBlockingAttributed": total_blocking_attributed,
        "totalBlockingUnknown": total_blocking_unknown,
        "strictPassedLanes": [l["lane"] for l in audit_lanes if l["strictPassed"]],
        "strictBlockedLanes": [l["lane"] for l in audit_lanes if not l["strictPassed"]],
        "lanes": audit_lanes,
    }
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(out, indent=2) + "\n", encoding="utf-8")
    print(
        f"[audit-v3:{args.hop}] passed={passed} policy={POLICY_NAME} totals(fat={total_fatals},err={total_errors},wrn={total_warns}) "
        f"noise={total_allowed_noise} preexisting={total_verified_preexisting} blocking(attr={total_blocking_attributed},unk={total_blocking_unknown}) -> {args.out}"
    )
    for lane in audit_lanes:
        print(
            f"  {lane['lane']}: strict={lane['strictPassed']} err={lane['errorCount']} fat={lane['fatalCount']} "
            f"wrn={lane['warnCount']} noise={lane['allowedNoiseCount']} pre={lane['verifiedPreexistingCount']} "
            f"blk(attr={lane['blockingAttributedCount']},unk={lane['blockingUnknownCount']}) "
            f"game={lane['gameLogResolution']} origins={lane['originSummary']}"
        )
    if passed or args.no_fail_exit:
        return 0
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
