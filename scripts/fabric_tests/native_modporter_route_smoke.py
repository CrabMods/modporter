#!/usr/bin/env python3
"""Run the real ModPorter Kotlin entry point on a Fabric-only source fixture."""
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

slice_cp, base_jar, scripts, *candidate = sys.argv[1:]
sys.path.insert(0, scripts)
from fabric.route import MOD_FILE, RECEIPT, build_template, settings_template, scan

with TemporaryDirectory() as td:
    w = Path(td)
    src = w / "input"
    src.mkdir()
    lock = w / "sdk-lock.json"
    wrapper = b"not a runnable wrapper, source-only fixture bytes"
    build = {"loader":"0.16.14","loom":"1.14.4","gradle":"9.2.1",
             "gradle_sha256":"2"*64,"wrapper_jar_sha256":sha256(wrapper).hexdigest()}
    lock.write_text(json.dumps({"schema":1,"targets":{"1.21.1":build,
                  "26.1.2":{**build,"loader":"0.18.6","loom":"1.15.5","gradle":"9.4.0"}}}))
    def put(rel, raw):
        p = src / rel
        p.parent.mkdir(parents=True,exist_ok=True)
        p.write_bytes(raw if isinstance(raw,bytes) else raw.encode())
    put("build.gradle", build_template("1.20.1"))
    put("settings.gradle", settings_template("fixturemod"))
    put("gradle.properties","minecraft_version=1.20.1\nloader_version=0.14.21\nloom_version=1.14.4\nmaven_group=demo\nmod_version=1.0.0\n")
    put("gradle/wrapper/gradle-wrapper.properties","distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n")
    put("gradle/wrapper/gradle-wrapper.jar",wrapper)
    put("gradlew","#!/bin/sh\nexit 89\n")
    put("gradlew.bat","@exit 89\n")
    put(MOD_FILE,json.dumps({"schemaVersion":1,"id":"fixturemod","version":"1.0.0","environment":"server",
                  "depends":{"minecraft":"1.20.1","fabricloader":">=0.14.21","java":">=17"},
                  "entrypoints":{"server":["demo.Example"]}}))
    put("src/main/java/demo/Example.java","""package demo;
import net.fabricmc.api.DedicatedServerModInitializer;
public final class Example implements DedicatedServerModInitializer {
    @Override
    public void onInitializeServer() {}
}
""")
    original = scan(src)
    def java(*args, good=True):
        r=subprocess.run(["java",f"-Djava.io.tmpdir={w}","-cp",slice_cp+os.pathsep+base_jar,"com.modporter.cli.MainKt",*map(str,args)],
                         cwd=w,capture_output=True,text=True,timeout=20)
        assert (r.returncode==0)==good, (args,r.returncode,r.stdout,r.stderr)
        return r.stdout+r.stderr
    h1=w/"h1"
    h2=w/"h2"
    pyout=w/"python-original"
    target=["--src",src,"--from","fabric@1.20.1","--to","fabric@1.21.1","--fabric-sdk-lock",lock,"--out",h1]
    assert "fabric@1.20.1 -> fabric@1.21.1 [EXPERIMENTAL]" in java("routes")
    route_plan=java("plan","--src",src,"--from","auto","--to","fabric@26.1.2")
    assert "1. fabric-1.20.1-to-fabric-1.21.1 [EXPERIMENTAL]" in route_plan
    assert "2. fabric-1.21.1-to-fabric-26.1.2 [EXPERIMENTAL]" in route_plan
    assert "--experimental" in java("port",*target,good=False)
    assert not h1.exists()
    assert "planned_only" in java("port","--experimental","--dry-run",*target)
    assert not h1.exists()
    assert "NOT_VERIFIED" in java("port","--experimental",*target)
    assert json.loads((h1/RECEIPT).read_text())["build"]=="NOT_RUN"
    subprocess.run([sys.executable,"-B",str(Path(scripts)/"fabric_port.py"),"port","--src",str(src),
                    "--to","1.21.1","--lock",str(lock),"--out",str(pyout)],cwd=w,check=True,capture_output=True)
    assert scan(pyout)==scan(h1)
    next_args=["--src",h1,"--from","fabric@1.21.1","--to","fabric@26.1.2","--fabric-sdk-lock",lock,"--out",h2]
    assert "--original" in java("port","--experimental",*next_args,good=False)
    assert not h2.exists()
    assert "NOT_VERIFIED" in java("port","--experimental",*next_args,"--original",src)
    assert json.loads((h2/RECEIPT).read_text())["build"]=="NOT_RUN"
    assert scan(src)==original
    print("PASS actual Kotlin ModPorter routes, composed plan, gated H1/H2 port, no-write dry-run, exact standalone parity")
    if candidate:
        actual = Path(candidate[0])
        candidate_before = scan(actual)
        output = w / "candidate-must-not-write"
        seen_results = java("port", "--experimental", "--src", actual, "--from", "fabric@1.20.1",
                            "--to", "fabric@1.21.1", "--fabric-sdk-lock", lock, "--out", output, good=False)
        assert "Fabric source migration refused:" in seen_results and not output.exists(), seen_results
        assert scan(actual) == candidate_before
        print("AUTHORED CANDIDATE (unchanged) " + seen_results.strip().splitlines()[-1])
    print("SCOPE source-only fixture with real route selector/provider; no game, Forge test, or native acceptance")
