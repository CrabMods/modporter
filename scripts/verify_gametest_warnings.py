"""Bind a native GameTest warning to the same single-test batch in the accepted input."""
from collections import defaultdict
import hashlib
import importlib.util
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

KIND = "inherited-single-gametest-warning"
SCRIPT = Path(__file__).resolve().parents[1] / "backends/neoforge-1.21.1-to-neoforge-26.1.2/validation/scripts/upstream_gametests.py"
spec = importlib.util.spec_from_file_location("gametest_source", SCRIPT)
source = importlib.util.module_from_spec(spec)
spec.loader.exec_module(source)

LINE = re.compile(r"^\[[^]]+\] \[Server thread/(INFO|WARN)\] \[([^]/]+)/\]: (.+)$")
BATCH = re.compile(r"Running test batch '([a-z0-9_./-]+):0' \(1 tests\)\.\.\.")
ENVIRONMENT = re.compile(r"Running test environment '([a-z0-9_./-]+):([a-z0-9_./-]+)' batch 0 \(1 tests\)\.\.\.")
ID = re.compile(r'"([A-Za-z0-9_./-]{8,}[-_])"\s*\+\s*Long\.toUnsignedString\(\s*System\.nanoTime\(\s*\)\s*\)')


def record(path):
    path = Path(path).resolve(strict=True)
    return dict(path=str(path), sha256=hashlib.sha256(path.read_bytes()).hexdigest(), bytes=path.stat().st_size)


def events(path, namespace, original=False):
    """Index only warnings between an unambiguous batch start and the next batch or final summary."""
    by_batch = defaultdict(list)
    starts = defaultdict(int)
    passed = []
    current = None
    for number, line in enumerate(path.read_text(encoding="utf-8-sig", errors="replace").splitlines(), 1):
        parsed = LINE.fullmatch(line)
        if not parsed:
            continue
        level, logger, text = parsed.groups()
        if logger == "net.minecraft.gametest.framework.GameTestRunner" and text.startswith("Running test "):
            start = (BATCH if original else ENVIRONMENT).fullmatch(text)
            current = start.groups()[-1] if start and (original or start[1] == namespace) and level == "INFO" else None
            if current:
                starts[current] += 1
        elif logger == "net.minecraft.gametest.framework.GameTestServer" and level == "INFO":
            result = re.fullmatch(r"All (\d+) required tests passed :\)", text)
            if result:
                passed.append(int(result[1]))
                current = None
        elif level == "WARN" and current:
            by_batch[current].append((number, logger, text))
    return {key: rows[0] for key, rows in by_batch.items() if len(rows) == 1 and starts[key] == 1}, passed


def test_id_prefixes(path, method):
    """Only a literal + unsigned System.nanoTime() inside the specific annotated method is variable."""
    text = path.read_text(encoding="utf-8-sig")
    masked = source.mask(text)
    declarations = list(re.finditer(r"\bvoid\s+" + re.escape(method) + r"\s*\([^()]*\)\s*(?:throws\s+[\w.,\s]+)?\{", masked))
    if len(declarations) != 1:
        return []
    start = declarations[0].end() - 1
    end = source.balanced(masked, start, "{", "}")
    return [m[1] for m in ID.finditer(text, start, end) if masked[m.start()] == '"'
            and "System.nanoTime" in masked[m.start():m.end()]]


def same_warning(before, after, prefixes):
    for prefix in prefixes:
        nonce = re.compile(re.escape(prefix) + r"(0|[1-9][0-9]{0,19})(?![a-zA-Z0-9_])")
        first, second = list(nonce.finditer(before)), list(nonce.finditer(after))
        if len(first) != 1 or len(second) != 1:
            continue
        a, b = first[0], second[0]
        if max(int(a[1]), int(b[1])) >= 2**64:
            continue
        if before[:a.start(1)] == after[:b.start(1)] and before[a.end(1):] == after[b.end(1):]:
            return prefix
    return None


def matches(directory):
    directory = Path(directory)
    expected = directory / "gametest-expected.json"
    if not expected.is_file():
        return []
    document = json.loads(expected.read_bytes())
    baseline = document.get("acceptedRun") or {}
    if document.get("refused") is not False or baseline.get("matches") is not True or not baseline.get("acceptedSourceRoot"):
        return []
    harness = json.loads((directory / "harness.json").read_bytes())
    if harness.get("gameTestMode") != "upstream" or harness.get("lane") != "gametest" or not harness.get("allScenariosPassed"):
        return []
    target = harness["target"]
    namespace = target["modId"]
    original = Path(baseline["log"])
    game = directory / "game-latest.log"
    report = directory / "gametest-results.xml"
    if not original.is_file() or original.samefile(game) or not report.is_file():
        return []
    root = ET.parse(report)
    cases = root.findall(".//testcase")
    if not cases or any(root.find(".//" + tag) is not None for tag in ("failure", "error", "skipped")):
        return []
    old, passed_old = events(original, namespace, True)
    new, passed_new = events(game, namespace)
    if passed_old != [baseline.get("passedCount")] or passed_new != [sum(t["required"] for t in document["tests"])]:
        return []
    console = (directory / "runtime.log").read_text(encoding="utf-8-sig", errors="replace").splitlines()
    proof = []
    for batch in sorted(old.keys() & new.keys()):
        tests = [t for t in document["tests"] if t["batch"] == batch]
        if len(tests) != 1 or not tests[0]["required"] or tests[0].get("manualOnly"):
            continue
        test = tests[0]
        if not test["id"].startswith(namespace + ":") or sum(case.get("name") == test["id"] for case in cases) != 1:
            continue
        (a, logger, before), (b, new_logger, after) = old[batch], new[batch]
        if logger != new_logger or namespace not in logger.split("."):
            continue
        path = Path(test["file"])
        if path.is_absolute() or ".." in path.parts or path.suffix != ".java":
            continue
        left, right = Path(baseline["acceptedSourceRoot"]) / path, Path(document["sourceRoot"]) / path
        if not left.is_file() or not right.is_file() or left.read_bytes() != right.read_bytes():
            continue
        prefix = same_warning(before, after, test_id_prefixes(right, test["source"].split("#")[-1]))
        if not prefix:
            continue
        occurrences = [(n, s) for n, s in enumerate(console, 1) if
                       re.fullmatch(r"\[[^]]+\] \[Server thread/WARN\] \[[^]]+/\]: " + re.escape(after), s)]
        if len(occurrences) != 1:
            continue
        number, line = occurrences[0]
        proof.append(dict(line=number, text=line, conditionId=KIND + ":" + test["id"],
                          evidence=dict(kind=KIND, rule=KIND + ".v1", targetModId=namespace,
                                        targetJarSha256=target["jarSha256"], testId=test["id"], batch=batch,
                                        testSource=record(right), acceptedSource=record(left), baselineLog=record(original),
                                        baselineLines=[a], gameLogLines=[b], consoleLines=[number], idPrefix=prefix,
                                        expectedTests=record(expected), report=record(report), verifier=record(__file__),
                                        parser=record(SCRIPT), note="Same warning in a passing upstream test; only its source-defined nanoTime ID varies.")))
    return proof


def verify(audit, lane, directory):
    saved = [row for row in audit.get("allowedConditions", []) if (row.get("evidence") or {}).get("kind") == KIND]
    if saved and (lane != "gametest" or saved != sorted(matches(directory), key=lambda row: row["line"])):
        raise ValueError("GameTest warning is not reproduced by its accepted upstream test")


if __name__ == "__main__":
    print(json.dumps(dict(matches=matches(sys.argv[1])), ensure_ascii=True))
