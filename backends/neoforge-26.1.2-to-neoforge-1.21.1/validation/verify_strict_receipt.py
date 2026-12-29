"""Fail-closed standalone verifier for Hop 1 (neoforge@26.1.2 -> neoforge@1.21.1) Strict receipts.

Strict log-audit policy (`verified-upstream-and-vanilla.v2`):
  - Default-deny on ALL WARN, ERROR, and FATAL lines across every console log and game
    `logs/latest.log` (build, server boot #1, server reload, client-in-world, and optional
    GameTest).
  - ZERO ERROR or FATAL exemptions.
  - Pre-existing vanilla/SDK, upstream, or isolated-dependency WARN lines are separated into
    `verifiedInherited` (and do NOT fail the migration) ONLY when backed by a verified
    `modporter.baseline-control-proof.v1` JSON bound to matching target environment, intact
    re-hashed/re-parsed control logs, exact `(phase, logKind, thread, WARN, logger, message)`,
    paired console+game counts, count <= baseline maxCount, and no mod resource overrides.
  - New, worsened, unknown, unstructured/shorthand, or insufficiently proven diagnostics BLOCK.
  - Exact non-functional environment/harness baseline WARN lines are recorded in `baselineAllowed`.
"""

from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import sys
import tomllib
import zipfile

REPO_ROOT = Path(__file__).resolve().parents[3]
SCRIPTS_DIR = REPO_ROOT / "scripts"
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from strict_artifacts import runtime_payload, verify_reuse
import verify_dimension_gate as dim_gate

SCHEMA = "modporter.hop1-strict.v2"
RUNTIME_WARNING_POLICY = "verified-upstream-and-vanilla.v2"
BASELINE_PROOF_SCHEMA = "modporter.baseline-control-proof.v1"
ALLOWED_ORIGINS = frozenset({"vanilla-sdk", "upstream-original", "isolated-dependency"})
BUILTIN_DEPS = {"neoforge", "minecraft", "java"}
HEX64 = re.compile(r"^[0-9a-f]{64}$")
PRE_V2_ISSUE_RE = re.compile(r"^[^:]+:L\d+ blocking WARN: (.*)$")

HARD_RUNTIME_PATTERNS = (
    re.compile(r"\bException in thread\b"),
    re.compile(r"\bEncountered an unexpected exception\b"),
    re.compile(r"\bMixin apply failed\b"),
    re.compile(r"\bNoSuchMethodError\b"),
    re.compile(r"\bNoSuchFieldError\b"),
    re.compile(r"\bNoClassDefFoundError\b"),
    re.compile(r"\bClassNotFoundException\b"),
    re.compile(r"\bFailed to load mod\b"),
    re.compile(r"\bModLoadingException\b"),
    re.compile(r"\bCrash report saved to\b"),
    re.compile(r"\bUnrecoverable error\b"),
    re.compile(r"IllegalStateException: Failed to initialize"),
    re.compile(r"\bUnsafe Referent usage found\b"),
    re.compile(r"\bAttempted to load class .* for invalid dist\b"),
    re.compile(r"\[ModPorterBenchmark\] Creative tab browse failed:"),
    re.compile(r"\[ModPorterBenchmark\] Failed to request client smoke world load"),
    re.compile(r"\bMissing model\b"),
    re.compile(r"\bUnable to load model\b"),
    re.compile(r"\bCouldn't parse\b"),
    re.compile(r"\bParsing error loading\b"),
    re.compile(r"\bFailed to load model\b"),
)

# Structured Log4j line matchers (console vs game latest.log)
CONSOLE_STRUCT_RE = re.compile(
    r"^\[(?P<ts>\d{2}:\d{2}:\d{2})\] \[(?P<thread>[^\]/]+)/(?P<level>TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL|SEVERE)\] \[(?P<logger>[^\]]+)\]: (?P<msg>.*)$"
)
GAME_STRUCT_RE = re.compile(
    r"^\[(?P<ts>\d{2}[A-Za-z]{3}\d{4} \d{2}:\d{2}:\d{2}\.\d{3})\] \[(?P<thread>[^\]/]+)/(?P<level>TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL|SEVERE)\] \[(?P<logger>[^\]]+)\]: (?P<msg>.*)$"
)
NESTED_BRACKET_SEVERITY_RE = re.compile(
    r"^\s*\[(?:[^\]/\r\n]+/)?(WARN|WARNING|ERROR|FATAL|SEVERE)(?:/[^\]\r\n]+)?\]",
    re.IGNORECASE,
)
NESTED_BARE_SEVERITY_RE = re.compile(
    r"^\s*(WARN|WARNING|ERROR|FATAL|SEVERE)(?=$|[\s:|>\]])"
)
BRACKET_SEVERITY_RE = re.compile(
    r"\[(?:[^\]/\r\n]+/)?(WARN|WARNING|ERROR|FATAL|SEVERE)(?:/[^\]\r\n]+)?\]",
    re.IGNORECASE,
)
PREFIX_SEVERITY_RE = re.compile(
    r"^\s*(?:[^\r\n]{0,120}?[\s|\]:)>]+)?(WARN|WARNING|ERROR|FATAL|SEVERE)(?=$|[\s:|>\]])"
)


def _normalize_severity(raw: str) -> str:
    up = raw.upper()
    return "WARN" if up == "WARNING" else up


def classify_log_severity(line: str) -> str | None:
    """Detect WARN/ERROR/FATAL/SEVERE first, independent of role, is_game_log, thread, or logger."""
    m = CONSOLE_STRUCT_RE.fullmatch(line) or GAME_STRUCT_RE.fullmatch(line)
    if m is not None:
        lvl = m.group("level")
        if lvl in ("WARN", "WARNING", "ERROR", "FATAL", "SEVERE"):
            return _normalize_severity(lvl)
        msg = m.group("msg")
        nm = NESTED_BRACKET_SEVERITY_RE.match(msg) or NESTED_BARE_SEVERITY_RE.match(msg)
        return _normalize_severity(nm.group(1)) if nm is not None else None
    bm = BRACKET_SEVERITY_RE.search(line)
    if bm is not None:
        return _normalize_severity(bm.group(1))
    pm = PREFIX_SEVERITY_RE.match(line)
    if pm is not None:
        return _normalize_severity(pm.group(1))
    return None

