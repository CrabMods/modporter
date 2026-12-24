"""Build backends/forge-1.20.1-to-forge-1.19.2/src/main/resources/routes/forge1201to1192/srg-1192.tsv.gz from the 1.19.2 SDK TSRG."""

from __future__ import annotations

import argparse
import gzip
import os
from pathlib import Path


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tsrg", type=Path, help="Explicit path to srg_to_official_1.19.2.tsrg")
    args = parser.parse_args()

    repo = Path(__file__).resolve().parents[1]
    out_path = repo / "backends/forge-1.20.1-to-forge-1.19.2/src/main/resources/routes/forge1201to1192/srg-1192.tsv.gz"
    out_path.parent.mkdir(parents=True, exist_ok=True)

    tsrg_file: Path | None = args.tsrg.resolve() if args.tsrg else None
    if tsrg_file is not None and not tsrg_file.is_file():
        raise FileNotFoundError(f"Explicit TSRG file not found: {tsrg_file}")
    if tsrg_file is None:
        candidates: list[Path] = []
        search_roots = [repo / "build/forge1192-backport/sdk"]
        gradle_home = os.environ.get("GRADLE_USER_HOME")
        if gradle_home:
            search_roots.append(Path(gradle_home) / "caches/forge_gradle")
        for root in search_roots:
            if root.exists():
                candidates.extend(root.rglob("srg_to_official_1.19.2.tsrg"))
                candidates.extend(root.rglob("*1.19.2*mappings*.tsrg*"))
        tsrg_file = next((p for p in candidates if "1.19.2" in str(p) and p.is_file() and p.suffix == ".tsrg"), None)
    if tsrg_file is None:
        raise FileNotFoundError(
            "Could not find 1.19.2 SRG->Official TSRG file yet. "
            "Pass --tsrg or run prepare_forge1192_backport_sdk.py first."
        )

    rows: list[str] = []
    current_class: str | None = None
    with tsrg_file.open("r", encoding="utf-8") as f:
        for raw in f:
            line = raw.rstrip("\r\n")
            if not line or line.startswith("tsrg2"):
                continue
            if not line.startswith("\t"):
                parts = line.split()
                if len(parts) >= 2:
                    # srg_to_official: <obf_or_srg> <official> -> use official dotted name
                    current_class = parts[1].replace("/", ".")
                continue
            if current_class is None:
                continue
            if line.startswith("\t\t"):
                continue
            parts = line.strip().split()
            if len(parts) == 2:
                # Field: <srg_name> <moj_name>
                srg_name, moj_name = parts
                if srg_name.startswith("f_") or srg_name.startswith("field_"):
                    rows.append(f"F\t{current_class}\t{moj_name}\t\t{srg_name}")
            elif len(parts) == 3:
                # Method: <srg_name> <desc> <moj_name>
                srg_name, desc, moj_name = parts
                if srg_name.startswith("m_") or srg_name.startswith("func_"):
                    rows.append(f"M\t{current_class}\t{moj_name}\t{desc}\t{srg_name}")

    rows.sort()
    with gzip.open(out_path, "wt", encoding="utf-8", newline="\n") as out:
        for r in rows:
            out.write(r + "\n")
    print(f"Wrote {len(rows)} entries from {tsrg_file} -> {out_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
