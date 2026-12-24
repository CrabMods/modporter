"""Fail-closed verifier for Forge 1.20.1 silent paired Strict world verification runs."""

from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import io
import json
import math
from pathlib import Path
import re
import struct
import subprocess
import sys
import tomllib
import zipfile

REPO_ROOT = Path(__file__).resolve().parent.parent
if str(Path(__file__).resolve().parent) not in sys.path:
    sys.path.insert(0, str(Path(__file__).resolve().parent))
from strict_artifacts import fingerprint, runtime_payload

PNG_MAGIC = b"\x89PNG\r\n\x1a\n"
RUNTIME_WARNING_POLICY = "verified-upstream-and-vanilla.v2"
ACCEPTED_MANIFEST_POLICIES = frozenset({
    "functional-warnings-block.v1",
    "strict-no-functional-exemption.v1",
    "verified-upstream-and-vanilla.v2",
})

PINNED_MC_VERSION = "1.20.1"
PINNED_FORGE_VERSION = "1.20.1-47.4.0"
PINNED_ASSET_INDEX = "5"
PINNED_ASSET_INDEX_SIZE = 413267
PINNED_ASSET_INDEX_SHA256 = "710bcc681cb1acccd5c68c30be4a10a8515c52cdf319cd98b2b74ceb57905285"
PINNED_SOUNDS_OBJECT_SHA1 = "40a4222b7ada165fa98cb9215129aeb8d9b6b379"
PINNED_SOUNDS_SIZE = 474399
PINNED_SOUNDS_SHA256 = "52131d187d88128bde6dcd808768213543f01503fab3ed6a51b2002d5a4c279c"
PINNED_EMISSIVE_SHADER_JARS = {
    "client.jar": "56b71336d2b4fdffd197f56595b0da93e32a946f78f382a299b8f4b92758bb0f",
    "client-extra.jar": "f43d1ac034a8907edab190a17501fd4ca2b0af107d4231da364eeca8ab5ee317",
}
PINNED_EMISSIVE_SHADER_FILES = {
    "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.json": (
        "d4ea27980006208a198c7f181e25aab6d6abeea49518c8ddbd5fac2edc80d515"
    ),
    "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.vsh": (
        "dad84bd4d8e538c775704199d3953055e12ec76450904ad46f39073982161cde"
    ),
    "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.fsh": (
        "968b666a761dd7c3641b4aa852ce266680db57f82e3bb8d4218d8c7af51312d4"
    ),
}

CONSOLE_EVENT_RE = re.compile(
    r"^\[(\d{2}:\d{2}:\d{2})\] \[([^\]/]+)/([A-Z]+)\] \[([^\]]+)\]: (.*)$"
)
GAME_EVENT_RE = re.compile(
    r"^\[([^\[\]]*\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?)\] \[([^\]/]+)/([A-Z]+)\] \[([^\]]+)\]: (.*)$"
)
LOG_TIMESTAMP_RE = re.compile(
    r"^\[[^\[\]]*\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?\]\s+"
)
ANSI_RE = re.compile(r"\x1b\[[0-9;]*m")
DIAG_ERROR_FATAL_RE = re.compile(
    r"(?:"
    r"[/\[](?:ERROR|FATAL|SEVERE)\]"
    r"|\[(?:ERROR|FATAL|SEVERE)[:/\s]"
    r"|^\s*(?:\[[^\]\r\n]*\]\s*)*(?:ERROR|FATAL|SEVERE)(?:[:\s\[]|$)"
    r"|^\s*(?:\d{4}-\d{2}-\d{2}[T\s])?\d{2}:\d{2}:\d{2}(?:[.,]\d{1,9})?\s+(?:\S+\s+)?(?:ERROR|FATAL|SEVERE)(?:[:\s\[]|$)"
    r"|^\s*[^\[\]\s:][^:\r\n]{0,63}:\s*(?:ERROR|FATAL|SEVERE)(?:[:\s\[]|$)"
    r")"
)
DIAG_WARN_RE = re.compile(
    r"(?:"
    r"[/\[](?:WARN|WARNING)\]"
    r"|\[(?:WARN|WARNING)[:/\s]"
    r"|^\s*(?:\[[^\]\r\n]*\]\s*)*(?:WARN|WARNING)(?:[:\s\[]|$)"
    r"|^\s*(?:\d{4}-\d{2}-\d{2}[T\s])?\d{2}:\d{2}:\d{2}(?:[.,]\d{1,9})?\s+(?:\S+\s+)?(?:WARN|WARNING)(?:[:\s\[]|$)"
    r"|^\s*[^\[\]\s:][^:\r\n]{0,63}:\s*(?:WARN|WARNING)(?:[:\s\[]|$)"
    r")"
)
LOG4J_NON_TTY_RE = re.compile(
    r"^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2},\d{3} main WARN Advanced terminal features are not available in this environment$"
)

DIST_VIOLATION_PATTERN = re.compile(r"\bAttempted to load class .* for invalid dist\b")
LOG_FATAL_PATTERNS = (
    re.compile(r"\[minecraft/ArgumentTypes\]: Could not (?:serialize|deserialize)\b"),
    re.compile(r"\bjava\.util\.ConcurrentModificationException\b"),
    re.compile(r"\bMixin apply failed\b"),
    re.compile(r"(?:Couldn't parse element loot_tables:|Failed to load function |Failed to load model [^ ]+:models/)"),
    re.compile(r"\bFatal error occurred launching Minecraft\b"),
    re.compile(r"\bModLoadingException\b"),
    re.compile(r"\bMod loading has failed\b"),
    re.compile(r"\bhas failed to load correctly\b"),
    re.compile(r"\bencountered an error while dispatching\b"),
    re.compile(r"---- Minecraft Crash Report ----"),
    re.compile(r"\bCrash report saved\b"),
    re.compile(r"\bFailed to start (?:the )?[Mm]inecraft server\b"),
    re.compile(r"\bFailed to create mod instance\b"),
    re.compile(r"\bErrors occurred during loading\b"),
    DIST_VIOLATION_PATTERN,
    re.compile(r"\bjava\.lang\.NoSuchMethodError\b"),
    re.compile(r"\bjava\.lang\.NoSuchFieldError\b"),
    re.compile(r"\bjava\.lang\.NoClassDefFoundError\b"),
    re.compile(r"\bjava\.lang\.ClassNotFoundException\b"),
    re.compile(r"Exception caught during firing event"),
    re.compile(r"\bUnsafe Referent usage found\b"),
)

OVERLOAD_MESSAGE_RE = re.compile(
    r"^Can't keep up! Is the server overloaded\? Running \d+ms or \d+ ticks behind$"
)
OFFLINE_MESSAGES = frozenset({
    "**** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!",
    "The server will make no attempt to authenticate usernames. Beware.",
    "While this makes the game possible to play without internet access, it also opens up the ability for hackers to connect with any username they choose.",
    'To change this, set "online-mode" to "true" in the server.properties file.',
})
LANG_PROVIDER_MSG_RE = re.compile(
    r"^Mod file .+[/\\](?:javafmllanguage|lowcodelanguage|mclanguage|fmlcore)-1\.20\.1-47\.4\.0\.jar is missing mods\.toml file$"
)
UNION_PACK_MSG_RE = re.compile(
    r"^Assets URL 'union:/[^']+/forge-1\.20\.1-47\.4\.0_mapped_official_1\.20\.1\.jar%\d+!/(?:assets|data)/\.mcassetsroot' uses unexpected schema$"
)
FORGE_CFG_HEADER_RE = re.compile(
    r"^Configuration file .+[/\\](?:config|serverconfig)[/\\]([^/\\]+\.toml) is not correct\. Correcting$"
)
FORGE_CFG_NULL_DEFAULT_RE = re.compile(
    r"^Incorrect key [A-Za-z0-9_.\-/ ]+ was corrected from null to its default, .*\.$"
)
FORGE_CFG_THREAD_RE = re.compile(r"^(?:modloading-worker-\d+|Server thread|main|Render thread)$")
CONFIG_WATCHER_THREAD_RE = re.compile(r"^Thread-\d+$")
NETTY_CLIENT_IO_THREAD_RE = re.compile(r"^Netty Client IO #\d+$")
DEFINE_IN_RANGE_CALL_RE = re.compile(
    r'\.defineInRange\(\s*"([^"]+)"\s*,\s*(-?\d+(?:\.\d+)?)[LlDdFf]?\s*,\s*(-?\d+(?:\.\d+)?)[LlDdFf]?\s*,\s*(-?\d+(?:\.\d+)?)[LlDdFf]?\s*\)'
)
FORGE_CFG_CORRECTION_RE = re.compile(
    r"^Incorrect key ([A-Za-z0-9_.\-/ ]+) was corrected from (-?\d+(?:\.\d+)?) to its default, (-?\d+(?:\.\d+)?)\.$"
)
FORGE_CFG_NULL_VALUE_RE = re.compile(
    r"^Incorrect key ([A-Za-z0-9_.\-/ ]+) was corrected from null to its default, (-?\d+(?:\.\d+)?)\.$"
)
EMISSIVE_SHADER_MSG = (
    "Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program."
)
EMISSIVE_SHADER_ENTRIES = frozenset({
    "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.json",
    "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.fsh",
    "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.vsh",
})
DEAD_VANILLA_SOUND_EVENTS = frozenset({
    "item.goat_horn.play",
    "entity.goat.screaming.horn_break",
})
MISSING_SOUND_EVENT_RE = re.compile(r"^Missing sound for event: minecraft:([a-z0-9_./-]+)$")
EMPTY_SOUND_EVENT_RE = re.compile(r"^Unable to play empty soundEvent: minecraft:([a-z0-9_./-]+)$")

LOG_SPECS = (
    ("server-initial", "serverInitialLog", "serverInitialLogSha256", "serverInitialGameLog", "serverInitialGameLogSha256"),
    ("client", "clientLog", "clientLogSha256", "clientGameLog", "clientGameLogSha256"),
    ("server-reopen", "serverReopenLog", "serverReopenLogSha256", "serverReopenGameLog", "serverReopenGameLogSha256"),
)
ALLOWED_LOG_KEYS = (
    "serverInitialLog",
    "clientLog",
    "serverReopenLog",
    "serverInitialGameLog",
    "clientGameLog",
    "serverReopenGameLog",
)


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _is_regular_non_symlink(path: Path) -> bool:
    return path.is_file() and not path.is_symlink()


def _strip_timestamp(line: str) -> str:
    return LOG_TIMESTAMP_RE.sub("", line)


def _load_json(path: Path, label: str, errors: list[str]) -> dict | None:
    if not _is_regular_non_symlink(path):
        errors.append(f"Missing or linked {label}: {path}")
        return None
    try:
        data = json.loads(path.read_text(encoding="utf-8-sig"))
        if not isinstance(data, dict):
            errors.append(f"{label} must be a JSON object: {path}")
            return None
        return data
    except Exception as exc:
        errors.append(f"Invalid JSON in {label} ({path}): {exc}")
        return None


def _parse_event(line: str, log_kind: str) -> dict[str, str] | None:
    pat = CONSOLE_EVENT_RE if log_kind == "console" else GAME_EVENT_RE
    m = pat.fullmatch(line)
    if not m:
        return None
    return {
        "timestamp": m.group(1),
        "thread": m.group(2),
        "level": m.group(3),
        "logger": m.group(4),
        "message": m.group(5),
    }


def _simple_logger(logger: str) -> str:
    return logger.rstrip("/").split("/")[-1].split(".")[-1]


def _diagnostic_key(line: str, parts: dict[str, str] | None) -> str:
    if parts is None:
        return _strip_timestamp(line)
    return f"{parts['thread']}|{parts['level']}|{_simple_logger(parts['logger'])}|{parts['message']}"


def _is_fatal_line(line: str) -> bool:
    clean = ANSI_RE.sub("", line)
    return bool(DIAG_ERROR_FATAL_RE.search(clean)) or any(p.search(clean) for p in LOG_FATAL_PATTERNS)


def _is_warning_line(line: str) -> bool:
    clean = ANSI_RE.sub("", line)
    return bool(DIAG_WARN_RE.search(clean))


def _detect_line_severity(clean_line: str, datapack_pats: list[re.Pattern[str]]) -> str | None:
    """Stage 1: independently detect severity before any environment notice classification."""
    if _is_fatal_line(clean_line) or any(p.search(clean_line) for p in datapack_pats):
        return "fatal"
    if _is_warning_line(clean_line):
        return "warning"
    return None


def _read_strict_lines(path: Path, label: str, errors: list[str]) -> list[str] | None:
    if not _is_regular_non_symlink(path):
        errors.append(f"Missing or linked {label}: {path}")
        return None
    try:
        return path.read_bytes().decode("utf-8-sig").splitlines()
    except UnicodeDecodeError as exc:
        errors.append(f"Invalid UTF-8 in {label} ({path}): {exc}")
        return None


def _verify_log_file(
    manifest: dict,
    path_key: str,
    sha_key: str,
    label: str,
    errors: list[str],
) -> tuple[Path | None, list[str] | None]:
    raw_path = manifest.get(path_key)
    if not isinstance(raw_path, str) or not raw_path.strip():
        errors.append(f"Missing {path_key} in run-manifest.json")
        return None, None
    path = Path(raw_path)
    lines = _read_strict_lines(path, label, errors)
    if lines is None:
        return path, None
    expected_sha = manifest.get(sha_key)
    if not isinstance(expected_sha, str) or not re.fullmatch(r"[0-9a-f]{64}", expected_sha):
        errors.append(f"Missing or invalid {sha_key} in run-manifest.json")
    else:
        actual_sha = _sha256(path)
        if actual_sha != expected_sha:
            errors.append(f"{label} SHA-256 mismatch ({sha_key}): expected {expected_sha}, got {actual_sha}")
    return path, lines


def _collect_loaded_mod_jars(run_dir: Path, manifest: dict) -> list[Path]:
    jars: list[Path] = []
    seen: set[Path] = set()
    prod_raw = manifest.get("productionJar")
    if isinstance(prod_raw, str) and prod_raw:
        p = Path(prod_raw)
        if _is_regular_non_symlink(p):
            rp = p.resolve()
            seen.add(rp)
            jars.append(p)
    client_mods = run_dir / "runtime" / "client" / "mods"
    if client_mods.is_dir():
        for p in sorted(client_mods.glob("*.jar")):
            if p.name == "target-userdev.jar" or not _is_regular_non_symlink(p):
                continue
            rp = p.resolve()
            if rp not in seen:
                seen.add(rp)
                jars.append(p)
    return jars


def _jars_override_emissive_shader(jars: list[Path]) -> bool:
    for jar in jars:
        try:
            with zipfile.ZipFile(jar, "r") as zf:
                if any(name in EMISSIVE_SHADER_ENTRIES for name in zf.namelist()):
                    return True
        except Exception:
            return True
    return False


def _load_verified_vanilla_emissive_shader(manifest: dict, mod_jars: list[Path]) -> tuple[dict | None, str | None]:
    if _jars_override_emissive_shader(mod_jars):
        return None, "loaded mod JAR overrides emissive shader or could not be inspected"
    assets_raw = manifest.get("assetsDir")
    if not isinstance(assets_raw, str) or not assets_raw.strip():
        return None, "missing assetsDir for emissive shader evidence"
    fg_root = Path(assets_raw).parent
    candidate_jars = (
        fg_root / "minecraft_repo" / "versions" / PINNED_MC_VERSION / "client.jar",
        fg_root / "minecraft_repo" / "versions" / PINNED_MC_VERSION / "client-extra.jar",
        fg_root / "minecraft_user_repo" / "net" / "minecraftforge" / "forge"
        / f"{PINNED_FORGE_VERSION}_mapped_official_{PINNED_MC_VERSION}" / "client-extra.jar",
    )
    for cj in candidate_jars:
        if not _is_regular_non_symlink(cj):
            continue
        expected_jar_sha = PINNED_EMISSIVE_SHADER_JARS.get(cj.name)
        actual_jar_sha = _sha256(cj)
        if expected_jar_sha is None or actual_jar_sha != expected_jar_sha:
            return None, f"pinned MC {PINNED_MC_VERSION} {cj.name} SHA-256 mismatch"
        try:
            with zipfile.ZipFile(cj, "r") as zf:
                names = set(zf.namelist())
                for entry, exp_sha in PINNED_EMISSIVE_SHADER_FILES.items():
                    if entry not in names:
                        return None, f"missing {entry} in {cj.name}"
                    if _sha256_bytes(zf.read(entry)) != exp_sha:
                        return None, f"shader entry SHA-256 mismatch for {entry} in {cj.name}"
        except Exception as exc:
            return None, f"failed inspecting {cj.name} for emissive shader evidence: {exc}"
        return {
            "jarName": cj.name,
            "jarSha256": actual_jar_sha,
            "shaderFilesSha256": dict(PINNED_EMISSIVE_SHADER_FILES),
        }, None
    return None, f"pinned MC {PINNED_MC_VERSION} client.jar/client-extra.jar not found for emissive shader evidence"


def _load_verified_vanilla_sounds(manifest: dict, mod_jars: list[Path]) -> tuple[dict | None, str | None]:
    assets_raw = manifest.get("assetsDir")
    asset_index = str(manifest.get("assetIndex", ""))
    if not isinstance(assets_raw, str) or not assets_raw.strip() or asset_index != PINNED_ASSET_INDEX:
        return None, "missing or non-pinned assetsDir/assetIndex for 1.20.1"
    assets_root = Path(assets_raw)
    if not assets_root.is_dir():
        return None, f"assetsDir missing: {assets_root}"
    index_path = assets_root / "indexes" / f"{PINNED_ASSET_INDEX}.json"
    if not _is_regular_non_symlink(index_path):
        return None, f"missing asset index: {index_path}"
    index_bytes = index_path.read_bytes()
    if len(index_bytes) != PINNED_ASSET_INDEX_SIZE or _sha256_bytes(index_bytes) != PINNED_ASSET_INDEX_SHA256:
        return None, "pinned 5 asset index size/SHA-256 mismatch"
    try:
        index_obj = json.loads(index_bytes.decode("utf-8"))
        sound_hash = index_obj["objects"]["minecraft/sounds.json"]["hash"]
    except Exception as exc:
        return None, f"invalid asset index JSON: {exc}"
    if sound_hash != PINNED_SOUNDS_OBJECT_SHA1:
        return None, f"pinned minecraft/sounds.json object mismatch: {sound_hash}"
    sounds_path = assets_root / "objects" / sound_hash[:2] / sound_hash
    if not _is_regular_non_symlink(sounds_path):
        return None, f"missing sounds.json object: {sounds_path}"
    sounds_bytes = sounds_path.read_bytes()
    if (
        len(sounds_bytes) != PINNED_SOUNDS_SIZE
        or hashlib.sha1(sounds_bytes).hexdigest() != PINNED_SOUNDS_OBJECT_SHA1
        or _sha256_bytes(sounds_bytes) != PINNED_SOUNDS_SHA256
    ):
        return None, "pinned minecraft/sounds.json size/SHA-1/SHA-256 mismatch"
    try:
        definitions = json.loads(sounds_bytes.decode("utf-8"))
    except Exception as exc:
        return None, f"invalid vanilla sounds.json: {exc}"
    if any(ev in definitions for ev in DEAD_VANILLA_SOUND_EVENTS):
        return None, "vanilla sounds.json unexpectedly defines dead goat_horn event"
    empty_events = {
        k for k, v in definitions.items()
        if isinstance(v, dict) and v.get("sounds") == []
    }
    overridden_events: set[str] = set()
    for jar in mod_jars:
        try:
            with zipfile.ZipFile(jar, "r") as zf:
                for entry in zf.namelist():
                    if entry == "assets/minecraft/sounds.json":
                        mod_defs = json.loads(zf.read(entry).decode("utf-8-sig"))
                        if isinstance(mod_defs, dict):
                            overridden_events.update(str(k) for k in mod_defs.keys())
        except Exception as exc:
            return None, f"failed inspecting mod sounds.json in {jar.name}: {exc}"
    return {
        "indexSha256": PINNED_ASSET_INDEX_SHA256,
        "soundsObjectSha1": PINNED_SOUNDS_OBJECT_SHA1,
        "soundsSha256": PINNED_SOUNDS_SHA256,
        "emptyEvents": empty_events,
        "overriddenEvents": overridden_events,
    }, None


def _server_properties_is_offline(run_dir: Path, fallback_dir: Path | None = None) -> bool:
    candidates = [run_dir / "runtime" / "server" / "server.properties"]
    if fallback_dir is not None and fallback_dir.resolve() != run_dir.resolve():
        candidates.append(fallback_dir / "runtime" / "server" / "server.properties")
    for props in candidates:
        if not _is_regular_non_symlink(props):
            continue
        try:
            for line in props.read_text(encoding="utf-8", errors="replace").splitlines():
                if line.strip() == "online-mode=false":
                    return True
            return False
        except Exception:
            return False
    return True


def _forge_config_header_indices(lines: list[str], log_kind: str, lane: str) -> set[int]:
    if lane not in ("server-initial", "client"):
        return set()
    expected_logger = "ne.mi.co.ForgeConfigSpec/CORE" if log_kind == "console" else "net.minecraftforge.common.ForgeConfigSpec/CORE"
    allowed_headers: set[int] = set()
    for i, line in enumerate(lines):
        parts = _parse_event(ANSI_RE.sub("", line), log_kind)
        if parts is None or parts["level"] != "WARN" or parts["logger"] != expected_logger:
            continue
        if not FORGE_CFG_THREAD_RE.fullmatch(parts["thread"]):
            continue
        m = FORGE_CFG_HEADER_RE.fullmatch(parts["message"].rstrip())
        if not m or m.group(1).lower() == "fml.toml":
            continue
        null_count = 0
        bad_count = 0
        for j in range(i + 1, len(lines)):
            nxt = _parse_event(ANSI_RE.sub("", lines[j]), log_kind)
            if nxt is None or nxt["thread"] != parts["thread"] or nxt["logger"] != expected_logger:
                continue
            if nxt["level"] in ("ERROR", "FATAL"):
                bad_count += 1
                break
            if nxt["level"] != "WARN":
                continue
            msg = nxt["message"].rstrip()
            if FORGE_CFG_HEADER_RE.fullmatch(msg):
                break
            if FORGE_CFG_NULL_DEFAULT_RE.fullmatch(msg):
                null_count += 1
            else:
                bad_count += 1
                break
        if null_count > 0 and bad_count == 0:
            allowed_headers.add(i)
    return allowed_headers


def _classify_allowed_noise(
    *,
    lane: str,
    log_kind: str,
    line_index: int,
    raw_line: str,
    parts: dict[str, str] | None,
    allowed_cfg_headers: set[int],
    offline_ok: bool,
) -> tuple[str | None, str | None]:
    # Stage 2: only exact non-functional environment notices may pass after Stage 1 severity detection.
    if log_kind == "console" and LOG4J_NON_TTY_RE.fullmatch(raw_line.rstrip()):
        return (
            "log4j-non-tty-terminal-notice",
            "Log4j2 TerminalConsoleAppender non-TTY redirected stdout notice.",
        )
    if parts is None or parts["level"] != "WARN":
        return None, None
    thread = parts["thread"]
    logger = parts["logger"]
    msg = parts["message"].rstrip()

    # 1. Exact vanilla server overload notice
    if (
        lane in ("server-initial", "server-reopen", "gametest")
        and thread == "Server thread"
        and (
            (log_kind == "console" and logger == "minecraft/MinecraftServer")
            or (log_kind == "game" and logger == "net.minecraft.server.MinecraftServer/")
        )
        and OVERLOAD_MESSAGE_RE.fullmatch(msg)
    ):
        return "vanilla-server-overload", "Exact vanilla MinecraftServer scheduling overload warning."

    # 2. Isolated offline server mode notices
    if (
        lane in ("server-initial", "server-reopen")
        and offline_ok
        and thread == "Server thread"
        and (
            (log_kind == "console" and logger == "minecraft/DedicatedServer")
            or (log_kind == "game" and logger == "net.minecraft.server.dedicated.DedicatedServer/")
        )
        and msg in OFFLINE_MESSAGES
    ):
        return "isolated-offline-server-mode", "Expected offline-mode warning for isolated local server."

    # 3. Forge userdev bootstrap language-provider JARs missing mods.toml
    if (
        thread == "main"
        and (
            (log_kind == "console" and logger == "ne.mi.fm.lo.mo.ModFileParser/LOADING")
            or (log_kind == "game" and logger == "net.minecraftforge.fml.loading.moddiscovery.ModFileParser/LOADING")
        )
        and LANG_PROVIDER_MSG_RE.fullmatch(msg)
    ):
        return "forge-userdev-language-provider-no-mods-toml", f"Pinned Forge {PINNED_FORGE_VERSION} userdev language provider JAR."

    # 4. Forge userdev union pack schema notice
    expected_union_thread = "Render thread" if lane == "client" else "main"
    if (
        thread == expected_union_thread
        and (
            (log_kind == "console" and logger == "minecraft/VanillaPackResourcesBuilder")
            or (log_kind == "game" and logger == "net.minecraft.server.packs.VanillaPackResourcesBuilder/")
        )
        and UNION_PACK_MSG_RE.fullmatch(msg)
    ):
        return "forge-userdev-union-pack-schema", f"Pinned Forge {PINNED_FORGE_VERSION} userdev union URL notice."

    # 5. First-boot empty ForgeConfigSpec defaults (never server-reopen, never fml.toml, never non-null)
    if (
        lane in ("server-initial", "client")
        and FORGE_CFG_THREAD_RE.fullmatch(thread)
        and (
            (log_kind == "console" and logger == "ne.mi.co.ForgeConfigSpec/CORE")
            or (log_kind == "game" and logger == "net.minecraftforge.common.ForgeConfigSpec/CORE")
        )
    ):
        if line_index in allowed_cfg_headers or FORGE_CFG_NULL_DEFAULT_RE.fullmatch(msg):
            return "forge-first-boot-empty-config-default", "First-boot ForgeConfigSpec default population from null."

    return None, None


