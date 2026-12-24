"""Replayable, zero-mutation, plan-bound strict runtime evidence verifier for Fabric H1 & H2.

Policy (v3, paired with modporter.fabric-diagnostic-audit.v3 and modporter.fabric-acceptance-plan.v2):
- Requires an independent trusted acceptance plan (`--plan`) fixing non-empty cases, input kinds,
  source provenance/inventories, allowed producer JARs, built mod identities, and every required
  lane in exact order (along with exact ordered mod/dependency hashes, environment, scenario,
  required actions, and dimension receipt requirement).
- Rejects empty `cases=[]`, empty `lanes=[]`, duplicate/missing/extra/reordered cases or lanes,
  zero/malformed SHA-256 digests, substituted non-mod `builtJar`s (verifies `fabric.mod.json` `id`
  and filename), producer JARs missing the active route, mismatched source/ported/report digests,
  mismatched staged mod payloads, and partial/subset `strict-clean-audit` files substituted for a
  multi-lane case.
- Resolves overwritten `logs/latest.log` ONLY via an immutable sibling `<stem>.game.log` copy whose
  SHA-256 matches `gameLogSha256` verbatim (never mutates archived receipts).
- Reject new, worsened and unverified diagnostics. Record pre-existing vanilla warnings only
  after matching the pinned assets, full events and independent control logs.
- Explicit `--allow-partial` (`--case <id>`) still checks every required lane of the chosen case,
  always sets `scope="partial-case"` and `fullRouteAccepted=False`.
- Explicit `--inspect-blocked` writes a verified binding & per-lane accounting report even when
  Strict is blocked, STILL exits `1` whenever any lane fails Strict, and sets `passed=False`,
  `fullRouteAccepted=False`.
"""
from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import zipfile

_SCRIPTS = Path(__file__).resolve().parent
if str(_SCRIPTS) not in sys.path:
    sys.path.insert(0, str(_SCRIPTS))
from strict_artifacts import fingerprint, runtime_payload, sha256  # noqa: E402
import verify_dimension_gate as vdg  # noqa: E402

POLICY_NAME = "verified-upstream-and-vanilla.v2"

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
DIM_PASS_RX = re.compile(r"\[ModPorterDimensions\] PASS (\{.+\})\s*$")
DONE_RX = re.compile(r"Done \([^)]+\)! For help, type \"help\"")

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
HARD_FUNCTIONAL_RX = re.compile(
    r"(ClassNotFoundException|NoClassDefFoundError|@Mixin target .+ was not found|"
    r"Missing model|Missing textures? in model|Unable to load model|"
    r"Shader .+ could not find|OpenGL (?:error|warning)|GL_INVALID)"
)


def strip_line(raw: str) -> str:
    return LINE_NUM_PREFIX.sub("", raw).strip()


def normalize_for_control(raw: str) -> str:
    return TS_PREFIX.sub("", strip_line(raw)).strip()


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
    if game_path and game_path.is_file() and sha256(game_path) == expected_sha:
        return game_path, "direct"

    if game_path and game_path.name == "latest.log" and receipt_path.name.endswith(".console.receipt.json"):
        stem = receipt_path.name[: -len(".console.receipt.json")]
        sibling = receipt_path.with_name(f"{stem}.game.log")
        if sibling.is_file() and sha256(sibling) == expected_sha:
            return sibling, "archived-sibling-copy"
        if sibling.is_file():
            raise ValueError(
                f"Archived sibling game log SHA-256 mismatch for {receipt_path.name}: "
                f"expected {expected_sha}, got {sha256(sibling)}"
            )
        raise ValueError(
            f"Live gameLog overwritten ({raw_game}) and required archived sibling {sibling.name} is missing"
        )
    raise ValueError(f"Game log missing or SHA-256 mismatch for {receipt_path}: {raw_game}")


def resolve_mod_payloads(receipt: dict, *, staged_mod_paths: list[Path] | None = None) -> list[dict]:
    mods = receipt.get("mods")
    if not isinstance(mods, list) or not mods:
        raise ValueError("Receipt contains empty or invalid mods list")
    if staged_mod_paths is not None:
        if len(staged_mod_paths) != len(mods):
            raise ValueError(
                f"Ordered staged mod count mismatch: expected {len(staged_mod_paths)}, receipt has {len(mods)}"
            )
        resolved = []
        for idx, (entry, path) in enumerate(zip(mods, staged_mod_paths)):
            p = Path(path)
            if not p.is_file():
                raise ValueError(f"Missing staged mod file at index {idx}: {p}")
            if p.name != entry["name"]:
                raise ValueError(
                    f"Mod order/name mismatch at index {idx}: expected {entry['name']}, receipt has {p.name}"
                )
            raw = sha256(p)
            if raw != entry["sha256"]:
                raise ValueError(
                    f"Mod raw SHA-256 mismatch for {p.name}: expected {raw}, receipt has {entry['sha256']}"
                )
            resolved.append({"name": p.name, "sha256": raw, "payload": runtime_payload(p)})
        return resolved

    if receipt.get("runDir"):
        mods_dir = Path(receipt["runDir"]) / "mods"
    elif "gameDir" in receipt:
        mods_dir = Path(receipt["gameDir"]) / "mods"
    else:
        mods_dir = Path(receipt["consoleLog"]).parent / "mods"
    resolved = []
    for entry in mods:
        name = entry["name"]
        expected = entry["sha256"]
        p = mods_dir / name
        if p.is_file():
            raw = sha256(p)
            if raw != expected:
                raise ValueError(f"Staged mod SHA-256 mismatch for {p}: {raw} != {expected}")
            payload = runtime_payload(p)
        else:
            raise ValueError(f"Missing staged mod JAR for payload verification: {p}")
        resolved.append({"name": name, "sha256": expected, "payload": payload})
    return resolved


def _load_empty_sounds(assets_dir: Path | None, asset_index: str | None, mod_jars: list[Path]) -> set[str]:
    if not assets_dir or not asset_index:
        return set()
    idx_path = assets_dir / "indexes" / f"{asset_index}.json"
    if not idx_path.is_file():
        return set()
    idx_data = json.loads(idx_path.read_text(encoding="utf-8"))
    info = idx_data.get("objects", {}).get("minecraft/sounds.json")
    if not info:
        return set()
    h = info["hash"]
    obj_path = assets_dir / "objects" / h[:2] / h
    if not obj_path.is_file():
        return set()
    sounds = json.loads(obj_path.read_text(encoding="utf-8"))
    empty = {f"minecraft:{k}" for k, v in sounds.items() if isinstance(v, dict) and v.get("sounds") == []}
    overrides: set[str] = set()
    for jar in mod_jars:
        if not jar.is_file():
            continue
        with zipfile.ZipFile(jar) as zf:
            for zinfo in zf.infolist():
                if zinfo.filename == "assets/minecraft/sounds.json" or zinfo.filename.endswith("/assets/minecraft/sounds.json"):
                    data = json.loads(zf.read(zinfo.filename).decode("utf-8"))
                    overrides.update(f"minecraft:{k}" for k in data.keys())
    return empty - overrides


def _empty_sound_count_match(c_warns: list[str], g_warns: list[str]) -> dict[str, bool]:
    cc: Counter[str] = Counter()
    gc: Counter[str] = Counter()
    for ln in c_warns:
        m = EMPTY_SOUND_LINE_RX.match(strip_line(ln))
        if m:
            cc[m.group(1)] += 1
    for ln in g_warns:
        m = EMPTY_SOUND_LINE_RX.match(strip_line(ln))
        if m:
            gc[m.group(1)] += 1
    return {k: (cc[k] > 0 and cc[k] == gc[k]) for k in set(cc) | set(gc)}


def _pre_world_boundary_line(text: str) -> int | None:
    for idx, ln in enumerate(text.splitlines(), 1):
        if "[ModPorterDimensions] BEGIN " in ln or "[ModPorterContent] BEGIN " in ln:
            return idx
    return None


def _line_number_of(diag_entry: str) -> int:
    m = re.match(r"^L(\d+):\s*", diag_entry)
    return int(m.group(1)) if m else 0


def _sha1_file(path: Path) -> str:
    h = hashlib.sha1()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _strip_glsl_comments_and_uniform_decl(src: str, sampler: str) -> str:
    no_block = re.sub(r"/\*.*?\*/", "", src, flags=re.S)
    no_line = re.sub(r"//[^\n]*", "", no_block)
    return re.sub(rf"\buniform\s+\S+\s+{re.escape(sampler)}\s*;", "", no_line)


def _load_target_vanilla_1211_bundle(
    *,
    receipt: dict,
    control_receipt: dict,
    assets_dir: Path | None,
    client_jar: Path | None,
    expected_vanilla: dict | None,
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
    idx_sha256 = sha256(idx_path)
    if idx_sha256 != receipt.get("assetIndexSha256"):
        return None
    idx_data = json.loads(idx_path.read_text(encoding="utf-8"))
    snd_info = idx_data.get("objects", {}).get("minecraft/sounds.json")
    if not isinstance(snd_info, dict) or not snd_info.get("hash"):
        return None
    snd_sha1 = str(snd_info["hash"])
    snd_obj = assets_dir / "objects" / snd_sha1[:2] / snd_sha1
    if not snd_obj.is_file() or _sha1_file(snd_obj) != snd_sha1:
        return None
    snd_sha256 = sha256(snd_obj)
    client_jar_sha256 = sha256(client_jar)
    if expected_vanilla is not None:
        if expected_vanilla.get("mc") != "1.21.1" or str(expected_vanilla.get("assetIndex")) != "17":
            return None
        if expected_vanilla.get("assetIndexSha256") != idx_sha256:
            return None
        if expected_vanilla.get("soundsObjectSha1") != snd_sha1:
            return None
        if expected_vanilla.get("soundsSha256") != snd_sha256:
            return None
        if expected_vanilla.get("clientJarSha256") != client_jar_sha256:
            return None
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
        "clientJarSha256": client_jar_sha256,
    }


def _prove_vanilla_1211_missing_sound(event_id: str, bundle: dict, mod_jars: list[Path]) -> dict | None:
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


def _prove_vanilla_1211_unused_shader_sampler(shader: str, sampler: str, bundle: dict, mod_jars: list[Path]) -> dict | None:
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
    v_body = _strip_glsl_comments_and_uniform_decl(v_bytes.decode("utf-8", errors="replace"), sampler)
    f_body = _strip_glsl_comments_and_uniform_decl(f_bytes.decode("utf-8", errors="replace"), sampler)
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


