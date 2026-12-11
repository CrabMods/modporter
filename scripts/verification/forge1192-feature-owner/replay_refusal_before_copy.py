"""Run real normal CLI refusal controls against an operator-staged reviewed workspace.

No private receipt/key is needed. Provide the genuine pinned artifacts in the same
order as the existing reviewed apply manifest. Run only with a new output folder.
"""
import argparse
import base64
from pathlib import Path
import os
import subprocess

from deployment_native_issuer import OPENSSL
from managed_exact_native_evidence import _digest_file, _hash


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", type=Path, required=True)
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--runtime", type=Path, required=True)
    parser.add_argument("--modern", type=Path, nargs=4, required=True)
    parser.add_argument("--target", type=Path, nargs=6, required=True)
    parser.add_argument("--scratch", type=Path, required=True)
    a = parser.parse_args()
    source = a.source.resolve(strict=True)
    scratch = a.scratch.resolve()
    if scratch == source or source in scratch.parents:
        parser.error("scratch must be outside the project")
    scratch.mkdir(mode=0o700)
    project_files = lambda: {p.relative_to(source).as_posix(): _digest_file(p) for p in source.rglob("*") if p.is_file()}
    original = project_files()
    rows = ["profile\tPUBLISHER_1201_TO_FORGE_435_FEATURE_PRODUCER_CERTIFIED_APPLY"]
    rows.extend(f"source\t{dig}\t{name}" for name, dig in sorted(original.items()))
    for role, artifacts in (("modern", a.modern), ("target", a.target), ("runtime", [a.runtime])):
        for artifact in artifacts:
            artifact = artifact.resolve(strict=True)
            rows.append(f"{role}\t{_digest_file(artifact)}\t{artifact}")
    # Owner config and detached bytes intentionally don't use any live/production key.
    # For directly runnable real no-copy controls, missing/ambient/manifest attempts
    # must refuse before the absent witness could be accepted.
    key = scratch / "ephemeral.pem"
    subprocess.run([OPENSSL, "genpkey", "-algorithm", "ED25519", "-out", str(key)], check=True)
    public = subprocess.check_output([OPENSSL, "pkey", "-in", str(key), "-pubout", "-outform", "DER"])
    key.unlink()
    cfg = scratch / "owner.conf"
    cfg.write_bytes(b"schema\tmodporter-owner-native-authority-v1\npublic-key\t" +
                    base64.b64encode(public) + b"\napprove\tforge1201-forge1192\tpre-world-feature-datagen\nverifier\t" +
                    _hash(b"test-only-id").encode("ascii") + b"\n")
    cfg.chmod(0o600)
    detached = scratch / "untrusted-unsigned.witness"
    detached.write_bytes(b"not a signed receipt\n")
    detached_row = f"native-witness\t{_digest_file(detached)}\t{detached}"
    for tag, owner, supplied, expect in (
        ("ambient-only", False, (detached_row,), "No separately selected owner native authority"),
        ("missing-witness", True, (), "Missing verified native feature witness"),
        ("manifest-selects-authority", True, (f"authority\t{_digest_file(cfg)}\t{cfg}",), "Unknown reviewed rule record"),
    ):
        out, report, rules, manifest = (scratch / (tag + s) for s in (".out", ".md", ".json", ".tsv"))
        manifest.write_text("\n".join([*rows, *supplied]) + "\n", encoding="ascii")
        command = [str(a.java.resolve()), "-cp", a.classpath, "com.modporter.cli.MainKt", "port",
                   "--src", str(source), "--out", str(out), "--from", "forge@1.20.1", "--to", "forge@1.19.2",
                   "--experimental", "--offline", "--no-resolve-deps", "--report", str(report),
                   "--rule-report", str(rules), "--route-rule-inputs", str(manifest)]
        if owner:
            command.extend(("--owner-native-authority", str(cfg)))
        env = {k: v for k, v in os.environ.items() if not k.startswith("MODPORTER_") and
               k not in {"CLASSPATH", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"}}
        env["MODPORTER_NATIVE_AUTHORITY_CONFIG"] = str(cfg)
        p = subprocess.run(command, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=110)
        (scratch / (tag + ".raw")).write_bytes(p.stdout)
        if p.returncode != 1 or expect.encode() not in p.stdout or any(x.exists() for x in (out, report, rules)) or project_files() != original:
            raise RuntimeError(f"Expected refusal before copy: {tag} (exit {p.returncode})")
        print(tag, p.returncode, _hash(p.stdout), "NO_COPY")


if __name__ == "__main__":
    main()
