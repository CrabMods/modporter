"""Hardened verification gates for fabric-26.2-to-fabric-26.1.2 Linux fleet runs.

Enforces strict fail-closed verification invariants:
1. Manifest validation: every declared candidate entry must be well-formed and present on disk
   (no silent `continue` skipping missing/invalid entries).
2. Vanilla control gate: never derive warning budgets from a FAILED control; validate that a
   clean target control emitted zero errors/fatals/unexpected structured warnings and only
   exact known JDK 25 baseline stderr warnings before approving its baseline budgets.
3. Exact refusal verification: nonzero exit + error count alone NEVER proves a valid refusal;
   requires exact structured ModPorter route rule ID + standardized refusal category tag AND
   full-tree path+SHA-256 byte-for-byte zero-write disk proof (catches any added, deleted,
   or mutated file anywhere in the directory tree).
4. Build-failure classification: missing gradle-wrapper.jar (`Unable to access jarfile`) or
   invalid JDK environment (`Java home supplied is invalid`, etc.) MUST classify as
   `input_or_env_blocked`, NEVER `upstreamVerifiedBroken` (which requires reaching compilation).
5. Final gate: NEVER returns exit 0 with 0 server passes, 0 refusals, 0 Xvfb pre-checks,
   failed control (even when `exitCode == 0` and `passed == False`), any port failure, or
   any unverified refusal/missing entry.
"""
from __future__ import annotations

from collections import Counter
import hashlib
import io
import json
from pathlib import Path
import re
import tarfile
from typing import Any, Mapping, Sequence
import zipfile

import log_audit as la

STANDARD_REFUSAL_CATEGORIES: frozenset[str] = frozenset({
    "MISSING_SOURCE_SDK",
    "MISSING_TARGET_SDK",
    "NON_LOSSLESS_FEATURE",
    "EVALUATION_ORDER_UNSAFE",
    "AMBIGUOUS_OWNERSHIP",
    "UNSUPPORTED_LOADER",
})

_STRUCTURED_REFUSAL_RE = re.compile(
    r"\[(?P<rule>fabric-26\.2-to-fabric-26\.1\.2\.[a-z0-9_.-]+)\]\s+\[(?P<cat>[A-Z0-9_]+)\]"
)
_REFUSAL_PATH_RE = re.compile(r"^\s*-\s*<project>/(?P<rel>[^:\s]+):\d+\s+\[")
_REPORT_TOTAL_ERRORS_RE = re.compile(r"^\*\*Total errors\*\*:\s*(\d+)\s*$", re.MULTILINE)
_REPORT_TOTAL_CHANGES_RE = re.compile(r"^\*\*Total changes\*\*:\s*(\d+)\s*$", re.MULTILINE)
_SHA256_RE = re.compile(r"^[0-9a-f]{64}$")

# Exact JDK 25 stderr baseline warnings emitted by unmodified Fabric 26.1.2 (JNA + JOML)
_KNOWN_VANILLA_JDK25_STDERR_PREFIXES: tuple[str, ...] = (
    "WARNING: A restricted method in java.lang.System has been called",
    "WARNING: java.lang.System::load has been called by com.sun.jna.Native in an unnamed module (file:<RUN_DIR>/libraries/net/java/dev/jna/jna/",
    "WARNING: Use --enable-native-access=ALL-UNNAMED to avoid a warning for callers in this module",
    "WARNING: Restricted methods will be blocked in a future release unless native access is enabled",
    "WARNING: A terminally deprecated method in sun.misc.Unsafe has been called",
    "WARNING: sun.misc.Unsafe::objectFieldOffset has been called by org.joml.MemUtil$MemUtilUnsafe (file:<RUN_DIR>/libraries/org/joml/joml/",
    "WARNING: Please consider reporting this to the maintainers of class org.joml.MemUtil$MemUtilUnsafe",
    "WARNING: sun.misc.Unsafe::objectFieldOffset will be removed in a future release",
)

# Input/environment blockers that prevent Gradle from even reaching compilation
_INPUT_OR_ENV_BLOCK_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("missing_gradle_wrapper_jar", re.compile(r"Unable to access jarfile .*gradle-wrapper\.jar", re.IGNORECASE)),
    ("missing_gradlew_script", re.compile(r"gradlew:\s+No such file or directory", re.IGNORECASE)),
    ("invalid_java_home", re.compile(r"Java home supplied is invalid|JAVA_HOME is set to an invalid directory|JAVA_HOME is not set", re.IGNORECASE)),
    ("missing_java_toolchain", re.compile(r"Cannot find a Java installation|No matching toolchains found", re.IGNORECASE)),
    ("network_or_repo_unreachable", re.compile(r"UnknownHostException|Could not GET https?://|Connection timed out", re.IGNORECASE)),
)

# Positive indicators that Gradle actually reached Java/Kotlin compilation
_COMPILATION_FAILURE_PATTERNS: tuple[re.Pattern[str], ...] = (
    re.compile(r"> Task :[A-Za-z0-9_:]*compile[A-Za-z0-9_]* FAILED"),
    re.compile(r"\.java:\d+:\s+error:"),
    re.compile(r"Compilation failed; see the compiler"),
)


class ManifestValidationError(ValueError):
    """Raised when a verification manifest contains missing or malformed entries."""


class ControlGateError(RuntimeError):
    """Raised when attempting to derive warning budgets from a failed control run."""


def validate_manifest_entries(entries: Any, mods_root: Path) -> list[dict[str, Any]]:
    """Fail loudly if the candidate manifest is empty, malformed, or references missing dirs."""
    if not isinstance(entries, list) or not entries:
        raise ManifestValidationError("Manifest must be a non-empty list of mod entries")
    seen_labels: set[str] = set()
    validated: list[dict[str, Any]] = []
    for idx, entry in enumerate(entries):
        if not isinstance(entry, dict):
            raise ManifestValidationError(f"Manifest entry #{idx} is not a dict")
        label = entry.get("label")
        if not isinstance(label, str) or not label.strip():
            raise ManifestValidationError(f"Manifest entry #{idx} has missing/empty label")
        if label in seen_labels:
            raise ManifestValidationError(f"Duplicate manifest label: {label}")
        seen_labels.add(label)
        mod_dir = mods_root / label
        if not mod_dir.is_dir():
            raise ManifestValidationError(f"Manifest entry '{label}' directory does not exist: {mod_dir}")
        validated.append(entry)
    return validated