def evaluate_strict_diagnostics(
    *,
    kind: str,
    receipt: dict,
    c_diag: dict[str, list[str]],
    g_diag: dict[str, list[str]],
    gt_diag: dict[str, list[str]] | None = None,
    control_receipt: dict | None = None,
    assets_dir: Path | None = None,
    client_jar: Path | None = None,
    mod_jars: list[Path] | None = None,
    console_text: str = "",
    game_text: str = "",
    expected_vanilla: dict | None = None,
) -> dict:
    """Classify every diagnostic line under verified-upstream-and-vanilla.v2.

    Unknown, new, aggravated, error/fatal, shorthand-level, or unproven diagnostics ALWAYS block.
    Pre-existing MC 1.21.1 vanilla warnings are recorded separately in `preexistingVerified` ONLY
    with pinned target-version asset/JAR proof, zero mod overrides, pre-world boundary, exact
    official logger/thread/level/message match, and exact 4-way count equality.
    """
    if control_receipt is None:
        raise ValueError("Independent control_receipt is mandatory for strict diagnostic evaluation")
    ctrl_warns = {
        "console": {normalize_for_control(ln) for ln in control_receipt.get("consoleWarns", [])},
        "game": {normalize_for_control(ln) for ln in control_receipt.get("gameWarns", [])},
    }
    ctrl_warn_counts = {
        "console": Counter(normalize_for_control(ln) for ln in control_receipt.get("consoleWarns", [])),
        "game": Counter(normalize_for_control(ln) for ln in control_receipt.get("gameWarns", [])),
    }
    boundaries = {
        "console": _pre_world_boundary_line(console_text) if console_text else None,
        "game": _pre_world_boundary_line(game_text) if game_text else None,
    }
    preworld_counts = {
        "console": Counter(
            normalize_for_control(ln)
            for ln in c_diag["warns"]
            if boundaries["console"] is None or _line_number_of(ln) < boundaries["console"]
        ),
        "game": Counter(
            normalize_for_control(ln)
            for ln in g_diag["warns"]
            if boundaries["game"] is None or _line_number_of(ln) < boundaries["game"]
        ),
    }
    vanilla_bundle = (
        _load_target_vanilla_1211_bundle(
            receipt=receipt,
            control_receipt=control_receipt,
            assets_dir=assets_dir,
            client_jar=client_jar,
            expected_vanilla=expected_vanilla,
        )
        if kind == "client"
        else None
    )
    sound_proof_cache: dict[str, dict | None] = {}
    shader_proof_cache: dict[tuple[str, str], dict | None] = {}

    launch_flags = list(receipt.get("launchFlags", []))
    proved_empty = _load_empty_sounds(assets_dir, receipt.get("assetIndex"), mod_jars or [])
    snd_match = _empty_sound_count_match(c_diag["warns"], g_diag["warns"])

    entries = []
    sources = [("console", c_diag), ("game", g_diag)]
    if gt_diag is not None:
        sources.append(("gametest", gt_diag))

    for src, diag in sources:
        for ln in diag["fatals"]:
            entries.append({"source": src, "level": "FATAL", "line": strip_line(ln), "origin": "UNKNOWN_FATAL", "disposition": "blocking_unknown", "strictBlocking": True})
        for ln in diag["errors"]:
            entries.append({"source": src, "level": "ERROR", "line": strip_line(ln), "origin": "UNKNOWN_ERROR", "disposition": "blocking_unknown", "strictBlocking": True})
        for ln in diag["warns"]:
            clean = strip_line(ln)
            norm = normalize_for_control(ln)
            line_no = _line_number_of(ln)
            if VANILLA_OVERLOAD_RX.match(clean):
                entries.append({"source": src, "level": "WARN", "line": clean, "origin": "env-vanilla-server-overload", "disposition": "allowed_environmental_noise", "strictBlocking": False})
                continue
            if kind == "server":
                m_off = OFFLINE_SERVER_THREAD_RX.match(clean)
                if m_off and m_off.group(1) in OFFLINE_BANNER_LINES and norm in ctrl_warns.get(src, set()):
                    entries.append({"source": src, "level": "WARN", "line": clean, "origin": "env-vanilla-server-offline-mode", "disposition": "allowed_environmental_noise", "strictBlocking": False})
                    continue
                entries.append({"source": src, "level": "WARN", "line": clean, "origin": "blocking-server-warn", "disposition": "blocking_unknown", "strictBlocking": True})
                continue
            # Client WARN rules
            m_chat = OFFLINE_CHAT_KEY_RX.match(clean)
            if m_chat and ("--offlineDeveloperMode" in launch_flags or "--disableChat" in launch_flags) and norm in ctrl_warns.get(src, set()):
                entries.append({"source": src, "level": "WARN", "line": clean, "origin": "env-vanilla-client-offline-chat-key", "disposition": "allowed_environmental_noise", "strictBlocking": False})
                continue
            m_snd = EMPTY_SOUND_LINE_RX.match(clean)
            if m_snd and m_snd.group(1) in proved_empty and snd_match.get(m_snd.group(1), False):
                entries.append({"source": src, "level": "WARN", "line": clean, "origin": f"env-vanilla-empty-sound:{m_snd.group(1)}", "disposition": "allowed_environmental_noise", "strictBlocking": False})
                continue
            # verified-upstream-and-vanilla.v2 pre-world MC 1.21.1 vanilla proofs (4-way exact count equality)
            if src in ("console", "game") and vanilla_bundle is not None:
                is_preworld = boundaries[src] is None or line_no < boundaries[src]
                four_way_equal = (
                    preworld_counts["console"][norm] > 0
                    and preworld_counts["console"][norm]
                    == preworld_counts["game"][norm]
                    == ctrl_warn_counts["console"][norm]
                    == ctrl_warn_counts["game"][norm]
                )
                if is_preworld and four_way_equal:
                    m_ms = VANILLA_1211_MISSING_SOUND_RX.match(clean)
                    if m_ms:
                        ev_id = m_ms.group(1)
                        if ev_id not in sound_proof_cache:
                            sound_proof_cache[ev_id] = _prove_vanilla_1211_missing_sound(ev_id, vanilla_bundle, mod_jars or [])
                        proof = sound_proof_cache[ev_id]
                        if proof is not None:
                            entries.append({
                                "source": src, "level": "WARN", "line": clean,
                                "origin": f"verified-vanilla-1.21.1:missing-sound-event:{ev_id}",
                                "disposition": "verified_preexisting_vanilla",
                                "strictBlocking": False,
                                "evidence": {**proof, "countPerLog": preworld_counts["console"][norm]},
                            })
                            continue
                    m_sh = VANILLA_1211_SHADER_SAMPLER_RX.match(clean)
                    if m_sh:
                        sh_name, samp_name = m_sh.group(1), m_sh.group(2)
                        key = (sh_name, samp_name)
                        if key not in shader_proof_cache:
                            shader_proof_cache[key] = _prove_vanilla_1211_unused_shader_sampler(sh_name, samp_name, vanilla_bundle, mod_jars or [])
                        proof = shader_proof_cache[key]
                        if proof is not None:
                            entries.append({
                                "source": src, "level": "WARN", "line": clean,
                                "origin": f"verified-vanilla-1.21.1:unused-shader-sampler:{sh_name}:{samp_name}",
                                "disposition": "verified_preexisting_vanilla",
                                "strictBlocking": False,
                                "evidence": {**proof, "countPerLog": preworld_counts["console"][norm]},
                            })
                            continue
            origin = "blocking-functional-control-match" if norm in ctrl_warns.get(src, set()) else (
                "UNKNOWN_FUNCTIONAL_WARN" if HARD_FUNCTIONAL_RX.search(norm) else "UNKNOWN_WARN"
            )
            entries.append({"source": src, "level": "WARN", "line": clean, "origin": origin, "disposition": "blocking_unknown", "strictBlocking": True})

    blocking = [e for e in entries if e["strictBlocking"]]
    preexisting = [e for e in entries if e.get("disposition") == "verified_preexisting_vanilla"]
    allowed = [e for e in entries if not e["strictBlocking"] and e.get("disposition") != "verified_preexisting_vanilla"]
    return {
        "policy": POLICY_NAME,
        "strictPassed": len(blocking) == 0,
        "allowedNoiseCount": len(allowed),
        "verifiedPreexistingCount": len(preexisting),
        "preexistingVerified": preexisting,
        "blockingCount": len(blocking),
        "blockingSamples": blocking[:20],
        "entries": entries,
    }


def lane_environment(receipt: dict, *, kind: str) -> dict:
    if kind == "server":
        env = {
            "serverJar": receipt["serverJar"],
            "serverJarSha256": receipt["serverJarSha256"],
            "levelType": receipt["levelType"],
        }
        if receipt.get("jvmFlags"):
            env["jvmFlags"] = list(receipt["jvmFlags"])
        return env
    env = {
        "mc": receipt["mc"],
        "loader": receipt["loader"],
        "dataVersion": receipt["dataVersion"],
        "assetIndex": receipt["assetIndex"],
        "assetIndexSha256": receipt["assetIndexSha256"],
        "launchFlags": list(receipt.get("launchFlags", [])),
    }
    if receipt.get("jvmFlags"):
        env["jvmFlags"] = list(receipt["jvmFlags"])
    if receipt.get("stagedConfigs"):
        env["stagedConfigs"] = [
            {"path": c["path"], "sourceSha256": c["sourceSha256"], "sha256": c["sha256"]}
            for c in receipt["stagedConfigs"]
        ]
    return env


def lane_scenario(receipt: dict, *, kind: str, required_actions: list[str] | None = None) -> dict:
    base = {
        "kind": kind,
        "requiredActions": list(required_actions or []),
    }
    if kind == "server":
        base["restart"] = bool(receipt.get("restart", False))
    elif kind == "client":
        base.update({
            "mode": receipt["mode"],
            "reload": bool(receipt["reload"]),
            "world": receipt["world"],
        })
    return base


def compute_lane_runtime_key(
    *,
    route: str,
    case_id: str,
    lane: str,
    kind: str,
    ordered_mods: list[dict],
    environment: dict,
    scenario: dict,
) -> str:
    if not route or not case_id or not lane or kind not in {"client", "server"}:
        raise ValueError("route, case_id, lane, and valid kind are required")
    if not ordered_mods:
        raise ValueError("ordered_mods cannot be empty")
    return fingerprint({
        "format": "modporter.fabric-runtime-key.v2",
        "route": route,
        "case": case_id,
        "lane": lane,
        "kind": kind,
        "orderedMods": [(m["name"], m["payload"]) for m in ordered_mods],
        "environment": environment,
        "scenario": scenario,
    })


