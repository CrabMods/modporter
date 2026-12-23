"""Fail-closed diagnostic auditor for Forge 1.19.2 paired Strict world runs.

Implements `verified-upstream-and-vanilla.v2` across ALL 6 raw logs
(plus any applicable GameTest logs):
- server-initial.log (console)
- server-initial-latest.log (game; archived single non-debug runtime/server/logs/*.log.gz on preserved runs)
- server-reopen.log (console)
- server-reopen-latest.log (game; runtime/server/logs/latest.log on preserved runs)
- client.log (console)
- client-latest.log (game; cross-checked against runtime/client/logs/latest.log when present)
- any applicable gametest*.log / runGameTestServer*.log

POLICY (`verified-upstream-and-vanilla.v2`):
- New, aggravated, unknown, ERROR, FATAL, SEVERE, non-standard, game-log-only, count-increased,
  source-mismatched, or insufficiently evidenced diagnostics ALWAYS block Strict acceptance.
- Pre-existing WARN diagnostics proven to originate from pinned vanilla MC 1.19.2 assets/shaders
  (and optional clean `vanillaControl`), pinned unchanged upstream 1.18.2 sources/resources, or an
  exact same-condition isolated dependency control with matching console+game counts are recorded
  separately in `verifiedPreExistingDiagnostics` and do not block acceptance.
- `allowedEnvironmentNotices` contains strictly verified non-functional environment notices only
  (exact role, exact format, exact thread, exact level WARN, exact raw logger, exact full text).
- Server overload (`Can't keep up!`) is restricted strictly to server logs, `Server thread`,
  `WARN`, vanilla `MinecraftServer` logger for that log format, and the exact full sentence.
"""

from __future__ import annotations

from collections import Counter
import gzip
import hashlib
import json
from pathlib import Path
import re
import subprocess
from zipfile import BadZipFile, ZipFile

POLICY = "verified-upstream-and-vanilla.v2"

# Pinned Minecraft 1.19.2 asset & shader metadata (from ForgeGradle 6 / MC 1.19.2).
PINNED_ASSET_INDEX_ID = "1.19"
PINNED_ASSET_INDEX_SHA256 = "ec688c7666eaa7d42090c91969ce99b83d5dc3bea3c88c51294e110a2ce92b41"
PINNED_SOUNDS_OBJECT = "a1daff5daa55f870c29becece97fc88e3da0b18e"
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

LOG_ROLES = (
    ("serverInitialLog", "server-initial.log"),
    ("serverInitialGameLog", "server-initial-latest.log"),
    ("serverReopenLog", "server-reopen.log"),
    ("serverReopenGameLog", "server-reopen-latest.log"),
    ("clientLog", "client.log"),
    ("clientLatestLog", "client-latest.log"),
)

_CONSOLE_ROLES = frozenset({"serverInitialLog", "serverReopenLog", "clientLog", "gameTestLog"})
_GAME_ROLES = frozenset({"serverInitialGameLog", "serverReopenGameLog", "clientLatestLog", "gameTestLatestLog"})
_SERVER_ROLES = frozenset({"serverInitialLog", "serverInitialGameLog", "serverReopenLog", "serverReopenGameLog"})
_CLIENT_ROLES = frozenset({"clientLog", "clientLatestLog"})
_FIRST_BOOT_ROLES = frozenset({"serverInitialLog", "serverInitialGameLog", "clientLog", "clientLatestLog"})

# Canonical Forge/Log4j console & debug game-log formats.
_FORGE_CONSOLE_LINE_RE = re.compile(
    r"^\[(?P<ts>\d{2}:\d{2}:\d{2})\]\s+"
    r"\[(?P<thread>[^\]]+)/(?P<level>FATAL|ERROR|WARN|SEVERE|INFO|DEBUG|TRACE)\]\s+"
    r"\[(?P<logger>[^\r\n]+?)\]:\s*(?P<message>.*)$"
)
_FORGE_GAME_LINE_RE = re.compile(
    r"^\[(?P<ts>\d{1,2}(?:[^\d\s\-/:T\[\]]+|\d{1,2}[^\d\s\-/:T\[\]]+)\d{4}\s+\d{2}:\d{2}:\d{2}\.\d{3})\]\s+"
    r"\[(?P<thread>[^\]]+)/(?P<level>FATAL|ERROR|WARN|SEVERE|INFO|DEBUG|TRACE)\]\s+"
    r"\[(?P<logger>[^\r\n]+?)\]:\s*(?P<message>.*)$"
)
_LOG4J_STATUS_LINE_RE = re.compile(
    r"^(?P<ts>\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2},\d{3})\s+"
    r"(?P<thread>\S+)\s+"
    r"(?P<level>FATAL|ERROR|WARN|SEVERE|INFO|DEBUG|TRACE)\s+"
    r"(?P<message>.*)$"
)

# Independent fallback severity matchers for non-standard, missing-thread, or missing-logger lines.
_NONSTD_BRACKET_THREAD_LEVEL_RE = re.compile(
    r"\[(?P<thread>[^\]]+)/(?P<level>FATAL|ERROR|WARN|SEVERE)\]"
    r"(?:\s+\[(?P<logger>[^\r\n]+?)\]:\s*|\s*:?\s*)(?P<message>.*)$",
    re.IGNORECASE,
)
_NONSTD_BRACKET_LEVEL_ONLY_RE = re.compile(
    r"\[\s*(?P<level>FATAL|ERROR|WARN|SEVERE)\s*\]"
    r"(?:\s+\[(?P<logger>[^\r\n]+?)\]:\s*|\s*:?\s*)(?P<message>.*)$",
    re.IGNORECASE,
)
_NONSTD_TS_PREFIX_LEVEL_RE = re.compile(
    r"^(?:(?:\[[^\]]+\]|\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2}(?:[.,]\d{1,9})?(?:Z|[+-]\d{2}:?\d{2})?|"
    r"\d{2}:\d{2}:\d{2}(?:[.,]\d{3})?)\s+)"
    r"(?:(?P<thread>[^\s\[\]]+)\s+)?"
    r"(?P<level>FATAL|ERROR|WARN|SEVERE)(?::|\s+|$)(?P<message>.*)$"
)
_NONSTD_LEADING_LEVEL_COLON_RE = re.compile(
    r"^\s*(?P<level>FATAL|ERROR|WARN|WARNING|SEVERE):\s*(?P<message>.*)$",
    re.IGNORECASE,
)
_NONSTD_LEADING_LEVEL_SPACE_RE = re.compile(
    r"^\s*(?P<level>FATAL|ERROR|WARN|SEVERE)\s+(?P<message>.*)$"
)
_NONSTD_PREFIXED_LEVEL_RE = re.compile(
    r"^(?P<prefix>[^\r\n]{1,120}?)(?:[/|:\s])(?P<level>FATAL|ERROR|WARN|SEVERE)(?::|\s+\||/\s*|\s+|$)(?P<message>.*)$"
)

_LOG4J_NO_TERMINAL_MSG = "Advanced terminal features are not available in this environment"

# Map shortened console logger names to canonical FQCN-style logger identifiers.
_LOGGER_ALIASES = {
    "ne.mi.fm.lo.mo.ModFileParser/LOADING": "net.minecraftforge.fml.loading.moddiscovery.ModFileParser/LOADING",
    "ne.mi.fm.lo.RuntimeDistCleaner/DISTXFORM": "net.minecraftforge.fml.loading.RuntimeDistCleaner/DISTXFORM",
    "ne.mi.co.ForgeConfigSpec/CORE": "net.minecraftforge.common.ForgeConfigSpec/CORE",
    "minecraft/VanillaPackResources": "net.minecraft.server.packs.VanillaPackResources/",
    "minecraft/DedicatedServer": "net.minecraft.server.dedicated.DedicatedServer/",
    "minecraft/MinecraftServer": "net.minecraft.server.MinecraftServer/",
    "minecraft/SoundEngine": "net.minecraft.client.sounds.SoundEngine/",
    "minecraft/ShaderInstance": "net.minecraft.client.renderer.ShaderInstance/",
    "minecraft/ServerGamePacketListenerImpl": "net.minecraft.server.network.ServerGamePacketListenerImpl/",
    "minecraft/ModelBakery": "net.minecraft.client.resources.model.ModelBakery/",
    "minecraft/ClientRecipeBook": "net.minecraft.client.ClientRecipeBook/",
    "ap.cl.gu.Guide/": "appeng.client.guidebook.Guide/",
    "ap.cl.gu.in.ItemIndex/": "appeng.client.guidebook.indices.ItemIndex/",
    "ap.cl.gu.in.UniqueIndex/": "appeng.client.guidebook.indices.UniqueIndex/",
    "me.je.li.pl.va.in.ItemStackListFactory/": "mezz.jei.library.plugins.vanilla.ingredients.ItemStackListFactory/",
}

# Unconditional fatal / crash / migration-failure signatures (always blocking).
ALWAYS_FATAL_PATTERNS = (
    re.compile(r"\[minecraft/ArgumentTypes\]: Could not (?:serialize|deserialize)\b"),
    re.compile(r"\bjava\.util\.ConcurrentModificationException\b"),
    re.compile(r"\bMixin apply failed\b"),
    re.compile(r'\bdoes not specify "minVersion" property\b'),
    re.compile(r"\bFatal error occurred launching Minecraft\b"),
    re.compile(r"\bModLoadingException\b"),
    re.compile(r"\bFailed to create mod instance\b"),
    re.compile(r"\bErrors occurred during loading\b"),
    re.compile(r"\bjava\.lang\.NoSuchMethodError\b"),
    re.compile(r"\bjava\.lang\.NoSuchFieldError\b"),
    re.compile(r"\bjava\.lang\.NoClassDefFoundError\b"),
    re.compile(r"\bjava\.lang\.ClassNotFoundException\b"),
    re.compile(r"Exception caught during firing event"),
    re.compile(r"\bUnsafe Referent usage found\b"),
    re.compile(r"\bException in thread\b"),
    re.compile(r"^\s*Caused by:"),
)