CONSOLE_NON_TTY_RE = re.compile(
    r"^WARN StatusConsoleListener Advanced terminal features are not available in this environment$"
)

OFFLINE_SERVER_MESSAGES = frozenset({
    "**** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!",
    "The server will make no attempt to authenticate usernames. Beware.",
    "While this makes the game possible to play without internet access, it also opens up the ability for hackers to connect with any username they choose.",
    'To change this, set "online-mode" to "true" in the server.properties file.',
})

OVERLOAD_MSG_RE = re.compile(
    r"^Can't keep up! Is the server overloaded\? Running \d+ms or \d+ ticks behind$"
)

MCASSETSROOT_MSG_RE = re.compile(
    r"^Assets URL 'union:/[^']*neoforge-21\.1\.230\.jar%23\d+!/(?:assets|data)/\.mcassetsroot' uses unexpected schema$"
)


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _match_allowed_baseline_warn(
    line: str,
    *,
    role: str,
    is_game_log: bool,
) -> str | None:
    """Return baseline rule ID iff `line` is an exact non-functional environment/harness WARN."""
    if not is_game_log and CONSOLE_NON_TTY_RE.fullmatch(line):
        return "env-non-tty-terminal"

    m = (GAME_STRUCT_RE if is_game_log else CONSOLE_STRUCT_RE).fullmatch(line)
    if not m or m.group("level") != "WARN":
        return None
    thread = m.group("thread")
    logger = m.group("logger")
    msg = m.group("msg")

    # Exact vanilla MinecraftServer tick-lag overload (console & game log; server/client/gametest)
    expected_ms_logger = "net.minecraft.server.MinecraftServer/" if is_game_log else "minecraft/MinecraftServer"
    if thread == "Server thread" and logger == expected_ms_logger and OVERLOAD_MSG_RE.fullmatch(msg):
        return "vanilla-server-overload-warning"

    # Offline dedicated server notice (online-mode=false, server logs only)
    expected_ds_logger = "net.minecraft.server.dedicated.DedicatedServer/" if is_game_log else "minecraft/DedicatedServer"
    if role == "server" and thread == "Server thread" and logger == expected_ds_logger and msg in OFFLINE_SERVER_MESSAGES:
        return "env-offline-server-notice"

    # Userdev union:/ .mcassetsroot URI scheme notice for pinned neoforge-21.1.230.jar
    expected_vp_logger = (
        "net.minecraft.server.packs.VanillaPackResourcesBuilder/"
        if is_game_log
        else "minecraft/VanillaPackResourcesBuilder"
    )
    if thread in ("main", "Render thread") and logger == expected_vp_logger and MCASSETSROOT_MSG_RE.fullmatch(msg):
        return "env-userdev-mcassetsroot-scheme"

    return None


def _scan_loaded_jar_resources(jars: list[Path]) -> tuple[set[str], set[str]]:
    sound_events: set[str] = set()
    asset_paths: set[str] = set()
    for jp in jars:
        if not jp.is_file():
            continue
        try:
            with zipfile.ZipFile(jp, "r") as zf:
                for info in zf.infolist():
                    name = info.filename.replace("\\", "/")
                    asset_paths.add(name)
                    if name == "assets/minecraft/sounds.json":
                        try:
                            data = json.loads(zf.read(info).decode("utf-8-sig"))
                            if isinstance(data, dict):
                                sound_events.update(str(k) for k in data.keys())
                        except Exception:
                            sound_events.add("*")
        except Exception:
            continue
    return sound_events, asset_paths