def _vanilla_functional_attribution(
    lane: str,
    parts: dict[str, str] | None,
    vanilla_sounds: dict | None,
    shader_evidence: dict | None,
    log_kind: str,
) -> dict | None:
    if lane != "client" or parts is None or parts["level"] != "WARN" or parts["thread"] != "Render thread":
        return None
    msg = parts["message"].rstrip()
    expected_sound_logger = "minecraft/SoundEngine" if log_kind == "console" else "net.minecraft.client.sounds.SoundEngine/"
    if parts["logger"] == expected_sound_logger and vanilla_sounds is not None:
        m_miss = MISSING_SOUND_EVENT_RE.fullmatch(msg)
        if m_miss:
            ev = m_miss.group(1)
            if ev in DEAD_VANILLA_SOUND_EVENTS and ev not in vanilla_sounds["overriddenEvents"]:
                return {
                    "kind": "vanilla-missing-sound-event",
                    "category": "vanilla",
                    "event": f"minecraft:{ev}",
                    "assetIndex": PINNED_ASSET_INDEX,
                    "assetIndexSha256": vanilla_sounds["indexSha256"],
                    "soundsObjectSha1": vanilla_sounds["soundsObjectSha1"],
                    "soundsSha256": vanilla_sounds["soundsSha256"],
                    "attributionOnly": True,
                    "blocksAcceptance": True,
                }
        m_empty = EMPTY_SOUND_EVENT_RE.fullmatch(msg)
        if m_empty:
            ev = m_empty.group(1)
            if ev in vanilla_sounds["emptyEvents"] and ev not in vanilla_sounds["overriddenEvents"]:
                return {
                    "kind": "vanilla-empty-sound-event",
                    "category": "vanilla",
                    "event": f"minecraft:{ev}",
                    "assetIndex": PINNED_ASSET_INDEX,
                    "assetIndexSha256": vanilla_sounds["indexSha256"],
                    "soundsObjectSha1": vanilla_sounds["soundsObjectSha1"],
                    "soundsSha256": vanilla_sounds["soundsSha256"],
                    "attributionOnly": True,
                    "blocksAcceptance": True,
                }
    expected_shader_logger = "minecraft/ShaderInstance" if log_kind == "console" else "net.minecraft.client.renderer.ShaderInstance/"
    if parts["logger"] == expected_shader_logger and shader_evidence is not None and msg == EMISSIVE_SHADER_MSG:
        return {
            "kind": "vanilla-emissive-shader-sampler2",
            "category": "vanilla",
            "shader": "rendertype_entity_translucent_emissive",
            "jarName": shader_evidence["jarName"],
            "jarSha256": shader_evidence["jarSha256"],
            "shaderFilesSha256": shader_evidence["shaderFilesSha256"],
            "attributionOnly": True,
            "blocksAcceptance": True,
        }
    return None


def _vanilla_key(v_attr: dict) -> tuple[str, str]:
    return (str(v_attr["kind"]), str(v_attr.get("event") or v_attr.get("shader") or ""))


def _load_and_verify_vanilla_control(
    control_dir: Path,
    target_manifest: dict,
    errors: list[str],
) -> tuple[dict[tuple[tuple[str, str], str], int] | None, dict | None]:
    ctrl_manifest_path = control_dir / "run-manifest.json"
    ctrl_manifest = _load_json(ctrl_manifest_path, "vanilla control run-manifest.json", errors)
    if ctrl_manifest is None:
        return None, None
    ctrl_errors: list[str] = []
    if ctrl_manifest.get("vanillaControl") is not True:
        ctrl_errors.append("Vanilla control manifest must set vanillaControl == true")
    for field in ("productionJar", "modporterJar", "modporterJarSha256"):
        if ctrl_manifest.get(field) is not None:
            ctrl_errors.append(f"Vanilla control must have {field} == null (got {ctrl_manifest.get(field)!r})")
    if ctrl_manifest.get("extraModPayloads"):
        ctrl_errors.append("Vanilla control must not load extra mods")
    for key in ("buildExit", "serverInitialExit", "clientExit", "serverReopenExit"):
        if ctrl_manifest.get(key) != 0:
            ctrl_errors.append(f"Vanilla control non-zero {key}: {ctrl_manifest.get(key)}")
    if str(ctrl_manifest.get("assetIndex", "")) != PINNED_ASSET_INDEX:
        ctrl_errors.append(f"Vanilla control assetIndex mismatch: expected {PINNED_ASSET_INDEX}, got {ctrl_manifest.get('assetIndex')!r}")
    tgt_assets = target_manifest.get("assetsDir")
    ctrl_assets = ctrl_manifest.get("assetsDir")
    if tgt_assets and ctrl_assets and Path(str(tgt_assets)).resolve() != Path(str(ctrl_assets)).resolve():
        ctrl_errors.append("Vanilla control assetsDir does not match target run assetsDir")

    ctrl_srv_init = _load_json(Path(str(ctrl_manifest.get("serverInitialReceipt", ""))), "vanilla control server-initial-receipt.json", ctrl_errors)
    ctrl_srv_reopen = _load_json(Path(str(ctrl_manifest.get("serverReopenReceipt", ""))), "vanilla control server-reopen-receipt.json", ctrl_errors)
    ctrl_cli = _load_json(Path(str(ctrl_manifest.get("clientReceipt", ""))), "vanilla control client-receipt.json", ctrl_errors)
    ctrl_iso = _load_json(Path(str(ctrl_manifest.get("isolationReceipt", ""))), "vanilla control desktop-isolation.json", ctrl_errors)
    for rec, phase in ((ctrl_srv_init, "server-initial"), (ctrl_srv_reopen, "server-reopen"), (ctrl_cli, "client")):
        if rec is not None and (rec.get("phase") != phase or rec.get("passed") is not True or rec.get("failures")):
            ctrl_errors.append(f"Vanilla control {phase} receipt failed or invalid")
    if ctrl_srv_init is not None:
        if ctrl_srv_init.get("clientJoined") is not True:
            ctrl_errors.append("Vanilla control server-initial did not observe client join")
        if ctrl_srv_init.get("loadedTargetModIds"):
            ctrl_errors.append(f"Vanilla control server loaded unexpected target mods: {ctrl_srv_init.get('loadedTargetModIds')}")
    if ctrl_cli is not None:
        if ctrl_cli.get("loadedTargetModIds"):
            ctrl_errors.append(f"Vanilla control client loaded unexpected target mods: {ctrl_cli.get('loadedTargetModIds')}")
        if int(ctrl_cli.get("screenshotWidth", 0)) <= 0 or int(ctrl_cli.get("screenshotHeight", 0)) <= 0 or int(ctrl_cli.get("screenshotDistinctPixels", 0)) < 4:
            ctrl_errors.append("Vanilla control screenshot invalid or too uniform")
    if ctrl_iso is not None:
        if ctrl_iso.get("active") is not True or ctrl_iso.get("windowHintsApplied") is not True or ctrl_iso.get("createWindowIntercepted") is not True:
            ctrl_errors.append("Vanilla control desktop isolation incomplete")
    ctrl_shot = Path(str(ctrl_manifest.get("screenshotPath", "")))
    if not _is_regular_non_symlink(ctrl_shot):
        ctrl_errors.append(f"Missing vanilla control screenshot PNG: {ctrl_shot}")
    else:
        sdata = ctrl_shot.read_bytes()
        if not sdata.startswith(PNG_MAGIC) or len(sdata) < 128:
            ctrl_errors.append("Invalid or tiny vanilla control screenshot PNG")

    ctrl_vanilla_sounds, vs_err = _load_verified_vanilla_sounds(ctrl_manifest, [])
    if ctrl_vanilla_sounds is None:
        ctrl_errors.append(f"Vanilla control sound evidence failed: {vs_err}")
    ctrl_shader_ev, sh_err = _load_verified_vanilla_emissive_shader(ctrl_manifest, [])
    if ctrl_shader_ev is None:
        ctrl_errors.append(f"Vanilla control shader evidence failed: {sh_err}")
    ctrl_offline = _server_properties_is_offline(control_dir)

    if (control_dir / "target-userdev.jar").exists():
        ctrl_errors.append("Vanilla control must not contain target-userdev.jar")
    for side in ("server", "client"):
        s_mods = control_dir / "runtime" / side / "mods"
        if s_mods.is_dir():
            jars = sorted(p.name for p in s_mods.glob("*.jar"))
            if jars:
                ctrl_errors.append(f"Vanilla control runtime/{side}/mods must be empty (found {jars})")
    _check_artifact_colocation(
        ctrl_manifest,
        (
            "serverInitialReceipt", "serverReopenReceipt", "clientReceipt", "isolationReceipt", "screenshotPath",
            *ALLOWED_LOG_KEYS,
        ),
        "Vanilla control",
        ctrl_errors,
    )
    ctrl_log_hashes: dict[str, str | None] = {}
    ctrl_log_lines: dict[str, list[str] | None] = {}
    ctrl_counts: Counter[tuple[tuple[str, str], str]] = Counter()
    for lane, c_key, c_sha_key, g_key, g_sha_key in LOG_SPECS:
        _, c_lines = _verify_log_file(ctrl_manifest, c_key, c_sha_key, f"vanilla control {c_key}", ctrl_errors)
        _, g_lines = _verify_log_file(ctrl_manifest, g_key, g_sha_key, f"vanilla control {g_key}", ctrl_errors)
        ctrl_log_lines[c_key] = c_lines
        ctrl_log_lines[g_key] = g_lines
        ctrl_log_hashes[c_key] = ctrl_manifest.get(c_sha_key)
        ctrl_log_hashes[g_key] = ctrl_manifest.get(g_sha_key)
        if c_lines is None or g_lines is None:
            continue
        c_cfg = _forge_config_header_indices(c_lines, "console", lane)
        g_cfg = _forge_config_header_indices(g_lines, "game", lane)
        for log_kind, log_key, lines, cfg_headers in (
            ("console", c_key, c_lines, c_cfg),
            ("game", g_key, g_lines, g_cfg),
        ):
            for idx, line in enumerate(lines):
                clean = ANSI_RE.sub("", line)
                sev = _detect_line_severity(clean, [])
                if sev is None:
                    continue
                parts = _parse_event(clean, log_kind)
                if sev == "warning":
                    cond_id, _ = _classify_allowed_noise(
                        lane=lane,
                        log_kind=log_kind,
                        line_index=idx,
                        raw_line=clean,
                        parts=parts,
                        allowed_cfg_headers=cfg_headers,
                        offline_ok=ctrl_offline,
                    )
                    if cond_id is not None:
                        continue
                    v_attr = _vanilla_functional_attribution(lane, parts, ctrl_vanilla_sounds, ctrl_shader_ev, log_kind)
                    if v_attr is not None:
                        ctrl_counts[(_vanilla_key(v_attr), log_kind)] += 1
                        continue
                ctrl_errors.append(f"Vanilla control unexpected {sev} at {log_key}:{idx + 1}: {clean.strip()[:220]}")

    _verify_raw_log_lifecycle(
        PINNED_MC_VERSION,
        ctrl_manifest,
        ctrl_log_lines,
        verify_client_reopen=False,
        label_prefix="Vanilla control ",
        errors=ctrl_errors,
    )
    for (vkey, _lk) in sorted({(vk, "console") for vk, _ in ctrl_counts.keys()}):
        c_n = ctrl_counts.get((vkey, "console"), 0)
        g_n = ctrl_counts.get((vkey, "game"), 0)
        if c_n != g_n:
            ctrl_errors.append(f"Vanilla control console/game count mismatch for {vkey}: console={c_n}, game={g_n}")

    if ctrl_errors:
        errors.extend(ctrl_errors)
        return None, None

    summary = {
        "controlDir": str(control_dir),
        "manifestPath": str(ctrl_manifest_path),
        "manifestSha256": _sha256(ctrl_manifest_path),
        "assetIndex": PINNED_ASSET_INDEX,
        "logSha256": ctrl_log_hashes,
        "counts": {
            f"{vk[0]}:{vk[1]}": {
                "console": ctrl_counts.get((vk, "console"), 0),
                "game": ctrl_counts.get((vk, "game"), 0),
            }
            for vk in sorted({k[0] for k in ctrl_counts.keys()})
        },
    }
    return dict(ctrl_counts), summary


VALID_MC_PATH_RE = re.compile(r"^[a-z0-9_./-]+$")
VALID_MC_NAMESPACE_RE = re.compile(r"^[a-z0-9_.-]+$")
WORKER_MAIN_THREAD_RE = re.compile(r"^Worker-Main-\d+$")
MODLOADING_WORKER_THREAD_RE = re.compile(r"^modloading-worker-\d+$")
INVALID_PACK_PATH_DOC_SUFFIXES = (".txt", ".md")


def _normalize_worker_thread(thread: str) -> str:
    if WORKER_MAIN_THREAD_RE.fullmatch(thread):
        return "Worker-Main-*"
    if MODLOADING_WORKER_THREAD_RE.fullmatch(thread):
        return "modloading-worker-*"
    return thread


def _matches_fatal_pattern(line: str) -> bool:
    return any(p.search(line) for p in LOG_FATAL_PATTERNS)


def _is_hex_sha256(val: object) -> bool:
    return isinstance(val, str) and len(val) == 64 and all(c in "0123456789abcdef" for c in val)


def _extract_mod_ids_from_zip(zf: zipfile.ZipFile) -> set[str]:
    mod_ids: set[str] = set()
    names = set(zf.namelist())
    if "META-INF/mods.toml" in names:
        raw = zf.read("META-INF/mods.toml").decode("utf-8-sig")
        data = tomllib.loads(raw)
        for mod in data.get("mods", []) or []:
            if isinstance(mod, dict) and mod.get("modId"):
                mod_ids.add(str(mod["modId"]))
    if "META-INF/jarjar/metadata.json" in names:
        meta = json.loads(zf.read("META-INF/jarjar/metadata.json").decode("utf-8-sig"))
        for entry in meta.get("jars", []) or []:
            if not isinstance(entry, dict):
                continue
            nested_path = entry.get("path")
            if isinstance(nested_path, str) and nested_path in names:
                with zipfile.ZipFile(io.BytesIO(zf.read(nested_path)), "r") as nested_zf:
                    mod_ids.update(_extract_mod_ids_from_zip(nested_zf))
    return mod_ids


def _extract_jar_mod_ids(jar_path: Path) -> set[str]:
    with zipfile.ZipFile(jar_path, "r") as zf:
        return _extract_mod_ids_from_zip(zf)


_JVM_FIXED_OP_LEN: dict[int, int] = {
    **{op: 1 for op in (
        0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08,
        0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F,
        *range(0x1A, 0x36), *range(0x3B, 0x84), *range(0x85, 0x99),
        *range(0xAC, 0xB2), 0xBE, 0xBF, 0xC2, 0xC3,
    )},
    **{op: 2 for op in (0x10, 0x12, 0x15, 0x16, 0x17, 0x18, 0x19, 0x36, 0x37, 0x38, 0x39, 0x3A, 0xA9, 0xBC)},
    **{op: 3 for op in (
        0x11, 0x13, 0x14, 0x84,
        *range(0x99, 0xA9),
        0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xB7, 0xB8, 0xBB, 0xBD, 0xC0, 0xC1, 0xC6, 0xC7,
    )},
    0xC5: 4,
    0xB9: 5,
    0xBA: 5,
    0xC8: 5,
    0xC9: 5,
}


def _parse_classfile_cp_and_methods(data: bytes) -> tuple[str, list[object], dict[tuple[str, str], bytes]]:
    if len(data) < 10 or struct.unpack_from(">I", data, 0)[0] != 0xCAFEBABE:
        raise ValueError("Invalid JVM class magic")
    off = 8
    cp_count = struct.unpack_from(">H", data, off)[0]
    off += 2
    cp: list[object] = [None] * cp_count
    idx = 1
    while idx < cp_count:
        tag = data[off]
        off += 1
        if tag == 1:
            ln = struct.unpack_from(">H", data, off)[0]
            off += 2
            cp[idx] = ("Utf8", data[off:off + ln].decode("utf-8", errors="surrogateescape"))
            off += ln
        elif tag in (3, 4):
            off += 4
            cp[idx] = ("Const4", None)
        elif tag in (5, 6):
            off += 8
            cp[idx] = ("Const8", None)
            idx += 1
        elif tag in (7, 8, 16, 19, 20):
            ref = struct.unpack_from(">H", data, off)[0]
            off += 2
            cp[idx] = (tag, ref)
        elif tag in (9, 10, 11, 12, 17, 18):
            a, b = struct.unpack_from(">HH", data, off)
            off += 4
            cp[idx] = (tag, a, b)
        elif tag == 15:
            kind = data[off]
            ref = struct.unpack_from(">H", data, off + 1)[0]
            off += 3
            cp[idx] = (15, kind, ref)
        else:
            raise ValueError(f"Unsupported constant pool tag: {tag}")
        idx += 1

    def _cp_utf8(i: int) -> str:
        ent = cp[i]
        if not isinstance(ent, tuple) or ent[0] != "Utf8":
            raise ValueError(f"Constant pool index {i} is not Utf8")
        return str(ent[1])

    _access, this_idx, _super_idx, iface_count = struct.unpack_from(">HHHH", data, off)
    off += 8 + 2 * iface_count
    this_ent = cp[this_idx]
    if not isinstance(this_ent, tuple) or this_ent[0] != 7:
        raise ValueError("this_class is not CONSTANT_Class")
    this_class = _cp_utf8(int(this_ent[1]))

    fields_count = struct.unpack_from(">H", data, off)[0]
    off += 2
    for _ in range(fields_count):
        attr_count = struct.unpack_from(">H", data, off + 6)[0]
        off += 8
        for _ in range(attr_count):
            attr_len = struct.unpack_from(">I", data, off + 2)[0]
            off += 6 + attr_len

    methods: dict[tuple[str, str], bytes] = {}
    methods_count = struct.unpack_from(">H", data, off)[0]
    off += 2
    for _ in range(methods_count):
        _m_acc, name_idx, desc_idx, attr_count = struct.unpack_from(">HHHH", data, off)
        off += 8
        m_name = _cp_utf8(name_idx)
        m_desc = _cp_utf8(desc_idx)
        for _ in range(attr_count):
            a_name_idx = struct.unpack_from(">H", data, off)[0]
            a_len = struct.unpack_from(">I", data, off + 2)[0]
            a_start = off + 6
            off = a_start + a_len
            if _cp_utf8(a_name_idx) == "Code":
                code_len = struct.unpack_from(">I", data, a_start + 4)[0]
                code_start = a_start + 8
                if code_start + code_len > off:
                    raise ValueError(f"Truncated Code attribute in {this_class}.{m_name}")
                methods[(m_name, m_desc)] = data[code_start:code_start + code_len]
    return this_class, cp, methods


def _cp_resolve_string(cp: list[object], idx: int) -> str | None:
    if idx <= 0 or idx >= len(cp):
        return None
    ent = cp[idx]
    if isinstance(ent, tuple) and ent[0] == 8:
        u = cp[int(ent[1])]
        if isinstance(u, tuple) and u[0] == "Utf8":
            return str(u[1])
    return None


def _cp_resolve_member_ref(cp: list[object], idx: int, expected_tag: int) -> tuple[str, str, str] | None:
    if idx <= 0 or idx >= len(cp):
        return None
    ent = cp[idx]
    if not isinstance(ent, tuple) or ent[0] != expected_tag:
        return None
    cls_ent = cp[int(ent[1])]
    nat_ent = cp[int(ent[2])]
    if not isinstance(cls_ent, tuple) or cls_ent[0] != 7:
        return None
    if not isinstance(nat_ent, tuple) or nat_ent[0] != 12:
        return None
    c_u = cp[int(cls_ent[1])]
    n_u = cp[int(nat_ent[1])]
    d_u = cp[int(nat_ent[2])]
    if not (isinstance(c_u, tuple) and isinstance(n_u, tuple) and isinstance(d_u, tuple)):
        return None
    if c_u[0] != "Utf8" or n_u[0] != "Utf8" or d_u[0] != "Utf8":
        return None
    return (str(c_u[1]), str(n_u[1]), str(d_u[1]))


def _walk_code_cp_refs(code: bytes) -> list[tuple[int, int]]:
    refs: list[tuple[int, int]] = []
    pos = 0
    ln = len(code)
    while pos < ln:
        op = code[pos]
        step = _JVM_FIXED_OP_LEN.get(op)
        if step is None or pos + step > ln:
            raise ValueError(f"Unsupported or truncated JVM opcode 0x{op:02x} at pc={pos}")
        if op == 0x12:
            refs.append((op, code[pos + 1]))
        elif op in (0x13, 0xB2, 0xB6, 0xB7, 0xB8, 0xB9):
            refs.append((op, struct.unpack_from(">H", code, pos + 1)[0]))
        pos += step
    return refs


def _extract_verified_dep_config_reload_fatal_notices(jar_path: Path) -> list[dict]:
    notices: list[dict] = []
    if not _is_regular_non_symlink(jar_path):
        return notices
    try:
        with zipfile.ZipFile(jar_path, "r") as zf:
            mod_ids = _extract_mod_ids_from_zip(zf)
            if "theoneprobe" not in mod_ids:
                return notices
            names = set(zf.namelist())
            cfg_reload_entry = "mcjty/theoneprobe/config/ConfigReload.class"
            main_entry = "mcjty/theoneprobe/TheOneProbe.class"
            if cfg_reload_entry not in names or main_entry not in names:
                return notices
            cfg_cls, cfg_cp, cfg_methods = _parse_classfile_cp_and_methods(zf.read(cfg_reload_entry))
            if cfg_cls != "mcjty/theoneprobe/config/ConfigReload":
                return notices
            on_change = cfg_methods.get(
                ("onFileChange", "(Lnet/minecraftforge/fml/event/config/ModConfigEvent$Reloading;)V")
            )
            if on_change is None:
                return notices
            refs = _walk_code_cp_refs(on_change)
            has_logger = False
            has_marker = False
            has_fmt = False
            has_modid = False
            has_fatal_call = False
            for op, cp_idx in refs:
                if op == 0xB2:
                    mref = _cp_resolve_member_ref(cfg_cp, cp_idx, 9)
                    if mref == ("mcjty/theoneprobe/TheOneProbe", "logger", "Lorg/apache/logging/log4j/Logger;"):
                        has_logger = True
                    elif mref == ("net/minecraftforge/fml/Logging", "CORE", "Lorg/apache/logging/log4j/Marker;"):
                        has_marker = True
                elif op in (0x12, 0x13):
                    sval = _cp_resolve_string(cfg_cp, cp_idx)
                    if sval == "{} config just got changed on the file system!":
                        has_fmt = True
                    elif sval == "theoneprobe":
                        has_modid = True
                elif op == 0xB9:
                    iref = _cp_resolve_member_ref(cfg_cp, cp_idx, 11)
                    if iref == (
                        "org/apache/logging/log4j/Logger",
                        "fatal",
                        "(Lorg/apache/logging/log4j/Marker;Ljava/lang/String;Ljava/lang/Object;)V",
                    ):
                        has_fatal_call = True
            if not (has_logger and has_marker and has_fmt and has_modid and has_fatal_call):
                return notices

            main_cls, main_cp, main_methods = _parse_classfile_cp_and_methods(zf.read(main_entry))
            if main_cls != "mcjty/theoneprobe/TheOneProbe":
                return notices
            ctor = main_methods.get(("<init>", "()V"))
            if ctor is None:
                return notices
            ctor_refs = _walk_code_cp_refs(ctor)
            cfg_types: list[str] = []
            reg_calls = 0
            for op, cp_idx in ctor_refs:
                if op == 0xB2:
                    mref = _cp_resolve_member_ref(main_cp, cp_idx, 9)
                    if mref is not None and mref[0] == "net/minecraftforge/fml/config/ModConfig$Type" and mref[2] == "Lnet/minecraftforge/fml/config/ModConfig$Type;":
                        cfg_types.append(mref[1])
                elif op == 0xB6:
                    mref = _cp_resolve_member_ref(main_cp, cp_idx, 10)
                    if mref == (
                        "net/minecraftforge/fml/ModLoadingContext",
                        "registerConfig",
                        "(Lnet/minecraftforge/fml/config/ModConfig$Type;Lnet/minecraftforge/fml/config/IConfigSpec;)V",
                    ):
                        reg_calls += 1
            if reg_calls != 2 or sorted(cfg_types) != ["CLIENT", "COMMON"]:
                return notices
            notices.append({
                "id": "dependency-control-config-reload-fatal:mcjty.theoneprobe.config.ConfigReload",
                "consoleLogger": "mc.th.TheOneProbe/CORE",
                "gameLogger": "mcjty.theoneprobe.TheOneProbe/CORE",
                "message": "theoneprobe config just got changed on the file system!",
                "serverConfigCount": 1,
                "clientConfigCount": 2,
                "serverControlCeiling": 4,
                "clientControlCeiling": 8,
                "className": cfg_reload_entry,
                "jarName": jar_path.name,
                "jarSha256": _sha256(jar_path),
                "jarRuntimePayloadSha256": runtime_payload(jar_path),
            })
    except Exception:
        return []
    return notices