DIST_VIOLATION_PATTERN = re.compile(r"\bAttempted to load class .* for invalid dist\b")
UNCAUGHT_DIST_OR_LOAD_ERROR = re.compile(
    r"(?:java\.lang\.RuntimeException:\s*Attempted to load class|BootstrapMethodError|Caused by:.*invalid dist|"
    r"\bModLoadingException\b|\bFailed to create mod instance\b|\bErrors occurred during loading\b|"
    r"\bFatal error occurred launching Minecraft\b|Exception caught during firing event|\bUnsafe Referent usage found\b)"
)

# Strictly non-functional environment notice matchers (exact role/thread/level/rawLogger/full-sentence).
_FORGE_LANG_MODFILE_JARS = frozenset({
    "javafmllanguage-1.19.2-43.5.0.jar",
    "lowcodelanguage-1.19.2-43.5.0.jar",
    "mclanguage-1.19.2-43.5.0.jar",
    "fmlcore-1.19.2-43.5.0.jar",
})
_FORGE_LANG_MODFILE_RE = re.compile(
    r"^Mod file .+[\\/]+(javafmllanguage|lowcodelanguage|mclanguage|fmlcore)[\\/]+1\.19\.2-43\.5\.0[\\/]+"
    r"[^\\/]+[\\/]+((?:javafmllanguage|lowcodelanguage|mclanguage|fmlcore)-1\.19\.2-43\.5\.0\.jar) "
    r"is missing mods\.toml file$"
)
_VANILLA_ASSETS_URL_RE = re.compile(
    r"^Assets URL 'union:/.*(?:1\.19\.2-43\.5\.0_mapped_official_1\.19\.2|runtime-extras)/"
    r"forge-1\.19\.2-43\.5\.0_mapped_official_1\.19\.2\.jar%23\d+!/(?:assets|data)/\.mcassetsroot' "
    r"uses unexpected schema$"
)
_FORGE_CONFIG_FILE_RE = re.compile(
    r"^Configuration file (?P<path>.+) is not correct\. Correcting$"
)
_FORGE_CONFIG_KEY_NULL_RE = re.compile(
    r"^Incorrect key .+ was corrected from null to its default, .+$"
)
_FORGE_CONFIG_KEY_ANY_RE = re.compile(
    r"^Incorrect key .+ was corrected from .+ to its default, .+$"
)
_OFFLINE_SERVER_LINES = frozenset({
    "**** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!",
    "The server will make no attempt to authenticate usernames. Beware.",
    "While this makes the game possible to play without internet access, it also opens up the ability for hackers to connect with any username they choose.",
    'To change this, set "online-mode" to "true" in the server.properties file.',
})
_SERVER_OVERLOAD_RE = re.compile(
    r"^Can't keep up! Is the server overloaded\? Running \d+ms or \d+ ticks behind$"
)
_MODLOADING_WORKER_RE = re.compile(r"^modloading-worker-\d+$")
_WORKER_MAIN_RE = re.compile(r"^Worker-Main-\d+$")
_PHASE_PAIRS = (
    ("serverInitial", "serverInitialLog", "serverInitialGameLog"),
    ("serverReopen", "serverReopenLog", "serverReopenGameLog"),
    ("client", "clientLog", "clientLatestLog"),
)
_ROLE_TO_PHASE = {
    "serverInitialLog": ("serverInitial", "console"),
    "serverInitialGameLog": ("serverInitial", "game"),
    "serverReopenLog": ("serverReopen", "console"),
    "serverReopenGameLog": ("serverReopen", "game"),
    "clientLog": ("client", "console"),
    "clientLatestLog": ("client", "game"),
}
_MOD_ID_TOML_RE = re.compile(r'''modId\s*=\s*["']([a-z0-9_.-]+)["']''')
_HEX40_RE = re.compile(r"^[a-f0-9]{40}$")
_HEX64_RE = re.compile(r"^[a-f0-9]{64}$")

# Vanilla functional warning matchers (attribution ONLY — ALWAYS blocking!).
_VANILLA_MISSING_SOUND_EVENTS = frozenset({
    "minecraft:item.goat_horn.play",
    "minecraft:entity.goat.screaming.horn_break",
})
_MISSING_SOUND_RE = re.compile(r"^Missing sound for event: (minecraft:[a-z0-9_./-]+)$")
_EMPTY_SOUND_RE = re.compile(r"^Unable to play empty soundEvent: (minecraft:[a-z0-9_./-]+)$")
_VANILLA_EMISSIVE_SHADER_MSG = (
    "Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program."
)

# Upstream resource diagnostic patterns (attribution ONLY — ALWAYS blocking!).
_MISSING_ITEM_MODEL_RE = re.compile(
    r"^Unable to load model: '([a-z0-9_.-]+):([a-z0-9_./-]+)#inventory' referenced from: "
    r"\1:\2#inventory: java\.io\.FileNotFoundException: \1:models/item/\2\.json$"
)
_MISSING_BLOCKSTATE_RE = re.compile(
    r"^Exception loading blockstate definition: '([a-z0-9_.-]+):blockstates/([a-z0-9_./-]+)\.json' "
    r"missing model for variant: '\1:\2#.*'$"
)
_PATCHOULI_UNKNOWN_FLAG_RE = re.compile(
    r"^Queried for unknown config flag: ([a-z0-9_.-]+:[a-z0-9_./-]+)$"
)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _read_log_text(path: Path) -> str:
    if path.suffix.lower() == ".gz":
        with gzip.open(path, "rt", encoding="utf-8", errors="replace") as fh:
            return fh.read()
    return path.read_text(encoding="utf-8", errors="replace")


def canonical_logger(logger: str) -> str:
    if logger in _LOGGER_ALIASES:
        return _LOGGER_ALIASES[logger]
    if logger.endswith("/SOUNDS") and "SoundEngine" in logger:
        return "net.minecraft.client.sounds.SoundEngine/"
    return logger


def parse_diagnostic_line(line: str) -> dict | None:
    raw = line.rstrip("\r\n")
    # Stage A: canonical structured Forge/Log4j lines.
    for fmt, regex in (
        ("forge-console", _FORGE_CONSOLE_LINE_RE),
        ("forge-game", _FORGE_GAME_LINE_RE),
    ):
        m = regex.match(raw)
        if m:
            level = m.group("level")
            if level in ("INFO", "DEBUG", "TRACE"):
                return None
            raw_logger = m.group("logger")
            return {
                "thread": m.group("thread"),
                "level": level,
                "logger": canonical_logger(raw_logger),
                "rawLogger": raw_logger,
                "message": m.group("message").strip(),
                "raw": raw,
                "format": fmt,
            }

    m = _LOG4J_STATUS_LINE_RE.match(raw)
    if m:
        level = m.group("level")
        if level in ("INFO", "DEBUG", "TRACE"):
            return None
        return {
            "thread": m.group("thread"),
            "level": level,
            "logger": "<status-logger>",
            "rawLogger": "",
            "message": m.group("message").strip(),
            "raw": raw,
            "format": "log4j-status",
        }

    # Stage B: independent fallback severity detection (never silently ignore).
    m = _NONSTD_BRACKET_THREAD_LEVEL_RE.search(raw)
    if m:
        raw_logger = m.group("logger") or ""
        return {
            "thread": m.group("thread"),
            "level": m.group("level").upper(),
            "logger": canonical_logger(raw_logger) if raw_logger else "<missing-logger>",
            "rawLogger": raw_logger,
            "message": m.group("message").strip(),
            "raw": raw,
            "format": "nonstandard",
        }

    m = _NONSTD_BRACKET_LEVEL_ONLY_RE.search(raw)
    if m:
        raw_logger = m.group("logger") or ""
        return {
            "thread": "<missing-thread>",
            "level": m.group("level").upper(),
            "logger": canonical_logger(raw_logger) if raw_logger else "<missing-logger>",
            "rawLogger": raw_logger,
            "message": m.group("message").strip(),
            "raw": raw,
            "format": "nonstandard",
        }

    m = _NONSTD_TS_PREFIX_LEVEL_RE.match(raw)
    if m:
        return {
            "thread": m.group("thread") or "<missing-thread>",
            "level": m.group("level").upper(),
            "logger": "<missing-logger>",
            "rawLogger": "",
            "message": m.group("message").strip(),
            "raw": raw,
            "format": "nonstandard",
        }

    for regex in (_NONSTD_LEADING_LEVEL_COLON_RE, _NONSTD_LEADING_LEVEL_SPACE_RE):
        m = regex.match(raw)
        if m:
            lvl = m.group("level").upper()
            if lvl == "WARNING":
                lvl = "WARN"
            return {
                "thread": "<missing-thread>",
                "level": lvl,
                "logger": "<missing-logger>",
                "rawLogger": "",
                "message": m.group("message").strip(),
                "raw": raw,
                "format": "nonstandard",
            }

    m = _NONSTD_PREFIXED_LEVEL_RE.match(raw)
    if m:
        return {
            "thread": "<missing-thread>",
            "level": m.group("level").upper(),
            "logger": "<missing-logger>",
            "rawLogger": "",
            "message": m.group("message").strip(),
            "raw": raw,
            "format": "nonstandard",
        }

    return None


