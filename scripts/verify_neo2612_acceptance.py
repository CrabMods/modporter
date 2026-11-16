"""Audit one 26.1.2 candidate's actual build, datagen and three native lanes.

This is a per-candidate checkpoint. It does not certify the route's complete
11-case regression or detailed gameplay behavior.
"""
import argparse
import hashlib
import json
from pathlib import Path
import xml.etree.ElementTree as ET
import zipfile

from verify_strict_acceptance import bind_candidate_payload, tree_manifest


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def read(path):
    return json.loads(Path(path).read_text(encoding="utf-8-sig"))


def artifact(path):
    path = Path(path)
    require(path.is_file() and not path.is_symlink(), f"Missing or linked artifact: {path}")
    path = path.resolve(strict=True)
    return dict(path=str(path), sha256=sha(path), bytes=path.stat().st_size)


def verify_records(value):
    if isinstance(value, dict):
        if "path" in value and "sha256" in value and Path(value["path"]).is_absolute():
            current = artifact(value["path"])
            require(current["sha256"] == value["sha256"], f"Changed evidence: {value['path']}")
            if "bytes" in value:
                require(current["bytes"] == value["bytes"], f"Changed size: {value['path']}")
        for child in value.values():
            verify_records(child)
    elif isinstance(value, list):
        for child in value:
            verify_records(child)


SCENARIOS = {
    "server": ["target-jar-origin", "dedicated-server-ready-save-stop"],
    "gametest": ["target-jar-origin", "native-gametest-smoke"],
    "client": ["target-jar-origin", "client-world-ready", "creative-inventory-rendered",
               "mod-creative-tabs-all-rows-rendered"],
}


