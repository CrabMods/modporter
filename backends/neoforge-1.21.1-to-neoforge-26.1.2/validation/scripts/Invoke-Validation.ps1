[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('client', 'server', 'gametest')]
    [string]$Lane,

    [string]$TargetConfig = 'targets/constructionwand.properties',

    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$OriginalSourceRoot,

    # Gradle subproject of the original source that is the mod (for example worldedit-forge); its sources are
    # <OriginalSourceRoot>/<SourceModule>/src. Empty for a single-project mod.
    [ValidatePattern('^$|^[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)*$')]
    [string]$SourceModule = '',

    # The accepted 1.21.1 baseline's runGameTestServer log and its converted tree: the derived GameTest set must
    # reproduce that run (enabled namespaces, passed count; tests only the converted tree has must be additions).
    [string]$AcceptedGameTestLog = '',
    [string]$AcceptedGameTestSourceRoot = '',

    # Accepted 1.21.1 client log, the 1.21.1 input root, and the active PortCatalog for dynamic inherited client log proof.
    [string]$AcceptedClientLog = '',
    [string]$InputRoot = '',
    [string]$PortCatalog = '',

    [ValidatePattern('(?-i)^(?:[a-z0-9][a-z0-9._-]{0,38})?$')]
    [string]$RuntimeGroup = '',

    [switch]$Offline,
    [switch]$Fresh,
    [string]$RecycleHelper = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
if (-not $IsWindows -and ($Lane -eq 'client' -or -not $IsLinux)) {
    throw 'Use a Linux runner for server or GameTest, or a Windows runner for client validation'
}
$pathComparison = if ($IsWindows) { [StringComparison]::OrdinalIgnoreCase } else { [StringComparison]::Ordinal }
$directorySeparator = [IO.Path]::DirectorySeparatorChar

function Write-JsonImmutable([string]$PathValue, [object]$Value) {
    if (Test-Path -LiteralPath $PathValue) {
        throw "Immutable validation receipt already exists: $PathValue"
    }
    $parent = Split-Path -Parent $PathValue
    New-Item -ItemType Directory -Path $parent -Force | Out-Null
    $temporary = "$PathValue.$([guid]::NewGuid().ToString('N')).tmp"
    try {
        $Value | ConvertTo-Json -Depth 30 |
            Set-Content -LiteralPath $temporary -Encoding utf8
        [IO.File]::Move($temporary, $PathValue, $false)
    } finally {
        if (Test-Path -LiteralPath $temporary) {
            Remove-Item -LiteralPath $temporary -Force
        }
    }
}

function Get-ArtifactOrNull([string]$PathValue) {
    if (-not (Test-Path -LiteralPath $PathValue -PathType Leaf)) {
        return $null
    }
    $resolved = (Resolve-Path -LiteralPath $PathValue).Path
    return [ordered]@{
        path = $resolved
        sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $resolved).
            Hash.ToLowerInvariant()
        bytes = (Get-Item -LiteralPath $resolved).Length
    }
}

