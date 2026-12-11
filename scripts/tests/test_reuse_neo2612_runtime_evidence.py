"""Check the existing exact-JAR route's launch-or-reuse decision."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import reuse_neo2612_runtime_evidence as reuse


def put(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value), encoding="utf-8")
    return path


def seal_fake_server(root, config, directory):
    # Structurally complete server-lane fixture, consumed by the real verify_lane.
    # This does not claim to run FML; the integration test counts the existing launcher callback.
    import verify_neo2612_acceptance as audit

    harness_file = root / "fixtures.txt"
    row = dict(path=harness_file.name, bytes=harness_file.stat().st_size, sha256=audit.sha(harness_file))
    source_hash = hashlib.sha256(f'{row["path"]}|{row["bytes"]}|{row["sha256"]}\n'.encode()).hexdigest()
    manifest = put(directory / "harness-source-manifest.json",
                   dict(projectRoot=str(root), rootSha256=source_hash, fileCount=1, files=[row]))
    identity = reuse.target_identity(config, root)
    scenarios = audit.SCENARIOS["server"]
    harness = put(directory / "harness.json", dict(
        sessionId="native-fixture", allScenariosPassed=True, failedCount=0, cleanupFailureCount=0,
        processStartCount=1, worldLoadCount=1, scenarioCount=len(scenarios),
        requestedScenarios=scenarios, observedScenarios=scenarios,
        scenarios=[dict(id=name, passed=True, cleanupPassed=True, unexecuted=False) for name in scenarios],
        target=dict(modId=identity["modId"], jarSha256=identity["targetJar"],
                    originIsExpectedRegularJar=True, runtimeModJarInventory=[]),
        nativeOverworldSaveObserved=True, serverStoppedEventObserved=True))
    session = put(directory / "runtime-session.json", dict(
        passed=True, runtimeExitValidated=True, harnessValidated=True, exitCode=0,
        sessionId="native-fixture", harnessReceiptSha256=audit.sha(harness)))
    baseline = put(directory / "original-source-baseline.json", dict(
        originalSourceVerified=True, expectedContentManifest={}, originalSource={}))
    warning = put(directory / "log-audit.json", dict(
        passed=True, findingCount=0, runtimeWarningPolicy="functional-warnings-block.v1"))
    return put(directory / "validation-run.json", dict(
        passed=True, lane="server", sourceModule="", targetConfig=audit.artifact(config),
        exitResults=dict(runtimeSession=0, strictLogAudit=0, originalSourceBaselineUnchanged=0,
                         harnessSourceUnchanged=0, pristineWorldPostRun=None),
        artifacts=[audit.artifact(p) for p in (harness, session, baseline, warning, manifest)],
        harnessSource=dict(unchanged=True, beforeRootSha256=source_hash, afterRootSha256=source_hash)))


class RuntimeEvidenceReuseTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.work = Path(temp.name).resolve()
        self.root = self.work / "validation"
        self.root.mkdir()
        (self.root / "fixtures.txt").write_text("suite v1")
        self.gradle = self.work / "gradle"
        for dirname in ("caches/modules-2/files-2.1", "caches/modules-2/metadata-2", "wrapper/dists"):
            (self.gradle / dirname).mkdir(parents=True)
            (self.gradle / dirname / "pin").write_text("pinned")
        self.java = self.work / "java"
        self.java.mkdir()
        (self.java / "release").write_text("jdk25")
        self.source = self.work / "source"
        self.source.mkdir()
        (self.source / "original.java").write_text("source")
        self.gradle_env = patch.dict(os.environ, {"GRADLE_USER_HOME": str(self.gradle)})
        self.gradle_env.start()
        self.addCleanup(self.gradle_env.stop)
        patcher = patch.dict(os.environ)
        patcher.start()
        self.addCleanup(patcher.stop)
        os.environ.pop("MODPORTER_PRIVATE_FRAMEWORK_ROOT", None)
        self.evidence = self.root / "build/validation-evidence"
        self.config = self.root / "build/request/target.properties"
        self.content = put(self.root / "build/request/items.json", dict(expectedRegisteredItemIds=[]))
        self.set_target("same payload")
        self.request = dict(
            offline=True, validationRoot=str(self.root), javaHome=str(self.java), targetConfig=str(self.config),
            inputRoot=str(self.source), originalSourceRoot=str(self.source), sourceModule="",
            acceptedGameTestSourceRoot="", proofFiles=[])
        self.request_file = put(self.root / "build/request/reuse.json", self.request)

    def set_target(self, payload, suffix="", extra=""):
        jar = self.root / f"build/request/mod{suffix}.jar"
        jar.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(jar, "w") as archive:
            archive.writestr(zipfile.ZipInfo("metadata"), payload)
        self.config.write_text(
            f"targetModId=example\ntargetJarPath={jar.as_posix()}\ntargetJarSha256={reuse.digest_file(jar)}\n"
            f"expectedContentManifestPath={self.content.as_posix()}\n"
            f"expectedContentManifestSha256={reuse.digest_file(self.content)}\nruntimeDependencies={extra}\n",
            encoding="utf-8")
        return jar

    def test_byte_identical_jar_at_a_new_path_reuses_existing_audited_evidence(self):
        old = self.evidence / "server-001"
        seal_fake_server(self.root, self.config, old)
        current = reuse.context_fingerprint(self.request)
        reuse.remember(old, "server", current)
        first = Path(self.config.read_text().splitlines()[1].split("=", 1)[1])
        second = first.with_name("same-bytes-different-location.jar")
        second.write_bytes(first.read_bytes())
        config2 = self.config.with_name("target-other.properties")
        config2.write_text(self.config.read_text().replace(first.as_posix(), second.as_posix()))
        later = reuse.context_fingerprint(dict(self.request, targetConfig=str(config2)))
        self.assertEqual(current["fingerprint"], later["fingerprint"])
        self.assertEqual(reuse.find_reusable(self.evidence, "server", later)["evidenceDirectory"], str(old))

    def test_jar_dependency_fixture_and_jdk_drift_are_not_reused(self):
        old = self.evidence / "server-001"
        seal_fake_server(self.root, self.config, old)
        current = reuse.context_fingerprint(self.request)
        reuse.remember(old, "server", current)
        self.set_target("changed payload")
        self.assertIsNone(reuse.find_reusable(self.evidence, "server", reuse.context_fingerprint(self.request)))
        self.set_target("same payload")
        for file in (self.root / "fixtures.txt", self.java / "release",
                     self.gradle / "caches/modules-2/files-2.1/pin",
                     self.gradle / "caches/modules-2/metadata-2/pin"):
            old_text = file.read_text()
            file.write_text(old_text + " changed")
            self.assertNotEqual(current["fingerprint"], reuse.context_fingerprint(self.request)["fingerprint"])
            file.write_text(old_text)

    def test_edited_or_failed_evidence_and_unpinned_coordinates_get_no_hit(self):
        old = self.evidence / "server-001"
        run_path = seal_fake_server(self.root, self.config, old)
        current = reuse.context_fingerprint(self.request)
        reuse.remember(old, "server", current)
        (old / "runtime-session.json").write_text("{}")
        self.assertIsNone(reuse.find_reusable(self.evidence, "server", current))
        receipt = reuse.read(run_path)
        receipt["passed"] = False
        put(run_path, receipt)
        self.assertIsNone(reuse.find_reusable(self.evidence, "server", current))
        self.set_target("same payload", extra="example:dep:1.2.3")
        with self.assertRaisesRegex(ValueError, "unresolved Maven"):
            reuse.context_fingerprint(self.request)

    def launcher(self):
        entry = self.work / "run.ps1"
        entry.write_text("""