def _normalize_control_key(role: str, diag: dict) -> tuple[str, str, str, str, str]:
    thread = re.sub(r"^Worker-Main-\d+$", "Worker-Main-*", diag["thread"])
    thread = re.sub(r"^modloading-worker-\d+$", "modloading-worker-*", thread)
    msg = re.sub(r"union:/[^\s']+/", "union:/<ROOT>/", diag["message"])
    # Normalize per-run config directory path so control-run ForgeConfigSpec matches target runs.
    msg = re.sub(
        r"^Configuration file .+[\\/]runtime[\\/](server|client)[\\/]config[\\/]([^\\/]+) is not correct\. Correcting$",
        r"Configuration file <RUNTIME>/\1/config/\2 is not correct. Correcting",
        msg,
    )
    return (role, thread, diag["level"], diag["logger"], msg)


def _control_role_key(role: str, diag: dict) -> tuple[str, str, str, str, str, str]:
    r, thread, level, logger, msg = _normalize_control_key(role, diag)
    return (r, thread, level, diag["rawLogger"], logger, msg)


def _control_pair_key(phase: str, diag: dict) -> tuple[str, str, str, str, str]:
    _r, thread, level, logger, msg = _normalize_control_key("", diag)
    return (phase, thread, level, logger, msg)


def _declared_mod_ids(jar_path: Path) -> set[str]:
    if not jar_path.is_file():
        return set()
    try:
        with ZipFile(jar_path) as zf:
            if "META-INF/mods.toml" not in zf.namelist():
                return set()
            text = zf.read("META-INF/mods.toml").decode("utf-8", errors="replace")
            return set(_MOD_ID_TOML_RE.findall(text))
    except BadZipFile:
        return set()


def _find_gradle_home_from_logs(log_texts: list[str]) -> Path | None:
    for text in log_texts:
        for m in re.finditer(r"([A-Za-z]:[\\/][^\s']+?gradle-home-1192)[\\/]", text):
            cand = Path(m.group(1))
            if cand.is_dir():
                return cand
    return None


def _load_pinned_vanilla_sound_state(
    assets_root: Path | None,
    loaded_jars: list[Path],
) -> tuple[set[str], set[str], str | None]:
    """Return (empty_events, absent_events, error). Verifies MC 1.19.2 index & sounds.json hashes."""
    if assets_root is None:
        return set(), set(), "Missing MC 1.19.2 assets root for vanilla sound evidence"
    idx_path = assets_root / "indexes" / f"{PINNED_ASSET_INDEX_ID}.json"
    if not idx_path.is_file():
        return set(), set(), f"Missing pinned asset index: {idx_path}"
    idx_bytes = idx_path.read_bytes()
    if hashlib.sha256(idx_bytes).hexdigest() != PINNED_ASSET_INDEX_SHA256:
        return set(), set(), "Pinned MC 1.19.2 asset index SHA-256 mismatch"
    idx = json.loads(idx_bytes.decode("utf-8"))
    obj_entry = (idx.get("objects") or {}).get("minecraft/sounds.json") or {}
    obj_hash = obj_entry.get("hash")
    if obj_hash != PINNED_SOUNDS_OBJECT:
        return set(), set(), f"Pinned minecraft/sounds.json object mismatch: {obj_hash}"
    sounds_path = assets_root / "objects" / obj_hash[:2] / obj_hash
    if not sounds_path.is_file():
        return set(), set(), f"Missing sounds.json object: {sounds_path}"
    sounds_bytes = sounds_path.read_bytes()
    if hashlib.sha256(sounds_bytes).hexdigest() != PINNED_SOUNDS_SHA256:
        return set(), set(), "Pinned minecraft/sounds.json SHA-256 mismatch"
    sounds_doc = json.loads(sounds_bytes.decode("utf-8"))
    empty_events = {k for k, v in sounds_doc.items() if isinstance(v, dict) and v.get("sounds") == []}
    absent_events = {
        ev.removeprefix("minecraft:")
        for ev in _VANILLA_MISSING_SOUND_EVENTS
        if ev.removeprefix("minecraft:") not in sounds_doc
    }
    for jar in loaded_jars:
        if not jar.is_file():
            continue
        try:
            with ZipFile(jar) as zf:
                if "assets/minecraft/sounds.json" in zf.namelist():
                    override_doc = json.loads(zf.read("assets/minecraft/sounds.json").decode("utf-8"))
                    empty_events.difference_update(override_doc.keys())
                    absent_events.difference_update(override_doc.keys())
        except BadZipFile:
            return set(), set(), f"Invalid JAR archive while checking sound overrides: {jar.name}"
    return empty_events, absent_events, None


def _verify_vanilla_emissive_shader_evidence(
    gradle_home: Path | None,
    loaded_jars: list[Path],
) -> tuple[bool, str]:
    """Verify MC 1.19.2 rendertype_entity_translucent_emissive shader files match pinned hashes."""
    # Any loaded mod overriding any of the 3 shader files invalidates vanilla attribution.
    for jar in loaded_jars:
        if not jar.is_file():
            continue
        try:
            with ZipFile(jar) as zf:
                names = set(zf.namelist())
                for entry in PINNED_EMISSIVE_SHADER_FILES:
                    if entry in names:
                        return False, f"Loaded JAR {jar.name} overrides {entry}"
        except BadZipFile:
            return False, f"Invalid JAR archive while checking shader overrides: {jar.name}"
    if gradle_home is None:
        return False, "Missing MC 1.19.2 gradle home for emissive shader evidence"
    fg_root = gradle_home / "caches" / "forge_gradle"
    candidate_jars = [
        fg_root / "minecraft_repo" / "versions" / "1.19.2" / "client.jar",
        fg_root / "minecraft_user_repo" / "net" / "minecraftforge" / "forge" / "1.19.2-43.5.0_mapped_official_1.19.2" / "client-extra.jar",
    ]
    for cj in candidate_jars:
        if not cj.is_file():
            continue
        expected_jar_sha = PINNED_EMISSIVE_SHADER_JARS[cj.name]
        if sha256_file(cj) != expected_jar_sha:
            return False, f"Pinned MC 1.19.2 {cj.name} SHA-256 mismatch"
        with ZipFile(cj) as zf:
            for entry, exp_sha in PINNED_EMISSIVE_SHADER_FILES.items():
                if entry not in zf.namelist():
                    return False, f"Missing {entry} in {cj.name}"
                actual = hashlib.sha256(zf.read(entry)).hexdigest()
                if actual != exp_sha:
                    return False, f"Shader entry SHA-256 mismatch for {entry} in {cj.name}"
        return True, f"Verified MC 1.19.2 emissive shader in {cj.name}"
    return False, "Pinned MC 1.19.2 client.jar/client-extra.jar not found for emissive shader evidence"


def _expected_raw_logger(role: str, console_logger: str, game_logger: str) -> str:
    if role in _CONSOLE_ROLES:
        return console_logger
    return game_logger


def _is_non_functional_env_notice(
    role: str,
    diag_idx: int,
    role_diags: list[tuple[int, dict]],
) -> tuple[str | None, str | None]:
    """Return (condition_id, rule_name) ONLY for strictly verified non-functional environment notices."""
    _line_no, diag = role_diags[diag_idx]
    if diag["level"] != "WARN":
        return None, None
    thread = diag["thread"]
    raw_logger = diag["rawLogger"]
    msg = diag["message"]
    fmt = diag.get("format")

    # 0. Log4j2 StatusLogger headless pipe notice (console logs only, main thread, WARN, exact sentence).
    if fmt == "log4j-status":
        if (
            role in _CONSOLE_ROLES
            and thread == "main"
            and msg == _LOG4J_NO_TERMINAL_MSG
        ):
            return "log4j2-console:no-advanced-terminal", "modporter.headless-console-notice.v1"
        return None, None

    expected_fmt = "forge-console" if role in _CONSOLE_ROLES else "forge-game"
    if fmt != expected_fmt:
        return None, None

    # 1. Exact vanilla server overload host scheduling notice (server logs only, Server thread, WARN, exact logger & sentence).
    if (
        role in _SERVER_ROLES
        and thread == "Server thread"
        and raw_logger == _expected_raw_logger(role, "minecraft/MinecraftServer", "net.minecraft.server.MinecraftServer/")
        and _SERVER_OVERLOAD_RE.fullmatch(msg)
    ):
        return "vanilla-host:server-overload-notice", "modporter.host-scheduling-notice.v1"

    # 2. DedicatedServer offline-mode banner (server logs only, Server thread, WARN, exact logger & 4 lines).
    if (
        role in _SERVER_ROLES
        and thread == "Server thread"
        and raw_logger == _expected_raw_logger(role, "minecraft/DedicatedServer", "net.minecraft.server.dedicated.DedicatedServer/")
        and msg in _OFFLINE_SERVER_LINES
    ):
        return "vanilla-dev:offline-mode", "modporter.vanilla-dev-boilerplate.v1"

    # 3. Forge 1.19.2-43.5.0 core/language provider JARs lacking mods.toml (main thread, WARN, exact logger & 4 JARs).
    if (
        thread == "main"
        and raw_logger == _expected_raw_logger(
            role,
            "ne.mi.fm.lo.mo.ModFileParser/LOADING",
            "net.minecraftforge.fml.loading.moddiscovery.ModFileParser/LOADING",
        )
    ):
        m_lang = _FORGE_LANG_MODFILE_RE.fullmatch(msg)
        if m_lang and m_lang.group(2) in _FORGE_LANG_MODFILE_JARS:
            return "forge-1192-dev:lang-modfile-missing-mods-toml", "modporter.forge1192-dev-boilerplate.v1"

    # 4. ForgeGradle union URL schema notice for MC 1.19.2-43.5.0 jar.
    expected_vpr_thread = "main" if role in _SERVER_ROLES else ("Render thread" if role in _CLIENT_ROLES else None)
    if (
        expected_vpr_thread is not None
        and thread == expected_vpr_thread
        and raw_logger == _expected_raw_logger(
            role,
            "minecraft/VanillaPackResources",
            "net.minecraft.server.packs.VanillaPackResources/",
        )
        and _VANILLA_ASSETS_URL_RE.fullmatch(msg)
    ):
        return "forge-1192-dev:vanilla-assets-union-url", "modporter.forge1192-dev-boilerplate.v1"

    # 5. First-boot ForgeConfigSpec null->default creation ONLY (never reopen, never non-null corrections).
    if (
        role in _FIRST_BOOT_ROLES
        and (thread in ("main", "Server thread", "Render thread") or _MODLOADING_WORKER_RE.fullmatch(thread))
        and raw_logger == _expected_raw_logger(
            role,
            "ne.mi.co.ForgeConfigSpec/CORE",
            "net.minecraftforge.common.ForgeConfigSpec/CORE",
        )
    ):
        if _FORGE_CONFIG_KEY_NULL_RE.fullmatch(msg):
            return "forge-1192-dev:config-first-boot-default", "modporter.forge1192-dev-boilerplate.v1"
        if _FORGE_CONFIG_FILE_RE.fullmatch(msg):
            # Only treat header as non-functional if consecutive ForgeConfigSpec/CORE key lines
            # contain >=1 null->default line and ZERO non-null correction lines.
            null_count = 0
            non_null_found = False
            for _next_line_no, next_diag in role_diags[diag_idx + 1:]:
                if next_diag["logger"] != "net.minecraftforge.common.ForgeConfigSpec/CORE":
                    break
                nmsg = next_diag["message"]
                if _FORGE_CONFIG_FILE_RE.fullmatch(nmsg):
                    break
                if _FORGE_CONFIG_KEY_NULL_RE.fullmatch(nmsg):
                    null_count += 1
                else:
                    non_null_found = True
                    break
            if null_count >= 1 and not non_null_found:
                return "forge-1192-dev:config-first-boot-default", "modporter.forge1192-dev-boilerplate.v1"

    return None, None


