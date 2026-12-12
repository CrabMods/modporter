"""Reject reviewed benchmark identities and exact project replays in the production legacy backend."""

import argparse
from pathlib import Path
import re
from zipfile import ZipFile

BACKEND = Path("backends/forge-1.7.10-to-forge-1.8.9/src/main")
SOURCE_KINDS = {
    ".kt", ".java", ".scala", ".groovy", ".kts", ".py", ".json", ".tsv",
    ".template", ".ktfrag", ".rules", ".jtxt", ".txt",
}
REPLAY_NAMES = {"author.tsv", "shared.tsv", "target.tsv", "delta.tsv"}
PATTERNS = (
    ("benchmark mod identity", re.compile(
        r"rfwindmills?|Forge1710To189Windmill|StevesProduction|steves[-_ ]?workshop|vswe[./]production|better[-_ ]?storage|"
        r"armou?rers?[-_ ]?workshop|schmoller[./]tubes|\btubes\b|\bbcadditions\b|"
        r"gcewing[./]projectblue|project[-_ ]?blue|"
        r"buildcraft[-_ ]?additions|cuchaz[./](?:ships|cuchazinteractive)|cuchaz[-_ ]ships",
        re.IGNORECASE,
    )),
    ("exact project replay", re.compile(
        r"exact[-_ ]?source[-_ ]?replay|legacy[-_ ]?replay[-_ ]?rules|"
        r"verified[-_ ]?byte[-_ ]?overlay",
        re.IGNORECASE,
    )),
)


def findings(repo):
    production = repo / BACKEND
    for path in sorted(production.rglob("*")):
        if not path.is_file():
            continue
        relative = path.relative_to(repo).as_posix()
        if path.name.lower() in REPLAY_NAMES:
            yield f"{relative}: project replay inventory"
        for label, pattern in PATTERNS:
            if pattern.search(path.name):
                yield f"{relative}: {label} in filename"
        if path.suffix.lower() not in SOURCE_KINDS:
            continue
        text = path.read_text(encoding="utf-8")
        for label, pattern in PATTERNS:
            for number, line in enumerate(text.splitlines(), start=1):
                if pattern.search(line):
                    yield f"{relative}:{number}: {label}"


def packaged_findings(jar):
    """Scan the shipped backend too, including constant pool strings and packaged templates."""
    with ZipFile(jar) as archive:
        visited = set()
        for info in archive.infolist():
            name = info.filename
            if info.is_dir() or not name.startswith(("com/modporter/rules/legacy/", "routes/legacy/")):
                continue
            if name in visited:
                yield f"{name}: duplicate backend entry"
            visited.add(name)
            if Path(name).name.lower() in REPLAY_NAMES:
                yield f"{name}: project replay inventory"
            text = archive.read(info).decode("utf-8", errors="replace")
            for label, pattern in PATTERNS:
                if pattern.search(name) or pattern.search(text):
                    yield f"{name}: {label} in packaged backend"
        if not any(name.endswith(".class") for name in visited):
            yield "Missing legacy backend classes"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--jar", type=Path, help="Also check the packaged backend")
    args = parser.parse_args()
    violations = list(findings(args.repo.resolve()))
    if args.jar:
        violations.extend(packaged_findings(args.jar))
    if violations:
        print("\n".join(violations))
        raise SystemExit("Legacy Forge rule scope check failed")
    print("Legacy Forge production rule scope check passed")


if __name__ == "__main__":
    main()