def snapshot_directory_tree(
    root: Path,
    *,
    ignore_top_dirs: frozenset[str] = frozenset(),
) -> dict[str, tuple[str, str]]:
    """Return deterministic full-tree snapshot mapping relative POSIX path -> (kind, digest/target).

    Records EVERY regular file (SHA-256 of raw bytes) and symlink (link target) so any
    mutation, addition, or deletion anywhere in the tree is detected.
    """
    if not root.is_dir():
        raise FileNotFoundError(f"Cannot snapshot non-directory: {root}")
    snap: dict[str, tuple[str, str]] = {}
    for p in sorted(root.rglob("*")):
        rel = p.relative_to(root)
        if ignore_top_dirs and rel.parts[0] in ignore_top_dirs:
            continue
        rel_posix = rel.as_posix()
        if p.is_symlink():
            snap[rel_posix] = ("symlink", str(p.readlink()))
        elif p.is_file():
            h = hashlib.sha256()
            with p.open("rb") as f:
                for chunk in iter(lambda: f.read(65536), b""):
                    h.update(chunk)
            snap[rel_posix] = ("file", h.hexdigest())
        elif p.is_dir():
            snap[rel_posix] = ("dir", "")
    return snap


def compare_tree_snapshots(
    before: Mapping[str, tuple[str, str]],
    after: Mapping[str, tuple[str, str]],
) -> dict[str, Any]:
    """Compare two full-tree snapshots and report exact added/removed/modified paths."""
    before_keys = set(before.keys())
    after_keys = set(after.keys())
    added = sorted(after_keys - before_keys)
    removed = sorted(before_keys - after_keys)
    modified = sorted(k for k in (before_keys & after_keys) if before[k] != after[k])
    return {
        "identical": not (added or removed or modified),
        "fileCountBefore": len(before),
        "fileCountAfter": len(after),
        "added": added,
        "removed": removed,
        "modified": modified,
    }


def _normalize_refusal_line_for_parity(line: str, project_root: Path | str | None = None) -> str:
    """Normalize raw report absolute project path prefix to `<project>/` while preserving
    exact relative file path, line number, rule ID, category tag, and refusal message."""
    s = line.strip()
    if project_root is not None:
        for pref in (str(Path(project_root).resolve()), str(project_root)):
            p_norm = pref.rstrip("/\\") + "/"
            if s.startswith(f"- {p_norm}"):
                return "- <project>/" + s[len(f"- {p_norm}"):]
    m = re.match(r"^(-\s+)(?:<project>/|/[^:\s]+?/nat-ported/[^/\s]+/)(.+)$", s)
    if m:
        return f"{m.group(1)}<project>/{m.group(2)}"
    return s


def parse_report_summary(report_text: str, *, project_root: Path | str | None = None) -> dict[str, Any]:
    """Parse totals and structured refusal bullet lines from a ModPorter Markdown report."""
    m_err = _REPORT_TOTAL_ERRORS_RE.search(report_text)
    m_chg = _REPORT_TOTAL_CHANGES_RE.search(report_text)
    refusal_lines = [
        _normalize_refusal_line_for_parity(ln, project_root=project_root)
        for ln in report_text.splitlines()
        if ln.lstrip().startswith("- ") and _STRUCTURED_REFUSAL_RE.search(ln)
    ]
    return {
        "totalErrors": int(m_err.group(1)) if m_err else None,
        "totalChanges": int(m_chg.group(1)) if m_chg else None,
        "refusalLines": refusal_lines,
    }


def verify_refusal_record(
    port_result: Mapping[str, Any],
    tree_diff: Mapping[str, Any],
    *,
    expected_error_count: int | None = None,
    expected_rules: Sequence[str] | None = None,
    expected_categories: Sequence[str] | None = None,
    report_text: str | None = None,
    project_files: Mapping[str, Any] | Sequence[str] | None = None,
    project_root: Path | str | None = None,
) -> dict[str, Any]:
    """Strictly verify a ModPorter refusal: nonzero exit + exact structured refusal tags +
    exact per-item count/reason consistency + full-tree zero-write proof."""
    port_exit = port_result.get("portExit")
    errors = int(port_result.get("errors", 0) or 0)
    refusals = port_result.get("refusals") or []
    matched_rules: list[str] = []
    matched_categories: list[str] = []
    invalid_lines: list[str] = []
    mismatches: list[str] = []

    project_file_set = set(project_files.keys() if isinstance(project_files, Mapping) else project_files) if project_files is not None else None

    if isinstance(refusals, list):
        for line in refusals:
            if not isinstance(line, str):
                invalid_lines.append(repr(line))
                continue
            m = _STRUCTURED_REFUSAL_RE.search(line)
            if m is None or m.group("cat") not in STANDARD_REFUSAL_CATEGORIES:
                invalid_lines.append(line)
            else:
                matched_rules.append(m.group("rule"))
                matched_categories.append(m.group("cat"))
            if project_file_set is not None:
                pm = _REFUSAL_PATH_RE.match(line)
                if pm is None or pm.group("rel") not in project_file_set:
                    mismatches.append(f"refusal_path_not_in_project:{line[:100]}")
    else:
        invalid_lines.append("refusals_not_a_list")

    if not isinstance(refusals, list) or len(refusals) != errors:
        mismatches.append(f"refusal_count_mismatch(len={len(refusals) if isinstance(refusals, list) else -1},errors={errors})")

    if expected_error_count is not None and errors != expected_error_count:
        mismatches.append(f"expected_error_count_mismatch(got={errors},expected={expected_error_count})")
    if expected_rules is not None and set(matched_rules) != set(expected_rules):
        mismatches.append(f"expected_rules_mismatch(got={sorted(set(matched_rules))},expected={sorted(set(expected_rules))})")
    if expected_categories is not None and set(matched_categories) != set(expected_categories):
        mismatches.append(f"expected_categories_mismatch(got={sorted(set(matched_categories))},expected={sorted(set(expected_categories))})")

    if report_text is not None:
        rep = parse_report_summary(report_text, project_root=project_root)
        if rep["totalErrors"] != errors:
            mismatches.append(f"report_errors_mismatch(report={rep['totalErrors']},summary={errors})")
        norm_summary_lines = [ln.strip() for ln in refusals if isinstance(ln, str)]
        if rep["refusalLines"] != norm_summary_lines:
            mismatches.append(f"report_refusal_lines_mismatch(report={len(rep['refusalLines'])},summary={len(norm_summary_lines)})")

    has_valid_tags = bool(matched_rules) and not invalid_lines
    before = tree_diff.get("fileCountBefore")
    after = tree_diff.get("fileCountAfter")
    zero_write_ok = (
        tree_diff.get("identical") is True
        and type(before) is int and type(after) is int and before == after and before > 0
        and all(tree_diff.get(key) == [] for key in ("added", "removed", "modified"))
        and port_result.get("fullTreeZeroWrite", True) is True
    )
    if not zero_write_ok:
        mismatches.append("missing_or_inconsistent_full_tree_comparison")
    refusal_passed = (
        type(port_exit) is int
        and port_exit != 0
        and not bool(port_result.get("timedOut"))
        and errors > 0
        and has_valid_tags
        and zero_write_ok
        and not mismatches
    )
    return {
        "refusalPassed": refusal_passed,
        "hasExactRefusalTags": has_valid_tags,
        "fullTreeZeroWrite": zero_write_ok,
        "matchedRules": sorted(set(matched_rules)),
        "matchedCategories": sorted(set(matched_categories)),
        "invalidRefusalLines": invalid_lines[:10],
        "mismatches": mismatches,
        "treeDiff": dict(tree_diff),
    }


