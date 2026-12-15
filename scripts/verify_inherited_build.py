"""Require matching failure evidence before excluding an inherited Gradle check."""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import re


SCHEMA = "modporter.inherited-1211-build-tasks.v2"
MARKER = "MODPORTER_TEST_RESULT "


def failure_evidence(log, path, test=False, project=None):
    """Compare actual assertions. A failed compile, crash, or generic exit code is not a test result."""
    escaped = re.escape(path)
    reasons = re.findall(rf"(?m)^Execution failed for task '{escaped}'\.\n(> .+)", log)
    if len(reasons) != 1:
        raise ValueError(f"Missing or ambiguous failure diagnostic for {path}")
    reason = reasons[0]
    events = [json.loads(line[len(MARKER):]) for line in log.splitlines() if line.startswith(MARKER)]
    records = [event for event in events if event["task"] == path]
    if records or test or path.endswith(":test") or "failing tests" in reason:
        summaries = [event for event in records if event["kind"] == "summary"]
        failures = [event for event in records if event["kind"] == "failure"]
        if (len(summaries) != 1 or summaries[0]["result"] != "FAILURE" or not failures
                or summaries[0]["failed"] != len(failures) or "There were failing tests" not in reason
                or summaries[0]["total"] < len(failures) + summaries[0]["skipped"]):
            raise ValueError(f"Missing or incomplete native failed test evidence for {path}")
        for failure in failures:
            if (not failure["className"] or not failure["name"] or not failure["causes"]
                    or any(not error["type"] or not (error["message"] or error["site"])
                           for error in failure["causes"])):
                raise ValueError(f"Incomplete test identity or exception for {path}")
            # A test may report both its absolute source path and working directory.
            # Compare only the independently known root prefix. Keep the file,
            # exception, assertion site, stack and every other character literal.
            if project is not None:
                candidates = tuple(dict.fromkeys((str(project.resolve()), str(project))))
                for cause in failure["causes"]:
                    message = cause["message"] or ""
                    for root in candidates:
                        suffix = f" (cwd={root})"
                        prefix = message.removesuffix(suffix)
                        source = os.path.join(root, "src", "main") + os.sep
                        if prefix != message and prefix.count(root) == 1 and source in prefix:
                            cause["message"] = prefix.replace(root, "<project>") + " (cwd=<project>)"
                            cause["relativeToTestProject"] = True
                            break
        return Counter(json.dumps(event, sort_keys=True) for event in records)
    # An external command can exit with the same status for many unrelated reasons.
    # Only accept it if its task-local diagnostic output also matches.
    output = ""
    if "non-zero exit value" in reason:
        match = re.search(rf"(?m)^> Task {escaped} FAILED[ \t]*\n((?:(?!> Task |FAILURE:|[0-9]+ actionable tasks:).+\n)+)", log)
        if not match or not match[1].strip():
            raise ValueError(f"Missing command diagnostic for {path}")
        output = match[1].strip()
    # Gradle can put nested exception details on the following lines.
    detail = log.split(f"Execution failed for task '{path}'.\n", 1)[1]
    diagnostic = re.split(r"\n(?:\* Try:|\* Exception is:|BUILD FAILED|={5,})", detail, maxsplit=1)[0].strip()
    return diagnostic, output


def compare(probe, baseline, tasks, test_tasks=(), candidate_root=None, source_root=None):
    if probe.samefile(baseline):
        raise ValueError("The upstream and migrated builds require distinct logs")
    current, source = (p.read_text(encoding="utf-8-sig") for p in (probe, baseline))
    for label, log in (("candidate", current), ("accepted 1.21.1 input", source)):
        failed = re.findall(r"(?m)^> Task (:[A-Za-z0-9._:-]+) FAILED\s*$", log)
        if not tasks or Counter(failed) != Counter(tasks) or "BUILD FAILED" not in log:
            raise ValueError(f"Expected tasks did not fail on {label}: {tasks} vs {failed}")
    for path in tasks:
        if failure_evidence(current, path, path in test_tasks, candidate_root) != failure_evidence(source, path, path in test_tasks, source_root):
            raise ValueError(f"New or changed failure on {path}, not proven inherited")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("probe", type=Path)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("tasks", nargs="+")
    parser.add_argument("--candidate-root", type=Path)
    parser.add_argument("--source-root", type=Path)
    args = parser.parse_args()
    compare(args.probe, args.baseline, args.tasks, candidate_root=args.candidate_root, source_root=args.source_root)
