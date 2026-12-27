"""Strict structured server-log auditor for fabric-26.2-to-fabric-26.1.2.

Enforces exact 6-tuple diagnostic matching with strict per-entry maxCount budgets:
    (log_kind, phase, level, norm_thread, logger, exact_norm_message) -> maxCount

Design invariants (verified-upstream-and-vanilla.v3):
1. Console logs ("console") and game logs ("game") are audited independently.
2. Boot #1 ("boot1") and Boot #2 ("boot2") have independent per-phase budgets —
   a first-boot-only upstream error (e.g. creating a default config once on boot1)
   has maxCount=1 on boot1 and maxCount=0 on boot2.
3. Every exempt diagnostic consumes 1 from its exact maxCount budget; duplicate
   occurrences exceeding maxCount are immediately flagged as blocking diagnostics.
4. Offline-mode environment warnings require EXACT match on ALL of:
   level == "WARN", thread == "Server thread", logger == "",
   full message == one of the 4 exact vanilla offline-mode strings (NO prefix/suffix
   or substring matching), and count <= 1 per boot per log.
5. FATAL and SEVERE lines are ALWAYS blocking (never auto-exempted).
6. Bare/unstructured ERROR/FATAL/SEVERE/WARN lines, uncaught exceptions, stack-trace
   roots ("Caused by:", "*Exception:", "*Error:"), and unknown bracketed levels
   (e.g. "[main/SEVERE]: ...") are ALWAYS blocking.
"""
from __future__ import annotations

from collections import Counter
from dataclasses import dataclass
from pathlib import Path
import re
from typing import Iterable, Mapping

ENV_OFFLINE_EXACT_MESSAGES: frozenset[str] = frozenset({
    "**** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!",
    "The server will make no attempt to authenticate usernames. Beware.",
    "While this makes the game possible to play without internet access, it also opens up the ability for hackers to connect with any username they choose.",
    'To change this, set "online-mode" to "true" in the server.properties file.',
})

# Matches strict colon-delimited Log4j2 Minecraft/Fabric lines with optional leading timestamp:
#   [12:34:56] [Server thread/WARN]: msg
#   [12:34:56] [main/WARN] (ModLogger): msg
#   [main/WARN] [Fake/]: msg
#   [main/SEVERE]: missing texture
_TS_TOKEN = r"(?:\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})?|\d{2}:\d{2}:\d{2}(?:\.\d+)?)"
_OPT_LEADING_TS = rf"(?:(?:\[{_TS_TOKEN}\]|{_TS_TOKEN})\s+)?"

_STRUCTURED_LINE_RE = re.compile(
    rf"^{_OPT_LEADING_TS}"
    r"\[(?P<thread>[^/\]]+)/(?P<level>TRACE|DEBUG|INFO|WARN|ERROR|FATAL|SEVERE)\]"
    r"(?:\s+\((?P<paren_logger>[^)]*)\)|\s+\[(?P<bracket_logger>[^\]]*)\])?"
    r":\s?(?P<msg>.*)$"
)

# Catches colon-less, level-only, and mixed/lowercase bracketed severity prefixes:
#   [12:00:01] [ERROR] missing texture
#   [12:00:02] [main/FATAL] missing model
#   [12:00:01] [main/error]: missing model
#   [warn] bad config
_BRACKETED_SEVERITY_FALLBACK_RE = re.compile(
    rf"^{_OPT_LEADING_TS}"
    r"\[(?:(?P<thread>[^/\]]+)/)?(?P<level>FATAL|SEVERE|ERROR|WARN|WARNING|CRITICAL|ALERT|EMERG)\]"
    r"(?:\s+\([^)]*\)|\s+\[[^\]]*\])?"
    r"(?:\s*:|\s+|$)(?P<msg>.*)$",
    re.IGNORECASE,
)