def _is_known_vanilla_jdk25_stderr_warn(norm_msg: str) -> bool:
    return any(norm_msg.startswith(prefix) for prefix in _KNOWN_VANILLA_JDK25_STDERR_PREFIXES)


def audit_vanilla_control_and_extract_budgets(
    ctrl_raw: dict[str, Any],
    *,
    home_dir: Path | str | None = None,
) -> tuple[dict[str, Any], dict[la.DiagnosticKey, int]]:
    """Validate a clean vanilla Fabric 26.1.2 control run BEFORE extracting any budgets.

    Refuses to approve the control or extract budgets if:
    - boot1 or boot2 exited nonzero, timed out, missed Done, or failed to load fabric-api
    - any FATAL, SEVERE, or ERROR appeared in console or game logs
    - any structured WARN other than exact offline-mode notices appeared
    - any unstructured WARN other than the exact known JDK 25 JNA/JOML stderr lines appeared
    """
    ctrl = {k: v for k, v in ctrl_raw.items()}
    reasons: list[str] = []
    raw_logs: dict[tuple[str, str], str] = {}
    run_dirs: dict[str, Any] = {}

    for ph in ("boot1", "boot2"):
        b = ctrl.get(ph)
        if not isinstance(b, dict):
            reasons.append(f"{ph}:missing")
            continue
        if b.get("exitCode") != 0:
            reasons.append(f"{ph}:nonzero_exit({b.get('exitCode')})")
        if b.get("timedOut"):
            reasons.append(f"{ph}:timed_out")
        if not b.get("modLoaded"):
            reasons.append(f"{ph}:mod_not_loaded")
        c_txt = b.get("_consoleText")
        g_txt = b.get("_gameText")
        r_dir = b.get("_runDir")
        if not isinstance(c_txt, str) or not isinstance(g_txt, str):
            reasons.append(f"{ph}:missing_raw_logs")
            continue
        raw_logs[("console", ph)] = c_txt
        raw_logs[("game", ph)] = g_txt
        run_dirs[ph] = r_dir

        for kind, txt in (("console", c_txt), ("game", g_txt)):
            pre_audit = la.audit_server_log(
                txt, r_dir, log_kind=kind, phase=ph, allowed_budgets={}, home_dir=home_dir
            )
            if not pre_audit["doneSeen"]:
                reasons.append(f"{ph}.{kind}:done_not_seen")
            if pre_audit["fatals"]:
                reasons.append(f"{ph}.{kind}:fatals({len(pre_audit['fatals'])})")
            if pre_audit["errors"]:
                reasons.append(f"{ph}.{kind}:errors({len(pre_audit['errors'])})")
            for obs in pre_audit["observedWarnCounts"]:
                if obs["level"] == "UNSTRUCTURED_WARN" and kind == "console":
                    if not _is_known_vanilla_jdk25_stderr_warn(obs["message"]):
                        reasons.append(f"{ph}.{kind}:unexpected_unstructured_warn({obs['message'][:80]})")
                else:
                    reasons.append(f"{ph}.{kind}:unexpected_structured_warn({obs['message'][:80]})")

    if reasons:
        ctrl["passed"] = False
        ctrl["status"] = "FAILED"
        ctrl["controlFailureReasons"] = reasons
        for ph in ("boot1", "boot2"):
            if isinstance(ctrl.get(ph), dict):
                b = dict(ctrl[ph])
                b["passed"] = False
                for k in ("_consoleText", "_gameText", "_runDir"):
                    b.pop(k, None)
                ctrl[ph] = b
        return ctrl, {}

    budgets = la.extract_upstream_control_budgets(
        raw_logs,
        run_dir=run_dirs.get("boot1"),
        home_dir=home_dir,
        allow_errors=False,
        include_unstructured_warns=True,
    )
    all_boots_ok = True
    for ph in ("boot1", "boot2"):
        b = dict(ctrl[ph])
        r_dir = run_dirs[ph]
        c_aud = la.audit_server_log(
            raw_logs[("console", ph)], r_dir, log_kind="console", phase=ph,
            allowed_budgets=budgets, home_dir=home_dir,
        )
        g_aud = la.audit_server_log(
            raw_logs[("game", ph)], r_dir, log_kind="game", phase=ph,
            allowed_budgets=budgets, home_dir=home_dir,
        )
        b_ok = (
            b.get("exitCode") == 0
            and not b.get("timedOut")
            and bool(b.get("modLoaded"))
            and c_aud["doneSeen"] and g_aud["doneSeen"]
            and not c_aud["fatals"] and not g_aud["fatals"]
            and not c_aud["errors"] and not g_aud["errors"]
            and not c_aud["blockingWarns"] and not g_aud["blockingWarns"]
        )
        b["consoleAudit"] = c_aud
        b["gameAudit"] = g_aud
        b["passed"] = b_ok
        for k in ("_consoleText", "_gameText", "_runDir"):
            b.pop(k, None)
        ctrl[ph] = b
        if not b_ok:
            all_boots_ok = False

    ctrl["passed"] = all_boots_ok
    ctrl["status"] = "PASSED" if all_boots_ok else "FAILED"
    if not all_boots_ok:
        ctrl["controlFailureReasons"] = ["post_budget_reaudit_failed"]
        return ctrl, {}
    return ctrl, budgets