def load_and_verify_baseline_proof(
    proof_path: Path,
    expected_env: dict,
    loaded_jars: list[Path],
    errors: list[str],
) -> tuple[dict | None, dict[tuple[str, str, str, str, str, str], dict]]:
    """Fail-closed validation of `modporter.baseline-control-proof.v1` against live control logs and loaded JARs."""
    if proof_path.is_symlink() or not proof_path.is_file():
        errors.append(f"Missing or linked baseline proof: {proof_path}")
        return None, {}
    try:
        proof = json.loads(proof_path.read_text(encoding="utf-8-sig"))
    except Exception as exc:
        errors.append(f"Invalid baseline proof JSON ({proof_path}): {exc}")
        return None, {}
    if not isinstance(proof, dict):
        errors.append(f"Baseline proof must be a JSON object: {proof_path}")
        return None, {}
    if proof.get("schema") != BASELINE_PROOF_SCHEMA:
        errors.append(f"Unexpected baseline proof schema: {proof.get('schema')}")
        return None, {}
    if proof.get("runtimeWarningPolicy") != RUNTIME_WARNING_POLICY:
        errors.append(f"Unexpected baseline proof policy: {proof.get('runtimeWarningPolicy')}")
        return None, {}
    if proof.get("origin") not in ALLOWED_ORIGINS:
        errors.append(f"Invalid baseline proof origin: {proof.get('origin')}")
        return None, {}
    env = proof.get("environment")
    if not isinstance(env, dict):
        errors.append("Baseline proof missing environment object")
        return None, {}
    for key in ("minecraft", "loader", "loaderVersion", "javaMajor"):
        if env.get(key) != expected_env.get(key):
            errors.append(
                f"Baseline proof environment mismatch for '{key}': proof={env.get(key)!r}, expected={expected_env.get(key)!r}"
            )
            return None, {}
    ctrl = proof.get("controlRun")
    if not isinstance(ctrl, dict) or ctrl.get("completed") is not True:
        errors.append("Baseline proof controlRun.completed != true")
        return None, {}
    ctrl_phases = ctrl.get("phases") or {}
    if not isinstance(ctrl_phases, dict):
        errors.append("Baseline proof controlRun.phases must be an object")
        return None, {}
    raw_entries = proof.get("verifiedDiagnostics")
    if not isinstance(raw_entries, list):
        errors.append("Baseline proof verifiedDiagnostics must be a list")
        return None, {}

    defined_sounds, jar_paths = _scan_loaded_jar_resources(loaded_jars)
    log_cache: dict[Path, tuple[str, list[str]]] = {}
    paired_counts: dict[tuple[str, str], dict[str, int]] = {}
    table: dict[tuple[str, str, str, str, str, str], dict] = {}
    valid = True

    for idx, entry in enumerate(raw_entries):
        if not isinstance(entry, dict):
            errors.append(f"Baseline proof verifiedDiagnostics[{idx}] must be an object")
            valid = False
            continue
        eid = entry.get("id")
        origin = entry.get("origin")
        phase = entry.get("phase")
        log_kind = entry.get("logKind")
        level = entry.get("level")
        thread = entry.get("thread")
        logger = entry.get("logger")
        message = entry.get("message")
        max_count = entry.get("maxCount")
        ctrl_log_raw = entry.get("controlLog")
        ctrl_log_sha = entry.get("controlLogSha256")
        if level != "WARN":
            errors.append(f"Baseline proof entry {eid!r} has disallowed level {level!r} (only WARN permitted)")
            valid = False
            continue
        if not all(isinstance(v, str) and v for v in (eid, origin, phase, thread, logger, message, ctrl_log_raw, ctrl_log_sha)):
            errors.append(f"Baseline proof verifiedDiagnostics[{idx}] missing required string fields")
            valid = False
            continue
        if origin not in ALLOWED_ORIGINS or log_kind not in ("console", "game"):
            errors.append(f"Baseline proof entry {eid!r} has invalid origin={origin!r} or logKind={log_kind!r}")
            valid = False
            continue
        if not isinstance(max_count, int) or isinstance(max_count, bool) or max_count < 1:
            errors.append(f"Baseline proof entry {eid!r} has invalid maxCount={max_count!r}")
            valid = False
            continue
        pinfo = ctrl_phases.get(phase)
        if not isinstance(pinfo, dict) or pinfo.get("exitCode") != 0:
            errors.append(f"Baseline proof phase '{phase}' did not complete cleanly (exitCode != 0)")
            valid = False
            continue
        if phase in ("serverBoot1", "serverReload") and (pinfo.get("reachedDone") is not True or pinfo.get("worldSaved") is not True):
            errors.append(f"Baseline proof server phase '{phase}' missing reachedDone/worldSaved")
            valid = False
            continue
        expected_phase_log_key = "consoleLog" if log_kind == "console" else "gameLog"
        if pinfo.get(expected_phase_log_key) != ctrl_log_raw or pinfo.get(expected_phase_log_key + "Sha256") != ctrl_log_sha:
            errors.append(f"Baseline proof entry {eid!r} controlLog does not match controlRun.phases['{phase}']")
            valid = False
            continue
        cp = Path(ctrl_log_raw)
        if cp.is_symlink() or not cp.is_file():
            errors.append(f"Baseline proof entry {eid!r} missing or linked controlLog: {cp}")
            valid = False
            continue
        if cp not in log_cache:
            actual_sha = _sha256(cp)
            lines = cp.read_text(encoding="utf-8-sig", errors="replace").splitlines()
            log_cache[cp] = (actual_sha, lines)
        actual_sha, lines = log_cache[cp]
        if actual_sha != ctrl_log_sha:
            errors.append(f"Baseline proof controlLog SHA-256 mismatch for {cp}: expected {ctrl_log_sha}, got {actual_sha}")
            valid = False
            continue
        rx = GAME_STRUCT_RE if log_kind == "game" else CONSOLE_STRUCT_RE
        found_count = 0
        for ln in lines:
            m = rx.fullmatch(ln)
            if (
                m
                and m.group("thread") == thread
                and m.group("level") == "WARN"
                and m.group("logger") == logger
                and m.group("msg") == message
            ):
                found_count += 1
        if found_count != max_count:
            errors.append(
                f"Baseline proof entry {eid!r} ({phase}/{log_kind}) maxCount={max_count} != live controlLog count={found_count}"
            )
            valid = False
            continue
        guard = entry.get("resourceGuard") or {}
        if isinstance(guard, dict):
            sound_evs = guard.get("soundEvents") or []
            if sound_evs and ("*" in defined_sounds or any(ev in defined_sounds for ev in sound_evs)):
                errors.append(f"Baseline proof entry {eid!r} invalidated: loaded JAR overrides guarded sound event(s) {sound_evs}")
                valid = False
                continue
            asset_paths = guard.get("assetPaths") or []
            hit_assets = [ap for ap in asset_paths if ap in jar_paths]
            if hit_assets:
                errors.append(f"Baseline proof entry {eid!r} invalidated: loaded JAR overrides guarded asset(s) {hit_assets}")
                valid = False
                continue
        key = (phase, log_kind, thread, "WARN", logger, message)
        if key in table:
            errors.append(f"Duplicate baseline proof entry for {key}")
            valid = False
            continue
        table[key] = entry
        paired_counts.setdefault((phase, eid), {})[log_kind] = max_count

    for (phase, eid), kinds in paired_counts.items():
        if set(kinds.keys()) != {"console", "game"} or kinds["console"] != kinds["game"]:
            errors.append(f"Baseline proof entry {eid!r} in phase '{phase}' lacks equal console+game control counts: {kinds}")
            valid = False

    if not valid:
        return None, {}
    summary = {
        "path": str(proof_path.resolve()),
        "sha256": _sha256(proof_path),
        "schema": proof["schema"],
        "origin": proof["origin"],
        "environment": env,
        "verifiedEntryCount": len(table),
    }
    return summary, table


