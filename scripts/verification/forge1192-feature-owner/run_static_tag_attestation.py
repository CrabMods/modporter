"""Owner-operated static tags: typed source staging -> complete guarded native -> detached issue."""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import urlparse

from deployment_native_issuer import authority_file, issue, subject_role, verifier_id
from static_tag_subjects import materialize, read_stage
from managed_exact_native_evidence import MeasuredRun, OwnerAdmission, Outcome, ManagedNativeEvidence, _digest_file, _hash, _json, _require

ROUTE="forge1201-forge1192"
LANE="validated-server-static-tag-datagen"
HERE=Path(__file__).resolve().parent
GUARD=HERE
guard=GUARD/"guarded-forge-exec.init.gradle"
validator=GUARD/"fingerprint_forge_prelaunch.py"
spec=importlib.util.spec_from_file_location("forge_full_executable_closure",validator)
probe=importlib.util.module_from_spec(spec)
spec.loader.exec_module(probe)


def contents(root):
    return {p.relative_to(root).as_posix():_digest_file(p) for p in sorted(root.rglob("*")) if p.is_file()}


def flat(rows):
    return _hash("".join(f"{k}\t{d}\n" for k,d in sorted(rows.items())).encode("ascii"))


def read_classpath(path):
    result=[]
    for line in path.read_text().splitlines():
        h,s=line.split("\t")
        p=Path(s)
        _require(_digest_file(p)==h,"Named proof classpath drift")
        result.append((p,h))
    return result