def _load_and_verify_dependency_controls(
    control_dirs: list[Path],
    target_manifest: dict,
    target_loaded_mod_ids: set[str],
    errors: list[str],
) -> tuple[dict[tuple[str, str, str, str, str, str], int], dict[tuple[str, str, str], dict], list[dict]]:
    merged_counts: dict[tuple[str, str, str, str, str, str], int] = {}
    merged_fatal_notices: dict[tuple[str, str, str], dict] = {}
    summaries: list[dict] = []
    target_extra_payloads = {
        str(item.get("runtimePayloadSha256"))
        for item in (target_manifest.get("extraModPayloads") or [])
        if isinstance(item, dict) and item.get("runtimePayloadSha256")
    }
    for control_dir in control_dirs:
        ctrl_manifest_path = control_dir / "run-manifest.json"
        ctrl_manifest = _load_json(ctrl_manifest_path, "dependency control run-manifest.json", errors)
        if ctrl_manifest is None:
            continue
        ctrl_errors: list[str] = []
        if ctrl_manifest.get("vanillaControl") is True:
            ctrl_errors.append("Dependency control manifest must not set vanillaControl == true")
        for field in ("productionJar", "modporterJar", "modporterJarSha256"):
            if ctrl_manifest.get(field) is not None:
                ctrl_errors.append(f"Dependency control must have {field} == null (got {ctrl_manifest.get(field)!r})")
        ctrl_extras = ctrl_manifest.get("extraModPayloads") or []
        expected_dep_jars: set[tuple[str, str, str]] = set()
        if not isinstance(ctrl_extras, list) or not ctrl_extras:
            ctrl_errors.append("Dependency control must load at least one extraModPayloads entry")
        else:
            for item in ctrl_extras:
                rps = item.get("runtimePayloadSha256") if isinstance(item, dict) else None
                name = item.get("name") if isinstance(item, dict) else None
                raw_sha = item.get("sha256") if isinstance(item, dict) else None
                if not rps or not name or not raw_sha:
                    ctrl_errors.append("Dependency control extraModPayloads entry missing name/sha256/runtimePayloadSha256")
                else:
                    expected_dep_jars.add((str(name), str(raw_sha), str(rps)))
                    if str(rps) not in target_extra_payloads:
                        ctrl_errors.append(
                            f"Dependency control payload {rps} ({name}) is not present in target run extraModPayloads"
                        )
        declared_dep_mod_ids: set[str] = set()
        jar_proven_fatal_notices: dict[tuple[str, str, str], dict] = {}
        for side in ("server", "client"):
            mods_dir = control_dir / "runtime" / side / "mods"
            if not mods_dir.is_dir():
                ctrl_errors.append(f"Dependency control missing {side} mods directory: {mods_dir}")
                continue
            actual_jars = sorted(p for p in mods_dir.iterdir() if p.is_file() and not p.is_symlink() and p.suffix.lower() == ".jar")
            actual_dep_jars: set[tuple[str, str, str]] = set()
            for jar_p in actual_jars:
                actual_dep_jars.add((jar_p.name, _sha256(jar_p), runtime_payload(jar_p)))
            if expected_dep_jars and actual_dep_jars != expected_dep_jars:
                ctrl_errors.append(
                    f"Dependency control {side} mods JARs mismatch extraModPayloads: "
                    f"actual={sorted(actual_dep_jars)}, expected={sorted(expected_dep_jars)}"
                )
            elif expected_dep_jars and side == "server":
                for jar_p in actual_jars:
                    try:
                        declared_dep_mod_ids.update(_extract_jar_mod_ids(jar_p))
                    except Exception as exc:
                        ctrl_errors.append(f"Dependency control failed parsing mod IDs from {jar_p.name}: {exc}")
                    for fn in _extract_verified_dep_config_reload_fatal_notices(jar_p):
                        jar_proven_fatal_notices[("console", fn["consoleLogger"], fn["message"])] = fn
                        jar_proven_fatal_notices[("game", fn["gameLogger"], fn["message"])] = fn
        if expected_dep_jars and not declared_dep_mod_ids and not any("mods directory" in e or "mismatch" in e for e in ctrl_errors):
            ctrl_errors.append("Dependency control extraModPayloads declared zero mod IDs in META-INF/mods.toml")
        for key in ("buildExit", "serverInitialExit", "clientExit", "serverReopenExit"):
            if ctrl_manifest.get(key) != 0:
                ctrl_errors.append(f"Dependency control non-zero {key}: {ctrl_manifest.get(key)}")
        if str(ctrl_manifest.get("assetIndex", "")) != PINNED_ASSET_INDEX:
            ctrl_errors.append(
                f"Dependency control assetIndex mismatch: expected {PINNED_ASSET_INDEX}, got {ctrl_manifest.get('assetIndex')!r}"
            )
        tgt_assets = target_manifest.get("assetsDir")
        ctrl_assets = ctrl_manifest.get("assetsDir")
        if tgt_assets and ctrl_assets and Path(str(tgt_assets)).resolve() != Path(str(ctrl_assets)).resolve():
            ctrl_errors.append("Dependency control assetsDir does not match target run assetsDir")

        ctrl_srv_init = _load_json(Path(str(ctrl_manifest.get("serverInitialReceipt", ""))), "dependency control server-initial-receipt.json", ctrl_errors)
        ctrl_srv_reopen = _load_json(Path(str(ctrl_manifest.get("serverReopenReceipt", ""))), "dependency control server-reopen-receipt.json", ctrl_errors)
        ctrl_cli = _load_json(Path(str(ctrl_manifest.get("clientReceipt", ""))), "dependency control client-receipt.json", ctrl_errors)
        ctrl_iso = _load_json(Path(str(ctrl_manifest.get("isolationReceipt", ""))), "dependency control desktop-isolation.json", ctrl_errors)
        for rec, phase in ((ctrl_srv_init, "server-initial"), (ctrl_srv_reopen, "server-reopen"), (ctrl_cli, "client")):
            if rec is not None and (rec.get("phase") != phase or rec.get("passed") is not True or rec.get("failures")):
                ctrl_errors.append(f"Dependency control {phase} receipt failed or invalid")
        if ctrl_srv_init is not None:
            if ctrl_srv_init.get("clientJoined") is not True:
                ctrl_errors.append("Dependency control server-initial did not observe client join")
            srv_loaded = set(ctrl_srv_init.get("loadedTargetModIds") or [])
            if not srv_loaded:
                ctrl_errors.append("Dependency control server loaded zero dependency mod IDs")
            elif not (srv_loaded <= declared_dep_mod_ids):
                ctrl_errors.append(
                    f"Dependency control server loaded undeclared mod IDs: {sorted(srv_loaded - declared_dep_mod_ids)}"
                )
            elif srv_loaded & target_loaded_mod_ids:
                ctrl_errors.append(
                    f"Dependency control server loaded target mod IDs: {sorted(srv_loaded & target_loaded_mod_ids)}"
                )
        if ctrl_cli is not None:
            cli_loaded = set(ctrl_cli.get("loadedTargetModIds") or [])
            if not cli_loaded:
                ctrl_errors.append("Dependency control client loaded zero dependency mod IDs")
            elif not (cli_loaded <= declared_dep_mod_ids):
                ctrl_errors.append(
                    f"Dependency control client loaded undeclared mod IDs: {sorted(cli_loaded - declared_dep_mod_ids)}"
                )
            elif cli_loaded & target_loaded_mod_ids:
                ctrl_errors.append(
                    f"Dependency control client loaded target mod IDs: {sorted(cli_loaded & target_loaded_mod_ids)}"
                )
            if int(ctrl_cli.get("screenshotWidth", 0)) <= 0 or int(ctrl_cli.get("screenshotHeight", 0)) <= 0 or int(ctrl_cli.get("screenshotDistinctPixels", 0)) < 4:
                ctrl_errors.append("Dependency control screenshot invalid or too uniform")
        if ctrl_iso is not None:
            if ctrl_iso.get("active") is not True or ctrl_iso.get("windowHintsApplied") is not True or ctrl_iso.get("createWindowIntercepted") is not True:
                ctrl_errors.append("Dependency control desktop isolation incomplete")
        ctrl_shot = Path(str(ctrl_manifest.get("screenshotPath", "")))
        if not _is_regular_non_symlink(ctrl_shot):
            ctrl_errors.append(f"Missing dependency control screenshot PNG: {ctrl_shot}")
        else:
            sdata = ctrl_shot.read_bytes()
            if not sdata.startswith(PNG_MAGIC) or len(sdata) < 128:
                ctrl_errors.append("Invalid or tiny dependency control screenshot PNG")

        ctrl_vanilla_sounds, _ = _load_verified_vanilla_sounds(ctrl_manifest, [])
        ctrl_shader_ev, _ = _load_verified_vanilla_emissive_shader(ctrl_manifest, [])
        ctrl_offline = _server_properties_is_offline(control_dir)

        ctrl_log_specs = list(LOG_SPECS)
        ctrl_want_reopen = (
            ctrl_manifest.get("verifyClientReopen") is True
            or any(k in ctrl_manifest for k in CLIENT_REOPEN_REQUIRED_KEYS)
        )
        if ctrl_want_reopen:
            missing_cr = [k for k in CLIENT_REOPEN_REQUIRED_KEYS if k not in ctrl_manifest]
            if missing_cr:
                ctrl_errors.append(f"Dependency control missing clientReopen manifest keys: {missing_cr}")
            elif ctrl_manifest.get("clientReopenExit") != 0:
                ctrl_errors.append(f"Dependency control non-zero clientReopenExit: {ctrl_manifest.get('clientReopenExit')}")
            if "clientReopenLog" in ctrl_manifest and "clientReopenGameLog" in ctrl_manifest:
                ctrl_log_specs.append(("client", "clientReopenLog", "clientReopenLogSha256", "clientReopenGameLog", "clientReopenGameLogSha256"))

        ctrl_log_cache: dict[str, list[str] | None] = {}
        ctrl_log_hashes: dict[str, str | None] = {}
        raw_counts: Counter[tuple[str, str, str, str, str, str]] = Counter()
        pair_totals: dict[tuple[str, str, str, str], dict[str, int]] = {}
        raw_fatal_counts: Counter[tuple[str, str, str, str, str, str]] = Counter()
        fatal_pair_totals: dict[tuple[str, str, str, str, str], dict[str, int]] = {}
        observed_fatal_side_max: dict[str, dict[str, int]] = {}
        observed_fatal_lane_counts: dict[str, dict[str, int]] = {}
        for lane, c_key, c_sha_key, g_key, g_sha_key in ctrl_log_specs:
            _, c_lines = _verify_log_file(ctrl_manifest, c_key, c_sha_key, f"dependency control {c_key}", ctrl_errors)
            _, g_lines = _verify_log_file(ctrl_manifest, g_key, g_sha_key, f"dependency control {g_key}", ctrl_errors)
            ctrl_log_cache[c_key] = c_lines
            ctrl_log_cache[g_key] = g_lines
            ctrl_log_hashes[c_key] = ctrl_manifest.get(c_sha_key)
            ctrl_log_hashes[g_key] = ctrl_manifest.get(g_sha_key)
            if c_lines is None or g_lines is None:
                continue
            c_cfg = _forge_config_header_indices(c_lines, "console", lane)
            g_cfg = _forge_config_header_indices(g_lines, "game", lane)
            for log_kind, log_key, lines, cfg_headers in (
                ("console", c_key, c_lines, c_cfg),
                ("game", g_key, g_lines, g_cfg),
            ):
                for idx, line in enumerate(lines):
                    clean = ANSI_RE.sub("", line)
                    if _matches_fatal_pattern(clean):
                        ctrl_errors.append(f"Dependency control fatal pattern at {log_key}:{idx + 1}: {clean.strip()[:220]}")
                        continue
                    sev = _detect_line_severity(clean, [])
                    if sev is None:
                        continue
                    parts = _parse_event(clean, log_kind)
                    if sev == "warning":
                        cond_id, _ = _classify_allowed_noise(
                            lane=lane,
                            log_kind=log_kind,
                            line_index=idx,
                            raw_line=clean,
                            parts=parts,
                            allowed_cfg_headers=cfg_headers,
                            offline_ok=ctrl_offline,
                        )
                        if cond_id is not None:
                            continue
                        if _vanilla_functional_attribution(lane, parts, ctrl_vanilla_sounds, ctrl_shader_ev, log_kind) is not None:
                            continue
                        if parts is not None:
                            norm_thread = _normalize_worker_thread(parts["thread"])
                            msg = parts["message"].rstrip()
                            dkey = (lane, log_kind, norm_thread, parts["level"], parts["logger"], msg)
                            raw_counts[dkey] += 1
                            pkey = (lane, norm_thread, parts["level"], msg)
                            pair_totals.setdefault(pkey, {"console": 0, "game": 0})[log_kind] += 1
                            continue
                    if (
                        sev == "fatal"
                        and parts is not None
                        and parts["level"] == "FATAL"
                        and CONFIG_WATCHER_THREAD_RE.fullmatch(parts["thread"])
                    ):
                        msg = parts["message"].rstrip()
                        fmeta = jar_proven_fatal_notices.get((log_kind, parts["logger"], msg))
                        if fmeta is not None:
                            fkey = (lane, log_kind, "Thread-*", "FATAL", parts["logger"], msg)
                            raw_fatal_counts[fkey] += 1
                            fpkey = (c_key, lane, "Thread-*", "FATAL", msg)
                            fatal_pair_totals.setdefault(fpkey, {
                                "console": 0,
                                "game": 0,
                                "id": fmeta["id"],
                                "serverControlCeiling": fmeta["serverControlCeiling"],
                                "clientControlCeiling": fmeta["clientControlCeiling"],
                            })[log_kind] += 1
                            continue
                    ctrl_errors.append(f"Dependency control unexpected {sev} at {log_key}:{idx + 1}: {clean.strip()[:220]}")

        for pkey, counts in sorted(pair_totals.items()):
            if counts["console"] <= 0 or counts["console"] != counts["game"]:
                ctrl_errors.append(
                    f"Dependency control console/game count mismatch for {pkey}: console={counts['console']}, game={counts['game']}"
                )

        for fpkey, fcounts in sorted(fatal_pair_totals.items()):
            _c_key, f_lane, _thr, _lvl, _msg = fpkey
            side = "server" if f_lane in ("server-initial", "server-reopen") else "client"
            ctrl_ceiling = int(fcounts["serverControlCeiling"]) if side == "server" else int(fcounts["clientControlCeiling"])
            if fcounts["console"] <= 0 or fcounts["console"] != fcounts["game"] or fcounts["console"] > ctrl_ceiling:
                ctrl_errors.append(
                    f"Dependency control bytecode-verified FATAL count mismatch for {fpkey}: "
                    f"console={fcounts['console']}, game={fcounts['game']}, side={side}, controlCeiling={ctrl_ceiling}"
                )
            else:
                fid = str(fcounts["id"])
                obs_n = int(fcounts["console"])
                smap = observed_fatal_side_max.setdefault(fid, {})
                if obs_n > smap.get(side, 0):
                    smap[side] = obs_n
                lmap = observed_fatal_lane_counts.setdefault(fid, {})
                lmap[f_lane] = lmap.get(f_lane, 0) + obs_n

        if ctrl_manifest.get("verifyDatapackReload") is True:
            _verify_datapack_reload_raw_logs(
                ctrl_manifest, "Dependency control ", ctrl_errors, log_cache=ctrl_log_cache
            )

        if ctrl_errors:
            errors.extend(ctrl_errors)
            continue

        for k, v in raw_counts.items():
            prev = merged_counts.get(k, 0)
            if v > prev:
                merged_counts[k] = v

        ctrl_manifest_sha = _sha256(ctrl_manifest_path)
        for fk, fmeta in jar_proven_fatal_notices.items():
            smap = observed_fatal_side_max.get(fmeta["id"])
            if not smap or sum(smap.values()) <= 0:
                continue
            lmap = observed_fatal_lane_counts.get(fmeta["id"], {})
            ctrl_total = sum(lmap.values())
            prev_f = merged_fatal_notices.get(fk)
            if prev_f is None:
                merged_fatal_notices[fk] = {
                    **fmeta,
                    "controlSideMax": {"server": int(smap.get("server", 0)), "client": int(smap.get("client", 0))},
                    "controlTotal": ctrl_total,
                    "controlLaneCounts": dict(lmap),
                    "controlDir": str(control_dir),
                    "controlManifestSha256": ctrl_manifest_sha,
                }
            else:
                prev_smax = prev_f.get("controlSideMax") or {}
                merged_smax = {
                    "server": max(int(prev_smax.get("server", 0)), int(smap.get("server", 0))),
                    "client": max(int(prev_smax.get("client", 0)), int(smap.get("client", 0))),
                }
                if ctrl_total > int(prev_f.get("controlTotal", 0)):
                    merged_fatal_notices[fk] = {
                        **fmeta,
                        "controlSideMax": merged_smax,
                        "controlTotal": ctrl_total,
                        "controlLaneCounts": dict(lmap),
                        "controlDir": str(control_dir),
                        "controlManifestSha256": ctrl_manifest_sha,
                    }
                else:
                    prev_f["controlSideMax"] = merged_smax

        summaries.append({
            "controlDir": str(control_dir),
            "manifestPath": str(ctrl_manifest_path),
            "manifestSha256": ctrl_manifest_sha,
            "assetIndex": PINNED_ASSET_INDEX,
            "extraModPayloads": [
                {"name": i.get("name"), "sha256": i.get("sha256"), "runtimePayloadSha256": i.get("runtimePayloadSha256")}
                for i in ctrl_extras
                if isinstance(i, dict)
            ],
            "logSha256": ctrl_log_hashes,
            "matchedWarningCount": sum(raw_counts.values()),
            "matchedBytecodeVerifiedFatalCount": sum(raw_fatal_counts.values()),
            "conditions": [
                {
                    "lane": k[0],
                    "log": k[1],
                    "thread": k[2],
                    "level": k[3],
                    "logger": k[4],
                    "message": k[5],
                    "count": v,
                }
                for k, v in sorted(raw_counts.items())
            ],
            "bytecodeVerifiedFatalConditions": [
                {
                    "lane": k[0],
                    "log": k[1],
                    "thread": k[2],
                    "level": k[3],
                    "logger": k[4],
                    "message": k[5],
                    "count": v,
                }
                for k, v in sorted(raw_fatal_counts.items())
            ],
        })
    return merged_counts, merged_fatal_notices, summaries


def _load_and_verify_upstream_invalid_pack_path_evidence(
    evidence_path: Path,
    target_manifest: dict,
    errors: list[str],
) -> tuple[dict[tuple[str, int], dict], dict | None]:
    ev = _load_json(evidence_path, "upstream invalid-pack-path evidence", errors)
    if ev is None:
        return {}, None
    ev_errors: list[str] = []
    if ev.get("schema") != "modporter.upstream-invalid-pack-path.v1":
        ev_errors.append(f"Unsupported upstream invalid-pack-path schema: {ev.get('schema')!r}")
    tgt_sha = target_manifest.get("targetJarSha256")
    if ev.get("targetJarSha256") != tgt_sha:
        ev_errors.append(
            f"Upstream invalid-pack-path targetJarSha256 mismatch: expected {tgt_sha}, got {ev.get('targetJarSha256')!r}"
        )
    prod_jar_raw = target_manifest.get("productionJar")
    prod_jar = Path(str(prod_jar_raw)) if prod_jar_raw else None
    if prod_jar is None or not _is_regular_non_symlink(prod_jar):
        ev_errors.append(f"Missing target productionJar for upstream invalid-pack-path proof: {prod_jar_raw}")
        errors.extend(ev_errors)
        return {}, None

    entries = ev.get("entries")
    if not isinstance(entries, list) or not entries:
        ev_errors.append("Upstream invalid-pack-path evidence requires non-empty entries list")
        errors.extend(ev_errors)
        return {}, None

    log_lines_cache: dict[str, list[str] | None] = {}
    for _lane, c_key, c_sha_key, g_key, g_sha_key in LOG_SPECS:
        for lk, sk in ((c_key, c_sha_key), (g_key, g_sha_key)):
            _, lines = _verify_log_file(target_manifest, lk, sk, f"upstream-proof {lk}", ev_errors)
            log_lines_cache[lk] = lines

    lane_by_log_key = {}
    pair_by_lane = {}
    for lane, c_key, _c_sha, g_key, _g_sha in LOG_SPECS:
        lane_by_log_key[c_key] = (lane, "console")
        lane_by_log_key[g_key] = (lane, "game")
        pair_by_lane[lane] = (c_key, g_key)

    attr_map: dict[tuple[str, int], dict] = {}
    with zipfile.ZipFile(prod_jar, "r") as zf:
        jar_names = set(zf.namelist())
        for idx, entry in enumerate(entries):
            if not isinstance(entry, dict):
                ev_errors.append(f"Upstream invalid-pack-path entry {idx} is not an object")
                continue
            eid = str(entry.get("id") or "")
            ns = str(entry.get("namespace") or "")
            rel_path = str(entry.get("relPath") or "")
            pack_root = str(entry.get("packRoot") or "")
            jar_entry = str(entry.get("entry") or "")
            expected_sha = entry.get("sha256")
            src_raw = entry.get("upstreamSourcePath")
            if not eid:
                ev_errors.append(f"Upstream invalid-pack-path entry {idx} missing id")
                continue
            if not VALID_MC_NAMESPACE_RE.fullmatch(ns):
                ev_errors.append(f"Upstream invalid-pack-path entry {eid} invalid namespace: {ns!r}")
                continue
            if pack_root not in ("assets", "data"):
                ev_errors.append(f"Upstream invalid-pack-path entry {eid} invalid packRoot: {pack_root!r}")
                continue
            if (
                not rel_path
                or "\\" in rel_path
                or ".." in rel_path.split("/")
                or rel_path.startswith("/")
                or rel_path.endswith("/")
                or "//" in rel_path
            ):
                ev_errors.append(f"Upstream invalid-pack-path entry {eid} unsafe relPath: {rel_path!r}")
                continue
            if not rel_path.lower().endswith(INVALID_PACK_PATH_DOC_SUFFIXES):
                ev_errors.append(
                    f"Upstream invalid-pack-path entry {eid} must be a doc/license file ({INVALID_PACK_PATH_DOC_SUFFIXES}), got {rel_path!r}"
                )
                continue
            if VALID_MC_PATH_RE.fullmatch(rel_path):
                ev_errors.append(
                    f"Upstream invalid-pack-path entry {eid} relPath {rel_path!r} is valid under MC ResourceLocation rules"
                )
                continue
            expected_entry = f"{pack_root}/{ns}/{rel_path}"
            if jar_entry != expected_entry:
                ev_errors.append(
                    f"Upstream invalid-pack-path entry {eid} entry mismatch: expected {expected_entry!r}, got {jar_entry!r}"
                )
                continue
            if not _is_hex_sha256(expected_sha):
                ev_errors.append(f"Upstream invalid-pack-path entry {eid} missing/invalid sha256")
                continue
            src_path = Path(str(src_raw)) if src_raw else None
            if src_path is None or not _is_regular_non_symlink(src_path):
                ev_errors.append(f"Upstream invalid-pack-path entry {eid} missing upstreamSourcePath: {src_raw}")
                continue
            if not src_path.as_posix().endswith("/" + expected_entry):
                ev_errors.append(
                    f"Upstream invalid-pack-path entry {eid} upstreamSourcePath does not end with /{expected_entry}"
                )
                continue
            src_sha = _sha256(src_path)
            if src_sha != expected_sha:
                ev_errors.append(
                    f"Upstream invalid-pack-path entry {eid} upstream source sha256 mismatch: expected {expected_sha}, got {src_sha}"
                )
                continue
            if jar_entry not in jar_names:
                ev_errors.append(f"Upstream invalid-pack-path entry {eid} absent in target JAR: {jar_entry}")
                continue
            jar_sha = hashlib.sha256(zf.read(jar_entry)).hexdigest()
            if jar_sha != expected_sha:
                ev_errors.append(
                    f"Upstream invalid-pack-path entry {eid} target JAR sha256 mismatch: expected {expected_sha}, got {jar_sha}"
                )
                continue

            expected_msg = f"Invalid path in pack: {ns}:{rel_path}, ignoring"
            log_matches = entry.get("logMatches")
            if not isinstance(log_matches, list) or not log_matches:
                ev_errors.append(f"Upstream invalid-pack-path entry {eid} missing logMatches")
                continue
            lane_hits: dict[str, dict[str, int]] = {}
            for lm in log_matches:
                if not isinstance(lm, dict):
                    ev_errors.append(f"Upstream invalid-pack-path entry {eid} logMatch is not an object")
                    continue
                lk = str(lm.get("logKey") or "")
                if lk not in lane_by_log_key:
                    ev_errors.append(f"Upstream invalid-pack-path entry {eid} invalid logKey: {lk!r}")
                    continue
                lane, log_kind = lane_by_log_key[lk]
                sha_key = f"{lk}Sha256"
                if lm.get("targetLogSha256") != target_manifest.get(sha_key):
                    ev_errors.append(f"Upstream invalid-pack-path entry {eid} targetLogSha256 mismatch for {lk}")
                    continue
                t_lines = lm.get("targetLines")
                if not isinstance(t_lines, list) or len(t_lines) != 1 or not isinstance(t_lines[0], int):
                    ev_errors.append(f"Upstream invalid-pack-path entry {eid} {lk} targetLines must contain exactly 1 line number")
                    continue
                line_no = t_lines[0]
                lines = log_lines_cache.get(lk)
                if lines is None or line_no < 1 or line_no > len(lines):
                    ev_errors.append(f"Upstream invalid-pack-path entry {eid} {lk}:{line_no} out of bounds")
                    continue
                clean = ANSI_RE.sub("", lines[line_no - 1])
                if _matches_fatal_pattern(clean):
                    ev_errors.append(f"Upstream invalid-pack-path entry {eid} {lk}:{line_no} matches fatal pattern")
                    continue
                parts = _parse_event(clean, log_kind)
                exp_logger = "minecraft/Util" if log_kind == "console" else "net.minecraft.Util/"
                if (
                    parts is None
                    or parts["level"] != "ERROR"
                    or not WORKER_MAIN_THREAD_RE.fullmatch(parts["thread"])
                    or parts["logger"] != exp_logger
                    or parts["message"].rstrip() != expected_msg
                ):
                    ev_errors.append(
                        f"Upstream invalid-pack-path entry {eid} {lk}:{line_no} does not match exact Util error: {clean.strip()[:220]}"
                    )
                    continue
                lane_hits.setdefault(lane, {"console": 0, "game": 0})[log_kind] += 1
                attr_map[(lk, line_no)] = {
                    "id": eid,
                    "kind": "upstream-invalid-pack-path",
                    "category": "upstream",
                    "entry": jar_entry,
                    "sha256": expected_sha,
                    "upstreamSourcePath": str(src_path),
                    "message": expected_msg,
                    "evidencePath": str(evidence_path),
                    "evidenceSha256": _sha256(evidence_path),
                    "blocksAcceptance": False,
                }
            for lane, hits in lane_hits.items():
                if hits["console"] != 1 or hits["game"] != 1:
                    ev_errors.append(
                        f"Upstream invalid-pack-path entry {eid} lane {lane} requires paired 1+1 matches (got {hits})"
                    )
                else:
                    c_key, g_key = pair_by_lane[lane]
                    for lk, lk_kind in ((c_key, "console"), (g_key, "game")):
                        exp_logger = "minecraft/Util" if lk_kind == "console" else "net.minecraft.Util/"
                        lines = log_lines_cache.get(lk) or []
                        total_in_log = 0
                        for line in lines:
                            p = _parse_event(ANSI_RE.sub("", line), lk_kind)
                            if (
                                p is not None
                                and p["level"] == "ERROR"
                                and p["logger"] == exp_logger
                                and p["message"].rstrip() == expected_msg
                            ):
                                total_in_log += 1
                        if total_in_log != 1:
                            ev_errors.append(
                                f"Upstream invalid-pack-path entry {eid} {lk} count mismatch: expected 1, found {total_in_log}"
                            )

    if ev_errors:
        errors.extend(ev_errors)
        return {}, None
    return attr_map, {
        "evidencePath": str(evidence_path),
        "evidenceSha256": _sha256(evidence_path),
        "targetJarSha256": tgt_sha,
        "entryCount": len(entries),
        "matchedLineCount": len(attr_map),
    }


