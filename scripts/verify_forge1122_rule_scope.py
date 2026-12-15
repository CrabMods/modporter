"""Reject benchmark mod identities, exact replays, and reflection APIs in the Forge 1.8.9 -> 1.12.2 backend."""

import argparse
from pathlib import Path
import re
from zipfile import ZipFile

BACKEND = Path("backends/forge-1.8.9-to-forge-1.12.2/src/main")
SOURCE_KINDS = {
    ".kt", ".java", ".scala", ".groovy", ".kts", ".py", ".json", ".tsv",
    ".template", ".ktfrag", ".rules", ".jtxt", ".txt",
}
REPLAY_NAMES = {"author.tsv", "shared.tsv", "target.tsv", "delta.tsv"}

PATTERNS = (
    ("benchmark mod identity", re.compile(
        r"bigtrees|karob|vidaj|infiniteinvo|funwayguy|archmagus|agadar|"
        r"paint[-_ ]?this|paintthis|pau101|battlegear|mine[-_ ]?and[-_ ]?blade|"
        r"hydraulicraft|k4unl|k4lib|zeldaswordskills|coolalias|"
        r"automagy|tuhljin|lootpp|lootplusplus|tmtravlr|intangible|emoniph",
        re.IGNORECASE,
    )),
    ("exact project replay", re.compile(
        r"exact[-_ ]?source[-_ ]?replay|legacy[-_ ]?replay[-_ ]?rules|"
        r"verified[-_ ]?byte[-_ ]?overlay",
        re.IGNORECASE,
    )),
    ("forbidden reflection API", re.compile(
        r"java\.lang\.reflect|java/lang/reflect|"
        r"Class\.forName|java/lang/Class\.forName|"
        r"\bgetDeclaredField\b|\bgetDeclaredMethod\b|\bgetDeclaredConstructor\b|"
        r"(?:\.|\b)(?:getField|getMethod)\s*\(\s*\"|"
        r"java/lang/Class\.(?:getField|getMethod)|"
        r"\bsetAccessible\b|"
        r"ReflectionHelper|ObfuscationReflectionHelper|"
        r"MethodHandles\.privateLookupIn|\bunreflect\b|sun\.misc\.Unsafe",
    )),
)


def findings(repo: Path):
    production = repo / BACKEND
    if not production.is_dir():
        return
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


def packaged_findings(jar: Path):
    """Scan the shipped backend too, including constant pool strings and packaged templates."""
    with ZipFile(jar) as archive:
        visited = set()
        for info in archive.infolist():
            name = info.filename
            if info.is_dir() or not name.startswith(("com/modporter/rules/forge189to1122/", "routes/forge189to1122/")):
                continue
            if name in visited:
                yield f"{name}: duplicate backend entry"
            visited.add(name)
            if Path(name).name.lower() in REPLAY_NAMES:
                yield f"{name}: project replay inventory"
            raw = archive.read(info)
            # Scan UTF-8 decoded text AND printable ASCII chunks from .class constant pools
            text = raw.decode("utf-8", errors="replace")
            for label, pattern in PATTERNS:
                if pattern.search(name) or pattern.search(text):
                    yield f"{name}: {label} in packaged backend"
        if not any(name.endswith(".class") for name in visited):
            yield "Missing forge189to1122 backend classes"


def ported_findings(ported_dir: Path):
    """Verify generated modporter1122 compat sources in a ported mod contain zero reflection."""
    reflection_only = PATTERNS[2][1]
    for path in sorted(ported_dir.rglob("*.java")):
        normalized = path.as_posix().replace("\\", "/")
        if "/modporter1122/" not in normalized:
            continue
        text = path.read_text(encoding="utf-8", errors="replace")
        for number, line in enumerate(text.splitlines(), start=1):
            if reflection_only.search(line):
                yield f"{path}:{number}: forbidden reflection API in generated compat"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--jar", type=Path, help="Also check the packaged backend JAR")
    parser.add_argument("--ported-dir", type=Path, help="Check generated modporter1122 compat files for reflection")
    args = parser.parse_args()
    violations = list(findings(args.repo.resolve()))
    if args.jar:
        violations.extend(packaged_findings(args.jar))
    if args.ported_dir:
        violations.extend(ported_findings(args.ported_dir))
    if violations:
        print("\n".join(violations))
        raise SystemExit("Forge 1.8.9 -> 1.12.2 rule scope / zero-reflection check failed")
    print("Forge 1.8.9 -> 1.12.2 rule scope and zero-reflection check passed")


if __name__ == "__main__":
    main()