def derive_budgets_from_verified_control(
    control_obj: Mapping[str, Any],
    logs: Mapping[tuple[str, str], str],
    *,
    run_dir: Path | str | None = None,
    home_dir: Path | str | None = None,
    allow_errors: bool = False,
    include_unstructured_warns: bool = True,
) -> dict[la.DiagnosticKey, int]:
    """Extract warning budgets ONLY from a verified PASSED control; raise on FAILED control."""
    if control_obj.get("passed") is not True or control_obj.get("status") != "PASSED":
        raise ControlGateError(
            f"Refusing to derive warning budgets from non-passing control "
            f"(status={control_obj.get('status')!r}, passed={control_obj.get('passed')!r})"
        )
    for ph in ("boot1", "boot2"):
        b = control_obj.get(ph)
        if not isinstance(b, dict) or b.get("exitCode") != 0 or b.get("passed") is not True:
            raise ControlGateError(f"Refusing to derive budgets: control {ph} did not pass")
    return la.extract_upstream_control_budgets(
        logs,
        run_dir=run_dir,
        home_dir=home_dir,
        allow_errors=allow_errors,
        include_unstructured_warns=include_unstructured_warns,
    )


def classify_build_failure(
    port_build_log: str,
    ctrl_build_log: str,
    ctrl_build_passed: bool,
) -> dict[str, Any]:
    """Classify a Gradle build failure strictly.

    NEVER classifies missing gradle-wrapper.jar or invalid JDK env as `upstreamVerifiedBroken`.
    """
    for reason, pat in _INPUT_OR_ENV_BLOCK_PATTERNS:
        if pat.search(port_build_log) or pat.search(ctrl_build_log):
            return {
                "classification": "input_or_env_blocked",
                "blockReason": reason,
                "reachedCompilation": False,
            }
    if ctrl_build_passed:
        return {
            "classification": "port_build_failed",
            "blockReason": None,
            "reachedCompilation": True,
        }
    reached_compile = any(p.search(ctrl_build_log) for p in _COMPILATION_FAILURE_PATTERNS)
    if reached_compile:
        return {
            "classification": "upstreamVerifiedBroken",
            "blockReason": None,
            "reachedCompilation": True,
        }
    return {
        "classification": "input_or_env_blocked",
        "blockReason": "upstream_failed_before_compilation",
        "reachedCompilation": False,
    }


ClientDiagKey = tuple[str, str, str, str, str]
# (channel, severity_bucket, norm_thread, logger, exact_norm_message)

_CLIENT_TS_TOKEN = r"(?:\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})?|\d{2}:\d{2}:\d{2}(?:\.\d+)?)"
_CLIENT_OPT_TS = rf"(?:(?:\[{_CLIENT_TS_TOKEN}\]|{_CLIENT_TS_TOKEN})\s+)?"
_CLIENT_LEADING_TS_RE = re.compile(rf"^(?:\[{_CLIENT_TS_TOKEN}\]|{_CLIENT_TS_TOKEN})\s+")

# General bracketed log line (canonical colon-delimited OR non-canonical colon-less / Fabric Loom paren-logger / lowercase / level-only)
_CLIENT_BRACKETED_RE = re.compile(
    rf"^{_CLIENT_OPT_TS}"
    r"\[(?:(?P<thread>[^/\]]+)/)?(?P<level>[A-Za-z]+)\]"
    r"(?:\s+\((?P<paren_logger>[^)]*)\)|\s+\[(?P<bracket_logger>[^\]]*)\])?"
    r"(?:\s*:\s*|\s+|$)(?P<msg>.*)$"
)
_CLIENT_TS_THREAD_LEVEL_RE = re.compile(
    r"^(?P<thread>[A-Za-z0-9_.\-/]+)\s+(?P<level>FATAL|SEVERE|CRITICAL|ALERT|EMERG|ERROR|WARN|WARNING)(?:\b|[:\]/])\s*(?P<msg>.*)$",
    re.IGNORECASE,
)
_CLIENT_BARE_FATAL_RE = re.compile(r"^(?:FATAL|SEVERE|CRITICAL|ALERT|EMERG)(?:\b|[:\]/])", re.IGNORECASE)
_CLIENT_BARE_ERROR_RE = re.compile(
    r"^(?:"
    r"ERROR(?:\b|[:\]/])|"
    r"Caused by:|"
    r"Exception in thread\s+|"
    r"(?:[a-zA-Z_$][a-zA-Z0-9_$]*\.)+[A-Za-z_$][A-Za-z0-9_$]*(?:Error|Exception)(?::|\s|$)|"
    r"[A-Z][A-Za-z0-9_]*(?:Error|Exception):|"
    r"net\.fabricmc\.loader\.impl\.FormattedException:|"
    r"AL lib:\s*\(EE\)|"
    r"libGL error:|"
    r"MESA:\s*error:|"
    r"GL_INVALID_[A-Z_]+|"
    r"FAILURE:\s+Build failed"
    r")",
    re.IGNORECASE,
)
_CLIENT_BARE_WARN_RE = re.compile(
    r"^(?:WARN|WARNING|SLF4J(?:\(W\))?:|AL lib:\s*\(WW\)|MESA:\s*warning:)(?:\b|[:\]/\s])",
    re.IGNORECASE,
)
_CLIENT_HARD_CRASH_RE = re.compile(
    r"(?:MixinApplyError|MixinTransformerError|NoSuchMethodError|NoSuchFieldError|"
    r"NoClassDefFoundError|IncompatibleClassChangeError|LinkageError|"
    r"Incompatible mods found|Exception in thread\s+)"
)


def _normalize_client_thread(thread: str) -> str:
    s = la.normalize_thread(thread)
    s = re.sub(r"Download-\d+", "Download-N", s)
    s = re.sub(r"Worker-Main-\d+", "Worker-Main-N", s)
    s = re.sub(r"IO-Worker-\d+", "IO-Worker-N", s)
    s = re.sub(r"Netty [A-Za-z ]+#\d+", "Netty Worker #N", s)
    return s


def _normalize_client_message(
    msg: str,
    *,
    run_dir: Path | str | None = None,
    project_dir: Path | str | None = None,
    home_dir: Path | str | None = None,
    gradle_home: Path | str | None = None,
) -> str:
    s = msg.rstrip("\r\n")
    for label, path_val in (
        ("<RUN_DIR>", run_dir),
        ("<PROJECT_DIR>", project_dir),
        ("<GRADLE_USER_HOME>", gradle_home),
        ("<HOME>", home_dir),
    ):
        if path_val is None:
            continue
        p_str = str(path_val)
        if p_str:
            s = s.replace(p_str, label)
            try:
                s = s.replace(str(Path(path_val).resolve()), label)
            except Exception:
                pass
    s = re.sub(r"26\.(?:1\.2|2)", "<MC_VER>", s)
    return s