# Catches unknown bracketed Log4j2-like levels (e.g. [12:00:01] [main/CRIT]: ...)
_UNKNOWN_BRACKETED_LEVEL_RE = re.compile(
    rf"^{_OPT_LEADING_TS}"
    r"\[(?P<thread>[^/\]]+)/(?P<level>[A-Za-z]+)\]"
    r"(?:\s+\([^)]*\)|\s+\[[^\]]*\])?"
    r"(?:\s*:|\s+|$)"
)

# Matches an explicit leading bracketed or bare wall-clock / ISO-8601 timestamp prefix
_LEADING_TIMESTAMP_RE = re.compile(rf"^(?:\[{_TS_TOKEN}\]|{_TS_TOKEN})\s+")

# Matches unbracketed `<thread> <LEVEL>` prefix ONLY immediately following an explicit timestamp:
#   2026-12-26T04:00:00Z main WARN missing model
#   12:00:07 main ERROR missing model
# Strictly checks the level slot right after <thread> (never searches message body!).
_TS_THREAD_SEVERITY_RE = re.compile(
    r"^(?P<thread>[A-Za-z0-9_.\-/]+)\s+(?P<level>FATAL|SEVERE|CRITICAL|ERROR|WARN|WARNING)(?:\b|[:\]/])",
    re.IGNORECASE,
)

_DONE_MSG_RE = re.compile(r'^Done \([^)]+\)! For help, type "help"$')

# Bare/unstructured diagnostic line detectors (applied after optional [HH:MM:SS] strip)
_BARE_FATAL_OR_SEVERE_RE = re.compile(
    r"^(?:FATAL|SEVERE|CRITICAL)(?:\b|[:\]/])", re.IGNORECASE
)
_BARE_ERROR_PREFIX_RE = re.compile(r"^ERROR(?:\b|[:\]/])", re.IGNORECASE)
_BARE_EXCEPTION_RE = re.compile(
    r"^(?:"
    r"Caused by:|"
    r"Exception in thread\s+|"
    r"(?:[a-zA-Z_$][a-zA-Z0-9_$]*\.)+[A-Za-z_$][A-Za-z0-9_$]*(?:Error|Exception)(?::|\s|$)|"
    r"[A-Z][A-Za-z0-9_]*(?:Error|Exception):|"
    r"net\.fabricmc\.loader\.impl\.FormattedException:"
    r")"
)
_BARE_WARN_RE = re.compile(r"^(?:WARN|WARNING)(?:\b|[:\]/])", re.IGNORECASE)

DiagnosticKey = tuple[str, str, str, str, str, str]
# (log_kind, phase, level, norm_thread, logger, exact_norm_message)


@dataclass(frozen=True)
class BudgetEntry:
    log_kind: str
    phase: str
    level: str
    thread: str
    logger: str
    message: str
    max_count: int = 1

    def key(self) -> DiagnosticKey:
        return (
            self.log_kind,
            self.phase,
            self.level,
            normalize_thread(self.thread),
            self.logger,
            self.message,
        )


def normalize_thread(thread: str) -> str:
    return re.sub(r"ForkJoinPool-\d+-worker-\d+", "ForkJoinPool-1-worker-N", thread.strip())


def normalize_message(msg: str, run_dir: Path | str | None = None, home_dir: Path | str | None = None) -> str:
    s = msg.rstrip("\r\n")
    if run_dir is not None:
        rd = str(run_dir)
        s = s.replace(rd, "<RUN_DIR>")
        try:
            rd_res = str(Path(run_dir).resolve())
            s = s.replace(rd_res, "<RUN_DIR>")
        except Exception:
            pass
    if home_dir is not None:
        hd = str(home_dir)
        s = s.replace(hd, "<home>")
        try:
            hd_res = str(Path(home_dir).resolve())
            s = s.replace(hd_res, "<home>")
        except Exception:
            pass
    s = re.sub(r"26\.(?:1\.2|2)", "<MC_VER>", s)
    return s


def scrub_display_line(raw: str, run_dir: Path | str | None = None, home_dir: Path | str | None = None) -> str:
    s = raw.rstrip("\r\n")
    if run_dir is not None:
        s = s.replace(str(run_dir), "<RUN_DIR>")
        try:
            s = s.replace(str(Path(run_dir).resolve()), "<RUN_DIR>")
        except Exception:
            pass
    if home_dir is not None:
        s = s.replace(str(home_dir), "<home>")
        try:
            s = s.replace(str(Path(home_dir).resolve()), "<home>")
        except Exception:
            pass
    return s