def verify_lane_actions(
    console_text: str,
    game_text: str,
    *,
    kind: str,
    receipt: dict,
    target_mod_id: str = "appleskin",
    extra_actions: list[str] | None = None,
    dimension_receipt_path: Path | None = None,
    console_path: Path | None = None,
    game_path: Path | None = None,
    dimension_inputs: list[Path] | None = None,
) -> list[str]:
    verified: list[str] = []
    for fail_tok in ("[ModPorterProbe] FAIL", "[ModPorterDimensions] FAIL", "[ModPorterContent] FAIL"):
        if fail_tok in console_text or fail_tok in game_text:
            raise ValueError(f"Runtime log contains failure marker: {fail_tok}")

    if kind == "server":
        if not receipt.get("reachedDone"):
            raise ValueError("Server receipt reachedDone is not True")
        if f"- {target_mod_id} " not in console_text and f"- {target_mod_id} " not in game_text:
            raise ValueError(f"Server log does not show target mod '{target_mod_id}' loaded")
        verified.append(f"mod-loaded:{target_mod_id}")
        if not DONE_RX.search(console_text) or not DONE_RX.search(game_text):
            raise ValueError("Server logs missing 'Done (...)! For help, type \"help\"' marker")
        verified.append("server-done")
        if "Stopping server" not in console_text and "All chunks are saved" not in console_text:
            raise ValueError("Server console log missing clean shutdown/save marker")
        verified.append("server-stopped")
        for tok in extra_actions or []:
            if tok not in game_text or tok not in console_text:
                raise ValueError(f"Server logs missing required action marker: {tok!r}")
            verified.append(tok)
        return verified

    mode = receipt.get("mode")
    reload_flag = bool(receipt.get("reload"))
    world = receipt.get("world")
    r_str = "true" if reload_flag else "false"
    tokens = [
        f"[ModPorterProbe] init mode={mode} reload={r_str} world={world}",
        f"[ModPorterProbe] PASS mode={mode} reload={r_str}",
        "All chunks are saved" if "All chunks are saved" in game_text else f"Saving chunks for level 'ServerLevel[{world}]'",
    ]
    if reload_flag:
        tokens.append(f"[ModPorterProbe] reloading existing world {world}")
    else:
        tokens.append(f"[ModPorterProbe] creating isolated flat world {world}")

    if target_mod_id == "appleskin":
        tokens.extend([
            f"[ModPorterProbe] S2C_SYNC_OK reload={r_str}",
            "[ModPorterProbe] HUD_RENDER_OK",
            "[ModPorterProbe] TOOLTIP_OK",
            "[ModPorterProbe] DEBUG_HUD",
        ])
        if not reload_flag:
            tokens.extend([
                "[ModPorterProbe] SERVER_SET",
                "[ModPorterProbe] ATLAS_SPRITE_OK",
            ])
        if mode == "core":
            tokens.append("[ModPorterProbe] MODMENU_CLOTH_OK")
            if not reload_flag:
                tokens.extend([
                    "[ModPorterDimensions] BEGIN",
                    "[ModPorterDimensions] PASS ",
                    "[ModPorterContent] BEGIN",
                    "[ModPorterContent] RESTORED",
                    "[ModPorterContent] PASS",
                ])
        elif mode == "jei":
            tokens.append("[ModPorterProbe] JEI_MIXIN_APPLIED_OK")
        elif mode == "rei":
            tokens.extend([
                "[REI] Registered plugin provider",
                "[ModPorterProbe] REI_ENTRYPOINT_OK",
            ])
    elif target_mod_id == "threadtweak":
        tokens.append("[ModPorterProbe] THREADTWEAK_CORE_OK")
        if mode == "core":
            tokens.append("[ModPorterProbe] THREADTWEAK_MODMENU_OK")
            if not reload_flag:
                tokens.extend([
                    "[ModPorterDimensions] BEGIN",
                    "[ModPorterDimensions] PASS ",
                    "[ModPorterContent] BEGIN",
                    "[ModPorterContent] RESTORED",
                    "[ModPorterContent] PASS",
                ])
    for tok in extra_actions or []:
        tokens.append(tok)

    for tok in tokens:
        if tok not in game_text:
            raise ValueError(f"Game log missing required action marker: {tok!r}")
        if tok not in console_text:
            raise ValueError(f"Console log missing required action marker: {tok!r}")
        verified.append(tok)

    if (mode == "core" and not reload_flag) or dimension_receipt_path is not None:
        if dimension_receipt_path is None or not dimension_receipt_path.is_file() or dimension_receipt_path.is_symlink():
            raise ValueError("Missing or invalid lane2a dimension receipt")
        if not target_mod_id or not target_mod_id.strip():
            raise ValueError("target_mod_id is required for dimension gate verification")
        if console_path is None or game_path is None or not console_path.is_file() or not game_path.is_file():
            raise ValueError("Both real console and game logs are required for dimension gate verification")
        if console_path.resolve() == game_path.resolve():
            raise ValueError("Dimension gate requires two distinct console and game logs")
        resolved_inputs = [Path(p).resolve(strict=True) for p in (dimension_inputs or [])]
        if not resolved_inputs:
            raise ValueError("Dimension gate requires at least one real input/JAR path")
        dim_data = json.loads(dimension_receipt_path.read_text(encoding="utf-8-sig"))
        if not isinstance(dim_data, dict):
            raise ValueError("Dimension receipt must be a JSON object")
        if dim_data.get("passed") is not True:
            raise ValueError("Dimension receipt passed != True")
        if dim_data.get("contract") != vdg.live_contract():
            raise ValueError("Dimension receipt contract mismatch against live scripts/verify_dimension_gate.py contract")
        wc = dim_data.get("worldContent")
        if not isinstance(wc, dict):
            raise ValueError("Dimension receipt missing worldContent object")
        if wc.get("namespace") != target_mod_id:
            raise ValueError(
                f"Dimension receipt worldContent.namespace mismatch: got {wc.get('namespace')!r}, expected {target_mod_id!r}"
            )
        if wc.get("restored") is not True:
            raise ValueError("Dimension receipt worldContent.restored != True")
        if not isinstance(wc.get("inventory"), dict):
            raise ValueError("Dimension receipt missing worldContent.inventory object")
        vdg_replay = vdg.verify([console_path, game_path], resolved_inputs, namespace=target_mod_id)
        if dim_data != vdg_replay:
            raise ValueError(
                "Dimension receipt disagrees with full scripts/verify_dimension_gate.py replay "
                "(expectedDimensions, contract, runtime, or worldContent mismatch)"
            )
        verified.append("dimension-receipt-match")

    return verified


def _receipt_run_dir(receipt: dict, *, kind: str) -> Path:
    if kind == "server":
        if receipt.get("runDir"):
            return Path(receipt["runDir"]).resolve()
        return Path(receipt["consoleLog"]).resolve().parent
    return Path(receipt["gameDir"]).resolve()


def _mod_jar_id(jar_path: Path) -> str | None:
    if not jar_path.is_file():
        return None
    try:
        with zipfile.ZipFile(jar_path) as zf:
            if "fabric.mod.json" not in zf.namelist():
                return None
            fmj = json.loads(zf.read("fabric.mod.json").decode("utf-8"))
            val = fmj.get("id") if isinstance(fmj, dict) else None
            return str(val) if val is not None else None
    except Exception:
        return None


def verify_control_receipt(
    *,
    control_path_raw: str | None,
    lane: str,
    kind: str,
    target_mod_id: str,
    target_receipt_path: Path,
    target_receipt: dict,
    target_console_path: Path,
    target_game_path: Path,
    require_same_non_target_mods: bool = False,
) -> tuple[dict, dict]:
    if not control_path_raw:
        raise ValueError(f"Lane {lane} missing mandatory independent controlReceipt")
    ctrl_path = Path(control_path_raw).resolve(strict=True)
    if ctrl_path == target_receipt_path.resolve():
        raise ValueError(f"Lane {lane} controlReceipt cannot be the tested receipt itself: {ctrl_path}")
    ctrl_rec = json.loads(ctrl_path.read_text(encoding="utf-8"))
    if ctrl_rec.get("exitCode") != 0:
        raise ValueError(f"Lane {lane} controlReceipt exitCode != 0: {ctrl_rec.get('exitCode')}")

    ctrl_dir = _receipt_run_dir(ctrl_rec, kind=kind)
    tgt_dir = _receipt_run_dir(target_receipt, kind=kind)
    if ctrl_dir == tgt_dir:
        raise ValueError(f"Lane {lane} controlReceipt cannot share runDir/gameDir with tested lane: {ctrl_dir}")

    ctrl_console_p = Path(ctrl_rec["consoleLog"]).resolve()
    if not ctrl_console_p.is_file():
        raise ValueError(f"Lane {lane} control missing consoleLog: {ctrl_console_p}")
    if ctrl_console_p == target_console_path.resolve():
        raise ValueError(f"Lane {lane} controlReceipt cannot share consoleLog with tested lane: {ctrl_console_p}")
    if sha256(ctrl_console_p) != ctrl_rec.get("consoleLogSha256"):
        raise ValueError(f"Lane {lane} control consoleLog SHA-256 mismatch: {ctrl_console_p}")

    ctrl_game_p, ctrl_game_res = resolve_game_log(ctrl_rec, ctrl_path)
    if ctrl_console_p.samefile(ctrl_game_p):
        raise ValueError(f"Lane {lane} control requires distinct console and game log files")
    if any(a.samefile(b) for a in (ctrl_console_p, ctrl_game_p) for b in (target_console_path, target_game_path)):
        raise ValueError(f"Lane {lane} controlReceipt cannot share logs with tested lane")
    if ctrl_game_p.resolve() == target_game_path.resolve():
        raise ValueError(f"Lane {lane} controlReceipt cannot share gameLog with tested lane: {ctrl_game_p}")

    ctrl_c_text = ctrl_console_p.read_text(encoding="utf-8", errors="replace")
    ctrl_g_text = ctrl_game_p.read_text(encoding="utf-8", errors="replace")
    cc_diag = collect_diagnostics(ctrl_c_text, server=(kind == "server"))
    cg_diag = collect_diagnostics(ctrl_g_text, server=(kind == "server"))
    if cc_diag["errors"] != ctrl_rec.get("consoleErrors") or cg_diag["errors"] != ctrl_rec.get("gameErrors"):
        raise ValueError(f"Lane {lane} control re-parsed ERROR lines disagree with receipt")
    if cc_diag["fatals"] != ctrl_rec.get("consoleFatals") or cg_diag["fatals"] != ctrl_rec.get("gameFatals"):
        raise ValueError(f"Lane {lane} control re-parsed FATAL lines disagree with receipt")
    if cc_diag["warns"] != ctrl_rec.get("consoleWarns") or cg_diag["warns"] != ctrl_rec.get("gameWarns"):
        raise ValueError(f"Lane {lane} control re-parsed WARN lines disagree with receipt")

    if kind == "server":
        if ctrl_rec.get("reachedDone") is not True:
            raise ValueError(f"Lane {lane} server control reachedDone != True")
        if not DONE_RX.search(ctrl_c_text) or not DONE_RX.search(ctrl_g_text):
            raise ValueError(f"Lane {lane} server control missing Done marker")
        if "Stopping server" not in ctrl_c_text and "All chunks are saved" not in ctrl_c_text:
            raise ValueError(f"Lane {lane} server control missing clean shutdown marker")
        if bool(ctrl_rec.get("restart", False)) != bool(target_receipt.get("restart", False)):
            raise ValueError(
                f"Lane {lane} server control restart mismatch: "
                f"control={bool(ctrl_rec.get('restart', False))} vs lane={bool(target_receipt.get('restart', False))}"
            )
    else:
        for fail_tok in ("[ModPorterProbe] FAIL", "[ModPorterDimensions] FAIL", "[ModPorterContent] FAIL"):
            if fail_tok in ctrl_c_text or fail_tok in ctrl_g_text:
                raise ValueError(f"Lane {lane} client control contains failure marker: {fail_tok}")
        for tok in ("[ModPorterProbe] VANILLA_CONTROL_OK", "[ModPorterProbe] PASS mode=control reload=false"):
            if tok not in ctrl_c_text or tok not in ctrl_g_text:
                raise ValueError(f"Lane {lane} client control missing required marker: {tok!r}")

    ctrl_mods = resolve_mod_payloads(ctrl_rec)
    ctrl_mods_dir = ctrl_dir / "mods"
    for m in ctrl_mods:
        mid = _mod_jar_id(ctrl_mods_dir / m["name"])
        if target_mod_id.lower() in m["name"].lower() or (mid and mid.lower() == target_mod_id.lower()):
            raise ValueError(
                f"Lane {lane} controlReceipt must NOT contain target mod '{target_mod_id}', found {m['name']} (id={mid})"
            )

    tgt_env = lane_environment(target_receipt, kind=kind)
    ctrl_env = lane_environment(ctrl_rec, kind=kind)
    env_keys = ("serverJar", "serverJarSha256", "levelType", "jvmFlags") if kind == "server" else (
        "mc", "loader", "dataVersion", "assetIndex", "assetIndexSha256", "launchFlags", "jvmFlags"
    )
    for k in env_keys:
        if tgt_env.get(k) != ctrl_env.get(k):
            raise ValueError(
                f"Lane {lane} control environment mismatch on '{k}': control={ctrl_env.get(k)!r} vs lane={tgt_env.get(k)!r}"
            )
    if require_same_non_target_mods and tgt_env.get("stagedConfigs") != ctrl_env.get("stagedConfigs"):
        raise ValueError(
            f"Lane {lane} control stagedConfigs mismatch: control={ctrl_env.get('stagedConfigs')!r} vs lane={tgt_env.get('stagedConfigs')!r}"
        )

    return ctrl_rec, {
        "receipt": str(ctrl_path),
        "receiptSha256": sha256(ctrl_path),
        "consoleLog": str(ctrl_console_p),
        "consoleLogSha256": ctrl_rec["consoleLogSha256"],
        "gameLogResolved": str(ctrl_game_p),
        "gameLogResolution": ctrl_game_res,
        "gameLogSha256": ctrl_rec["gameLogSha256"],
        "orderedMods": ctrl_mods,
        "environment": ctrl_env,
        "targetModAbsent": True,
    }