def parse_client_diagnostic_line(raw: str) -> tuple[str, str, str, str] | None:
    """General non-canonical client diagnostic line parser (zero whitelists, zero bypasses).

    Returns `(severity_bucket, norm_thread, logger, message)` for any diagnostic line across
    canonical Log4j2, colon-less Fabric Loom `(Minecraft)`, level-only/lowercase bracketed
    prefixes, timestamped unbracketed `<thread> <LEVEL>`, unknown bracketed severity levels,
    and bare/unstructured JVM/SLF4J/OpenAL/Mesa/Exception/Mixin/Gradle errors & warnings.
    Returns `None` only for normal non-diagnostic lines (including canonical or colon-less
    INFO/DEBUG/TRACE lines without hard crash signatures).
    """
    stripped = raw.strip()
    if not stripped:
        return None

    # 1. Canonical colon-delimited Log4j2 line
    parsed = la.parse_structured_line(raw)
    if parsed is not None:
        thread, level, logger, msg = parsed
        lvl = level.upper()
        if lvl in ("INFO", "DEBUG", "TRACE"):
            if _CLIENT_HARD_CRASH_RE.search(msg):
                return ("ERROR", _normalize_client_thread(thread), logger, msg)
            return None
        if lvl in ("FATAL", "SEVERE"):
            return ("FATAL", _normalize_client_thread(thread), logger, msg)
        if lvl == "ERROR":
            return ("ERROR", _normalize_client_thread(thread), logger, msg)
        if lvl == "WARN":
            return ("WARN", _normalize_client_thread(thread), logger, msg)
        return ("UNKNOWN_LEVEL", _normalize_client_thread(thread), logger, f"[{lvl}] {msg}")

    # 2. Non-canonical bracketed lines (colon-less Fabric Loom, level-only, lowercase, unknown level)
    bm = _CLIENT_BRACKETED_RE.match(stripped)
    if bm is not None:
        thread = bm.group("thread") or ""
        lvl = bm.group("level").upper()
        logger = bm.group("paren_logger")
        if logger is None:
            logger = bm.group("bracket_logger") or ""
        msg = bm.group("msg") or ""
        if lvl in ("INFO", "DEBUG", "TRACE"):
            if _CLIENT_HARD_CRASH_RE.search(msg):
                return ("ERROR", _normalize_client_thread(thread), logger, msg)
            return None
        if lvl in ("FATAL", "SEVERE", "CRITICAL", "ALERT", "EMERG"):
            return ("FATAL", _normalize_client_thread(thread), logger, msg)
        if lvl == "ERROR":
            return ("ERROR", _normalize_client_thread(thread), logger, msg)
        if lvl in ("WARN", "WARNING"):
            return ("WARN", _normalize_client_thread(thread), logger, msg)
        if thread:
            return ("UNKNOWN_LEVEL", _normalize_client_thread(thread), logger, f"[{lvl}] {msg}")

    # 3. Bare/unstructured or timestamped unbracketed lines
    ts_m = _CLIENT_LEADING_TS_RE.match(stripped)
    bare = stripped[ts_m.end():] if ts_m is not None else stripped
    if _CLIENT_BARE_FATAL_RE.match(bare):
        return ("FATAL", "", "", bare)
    if _CLIENT_BARE_ERROR_RE.match(bare):
        return ("UNSTRUCTURED_ERROR", "", "", bare)
    if _CLIENT_BARE_WARN_RE.match(bare):
        return ("UNSTRUCTURED_WARN", "", "", bare)
    if ts_m is not None:
        tm = _CLIENT_TS_THREAD_LEVEL_RE.match(bare)
        if tm is not None:
            lvl = tm.group("level").upper()
            bucket = "FATAL" if lvl in ("FATAL", "SEVERE", "CRITICAL", "ALERT", "EMERG") else ("ERROR" if lvl == "ERROR" else "WARN")
            return (bucket, _normalize_client_thread(tm.group("thread")), "", tm.group("msg"))
    if _CLIENT_HARD_CRASH_RE.search(bare):
        return ("UNSTRUCTURED_ERROR", "", "", bare)
    return None


def extract_client_diags(
    console_text: str,
    game_text: str,
    *,
    run_dir: Path | str | None = None,
    project_dir: Path | str | None = None,
    home_dir: Path | str | None = None,
    gradle_home: Path | str | None = None,
) -> dict[str, Any]:
    """Extract all dual-channel (console + game) client diagnostics with exact counts."""
    counts: Counter[ClientDiagKey] = Counter()
    entries: dict[str, list[dict[str, Any]]] = {"console": [], "game": []}
    fatals: list[str] = []
    hard_crashes: list[str] = []

    for channel, text in (("console", console_text), ("game", game_text)):
        for line_no, raw in enumerate(text.splitlines(), 1):
            parsed = parse_client_diagnostic_line(raw)
            if parsed is None:
                continue
            bucket, norm_thread, logger, msg = parsed
            norm_msg = _normalize_client_message(
                msg,
                run_dir=run_dir,
                project_dir=project_dir,
                home_dir=home_dir,
                gradle_home=gradle_home,
            )
            key: ClientDiagKey = (channel, bucket, norm_thread, logger, norm_msg)
            counts[key] += 1
            disp = f"[{channel}:L{line_no}] [{bucket}] ({norm_thread}/{logger}) {norm_msg}"
            entries[channel].append({
                "line": line_no,
                "severity": bucket,
                "thread": norm_thread,
                "logger": logger,
                "message": norm_msg,
            })
            if bucket == "FATAL":
                fatals.append(disp)
            if _CLIENT_HARD_CRASH_RE.search(raw):
                hard_crashes.append(disp)

    return {
        "counts": dict(counts),
        "entries": entries,
        "fatals": fatals,
        "hardCrashHits": hard_crashes,
    }