def parse_structured_line(line: str) -> tuple[str, str, str, str] | None:
    """Return (thread, level, logger, message) if line matches structured Log4j2 format."""
    m = _STRUCTURED_LINE_RE.match(line.rstrip("\r\n"))
    if not m:
        return None
    thread = m.group("thread")
    level = m.group("level")
    logger = m.group("paren_logger")
    if logger is None:
        logger = m.group("bracket_logger")
    if logger is None:
        logger = ""
    msg = m.group("msg")
    return thread, level, logger, msg


def budgets_from_entries(entries: Iterable[BudgetEntry]) -> dict[DiagnosticKey, int]:
    out: dict[DiagnosticKey, int] = {}
    for e in entries:
        if e.max_count < 0:
            raise ValueError(f"Negative max_count for {e}")
        k = e.key()
        out[k] = out.get(k, 0) + e.max_count
    return out


def extract_upstream_control_budgets(
    logs: Mapping[tuple[str, str], str],
    run_dir: Path | str | None = None,
    home_dir: Path | str | None = None,
    *,
    allow_errors: bool = True,
    include_unstructured_warns: bool = False,
) -> dict[DiagnosticKey, int]:
    """Extract exact per-(log_kind, phase, level, thread, logger, message) maxCount budgets
    from unmodified upstream or clean vanilla baseline control logs.

    Args:
        logs: mapping of (log_kind, phase) -> raw log text, e.g.
              {("console", "boot1"): ..., ("game", "boot1"): ...,
               ("console", "boot2"): ..., ("game", "boot2"): ...}
        allow_errors: whether verified upstream ERROR lines (NOT FATAL/SEVERE) are captured.
        include_unstructured_warns: whether exact bare WARNING lines emitted by the clean
              vanilla target JVM/runtime baseline (e.g. JDK 25 JNA/JOML stderr warnings)
              are captured with exact per-phase maxCount.
    """
    counts: Counter[DiagnosticKey] = Counter()
    for (log_kind, phase), text in logs.items():
        for raw in text.splitlines():
            parsed = parse_structured_line(raw)
            if parsed is None:
                if include_unstructured_warns:
                    stripped = raw.strip()
                    if (
                        stripped
                        and _BARE_WARN_RE.match(stripped)
                        and not _BARE_FATAL_OR_SEVERE_RE.match(stripped)
                        and not _BARE_ERROR_PREFIX_RE.match(stripped)
                        and not _BARE_EXCEPTION_RE.match(stripped)
                    ):
                        key: DiagnosticKey = (
                            log_kind,
                            phase,
                            "UNSTRUCTURED_WARN",
                            "",
                            "",
                            normalize_message(stripped, run_dir, home_dir),
                        )
                        counts[key] += 1
                continue
            thread, level, logger, msg = parsed
            if level == "WARN":
                if thread == "Server thread" and logger == "" and msg in ENV_OFFLINE_EXACT_MESSAGES:
                    continue
                key = (log_kind, phase, "WARN", normalize_thread(thread), logger, normalize_message(msg, run_dir, home_dir))
                counts[key] += 1
            elif level == "ERROR" and allow_errors:
                key = (log_kind, phase, "ERROR", normalize_thread(thread), logger, normalize_message(msg, run_dir, home_dir))
                counts[key] += 1
    return dict(counts)


def merge_budgets(*budget_maps: Mapping[DiagnosticKey, int]) -> dict[DiagnosticKey, int]:
    """Merge independent budget maps (taking maxCount sum per exact key)."""
    out: dict[DiagnosticKey, int] = {}
    for bm in budget_maps:
        for k, v in bm.items():
            out[k] = out.get(k, 0) + v
    return out