def verify_archived_lane(lane_spec: dict, *, strict: bool = True) -> dict:
    receipt_path = Path(lane_spec["receipt"]).resolve(strict=True)
    receipt = json.loads(receipt_path.read_text(encoding="utf-8"))
    kind = lane_spec["kind"]
    route = lane_spec["route"]
    case_id = lane_spec["caseId"]
    lane = lane_spec["lane"]
    target_mod_id = lane_spec.get("targetModId", "appleskin")
    extra_actions = list(lane_spec.get("extraActions", []))
    require_same_non_target = bool(lane_spec.get("requireSameNonTargetMods", False))

    if receipt.get("exitCode") != 0:
        raise ValueError(f"Lane {lane} exitCode != 0: {receipt.get('exitCode')}")

    console_path = Path(receipt["consoleLog"])
    if not console_path.is_file():
        raise ValueError(f"Missing console log: {console_path}")
    if sha256(console_path) != receipt.get("consoleLogSha256"):
        raise ValueError(f"Console log SHA-256 mismatch for {console_path}")

    game_path, resolution = resolve_game_log(receipt, receipt_path)
    # Fabric can send byte-identical events to the console and file appenders.
    # The recordings must still come from separate files.
    if console_path.samefile(game_path):
        raise ValueError(f"Lane {lane} requires distinct console and game log files")

    console_text = console_path.read_text(encoding="utf-8", errors="replace")
    game_text = game_path.read_text(encoding="utf-8", errors="replace")
    c_diag = collect_diagnostics(console_text, server=(kind == "server"))
    g_diag = collect_diagnostics(game_text, server=(kind == "server"))

    if c_diag["errors"] != receipt.get("consoleErrors") or g_diag["errors"] != receipt.get("gameErrors"):
        raise ValueError(f"Lane {lane} re-parsed ERROR lines disagree with receipt")
    if c_diag["fatals"] != receipt.get("consoleFatals") or g_diag["fatals"] != receipt.get("gameFatals"):
        raise ValueError(f"Lane {lane} re-parsed FATAL lines disagree with receipt")
    if c_diag["warns"] != receipt.get("consoleWarns") or g_diag["warns"] != receipt.get("gameWarns"):
        raise ValueError(f"Lane {lane} re-parsed WARN lines disagree with receipt")

    gt_diag = None
    if receipt.get("gametestLog"):
        gt_path = Path(receipt["gametestLog"])
        if not gt_path.is_file():
            raise ValueError(f"Missing gametestLog: {gt_path}")
        if receipt.get("gametestLogSha256") and sha256(gt_path) != receipt["gametestLogSha256"]:
            raise ValueError(f"gametestLog SHA-256 mismatch: {gt_path}")
        gt_diag = collect_diagnostics(gt_path.read_text(encoding="utf-8", errors="replace"), server=True)

    err_n = len(c_diag["errors"]) + len(g_diag["errors"]) + (len(gt_diag["errors"]) if gt_diag else 0)
    fat_n = len(c_diag["fatals"]) + len(g_diag["fatals"]) + (len(gt_diag["fatals"]) if gt_diag else 0)
    if err_n != 0 or fat_n != 0 or receipt.get("errorCount") != 0 or receipt.get("fatalCount") != 0:
        raise ValueError(f"Lane {lane} contains non-zero errors ({err_n}) or fatals ({fat_n})")

    restart_flag = False
    server_world_dir = None
    world_sha_before = ""
    world_sha_after = ""
    if kind == "server":
        restart_flag = bool(receipt.get("restart", False))
        server_world_dir = receipt.get("serverWorldDir")
        world_sha_before = str(receipt.get("worldLevelDatSha256Before") or "")
        world_sha_after = str(receipt.get("worldLevelDatSha256After") or "")
        if restart_flag:
            if receipt.get("worldExistedBeforeStart") is not True:
                raise ValueError(f"Lane {lane} server restart missing worldExistedBeforeStart=True")
            validate_sha256(world_sha_before, f"{lane}.worldLevelDatSha256Before")
            validate_sha256(world_sha_after, f"{lane}.worldLevelDatSha256After")
            if not server_world_dir:
                raise ValueError(f"Lane {lane} server restart missing serverWorldDir")
        elif world_sha_after:
            validate_sha256(world_sha_after, f"{lane}.worldLevelDatSha256After")

    staged_paths = [Path(p) for p in lane_spec["stagedModPaths"]] if "stagedModPaths" in lane_spec else None
    ordered_mods = resolve_mod_payloads(receipt, staged_mod_paths=staged_paths)
    if receipt.get("stagedConfigs"):
        gdir = Path(receipt["gameDir"])
        for cfg in receipt["stagedConfigs"]:
            cfg_dst = gdir / cfg["path"]
            if not cfg_dst.is_file():
                raise ValueError(f"Lane {lane} missing staged config file: {cfg_dst}")
            actual_cfg_sha = sha256(cfg_dst)
            if actual_cfg_sha != cfg["sha256"]:
                raise ValueError(
                    f"Lane {lane} staged config SHA-256 mismatch for {cfg['path']}: "
                    f"{actual_cfg_sha} != {cfg['sha256']}"
                )
            src_raw = cfg.get("sourcePath")
            if src_raw:
                src_p = Path(src_raw)
                if not src_p.is_file() or sha256(src_p) != cfg["sourceSha256"]:
                    raise ValueError(
                        f"Lane {lane} staged config source mismatch for {cfg['path']}: {src_raw}"
                    )

    ctrl_rec, ctrl_info = verify_control_receipt(
        control_path_raw=lane_spec.get("controlReceipt"),
        lane=lane,
        kind=kind,
        target_mod_id=target_mod_id,
        target_receipt_path=receipt_path,
        target_receipt=receipt,
        target_console_path=console_path,
        target_game_path=game_path,
        require_same_non_target_mods=require_same_non_target,
    )
    assets_dir = Path(lane_spec["assetsDir"]) if lane_spec.get("assetsDir") else None
    client_jar = Path(lane_spec["clientJar"]) if lane_spec.get("clientJar") else None
    expected_vanilla = lane_spec.get("targetVanillaEvidence")
    mods_dir = _receipt_run_dir(receipt, kind=kind) / "mods"
    mod_jar_paths = [mods_dir / m["name"] for m in ordered_mods if (mods_dir / m["name"]).is_file()]

    diag_eval = evaluate_strict_diagnostics(
        kind=kind,
        receipt=receipt,
        c_diag=c_diag,
        g_diag=g_diag,
        gt_diag=gt_diag,
        control_receipt=ctrl_rec,
        assets_dir=assets_dir,
        client_jar=client_jar,
        mod_jars=mod_jar_paths,
        console_text=console_text,
        game_text=game_text,
        expected_vanilla=expected_vanilla,
    )
    if strict and not diag_eval["strictPassed"]:
        sample = diag_eval["blockingSamples"][0]
        raise ValueError(
            f"Lane {lane} blocked by {diag_eval['blockingCount']} strict diagnostic(s): "
            f"[{sample['source']}/{sample['level']}] {sample['origin']}: {sample['line']}"
        )

    env = lane_environment(receipt, kind=kind)
    scenario = lane_scenario(receipt, kind=kind, required_actions=extra_actions)
    dim_path = Path(lane_spec["dimensionReceipt"]) if lane_spec.get("dimensionReceipt") else None
    dim_inputs: list[Path] | None = None
    if dim_path is not None or (kind == "client" and receipt.get("mode") == "core" and not bool(receipt.get("reload", False))):
        if lane_spec.get("dimensionInputs"):
            dim_inputs = [Path(p).resolve(strict=True) for p in lane_spec["dimensionInputs"]]
        else:
            dim_inputs = [p for p in mod_jar_paths if _mod_jar_id(p) == target_mod_id]
        if not dim_inputs:
            raise ValueError(f"Lane {lane} missing target mod input/JAR for dimension gate verification")
    actions = verify_lane_actions(
        console_text, game_text, kind=kind, receipt=receipt,
        target_mod_id=target_mod_id, extra_actions=extra_actions,
        dimension_receipt_path=dim_path,
        console_path=console_path,
        game_path=game_path,
        dimension_inputs=dim_inputs,
    )
    runtime_key = compute_lane_runtime_key(
        route=route, case_id=case_id, lane=lane, kind=kind,
        ordered_mods=ordered_mods, environment=env, scenario=scenario,
    )
    out = {
        "lane": lane,
        "kind": kind,
        "receipt": str(receipt_path),
        "receiptSha256": sha256(receipt_path),
        "consoleLog": str(console_path),
        "consoleLogSha256": receipt["consoleLogSha256"],
        "gameLogResolved": str(game_path),
        "gameLogResolution": resolution,
        "gameLogSha256": receipt["gameLogSha256"],
        "gametestLog": receipt.get("gametestLog"),
        "orderedMods": ordered_mods,
        "environment": env,
        "scenario": scenario,
        "control": ctrl_info,
        "actionsVerified": actions,
        "warnCount": len(c_diag["warns"]) + len(g_diag["warns"]),
        "allowedNoiseCount": diag_eval["allowedNoiseCount"],
        "verifiedPreexistingCount": diag_eval["verifiedPreexistingCount"],
        "preexistingVerified": diag_eval["preexistingVerified"],
        "blockingCount": diag_eval["blockingCount"],
        "strictPassed": diag_eval["strictPassed"],
        "runtimeKey": runtime_key,
    }
    if dim_path is not None and "dimension-receipt-match" in actions:
        dim_loaded = json.loads(dim_path.read_text(encoding="utf-8-sig"))
        out.update({
            "dimensionReceipt": str(dim_path.resolve()),
            "dimensionReceiptSha256": sha256(dim_path),
            "dimensionGateVerified": True,
            "dimensionContract": dim_loaded["contract"],
            "worldContentNamespace": dim_loaded["worldContent"]["namespace"],
            "worldContentRestored": dim_loaded["worldContent"]["restored"],
        })
    if kind == "server":
        out.update({
            "restart": restart_flag,
            "serverWorldDir": server_world_dir,
            "worldLevelDatSha256Before": world_sha_before,
            "worldLevelDatSha256After": world_sha_after,
        })
    return out


ZERO_SHA256 = "0" * 64
SHA256_RX = re.compile(r"^[0-9a-f]{64}$")


def validate_sha256(value: object, label: str) -> str:
    if not isinstance(value, str) or not SHA256_RX.fullmatch(value) or value == ZERO_SHA256:
        raise ValueError(f"Invalid or zero SHA-256 for {label}: {value!r}")
    return value


def compute_tree_inventory_sha256(root: Path) -> str:
    root = Path(root).resolve(strict=True)
    if not root.is_dir():
        raise ValueError(f"Expected directory for tree inventory: {root}")
    entries: dict[str, str] = {}
    for p in sorted(root.rglob("*")):
        if not p.is_file() or ".git" in p.parts:
            continue
        rel = p.relative_to(root).as_posix()
        entries[rel] = sha256(p)
    if not entries:
        raise ValueError(f"Empty directory for tree inventory: {root}")
    return fingerprint(entries)


def verify_producer_jar(jar_path: Path, expected_sha: str, route: str, label: str) -> str:
    validate_sha256(expected_sha, f"{label} SHA-256")
    p = Path(jar_path).resolve(strict=True)
    if not p.is_file() or p.suffix != ".jar":
        raise ValueError(f"Missing or invalid producer JAR for {label}: {p}")
    actual = sha256(p)
    if actual != expected_sha:
        raise ValueError(f"Producer JAR SHA-256 mismatch for {label}: {actual} != {expected_sha}")
    try:
        with zipfile.ZipFile(p) as zf:
            routes = json.loads(zf.read("routes/migrations.json").decode("utf-8"))
    except Exception as exc:
        raise ValueError(f"Producer JAR for {label} missing valid routes/migrations.json: {p} ({exc})") from exc
    if not isinstance(routes, list) or not any(
        isinstance(r, dict) and r.get("id") == route and r.get("status") != "PLANNED"
        for r in routes
    ):
        raise ValueError(f"Producer JAR for {label} does not enable route '{route}': {p}")
    return actual


