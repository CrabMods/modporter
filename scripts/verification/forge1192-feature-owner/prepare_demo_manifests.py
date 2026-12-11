"""Write two reviewed manifests from demo source, consuming no binary from the repo."""
import argparse
from pathlib import Path
from managed_exact_native_evidence import _digest_file


def main():
    a = argparse.ArgumentParser(description=__doc__)
    a.add_argument("--modern", type=Path, nargs=4, required=True)
    a.add_argument("--target", type=Path, nargs=6, required=True)
    a.add_argument("--sources", type=Path, required=True)
    a.add_argument("--new-manifest-directory", type=Path, required=True)
    p = a.parse_args()
    p.new_manifest_directory.mkdir(mode=0o700)
    for n in ("alpha","beta"):
        root = p.sources.resolve(strict=True)/n
        values = ["profile\tPUBLISHER_1201_TO_FORGE_435_FEATURE_PRODUCER_PREVIEW"]
        values += [f"source\t{_digest_file(f)}\t{f.relative_to(root).as_posix()}" for f in sorted(root.rglob("*")) if f.is_file()]
        for role, group in (("modern",p.modern),("target",p.target)):
            for item in group:
                item = item.resolve(strict=True)
                values.append(f"{role}\t{_digest_file(item)}\t{item}")
        (p.new_manifest_directory/f"new-{n}.tsv").write_text("\n".join(values)+"\n",encoding="ascii")


if __name__ == "__main__":
    main()
