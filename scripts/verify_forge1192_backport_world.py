"""Fail-closed verifier for Forge 1.19.2 silent paired Strict world verification runs."""

from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import io
import json
from pathlib import Path
import re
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

PINNED_MC_VERSION = "1.19.2"
PINNED_FORGE_VERSION = "1.19.2-43.5.0"
PINNED_ASSET_INDEX = "1.19"
PINNED_ASSET_INDEX_SIZE = 385608
PINNED_ASSET_INDEX_SHA256 = "ec688c7666eaa7d42090c91969ce99b83d5dc3bea3c88c51294e110a2ce92b41"
PINNED_SOUNDS_OBJECT_SHA1 = "a1daff5daa55f870c29becece97fc88e3da0b18e"
PINNED_SOUNDS_SIZE = 412960
PINNED_SOUNDS_SHA256 = "1cb1df4d0ad1a3be73b7f6a1d747784eb8c0d46c0ca1e3a9d427aae364389ad0"
PINNED_EMISSIVE_SHADER_JARS = {
    "client.jar": "e1ac65de9b471b6916cc457fdcff00c1bafac17027aa79100c4df893b3d956db",
    "client-extra.jar": "b8068935fc7cd142a43decb6ed9aa9efd2e64517a54258fa27f208d674a3a871",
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
    r"^Mod file .+[/\\](?:javafmllanguage|lowcodelanguage|mclanguage|fmlcore)-1\.19\.2-43\.5\.0\.jar is missing mods\.toml file$"
)
UNION_PACK_MSG_RE = re.compile(
    r"^Assets URL 'union:/[^']+/forge-1\.19\.2-43\.5\.0_mapped_official_1\.19\.2\.jar%\d+!/(?:assets|data)/\.mcassetsroot' uses unexpected schema$"
)
FORGE_CFG_HEADER_RE = re.compile(
    r"^Configuration file .+[/\\](?:config|serverconfig)[/\\]([^/\\]+\.toml) is not correct\. Correcting$"
)
FORGE_CFG_NULL_DEFAULT_RE = re.compile(
    r"^Incorrect key [A-Za-z0-9_.\-/ ]+ was corrected from null to its default, .+\.$"
)
FORGE_CFG_THREAD_RE = re.compile(r"^(?:modloading-worker-\d+|Server thread|main|Render thread)$")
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
        return None, "missing or non-pinned assetsDir/assetIndex for 1.19.2"
    assets_root = Path(assets_raw)
    if not assets_root.is_dir():
        return None, f"assetsDir missing: {assets_root}"
    index_path = assets_root / "indexes" / f"{PINNED_ASSET_INDEX}.json"
    if not _is_regular_non_symlink(index_path):
        return None, f"missing asset index: {index_path}"
    index_bytes = index_path.read_bytes()
    if len(index_bytes) != PINNED_ASSET_INDEX_SIZE or _sha256_bytes(index_bytes) != PINNED_ASSET_INDEX_SHA256:
        return None, "pinned 1.19 asset index size/SHA-256 mismatch"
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
            (log_kind == "console" and logger == "minecraft/VanillaPackResources")
            or (log_kind == "game" and logger == "net.minecraft.server.packs.VanillaPackResources/")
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


def _normalize_thread(thread: str) -> str:
    thread = re.sub(r"^Worker-Main-\d+$", "Worker-Main-*", thread)
    return re.sub(r"^modloading-worker-\d+$", "modloading-worker-*", thread)


def _vanilla_key(v_attr: dict) -> tuple[str, str]:
    return (str(v_attr["kind"]), str(v_attr.get("event") or v_attr.get("shader") or ""))


def _is_safe_archive_entry(entry: str) -> bool:
    if not entry or entry.startswith(("/", "\\")) or "\\" in entry:
        return False
    parts = entry.split("/")
    return not any(p in ("", ".", "..") for p in parts)


def _is_allowed_upstream_entry(entry: str, *, allow_refmap: bool = False) -> bool:
    if not _is_safe_archive_entry(entry):
        return False
    if entry.startswith(("data/", "assets/")) or entry.endswith(".mixins.json"):
        return True
    return allow_refmap and entry.endswith(".refmap.json")


def _log_lane_from_key(log_key: str) -> tuple[str, str] | None:
    mapping = {
        "serverInitialLog": ("server-initial", "console"),
        "serverInitialGameLog": ("server-initial", "game"),
        "clientLog": ("client", "console"),
        "clientGameLog": ("client", "game"),
        "serverReopenLog": ("server-reopen", "console"),
        "serverReopenGameLog": ("server-reopen", "game"),
    }
    return mapping.get(log_key)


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


def _verify_userdev_matches_production_structure(
    prod_jar: Path,
    userdev_jar: Path,
    errors: list[str],
    label: str = "target-userdev.jar",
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
                    f"{label} class set mismatch vs productionJar: "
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
                    f"{label} non-class entries differ from productionJar: {diff_keys[:8]}"
                )
    except Exception as exc:
        errors.append(f"Failed comparing {label} with productionJar: {exc}")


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


