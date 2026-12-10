#!/usr/bin/env python3
"""Exercise the production Kotlin Fabric CLI H2 admission (fixture only)."""
import json
import os
from pathlib import Path
import subprocess
import sys

slice_cp, base_jar, scripts = sys.argv[1:]
sys.path[:0] = [str(Path(scripts) / "fabric_tests"), scripts]
from test_fabric_handoff import FabricHandoffTests
from fabric.route import RECEIPT, scan

t = FabricHandoffTests()
t.setUp()
try:
    mid, binding = t.h1()
    jar, receipt, pin = t.make_inputs(mid, binding)
    src_before = scan(t.src)
    mid_before = scan(mid)
    target = t.root / "jvm-stage-two"
    direct = t.root / "python-stage-two"
    opts = t.admission(jar, receipt, pin)
    common = ("--src", mid, "--from", "fabric@1.21.1", "--to", "fabric@26.1.2",
              "--experimental", "--fabric-sdk-lock", t.lock, "--out", target, "--original", t.src)

    def java(*args, good=True):
        actual = subprocess.run(
            ["java", f"-Djava.io.tmpdir={t.root}", "-cp", slice_cp + os.pathsep + base_jar,
             "com.modporter.cli.MainKt", "port", *map(str, args)],
            cwd=t.root, capture_output=True, text=True, timeout=30)
        assert (actual.returncode == 0) == good, (actual.returncode, actual.stdout, actual.stderr)
        return json.loads(actual.stdout) if good else actual.stderr

    # Reject missing/implicit evidence, bad independent hash, and untrusted bytes.
    assert "requires explicit" in java(*common, *opts[1:], good=False)
    assert "Supply --first-jar" in java(*common, "--require-h1-build", good=False)
    assert "does not match the supplied trusted pin" in java(*common, *t.admission(jar, receipt, "0" * 64), good=False)
    assert not target.exists()

    h1_opts = ("--src", t.src, "--from", "fabric@1.20.1", "--to", "fabric@1.21.1",
               "--experimental", "--out", target, "--fabric-sdk-lock", t.lock)
    assert "only supported on the second hop" in java(*h1_opts, *opts, good=False)
    # An explicit alternate route with no contradictory loader evidence exercises
    # only the option guard, before the alternate backend is entered.
    alternate = t.root / "empty-explicit-route-fixture"
    alternate.mkdir()
    wrong_route = ("--src", alternate, "--from", "forge@1.20.1", "--to", "neoforge@1.21.1", "--out", target)
    assert "only for the Fabric source provider" in java(*wrong_route, *opts, good=False)
    assert list(alternate.iterdir()) == []
    assert "cannot be used with --fabric-yarn-class-preflight" in java(
        *common, *opts, "--dry-run", "--fabric-yarn-class-preflight", receipt, good=False)
    assert not target.exists()

    preview = java(*common, *opts, "--dry-run")
    assert preview["planned_only"] and not preview["output_written"]
    assert not target.exists() and preview["build"] == "NOT_RUN"

    old = jar.read_bytes()
    jar.write_bytes(old + b"changed")
    assert "archive bytes do not match the trusted receipt" in java(*common, *opts, good=False)
    assert not target.exists()
    jar.write_bytes(old)

    primary = java(*common, *opts)
    direct_run = t.cli("port", mid, direct, "26.1.2", t.src, handoff=opts)
    assert direct_run.returncode == 0, direct_run.stderr
    assert primary == json.loads(direct_run.stdout) == json.loads((target / RECEIPT).read_bytes())
    assert primary["first_hop_build_handoff"] == preview["first_hop_build_handoff"]
    assert primary["first_hop_build_handoff"]["archive_check"] == "STRUCTURE_ONLY"
    assert primary["build"] == "NOT_RUN" and primary["strict"] == "NOT_VERIFIED"
    assert scan(target) == scan(direct)
    assert scan(t.src) == src_before and scan(mid) == mid_before
    print("PASS real JVM Fabric H2: opted-in archive binding, no-output dry-run, byte-identical Python delegation")
    print("PASS real JVM refusals: no explicit/incomplete evidence, wrong independent hash, H1/wrong loader, conflicting Yarn proof, changed JAR")
    print("SCOPE fixture evidence only; no actual H1 build, Gradle, game, or Strict")
finally:
    t.doCleanups()