def _check_vanilla_functional_attribution(
    role: str,
    diag: dict,
    empty_sound_events: set[str],
    absent_sound_events: set[str],
    sound_err: str | None,
    shader_ok: bool,
    shader_detail: str,
) -> tuple[str | None, str | None, str | None]:
    """Return (condition_id, rule_name, detail) for verified vanilla MC 1.19.2 WARNs."""
    expected_fmt = "forge-console" if role in _CONSOLE_ROLES else "forge-game"
    if (
        role not in _CLIENT_ROLES
        or diag["level"] != "WARN"
        or diag.get("format") != expected_fmt
        or diag["thread"] != "Render thread"
    ):
        return None, None, None
    raw_logger = diag["rawLogger"]
    msg = diag["message"]
    expected_shader_logger = (
        "minecraft/ShaderInstance" if role == "clientLog" else "net.minecraft.client.renderer.ShaderInstance/"
    )
    if raw_logger == expected_shader_logger and msg == _VANILLA_EMISSIVE_SHADER_MSG:
        if shader_ok:
            return "vanilla-1192:emissive-shader-sampler2", "modporter.vanilla-shader-evidence.v1", shader_detail
        return None, None, shader_detail
    allowed_sound_loggers = (
        ("minecraft/SoundEngine",)
        if role == "clientLog"
        else ("net.minecraft.client.sounds.SoundEngine/", "net.minecraft.client.sounds.SoundEngine/SOUNDS")
    )
    if raw_logger in allowed_sound_loggers:
        m_miss = _MISSING_SOUND_RE.fullmatch(msg)
        if m_miss:
            ev = m_miss.group(1)
            short = ev.removeprefix("minecraft:")
            if sound_err is None and short in absent_sound_events:
                return (
                    f"vanilla-1192-missing-sound:{ev}",
                    "modporter.vanilla-missing-sound.v1",
                    f"Pinned MC 1.19.2 sounds.json omits {ev} (no mod override)",
                )
        m_empty = _EMPTY_SOUND_RE.fullmatch(msg)
        if m_empty:
            ev = m_empty.group(1)
            short = ev.removeprefix("minecraft:")
            if sound_err is None and short in empty_sound_events:
                return (
                    f"vanilla-1192-empty-sound:{ev}",
                    "modporter.vanilla-empty-sound.v1",
                    f"Pinned MC 1.19.2 sounds.json defines empty sound list for {ev} (no mod override)",
                )
    return None, None, None


def _verify_upstream_entry(
    entry: dict,
    manifest: dict,
    target_namespaces: list[str],
    loaded_jars: list[Path],
) -> tuple[bool, str | dict]:
    kind = entry.get("kind")
    src_dir = Path(entry.get("upstreamSourceDir", ""))
    if not src_dir.is_dir():
        return False, f"Missing upstreamSourceDir: {src_dir}"

    evidence: dict = {"kind": kind}
    up_commit = entry.get("upstreamCommit")
    if up_commit is not None:
        if not isinstance(up_commit, str) or not _HEX40_RE.fullmatch(up_commit):
            return False, f"Invalid upstreamCommit: {up_commit!r}"
        proc = subprocess.run(
            ["git", "-C", str(src_dir), "rev-parse", "HEAD"],
            capture_output=True,
            text=True,
            check=False,
        )
        actual_commit = proc.stdout.strip()
        if proc.returncode != 0 or actual_commit != up_commit:
            return False, f"upstreamCommit mismatch: expected {up_commit}, got {actual_commit or proc.stderr.strip()}"
        evidence["upstreamCommit"] = up_commit

    reg_file = entry.get("registrationFile")
    if reg_file is not None:
        reg_path = src_dir / reg_file
        if not reg_path.is_file():
            return False, f"Missing registrationFile: {reg_file}"
        actual_reg_sha = sha256_file(reg_path)
        exp_reg_sha = entry.get("registrationFileSha256")
        if exp_reg_sha is not None and actual_reg_sha != exp_reg_sha:
            return False, f"registrationFileSha256 mismatch for {reg_file}"
        reg_token = entry.get("registrationToken")
        if reg_token is not None and reg_token not in reg_path.read_text(encoding="utf-8", errors="replace"):
            return False, f"registrationToken {reg_token!r} missing from {reg_file}"
        evidence["registrationFileSha256"] = actual_reg_sha

    cls_file = entry.get("blockClassFile")
    if cls_file is not None:
        cls_path = src_dir / cls_file
        if not cls_path.is_file():
            return False, f"Missing blockClassFile: {cls_file}"
        actual_cls_sha = sha256_file(cls_path)
        exp_cls_sha = entry.get("blockClassFileSha256")
        if exp_cls_sha is not None and actual_cls_sha != exp_cls_sha:
            return False, f"blockClassFileSha256 mismatch for {cls_file}"
        if "getRenderShape(" in cls_path.read_text(encoding="utf-8", errors="replace"):
            return False, f"blockClassFile {cls_file} overrides getRenderShape("
        evidence["blockClassFileSha256"] = actual_cls_sha

    # Bind declared loadedJarSha256 against manifest & actual disk JARs.
    loaded_jar_sha = entry.get("loadedJarSha256")
    loaded_jar_payload = entry.get("loadedJarPayloadSha256")
    bound_jar: Path | None = None
    if loaded_jar_sha is not None:
        if not isinstance(loaded_jar_sha, str) or not _HEX64_RE.fullmatch(loaded_jar_sha):
            return False, f"Invalid loadedJarSha256: {loaded_jar_sha!r}"
        manifest_shas = set()
        if isinstance(manifest.get("targetJarSha256"), str):
            manifest_shas.add(manifest["targetJarSha256"])
        for dep in manifest.get("extraModPayloads") or []:
            if isinstance(dep, dict) and isinstance(dep.get("sha256"), str):
                manifest_shas.add(dep["sha256"])
        if loaded_jar_sha not in manifest_shas:
            return False, f"loadedJarSha256 {loaded_jar_sha} not bound in run-manifest.json"
        for jar in loaded_jars:
            if jar.is_file() and sha256_file(jar) == loaded_jar_sha:
                bound_jar = jar
                break
        if bound_jar is None:
            return False, f"No loaded JAR matches loadedJarSha256={loaded_jar_sha}"
        evidence["loadedJarSha256"] = loaded_jar_sha
    elif isinstance(manifest.get("targetJarSha256"), str) and _HEX64_RE.fullmatch(manifest["targetJarSha256"]):
        evidence["loadedJarSha256"] = manifest["targetJarSha256"]

    if loaded_jar_payload is not None:
        if not isinstance(loaded_jar_payload, str) or not _HEX64_RE.fullmatch(loaded_jar_payload):
            return False, f"Invalid loadedJarPayloadSha256: {loaded_jar_payload!r}"
        allowed_payloads = {
            dep.get("runtimePayloadSha256")
            for dep in (manifest.get("extraModPayloads") or [])
            if isinstance(dep, dict)
        }
        if isinstance(manifest.get("targetJarRuntimePayloadSha256"), str):
            allowed_payloads.add(manifest["targetJarRuntimePayloadSha256"])
        if loaded_jar_payload not in allowed_payloads:
            return False, f"loadedJarPayloadSha256 {loaded_jar_payload} not bound in run-manifest.json"
        evidence["loadedJarPayloadSha256"] = loaded_jar_payload

    ns_set = set(target_namespaces)
    if kind in ("upstream-missing-item-model", "upstream-missing-blockstate"):
        ns = entry["namespace"]
        path_name = entry["path"]
        if ns not in ns_set:
            if bound_jar is None or ns not in _declared_mod_ids(bound_jar):
                return False, f"Upstream namespace {ns!r} is not a target mod and has no bound loaded dependency JAR"
        rel = (
            f"assets/{ns}/models/item/{path_name}.json"
            if kind == "upstream-missing-item-model"
            else f"assets/{ns}/blockstates/{path_name}.json"
        )
        if any(p.is_file() for p in src_dir.rglob(rel)):
            return False, f"Upstream actually HAS {rel}"
        for jar in loaded_jars:
            if jar.is_file():
                try:
                    with ZipFile(jar) as zf:
                        if rel in zf.namelist():
                            return False, f"Loaded JAR {jar.name} actually HAS {rel}"
                except BadZipFile:
                    return False, f"Invalid JAR archive while checking {rel}: {jar.name}"
        evidence.update({"namespace": ns, "path": path_name, "absentEntry": rel})
        return True, evidence

    if kind == "upstream-patchouli-flag":
        rel = entry["file"]
        expected_sha = entry["fileSha256"]
        flag = entry["flag"]
        target = src_dir / rel
        if not target.is_file():
            return False, f"Missing upstream Patchouli file: {target}"
        actual_sha = sha256_file(target)
        if actual_sha != expected_sha:
            return False, f"Upstream Patchouli file SHA-256 mismatch: {target}"
        upstream_doc = json.loads(target.read_text(encoding="utf-8"))
        if upstream_doc.get("flag") != flag:
            return False, f"Upstream Patchouli file flag mismatch: {upstream_doc.get('flag')} != {flag}"
        # Verify the migrated loaded JAR preserves the exact Patchouli JSON content.
        jar_entry = entry.get("jarEntry") or rel.removeprefix("src/main/resources/")
        owner_jar = bound_jar
        if owner_jar is None:
            prod_raw = manifest.get("productionJar")
            if prod_raw and Path(prod_raw).is_file():
                owner_jar = Path(prod_raw)
        if owner_jar is None:
            return False, f"Missing loaded JAR to verify Patchouli entry {jar_entry}"
        try:
            with ZipFile(owner_jar) as zf:
                if jar_entry not in zf.namelist():
                    return False, f"Loaded JAR {owner_jar.name} missing Patchouli entry {jar_entry}"
                jar_doc = json.loads(zf.read(jar_entry).decode("utf-8"))
        except BadZipFile:
            return False, f"Invalid JAR archive while checking Patchouli entry: {owner_jar.name}"
        if jar_doc != upstream_doc:
            return False, f"Loaded JAR Patchouli JSON {jar_entry} differs from upstream {rel}"
        flag_mod = flag.split(":", 1)[0]
        for jar in loaded_jars:
            if flag_mod in _declared_mod_ids(jar):
                return False, f"Loaded JAR {jar.name} actually declares modId {flag_mod!r} for Patchouli flag {flag}"
        evidence.update({"fileSha256": actual_sha, "jarEntry": jar_entry, "flag": flag})
        return True, evidence

    return False, f"Unknown upstream evidence kind: {kind}"


