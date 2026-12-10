"""Reject reviewed benchmark identities and exact project replays in the production legacy backend."""

import argparse
from pathlib import Path
import re

BACKEND = Path("backends/forge-1.7.10-to-forge-1.8.9/src/main")
SOURCE_KINDS = {".kt", ".java", ".scala", ".groovy", ".kts", ".py", ".json", ".tsv", ".template", ".ktfrag"}
REPLAY_NAMES = {"author.tsv", "shared.tsv", "target.tsv", "delta.tsv"}
PATTERNS = (
    ("benchmark mod identity", re.compile(
        r"rfwindmills?|Forge1710To189Windmill|StevesProduction|steves[-_ ]?workshop|vswe[./]production|better[-_ ]?storage|"
        r"armou?rers?[-_ ]?workshop|schmoller[./]tubes|"
        r"gcewing[./]projectblue|project[-_ ]?blue|"
        r"buildcraft[-_ ]?additions|cuchaz[./](?:ships|cuchazinteractive)",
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
        if path.suffix not in SOURCE_KINDS:
            continue
        text = path.read_text(encoding="utf-8")
        for label, pattern in PATTERNS:
            for number, line in enumerate(text.splitlines(), start=1):
                if pattern.search(line):
                    yield f"{relative}:{number}: {label}"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[1])
    args = parser.parse_args()
    violations = list(findings(args.repo.resolve()))
    if violations:
        print("\n".join(violations))
        raise SystemExit("Legacy Forge rule scope check failed")
    print("Legacy Forge production rule scope check passed")


if __name__ == "__main__":
    main()
