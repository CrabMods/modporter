"""Scoped JVM inventory, including relative argument files of another running server."""
from __future__ import annotations

import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

INVENTORY = Path(__file__).resolve().parents[2] / "scripts/runtime_process_inventory.ps1"
PWSH = shutil.which("pwsh")

@unittest.skipUnless(PWSH, "PowerShell is required")
class RuntimeInventoryTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(prefix="modporter-inventory-")
        self.root = Path(self.directory.name)
        self.addCleanup(self.directory.cleanup)
        (self.root / "args.txt").write_text("net.minecraft.server.Main nogui\n", encoding="utf-8")

    def run_script(self, body: str, expect_success: bool = True):
        script = self.root / "probe.ps1"
        script.write_text("$ErrorActionPreference='Stop'\n. '" + str(INVENTORY).replace("'", "''") + "'\n" + body, encoding="utf-8")
        completed = subprocess.run([PWSH, "-NoProfile", "-File", str(script)], cwd=self.root,
            capture_output=True, text=True, timeout=30,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        if expect_success:
            self.assertEqual(0, completed.returncode, completed.stdout + completed.stderr)
        else:
            self.assertNotEqual(0, completed.returncode, completed.stdout + completed.stderr)
        return completed

    def mocked_directory(self):
        return """
function Get-ModporterProcessCurrentDirectory([int]$ProcessId,[string]$CommandLine) {
    $PSScriptRoot
}
"""

    def test_relative_server_is_detected_in_its_own_directory(self):
        out = self.run_script(self.mocked_directory() + """
$rows=@(Get-ModporterRuntimeProcesses -Processes @([pscustomobject]@{
    ProcessId=123;Name='java.exe';CommandLine='java @args.txt'
}) -IncludePathMarkers @($PSScriptRoot))
if($rows.Count -ne 1 -or $rows[0].processId -ne 123){throw 'same-directory server was missed'}
$rows | ConvertTo-Json -Compress
""")
        self.assertIn('"processId":123', out.stdout)

    def test_other_directory_is_not_blocked_by_relative_server(self):
        self.run_script(self.mocked_directory() + """
$rows=@(Get-ModporterRuntimeProcesses -Processes @([pscustomobject]@{
    ProcessId=123;Name='java.exe';CommandLine='java @args.txt'
}) -IncludePathMarkers @((Join-Path $PSScriptRoot 'different-runtime')))
if($rows.Count -ne 0){throw 'unrelated directory was blocked'}
""")

    def test_changing_directory_or_process_identity_is_refused(self):
        result = self.run_script("""
$script:observations=0
function Get-ModporterProcessCurrentDirectory([int]$ProcessId,[string]$CommandLine) {
    $script:observations++
    if($script:observations -eq 1){$PSScriptRoot}else{Join-Path $PSScriptRoot 'changed'}
}
Get-ModporterJavaInspectionText -CommandLine 'java @args.txt' -ProcessId 123
""", False)
        self.assertIn("working directory changed", result.stderr)

    def test_missing_native_observation_stays_a_denial(self):
        result = self.run_script("""
function Get-ModporterProcessCurrentDirectory([int]$ProcessId,[string]$CommandLine){throw 'native observation denied'}
Get-ModporterJavaInspectionText -CommandLine 'java @args.txt' -ProcessId 123
""", False)
        self.assertIn("current directory cannot be read", result.stderr)
        self.assertIn("observation denied", result.stderr)

    def test_absolute_argument_file_needs_no_optional_process_directory_dependency(self):
        self.run_script("""
function Get-ModporterProcessCurrentDirectory([int]$ProcessId,[string]$CommandLine){throw 'should not inspect directory'}
$text=Get-ModporterJavaInspectionText -CommandLine ('java @"'+(Join-Path $PSScriptRoot 'args.txt')+'"')
if($text -notmatch 'net.minecraft.server.Main'){throw 'absolute argument file not expanded'}
""")

    @unittest.skipUnless(sys.platform.startswith("linux"), "Linux process observation required")
    def test_linux_relative_java_argument_file_is_bound_to_native_cwd(self):
        with tempfile.TemporaryDirectory(prefix="modporter-linux-inventory-") as folder:
            workspace = Path(folder)
            (workspace / "arguments.txt").write_text("net.minecraft.server.Main\n", encoding="utf-8")
            # Use a child fixture with the same /proc shape as Java, without starting Minecraft.
            child_code = (
                "import ctypes,time; "
                "assert ctypes.CDLL(None).prctl(15, b'java', 0, 0, 0)==0; "
                "print('READY', flush=True); time.sleep(30)"
            )
            with subprocess.Popen(
                [sys.executable, "-c", child_code, "@arguments.txt"],
                cwd=workspace, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
            ) as child:
                try:
                    self.assertEqual(child.stdout.readline().strip(), "READY")
                    result = subprocess.run(
                        [PWSH, "-NoProfile", "-File", str(INVENTORY),
                         "-IncludePathMarkersCsv", str(workspace)],
                        capture_output=True, text=True, timeout=10,
                    )
                    self.assertEqual(result.returncode, 0, result.stderr)
                    receipt = json.loads(result.stdout)
                    matches = [p for p in receipt["activeRuntimeProcesses"] if p["processId"] == child.pid]
                    self.assertEqual(len(matches), 1, receipt)
                    self.assertEqual(matches[0]["matchedPath"], str(workspace))
                finally:
                    child.terminate()
                    child.wait(timeout=10)

    @unittest.skipUnless(os.name == "nt", "native Windows observation required")
    def test_changed_process_command_line_is_refused(self):
        result = self.run_script("""
Get-ModporterProcessCurrentDirectory -ProcessId $PID -CommandLine 'a different inventoried command line'
""", False)
        self.assertIn("does not match the inventoried command line", result.stderr)

    @unittest.skipUnless(os.name == "nt", "native Windows observation required")
    def test_live_native_process_directory_is_used(self):
        result = self.run_script("""
$command=(Get-CimInstance Win32_Process -Filter ('ProcessId = '+$PID)).CommandLine
$directory=Get-ModporterProcessCurrentDirectory -ProcessId $PID -CommandLine $command
$path=Resolve-ModporterJavaArgumentFilePath -ReportedPath 'args.txt' -LaunchDirectory $directory
if([IO.Path]::GetFullPath($path) -ne [IO.Path]::GetFullPath((Join-Path $PSScriptRoot 'args.txt'))){throw 'native directory was not used'}
""")
        self.assertEqual(0, result.returncode)

if __name__ == "__main__":
    unittest.main()