def _check_upstream_candidate(
    role: str,
    diag: dict,
    upstream_checks: list[dict],
) -> tuple[str | None, dict | None]:
    expected_fmt = "forge-console" if role in _CONSOLE_ROLES else "forge-game"
    if role not in _CLIENT_ROLES or diag["level"] != "WARN" or diag.get("format") != expected_fmt:
        return None, None
    msg = diag["message"]
    raw_logger = diag["rawLogger"]
    expected_mb = (
        "minecraft/ModelBakery" if role == "clientLog" else "net.minecraft.client.resources.model.ModelBakery/"
    )
    if _WORKER_MAIN_RE.fullmatch(diag["thread"]) and raw_logger == expected_mb:
        m_item = _MISSING_ITEM_MODEL_RE.fullmatch(msg)
        if m_item:
            ns, item = m_item.group(1), m_item.group(2)
            matched = next(
                (u for u in upstream_checks if u["kind"] == "upstream-missing-item-model" and u["namespace"] == ns and u["path"] == item),
                None,
            )
            if matched is not None:
                return f"upstream-missing-item-model:{ns}:{item}", matched
        m_bs = _MISSING_BLOCKSTATE_RE.fullmatch(msg)
        if m_bs:
            ns, block = m_bs.group(1), m_bs.group(2)
            matched = next(
                (u for u in upstream_checks if u["kind"] == "upstream-missing-blockstate" and u["namespace"] == ns and u["path"] == block),
                None,
            )
            if matched is not None:
                return f"upstream-missing-blockstate:{ns}:{block}", matched
    if diag["thread"] == "Render thread" and raw_logger == "patchouli/":
        m_flag = _PATCHOULI_UNKNOWN_FLAG_RE.fullmatch(msg)
        if m_flag:
            flag = m_flag.group(1)
            matched = next(
                (u for u in upstream_checks if u["kind"] == "upstream-patchouli-flag" and u["flag"] == flag),
                None,
            )
            if matched is not None:
                return f"upstream-patchouli-flag::{flag}", matched
    return None, None


def _verify_bytecode_proof(proof: dict, dep_jars: list[Path]) -> tuple[bool, str]:
    want_jar_sha = proof.get("jarSha256")
    class_entry = proof.get("classEntry")
    required_strings = proof.get("requiredStrings") or []
    if not (want_jar_sha and class_entry and required_strings):
        return False, "Incomplete bytecodeProof"
    matched_jar = None
    for jar in dep_jars:
        if jar.is_file() and sha256_file(jar) == want_jar_sha:
            matched_jar = jar
            break
    if matched_jar is None:
        return False, f"No loaded dependency JAR matches bytecodeProof.jarSha256={want_jar_sha}"
    with ZipFile(matched_jar) as zf:
        if class_entry not in zf.namelist():
            return False, f"Missing classEntry {class_entry} in {matched_jar.name}"
        raw = zf.read(class_entry)
        for token in required_strings:
            if token.encode("utf-8") not in raw:
                return False, f"Missing proof string {token!r} in {class_entry}"
    return True, f"Verified bytecode proof in {matched_jar.name}!/{class_entry}"


def _resolve_run_log_paths(
    run_dir: Path,
    manifest: dict,
) -> tuple[dict[str, Path], list[str], list[str]]:
    """Resolve all 6 core raw logs plus any applicable GameTest logs.

    Returns (log_paths, missing_or_error_findings, game_test_roles).
    """
    log_paths: dict[str, Path] = {}
    errors: list[str] = []

    # Direct console & client-latest logs
    for role, default_name in (
        ("serverInitialLog", "server-initial.log"),
        ("serverReopenLog", "server-reopen.log"),
        ("clientLog", "client.log"),
        ("clientLatestLog", "client-latest.log"),
    ):
        raw_val = manifest.get(role)
        lp = Path(raw_val) if raw_val else (run_dir / default_name)
        if not lp.is_file():
            errors.append(f"Missing {default_name}: {lp}")
        else:
            log_paths[role] = lp

    # Cross-check client-latest.log against runtime/client/logs/latest.log when both exist.
    rt_client_latest = run_dir / "runtime" / "client" / "logs" / "latest.log"
    if "clientLatestLog" in log_paths and rt_client_latest.is_file():
        if sha256_file(log_paths["clientLatestLog"]) != sha256_file(rt_client_latest):
            errors.append(
                f"client-latest.log SHA-256 differs from runtime/client/logs/latest.log in {run_dir}"
            )

    # Server initial game log: explicit copy or single non-debug runtime/server/logs/*.log.gz on preserved runs.
    raw_sinit_game = manifest.get("serverInitialGameLog")
    sinit_copy = Path(raw_sinit_game) if raw_sinit_game else (run_dir / "server-initial-latest.log")
    if sinit_copy.is_file():
        log_paths["serverInitialGameLog"] = sinit_copy
    elif raw_sinit_game:
        errors.append(f"Missing serverInitialGameLog: {sinit_copy}")
    else:
        srv_logs_dir = run_dir / "runtime" / "server" / "logs"
        gz_candidates = (
            sorted(p for p in srv_logs_dir.iterdir() if p.is_file() and p.name.endswith(".log.gz") and not p.name.startswith("debug"))
            if srv_logs_dir.is_dir()
            else []
        )
        if len(gz_candidates) == 1:
            log_paths["serverInitialGameLog"] = gz_candidates[0]
        elif len(gz_candidates) == 0:
            errors.append(f"Missing server-initial-latest.log (and no archived non-debug *.log.gz in {srv_logs_dir})")
        else:
            errors.append(
                f"Ambiguous server-initial game logs in {srv_logs_dir}: {[p.name for p in gz_candidates]}"
            )

    # Server reopen game log: explicit copy or runtime/server/logs/latest.log on preserved runs.
    raw_sreopen_game = manifest.get("serverReopenGameLog")
    sreopen_copy = Path(raw_sreopen_game) if raw_sreopen_game else (run_dir / "server-reopen-latest.log")
    if sreopen_copy.is_file():
        log_paths["serverReopenGameLog"] = sreopen_copy
    elif raw_sreopen_game:
        errors.append(f"Missing serverReopenGameLog: {sreopen_copy}")
    else:
        rt_srv_latest = run_dir / "runtime" / "server" / "logs" / "latest.log"
        if rt_srv_latest.is_file():
            log_paths["serverReopenGameLog"] = rt_srv_latest
        else:
            errors.append(f"Missing server-reopen-latest.log (and missing {rt_srv_latest})")

    # Applicable GameTest logs (explicit in manifest or present in run_dir).
    gt_roles: list[str] = []
    for role in ("gameTestLog", "gameTestLatestLog"):
        raw_gt = manifest.get(role)
        if raw_gt:
            gp = Path(raw_gt)
            if not gp.is_file():
                errors.append(f"Missing declared {role}: {gp}")
            else:
                log_paths[role] = gp
                gt_roles.append(role)
    if run_dir.is_dir():
        discovered_gt = sorted(
            p for p in run_dir.iterdir()
            if p.is_file()
            and p.suffix.lower() == ".log"
            and (p.name.lower().startswith("gametest") or p.name.lower().startswith("rungametestserver"))
            and p not in log_paths.values()
        )
        for i, gp in enumerate(discovered_gt):
            role = "gameTestLog" if (i == 0 and "gameTestLog" not in log_paths) else f"gameTestExtra{i}Log"
            log_paths[role] = gp
            gt_roles.append(role)

    return log_paths, errors, gt_roles