def verify_mod_jar_identity(jar_path: Path, expected_mod_id: str, expected_name: str | None = None) -> tuple[str, str]:
    p = Path(jar_path).resolve(strict=True)
    if not p.is_file() or p.suffix != ".jar":
        raise ValueError(f"Missing or invalid mod JAR: {p}")
    if expected_name is not None and p.name != expected_name:
        raise ValueError(f"Mod JAR filename mismatch: got {p.name!r}, expected {expected_name!r}")
    try:
        with zipfile.ZipFile(p) as zf:
            fmj = json.loads(zf.read("fabric.mod.json").decode("utf-8"))
    except Exception as exc:
        raise ValueError(f"JAR is not a valid Fabric mod (missing/invalid fabric.mod.json): {p} ({exc})") from exc
    actual_id = fmj.get("id") if isinstance(fmj, dict) else None
    if actual_id != expected_mod_id:
        raise ValueError(
            f"Fabric mod id mismatch for {p}: got {actual_id!r}, expected {expected_mod_id!r}"
        )
    return sha256(p), runtime_payload(p)


REPORT_JAVA_COUNT_RX = re.compile(r"across (\d+) Java files\.")


def verify_ported_tree_identity(ported_dir: Path, expected_mod_id: str) -> None:
    fmj_files = [p for p in ported_dir.rglob("fabric.mod.json") if ".git" not in p.parts and "build" not in p.parts]
    if not fmj_files:
        raise ValueError(f"Ported tree missing fabric.mod.json: {ported_dir}")
    gp_props: dict[str, str] = {}
    gp_path = ported_dir / "gradle.properties"
    if gp_path.is_file():
        for ln in gp_path.read_text(encoding="utf-8", errors="replace").splitlines():
            s = ln.strip()
            if s and not s.startswith("#") and "=" in s:
                k, v = s.split("=", 1)
                gp_props[k.strip()] = v.strip()
    matched = False
    seen_ids: list[str] = []
    for fmj_p in fmj_files:
        data = json.loads(fmj_p.read_text(encoding="utf-8"))
        raw_id = str(data.get("id", ""))
        m_var = re.fullmatch(r"\$\{([A-Za-z0-9_.-]+)\}", raw_id)
        resolved = gp_props.get(m_var.group(1), raw_id) if m_var else raw_id
        seen_ids.append(resolved)
        if resolved == expected_mod_id:
            matched = True
    if not matched:
        raise ValueError(
            f"Ported tree fabric.mod.json id mismatch for {ported_dir}: got {seen_ids}, expected {expected_mod_id!r}"
        )


def detect_gametest_presence(src_dir: Path, ported_dir: Path, built_jar: Path) -> list[str]:
    findings: list[str] = []
    for label, root in (("source", src_dir), ("ported", ported_dir)):
        for p in sorted(root.rglob("*")):
            if not p.is_file() or ".git" in p.parts or p.suffix.lower() not in {".java", ".kt", ".json"}:
                continue
            txt = p.read_text(encoding="utf-8", errors="ignore")
            if "@GameTest" in txt or "fabric-gametest" in txt:
                findings.append(f"{label}:{p.relative_to(root).as_posix()}")
    with zipfile.ZipFile(built_jar) as zf:
        if "fabric.mod.json" in zf.namelist():
            fmj = json.loads(zf.read("fabric.mod.json").decode("utf-8"))
            eps = fmj.get("entrypoints") or {}
            if isinstance(eps, dict) and eps.get("fabric-gametest"):
                findings.append("builtJar:fabric.mod.json#entrypoints.fabric-gametest")
    return findings


def verify_conversion_report(
    report_path: Path,
    expected_sha: str,
    route: str,
    *,
    expected_sha_from_plan: str | None = None,
    expected_java_count: int | None = None,
) -> str:
    validate_sha256(expected_sha, "conversionReportSha256")
    if expected_sha_from_plan is not None:
        validate_sha256(expected_sha_from_plan, "plan.expectedConversionReportSha256")
        if expected_sha != expected_sha_from_plan:
            raise ValueError(
                f"Conversion report SHA-256 disagrees with plan: manifest={expected_sha} != plan={expected_sha_from_plan}"
            )
    p = Path(report_path).resolve(strict=True)
    if not p.is_file():
        raise ValueError(f"Missing conversion report: {p}")
    actual = sha256(p)
    if actual != expected_sha:
        raise ValueError(f"Conversion report SHA-256 mismatch: {actual} != {expected_sha}")
    text = p.read_text(encoding="utf-8")
    if f"Route: `{route}`" not in text:
        raise ValueError(f"Conversion report does not declare Route: `{route}`: {p}")
    if "**Total errors**: 0" not in text or "**Total skipped**: 0" not in text:
        raise ValueError(f"Conversion report is not clean (require 0 errors and 0 skipped): {p}")
    if expected_java_count is not None:
        m = REPORT_JAVA_COUNT_RX.search(text)
        if not m or int(m.group(1)) != expected_java_count:
            raise ValueError(
                f"Conversion report Java file count mismatch for {p}: "
                f"report={m.group(1) if m else None} vs portedDir={expected_java_count}"
            )
    return actual


def load_and_validate_plan(plan_path: Path) -> dict:
    plan_path = Path(plan_path).resolve(strict=True)
    plan = json.loads(plan_path.read_text(encoding="utf-8"))
    if plan.get("schema") != "modporter.fabric-acceptance-plan.v2":
        raise ValueError(f"Unsupported or legacy acceptance plan schema (require v2): {plan.get('schema')}")
    route = plan.get("route")
    if not isinstance(route, str) or not route.strip():
        raise ValueError("Acceptance plan missing non-empty route")
    cases = plan.get("cases")
    if not isinstance(cases, list) or not cases:
        raise ValueError("Acceptance plan must declare at least one case")
    seen_cases: set[str] = set()
    for c in cases:
        cid = c.get("caseId")
        if not isinstance(cid, str) or not cid.strip() or cid in seen_cases:
            raise ValueError(f"Invalid or duplicate planned caseId: {cid!r}")
        seen_cases.add(cid)
        ik = c.get("inputKind")
        if not isinstance(ik, str) or not ik.strip() or ik == "synthetic-smoke":
            raise ValueError(f"Invalid planned inputKind for {cid}: {ik!r}")
        mod_id = c.get("targetModId")
        if not isinstance(mod_id, str) or not mod_id.strip():
            raise ValueError(f"Invalid planned targetModId for {cid}: {mod_id!r}")
        validate_sha256(c.get("sourceInventorySha256"), f"{cid}.sourceInventorySha256")
        if not isinstance(c.get("expectedSourceProvenance"), dict) or not c["expectedSourceProvenance"]:
            raise ValueError(f"Plan case {cid} missing non-empty expectedSourceProvenance")
        if ik == "h1-chained-output":
            ph = c.get("previousHop")
            if not isinstance(ph, dict):
                raise ValueError(f"Plan case {cid} (h1-chained-output) requires previousHop object")
            if not isinstance(ph.get("route"), str) or not ph["route"].strip():
                raise ValueError(f"Plan case {cid} previousHop missing route")
            for k in (
                "expectedProducerSha256",
                "expectedConversionReportSha256",
                "expectedPortedInventorySha256",
                "expectedBuiltJarSha256",
                "expectedBuiltJarPayload",
            ):
                validate_sha256(ph.get(k), f"{cid}.previousHop.{k}")
        else:
            validate_sha256(c.get("provenanceSha256"), f"{cid}.provenanceSha256")
            if c.get("previousHop") is not None:
                raise ValueError(f"Plan case {cid} ({ik}) must have previousHop=null")
        validate_sha256(c.get("expectedCandidateProducerSha256"), f"{cid}.expectedCandidateProducerSha256")
        allowed = c.get("allowedTestedProducerSha256s")
        if not isinstance(allowed, list) or not allowed:
            raise ValueError(f"Plan case {cid} missing non-empty allowedTestedProducerSha256s")
        for s in allowed:
            validate_sha256(s, f"{cid}.allowedTestedProducerSha256s[]")
        validate_sha256(c.get("expectedConversionReportSha256"), f"{cid}.expectedConversionReportSha256")
        validate_sha256(c.get("expectedPortedInventorySha256"), f"{cid}.expectedPortedInventorySha256")
        jar_name = c.get("expectedBuiltJarName")
        if not isinstance(jar_name, str) or not jar_name.endswith(".jar"):
            raise ValueError(f"Plan case {cid} invalid expectedBuiltJarName: {jar_name!r}")
        validate_sha256(c.get("expectedBuiltJarPayload"), f"{cid}.expectedBuiltJarPayload")
        gt_ev = c.get("gametestEvidence")
        if not isinstance(gt_ev, dict) or not isinstance(gt_ev.get("applicable"), bool) or not str(gt_ev.get("reason", "")).strip():
            raise ValueError(f"Plan case {cid} missing valid gametestEvidence")
        tve = c.get("targetVanillaEvidence")
        if tve is not None:
            if not isinstance(tve, dict) or tve.get("mc") != "1.21.1" or str(tve.get("assetIndex")) != "17":
                raise ValueError(f"Plan case {cid} invalid targetVanillaEvidence")
            for k in ("assetIndexSha256", "soundsSha256", "clientJarSha256"):
                validate_sha256(tve.get(k), f"{cid}.targetVanillaEvidence.{k}")
            sha1_val = tve.get("soundsObjectSha1")
            if not isinstance(sha1_val, str) or not re.fullmatch(r"[0-9a-f]{40}", sha1_val):
                raise ValueError(f"Plan case {cid} invalid targetVanillaEvidence.soundsObjectSha1: {sha1_val!r}")
        req_lanes = c.get("requiredLanes")
        if not isinstance(req_lanes, list) or not req_lanes:
            raise ValueError(f"Plan case {cid} must declare non-empty requiredLanes")
        seen_lanes: set[str] = set()
        for pl in req_lanes:
            lname = pl.get("lane")
            if not isinstance(lname, str) or not lname.strip() or lname in seen_lanes:
                raise ValueError(f"Invalid or duplicate planned lane in {cid}: {lname!r}")
            seen_lanes.add(lname)
            if pl.get("kind") not in {"client", "server"}:
                raise ValueError(f"Invalid planned lane kind in {cid}/{lname}: {pl.get('kind')!r}")
            mod_names = pl.get("orderedModNames")
            if not isinstance(mod_names, list) or not mod_names:
                raise ValueError(f"Plan {cid}/{lname} missing non-empty orderedModNames")
            if mod_names.count(jar_name) != 1:
                raise ValueError(
                    f"Plan {cid}/{lname} orderedModNames must contain {jar_name!r} exactly once"
                )
            dep_hashes = pl.get("orderedDependencyHashes")
            expected_deps = [n for n in mod_names if n != jar_name]
            if not isinstance(dep_hashes, list) or [d.get("name") for d in dep_hashes] != expected_deps:
                raise ValueError(f"Plan {cid}/{lname} orderedDependencyHashes does not match orderedModNames")
            for d in dep_hashes:
                validate_sha256(d.get("sha256"), f"{cid}/{lname}.dep[{d.get('name')}].sha256")
                validate_sha256(d.get("payload"), f"{cid}/{lname}.dep[{d.get('name')}].payload")
            if not isinstance(pl.get("environment"), dict) or not pl["environment"]:
                raise ValueError(f"Plan {cid}/{lname} missing environment")
            if not isinstance(pl.get("scenario"), dict) or not pl["scenario"]:
                raise ValueError(f"Plan {cid}/{lname} missing scenario")
            acts = pl.get("requiredActions")
            if not isinstance(acts, list) or not acts:
                raise ValueError(f"Plan {cid}/{lname} missing non-empty requiredActions")
            if not isinstance(pl.get("requireDimensionReceipt"), bool):
                raise ValueError(f"Plan {cid}/{lname} requireDimensionReceipt must be bool")
            rc = pl.get("requiredControl")
            if not isinstance(rc, dict):
                raise ValueError(f"Plan {cid}/{lname} missing requiredControl")
            if rc.get("kind") != pl["kind"]:
                raise ValueError(f"Plan {cid}/{lname} requiredControl.kind mismatch")
            if not isinstance(rc.get("requireSameNonTargetMods"), bool):
                raise ValueError(f"Plan {cid}/{lname} requiredControl.requireSameNonTargetMods must be bool")
            rc_names = rc.get("orderedModNames")
            if not isinstance(rc_names, list) or jar_name in rc_names:
                raise ValueError(f"Plan {cid}/{lname} requiredControl.orderedModNames invalid or contains target JAR")
            rc_hashes = rc.get("orderedModHashes")
            if not isinstance(rc_hashes, list) or [d.get("name") for d in rc_hashes] != rc_names:
                raise ValueError(f"Plan {cid}/{lname} requiredControl.orderedModHashes mismatch")
            for d in rc_hashes:
                validate_sha256(d.get("sha256"), f"{cid}/{lname}.ctrl[{d.get('name')}].sha256")
                validate_sha256(d.get("payload"), f"{cid}/{lname}.ctrl[{d.get('name')}].payload")
            if not isinstance(rc.get("environment"), dict) or not rc["environment"]:
                raise ValueError(f"Plan {cid}/{lname} requiredControl missing environment")
    return plan


