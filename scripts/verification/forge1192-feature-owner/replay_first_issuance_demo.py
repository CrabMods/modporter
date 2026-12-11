"""Owner-operated CountPlacement 5/8 smoke test, not a project-selectable verifier."""
from pathlib import Path
import os
import subprocess
import sys

from deployment_native_issuer import (OPENSSL, ROUTE, LANE, Workspace, authority_file,
                                       issue, subject_role, verifier_id)
from managed_exact_native_evidence import (
    ManagedNativeEvidence, OwnerAdmission, _digest_file, _hash, _json, _require)
from measure_forge_stock_context import measure_stock_scope
from verify_forge_scoped_feature_evidence import forge_feature_verifier

ROOT = Path(__file__).resolve().parent
BIND = ".modporter/forge1192-feature-datagen"
MAVEN = BIND + "/maven/org/modporter/compat/forge1192-feature-datagen-runtime/1.0.1/forge1192-feature-datagen-runtime-1.0.1"
LINK = ("\napply from: '" + BIND + "/jarjar.gradle'\n").encode()


def fingerprint(entries):
    return _hash("".join(f"{path}\t{digest}\n" for path, digest in sorted(entries.items())).encode("ascii"))


def walk(root):
    return {p.relative_to(root).as_posix(): _digest_file(p) for p in root.rglob("*") if p.is_file()}


def publish(path, payload):
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_NOFOLLOW | os.O_CREAT | os.O_EXCL, 0o600), "wb") as out:
        out.write(payload)


