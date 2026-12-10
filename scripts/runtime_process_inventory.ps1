[CmdletBinding()]
param(
    [switch]$FailIfDetected,
    [string]$ExcludeProcessIdsCsv = '',
    [string]$IncludePathMarkersCsv = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Get-ModporterPathComparison {
    if ($IsWindows) {
        return [StringComparison]::OrdinalIgnoreCase
    }
    return [StringComparison]::Ordinal
}

function Get-ModporterMinecraftMarker {
    [CmdletBinding()]
    param([Parameter(Mandatory)][string]$CommandLine)

    $patterns = [ordered]@{
        'gradle-minecraft-runtime-task' =
            '(?is)gradle-wrapper\.jar.*\b(runClient|runServer|runGameTestServer|clientGameTest|serverGameTest)\b'
        'forge-bootstrap-runtime' =
            '(?is)cpw\.mods\.bootstraplauncher\.BootstrapLauncher.*--launchTarget\s+\S*(client|server|game[test]*)\S*'
        'fml-runtime-entrypoint' = '(?is)net\.neoforged\.fml\.startup\.(?:Client|Server|DataClient|DataServer|GameTestServer)\b'
        'mojang-runtime-main' =
            '(?is)net\.minecraft\.(client\.main|server)\.Main'
        'knot-runtime-main' =
            '(?is)(fabric|quilt).*loader.*launch.*knot\.Knot(Client|Server)'
        'fabric-server-runtime' = '(?is)fabric-server-launch\.jar'
    }
    foreach ($entry in $patterns.GetEnumerator()) {
        if ($CommandLine -match $entry.Value) {
            return $entry.Key
        }
    }
    return ''
}

function Test-ModporterPathMarker {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][string]$CommandLine,
        # No markers (an unscoped inventory) means every Minecraft runtime counts.
        [Parameter(Mandatory)][AllowEmptyCollection()][string[]]$PathMarkers
    )

    $markers = @($PathMarkers | Where-Object {
        -not [string]::IsNullOrWhiteSpace($_)
    })
    if ($markers.Count -eq 0) {
        return $true
    }
    $normalizedCommand = [regex]::Replace($CommandLine.Replace('\', '/'), '/{2,}', '/')
    $pathComparison = Get-ModporterPathComparison
    foreach ($marker in $markers) {
        $normalizedMarker = [regex]::Replace(([IO.Path]::GetFullPath($marker)).
            Replace('\', '/').TrimEnd('/'), '/{2,}', '/')
        if ($normalizedCommand.IndexOf(
                $normalizedMarker,
                $pathComparison) -ge 0) {
            return $true
        }
    }
    return $false
}

# A relative Java argument file (@file) is resolved the way the JDK launcher resolved it: against the
# current directory of the launched process. The launcher (libjli args.c, expandArgFile) stats and
# fopen()s the path exactly as written while it preprocesses the command line, before the VM exists,
# so Win32 path rules apply against the process's current directory at launch: 'a\b' and '..\b' are
# relative to it, '\b' to the root of its drive, and drive-relative 'X:b' to the per-drive directory
# of X (only resolved here when X is the drive of the current directory; anything else fails closed).
#
# Why the directory read now is the directory at launch: neither the launcher nor HotSpot changes the
# process's current directory, and Java code cannot: the Java SE API has no chdir, and setting the
# user.dir system property does not change the operating-system current directory. The residual is
# native code inside the process (a JNI library, a JVMTI agent, an injected DLL, or a foreign-function
# or JNA call made by Java code that has native access) calling SetCurrentDirectoryW or _chdir after
# launch. That cannot be observed from outside the process, so for such a process the file inspected
# here can differ from the one the launcher read, just as an argument file's content can have changed
# since launch (an inspection-time read was always accepted for absolute argument files too).
#
# The directory is read from the process environment block (PEB) through a handle opened with
# PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_VM_READ only; nothing is written to or signalled in the
# inspected process. x64 layout (only 64-bit inspectors and 64-bit, non-WOW64 targets are read):
#   PROCESS_BASIC_INFORMATION.PebBaseAddress       0x08  (winternl.h)
#   PEB.ProcessParameters                          0x20  (winternl.h: Reserved1[2], BeingDebugged,
#                                                         Reserved2[1], Reserved3[2], Ldr, ProcessParameters)
#   RTL_USER_PROCESS_PARAMETERS.CommandLine        0x70  (winternl.h: Reserved1[16], Reserved2[10],
#                                                         ImagePathName 0x60, CommandLine 0x70)
#   RTL_USER_PROCESS_PARAMETERS.CurrentDirectory   0x38  (ntdll public symbols: MaximumLength, Length,
#                                                         Flags, DebugFlags, ConsoleHandle 0x10, ConsoleFlags
#                                                         0x18, StandardInput 0x20, StandardOutput 0x28,
#                                                         StandardError 0x30, CurrentDirectory.DosPath 0x38,
#                                                         CurrentDirectory.Handle 0x48, DllPath 0x50)
# Every read is verified instead of trusted: the command line read from the same PEB must equal the
# command line the inventory observed (this checks the PEB chain and the CommandLine offset and binds
# the directory to that process rather than to a reused process ID), the directory is read twice and
# must not change in between, and the CurrentDirectory offset is checked once per session against
# GetCurrentDirectoryW of the inspecting process. Anything that cannot be read or verified (access
# denied, process exited, WOW64, non-Windows) fails closed with the reason.
function Initialize-ModporterProcessLaunchReader {
    [CmdletBinding()]
    param()

    if ('Modporter.RuntimeInventory.ProcessLaunchReaderV1' -as [type]) {
        return
    }
    Add-Type -Language CSharp -TypeDefinition @'
using System;
using System.ComponentModel;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32.SafeHandles;

namespace Modporter.RuntimeInventory
{
    public sealed class ProcessLaunchStateV1
    {
        public ProcessLaunchStateV1(string commandLine, string currentDirectory)
        {
            CommandLine = commandLine;
            CurrentDirectory = currentDirectory;
        }

        public string CommandLine { get; private set; }

        public string CurrentDirectory { get; private set; }
    }

    public static class ProcessLaunchReaderV1
    {
        private const uint ProcessVmRead = 0x0010;
        private const uint ProcessQueryLimitedInformation = 0x1000;
        private const uint StillActive = 259;
        private const int ErrorInvalidParameter = 87;
        private const int ProcessBasicInformationClass = 0;
        private const int PebProcessParametersOffset = 0x20;
        private const int ParametersCurrentDirectoryOffset = 0x38;
        private const int ParametersCommandLineOffset = 0x70;
        private const int UnicodeStringSize = 16;
        private static readonly object LayoutLock = new object();
        private static bool layoutVerified;

        [StructLayout(LayoutKind.Sequential)]
        private struct ProcessBasicInformation
        {
            public IntPtr ExitStatus;
            public IntPtr PebBaseAddress;
            public IntPtr AffinityMask;
            public IntPtr BasePriority;
            public IntPtr UniqueProcessId;
            public IntPtr InheritedFromUniqueProcessId;
        }

        private sealed class ProcessHandle : SafeHandleZeroOrMinusOneIsInvalid
        {
            private ProcessHandle() : base(true)
            {
            }

            protected override bool ReleaseHandle()
            {
                return CloseHandle(handle);
            }
        }

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern ProcessHandle OpenProcess(uint desiredAccess, bool inheritHandle, int processId);

        [DllImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool CloseHandle(IntPtr handle);

        [DllImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool GetExitCodeProcess(ProcessHandle process, out uint exitCode);

        [DllImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool IsWow64Process(ProcessHandle process, [MarshalAs(UnmanagedType.Bool)] out bool wow64);

        [DllImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool ReadProcessMemory(
            ProcessHandle process, IntPtr baseAddress, [Out] byte[] buffer, IntPtr size, out IntPtr bytesRead);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, ExactSpelling = true, SetLastError = true)]
        private static extern uint GetLongPathNameW(string shortPath, [Out] StringBuilder longPath, uint bufferLength);

        [DllImport("ntdll.dll")]
        private static extern int NtQueryInformationProcess(
            ProcessHandle process, int informationClass, out ProcessBasicInformation information,
            int informationLength, out int returnLength);

        public static ProcessLaunchStateV1 Read(int processId)
        {
            EnsureLayout();
            return ReadUnverified(processId);
        }

        private static void EnsureLayout()
        {
            lock (LayoutLock)
            {
                if (layoutVerified)
                {
                    return;
                }
                if (!Environment.Is64BitOperatingSystem || !Environment.Is64BitProcess)
                {
                    throw new PlatformNotSupportedException(
                        "the inspecting process is not a 64-bit process on 64-bit Windows; only the x64 PEB layout is read");
                }
                string read = ReadUnverified(Environment.ProcessId).CurrentDirectory;
                string expected = ExpandExistingDirectory(Directory.GetCurrentDirectory());
                if (!string.Equals(
                        Path.TrimEndingDirectorySeparator(read),
                        Path.TrimEndingDirectorySeparator(expected),
                        StringComparison.OrdinalIgnoreCase))
                {
                    throw new InvalidOperationException(
                        "PEB layout self-check failed: CurrentDirectory of this process read at offset 0x38 is '" + read +
                        "' but GetCurrentDirectoryW returns '" + expected + "'");
                }
                layoutVerified = true;
            }
        }

        private static ProcessLaunchStateV1 ReadUnverified(int processId)
        {
            using (ProcessHandle process = OpenProcess(ProcessQueryLimitedInformation | ProcessVmRead, false, processId))
            {
                if (process.IsInvalid)
                {
                    int error = Marshal.GetLastWin32Error();
                    if (error == ErrorInvalidParameter)
                    {
                        throw new InvalidOperationException(
                            "process " + processId + " no longer exists (OpenProcess: Win32 error 87)");
                    }
                    throw Failure("OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_VM_READ)", processId, error);
                }
                uint exitCode;
                if (!GetExitCodeProcess(process, out exitCode))
                {
                    throw Failure("GetExitCodeProcess", processId, Marshal.GetLastWin32Error());
                }
                if (exitCode != StillActive)
                {
                    throw new InvalidOperationException(
                        "process " + processId + " has exited (exit code " + exitCode + ")");
                }
                bool wow64;
                if (!IsWow64Process(process, out wow64))
                {
                    throw Failure("IsWow64Process", processId, Marshal.GetLastWin32Error());
                }
                if (wow64)
                {
                    throw new NotSupportedException(
                        "process " + processId + " is a 32-bit WOW64 process; its 32-bit PEB is not read");
                }
                ProcessBasicInformation basic;
                int returnLength;
                int status = NtQueryInformationProcess(
                    process, ProcessBasicInformationClass, out basic,
                    Marshal.SizeOf(typeof(ProcessBasicInformation)), out returnLength);
                if (status != 0)
                {
                    throw new InvalidOperationException(
                        "NtQueryInformationProcess(ProcessBasicInformation) failed for process " + processId +
                        " with NTSTATUS 0x" + status.ToString("X8"));
                }
                if (basic.PebBaseAddress == IntPtr.Zero)
                {
                    throw new InvalidOperationException("process " + processId + " has no PEB address");
                }
                IntPtr parameters = (IntPtr)BitConverter.ToInt64(
                    ReadBytes(process, processId, basic.PebBaseAddress + PebProcessParametersOffset, 8,
                        "PEB.ProcessParameters"), 0);
                if (parameters == IntPtr.Zero)
                {
                    throw new InvalidOperationException("process " + processId + " has no process parameters");
                }
                string currentDirectory = ReadUnicodeString(
                    process, processId, parameters + ParametersCurrentDirectoryOffset, "CurrentDirectory.DosPath");
                string commandLine = ReadUnicodeString(
                    process, processId, parameters + ParametersCommandLineOffset, "CommandLine");
                string currentDirectoryAgain = ReadUnicodeString(
                    process, processId, parameters + ParametersCurrentDirectoryOffset, "CurrentDirectory.DosPath");
                if (!string.Equals(currentDirectory, currentDirectoryAgain, StringComparison.Ordinal))
                {
                    throw new InvalidOperationException(
                        "the current directory of process " + processId + " changed while it was read");
                }
                return new ProcessLaunchStateV1(commandLine, ExpandExistingDirectory(currentDirectory));
            }
        }

        private static string ReadUnicodeString(ProcessHandle process, int processId, IntPtr address, string field)
        {
            byte[] header = ReadBytes(process, processId, address, UnicodeStringSize, field);
            int length = BitConverter.ToUInt16(header, 0);
            int maximumLength = BitConverter.ToUInt16(header, 2);
            IntPtr buffer = (IntPtr)BitConverter.ToInt64(header, 8);
            if (length == 0)
            {
                return string.Empty;
            }
            if ((length & 1) != 0 || length > maximumLength || buffer == IntPtr.Zero)
            {
                throw new InvalidOperationException(
                    "process " + processId + " has a malformed " + field + " string (Length " + length +
                    ", MaximumLength " + maximumLength + ")");
            }
            return Encoding.Unicode.GetString(ReadBytes(process, processId, buffer, length, field));
        }

        private static byte[] ReadBytes(ProcessHandle process, int processId, IntPtr address, int count, string field)
        {
            byte[] buffer = new byte[count];
            IntPtr read;
            if (!ReadProcessMemory(process, address, buffer, (IntPtr)count, out read) || read.ToInt64() != count)
            {
                throw Failure("ReadProcessMemory(" + field + ")", processId, Marshal.GetLastWin32Error());
            }
            return buffer;
        }

        private static string ExpandExistingDirectory(string directory)
        {
            if (!Path.IsPathFullyQualified(directory))
            {
                return directory;
            }
            // Windows can place an 8.3 alias in the PEB even when GetCurrentDirectoryW uses the long spelling.
            directory = Path.TrimEndingDirectorySeparator(directory);
            var buffer = new StringBuilder(32768);
            uint length = GetLongPathNameW(directory, buffer, (uint)buffer.Capacity);
            return length > 0 && length < (uint)buffer.Capacity ? buffer.ToString() : directory;
        }

        private static Exception Failure(string operation, int processId, int error)
        {
            return new InvalidOperationException(
                operation + " failed for process " + processId + ": " + new Win32Exception(error).Message +
                " (Win32 error " + error + ")");
        }
    }
}
'@
}

function Get-ModporterLinuxProcessStat([int]$ProcessId) {
    $path = "/proc/$ProcessId/stat"
    try {
        $stat = [IO.File]::ReadAllText($path)
    } catch {
        if (-not (Test-Path -LiteralPath $path)) { return $null }
        throw
    }
    # comm can contain spaces or closing parentheses; the final ')' precedes the numeric fields.
    $open = $stat.IndexOf('(')
    $close = $stat.LastIndexOf(')')
    if ($open -lt 0 -or $close -le $open) { throw "Malformed process stat for PID $ProcessId" }
    $fields = $stat.Substring($close + 1).Trim() -split '\s+'
    if ($fields.Count -lt 20) { throw "Incomplete process stat for PID $ProcessId" }
    if ($fields[0] -in @('Z', 'X')) { return $null }
    return [pscustomobject]@{
        Name = $stat.Substring($open + 1, $close - $open - 1)
        ParentProcessId = [int]$fields[1]
        StartTicks = [long]$fields[19]
    }
}

function Get-ModporterLinuxCommandLine([int]$ProcessId) {
    $raw = [IO.File]::ReadAllText("/proc/$ProcessId/cmdline")
    return (($raw.TrimEnd([char]0) -split [char]0) | ForEach-Object {
        if ($_ -match '\s' -and $_.StartsWith('@')) {
            '@"' + $_.Substring(1) + '"'
        } elseif ($_ -match '\s') {
            '"' + $_ + '"'
        } else {
            $_
        }
    }) -join ' '
}

function Get-ModporterProcessInventory {
    param([switch]$JavaOnly)

    if ($IsWindows) {
        Get-CimInstance Win32_Process -ErrorAction Stop
        return
    }
    if (-not $IsLinux) { throw 'Runtime process inventory requires Windows or Linux' }
    foreach ($directory in [IO.Directory]::EnumerateDirectories('/proc')) {
        $processId = 0
        if (-not [int]::TryParse([IO.Path]::GetFileName($directory), [ref]$processId)) { continue }
        $stat = Get-ModporterLinuxProcessStat $processId
        if ($null -eq $stat) { continue }
        $isJava = $stat.Name -match '^(java|javaw)$'
        if ($JavaOnly -and -not $isJava) { continue }
        $created = $null
        $commandLine = $null
        if ($JavaOnly) {
            try {
                $commandLine = Get-ModporterLinuxCommandLine $processId
            } catch {
                if (-not (Test-Path -LiteralPath $directory)) { continue }
                throw
            }
        } else {
            $process = $null
            try {
                $process = [Diagnostics.Process]::GetProcessById($processId)
                $created = $process.StartTime.ToUniversalTime()
            } catch {
                if (-not (Test-Path -LiteralPath $directory)) { continue }
                throw
            } finally {
                if ($null -ne $process) { $process.Dispose() }
            }
        }
        $current = Get-ModporterLinuxProcessStat $processId
        if ($null -eq $current -or $current.StartTicks -ne $stat.StartTicks) { continue }
        [pscustomobject]@{
            ProcessId = $processId
            Name = $stat.Name
            ParentProcessId = $stat.ParentProcessId
            CreationDate = $created
            CommandLine = $commandLine
        }
    }
}

function Get-ModporterProcessCurrentDirectory {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][int]$ProcessId,
        [Parameter(Mandatory)][string]$CommandLine
    )

    if ($IsLinux) {
        $before = Get-ModporterLinuxProcessStat $ProcessId
        if ($null -eq $before -or (Get-ModporterLinuxCommandLine $ProcessId) -cne $CommandLine) {
            throw "The Linux process command line no longer matches the inventory: $ProcessId"
        }
        $directory = [IO.DirectoryInfo]::new("/proc/$ProcessId/cwd").LinkTarget
        $after = Get-ModporterLinuxProcessStat $ProcessId
        if ($null -eq $after -or $before.StartTicks -ne $after.StartTicks -or
                (Get-ModporterLinuxCommandLine $ProcessId) -cne $CommandLine -or
                [string]::IsNullOrWhiteSpace($directory) -or
                -not [IO.Directory]::Exists($directory)) {
            throw "The Linux process working directory could not be verified: $ProcessId"
        }
        return $directory
    }
    if (-not $IsWindows) { throw 'Reading a process working directory requires Windows or Linux' }
    Initialize-ModporterProcessLaunchReader
    $launch = try {
        [Modporter.RuntimeInventory.ProcessLaunchReaderV1]::Read($ProcessId)
    } catch {
        throw $_.Exception.GetBaseException().Message
    }
    if (-not [string]::Equals(
            $launch.CommandLine, $CommandLine, [StringComparison]::Ordinal)) {
        throw "the command line read from process $ProcessId does not match the inventoried command line (the process ID was reused or the process rewrote its command line)"
    }
    $directory = $launch.CurrentDirectory
    if ([string]::IsNullOrEmpty($directory) -or
            -not [IO.Path]::IsPathFullyQualified($directory)) {
        throw "process $ProcessId reports a current directory that is not fully qualified: '$directory'"
    }
    return $directory
}

function Resolve-ModporterJavaArgumentFilePath {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][string]$ReportedPath,
        [AllowEmptyString()][string]$LaunchDirectory = ''
    )

    if ([IO.Path]::IsPathFullyQualified($ReportedPath)) {
        $resolved = [IO.Path]::GetFullPath($ReportedPath)
    } else {
        if ([string]::IsNullOrEmpty($LaunchDirectory)) {
            throw "A relative Java argument file cannot be resolved without the launch directory of its process: $ReportedPath"
        }
        if ($IsWindows -and $ReportedPath -match '^[A-Za-z]:') {
            $launchRoot = [IO.Path]::GetPathRoot($LaunchDirectory)
            if ($launchRoot.Length -ne 3 -or -not $launchRoot.StartsWith(
                    $ReportedPath.Substring(0, 2),
                    [StringComparison]::OrdinalIgnoreCase)) {
                throw "A drive-relative Java argument file names a drive other than the launch directory's drive '$launchRoot'; its per-drive directory is not read: $ReportedPath"
            }
            $resolved = [IO.Path]::GetFullPath(
                $ReportedPath.Substring(2), $LaunchDirectory)
        } else {
            $resolved = [IO.Path]::GetFullPath($ReportedPath, $LaunchDirectory)
        }
    }
    if ($resolved.StartsWith('\\')) {
        throw "A Java argument file is not a local path: $ReportedPath resolves to $resolved"
    }
    return $resolved
}

function Get-ModporterJavaInspectionText {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][string]$CommandLine,
        [int]$ProcessId = -1
    )

    $parts = [Collections.Generic.List[string]]::new()
    $parts.Add($CommandLine)
    $launchDirectory = $null
    $pattern = '(?:^|\s)@(?:"(?<quoted>[^"]+)"|(?<plain>[^\s]+))'
    foreach ($match in [regex]::Matches($CommandLine, $pattern)) {
        $reportedPath = if ($match.Groups['quoted'].Success) {
            $match.Groups['quoted'].Value
        } else {
            $match.Groups['plain'].Value
        }
        $directory = ''
        if (-not [IO.Path]::IsPathFullyQualified($reportedPath)) {
            if ($ProcessId -lt 0) {
                throw "A relative Java argument file cannot be resolved without the process that was launched with it: $reportedPath"
            }
            if ($null -eq $launchDirectory) {
                try {
                    $launchDirectory = Get-ModporterProcessCurrentDirectory `
                        -ProcessId $ProcessId -CommandLine $CommandLine
                    $parts.Add('modporter.nativeProcessDirectory=' + $launchDirectory)
                } catch {
                    throw "Java process $ProcessId uses the relative argument file '$reportedPath' but its current directory cannot be read: $($_.Exception.Message)"
                }
            }
            $directory = $launchDirectory
        }
        $argumentFile = Resolve-ModporterJavaArgumentFilePath `
            -ReportedPath $reportedPath -LaunchDirectory $directory
        $item = Get-Item -LiteralPath $argumentFile -Force -ErrorAction Stop
        if ($item.PSIsContainer -or
                ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) {
            throw "Java argument file is not a direct regular file: $argumentFile"
        }
        if ($item.Length -gt 2MB) {
            throw "Java argument file exceeds the 2 MiB inspection limit: $argumentFile"
        }
        $parts.Add((Get-Content -Raw -LiteralPath $argumentFile -ErrorAction Stop))
    }
    if ($null -ne $launchDirectory) {
        $after = Get-ModporterProcessCurrentDirectory -ProcessId $ProcessId -CommandLine $CommandLine
        if (-not [string]::Equals($after, $launchDirectory, (Get-ModporterPathComparison))) {
            throw 'The Java process working directory changed during argument-file inspection'
        }
    }
    return $parts -join "`n"
}
function Get-ModporterRuntimeProcesses {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][AllowEmptyCollection()][object[]]$Processes,
        [int[]]$ExcludeProcessIds = @(),
        [string[]]$IncludePathMarkers = @()
    )

    $runtimeRows = [Collections.Generic.List[object]]::new()
    foreach ($process in $Processes) {
        $processId = [int]$process.ProcessId
        if ($ExcludeProcessIds -contains $processId) {
            continue
        }
        $name = [string]$process.Name
        $commandLine = [string]$process.CommandLine
        if ($name -notmatch '^(java|javaw)(?:\.exe)?$' -or
                [string]::IsNullOrWhiteSpace($commandLine)) {
            continue
        }
        $inspectionText = Get-ModporterJavaInspectionText `
            -CommandLine $commandLine -ProcessId $processId
        $marker = Get-ModporterMinecraftMarker `
            -CommandLine $inspectionText
        if ($IsLinux -and $marker -and $IncludePathMarkers.Count -gt 0 -and
                -not (Test-ModporterPathMarker -CommandLine $inspectionText -PathMarkers $IncludePathMarkers)) {
            $cwd = Get-ModporterProcessCurrentDirectory -ProcessId $processId -CommandLine $commandLine
            $inspectionText += "`nmodporter.nativeProcessDirectory=$cwd"
        }
        if ([string]::IsNullOrWhiteSpace($marker) -or
                -not (Test-ModporterPathMarker `
                    -CommandLine $inspectionText `
                    -PathMarkers $IncludePathMarkers)) {
            continue
        }
        $pathComparison = Get-ModporterPathComparison
        $matchedPath = @($IncludePathMarkers | Where-Object {
            -not [string]::IsNullOrWhiteSpace($_) -and
            ([regex]::Replace($inspectionText.Replace('\', '/'), '/{2,}', '/')).IndexOf(
                ([regex]::Replace(([IO.Path]::GetFullPath($_)).Replace('\', '/').TrimEnd('/'), '/{2,}', '/')),
                $pathComparison) -ge 0
        } | Select-Object -First 1)
        $runtimeRows.Add([pscustomobject][ordered]@{
            processId = $processId
            name = $name
            marker = $marker
            matchedPath = if ($matchedPath.Count -eq 0) {
                ''
            } else {
                [IO.Path]::GetFullPath([string]$matchedPath[0])
            }
        })
    }
    return @($runtimeRows | Sort-Object processId -Unique)
}

function Get-ModporterRuntimeInventory {
    [CmdletBinding()]
    param(
        [int[]]$ExcludeProcessIds = @(),
        [string[]]$IncludePathMarkers = @()
    )

    $reconciled = [Collections.Generic.List[int]]::new()
    for ($observation = 0; $observation -lt 3; $observation++) {
        $inventory = @(Get-ModporterProcessInventory -JavaOnly)
        $java = @($inventory | Where-Object {
            $_.Name -match '^(java|javaw)(?:\.exe)?$' -and
            $ExcludeProcessIds -notcontains [int]$_.ProcessId
        })
        $unknown = @($java | Where-Object {
            [string]::IsNullOrWhiteSpace([string]$_.CommandLine)
        })
        if ($unknown.Count -eq 0) {
            return [pscustomobject][ordered]@{
                processInventoryChecked = $true
                activeRuntimeProcesses = @(
                    Get-ModporterRuntimeProcesses `
                        -Processes $java `
                        -ExcludeProcessIds $ExcludeProcessIds `
                        -IncludePathMarkers $IncludePathMarkers)
                reconciledExitedProcessIds = $reconciled.ToArray()
            }
        }

        foreach ($entry in $unknown) {
            $process = $null
            try {
                try {
                    $process = [Diagnostics.Process]::GetProcessById(
                        [int]$entry.ProcessId)
                    $null = $process.Handle
                } catch [ArgumentException] {
                    $process = $null
                }
                if ($null -ne $process -and -not $process.WaitForExit(250)) {
                    throw "Java process $($entry.ProcessId) is alive but its command line cannot be inspected"
                }
                $reconciled.Add([int]$entry.ProcessId)
            } finally {
                if ($null -ne $process) {
                    $process.Dispose()
                }
            }
        }
    }
    throw 'Java runtime inventory could not reconcile uninspectable processes'
}

if ($MyInvocation.InvocationName -ne '.') {
    try {
        $excluded = if ([string]::IsNullOrWhiteSpace($ExcludeProcessIdsCsv)) {
            @()
        } else {
            @($ExcludeProcessIdsCsv -split ',' | ForEach-Object {
                [int]$_.Trim()
            })
        }
        $markers = if ([string]::IsNullOrWhiteSpace(
                $IncludePathMarkersCsv)) {
            @()
        } else {
            @($IncludePathMarkersCsv -split '\|' | Where-Object {
                -not [string]::IsNullOrWhiteSpace($_)
            })
        }
        $result = Get-ModporterRuntimeInventory `
            -ExcludeProcessIds $excluded `
            -IncludePathMarkers $markers
        $result | ConvertTo-Json -Depth 8 -Compress | Write-Output
        if ($FailIfDetected -and
                @($result.activeRuntimeProcesses).Count -gt 0) {
            exit 77
        }
        exit 0
    } catch {
        Write-Error "runtime process inventory failed: $($_.Exception.Message)"
        exit 78
    }
}