def audit_log_text(
    text: str,
    label: str,
    *,
    role: str,
    is_game_log: bool,
    mod_id: str | None = None,
    primary_jar: Path | None = None,
    require_done: bool = False,
    require_mod_id: bool = False,
    require_creative: bool = False,
    phase: str | None = None,
    baseline_table: dict[tuple[str, str, str, str, str, str], dict] | None = None,
    verified_inherited_out: list[dict] | None = None,
) -> tuple[list[str], list[dict]]:
    """Fail-closed log audit returning `(errors, baseline_allowed)` (and populating `verified_inherited_out`)."""
    errors: list[str] = []
    baseline_allowed: list[dict] = []
    inherited_counts: dict[str, int] = {}
    log_kind = "game" if is_game_log else "console"
    eff_phase = phase or role

    for lineno, line in enumerate(text.splitlines(), 1):
        # 1. Check hard runtime/functional patterns unconditionally (even on INFO lines).
        hard_hit = False
        for pat in HARD_RUNTIME_PATTERNS:
            if pat.search(line):
                errors.append(f"{label}:L{lineno} blocking diagnostic ({pat.pattern}): {line.strip()[:220]}")
                hard_hit = True
                break
        if hard_hit:
            continue
        if role == "build" and re.search(r"\bBUILD FAILED\b", line):
            errors.append(f"{label}:L{lineno} build error: {line.strip()[:220]}")
            continue

        # 2. Classify severity FIRST, independent of is_game_log, role, thread, logger, or prefix.
        severity = classify_log_severity(line)
        if severity in ("ERROR", "FATAL", "SEVERE"):
            errors.append(f"{label}:L{lineno} blocking {severity}: {line.strip()[:220]}")
        elif severity == "WARN":
            rule_id = _match_allowed_baseline_warn(
                line,
                role=role,
                is_game_log=is_game_log,
            )
            if rule_id is not None:
                baseline_allowed.append({"log": label, "line": lineno, "rule": rule_id, "text": line.strip()})
                continue
            matched_entry = None
            if baseline_table:
                m = (GAME_STRUCT_RE if is_game_log else CONSOLE_STRUCT_RE).fullmatch(line)
                if m and m.group("level") == "WARN":
                    key = (eff_phase, log_kind, m.group("thread"), "WARN", m.group("logger"), m.group("msg"))
                    matched_entry = baseline_table.get(key)
            if matched_entry is not None:
                eid = matched_entry["id"]
                cnt = inherited_counts.get(eid, 0) + 1
                inherited_counts[eid] = cnt
                if cnt > matched_entry["maxCount"]:
                    errors.append(
                        f"{label}:L{lineno} worsened diagnostic count ({cnt} > baseline maxCount {matched_entry['maxCount']}) for {eid}: {line.strip()[:220]}"
                    )
                elif verified_inherited_out is not None:
                    verified_inherited_out.append({
                        "log": label,
                        "line": lineno,
                        "id": eid,
                        "origin": matched_entry["origin"],
                        "phase": eff_phase,
                        "logKind": log_kind,
                        "thread": matched_entry["thread"],
                        "logger": matched_entry["logger"],
                        "message": matched_entry["message"],
                        "count": cnt,
                        "baselineMaxCount": matched_entry["maxCount"],
                        "controlLog": matched_entry["controlLog"],
                        "controlLogSha256": matched_entry["controlLogSha256"],
                        "text": line.strip(),
                    })
            else:
                errors.append(f"{label}:L{lineno} blocking WARN: {line.strip()[:220]}")

    if require_mod_id and mod_id and mod_id.lower() not in text.lower():
        errors.append(f"{label} does not mention modId '{mod_id}'")
    if require_done and not ("Done (" in text and "For help, type" in text):
        errors.append(f"{label} missing server Done marker")
    if require_creative and "[ModPorterBenchmark] Creative tab browse complete" not in text:
        errors.append(f"{label} missing creative tab browse completion marker")
    return errors, baseline_allowed


def _check_regular_file(path_raw: object, label: str, errors: list[str]) -> Path | None:
    if not isinstance(path_raw, str) or not path_raw:
        errors.append(f"Missing path for {label}")
        return None
    p = Path(path_raw)
    if p.is_symlink():
        errors.append(f"{label} must not be a symlink: {p}")
        return None
    if not p.is_file():
        errors.append(f"Missing {label}: {p}")
        return None
    return p


def _verify_log_file(
    path_raw: object,
    expected_sha: object,
    label: str,
    mod_id: str,
    errors: list[str],
    baseline_allowed: list[dict],
    *,
    role: str,
    is_game_log: bool,
    primary_jar: Path | None = None,
    require_done: bool = False,
    require_mod_id: bool = False,
    require_creative: bool = False,
    phase: str | None = None,
    baseline_table: dict[tuple[str, str, str, str, str, str], dict] | None = None,
    verified_inherited_out: list[dict] | None = None,
) -> Path | None:
    p = _check_regular_file(path_raw, label, errors)
    if p is None:
        return None
    actual_sha = _sha256(p)
    if not isinstance(expected_sha, str) or not HEX64.match(expected_sha) or actual_sha != expected_sha:
        errors.append(f"{label} SHA-256 mismatch: expected {expected_sha}, got {actual_sha}")
        return None
    text = p.read_text(encoding="utf-8-sig", errors="replace")
    log_errs, log_base = audit_log_text(
        text,
        label,
        role=role,
        is_game_log=is_game_log,
        mod_id=mod_id,
        primary_jar=primary_jar,
        require_done=require_done,
        require_mod_id=require_mod_id,
        require_creative=require_creative,
        phase=phase,
        baseline_table=baseline_table,
        verified_inherited_out=verified_inherited_out,
    )
    errors.extend(log_errs)
    baseline_allowed.extend(log_base)
    return p


def _check_phase_parity(phase: str, verified_inherited: list[dict], errors: list[str]) -> None:
    console_counts: dict[str, int] = {}
    game_counts: dict[str, int] = {}
    for row in verified_inherited:
        if row.get("phase") != phase:
            continue
        eid = row["id"]
        if row["logKind"] == "console":
            console_counts[eid] = console_counts.get(eid, 0) + 1
        else:
            game_counts[eid] = game_counts.get(eid, 0) + 1
    if console_counts != game_counts:
        errors.append(
            f"Phase '{phase}' console/game inherited WARN parity mismatch: console={console_counts}, game={game_counts}"
        )


def _issues_explained_by_v2(
    phase_name: str,
    issues: object,
    baseline_allowed: list[dict],
    verified_inherited: list[dict],
) -> bool:
    if not isinstance(issues, list) or not issues:
        return False
    allowed_texts = {row["text"] for row in baseline_allowed}
    allowed_texts.update(row["text"] for row in verified_inherited if row.get("phase") == phase_name)
    for item in issues:
        if not isinstance(item, str):
            return False
        m = PRE_V2_ISSUE_RE.fullmatch(item)
        if not m or m.group(1) not in allowed_texts:
            return False
    return True