def audit_vanilla_xvfb_control(
    console_text: str,
    game_text: str,
    *,
    expected_mod_id: str = "fabric-api",
    run_dir: Path | str | None = None,
    project_dir: Path | str | None = None,
    home_dir: Path | str | None = None,
    gradle_home: Path | str | None = None,
) -> tuple[dict[str, Any], dict[ClientDiagKey, int]]:
    """Validate a matched fresh vanilla Fabric 26.1.2 Xvfb client control BEFORE deriving budgets."""
    combined = console_text + "\n" + game_text
    mod_loaded = bool(re.search(rf"^\s*-\s+{re.escape(expected_mod_id)}\b", combined, re.MULTILINE))
    atlases_seen = len(re.findall(r"Created:\s+\d+x\d+x\d+\s+minecraft:textures/atlas/", combined))
    diags = extract_client_diags(
        console_text,
        game_text,
        run_dir=run_dir,
        project_dir=project_dir,
        home_dir=home_dir,
        gradle_home=gradle_home,
    )
    reasons: list[str] = []
    if not mod_loaded:
        reasons.append(f"vanilla_client_missing_mod:{expected_mod_id}")
    if atlases_seen <= 0:
        reasons.append("vanilla_client_zero_atlases")
    if diags["fatals"]:
        reasons.append(f"vanilla_client_fatals:{len(diags['fatals'])}")
    if diags["hardCrashHits"]:
        reasons.append(f"vanilla_client_hard_crashes:{len(diags['hardCrashHits'])}")

    passed = not reasons
    budgets = diags["counts"] if passed else {}
    report = {
        "verificationTier": "early_precheck_only",
        "parserMode": "dual-channel-non-canonical-no-whitelist",
        "status": "PASSED" if passed else "FAILED",
        "passed": passed,
        "expectedModId": expected_mod_id,
        "modLoaded": mod_loaded,
        "atlasesCount": atlases_seen,
        "consoleDiagCount": len(diags["entries"]["console"]),
        "gameDiagCount": len(diags["entries"]["game"]),
        "budgetKeyCount": len(budgets),
        "fatals": diags["fatals"],
        "hardCrashHits": diags["hardCrashHits"],
        "failureReasons": reasons,
    }
    return report, budgets


def audit_xvfb_client_log(
    console_text: str,
    game_text: str,
    *,
    expected_mod_id: str,
    vanilla_client_budgets: Mapping[ClientDiagKey, int] | None = None,
    run_dir: Path | str | None = None,
    project_dir: Path | str | None = None,
    home_dir: Path | str | None = None,
    gradle_home: Path | str | None = None,
) -> dict[str, Any]:
    """Strictly audit dual-channel (console + game) Xvfb client pre-check logs against a
    matched fresh vanilla client control budget — ZERO hardcoded whitelists or bypasses."""
    combined = console_text + "\n" + game_text
    mod_loaded = bool(re.search(rf"^\s*-\s+{re.escape(expected_mod_id)}\b", combined, re.MULTILINE))
    atlases_seen = len(re.findall(r"Created:\s+\d+x\d+x\d+\s+minecraft:textures/atlas/", combined))
    diags = extract_client_diags(
        console_text,
        game_text,
        run_dir=run_dir,
        project_dir=project_dir,
        home_dir=home_dir,
        gradle_home=gradle_home,
    )
    budgets = dict(vanilla_client_budgets or {})
    consumed: Counter[ClientDiagKey] = Counter()
    exempt_by_control: list[str] = []
    blocking_errors: list[str] = []
    blocking_warns: list[str] = []

    for channel in ("console", "game"):
        for item in diags["entries"][channel]:
            bucket = item["severity"]
            key: ClientDiagKey = (channel, bucket, item["thread"], item["logger"], item["message"])
            disp = f"[{channel}:L{item['line']}] [{bucket}] ({item['thread']}/{item['logger']}) {item['message']}"
            if bucket == "FATAL":
                continue  # Already unconditionally recorded in diags["fatals"]
            consumed[key] += 1
            max_allowed = budgets.get(key, 0)
            if max_allowed > 0 and consumed[key] <= max_allowed:
                exempt_by_control.append(f"[matched-vanilla-control {consumed[key]}/{max_allowed}] {disp}")
            else:
                tag = f"exceeded-control-budget {consumed[key]}/{max_allowed}" if max_allowed > 0 else "unmatched-by-vanilla-control"
                if bucket in ("WARN", "UNSTRUCTURED_WARN"):
                    blocking_warns.append(f"[{tag}] {disp}")
                else:
                    blocking_errors.append(f"[{tag}] {disp}")

    unexpected_errors = list(diags["fatals"]) + list(diags["hardCrashHits"]) + blocking_errors
    passed = (
        mod_loaded
        and atlases_seen > 0
        and not diags["fatals"]
        and not diags["hardCrashHits"]
        and not blocking_errors
        and not blocking_warns
    )
    return {
        "verificationTier": "early_precheck_only",
        "parserMode": "dual-channel-non-canonical-no-whitelist",
        "modLoaded": mod_loaded,
        "atlasesCount": atlases_seen,
        "consoleDiagCount": len(diags["entries"]["console"]),
        "gameDiagCount": len(diags["entries"]["game"]),
        "exemptByVanillaControl": exempt_by_control,
        "fatals": diags["fatals"],
        "hardCrashHits": diags["hardCrashHits"],
        "blockingErrors": blocking_errors,
        "blockingWarns": blocking_warns,
        "unexpectedErrors": unexpected_errors,
        "warnings": blocking_warns,
        "passedPrecheck": passed,
    }


