"""Sanitize a raw JUnit XML tree into a new directory and verify every copy.

Pass the producing machine's --stage-root and any nonstandard --jdk-home,
--junit-tmp or --host-root paths. The manifest identifies originals by hash.
"""
import argparse
from collections import Counter
import hashlib
from io import BytesIO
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
            # Configured roots are private prefixes regardless of surrounding
            # punctuation, including literal and XML-escaped angle brackets.
            entries.append((label, pattern, len(path)))
    entries.sort(key=lambda entry: -entry[2])
    patterns = [(label, pattern) for label, pattern, _ in entries]
    configured = re.compile("|".join(pattern for _, pattern in patterns), re.IGNORECASE) if patterns else None
    patterns.extend(COMMON_PATHS.items())
    patterns.append(("LEGACY", r"<(?:" + "|".join(ROOTS) + r")>"))
    regex = re.compile("|".join(f"({pattern})" for _, pattern in patterns), re.IGNORECASE)
    return regex, [label for label, _ in patterns], configured


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def verify_configured_paths(data, configured, relative):
    def check(value):
        if value and configured.search(value):
            raise ValueError(f"Configured path remains in sanitized JUnit XML: {relative}")

    events = ET.iterparse(BytesIO(data), events=("start", "start-ns", "comment", "pi"))
    for event, node in events:
        if event == "start-ns":
            _, uri = node
            check(uri)
        elif event == "start":
            check(node.tag)
            for key, value in node.items():
                check(key)
                check(value)
        else:
            check(node.text)  # Comment or processing instruction, including outside the root.
    # A start event can precede the parser receiving the element's text or tail.
    for node in events.root.iter():
        check(node.text)
        check(node.tail)
    check(data.decode("utf-8"))


def sanitize_junit_evidence(source: Path, output: Path, **roots):
    source, output = source.resolve(strict=True), output.resolve()
    if not source.is_dir() or output.is_relative_to(source) or source.is_relative_to(output):
        raise ValueError("Use separate raw and sanitized directories")
    files = sorted(p for p in source.rglob("*") if p.is_file() and p.suffix.lower() == ".xml")
    if not files:
        raise ValueError("No raw JUnit XML files found")
    pattern, labels, configured = path_pattern(roots)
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
        # Let ElementTree assign prefixes to the cleaned expanded names locally.
        # register_namespace would change the process-wide serializer registry.
        namespaces = {}

        def clean_name(name):
            if not name.startswith("{"):
                return name
            uri, local = name[1:].rsplit("}", 1)
            sanitized = clean(uri)
            if namespaces.setdefault(sanitized, uri) != uri:
                raise ValueError(f"Sanitized namespace collision in JUnit XML: {relative}")
            return f"{{{sanitized}}}{local}"

        for element in tree.iter():
            element.tag = clean_name(element.tag)
            attributes = {}
            for key, value in element.items():
                attributes[clean_name(key)] = record(value, "HOST") if key == "hostname" and value else clean(value)
            element.attrib = attributes
            element.text = clean(element.text)
            element.tail = clean(element.tail)
        # Check the actual serialization before writing a potentially private
        # copy. Entities can hide a prefix on disk, and namespace declarations
        # can expose one outside the parsed attribute values.
        data = ET.tostring(tree.getroot(), encoding="utf-8", xml_declaration=True)
        if configured:
            verify_configured_paths(data, configured, relative)
        target = output / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
        ET.parse(target)
        if target.read_bytes() != data:
            raise ValueError(f"Sanitized JUnit XML changed on disk: {relative}")
        verified.append({"path": relative.as_posix(), "rawSha256": sha256(path.read_bytes()),
                         "sanitizedSha256": sha256(data)})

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