def _load_and_verify_upstream_config_range_defect_evidence(
    evidence_path: Path,
    run_dir: Path,
    target_manifest: dict,
    errors: list[str],
) -> tuple[dict[tuple[str, int], dict], dict | None]:
    ev = _load_json(evidence_path, "upstream config-range-defect evidence", errors)
    if ev is None:
        return {}, None
    ev_errors: list[str] = []
    if ev.get("schema") != "modporter.upstream-config-default-out-of-range.v1":
        ev_errors.append(f"Unsupported upstream config-range-defect schema: {ev.get('schema')!r}")
    tgt_sha = target_manifest.get("targetJarSha256")
    if ev.get("targetJarSha256") != tgt_sha:
        ev_errors.append(
            f"Upstream config-range-defect targetJarSha256 mismatch: expected {tgt_sha}, got {ev.get('targetJarSha256')!r}"
        )
    entries = ev.get("entries")
    if not isinstance(entries, list) or not entries:
        ev_errors.append("Upstream config-range-defect evidence requires non-empty entries list")
        errors.extend(ev_errors)
        return {}, None

    log_lines_cache: dict[str, list[str] | None] = {}
    for _lane, c_key, c_sha_key, g_key, g_sha_key in LOG_SPECS:
        for lk, sk in ((c_key, c_sha_key), (g_key, g_sha_key)):
            _, lines = _verify_log_file(target_manifest, lk, sk, f"evidence {lk}", ev_errors)
            log_lines_cache[lk] = lines
    if "clientReopenLog" in target_manifest or "clientReopenGameLog" in target_manifest:
        for lk, sk in (("clientReopenLog", "clientReopenLogSha256"), ("clientReopenGameLog", "clientReopenGameLogSha256")):
            _, lines = _verify_log_file(target_manifest, lk, sk, f"evidence {lk}", ev_errors)
            log_lines_cache[lk] = lines

    lane_by_log_key: dict[str, tuple[str, str]] = {}
    for lane, c_key, _c_sha, g_key, _g_sha in LOG_SPECS:
        lane_by_log_key[c_key] = (lane, "console")
        lane_by_log_key[g_key] = (lane, "game")
    lane_by_log_key["clientReopenLog"] = ("client-reopen", "console")
    lane_by_log_key["clientReopenGameLog"] = ("client-reopen", "game")

    srv_init_c_cfg = _forge_config_header_indices(log_lines_cache.get("serverInitialLog") or [], "console", "server-initial")
    srv_init_g_cfg = _forge_config_header_indices(log_lines_cache.get("serverInitialGameLog") or [], "game", "server-initial")
    target_project_raw = target_manifest.get("targetProject")
    target_project_resolved = Path(str(target_project_raw)).resolve() if target_project_raw else None

    attr_map: dict[tuple[str, int], dict] = {}
    ev_sha = _sha256(evidence_path)
    for idx, entry in enumerate(entries):
        if not isinstance(entry, dict):
            ev_errors.append(f"Upstream config-range-defect entry {idx} is not an object")
            continue
        eid = str(entry.get("id") or "")
        cfg_file = str(entry.get("configFile") or "")
        cfg_key = str(entry.get("configKey") or "")
        key_path = str(entry.get("keyPath") or "")
        up_raw = entry.get("upstreamSourcePath")
        up_sha_exp = entry.get("upstreamSourceSha256")
        port_raw = entry.get("portedSourcePath")
        port_sha_exp = entry.get("portedSourceSha256")
        src_line = entry.get("sourceLine")
        log_matches = entry.get("logMatches")
        if not eid:
            ev_errors.append(f"Upstream config-range-defect entry {idx} missing id")
            continue
        if (
            not cfg_file
            or not cfg_file.endswith(".toml")
            or "/" in cfg_file
            or "\\" in cfg_file
            or ".." in cfg_file
            or cfg_file.lower() == "fml.toml"
        ):
            ev_errors.append(f"Upstream config-range-defect entry {eid} invalid configFile: {cfg_file!r}")
            continue
        if not cfg_key or not re.fullmatch(r"[A-Za-z0-9_\-]+", cfg_key):
            ev_errors.append(f"Upstream config-range-defect entry {eid} invalid configKey: {cfg_key!r}")
            continue
        if key_path != cfg_key and not key_path.endswith("." + cfg_key):
            ev_errors.append(f"Upstream config-range-defect entry {eid} keyPath {key_path!r} does not match configKey {cfg_key!r}")
            continue
        if not isinstance(src_line, int) or isinstance(src_line, bool) or src_line < 1:
            ev_errors.append(f"Upstream config-range-defect entry {eid} invalid sourceLine: {src_line!r}")
            continue
        if not _is_hex_sha256(up_sha_exp) or not _is_hex_sha256(port_sha_exp):
            ev_errors.append(f"Upstream config-range-defect entry {eid} missing/invalid source SHA-256")
            continue
        up_path = Path(str(up_raw)) if up_raw else None
        port_path = Path(str(port_raw)) if port_raw else None
        if up_path is None or not _is_regular_non_symlink(up_path):
            ev_errors.append(f"Upstream config-range-defect entry {eid} missing upstreamSourcePath: {up_raw}")
            continue
        if port_path is None or not _is_regular_non_symlink(port_path):
            ev_errors.append(f"Upstream config-range-defect entry {eid} missing portedSourcePath: {port_raw}")
            continue
        if target_project_resolved is not None:
            try:
                port_path.resolve().relative_to(target_project_resolved)
            except ValueError:
                ev_errors.append(f"Upstream config-range-defect entry {eid} portedSourcePath escapes targetProject")
                continue
        up_sha = _sha256(up_path)
        port_sha = _sha256(port_path)
        if up_sha != up_sha_exp:
            ev_errors.append(f"Upstream config-range-defect entry {eid} upstreamSourceSha256 mismatch")
            continue
        if port_sha != port_sha_exp:
            ev_errors.append(f"Upstream config-range-defect entry {eid} portedSourceSha256 mismatch")
            continue
        up_lines = up_path.read_text(encoding="utf-8", errors="replace").splitlines()
        port_lines = port_path.read_text(encoding="utf-8", errors="replace").splitlines()
        if src_line > len(up_lines) or src_line > len(port_lines):
            ev_errors.append(f"Upstream config-range-defect entry {eid} sourceLine {src_line} out of range")
            continue
        up_code = up_lines[src_line - 1].strip()
        port_code = port_lines[src_line - 1].strip()
        if up_code != port_code:
            ev_errors.append(f"Upstream config-range-defect entry {eid} upstream and ported source lines differ")
            continue
        m_def = DEFINE_IN_RANGE_CALL_RE.search(up_code)
        if not m_def or m_def.group(1) != cfg_key:
            ev_errors.append(f"Upstream config-range-defect entry {eid} line does not contain matching defineInRange({cfg_key!r}, ...)")
            continue
        default_val = float(m_def.group(2))
        min_val = float(m_def.group(3))
        max_val = float(m_def.group(4))
        if not (default_val < min_val or default_val > max_val):
            ev_errors.append(
                f"Upstream config-range-defect entry {eid} default {default_val} is not outside [{min_val}, {max_val}]"
            )
            continue
        expected_clamped = min_val if default_val < min_val else max_val

        # Verify server-initial first-boot ForgeConfigSpec/CORE header + null->defaultVal on both console and game logs
        cfg_hdr_pat = re.compile(rf"^Configuration file .+[/\\]{re.escape(cfg_file)} is not correct\. Correcting$")
        for lk, lk_kind, allowed_hdrs in (
            ("serverInitialLog", "console", srv_init_c_cfg),
            ("serverInitialGameLog", "game", srv_init_g_cfg),
        ):
            lines = log_lines_cache.get(lk) or []
            exp_logger = "ne.mi.co.ForgeConfigSpec/CORE" if lk_kind == "console" else "net.minecraftforge.common.ForgeConfigSpec/CORE"
            has_hdr = False
            has_null_val = False
            for li, line in enumerate(lines):
                p = _parse_event(ANSI_RE.sub("", line), lk_kind)
                if p is None or p["level"] != "WARN" or p["logger"] != exp_logger:
                    continue
                msg = p["message"].rstrip()
                if li in allowed_hdrs and cfg_hdr_pat.fullmatch(msg):
                    has_hdr = True
                m_nv = FORGE_CFG_NULL_VALUE_RE.fullmatch(msg)
                if m_nv and m_nv.group(1) == key_path and float(m_nv.group(2)) == default_val:
                    has_null_val = True
            if not has_hdr or not has_null_val:
                ev_errors.append(
                    f"Upstream config-range-defect entry {eid} {lk} missing first-boot header ({has_hdr}) or null->{default_val} ({has_null_val})"
                )

        # Verify persisted TOML holds expected_clamped
        toml_path = run_dir / "runtime" / "server" / "world" / "serverconfig" / cfg_file
        if not _is_regular_non_symlink(toml_path):
            ev_errors.append(f"Upstream config-range-defect entry {eid} missing persisted config file: {toml_path}")
        else:
            toml_pat = re.compile(rf"^\s*{re.escape(cfg_key)}\s*=\s*(-?\d+(?:\.\d+)?)\s*$")
            found_toml_val: float | None = None
            for tline in toml_path.read_text(encoding="utf-8", errors="replace").splitlines():
                mt = toml_pat.fullmatch(tline)
                if mt:
                    found_toml_val = float(mt.group(1))
                    break
            if found_toml_val is None or found_toml_val != expected_clamped:
                ev_errors.append(
                    f"Upstream config-range-defect entry {eid} persisted {cfg_file} {cfg_key}={found_toml_val!r} != expected clamped {expected_clamped}"
                )

        if not isinstance(log_matches, list) or not log_matches:
            ev_errors.append(f"Upstream config-range-defect entry {eid} missing logMatches")
            continue

        pair_hits: dict[tuple[str, str], dict[str, int]] = {}
        watcher_race_used = False
        sync_key_pat = re.compile(rf"\b{re.escape(cfg_key)}=(-?\d+(?:\.\d+)?)\b")
        sync_hdr_pat = re.compile(r"^Configuration file SimpleCommentedConfig:\{.*\} is not correct\. Correcting$")
        for lm in log_matches:
            if not isinstance(lm, dict):
                ev_errors.append(f"Upstream config-range-defect entry {eid} logMatch is not an object")
                continue
            lk = str(lm.get("logKey") or "")
            kind = str(lm.get("kind") or "")
            t_lines = lm.get("targetLines")
            if lk not in lane_by_log_key:
                ev_errors.append(f"Upstream config-range-defect entry {eid} invalid logKey: {lk!r}")
                continue
            lane, log_kind = lane_by_log_key[lk]
            sha_key = f"{lk}Sha256"
            if lm.get("targetLogSha256") != target_manifest.get(sha_key):
                ev_errors.append(f"Upstream config-range-defect entry {eid} targetLogSha256 mismatch for {lk}")
                continue
            lines = log_lines_cache.get(lk)
            if lines is None:
                continue
            if kind == "watcher-race":
                watcher_race_used = True
                if lane != "server-initial":
                    ev_errors.append(f"Upstream config-range-defect entry {eid} watcher-race only allowed on server-initial")
                    continue
                if not isinstance(t_lines, list) or len(t_lines) != 1 or not isinstance(t_lines[0], int):
                    ev_errors.append(f"Upstream config-range-defect entry {eid} watcher-race requires exactly 1 targetLine")
                    continue
                ln = t_lines[0]
                if ln < 1 or ln > len(lines):
                    ev_errors.append(f"Upstream config-range-defect entry {eid} {lk}:{ln} out of bounds")
                    continue
                clean = ANSI_RE.sub("", lines[ln - 1])
                p = _parse_event(clean, log_kind)
                exp_logger = "ne.mi.fm.co.ConfigFileTypeHandler/CONFIG" if log_kind == "console" else "net.minecraftforge.fml.config.ConfigFileTypeHandler/CONFIG"
                if (
                    _matches_fatal_pattern(clean)
                    or p is None
                    or p["level"] != "WARN"
                    or not CONFIG_WATCHER_THREAD_RE.fullmatch(p["thread"])
                    or p["logger"] != exp_logger
                    or not cfg_hdr_pat.fullmatch(p["message"].rstrip())
                ):
                    ev_errors.append(f"Upstream config-range-defect entry {eid} {lk}:{ln} invalid watcher-race line: {clean.strip()[:220]}")
                    continue
                total_occ = 0
                for scan in lines:
                    sp = _parse_event(ANSI_RE.sub("", scan), log_kind)
                    if sp is not None and sp["level"] == "WARN" and sp["logger"] == exp_logger and cfg_hdr_pat.fullmatch(sp["message"].rstrip()):
                        total_occ += 1
                if total_occ != 1:
                    ev_errors.append(f"Upstream config-range-defect entry {eid} {lk} watcher-race count mismatch: expected 1, found {total_occ}")
                    continue
                pair_hits.setdefault((lane, kind), {"console": 0, "game": 0})[log_kind] += 1
                attr_map[(lk, ln)] = {
                    "id": eid,
                    "kind": f"upstream-config-default-out-of-range:{kind}",
                    "category": "upstream",
                    "configFile": cfg_file,
                    "configKey": cfg_key,
                    "keyPath": key_path,
                    "defaultValue": default_val,
                    "minValue": min_val,
                    "maxValue": max_val,
                    "clampedValue": expected_clamped,
                    "sourceLine": src_line,
                    "upstreamSourcePath": str(up_path),
                    "upstreamSourceSha256": up_sha,
                    "portedSourcePath": str(port_path),
                    "portedSourceSha256": port_sha,
                    "evidencePath": str(evidence_path),
                    "evidenceSha256": ev_sha,
                    "blocksAcceptance": False,
                }
            elif kind in ("server-reopen-clamp", "client-sync-clamp"):
                exp_lane = "server-reopen" if kind == "server-reopen-clamp" else "client"
                eff_lane = "client" if lane == "client-reopen" else lane
                if eff_lane != exp_lane:
                    ev_errors.append(f"Upstream config-range-defect entry {eid} {kind} only allowed on {exp_lane}")
                    continue
                if not isinstance(t_lines, list) or len(t_lines) != 2 or not all(isinstance(x, int) for x in t_lines) or t_lines[1] != t_lines[0] + 1:
                    ev_errors.append(f"Upstream config-range-defect entry {eid} {kind} requires 2 consecutive targetLines")
                    continue
                ln0, ln1 = t_lines[0], t_lines[1]
                if ln0 < 1 or ln1 > len(lines):
                    ev_errors.append(f"Upstream config-range-defect entry {eid} {lk}:{t_lines} out of bounds")
                    continue
                c0 = ANSI_RE.sub("", lines[ln0 - 1])
                c1 = ANSI_RE.sub("", lines[ln1 - 1])
                p0 = _parse_event(c0, log_kind)
                p1 = _parse_event(c1, log_kind)
                exp_logger = "ne.mi.co.ForgeConfigSpec/CORE" if log_kind == "console" else "net.minecraftforge.common.ForgeConfigSpec/CORE"
                thread_ok = (
                    (p0 is not None and p1 is not None and p0["thread"] == "Server thread" and p1["thread"] == "Server thread")
                    if kind == "server-reopen-clamp"
                    else (p0 is not None and p1 is not None and bool(NETTY_CLIENT_IO_THREAD_RE.fullmatch(p0["thread"])) and p0["thread"] == p1["thread"])
                )
                if _matches_fatal_pattern(c0) or _matches_fatal_pattern(c1) or not thread_ok or p0 is None or p1 is None:
                    ev_errors.append(f"Upstream config-range-defect entry {eid} {lk}:{t_lines} invalid {kind} header/thread")
                    continue
                if p0["level"] != "WARN" or p1["level"] != "WARN" or p0["logger"] != exp_logger or p1["logger"] != exp_logger:
                    ev_errors.append(f"Upstream config-range-defect entry {eid} {lk}:{t_lines} invalid {kind} level/logger")
                    continue
                m0_msg = p0["message"].rstrip()
                if kind == "server-reopen-clamp":
                    if not cfg_hdr_pat.fullmatch(m0_msg):
                        ev_errors.append(f"Upstream config-range-defect entry {eid} {lk}:{ln0} header mismatch for {cfg_file}")
                        continue
                else:
                    if not sync_hdr_pat.fullmatch(m0_msg):
                        ev_errors.append(f"Upstream config-range-defect entry {eid} {lk}:{ln0} client sync header mismatch")
                        continue
                    mk = sync_key_pat.search(m0_msg)
                    if not mk or float(mk.group(1)) != default_val:
                        ev_errors.append(f"Upstream config-range-defect entry {eid} {lk}:{ln0} sync config missing {cfg_key}={default_val}")
                        continue
                mc = FORGE_CFG_CORRECTION_RE.fullmatch(p1["message"].rstrip())
                if not mc or mc.group(1) != key_path or float(mc.group(2)) != default_val or float(mc.group(3)) != expected_clamped:
                    ev_errors.append(f"Upstream config-range-defect entry {eid} {lk}:{ln1} correction mismatch: {c1.strip()[:220]}")
                    continue
                # Reject if another Incorrect key line follows under the same header
                if ln1 < len(lines):
                    pn = _parse_event(ANSI_RE.sub("", lines[ln1]), log_kind)
                    if pn is not None and pn["level"] == "WARN" and pn["thread"] == p0["thread"] and pn["logger"] == exp_logger:
                        if pn["message"].lstrip().startswith("Incorrect key "):
                            ev_errors.append(f"Upstream config-range-defect entry {eid} {lk}:{ln1 + 1} extra unverified Incorrect key under header")
                            continue
                total_det = 0
                for scan in lines:
                    sp = _parse_event(ANSI_RE.sub("", scan), log_kind)
                    if sp is not None and sp["level"] == "WARN" and sp["logger"] == exp_logger:
                        md = FORGE_CFG_CORRECTION_RE.fullmatch(sp["message"].rstrip())
                        if md and md.group(1) == key_path and float(md.group(2)) == default_val and float(md.group(3)) == expected_clamped:
                            total_det += 1
                if total_det != 1:
                    ev_errors.append(f"Upstream config-range-defect entry {eid} {lk} {kind} count mismatch: expected 1, found {total_det}")
                    continue
                pair_hits.setdefault((lane, kind), {"console": 0, "game": 0})[log_kind] += 1
                for ln in (ln0, ln1):
                    attr_map[(lk, ln)] = {
                        "id": eid,
                        "kind": f"upstream-config-default-out-of-range:{kind}",
                        "category": "upstream",
                        "configFile": cfg_file,
                        "configKey": cfg_key,
                        "keyPath": key_path,
                        "defaultValue": default_val,
                        "minValue": min_val,
                        "maxValue": max_val,
                        "clampedValue": expected_clamped,
                        "sourceLine": src_line,
                        "upstreamSourcePath": str(up_path),
                        "upstreamSourceSha256": up_sha,
                        "portedSourcePath": str(port_path),
                        "portedSourceSha256": port_sha,
                        "evidencePath": str(evidence_path),
                        "evidenceSha256": ev_sha,
                        "blocksAcceptance": False,
                    }
            else:
                ev_errors.append(f"Upstream config-range-defect entry {eid} unsupported kind: {kind!r}")
                continue

        if watcher_race_used:
            for reopen_lk in ("serverReopenLog", "serverReopenGameLog"):
                for ri, rline in enumerate(log_lines_cache.get(reopen_lk) or []):
                    rclean = ANSI_RE.sub("", rline)
                    if cfg_file in rclean and _detect_line_severity(rclean, []) is not None:
                        ev_errors.append(
                            f"Upstream config-range-defect entry {eid} watcher-race forbids {reopen_lk}:{ri + 1} warning for {cfg_file}"
                        )

        for (lane, kind), hits in pair_hits.items():
            if hits["console"] != 1 or hits["game"] != 1:
                ev_errors.append(
                    f"Upstream config-range-defect entry {eid} ({lane}, {kind}) requires paired 1+1 matches (got {hits})"
                )

    if ev_errors:
        errors.extend(ev_errors)
        return {}, None
    return attr_map, {
        "evidencePath": str(evidence_path),
        "evidenceSha256": ev_sha,
        "targetJarSha256": tgt_sha,
        "entryCount": len(entries),
        "matchedLineCount": len(attr_map),
    }


MIXIN_THREAD_RE = re.compile(r"^(?:main|pool-\d+-thread-\d+)$")
PNG_IHDR_SIZE_RE = struct.Struct(">II")
VANILLA_LUCK_POTION_DECL_RE = re.compile(
    r'new\s+Potion\(\s*"luck"\s*,\s*new\s+MobEffectInstance\(\s*MobEffects\.LUCK\s*,\s*6000(?:\s*,\s*\d+)?\s*\)\s*\)'
)
JEI_DUP_DEBUG_ALLOW = {
    "Combat": frozenset({"[minecraft:tipped_arrow:luck;effect.minecraft.luck, Duration: 6000]"}),
    "Food & Drinks": frozenset({
        "[minecraft:lingering_potion:luck;effect.minecraft.luck, Duration: 6000, minecraft:potion:luck;effect.minecraft.luck, Duration: 6000, minecraft:splash_potion:luck;effect.minecraft.luck, Duration: 6000]"
    }),
}


def _read_png_dimensions(data: bytes) -> tuple[int, int] | None:
    if len(data) < 24 or not data.startswith(PNG_MAGIC) or data[12:16] != b"IHDR":
        return None
    w, h = PNG_IHDR_SIZE_RE.unpack(data[16:24])
    if w <= 0 or h <= 0:
        return None
    return w, h


def _expected_png_mip(w: int, h: int) -> int:
    g = math.gcd(w, h)
    return (g & -g).bit_length() - 1