def verify_lane(directory, lane, jar_sha, mod_id):
    directory = Path(directory).resolve(strict=True)
    run = read(directory / "validation-run.json")
    require(run["passed"] is True and run["lane"] == lane, f"Failed/wrong lane: {lane}")
    require(all(v == 0 and not isinstance(v, bool) for v in run["exitResults"].values()
                if v is not None), f"Nonzero exit result: {lane}")
    verify_records(run)
    harness = read(directory / "harness.json")
    session = read(directory / "runtime-session.json")
    audit = read(directory / "log-audit.json")
    require(session["passed"] is True and session["runtimeExitValidated"] is True
            and session["harnessValidated"] is True and session["exitCode"] == 0,
            f"Native session did not exit successfully: {lane}")
    require(session["sessionId"] == harness["sessionId"]
            and session["harnessReceiptSha256"] == sha(directory / "harness.json"),
            f"Session/harness binding differs: {lane}")
    require(harness["allScenariosPassed"] is True and harness["failedCount"] == 0
            and harness["cleanupFailureCount"] == 0 and harness["processStartCount"] == 1
            and harness["worldLoadCount"] == 1, f"Incomplete native topology/scenarios: {lane}")
    require(harness["requestedScenarios"] == harness["observedScenarios"] == SCENARIOS[lane]
            and harness["scenarioCount"] == len(SCENARIOS[lane]), f"Wrong scenarios: {lane}")
    require(all(s["passed"] is True and s["cleanupPassed"] is True
                and s["unexecuted"] is False for s in harness["scenarios"]),
            f"Failed scenario or cleanup: {lane}")
    require(harness["target"]["modId"] == mod_id
            and harness["target"]["jarSha256"] == jar_sha
            and harness["target"]["originIsExpectedRegularJar"] is True,
            f"Wrong loaded JAR: {lane}")
    require(audit["passed"] is True and audit["findingCount"] == 0, f"Strict log failure: {lane}")
    verify_records(harness)
    verify_records(audit)
    snapshot = read(directory / "harness-source-manifest.json")
    require(run["harnessSource"]["unchanged"] is True
            and run["harnessSource"]["beforeRootSha256"] == run["harnessSource"]["afterRootSha256"]
            == snapshot["rootSha256"], f"Harness drift: {lane}")
    canonical = "".join(f"{f['path']}|{f['bytes']}|{f['sha256']}\n" for f in snapshot["files"])
    require(hashlib.sha256(canonical.encode()).hexdigest() == snapshot["rootSha256"],
            "Source manifest digest is inconsistent")
    require(len(snapshot["files"]) == snapshot["fileCount"], "Source manifest count differs")
    source_root = Path(snapshot["projectRoot"]).resolve()
    excluded = {"build", ".gradle", ".minecraft-mod-testing", ".modporter", ".agents"}
    live_paths = {p.relative_to(source_root).as_posix() for p in source_root.rglob("*")
                  if p.is_file() and p.relative_to(source_root).parts[0] not in excluded
                  and p.relative_to(source_root).as_posix() not in {"AGENTS.md", "mod-build.ps1", "mod-build.cmd"}}
    require(live_paths == {f["path"] for f in snapshot["files"]}, "Harness source file set changed")
    for file in snapshot["files"]:
        path = Path(snapshot["projectRoot"]) / file["path"]
        require(path.resolve().is_relative_to(Path(snapshot["projectRoot"]).resolve()),
                "Source manifest path escapes")
        require(sha(path) == file["sha256"] and path.stat().st_size == file["bytes"],
                f"Harness file changed after run: {path}")
    if lane == "client":
        trace = read(directory / "client-creative-render-trace.json")
        verify_records(trace)
        require(trace["sessionId"] == harness["sessionId"] and trace["targetModId"] == mod_id,
                "Creative trace session or target differs")
        for flag in ("registeredItemSetExactMatch", "occupiedSlotCoverageExact", "targetSlotCoverageExact",
                     "nativeScreenCloseObserved", "mousePositionRestored", "inventoryBaselineRestored"):
            require(trace[flag] is True, f"Creative trace invariant failed: {flag}")
        for screenshot in trace["screenshots"]:
            require(screenshot["asynchronousReadbackComplete"] is True
                    and screenshot["renderFramePostObserved"] is True
                    and screenshot["decodedPng"]["fullyDecoded"] is True,
                    "Incomplete native framebuffer capture")
        require(read(directory / "pristine-world-post-run.json")["passed"] is True,
                "Original saved-world fixture changed")
        for flag in ("naturalExitRequested", "nativeOverworldSaveObserved",
                     "integratedServerStoppedEventObserved", "serverPlayerStateRestored"):
            require(harness[flag] is True, f"Client state/save/exit missing: {flag}")
        require(harness["occupiedSlotCount"] == harness["occupiedSlotIconEvidenceCount"] > 0
                and harness["targetSlotCount"] == harness["targetSlotIconEvidenceCount"] > 0
                and harness["occupiedSlotIconExceptionCount"] == harness["targetSlotIconExceptionCount"] == 0,
                "Client icon coverage incomplete")
        require(len(list((directory / "screenshots").glob("*.png"))) == harness["screenshotCount"] > 0,
                "Client screenshot set incomplete")
    elif lane == "gametest":
        tests = ET.parse(directory / "gametest-results.xml").getroot()
        cases = tests.findall(".//testcase")
        require(len(cases) == 1 and cases[0].get("name") == "exact_jar_validation:modporter_smoke"
                and not any(tests.findall(".//" + name) for name in ("failure", "error", "skipped")),
                "Native GameTest JUnit result differs")
        classification = read(directory / "gametest-source-classification.json")
        require(classification["upstreamGameTestsDetected"] is False
                and classification["scannedFileCount"] > 0, "Smoke fallback not justified")
        verify_records(classification)
    else:
        require(harness["nativeOverworldSaveObserved"] is True
                and harness["serverStoppedEventObserved"] is True,
                "Server save or normal stop not observed")
    return dict(passed=True, receipt=artifact(directory / "validation-run.json"),
                sourceSha256=snapshot["rootSha256"], processStartCount=1, worldLoadCount=1,
                scenarioCount=len(SCENARIOS[lane]), unknownLogFindingCount=0)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("candidate", "input", "producer", "build-log", "datagen-evidence",
                 "server", "gametest", "client", "receipt"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    require(not args.receipt.exists(), "Refusing to overwrite sealed acceptance")
    project = args.candidate.resolve(strict=True)
    provenance = read(project / "MODPORTER-PROVENANCE.json")
    mod_id = provenance["candidate"]["modId"]
    jars = list((project / "build/libs").glob("*.jar"))
    require(len(jars) == 1, "Candidate archive must be unambiguous")
    jar = jars[0]
    jar_sha = sha(jar)
    require(sha(args.producer) == provenance["generator"]["jarSha256"], "Candidate producer drifted")
    build_log = args.build_log.read_text(encoding="utf-8-sig")
    require("BUILD SUCCESSFUL" in build_log
            and "modporter_build=passed profile=public command=build" in build_log,
            "Canonical candidate build did not pass")
    classes, _ = tree_manifest(project / "build/classes/java/main")
    resources, _ = tree_manifest(project / "build/resources/main")
    require(not any('.cache' in Path(n).parts for n in resources), "Datagen cache packaged")
    bind_candidate_payload(jar, {**classes, **resources})
    for source in provenance["generatedSupportSources"]:
        require(sha(project / source["path"]) == source["sha256"], "Generated support changed")
    require((project / "LICENSE").read_bytes() == (args.input / "LICENSE").read_bytes(),
            "Input license changed")
    inventory = read(project / ".modporter/source-sdk/inventory-current.json")
    for source in inventory["sourceFiles"]:
        require(sha(args.input / source["path"]) == source["sha256"], "Original Java input changed")
    datagen = read(args.datagen_evidence)
    require(datagen["passed"] is True and datagen["runtimeWarnErrorFatalCount"] == 0,
            "Datagen failed")
    require(Path(datagen["candidate"]).resolve() == project
            and sha(datagen["runtimeLog"]) == datagen["runtimeLogSha256"], "Datagen identity drift")
    require(len(datagen["files"]) == datagen["generatedJsonCount"] > 0, "No generated output")
    with zipfile.ZipFile(jar) as archive:
        for name, expected_sha in datagen["files"].items():
            require(sha(project / "src/generated/resources" / name) == expected_sha
                    and hashlib.sha256(archive.read(name)).hexdigest() == expected_sha,
                    f"Generated resource not bound to exact JAR: {name}")
    require(read(datagen["receipt"])["passed"] is True, "Datagen command failed")
    lanes = {lane: verify_lane(getattr(args, lane), lane, jar_sha, mod_id) for lane in SCENARIOS}
    require(len({v["sourceSha256"] for v in lanes.values()}) == 1, "Native harness differs between lanes")
    result = dict(schema="modporter.neo2612-candidate-strict-checkpoint.v1", passed=True,
                  target="neoforge@26.1.2", modId=mod_id, candidate=artifact(jar),
                  producer=artifact(args.producer), upstreamJavaFilesUnchanged=len(inventory["sourceFiles"]),
                  compiledClassEntries=len(classes), packagedResourceEntries=len(resources),
                  generatedJsonCount=datagen["generatedJsonCount"], lanes=lanes,
                  buildLog=artifact(args.build_log), datagenEvidence=artifact(args.datagen_evidence),
                  verifier=artifact(__file__),
                  verifierDependencies=[artifact(Path(__file__).with_name("verify_strict_acceptance.py"))],
                  scope="Per-candidate strict checkpoint; route-wide strict11 and detailed item behavior remain separate")
    args.receipt.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
