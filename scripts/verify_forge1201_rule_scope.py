"""Reject benchmark mod identities, replay artifacts, and reflection-based workarounds in the 1.19.2->1.20.1 backend."""

from __future__ import annotations

import argparse
from pathlib import Path
import re
from zipfile import ZipFile

BACKEND_MAIN = Path("backends/forge-1.19.2-to-forge-1.20.1/src/main")
SHARED_RUNTIME = Path("backends/forge-1.19.2-to-forge-1.20.1/shared-runtime")
PROBE_ROOT = Path("scripts/forge1201_probe")
SOURCE_KINDS = {
    ".kt", ".java", ".scala", ".groovy", ".kts", ".py", ".json", ".tsv",
    ".template", ".ktfrag", ".rules", ".jtxt", ".txt", ".toml",
}
REPLAY_NAMES = {"author.tsv", "shared.tsv", "target.tsv", "delta.tsv"}
MOD_IDENTITY_PATTERNS = (
    ("benchmark mod identity", re.compile(
        r"greek[-_ ]?fantasy|engineers[-_ ]?decor|\brsgauges\b|astikor[-_ ]?carts|"
        r"\btelepads\b|black[-_ ]?hole[-_ ]?storage|fog[-_ ]?looks[-_ ]?good[-_ ]?now|"
        r"mrcrayfish|\bcgm\b|dungeons[-_ ]?(?:gear|mobs|libraries)|"
        r"low[-_ ]?tech[-_ ]?crafting|jobs[-_ ]?plus|rpg[-_ ]?gods",
        re.IGNORECASE,
    )),
    ("exact project replay", re.compile(
        r"exact[-_ ]?source[-_ ]?replay|legacy[-_ ]?replay[-_ ]?rules|"
        r"verified[-_ ]?byte[-_ ]?overlay",
        re.IGNORECASE,
    )),
)
REFLECTION_EMITTER_PATTERNS = (
    ("reflection API emission", re.compile(
        r"(?:Class\.forName\s*\(|MethodHandles\.lookup\s*\(|MethodHandles\.privateLookupIn\s*\("
        r"|ObfuscationReflectionHelper\.(?:get|set|find)|\.setAccessible\s*\(\s*true\s*\)"
        r"|\.getDeclared(?:Field|Method|Constructor)\s*\()",
    )),
)
PROJECT_REFLECTION_PATTERN = re.compile(
    r"(?:java\.lang\.reflect\.|Class\.forName\s*\(|MethodHandles\.(?:lookup|privateLookupIn)\s*\("
    r"|ObfuscationReflectionHelper|ReflectionHelper\.(?:get|set|find))",
)


def _check_text_lines(relative, text, patterns):
    for label, pattern in patterns:
        for number, line in enumerate(text.splitlines(), start=1):
            if pattern.search(line):
                yield f"{relative}:{number}: {label}"


def findings(repo):
    for root_rel in (BACKEND_MAIN, SHARED_RUNTIME, PROBE_ROOT):
        production = repo / root_rel
        if not production.exists():
            continue
        for path in sorted(production.rglob("*")):
            if not path.is_file():
                continue
            relative = path.relative_to(repo).as_posix()
            if path.name.lower() in REPLAY_NAMES or path.suffix.lower() == ".patch":
                yield f"{relative}: project replay or patch artifact"
            for label, pattern in MOD_IDENTITY_PATTERNS:
                if pattern.search(path.name):
                    yield f"{relative}: {label} in filename"
            if path.suffix.lower() not in SOURCE_KINDS:
                continue
            text = path.read_text(encoding="utf-8")
            yield from _check_text_lines(relative, text, MOD_IDENTITY_PATTERNS)
            yield from _check_text_lines(relative, text, REFLECTION_EMITTER_PATTERNS)


def packaged_findings(jar):
    """Scan the shipped 1.19.2->1.20.1 backend inside the fat JAR."""
    with ZipFile(jar) as archive:
        visited = set()
        for info in archive.infolist():
            name = info.filename
            if info.is_dir() or not name.startswith(("com/modporter/rules/forge1192to1201/", "routes/forge1192to1201/")):
                continue
            if name in visited:
                yield f"{name}: duplicate backend entry"
            visited.add(name)
            if Path(name).name.lower() in REPLAY_NAMES or name.lower().endswith(".patch"):
                yield f"{name}: project replay inventory"
            if name.endswith(".class"):
                continue
            text = archive.read(info).decode("utf-8", errors="replace")
            for label, pattern in MOD_IDENTITY_PATTERNS:
                if pattern.search(name) or pattern.search(text):
                    yield f"{name}: {label} in packaged backend"
        if not any(name.endswith(".class") for name in visited):
            yield "Missing forge1192to1201 backend classes"


def count_project_reflection_sites(project_dir):
    counts = {}
    for ext in ("*.java", "*.kt", "*.groovy"):
        for path in sorted(project_dir.rglob(ext)):
            rel = path.relative_to(project_dir).as_posix()
            if rel.startswith(("build/", ".gradle/", "gradle/")):
                continue
            hits = len(PROJECT_REFLECTION_PATTERN.findall(path.read_text(encoding="utf-8", errors="replace")))
            if hits:
                counts[rel] = hits
    return counts


def _has_gradle_settings(directory):
    return any((directory / name).is_file() for name in ("settings.gradle", "settings.gradle.kts"))


def _resolve_upstream_root(upstream_dir, converted_dir):
    if _has_gradle_settings(upstream_dir) or not _has_gradle_settings(converted_dir):
        return upstream_dir
    cur = upstream_dir
    for _ in range(2):
        parent = cur.parent
        if parent == cur:
            break
        cur = parent
        if _has_gradle_settings(parent):
            rel = upstream_dir.relative_to(parent)
            if (converted_dir / rel).is_dir():
                return parent
    return upstream_dir


def reflection_regression_findings(upstream_dir, converted_dir):
    upstream_dir = _resolve_upstream_root(upstream_dir, converted_dir)
    before = count_project_reflection_sites(upstream_dir)
    after = count_project_reflection_sites(converted_dir)
    violations = []
    for rel, after_count in sorted(after.items()):
        before_count = before.get(rel, 0)
        if after_count > before_count:
            violations.append(
                f"{rel}: introduced net-new reflection ({before_count} -> {after_count})"
            )
    if sum(after.values()) > sum(before.values()):
        violations.append(
            f"total reflection sites increased ({sum(before.values())} -> {sum(after.values())})"
        )
    return violations


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--jar", type=Path, help="Also check the packaged backend")
    parser.add_argument("--upstream", type=Path, help="Original 1.19.2 source root for reflection diff audit")
    parser.add_argument("--converted", type=Path, help="Converted 1.20.1 project root for reflection diff audit")
    args = parser.parse_args()
    violations = list(findings(args.repo.resolve()))
    if args.jar:
        violations.extend(packaged_findings(args.jar))
    if args.upstream or args.converted:
        if not (args.upstream and args.converted):
            parser.error("--upstream and --converted must be supplied together")
        violations.extend(reflection_regression_findings(args.upstream.resolve(), args.converted.resolve()))
    if violations:
        print("\n".join(violations))
        raise SystemExit("Forge 1.19.2->1.20.1 rule scope check failed")
    print("Forge 1.19.2->1.20.1 production rule scope check passed")


if __name__ == "__main__":
    main()