def evaluate_final_gate(
    summary: Mapping[str, Any],
    *,
    min_server_verified: int = 1,
    min_refusals: int = 1,
    min_xvfb: int = 1,
) -> tuple[bool, list[str]]:
    """Evaluate final verification exit gate. Never returns True vacuously or on failed control."""
    failures: list[str] = []

    checks = summary.get("checks") or {}
    if not isinstance(checks, Mapping) or not checks:
        failures.append("missing_checks")
    else:
        for k, v in checks.items():
            if not isinstance(v, Mapping) or v.get("passed") is not True:
                failures.append(f"check_failed:{k}")
        if "smoke_cold_gate" not in checks:
            failures.append("missing_smoke_cold_gate")

    junit = summary.get("junit") or {}
    if int(junit.get("tests", 0) or 0) <= 0:
        failures.append("junit_zero_tests")
    if int(junit.get("failures", 0) or 0) != 0:
        failures.append("junit_failures_nonzero")
    if int(junit.get("errors", 0) or 0) != 0:
        failures.append("junit_errors_nonzero")
    if int(junit.get("skipped", 0) or 0) != 0:
        failures.append("junit_skipped_nonzero")
    if len(summary.get("kotlinWarnings") or []) != 0:
        failures.append("kotlin_warnings_nonzero")

    ctrl = summary.get("controlFabric2612")
    if not isinstance(ctrl, Mapping):
        failures.append("missing_control_fabric_2612")
    else:
        if ctrl.get("passed") is not True or ctrl.get("status") != "PASSED":
            failures.append(f"control_failed(status={ctrl.get('status')},passed={ctrl.get('passed')})")
        for ph in ("boot1", "boot2"):
            b = ctrl.get(ph)
            if not isinstance(b, Mapping) or b.get("exitCode") != 0 or b.get("passed") is not True:
                failures.append(f"control_{ph}_failed")

    totals = summary.get("totals") or {}
    sv = int(totals.get("serverVerified", 0) or 0)
    pf = int(totals.get("portFailures", 0) or 0)
    ref_total = int(totals.get("refusalControlsTotal", 0) or 0)
    ref_pass = int(totals.get("refusalControlsPassed", 0) or 0)
    ref_atomic = int(totals.get("refusalControlsAtomicFullTree", 0) or 0)
    xvfb_total = int(totals.get("xvfbPrechecksTotal", 0) or 0)
    xvfb_pass = int(totals.get("xvfbPrechecksPassed", 0) or 0)

    if sv < min_server_verified:
        failures.append(f"server_verified_below_min({sv}<{min_server_verified})")
    if pf != 0:
        failures.append(f"port_failures_nonzero({pf})")
    if ref_total < min_refusals:
        failures.append(f"refusals_below_min({ref_total}<{min_refusals})")
    if ref_pass != ref_total:
        failures.append(f"refusals_not_all_passed({ref_pass}/{ref_total})")
    if ref_atomic != ref_total:
        failures.append(f"refusals_not_all_atomic_full_tree({ref_atomic}/{ref_total})")
    if xvfb_total < min_xvfb:
        failures.append(f"xvfb_below_min({xvfb_total}<{min_xvfb})")
    if xvfb_pass != xvfb_total:
        failures.append(f"xvfb_not_all_passed({xvfb_pass}/{xvfb_total})")

    return len(failures) == 0, failures