def _load_and_verify_upstream_resource_defect_evidence(
    evidence_path: Path,
    run_dir: Path,
    target_manifest: dict,
    errors: list[str],
) -> tuple[dict[tuple[str, int], dict], dict | None]:
    ev = _load_json(evidence_path, "upstream resource-defect evidence", errors)
    if ev is None:
        return {}, None
    ev_errors: list[str] = []
    if ev.get("schema") != "modporter.upstream-resource-defect.v1":
        ev_errors.append(f"Unsupported upstream resource-defect schema: {ev.get('schema')!r}")
    tgt_sha = target_manifest.get("targetJarSha256")
    if ev.get("targetJarSha256") != tgt_sha:
        ev_errors.append(
            f"Upstream resource-defect targetJarSha256 mismatch: expected {tgt_sha}, got {ev.get('targetJarSha256')!r}"
        )
    prod_jar_raw = target_manifest.get("productionJar")
    prod_jar = Path(str(prod_jar_raw)) if prod_jar_raw else None
    if prod_jar is None or not _is_regular_non_symlink(prod_jar):
        ev_errors.append(f"Missing target productionJar for upstream resource-defect proof: {prod_jar_raw}")
        errors.extend(ev_errors)
        return {}, None
    entries = ev.get("entries")
    if not isinstance(entries, list) or not entries:
        ev_errors.append("Upstream resource-defect evidence requires non-empty entries list")
        errors.extend(ev_errors)
        return {}, None

    log_lines_cache: dict[str, list[str] | None] = {}
    for _lane, c_key, c_sha_key, g_key, g_sha_key in LOG_SPECS:
        for lk, sk in ((c_key, c_sha_key), (g_key, g_sha_key)):
            _, lines = _verify_log_file(target_manifest, lk, sk, f"upstream-res-proof {lk}", ev_errors)
            log_lines_cache[lk] = lines
    if "clientReopenLog" in target_manifest or "clientReopenGameLog" in target_manifest:
        for lk, sk in (("clientReopenLog", "clientReopenLogSha256"), ("clientReopenGameLog", "clientReopenGameLogSha256")):
            _, lines = _verify_log_file(target_manifest, lk, sk, f"upstream-res-proof {lk}", ev_errors)
            log_lines_cache[lk] = lines

    lane_by_log_key: dict[str, tuple[str, str]] = {}
    for lane, c_key, _c_sha, g_key, _g_sha in LOG_SPECS:
        lane_by_log_key[c_key] = (lane, "console")
        lane_by_log_key[g_key] = (lane, "game")
    lane_by_log_key["clientReopenLog"] = ("client-reopen", "console")
    lane_by_log_key["clientReopenGameLog"] = ("client-reopen", "game")

    target_project_raw = target_manifest.get("targetProject")
    target_project_resolved = Path(str(target_project_raw)).resolve() if target_project_raw else None
    ev_sha = _sha256(evidence_path)
    attr_map: dict[tuple[str, int], dict] = {}

    with zipfile.ZipFile(prod_jar, "r") as zf:
        jar_names = set(zf.namelist())
        for idx, entry in enumerate(entries):
            if not isinstance(entry, dict):
                ev_errors.append(f"Upstream resource-defect entry {idx} is not an object")
                continue
            eid = str(entry.get("id") or "")
            kind = str(entry.get("kind") or "")
            log_matches = entry.get("logMatches")
            if not eid:
                ev_errors.append(f"Upstream resource-defect entry {idx} missing id")
                continue
            if not isinstance(log_matches, list) or not log_matches:
                ev_errors.append(f"Upstream resource-defect entry {eid} missing logMatches")
                continue

            expected_spec: dict[str, tuple[re.Pattern[str], str, str, str, str]] = {}
            allowed_lanes: set[str] = set()
            expected_sev = "warning"
            proof_ok = False

            if kind == "npot-texture-mipmap":
                ns = str(entry.get("namespace") or "")
                tex_path = str(entry.get("texturePath") or "")
                up_raw = entry.get("upstreamSourcePath")
                exp_sha = entry.get("sha256")
                from_mip = entry.get("fromMip")
                to_mip = entry.get("toMip")
                jar_entry = f"assets/{ns}/textures/{tex_path}.png"
                up_path = Path(str(up_raw)) if up_raw else None
                if (
                    not VALID_MC_NAMESPACE_RE.fullmatch(ns)
                    or not VALID_MC_PATH_RE.fullmatch(tex_path)
                    or not _is_hex_sha256(exp_sha)
                    or not isinstance(from_mip, int)
                    or not isinstance(to_mip, int)
                    or up_path is None
                    or not _is_regular_non_symlink(up_path)
                    or not up_path.as_posix().endswith("/" + jar_entry)
                    or jar_entry not in jar_names
                ):
                    ev_errors.append(f"Upstream resource-defect {eid} invalid npot-texture-mipmap metadata/paths")
                    continue
                up_bytes = up_path.read_bytes()
                jar_bytes = zf.read(jar_entry)
                if _sha256_bytes(up_bytes) != exp_sha or _sha256_bytes(jar_bytes) != exp_sha:
                    ev_errors.append(f"Upstream resource-defect {eid} PNG sha256 mismatch")
                    continue
                dims = _read_png_dimensions(jar_bytes)
                if dims is None:
                    ev_errors.append(f"Upstream resource-defect {eid} invalid PNG IHDR")
                    continue
                w, h = dims
                exp_mip = _expected_png_mip(w, h)
                if not (0 <= exp_mip < from_mip <= 4) or to_mip != exp_mip:
                    ev_errors.append(
                        f"Upstream resource-defect {eid} invalid mip transition {from_mip}->{to_mip} for {w}x{h} (expected ->{exp_mip})"
                    )
                    continue
                msg = f"Texture {ns}:{tex_path} with size {w}x{h} limits mip level from {from_mip} to {to_mip}"
                allowed_lanes = {"client"}
                expected_spec["console"] = (WORKER_MAIN_THREAD_RE, "WARN", "minecraft/SpriteLoader", msg, "warning")
                expected_spec["game"] = (WORKER_MAIN_THREAD_RE, "WARN", "net.minecraft.client.renderer.texture.SpriteLoader/", msg, "warning")
                proof_ok = True

            elif kind == "missing-sound-file":
                event_ns = str(entry.get("eventNamespace") or "")
                event_path = str(entry.get("eventPath") or "")
                sound_ns = str(entry.get("soundNamespace") or "")
                sound_path = str(entry.get("soundPath") or "")
                up_raw = entry.get("upstreamSourcePath")
                up_res_raw = entry.get("upstreamResourcesRoot")
                exp_sha = entry.get("sha256")
                sounds_entry = f"assets/{event_ns}/sounds.json"
                ogg_entry = f"assets/{sound_ns}/sounds/{sound_path}.ogg"
                up_path = Path(str(up_raw)) if up_raw else None
                up_res = Path(str(up_res_raw)) if up_res_raw else None
                if (
                    not VALID_MC_NAMESPACE_RE.fullmatch(event_ns)
                    or not VALID_MC_PATH_RE.fullmatch(event_path)
                    or not VALID_MC_NAMESPACE_RE.fullmatch(sound_ns)
                    or not VALID_MC_PATH_RE.fullmatch(sound_path)
                    or not _is_hex_sha256(exp_sha)
                    or up_path is None
                    or not _is_regular_non_symlink(up_path)
                    or not up_path.as_posix().endswith("/" + sounds_entry)
                    or up_res is None
                    or not up_res.is_dir()
                    or sounds_entry not in jar_names
                ):
                    ev_errors.append(f"Upstream resource-defect {eid} invalid missing-sound-file metadata/paths")
                    continue
                up_bytes = up_path.read_bytes()
                jar_bytes = zf.read(sounds_entry)
                if _sha256_bytes(up_bytes) != exp_sha or _sha256_bytes(jar_bytes) != exp_sha:
                    ev_errors.append(f"Upstream resource-defect {eid} sounds.json sha256 mismatch")
                    continue
                if ogg_entry in jar_names or (up_res / ogg_entry).exists():
                    ev_errors.append(f"Upstream resource-defect {eid} sound file exists: {ogg_entry}")
                    continue
                try:
                    sounds_json = json.loads(jar_bytes.decode("utf-8-sig"))
                except Exception as exc:
                    ev_errors.append(f"Upstream resource-defect {eid} invalid sounds.json: {exc}")
                    continue
                ev_obj = sounds_json.get(event_path) if isinstance(sounds_json, dict) else None
                s_list = ev_obj.get("sounds") if isinstance(ev_obj, dict) else None
                expected_ref = f"{sound_ns}:{sound_path}"
                found_ref = False
                if isinstance(s_list, list):
                    for item in s_list:
                        nm = item if isinstance(item, str) else (item.get("name") if isinstance(item, dict) else None)
                        if nm == expected_ref:
                            found_ref = True
                            break
                if not found_ref:
                    ev_errors.append(f"Upstream resource-defect {eid} sounds.json event {event_path} does not reference {expected_ref}")
                    continue
                msg = f"File {sound_ns}:sounds/{sound_path}.ogg does not exist, cannot add it to event {event_ns}:{event_path}"
                allowed_lanes = {"client"}
                expected_spec["console"] = (WORKER_MAIN_THREAD_RE, "WARN", "minecraft/SoundManager", msg, "warning")
                expected_spec["game"] = (WORKER_MAIN_THREAD_RE, "WARN", "net.minecraft.client.sounds.SoundManager/", msg, "warning")
                proof_ok = True

            elif kind == "missing-datapack-tag":
                ref_entry = str(entry.get("referencingEntry") or "")
                tag_ns = str(entry.get("tagNamespace") or "")
                tag_path = str(entry.get("tagPath") or "")
                reg_key = str(entry.get("registryKey") or "")
                reg_tag_dir = str(entry.get("registryTagDir") or "")
                up_raw = entry.get("upstreamSourcePath")
                up_res_raw = entry.get("upstreamResourcesRoot")
                exp_sha = entry.get("sha256")
                tag_entry = f"data/{tag_ns}/tags/{reg_tag_dir}/{tag_path}.json"
                up_path = Path(str(up_raw)) if up_raw else None
                up_res = Path(str(up_res_raw)) if up_res_raw else None
                if (
                    not ref_entry.startswith("data/")
                    or ".." in ref_entry.split("/")
                    or not VALID_MC_NAMESPACE_RE.fullmatch(tag_ns)
                    or not VALID_MC_PATH_RE.fullmatch(tag_path)
                    or not reg_key
                    or not reg_tag_dir
                    or ".." in reg_tag_dir.split("/")
                    or not _is_hex_sha256(exp_sha)
                    or up_path is None
                    or not _is_regular_non_symlink(up_path)
                    or not up_path.as_posix().endswith("/" + ref_entry)
                    or up_res is None
                    or not up_res.is_dir()
                    or ref_entry not in jar_names
                ):
                    ev_errors.append(f"Upstream resource-defect {eid} invalid missing-datapack-tag metadata/paths")
                    continue
                up_bytes = up_path.read_bytes()
                jar_bytes = zf.read(ref_entry)
                if _sha256_bytes(up_bytes) != exp_sha or _sha256_bytes(jar_bytes) != exp_sha:
                    ev_errors.append(f"Upstream resource-defect {eid} referencing data JSON sha256 mismatch")
                    continue
                if tag_entry in jar_names or (up_res / tag_entry).exists():
                    ev_errors.append(f"Upstream resource-defect {eid} tag file exists: {tag_entry}")
                    continue
                if f'"#{tag_ns}:{tag_path}"' not in jar_bytes.decode("utf-8", errors="replace"):
                    ev_errors.append(f"Upstream resource-defect {eid} {ref_entry} does not reference #{tag_ns}:{tag_path}")
                    continue
                msg = f"Not all defined tags for registry {reg_key} are present in data pack: {tag_ns}:{tag_path}"
                allowed_lanes = {"server-initial", "server-reopen"}
                expected_spec["console"] = (re.compile(r"^main$"), "WARN", "minecraft/MappedRegistry", msg, "warning")
                expected_spec["game"] = (re.compile(r"^main$"), "WARN", "net.minecraft.core.MappedRegistry/", msg, "warning")
                proof_ok = True

            elif kind == "geckolib-invalid-molang-animation":
                ns = str(entry.get("namespace") or "")
                anim_rel = str(entry.get("animationRelPath") or "")
                anim_name = str(entry.get("animationName") or "")
                up_raw = entry.get("upstreamSourcePath")
                exp_sha = entry.get("sha256")
                anim_entry = f"assets/{ns}/animations/{anim_rel}"
                up_path = Path(str(up_raw)) if up_raw else None
                if (
                    not VALID_MC_NAMESPACE_RE.fullmatch(ns)
                    or not anim_rel
                    or ".." in anim_rel.split("/")
                    or not anim_name
                    or not _is_hex_sha256(exp_sha)
                    or up_path is None
                    or not _is_regular_non_symlink(up_path)
                    or not up_path.as_posix().endswith("/" + anim_entry)
                    or anim_entry not in jar_names
                ):
                    ev_errors.append(f"Upstream resource-defect {eid} invalid geckolib animation metadata/paths")
                    continue
                up_bytes = up_path.read_bytes()
                jar_bytes = zf.read(anim_entry)
                if _sha256_bytes(up_bytes) != exp_sha or _sha256_bytes(jar_bytes) != exp_sha:
                    ev_errors.append(f"Upstream resource-defect {eid} animation JSON sha256 mismatch")
                    continue
                try:
                    anim_json = json.loads(jar_bytes.decode("utf-8-sig"))
                except Exception as exc:
                    ev_errors.append(f"Upstream resource-defect {eid} invalid animation JSON: {exc}")
                    continue
                anims = anim_json.get("animations") if isinstance(anim_json, dict) else None
                if not isinstance(anims, dict) or anim_name not in anims:
                    ev_errors.append(f"Upstream resource-defect {eid} animation {anim_name!r} absent in {anim_entry}")
                    continue
                msg = f"Unable to parse animation: {anim_name}"
                allowed_lanes = {"client"}
                expected_sev = "fatal"
                expected_spec["console"] = (WORKER_MAIN_THREAD_RE, "ERROR", "so.be.ge.GeckoLib/", msg, "fatal")
                expected_spec["game"] = (WORKER_MAIN_THREAD_RE, "ERROR", "software.bernie.geckolib.GeckoLib/", msg, "fatal")
                proof_ok = True

            elif kind == "mixin-multiple-constructors":
                mixin_cfg = str(entry.get("mixinConfig") or "")
                mixin_cls = str(entry.get("mixinClass") or "")
                selected_desc = str(entry.get("selectedDescriptor") or "")
                up_cfg_raw = entry.get("upstreamMixinConfigPath")
                cfg_sha = entry.get("mixinConfigSha256")
                up_src_raw = entry.get("upstreamSourcePath")
                port_src_raw = entry.get("portedSourcePath")
                src_sha = entry.get("sourceSha256")
                up_cfg = Path(str(up_cfg_raw)) if up_cfg_raw else None
                up_src = Path(str(up_src_raw)) if up_src_raw else None
                port_src = Path(str(port_src_raw)) if port_src_raw else None
                if (
                    not mixin_cfg
                    or "/" in mixin_cfg
                    or ".." in mixin_cfg
                    or not mixin_cls
                    or not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", mixin_cls)
                    or not selected_desc
                    or not _is_hex_sha256(cfg_sha)
                    or not _is_hex_sha256(src_sha)
                    or up_cfg is None
                    or not _is_regular_non_symlink(up_cfg)
                    or up_src is None
                    or not _is_regular_non_symlink(up_src)
                    or port_src is None
                    or not _is_regular_non_symlink(port_src)
                    or mixin_cfg not in jar_names
                ):
                    ev_errors.append(f"Upstream resource-defect {eid} invalid mixin-multiple-constructors metadata/paths")
                    continue
                if target_project_resolved is not None:
                    try:
                        port_src.resolve().relative_to(target_project_resolved)
                    except ValueError:
                        ev_errors.append(f"Upstream resource-defect {eid} portedSourcePath escapes targetProject")
                        continue
                up_cfg_b = up_cfg.read_bytes()
                jar_cfg_b = zf.read(mixin_cfg)
                if _sha256_bytes(up_cfg_b) != cfg_sha:
                    ev_errors.append(f"Upstream resource-defect {eid} upstream mixin config sha256 mismatch")
                    continue
                try:
                    up_mdata = json.loads(up_cfg_b.decode("utf-8-sig"))
                    mdata = json.loads(jar_cfg_b.decode("utf-8-sig"))
                except Exception as exc:
                    ev_errors.append(f"Upstream resource-defect {eid} invalid mixin config JSON: {exc}")
                    continue
                if up_mdata.get("package") != mdata.get("package"):
                    ev_errors.append(f"Upstream resource-defect {eid} mixin config package differs between upstream and JAR")
                    continue
                up_listed = []
                listed = []
                for sec in ("mixins", "client", "server"):
                    if up_mdata.get(sec) != mdata.get(sec):
                        ev_errors.append(f"Upstream resource-defect {eid} mixin config section {sec!r} differs between upstream and JAR")
                        up_listed = None
                        break
                    if isinstance(mdata.get(sec), list):
                        listed.extend(str(x) for x in mdata[sec])
                if up_listed is None:
                    continue
                if not any(x == mixin_cls or x.endswith("." + mixin_cls) for x in listed):
                    ev_errors.append(f"Upstream resource-defect {eid} {mixin_cls} not listed in {mixin_cfg}")
                    continue
                if _sha256(up_src) != src_sha or _sha256(port_src) != src_sha:
                    ev_errors.append(f"Upstream resource-defect {eid} mixin Java sha256 mismatch")
                    continue
                ctor_hits = re.findall(rf"\bpublic\s+{re.escape(mixin_cls)}\s*\(", up_src.read_text(encoding="utf-8", errors="replace"))
                if len(ctor_hits) < 2:
                    ev_errors.append(f"Upstream resource-defect {eid} {mixin_cls} has fewer than 2 constructors ({len(ctor_hits)})")
                    continue
                msg = f"Mixin {mixin_cfg}:{mixin_cls} has multiple constructors, {selected_desc} was selected"
                allowed_lanes = {"server-initial", "client", "server-reopen"}
                expected_spec["console"] = (MIXIN_THREAD_RE, "WARN", "mixin/", msg, "warning")
                expected_spec["game"] = (MIXIN_THREAD_RE, "WARN", "mixin/", msg, "warning")
                proof_ok = True

            elif kind == "jei-duplicate-vanilla-potion-subtype":
                up_src_raw = entry.get("upstreamSourcePath")
                port_src_raw = entry.get("portedSourcePath")
                up_sha = entry.get("upstreamSourceSha256")
                port_sha = entry.get("portedSourceSha256")
                src_line = entry.get("sourceLine")
                tab_name = str(entry.get("tabName") or "")
                dup_count = entry.get("duplicateCount")
                up_src = Path(str(up_src_raw)) if up_src_raw else None
                port_src = Path(str(port_src_raw)) if port_src_raw else None
                if (
                    tab_name not in JEI_DUP_DEBUG_ALLOW
                    or not isinstance(dup_count, int)
                    or isinstance(dup_count, bool)
                    or dup_count < 1
                    or not isinstance(src_line, int)
                    or isinstance(src_line, bool)
                    or src_line < 1
                    or not _is_hex_sha256(up_sha)
                    or not _is_hex_sha256(port_sha)
                    or up_src is None
                    or not _is_regular_non_symlink(up_src)
                    or port_src is None
                    or not _is_regular_non_symlink(port_src)
                ):
                    ev_errors.append(f"Upstream resource-defect {eid} invalid jei-duplicate-vanilla-potion-subtype metadata")
                    continue
                if target_project_resolved is not None:
                    try:
                        port_src.resolve().relative_to(target_project_resolved)
                    except ValueError:
                        ev_errors.append(f"Upstream resource-defect {eid} portedSourcePath escapes targetProject")
                        continue
                if _sha256(up_src) != up_sha or _sha256(port_src) != port_sha:
                    ev_errors.append(f"Upstream resource-defect {eid} potion source sha256 mismatch")
                    continue
                up_lines = up_src.read_text(encoding="utf-8", errors="replace").splitlines()
                port_lines = port_src.read_text(encoding="utf-8", errors="replace").splitlines()
                if src_line > len(up_lines) or src_line > len(port_lines):
                    ev_errors.append(f"Upstream resource-defect {eid} sourceLine {src_line} out of bounds")
                    continue
                if up_lines[src_line - 1].strip() != port_lines[src_line - 1].strip() or not VANILLA_LUCK_POTION_DECL_RE.search(up_lines[src_line - 1]):
                    ev_errors.append(f"Upstream resource-defect {eid} sourceLine {src_line} does not match vanilla luck potion registration")
                    continue
                msg = f"{dup_count} duplicate items were found in '{tab_name}' creative tab's: displayItems"
                dbg_log = run_dir / "client-debug.log"
                if _is_regular_non_symlink(dbg_log):
                    dbg_lines = dbg_log.read_text(encoding="utf-8", errors="replace").splitlines()
                    matched_dbg = False
                    for di, dl in enumerate(dbg_lines):
                        if msg in dl and "ItemStackListFactory/" in dl:
                            if di + 2 >= len(dbg_lines):
                                ev_errors.append(f"Upstream resource-defect {eid} truncated client-debug.log JEI entry")
                                break
                            item_list_line = dbg_lines[di + 2].strip()
                            if item_list_line not in JEI_DUP_DEBUG_ALLOW[tab_name]:
                                ev_errors.append(
                                    f"Upstream resource-defect {eid} unexpected duplicate items in client-debug.log: {item_list_line[:220]}"
                                )
                                break
                            matched_dbg = True
                    if not matched_dbg:
                        ev_errors.append(f"Upstream resource-defect {eid} client-debug.log missing matching JEI duplicate list for {tab_name!r}")
                        continue
                allowed_lanes = {"client"}
                expected_spec["console"] = (re.compile(r"^Render thread$"), "WARN", "me.je.li.pl.va.in.ItemStackListFactory/", msg, "warning")
                expected_spec["game"] = (re.compile(r"^Render thread$"), "WARN", "mezz.jei.library.plugins.vanilla.ingredients.ItemStackListFactory/", msg, "warning")
                proof_ok = True

            else:
                ev_errors.append(f"Upstream resource-defect {eid} unsupported kind: {kind!r}")
                continue

            if not proof_ok:
                continue

            lane_hits: dict[str, dict[str, int]] = {}
            for lm in log_matches:
                if not isinstance(lm, dict):
                    ev_errors.append(f"Upstream resource-defect {eid} logMatch is not an object")
                    continue
                lk = str(lm.get("logKey") or "")
                t_lines = lm.get("targetLines")
                if lk not in lane_by_log_key:
                    ev_errors.append(f"Upstream resource-defect {eid} invalid logKey: {lk!r}")
                    continue
                lane, log_kind = lane_by_log_key[lk]
                eff_lane = "client" if lane == "client-reopen" else lane
                if eff_lane not in allowed_lanes:
                    ev_errors.append(f"Upstream resource-defect {eid} lane {lane!r} not allowed for {kind}")
                    continue
                if lm.get("targetLogSha256") != target_manifest.get(f"{lk}Sha256"):
                    ev_errors.append(f"Upstream resource-defect {eid} targetLogSha256 mismatch for {lk}")
                    continue
                lines = log_lines_cache.get(lk)
                reload_pair_mode = (
                    kind == "missing-datapack-tag"
                    and lane == "server-initial"
                    and target_manifest.get("verifyDatapackReload") is True
                    and isinstance(t_lines, list)
                    and len(t_lines) == 2
                )
                if reload_pair_mode:
                    if lines is None or not all(isinstance(x, int) for x in t_lines) or t_lines[0] >= t_lines[1]:
                        ev_errors.append(f"Upstream resource-defect {eid} {lk} reload targetLines must be 2 strictly increasing integers")
                        continue
                    ln0, ln1 = t_lines[0], t_lines[1]
                    if ln0 < 1 or ln1 > len(lines):
                        ev_errors.append(f"Upstream resource-defect {eid} {lk}:{t_lines} out of bounds")
                        continue
                    hdr_ln = _find_server_reload_marker_line(lines, log_kind)
                    if hdr_ln is None or not (ln0 < hdr_ln < ln1):
                        ev_errors.append(
                            f"Upstream resource-defect {eid} {lk}:{t_lines} missing reload marker between startup and reload lines (marker={hdr_ln})"
                        )
                        continue
                    _th_re, exp_lvl, exp_logger, exp_msg, exp_sev = expected_spec[log_kind]
                    pair_ok = True
                    for ln_i, exp_thr in ((ln0, "main"), (ln1, "Server thread")):
                        clean_i = ANSI_RE.sub("", lines[ln_i - 1])
                        p_i = _parse_event(clean_i, log_kind)
                        if (
                            _matches_fatal_pattern(clean_i)
                            or p_i is None
                            or p_i["level"] != exp_lvl
                            or p_i["thread"] != exp_thr
                            or p_i["logger"] != exp_logger
                            or p_i["message"].rstrip() != exp_msg
                        ):
                            ev_errors.append(
                                f"Upstream resource-defect {eid} {lk}:{ln_i} does not match expected {kind} on {exp_thr}: {clean_i.strip()[:220]}"
                            )
                            pair_ok = False
                    if not pair_ok:
                        continue
                    total_occ = 0
                    for scan in lines:
                        sp = _parse_event(ANSI_RE.sub("", scan), log_kind)
                        if (
                            sp is not None
                            and sp["level"] == exp_lvl
                            and sp["logger"] == exp_logger
                            and sp["message"].rstrip() == exp_msg
                        ):
                            total_occ += 1
                    if total_occ != 2:
                        ev_errors.append(
                            f"Upstream resource-defect {eid} {lk} reload count mismatch: expected 2, found {total_occ}"
                        )
                        continue
                    lane_hits.setdefault(lane, {"console": 0, "game": 0})[log_kind] += 2
                    for ln_i in (ln0, ln1):
                        attr_map[(lk, ln_i)] = {
                            "id": eid,
                            "kind": f"upstream-resource-defect:{kind}",
                            "category": "upstream",
                            "severity": exp_sev,
                            "message": exp_msg,
                            "evidencePath": str(evidence_path),
                            "evidenceSha256": ev_sha,
                            "blocksAcceptance": False,
                        }
                    continue

                if not isinstance(t_lines, list) or len(t_lines) != 1 or not isinstance(t_lines[0], int):
                    ev_errors.append(f"Upstream resource-defect {eid} {lk} targetLines must contain exactly 1 integer")
                    continue
                ln = t_lines[0]
                if lines is None or ln < 1 or ln > len(lines):
                    ev_errors.append(f"Upstream resource-defect {eid} {lk}:{ln} out of bounds")
                    continue
                th_re, exp_lvl, exp_logger, exp_msg, exp_sev = expected_spec[log_kind]
                clean = ANSI_RE.sub("", lines[ln - 1])
                p = _parse_event(clean, log_kind)
                if (
                    _matches_fatal_pattern(clean)
                    or p is None
                    or p["level"] != exp_lvl
                    or not th_re.fullmatch(p["thread"])
                    or p["logger"] != exp_logger
                    or p["message"].rstrip() != exp_msg
                ):
                    ev_errors.append(
                        f"Upstream resource-defect {eid} {lk}:{ln} does not match expected {kind}: {clean.strip()[:220]}"
                    )
                    continue
                total_occ = 0
                for scan in lines:
                    sp = _parse_event(ANSI_RE.sub("", scan), log_kind)
                    if (
                        sp is not None
                        and sp["level"] == exp_lvl
                        and sp["logger"] == exp_logger
                        and sp["message"].rstrip() == exp_msg
                    ):
                        total_occ += 1
                if total_occ != 1:
                    ev_errors.append(
                        f"Upstream resource-defect {eid} {lk} count mismatch: expected 1, found {total_occ}"
                    )
                    continue
                lane_hits.setdefault(lane, {"console": 0, "game": 0})[log_kind] += 1
                attr_map[(lk, ln)] = {
                    "id": eid,
                    "kind": f"upstream-resource-defect:{kind}",
                    "category": "upstream",
                    "severity": exp_sev,
                    "message": exp_msg,
                    "evidencePath": str(evidence_path),
                    "evidenceSha256": ev_sha,
                    "blocksAcceptance": False,
                }
            for lane, hits in lane_hits.items():
                if hits["console"] <= 0 or hits["console"] != hits["game"]:
                    ev_errors.append(
                        f"Upstream resource-defect {eid} lane {lane} requires paired console/game matches (got {hits})"
                    )

    if ev_errors:
        errors.extend(ev_errors)
        return {}, None
    return attr_map, {
        "evidencePath": str(evidence_path),
        "evidenceSha256": ev_sha,
        "targetJarSha256": tgt_sha,
        "entryCount": len(entries),
        "matchedLineCount": len(attr_map),
    }