_SERVER_DONE_RE = re.compile(r'Done \([^)]+\)! For help, type "help"')
_PROBE_JOIN_RE = re.compile(r"\bModPorterProbe joined the game\b")
_SHA256_HEX_RE = re.compile(r"^[a-f0-9]{64}$")
_CORE_LOG_SHA_KEYS = (
    ("serverInitialLog", "serverInitialLogSha256"),
    ("serverInitialGameLog", "serverInitialGameLogSha256"),
    ("serverReopenLog", "serverReopenLogSha256"),
    ("serverReopenGameLog", "serverReopenGameLogSha256"),
    ("clientLog", "clientLogSha256"),
    ("clientLatestLog", "clientLatestLogSha256"),
)


def _validate_six_log_chain(
    log_paths: dict[str, Path],
    log_sha256s: dict[str, str],
    log_texts: dict[str, str],
    *,
    client_joined: bool,
) -> list[str]:
    """Validate distinct paths/hashes and initial-vs-reopen phase markers across the 6 core logs."""
    errors: list[str] = []
    core_roles = [role for role, _sha_key in _CORE_LOG_SHA_KEYS]

    seen_paths: dict[Path, str] = {}
    for role in core_roles:
        lp = log_paths.get(role)
        if lp is None:
            continue
        rp = lp.resolve()
        if rp in seen_paths:
            errors.append(f"Duplicate log path shared by {seen_paths[rp]} and {role}: {rp}")
        else:
            seen_paths[rp] = role

    seen_shas: dict[str, str] = {}
    for role in core_roles:
        digest = log_sha256s.get(role)
        if not digest:
            continue
        if digest in seen_shas:
            errors.append(
                f"Duplicate log SHA-256 between {seen_shas[digest]} and {role} (possible mixed/copied logs)"
            )
        else:
            seen_shas[digest] = role

    for role in ("serverInitialLog", "serverInitialGameLog"):
        text = log_texts.get(role)
        if text is None:
            continue
        if not _SERVER_DONE_RE.search(text):
            errors.append(f"{role} missing server startup completion marker")
        if client_joined and not _PROBE_JOIN_RE.search(text):
            errors.append(
                f"{role} missing paired client join marker (possible initial/reopen log mixup)"
            )

    for role in ("serverReopenLog", "serverReopenGameLog"):
        text = log_texts.get(role)
        if text is None:
            continue
        if not _SERVER_DONE_RE.search(text):
            errors.append(f"{role} missing server reopen startup completion marker")
        if _PROBE_JOIN_RE.search(text):
            errors.append(
                f"{role} unexpectedly contains initial client join marker (possible initial/reopen log mixup)"
            )

    return errors


def _load_control_run(
    ev_entry: dict,
    target_manifest: dict,
    *,
    expect_no_extra_mods: bool = False,
) -> tuple[dict | None, list[Path], str | None]:
    ctrl_dir = Path(ev_entry.get("controlRunDir", ""))
    ctrl_manifest_path = ctrl_dir / "run-manifest.json"
    if not ctrl_manifest_path.is_file():
        return None, [], f"Missing control run-manifest.json: {ctrl_manifest_path}"
    actual_manifest_sha = sha256_file(ctrl_manifest_path)
    expected_sha = ev_entry.get("controlManifestSha256")
    if expect_no_extra_mods and (not isinstance(expected_sha, str) or not _HEX64_RE.fullmatch(expected_sha)):
        return None, [], f"Missing or invalid controlManifestSha256 for vanilla control: {ctrl_manifest_path}"
    if expected_sha and actual_manifest_sha != expected_sha:
        return None, [], f"Control run-manifest.json SHA-256 mismatch: {ctrl_manifest_path}"
    ctrl_manifest = json.loads(ctrl_manifest_path.read_text(encoding="utf-8"))
    if ctrl_manifest.get("controlOnly") is not True:
        return None, [], f"Control run is not controlOnly: {ctrl_manifest_path}"
    for k in ("serverInitialExit", "clientExit", "serverReopenExit"):
        if ctrl_manifest.get(k) != 0:
            return None, [], f"Control run {k}={ctrl_manifest.get(k)} != 0"
    ctrl_srv = json.loads(Path(ctrl_manifest["serverInitialReceipt"]).read_text(encoding="utf-8"))
    if ctrl_srv.get("passed") is not True or ctrl_srv.get("clientJoined") is not True:
        return None, [], f"Control run server-initial receipt incomplete: {ctrl_dir}"
    ctrl_reopen_path = Path(ctrl_manifest["serverReopenReceipt"])
    if not ctrl_reopen_path.is_file():
        return None, [], f"Missing control server-reopen-receipt.json: {ctrl_reopen_path}"
    ctrl_reopen = json.loads(ctrl_reopen_path.read_text(encoding="utf-8"))
    if expect_no_extra_mods and ctrl_reopen.get("passed") is not True:
        return None, [], f"Vanilla control server-reopen failed: {ctrl_reopen.get('failures')}"
    ctrl_cli = json.loads(Path(ctrl_manifest["clientReceipt"]).read_text(encoding="utf-8"))
    if ctrl_cli.get("passed") is not True or int(ctrl_cli.get("screenshotDistinctPixels", 0)) < 4:
        return None, [], f"Control run client receipt incomplete: {ctrl_dir}"
    ctrl_iso = json.loads(Path(ctrl_manifest["isolationReceipt"]).read_text(encoding="utf-8"))
    if (
        ctrl_iso.get("active") is not True
        or ctrl_iso.get("windowHintsApplied") is not True
        or ctrl_iso.get("createWindowIntercepted") is not True
    ):
        return None, [], f"Control run desktop isolation incomplete: {ctrl_dir}"

    ctrl_loaded = set(ctrl_srv.get("loadedTargetModIds") or [])
    ctrl_extra_raw = ctrl_manifest.get("extraModPayloads") or []
    if expect_no_extra_mods:
        if ctrl_extra_raw != [] or ctrl_loaded:
            return None, [], f"Vanilla control unexpectedly loaded extra mods: {ctrl_extra_raw} / {sorted(ctrl_loaded)}"
        extra_payload_shas: list[str] = []
    else:
        target_ids: set[str] = set()
        target_srv_path = target_manifest.get("serverInitialReceipt")
        if target_srv_path and Path(target_srv_path).is_file():
            target_srv = json.loads(Path(target_srv_path).read_text(encoding="utf-8"))
            target_ids = set(target_srv.get("targetModIds") or [])
        overlap = sorted(ctrl_loaded & target_ids)
        if overlap:
            return None, [], f"Control run loaded target mod(s): {overlap}"
        if not target_ids and ctrl_loaded:
            return None, [], f"Control run loaded unexpected mods: {sorted(ctrl_loaded)}"

        def _dep_tuples(raw_list: list) -> list[tuple[str, str, str]]:
            out: list[tuple[str, str, str]] = []
            for d in raw_list:
                if isinstance(d, dict):
                    out.append((str(d.get("name", "")), str(d.get("sha256", "")), str(d.get("runtimePayloadSha256", ""))))
                else:
                    out.append(("", "", str(d)))
            return out

        target_deps = _dep_tuples(target_manifest.get("extraModPayloads") or [])
        ctrl_deps = _dep_tuples(ctrl_extra_raw)
        if target_deps != ctrl_deps:
            return None, [], f"Control run ordered extraModPayloads mismatch: {ctrl_deps} != {target_deps}"
        extra_payload_shas = [t[2] for t in ctrl_deps]

    ctrl_logs, ctrl_log_errs, _ = _resolve_run_log_paths(ctrl_dir, ctrl_manifest)
    if ctrl_log_errs:
        return None, [], f"Control run log resolution failed: {'; '.join(ctrl_log_errs)}"
    ctrl_shas: dict[str, str] = {}
    ctrl_texts: dict[str, str] = {}
    for role, lp in ctrl_logs.items():
        ctrl_shas[role] = sha256_file(lp)
        ctrl_texts[role] = _read_log_text(lp)
    for role, sha_key in _CORE_LOG_SHA_KEYS:
        recorded_sha = ctrl_manifest.get(sha_key)
        if not isinstance(recorded_sha, str) or not _SHA256_HEX_RE.fullmatch(recorded_sha):
            return None, [], f"Control run missing or invalid {sha_key} in run-manifest.json"
        actual_sha = ctrl_shas.get(role)
        if actual_sha != recorded_sha:
            return None, [], f"Control run {sha_key} mismatch: expected {recorded_sha}, got {actual_sha}"
    chain_errs = _validate_six_log_chain(
        ctrl_logs,
        ctrl_shas,
        ctrl_texts,
        client_joined=bool(ctrl_srv.get("clientJoined")),
    )
    if chain_errs:
        return None, [], f"Control run 6-log chain invalid: {'; '.join(chain_errs)}"

    dep_jars: list[Path] = []
    mods_dir = ctrl_dir / "runtime" / "client" / "mods"
    if mods_dir.is_dir():
        dep_jars = sorted(p for p in mods_dir.iterdir() if p.is_file() and p.suffix.lower() == ".jar")
        if not expect_no_extra_mods:
            by_name = {p.name: p for p in dep_jars}
            for d in ctrl_extra_raw:
                if isinstance(d, dict) and d.get("name") and d.get("sha256"):
                    jp = by_name.get(d["name"])
                    if jp is None or sha256_file(jp) != d["sha256"]:
                        return None, [], f"Control run dep JAR mismatch or missing on disk: {d['name']}"

    role_counts: Counter[tuple[str, str, str, str, str, str]] = Counter()
    pair_counts: Counter[tuple[str, str, str, str, str]] = Counter()
    norm_counts: Counter[tuple[str, str, str, str, str]] = Counter()
    for role, text in ctrl_texts.items():
        expected_fmt = "forge-console" if role in _CONSOLE_ROLES else "forge-game"
        ctrl_role_diags: list[tuple[int, dict]] = []
        for idx, raw_line in enumerate(text.splitlines(), 1):
            for pat in ALWAYS_FATAL_PATTERNS:
                if pat.search(raw_line):
                    return None, [], f"Control run {role}:{idx} matched fatal pattern ({pat.pattern}): {raw_line.strip()[:200]}"
            if DIST_VIOLATION_PATTERN.search(raw_line):
                return None, [], f"Control run {role}:{idx} matched dist violation: {raw_line.strip()[:200]}"
            diag = parse_diagnostic_line(raw_line)
            if diag is not None:
                ctrl_role_diags.append((idx, diag))
        for pos, (idx, diag) in enumerate(ctrl_role_diags):
            if _is_non_functional_env_notice(role, pos, ctrl_role_diags)[0] is not None:
                continue
            if diag.get("format") != expected_fmt or diag["level"] != "WARN":
                return (
                    None,
                    [],
                    f"Control run {role}:{idx} contains non-attributable/malformed {diag['level']} diagnostic: {diag['raw'][:200]}",
                )
            norm_counts[_normalize_control_key(role, diag)] += 1
            role_counts[_control_role_key(role, diag)] += 1
            if role in _ROLE_TO_PHASE:
                phase, _side = _ROLE_TO_PHASE[role]
                pair_counts[(_control_pair_key(phase, diag), _side)] += 1
    info = {
        "manifestSha256": actual_manifest_sha,
        "logSha256s": {sha_key: ctrl_shas[role] for role, sha_key in _CORE_LOG_SHA_KEYS},
        "extraModPayloadSha256s": extra_payload_shas,
        "normCounts": dict(norm_counts),
        "roleCounts": dict(role_counts),
        "pairSideCounts": dict(pair_counts),
    }
    return info, dep_jars, None


