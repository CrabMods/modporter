"""Reject benchmark mod identities, replay artifacts, and reflection-based workarounds in the 1.16.5->1.12.2 backport backend."""

from __future__ import annotations

import argparse
from pathlib import Path
import re
from zipfile import ZipFile

BACKEND_MAIN = Path("backends/forge-1.16.5-to-forge-1.12.2/src/main")
SOURCE_KINDS = {
    ".kt", ".java", ".scala", ".groovy", ".kts", ".py", ".json", ".tsv",
    ".template", ".ktfrag", ".rules", ".jtxt", ".txt", ".toml",
}
REPLAY_NAMES = {"author.tsv", "shared.tsv", "target.tsv", "delta.tsv"}
MOD_IDENTITY_PATTERNS = (
    ("benchmark mod identity", re.compile(
        r"construction[-_ ]?wand|instant[-_ ]?world[-_ ]?mirror|\bhotbath\b|shower[-_ ]?core|"
        r"\bsakura\b|twilight[-_ ]?forest|\baether\b|beyond[-_ ]?the[-_ ]?veil|star[-_ ]?meow[-_ ]?craft|"
        r"world[-_ ]?edit|greek[-_ ]?fantasy|engineers[-_ ]?decor|\brsgauges\b|astikor[-_ ]?carts|"
        r"\btelepads\b|black[-_ ]?hole[-_ ]?storage|fog[-_ ]?looks[-_ ]?good[-_ ]?now|"
        r"mrcrayfish|\bcgm\b|dungeons[-_ ]?(?:gear|mobs|libraries)|"
        r"low[-_ ]?tech[-_ ]?crafting|jobs[-_ ]?plus|rpg[-_ ]?gods|cow[-_ ]?tools|extra[-_ ]?golems|"
        r"player[-_ ]?presence[-_ ]?logger",
        re.IGNORECASE,
    )),
    ("exact project replay", re.compile(
        r"exact[-_ ]?source[-_ ]?replay|legacy[-_ ]?replay[-_ ]?rules|verified[-_ ]?byte[-_ ]?overlay",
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


def findings(repo: Path):
    production = repo / BACKEND_MAIN
    if not production.exists():
        return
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


def packaged_findings(jar: Path):
    with ZipFile(jar) as archive:
        visited = set()
        for info in archive.infolist():
            name = info.filename
            if info.is_dir() or not name.startswith(("com/modporter/rules/forge1165to1122/", "routes/forge1165to1122/")):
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
            yield "Missing forge1165to1122 backend classes"


def count_project_reflection_sites(project_dir: Path):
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


def reflection_regression_findings(upstream_dir: Path, converted_dir: Path):
    before = count_project_reflection_sites(upstream_dir)
    after = count_project_reflection_sites(converted_dir)
    violations = []
    for rel, after_count in sorted(after.items()):
        before_count = before.get(rel, 0)
        if after_count > before_count:
            violations.append(f"{rel}: introduced net-new reflection ({before_count} -> {after_count})")
    if sum(after.values()) > sum(before.values()):
        violations.append(f"total reflection sites increased ({sum(before.values())} -> {sum(after.values())})")
    return violations


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--jar", type=Path, default=None)
    parser.add_argument("--upstream", type=Path, default=None)
    parser.add_argument("--converted", type=Path, default=None)
    args = parser.parse_args(argv)

    issues = list(findings(args.repo))
    if args.jar is not None:
        issues.extend(packaged_findings(args.jar))
    if args.upstream is not None and args.converted is not None:
        issues.extend(reflection_regression_findings(args.upstream, args.converted))

    if issues:
        for item in issues:
            print(f"FAIL: {item}")
        return 1
    print("Forge 1.16.5->Forge 1.12.2 production rule scope check passed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
