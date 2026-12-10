"""Process-level tests for the public ModPorter runtime session adapter."""

from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import threading
import time
import unittest


REPOSITORY_ROOT = Path(__file__).resolve().parents[2]
RUNNER = REPOSITORY_ROOT / "scripts" / "Invoke-ModporterRuntimeSession.ps1"
INVENTORY = REPOSITORY_ROOT / "scripts" / "runtime_process_inventory.ps1"
PWSH = shutil.which("pwsh")
CREATE_NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)
# Upper bound for an event a test waits on (readiness, release): only a hang guard, never a timing assumption.
HANG_GUARD_SECONDS = 600
SLEEPER_SOURCE = """public class Sleeper {
    public static void main(String[] arguments) throws Exception {
        System.out.println("ready");
        System.out.flush();
        System.in.read();
    }
}
"""


def _source_launcher_java() -> Path | None:
    """A java launcher that runs single-file source programs (JDK 11 or newer)."""
    executable = "java.exe" if os.name == "nt" else "java"
    candidates = [
        Path(home) / "bin" / executable
        for home in (os.environ.get("MODPORTER_JDK25", ""), os.environ.get("JAVA_HOME", ""))
        if home
    ]
    found = shutil.which("java")
    if found:
        candidates.append(Path(found))
    for candidate in candidates:
        if not candidate.is_file():
            continue
        result = subprocess.run([str(candidate), "-version"], capture_output=True, text=True,
                                timeout=60, creationflags=CREATE_NO_WINDOW, check=False)
        version = re.search(r'version "(\d+)', result.stderr)
        if result.returncode == 0 and version and int(version.group(1)) >= 11:
            return candidate
    return None


JAVA = _source_launcher_java()