def _load_dependency_control(
    ev_entry: dict,
    target_manifest: dict,
) -> tuple[dict[tuple[str, str, str, str, str], int] | None, list[Path], str | None]:
    info, dep_jars, err = _load_control_run(ev_entry, target_manifest, expect_no_extra_mods=False)
    if err is not None or info is None:
        return None, [], err
    return info["normCounts"], dep_jars, None


def audit_run_logs(
    run_dir: Path,
    manifest: dict,
    *,
    target_namespaces: list[str] | None = None,
    diagnostic_evidence: dict | None = None,
    assets_root: Path | None = None,
    gradle_home: Path | None = None,
    client_joined: bool = True,
) -> dict:
    """Audit all 6 core raw logs (+ applicable GameTest logs) under verified-upstream-and-vanilla.v2.

    Only canonical WARN diagnostics backed by exact, verified, non-aggravated, console+game-paired
    vanilla, upstream, or isolated dependency-control evidence are recorded separately in
    `verifiedPreExistingDiagnostics`. Every ERROR, FATAL, SEVERE, non-standard, new, count-increased,
    game-log-only, source-mismatched, or unverified diagnostic blocks Strict acceptance.
    """
    unverified: list[str] = []
    blocking: list[str] = []
    allowed_env: list[dict] = []
    verified_pre_existing: list[dict] = []
    log_counts: dict[str, dict[str, int]] = {}
    log_sha256s: dict[str, str] = {}

    log_paths, log_errs, gt_roles = _resolve_run_log_paths(run_dir, manifest)
    for err in log_errs:
        unverified.append(err)
        blocking.append(err)

    ordered_roles: list[tuple[str, str]] = []
    for role, default_name in LOG_ROLES:
        if role in log_paths:
            ordered_roles.append((role, log_paths[role].name))
        else:
            log_counts[default_name] = {"missing": 1, "fatal": 0, "error": 0, "warn": 0}
    for role in gt_roles:
        if role in log_paths:
            ordered_roles.append((role, log_paths[role].name))

    log_texts: dict[str, str] = {}
    for role, _label in ordered_roles:
        lp = log_paths[role]
        log_sha256s[role] = sha256_file(lp)
        log_texts[role] = _read_log_text(lp)

    for chain_err in _validate_six_log_chain(
        log_paths, log_sha256s, log_texts, client_joined=client_joined
    ):
        unverified.append(chain_err)
        blocking.append(chain_err)

    # Collect loaded mod/dependency JARs for vanilla override & upstream absence checks.
    loaded_jars: list[Path] = []
    prod_raw = manifest.get("productionJar")
    if prod_raw and Path(prod_raw).is_file():
        loaded_jars.append(Path(prod_raw))
    mods_dir = run_dir / "runtime" / "client" / "mods"
    if mods_dir.is_dir():
        for p in sorted(mods_dir.iterdir()):
            if p.is_file() and p.suffix.lower() == ".jar":
                loaded_jars.append(p)

    eff_gradle_home = gradle_home or _find_gradle_home_from_logs(list(log_texts.values()))
    eff_assets_root = assets_root or (
        (eff_gradle_home / "caches" / "forge_gradle" / "assets")
        if eff_gradle_home is not None and (eff_gradle_home / "caches" / "forge_gradle" / "assets").is_dir()
        else None
    )
    empty_sounds, absent_sounds, sound_err = _load_pinned_vanilla_sound_state(eff_assets_root, loaded_jars)
    shader_ok, shader_detail = _verify_vanilla_emissive_shader_evidence(eff_gradle_home, loaded_jars)

    # Validate explicit provenance evidence bundle if provided.
    ev = diagnostic_evidence or {}
    upstream_checks: list[dict] = []
    for entry in ev.get("upstream", []):
        ok, res = _verify_upstream_entry(entry, manifest, target_namespaces or [], loaded_jars)
        if ok and isinstance(res, dict):
            upstream_checks.append({**entry, "verifiedEvidence": res})
        else:
            msg = f"Invalid upstream diagnostic evidence ({entry.get('kind')}): {res}"
            unverified.append(msg)
            blocking.append(msg)

    vanilla_control_info: dict | None = None
    vanilla_control_invalid = False
    vanilla_control_entry = ev.get("vanillaControl")
    if vanilla_control_entry is not None:
        vanilla_control_info, _vc_jars, vc_err = _load_control_run(
            vanilla_control_entry, manifest, expect_no_extra_mods=True
        )
        if vc_err is not None:
            vanilla_control_invalid = True
            msg = f"Invalid vanilla control evidence: {vc_err}"
            unverified.append(msg)
            blocking.append(msg)
            vanilla_control_info = None

    control_info: dict | None = None
    control_dep_jars: list[Path] = []
    control_entry = ev.get("dependencyControl")
    if control_entry is not None:
        control_info, control_dep_jars, ctrl_err = _load_control_run(
            control_entry, manifest, expect_no_extra_mods=False
        )
        if ctrl_err is not None:
            msg = f"Invalid dependency control evidence: {ctrl_err}"
            unverified.append(msg)
            blocking.append(msg)
            control_info = None

    bytecode_proofs: list[dict] = []
    for bp in ev.get("bytecodeProofs", []):
        ok, detail = _verify_bytecode_proof(bp, control_dep_jars or loaded_jars)
        if ok:
            bytecode_proofs.append({**bp, "verifiedDetail": detail})
        else:
            msg = f"Invalid bytecodeProof: {detail}"
            unverified.append(msg)
            blocking.append(msg)

    # Pre-count diagnostics for exact console+game pair parity and count equality checks.
    parsed_logs: dict[str, list[tuple[int, dict]]] = {}
    target_role_counts: Counter[tuple[str, str, str, str, str, str]] = Counter()
    target_pair_side_counts: Counter[tuple[tuple[str, str, str, str, str], str]] = Counter()
    vanilla_cand_counts: Counter[tuple[str, str]] = Counter()
    upstream_cand_counts: Counter[tuple[str, str]] = Counter()

    for role, label in ordered_roles:
        lines = log_texts[role].splitlines()
        role_diags: list[tuple[int, dict]] = []
        counts = {"lines": len(lines), "fatal": 0, "error": 0, "severe": 0, "warn": 0}
        datapack_pats = [
            re.compile(
                rf"(?:Parsing error loading recipe|Couldn't parse loot table|Couldn't parse loot modifier|"
                rf"Parsing error loading biome modifier|Parsing error loading.*?) {re.escape(ns)}:"
            )
            for ns in (target_namespaces or [])
        ]
        for idx, line in enumerate(lines, 1):
            fatal_hit = False
            for pat in ALWAYS_FATAL_PATTERNS:
                if pat.search(line):
                    msg = f"{role}({label}):{idx} fatal pattern ({pat.pattern}): {line.strip()[:220]}"
                    unverified.append(msg)
                    blocking.append(msg)
                    fatal_hit = True
                    break
            if not fatal_hit and DIST_VIOLATION_PATTERN.search(line):
                msg = f"{role}({label}):{idx} dist violation (non-exemptible): {line.strip()[:220]}"
                unverified.append(msg)
                blocking.append(msg)
                fatal_hit = True
            if not fatal_hit:
                for pat in datapack_pats:
                    if pat.search(line):
                        msg = f"{role}({label}):{idx} datapack error ({pat.pattern}): {line.strip()[:220]}"
                        unverified.append(msg)
                        blocking.append(msg)
                        fatal_hit = True
                        break
            diag = parse_diagnostic_line(line)
            if diag is not None:
                lvl_key = diag["level"].lower()
                counts[lvl_key] = counts.get(lvl_key, 0) + 1
                if not fatal_hit:
                    role_diags.append((idx, diag))
        parsed_logs[role] = role_diags
        log_counts[role] = counts

    # Populate non-env candidate counts once role_diags are complete (so header checks see full context).
    for role, _label in ordered_roles:
        role_diags = parsed_logs.get(role, [])
        for pos, (_idx, diag) in enumerate(role_diags):
            if _is_non_functional_env_notice(role, pos, role_diags)[0] is not None:
                continue
            target_role_counts[_control_role_key(role, diag)] += 1
            if role in _ROLE_TO_PHASE:
                phase, side = _ROLE_TO_PHASE[role]
                target_pair_side_counts[(_control_pair_key(phase, diag), side)] += 1
            v_cond, _v_rule, _v_detail = _check_vanilla_functional_attribution(
                role, diag, empty_sounds, absent_sounds, sound_err, shader_ok, shader_detail
            )
            if v_cond is not None:
                vanilla_cand_counts[(role, v_cond)] += 1
            u_cond, _u_entry = _check_upstream_candidate(role, diag, upstream_checks)
            if u_cond is not None:
                upstream_cand_counts[(role, u_cond)] += 1

    # Classify every parsed FATAL / ERROR / WARN / SEVERE line.
    target_ns_lower = [ns.lower() for ns in (target_namespaces or []) if ns]
    for role, label in ordered_roles:
        role_diags = parsed_logs.get(role, [])
        expected_fmt = "forge-console" if role in _CONSOLE_ROLES else "forge-game"
        for pos, (idx, diag) in enumerate(role_diags):
            msg = diag["message"]
            lvl = diag["level"]

            # 1. Strictly verified non-functional environment notices.
            env_cond, env_rule = _is_non_functional_env_notice(role, pos, role_diags)
            if env_cond is not None:
                allowed_env.append({
                    "role": role,
                    "log": label,
                    "line": idx,
                    "level": lvl,
                    "conditionId": env_cond,
                    "rule": env_rule,
                    "text": diag["raw"][:240],
                })
                continue

            # Non-standard, missing-thread, missing-logger, non-matching status-logger, ERROR, SEVERE, or FATAL lines
            # ALWAYS fail closed under verified-upstream-and-vanilla.v2.
            if diag.get("format") != expected_fmt or lvl != "WARN":
                umsg = f"{role}({label}):{idx} unverified {lvl} [{diag['logger']}]: {msg[:220]}"
                unverified.append(umsg)
                blocking.append(umsg)
                continue

            # 2. Verified pinned vanilla MC 1.19.2 WARN (paired console+game, exact count, optional vanillaControl).
            v_cond, v_rule, v_detail = _check_vanilla_functional_attribution(
                role, diag, empty_sounds, absent_sounds, sound_err, shader_ok, shader_detail
            )
            if v_cond is not None and not vanilla_control_invalid:
                c_cnt = vanilla_cand_counts.get(("clientLog", v_cond), 0)
                g_cnt = vanilla_cand_counts.get(("clientLatestLog", v_cond), 0)
                role_key = _control_role_key(role, diag)
                pair_key = _control_pair_key("client", diag)
                pair_ok = (c_cnt == g_cnt and c_cnt >= 1)
                if not v_cond.startswith("vanilla-1192-empty-sound:"):
                    pair_ok = pair_ok and c_cnt == 1
                vc_ok = True
                vc_evidence: dict = {}
                if vanilla_control_info is not None:
                    vc_ok = (
                        vanilla_control_info["roleCounts"].get(role_key, 0) == target_role_counts[role_key]
                        and vanilla_control_info["pairSideCounts"].get((pair_key, "console"), 0) == target_pair_side_counts[(pair_key, "console")]
                        and vanilla_control_info["pairSideCounts"].get((pair_key, "game"), 0) == target_pair_side_counts[(pair_key, "game")]
                    )
                    vc_evidence["vanillaControlManifestSha256"] = vanilla_control_info["manifestSha256"]
                if pair_ok and vc_ok:
                    if v_cond == "vanilla-1192:emissive-shader-sampler2":
                        v_ev = {
                            "kind": "vanilla-emissive-shader",
                            "rule": v_rule,
                            "shaderFiles": PINNED_EMISSIVE_SHADER_FILES,
                            "matchedCount": c_cnt,
                            **vc_evidence,
                        }
                    else:
                        v_ev = {
                            "kind": "vanilla-sound-event",
                            "rule": v_rule,
                            "assetIndexSha256": PINNED_ASSET_INDEX_SHA256,
                            "soundsObjectId": PINNED_SOUNDS_OBJECT,
                            "soundsSha256": PINNED_SOUNDS_SHA256,
                            "matchedCount": c_cnt,
                            **vc_evidence,
                        }
                    verified_pre_existing.append({
                        "role": role,
                        "log": label,
                        "line": idx,
                        "level": lvl,
                        "category": "vanilla",
                        "conditionId": v_cond,
                        "rule": v_rule,
                        "detail": v_detail,
                        "evidence": v_ev,
                        "text": diag["raw"][:240],
                    })
                    continue

            # 3. Verified unchanged upstream 1.18.2 resource WARN (paired console+game, exact count=1).
            u_cond, matched_upstream = _check_upstream_candidate(role, diag, upstream_checks)
            if u_cond is not None and matched_upstream is not None:
                c_cnt = upstream_cand_counts.get(("clientLog", u_cond), 0)
                g_cnt = upstream_cand_counts.get(("clientLatestLog", u_cond), 0)
                if c_cnt == 1 and g_cnt == 1:
                    u_ev = {**matched_upstream["verifiedEvidence"], "matchedCount": 1}
                    verified_pre_existing.append({
                        "role": role,
                        "log": label,
                        "line": idx,
                        "level": lvl,
                        "category": "upstream",
                        "conditionId": u_cond,
                        "rule": matched_upstream["kind"],
                        "detail": f"Verified unchanged upstream defect ({u_cond})",
                        "evidence": u_ev,
                        "text": diag["raw"][:240],
                    })
                    continue

            # 4. Verified same-condition isolated dependency control WARN (paired console+game, exact count, non-target).
            mentions_target = any(
                f"{ns}:" in msg.lower() or diag["logger"].lower().startswith(f"{ns}/")
                for ns in target_ns_lower
            )
            if control_info is not None and role in _ROLE_TO_PHASE and not mentions_target:
                phase, _side = _ROLE_TO_PHASE[role]
                role_key = _control_role_key(role, diag)
                pair_key = _control_pair_key(phase, diag)
                t_role_cnt = target_role_counts[role_key]
                c_role_cnt = control_info["roleCounts"].get(role_key, 0)
                t_con_cnt = target_pair_side_counts[(pair_key, "console")]
                t_game_cnt = target_pair_side_counts[(pair_key, "game")]
                c_con_cnt = control_info["pairSideCounts"].get((pair_key, "console"), 0)
                c_game_cnt = control_info["pairSideCounts"].get((pair_key, "game"), 0)
                if (
                    t_role_cnt >= 1
                    and c_role_cnt == t_role_cnt
                    and t_con_cnt == t_game_cnt
                    and c_con_cnt == c_game_cnt
                    and t_con_cnt == c_con_cnt
                ):
                    cond = f"dependency-control-warn:{diag['logger']}"
                    verified_pre_existing.append({
                        "role": role,
                        "log": label,
                        "line": idx,
                        "level": lvl,
                        "category": "dependency",
                        "conditionId": cond,
                        "rule": "modporter.dependency-control.v2",
                        "detail": f"Matched same-condition dependency control ({t_role_cnt} per log, paired)",
                        "evidence": {
                            "kind": "dependency-control",
                            "rule": "modporter.dependency-control.v2",
                            "controlManifestSha256": control_info["manifestSha256"],
                            "extraModPayloadSha256s": control_info["extraModPayloadSha256s"],
                            "phase": phase,
                            "thread": role_key[1],
                            "rawLogger": diag["rawLogger"],
                            "logger": diag["logger"],
                            "matchedCount": t_role_cnt,
                        },
                        "text": diag["raw"][:240],
                    })
                    continue

            # 5. New, aggravated, game-log-only, count-increased, source-mismatched, or unverified diagnostic -> FAIL CLOSED!
            umsg = f"{role}({label}):{idx} unverified {lvl} [{diag['logger']}]: {msg[:220]}"
            unverified.append(umsg)
            blocking.append(umsg)

    return {
        "policy": POLICY,
        "passed": len(blocking) == 0,
        "logCounts": log_counts,
        "logSha256s": log_sha256s,
        "logPaths": {k: str(v) for k, v in log_paths.items()},
        "allowedEnvironmentNotices": allowed_env,
        "verifiedPreExistingDiagnostics": verified_pre_existing,
        "unverifiedFindings": unverified,
        "blockingFindings": blocking,
    }