def _audit_log_pair(
    *,
    lane: str,
    console_key: str,
    console_lines: list[str],
    game_key: str,
    game_lines: list[str],
    target_namespaces: list[str],
    offline_ok: bool,
    vanilla_sounds: dict | None,
    shader_evidence: dict | None,
    vanilla_control_counts: dict[tuple[tuple[str, str], str], int] | None,
    dependency_control_counts: dict[tuple[str, str, str, str, str, str], int],
    dependency_control_fatal_notices: dict[tuple[str, str, str], dict] | None = None,
    upstream_invalid_pack_map: dict[tuple[str, int], dict] | None = None,
    used_upstream_invalid_pack: list[tuple[str, int]],
    upstream_config_range_map: dict[tuple[str, int], dict],
    used_upstream_config_range: list[tuple[str, int]],
    upstream_resource_defect_map: dict[tuple[str, int], dict],
    used_upstream_resource_defect: list[tuple[str, int]],
    findings: list[dict],
    allowed: list[dict],
    preexisting_vanilla: list[dict],
    preexisting_dependency: list[dict],
    preexisting_upstream: list[dict],
    errors: list[str],
) -> None:
    datapack_pats = [
        re.compile(rf"(?:Parsing error loading recipe|Couldn't parse loot table|Couldn't parse loot modifier|Parsing error loading biome modifier|Parsing error loading.*?) {re.escape(ns)}:")
        for ns in target_namespaces
    ]

    console_cfg_headers = _forge_config_header_indices(console_lines, "console", lane)
    game_cfg_headers = _forge_config_header_indices(game_lines, "game", lane)

    vanilla_counts: dict[str, Counter[tuple[str, str]]] = {"console": Counter(), "game": Counter()}
    if lane == "client":
        for log_kind, lines in (("console", console_lines), ("game", game_lines)):
            for line in lines:
                clean_line = ANSI_RE.sub("", line)
                if _detect_line_severity(clean_line, datapack_pats) != "warning":
                    continue
                parts = _parse_event(clean_line, log_kind)
                v_attr = _vanilla_functional_attribution(lane, parts, vanilla_sounds, shader_evidence, log_kind)
                if v_attr is not None:
                    vanilla_counts[log_kind][_vanilla_key(v_attr)] += 1

    dep_pair_counts: dict[str, Counter[tuple[str, str, str]]] = {"console": Counter(), "game": Counter()}
    if dependency_control_counts:
        for log_kind, lines in (("console", console_lines), ("game", game_lines)):
            for line in lines:
                clean_line = ANSI_RE.sub("", line)
                if _matches_fatal_pattern(clean_line):
                    continue
                if _detect_line_severity(clean_line, datapack_pats) != "warning":
                    continue
                parts = _parse_event(clean_line, log_kind)
                if parts is None:
                    continue
                nt = _normalize_worker_thread(parts["thread"])
                msg = parts["message"].rstrip()
                d_key = (lane, log_kind, nt, parts["level"], parts["logger"], msg)
                if d_key in dependency_control_counts:
                    dep_pair_counts[log_kind][(nt, parts["level"], msg)] += 1

    dep_fatal_pair_counts: dict[str, Counter[str]] = {"console": Counter(), "game": Counter()}
    if lane != "gametest" and dependency_control_fatal_notices:
        for log_kind, lines in (("console", console_lines), ("game", game_lines)):
            for line in lines:
                clean_line = ANSI_RE.sub("", line)
                if _matches_fatal_pattern(clean_line):
                    continue
                if _detect_line_severity(clean_line, datapack_pats) != "fatal":
                    continue
                parts = _parse_event(clean_line, log_kind)
                if parts is None or parts["level"] != "FATAL" or not CONFIG_WATCHER_THREAD_RE.fullmatch(parts["thread"]):
                    continue
                msg = parts["message"].rstrip()
                fmeta = dependency_control_fatal_notices.get((log_kind, parts["logger"], msg))
                if fmeta is not None:
                    dep_fatal_pair_counts[log_kind][fmeta["id"]] += 1

    console_finding_keys: Counter = Counter()
    for log_kind, log_key, lines, cfg_headers in (
        ("console", console_key, console_lines, console_cfg_headers),
        ("game", game_key, game_lines, game_cfg_headers),
    ):
        for idx, line in enumerate(lines):
            line_no = idx + 1
            clean_line = ANSI_RE.sub("", line)
            severity = _detect_line_severity(clean_line, datapack_pats)
            if severity is None:
                continue
            parts = _parse_event(clean_line, log_kind)
            dkey = _diagnostic_key(clean_line, parts)

            if severity == "warning":
                cond_id, note = _classify_allowed_noise(
                    lane=lane,
                    log_kind=log_kind,
                    line_index=idx,
                    raw_line=clean_line,
                    parts=parts,
                    allowed_cfg_headers=cfg_headers,
                    offline_ok=offline_ok,
                )
                if cond_id is not None:
                    allowed.append({
                        "lane": lane,
                        "log": log_kind,
                        "logKey": log_key,
                        "line": line_no,
                        "conditionId": cond_id,
                        "note": note,
                        "text": clean_line.strip(),
                    })
                    continue

            v_attr = _vanilla_functional_attribution(lane, parts, vanilla_sounds, shader_evidence, log_kind) if severity == "warning" else None
            if v_attr is not None:
                vkey = _vanilla_key(v_attr)
                c_n = vanilla_counts["console"][vkey]
                g_n = vanilla_counts["game"][vkey]
                counts_match = c_n > 0 and c_n == g_n
                if vanilla_control_counts is not None:
                    ctrl_c = vanilla_control_counts.get((vkey, "console"), 0)
                    ctrl_g = vanilla_control_counts.get((vkey, "game"), 0)
                    within_cap = ctrl_c > 0 and ctrl_c == ctrl_g and c_n <= ctrl_c and g_n <= ctrl_g
                    ctrl_meta = {"console": ctrl_c, "game": ctrl_g}
                else:
                    within_cap = (
                        (c_n == 1 and g_n == 1)
                        if v_attr["kind"] in ("vanilla-missing-sound-event", "vanilla-emissive-shader-sampler2")
                        else True
                    )
                    ctrl_meta = None
                if counts_match and within_cap:
                    ev_copy = dict(v_attr)
                    ev_copy["attributionOnly"] = False
                    ev_copy["blocksAcceptance"] = False
                    ev_copy["counts"] = {"console": c_n, "game": g_n, "control": ctrl_meta}
                    preexisting_vanilla.append({
                        "lane": lane,
                        "log": log_kind,
                        "logKey": log_key,
                        "line": line_no,
                        "severity": severity,
                        "category": "vanilla",
                        "conditionId": f"{v_attr['kind']}:{vkey[1]}",
                        "blocksAcceptance": False,
                        "vanillaEvidence": ev_copy,
                        "text": clean_line.strip()[:400],
                    })
                    continue

            if severity == "warning" and parts is not None and not _matches_fatal_pattern(clean_line) and dependency_control_counts:
                nt = _normalize_worker_thread(parts["thread"])
                msg = parts["message"].rstrip()
                dc_key = (lane, log_kind, nt, parts["level"], parts["logger"], msg)
                if dc_key in dependency_control_counts:
                    pk = (nt, parts["level"], msg)
                    c_n = dep_pair_counts["console"][pk]
                    g_n = dep_pair_counts["game"][pk]
                    ctrl_n = dependency_control_counts[dc_key]
                    if c_n > 0 and c_n == g_n and c_n <= ctrl_n and g_n <= ctrl_n:
                        preexisting_dependency.append({
                            "lane": lane,
                            "log": log_kind,
                            "logKey": log_key,
                            "line": line_no,
                            "severity": severity,
                            "category": "dependency",
                            "conditionId": f"dependency-control:{parts['logger']}:{msg[:60]}",
                            "blocksAcceptance": False,
                            "counts": {"console": c_n, "game": g_n, "control": ctrl_n},
                            "text": clean_line.strip()[:400],
                        })
                        continue

            if (
                severity == "fatal"
                and lane != "gametest"
                and parts is not None
                and not _matches_fatal_pattern(clean_line)
                and parts["level"] == "FATAL"
                and CONFIG_WATCHER_THREAD_RE.fullmatch(parts["thread"])
                and dependency_control_fatal_notices
            ):
                msg = parts["message"].rstrip()
                fmeta = dependency_control_fatal_notices.get((log_kind, parts["logger"], msg))
                if fmeta is not None:
                    fid = str(fmeta["id"])
                    c_n = dep_fatal_pair_counts["console"][fid]
                    g_n = dep_fatal_pair_counts["game"][fid]
                    side = "server" if lane in ("server-initial", "server-reopen") else "client"
                    side_max_map = fmeta.get("controlSideMax") or {}
                    lane_cap = int(side_max_map.get(side, 0))
                    if lane_cap > 0 and c_n > 0 and c_n == g_n and c_n <= lane_cap:
                        preexisting_dependency.append({
                            "lane": lane,
                            "log": log_kind,
                            "logKey": log_key,
                            "line": line_no,
                            "severity": severity,
                            "category": "dependency",
                            "conditionId": fid,
                            "blocksAcceptance": False,
                            "bytecodeEvidence": {
                                "jarName": fmeta["jarName"],
                                "jarSha256": fmeta["jarSha256"],
                                "jarRuntimePayloadSha256": fmeta["jarRuntimePayloadSha256"],
                                "className": fmeta["className"],
                                "controlDir": fmeta["controlDir"],
                                "controlManifestSha256": fmeta["controlManifestSha256"],
                            },
                            "counts": {
                                "console": c_n,
                                "game": g_n,
                                "laneCap": lane_cap,
                                "side": side,
                                "controlSideMax": dict(side_max_map),
                                "controlTotal": fmeta["controlTotal"],
                            },
                            "text": clean_line.strip()[:400],
                        })
                        continue

            up_ev = (upstream_invalid_pack_map or {}).get((log_key, line_no))
            if up_ev is not None and severity == "fatal" and not _matches_fatal_pattern(clean_line):
                used_upstream_invalid_pack.append((log_key, line_no))
                preexisting_upstream.append({
                    "lane": lane,
                    "log": log_kind,
                    "logKey": log_key,
                    "line": line_no,
                    "severity": severity,
                    "category": "upstream",
                    "conditionId": up_ev["id"],
                    "blocksAcceptance": False,
                    "upstreamEvidence": dict(up_ev),
                    "text": clean_line.strip()[:400],
                })
                continue

            cfg_ev = upstream_config_range_map.get((log_key, line_no))
            if cfg_ev is not None and severity == "warning" and not _matches_fatal_pattern(clean_line):
                used_upstream_config_range.append((log_key, line_no))
                preexisting_upstream.append({
                    "lane": lane,
                    "log": log_kind,
                    "logKey": log_key,
                    "line": line_no,
                    "severity": severity,
                    "category": "upstream",
                    "conditionId": cfg_ev["id"],
                    "blocksAcceptance": False,
                    "upstreamEvidence": dict(cfg_ev),
                    "text": clean_line.strip()[:400],
                })
                continue

            res_ev = upstream_resource_defect_map.get((log_key, line_no))
            if res_ev is not None and severity == res_ev.get("severity") and not _matches_fatal_pattern(clean_line):
                used_upstream_resource_defect.append((log_key, line_no))
                preexisting_upstream.append({
                    "lane": lane,
                    "log": log_kind,
                    "logKey": log_key,
                    "line": line_no,
                    "severity": severity,
                    "category": "upstream",
                    "conditionId": res_ev["id"],
                    "blocksAcceptance": False,
                    "upstreamEvidence": dict(res_ev),
                    "text": clean_line.strip()[:400],
                })
                continue

            is_game_only = False
            if log_kind == "console":
                console_finding_keys[dkey] += 1
            else:
                if console_finding_keys[dkey] > 0:
                    console_finding_keys[dkey] -= 1
                else:
                    is_game_only = True

            finding: dict = {
                "lane": lane,
                "log": log_kind,
                "logKey": log_key,
                "line": line_no,
                "severity": severity,
                "blocksAcceptance": True,
                "text": clean_line.strip()[:400],
            }
            if v_attr is not None:
                finding["vanillaAttribution"] = dict(v_attr)
                finding["vanillaAttribution"]["reasonNotQualified"] = (
                    "console/game count mismatch or exceeded vanilla control baseline"
                )
            findings.append(finding)
            suffix = f" [vanilla-unqualified: {finding['vanillaAttribution']['kind']}]" if "vanillaAttribution" in finding else ""
            sev_label = f"game-log-only {finding['severity']}" if is_game_only else finding["severity"]
            errors.append(f"{log_key}:{line_no} ({sev_label}): {clean_line.strip()[:220]}{suffix}")


SERVER_RELOAD_HDR_MSG = "[ModPorterProbe: Reloading!]"
SERVER_RELOAD_RECIPES_RE = re.compile(r"^Loaded \d+ recipes$")
SERVER_RELOAD_ADV_RE = re.compile(r"^Loaded \d+ advancements$")
CLIENT_RELOAD_CHAT_MSG = "[System] [CHAT] Reloading!"
CLIENT_REOPEN_REQUIRED_KEYS = (
    "clientReopenExit",
    "clientReopenReceipt",
    "clientReopenIsolationReceipt",
    "clientReopenScreenshotPath",
    "clientReopenLog",
    "clientReopenLogSha256",
    "clientReopenGameLog",
    "clientReopenGameLogSha256",
)


def _find_server_reload_marker_line(lines: list[str], log_kind: str) -> int | None:
    exp_logger = "minecraft/MinecraftServer" if log_kind == "console" else "net.minecraft.server.MinecraftServer/"
    for idx, line in enumerate(lines):
        p = _parse_event(ANSI_RE.sub("", line), log_kind)
        if p is not None and p["level"] == "INFO" and p["thread"] == "Server thread" and p["logger"] == exp_logger and p["message"].rstrip() == SERVER_RELOAD_HDR_MSG:
            return idx + 1
    return None


def _verify_datapack_reload_raw_logs(
    manifest: dict,
    prefix: str,
    errors: list[str],
    *,
    log_cache: dict[str, list[str] | None] | None = None,
) -> bool:
    ok = True
    def _get_lines(key: str, sha_key: str) -> list[str] | None:
        if log_cache is not None and key in log_cache:
            return log_cache[key]
        _, ls = _verify_log_file(manifest, key, sha_key, f"{prefix}{key}", errors)
        if log_cache is not None:
            log_cache[key] = ls
        return ls

    for log_kind, key, sha_key in (
        ("console", "serverInitialLog", "serverInitialLogSha256"),
        ("game", "serverInitialGameLog", "serverInitialGameLogSha256"),
    ):
        lines = _get_lines(key, sha_key)
        if lines is None:
            ok = False
            continue
        hdr = _find_server_reload_marker_line(lines, log_kind)
        if hdr is None:
            errors.append(f"{prefix}missing server reload marker '[ModPorterProbe: Reloading!]' in {key}")
            ok = False
            continue
        rec_logger = "minecraft/RecipeManager" if log_kind == "console" else "net.minecraft.world.item.crafting.RecipeManager/"
        adv_logger = "minecraft/AdvancementList" if log_kind == "console" else "net.minecraft.advancements.AdvancementList/"
        saw_recipes = False
        saw_adv = False
        for line in lines[hdr:]:
            p = _parse_event(ANSI_RE.sub("", line), log_kind)
            if p is None or p["level"] != "INFO" or p["thread"] != "Server thread":
                continue
            msg = p["message"].rstrip()
            if p["logger"] == rec_logger and SERVER_RELOAD_RECIPES_RE.fullmatch(msg):
                saw_recipes = True
            elif p["logger"] == adv_logger and SERVER_RELOAD_ADV_RE.fullmatch(msg):
                saw_adv = True
        if not saw_recipes:
            errors.append(f"{prefix}missing 'Loaded <N> recipes' on Server thread after reload marker in {key}")
            ok = False
        if not saw_adv:
            errors.append(f"{prefix}missing 'Loaded <N> advancements' on Server thread after reload marker in {key}")
            ok = False

    for log_kind, key, sha_key in (
        ("console", "clientLog", "clientLogSha256"),
        ("game", "clientGameLog", "clientGameLogSha256"),
    ):
        lines = _get_lines(key, sha_key)
        if lines is None:
            ok = False
            continue
        chat_logger = "minecraft/ChatComponent" if log_kind == "console" else "net.minecraft.client.gui.components.ChatComponent/"
        saw_chat = False
        for line in lines:
            p = _parse_event(ANSI_RE.sub("", line), log_kind)
            if p is not None and p["level"] == "INFO" and p["thread"] == "Render thread" and p["logger"] == chat_logger and p["message"].rstrip() == CLIENT_RELOAD_CHAT_MSG:
                saw_chat = True
                break
        if not saw_chat:
            errors.append(f"{prefix}missing client '[System] [CHAT] Reloading!' confirmation in {key}")
            ok = False
    return ok


def _compute_expected_runtime_key(manifest: dict, target_namespaces: list[str], candidate_payload_sha: str) -> str:
    extra_mods = manifest.get("extraModPayloads") or []
    scen = (
        ("paired-player-placement-v1" if manifest.get("playerPlacement") is True else "paired-silent-world-v1")
        + ("+reopen-client" if manifest.get("verifyClientReopen") is True else "")
        + ("+reload" if manifest.get("verifyDatapackReload") is True else "")
    )
    return fingerprint({
        "format": "modporter.native-payload.v1",
        "route": "forge-1.19.2-to-forge-1.20.1",
        "case": ",".join(target_namespaces),
        "candidate": candidate_payload_sha,
        "dependencies": [(str(e["name"]), str(e["runtimePayloadSha256"])) for e in extra_mods],
        "environment": f"forge-{PINNED_FORGE_VERSION}-jdk17",
        "scenario": scen,
    })


def _load_and_verify_acceptance_contract(
    contract_path: Path,
    manifest: dict,
    srv_init: dict | None,
    errors: list[str],
) -> tuple[dict | None, dict | None]:
    obj = _load_json(contract_path, "acceptance contract", errors)
    if obj is None:
        return None, None
    c_errors: list[str] = []
    if obj.get("schema") != "modporter.forge1201-acceptance-contract.v1":
        c_errors.append(f"Unsupported acceptance contract schema: {obj.get('schema')!r}")
    if obj.get("route") != "forge-1.19.2-to-forge-1.20.1":
        c_errors.append(f"Acceptance contract route mismatch: {obj.get('route')!r}")
    req_targets = obj.get("targetModIds")
    if not isinstance(req_targets, list) or not req_targets or not all(isinstance(x, str) and x for x in req_targets):
        c_errors.append("Acceptance contract targetModIds must be a non-empty list of strings")
    elif srv_init is not None:
        actual_targets = [str(x) for x in (srv_init.get("targetModIds") or [])]
        if actual_targets != req_targets:
            c_errors.append(f"Acceptance contract targetModIds mismatch: expected {req_targets}, got {actual_targets}")
    for flag in ("verifyClientReopen", "verifyDatapackReload", "playerPlacement"):
        if not isinstance(obj.get(flag), bool):
            c_errors.append(f"Acceptance contract {flag} must be a boolean")
        else:
            actual_flag = manifest.get(flag) is True
            if actual_flag != obj[flag]:
                c_errors.append(f"Acceptance contract {flag} mismatch: required {obj[flag]}, manifest has {manifest.get(flag)!r}")
    if "requireReloadSyncReceipt" in obj and not isinstance(obj["requireReloadSyncReceipt"], bool):
        c_errors.append("Acceptance contract requireReloadSyncReceipt must be a boolean")
    if "clientOnlyTarget" in obj:
        if not isinstance(obj["clientOnlyTarget"], bool):
            c_errors.append("Acceptance contract clientOnlyTarget must be a boolean")
        elif (manifest.get("clientOnlyTarget") is True) != obj["clientOnlyTarget"]:
            c_errors.append(
                f"Acceptance contract clientOnlyTarget mismatch: expected {obj['clientOnlyTarget']}, got {manifest.get('clientOnlyTarget')!r}"
            )
    for hk in (
        "productionJarSha256",
        "productionJarRuntimePayloadSha256",
        "targetUserdevJarSha256",
        "targetUserdevJarRuntimePayloadSha256",
    ):
        if hk in obj and not _is_hex_sha256(obj[hk]):
            c_errors.append(f"Acceptance contract {hk} must be a 64-char hex sha256")
    req_extras = obj.get("orderedExtraModPayloads")
    if not isinstance(req_extras, list):
        c_errors.append("Acceptance contract orderedExtraModPayloads must be a list")
    else:
        norm_req: list[tuple[str, str, str]] = []
        for idx, item in enumerate(req_extras):
            if (
                not isinstance(item, dict)
                or not item.get("name")
                or not _is_hex_sha256(item.get("sha256"))
                or not _is_hex_sha256(item.get("runtimePayloadSha256"))
            ):
                c_errors.append(f"Acceptance contract orderedExtraModPayloads[{idx}] missing valid name/sha256/runtimePayloadSha256")
            else:
                norm_req.append((str(item["name"]), str(item["sha256"]), str(item["runtimePayloadSha256"])))
        actual_extras = manifest.get("extraModPayloads") or []
        norm_act = [
            (str(i.get("name")), str(i.get("sha256")), str(i.get("runtimePayloadSha256")))
            for i in actual_extras
            if isinstance(i, dict)
        ]
        if len(norm_req) == len(req_extras) and norm_act != norm_req:
            c_errors.append(f"Acceptance contract orderedExtraModPayloads mismatch: expected {norm_req}, got {norm_act}")
    if c_errors:
        errors.extend(c_errors)
        return obj, None
    return obj, {
        "contractPath": str(contract_path),
        "contractSha256": _sha256(contract_path),
        "schema": obj.get("schema"),
        "route": obj.get("route"),
        "targetModIds": list(req_targets),
        "verifyClientReopen": obj.get("verifyClientReopen"),
        "verifyDatapackReload": obj.get("verifyDatapackReload"),
        "playerPlacement": obj.get("playerPlacement"),
        "requireReloadSyncReceipt": obj.get("requireReloadSyncReceipt") is True,
        "productionJarSha256": obj.get("productionJarSha256"),
        "productionJarRuntimePayloadSha256": obj.get("productionJarRuntimePayloadSha256"),
        "targetUserdevJarSha256": obj.get("targetUserdevJarSha256"),
        "targetUserdevJarRuntimePayloadSha256": obj.get("targetUserdevJarRuntimePayloadSha256"),
    }


def _verify_userdev_matches_production_structure(
    prod_jar: Path,
    userdev_jar: Path,
    errors: list[str],
) -> None:
    try:
        with zipfile.ZipFile(prod_jar, "r") as zp, zipfile.ZipFile(userdev_jar, "r") as zu:
            def _is_sig(name: str) -> bool:
                up = name.upper()
                return up.startswith("META-INF/") and (
                    up.endswith((".SF", ".RSA", ".DSA", ".EC")) or up.startswith("META-INF/SIG-")
                )

            p_cls = {n for n in zp.namelist() if not n.endswith("/") and n.endswith(".class")}
            u_cls = {n for n in zu.namelist() if not n.endswith("/") and n.endswith(".class")}
            if p_cls != u_cls:
                errors.append(
                    f"target-userdev.jar class set mismatch vs productionJar: "
                    f"only_prod={len(p_cls - u_cls)}, only_userdev={len(u_cls - p_cls)}"
                )
            p_non = {
                n: zp.read(n)
                for n in zp.namelist()
                if not n.endswith("/") and not n.endswith(".class") and not _is_sig(n)
            }
            u_non = {
                n: zu.read(n)
                for n in zu.namelist()
                if not n.endswith("/") and not n.endswith(".class") and not _is_sig(n)
            }
            diff_keys = sorted(k for k in (set(p_non) | set(u_non)) if p_non.get(k) != u_non.get(k))
            if diff_keys:
                errors.append(
                    f"target-userdev.jar non-class entries differ from productionJar: {diff_keys[:8]}"
                )
    except Exception as exc:
        errors.append(f"Failed comparing target-userdev.jar with productionJar: {exc}")


def _jar_has_mods_toml(jar_path: Path) -> bool:
    try:
        with zipfile.ZipFile(jar_path, "r") as zf:
            return "META-INF/mods.toml" in zf.namelist()
    except zipfile.BadZipFile:
        return False


def _find_converted_production_jar(project_dir: Path) -> Path | None:
    jar_dirs: list[Path] = []
    for rel in (
        Path("build/libs"),
        Path("build/distributions"),
        *([p / "build" / "libs" for p in sorted(project_dir.glob("*")) if p.is_dir()]),
        *([p / "build" / "distributions" for p in sorted(project_dir.glob("*")) if p.is_dir()]),
        *([p / "build" / "libs" for p in sorted(project_dir.glob("*/*")) if p.is_dir()]),
        *([p / "build" / "distributions" for p in sorted(project_dir.glob("*/*")) if p.is_dir()]),
    ):
        cand = project_dir / rel
        if cand.is_dir() and cand not in jar_dirs:
            jar_dirs.append(cand)
    candidates = [
        p for d in jar_dirs for p in sorted(d.glob("*.jar"))
        if _is_regular_non_symlink(p)
        and not any(p.name.endswith(s) for s in ("-sources.jar", "-javadoc.jar", "-dev.jar", "-api.jar", "-nodep.jar"))
    ]
    if not candidates:
        return None
    candidates.sort(key=lambda p: (0 if _jar_has_mods_toml(p) else 1, len(p.name), p.name))
    return candidates[0]


def _extract_project_source_mod_ids(project_dir: Path) -> set[str]:
    ids: set[str] = set()
    for toml_path in sorted(project_dir.rglob("META-INF/mods.toml")):
        parts = toml_path.relative_to(project_dir).parts
        if parts and parts[0] in ("build", ".gradle"):
            continue
        try:
            data = tomllib.loads(toml_path.read_text(encoding="utf-8-sig"))
            for mod in data.get("mods", []) or []:
                if isinstance(mod, dict) and mod.get("modId"):
                    mid = str(mod["modId"])
                    if "${" not in mid:
                        ids.add(mid)
        except Exception:
            continue
    return ids


def _mod_root_from_jar(project_dir: Path, production_jar: Path) -> Path:
    parent = production_jar.parent
    if parent.name in ("libs", "distributions") and parent.parent.name == "build":
        return parent.parent.parent
    return project_dir


def _verify_userdev_matches_compiled_classes(
    mod_root: Path,
    userdev_jar: Path,
    errors: list[str],
    label: str = "target-userdev.jar",
) -> None:
    classes_dir = mod_root / "build" / "classes" / "java" / "main"
    if not classes_dir.is_dir():
        return
    class_files = sorted(p for p in classes_dir.rglob("*.class") if _is_regular_non_symlink(p))
    if not class_files:
        return
    try:
        with zipfile.ZipFile(userdev_jar, "r") as zu:
            u_names = set(zu.namelist())
            mismatched: list[str] = []
            for cf in class_files:
                rel = cf.relative_to(classes_dir).as_posix()
                if rel not in u_names or zu.read(rel) != cf.read_bytes():
                    mismatched.append(rel)
            if mismatched:
                errors.append(
                    f"{label} compiled .class bytes differ from {classes_dir}: "
                    f"{len(mismatched)} mismatched (e.g. {mismatched[:5]})"
                )
    except Exception as exc:
        errors.append(f"Failed verifying {label} against compiled classes at {classes_dir}: {exc}")


def _check_optional_file_sha256(manifest: dict, path_key: str, sha_key: str, label: str, errors: list[str]) -> None:
    expected = manifest.get(sha_key)
    if expected is None:
        return
    if not _is_hex_sha256(expected):
        errors.append(f"Invalid {sha_key} in run-manifest.json: {expected!r}")
        return
    raw_path = manifest.get(path_key)
    if not isinstance(raw_path, str) or not raw_path.strip():
        errors.append(f"{sha_key} present without {path_key}")
        return
    p = Path(raw_path)
    if not _is_regular_non_symlink(p):
        errors.append(f"Missing or linked {label}: {p}")
        return
    actual = _sha256(p)
    if actual != expected:
        errors.append(f"{label} SHA-256 mismatch ({sha_key}): expected {expected}, got {actual}")


def _check_artifact_colocation(manifest: dict, path_keys: tuple[str, ...], label: str, errors: list[str]) -> Path | None:
    parents: set[Path] = set()
    by_parent: dict[Path, list[str]] = {}
    for pk in path_keys:
        raw = manifest.get(pk)
        if not isinstance(raw, str) or not raw.strip():
            continue
        p = Path(raw).resolve()
        parents.add(p.parent)
        by_parent.setdefault(p.parent, []).append(pk)
    if len(parents) > 1:
        summary = ", ".join(f"{d} ({','.join(ks)})" for d, ks in sorted(by_parent.items(), key=lambda kv: str(kv[0])))
        errors.append(f"{label} receipts/logs/artifacts come from different directories: {summary}")
        return None
    return next(iter(parents)) if parents else None


def _verify_raw_log_lifecycle(
    mc_version: str,
    manifest: dict,
    log_lines: dict[str, list[str] | None],
    *,
    verify_client_reopen: bool,
    label_prefix: str,
    errors: list[str],
) -> None:
    port = manifest.get("port")
    port_str = str(port) if isinstance(port, int) and port > 0 else None
    for lk in ("serverInitialLog", "serverInitialGameLog"):
        lines = log_lines.get(lk)
        if lines is None:
            continue
        text = "\n".join(lines)
        if f"Starting minecraft server version {mc_version}" not in text:
            errors.append(f"{label_prefix}{lk} missing server version marker {mc_version}")
        if port_str and f"Starting Minecraft server on 127.0.0.1:{port_str}" not in text:
            errors.append(f"{label_prefix}{lk} missing server bind port 127.0.0.1:{port_str}")
        if "ModPorterProbe joined the game" not in text:
            errors.append(f"{label_prefix}{lk} missing paired client join log line")
        if "Stopping server" not in text:
            errors.append(f"{label_prefix}{lk} missing clean server stop log line")
    for lk in ("clientLog", "clientGameLog"):
        lines = log_lines.get(lk)
        if lines is None:
            continue
        text = "\n".join(lines)
        if "Setting user: ModPorterProbe" not in text:
            errors.append(f"{label_prefix}{lk} missing ModPorterProbe client user marker")
        if port_str and f"Connecting to 127.0.0.1, {port_str}" not in text:
            errors.append(f"{label_prefix}{lk} missing client connect port 127.0.0.1, {port_str}")

    reopen_port = manifest.get("reopenPort")
    reopen_port_str = str(reopen_port) if isinstance(reopen_port, int) and reopen_port > 0 else None
    detected_reopen_ports: set[str] = set()
    for lk in ("serverReopenLog", "serverReopenGameLog"):
        lines = log_lines.get(lk)
        if lines is None:
            continue
        text = "\n".join(lines)
        if f"Starting minecraft server version {mc_version}" not in text:
            errors.append(f"{label_prefix}{lk} missing reopen server version marker {mc_version}")
        if "Done (" not in text or "Stopping server" not in text:
            errors.append(f"{label_prefix}{lk} missing reopen Done/Stopping lifecycle markers")
        if verify_client_reopen:
            if "ModPorterProbe joined the game" not in text:
                errors.append(f"{label_prefix}{lk} missing client-reopen join log line")
            m_rp = re.search(r"Starting Minecraft server on 127\.0\.0\.1:(\d+)", text)
            if not m_rp:
                errors.append(f"{label_prefix}{lk} missing reopen server bind port line")
            else:
                detected_reopen_ports.add(m_rp.group(1))
                if reopen_port_str and m_rp.group(1) != reopen_port_str:
                    errors.append(f"{label_prefix}{lk} reopen port {m_rp.group(1)} != manifest reopenPort {reopen_port_str}")
        elif port_str and f"Starting Minecraft server on 127.0.0.1:{port_str}" not in text:
            errors.append(f"{label_prefix}{lk} missing reopen server bind port 127.0.0.1:{port_str}")
    if verify_client_reopen:
        if len(detected_reopen_ports) > 1:
            errors.append(f"{label_prefix}serverReopen console/game port mismatch: {sorted(detected_reopen_ports)}")
        exp_cr_port = reopen_port_str or (next(iter(detected_reopen_ports)) if len(detected_reopen_ports) == 1 else None)
        for lk in ("clientReopenLog", "clientReopenGameLog"):
            lines = log_lines.get(lk)
            if lines is None:
                continue
            text = "\n".join(lines)
            if "Setting user: ModPorterProbe" not in text:
                errors.append(f"{label_prefix}{lk} missing ModPorterProbe client-reopen user marker")
            if exp_cr_port and f"Connecting to 127.0.0.1, {exp_cr_port}" not in text:
                errors.append(f"{label_prefix}{lk} missing client-reopen connect port 127.0.0.1, {exp_cr_port}")


