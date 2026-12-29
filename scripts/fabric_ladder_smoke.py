"""Public component ZIP and report checks for the Fabric 1.17.1 routes."""
import os
import re
import subprocess
from pathlib import Path

import zip_consumer
import zip_sdk


def candidate(archive, work, result, route):
    for path in (work, archive):
        if not path.is_absolute() or path.resolve(strict=True) != path:
            raise ValueError("Expected an absolute, unaliased smoke input")
    if result != work / "result.json" or any(
            p.name != "runner.log" or p.is_symlink() or not p.is_file() for p in work.iterdir()) or not archive.is_file():
        raise ValueError("Expected a fresh exclusive smoke workspace and local receipt")
    producer = zip_consumer.digest(archive)
    # Extract and verify the actual ZIP in the private workspace. Use exactly
    # this launcher's cache key for both public preparation and offline port.
    cli = zip_consumer.extract(archive, work / "cli", producer)
    cache = Path(os.environ["MODPORTER_SDK_CACHE"])
    if not cache.is_absolute() or cache.resolve() != cache or cache.is_relative_to(work):
        raise ValueError("Unsafe SDK cache root")
    key = zip_consumer.digest(cli.parent / "components.lock.json")[:16]
    lock = cache / (route + "-" + key) / "sdk.json"
    if os.path.lexists(lock.parent):
        raise ValueError("Expected a cold SDK cache")
    start, end = (x.replace("-", "@", 1) for x in route.split("-to-"))
    subprocess.run([cli, "sdk", "--from", start, "--to", end], cwd=work, check=True)
    if lock.resolve(strict=True) != lock:
        raise ValueError("Indirect SDK cache entry")
    zip_sdk.validate(lock, route)
    return cli, lock, producer


def validate_markdown(markdown, ledger):
    if re.search(r"(?i)[a-z]:[/\\]|\\|(?<![\w.-])/(?![\s|])|(?:^|[\s\x60/(])\.\.(?:/|$)|"
                 r"~[\w.-]*/|\bfile:|(?:\$[{]?|\$env:|%)(?:home|userprofile|homepath|appdata|localappdata)\b|"
                 r"(?:password|secret|token|api[_-]?key)\s*[:=]|\[redacted\]", markdown, re.M):
        raise ValueError("Unsafe path or credential in smoke report")
    headings = [s.strip() for s in markdown.splitlines() if re.match(r"^\s*##(?:\s|$)", s)]
    if headings != ["## Migration path", "## Summary by Pass", "## Observed Rule Outcomes",
                    "## Changes Requiring Automated Validation"]:
        raise ValueError("Missing, repeated or contradictory migration section")
    summary, rules = [], []
    total = 0
    for row in ledger["passes"]:
        count = sum(rule["changes"] for rule in row["rules"])
        total += count
        summary.append([row["pass"], str(count), str(count), "0", "0", "0", "0"])
        for rule in row["rules"]:
            rules.append([row["pass"], f"`{rule['ruleId']}`", "Yes" if rule["registered"] else "\u2014",
                          str(rule["changes"]), str(rule["hiddenChanges"]), str(rule["accepted"]),
                          str(rule["fallbacks"]), str(rule["refused"])])
    # Normalize only for detection. Compare the original lines with the ledger below.
    wrappers = str.maketrans("", "", "*_`")  # Also removes '*' list markers.
    markers = re.compile(r"^(?:(?:[-+]|\d+[.)]) *)+")
    field = re.compile(r"^(?:Mode|Route|Total)\b|\b(?:Mode|Route|Total ?(?:changes|skipped|errors)) *[:=]", re.I)
    fields = []
    for line in markdown.splitlines():
        candidate = " ".join(line.translate(wrappers).split())
        if field.search(markers.sub("", candidate)):
            fields.append(line)
    if fields != ["**Mode**: APPLIED", f"**Total changes**: {total}", "**Total skipped**: 0",
                  "**Total errors**: 0", f"- Route: `{ledger['route']}`"]:
        raise ValueError("Unexpected migration summary")
    expected = {
        "## Summary by Pass": [
            "| Pass | Changes | High | Medium | Low | Skipped | Errors |",
            "|------|---------|------|--------|-----|---------|--------|",
            *("| " + " | ".join(row) + " |" for row in summary),
        ],
        "## Observed Rule Outcomes": [
            "| Pass | Rule | Registered | Reported changes | Hidden by confidence | Accepted matches | Fallbacks | Unresolved |",
            "|------|------|------------|------------------|----------------------|------------------|-----------|------------|",
            *("| " + " | ".join(row) + " |" for row in rules),
        ],
    }
    tables = {heading: [] for heading in expected}
    section = None
    for line in markdown.splitlines():
        stripped = line.strip()
        if stripped in headings:
            section = stripped
        if "|" in line:
            if section not in tables:
                raise ValueError("Unexpected migration table")
            tables[section].append(line)
    if tables != expected:
        raise ValueError("Pass or rule rows disagree with the ledger")