def verify_audit_receipt(
    audit_path: Path,
    verified_lanes: list[dict],
    *,
    required_lane_names: list[str] | None = None,
    target_mod_id: str | None = None,
    require_strict_pass: bool = True,
) -> dict:
    if not verified_lanes:
        raise ValueError("Cannot verify diagnostic audit against empty verified_lanes")
    audit_path = Path(audit_path).resolve(strict=True)
    audit = json.loads(audit_path.read_text(encoding="utf-8"))
    if audit.get("schema") != "modporter.fabric-diagnostic-audit.v3":
        raise ValueError(f"Unsupported or legacy audit schema (require v3): {audit.get('schema')}")
    if audit.get("policy") != POLICY_NAME:
        raise ValueError(f"Audit policy mismatch: got {audit.get('policy')!r}, require {POLICY_NAME!r}")
    if target_mod_id is not None and audit.get("targetModId") != target_mod_id:
        raise ValueError(
            f"Audit v3 targetModId mismatch: got {audit.get('targetModId')!r}, expected {target_mod_id!r}"
        )
    raw_lanes = audit.get("lanes")
    if not isinstance(raw_lanes, list) or not raw_lanes:
        raise ValueError("Audit v3 contains empty or invalid lanes list")
    by_name: dict[str, dict] = {}
    for entry in raw_lanes:
        lname = entry.get("lane")
        if not isinstance(lname, str) or lname in by_name:
            raise ValueError(f"Audit v3 contains invalid or duplicate lane: {lname!r}")
        by_name[lname] = entry

    verified_names = [vl["lane"] for vl in verified_lanes]
    if len(set(verified_names)) != len(verified_names):
        raise ValueError(f"Duplicate lanes in verified_lanes: {verified_names}")
    expected_set = set(verified_names)
    if required_lane_names is not None:
        req_set = set(required_lane_names)
        if expected_set != req_set:
            raise ValueError(
                f"Verified lanes {sorted(expected_set)} do not match required lane set {sorted(req_set)}"
            )
    if set(by_name.keys()) != expected_set:
        raise ValueError(
            f"Audit v3 lane set {sorted(by_name.keys())} does not match required lane set {sorted(expected_set)} "
            "(partial/subset strict-clean audits are forbidden)"
        )

    for vl in verified_lanes:
        lname = vl["lane"]
        entry = by_name[lname]
        if entry.get("receiptSha256") != vl["receiptSha256"]:
            raise ValueError(
                f"Audit v3 lane '{lname}' receiptSha256 mismatch: {entry.get('receiptSha256')} != {vl['receiptSha256']}"
            )
        if bool(entry.get("strictPassed")) != bool(vl["strictPassed"]):
            raise ValueError(
                f"Audit v3 lane '{lname}' strictPassed disagrees with raw verifier: "
                f"audit={entry.get('strictPassed')} vs raw={vl['strictPassed']}"
            )
        if int(entry.get("verifiedPreexistingCount", 0)) != int(vl.get("verifiedPreexistingCount", 0)):
            raise ValueError(
                f"Audit v3 lane '{lname}' verifiedPreexistingCount disagrees with raw verifier: "
                f"audit={entry.get('verifiedPreexistingCount')} vs raw={vl.get('verifiedPreexistingCount')}"
            )
        if require_strict_pass:
            if entry.get("strictPassed") is not True:
                raise ValueError(f"Audit v3 lane '{lname}' strictPassed != True")
            for k in ("errorCount", "fatalCount", "blockingAttributedCount", "blockingUnknownCount"):
                if entry.get(k) != 0:
                    raise ValueError(f"Audit v3 lane '{lname}' {k} != 0: {entry.get(k)}")

    if require_strict_pass:
        if audit.get("passed") is not True:
            raise ValueError("Diagnostic audit v3 passed != True")
        for k in ("totalFatals", "totalErrors", "totalBlockingAttributed", "totalBlockingUnknown"):
            if audit.get(k) != 0:
                raise ValueError(f"Diagnostic audit v3 {k} != 0: {audit.get(k)}")
        if audit.get("jeiWarnSeenInJeiLane") is not False:
            raise ValueError("Diagnostic audit v3 jeiWarnSeenInJeiLane is not False")

    return {
        "auditPath": str(audit_path),
        "auditSha256": sha256(audit_path),
        "schema": "modporter.fabric-diagnostic-audit.v3",
        "policy": POLICY_NAME,
        "targetModId": audit.get("targetModId"),
        "passed": bool(audit.get("passed")),
        "lanesChecked": len(verified_lanes),
        "strictPassedLanes": sorted(l for l, e in by_name.items() if e.get("strictPassed") is True),
        "strictBlockedLanes": sorted(l for l, e in by_name.items() if e.get("strictPassed") is not True),
        "totalFatals": audit.get("totalFatals"),
        "totalErrors": audit.get("totalErrors"),
        "totalWarns": audit.get("totalWarns"),
        "totalAllowedNoise": audit.get("totalAllowedNoise"),
        "totalVerifiedPreexisting": audit.get("totalVerifiedPreexisting", 0),
        "totalBlockingAttributed": audit.get("totalBlockingAttributed"),
        "totalBlockingUnknown": audit.get("totalBlockingUnknown"),
        "jeiWarnSeenInJeiLane": audit.get("jeiWarnSeenInJeiLane"),
    }


def evaluate_reuse(
    *,
    route: str,
    case_id: str,
    lane_spec: dict,
    expected_mod_paths: list[Path],
    expected_environment: dict,
    expected_scenario: dict,
    audit_path: Path | None = None,
    expected_built_jar: Path | None = None,
    target_mod_id: str | None = None,
    required_lane_names: list[str] | None = None,
    source_dir: Path | None = None,
) -> tuple[bool, dict | str]:
    try:
        if not expected_mod_paths:
            return False, "expected_mod_paths cannot be empty"
        spec_copy = dict(lane_spec)
        if "dimensionInputs" not in spec_copy and (source_dir is not None or expected_built_jar is not None):
            spec_copy["dimensionInputs"] = [str(p) for p in (source_dir, expected_built_jar) if p is not None]
        vl = verify_archived_lane(spec_copy, strict=True)
        if audit_path is not None:
            verify_audit_receipt(
                audit_path,
                [vl],
                required_lane_names=required_lane_names,
                target_mod_id=target_mod_id,
                require_strict_pass=True,
            )
        expected_mods = []
        for p in expected_mod_paths:
            path = Path(p)
            if not path.is_file():
                return False, f"Expected mod missing: {path}"
            expected_mods.append({"name": path.name, "sha256": sha256(path), "payload": runtime_payload(path)})
        if expected_built_jar is not None:
            if not target_mod_id:
                return False, "target_mod_id is required when expected_built_jar is provided"
            _, built_payload = verify_mod_jar_identity(Path(expected_built_jar), target_mod_id, Path(expected_built_jar).name)
            matches = [m for m in expected_mods if m["name"] == Path(expected_built_jar).name]
            if len(matches) != 1 or matches[0]["payload"] != built_payload:
                return False, f"Staged target JAR payload does not match expected builtJar {expected_built_jar}"
        expected_key = compute_lane_runtime_key(
            route=route,
            case_id=case_id,
            lane=lane_spec["lane"],
            kind=lane_spec["kind"],
            ordered_mods=expected_mods,
            environment=expected_environment,
            scenario=expected_scenario,
        )
        if vl["runtimeKey"] != expected_key:
            return False, (
                f"runtimeKey mismatch for {lane_spec['lane']}: "
                f"archived={vl['runtimeKey']} vs expected={expected_key}"
            )
        return True, vl
    except Exception as exc:
        return False, str(exc)


