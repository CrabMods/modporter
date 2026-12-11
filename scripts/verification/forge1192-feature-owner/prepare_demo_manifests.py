"""Write two reviewed manifests from demo source, consuming no binary from the repo."""
import argparse
import json
from pathlib import Path
from managed_exact_native_evidence import _digest_file


def main():
    a = argparse.ArgumentParser(description=__doc__)
    a.add_argument("--modern", type=Path, nargs=4)
    a.add_argument("--target", type=Path, nargs=6)
    a.add_argument("--sources", type=Path, required=True)
    a.add_argument("--new-manifest-directory", type=Path, required=True)
    a.add_argument("--resolved-inputs", type=Path, help="Exact input resolution JSON from the local measured resolver")
    p = a.parse_args()
    if p.resolved_inputs:
        if p.modern or p.target:
            a.error("Use the resolver JSON or both explicit classpaths")
        r = json.loads(p.resolved_inputs.read_text(encoding="ascii"))
        if r["schema"] != "modporter-local-exact-input-resolution-v1" or r["bootstrapRuntimeOnly"]:
            a.error("Expected resolution with the finished runtime")
        groups = []
        for role, n in (("modern",4),("target",6)):
            rows = r[role]
            paths = [Path(row["path"]) for row in rows]
            if len(rows) != n or any(_digest_file(f) != row["sha256"] for f,row in zip(paths,rows)):
                a.error("Compiler input changed after local resolution")
            groups.append(paths)
        p.modern, p.target = groups
    elif not (p.modern and p.target):
        a.error("Provide both --modern and --target or --resolved-inputs")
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