def _extract_required_deps(jar_path: Path, mod_id: str) -> list[str]:
    required: list[str] = []
    try:
        with zipfile.ZipFile(jar_path, "r") as zf:
            if "META-INF/neoforge.mods.toml" not in zf.namelist():
                return []
            data = tomllib.loads(zf.read("META-INF/neoforge.mods.toml").decode("utf-8"))
    except Exception:
        return []
    deps_table = data.get("dependencies")
    if not isinstance(deps_table, dict):
        return []
    entries = deps_table.get(mod_id)
    if not isinstance(entries, list):
        return []
    for entry in entries:
        if not isinstance(entry, dict):
            continue
        dep_id = str(entry.get("modId", "")).strip()
        dep_type = str(entry.get("type", "")).strip().lower()
        mandatory = entry.get("mandatory") is True
        if dep_id and dep_id.lower() not in BUILTIN_DEPS and (dep_type == "required" or mandatory):
            if dep_id not in required:
                required.append(dep_id)
    return required


def _verify_producer_and_reuse(
    receipt_path: Path,
    receipt: dict,
    primary_payload_sha: str,
    expected_producer_jar: Path | None,
    reuse_manifest: Path | None,
    errors: list[str],
) -> None:
    if expected_producer_jar is None:
        return
    if not expected_producer_jar.is_file():
        errors.append(f"Missing expected producer JAR: {expected_producer_jar}")
        return
    expected_sha = _sha256(expected_producer_jar)
    recorded_sha = receipt.get("producerSha256")
    if recorded_sha == expected_sha:
        return
    if reuse_manifest is None:
        errors.append(
            f"Producer SHA-256 mismatch (recorded={recorded_sha}, expected={expected_sha}) "
            "and no --reuse-manifest provided"
        )
        return
    if not reuse_manifest.is_file():
        errors.append(f"Missing reuse manifest: {reuse_manifest}")
        return
    try:
        rm = json.loads(reuse_manifest.read_text(encoding="utf-8"))
    except Exception as exc:
        errors.append(f"Invalid reuse manifest JSON ({reuse_manifest}): {exc}")
        return
    if rm.get("candidateProducerSha256") != expected_sha:
        errors.append(
            f"Reuse manifest candidateProducerSha256 ({rm.get('candidateProducerSha256')}) "
            f"!= expected producer ({expected_sha})"
        )
        return
    receipt_sha = _sha256(receipt_path)
    matched = False
    for case in rm.get("cases", []):
        if not isinstance(case, dict) or case.get("reused") is not True:
            continue
        orig = case.get("originalEvidence") or {}
        cand = case.get("currentCandidate") or {}
        if (
            orig.get("strictReceiptSha256") == receipt_sha
            and orig.get("originalProducerSha256") == recorded_sha
            and orig.get("testedJarRuntimePayloadSha256") == primary_payload_sha
            and cand.get("candidateProducerSha256") == expected_sha
            and cand.get("builtJarRuntimePayloadSha256") == primary_payload_sha
            and cand.get("runtimePayloadMatch") is True
        ):
            matched = True
            break
    if not matched:
        errors.append(
            f"Reuse manifest {reuse_manifest} does not prove equivalence for receipt {receipt_path} "
            f"(receiptSha={receipt_sha}, payloadSha={primary_payload_sha})"
        )