def main():
    if len(sys.argv) != 10:
        raise SystemExit("usage: replay_first_issuance_demo.py measure|native|issue SOURCE STAGES BUILDS JDK STOCK STORE MANIFEST ISSUER_DIRECTORY")
    mode, *args = sys.argv[1:]
    sources, stages, builds, jdk, stock, store, cli_manifest, signing = map(lambda p: Path(p).resolve(), args)
    files = tuple((name, ROOT / file) for name, file in (
        ("adapter", "deployment_native_issuer.py"), ("driver", Path(__file__).name),
        ("cache", "managed_exact_native_evidence.py"), ("measurer", "measure_forge_stock_context.py"),
        ("verifier", "verify_forge_scoped_feature_evidence.py"), ("stock-runner", "run_stock_demo_fixture.py")))
    if mode == "measure":
        print(verifier_id(files))
        return
    argv = (str(jdk/"bin/java"), "-Xmx640m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=2",
            "@"+str(stock/"libraries/net/minecraftforge/forge/1.19.2-43.5.0/unix_args.txt"), "nogui")
    modern, target = (), ()
    for row in cli_manifest.read_text(encoding="ascii").splitlines():
        fields = row.split("\t")
        if fields[0] in {"modern","target"}:
            path = Path(fields[2])
            _require(fields[1] == _digest_file(path), "Compiler digest differs before native build")
            if fields[0] == "modern": modern += (path,)
            else: target += (path,)
    _require(len(modern) == 4 and len(target) == 6, "No complete ordered compiler closure")
    gradle = builds/"canonical-real-build.raw"
    runtime = stages/"alpha"/"unsigned-build-input"/(MAVEN+".jar")
    actual = tuple((n, builds/n/"build/libs"/f"{n}-all.jar") for n in ("alpha", "beta"))

    def subjects():
        compiler = _hash("".join(str(len(group))+"\n"+"".join(_digest_file(p)+"\n" for p in group) for group in (modern,target)).encode("ascii"))
        result = []
        for label, _ in actual:
            stage = stages/label
            built = builds/label
            orig = walk(sources/label)
            measured = walk(stage/"unsigned-build-input")
            participants = set(measured) - set(orig)
            _require(participants == {BIND+"/jarjar.gradle", MAVEN+".jar", MAVEN+".pom"},
                     "Unexpected link intent stage files")
            _require(all(_digest_file(built/p) == dig for p, dig in measured.items()), "Compiler input differs from staging")
            linked = (stage/"unsigned-build-input/build.gradle").read_bytes()
            _require(linked.endswith(LINK), "Bad build link intent")
            advertised = dict(row.split("\t", 1) for row in (stage/"UNSIGNED-STAGE.tsv").read_text().splitlines())
            _require(advertised.get("schema") == "modporter-unsigned-stage-v1", "Not a staging descriptor")
            measured["build.gradle"] = _hash(linked[:-len(LINK)])
            measured["build-link-intent"] = _hash(LINK)
            s = Workspace(label, fingerprint(orig), fingerprint(measured), compiler, _digest_file(runtime))
            _require((advertised["source"], advertised["target"], advertised["sdk"], advertised["runtime"]) == s.digests(),
                     "Staging descriptor differs from physically measured files")
            result.append(s)
        return tuple(result)

    outcomes = []
    for n, count in (("alpha",5),("beta",8)):
        ns = "modporter_feature_probe_"+n
        prefix = ns+"/worldgen/"
        outcomes.append((ns,{
          prefix+"configured_feature/probe.json":{"type":"minecraft:no_op","config":{}},
          prefix+"placed_feature/probe.json":{"feature":ns+":probe","placement":[{"type":"minecraft:count","count":count}]}}))
    policy = forge_feature_verifier(expected_arguments=argv, consumers=(("mods/alpha.jar","alpha"),("mods/beta.jar","beta")),
                                     runtime_coordinate=("org.modporter.compat","forge1192-feature-datagen-runtime","1.0.1"),
                                     expected_outputs=outcomes, native_module_id="modporter_feature_datagen_runtime")

    def measure():
        old = tuple((f"{n}-original-{i}",sources/n/p) for n,_ in actual for i,p in enumerate(sorted(walk(sources/n))))
        new = tuple((f"{n}-staged-{i}",stages/n/"unsigned-build-input"/p)
                    for n,_ in actual for i,p in enumerate(sorted(walk(stages/n/"unsigned-build-input"))))
        harness = tuple((n+"-probe", builds/n/f"src/main/java/modprobe/{n}/Probe.java") for n,_ in actual)
        harness += tuple((n+"-metadata", builds/n/"src/main/resources/META-INF/mods.toml") for n,_ in actual)
        harness += tuple((n+"-settings", builds/n/"settings.gradle") for n,_ in actual)
        base = measure_stock_scope(route=ROUTE,lane=LANE,original_files=old,staged_files=new,
          target_sdk=target[1],runtime=runtime,executable_artifacts=actual,java_home=jdk,stock_install=stock,
          managed_verifier_files=files+harness+(("forgegradle-output",gradle),)
            + tuple((f"compiler-{i}",p) for i,p in enumerate(modern+target)),approved_argv=argv)
        from dataclasses import replace
        return replace(base, tool_and_input_roles=base.tool_and_input_roles+tuple(map(subject_role, subjects())))

    def launch(directory, _):
        _require(mode == "native" and not signing.exists(), "Signing material must not exist during the demo build/run")
        p=subprocess.run([sys.executable,"-B",str(ROOT/"run_stock_demo_fixture.py"),str(stock),str(jdk/"bin/java"),
                          str(directory),str(actual[0][1]),str(actual[1][1]),str(gradle)], capture_output=True,timeout=165)
        publish(directory/"issuer-launch.raw",p.stdout+p.stderr)
        _require(p.returncode==0, (p.stdout+p.stderr)[-7000:].decode("utf-8","replace"))

    # Store is deployment-owned. Modes and approvals are not accepted from any manifest.
    admission=OwnerAdmission(store,ROUTE,LANE,measure,policy,launch)
    managed=ManagedNativeEvidence(admission)
    if mode == "native":
        existing = managed.find()
        result = existing if existing is not None else managed.run_and_remember()
        print("NATIVE_HIT" if existing else "NATIVE_FIRST", result.fingerprint, result.raw_stdout_sha, result.output_manifest_sha)
        return
    _require(mode == "issue" and signing.is_dir(), "Only sign independently verified prior native results")
    pin=(signing/"approved-verifier.sha256").read_text(encoding="ascii").strip()
    key=signing/"key.pem"
    results=issue(admission, subjects, files, pin, key)
    publish(signing/"owner.conf",authority_file(key,pin))
    for n,record in results.items():
        publish(signing/(n+".witness"),record)
        print("DETACHED_WORKSPACE_RECEIPT",n,_hash(record))


if __name__ == "__main__":
    main()
