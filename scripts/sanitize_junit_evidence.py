"""Sanitize a raw JUnit XML tree into a new directory and verify every copy.

Pass the producing machine's --stage-root and any nonstandard --jdk-home,
--junit-tmp or --host-root paths. The manifest identifies originals by hash.
"""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET


ROOTS = ("JUNIT_TMP", "JDK_HOME", "STAGE_ROOT", "HOST_ROOT")
COMMON_PATHS = {
    "JUNIT_TMP": r"(?:[A-Z]:[/\\]Users[/\\][^/\\\r\n]+[/\\]AppData[/\\]Local[/\\]Temp"
                 r"|/(?:private/|var/)?tmp)[/\\]junit[-_a-z0-9.]+",
    "JDK_HOME": r"(?:/usr/lib/jvm/|/opt/jdks?/|/home/[^/]+/\.jdks/|[A-Z]:[/\\]Program Files[/\\]Java[/\\])"
                r"[^/\\\s:;]+",
    "HOST_ROOT": r"(?:[A-Z]:[/\\]Users[/\\]|/(?:home|Users)/)[^/\\\s:;]+|/root(?=/|\b)",
}


def path_pattern(roots):
    # Match the most specific configured root first, including Windows paths
    # rendered with forward slashes by a JVM.
    entries = []
    for label, paths in roots.items():
        if label not in ROOTS:
            raise ValueError(f"Unknown root type: {label}")
        for path in paths:
            path = str(path).rstrip("/\\")
            if not path or not re.match(r"^(?:/|[A-Za-z]:[/\\]|\\\\)", path):
                raise ValueError(f"{label} must be an absolute path below the filesystem root")
            pattern = re.escape(path)
            if not path.startswith("/"):
                pattern = r"[/\\]".join(map(re.escape, re.split(r"[/\\]", path)))
            entries.append((label, pattern + r"(?=$|[/\\\s:;,'\x22)\]])", len(path)))
    entries.sort(key=lambda entry: -entry[2])
    patterns = [(label, pattern) for label, pattern, _ in entries]
    patterns.extend(COMMON_PATHS.items())
    patterns.append(("LEGACY", r"<(?:" + "|".join(ROOTS) + r")>"))
    regex = re.compile("|".join(f"({pattern})" for _, pattern in patterns), re.IGNORECASE)
    return regex, [label for label, _ in patterns]


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def sanitize_junit_evidence(source: Path, output: Path, **roots):
    source, output = source.resolve(strict=True), output.resolve()
    if not source.is_dir() or output.is_relative_to(source) or source.is_relative_to(output):
        raise ValueError("Use separate raw and sanitized directories")
    files = sorted(p for p in source.rglob("*") if p.is_file() and p.suffix.lower() == ".xml")
    if not files:
        raise ValueError("No raw JUnit XML files found")
    pattern, labels = path_pattern(roots)
    counts = Counter()

    def record(original, label):
        replacement = f"[{label}]"
        counts[sha256(original.encode("utf-8")), replacement] += 1
        return replacement

    def substitute(match):
        label = labels[match.lastindex - 1]
        if label == "LEGACY":
            label = match.group()[1:-1].upper()
        return record(match.group(), label)

    def clean(value):
        return pattern.sub(substitute, value) if value else value

    output.mkdir(parents=True, exist_ok=False)
    verified = []
    for path in files:
        relative = path.relative_to(source)
        try:
            tree = ET.parse(path)
        except ET.ParseError as exc:
            raise ValueError(f"Malformed raw JUnit XML: {relative}: {exc}") from exc
        for element in tree.iter():
            for key, value in element.items():
                if key == "hostname" and value:
                    element.set(key, record(value, "HOST"))
                else:
                    element.set(key, clean(value))
            element.text = clean(element.text)
            element.tail = clean(element.tail)
        target = output / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        tree.write(target, encoding="utf-8", xml_declaration=True)
        ET.parse(target)
        verified.append({"path": relative.as_posix(), "rawSha256": sha256(path.read_bytes()),
                         "sanitizedSha256": sha256(target.read_bytes())})

    manifest = {
        "verifiedXml": len(verified),
        "files": verified,
        "mappings": [{"sourceSha256": digest, "replacement": replacement, "count": count}
                     for (digest, replacement), count in sorted(counts.items())],
    }
    (output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    return manifest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="Raw JUnit XML directory")
    parser.add_argument("output", type=Path, help="New directory outside the raw tree")
    for label in ROOTS:
        parser.add_argument("--" + label.lower().replace("_", "-"), dest=label, action="append", default=[])
    args = parser.parse_args()
    manifest = sanitize_junit_evidence(args.source, args.output, **{key: vars(args)[key] for key in ROOTS})
    print(f"Verified {manifest['verifiedXml']} sanitized XML files")


if __name__ == "__main__":
    main()
