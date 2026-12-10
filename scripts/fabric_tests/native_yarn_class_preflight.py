#!/usr/bin/env python3
"""Exercise the actual JVM command; fixture mappings are not publisher evidence."""
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

slice_cp, base_jar, scripts, *authored_source = sys.argv[1:]
sys.path.insert(0, scripts)
from fabric.route import MOD_FILE, build_template, settings_template, tree_digest, scan

OLD = "net/minecraft/demo/Old"
NEW = "net/minecraft/demo/New"
PIVOT = "net/minecraft/class_123"
REASON = "Yarn sources need verified named/official mappings and per-use checks"

with TemporaryDirectory() as td:
    w = Path(td)
    src = w / "input"
    src.mkdir()
    lock = w / "sdk-lock.json"
    wrapper = b"source-only wrapped fixture"
    pin = {"loader":"0.16.14","loom":"1.14.4","gradle":"9.2.1", "gradle_sha256":"2"*64,
           "wrapper_jar_sha256":sha256(wrapper).hexdigest()}
    lock.write_text(json.dumps({"schema":1,"targets":{"1.21.1":pin,"26.1.2":pin}}))
    sdk_args = ["--to", "fabric@1.21.1", "--fabric-sdk-lock", lock]
    def put(rel, data):
        p = src / rel
        p.parent.mkdir(parents=True,exist_ok=True)
        p.write_bytes(data if isinstance(data,bytes) else data.encode())
    def jars(path, version, internal):
        with ZipFile(path,"w") as zip:
            zip.writestr("META-INF/MANIFEST.MF",f"Manifest-Version: 1.0\nMinecraft-Version-Id: {version}\n")
            zip.writestr("mappings/mappings.tiny",f"tiny\t2\t0\tintermediary\tnamed\nc\t{PIVOT}\t{internal}\n")
    def run(*args, directory=src):
        result=subprocess.run(["java",f"-Djava.io.tmpdir={w}","-cp",slice_cp+os.pathsep+base_jar,
                               "com.modporter.cli.MainKt","port","--experimental","--src",str(directory),
                               "--from","fabric@1.20.1",*map(str,sdk_args),"--out",str(out),*map(str,args)],
                              cwd=w,capture_output=True,text=True,timeout=20)
        return result
    out = w/"must-not-write"
    build = build_template("1.20.1")
    prop = "minecraft_version=1.20.1\nloader_version=0.14.21\nloom_version=1.14.4\nmaven_group=demo\nmod_version=1.0.0\n"
    put("build.gradle",build)
    put("settings.gradle",settings_template("fixturemod"))
    put("gradle.properties",prop)
    put("gradle/wrapper/gradle-wrapper.properties","distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n")
    put("gradle/wrapper/gradle-wrapper.jar",wrapper)
    put("gradlew","#!/bin/sh\nexit 89\n")
    put("gradlew.bat","@exit 89\n")
    doc={"schemaVersion":1,"id":"fixturemod","version":"1.0.0","environment":"server",
         "depends":{"minecraft":"1.20.1","fabricloader":">=0.14.21","java":">=17"},
         "entrypoints":{"server":["demo.Example"]}}
    put(MOD_FILE,json.dumps(doc))
    put("src/main/java/demo/Example.java","""package demo;
import net.fabricmc.api.DedicatedServerModInitializer;
public final class Example implements DedicatedServerModInitializer {
    @Override
    public void onInitializeServer() {}
}
""")
    config=w/"yarn.json"
    source=w/"s.jar"; target=w/"t.jar"
    jars(source,"1.20.1",OLD); jars(target,"1.21.1",NEW)
    mapping={"contract":"modporter.fabric-yarn-class-preflight.v1",
             "source":{"revision":"1.20.1+build.10","archive":"s.jar","sha256":sha256(source.read_bytes()).hexdigest()},
             "target":{"revision":"1.21.1+build.3","archive":"t.jar","sha256":sha256(target.read_bytes()).hexdigest()},
             "descriptors":[f"([L{OLD};)V"]}
    config.write_text(json.dumps(mapping))
    option = ["--fabric-yarn-class-preflight", config]
    plain=run("--dry-run")
    assert plain.returncode==0 and "planned_only" in plain.stdout and not out.exists(),plain
    unavailable=run("--dry-run",*option)
    assert unavailable.returncode and "existing Yarn source blocker" in unavailable.stderr,unavailable
    put("gradle.properties",prop+"yarn_mappings=1.20.1+build.10\n")
    put("build.gradle",build.replace("mappings loom.officialMojangMappings()",
              'mappings "net.fabricmc:yarn:${project.yarn_mappings}:v2"'))
    put(MOD_FILE,json.dumps(dict(doc,mixins=["fixture.mixins.json"], depends=doc["depends"]|{"fixturelib":"*"})))
    before=scan(src)
    plain=run("--dry-run")
    assert plain.returncode and REASON in plain.stderr and "Yarn blocker detail" not in plain.stderr,plain
    joined=run("--dry-run",*option)
    assert joined.returncode and not joined.stdout and not out.exists(),joined
    assert all(x in joined.stderr for x in (REASON,"Mixin targets/refmaps", "additional dependencies", "unreviewed Gradle build shape")),joined
    evidence=json.loads(next(l.split("Yarn blocker detail: ",1)[1] for l in joined.stderr.splitlines() if "Yarn blocker detail: " in l))
    assert evidence["descriptors"]==[{"source_named":f"([L{OLD};)V","intermediary":f"([L{PIVOT};)V","target_named":f"([L{NEW};)V"}],evidence
    assert evidence["input_tree_sha256"]==tree_digest(before)
    assert all(evidence[k]=="NOT_CHECKED" for k in ("member_exists","source_use","effective_gradle_mappings","mixin")),evidence
    assert evidence["build"]=="NOT_RUN" and evidence["strict"]=="NOT_VERIFIED",evidence
    no_dry_run=run(*option)
    assert no_dry_run.returncode and "pass --dry-run" in no_dry_run.stderr and not out.exists(),no_dry_run
    mapping["target"]["archive"]="absent.jar"
    config.write_text(json.dumps(mapping)); absent=run("--dry-run",*option)
    assert absent.returncode and REASON in absent.stderr and "Yarn class preflight refused" in absent.stderr, absent
    assert "Yarn blocker detail" not in absent.stderr
    mapping["target"]["archive"]="t.jar"
    mapping["target"]["sha256"]="0"*64
    config.write_text(json.dumps(mapping)); bad_digest=run("--dry-run",*option)
    assert bad_digest.returncode and "SHA-256 differs" in bad_digest.stderr and "Yarn blocker detail" not in bad_digest.stderr,bad_digest
    mapping["source"]["revision"]="1.20.1+build.999"
    config.write_text(json.dumps(mapping)); mismatch=run("--dry-run",*option)
    assert mismatch.returncode and "differs from the authored declaration" in mismatch.stderr and "Yarn blocker detail" not in mismatch.stderr,mismatch
    assert scan(src)==before and not out.exists()
    print("JVM ACTIVE ROUTE: plain unchanged; opt-in blocker detail attached; no output/admission; missing/digest/coordinate/dry-run gates PASS")
    if authored_source:
        actual=Path(authored_source[0]); input_before=scan(actual)
        mapping["source"]["revision"]="1.20.1+build.10"
        mapping["source"]["archive"]="absent-publisher-source.jar"
        config.write_text(json.dumps(mapping))
        blocked=run("--dry-run",*option,directory=actual)
        assert blocked.returncode and "absent-publisher-source.jar" in blocked.stderr and REASON in blocked.stderr,blocked
        assert "Yarn blocker detail" not in blocked.stderr and not out.exists() and scan(actual)==input_before
        print("AUTHORED INPUT: matching textual Yarn rev still cannot attach detail without exact independently reviewed pair")