@unittest.skipUnless(os.name == "nt" and PWSH, "Windows PowerShell 7 is required")
class PublicRuntimeSessionTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory(
            prefix="modporter-public-runtime-"
        )
        self.root = Path(self.temporary.name)
        self.system_temp = self.root / "system-temp"
        self.system_temp.mkdir()
        self.environment = os.environ.copy()
        self.environment["TEMP"] = str(self.system_temp)
        self.environment["TMP"] = str(self.system_temp)
        self.harness_writer = self._write_script(
            "write-harness.ps1",
            r'''
$artifactPath = Join-Path (
    Split-Path -Parent $env:PUBLIC_RUNTIME_HARNESS_PATH
) 'artifact.bin'
[IO.File]::WriteAllBytes($artifactPath, [byte[]](1, 2, 3, 4))
$sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $artifactPath).
    Hash.ToLowerInvariant()
if ($env:PUBLIC_RUNTIME_FIXTURE_MODE -eq 'bad-hash') {
    $sha256 = '0' * 64
}
$allPassed = if ($env:PUBLIC_RUNTIME_FIXTURE_MODE -eq 'string-boolean') {
    'false'
} else {
    $true
}
$artifact = [ordered]@{
    path = $artifactPath
    sha256 = $sha256
    bytes = [long](Get-Item -LiteralPath $artifactPath).Length
}
$receipt = [ordered]@{
    schemaVersion = 1
    sessionId = $env:MINECRAFT_MOD_TEST_SESSION_ID
    processStartCount = 1
    worldLoadCount = 1
    scenarioCount = 1
    failedCount = 0
    cleanupFailureCount = 0
    allScenariosPassed = $allPassed
    requestedScenarios = @('alpha')
    observedScenarios = @('alpha')
    scenarios = @([ordered]@{
        id = 'alpha'
        passed = $true
        cleanupPassed = $true
        unexecuted = $false
        startedAtTick = 1
        finishedAtTick = 2
        artifacts = @($artifact)
    })
    runtimeDirectory = $env:MODPORTER_RUNTIME_SESSION_DIRECTORY
    sealedAtUtc = [DateTime]::UtcNow.ToString('o')
}
$receipt | ConvertTo-Json -Depth 20 |
    Set-Content -LiteralPath $env:PUBLIC_RUNTIME_HARNESS_PATH -Encoding utf8
''',
        )
        self.marker_child = self._write_script(
            "marker-child.ps1",
            r'''
if (-not [string]::IsNullOrWhiteSpace(
        $env:PUBLIC_RUNTIME_READY_PATH)) {
    [IO.File]::WriteAllText(
        $env:PUBLIC_RUNTIME_READY_PATH,
        "ready`n",
        [Text.UTF8Encoding]::new($false)
    )
}
$milliseconds = 0
if (-not [string]::IsNullOrWhiteSpace(
        $env:PUBLIC_RUNTIME_SLEEP_MILLISECONDS)) {
    $milliseconds = [int]$env:PUBLIC_RUNTIME_SLEEP_MILLISECONDS
}
if ($milliseconds -gt 0) {
    Start-Sleep -Milliseconds $milliseconds
}
# Hold (the runner's lease stays taken) until the test creates the release file.
if (-not [string]::IsNullOrWhiteSpace(
        $env:PUBLIC_RUNTIME_RELEASE_PATH)) {
    while (-not (Test-Path -LiteralPath $env:PUBLIC_RUNTIME_RELEASE_PATH)) {
        Start-Sleep -Milliseconds 50
    }
}
''',
        )

    def tearDown(self) -> None:
        self.temporary.cleanup()

    def _write_script(self, name: str, source: str) -> Path:
        path = self.root / name
        path.write_text(source.strip() + "\n", encoding="utf-8")
        return path

    def test_fml_entrypoint_in_escaped_java_argument_file_is_scoped(self) -> None:
        runtime = self.root / "owned-runtime"
        arguments = self.root / "java-arguments.txt"
        arguments.write_text(
            'net.neoforged.fml.startup.Client\n-Dmodporter.runtimeDirectory="'
            + str(runtime).replace("\\", "\\\\") + '"\n', encoding="utf-8"
        )
        script = self._write_script("inspect-escaped-arguments.ps1", r'''
. $env:PUBLIC_INVENTORY_SCRIPT
$process = [pscustomobject]@{ProcessId=123456;Name='java.exe';CommandLine=('java @"'+$env:PUBLIC_ARGUMENT_FILE+'"')}
$rows = @(Get-ModporterRuntimeProcesses -Processes @($process) -IncludePathMarkers @($env:PUBLIC_RUNTIME_DIRECTORY))
@{count=$rows.Count;path=if($rows.Count){$rows[0].matchedPath}else{''};marker=if($rows.Count){$rows[0].marker}else{''}} | ConvertTo-Json -Compress
''')
        environment = self.environment.copy()
        environment.update(PUBLIC_INVENTORY_SCRIPT=str(REPOSITORY_ROOT / "scripts/runtime_process_inventory.ps1"),
                           PUBLIC_ARGUMENT_FILE=str(arguments), PUBLIC_RUNTIME_DIRECTORY=str(runtime))
        result = subprocess.run([PWSH, "-NoProfile", "-File", str(script)], env=environment,
                                capture_output=True, text=True, encoding="utf-8", timeout=15,
                                creationflags=CREATE_NO_WINDOW)
        self.assertEqual(result.returncode, 0, result.stderr)
        observed = json.loads(result.stdout)
        self.assertEqual(observed["count"], 1)
        self.assertEqual(observed["marker"], "fml-runtime-entrypoint")
        self.assertEqual(Path(observed["path"]), runtime)

    def test_unscoped_inventory_counts_every_minecraft_runtime(self) -> None:
        arguments = self.root / "unscoped-arguments.txt"
        arguments.write_text("net.neoforged.fml.startup.Server\n", encoding="utf-8")
        observed = self._inventory_script("inspect-unscoped.ps1", r'''
$runtime = [pscustomobject]@{ProcessId=123457;Name='java.exe';CommandLine=('java @"'+$env:PUBLIC_ARGUMENT_FILE+'"')}
$tool = [pscustomobject]@{ProcessId=123458;Name='java.exe';CommandLine='java -jar tool.jar'}
$omitted = @(Get-ModporterRuntimeProcesses -Processes @($runtime, $tool))
$empty = @(Get-ModporterRuntimeProcesses -Processes @($runtime, $tool) -IncludePathMarkers @())
[ordered]@{
    omitted = @($omitted | ForEach-Object { "$($_.processId):$($_.marker):$($_.matchedPath)" })
    empty = @($empty | ForEach-Object { "$($_.processId):$($_.marker):$($_.matchedPath)" })
    noMarkers = Test-ModporterPathMarker -CommandLine 'anything' -PathMarkers @()
} | ConvertTo-Json -Compress
''', PUBLIC_ARGUMENT_FILE=str(arguments))
        self.assertEqual(observed["omitted"], ["123457:fml-runtime-entrypoint:"])
        self.assertEqual(observed["empty"], ["123457:fml-runtime-entrypoint:"])
        self.assertTrue(observed["noMarkers"])

    def _inventory_script(self, name: str, body: str, *, cwd: Path | None = None,
                          **variables: str) -> dict[str, object]:
        script = self._write_script(name, ". $env:PUBLIC_INVENTORY_SCRIPT\n" + body)
        environment = self.environment.copy()
        environment.update(PUBLIC_INVENTORY_SCRIPT=str(INVENTORY), **variables)
        result = subprocess.run([PWSH, "-NoProfile", "-NonInteractive", "-File", str(script)],
                                cwd=self.root if cwd is None else cwd, env=environment,
                                capture_output=True, text=True, encoding="utf-8", timeout=90,
                                creationflags=CREATE_NO_WINDOW, check=False)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        return json.loads(result.stdout)

    def _start_relative_java(self, launch: Path, *extra_arguments: str) -> subprocess.Popen[str]:
        """Starts a hidden java child whose only argument file is relative to its own working directory."""
        if JAVA is None:
            self.skipTest("a JDK 11+ java launcher is required")
        (launch / "Sleeper.java").write_text(SLEEPER_SOURCE, encoding="utf-8")
        child = subprocess.Popen([str(JAVA), "@java-arguments.txt", *extra_arguments], cwd=launch,
                                 env=self.environment, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                 stderr=subprocess.PIPE, text=True, creationflags=CREATE_NO_WINDOW)
        first_line: list[str] = []
        reader = threading.Thread(target=lambda: first_line.append(child.stdout.readline()), daemon=True)
        reader.start()
        reader.join(timeout=90)
        if not first_line or first_line[0].strip() != "ready":
            _, stderr = self._stop_java(child)
            self.fail(f"java child with a relative argument file never became ready: {stderr!r}")
        return child

    @staticmethod
    def _stop_java(child: subprocess.Popen[str]) -> tuple[str, str]:
        if child.poll() is None:
            try:
                return child.communicate(input="", timeout=30)
            except subprocess.TimeoutExpired:
                child.kill()
        return child.communicate(timeout=30)

    def test_relative_java_argument_file_resolves_against_its_process_launch_directory(self) -> None:
        launch = self.root / "relative-launch"
        launch.mkdir()
        runtime = self.root / "relative-runtime"
        (launch / "java-arguments.txt").write_text(
            '-Dmodporter.runtimeDirectory="' + str(runtime).replace("\\", "\\\\") + '"\n'
            "Sleeper.java\nnet.neoforged.fml.startup.Server\n", encoding="utf-8")
        # The same relative name in the inspector's own working directory must never be read.
        (self.root / "java-arguments.txt").write_text("decoy-argument-file\n", encoding="utf-8")
        child = self._start_relative_java(launch)
        try:
            observed = self._inventory_script("inspect-relative-arguments.ps1", r'''
$process = Get-CimInstance Win32_Process -Filter "ProcessId=$env:PUBLIC_CHILD_PROCESS_ID"
$rows = @(Get-ModporterRuntimeProcesses -Processes @($process) -IncludePathMarkers @($env:PUBLIC_RUNTIME_DIRECTORY))
$text = Get-ModporterJavaInspectionText -CommandLine $process.CommandLine -ProcessId $process.ProcessId
[ordered]@{
    launchDirectory = Get-ModporterProcessCurrentDirectory -ProcessId $process.ProcessId -CommandLine $process.CommandLine
    count = $rows.Count
    marker = if ($rows.Count) { $rows[0].marker } else { '' }
    path = if ($rows.Count) { $rows[0].matchedPath } else { '' }
    decoyRead = $text.Contains('decoy-argument-file')
} | ConvertTo-Json -Compress
''', PUBLIC_CHILD_PROCESS_ID=str(child.pid), PUBLIC_RUNTIME_DIRECTORY=str(runtime))
            self.assertIsNone(child.poll(), "inspection must leave the inspected process running")
        finally:
            self._stop_java(child)
        self.assertEqual(os.path.normcase(os.path.normpath(observed["launchDirectory"])),
                         os.path.normcase(os.path.normpath(launch)))
        self.assertEqual(observed["count"], 1)
        self.assertEqual(observed["marker"], "fml-runtime-entrypoint")
        self.assertEqual(Path(observed["path"]), runtime)
        self.assertFalse(observed["decoyRead"])

    def test_relative_java_argument_file_fails_closed_when_its_process_is_not_proved(self) -> None:
        launch = self.root / "unproved-launch"
        launch.mkdir()
        (launch / "java-arguments.txt").write_text("Sleeper.java\n", encoding="utf-8")
        other_drive = "R:" if launch.drive.upper() == "Q:" else "Q:"
        # An @ argument after the main source is an application argument the launcher does not expand;
        # the inventory still inspects it and must refuse the foreign per-drive directory it names.
        child = self._start_relative_java(launch, f"@{other_drive}argument-file.txt")
        cases = r'''
$process = Get-CimInstance Win32_Process -Filter "ProcessId=$env:PUBLIC_CHILD_PROCESS_ID"
$rewritten = [pscustomobject]@{ProcessId=$process.ProcessId;Name='java.exe';CommandLine=($process.CommandLine + ' rewritten')}
$checks = [ordered]@{
    live = { Get-ModporterJavaInspectionText -CommandLine $process.CommandLine -ProcessId $process.ProcessId }
    rewritten = { Get-ModporterRuntimeProcesses -Processes @($rewritten) }
    withoutProcess = { Get-ModporterJavaInspectionText -CommandLine 'java @java-arguments.txt' }
}
$result = [ordered]@{ commandLine = $process.CommandLine }
foreach ($check in $checks.GetEnumerator()) {
    try { $null = & $check.Value; $result[$check.Key] = '' } catch { $result[$check.Key] = $_.Exception.Message }
}
$result | ConvertTo-Json -Compress
'''
        try:
            live = self._inventory_script("inspect-unproved.ps1", cases, PUBLIC_CHILD_PROCESS_ID=str(child.pid))
            self.assertIsNone(child.poll(), "inspection must leave the inspected process running")
        finally:
            self._stop_java(child)
        self.assertIn("drive-relative Java argument file", live["live"])
        self.assertIn(f"{other_drive}argument-file.txt", live["live"])
        self.assertIn(f"Java process {child.pid} uses the relative argument file", live["rewritten"])
        self.assertIn("does not match the inventoried command line", live["rewritten"])
        self.assertIn("cannot be resolved without the process", live["withoutProcess"])

        exited = self._inventory_script("inspect-exited.ps1", r'''
$process = [pscustomobject]@{ProcessId=[int]$env:PUBLIC_CHILD_PROCESS_ID;Name='java.exe';CommandLine=$env:PUBLIC_CHILD_COMMAND_LINE}
try { $null = Get-ModporterRuntimeProcesses -Processes @($process); @{error=''} | ConvertTo-Json -Compress }
catch { @{error=$_.Exception.Message} | ConvertTo-Json -Compress }
''', PUBLIC_CHILD_PROCESS_ID=str(child.pid), PUBLIC_CHILD_COMMAND_LINE=live["commandLine"])
        self.assertIn(f"Java process {child.pid} uses the relative argument file 'java-arguments.txt' "
                      "but its current directory cannot be read", exited["error"])
        self.assertRegex(exited["error"], "has exited|no longer exists|does not match the inventoried")

    def test_java_argument_file_paths_follow_win32_resolution_rules(self) -> None:
        observed = self._inventory_script("resolve-argument-paths.ps1", r'''
$launch = 'S:\work\launch\'
$cases = [ordered]@{
    relative = @('java-arguments.txt', $launch)
    parent = @('..\shared\args.txt', $launch)
    rootRelative = @('\top\args.txt', $launch)
    sameDrive = @('s:sub\args.txt', $launch)
    otherDrive = @('Q:args.txt', $launch)
    uncLaunch = @('args.txt', '\\server\share\launch\')
    forwardSlashUnc = @('//server/share/args.txt', '')
    absolute = @('C:\abs\args.txt', '')
    relativeWithoutDirectory = @('args.txt', '')
}
$result = [ordered]@{}
foreach ($case in $cases.GetEnumerator()) {
    try {
        $result[$case.Key] = Resolve-ModporterJavaArgumentFilePath -ReportedPath $case.Value[0] -LaunchDirectory $case.Value[1]
    } catch {
        $result[$case.Key] = 'error: ' + $_.Exception.Message
    }
}
$result | ConvertTo-Json -Compress
''')
        self.assertEqual(observed["relative"], r"S:\work\launch\java-arguments.txt")
        self.assertEqual(observed["parent"], r"S:\work\shared\args.txt")
        self.assertEqual(observed["rootRelative"], r"S:\top\args.txt")
        self.assertEqual(observed["sameDrive"], r"S:\work\launch\sub\args.txt")
        self.assertEqual(observed["absolute"], r"C:\abs\args.txt")
        self.assertIn("error: A drive-relative Java argument file names a drive other than", observed["otherDrive"])
        self.assertIn("error: A Java argument file is not a local path", observed["uncLaunch"])
        self.assertIn("error: A Java argument file is not a local path", observed["forwardSlashUnc"])
        self.assertIn("error: A relative Java argument file cannot be resolved without the launch directory",
                      observed["relativeWithoutDirectory"])

    def _command(
        self,
        *,
        runtime_directory: Path,
        executable: Path,
        receipt_path: Path,
        harness_path: Path | None = None,
        runtime_kind: str = "other",
        extra_arguments: tuple[str, ...] = (),
        timeout_seconds: int = 30,
    ) -> list[str]:
        command = [
            str(PWSH),
            "-NoLogo",
            "-NoProfile",
            "-NonInteractive",
            "-File",
            str(RUNNER),
            "-ProjectRoot",
            str(self.root),
            "-RuntimeDirectory",
            str(runtime_directory),
            "-Executable",
            str(executable),
            "-RuntimeKind",
            runtime_kind,
            "-ReceiptPath",
            str(receipt_path),
            "-TimeoutSeconds",
            str(timeout_seconds),
        ]
        if harness_path is not None:
            command.extend(
                [
                    "-HarnessReceiptPath",
                    str(harness_path),
                    "-ExpectedScenarioCount",
                    "1",
                    "-ExpectedScenarioIdsCsv",
                    "alpha",
                    "-ExpectedProcessStartCount",
                    "1",
                    "-ExpectedWorldLoadCount",
                    "1",
                ]
            )
        command.extend(extra_arguments)
        return command

    def _run(
        self,
        *,
        runtime_directory: Path,
        executable: Path,
        receipt_path: Path,
        harness_path: Path | None = None,
        runtime_kind: str = "other",
        extra_arguments: tuple[str, ...] = (),
        environment: dict[str, str] | None = None,
    ) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            self._command(
                runtime_directory=runtime_directory,
                executable=executable,
                receipt_path=receipt_path,
                harness_path=harness_path,
                runtime_kind=runtime_kind,
                extra_arguments=extra_arguments,
            ),
            cwd=self.root,
            env=self.environment if environment is None else environment,
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=45,
            check=False,
            creationflags=CREATE_NO_WINDOW,
        )

    @staticmethod
    def _read_json(path: Path) -> dict[str, object]:
        return json.loads(path.read_text(encoding="utf-8-sig"))

    def _harness_environment(
        self, harness_path: Path, mode: str
    ) -> dict[str, str]:
        environment = self.environment.copy()
        environment["PUBLIC_RUNTIME_HARNESS_PATH"] = str(harness_path)
        environment["PUBLIC_RUNTIME_FIXTURE_MODE"] = mode
        return environment

    def test_command_output_is_relayed_while_the_command_runs(self) -> None:
        """A server-style command prints its ready line, then waits for a stop line."""
        case = self.root / "streaming"
        case.mkdir()
        receipt = case / "session.json"
        child = self._write_script(
            "ready-then-stop.ps1",
            r"""
[Console]::Out.WriteLine('fixture ready')
[Console]::Out.Flush()
$stopLine = [Console]::In.ReadLine()
[Console]::Out.WriteLine("fixture stopped by '$stopLine'")
""",
        )
        process = subprocess.Popen(
            self._command(
                runtime_directory=case / "runtime",
                executable=child,
                receipt_path=receipt,
                timeout_seconds=60,
            ),
            cwd=self.root,
            env=self.environment,
            text=True,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            creationflags=CREATE_NO_WINDOW,
        )
        try:
            first_line: list[str] = []
            reader = threading.Thread(
                target=lambda: first_line.append(process.stdout.readline()),
                daemon=True,
            )
            reader.start()
            reader.join(timeout=40)
            self.assertFalse(reader.is_alive(), "no output arrived while the command was running")
            self.assertIn("fixture ready", first_line[0])
            self.assertIsNone(process.poll(), "the command must still be running at its ready line")
            assert process.stdin is not None
            process.stdin.write("stop\n")
            process.stdin.flush()
            stdout, stderr = process.communicate(timeout=40)
        finally:
            if process.poll() is None:
                process.kill()
                process.communicate()
        self.assertEqual(0, process.returncode, stdout + stderr)
        self.assertIn("fixture stopped by 'stop'", stdout)
        self.assertEqual(1, (first_line[0] + stdout).count("fixture ready"))
        session = self._read_json(receipt)
        self.assertTrue(session["passed"])

    def _coordinator_writer(self) -> Path:
        """Writes one child receipt and a coordinator receipt in the shape the in-game harness uses."""
        return self._write_script(
            "write-coordinator.ps1",
            r"""
$directory = Split-Path -Parent $env:PUBLIC_RUNTIME_HARNESS_PATH
$artifactPath = Join-Path $directory 'trace.json'
[IO.File]::WriteAllText($artifactPath, '{"trace":true}')
$artifactSha = (Get-FileHash -Algorithm SHA256 -LiteralPath $artifactPath).Hash.ToLowerInvariant()
$mode = $env:PUBLIC_RUNTIME_FIXTURE_MODE
$row = [ordered]@{
    id = 'alpha'
    passed = $true
    cleanupPassed = $true
    startedAtTick = 10
    finishedAtTick = 12
    artifacts = @([ordered]@{ path = $artifactPath; sha256 = $artifactSha })
}
if ($mode -eq 'child-without-ticks') {
    $row.Remove('startedAtTick')
}
$child = [ordered]@{
    schema = 'fixture.child.v1'
    sessionId = $env:MINECRAFT_MOD_TEST_SESSION_ID
    status = 'PASS'
    processStartCount = 1
    worldLoadCount = 1
    scenarioCount = 1
    failedCount = 0
    cleanupFailureCount = 0
    allScenariosPassed = $true
    requestedScenarios = @('alpha')
    observedScenarios = @('alpha')
    scenarios = @($row)
}
$childPath = Join-Path $directory 'child.json'
$child | ConvertTo-Json -Depth 20 | Set-Content -LiteralPath $childPath -Encoding utf8
$childSha = (Get-FileHash -Algorithm SHA256 -LiteralPath $childPath).Hash.ToLowerInvariant()
if ($mode -eq 'bad-child-hash') {
    $childSha = '0' * 64
}
$childIndex = if ($mode -eq 'wrong-child-row') { 1 } else { 0 }
$coordinator = [ordered]@{
    schema = 'fixture.coordinator.v1'
    sessionId = $env:MINECRAFT_MOD_TEST_SESSION_ID
    status = 'PASS'
    processStartCount = 1
    worldLoadCount = 1
    scenarioCount = 1
    failedCount = 0
    cleanupFailureCount = 0
    allScenariosPassed = $true
    requestedScenarios = @('alpha')
    observedScenarios = @('alpha')
    children = [ordered]@{
        only = [ordered]@{ path = $childPath; sha256 = $childSha; scenarioCount = 1 }
    }
    scenarios = @([ordered]@{
        id = 'alpha'
        child = 'only'
        childIndex = $childIndex
        passed = $true
        cleanupPassed = $true
    })
}
$coordinator | ConvertTo-Json -Depth 20 |
    Set-Content -LiteralPath $env:PUBLIC_RUNTIME_HARNESS_PATH -Encoding utf8
""",
        )

    def test_coordinator_receipt_is_validated_through_its_child_receipts(self) -> None:
        case = self.root / "coordinator"
        case.mkdir()
        harness = case / "harness.json"
        receipt = case / "session.json"
        result = self._run(
            runtime_directory=case / "runtime",
            executable=self._coordinator_writer(),
            receipt_path=receipt,
            harness_path=harness,
            environment=self._harness_environment(harness, "ok"),
        )
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        outer = self._read_json(receipt)
        self.assertTrue(outer["passed"])
        self.assertTrue(outer["harnessValidated"])
        self.assertEqual(
            outer["harnessReceiptSha256"],
            hashlib.sha256(harness.read_bytes()).hexdigest(),
        )

    def test_coordinator_receipt_with_unproved_children_is_rejected(self) -> None:
        for mode, expected_failure in (
            ("bad-child-hash", "sha256 does not match the child receipt"),
            ("wrong-child-row", "does not match its child receipt row"),
            ("child-without-ticks", "must record startedAtTick and finishedAtTick"),
        ):
            with self.subTest(mode=mode):
                case = self.root / f"coordinator-{mode}"
                case.mkdir()
                harness = case / "harness.json"
                receipt = case / "session.json"
                result = self._run(
                    runtime_directory=case / "runtime",
                    executable=self._coordinator_writer(),
                    receipt_path=receipt,
                    harness_path=harness,
                    environment=self._harness_environment(harness, mode),
                )
                self.assertNotEqual(result.returncode, 0)
                outer = self._read_json(receipt)
                self.assertEqual(outer["exitCode"], 74)
                self.assertFalse(outer["passed"])
                self.assertFalse(outer["harnessValidated"])
                self.assertIn(expected_failure, outer["failure"])

    def test_receipt_older_than_its_session_is_rejected(self) -> None:
        case = self.root / "stale"
        case.mkdir()
        harness = case / "harness.json"
        receipt = case / "session.json"
        writer = self._write_script(
            "write-stale.ps1",
            r"""
$receipt = [ordered]@{
    sessionId = $env:MINECRAFT_MOD_TEST_SESSION_ID
    processStartCount = 1
    worldLoadCount = 1
    scenarioCount = 1
    failedCount = 0
    cleanupFailureCount = 0
    allScenariosPassed = $true
    requestedScenarios = @('alpha')
    observedScenarios = @('alpha')
    scenarios = @([ordered]@{
        id = 'alpha'; passed = $true; cleanupPassed = $true
        startedAtTick = 1; finishedAtTick = 2; artifacts = @()
    })
}
$receipt | ConvertTo-Json -Depth 20 |
    Set-Content -LiteralPath $env:PUBLIC_RUNTIME_HARNESS_PATH -Encoding utf8
(Get-Item -LiteralPath $env:PUBLIC_RUNTIME_HARNESS_PATH).LastWriteTimeUtc =
    [DateTime]::UtcNow.AddHours(-1)
""",
        )
        result = self._run(
            runtime_directory=case / "runtime",
            executable=writer,
            receipt_path=receipt,
            harness_path=harness,
            environment=self._harness_environment(harness, "ok"),
        )
        self.assertNotEqual(result.returncode, 0)
        outer = self._read_json(receipt)
        self.assertEqual(outer["exitCode"], 74)
        self.assertIn("predates the runtime session", outer["failure"])

    def test_valid_harness_binds_artifact_and_harness_hash(self) -> None:
        case = self.root / "valid"
        case.mkdir()
        harness = case / "harness.json"
        receipt = case / "session.json"
        result = self._run(
            runtime_directory=case / "runtime",
            executable=self.harness_writer,
            receipt_path=receipt,
            harness_path=harness,
            environment=self._harness_environment(harness, "ok"),
        )
        self.assertEqual(result.returncode, 0, result.stderr)

        outer = self._read_json(receipt)
        inner = self._read_json(harness)
        artifact = inner["scenarios"][0]["artifacts"][0]
        artifact_path = Path(artifact["path"])
        self.assertTrue(outer["passed"])
        self.assertEqual(outer["evidenceMode"], "harness")
        self.assertTrue(outer["harnessContractRequested"])
        self.assertTrue(outer["harnessValidated"])
        self.assertEqual(
            outer["harnessReceiptSha256"],
            hashlib.sha256(harness.read_bytes()).hexdigest(),
        )
        self.assertEqual(
            artifact["sha256"],
            hashlib.sha256(artifact_path.read_bytes()).hexdigest(),
        )
        self.assertEqual(artifact["bytes"], artifact_path.stat().st_size)

    def test_corrupt_artifact_and_string_boolean_are_rejected(self) -> None:
        for mode, expected_failure in (
            ("bad-hash", "sha256 does not match"),
            ("string-boolean", "JSON boolean true"),
        ):
            with self.subTest(mode=mode):
                case = self.root / mode
                case.mkdir()
                harness = case / "harness.json"
                receipt = case / "session.json"
                result = self._run(
                    runtime_directory=case / "runtime",
                    executable=self.harness_writer,
                    receipt_path=receipt,
                    harness_path=harness,
                    environment=self._harness_environment(harness, mode),
                )
                self.assertNotEqual(result.returncode, 0)
                outer = self._read_json(receipt)
                self.assertEqual(outer["exitCode"], 74)
                self.assertFalse(outer["passed"])
                self.assertFalse(outer["harnessValidated"])
                self.assertIn(expected_failure, outer["failure"])

    def test_lease_only_server_records_no_world_or_scenario_claim(self) -> None:
        case = self.root / "lease-only-server"
        case.mkdir()
        receipt = case / "session.json"
        marker = case / "child-started.txt"
        environment = self.environment.copy()
        environment["PUBLIC_RUNTIME_READY_PATH"] = str(marker)

        result = self._run(
            runtime_directory=case / "runtime",
            executable=self.marker_child,
            receipt_path=receipt,
            runtime_kind="server",
            environment=environment,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(marker.exists())

        outer = self._read_json(receipt)
        self.assertTrue(outer["passed"])
        self.assertEqual(outer["runtimeKind"], "server")
        self.assertEqual(outer["evidenceMode"], "lease-only")
        self.assertFalse(outer["harnessContractRequested"])
        self.assertFalse(outer["harnessValidated"])
        self.assertEqual(outer["harnessReceiptPath"], "")
        self.assertEqual(outer["harnessReceiptSha256"], "")
        self.assertTrue(outer["processInventoryChecked"])
        self.assertTrue(outer["runtimeExitValidated"])
        self.assertEqual(outer["processStartCount"], 1)
        self.assertEqual(
            outer["expected"],
            {
                "scenarioCount": None,
                "scenarioIds": [],
                "processStartCount": None,
                "worldLoadCount": None,
            },
        )

    def test_explicit_harness_contract_without_path_is_refused(self) -> None:
        contracts = (
            ("blank-path", ("-HarnessReceiptPath", "")),
            ("scenario-count", ("-ExpectedScenarioCount", "0")),
            ("scenario-ids", ("-ExpectedScenarioIdsCsv", "alpha")),
            ("process-count", ("-ExpectedProcessStartCount", "1")),
            ("world-count", ("-ExpectedWorldLoadCount", "1")),
        )
        for name, arguments in contracts:
            with self.subTest(contract=name):
                case = self.root / f"missing-harness-{name}"
                case.mkdir()
                receipt = case / "session.json"
                marker = case / "child-started.txt"
                environment = self.environment.copy()
                environment["PUBLIC_RUNTIME_READY_PATH"] = str(marker)

                result = self._run(
                    runtime_directory=case / "runtime",
                    executable=self.marker_child,
                    receipt_path=receipt,
                    runtime_kind="server",
                    extra_arguments=arguments,
                    environment=environment,
                )
                self.assertNotEqual(result.returncode, 0)
                self.assertFalse(marker.exists())
                self.assertFalse(receipt.exists())
                self.assertIn(
                    "HarnessReceiptPath is required", result.stderr
                )

    def test_existing_receipt_is_refused_before_child_launch(self) -> None:
        case = self.root / "immutable"
        case.mkdir()
        receipt = case / "session.json"
        receipt.write_text("immutable-sentinel\n", encoding="utf-8")
        marker = case / "child-started.txt"
        environment = self.environment.copy()
        environment["PUBLIC_RUNTIME_READY_PATH"] = str(marker)

        result = self._run(
            runtime_directory=case / "runtime",
            executable=self.marker_child,
            receipt_path=receipt,
            environment=environment,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(
            receipt.read_text(encoding="utf-8"), "immutable-sentinel\n"
        )
        self.assertFalse(marker.exists())
        self.assertIn("already exists", result.stderr)

    def test_same_resource_is_denied_while_distinct_resource_runs(self) -> None:
        case = self.root / "leases"
        case.mkdir()
        first_ready = case / "first-ready.txt"
        first_release = case / "first-release.txt"
        first_receipt = case / "first-session.json"
        first_environment = self.environment.copy()
        first_environment["PUBLIC_RUNTIME_READY_PATH"] = str(first_ready)
        # The first child holds its lease until released, so no check below races its exit.
        first_environment["PUBLIC_RUNTIME_RELEASE_PATH"] = str(first_release)
        first = subprocess.Popen(
            self._command(
                runtime_directory=case / "runtime-a",
                executable=self.marker_child,
                receipt_path=first_receipt,
                timeout_seconds=HANG_GUARD_SECONDS,
            ),
            cwd=self.root,
            env=first_environment,
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            creationflags=CREATE_NO_WINDOW,
        )
        try:
            # Readiness is an event (the ready marker, or the runner's exit); the bound only guards against a hang.
            hang_guard = time.monotonic() + HANG_GUARD_SECONDS
            while not first_ready.exists():
                if first.poll() is not None:
                    stdout, stderr = first.communicate()
                    self.fail(
                        "first lease exited before readiness: "
                        f"stdout={stdout!r}, stderr={stderr!r}"
                    )
                self.assertLess(time.monotonic(), hang_guard, "first child neither became ready nor exited")
                time.sleep(0.05)

            same_marker = case / "same-child-started.txt"
            same_receipt = case / "same-session.json"
            same_environment = self.environment.copy()
            same_environment["PUBLIC_RUNTIME_READY_PATH"] = str(same_marker)
            same = self._run(
                runtime_directory=case / "runtime-a",
                executable=self.marker_child,
                receipt_path=same_receipt,
                environment=same_environment,
            )
            self.assertNotEqual(same.returncode, 0)
            self.assertFalse(same_marker.exists())
            same_outer = self._read_json(same_receipt)
            self.assertIn("already held", same_outer["failure"])

            distinct_marker = case / "distinct-child-started.txt"
            distinct_receipt = case / "distinct-session.json"
            distinct_environment = self.environment.copy()
            distinct_environment["PUBLIC_RUNTIME_READY_PATH"] = str(
                distinct_marker
            )
            distinct = self._run(
                runtime_directory=case / "runtime-b",
                executable=self.marker_child,
                receipt_path=distinct_receipt,
                environment=distinct_environment,
            )
            self.assertEqual(distinct.returncode, 0, distinct.stderr)
            self.assertTrue(distinct_marker.exists())
            self.assertTrue(self._read_json(distinct_receipt)["passed"])

            first_release.write_text("release\n", encoding="utf-8")
            stdout, stderr = first.communicate(timeout=HANG_GUARD_SECONDS)
            self.assertEqual(first.returncode, 0, f"{stdout}\n{stderr}")
            self.assertTrue(self._read_json(first_receipt)["passed"])
        finally:
            if not first_release.exists():
                first_release.write_text("release\n", encoding="utf-8")
            if first.poll() is None:
                try:
                    first.communicate(timeout=HANG_GUARD_SECONDS)
                except subprocess.TimeoutExpired:
                    first.kill()
                    first.communicate(timeout=30)


if __name__ == "__main__":
    unittest.main()