def audit_run(
    run_dir: Path,
    *,
    expected_mod_id: str | None = None,
    expected_producer_jar: Path | None = None,
    expected_payload_sha256: str | None = None,
    candidate_built_jar: Path | None = None,
    reuse_manifest: Path | None = None,
    source_input: Path | None = None,
    baseline_proof: Path | None = None,
    require_world_content: bool = True,
) -> dict:
    errors: list[str] = []
    baseline_allowed: list[dict] = []
    verified_inherited: list[dict] = []
    run_dir = run_dir.resolve()
    receipt_path = run_dir / "strict-receipt.json"
    empty_tail = {"runtimeWarningPolicy": RUNTIME_WARNING_POLICY, "baselineProof": None, "baselineAllowed": baseline_allowed, "verifiedInherited": verified_inherited}
    if not receipt_path.is_file() or receipt_path.is_symlink():
        return {"passed": False, "errors": [f"Missing or linked strict-receipt.json: {receipt_path}"], **empty_tail}
    try:
        receipt = json.loads(receipt_path.read_text(encoding="utf-8"))
    except Exception as exc:
        return {"passed": False, "errors": [f"Invalid JSON in {receipt_path}: {exc}"], **empty_tail}
    if not isinstance(receipt, dict):
        return {"passed": False, "errors": ["strict-receipt.json must be a JSON object"], **empty_tail}

    if receipt.get("schema") != SCHEMA:
        errors.append(f"Unexpected receipt schema: {receipt.get('schema')} (expected {SCHEMA})")
    mod_id = receipt.get("modId")
    if not isinstance(mod_id, str) or not mod_id.strip():
        errors.append("Missing modId in strict-receipt.json")
        return {"passed": False, "errors": errors, **empty_tail}
    if expected_mod_id is not None and mod_id != expected_mod_id:
        errors.append(f"modId mismatch: expected {expected_mod_id}, got {mod_id}")

    is_pre_v2 = receipt.get("runtimeWarningPolicy") != RUNTIME_WARNING_POLICY

    # 1. Build & runtime payload checks
    build = receipt.get("build")
    if not isinstance(build, dict):
        errors.append("Missing build section")
        return {"passed": False, "errors": errors, **empty_tail}
    if build.get("passed") is not True or build.get("exitCode") != 0:
        errors.append(f"build failed: passed={build.get('passed')}, exitCode={build.get('exitCode')}")
    _verify_log_file(
        build.get("log"), build.get("logSha256"), "build.log", mod_id, errors, baseline_allowed,
        role="build", is_game_log=False, phase="build",
    )

    jars = build.get("jars")
    if not isinstance(jars, list) or not jars:
        errors.append("build.jars must be a non-empty list")
        return {"passed": False, "errors": errors, **empty_tail}

    artifacts_dir = (run_dir / "artifacts").resolve()
    verified_jars: list[tuple[Path, str]] = []
    for i, j in enumerate(jars):
        if not isinstance(j, dict):
            errors.append(f"build.jars[{i}] must be an object")
            continue
        jp = _check_regular_file(j.get("path"), f"build.jars[{i}].path", errors)
        if jp is None:
            continue
        if not jp.resolve().is_relative_to(artifacts_dir):
            errors.append(f"build.jars[{i}] outside artifacts/: {jp}")
        raw_sha = _sha256(jp)
        if raw_sha != j.get("sha256"):
            errors.append(f"build.jars[{i}] sha256 mismatch: expected {j.get('sha256')}, got {raw_sha}")
        try:
            pay_sha = runtime_payload(jp)
        except Exception as exc:
            errors.append(f"Invalid built JAR archive {jp}: {exc}")
            continue
        if pay_sha != j.get("runtimePayloadSha256"):
            errors.append(
                f"build.jars[{i}] runtimePayloadSha256 mismatch: "
                f"expected {j.get('runtimePayloadSha256')}, got {pay_sha}"
            )
        verified_jars.append((jp, pay_sha))

    if not verified_jars:
        return {"passed": False, "errors": errors, **empty_tail}
    primary_jar, primary_payload_sha = verified_jars[0]

    if expected_payload_sha256 is not None and primary_payload_sha != expected_payload_sha256:
        errors.append(
            f"Primary runtimePayloadSha256 mismatch: expected {expected_payload_sha256}, got {primary_payload_sha}"
        )
    if candidate_built_jar is not None:
        if not candidate_built_jar.is_file():
            errors.append(f"Missing candidate built JAR: {candidate_built_jar}")
        else:
            cand_pay = runtime_payload(candidate_built_jar)
            if cand_pay != primary_payload_sha:
                errors.append(
                    f"Candidate built JAR runtimePayloadSha256 ({cand_pay}) != tested ({primary_payload_sha})"
                )

    _verify_producer_and_reuse(
        receipt_path, receipt, primary_payload_sha, expected_producer_jar, reuse_manifest, errors
    )

    # 2. Ordered runtime dependencies & META-INF/neoforge.mods.toml completeness check
    declared_deps: list[str] = []
    dep_jars: list[Path] = []
    raw_deps = receipt.get("orderedDependencies")
    if raw_deps is not None:
        if not isinstance(raw_deps, list):
            errors.append("orderedDependencies must be a list")
        else:
            for i, dep in enumerate(raw_deps):
                if not isinstance(dep, dict):
                    errors.append(f"orderedDependencies[{i}] must be an object")
                    continue
                dep_id = dep.get("modId")
                if not isinstance(dep_id, str) or not dep_id.strip():
                    errors.append(f"orderedDependencies[{i}] missing modId")
                    continue
                if dep_id in declared_deps:
                    errors.append(f"Duplicate modId '{dep_id}' in orderedDependencies")
                declared_deps.append(dep_id)
                dp = _check_regular_file(dep.get("path"), f"orderedDependencies[{i}].path", errors)
                if dp is None:
                    continue
                if _sha256(dp) != dep.get("sha256"):
                    errors.append(f"orderedDependencies[{i}] ({dep_id}) sha256 mismatch")
                try:
                    if runtime_payload(dp) != dep.get("runtimePayloadSha256"):
                        errors.append(f"orderedDependencies[{i}] ({dep_id}) runtimePayloadSha256 mismatch")
                except Exception as exc:
                    errors.append(f"orderedDependencies[{i}] ({dep_id}) invalid archive: {exc}")
                dep_jars.append(dp)

    required_third_party = _extract_required_deps(primary_jar, mod_id)
    missing_deps = [d for d in required_third_party if d not in declared_deps]
    if missing_deps:
        errors.append(
            f"Built JAR requires undeclared runtime dependency/dependencies not in orderedDependencies: {missing_deps}"
        )

    # 2b. Load and verify baseline control proof if provided (or referenced in receipt)
    eff_proof_path = baseline_proof
    if eff_proof_path is None and isinstance(receipt.get("baselineProof"), dict) and receipt["baselineProof"].get("path"):
        eff_proof_path = Path(receipt["baselineProof"]["path"])
    scenario = receipt.get("scenario") if isinstance(receipt.get("scenario"), dict) else {}
    expected_env = {
        "minecraft": str(scenario.get("minecraft", "")),
        "loader": "neoforge",
        "loaderVersion": str(scenario.get("neoforge", "")),
        "javaMajor": scenario.get("javaMajor"),
    }
    proof_summary: dict | None = None
    baseline_table: dict[tuple[str, str, str, str, str, str], dict] = {}
    if eff_proof_path is not None:
        proof_summary, baseline_table = load_and_verify_baseline_proof(
            eff_proof_path, expected_env, [jp for jp, _ in verified_jars] + dep_jars, errors
        )
        if proof_summary and isinstance(receipt.get("baselineProof"), dict) and receipt["baselineProof"].get("sha256"):
            if proof_summary["sha256"] != receipt["baselineProof"]["sha256"]:
                errors.append(
                    f"baselineProof SHA-256 mismatch: receipt={receipt['baselineProof']['sha256']}, actual={proof_summary['sha256']}"
                )

    # 3. Environment & scenario isolation + server boot #1 / reload console & game logs
    java_home = str(receipt.get("javaHome", ""))
    if "21" not in Path(java_home).name and scenario.get("javaMajor") != 21:
        errors.append(f"Expected JDK 21 javaHome, got: {java_home!r}")

    boot1 = receipt.get("serverBoot1")
    reload_ = receipt.get("serverReload")
    if not isinstance(boot1, dict) or not isinstance(reload_, dict):
        errors.append("Missing serverBoot1 or serverReload section")
        return {"passed": False, "errors": errors, "runtimeWarningPolicy": RUNTIME_WARNING_POLICY, "baselineProof": proof_summary, "baselineAllowed": baseline_allowed, "verifiedInherited": verified_inherited}

    if boot1.get("port") == reload_.get("port"):
        errors.append(f"serverBoot1 and serverReload reused the same port: {boot1.get('port')}")
    if boot1.get("log") == reload_.get("log"):
        errors.append("serverBoot1 and serverReload reused the same log path")
    if boot1.get("gameLog") and reload_.get("gameLog") and boot1.get("gameLog") == reload_.get("gameLog"):
        errors.append("serverBoot1 and serverReload reused the same gameLog path")

    _verify_log_file(
        boot1.get("log"), boot1.get("logSha256"), "server-boot1.log", mod_id, errors, baseline_allowed,
        role="server", is_game_log=False, primary_jar=primary_jar, require_done=True, require_mod_id=True,
        phase="serverBoot1", baseline_table=baseline_table, verified_inherited_out=verified_inherited,
    )
    _verify_log_file(
        boot1.get("gameLog"), boot1.get("gameLogSha256"), "server-boot1-latest.log", mod_id, errors, baseline_allowed,
        role="server", is_game_log=True, primary_jar=primary_jar, require_done=True, require_mod_id=True,
        phase="serverBoot1", baseline_table=baseline_table, verified_inherited_out=verified_inherited,
    )
    _check_phase_parity("serverBoot1", verified_inherited, errors)

    _verify_log_file(
        reload_.get("log"), reload_.get("logSha256"), "server-reload.log", mod_id, errors, baseline_allowed,
        role="server", is_game_log=False, primary_jar=primary_jar, require_done=True, require_mod_id=True,
        phase="serverReload", baseline_table=baseline_table, verified_inherited_out=verified_inherited,
    )
    _verify_log_file(
        reload_.get("gameLog"), reload_.get("gameLogSha256"), "server-reload-latest.log", mod_id, errors, baseline_allowed,
        role="server", is_game_log=True, primary_jar=primary_jar, require_done=True, require_mod_id=True,
        phase="serverReload", baseline_table=baseline_table, verified_inherited_out=verified_inherited,
    )
    _check_phase_parity("serverReload", verified_inherited, errors)

    for label, sec in (("serverBoot1", boot1), ("serverReload", reload_)):
        exec_ok = sec.get("reachedDone") is True and sec.get("worldSaved") is True and sec.get("exitCode") == 0
        if not exec_ok or (sec.get("passed") is not True and not (is_pre_v2 and proof_summary is not None and _issues_explained_by_v2(label, sec.get("issues"), baseline_allowed, verified_inherited))):
            errors.append(
                f"{label} incomplete: passed={sec.get('passed')}, reachedDone={sec.get('reachedDone')}, "
                f"worldSaved={sec.get('worldSaved')}, exitCode={sec.get('exitCode')}"
            )

    # Optional GameTest lane (when present in receipt, both console & game logs are audited strictly!)
    gt = receipt.get("gameTest")
    if isinstance(gt, dict):
        if gt.get("passed") is not True or gt.get("exitCode") != 0:
            errors.append(f"gameTest incomplete: passed={gt.get('passed')}, exitCode={gt.get('exitCode')}")
        _verify_log_file(
            gt.get("consoleLog"), gt.get("consoleLogSha256"), "gametest-console.log", mod_id, errors, baseline_allowed,
            role="gametest", is_game_log=False, primary_jar=primary_jar, require_mod_id=True,
            phase="gameTest", baseline_table=baseline_table, verified_inherited_out=verified_inherited,
        )
        _verify_log_file(
            gt.get("gameLog"), gt.get("gameLogSha256"), "gametest-latest.log", mod_id, errors, baseline_allowed,
            role="gametest", is_game_log=True, primary_jar=primary_jar, require_mod_id=True,
            phase="gameTest", baseline_table=baseline_table, verified_inherited_out=verified_inherited,
        )
        _check_phase_parity("gameTest", verified_inherited, errors)

    # 4. Client world, raw logs, creative tab browse & full dimension/world-content replay
    cw = receipt.get("clientWorld")
    if not isinstance(cw, dict):
        errors.append("Missing clientWorld section")
        return {"passed": False, "errors": errors, "runtimeWarningPolicy": RUNTIME_WARNING_POLICY, "baselineProof": proof_summary, "baselineAllowed": baseline_allowed, "verifiedInherited": verified_inherited}
    if cw.get("consoleLog") == cw.get("gameLog"):
        errors.append("clientWorld consoleLog and gameLog must be distinct files")

    console_log = _verify_log_file(
        cw.get("consoleLog"), cw.get("consoleLogSha256"), "client-world-console.log", mod_id, errors, baseline_allowed,
        role="client", is_game_log=False, primary_jar=primary_jar, require_creative=True, require_mod_id=True,
        phase="clientWorld", baseline_table=baseline_table, verified_inherited_out=verified_inherited,
    )
    game_log = _verify_log_file(
        cw.get("gameLog"), cw.get("gameLogSha256"), "client-world-latest.log", mod_id, errors, baseline_allowed,
        role="client", is_game_log=True, primary_jar=primary_jar, require_mod_id=True,
        phase="clientWorld", baseline_table=baseline_table, verified_inherited_out=verified_inherited,
    )
    _check_phase_parity("clientWorld", verified_inherited, errors)

    cw_exec_ok = (
        cw.get("timedOut") is False
        and cw.get("exitCode") == 0
        and cw.get("creativeBrowsePassed") is True
        and cw.get("dimensionVerifierPassed") is True
    )
    if not cw_exec_ok or (cw.get("passed") is not True and not (is_pre_v2 and proof_summary is not None and _issues_explained_by_v2("clientWorld", cw.get("issues"), baseline_allowed, verified_inherited))):
        errors.append(
            f"clientWorld incomplete: passed={cw.get('passed')}, timedOut={cw.get('timedOut')}, "
            f"exitCode={cw.get('exitCode')}, creative={cw.get('creativeBrowsePassed')}, "
            f"dimVerify={cw.get('dimensionVerifierPassed')}"
        )

    dim_ref = cw.get("dimensionReceipt")
    if not isinstance(dim_ref, dict):
        errors.append("Missing clientWorld.dimensionReceipt")
        return {"passed": False, "errors": errors, "runtimeWarningPolicy": RUNTIME_WARNING_POLICY, "baselineProof": proof_summary, "baselineAllowed": baseline_allowed, "verifiedInherited": verified_inherited}
    dim_path = _check_regular_file(dim_ref.get("path"), "dimension-receipt.json", errors)
    if dim_path is not None:
        actual_dim_sha = _sha256(dim_path)
        if actual_dim_sha != dim_ref.get("sha256"):
            errors.append(f"dimension-receipt.json SHA-256 mismatch: expected {dim_ref.get('sha256')}, got {actual_dim_sha}")
        else:
            try:
                dim_data = json.loads(dim_path.read_text(encoding="utf-8-sig"))
            except Exception as exc:
                errors.append(f"Invalid dimension-receipt.json: {exc}")
                dim_data = None
            if isinstance(dim_data, dict):
                if dim_data.get("passed") is not True:
                    errors.append("dimension-receipt.json passed != true")
                rt = dim_data.get("runtime") or {}
                wc = dim_data.get("worldContent") or {}
                if rt.get("schema") != "modporter.dimension-visits.v1":
                    errors.append(f"Unexpected dimension runtime schema: {rt.get('schema')}")
                if require_world_content:
                    if wc.get("schema") != "modporter.world-content.v1":
                        errors.append(f"Unexpected worldContent schema: {wc.get('schema')}")
                    if wc.get("namespace") != mod_id or wc.get("restored") is not True:
                        errors.append(f"worldContent mismatch: namespace={wc.get('namespace')}, restored={wc.get('restored')}")
                if console_log is not None and game_log is not None:
                    inputs = [primary_jar]
                    if source_input is not None:
                        inputs.insert(0, source_input.resolve(strict=True))
                    try:
                        replayed = dim_gate.verify([console_log, game_log], inputs, namespace=mod_id)
                        if replayed.get("runtime") != rt:
                            errors.append("Replayed dimension runtime disagrees with dimension-receipt.json")
                        if replayed.get("worldContent") != wc:
                            errors.append("Replayed worldContent disagrees with dimension-receipt.json")
                        if replayed.get("expectedDimensions") != dim_data.get("expectedDimensions"):
                            errors.append("Replayed expectedDimensions disagrees with dimension-receipt.json")
                    except Exception as exc:
                        errors.append(f"Raw log dimension/world-content replay failed: {exc}")

    if receipt.get("passed") is not True and not (is_pre_v2 and proof_summary is not None and len(errors) == 0):
        if "strict-receipt.json passed != true" not in errors:
            errors.append("strict-receipt.json passed != true")

    return {
        "passed": len(errors) == 0,
        "runtimeWarningPolicy": RUNTIME_WARNING_POLICY,
        "baselineProof": proof_summary,
        "errors": errors,
        "baselineAllowed": baseline_allowed,
        "verifiedInherited": verified_inherited,
    }