function Get-PublicValidationSourceFiles([string]$Root) {
    $canonicalRoot = (Resolve-Path -LiteralPath $Root).Path
    $excludedRootDirectories = @(
        'build', '.gradle', '.minecraft-mod-testing', '.modporter',
        '.agents'
    )
    $pending = [Collections.Generic.Stack[IO.DirectoryInfo]]::new()
    $pending.Push([IO.DirectoryInfo]::new($canonicalRoot))
    while ($pending.Count -gt 0) {
        $directory = $pending.Pop()
        $isRoot = [string]::Equals(
            $directory.FullName,
            $canonicalRoot,
            [StringComparison]::OrdinalIgnoreCase)
        foreach ($entry in $directory.EnumerateFileSystemInfos()) {
            if ($entry -is [IO.DirectoryInfo]) {
                if ($isRoot -and $entry.Name -in $excludedRootDirectories) {
                    continue
                }
                if (($entry.Attributes -band
                        [IO.FileAttributes]::ReparsePoint) -ne 0) {
                    throw "Source manifest refuses a reparse-point directory: $($entry.FullName)"
                }
                $pending.Push([IO.DirectoryInfo]$entry)
                continue
            }
            $relative = [IO.Path]::GetRelativePath(
                $canonicalRoot, $entry.FullName).Replace('\', '/')
            if ($relative -notin @(
                    'AGENTS.md', 'mod-build.ps1', 'mod-build.cmd')) {
                Write-Output ([IO.FileInfo]$entry)
            }
        }
    }
}

function Get-ValidationSourceSnapshot([string]$Root) {
    $entries = @(
        Get-PublicValidationSourceFiles -Root $Root |
            ForEach-Object {
                $relative = [IO.Path]::GetRelativePath(
                    $Root, $_.FullName).Replace('\', '/')
                [pscustomobject][ordered]@{
                    path = $relative
                    bytes = $_.Length
                    sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath (
                        $_.FullName)).Hash.ToLowerInvariant()
                }
            } |
            Sort-Object { $_.path }
    )
    $rows = @($entries | ForEach-Object {
        "$($_.path)|$($_.bytes)|$($_.sha256)"
    })
    $bytes = [Text.Encoding]::UTF8.GetBytes(
        ($rows -join "`n") + "`n")
    return [ordered]@{
        fileCount = $entries.Count
        totalBytes = [long]($entries |
            Measure-Object -Property bytes -Sum).Sum
        rootSha256 = [Convert]::ToHexString(
            [Security.Cryptography.SHA256]::HashData($bytes)).
            ToLowerInvariant()
        files = $entries
    }
}

$projectRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$originalModuleRoot = if ($SourceModule) {
    [IO.Path]::GetFullPath((Join-Path ([IO.Path]::GetFullPath($OriginalSourceRoot)) $SourceModule.Replace('/', '\')))
} else {
    [IO.Path]::GetFullPath($OriginalSourceRoot)
}
if (-not (Test-Path -LiteralPath $originalModuleRoot -PathType Container)) {
    throw "Original source module does not exist: $originalModuleRoot"
}
$runtimeSessionRunner = Join-Path $PSScriptRoot (
    'Invoke-ModporterRuntimeSession.ps1')
$runtimeInventory = Join-Path $PSScriptRoot (
    'runtime_process_inventory.ps1')
$requiredPublicFiles = @(
    $runtimeSessionRunner,
    $runtimeInventory,
    (Join-Path $projectRoot 'gradle/modporter-testing.gradle'),
    (Join-Path $PSScriptRoot 'run_gradle.py'),
    (Join-Path $PSScriptRoot 'modporter_build.py')
)
foreach ($requiredAdapter in $requiredPublicFiles) {
    if (-not (Test-Path -LiteralPath $requiredAdapter -PathType Leaf)) {
        throw "Public runtime adapter is missing: $requiredAdapter"
    }
}

$configPath = if ([IO.Path]::IsPathRooted($TargetConfig)) {
    [IO.Path]::GetFullPath($TargetConfig)
} else {
    [IO.Path]::GetFullPath((Join-Path $projectRoot $TargetConfig))
}
if (-not (Test-Path -LiteralPath $configPath -PathType Leaf)) {
    throw "Target config does not exist: $configPath"
}

$runId = '{0}-{1}-{2}' -f @(
    $Lane,
    [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffffffZ'),
    [guid]::NewGuid().ToString('N')
)
$evidenceParent = Join-Path $projectRoot 'build\validation-evidence'
$evidenceDirectory = Join-Path $evidenceParent $runId
$runtimeRoot = Join-Path $projectRoot 'build\validation-runtime'
if ($RuntimeGroup) { $runtimeRoot = Join-Path $runtimeRoot "groups\$RuntimeGroup" }
$runtimeDirectory = Join-Path $runtimeRoot $Lane
$runtimeLog = Join-Path $evidenceDirectory 'runtime.log'
# The lane's own game log (full logger names), copied from the runtime directory after the session for the log audit.
$gameLog = Join-Path $evidenceDirectory 'game-latest.log'
$sessionReceipt = Join-Path $evidenceDirectory 'runtime-session.json'
$logAuditReceipt = Join-Path $evidenceDirectory 'log-audit.json'
$harnessReceipt = Join-Path $evidenceDirectory 'harness.json'
$stagingReceipt = Join-Path $evidenceDirectory 'staging.json'
$baselineReceipt = Join-Path $evidenceDirectory 'original-source-baseline.json'
$sourceManifestReceipt = Join-Path $evidenceDirectory (
    'harness-source-manifest.json')
$worldAuditReceipt = Join-Path $evidenceDirectory (
    'pristine-world-post-run.json')
$runReceipt = Join-Path $evidenceDirectory 'validation-run.json'
$expectedGameTestsReceipt = Join-Path $evidenceDirectory 'gametest-expected.json'
$gameTestClassificationReceipt = Join-Path $evidenceDirectory (
    'gametest-source-classification.json')
$gameTestMode = 'smoke'
$gameTestNamespace = ''
$runtimeTimeoutSeconds = 900
$expectedScenarioIds = if ($Lane -eq 'client') {
    @(
        'target-jar-origin',
        'client-world-ready',
        'creative-inventory-rendered',
        'mod-creative-tabs-all-rows-rendered'
    )
} elseif ($Lane -eq 'gametest') {
    @('target-jar-origin', 'native-gametest-smoke')
} else {
    @('target-jar-origin', 'dedicated-server-ready-save-stop')
}
$expectedScenarioCount = $expectedScenarioIds.Count
$pwsh = (Get-Command pwsh -ErrorAction Stop).Source
$hiddenAdapter = Join-Path $PSScriptRoot 'Run-HiddenValidationGradle.ps1'

if (Test-Path -LiteralPath $evidenceDirectory) {
    throw "Immutable validation output root already exists: $evidenceDirectory"
}
$outputPaths = @(
    $runtimeLog,
    $gameLog,
    $sessionReceipt,
    $logAuditReceipt,
    $harnessReceipt,
    $stagingReceipt,
    $baselineReceipt,
    $sourceManifestReceipt,
    $runReceipt
)
if ($Lane -eq 'client') {
    $outputPaths += $worldAuditReceipt
}
if ($Lane -eq 'gametest') {
    $outputPaths += @($expectedGameTestsReceipt, $gameTestClassificationReceipt)
}
foreach ($outputPath in $outputPaths) {
    if (Test-Path -LiteralPath $outputPath) {
        throw "Immutable validation output already exists: $outputPath"
    }
}
New-Item -ItemType Directory -Path $evidenceDirectory | Out-Null
if ($Lane -eq 'gametest') {
    # Derive the expected upstream tests from the original 1.21.1 source, independently of the
    # candidate: inputs without upstream GameTests keep the one-test smoke boundary; inputs with
    # them run exactly their own ported tests natively.
    $sourceRoot = Join-Path $originalModuleRoot 'src'
    if (-not (Test-Path -LiteralPath $sourceRoot -PathType Container)) {
        throw "Cannot classify upstream GameTests: source directory missing: $sourceRoot"
    }
    $sourceFiles = @(Get-ChildItem -LiteralPath $sourceRoot -Recurse -File |
        Where-Object { $_.Extension -in @('.java', '.kt', '.groovy', '.json') })
    if ($sourceFiles.Count -eq 0) { throw 'Cannot classify an empty upstream source tree' }
    $testMarkers = @($sourceFiles | Select-String -Pattern (
        '@(?:[\w.]+\.)?GameTest\b|@(?:[\w.]+\.)?GameTestHolder\b|Registries\.TEST_(?:FUNCTION|INSTANCE)|"type"\s*:\s*"(?:minecraft:)?(?:function|block_based)"'))
    $testInstanceFiles = @($sourceFiles | Where-Object {
            $_.FullName.Replace('\', '/') -match '/test_instance/' })
    $enumerator = Join-Path $PSScriptRoot 'upstream_gametests.py'
    $python = (Get-Command $(if ($IsWindows) { 'python' } else { 'python3' }) -CommandType Application -ErrorAction Stop |
        Select-Object -First 1).Source
    $acceptedArguments = @()
    if ($AcceptedGameTestLog) {
        $acceptedArguments = @('--accepted-log', [IO.Path]::GetFullPath($AcceptedGameTestLog))
        if ($AcceptedGameTestSourceRoot) {
            # The accepted converted tree has the original's layout: its mod project is the same -SourceModule.
            $acceptedModuleRoot = if ($SourceModule) {
                Join-Path $AcceptedGameTestSourceRoot $SourceModule.Replace('/', '\')
            } else {
                $AcceptedGameTestSourceRoot
            }
            $acceptedArguments += @('--accepted-source-root', [IO.Path]::GetFullPath($acceptedModuleRoot))
        }
    }
    & $python -B -I $enumerator $originalModuleRoot $expectedGameTestsReceipt @acceptedArguments | Out-Null
    $enumerationExitCode = $LASTEXITCODE
    if (-not (Test-Path -LiteralPath $expectedGameTestsReceipt -PathType Leaf)) {
        throw 'Upstream GameTest enumeration wrote no receipt'
    }
    $expectedGameTests = Get-Content -Raw -LiteralPath $expectedGameTestsReceipt | ConvertFrom-Json
    if ($enumerationExitCode -ne 0 -or [bool]$expectedGameTests.refused) {
        throw "Upstream GameTests cannot be enumerated from source: $(@($expectedGameTests.reasons) -join '; ')"
    }
    $expectedTests = @($expectedGameTests.tests)
    # Markers count only in the source sets the original gameTestServer run loads, and a test the run excludes
    # (another namespace) is accounted for by the enumerator.
    $requiredRoots = @($expectedGameTests.requiredSourceSets | ForEach-Object {
        [IO.Path]::GetFullPath((Join-Path $originalModuleRoot ([string]$_).Replace('/', '\'))) })
    $explained = @(@($expectedGameTests.tests) + @($expectedGameTests.excludedTests) | ForEach-Object {
        [IO.Path]::GetFullPath((Join-Path $originalModuleRoot ([string]$_.file).Replace('/', '\'))) })
    $inRequiredSet = {
        param($PathValue)
        @($requiredRoots | Where-Object { $PathValue.StartsWith($_ + $directorySeparator, $pathComparison) }).Count -gt 0
    }
    $testMarkers = @($testMarkers | Where-Object { (& $inRequiredSet $_.Path) -and $_.Path -notin $explained })
    $testInstanceFiles = @($testInstanceFiles | Where-Object { & $inRequiredSet $_.FullName })
    if ($expectedTests.Count -eq 0) {
        if ($testMarkers.Count -gt 0 -or $testInstanceFiles.Count -gt 0) {
            throw 'Upstream GameTest markers were found but no upstream test could be enumerated; the smoke fallback cannot replace them'
        }
    } else {
        $namespaces = @($expectedTests | ForEach-Object { ([string]$_.id).Split(':')[0] } | Sort-Object -Unique)
        if ($namespaces.Count -ne 1) {
            throw "Upstream GameTests span several namespaces ($($namespaces -join ', ')); one native selector cannot run exactly them"
        }
        if ($namespaces[0] -notmatch '^[a-z0-9_.\-]+$' -or $namespaces[0] -eq 'exact_jar_validation') {
            throw "Upstream GameTest namespace cannot be selected natively: $($namespaces[0])"
        }
        $gameTestMode = 'upstream'
        $gameTestNamespace = $namespaces[0]
        # Batches run in sequence; bound the session by the sum of every declared timeout.
        $totalTicks = [long]($expectedTests | Measure-Object -Property timeoutTicks -Sum).Sum
        $runtimeTimeoutSeconds = [int][Math]::Min(7200, 900 + [Math]::Ceiling($totalTicks / 20.0))
    }
    Write-JsonImmutable $gameTestClassificationReceipt ([ordered]@{
        mode = if ($gameTestMode -eq 'upstream') { 'upstream-tests-run-natively' } else { 'smoke-only-when-upstream-has-no-gametests' }
        upstreamSourceRoot = $sourceRoot
        scannedFileCount = $sourceFiles.Count
        upstreamGameTestsDetected = $gameTestMode -eq 'upstream'
        expectedTestCount = $expectedTests.Count
        testNamespace = $gameTestNamespace
        nativeSelector = if ($gameTestMode -eq 'upstream') { "${gameTestNamespace}:*" } else { 'exact_jar_validation:modporter_smoke' }
        runtimeTimeoutSeconds = $runtimeTimeoutSeconds
        expectedTests = Get-ArtifactOrNull $expectedGameTestsReceipt
        files = @($sourceFiles | Sort-Object FullName | ForEach-Object { Get-ArtifactOrNull $_.FullName })
    })
    if ($gameTestMode -eq 'upstream') {
        $expectedScenarioIds = @('target-jar-origin', 'native-gametest-upstream')
        $expectedScenarioCount = $expectedScenarioIds.Count
    }
}
& (Join-Path $PSScriptRoot 'Test-ExpectedContentBaseline.ps1') -TargetConfig $configPath -OriginalSourceRoot $OriginalSourceRoot -OutputPath $baselineReceipt | Out-Null
$baselineArtifactBefore = Get-ArtifactOrNull $baselineReceipt
if ($null -eq $baselineArtifactBefore) {
    throw "Original-source baseline receipt was not created: $baselineReceipt"
}
# A proven-empty manifest (noItemRegistrations) is verified by the client lane's zero-item scenario; its proof
# must cover the same source module this lane reads.
$baselineDocument = Get-Content -Raw -LiteralPath $baselineReceipt | ConvertFrom-Json
$noItemRegistrations = [bool]$baselineDocument.expectedContentManifest.noItemRegistrations
if ($Lane -eq 'client') {
    $runtimeTimeoutSeconds += 5 * [int]$baselineDocument.expectedRegisteredItemCount
}
if ($noItemRegistrations -and
        [string]$baselineDocument.expectedContentManifest.noItemRegistrationProof.module -cne $SourceModule) {
    throw "The zero-item proof module ($($baselineDocument.expectedContentManifest.noItemRegistrationProof.module)) is not the lane's source module ($SourceModule)"
}
if ($Lane -eq 'client' -and $noItemRegistrations) {
    $expectedScenarioIds = @(
        'target-jar-origin',
        'client-world-ready',
        'creative-inventory-rendered',
        'target-namespace-registers-no-items'
    )
    $expectedScenarioCount = $expectedScenarioIds.Count
}
$dimensionVerifier = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../../../scripts/verify_dimension_gate.py'))
$dimensionReceipt = Join-Path $evidenceDirectory 'dimension-visits.json'
$sourceSnapshotBefore = Get-ValidationSourceSnapshot $projectRoot
Write-JsonImmutable $sourceManifestReceipt ([ordered]@{
    schemaVersion = 1
    projectRoot = $projectRoot
    fileCount = $sourceSnapshotBefore.fileCount
    totalBytes = $sourceSnapshotBefore.totalBytes
    rootSha256 = $sourceSnapshotBefore.rootSha256
    files = $sourceSnapshotBefore.files
    capturedAtUtc = [DateTime]::UtcNow.ToString('o')
})

. (Join-Path $PSScriptRoot 'RouteCandidateSupport.ps1')
$nativeCache = $null
$cacheLease = $null
try {
    if (!$Fresh) {
        try {
            $config = @{}
            $configSha256 = Get-Sha256 $configPath
            foreach ($rawLine in [IO.File]::ReadAllLines($configPath)) {
                $line = $rawLine.Trim()
                if (!$line -or $line.StartsWith('#') -or $line.StartsWith('!')) { continue }
                if ($line -cnotmatch '^([A-Za-z][A-Za-z0-9]*)\s*=([^\\]*)$' -or $config.ContainsKey($Matches[1])) {
                    throw 'Receipt reuse requires an unambiguous portable validation config'
                }
                $config[$Matches[1]] = $Matches[2].Trim()
            }
            function Get-ValidationInputPath([string]$Value) {
                $path = if ([IO.Path]::IsPathRooted($Value)) { $Value } else { Join-Path (Split-Path -Parent $configPath) $Value }
                $path = [IO.Path]::GetFullPath($path)
                if ([IO.Path]::GetRelativePath((Join-Path $projectRoot 'build/validation-runtime'), $path) -notmatch '^(?:\.\.(?:[\\/]|$)|[A-Za-z]:[\\/]|[\\/])') {
                    throw 'A validation input is inside a generated runtime'
                }
                return $path
            }
            $archive = Get-ArtifactOrNull (Get-ValidationInputPath $config.targetJarPath)
            if (!$archive -or [IO.Path]::GetExtension($archive.path) -ne '.jar' -or
                $archive.sha256 -cne $config.targetJarSha256) { throw 'Runtime target artifact differs' }
            $pythonExe = (Get-Command $(if ($IsWindows) { 'python' } else { 'python3' }) -CommandType Application | Select-Object -First 1).Source
            $inventory = Join-Path $evidenceDirectory 'runtime-classpaths.json'
            $properties = @("--project-prop", "validationTargetConfig=$($configPath.Replace('\', '/'))",
                "--project-prop", "validationRuntimeInputs=$($inventory.Replace('\', '/'))")
            $cacheArguments = @(if ($Offline) { '--offline' })
            Push-Location -LiteralPath $projectRoot
            try {
                & $pythonExe -B (Join-Path $PSScriptRoot 'run_gradle.py') gradle -- writeValidationRuntimeInputs `
                    @properties @cacheArguments *> (Join-Path $evidenceDirectory 'cache-gradle.log')
                if ($LASTEXITCODE -ne 0) { throw 'Cannot resolve test classpaths for receipt reuse' }
            } finally { Pop-Location }
            $classpath = Get-Content $inventory -Raw | ConvertFrom-Json -AsHashtable
            $launcher = @{ client = 'runValidationClient'; server = 'runValidationServer'; gametest = 'runValidationGameTest' }[$Lane]
            $java = $classpath.runs[$launcher].java
            $verifier = Join-Path $PSScriptRoot '../../../../scripts/verify_neo2612_acceptance.py'
            $files = [ordered]@{
                candidate = $archive.path; java = $java
                javaModules = Join-Path (Split-Path -Parent (Split-Path -Parent $java)) 'lib/modules'
                expectedContent = $baselineDocument.expectedContentManifest.path
                verifier = $verifier; runtimePolicy = Join-Path $projectRoot 'config/known-log-conditions.json'
                cacheCode = Join-Path $PSScriptRoot '../../../../scripts/strict_case_cache.py'
            }
            if ($Lane -eq 'client' -and $env:MODPORTER_CLIENT_DEPENDENCY_CONTROL) {
                $files.clientDependencyControl = Join-Path $env:MODPORTER_CLIENT_DEPENDENCY_CONTROL 'validation-run.json'
                $files.clientControlVerifier = Join-Path $PSScriptRoot '../../../../scripts/external_client_control.py'
            }
            foreach ($item in @(@('acceptedGameTestLog', $AcceptedGameTestLog), @('acceptedClientLog', $AcceptedClientLog), @('portCatalog', $PortCatalog))) {
                if ($item[1]) { $files[$item[0]] = $item[1] }
            }
            Add-PrivateCacheBindings $files
            $trees = [ordered]@{
                originalSource = $OriginalSourceRoot; validation = $projectRoot
                input = if ($InputRoot) { $InputRoot } else { $OriginalSourceRoot }
            }
            if ($AcceptedGameTestSourceRoot) { $trees.acceptedGameTestSource = $AcceptedGameTestSourceRoot }
            if ($Lane -eq 'client') {
                $world = (Resolve-Path -LiteralPath (Get-ValidationInputPath $config.pristineWorldPath)).Path
                if ($world.Replace('\','/') -match '(?i)/\.minecraft/saves(?:/|$)') { throw 'Client world must be an owned fixture' }
                $trees.pristineWorld = $world
            }
            if ($Lane -eq 'gametest' -and $config['gameTestDatapackRoot']) {
                $trees.gameTestDatapack = Join-Path (Get-ValidationInputPath $config.gameTestDatapackRoot) 'data'
            }
            $pins = [ordered]@{}
            $dependencyOrder = @(foreach ($dependency in [string]$config['runtimeDependencies'] -split ';') {
                $dependency = $dependency.Trim()
                if (!$dependency) { continue }
                if ($dependency -cmatch '^file:(.+)#sha256=([a-f0-9]{64})$') {
                    $depHash = $Matches[2]
                    $depPath = Get-ValidationInputPath $Matches[1]
                    if ((Get-Sha256 $depPath) -cne $depHash) { throw 'Runtime dependency JAR differs from its pin' }
                    $pins[$depHash] = $depPath
                    "file:#sha256=$depHash"
                } else { $dependency }
            })
            foreach ($property in @('targetJarPath', 'expectedContentManifestPath', 'pristineWorldPath', 'gameTestDatapackRoot', 'runtimeDependencies')) {
                $config.Remove($property)
            }
            $scope = Join-Path $evidenceDirectory 'strict-cache-scope.json'
            Write-JsonImmutable $scope ([ordered]@{
                case = $baselineDocument.targetModId; mode = 'native'; target = 'neoforge@26.1.2'; sourceModule = $SourceModule
                files = $files; trees = $trees; runtimeClasspaths = $inventory; runtimeDependencies = $pins
                configGuard = @{ path = $configPath; sha256 = $configSha256 }
                profile = [ordered]@{
                    settings = $config; dependencyOrder = $dependencyOrder
                    gate = $Lane; offline = [bool]$Offline; mode = $gameTestMode; namespace = $gameTestNamespace
                    os = [Runtime.InteropServices.RuntimeInformation]::OSDescription
                    host = [Net.Dns]::GetHostName(); javaOptions = [string]$env:JAVA_TOOL_OPTIONS
                    jdkOptions = [string]$env:JDK_JAVA_OPTIONS; vmOptions = [string]$env:_JAVA_OPTIONS
                }
            })
            $snapshot = Join-Path $evidenceDirectory 'strict-cache-fingerprint.json'
            $cache = Join-Path $projectRoot 'build/strict-lane-cache'
            $attempt = Open-StrictReceiptCache $pythonExe $scope $cache $snapshot
            $cacheLease = $attempt.lease
            $hit = $attempt.hit
            $nativeCache = @{ scope = $scope; cache = $cache; snapshot = $snapshot; tool = $attempt.script; python = $pythonExe; archive = $archive }
        } catch { Write-Warning "Native lane reuse unavailable: $($_.Exception.Message)" }
        if ($nativeCache -and $hit) {
            $previous = Get-Content -Raw -LiteralPath $hit.path | ConvertFrom-Json
            $run = Get-Content -Raw -LiteralPath $previous.run.path | ConvertFrom-Json
            Write-JsonImmutable (Join-Path $evidenceDirectory 'reused-native-lane.json') @{ reused = $true; receipt = $hit; run = $previous.run }
            [pscustomobject]@{
                runId = $run.runId; lane = $Lane; reused = $true; recycledRuntime = $null
                evidenceDirectory = Split-Path -Parent $previous.run.path; runReceipt = $previous.run.path
                harnessReceipt = $run.artifacts.harnessReceipt.path; stagingReceipt = $run.artifacts.stagingReceipt.path
                originalSourceBaselineReceipt = $run.artifacts.originalSourceBaselineReceipt.path
                harnessSourceManifest = $run.artifacts.harnessSourceManifest.path
                sessionReceipt = $run.artifacts.runtimeSessionReceipt.path; runtimeLog = $run.artifacts.runtimeLog.path
                logAuditReceipt = $run.artifacts.logAuditReceipt.path
                pristineWorldPostRunReceipt = if ($Lane -eq 'client') { $run.artifacts.pristineWorldPostRunReceipt.path } else { $null }
            }
            return
        }
    }

$recycledRuntime = Invoke-RecycleOwnedRuntime $Lane $runtimeRoot $RecycleHelper
$oldLane = $env:EXACT_JAR_VALIDATION_LANE
$oldRuntimeGroup = $env:EXACT_JAR_VALIDATION_RUNTIME_GROUP
$oldTargetConfig = $env:EXACT_JAR_VALIDATION_TARGET_CONFIG
$oldHarnessReceipt = $env:EXACT_JAR_VALIDATION_HARNESS_RECEIPT
$oldBaselineReceipt = $env:EXACT_JAR_VALIDATION_BASELINE_RECEIPT
$oldGameTestMode = $env:EXACT_JAR_VALIDATION_GAMETEST_MODE
$oldGameTestNamespace = $env:EXACT_JAR_VALIDATION_GAMETEST_NAMESPACE
$oldOffline = $env:EXACT_JAR_VALIDATION_OFFLINE
$sessionStartedUtc = [DateTime]::UtcNow
try {
    $env:EXACT_JAR_VALIDATION_LANE = $Lane
    $env:EXACT_JAR_VALIDATION_RUNTIME_GROUP = $RuntimeGroup
    $env:EXACT_JAR_VALIDATION_TARGET_CONFIG = $configPath
    $env:EXACT_JAR_VALIDATION_HARNESS_RECEIPT = $harnessReceipt
    $env:EXACT_JAR_VALIDATION_BASELINE_RECEIPT = $baselineReceipt
    $env:EXACT_JAR_VALIDATION_GAMETEST_MODE = if ($Lane -eq 'gametest') { $gameTestMode } else { $null }
    $env:EXACT_JAR_VALIDATION_GAMETEST_NAMESPACE = if ($Lane -eq 'gametest' -and $gameTestMode -eq 'upstream') { $gameTestNamespace } else { $null }
    $env:EXACT_JAR_VALIDATION_OFFLINE = if ($Offline) { 'true' } else { $null }
    & $pwsh `
        -NoProfile `
        -File $runtimeSessionRunner `
        -ProjectRoot $projectRoot `
        -Executable $hiddenAdapter `
        -RuntimeKind $(if ($Lane -eq 'gametest') { 'gametest-server' } else { $Lane }) `
        -RuntimeDirectory $runtimeDirectory `
        -ReceiptPath $sessionReceipt `
        -HarnessReceiptPath $harnessReceipt `
        -ExpectedScenarioCount $expectedScenarioCount `
        -ExpectedScenarioIdsCsv ($expectedScenarioIds -join '|') `
        -ExpectedProcessStartCount 1 `
        -ExpectedWorldLoadCount 1 `
        -TimeoutSeconds $runtimeTimeoutSeconds *> $runtimeLog
    $runtimeExitCode = $LASTEXITCODE
} finally {
    $env:EXACT_JAR_VALIDATION_LANE = $oldLane
    $env:EXACT_JAR_VALIDATION_RUNTIME_GROUP = $oldRuntimeGroup
    $env:EXACT_JAR_VALIDATION_TARGET_CONFIG = $oldTargetConfig
    $env:EXACT_JAR_VALIDATION_HARNESS_RECEIPT = $oldHarnessReceipt
    $env:EXACT_JAR_VALIDATION_BASELINE_RECEIPT = $oldBaselineReceipt
    $env:EXACT_JAR_VALIDATION_GAMETEST_MODE = $oldGameTestMode
    $env:EXACT_JAR_VALIDATION_GAMETEST_NAMESPACE = $oldGameTestNamespace
    $env:EXACT_JAR_VALIDATION_OFFLINE = $oldOffline
}

$auditExitCode = 0
$auditFailure = ''
$runtimeGameLog = Join-Path $runtimeDirectory 'logs\latest.log'
# Only this session's game log: the runtime directory is reused, so an older latest.log is never copied.
if ((Test-Path -LiteralPath $runtimeGameLog -PathType Leaf) -and
        (Get-Item -LiteralPath $runtimeGameLog).LastWriteTimeUtc -ge $sessionStartedUtc) {
    Copy-Item -LiteralPath $runtimeGameLog -Destination $gameLog
}
try {
    $auditArguments = @{
        Lane = $Lane
        LogPath = $runtimeLog
        HarnessReceiptPath = $harnessReceipt
        OutputPath = $logAuditReceipt
    }
    if (Test-Path -LiteralPath $gameLog -PathType Leaf) {
        $auditArguments.GameLogPath = $gameLog
    }
    if ($Lane -eq 'gametest' -and $gameTestMode -eq 'upstream') {
        $auditArguments.ExpectedGameTestsPath = $expectedGameTestsReceipt
    }
    if ($Lane -eq 'client' -and $noItemRegistrations) {
        $auditArguments.NoItemRegistrations = $true
    }
    if (-not [string]::IsNullOrWhiteSpace($InputRoot)) {
        $auditArguments.InputModuleRoot = if ($SourceModule) {
            Join-Path $InputRoot $SourceModule.Replace('/', '\')
        } else {
            $InputRoot
        }
    }
    if ($Lane -eq 'client') {
        if (-not [string]::IsNullOrWhiteSpace($AcceptedClientLog)) {
            $auditArguments.AcceptedClientLog = $AcceptedClientLog
        }
        if (-not [string]::IsNullOrWhiteSpace($PortCatalog)) {
            $auditArguments.PortCatalog = $PortCatalog
        }
    }
    & (Join-Path $PSScriptRoot 'Test-ValidationLogs.ps1') @auditArguments
    if ($Lane -eq 'client') {
        $staged = Get-Content -LiteralPath $stagingReceipt -Raw | ConvertFrom-Json
        $dimensionArgs = @('-B', $dimensionVerifier, '--log', $runtimeLog, '--log', $gameLog,
            '--harness', $harnessReceipt, '--audit', $logAuditReceipt, '--input', $staged.sourceJarPath, '--input', $originalModuleRoot,
            '--manifest', $staged.expectedContentManifest.path, '--namespace', $staged.targetModId,
            '--output', $dimensionReceipt)
        if ($InputRoot) {
            $inputModule = if ($SourceModule) { Join-Path $InputRoot $SourceModule } else { $InputRoot }
            $dimensionArgs += @('--input', $inputModule)
        }
        $dimensionPython = (Get-Command python -CommandType Application | Select-Object -First 1).Source
        $verifiedVisits = & $dimensionPython @dimensionArgs 2>&1
        if ($LASTEXITCODE -ne 0 -or !(Test-Path -LiteralPath $dimensionReceipt -PathType Leaf)) {
            throw "Dimension visit audit failed: $verifiedVisits"
        }
    }
} catch {
    $auditExitCode = 1
    $auditFailure = $_.Exception.Message
}

$worldAuditExitCode = 0
$worldAuditFailure = ''
if ($Lane -eq 'client') {
    try {
        & (Join-Path $PSScriptRoot 'Test-PristineWorldUnchanged.ps1') `
            -TargetConfig $configPath `
            -OutputPath $worldAuditReceipt
    } catch {
        $worldAuditExitCode = 1
        $worldAuditFailure = $_.Exception.Message
    }
}

$sourceSnapshotAfter = Get-ValidationSourceSnapshot $projectRoot
$sourceAuditExitCode = if ($sourceSnapshotAfter.rootSha256 -eq
        $sourceSnapshotBefore.rootSha256) { 0 } else { 1 }
$sourceAuditFailure = if ($sourceAuditExitCode -eq 0) {
    ''
} else {
    "Validation source changed during the run: before=$($sourceSnapshotBefore.rootSha256), after=$($sourceSnapshotAfter.rootSha256)"
}
$baselineArtifactAfter = Get-ArtifactOrNull $baselineReceipt
$baselineAuditExitCode = if ($null -ne $baselineArtifactAfter -and
        $baselineArtifactBefore.sha256 -ceq $baselineArtifactAfter.sha256 -and
        [long]$baselineArtifactBefore.bytes -eq [long]$baselineArtifactAfter.bytes) { 0 } else { 1 }
$baselineAuditFailure = if ($baselineAuditExitCode -eq 0) {
    ''
} else {
    'Original-source baseline receipt changed or disappeared during validation'
}
$passed = $runtimeExitCode -eq 0 -and
    $auditExitCode -eq 0 -and
    $baselineAuditExitCode -eq 0 -and
    $worldAuditExitCode -eq 0 -and
    $sourceAuditExitCode -eq 0
Write-JsonImmutable $runReceipt ([ordered]@{
    schemaVersion = 1
    runId = $runId
    lane = $Lane
    gameTestMode = if ($Lane -eq 'gametest') { $gameTestMode } else { $null }
    sourceModule = $SourceModule
    noItemRegistrations = $noItemRegistrations
    runtimeDirectory = [IO.Path]::GetFullPath($runtimeDirectory)
    targetConfig = Get-ArtifactOrNull $configPath
    exitResults = [ordered]@{
        runtimeSession = $runtimeExitCode
        strictLogAudit = $auditExitCode
        originalSourceBaselineUnchanged = $baselineAuditExitCode
        harnessSourceUnchanged = $sourceAuditExitCode
        pristineWorldPostRun = if ($Lane -eq 'client') {
            $worldAuditExitCode
        } else {
            $null
        }
    }
    failures = [ordered]@{
        strictLogAudit = $auditFailure
        originalSourceBaselineUnchanged = $baselineAuditFailure
        harnessSourceUnchanged = $sourceAuditFailure
        pristineWorldPostRun = $worldAuditFailure
    }
    artifacts = [ordered]@{
        runtimeLog = Get-ArtifactOrNull $runtimeLog
        gameLog = Get-ArtifactOrNull $gameLog
        harnessSourceManifest = Get-ArtifactOrNull (
            $sourceManifestReceipt)
        stagingReceipt = Get-ArtifactOrNull $stagingReceipt
        originalSourceBaselineReceipt = $baselineArtifactAfter
        harnessReceipt = Get-ArtifactOrNull $harnessReceipt
        dimensionVisits = if ($Lane -eq 'client') { Get-ArtifactOrNull $dimensionReceipt } else { $null }
        runtimeSessionReceipt = Get-ArtifactOrNull $sessionReceipt
        logAuditReceipt = Get-ArtifactOrNull $logAuditReceipt
        nativeGameTestReport = if ($Lane -eq 'gametest') {
            Get-ArtifactOrNull (Join-Path $evidenceDirectory 'gametest-results.xml')
        } else { $null }
        gameTestSourceClassification = if ($Lane -eq 'gametest') {
            Get-ArtifactOrNull $gameTestClassificationReceipt
        } else { $null }
        expectedUpstreamGameTests = if ($Lane -eq 'gametest') {
            Get-ArtifactOrNull $expectedGameTestsReceipt
        } else { $null }
        pristineWorldPostRunReceipt = if ($Lane -eq 'client') {
            Get-ArtifactOrNull $worldAuditReceipt
        } else {
            $null
        }
    }
    harnessSource = [ordered]@{
        beforeRootSha256 = $sourceSnapshotBefore.rootSha256
        afterRootSha256 = $sourceSnapshotAfter.rootSha256
        unchanged = $sourceAuditExitCode -eq 0
    }
    passed = $passed
    sealedAtUtc = [DateTime]::UtcNow.ToString('o')
})

if ($runtimeExitCode -ne 0) {
    throw "Runtime $Lane validation failed with exit code $runtimeExitCode; see $runtimeLog"
}
if ($auditExitCode -ne 0) {
    throw "Strict $Lane log audit failed: $auditFailure; see $logAuditReceipt"
}
if ($baselineAuditExitCode -ne 0) {
    throw $baselineAuditFailure
}
if ($sourceAuditExitCode -ne 0) {
    throw $sourceAuditFailure
}
if ($worldAuditExitCode -ne 0) {
    throw "Pristine client world post-run audit failed: $worldAuditFailure; see $worldAuditReceipt"
}

if ($nativeCache) {
    $sealedLane = Join-Path $evidenceDirectory 'native-lane-cache-receipt.json'
    Write-JsonImmutable $sealedLane ([ordered]@{
        schema = 'modporter.neo2612-native-lane-cache.v1'; passed = $true; target = 'neoforge@26.1.2'
        modId = $baselineDocument.targetModId; lane = $Lane; sourceModule = $SourceModule
        candidate = $nativeCache.archive; run = Get-ArtifactOrNull $runReceipt
    })
    $retained = & $nativeCache.python -B $nativeCache.tool $nativeCache.scope $nativeCache.cache $nativeCache.snapshot --receipt $sealedLane | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or ($retained -and $retained.PSObject.Properties.Name -contains 'unavailable')) {
        Write-Warning "Native lane receipt was not cached: $($retained.unavailable)"
    }
}

[pscustomobject]@{
    runId = $runId
    lane = $Lane
    reused = $false
    recycledRuntime = $recycledRuntime
    evidenceDirectory = $evidenceDirectory
    harnessReceipt = $harnessReceipt
    stagingReceipt = $stagingReceipt
    originalSourceBaselineReceipt = $baselineReceipt
    harnessSourceManifest = $sourceManifestReceipt
    sessionReceipt = $sessionReceipt
    runtimeLog = $runtimeLog
    logAuditReceipt = $logAuditReceipt
    pristineWorldPostRunReceipt = if ($Lane -eq 'client') {
        $worldAuditReceipt
    } else {
        $null
    }
    runReceipt = $runReceipt
}
} finally {
    if ($cacheLease) { $cacheLease.Dispose() }
}