def format_key_for_report(key: DiagnosticKey) -> dict[str, str]:
    log_kind, phase, level, thread, logger, msg = key
    return {
        "logKind": log_kind,
        "phase": phase,
        "level": level,
        "thread": thread,
        "logger": logger,
        "message": msg,
    }


def audit_server_log(
    text: str,
    run_dir: Path | str | None,
    *,
    log_kind: str,
    phase: str,
    allowed_budgets: Mapping[DiagnosticKey, int] | None = None,
    home_dir: Path | str | None = None,
) -> dict:
    """Strictly audit a single server log (console or game) for one boot phase.

    Every diagnostic is checked against exact (log_kind, phase, level, norm_thread,
    logger, exact_norm_message) with per-entry maxCount consumption.
    """
    if log_kind not in ("console", "game"):
        raise ValueError(f"Invalid log_kind: {log_kind!r}")
    if phase not in ("boot1", "boot2"):
        raise ValueError(f"Invalid phase: {phase!r}")

    budgets = dict(allowed_budgets or {})
    consumed: Counter[DiagnosticKey] = Counter()
    env_offline_consumed: Counter[str] = Counter()

    done_seen = False
    fatals: list[str] = []
    errors: list[str] = []
    exempt_errors: list[str] = []
    exempt_warns: list[str] = []
    blocking_warns: list[str] = []
    observed_warn_counts: Counter[DiagnosticKey] = Counter()
    observed_error_counts: Counter[DiagnosticKey] = Counter()

    for idx, raw in enumerate(text.splitlines(), 1):
        display = scrub_display_line(raw, run_dir, home_dir)
        parsed = parse_structured_line(raw)
        if parsed is not None:
            thread, level, logger, msg = parsed
            norm_thread = normalize_thread(thread)
            norm_msg = normalize_message(msg, run_dir, home_dir)

            if level == "INFO":
                if thread == "Server thread" and logger == "" and _DONE_MSG_RE.match(msg):
                    done_seen = True
                continue
            if level in ("TRACE", "DEBUG"):
                continue

            if level == "FATAL":
                fatals.append(f"L{idx}: {display}")
                continue

            if level == "SEVERE":
                errors.append(f"L{idx} [severe]: {display}")
                continue

            if level == "ERROR":
                key: DiagnosticKey = (log_kind, phase, "ERROR", norm_thread, logger, norm_msg)
                observed_error_counts[key] += 1
                consumed[key] += 1
                max_allowed = budgets.get(key, 0)
                if max_allowed > 0 and consumed[key] <= max_allowed:
                    exempt_errors.append(
                        f"L{idx} [verified-upstream-control {consumed[key]}/{max_allowed}]: {display}"
                    )
                else:
                    reason = (
                        f"exceeded-budget {consumed[key]}/{max_allowed}"
                        if max_allowed > 0
                        else "unapproved-error"
                    )
                    errors.append(f"L{idx} [{reason}]: {display}")
                continue

            if level == "WARN":
                if (
                    thread == "Server thread"
                    and logger == ""
                    and msg in ENV_OFFLINE_EXACT_MESSAGES
                ):
                    env_offline_consumed[msg] += 1
                    if env_offline_consumed[msg] <= 1:
                        exempt_warns.append(f"L{idx} [env-offline-mode 1/1]: {display}")
                    else:
                        blocking_warns.append(
                            f"L{idx} [env-offline-mode-duplicate {env_offline_consumed[msg]}/1]: {display}"
                        )
                    continue

                key = (log_kind, phase, "WARN", norm_thread, logger, norm_msg)
                observed_warn_counts[key] += 1
                consumed[key] += 1
                max_allowed = budgets.get(key, 0)
                if max_allowed > 0 and consumed[key] <= max_allowed:
                    exempt_warns.append(
                        f"L{idx} [verified-upstream-control {consumed[key]}/{max_allowed}]: {display}"
                    )
                else:
                    reason = (
                        f"exceeded-budget {consumed[key]}/{max_allowed}"
                        if max_allowed > 0
                        else "unapproved-warn"
                    )
                    blocking_warns.append(f"L{idx} [{reason}]: {display}")
                continue

            # Unknown structured level (e.g. CRITICAL, ALERT, etc.) -> fail closed!
            errors.append(f"L{idx} [unknown-level/{level}]: {display}")
            continue

        # Fallback bracketed / colon-less / level-only / lowercase severity prefixes
        stripped = raw.strip()
        if not stripped:
            continue

        bm = _BRACKETED_SEVERITY_FALLBACK_RE.match(stripped)
        if bm is not None:
            lvl = bm.group("level").upper()
            if lvl in ("FATAL", "CRITICAL", "ALERT", "EMERG"):
                fatals.append(f"L{idx} [bracketed-{lvl.lower()}]: {display}")
            elif lvl in ("SEVERE", "ERROR"):
                errors.append(f"L{idx} [bracketed-{lvl.lower()}]: {display}")
            else:
                blocking_warns.append(f"L{idx} [bracketed-{lvl.lower()}]: {display}")
            continue

        um = _UNKNOWN_BRACKETED_LEVEL_RE.match(stripped)
        if um is not None:
            lvl = um.group("level").upper()
            if lvl not in ("TRACE", "DEBUG", "INFO"):
                errors.append(f"L{idx} [unknown-level/{lvl}]: {display}")
                continue

        # Bare/unstructured diagnostic line checks (after optional leading timestamp strip)
        ts_match = _LEADING_TIMESTAMP_RE.match(stripped)
        bare_body = stripped[ts_match.end():] if ts_match is not None else stripped
        if _BARE_FATAL_OR_SEVERE_RE.match(bare_body):
            fatals.append(f"L{idx} [unstructured-fatal-or-severe]: {display}")
        elif _BARE_ERROR_PREFIX_RE.match(bare_body) or _BARE_EXCEPTION_RE.match(bare_body):
            errors.append(f"L{idx} [unstructured-error]: {display}")
        elif _BARE_WARN_RE.match(bare_body):
            ukey: DiagnosticKey = (
                log_kind,
                phase,
                "UNSTRUCTURED_WARN",
                "",
                "",
                normalize_message(stripped, run_dir, home_dir),
            )
            observed_warn_counts[ukey] += 1
            consumed[ukey] += 1
            max_allowed = budgets.get(ukey, 0)
            if max_allowed > 0 and consumed[ukey] <= max_allowed:
                exempt_warns.append(
                    f"L{idx} [verified-vanilla-baseline {consumed[ukey]}/{max_allowed}]: {display}"
                )
            else:
                reason = (
                    f"unstructured-warn-exceeded {consumed[ukey]}/{max_allowed}"
                    if max_allowed > 0
                    else "unstructured-warn"
                )
                blocking_warns.append(f"L{idx} [{reason}]: {display}")
        elif ts_match is not None:
            tm = _TS_THREAD_SEVERITY_RE.match(bare_body)
            if tm is not None:
                lvl = tm.group("level").upper()
                if lvl in ("FATAL", "CRITICAL"):
                    fatals.append(f"L{idx} [ts-thread-{lvl.lower()}]: {display}")
                elif lvl in ("SEVERE", "ERROR"):
                    errors.append(f"L{idx} [ts-thread-{lvl.lower()}]: {display}")
                else:
                    blocking_warns.append(f"L{idx} [ts-thread-{lvl.lower()}]: {display}")

    return {
        "schema": "verified-upstream-and-vanilla.v3",
        "logKind": log_kind,
        "phase": phase,
        "doneSeen": done_seen,
        "fatals": fatals,
        "errors": errors,
        "exemptErrors": exempt_errors,
        "warnCount": len(exempt_warns) + len(blocking_warns),
        "exemptWarns": exempt_warns,
        "blockingWarns": blocking_warns,
        "observedWarnCounts": [
            {**format_key_for_report(k), "count": c}
            for k, c in sorted(observed_warn_counts.items())
        ],
        "observedErrorCounts": [
            {**format_key_for_report(k), "count": c}
            for k, c in sorted(observed_error_counts.items())
        ],
    }
