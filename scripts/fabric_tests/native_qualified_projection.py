#!/usr/bin/env python3
"""Run ONLY on locally held, independently reviewed H1 data and a built CLI.

No game, author code, project Gradle task, AP, network or other route is run.
The fixture has to be supplied by the caller; the CLI does not approve it.
"""
from argparse import ArgumentParser
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
from fabric.route import scan, tree_digest


def check(test, reason):
    if not test:
        raise RuntimeError(reason)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--classpath", required=True, help="absolute CLI class path")
    for option in ("src", "lock", "profile", "intent"):
        parser.add_argument("--"+option, type=Path, required=True)
    for option in ("profile", "intent"):
        parser.add_argument("--trusted-"+option+"-sha256", required=True)
    args = parser.parse_args()
    check(all(Path(x).is_absolute() and Path(x).is_file() for x in args.classpath.split(os.pathsep)),
          "explicit JARs required")
    for key in ("src", "lock", "profile", "intent"):
        src = getattr(args, key)
        check(src.is_absolute() and src.resolve(strict=True) == src, "use canonical absolute "+key)
    src = args.src
    before = tree_digest(scan(src))
    with TemporaryDirectory(prefix="qualified-h1-cli-") as tmp:
        work = Path(tmp).resolve()
        out = work/"output"
        cli = ["java", "-XX:ActiveProcessorCount=2", "-Xmx512m", "-Djava.io.tmpdir="+str(work),
               "-cp", args.classpath, "com.modporter.cli.MainKt", "port", "--experimental",
               "--from", "fabric@1.20.1", "--to", "fabric@1.21.1", "--src", str(src),
               "--fabric-sdk-lock", str(args.lock), "--fabric-h1-profile", str(args.profile),
               "--trusted-fabric-h1-profile-sha256", args.trusted_profile_sha256]
        approval = ["--fabric-h1-intent", str(args.intent), "--trusted-fabric-h1-intent-sha256",
                    args.trusted_intent_sha256]
        target = ["--out", str(out)]

        def execute(command, error=None):
            result = subprocess.run(command, cwd=work, capture_output=True, encoding="utf-8", timeout=480)
            if error:
                check(result.returncode != 0 and error in result.stderr, error+": "+result.stderr)
                check(not out.exists(), "negative control left partial output")
            else:
                check(result.returncode == 0, result.stderr)
                return result.stdout

        execute(cli + target, "Source output requires")
        execute(cli[:-1] + ["0"*64, "--dry-run"], "SHA-256 mismatch")
        execute(cli + ["--dry-run", "--fabric-yarn-class-preflight", str(args.profile)], "cannot use Yarn")
        execute(cli + ["--dry-run", "--original", str(src)], "cannot use Yarn")
        execute(["fabric@26.1.2" if s == "fabric@1.21.1" else s for s in cli] + ["--dry-run"],
                "Qualified projection needs explicit")
        preview = json.loads(execute(cli + ["--dry-run"]))
        check(not out.exists() and preview["status"] == "REVIEW_REQUIRED", "unguarded approval")
        reviewed = args.intent.read_bytes()
        check(preview["review_sha256"] == args.trusted_intent_sha256 == sha256(reviewed).hexdigest()
              and preview["review_document_utf8"].encode("utf-8") == reviewed, "operator review differs")
        # This denial is stronger than a bad SHA: the changed document has a
        # matching pin, but does not describe the exact measured delta.
        altered = work/"changed-intent.json"
        doc = json.loads(reviewed)
        doc["delta"] = []
        altered.write_bytes((json.dumps(doc)+"\n").encode())
        execute(cli + [approval[0], str(altered), approval[2], sha256(altered.read_bytes()).hexdigest()] + target,
                "generated impact differs")
        report = execute(cli + approval + target)
        standalone = execute([sys.executable, "-B", str(SCRIPTS/"fabric_h1_projection.py"),
                              "plan", "--src", str(src), "--to", "1.21.1", "--lock", str(args.lock),
                              "--profile", str(args.profile), "--trusted-profile-sha256", args.trusted_profile_sha256,
                              "--intent", str(args.intent), "--trusted-intent-sha256", args.trusted_intent_sha256])
        check(standalone == report, "embedded and independent rules differ")
        projected = json.loads(report)
        check(projected["status"] == "SOURCE_PROJECTION_ONLY" and projected["handoff"] == "NOT_ADMITTED",
              "projection was mislabelled")
        check(projected["effective_target_graph"] == "NOT_VERIFIED" and
              all(projected[x] == "NOT_RUN" for x in ("artifact_build", "linux_candidate", "linux_headless")),
              "unearned acceptance")
        check(tree_digest(scan(out)) == projected["projected_tree_sha256"], "output tree digest changed")
        check(tree_digest(scan(src)) == projected["source_tree_sha256"] == before, "source tree changed")
        print("PASS: qualified H1 CLI preview, exact intent, six refusal controls, source parity")
        print("RULES:", projected["rules_sha256"])
        print("OUTPUT TREE:", projected["projected_tree_sha256"])
        print("COMPILE (no AP):", projected["javac_21_without_processors"])


if __name__ == "__main__":
    main()
