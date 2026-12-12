"""Offline real-CLI Yarn export controls with private, independently pinned evidence."""
import argparse
import json
import os
from pathlib import Path
from shutil import copytree
import subprocess
import sys
from tempfile import TemporaryDirectory

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from fabric.route import RECEIPT, digest, scan, tree_digest
from fabric.yarn_layout import JAR
from fabric_yarn_export import KIND, check_tree
from fabric_yarn_independent import PROTECTED


def check(condition, detail):
    if not condition:
        raise RuntimeError(detail)


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--classpath", required=True)
    for key in ("src", "lock", "profile", "intent", "projection", "toolchain", "receipt", "out"):
        parser.add_argument("--" + key, type=Path, required=True)
    for key in ("profile", "intent", "receipt"):
        parser.add_argument("--trusted-" + key + "-sha256", required=True)
    args = parser.parse_args()
    check(all(Path(p).is_absolute() for p in args.classpath.split(os.pathsep)), "absolute classpath required")
    check(args.out.is_absolute() and not args.out.exists() and not args.out.is_symlink(), "new output required")
    check(all(p.resolve(strict=True) == p for p in (args.src, args.lock, args.profile, args.intent,
                                                   args.projection, args.toolchain, args.receipt)),
          "canonical inputs required")
    check(digest(args.receipt.read_bytes()) == args.trusted_receipt_sha256, "wrong receipt")
    receipt = json.loads(args.receipt.read_bytes())
    plan = json.loads(args.projection.read_bytes())
    controls = receipt["inputs"]["control_sha256"]
    check({k: digest(getattr(args, k).read_bytes()) for k in ("profile", "intent", "projection", "toolchain")}
          | {"sdk": digest(args.lock.read_bytes())} == controls, "inconsistent verification")
    before = scan(args.src)
    with TemporaryDirectory() as tmp:
        work = Path(tmp).resolve()
        command = ["java", "-XX:ActiveProcessorCount=2", "-Xmx384m", "-cp", args.classpath,
                   "com.modporter.cli.MainKt", "port", "--experimental", "--src", str(args.src),
                   "--from", "fabric@1.20.1", "--to", "fabric@1.21.1", "--fabric-sdk-lock", str(args.lock),
                   "--fabric-h1-profile", str(args.profile), "--trusted-fabric-h1-profile-sha256",
                   args.trusted_profile_sha256, "--fabric-h1-intent", str(args.intent),
                   "--trusted-fabric-h1-intent-sha256", args.trusted_intent_sha256]
        extra = ["--fabric-yarn-plan", str(args.projection), "--fabric-yarn-toolchain", str(args.toolchain),
                 "--fabric-yarn-verification", str(args.receipt), "--trusted-fabric-yarn-verification-sha256",
                 args.trusted_receipt_sha256]
        target = ["--out", str(args.out)]

        def invoke(options, expected=None):
            proc = subprocess.run(command + options, cwd=work, capture_output=True, text=True, timeout=480)
            if expected is None:
                check(proc.returncode == 0, proc.stderr)
                return json.loads(proc.stdout)
            check(proc.returncode != 0 and expected in proc.stderr, expected + ": " + proc.stderr)
            check(not args.out.exists() and not args.out.is_symlink(), "partial output on refusal")

        invoke(target, "not a completed source port")
        invoke(target + extra + ["--dry-run"], "without --dry-run")
        invoke(target + extra[0:2], "together")
        invoke(target + extra + ["--require-h1-build"], "cannot use Yarn preflight")
        bad = "0" * 64 if extra[-1] != "0" * 64 else "1" * 64
        invoke(target + extra[:-1] + [bad], "input SHA-256 mismatch")
        wrong = work / "different-plan.json"
        wrong.write_bytes(args.projection.read_bytes() + b"\n")
        invoke(target + [extra[0], str(wrong)] + extra[2:], "input SHA-256 mismatch")
        clone = work / "different-verification"
        copytree(args.receipt.parent, clone)
        selector = clone / "logs/selectors.log"
        selector.write_bytes(selector.read_bytes() + b"changed")
        invoke(target + extra[:5] + [str(clone / args.receipt.name)] + extra[6:], "input SHA-256 mismatch")
        result = invoke(target + extra)
        tree = scan(args.out)
        check_tree(before, tree, plan)
        check(set(tree) == {p.relative_to(args.out).as_posix() for p in args.out.rglob("*") if p.is_file()},
              "hidden extra files")
        check(RECEIPT not in tree and [k for k in tree if k.lower().endswith(".jar")] == [JAR],
              "unexpected binary or handoff")
        check(result["kind"] == KIND and result["status"] == "SOURCE_ONLY" and
              result["artifact_build"] == "NOT_RUN" and all(result.get(k) == v for k, v in PROTECTED.items()) and
              result["control_sha256"] == controls and result["inputs_sha256"] == receipt["inputs_sha256"] and
              result["verification_receipt_sha256"] == args.trusted_receipt_sha256 and
              result["projected_files"] == len(tree) and result["output_tree_sha256"] == tree_digest(tree) and
              result["source_tree_sha256"] == tree_digest(before) and result["changes"] == len(plan["changes"]) and
              result["rules_sha256"] == plan["rules_sha256"] and before == scan(args.src),
              "source-only verification mismatch")
        print(json.dumps(result, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