def verify_run(
    run_dir: Path,
    *,
    expected_mod_id: str | None = None,
    expected_producer_jar: Path | None = None,
    expected_payload_sha256: str | None = None,
    candidate_built_jar: Path | None = None,
    reuse_manifest: Path | None = None,
    source_input: Path | None = None,
    baseline_proof: Path | None = None,
    require_world_content: bool = True,
) -> tuple[bool, list[str]]:
    res = audit_run(
        run_dir,
        expected_mod_id=expected_mod_id,
        expected_producer_jar=expected_producer_jar,
        expected_payload_sha256=expected_payload_sha256,
        candidate_built_jar=candidate_built_jar,
        reuse_manifest=reuse_manifest,
        source_input=source_input,
        baseline_proof=baseline_proof,
        require_world_content=require_world_content,
    )
    return res["passed"], res["errors"]


def verify_cached_reuse(
    previous_key: str,
    current_key: str,
    run_dir: Path,
    expected_receipt_sha256: str,
    **kwargs,
) -> tuple[bool, list[str]]:
    """Fail-closed reuse check: delegates to `strict_artifacts.verify_reuse` with full strict log audit."""
    receipt_path = run_dir.resolve() / "strict-receipt.json"
    errors_box: list[str] = []

    def _read() -> bool:
        ok, errs = verify_run(run_dir, **kwargs)
        errors_box.extend(errs)
        return ok

    try:
        res = verify_reuse(previous_key, current_key, receipt_path, expected_receipt_sha256, _read)
    except ValueError as exc:
        return False, errors_box or [str(exc)]
    if res is None:
        return False, ["Cache key mismatch or receipt missing/changed"]
    return True, []


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-dir", type=Path, required=True)
    parser.add_argument("--mod-id", default=None)
    parser.add_argument("--expected-producer-jar", type=Path, default=None)
    parser.add_argument("--expected-payload-sha256", default=None)
    parser.add_argument("--candidate-built-jar", type=Path, default=None)
    parser.add_argument("--reuse-manifest", type=Path, default=None)
    parser.add_argument("--source-input", type=Path, default=None)
    parser.add_argument("--baseline-proof", type=Path, default=None)
    parser.add_argument("--json", action="store_true", help="Emit full JSON audit including baselineAllowed and verifiedInherited lines")
    args = parser.parse_args(argv)
    res = audit_run(
        args.run_dir,
        expected_mod_id=args.mod_id,
        expected_producer_jar=args.expected_producer_jar,
        expected_payload_sha256=args.expected_payload_sha256,
        candidate_built_jar=args.candidate_built_jar,
        reuse_manifest=args.reuse_manifest,
        source_input=args.source_input,
        baseline_proof=args.baseline_proof,
    )
    if args.json:
        print(json.dumps(res, indent=2))
    if not res["passed"]:
        if not args.json:
            for err in res["errors"]:
                print(f"FAIL: {err}", file=sys.stderr)
        return 1
    if not args.json:
        print(
            f"Hop 1 strict verification passed ({len(res['baselineAllowed'])} env baseline, "
            f"{len(res['verifiedInherited'])} verified inherited WARN lines): {args.run_dir}"
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