def audit_summary_and_bundle_offline(
    summary: Mapping[str, Any],
    *,
    pinned_manifest: Mapping[str, str],
    pinned_xvfb_targets: Sequence[str],
    pinned_refusal_expectations: Mapping[str, Mapping[str, Any]] | None = None,
    bundle_tar_path: Path | None = None,
    min_server_verified: int = 1,
    min_refusals: int = 1,
) -> tuple[bool, list[str]]:
    """Strict offline readback verifier defeating dropped-entry, duplicate-payload/commit,
    overcount, mismatched-report, and cross-case refusal-swap counterexamples."""
    ok, failures = evaluate_final_gate(
        summary,
        min_server_verified=min_server_verified,
        min_refusals=min_refusals,
        min_xvfb=len(pinned_xvfb_targets),
    )
    failures = list(failures)

    # 1. Fixed pinned manifest completeness, non-overlap, uniqueness, and exact sourceCommit match
    buckets = (
        "serverVerified",
        "refusalControls",
        "inputOrEnvBlocked",
        "upstreamVerifiedBroken",
        "portFailures",
        "upstreamControlUnbuildable",
    )
    seen_labels: dict[str, list[str]] = {}
    seen_commits: dict[str, list[str]] = {}
    total_bucket_entries = 0
    for bname in buckets:
        items = summary.get(bname)
        if not isinstance(items, list):
            failures.append(f"bucket_not_list:{bname}")
            continue
        total_bucket_entries += len(items)
        for idx, entry in enumerate(items):
            if not isinstance(entry, Mapping):
                failures.append(f"bucket_entry_not_dict:{bname}[{idx}]")
                continue
            label = entry.get("label")
            commit = entry.get("sourceCommit")
            if not isinstance(label, str) or not label:
                failures.append(f"missing_label:{bname}[{idx}]")
                continue
            seen_labels.setdefault(label, []).append(bname)
            if not isinstance(commit, str) or not commit:
                failures.append(f"missing_source_commit:{label}")
            else:
                seen_commits.setdefault(commit, []).append(label)
                expected_commit = pinned_manifest.get(label)
                if expected_commit is not None and commit != expected_commit:
                    failures.append(f"source_commit_mismatch:{label}(got={commit},expected={expected_commit})")

    for label, where in sorted(seen_labels.items()):
        if len(where) > 1:
            failures.append(f"duplicate_or_overlapping_entry:{label}({where})")
    dropped = sorted(set(pinned_manifest.keys()) - set(seen_labels.keys()))
    added = sorted(set(seen_labels.keys()) - set(pinned_manifest.keys()))
    if dropped:
        failures.append(f"dropped_manifest_entries:{dropped}")
    if added:
        failures.append(f"unexpected_added_entries:{added}")

    if len(set(pinned_manifest.values())) == len(pinned_manifest):
        for commit, labels in sorted(seen_commits.items()):
            if len(labels) > 1:
                failures.append(f"duplicate_source_commit:{commit}({labels})")

    # Exact totals vs actual list lengths (defeats overcount/undercount)
    totals = summary.get("totals") or {}
    expected_total_checks = {
        "manifestEntries": len(pinned_manifest),
        "serverVerified": len(summary.get("serverVerified") or []),
        "refusalControlsTotal": len(summary.get("refusalControls") or []),
        "inputOrEnvBlocked": len(summary.get("inputOrEnvBlocked") or []),
        "upstreamVerifiedBroken": len(summary.get("upstreamVerifiedBroken") or []),
        "portFailures": len(summary.get("portFailures") or []),
        "xvfbPrechecksTotal": len(summary.get("xvfbClientPrechecks") or []),
    }
    for k, exp_v in expected_total_checks.items():
        got_v = totals.get(k)
        if got_v != exp_v:
            failures.append(f"totals_mismatch:{k}(got={got_v},expected={exp_v})")
    if total_bucket_entries != len(pinned_manifest):
        failures.append(f"bucket_sum_mismatch(got={total_bucket_entries},expected={len(pinned_manifest)})")

    # Optional bundle archive inspection
    bundle_reports: dict[str, str] = {}
    bundle_jars_by_name: dict[str, bytes] = {}
    if bundle_tar_path is not None:
        if not bundle_tar_path.is_file():
            failures.append(f"missing_bundle:{bundle_tar_path}")
        else:
            with tarfile.open(bundle_tar_path, "r:gz") as tf:
                for member in tf.getmembers():
                    if not member.isfile():
                        continue
                    if member.name.startswith("reports/") and member.name.endswith(".report.md"):
                        f = tf.extractfile(member)
                        if f is not None:
                            bundle_reports[Path(member.name).name] = f.read().decode("utf-8", errors="replace")
                    elif member.name.startswith("jars/") and member.name.endswith(".jar"):
                        f = tf.extractfile(member)
                        if f is not None:
                            bundle_jars_by_name[Path(member.name).name] = f.read()

    # 2. Per-sample binding for serverVerified (producer SHA, unique JAR SHA, stagedMods, modId, report)
    top_prod_sha = summary.get("producerJarSha256")
    if not isinstance(top_prod_sha, str) or not _SHA256_RE.match(top_prod_sha):
        failures.append(f"invalid_top_producer_sha:{top_prod_sha!r}")

    seen_jar_shas: dict[str, list[str]] = {}
    verified_mod_ids: dict[str, str] = {}
    for entry in summary.get("serverVerified") or []:
        if not isinstance(entry, Mapping):
            continue
        label = str(entry.get("label", ""))
        mod_id = entry.get("modId")
        jar_name = entry.get("builtJarName")
        jar_sha = entry.get("builtJarSha256")
        if entry.get("producerJarSha256") != top_prod_sha:
            failures.append(f"producer_sha_mismatch:{label}")
        if not isinstance(jar_sha, str) or not _SHA256_RE.match(jar_sha):
            failures.append(f"invalid_jar_sha:{label}")
        else:
            seen_jar_shas.setdefault(jar_sha, []).append(label)
        if not isinstance(mod_id, str) or not mod_id:
            failures.append(f"missing_mod_id:{label}")
        else:
            verified_mod_ids[label] = mod_id
        sv = entry.get("serverVerify") or {}
        if sv.get("passed") is not True or sv.get("modLoadedBoot1") is not True or sv.get("modLoadedBoot2") is not True:
            failures.append(f"server_verify_incomplete:{label}")
        if sv.get("expectedModId") != mod_id:
            failures.append(f"expected_mod_id_mismatch:{label}(modId={mod_id},expected={sv.get('expectedModId')})")
        staged = sv.get("stagedMods") or []
        if not any(isinstance(s, Mapping) and s.get("sha256") == jar_sha and s.get("name") == jar_name for s in staged):
            failures.append(f"staged_mod_jar_binding_missing:{label}")

        if bundle_tar_path is not None and bundle_tar_path.is_file():
            rep_name = f"nat-{label}.report.md"
            rep_txt = bundle_reports.get(rep_name)
            if rep_txt is None:
                failures.append(f"missing_report_in_bundle:{rep_name}")
            else:
                rep = parse_report_summary(rep_txt)
                if rep["totalErrors"] != 0:
                    failures.append(f"pass_report_has_errors:{label}(reportErrors={rep['totalErrors']})")
                if rep["totalChanges"] != entry.get("changes"):
                    failures.append(f"pass_report_changes_mismatch:{label}(report={rep['totalChanges']},summary={entry.get('changes')})")
            matched_jar_bytes = next(
                (b for name, b in bundle_jars_by_name.items() if name == jar_name or name.endswith(f"-{jar_name}")),
                None,
            )
            if matched_jar_bytes is None:
                failures.append(f"missing_jar_in_bundle:{label}({jar_name})")
            else:
                actual_sha = hashlib.sha256(matched_jar_bytes).hexdigest()
                if actual_sha != jar_sha:
                    failures.append(f"bundle_jar_sha_mismatch:{label}(bundle={actual_sha},summary={jar_sha})")
                try:
                    with zipfile.ZipFile(io.BytesIO(matched_jar_bytes)) as zf:
                        fmj = json.loads(zf.read("fabric.mod.json").decode("utf-8"), strict=False)
                    if fmj.get("id") != mod_id:
                        failures.append(f"bundle_jar_mod_id_mismatch:{label}(jar={fmj.get('id')},summary={mod_id})")
                except Exception as ex:
                    failures.append(f"bundle_jar_fmj_unreadable:{label}({type(ex).__name__})")

    for jsha, labels in sorted(seen_jar_shas.items()):
        if len(labels) > 1:
            failures.append(f"duplicate_built_jar_sha:{jsha}({labels})")

    # 3. Per-sample refusal verification (exact count, structured tags, report parity, optional pinned reasons)
    for entry in summary.get("refusalControls") or []:
        if not isinstance(entry, Mapping):
            continue
        label = str(entry.get("label", ""))
        rep_txt = bundle_reports.get(f"nat-{label}.report.md") if bundle_tar_path is not None else None
        if bundle_tar_path is not None and bundle_tar_path.is_file() and rep_txt is None:
            failures.append(f"missing_refusal_report_in_bundle:{label}")
        exp = (pinned_refusal_expectations or {}).get(label, {})
        ver = verify_refusal_record(
            entry,
            entry["treeDiff"] if isinstance(entry.get("treeDiff"), Mapping) else {},
            expected_error_count=exp.get("errors"),
            expected_rules=exp.get("rules"),
            expected_categories=exp.get("categories"),
            report_text=rep_txt,
        )
        if not ver["refusalPassed"]:
            failures.append(f"refusal_verification_failed:{label}({ver['mismatches'] or ver['invalidRefusalLines']})")

    # 4. Fixed pinned Xvfb targets (exact set, no duplicates, honest tier, bound to verified modId)
    xvfb_entries = summary.get("xvfbClientPrechecks") or []
    xvfb_labels = [x.get("label") for x in xvfb_entries if isinstance(x, Mapping)]
    if len(xvfb_labels) != len(set(xvfb_labels)):
        failures.append(f"duplicate_xvfb_targets:{xvfb_labels}")
    if set(xvfb_labels) != set(pinned_xvfb_targets):
        failures.append(f"xvfb_targets_mismatch(got={sorted(str(x) for x in xvfb_labels)},expected={sorted(pinned_xvfb_targets)})")
    for x in xvfb_entries:
        if not isinstance(x, Mapping):
            continue
        xlbl = str(x.get("label", ""))
        if x.get("verificationTier") != "early_precheck_only":
            failures.append(f"xvfb_missing_honest_tier:{xlbl}")
        if x.get("passedPrecheck") is not True:
            failures.append(f"xvfb_failed:{xlbl}")
        base_lbl = xlbl.removeprefix("nat-")
        if base_lbl in verified_mod_ids and x.get("modId") not in (None, verified_mod_ids[base_lbl]):
            failures.append(f"xvfb_mod_id_mismatch:{xlbl}")

    return len(failures) == 0, failures
