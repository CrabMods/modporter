"""Validate first signed normal Port against the exact unsigned stage, with no rebuild."""
from pathlib import Path
import os
import subprocess
import sys

from managed_exact_native_evidence import _digest_file, _hash


def run():
    if len(sys.argv) != 9:
        raise SystemExit("usage: replay_first_signed_apply.py JAVA CLASSPATH SOURCE STAGES PREVIEW_MANIFESTS RUNTIME ISSUER NEW_OUTPUT")
    java, cp, *paths = sys.argv[1:]
    source, stages, manifests, runtime, issuer, out = map(lambda x:Path(x).resolve(),paths)
    out.mkdir(mode=0o700)
    for label in ("alpha","beta"):
        preview=(manifests/f"new-{label}.tsv").read_text()
        witness=issuer/f"{label}.witness"
        apply=out/f"{label}.tsv"
        apply.write_text(preview.replace("FEATURE_PRODUCER_PREVIEW","FEATURE_PRODUCER_CERTIFIED_APPLY")+
                         f"runtime\t{_digest_file(runtime)}\t{runtime}\nnative-witness\t{_digest_file(witness)}\t{witness}\n")
        planned = stages/label/"unsigned-build-input"
        original=source/label
        def digest(root):
            return {p.relative_to(root).as_posix():_digest_file(p) for p in root.rglob("*") if p.is_file()}
        source_inventory=digest(original)
        for variant, manifest, expected_rc in (("preview-no-copy", manifests/f"new-{label}.tsv", 1),
                                                 ("signed", apply, 0)):
            final=out/f"{label}-{variant}"
            command=[java,"-cp",cp,"com.modporter.cli.MainKt","port","--src",str(original),"--out",str(final),
               "--from","forge@1.20.1","--to","forge@1.19.2","--experimental","--offline","--no-resolve-deps",
               "--report",str(final)+".md","--rule-report",str(final)+".json","--route-rule-inputs",str(manifest)]
            if expected_rc==0:
                command.extend(("--owner-native-authority",str(issuer/"owner.conf")))
            env={k:v for k,v in os.environ.items() if not k.startswith("MODPORTER_") and
                 k not in {"CLASSPATH","JAVA_TOOL_OPTIONS","JDK_JAVA_OPTIONS","_JAVA_OPTIONS"}}
            p=subprocess.run(command,env=env,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=110)
            (out/f"{label}-{variant}.raw").write_bytes(p.stdout)
            if p.returncode!=expected_rc or digest(original)!=source_inventory:
                raise RuntimeError(p.stdout.decode(errors="replace"))
            if expected_rc:
                assert not final.exists() and not Path(str(final)+".json").exists() and not Path(str(final)+".md").exists()
                assert b"analysis-only" in p.stdout
            else:
                got=digest(final)
                witnessKey=".modporter/forge1192-feature-datagen/verified-native-witness.tsv"
                assert got.pop(witnessKey)==_digest_file(witness) and got==digest(planned)
            print(label,variant,p.returncode,_hash(p.stdout))


if __name__=="__main__":
    run()