def verify_manifest(
    manifest_path: Path,
    plan_path: Path,
    *,
    case_ids: list[str] | None = None,
    allow_partial: bool = False,
    require_strict: bool = True,
) -> dict:
    if plan_path is None:
        raise ValueError("Independent trusted acceptance plan (--plan) is mandatory")
    plan = load_and_validate_plan(plan_path)
    manifest = json.loads(Path(manifest_path).resolve(strict=True).read_text(encoding="utf-8"))
    if manifest.get("schema") != "modporter.fabric-verifiable-manifest.v1":
        raise ValueError(f"Unsupported manifest schema: {manifest.get('schema')}")
    route = plan["route"]
    if manifest.get("route") != route:
        raise ValueError(f"Manifest route mismatch: got {manifest.get('route')!r}, plan requires {route!r}")

    manifest_cases = manifest.get("cases")
    if not isinstance(manifest_cases, list) or not manifest_cases:
        raise ValueError("Manifest must contain a non-empty cases list")
    manifest_order = [c.get("caseId") for c in manifest_cases]
    if any(not isinstance(cid, str) or not cid.strip() for cid in manifest_order):
        raise ValueError("Manifest contains invalid caseId")
    if len(set(manifest_order)) != len(manifest_order):
        raise ValueError(f"Manifest contains duplicate caseId entries: {manifest_order}")

    planned_by_id = {c["caseId"]: c for c in plan["cases"]}
    planned_order = [c["caseId"] for c in plan["cases"]]

    if allow_partial:
        selected = list(case_ids) if case_ids else list(manifest_order)
        if not selected:
            raise ValueError("Partial verification requires at least one selected case")
        if len(set(selected)) != len(selected):
            raise ValueError(f"Duplicate --case values: {selected}")
        if any(cid not in planned_by_id for cid in selected):
            raise ValueError(f"Unknown case(s) not in acceptance plan: {sorted(set(selected) - set(planned_by_id))}")
        selected_in_plan_order = [cid for cid in planned_order if cid in set(selected)]
        if selected != selected_in_plan_order:
            raise ValueError(f"Selected cases {selected} must follow planned order {selected_in_plan_order}")
        case_map = {c["caseId"]: c for c in manifest_cases}
        missing = [cid for cid in selected_in_plan_order if cid not in case_map]
        if missing:
            raise ValueError(f"Manifest missing selected case(s): {missing}")
        cases_to_verify = [case_map[cid] for cid in selected_in_plan_order]
        scope = "partial-case" if set(selected_in_plan_order) != set(planned_order) else "full-route"
    else:
        if case_ids:
            raise ValueError("--case requires --allow-partial")
        if manifest_order != planned_order:
            raise ValueError(
                f"Manifest cases {manifest_order} do not match exact planned order & completeness {planned_order}"
            )
        cases_to_verify = manifest_cases
        scope = "full-route"

    cases_out = []
    all_strict_passed = True
    for case in cases_to_verify:
        case_id = case["caseId"]
        pc = planned_by_id[case_id]
        if case.get("inputKind") != pc["inputKind"]:
            raise ValueError(f"Case {case_id} inputKind mismatch: {case.get('inputKind')!r} != {pc['inputKind']!r}")
        if case.get("targetModId") != pc["targetModId"]:
            raise ValueError(f"Case {case_id} targetModId mismatch: {case.get('targetModId')!r} != {pc['targetModId']!r}")
        verification = case.get("verification", "fresh")
        if verification not in {"fresh", "reused"}:
            raise ValueError(f"Case {case_id} invalid verification mode: {verification!r}")

        # Source tree & provenance bindings
        src_dir = Path(case["sourceDir"]).resolve(strict=True)
        src_inv = compute_tree_inventory_sha256(src_dir)
        case_src_inv = validate_sha256(case.get("sourceInventorySha256"), f"{case_id}.sourceInventorySha256")
        if src_inv != case_src_inv or src_inv != pc["sourceInventorySha256"]:
            raise ValueError(
                f"Case {case_id} sourceInventorySha256 mismatch: disk={src_inv}, manifest={case_src_inv}, plan={pc['sourceInventorySha256']}"
            )
        if case.get("sourceProvenance") != pc["expectedSourceProvenance"]:
            raise ValueError(
                f"Case {case_id} sourceProvenance mismatch against plan: "
                f"manifest={case.get('sourceProvenance')!r} != plan={pc['expectedSourceProvenance']!r}"
            )
        prov_sha_out = None
        if pc.get("provenanceSha256") is not None:
            prov_path = Path(case["provenancePath"]).resolve(strict=True)
            prov_actual = sha256(prov_path)
            case_prov = validate_sha256(case.get("provenanceSha256"), f"{case_id}.provenanceSha256")
            if prov_actual != case_prov or prov_actual != pc["provenanceSha256"]:
                raise ValueError(f"Case {case_id} provenanceSha256 mismatch")
            prov_doc = json.loads(prov_path.read_text(encoding="utf-8"))
            if prov_doc != case.get("sourceProvenance"):
                raise ValueError(f"Case {case_id} sourceProvenance disagrees with provenancePath JSON")
            prov_sha_out = prov_actual
        if (src_dir / ".git").exists() and isinstance(case.get("sourceProvenance"), dict) and case["sourceProvenance"].get("commit"):
            head_sha = subprocess.check_output(["git", "-C", str(src_dir), "rev-parse", "HEAD"], text=True).strip()
            if head_sha != case["sourceProvenance"]["commit"]:
                raise ValueError(
                    f"Case {case_id} git HEAD {head_sha} != sourceProvenance.commit {case['sourceProvenance']['commit']}"
                )

        # Previous-hop chain verification (required for h1-chained-output)
        prev_hop_out = None
        if pc.get("previousHop") is not None:
            pph = pc["previousHop"]
            cph = case.get("previousHop")
            if not isinstance(cph, dict):
                raise ValueError(f"Case {case_id} missing mandatory previousHop object")
            if cph.get("route") != pph["route"]:
                raise ValueError(f"Case {case_id} previousHop.route mismatch: {cph.get('route')!r} != {pph['route']!r}")
            ph_prod = validate_sha256(cph.get("producerSha256"), f"{case_id}.previousHop.producerSha256")
            if ph_prod != pph["expectedProducerSha256"]:
                raise ValueError(f"Case {case_id} previousHop.producerSha256 mismatch against plan")
            if case["sourceProvenance"].get("h1Producer") != ph_prod:
                raise ValueError(f"Case {case_id} sourceProvenance.h1Producer != previousHop.producerSha256")
            verify_producer_jar(Path(cph["producerJar"]), ph_prod, pph["route"], f"{case_id}.previousHop.producerJar")
            ph_ported = Path(cph["portedDir"]).resolve(strict=True)
            verify_ported_tree_identity(ph_ported, pc["targetModId"])
            ph_ported_inv = compute_tree_inventory_sha256(ph_ported)
            if ph_ported_inv != pph["expectedPortedInventorySha256"] or ph_ported_inv != src_inv:
                raise ValueError(f"Case {case_id} previousHop.portedDir does not match plan/sourceDir")
            ph_rep_sha = verify_conversion_report(
                Path(cph["conversionReport"]),
                cph.get("conversionReportSha256"),
                pph["route"],
                expected_sha_from_plan=pph["expectedConversionReportSha256"],
                expected_java_count=len(list(ph_ported.rglob("*.java"))),
            )
            ph_jar_sha, ph_jar_payload = verify_mod_jar_identity(Path(cph["builtJar"]), pc["targetModId"])
            if ph_jar_sha != pph["expectedBuiltJarSha256"] or ph_jar_payload != pph["expectedBuiltJarPayload"]:
                raise ValueError(f"Case {case_id} previousHop.builtJar digest mismatch against plan")
            prev_hop_out = {
                "route": pph["route"],
                "producerSha256": ph_prod,
                "conversionReportSha256": ph_rep_sha,
                "portedInventorySha256": ph_ported_inv,
                "builtJarSha256": ph_jar_sha,
                "builtJarPayload": ph_jar_payload,
            }

        # Producer bindings
        cand_prod = validate_sha256(case.get("candidateProducer"), f"{case_id}.candidateProducer")
        tested_prod = validate_sha256(case.get("testedArtifactProducer"), f"{case_id}.testedArtifactProducer")
        if cand_prod != pc["expectedCandidateProducerSha256"]:
            raise ValueError(
                f"Case {case_id} candidateProducer {cand_prod} != plan {pc['expectedCandidateProducerSha256']}"
            )
        if tested_prod not in pc["allowedTestedProducerSha256s"]:
            raise ValueError(
                f"Case {case_id} testedArtifactProducer {tested_prod} not in allowed plan set {pc['allowedTestedProducerSha256s']}"
            )
        verify_producer_jar(Path(case["candidateProducerJar"]), cand_prod, route, f"{case_id}.candidateProducerJar")
        verify_producer_jar(Path(case["testedArtifactProducerJar"]), tested_prod, route, f"{case_id}.testedArtifactProducerJar")

        # Ported tree & conversion report cross-bindings
        ported_dir = Path(case["portedDir"]).resolve(strict=True)
        verify_ported_tree_identity(ported_dir, pc["targetModId"])
        ported_inv = compute_tree_inventory_sha256(ported_dir)
        case_ported_inv = validate_sha256(case.get("portedInventorySha256"), f"{case_id}.portedInventorySha256")
        if ported_inv != case_ported_inv or ported_inv != pc["expectedPortedInventorySha256"]:
            raise ValueError(
                f"Case {case_id} portedInventorySha256 mismatch: disk={ported_inv}, manifest={case_ported_inv}, plan={pc['expectedPortedInventorySha256']}"
            )
        report_sha = verify_conversion_report(
            Path(case["conversionReport"]),
            case.get("conversionReportSha256"),
            route,
            expected_sha_from_plan=pc["expectedConversionReportSha256"],
            expected_java_count=len(list(ported_dir.rglob("*.java"))),
        )

        # Built & tested mod JAR identity and payload bindings
        built_jar = Path(case["builtJar"]).resolve(strict=True)
        built_sha, built_payload = verify_mod_jar_identity(built_jar, pc["targetModId"], pc["expectedBuiltJarName"])
        case_built_sha = validate_sha256(case.get("builtJarSha256"), f"{case_id}.builtJarSha256")
        case_built_payload = validate_sha256(case.get("builtJarPayload"), f"{case_id}.builtJarPayload")
        if built_sha != case_built_sha or built_payload != case_built_payload or built_payload != pc["expectedBuiltJarPayload"]:
            raise ValueError(
                f"Case {case_id} builtJar digest mismatch: disk=({built_sha}, {built_payload}) "
                f"vs manifest=({case_built_sha}, {case_built_payload}) vs plan_payload={pc['expectedBuiltJarPayload']}"
            )
        if verification == "fresh":
            if tested_prod != cand_prod:
                raise ValueError(f"Case {case_id} fresh run requires testedArtifactProducer == candidateProducer")
            case_tested_jar_sha = built_sha
        else:
            tested_jar = Path(case.get("testedJar", built_jar)).resolve(strict=True)
            case_tested_jar_sha, tested_jar_payload = verify_mod_jar_identity(
                tested_jar, pc["targetModId"], pc["expectedBuiltJarName"]
            )
            if tested_jar_payload != built_payload:
                raise ValueError(f"Case {case_id} reused testedJar payload does not match builtJar payload")

        # GameTest applicability check
        gt_findings = detect_gametest_presence(src_dir, ported_dir, built_jar)
        gt_applicable = bool(pc["gametestEvidence"]["applicable"])
        if not gt_applicable and gt_findings:
            raise ValueError(
                f"Case {case_id} declares gametestEvidence.applicable=False, yet GameTest markers exist: {gt_findings[:5]}"
            )

        # Target-version vanilla evidence binding (when declared by plan)
        case_assets_dir = case.get("assetsDir")
        case_client_jar = case.get("clientJar")
        case_tve = pc.get("targetVanillaEvidence")
        if case_tve is not None:
            if not case_assets_dir or not case_client_jar:
                raise ValueError(f"Case {case_id} requires assetsDir and clientJar for targetVanillaEvidence")
            ad_p = Path(case_assets_dir).resolve(strict=True)
            cj_p = Path(case_client_jar).resolve(strict=True)
            idx_p = ad_p / "indexes" / f"{case_tve['assetIndex']}.json"
            if not idx_p.is_file() or sha256(idx_p) != case_tve["assetIndexSha256"]:
                raise ValueError(f"Case {case_id} assetsDir index SHA-256 mismatch against plan.targetVanillaEvidence")
            snd_sha1 = case_tve["soundsObjectSha1"]
            snd_p = ad_p / "objects" / snd_sha1[:2] / snd_sha1
            if not snd_p.is_file() or _sha1_file(snd_p) != snd_sha1 or sha256(snd_p) != case_tve["soundsSha256"]:
                raise ValueError(f"Case {case_id} sounds.json object mismatch against plan.targetVanillaEvidence")
            if not cj_p.is_file() or sha256(cj_p) != case_tve["clientJarSha256"]:
                raise ValueError(f"Case {case_id} clientJar SHA-256 mismatch against plan.targetVanillaEvidence")

        # Lanes completeness & exact order
        lanes = case.get("lanes")
        if not isinstance(lanes, list) or not lanes:
            raise ValueError(f"Case {case_id} must contain a non-empty lanes list")
        actual_lane_order = [l.get("lane") for l in lanes]
        if any(not isinstance(n, str) or not n.strip() for n in actual_lane_order):
            raise ValueError(f"Case {case_id} contains invalid lane name")
        if len(set(actual_lane_order)) != len(actual_lane_order):
            raise ValueError(f"Case {case_id} contains duplicate lanes: {actual_lane_order}")
        planned_lane_order = [pl["lane"] for pl in pc["requiredLanes"]]
        if actual_lane_order != planned_lane_order:
            raise ValueError(
                f"Case {case_id} lanes {actual_lane_order} do not match exact planned lanes {planned_lane_order}"
            )
        planned_lanes_by_name = {pl["lane"]: pl for pl in pc["requiredLanes"]}

        verified_lanes = []
        for lane in lanes:
            lname = lane["lane"]
            pl = planned_lanes_by_name[lname]
            if lane.get("kind") != pl["kind"]:
                raise ValueError(f"Case {case_id}/{lname} kind mismatch: {lane.get('kind')!r} != {pl['kind']!r}")
            if pl["requireDimensionReceipt"] and not lane.get("dimensionReceipt"):
                raise ValueError(f"Case {case_id}/{lname} missing required dimensionReceipt")

            lane_ver = lane.get("verification", verification)
            if lane_ver not in {"fresh", "reused"}:
                raise ValueError(f"Case {case_id}/{lname} invalid verification mode: {lane_ver!r}")
            lane_tested_prod = validate_sha256(
                lane.get("testedArtifactProducer", tested_prod), f"{case_id}/{lname}.testedArtifactProducer"
            )
            if lane_tested_prod not in pc["allowedTestedProducerSha256s"]:
                raise ValueError(
                    f"Case {case_id}/{lname} testedArtifactProducer {lane_tested_prod} not in allowed plan set"
                )
            lane_tested_prod_jar = Path(lane.get("testedArtifactProducerJar", case["testedArtifactProducerJar"]))
            verify_producer_jar(lane_tested_prod_jar, lane_tested_prod, route, f"{case_id}/{lname}.testedArtifactProducerJar")
            if lane_ver == "fresh":
                if lane_tested_prod != cand_prod:
                    raise ValueError(f"Case {case_id}/{lname} fresh lane requires testedArtifactProducer == candidateProducer")
                expected_loaded_target_sha = built_sha
            else:
                lane_tested_jar = Path(lane.get("testedJar", case.get("testedJar", built_jar))).resolve(strict=True)
                expected_loaded_target_sha, lane_tested_payload = verify_mod_jar_identity(
                    lane_tested_jar, pc["targetModId"], pc["expectedBuiltJarName"]
                )
                if lane_tested_payload != built_payload:
                    raise ValueError(f"Case {case_id}/{lname} reused testedJar payload does not match builtJar payload")
                if lane_tested_jar != built_jar and vdg.dimension_ids([lane_tested_jar]) != vdg.dimension_ids([built_jar]):
                    raise ValueError(f"Case {case_id}/{lname} reused testedJar dimension IDs differ from builtJar")

            spec = dict(lane)
            spec["route"] = route
            spec["caseId"] = case_id
            spec["targetModId"] = pc["targetModId"]
            spec["requireSameNonTargetMods"] = bool(pl["requiredControl"]["requireSameNonTargetMods"])
            spec["dimensionInputs"] = [str(src_dir), str(built_jar)]
            if case_tve is not None:
                spec["assetsDir"] = str(Path(case_assets_dir).resolve(strict=True))
                spec["clientJar"] = str(Path(case_client_jar).resolve(strict=True))
                spec["targetVanillaEvidence"] = case_tve
            merged_actions = list(dict.fromkeys(list(pl["requiredActions"]) + list(lane.get("extraActions", []))))
            spec["extraActions"] = [a for a in merged_actions if a not in {
                "mod-loaded:" + pc["targetModId"], "server-done", "server-stopped", "dimension-receipt-match"
            }]
            vl = verify_archived_lane(spec, strict=False)
            vl["verification"] = lane_ver
            vl["testedArtifactProducer"] = lane_tested_prod

            # Verify independent control against acceptance plan
            rc_plan = pl["requiredControl"]
            ctrl_info = vl["control"]
            ctrl_mod_names = [m["name"] for m in ctrl_info["orderedMods"]]
            if ctrl_mod_names != rc_plan["orderedModNames"]:
                raise ValueError(
                    f"Case {case_id}/{lname} control mod order mismatch: {ctrl_mod_names} != {rc_plan['orderedModNames']}"
                )
            rc_exp = {d["name"]: d for d in rc_plan["orderedModHashes"]}
            for m in ctrl_info["orderedMods"]:
                ed = rc_exp.get(m["name"])
                if ed is None or m["sha256"] != ed["sha256"] or m["payload"] != ed["payload"]:
                    raise ValueError(
                        f"Case {case_id}/{lname} control mod '{m['name']}' hash/payload mismatch against plan"
                    )
            if ctrl_info["environment"] != rc_plan["environment"]:
                raise ValueError(
                    f"Case {case_id}/{lname} control environment mismatch against plan: "
                    f"{ctrl_info['environment']} != {rc_plan['environment']}"
                )

            actual_mod_names = [m["name"] for m in vl["orderedMods"]]
            if actual_mod_names != pl["orderedModNames"]:
                raise ValueError(
                    f"Case {case_id}/{lname} loaded mod order mismatch: {actual_mod_names} != {pl['orderedModNames']}"
                )
            dep_expected = {d["name"]: d for d in pl["orderedDependencyHashes"]}
            for m in vl["orderedMods"]:
                if m["name"] == pc["expectedBuiltJarName"]:
                    if m["payload"] != built_payload or m["sha256"] != expected_loaded_target_sha:
                        raise ValueError(
                            f"Case {case_id}/{lname} staged target mod '{m['name']}' does not match built/tested JAR "
                            f"(staged={m['sha256']}/{m['payload']} vs expected={expected_loaded_target_sha}/{built_payload})"
                        )
                else:
                    exp_dep = dep_expected.get(m["name"])
                    if exp_dep is None or m["sha256"] != exp_dep["sha256"] or m["payload"] != exp_dep["payload"]:
                        raise ValueError(
                            f"Case {case_id}/{lname} staged dependency '{m['name']}' hash/payload mismatch against plan"
                        )
            if vl["environment"] != pl["environment"]:
                raise ValueError(
                    f"Case {case_id}/{lname} environment mismatch against plan: {vl['environment']} != {pl['environment']}"
                )
            if vl["scenario"] != pl["scenario"]:
                raise ValueError(
                    f"Case {case_id}/{lname} scenario mismatch against plan: {vl['scenario']} != {pl['scenario']}"
                )
            for req_act in pl["requiredActions"]:
                if req_act not in vl["actionsVerified"]:
                    raise ValueError(
                        f"Case {case_id}/{lname} missing required verified action: {req_act!r}"
                    )
            expected_key = compute_lane_runtime_key(
                route=route,
                case_id=case_id,
                lane=lname,
                kind=pl["kind"],
                ordered_mods=vl["orderedMods"],
                environment=pl["environment"],
                scenario=pl["scenario"],
            )
            if vl["runtimeKey"] != expected_key:
                raise ValueError(f"Case {case_id}/{lname} runtimeKey mismatch against plan")
            if require_strict and not vl["strictPassed"]:
                raise ValueError(
                    f"Case {case_id}/{lname} blocked under strict diagnostic policy "
                    f"(blockingCount={vl['blockingCount']})"
                )
            verified_lanes.append(vl)

        # Dedicated server save + restart continuity check
        srv_boot1 = [vl for vl in verified_lanes if vl["kind"] == "server" and not vl.get("restart")]
        srv_boot2 = [vl for vl in verified_lanes if vl["kind"] == "server" and vl.get("restart")]
        if srv_boot1 and srv_boot2:
            b1, b2 = srv_boot1[0], srv_boot2[0]
            if not b1.get("serverWorldDir") or not b2.get("serverWorldDir"):
                raise ValueError(f"Case {case_id} server save+restart lanes must declare serverWorldDir")
            if Path(b2["serverWorldDir"]).resolve() != Path(b1["serverWorldDir"]).resolve():
                raise ValueError(
                    f"Case {case_id} server restart world mismatch: {b2['serverWorldDir']} != {b1['serverWorldDir']}"
                )
            if not b1.get("worldLevelDatSha256After") or b2.get("worldLevelDatSha256Before") != b1["worldLevelDatSha256After"]:
                raise ValueError(
                    f"Case {case_id} server restart level.dat continuity mismatch: "
                    f"boot2.before={b2.get('worldLevelDatSha256Before')} != boot1.after={b1.get('worldLevelDatSha256After')}"
                )
            if Path(b2["consoleLog"]).resolve() == Path(b1["consoleLog"]).resolve():
                raise ValueError(f"Case {case_id} server restart reused boot1 consoleLog")
            if Path(b2["gameLogResolved"]).resolve() == Path(b1["gameLogResolved"]).resolve():
                raise ValueError(f"Case {case_id} server restart reused boot1 gameLog")

        if gt_applicable and not any(vl.get("gametestLog") for vl in verified_lanes):
            raise ValueError(f"Case {case_id} requires GameTest evidence but no lane provided gametestLog")

        audit_info = verify_audit_receipt(
            Path(case["diagnosticAudit"]),
            verified_lanes,
            required_lane_names=planned_lane_order,
            target_mod_id=pc["targetModId"],
            require_strict_pass=require_strict,
        )
        case_strict_passed = (
            all(vl["strictPassed"] for vl in verified_lanes) and audit_info["passed"] is True
        )
        if not case_strict_passed:
            all_strict_passed = False
        cases_out.append({
            "caseId": case_id,
            "inputKind": pc["inputKind"],
            "targetModId": pc["targetModId"],
            "verification": verification,
            "sourceProvenance": case.get("sourceProvenance"),
            "provenanceSha256": prov_sha_out,
            "previousHop": prev_hop_out,
            "sourceInventorySha256": src_inv,
            "conversionReportSha256": report_sha,
            "portedInventorySha256": ported_inv,
            "testedArtifactProducer": tested_prod,
            "candidateProducer": cand_prod,
            "builtJar": str(built_jar),
            "builtJarSha256": built_sha,
            "builtJarPayload": built_payload,
            "testedJarSha256": case_tested_jar_sha,
            "gametestEvidence": {
                **pc["gametestEvidence"],
                "detectedMarkers": gt_findings,
            },
            "strictPassedLanes": sum(1 for vl in verified_lanes if vl["strictPassed"]),
            "totalRequiredLanes": len(planned_lane_order),
            "strictPassed": case_strict_passed,
            "lanes": verified_lanes,
            "audit": audit_info,
        })

    return {
        "schema": "modporter.fabric-replay-verification.v3",
        "policy": POLICY_NAME,
        "route": route,
        "planSha256": sha256(Path(plan_path).resolve(strict=True)),
        "scope": scope,
        "bindingsVerified": True,
        "passed": all_strict_passed,
        "fullRouteAccepted": (scope == "full-route" and all_strict_passed),
        "caseCount": len(cases_out),
        "cases": cases_out,
    }


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--plan", type=Path, required=True, help="Independent trusted acceptance plan JSON")
    ap.add_argument("--manifest", type=Path, required=True)
    ap.add_argument("--case", action="append", default=[], help="Select specific caseId(s) (requires --allow-partial)")
    ap.add_argument("--allow-partial", action="store_true", help="Verify selected case(s) with fullRouteAccepted=False")
    ap.add_argument("--inspect-blocked", action="store_true", help="Write report even when Strict is blocked (still exits 1)")
    ap.add_argument("--out", type=Path, default=None)
    args = ap.parse_args()
    try:
        result = verify_manifest(
            args.manifest.resolve(strict=True),
            args.plan.resolve(strict=True),
            case_ids=args.case or None,
            allow_partial=args.allow_partial,
            require_strict=not args.inspect_blocked,
        )
    except Exception as exc:
        print(f"[replay-verify-v3] FAIL: {exc}", file=sys.stderr)
        return 1
    rendered = json.dumps(result, indent=2) + "\n"
    if args.out is not None:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(rendered, encoding="utf-8")
    tag = "PASS" if result["passed"] else "BLOCKED"
    print(
        f"[replay-verify-v3] {tag} route={result['route']} scope={result['scope']} "
        f"fullRouteAccepted={result['fullRouteAccepted']} cases={result['caseCount']}"
    )
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