def _verify_placed_state_and_cross_receipts(
    *,
    common_dir: Path | None,
    client_only: bool,
    target_namespaces: list[str],
    srv_init: dict | None,
    srv_reopen: dict | None,
    cli_rec: dict | None,
    label_prefix: str,
    errors: list[str],
) -> None:
    if srv_init is not None:
        if client_only:
            loaded = srv_init.get("loadedTargetModIds") or []
            if loaded:
                errors.append(f"{label_prefix}clientOnlyTarget server unexpectedly loaded target mods: {loaded}")
        elif isinstance(srv_init.get("loadedTargetModIds"), list):
            foreign = [x for x in srv_init["loadedTargetModIds"] if x not in target_namespaces]
            if foreign:
                errors.append(f"{label_prefix}server-initial loaded unexpected foreign mod IDs: {foreign}")
    if srv_reopen is not None:
        if "clientOnlyTarget" in srv_reopen and (srv_reopen.get("clientOnlyTarget") is True) != client_only:
            errors.append(f"{label_prefix}server-reopen clientOnlyTarget mismatch vs manifest ({client_only})")
        if srv_init is not None and "targetModIds" in srv_reopen and srv_reopen.get("targetModIds") != srv_init.get("targetModIds"):
            errors.append(
                f"{label_prefix}server-reopen targetModIds ({srv_reopen.get('targetModIds')}) != "
                f"server-initial ({srv_init.get('targetModIds')})"
            )
    if cli_rec is not None and srv_init is not None and not client_only:
        for c_key, s_key in (
            ("checkedBlockCount", "placedBlockCount"),
            ("checkedItemCount", "verifiedItemCount"),
            ("checkedEntityCount", "verifiedEntityCount"),
        ):
            if c_key in cli_rec and s_key in srv_init and int(cli_rec.get(c_key, -1)) != int(srv_init.get(s_key, -2)):
                errors.append(
                    f"{label_prefix}client {c_key} ({cli_rec.get(c_key)}) != server-initial {s_key} ({srv_init.get(s_key)})"
                )
        if "checkedItemCount" in cli_rec and "inputActionsExecuted" in cli_rec:
            exp_actions = 6 * int(cli_rec.get("checkedItemCount", 0))
            if int(cli_rec.get("inputActionsExecuted", -1)) != exp_actions:
                errors.append(
                    f"{label_prefix}client inputActionsExecuted ({cli_rec.get('inputActionsExecuted')}) != 6 * checkedItemCount ({exp_actions})"
                )
    if common_dir is not None and srv_init is not None:
        ps_path = common_dir / "placed-state.json"
        if not _is_regular_non_symlink(ps_path):
            errors.append(f"{label_prefix}missing or linked placed-state.json: {ps_path}")
        else:
            ps = _load_json(ps_path, f"{label_prefix}placed-state.json", errors)
            if ps is not None:
                for ps_key, si_key in (
                    ("placedBlocks", "placedBlockCount"),
                    ("items", "verifiedItemCount"),
                    ("entities", "verifiedEntityCount"),
                    ("dimensions", "verifiedDimensionCount"),
                ):
                    arr = ps.get(ps_key)
                    if not isinstance(arr, list):
                        errors.append(f"{label_prefix}placed-state.json missing list {ps_key}")
                    elif si_key in srv_init and len(arr) != int(srv_init.get(si_key, -1)):
                        errors.append(
                            f"{label_prefix}placed-state.json {ps_key} count ({len(arr)}) != server-initial {si_key} ({srv_init.get(si_key)})"
                        )
                tset = set(target_namespaces)
                for b in ps.get("placedBlocks") or []:
                    bid = str(b.get("id", "")) if isinstance(b, dict) else ""
                    if bid.split(":", 1)[0] not in tset:
                        errors.append(f"{label_prefix}placed-state.json contains foreign block ID: {bid!r}")
                for it in ps.get("items") or []:
                    if str(it).split(":", 1)[0] not in tset:
                        errors.append(f"{label_prefix}placed-state.json contains foreign item ID: {it!r}")
                for en in ps.get("entities") or []:
                    if str(en).split(":", 1)[0] not in tset:
                        errors.append(f"{label_prefix}placed-state.json contains foreign entity ID: {en!r}")


def _verify_runtime_mods_on_disk(
    run_dir: Path,
    manifest: dict,
    prod_jar_path: Path | None,
    actual_prod_payload: str | None,
    target_namespaces: list[str],
    converted_dir: Path | None,
    expected_production_jar: Path | None,
    expected_target_userdev_jar: Path | None,
    contract_obj: dict | None,
    errors: list[str],
) -> tuple[str | None, str | None]:
    if manifest.get("vanillaControl") is True or manifest.get("dependencyControl") is True:
        if manifest.get("vanillaControl") is True:
            if (run_dir / "target-userdev.jar").exists():
                errors.append("Vanilla control run must not contain target-userdev.jar")
            for side in ("server", "client"):
                mods_dir = run_dir / "runtime" / side / "mods"
                if mods_dir.is_dir():
                    jars = sorted(p.name for p in mods_dir.glob("*.jar"))
                    if jars:
                        errors.append(f"Vanilla control runtime/{side}/mods must be empty (found {jars})")
        else:
            for side in ("server", "client"):
                if (run_dir / "runtime" / side / "mods" / "target-userdev.jar").exists():
                    errors.append(f"Control run must not contain target-userdev.jar in runtime/{side}/mods")
        return None, None

    actual_prod_sha = _sha256(prod_jar_path) if (prod_jar_path is not None and _is_regular_non_symlink(prod_jar_path)) else None
    prod_ids: set[str] = set()
    if prod_jar_path is not None and actual_prod_sha is not None:
        try:
            prod_ids = _extract_jar_mod_ids(prod_jar_path)
            missing_p = [t for t in target_namespaces if t not in prod_ids]
            if missing_p:
                errors.append(f"productionJar missing target mod IDs: {missing_p} (found {sorted(prod_ids)})")
        except Exception as exc:
            errors.append(f"Invalid productionJar mods.toml/jarjar: {exc}")

    if expected_production_jar is not None:
        if not _is_regular_non_symlink(expected_production_jar):
            errors.append(f"Missing expected productionJar: {expected_production_jar}")
        else:
            exp_p_sha = _sha256(expected_production_jar)
            exp_p_rps = runtime_payload(expected_production_jar)
            if manifest.get("targetJarSha256") != exp_p_sha or (
                prod_jar_path is not None and _is_regular_non_symlink(prod_jar_path) and actual_prod_sha != exp_p_sha
            ):
                errors.append(f"productionJar SHA-256 mismatch vs --expected-production-jar ({exp_p_sha})")
            if actual_prod_payload is not None and actual_prod_payload != exp_p_rps:
                errors.append(f"productionJar runtimePayload SHA-256 mismatch vs --expected-production-jar ({exp_p_rps})")

    if contract_obj is not None:
        c_p_sha = contract_obj.get("productionJarSha256")
        if _is_hex_sha256(c_p_sha):
            if manifest.get("targetJarSha256") != c_p_sha or (
                prod_jar_path is not None and _is_regular_non_symlink(prod_jar_path) and actual_prod_sha != c_p_sha
            ):
                errors.append(
                    f"productionJar SHA-256 mismatch vs acceptance contract: expected {c_p_sha}, got {manifest.get('targetJarSha256')!r}"
                )
        c_p_rps = contract_obj.get("productionJarRuntimePayloadSha256")
        if _is_hex_sha256(c_p_rps) and actual_prod_payload is not None and actual_prod_payload != c_p_rps:
            errors.append(
                f"productionJar runtimePayload SHA-256 mismatch vs acceptance contract: expected {c_p_rps}, got {actual_prod_payload}"
            )

    if converted_dir is not None and converted_dir.is_dir():
        built_jar = _find_converted_production_jar(converted_dir)
        if built_jar is not None:
            if prod_jar_path is None or not prod_jar_path.resolve().is_relative_to(converted_dir.resolve()):
                errors.append(f"productionJar ({prod_jar_path}) does not belong to converted project {converted_dir}")
            else:
                built_sha = _sha256(built_jar)
                built_rps = runtime_payload(built_jar)
                if actual_prod_sha != built_sha or actual_prod_payload != built_rps:
                    errors.append(
                        f"productionJar mismatch vs built JAR in converted_dir ({built_jar}): "
                        f"expected ({built_sha}, {built_rps}), got ({actual_prod_sha}, {actual_prod_payload})"
                    )
            try:
                built_ids = _extract_jar_mod_ids(built_jar)
                missing_b = [t for t in target_namespaces if t not in built_ids]
                if missing_b:
                    errors.append(f"Built JAR in converted_dir missing target mod IDs: {missing_b} (found {sorted(built_ids)})")
            except Exception as exc:
                errors.append(f"Invalid built JAR in converted_dir ({built_jar}): {exc}")
            if manifest.get("targetProject"):
                tp = Path(str(manifest["targetProject"])).resolve()
                if tp != converted_dir.resolve():
                    errors.append(f"manifest targetProject ({tp}) != converted_dir ({converted_dir.resolve()})")
        else:
            src_ids = _extract_project_source_mod_ids(converted_dir)
            if src_ids:
                missing_s = [t for t in target_namespaces if t not in src_ids]
                if missing_s:
                    errors.append(f"converted_dir source mods.toml missing target mod IDs: {missing_s} (found {sorted(src_ids)})")

    client_only = manifest.get("clientOnlyTarget") is True
    extra_entries = manifest.get("extraModPayloads")
    if extra_entries is None:
        extra_entries = []
    expected_extras: set[tuple[str, str, str]] = set()
    if not isinstance(extra_entries, list):
        errors.append("run-manifest.json extraModPayloads must be a list")
    else:
        for idx, item in enumerate(extra_entries):
            if (
                not isinstance(item, dict)
                or not item.get("name")
                or not _is_hex_sha256(item.get("sha256"))
                or not _is_hex_sha256(item.get("runtimePayloadSha256"))
            ):
                errors.append(f"run-manifest.json extraModPayloads[{idx}] missing valid name/sha256/runtimePayloadSha256")
            else:
                expected_extras.add((str(item["name"]), str(item["sha256"]), str(item["runtimePayloadSha256"])))
    prod_name = prod_jar_path.name if prod_jar_path is not None else ""

    # Unconditionally require target-userdev.jar and runtime/{side}/mods binding for every non-control run.
    verified_u_sha: str | None = None
    verified_u_rps: str | None = None
    root_userdev = run_dir / "target-userdev.jar"
    if not _is_regular_non_symlink(root_userdev):
        errors.append(f"Missing or linked target-userdev.jar: {root_userdev}")
    else:
        root_sha = _sha256(root_userdev)
        root_rps = runtime_payload(root_userdev)
        verified_u_sha = root_sha
        verified_u_rps = root_rps
        if manifest.get("targetUserdevJar"):
            m_ud = Path(str(manifest["targetUserdevJar"]))
            if not _is_regular_non_symlink(m_ud):
                errors.append(f"Missing or linked manifest targetUserdevJar: {m_ud}")
            elif _sha256(m_ud) != root_sha or runtime_payload(m_ud) != root_rps:
                errors.append(f"root target-userdev.jar mismatch vs manifest targetUserdevJar ({m_ud})")
        if manifest.get("targetUserdevJarSha256") and root_sha != manifest["targetUserdevJarSha256"]:
            errors.append(
                f"target-userdev.jar SHA-256 mismatch vs manifest: expected {manifest['targetUserdevJarSha256']}, got {root_sha}"
            )
        if manifest.get("targetUserdevJarRuntimePayloadSha256") and root_rps != manifest["targetUserdevJarRuntimePayloadSha256"]:
            errors.append(
                f"target-userdev.jar runtimePayload SHA-256 mismatch vs manifest: expected {manifest['targetUserdevJarRuntimePayloadSha256']}, got {root_rps}"
            )
        try:
            u_ids = _extract_jar_mod_ids(root_userdev)
            missing_u = [t for t in target_namespaces if t not in u_ids]
            if missing_u:
                errors.append(f"target-userdev.jar missing target mod IDs: {missing_u}")
            if prod_ids and u_ids != prod_ids:
                errors.append(f"target-userdev.jar mod IDs ({sorted(u_ids)}) != productionJar mod IDs ({sorted(prod_ids)})")
        except Exception as exc:
            errors.append(f"Invalid target-userdev.jar: {exc}")
        if prod_jar_path is not None and _is_regular_non_symlink(prod_jar_path):
            _verify_userdev_matches_production_structure(prod_jar_path, root_userdev, errors)
        mod_root_base = converted_dir if (converted_dir is not None and converted_dir.is_dir()) else (
            Path(str(manifest["targetProject"])) if manifest.get("targetProject") else None
        )
        if mod_root_base is not None and prod_jar_path is not None and mod_root_base.is_dir():
            mod_root = _mod_root_from_jar(mod_root_base, prod_jar_path)
            _verify_userdev_matches_compiled_classes(mod_root, root_userdev, errors)
        if expected_target_userdev_jar is not None:
            if not _is_regular_non_symlink(expected_target_userdev_jar):
                errors.append(f"Missing expected target-userdev.jar: {expected_target_userdev_jar}")
            else:
                eu_sha = _sha256(expected_target_userdev_jar)
                eu_rps = runtime_payload(expected_target_userdev_jar)
                if root_sha != eu_sha or root_rps != eu_rps:
                    errors.append(
                        f"target-userdev.jar mismatch vs --expected-target-userdev-jar: "
                        f"expected ({eu_sha}, {eu_rps}), got ({root_sha}, {root_rps})"
                    )
        if contract_obj is not None:
            cu_sha = contract_obj.get("targetUserdevJarSha256")
            if _is_hex_sha256(cu_sha) and root_sha != cu_sha:
                errors.append(
                    f"target-userdev.jar SHA-256 mismatch vs acceptance contract: expected {cu_sha}, got {root_sha}"
                )
            cu_rps = contract_obj.get("targetUserdevJarRuntimePayloadSha256")
            if _is_hex_sha256(cu_rps) and root_rps != cu_rps:
                errors.append(
                    f"target-userdev.jar runtimePayload SHA-256 mismatch vs acceptance contract: expected {cu_rps}, got {root_rps}"
                )

        required_sides = ("client",) if client_only else ("server", "client")
        if client_only:
            srv_mods = run_dir / "runtime" / "server" / "mods"
            if (srv_mods / "target-userdev.jar").exists():
                errors.append("clientOnlyTarget run must not load target-userdev.jar in runtime/server/mods")
            if srv_mods.is_dir():
                for jp in sorted(srv_mods.glob("*.jar")):
                    if not _is_regular_non_symlink(jp):
                        continue
                    try:
                        overlap = sorted(_extract_jar_mod_ids(jp) & set(target_namespaces))
                        if overlap:
                            errors.append(f"clientOnlyTarget server mods unexpectedly contains target mod {overlap} in {jp.name}")
                    except Exception:
                        errors.append(f"Unreadable JAR in clientOnlyTarget runtime/server/mods: {jp.name}")
        for side in required_sides:
            mods_dir = run_dir / "runtime" / side / "mods"
            if not mods_dir.is_dir():
                errors.append(f"Missing runtime/{side}/mods directory required for target-userdev.jar verification")
                continue
            side_u = mods_dir / "target-userdev.jar"
            if not _is_regular_non_symlink(side_u):
                errors.append(f"Missing or linked runtime/{side}/mods/target-userdev.jar")
            else:
                s_sha = _sha256(side_u)
                s_rps = runtime_payload(side_u)
                if s_sha != root_sha or s_rps != root_rps:
                    errors.append(
                        f"runtime/{side}/mods/target-userdev.jar mismatch vs root target-userdev.jar: "
                        f"expected ({root_sha}, {root_rps}), got ({s_sha}, {s_rps})"
                    )

    for side in (("client",) if client_only else ("server", "client")):
        mods_dir = run_dir / "runtime" / side / "mods"
        if not mods_dir.is_dir():
            continue
        found_jars = sorted(
            p for p in mods_dir.iterdir()
            if p.is_file() and not p.is_symlink() and p.suffix.lower() == ".jar"
        )
        non_prod: set[tuple[str, str, str]] = set()
        for jp in found_jars:
            if jp.name == "target-userdev.jar":
                continue
            rps = runtime_payload(jp)
            if actual_prod_payload and rps == actual_prod_payload and jp.name == prod_name:
                continue
            non_prod.add((jp.name, _sha256(jp), rps))
        if non_prod != expected_extras:
            errors.append(
                f"runtime/{side}/mods dependency JARs mismatch extraModPayloads: "
                f"actual={sorted(non_prod)}, expected={sorted(expected_extras)}"
            )
    return verified_u_sha, verified_u_rps


def _check_expected_creative_tabs(
    label: str,
    observed_tabs: object,
    expected_tabs: dict,
    errors: list[str],
) -> None:
    if not isinstance(observed_tabs, dict):
        errors.append(f"{label}: missing creativeTabs object in receipt")
        return
    for tab_id, spec in expected_tabs.items():
        if tab_id not in observed_tabs or not isinstance(observed_tabs[tab_id], dict):
            errors.append(f"{label}: missing expected creative tab {tab_id!r}")
            continue
        obs = observed_tabs[tab_id]
        if isinstance(spec, list):
            exp_disp = sorted(set(str(x) for x in spec))
            exp_search = exp_disp
        elif isinstance(spec, dict):
            exp_disp = sorted(set(str(x) for x in (spec.get("displayItemIds") or [])))
            exp_search = sorted(set(str(x) for x in (spec.get("searchTabItemIds") or spec.get("displayItemIds") or [])))
        else:
            errors.append(f"{label}: invalid expected creative tab spec for {tab_id!r}")
            continue
        obs_disp = sorted(set(str(x) for x in (obs.get("displayItemIds") or [])))
        obs_search = sorted(set(str(x) for x in (obs.get("searchTabItemIds") or [])))
        if obs_disp != exp_disp:
            missing = sorted(set(exp_disp) - set(obs_disp))
            extra = sorted(set(obs_disp) - set(exp_disp))
            errors.append(f"{label}: creative tab {tab_id} displayItemIds mismatch (missing={missing[:10]}, extra={extra[:10]})")
        if obs_search != exp_search:
            missing = sorted(set(exp_search) - set(obs_search))
            extra = sorted(set(obs_search) - set(exp_search))
            errors.append(f"{label}: creative tab {tab_id} searchTabItemIds mismatch (missing={missing[:10]}, extra={extra[:10]})")