def main():
    a=argparse.ArgumentParser(description=__doc__)
    a.add_argument("mode",choices=("verifier-pin","roundtrip"))
    for name in ("gradle","jdk","cache","seed","universal","output","stage-authority","stage-classpath","verifier-pin"):
        a.add_argument("--"+name,type=Path,required=False)
    a.add_argument("--subject",nargs=2,action="append",metavar=("SOURCE","UNSIGNED_TSV"))
    opts=a.parse_args()
    files=tuple((role,HERE/name) for role,name in (
        ("scope-runner",Path(__file__).name),("stage-descriptor","static_tag_subjects.py"),("native-issuer","deployment_native_issuer.py"),
        ("native-cache","managed_exact_native_evidence.py"),("javaexec-init",guard.name),("closure-hasher",validator.name),
        ("gradle-template","runtime-template/build.gradle"),("settings-template","runtime-template/settings.gradle"),
        ("mod-template","runtime-template/mods.toml")))
    if opts.mode=="verifier-pin":
        print(verifier_id(files)); return
    gradle,jdk,cache,seed,univ,owned,early_auth,classpath,approval=(
        p.resolve() for p in (opts.gradle,opts.jdk,opts.cache,opts.seed,opts.universal,opts.output,
                               opts.stage_authority,opts.stage_classpath,opts.verifier_pin))
    _require(opts.subject is not None and 1<=len(opts.subject)<=2, "Supply one or two reviewed source/manifest pairs")
    inputs=tuple((Path(o).resolve(strict=True),Path(m).resolve(strict=True)) for o,m in opts.subject)
    _require(all(o not in owned.parents and owned!=o and not m.is_relative_to(o) for o,m in inputs),
             "Owner destination or manifest lies inside the project")
    approved=approval.read_text().strip()
    _require(approved==verifier_id(files),"Deployment verifier configuration differs")
    _require(not owned.exists(),"Expected isolated new deployment evidence")
    owned.mkdir(mode=0o700)
    evidence=owned/"observations"
    evidence.mkdir(mode=0o700)
    signing=owned/"issuer"
    scoped=owned/"isolated-build"
    stagings=owned/"stages"
    stagings.mkdir(mode=0o700)
    release=_digest_file(univ)
    _require(release=="a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75","Wrong native Forge distribution")
    stage_cp=classpath.read_text(encoding="utf-8").strip()
    stage_tool=tuple(Path(c) for c in stage_cp.split(os.pathsep))
    _require(all(p.is_absolute() and p.resolve(strict=True)==p for p in stage_tool),"Stage tool classpath not physically controlled")
    def stage_tool_pins():
        return [(str(p),flat(contents(p)) if p.is_dir() else _digest_file(p)) for p in stage_tool]
    frozen_tool=stage_tool_pins()
    proxy=urlparse(os.environ.get("HTTPS_PROXY",""))
    _require(proxy.hostname and proxy.port and not proxy.username and not proxy.password,"Wrong deployment proxy")
    flags=tuple(f"-D{s}.proxy{k}={v}" for s in ("https","http") for k,v in (("Host",proxy.hostname),("Port",proxy.port)))
    args=(str(gradle),"-p",str(scoped),"-g",str(cache),"--offline","--no-daemon","--max-workers=1",
          *flags,"-Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts","-I",str(guard),"runData")
    env={k:v for k,v in os.environ.items() if k in {"PATH","LANG","HOME","TMPDIR","TZ","LC_ALL","USER","LOGNAME"}}
    env.update(JAVA_HOME=str(jdk),FORGE_AUTH_MAVEN=str(seed), FULL_FORGE_OFFICIAL_SEED=str(seed))
    allowed_roots=(cache.parent,seed,scoped,jdk)
    roles=":".join(map(str,allowed_roots))
    python=Path(sys.executable).resolve(strict=True)
    for index,(root,manifest) in enumerate(inputs):
        with (stagings/f"subject-{index}.stage.raw").open("xb") as stdout:
            subprocess.run([str(jdk/"bin/java"),"-cp",stage_cp,"com.modporter.rules.backport.Forge1192OwnerStaticTagStage",
                str(manifest),str(root),str(early_auth),str(stagings/f"subject-{index}")],
                env=env,stdout=stdout,stderr=subprocess.STDOUT,check=True,timeout=120)
    def checked():
        answer=tuple(read_stage(root,stagings/f"subject-{i}",f"subject-{i}") for i,(root,_) in enumerate(inputs))
        _require(all(s.admission.runtime==release for s in answer),"Different reviewed Forge runtime")
        _require(all(s.modern==answer[0].modern and s.target==answer[0].target for s in answer),"Mixed typed compiler closures")
        return answer
    created=checked()
    row,tar=created[0].modern,created[0].target
    expected=materialize(created,scoped,HERE/"runtime-template")
    source_tree=contents(scoped/"src")
    with (owned/"compile.raw").open("xb") as stdout:
        subprocess.run([str(gradle),"-p",str(scoped),"-g",str(cache),"--offline","--no-daemon",
                       "--max-workers=1","compileJava","processResources"],env=env,
                       stdout=stdout,stderr=subprocess.STDOUT,check=True,timeout=120)

    def subjects():
        current=checked()
        _require(current==created and contents(scoped/"src")==source_tree and stage_tool_pins()==frozen_tool,
                 "Owner stage, verifier tools, or actual runtime source changed")
        return tuple(s.admission for s in current)

    def run(where,mode,expected_hash=None):
        output=where/"generated-tags"
        vector=where/"prepared-vector.json"
        verified=where/"verified-closure.json"
        extra={"mode":mode,"vector":str(vector),"python":str(python),"validator":str(validator),"roots":roles,
          "verified-closure":str(verified),"output-target":str(output),"output-parent":str(owned)}
        if expected_hash is not None: extra["expected"]=expected_hash
        argv=[*args,f"-PscopedTagsOutput={output}",*(f"-Dmodporter.launch.{k}={v}" for k,v in extra.items())]
        with (where/"actual.raw").open("xb") as f:
            p=subprocess.run(argv,env=env,stdout=f,stderr=subprocess.STDOUT,timeout=150)
        (where/"outcome.json").write_bytes(_json({"exit":p.returncode})+b"\n")
        return vector,verified,p.returncode

    setup=owned/"initial-capture"
    setup.mkdir()
    vector,_,rc=run(setup,"capture")
    raw=(setup/"actual.raw").read_bytes()
    _require(rc!=0 and b"MODPORTER_CAPTURED_REAL_FORGE_JVM_ARGS_AND_ABORTED_BEFORE_VM" in raw
              and b"ModLauncher running:" not in raw and not (setup/"generated-tags").exists(),"Capture unexpectedly started JVM")
    canonical=probe.closure(vector,allowed_roots,output_target=setup/"generated-tags",output_parent=owned)
    canonical_bytes=_json(canonical)+b"\n"
    expected_sha=_hash(canonical_bytes)
    (setup/"expected-closure.json").write_bytes(canonical_bytes)
    print("COMPLETE_PRELAUNCH_CLOSURE",expected_sha,len(canonical["classpath"]),len(canonical["modulePath"]),
          len(canonical["legacy"]["ordered"]),len(canonical["assetObjects"]),flush=True)

    # This is a different approved-document digest: swapping two genuinely present
    # legacy entries. The guard runs through the actual JavaExec prelaunch boundary.
    wrong=dict(canonical,legacy=dict(canonical["legacy"]))
    entries=list(canonical["legacy"]["ordered"])
    entries[0],entries[1]=entries[1],entries[0]
    wrong["legacy"]["ordered"]=entries
    bad_sha=_hash(_json(wrong)+b"\n")
    negative=owned/"changed-order-refusal"
    negative.mkdir()
    changed,verified,rc=run(negative,"guard",bad_sha)
    raw=(negative/"actual.raw").read_bytes()
    _require(rc!=0 and changed.is_file() and not verified.exists() and not (negative/"generated-tags").exists()
             and b"MODPORTER_REJECTED_NATIVE_BEFORE_VM" in raw and b"ModLauncher running:" not in raw,
             "Changed legacy classpath expectation did not fail before VM")
    print("CHANGED_LEGACY_ORDER_REFUSED_BEFORE_VM",_digest_file(negative/"actual.raw"),flush=True)

    def measure():
        current=probe.closure(vector,allowed_roots,output_target=setup/"generated-tags",output_parent=owned)
        _require(_json(current)+b"\n"==canonical_bytes,"Physical executable closure changed before or after launch")
        ws=subjects()
        exe=contents(scoped/"build/classes/java/main")
        resources=contents(scoped/"build/resources/main")
        _require(set(exe)=={p.removeprefix("main/java/").removesuffix(".java")+".class" for p in source_tree if p.startswith("main/java/") and p.endswith(".java")} and
                 set(resources)=={"META-INF/mods.toml"},"Native executable roots changed")
        artifacts=tuple((f"class-{i}",v) for i,v in enumerate(exe.values()))+(("mods-toml",resources["META-INF/mods.toml"]),)
        tools=tuple((role,_digest_file(p)) for role,p in files)+tuple(map(subject_role,ws))
        tools+=tuple((role,_digest_file(p)) for role,p in (
            ("full-prelaunch",setup/"expected-closure.json"),("gradle-complete-build",scoped/"build.gradle"),
            ("gradle-settings",scoped/"settings.gradle"),("gradle-launcher",gradle),("guard-python",python),
            ("forge-publisher",univ)))
        tools+=(("generic-stage-tool",_hash(_json(frozen_tool))),("runtime-source-closure",_hash(_json(source_tree))),
                ("stage-authority",_digest_file(early_auth)))
        return MeasuredRun(ROUTE,LANE,_hash(_json([s.original for s in ws])),
          _hash(_json([s.staged for s in ws])),tar[0][1],release,artifacts,tools,_hash(_json([args,env])))

    def launch(result, measured):
        _require(not signing.exists(),"Key must not exist for runtime validation")
        (result/"prelaunch-canonical.json").write_bytes(_json(measured.canonical())+b"\n")
        run(result,"guard",expected_sha)

    def verify(result,measured):
        _require((result/"prelaunch-canonical.json").read_bytes()==_json(measured.canonical())+b"\n",
          "Fresh measured evidence differs from the recorded launch")
        raw=result/"actual.raw"
        b=raw.read_bytes()
        p=result/"outcome.json"
        got=result/"verified-closure.json"
        _require(got.read_bytes()==canonical_bytes,"JavaExec before-VM candidate was not exact")
        observed={f.relative_to(result/"generated-tags").as_posix():json.loads(f.read_text())
                  for f in (result/"generated-tags").rglob("*.json")}
        _require(json.loads(p.read_text())=={"exit":0} and b"BUILD SUCCESSFUL" in b and
                 b.count(b"MODPORTER_OWNER_STATIC_TAGS_REGISTERED")==1 and b"ModLauncher running:" in b
                 and b"PHYSICAL_PRELAUNCH_CLOSURE" in b and observed==expected
                 and not re.search(br"/(?:ERROR|FATAL)\]|FAILED|Exception in thread",b),"Scoped native proof failed")
        return Outcome(p,_digest_file(raw),_hash(_json(observed)))

    authority=OwnerAdmission(evidence,ROUTE,LANE,measure,verify,launch)
    cache_role=ManagedNativeEvidence(authority)
    first=cache_role.run_and_remember()
    _require(cache_role.find()==first,"Exact managed native result could not be reopened")
    print("NEW_VALIDATED_NATIVE_WITH_COMPLETE_JAVAEXEC_CLOSURE",first.fingerprint,first.raw_stdout_sha,first.output_manifest_sha,flush=True)
    old=os.umask(0o077)
    try:
        signing.mkdir(mode=0o700)
        key=signing/"key.pem"
        subprocess.run(["/usr/bin/openssl","genpkey","-algorithm","ED25519","-out",str(key)],check=True)
        try:
            signed=issue(authority,subjects,files,approved,key,route=ROUTE,lane=LANE)
            (signing/"owner.conf").write_bytes(authority_file(key,approved,route=ROUTE,lane=LANE))
            for n,b in signed.items(): (signing/(n+".witness")).write_bytes(b)
        finally:
            key.unlink(missing_ok=True)
    finally:
        os.umask(old)
    print("COMPLETE_CLOSURE_DETACHED_RECEIPTS",*(_hash(b) for b in signed.values()))


if __name__=="__main__":
    main()