def _compute_expected_runtime_key(
    manifest: dict,
    target_namespaces: list[str],
    candidate_payload_sha: str,
    *,
    route: str = "forge-1.20.1-to-forge-1.19.2",
    forge_version: str = PINNED_FORGE_VERSION,
) -> str:
    extra_mods = manifest.get("extraModPayloads") or []
    scen = "paired-player-placement-v1" if manifest.get("playerPlacement") is True else "paired-silent-world-v1"
    return fingerprint({
        "format": "modporter.native-payload.v1",
        "route": route,
        "case": ",".join(target_namespaces),
        "candidate": candidate_payload_sha,
        "dependencies": [(str(e["name"]), str(e["runtimePayloadSha256"])) for e in extra_mods],
        "environment": f"forge-{forge_version}-jdk17",
        "scenario": scen,
    })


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
    for lk in ("serverReopenLog", "serverReopenGameLog"):
        lines = log_lines.get(lk)
        if lines is None:
            continue
        text = "\n".join(lines)
        if f"Starting minecraft server version {mc_version}" not in text:
            errors.append(f"{label_prefix}{lk} missing reopen server version marker {mc_version}")
        if port_str and f"Starting Minecraft server on 127.0.0.1:{port_str}" not in text:
            errors.append(f"{label_prefix}{lk} missing reopen server bind port 127.0.0.1:{port_str}")
        if "Done (" not in text or "Stopping server" not in text:
            errors.append(f"{label_prefix}{lk} missing reopen Done/Stopping lifecycle markers")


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
        if "clientOnlyTarget" in srv_init and (srv_init.get("clientOnlyTarget") is True) != client_only:
            errors.append(f"{label_prefix}server-initial clientOnlyTarget mismatch vs manifest ({client_only})")
        if client_only:
            loaded = srv_init.get("loadedTargetModIds") or []
            if loaded:
                errors.append(f"{label_prefix}clientOnlyTarget server unexpectedly loaded target mods: {loaded}")
        else:
            loaded = srv_init.get("loadedTargetModIds")
            if not isinstance(loaded, list) or not all(t in loaded for t in target_namespaces):
                errors.append(f"{label_prefix}server-initial did not load all target mod IDs")
            else:
                foreign = [x for x in loaded if x not in target_namespaces]
                if foreign:
                    errors.append(f"{label_prefix}server-initial loaded unexpected foreign mod IDs: {foreign}")
            if int(srv_init.get("registeredBlockEntityTypeCount", 0)) > 0 and int(srv_init.get("verifiedBlockEntityCount", 0)) == 0:
                errors.append(f"{label_prefix}server-initial registered BlockEntityTypes but verified 0 BlockEntities")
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
    if obj.get("schema") != "modporter.forge1192-acceptance-contract.v1":
        c_errors.append(f"Unsupported acceptance contract schema: {obj.get('schema')!r}")
    if obj.get("route") != "forge-1.20.1-to-forge-1.19.2":
        c_errors.append(f"Acceptance contract route mismatch: {obj.get('route')!r}")
    req_targets = obj.get("targetModIds")
    if not isinstance(req_targets, list) or not req_targets or not all(isinstance(x, str) and x for x in req_targets):
        c_errors.append("Acceptance contract targetModIds must be a non-empty list of strings")
    elif srv_init is not None:
        actual_targets = [str(x) for x in (srv_init.get("targetModIds") or [])]
        if actual_targets != req_targets:
            c_errors.append(f"Acceptance contract targetModIds mismatch: expected {req_targets}, got {actual_targets}")
    if not isinstance(obj.get("playerPlacement"), bool):
        c_errors.append("Acceptance contract playerPlacement must be a boolean")
    elif (manifest.get("playerPlacement") is True) != obj["playerPlacement"]:
        c_errors.append(f"Acceptance contract playerPlacement mismatch: expected {obj['playerPlacement']}, got {manifest.get('playerPlacement')!r}")
    if "clientOnlyTarget" in obj:
        if not isinstance(obj["clientOnlyTarget"], bool):
            c_errors.append("Acceptance contract clientOnlyTarget must be a boolean")
        elif (manifest.get("clientOnlyTarget") is True) != obj["clientOnlyTarget"]:
            c_errors.append(f"Acceptance contract clientOnlyTarget mismatch: expected {obj['clientOnlyTarget']}, got {manifest.get('clientOnlyTarget')!r}")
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
                c_errors.append(f"Acceptance contract orderedExtraModPayloads[{idx}] invalid")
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
        "playerPlacement": obj.get("playerPlacement"),
        "productionJarSha256": obj.get("productionJarSha256"),
        "productionJarRuntimePayloadSha256": obj.get("productionJarRuntimePayloadSha256"),
        "targetUserdevJarSha256": obj.get("targetUserdevJarSha256"),
        "targetUserdevJarRuntimePayloadSha256": obj.get("targetUserdevJarRuntimePayloadSha256"),
    }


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
    if manifest.get("vanillaControl") is True:
        if (run_dir / "target-userdev.jar").exists():
            errors.append("Vanilla control run must not contain target-userdev.jar")
        for side in ("server", "client"):
            mods_dir = run_dir / "runtime" / side / "mods"
            if mods_dir.is_dir():
                jars = sorted(p.name for p in mods_dir.glob("*.jar"))
                if jars:
                    errors.append(f"Vanilla control runtime/{side}/mods must be empty (found {jars})")
        return None, None

    actual_prod_sha = _sha256(prod_jar_path) if (prod_jar_path is not None and _is_regular_non_symlink(prod_jar_path)) else None
    if prod_jar_path is not None and actual_prod_sha is not None:
        try:
            prod_ids = _extract_jar_mod_ids(prod_jar_path)
            missing_p = [t for t in target_namespaces if t not in prod_ids]
            if missing_p:
                errors.append(f"productionJar missing target mod IDs: {missing_p} (found {sorted(prod_ids)})")
        except Exception as exc:
            prod_ids = set()
            errors.append(f"Invalid productionJar mods.toml/jarjar: {exc}")
    else:
        prod_ids = set()

    if expected_production_jar is not None:
        if not _is_regular_non_symlink(expected_production_jar):
            errors.append(f"Missing expected productionJar: {expected_production_jar}")
        else:
            exp_p_sha = _sha256(expected_production_jar)
            exp_p_rps = runtime_payload(expected_production_jar)
            if manifest.get("targetJarSha256") != exp_p_sha or actual_prod_sha != exp_p_sha:
                errors.append(f"productionJar SHA-256 mismatch vs --expected-production-jar ({exp_p_sha})")
            if actual_prod_payload != exp_p_rps:
                errors.append(f"productionJar runtimePayload SHA-256 mismatch vs --expected-production-jar ({exp_p_rps})")

    if contract_obj is not None:
        c_p_sha = contract_obj.get("productionJarSha256")
        if _is_hex_sha256(c_p_sha) and (manifest.get("targetJarSha256") != c_p_sha or actual_prod_sha != c_p_sha):
            errors.append(f"productionJar SHA-256 mismatch vs acceptance contract: expected {c_p_sha}, got {actual_prod_sha}")
        c_p_rps = contract_obj.get("productionJarRuntimePayloadSha256")
        if _is_hex_sha256(c_p_rps) and actual_prod_payload != c_p_rps:
            errors.append(f"productionJar runtimePayload SHA-256 mismatch vs acceptance contract: expected {c_p_rps}, got {actual_prod_payload}")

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
    if not isinstance(extra_entries, list):
        errors.append("run-manifest.json extraModPayloads must be a list")
        expected_extras: set[tuple[str, str, str]] = set()
    else:
        expected_extras = set()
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

    # Unconditionally require target-userdev.jar and runtime/{side}/mods binding for every non-control run.
    root_userdev = run_dir / "target-userdev.jar"
    verified_u_sha: str | None = None
    verified_u_rps: str | None = None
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
            else:
                m_ud_sha = _sha256(m_ud)
                m_ud_rps = runtime_payload(m_ud)
                if m_ud_sha != root_sha or m_ud_rps != root_rps:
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
                errors.append(f"target-userdev.jar missing target mod IDs: {missing_u} (found {sorted(u_ids)})")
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
                errors.append(f"target-userdev.jar SHA-256 mismatch vs acceptance contract: expected {cu_sha}, got {root_sha}")
            cu_rps = contract_obj.get("targetUserdevJarRuntimePayloadSha256")
            if _is_hex_sha256(cu_rps) and root_rps != cu_rps:
                errors.append(f"target-userdev.jar runtimePayload SHA-256 mismatch vs acceptance contract: expected {cu_rps}, got {root_rps}")

        if client_only:
            srv_mods = run_dir / "runtime" / "server" / "mods"
            if (srv_mods / "target-userdev.jar").exists():
                errors.append("clientOnlyTarget run must not load target-userdev.jar in runtime/server/mods")
            if srv_mods.is_dir():
                for jp in sorted(srv_mods.glob("*.jar")):
                    if not _is_regular_non_symlink(jp):
                        continue
                    try:
                        jids = _extract_jar_mod_ids(jp)
                        overlap = sorted(jids & set(target_namespaces))
                        if overlap:
                            errors.append(f"clientOnlyTarget server mods unexpectedly contains target mod {overlap} in {jp.name}")
                    except Exception:
                        errors.append(f"Unreadable JAR in clientOnlyTarget runtime/server/mods: {jp.name}")

        required_sides = ("client",) if client_only else ("server", "client")
        prod_name = prod_jar_path.name if prod_jar_path is not None else ""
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

    _verify_raw_log_lifecycle(PINNED_MC_VERSION, ctrl_manifest, ctrl_log_lines, "Vanilla control ", ctrl_errors)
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
    upstream_attr_lines: dict[tuple[str, int], dict],
    used_attr_lines: list[tuple[str, int]],
    findings: list[dict],
    allowed: list[dict],
    preexisting_vanilla: list[dict],
    preexisting_upstream: list[dict],
    errors: list[str],
) -> None:
    datapack_pats = [
        re.compile(rf"(?:Parsing error loading recipe|Couldn't parse loot table|Couldn't parse loot modifier|Parsing error loading biome modifier|Parsing error loading.*?) {re.escape(ns)}:")
        for ns in target_namespaces
    ]

    console_cfg_headers = _forge_config_header_indices(console_lines, "console", lane)
    game_cfg_headers = _forge_config_header_indices(game_lines, "game", lane)

    # Pre-count verified vanilla diagnostics across console & game logs so mismatches / count increases fail closed.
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

            # Verified pre-existing vanilla client diagnostic (separate from findings; never weakens crashes/mismatches/increases).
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

            # Verified pre-existing upstream baseline diagnostic (never waives LOG_FATAL_PATTERNS crashes).
            attr_key = (log_key, line_no)
            attr = upstream_attr_lines.get(attr_key)
            is_fatal_crash = any(p.search(clean_line) for p in LOG_FATAL_PATTERNS)
            if attr is not None and not is_fatal_crash and attr["checkFn"](clean_line):
                used_attr_lines.append(attr_key)
                preexisting_upstream.append({
                    "lane": lane,
                    "log": log_kind,
                    "logKey": log_key,
                    "line": line_no,
                    "severity": severity,
                    "category": "upstream",
                    "conditionId": f"upstream-baseline:{attr['entryId']}",
                    "blocksAcceptance": False,
                    "upstreamEvidence": {
                        "entryId": attr["entryId"],
                        "kind": attr["kind"],
                        "exactTargetLine": attr["targetText"],
                        "exactBaselineLine": attr["baselineText"],
                        "blocksAcceptance": False,
                    },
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
            tags = []
            if "vanillaAttribution" in finding:
                tags.append(f"vanilla-unqualified: {finding['vanillaAttribution']['kind']}")
            suffix = f" [{'; '.join(tags)}]" if tags else ""
            sev_label = f"game-log-only {finding['severity']}" if is_game_only else finding["severity"]
            errors.append(f"{log_key}:{line_no} ({sev_label}): {clean_line.strip()[:220]}{suffix}")


def _load_and_verify_inherited_evidence(
    evidence_path: Path,
    manifest: dict,
    prod_jar_path: Path | None,
    target_namespaces: list[str],
    target_srv_init: dict | None,
    target_cli: dict | None,
    errors: list[str],
) -> tuple[dict[tuple[str, int], dict], dict | None]:
    doc = _load_json(evidence_path, "upstream-baseline-evidence.json", errors)
    if doc is None:
        return {}, None

    schema = doc.get("schema")
    if schema not in ("modporter.inherited-1201-resource-defect.v1", "modporter.inherited-1201-resource-defect.v2"):
        errors.append(f"Unsupported upstream-baseline-evidence schema: {schema}")
        return {}, None

    target_mod_id = doc.get("targetModId")
    if not isinstance(target_mod_id, str) or not target_mod_id or target_mod_id not in target_namespaces:
        errors.append(f"Inherited evidence targetModId {target_mod_id!r} not in target mod IDs {target_namespaces}")
        return {}, None

    if prod_jar_path is None or not _is_regular_non_symlink(prod_jar_path):
        errors.append("Inherited evidence requires an existing target productionJar")
        return {}, None
    actual_target_jar_sha = _sha256(prod_jar_path)
    if doc.get("targetJarSha256") != actual_target_jar_sha or doc.get("targetJarSha256") != manifest.get("targetJarSha256"):
        errors.append("Inherited evidence targetJarSha256 mismatch against target productionJar")
        return {}, None

    baseline_info = doc.get("baselineRun")
    if not isinstance(baseline_info, dict):
        errors.append("Inherited evidence missing baselineRun object")
        return {}, None
    base_manifest_path = Path(str(baseline_info.get("manifestPath", "")))
    base_manifest = _load_json(base_manifest_path, "baseline run-manifest.json", errors)
    if base_manifest is None:
        return {}, None
    for key in ("buildExit", "serverInitialExit", "clientExit", "serverReopenExit"):
        if base_manifest.get(key) != 0:
            errors.append(f"Baseline run non-zero {key}: {base_manifest.get(key)}")
    if base_manifest.get("modporterJar") is not None or base_manifest.get("modporterJarSha256") is not None:
        errors.append("Baseline run must be an unmodified upstream 1.20.1 run (modporterJar must be null)")
    base_jar_path = Path(str(base_manifest.get("productionJar", "")))
    if not _is_regular_non_symlink(base_jar_path):
        errors.append(f"Missing baseline productionJar: {base_jar_path}")
        return {}, None
    actual_base_jar_sha = _sha256(base_jar_path)
    if actual_base_jar_sha != baseline_info.get("targetJarSha256") or actual_base_jar_sha != base_manifest.get("targetJarSha256"):
        errors.append("Baseline productionJar SHA-256 mismatch")
        return {}, None
    if base_manifest.get("targetJarRuntimePayloadSha256"):
        if runtime_payload(base_jar_path) != base_manifest["targetJarRuntimePayloadSha256"]:
            errors.append("Baseline productionJar runtimePayload SHA-256 mismatch")
    try:
        base_prod_ids = _extract_jar_mod_ids(base_jar_path)
        if target_mod_id not in base_prod_ids:
            errors.append(f"Baseline productionJar missing targetModId {target_mod_id!r} (found {sorted(base_prod_ids)})")
    except Exception as exc:
        base_prod_ids = set()
        errors.append(f"Invalid baseline productionJar mods.toml/jarjar: {exc}")

    base_common_dir = _check_artifact_colocation(
        base_manifest,
        (
            "serverInitialReceipt", "serverReopenReceipt", "clientReceipt", "isolationReceipt", "screenshotPath",
            *ALLOWED_LOG_KEYS,
        ),
        "Baseline",
        errors,
    )
    base_dir = base_manifest_path.parent
    base_ud = base_dir / "target-userdev.jar"
    if _is_regular_non_symlink(base_ud):
        _verify_userdev_matches_production_structure(base_jar_path, base_ud, errors, label="baseline target-userdev.jar")
        base_ud_sha = _sha256(base_ud)
        base_ud_rps = runtime_payload(base_ud)
        for side in (("client",) if base_manifest.get("clientOnlyTarget") is True else ("server", "client")):
            side_ud = base_dir / "runtime" / side / "mods" / "target-userdev.jar"
            if (base_dir / "runtime" / side / "mods").is_dir():
                if not _is_regular_non_symlink(side_ud) or _sha256(side_ud) != base_ud_sha or runtime_payload(side_ud) != base_ud_rps:
                    errors.append(f"Baseline runtime/{side}/mods/target-userdev.jar missing or mismatched vs root target-userdev.jar")
    elif (base_dir / "runtime" / "client" / "mods").is_dir() or (base_dir / "runtime" / "server" / "mods").is_dir():
        errors.append(f"Missing or linked baseline target-userdev.jar: {base_ud}")
    if base_manifest.get("runtimeKey") and base_prod_ids:
        base_t_ids = [target_mod_id]
        base_srv_path = Path(str(base_manifest.get("serverInitialReceipt", "")))
        if _is_regular_non_symlink(base_srv_path):
            try:
                bt = json.loads(base_srv_path.read_text(encoding="utf-8-sig")).get("targetModIds")
                if isinstance(bt, list) and bt:
                    base_t_ids = [str(x) for x in bt]
            except Exception:
                pass
        exp_base_rkey = _compute_expected_runtime_key(
            base_manifest,
            base_t_ids,
            runtime_payload(base_jar_path),
            route="forge-1.19.2-to-forge-1.20.1",
            forge_version="1.20.1-47.4.0",
        )
        if base_manifest.get("runtimeKey") != exp_base_rkey:
            errors.append(f"Baseline runtimeKey mismatch: expected {exp_base_rkey}, got {base_manifest.get('runtimeKey')!r}")

    base_srv_init = _load_json(Path(str(base_manifest.get("serverInitialReceipt", ""))), "baseline server-initial-receipt.json", errors)
    base_cli = _load_json(Path(str(base_manifest.get("clientReceipt", ""))), "baseline client-receipt.json", errors)
    base_srv_reopen = _load_json(Path(str(base_manifest.get("serverReopenReceipt", ""))), "baseline server-reopen-receipt.json", errors)
    base_iso = _load_json(Path(str(base_manifest.get("isolationReceipt", ""))), "baseline desktop-isolation.json", errors)
    if base_srv_init is not None:
        if base_srv_init.get("passed") is not True or base_srv_init.get("failures") or base_srv_init.get("clientJoined") is not True:
            errors.append("Baseline server-initial receipt did not pass cleanly with client join")
        if target_mod_id not in (base_srv_init.get("loadedTargetModIds") or []):
            errors.append(f"Baseline server-initial did not load {target_mod_id}")
        if target_srv_init is not None:
            for field in ("placedBlockCount", "verifiedBlockEntityCount", "verifiedItemCount", "verifiedEntityCount", "verifiedDimensionCount"):
                if int(target_srv_init.get(field, 0)) < int(base_srv_init.get(field, 0)):
                    errors.append(
                        f"Behavioral regression vs baseline for {field}: target={target_srv_init.get(field, 0)} < baseline={base_srv_init.get(field, 0)}"
                    )
    if base_cli is not None:
        if base_cli.get("passed") is not True or base_cli.get("failures"):
            errors.append("Baseline client receipt did not pass cleanly")
        if target_mod_id not in (base_cli.get("loadedTargetModIds") or []):
            errors.append(f"Baseline client did not load {target_mod_id}")
    if base_srv_reopen is not None:
        if base_srv_reopen.get("passed") is not True or base_srv_reopen.get("failures"):
            errors.append("Baseline server-reopen receipt did not pass cleanly")
        if base_srv_init is not None:
            for field in ("placedBlockCount", "verifiedBlockEntityCount", "verifiedDimensionCount"):
                if base_srv_reopen.get(field) != base_srv_init.get(field):
                    errors.append(f"Baseline server-reopen {field} mismatch")
    if base_iso is not None:
        if base_iso.get("active") is not True or base_iso.get("windowHintsApplied") is not True or base_iso.get("createWindowIntercepted") is not True:
            errors.append("Baseline desktop isolation incomplete")
    base_shot = Path(str(base_manifest.get("screenshotPath", "")))
    if not _is_regular_non_symlink(base_shot):
        errors.append(f"Missing baseline screenshot PNG: {base_shot}")
    else:
        bdata = base_shot.read_bytes()
        if not bdata.startswith(PNG_MAGIC) or len(bdata) < 128:
            errors.append("Invalid or tiny baseline screenshot PNG")

    base_log_lines: dict[str, list[str] | None] = {}
    for log_key in ALLOWED_LOG_KEYS:
        raw_base_log = base_manifest.get(log_key)
        if schema == "modporter.inherited-1201-resource-defect.v1" and log_key.endswith("GameLog") and not raw_base_log:
            continue
        base_log_path = Path(str(raw_base_log or ""))
        if not _is_regular_non_symlink(base_log_path):
            errors.append(f"Missing baseline {log_key}: {base_log_path}")
            continue
        exp_sha_key = log_key + "Sha256"
        if base_manifest.get(exp_sha_key) and _sha256(base_log_path) != base_manifest[exp_sha_key]:
            errors.append(f"Baseline {log_key} SHA-256 mismatch")
        lines_list = base_log_path.read_text(encoding="utf-8-sig", errors="replace").splitlines()
        base_log_lines[log_key] = lines_list
        for line_no, line in enumerate(lines_list, start=1):
            clean = ANSI_RE.sub("", line)
            for pat in LOG_FATAL_PATTERNS:
                if pat.search(clean):
                    errors.append(f"Baseline {log_key}:{line_no} fatal pattern ({pat.pattern}): {clean.strip()[:220]}")
                    break
    if schema == "modporter.inherited-1201-resource-defect.v2":
        _verify_raw_log_lifecycle("1.20.1", base_manifest, base_log_lines, "Baseline ", errors)

    entries = doc.get("entries")
    if not isinstance(entries, list) or not entries:
        errors.append("Inherited evidence must contain a non-empty entries list")
        return {}, None

    attr_lines: dict[tuple[str, int], dict] = {}
    verified_entries: list[dict] = []
    allowed_kinds = {"inherited-1201-resource-defect", "inherited-1201-texture-mipmap-defect"}
    mipmap_logger_pairs = {
        "console": ("minecraft/SpriteLoader", "minecraft/TextureAtlas"),
        "game": ("net.minecraft.client.renderer.texture.SpriteLoader/", "net.minecraft.client.renderer.texture.TextureAtlas/"),
    }
    with zipfile.ZipFile(prod_jar_path) as target_zf, zipfile.ZipFile(base_jar_path) as base_zf:
        target_names = set(target_zf.namelist())
        base_names = set(base_zf.namelist())
        for idx, entry in enumerate(entries):
            if not isinstance(entry, dict) or entry.get("kind") not in allowed_kinds:
                errors.append(f"Inherited evidence entry[{idx}] has invalid kind")
                continue
            entry_kind = str(entry["kind"])
            entry_id = str(entry.get("id") or f"entry-{idx}")
            resources = entry.get("resources") or []
            absent_resources = entry.get("absentResources") or []
            if not isinstance(resources, list) or not isinstance(absent_resources, list) or not (resources or absent_resources):
                errors.append(f"Inherited evidence entry {entry_id} lacks resources or absentResources proof")
                continue
            resource_ok = True
            verified_resources: list[dict] = []
            for res in resources:
                if not isinstance(res, dict):
                    errors.append(f"Inherited evidence entry {entry_id} has non-object resource")
                    resource_ok = False
                    continue
                res_entry = str(res.get("entry", ""))
                exp_sha = str(res.get("sha256", ""))
                src_path = Path(str(res.get("upstreamSourcePath", "")))
                if not _is_allowed_upstream_entry(res_entry) or not exp_sha or not _is_regular_non_symlink(src_path):
                    errors.append(f"Inherited evidence entry {entry_id} resource incomplete or missing: {res_entry}")
                    resource_ok = False
                    continue
                src_sha = _sha256(src_path)
                if res_entry not in target_names or res_entry not in base_names:
                    errors.append(f"Inherited evidence entry {entry_id} resource missing in JAR: {res_entry}")
                    resource_ok = False
                    continue
                tgt_sha = _sha256_bytes(target_zf.read(res_entry))
                base_sha = _sha256_bytes(base_zf.read(res_entry))
                if not (src_sha == exp_sha == tgt_sha == base_sha):
                    errors.append(
                        f"Inherited evidence entry {entry_id} resource SHA-256 mismatch for {res_entry}: "
                        f"expected={exp_sha} src={src_sha} target={tgt_sha} baseline={base_sha}"
                    )
                    resource_ok = False
                    continue
                verified_resources.append({
                    "entry": res_entry,
                    "sha256": exp_sha,
                    "upstreamSourcePath": str(src_path),
                })

            verified_absent: list[dict] = []
            for ares in absent_resources:
                if not isinstance(ares, dict):
                    errors.append(f"Inherited evidence entry {entry_id} has non-object absentResource")
                    resource_ok = False
                    continue
                res_entry = str(ares.get("entry", ""))
                src_root_raw = str(ares.get("upstreamSourceRoot", ""))
                if not _is_allowed_upstream_entry(res_entry, allow_refmap=True) or not src_root_raw:
                    errors.append(f"Inherited evidence entry {entry_id} absentResource invalid: {res_entry}")
                    resource_ok = False
                    continue
                src_root = Path(src_root_raw)
                if not src_root.is_dir():
                    errors.append(f"Inherited evidence entry {entry_id} missing upstreamSourceRoot: {src_root}")
                    resource_ok = False
                    continue
                if (src_root / res_entry).exists() or res_entry in base_names or res_entry in target_names:
                    errors.append(f"Inherited evidence entry {entry_id} absentResource unexpectedly exists: {res_entry}")
                    resource_ok = False
                    continue
                verified_absent.append({"entry": res_entry, "upstreamSourceRoot": str(src_root)})
            if not resource_ok:
                continue

            log_matches = entry.get("logMatches")
            if not isinstance(log_matches, list) or not log_matches:
                errors.append(f"Inherited evidence entry {entry_id} lacks logMatches")
                continue

            lane_counts: dict[str, dict[str, int]] = {}
            match_summaries: list[dict] = []
            for m in log_matches:
                if not isinstance(m, dict):
                    errors.append(f"Inherited evidence entry {entry_id} has invalid logMatch")
                    continue
                log_key = m.get("logKey")
                base_log_key = m.get("baselineLogKey", log_key)
                if log_key not in ALLOWED_LOG_KEYS or base_log_key != log_key:
                    errors.append(f"Inherited evidence entry {entry_id} has invalid/mismatched logKey: {log_key} vs {base_log_key}")
                    continue
                lane_info = _log_lane_from_key(str(log_key))
                assert lane_info is not None
                lane_name, log_kind = lane_info
                tgt_log_path = Path(str(manifest.get(log_key, "")))
                base_log_path = Path(str(base_manifest.get(base_log_key, "")))
                if not _is_regular_non_symlink(tgt_log_path) or not _is_regular_non_symlink(base_log_path):
                    errors.append(f"Inherited evidence entry {entry_id} missing log file for {log_key}")
                    continue
                tgt_log_sha = _sha256(tgt_log_path)
                base_log_sha = _sha256(base_log_path)
                if tgt_log_sha != m.get("targetLogSha256") or base_log_sha != m.get("baselineLogSha256"):
                    errors.append(f"Inherited evidence entry {entry_id} log SHA-256 mismatch for {log_key}")
                    continue
                tgt_lines = m.get("targetLines")
                base_lines = m.get("baselineLines")
                if not (isinstance(tgt_lines, list) and tgt_lines and isinstance(base_lines, list) and base_lines):
                    errors.append(f"Inherited evidence entry {entry_id} missing line numbers for {log_key}")
                    continue
                if len(set(tgt_lines)) != len(tgt_lines) or len(set(base_lines)) != len(base_lines):
                    errors.append(f"Inherited evidence entry {entry_id} duplicate line numbers for {log_key}")
                    continue
                if len(base_lines) < len(tgt_lines):
                    errors.append(f"Inherited evidence entry {entry_id} fewer baseline lines than target lines for {log_key}")
                    continue
                tgt_all = tgt_log_path.read_text(encoding="utf-8-sig", errors="replace").splitlines()
                base_all = base_log_path.read_text(encoding="utf-8-sig", errors="replace").splitlines()
                if any(not isinstance(n, int) or n < 1 or n > len(tgt_all) for n in tgt_lines):
                    errors.append(f"Inherited evidence entry {entry_id} out-of-range targetLines for {log_key}")
                    continue
                if any(not isinstance(n, int) or n < 1 or n > len(base_all) for n in base_lines):
                    errors.append(f"Inherited evidence entry {entry_id} out-of-range baselineLines for {log_key}")
                    continue

                # Parse every target and baseline event strictly (rejects malformed/bare lines, spoofed loggers, crashes).
                parsed_sigs: set[tuple[str, str, str, str, str]] = set()
                sample_tgt_line = ""
                sample_base_line = ""
                bad_match = False
                for n in tgt_lines:
                    clean_t = ANSI_RE.sub("", tgt_all[n - 1])
                    if any(p.search(clean_t) for p in LOG_FATAL_PATTERNS):
                        errors.append(f"Inherited evidence entry {entry_id} cannot waive fatal crash line at {log_key}:{n}")
                        bad_match = True
                        break
                    pt = _parse_event(clean_t, log_kind)
                    if pt is None:
                        errors.append(f"Inherited evidence entry {entry_id} target line {log_key}:{n} is not a structured event")
                        bad_match = True
                        break
                    parsed_sigs.add(("T", _normalize_thread(pt["thread"]), pt["level"], pt["logger"], pt["message"].rstrip()))
                    sample_tgt_line = clean_t.strip()
                for n in base_lines:
                    clean_b = ANSI_RE.sub("", base_all[n - 1])
                    pb = _parse_event(clean_b, log_kind)
                    if pb is None:
                        errors.append(f"Inherited evidence entry {entry_id} baseline line {log_key}:{n} is not a structured event")
                        bad_match = True
                        break
                    parsed_sigs.add(("B", _normalize_thread(pb["thread"]), pb["level"], pb["logger"], pb["message"].rstrip()))
                    sample_base_line = clean_b.strip()
                if bad_match:
                    continue

                tgt_sigs = {s[1:] for s in parsed_sigs if s[0] == "T"}
                base_sigs = {s[1:] for s in parsed_sigs if s[0] == "B"}
                if len(tgt_sigs) != 1 or len(base_sigs) != 1:
                    errors.append(f"Inherited evidence entry {entry_id} lines are not homogeneous for {log_key}")
                    continue
                t_thread, t_level, t_logger, t_msg = next(iter(tgt_sigs))
                b_thread, b_level, b_logger, b_msg = next(iter(base_sigs))
                if entry_kind == "inherited-1201-texture-mipmap-defect":
                    exp_b_logger, exp_t_logger = mipmap_logger_pairs[log_kind]
                    logger_ok = (b_logger == exp_b_logger and t_logger == exp_t_logger)
                else:
                    logger_ok = (b_logger == t_logger)
                if not (t_thread == b_thread and t_level == b_level and logger_ok and t_msg == b_msg):
                    errors.append(
                        f"Inherited evidence entry {entry_id} timestamp-free lines do not match verbatim for {log_key}: "
                        f"target={(t_thread, t_level, t_logger, t_msg)} baseline={(b_thread, b_level, b_logger, b_msg)}"
                    )
                    continue

                expected_sig = (t_thread, t_level, t_logger, t_msg)
                def _make_check(sig=expected_sig, lk=log_kind):
                    def _check(clean_line: str) -> bool:
                        ev = _parse_event(clean_line, lk)
                        if ev is None:
                            return False
                        return (_normalize_thread(ev["thread"]), ev["level"], ev["logger"], ev["message"].rstrip()) == sig
                    return _check
                check_fn = _make_check()
                for ln in tgt_lines:
                    k = (log_key, ln)
                    if k in attr_lines:
                        errors.append(f"Duplicate attribution entry for {log_key}:{ln}")
                        continue
                    attr_lines[k] = {
                        "entryId": entry_id,
                        "kind": entry_kind,
                        "targetText": sample_tgt_line,
                        "baselineText": sample_base_line,
                        "checkFn": check_fn,
                    }
                lane_counts.setdefault(lane_name, {})[log_kind] = len(tgt_lines)
                match_summaries.append({
                    "logKey": log_key,
                    "targetLines": tgt_lines,
                    "targetLogSha256": tgt_log_sha,
                    "baselineLogKey": base_log_key,
                    "baselineLines": base_lines,
                    "baselineLogSha256": base_log_sha,
                    "normalizedEvent": list(expected_sig),
                })
            for lane_name, kinds in lane_counts.items():
                if kinds.get("console", 0) != kinds.get("game", 0) or kinds.get("console", 0) == 0:
                    errors.append(
                        f"Inherited evidence entry {entry_id} requires paired equal console and game log matches for {lane_name} (got {kinds})"
                    )
            verified_entries.append({
                "id": entry_id,
                "kind": entry_kind,
                "resources": verified_resources,
                "absentResources": verified_absent,
                "logMatches": match_summaries,
            })

    summary = {
        "schema": schema,
        "evidencePath": str(evidence_path),
        "evidenceSha256": _sha256(evidence_path),
        "targetModId": target_mod_id,
        "targetJarSha256": actual_target_jar_sha,
        "baselineManifestPath": str(base_manifest_path),
        "baselineJarSha256": actual_base_jar_sha,
        "blocksAcceptance": False,
        "verifiedEntries": verified_entries,
    }
    return attr_lines, summary


def verify_run_detailed(
    run_dir: Path,
    repo_root: Path | None = None,
    expected_modporter_jar: Path | None = None,
    upstream_dir: Path | None = None,
    converted_dir: Path | None = None,
    upstream_baseline_evidence: Path | None = None,
    vanilla_control_run: Path | None = None,
    acceptance_contract: Path | None = None,
    expected_production_jar: Path | None = None,
    expected_target_userdev_jar: Path | None = None,
    expected_target_mod_ids: list[str] | None = None,
) -> tuple[bool, list[str], dict]:
    errors: list[str] = []
    findings: list[dict] = []
    allowed: list[dict] = []
    preexisting_vanilla: list[dict] = []
    preexisting_upstream: list[dict] = []
    manifest = _load_json(run_dir / "run-manifest.json", "run-manifest.json", errors)
    if manifest is None:
        return False, errors, {
            "schema": "modporter.forge1192-world-audit.v4",
            "runtimeWarningPolicy": RUNTIME_WARNING_POLICY,
            "manifestRuntimeWarningPolicy": None,
            "runDir": str(run_dir),
            "passed": False,
            "findingCount": 0,
            "findings": findings,
            "environmentNotices": allowed,
            "allowedConditions": allowed,
            "preexistingVanillaConditions": preexisting_vanilla,
            "preexistingUpstreamConditions": preexisting_upstream,
            "inheritedConditions": preexisting_upstream,
            "vanillaControlEvidence": None,
            "upstreamBaselineEvidence": None,
            "acceptanceContractEvidence": None,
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

    is_vanilla_control = manifest.get("vanillaControl") is True
    prod_jar_raw = manifest.get("productionJar")
    actual_prod_payload: str | None = None
    if not is_vanilla_control:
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
                    errors.append("productionJar runtimePayload SHA-256 mismatch")
            except Exception as exc:
                errors.append(f"Invalid productionJar archive ({prod_jar_raw}): {exc}")

    if expected_modporter_jar is not None:
        if not _is_regular_non_symlink(expected_modporter_jar):
            errors.append(f"Missing expected ModPorter JAR: {expected_modporter_jar}")
        elif manifest.get("modporterJarSha256") != _sha256(expected_modporter_jar):
            errors.append("modporterJarSha256 mismatch")

    if repo_root is not None:
        verifier = repo_root / "scripts" / "verify_forge1192_backport_rule_scope.py"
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

    common_dir = _check_artifact_colocation(
        manifest,
        (
            "serverInitialReceipt", "serverReopenReceipt", "clientReceipt", "isolationReceipt", "screenshotPath",
            *ALLOWED_LOG_KEYS,
        ),
        "Run",
        errors,
    )
    for pk, sk, lbl in (
        ("serverInitialReceipt", "serverInitialReceiptSha256", "server-initial-receipt.json"),
        ("serverReopenReceipt", "serverReopenReceiptSha256", "server-reopen-receipt.json"),
        ("clientReceipt", "clientReceiptSha256", "client-receipt.json"),
        ("isolationReceipt", "isolationReceiptSha256", "desktop-isolation.json"),
        ("screenshotPath", "screenshotPathSha256", "screenshot PNG"),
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
        if not is_vanilla_control and not target_namespaces:
            errors.append("Missing expected target mod IDs")
        if expected_target_mod_ids is not None and target_namespaces != expected_target_mod_ids:
            errors.append(
                f"targetModIds mismatch vs --expected-target-mod-ids: "
                f"expected {expected_target_mod_ids}, got {target_namespaces}"
            )

    if srv_reopen is not None:
        if srv_reopen.get("passed") is not True:
            errors.append(f"server-reopen failed: {srv_reopen.get('failures')}")
        if srv_init is not None:
            for field in ("placedBlockCount", "verifiedBlockEntityCount", "verifiedDimensionCount"):
                if srv_reopen.get(field) != srv_init.get(field):
                    errors.append(f"server-reopen {field} ({srv_reopen.get(field)}) != server-initial ({srv_init.get(field)})")

    if cli_rec is not None:
        if cli_rec.get("passed") is not True:
            errors.append(f"client probe failed: {cli_rec.get('failures')}")
        client_ids = cli_rec.get("loadedTargetModIds")
        if not isinstance(client_ids, list) or not all(t in client_ids for t in target_namespaces):
            errors.append("client probe did not load all target mod IDs")
        elif target_namespaces:
            foreign_cli = [x for x in client_ids if x not in target_namespaces]
            if foreign_cli:
                errors.append(f"client probe loaded unexpected foreign target mod IDs: {foreign_cli}")
        if int(cli_rec.get("screenshotWidth", 0)) <= 0 or int(cli_rec.get("screenshotHeight", 0)) <= 0:
            errors.append("client receipt reported zero screenshot dimensions")
        if int(cli_rec.get("screenshotDistinctPixels", 0)) < 4:
            errors.append(f"client screenshot too uniform: distinctPixels={cli_rec.get('screenshotDistinctPixels')}")

    if not is_vanilla_control:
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

    contract_obj: dict | None = None
    contract_summary: dict | None = None
    if acceptance_contract is not None:
        contract_obj, contract_summary = _load_and_verify_acceptance_contract(
            acceptance_contract, manifest, srv_init, errors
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

    if not is_vanilla_control:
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

    attr_lines: dict[tuple[str, int], dict] = {}
    evidence_summary: dict | None = None
    if upstream_baseline_evidence is not None:
        prod_jar_path = Path(prod_jar_raw) if prod_jar_raw else None
        attr_lines, evidence_summary = _load_and_verify_inherited_evidence(
            upstream_baseline_evidence, manifest, prod_jar_path, target_namespaces, srv_init, cli_rec, errors
        )

    vanilla_control_counts: dict[tuple[tuple[str, str], str], int] | None = None
    vanilla_control_summary: dict | None = None
    if vanilla_control_run is not None:
        vanilla_control_counts, vanilla_control_summary = _load_and_verify_vanilla_control(
            vanilla_control_run, manifest, errors
        )

    mod_jars = _collect_loaded_mod_jars(run_dir, manifest)
    vanilla_sounds, _ = _load_verified_vanilla_sounds(manifest, mod_jars)
    shader_evidence, _ = _load_verified_vanilla_emissive_shader(manifest, mod_jars)
    offline_ok = _server_properties_is_offline(run_dir, fallback_dir=common_dir)
    used_attr_lines: list[tuple[str, int]] = []

    log_hashes: dict[str, str | None] = {}
    log_lines_map: dict[str, list[str] | None] = {}
    for lane, c_key, c_sha_key, g_key, g_sha_key in LOG_SPECS:
        _, c_lines = _verify_log_file(manifest, c_key, c_sha_key, f"{c_key}", errors)
        _, g_lines = _verify_log_file(manifest, g_key, g_sha_key, f"{g_key}", errors)
        log_lines_map[c_key] = c_lines
        log_lines_map[g_key] = g_lines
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
                upstream_attr_lines=attr_lines,
                used_attr_lines=used_attr_lines,
                findings=findings,
                allowed=allowed,
                preexisting_vanilla=preexisting_vanilla,
                preexisting_upstream=preexisting_upstream,
                errors=errors,
            )

    _verify_raw_log_lifecycle(PINNED_MC_VERSION, manifest, log_lines_map, "", errors)

    # Optional GameTest logs when applicable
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
                upstream_attr_lines=attr_lines,
                used_attr_lines=used_attr_lines,
                findings=findings,
                allowed=allowed,
                preexisting_vanilla=preexisting_vanilla,
                preexisting_upstream=preexisting_upstream,
                errors=errors,
            )

    if attr_lines:
        unused = sorted(set(attr_lines.keys()) - set(used_attr_lines))
        if unused:
            errors.append(f"Unused upstream baseline attribution entries: {unused}")

    attributed_blocking = [f for f in findings if "upstreamAttribution" in f or "vanillaAttribution" in f]
    unverified_blocking = [f for f in findings if "upstreamAttribution" not in f and "vanillaAttribution" not in f]
    audit = {
        "schema": "modporter.forge1192-world-audit.v4",
        "runtimeWarningPolicy": RUNTIME_WARNING_POLICY,
        "manifestRuntimeWarningPolicy": manifest_policy,
        "runDir": str(run_dir),
        "targetJarSha256": manifest.get("targetJarSha256"),
        "targetJarRuntimePayloadSha256": manifest.get("targetJarRuntimePayloadSha256"),
        "targetUserdevJarSha256": verified_userdev_sha,
        "targetUserdevJarRuntimePayloadSha256": verified_userdev_rps,
        "runtimeKey": manifest.get("runtimeKey"),
        "modporterJarSha256": manifest.get("modporterJarSha256"),
        "targetModIds": target_namespaces,
        "logSha256": log_hashes,
        "vanillaControlEvidence": vanilla_control_summary,
        "upstreamBaselineEvidence": evidence_summary,
        "acceptanceContractEvidence": contract_summary,
        "environmentNotices": allowed,
        "allowedConditions": allowed,
        "preexistingVanillaConditions": preexisting_vanilla,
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
    upstream_baseline_evidence: Path | None = None,
    vanilla_control_run: Path | None = None,
    acceptance_contract: Path | None = None,
    expected_production_jar: Path | None = None,
    expected_target_userdev_jar: Path | None = None,
    expected_target_mod_ids: list[str] | None = None,
) -> tuple[bool, list[str]]:
    ok, errors, _ = verify_run_detailed(
        run_dir,
        repo_root,
        expected_modporter_jar,
        upstream_dir,
        converted_dir,
        upstream_baseline_evidence,
        vanilla_control_run,
        acceptance_contract=acceptance_contract,
        expected_production_jar=expected_production_jar,
        expected_target_userdev_jar=expected_target_userdev_jar,
        expected_target_mod_ids=expected_target_mod_ids,
    )
    return ok, errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-dir", type=Path, required=True)
    parser.add_argument("--repo", type=Path, default=None)
    parser.add_argument("--modporter-jar", type=Path, default=None)
    parser.add_argument("--upstream", type=Path, default=None)
    parser.add_argument("--converted", type=Path, default=None)
    parser.add_argument("--upstream-baseline-evidence", type=Path, default=None)
    parser.add_argument("--vanilla-control-run", type=Path, default=None)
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
        args.repo,
        args.modporter_jar,
        args.upstream,
        args.converted,
        args.upstream_baseline_evidence,
        args.vanilla_control_run,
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
    print(f"Forge 1.19.2 paired strict verification passed: {args.run_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