def verify_run_detailed(
    run_dir: Path,
    repo_root: Path | None = None,
    expected_modporter_jar: Path | None = None,
    upstream_dir: Path | None = None,
    converted_dir: Path | None = None,
    vanilla_control_run: Path | None = None,
    dependency_control_runs: list[Path] | None = None,
    upstream_invalid_pack_path_evidence: Path | None = None,
    upstream_config_range_defect_evidence: Path | None = None,
    upstream_resource_defect_evidence: Path | None = None,
    expected_creative_tabs: Path | None = None,
    require_client_reopen: bool = False,
    require_datapack_reload: bool = False,
    require_reload_sync_receipt: bool = False,
    acceptance_contract: Path | None = None,
    expected_production_jar: Path | None = None,
    expected_target_userdev_jar: Path | None = None,
    expected_target_mod_ids: list[str] | None = None,
) -> tuple[bool, list[str], dict]:
    errors: list[str] = []
    findings: list[dict] = []
    allowed: list[dict] = []
    preexisting_vanilla: list[dict] = []
    preexisting_dependency: list[dict] = []
    preexisting_upstream: list[dict] = []
    manifest = _load_json(run_dir / "run-manifest.json", "run-manifest.json", errors)
    if manifest is None:
        return False, errors, {
            "schema": "modporter.forge1201-world-audit.v3",
            "runtimeWarningPolicy": RUNTIME_WARNING_POLICY,
            "manifestRuntimeWarningPolicy": None,
            "runDir": str(run_dir),
            "passed": False,
            "findingCount": 0,
            "findings": findings,
            "environmentNotices": allowed,
            "allowedConditions": allowed,
            "preexistingVanillaConditions": preexisting_vanilla,
            "preexistingDependencyConditions": preexisting_dependency,
            "preexistingUpstreamConditions": preexisting_upstream,
            "inheritedConditions": preexisting_upstream,
            "vanillaControlEvidence": None,
            "dependencyControlEvidence": [],
            "upstreamInvalidPackPathEvidence": None,
            "upstreamConfigRangeDefectEvidence": None,
            "upstreamResourceDefectEvidence": None,
            "attributedBlockingCount": 0,
            "attributedBlockingFindings": [],
            "unverifiedFindingCount": 0,
            "unverifiedBlockingFindings": [],
            "errors": errors,
        }

    for initial, reopened in (("serverInitialGameLog", "serverReopenGameLog"),
                              ("serverInitialLog", "serverReopenLog"),
                              ("clientGameLog", "clientReopenGameLog"),
                              ("clientLog", "clientReopenLog")):
        if manifest.get(initial + "Sha256") and manifest.get(initial + "Sha256") == manifest.get(reopened + "Sha256"):
            errors.append(f"Stale log after reopening the world: {reopened}")

    manifest_policy = manifest.get("runtimeWarningPolicy")
    if manifest_policy not in ACCEPTED_MANIFEST_POLICIES:
        errors.append(
            f"Stale or pre-policy run-manifest.json: runtimeWarningPolicy must be one of "
            f"{sorted(ACCEPTED_MANIFEST_POLICIES)} (got {manifest_policy!r})"
        )

    for key in ("buildExit", "serverInitialExit", "clientExit", "serverReopenExit"):
        if manifest.get(key) != 0:
            errors.append(f"Non-zero exit code for {key}: {manifest.get(key)}")

    is_control = manifest.get("vanillaControl") is True or manifest.get("dependencyControl") is True
    prod_jar_raw = manifest.get("productionJar")
    actual_prod_payload: str | None = None
    if not is_control:
        if not prod_jar_raw or not _is_regular_non_symlink(Path(prod_jar_raw)):
            errors.append(f"Missing built productionJar: {prod_jar_raw}")
        else:
            actual_jar_sha = _sha256(Path(prod_jar_raw))
            if actual_jar_sha != manifest.get("targetJarSha256"):
                errors.append(f"productionJar SHA-256 mismatch: expected {manifest.get('targetJarSha256')}, got {actual_jar_sha}")
            exp_prod_rps = manifest.get("targetJarRuntimePayloadSha256")
            if not _is_hex_sha256(exp_prod_rps):
                errors.append(f"Missing or invalid targetJarRuntimePayloadSha256 in run-manifest.json: {exp_prod_rps!r}")
            try:
                actual_prod_payload = runtime_payload(Path(prod_jar_raw))
                if _is_hex_sha256(exp_prod_rps) and actual_prod_payload != exp_prod_rps:
                    errors.append(
                        f"productionJar runtimePayload SHA-256 mismatch: expected {exp_prod_rps}, got {actual_prod_payload}"
                    )
            except Exception as exc:
                errors.append(f"Invalid productionJar archive for runtimePayload check ({prod_jar_raw}): {exc}")

    if expected_modporter_jar is not None:
        if not _is_regular_non_symlink(expected_modporter_jar):
            errors.append(f"Missing expected ModPorter JAR: {expected_modporter_jar}")
        else:
            expected_sha = _sha256(expected_modporter_jar)
            recorded_sha = manifest.get("modporterJarSha256")
            if recorded_sha != expected_sha:
                errors.append(f"modporterJarSha256 mismatch: expected {expected_sha}, got {recorded_sha}")

    if repo_root is not None:
        verifier = repo_root / "scripts" / "verify_forge1201_rule_scope.py"
        if not verifier.is_file():
            errors.append(f"Missing rule scope verifier: {verifier}")
        else:
            cmd = [sys.executable, "-B", str(verifier), "--repo", str(repo_root)]
            if expected_modporter_jar is not None and expected_modporter_jar.is_file():
                cmd.extend(["--jar", str(expected_modporter_jar)])
            elif manifest.get("modporterJar") and Path(manifest["modporterJar"]).is_file():
                cmd.extend(["--jar", str(manifest["modporterJar"])])
            if upstream_dir is not None and converted_dir is not None:
                cmd.extend(["--upstream", str(upstream_dir), "--converted", str(converted_dir)])
            proc = subprocess.run(cmd, capture_output=True, text=True)
            if proc.returncode != 0:
                errors.append(f"Rule scope / reflection check failed: {(proc.stderr or proc.stdout).strip()}")

    coloc_keys: tuple[str, ...] = (
        "serverInitialReceipt", "serverReopenReceipt", "clientReceipt", "isolationReceipt", "screenshotPath",
        *ALLOWED_LOG_KEYS,
    )
    if manifest.get("verifyClientReopen") is True or any(k in manifest for k in CLIENT_REOPEN_REQUIRED_KEYS):
        coloc_keys = (
            *coloc_keys,
            "clientReopenReceipt", "clientReopenIsolationReceipt", "clientReopenScreenshotPath",
            "clientReopenLog", "clientReopenGameLog",
        )
    common_dir = _check_artifact_colocation(manifest, coloc_keys, "Run", errors)
    for pk, sk, lbl in (
        ("serverInitialReceipt", "serverInitialReceiptSha256", "server-initial-receipt.json"),
        ("serverReopenReceipt", "serverReopenReceiptSha256", "server-reopen-receipt.json"),
        ("clientReceipt", "clientReceiptSha256", "client-receipt.json"),
        ("isolationReceipt", "isolationReceiptSha256", "desktop-isolation.json"),
        ("screenshotPath", "screenshotPathSha256", "screenshot PNG"),
        ("clientReopenReceipt", "clientReopenReceiptSha256", "client-reopen-receipt.json"),
        ("clientReopenIsolationReceipt", "clientReopenIsolationReceiptSha256", "client-reopen-isolation.json"),
        ("clientReopenScreenshotPath", "clientReopenScreenshotPathSha256", "client-reopen screenshot PNG"),
    ):
        _check_optional_file_sha256(manifest, pk, sk, lbl, errors)

    srv_init = _load_json(Path(str(manifest.get("serverInitialReceipt", ""))), "server-initial-receipt.json", errors)
    srv_reopen = _load_json(Path(str(manifest.get("serverReopenReceipt", ""))), "server-reopen-receipt.json", errors)
    cli_rec = _load_json(Path(str(manifest.get("clientReceipt", ""))), "client-receipt.json", errors)
    iso_rec = _load_json(Path(str(manifest.get("isolationReceipt", ""))), "desktop-isolation.json", errors)

    client_only = manifest.get("clientOnlyTarget") is True
    for receipt, phase in ((srv_init, "server-initial"), (srv_reopen, "server-reopen"), (cli_rec, "client")):
        if receipt is not None and (receipt.get("phase") != phase or receipt.get("failures")):
            errors.append(f"Invalid {phase} phase or nonempty failure list")
    if srv_init and srv_init.get("clientOnlyTarget") is not client_only:
        errors.append("Inconsistent client-only target scope")

    target_namespaces = []
    if srv_init is not None:
        if srv_init.get("passed") is not True:
            errors.append(f"server-initial failed: {srv_init.get('failures')}")
        if manifest.get("playerPlacement") and (
            not srv_init.get("playerPlacements") or srv_init["playerPlacements"] != srv_init.get("placedBlockCount")
        ):
            errors.append("Missing player placement callbacks")
        if srv_init.get("clientJoined") is not True:
            errors.append("server-initial never observed paired client join")
        raw_targets = srv_init.get("targetModIds") or []
        if isinstance(raw_targets, list):
            target_namespaces = [str(x) for x in raw_targets if x]
        loaded_targets = srv_init.get("loadedTargetModIds")
        if not is_control and not target_namespaces:
            errors.append("Missing expected target mod IDs")
        if expected_target_mod_ids is not None and target_namespaces != expected_target_mod_ids:
            errors.append(
                f"targetModIds mismatch vs --expected-target-mod-ids: "
                f"expected {expected_target_mod_ids}, got {target_namespaces}"
            )
        if not client_only:
            if loaded_targets is not None:
                if not isinstance(loaded_targets, list) or not all(t in loaded_targets for t in target_namespaces):
                    errors.append("server-initial did not load all target mod IDs")
            elif int(srv_init.get("placedBlockCount", 0)) == 0 and int(srv_init.get("verifiedItemCount", 0)) == 0 and int(srv_init.get("verifiedEntityCount", 0)) == 0:
                errors.append("server-initial verified zero target content (blocks/items/entities)")

    if srv_reopen is not None:
        if srv_reopen.get("passed") is not True:
            errors.append(f"server-reopen failed: {srv_reopen.get('failures')}")
        if srv_init is not None:
            for field in ("placedBlockCount", "verifiedBlockEntityCount", "verifiedDimensionCount"):
                if srv_reopen.get(field) != srv_init.get(field):
                    errors.append(
                        f"server-reopen {field} ({srv_reopen.get(field)}) != server-initial ({srv_init.get(field)})"
                    )

    contract_obj: dict | None = None
    contract_summary: dict | None = None
    if acceptance_contract is not None:
        contract_obj, contract_summary = _load_and_verify_acceptance_contract(
            acceptance_contract, manifest, srv_init, errors
        )

    eff_require_reopen = bool(require_client_reopen) or (
        contract_obj is not None and contract_obj.get("verifyClientReopen") is True
    )
    eff_require_reload = bool(require_datapack_reload) or (
        contract_obj is not None and contract_obj.get("verifyDatapackReload") is True
    )
    eff_require_sync = bool(require_reload_sync_receipt) or (
        contract_obj is not None and contract_obj.get("requireReloadSyncReceipt") is True
    )

    if eff_require_reopen and manifest.get("verifyClientReopen") is not True:
        errors.append("Required verifyClientReopen scenario missing or disabled in run-manifest.json")
    if eff_require_reload and manifest.get("verifyDatapackReload") is not True:
        errors.append("Required verifyDatapackReload scenario missing or disabled in run-manifest.json")

    if not is_control:
        rkey = manifest.get("runtimeKey")
        if not _is_hex_sha256(rkey):
            errors.append(f"Missing or invalid runtimeKey in run-manifest.json: {rkey!r}")
        elif actual_prod_payload is not None and target_namespaces:
            try:
                expected_rkey = _compute_expected_runtime_key(manifest, target_namespaces, actual_prod_payload)
                if rkey != expected_rkey:
                    errors.append(f"runtimeKey mismatch: expected {expected_rkey}, got {rkey!r}")
            except Exception as exc:
                errors.append(f"Failed computing expected runtimeKey: {exc}")

    if not is_control:
        _verify_placed_state_and_cross_receipts(
            common_dir=common_dir,
            client_only=client_only,
            target_namespaces=target_namespaces,
            srv_init=srv_init,
            srv_reopen=srv_reopen,
            cli_rec=cli_rec,
            label_prefix="",
            errors=errors,
        )

    verified_userdev_sha, verified_userdev_rps = _verify_runtime_mods_on_disk(
        run_dir,
        manifest,
        Path(prod_jar_raw) if prod_jar_raw else None,
        actual_prod_payload,
        target_namespaces,
        converted_dir,
        expected_production_jar,
        expected_target_userdev_jar,
        contract_obj,
        errors,
    )

    if cli_rec is not None:
        if cli_rec.get("passed") is not True:
            errors.append(f"client probe failed: {cli_rec.get('failures')}")
        client_ids = cli_rec.get("loadedTargetModIds")
        if not isinstance(client_ids, list) or not all(t in client_ids for t in target_namespaces):
            errors.append("client probe did not load all target mod IDs")
        if int(cli_rec.get("screenshotWidth", 0)) <= 0 or int(cli_rec.get("screenshotHeight", 0)) <= 0:
            errors.append("client receipt reported zero screenshot dimensions")
        if int(cli_rec.get("screenshotDistinctPixels", 0)) < 4:
            errors.append(f"client screenshot too uniform: distinctPixels={cli_rec.get('screenshotDistinctPixels')}")

    want_datapack_reload = (
        eff_require_reload
        or manifest.get("verifyDatapackReload") is True
        or (cli_rec is not None and "creativeTabsAfterReload" in cli_rec)
    )
    datapack_reload_verified = False
    if want_datapack_reload:
        if manifest.get("verifyDatapackReload") is not True:
            errors.append("creativeTabsAfterReload present without verifyDatapackReload == true in run-manifest.json")
        if cli_rec is None or not isinstance(cli_rec.get("creativeTabsAfterReload"), dict):
            errors.append("verifyDatapackReload requires creativeTabsAfterReload object in client-receipt.json")
        elif cli_rec.get("creativeTabsAfterReload") != cli_rec.get("creativeTabs"):
            errors.append("client-receipt creativeTabsAfterReload != creativeTabs")
        if eff_require_sync or (cli_rec is not None and "datapackReloadSync" in cli_rec):
            sync_obj = cli_rec.get("datapackReloadSync") if cli_rec is not None else None
            if not isinstance(sync_obj, dict):
                errors.append("Missing datapackReloadSync receipt in client-receipt.json")
            else:
                for sk in (
                    "commandSent",
                    "serverReloadCompleted",
                    "recipesUpdatedAfterReload",
                    "tagsUpdatedAfterReload",
                    "capturedAfterSync",
                ):
                    if sync_obj.get(sk) is not True:
                        errors.append(f"datapackReloadSync.{sk} must be true (got {sync_obj.get(sk)!r})")
            if srv_init is None or int(srv_init.get("datapackReloadCompletedCount", 0)) < 1:
                errors.append("server-initial-receipt.json missing datapackReloadCompletedCount >= 1")
        datapack_reload_verified = True

    cli_reopen_rec: dict | None = None
    any_reopen_key = any(k in manifest for k in CLIENT_REOPEN_REQUIRED_KEYS)
    want_client_reopen = eff_require_reopen or manifest.get("verifyClientReopen") is True or any_reopen_key
    has_client_reopen = False
    client_reopen_verified = False
    if want_client_reopen:
        if manifest.get("verifyClientReopen") is not True:
            errors.append("clientReopen* fields present without verifyClientReopen == true in run-manifest.json")
        missing_reopen_keys = [k for k in CLIENT_REOPEN_REQUIRED_KEYS if k not in manifest]
        if missing_reopen_keys:
            errors.append(f"verifyClientReopen requires all clientReopen manifest fields; missing: {missing_reopen_keys}")
        if srv_reopen is None or srv_reopen.get("clientJoined") is not True:
            errors.append("verifyClientReopen requires server-reopen-receipt.json with clientJoined == true")
        has_client_reopen = "clientReopenReceipt" in manifest or "clientReopenLog" in manifest
        if manifest.get("clientReopenExit") != 0:
            errors.append(f"Non-zero exit code for clientReopenExit: {manifest.get('clientReopenExit')}")
        cli_reopen_rec = _load_json(Path(str(manifest.get("clientReopenReceipt", ""))), "client-reopen-receipt.json", errors)
        cli_reopen_iso = _load_json(Path(str(manifest.get("clientReopenIsolationReceipt", ""))), "client-reopen-isolation.json", errors)
        if cli_reopen_rec is not None:
            if cli_reopen_rec.get("phase") != "client-reopen" or cli_reopen_rec.get("failures") or cli_reopen_rec.get("passed") is not True:
                errors.append(f"Invalid client-reopen receipt or failure: {cli_reopen_rec.get('failures')}")
            r_ids = cli_reopen_rec.get("loadedTargetModIds")
            if not isinstance(r_ids, list) or not all(t in r_ids for t in target_namespaces):
                errors.append("client-reopen probe did not load all target mod IDs")
            if int(cli_reopen_rec.get("screenshotWidth", 0)) <= 0 or int(cli_reopen_rec.get("screenshotHeight", 0)) <= 0:
                errors.append("client-reopen receipt reported zero screenshot dimensions")
            if int(cli_reopen_rec.get("screenshotDistinctPixels", 0)) < 4:
                errors.append(f"client-reopen screenshot too uniform: distinctPixels={cli_reopen_rec.get('screenshotDistinctPixels')}")
            if cli_rec is not None and cli_rec.get("creativeTabs") != cli_reopen_rec.get("creativeTabs"):
                errors.append("client-reopen creativeTabs != initial client creativeTabs")
        if cli_reopen_iso is not None:
            if cli_reopen_iso.get("active") is not True or cli_reopen_iso.get("windowHintsApplied") is not True or cli_reopen_iso.get("createWindowIntercepted") is not True:
                errors.append(f"client-reopen desktop isolation incomplete: {cli_reopen_iso}")
        r_shot = Path(str(manifest.get("clientReopenScreenshotPath", "")))
        if not _is_regular_non_symlink(r_shot):
            errors.append(f"Missing client-reopen screenshot PNG: {r_shot}")
        else:
            r_data = r_shot.read_bytes()
            if not r_data.startswith(PNG_MAGIC) or len(r_data) < 128:
                errors.append(f"Invalid or tiny client-reopen PNG screenshot at {r_shot} ({len(r_data)} bytes)")
        client_reopen_verified = True

    expected_tabs_obj: dict | None = None
    if expected_creative_tabs is not None:
        loaded_exp = _load_json(expected_creative_tabs, "expected creative tabs JSON", errors)
        if isinstance(loaded_exp, dict):
            expected_tabs_obj = loaded_exp
            if cli_rec is not None:
                _check_expected_creative_tabs("client-receipt", cli_rec.get("creativeTabs"), expected_tabs_obj, errors)
                if "creativeTabsAfterReload" in cli_rec:
                    _check_expected_creative_tabs("client-receipt(after-reload)", cli_rec.get("creativeTabsAfterReload"), expected_tabs_obj, errors)
            if cli_reopen_rec is not None:
                _check_expected_creative_tabs("client-reopen-receipt", cli_reopen_rec.get("creativeTabs"), expected_tabs_obj, errors)

    if iso_rec is not None:
        if iso_rec.get("active") is not True or iso_rec.get("windowHintsApplied") is not True or iso_rec.get("createWindowIntercepted") is not True:
            errors.append(f"desktop isolation incomplete: {iso_rec}")

    shot_path = Path(str(manifest.get("screenshotPath", "")))
    if not _is_regular_non_symlink(shot_path):
        errors.append(f"Missing screenshot PNG: {shot_path}")
    else:
        data = shot_path.read_bytes()
        if not data.startswith(PNG_MAGIC) or len(data) < 128:
            errors.append(f"Invalid or tiny PNG screenshot at {shot_path} ({len(data)} bytes)")

    vanilla_control_counts: dict[tuple[tuple[str, str], str], int] | None = None
    vanilla_control_summary: dict | None = None
    if vanilla_control_run is not None:
        vanilla_control_counts, vanilla_control_summary = _load_and_verify_vanilla_control(
            vanilla_control_run, manifest, errors
        )

    dep_control_counts: dict[tuple[str, str, str, str, str, str], int] = {}
    dep_control_fatal_notices: dict[tuple[str, str, str], dict] = {}
    dep_control_summaries: list[dict] = []
    if dependency_control_runs:
        target_loaded_mod_ids: set[str] = set()
        if srv_init is not None:
            target_loaded_mod_ids.update(str(x) for x in (srv_init.get("loadedTargetModIds") or []))
        if cli_rec is not None:
            target_loaded_mod_ids.update(str(x) for x in (cli_rec.get("loadedTargetModIds") or []))
        dep_control_counts, dep_control_fatal_notices, dep_control_summaries = _load_and_verify_dependency_controls(
            dependency_control_runs, manifest, target_loaded_mod_ids, errors
        )

    upstream_invalid_pack_map: dict[tuple[str, int], dict] = {}
    upstream_invalid_pack_summary: dict | None = None
    used_upstream_invalid_pack: list[tuple[str, int]] = []
    if upstream_invalid_pack_path_evidence is not None:
        upstream_invalid_pack_map, upstream_invalid_pack_summary = _load_and_verify_upstream_invalid_pack_path_evidence(
            upstream_invalid_pack_path_evidence, manifest, errors
        )

    upstream_config_range_map: dict[tuple[str, int], dict] = {}
    upstream_config_range_summary: dict | None = None
    used_upstream_config_range: list[tuple[str, int]] = []
    if upstream_config_range_defect_evidence is not None:
        upstream_config_range_map, upstream_config_range_summary = _load_and_verify_upstream_config_range_defect_evidence(
            upstream_config_range_defect_evidence, run_dir, manifest, errors
        )

    upstream_resource_defect_map: dict[tuple[str, int], dict] = {}
    upstream_resource_defect_summary: dict | None = None
    used_upstream_resource_defect: list[tuple[str, int]] = []
    if upstream_resource_defect_evidence is not None:
        upstream_resource_defect_map, upstream_resource_defect_summary = _load_and_verify_upstream_resource_defect_evidence(
            upstream_resource_defect_evidence, run_dir, manifest, errors
        )

    mod_jars = _collect_loaded_mod_jars(run_dir, manifest)
    vanilla_sounds, _ = _load_verified_vanilla_sounds(manifest, mod_jars)
    shader_evidence, _ = _load_verified_vanilla_emissive_shader(manifest, mod_jars)
    offline_ok = _server_properties_is_offline(run_dir, fallback_dir=common_dir)

    log_cache: dict[str, list[str] | None] = {}
    log_hashes: dict[str, str | None] = {}
    for lane, c_key, c_sha_key, g_key, g_sha_key in LOG_SPECS:
        _, c_lines = _verify_log_file(manifest, c_key, c_sha_key, c_key, errors)
        _, g_lines = _verify_log_file(manifest, g_key, g_sha_key, g_key, errors)
        log_cache[c_key] = c_lines
        log_cache[g_key] = g_lines
        log_hashes[c_key] = manifest.get(c_sha_key)
        log_hashes[g_key] = manifest.get(g_sha_key)
        if c_lines is not None and g_lines is not None:
            _audit_log_pair(
                lane=lane,
                console_key=c_key,
                console_lines=c_lines,
                game_key=g_key,
                game_lines=g_lines,
                target_namespaces=target_namespaces,
                offline_ok=offline_ok,
                vanilla_sounds=vanilla_sounds,
                shader_evidence=shader_evidence,
                vanilla_control_counts=vanilla_control_counts,
                dependency_control_counts=dep_control_counts,
                dependency_control_fatal_notices=dep_control_fatal_notices,
                upstream_invalid_pack_map=upstream_invalid_pack_map,
                used_upstream_invalid_pack=used_upstream_invalid_pack,
                upstream_config_range_map=upstream_config_range_map,
                used_upstream_config_range=used_upstream_config_range,
                upstream_resource_defect_map=upstream_resource_defect_map,
                used_upstream_resource_defect=used_upstream_resource_defect,
                findings=findings,
                allowed=allowed,
                preexisting_vanilla=preexisting_vanilla,
                preexisting_dependency=preexisting_dependency,
                preexisting_upstream=preexisting_upstream,
                errors=errors,
            )

    if want_datapack_reload:
        reload_logs_ok = _verify_datapack_reload_raw_logs(manifest, "", errors, log_cache=log_cache)
        datapack_reload_verified = datapack_reload_verified and reload_logs_ok

    if has_client_reopen:
        _, cr_c_lines = _verify_log_file(manifest, "clientReopenLog", "clientReopenLogSha256", "clientReopenLog", errors)
        _, cr_g_lines = _verify_log_file(manifest, "clientReopenGameLog", "clientReopenGameLogSha256", "clientReopenGameLog", errors)
        log_cache["clientReopenLog"] = cr_c_lines
        log_cache["clientReopenGameLog"] = cr_g_lines
        log_hashes["clientReopenLog"] = manifest.get("clientReopenLogSha256")
        log_hashes["clientReopenGameLog"] = manifest.get("clientReopenGameLogSha256")
        if cr_c_lines is not None and cr_g_lines is not None:
            _audit_log_pair(
                lane="client",
                console_key="clientReopenLog",
                console_lines=cr_c_lines,
                game_key="clientReopenGameLog",
                game_lines=cr_g_lines,
                target_namespaces=target_namespaces,
                offline_ok=offline_ok,
                vanilla_sounds=vanilla_sounds,
                shader_evidence=shader_evidence,
                vanilla_control_counts=vanilla_control_counts,
                dependency_control_counts=dep_control_counts,
                dependency_control_fatal_notices=dep_control_fatal_notices,
                upstream_invalid_pack_map=upstream_invalid_pack_map,
                used_upstream_invalid_pack=used_upstream_invalid_pack,
                upstream_config_range_map=upstream_config_range_map,
                used_upstream_config_range=used_upstream_config_range,
                upstream_resource_defect_map=upstream_resource_defect_map,
                used_upstream_resource_defect=used_upstream_resource_defect,
                findings=findings,
                allowed=allowed,
                preexisting_vanilla=preexisting_vanilla,
                preexisting_dependency=preexisting_dependency,
                preexisting_upstream=preexisting_upstream,
                errors=errors,
            )

    _verify_raw_log_lifecycle(
        PINNED_MC_VERSION,
        manifest,
        log_cache,
        verify_client_reopen=bool(want_client_reopen),
        label_prefix="",
        errors=errors,
    )

    if "gameTestLog" in manifest or "gameTestGameLog" in manifest:
        if manifest.get("gameTestExit") != 0:
            errors.append(f"Non-zero exit code for gameTestExit: {manifest.get('gameTestExit')}")
        _, gt_c_lines = _verify_log_file(manifest, "gameTestLog", "gameTestLogSha256", "gameTestLog", errors)
        _, gt_g_lines = _verify_log_file(manifest, "gameTestGameLog", "gameTestGameLogSha256", "gameTestGameLog", errors)
        if gt_c_lines is not None and gt_g_lines is not None:
            _audit_log_pair(
                lane="gametest",
                console_key="gameTestLog",
                console_lines=gt_c_lines,
                game_key="gameTestGameLog",
                game_lines=gt_g_lines,
                target_namespaces=target_namespaces,
                offline_ok=False,
                vanilla_sounds=None,
                shader_evidence=None,
                vanilla_control_counts=None,
                dependency_control_counts={},
                dependency_control_fatal_notices={},
                upstream_invalid_pack_map={},
                used_upstream_invalid_pack=used_upstream_invalid_pack,
                upstream_config_range_map={},
                used_upstream_config_range=used_upstream_config_range,
                upstream_resource_defect_map={},
                used_upstream_resource_defect=used_upstream_resource_defect,
                findings=findings,
                allowed=allowed,
                preexisting_vanilla=preexisting_vanilla,
                preexisting_dependency=preexisting_dependency,
                preexisting_upstream=preexisting_upstream,
                errors=errors,
            )

    used_fatal_payloads = {
        str(entry["bytecodeEvidence"]["jarRuntimePayloadSha256"])
        for entry in preexisting_dependency
        if isinstance(entry.get("bytecodeEvidence"), dict) and entry["bytecodeEvidence"].get("jarRuntimePayloadSha256")
    }
    for req_rps in sorted(used_fatal_payloads):
        for side in ("server", "client"):
            mods_dir = run_dir / "runtime" / side / "mods"
            if not mods_dir.is_dir():
                continue
            found_rps = {
                runtime_payload(jp)
                for jp in mods_dir.iterdir()
                if jp.is_file() and not jp.is_symlink() and jp.suffix.lower() == ".jar"
            }
            if req_rps not in found_rps:
                errors.append(
                    f"Bytecode-verified dependency FATAL payload {req_rps} missing from target runtime/{side}/mods"
                )

    unused_upstream_pack = sorted(set(upstream_invalid_pack_map.keys()) - set(used_upstream_invalid_pack))
    if unused_upstream_pack:
        errors.append(f"Unused upstream invalid-pack-path entries: {unused_upstream_pack}")
    unused_upstream_cfg = sorted(set(upstream_config_range_map.keys()) - set(used_upstream_config_range))
    if unused_upstream_cfg:
        errors.append(f"Unused upstream config-range-defect entries: {unused_upstream_cfg}")
    unused_upstream_res = sorted(set(upstream_resource_defect_map.keys()) - set(used_upstream_resource_defect))
    if unused_upstream_res:
        errors.append(f"Unused upstream resource-defect entries: {unused_upstream_res}")

    attributed_blocking = [f for f in findings if "upstreamAttribution" in f or "vanillaAttribution" in f]
    unverified_blocking = [f for f in findings if "upstreamAttribution" not in f and "vanillaAttribution" not in f]
    audit = {
        "schema": "modporter.forge1201-world-audit.v3",
        "runtimeWarningPolicy": RUNTIME_WARNING_POLICY,
        "manifestRuntimeWarningPolicy": manifest_policy,
        "runDir": str(run_dir),
        "targetJarSha256": manifest.get("targetJarSha256"),
        "targetJarRuntimePayloadSha256": manifest.get("targetJarRuntimePayloadSha256"),
        "targetUserdevJarSha256": verified_userdev_sha,
        "targetUserdevJarRuntimePayloadSha256": verified_userdev_rps,
        "modporterJarSha256": manifest.get("modporterJarSha256"),
        "targetModIds": target_namespaces,
        "logSha256": log_hashes,
        "vanillaControlEvidence": vanilla_control_summary,
        "dependencyControlEvidence": dep_control_summaries,
        "acceptanceContractEvidence": contract_summary,
        "datapackReloadVerified": datapack_reload_verified,
        "clientReopenVerified": client_reopen_verified,
        "runtimeKey": manifest.get("runtimeKey"),
        "upstreamInvalidPackPathEvidence": upstream_invalid_pack_summary,
        "upstreamConfigRangeDefectEvidence": upstream_config_range_summary,
        "upstreamResourceDefectEvidence": upstream_resource_defect_summary,
        "environmentNotices": allowed,
        "allowedConditions": allowed,
        "preexistingVanillaConditions": preexisting_vanilla,
        "preexistingDependencyConditions": preexisting_dependency,
        "preexistingUpstreamConditions": preexisting_upstream,
        "inheritedConditions": preexisting_upstream,
        "attributedBlockingCount": len(attributed_blocking),
        "attributedBlockingFindings": attributed_blocking,
        "unverifiedFindingCount": len(unverified_blocking),
        "unverifiedBlockingFindings": unverified_blocking,
        "findingCount": len(findings),
        "findings": findings,
        "passed": len(errors) == 0,
        "errors": list(errors),
    }
    return len(errors) == 0, errors, audit


def verify_run(
    run_dir: Path,
    repo_root: Path | None = None,
    expected_modporter_jar: Path | None = None,
    upstream_dir: Path | None = None,
    converted_dir: Path | None = None,
    vanilla_control_run: Path | None = None,
    dependency_control_runs: list[Path] | None = None,
    upstream_invalid_pack_path_evidence: Path | None = None,
    upstream_config_range_defect_evidence: Path | None = None,
    upstream_resource_defect_evidence: Path | None = None,
    expected_creative_tabs: Path | None = None,
    require_client_reopen: bool = False,
    require_datapack_reload: bool = False,
    require_reload_sync_receipt: bool = False,
    acceptance_contract: Path | None = None,
    expected_production_jar: Path | None = None,
    expected_target_userdev_jar: Path | None = None,
    expected_target_mod_ids: list[str] | None = None,
) -> tuple[bool, list[str]]:
    ok, errors, _ = verify_run_detailed(
        run_dir,
        repo_root=repo_root,
        expected_modporter_jar=expected_modporter_jar,
        upstream_dir=upstream_dir,
        converted_dir=converted_dir,
        vanilla_control_run=vanilla_control_run,
        dependency_control_runs=dependency_control_runs,
        upstream_invalid_pack_path_evidence=upstream_invalid_pack_path_evidence,
        upstream_config_range_defect_evidence=upstream_config_range_defect_evidence,
        upstream_resource_defect_evidence=upstream_resource_defect_evidence,
        expected_creative_tabs=expected_creative_tabs,
        require_client_reopen=require_client_reopen,
        require_datapack_reload=require_datapack_reload,
        require_reload_sync_receipt=require_reload_sync_receipt,
        acceptance_contract=acceptance_contract,
        expected_production_jar=expected_production_jar,
        expected_target_userdev_jar=expected_target_userdev_jar,
        expected_target_mod_ids=expected_target_mod_ids,
    )
    return ok, errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify a Forge 1.20.1 strict paired world run.")
    parser.add_argument("--run-dir", type=Path, required=True)
    parser.add_argument("--repo", type=Path, default=None)
    parser.add_argument("--modporter-jar", type=Path, default=None)
    parser.add_argument("--upstream", type=Path, default=None)
    parser.add_argument("--converted", type=Path, default=None)
    parser.add_argument("--vanilla-control-run", type=Path, default=None)
    parser.add_argument("--dependency-control-run", type=Path, action="append", default=[])
    parser.add_argument("--upstream-invalid-pack-path-evidence", type=Path, default=None)
    parser.add_argument("--upstream-config-range-defect-evidence", type=Path, default=None)
    parser.add_argument("--upstream-resource-defect-evidence", type=Path, default=None)
    parser.add_argument("--expected-creative-tabs", type=Path, default=None)
    parser.add_argument("--require-client-reopen", action="store_true", default=False)
    parser.add_argument("--require-datapack-reload", action="store_true", default=False)
    parser.add_argument("--require-reload-sync-receipt", action="store_true", default=False)
    parser.add_argument("--acceptance-contract", type=Path, default=None)
    parser.add_argument("--expected-production-jar", type=Path, default=None)
    parser.add_argument("--expected-target-userdev-jar", type=Path, default=None)
    parser.add_argument("--expected-target-mod-ids", default=None)
    parser.add_argument("--json-out", type=Path, default=None)
    args = parser.parse_args(argv)
    exp_ids = (
        [x.strip() for x in args.expected_target_mod_ids.split(",") if x.strip()]
        if args.expected_target_mod_ids is not None
        else None
    )
    ok, errors, audit = verify_run_detailed(
        args.run_dir,
        repo_root=args.repo,
        expected_modporter_jar=args.modporter_jar,
        upstream_dir=args.upstream,
        converted_dir=args.converted,
        vanilla_control_run=args.vanilla_control_run,
        dependency_control_runs=args.dependency_control_run,
        upstream_invalid_pack_path_evidence=args.upstream_invalid_pack_path_evidence,
        upstream_config_range_defect_evidence=args.upstream_config_range_defect_evidence,
        upstream_resource_defect_evidence=args.upstream_resource_defect_evidence,
        expected_creative_tabs=args.expected_creative_tabs,
        require_client_reopen=args.require_client_reopen,
        require_datapack_reload=args.require_datapack_reload,
        require_reload_sync_receipt=args.require_reload_sync_receipt,
        acceptance_contract=args.acceptance_contract,
        expected_production_jar=args.expected_production_jar,
        expected_target_userdev_jar=args.expected_target_userdev_jar,
        expected_target_mod_ids=exp_ids,
    )
    if args.json_out is not None:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(json.dumps(audit, indent=2), encoding="utf-8")
    if not ok:
        for err in errors:
            print(f"FAIL: {err}", file=sys.stderr)
        return 1
    print(f"Forge 1.20.1 paired strict verification passed: {args.run_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