param($Python, $Support, $Verifier, $Request, $Root, $Writer, $Config, $Counter, $Slot, [int]$Passes)
$ErrorActionPreference = 'Stop'
. $Support
foreach ($i in 1..$Passes) {
    $result = Invoke-RouteRuntimeWithReuse $Python $Verifier $Request $Root 'server' {
        Add-Content -LiteralPath $Counter -Value 'native launch'
        Start-Sleep -Milliseconds 500
        $out = Join-Path $Root "build/validation-evidence/server-$Slot-$i"
        & $Python -B $Writer $Root $Config $out
        if ($LASTEXITCODE -ne 0) { throw 'Fixture writer failed' }
        [ordered]@{ evidenceDirectory = $out; reusedRuntime = $false }
    }
    [Console]::WriteLine($result.reusedRuntime)
}
""", encoding="utf-8")
        support = SCRIPTS.parent / ("backends/neoforge-1.21.1-to-neoforge-26.1.2/validation/scripts/"
                                    "RouteCandidateSupport.ps1")
        counter = self.work / "launch-count.txt"
        argv = ["pwsh", "-NoProfile", "-NonInteractive", "-File", str(entry),
                              sys.executable, str(support), str(Path(reuse.__file__)), str(self.request_file),
                              str(self.root), __file__, str(self.config), str(counter)]
        return argv, counter

    @unittest.skipUnless(shutil.which("pwsh"), "PowerShell 7 is required")
    def test_production_launcher_guard_skips_only_the_second_identical_run(self):
        argv, counter = self.launcher()
        run = subprocess.run(argv + ["first", "2"], text=True, capture_output=True, timeout=30)
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        self.assertEqual(run.stdout.splitlines(), ["False", "True"])
        self.assertEqual(counter.read_text().splitlines(), ["native launch"])
        self.set_target("new bytes")
        changed = subprocess.run(argv + ["second", "1"], text=True, capture_output=True, timeout=30)
        self.assertEqual(changed.returncode, 0, changed.stdout + changed.stderr)
        self.assertEqual(changed.stdout.splitlines(), ["False"])
        self.assertEqual(counter.read_text().splitlines(), ["native launch", "native launch"])

    @unittest.skipUnless(shutil.which("pwsh"), "PowerShell 7 is required")
    def test_two_simultaneous_requests_launch_one_lane(self):
        argv, counter = self.launcher()
        with subprocess.Popen(argv + ["north", "1"], text=True, stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE) as first, \
                subprocess.Popen(argv + ["south", "1"], text=True, stdout=subprocess.PIPE,
                                 stderr=subprocess.PIPE) as second:
            replies = []
            for process in (first, second):
                stdout, stderr = process.communicate(timeout=30)
                self.assertEqual(process.returncode, 0, stdout + stderr)
                replies.append(stdout.strip())
        self.assertCountEqual(replies, ["False", "True"])
        self.assertEqual(counter.read_text().splitlines(), ["native launch"])


if __name__ == "__main__":
    if len(sys.argv) == 4:
        seal_fake_server(*(Path(p) for p in sys.argv[1:]))
    else:
        unittest.main()
