"""Public component ZIP and report checks for the Fabric 1.17.1 routes."""
from html import unescape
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


def _known_key(text):
    # A linked label can end the key before any punctuation in its destination.
    key = re.split(r"[:=：]|\]\s*[\[(]", text, maxsplit=1)[0]
    compact = re.sub(r"[\W_]+", "", key).lstrip("0123456789").casefold()
    return compact in {"mode", "route", "totalchanges", "totalskipped", "totalerrors"}


def _summary_field(line):
    # Detect visible keys only. Never accept a normalized spelling as canonical.
    text = unescape(line)
    if _known_key(text):
        return True
    text = re.sub(r"""<!--.*?-->|</?[A-Za-z](?:[^<>"']|"[^"]*"|'[^']*')*>""", "", text)
    text = re.sub(r"\](?:\[[^]]*\]|\((?:[^()]|\([^()]*\))*\))", "", text)
    if _known_key(text):
        return True
    # Also catch fields embedded in prose and malformed leading field declarations.
    words = re.sub(r"[^\w:=：]+", " ", re.sub(r"[*_`]", "", text))
    plain = re.sub(r"[*_`]", "", line)
    return bool(re.search(r"^\s*(?:(?:[-+]|\d+[.)])\s*)*(?:Mode|Route|Total)\b", plain, re.I)
                or re.search(r"\b(?:Mode|Route|Total ?(?:changes|skipped|errors)) *[:=：]", words, re.I))


def validate_markdown(markdown, ledger):
    if re.search(r"(?i)[a-z]:[/\\]|\\|(?<![\w.-])/(?![\s|])|(?:^|[\s\x60/(])\.\.(?:/|$)|"
                 r"~[\w.-]*/|\bfile:|(?:\$[{]?|\$env:|%)(?:home|userprofile|homepath|appdata|localappdata)\b|"
                 r"(?:password|secret|token|api[_-]?key)\s*[:=]|\[redacted\]", markdown, re.M):
        raise ValueError("Unsafe path or credential in smoke report")
    lines = [line.strip() for line in markdown.splitlines()]
    headings = [line for line in lines if re.match(r"^##(?:\s|$)", line)]
    if headings != ["## Migration path", "## Summary by Pass", "## Observed Rule Outcomes",
                    "## Changes Requiring Automated Validation"]:
        raise ValueError("Missing, repeated or contradictory migration section")
    total = sum(rule["changes"] for row in ledger["passes"] for rule in row["rules"])
    fields = [line for line in markdown.splitlines() if _summary_field(line)]
    expected = ["**Mode**: APPLIED", f"**Total changes**: {total}", "**Total skipped**: 0",
                "**Total errors**: 0", f"- Route: `{ledger['route']}`"]
    if sorted(fields) != sorted(expected):
        raise ValueError("Missing or inconsistent smoke report fields")

    summary = ["| Pass | Changes | High | Medium | Low | Skipped | Errors |",
               "|------|---------|------|--------|-----|---------|--------|"]
    rules = ["| Pass | Rule | Registered | Reported changes | Hidden by confidence | Accepted matches | Fallbacks | Unresolved |",
             "|------|------|------------|------------------|----------------------|------------------|-----------|------------|"]
    for row in ledger["passes"]:
        count = sum(rule["changes"] for rule in row["rules"])
        summary.append(f"| {row['pass']} | {count} | {count} | 0 | 0 | 0 | 0 |")
        for rule in row["rules"]:
            registered = "Yes" if rule["registered"] else "\u2014"
            rules.append(f"| {row['pass']} | `{rule['ruleId']}` | {registered} | {rule['changes']} | "
                         f"{rule['hiddenChanges']} | {rule['accepted']} | {rule['fallbacks']} | {rule['refused']} |")
    # Bind every table line, including headers and separators, to its own section.
    section = None
    tables = {headings[1]: [], headings[2]: []}
    for line in lines:
        if line in headings:
            section = line
        if "|" in line:
            if section not in tables:
                raise ValueError("Unexpected table outside smoke report sections")
            tables[section].append(line)
    if tables[headings[1]] != summary or tables[headings[2]] != rules:
        raise ValueError("Pass or rule rows disagree with the ledger")
