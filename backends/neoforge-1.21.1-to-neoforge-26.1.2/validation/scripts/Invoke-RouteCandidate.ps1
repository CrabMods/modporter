[CmdletBinding()]
param(
    # Run id of this acceptance attempt; names the immutable evidence root build/route-candidates/<RunId>.
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[a-z0-9][a-z0-9._-]{1,63}$')]
    [string]$RunId,

    # The ported 26.1.2 project (contains MODPORTER-PROVENANCE.json).
    [Parameter(Mandatory = $true)]
    [string]$ProjectRoot,

    # The pinned upstream git checkout the lanes' original-source baseline binds.
    [Parameter(Mandatory = $true)]
    [string]$OriginalSourceRoot,

    # For a batch-pinned GitHub source ZIP only. The full Git tree and extracted
    # bytes are checked again at each lane. No fallback from a failed checkout.
    [string]$OriginalSourceArchive = '',

    # The 1.21.1 input the candidate was ported from.
    [Parameter(Mandatory = $true)]
    [string]$InputRoot,

    # The ModPorter JAR that produced the candidate (its SHA-256 is in MODPORTER-PROVENANCE.json).
    [Parameter(Mandatory = $true)]
    [string]$Producer,

    # Owned, read-only 1.21.1 creative save matching fixtures/client-world.manifest.json. Strict only.
    [string]$PristineWorldPath = '',

    [ValidateSet('Candidate', 'Headless', 'Strict')]
    [string]$Scope = 'Strict',

    # Gradle subproject that is the mod (for example worldedit-forge), relative to both source roots.
    [ValidatePattern('^$|^[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)*$')]
    [string]$SourceModule = '',

    # Runtime registry receipt of the accepted 1.21.1 build (schema modporter.runtime-registry-receipt.v1) and its
    # SHA-256. Only for a target whose items the static rule cannot enumerate: the receipt then is the manifest
    # source, bound to this InputRoot by its tree digest and anchored by the registrations the rule does prove.
    [string]$ExpectedContentReceipt = '',

    [ValidatePattern('^$|^[0-9a-f]{64}$')]
    [string]$ExpectedContentReceiptSha256 = '',

    # Non-mod library candidate (docs/PORT_CANDIDATES.md): the target under the lanes is the library's own test mod
    # (src/test with META-INF/neoforge.mods.toml) with the exact library JAR pinned on the runtime classpath; the
    # library JAR must also link against its exact 26.1.2 runtime classpath (JarLinkage.java). The receipt is
    # modporter.neo2612-library-gate.v1 (scripts/verify_library_gate.py).
    [switch]$LibraryGate,

    # Optional route archive record (route-archive.init.gradle) of the accepted 1.21.1 build's own Shadow archive and
    # its SHA-256: the verifier compares the candidate archive with it, platform entries excluded.
    [string]$BaselineArchiveRecord = '',

    [ValidatePattern('^$|^[0-9a-f]{64}$')]
    [string]$BaselineArchiveRecordSha256 = '',

    # Record of a hidden 1.21.1 data run of this exact input (modporter.datagen-baseline.v1) and its SHA-256: every
    # recipe and loot table JSON file of the candidate's data run must equal that run's under the platform rules of
    # datagen_equivalence.py (the gate that judges replicated 1.21.1 datagen helpers by their output).
    [string]$DatagenBaseline = '',

    [ValidatePattern('^$|^[0-9a-f]{64}$')]
    [string]$DatagenBaselineSha256 = '',

    # Optional 1.21.1 build output archive of the input and its SHA-256. An input whose root has no license file is
    # accepted only by the verifier's no-root-license carry-over, which needs it for the license files that build ships.
    [string]$InputArchive = '',

    [ValidatePattern('^$|^[0-9a-f]{64}$')]
    [string]$InputArchiveSha256 = '',

    # The accepted 1.21.1 baseline's runGameTestServer log and converted tree, cross-checked by the GameTest lane.
    [string]$AcceptedGameTestLog = '',
    [string]$AcceptedGameTestSourceRoot = '',

    # Accepted 1.21.1 baseline runClient log for dynamic inherited client resource-defect verification.
    [string]$AcceptedClientLog = '',

    # Optional port candidate catalog (docs/PORT_CANDIDATES.md, for example S:\modporter-2612\ports-current.json): a
    # required runtime mod may come from a verified generated candidate whose gate receipt passed for its exact JAR.
    [string]$PortCatalog = '',

    # Optional JSON catalog of required runtime mods: {"mods": {"<modId>": {"coordinate": "g:a:v"} |
    # {"jar": "<absolute path>", "sha256": "<hex>"}}}.
    [string]$DependencyCatalog = '',

    # Dependencies required by this integration scenario, including source-declared optional mods.
    # Resolution and the runtime lanes apply the same exact JAR and loaded-mod checks as for required dependencies.
    [ValidatePattern('^[a-z][a-z0-9_]{1,63}$')]
    [string[]]$IntegrationRuntimeMods = @(),

    # Reviewed recycle-only helper. Only with it may this runner recycle an existing owned lane runtime,
    # always audited first and bound to the audited tree hash.
    [string]$RecycleHelper = '',

    # Reuse one named runtime scope for a mod across candidate iterations.
    [ValidatePattern('(?-i)^(?:[a-z0-9][a-z0-9._-]{0,38})?$')]
    [string]$RuntimeGroup = '',

    [string]$JavaHome = 'S:\modporter-2612\toolchains\jdk-25.0.5+8',

    [ValidatePattern('^[1-9][0-9]{0,4}[MG]$')]
    [string]$MaxHeap = '4G',

    [string]$Verifier = '',

    # The full strict receipt updates the local website catalog. Enable these
    # for public benchmark jobs that can register new mods or publish to main.
    [switch]$AddPublicWebsiteEntry,
    [switch]$PublishWebsiteCatalog,
    [switch]$SkipWebsiteCatalog,

    # Force fresh testing when investigating a flaky run.
    [switch]$Fresh,

    # Resolve Gradle dependencies from the populated cache for every candidate gate.
    [switch]$Offline
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if (-not $IsWindows -and -not $IsLinux) { throw 'Route validation requires Windows or Linux' }
if ($IsLinux -and $Scope -eq 'Strict') { throw 'Use -Scope Headless on Linux; the client lane requires the Windows renderer runner' }
if ($LibraryGate -and $Scope -ne 'Strict') { throw 'The library gate requires -Scope Strict' }
if ($SkipWebsiteCatalog -and ($AddPublicWebsiteEntry -or $PublishWebsiteCatalog)) {
    throw '-SkipWebsiteCatalog cannot be combined with website catalog updates'
}
if ($Scope -eq 'Strict' -and [string]::IsNullOrWhiteSpace($PristineWorldPath)) {
    throw '-PristineWorldPath is required for strict client validation'
}
if ($IsLinux -and -not $PSBoundParameters.ContainsKey('JavaHome')) { $JavaHome = $env:JAVA_HOME }
if ([string]::IsNullOrWhiteSpace($JavaHome)) { throw 'Specify -JavaHome or set JAVA_HOME on Linux' }
if ($IsLinux -and -not $RuntimeGroup) { $RuntimeGroup = 'run-' + [guid]::NewGuid().ToString('N') }

$validationRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$cacheArguments = @(if ($Offline) { '--offline' })
$evidenceRoot = Join-Path $validationRoot "build\route-candidates\$RunId"
$ledgerPath = Join-Path $evidenceRoot 'route-candidate.json'
$ledger = [ordered]@{
    schema = 'modporter.neo2612-route-candidate.v1'
    runId = $RunId
    scope = $Scope.ToLowerInvariant()
    runnerOs = if ($IsLinux) { 'linux' } else { 'windows' }
    offline = [bool]$Offline
    startedAtUtc = [DateTime]::UtcNow.ToString('o')
    steps = [ordered]@{}
    passed = $false
}

function Write-JsonOnce([string]$PathValue, [object]$Value) {
    if (Test-Path -LiteralPath $PathValue) { throw "Immutable route evidence already exists: $PathValue" }
    $temporary = "$PathValue.$([guid]::NewGuid().ToString('N')).tmp"
    $Value | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $temporary -Encoding utf8
    [IO.File]::Move($temporary, $PathValue, $false)
}

function Save-Ledger {
    $ledger.finishedAtUtc = [DateTime]::UtcNow.ToString('o')
    $temporary = "$ledgerPath.$([guid]::NewGuid().ToString('N')).tmp"
    $ledger | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $temporary -Encoding utf8
    Move-Item -LiteralPath $temporary -Destination $ledgerPath -Force
}

function Get-PortablePath([string]$PathValue) {
    return [IO.Path]::GetFullPath($PathValue).Replace('\', '/')
}

# Runs one command without a window; its standard output and error are written to a log file.
function Invoke-HiddenProcess([string]$FilePath, [string[]]$Arguments, [string]$WorkingDirectory,
        [string]$LogPath, [hashtable]$Environment) {
    $startInfo = [Diagnostics.ProcessStartInfo]::new()
    $startInfo.FileName = $FilePath
    $startInfo.WorkingDirectory = $WorkingDirectory
    $startInfo.UseShellExecute = $false
    $startInfo.CreateNoWindow = $true
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true
    foreach ($argument in $Arguments) { $startInfo.ArgumentList.Add($argument) }
    foreach ($key in $Environment.Keys) { $startInfo.Environment[$key] = [string]$Environment[$key] }
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $startInfo
    try {
        if (-not $process.Start()) { throw "Failed to start $FilePath" }
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        $process.WaitForExit()
        [IO.File]::WriteAllText($LogPath, $stdout.GetAwaiter().GetResult() + $stderr.GetAwaiter().GetResult(),
            [Text.UTF8Encoding]::new($false))
        return $process.ExitCode
    } finally {
        $process.Dispose()
    }
}
function Get-BuildEnvironment {
    $environment = @{
        JAVA_HOME = $JavaHome
        PATH = (Join-Path $JavaHome 'bin') + [IO.Path]::PathSeparator + $env:PATH
        # English compiler and Gradle diagnostics for the candidate's own build and data run.
        JAVA_TOOL_OPTIONS = '-Duser.language=en -Duser.country=US'
    }
    if ($env:TEMP) { $environment.TEMP = $env:TEMP }
    if ($env:TMP) { $environment.TMP = $env:TMP }
    return $environment
}

function Get-GradleCommand([string]$Root, [string[]]$Arguments, [switch]$UseBuildEntry) {
    return Get-RouteGradleCommand -Root $Root -Arguments $Arguments -UseBuildEntry:$UseBuildEntry
}

. (Join-Path $PSScriptRoot 'RouteCandidateSupport.ps1')
. (Join-Path $PSScriptRoot 'ExpectedContentManifest.ps1')

# Control data run (modporter.datagen-control-run.v1, datagen_log_audit.py): when a WARN line of the candidate's data run
# has no pinned evidence without it, a generated empty-mod project with the candidate run's NeoForge build, run type and
# exactly its development-only dependency JARs runs the same data task hidden in its own owned runtime session. Its plan,
# project, session receipt and log stay in the evidence root, sealed into datagen-control.json for the log audit.
function Invoke-DatagenControlRun([string]$Run, [string]$Task, [string]$CandidateLog, [string[]]$ModuleArguments) {
    $script = Join-Path $PSScriptRoot 'datagen_log_audit.py'
    $root = Join-Path $evidenceRoot 'datagen-control'
    $project = Join-Path $root 'project'
    $planPath = Join-Path $evidenceRoot 'datagen-control-plan.json'
    & $python -B -I $script --candidate $ProjectRoot @ModuleArguments --runtime-log $CandidateLog `
        --plan-control $project --data-run $Run --output $planPath | Out-Null
    $planExit = $LASTEXITCODE
    if ($planExit -eq 3) { return [ordered]@{ needed = $false; plan = Get-Artifact $planPath; record = $null } }
    if ($planExit -eq 2) {
        # No control run can reproduce the candidate run; the plan's reasons are the evidence, the audit keeps the lines.
        return [ordered]@{ needed = $true; plan = Get-Artifact $planPath; record = $null }
    }
    if ($planExit -ne 0) { throw "The datagen control plan failed ($planExit) for $CandidateLog" }
    $runtime = Join-Path $root 'runtime'
    $sessionReceipt = Join-Path $root 'session.json'
    $sessionLog = Join-Path $root 'session.log'
    $command = Get-GradleCommand $project (@($Task,
        '--init-script', (Join-Path $PSScriptRoot 'route-datagen.init.gradle'),
        '--project-prop', "modporterRuntimeDirectory=$(Get-PortablePath $runtime)",
        '--project-prop', "modporterDataRun=$Run", '--project-prop', "modporterDataMaxHeap=$MaxHeap",
        '--console=plain', '--no-daemon') + $cacheArguments )
    $saved = @{}
    $environment = Get-BuildEnvironment
    $environment.EXACT_ROUTE_COMMAND_JSON = ($command | ConvertTo-Json -Compress -Depth 5)
    foreach ($key in $environment.Keys) { $saved[$key] = [Environment]::GetEnvironmentVariable($key); [Environment]::SetEnvironmentVariable($key, $environment[$key]) }
    try {
        & pwsh -NoProfile -File (Join-Path $PSScriptRoot 'Invoke-ModporterRuntimeSession.ps1') `
            -ProjectRoot $project -RuntimeDirectory $runtime `
            -Executable (Join-Path $PSScriptRoot 'Run-HiddenRouteCommand.ps1') `
            -RuntimeKind other -ReceiptPath $sessionReceipt -TimeoutSeconds 3600 *> $sessionLog
        $exit = $LASTEXITCODE
    } finally {
        foreach ($key in $saved.Keys) { [Environment]::SetEnvironmentVariable($key, $saved[$key]) }
    }
    $session = Get-Content -Raw -LiteralPath $sessionReceipt | ConvertFrom-Json
    if ($exit -ne 0 -or -not $session.passed) { throw "The datagen control run failed ($exit): $($session.failure); see $sessionLog" }
    $controlLog = Join-Path $runtime 'logs\latest.log'
    if (-not (Test-Path -LiteralPath $controlLog -PathType Leaf)) { throw "The datagen control run wrote no runtime log: $controlLog" }
    $recordPath = Join-Path $evidenceRoot 'datagen-control.json'
    $sealLog = Join-Path $root 'seal.log'
    & $python -B -I $script --candidate $ProjectRoot @ModuleArguments --runtime-log $CandidateLog --seal-control $planPath `
        --control-project $project --control-session $sessionReceipt --control-log $controlLog --output $recordPath *> $sealLog
    if ($LASTEXITCODE -notin @(0, 2) -or -not (Test-Path -LiteralPath $recordPath -PathType Leaf)) {
        throw "Sealing the datagen control run failed ($LASTEXITCODE); see $sealLog"
    }
    # A record that does not re-derive (exit 2) is still the evidence: the audit names its reasons for every line.
    return [ordered]@{ needed = $true; plan = Get-Artifact $planPath; record = Get-Artifact $recordPath; sealed = ($LASTEXITCODE -eq 0) }
}

function Invoke-Step([string]$Name, [scriptblock]$Body) {
    $ledger.steps[$Name] = [ordered]@{ startedAtUtc = [DateTime]::UtcNow.ToString('o'); passed = $false }
    try {
        $result = & $Body
        $ledger.steps[$Name].result = $result
        $ledger.steps[$Name].passed = $true
    } catch {
        $ledger.steps[$Name].failure = $_.Exception.Message
        Save-Ledger
        throw "Route step '$Name' failed: $($_.Exception.Message); see $ledgerPath"
    } finally {
        $ledger.steps[$Name].finishedAtUtc = [DateTime]::UtcNow.ToString('o')
    }
    Save-Ledger
    return $result
}

function Invoke-RouteLanes($NativeJar, [string]$ArchiveRecordPath, [string[]]$Lanes) {
    $jarPath = [string]$NativeJar.path
    $jarSha256 = [string]$NativeJar.sha256
    # --- target config --------------------------------------------------------------------------------------------
    $targetConfig = Join-Path $evidenceRoot "$modId.properties"
    Invoke-Step 'target-config' {
        $required = @(Get-RequiredRuntimeMods $(if ($SourceModule) { Join-Path $InputRoot $SourceModule.Replace('/', '\') } else { $InputRoot }) $modId $sourceSet)
        $mods = @(($required + $IntegrationRuntimeMods) | Sort-Object -Unique)
        $resolution = Resolve-RouteRuntimeDependencies -Python $python -CatalogScript (Join-Path $PSScriptRoot 'port_catalog.py') `
            -RequiredMods $mods -CandidateJar $jarPath -DependencyCatalog $DependencyCatalog -PortCatalog $PortCatalog `
            -EvidencePrefix (Join-Path $evidenceRoot 'runtime-dependencies')
        $dependencies = @($resolution.runtimeDependencies)
        if ($LibraryGate) {
            # The library under test, exactly, and its own declared external dependencies (what its POM will carry).
            $export = Get-Content -Raw -LiteralPath ([string]$jar.export.path) | ConvertFrom-Json
            $libraryPin = "file:$(Get-PortablePath ([string]$jar.library.path))#sha256=$([string]$jar.library.sha256)"
            $dependencies = @($libraryPin) + @($export.dependencies | ForEach-Object { [string]$_.coordinate } |
                Where-Object { $_ -notin $dependencies }) + $dependencies
        }
        $lines = @(
            '# Written by Invoke-RouteCandidate.ps1; every value is exact for this acceptance run.'
            "targetModId=$modId"
            "targetJarPath=$(Get-PortablePath $jarPath)"
            "targetJarSha256=$jarSha256"
            "expectedContentManifestPath=$manifestRelative"
            "expectedContentManifestSha256=$(Get-Sha256 $manifestPath)"
            if ($PristineWorldPath) { "pristineWorldPath=$(Get-PortablePath $PristineWorldPath)" }
            "runtimeDependencies=$(@($dependencies) -join ';')"
            if ($IntegrationRuntimeMods) { "runtimeIntegrations=$(@($IntegrationRuntimeMods | Sort-Object -Unique) -join ';')" }
        )
        if (-not $LibraryGate -and $ArchiveRecordPath -and 'gametest' -in $Lanes) {
            $archiveRecord = Get-Content -Raw -LiteralPath $ArchiveRecordPath | ConvertFrom-Json
            if (($archiveRecord.PSObject.Properties.Name -contains 'gameTestResourceRoots') -and
                    @($archiveRecord.gameTestResourceRoots).Count -gt 0) {
                $fixtureRoot = Join-Path $evidenceRoot 'gametest-fixture-resources'
                $fixtureData = Join-Path $fixtureRoot 'data'
                New-Item -ItemType Directory -Path $fixtureData -Force | Out-Null
                foreach ($resourceRoot in @($archiveRecord.gameTestResourceRoots)) {
                    $srcData = Join-Path ([string]$resourceRoot) 'data'
                    if (Test-Path -LiteralPath $srcData -PathType Container) {
                        if ($IsLinux) {
                            foreach ($child in Get-ChildItem -LiteralPath $srcData -Force) {
                                Copy-Item -LiteralPath $child.FullName -Destination $fixtureData -Recurse -Force
                            }
                        } else {
                            $roboOut = & robocopy $srcData $fixtureData /E /NFL /NDL /NJH /NJS /NP 2>&1
                            if ($LASTEXITCODE -gt 7) {
                                throw "Failed copying non-main GameTest fixture data ($srcData): $($roboOut -join ' ')"
                            }
                        }
                    }
                }
                $lines += "gameTestDatapackRoot=$(Get-PortablePath $fixtureRoot)"
            }
        }
        [IO.File]::WriteAllLines($targetConfig, [string[]]$lines, [Text.UTF8Encoding]::new($false))
        [ordered]@{ config = Get-Artifact $targetConfig; requiredRuntimeMods = $required; integrationRuntimeMods = $IntegrationRuntimeMods
            providedByCandidate = $resolution.providedByCandidate
            candidateMods = $resolution.candidateMods; portCatalogResolution = $resolution.portCatalogResolution; runtimeDependencies = $dependencies }
    } | Out-Null

    # --- native lanes, one at a time, each in its own owned runtime ----------------------------------------------
    $laneEvidence = [ordered]@{}
    foreach ($lane in $Lanes) {
        $result = Invoke-Step "lane-$lane" {
            $saved = @{ JAVA_HOME = $env:JAVA_HOME; PATH = $env:PATH }
            $env:JAVA_HOME = $JavaHome
            $env:PATH = (Join-Path $JavaHome 'bin') + [IO.Path]::PathSeparator + $env:PATH
            $laneStarted = [DateTime]::UtcNow
            try {
                $outcome = & (Join-Path $PSScriptRoot 'Invoke-Validation.ps1') -Lane $lane -TargetConfig $targetConfig -OriginalSourceRoot $OriginalSourceRoot -SourceModule $SourceModule `
                    -AcceptedGameTestLog $AcceptedGameTestLog -AcceptedGameTestSourceRoot $AcceptedGameTestSourceRoot -AcceptedClientLog $AcceptedClientLog `
                    -InputRoot $InputRoot -PortCatalog $PortCatalog -RuntimeGroup $RuntimeGroup -Offline:$Offline -Fresh:$Fresh -RecycleHelper $RecycleHelper
            } catch {
                $attempt = @(Get-ChildItem -LiteralPath (Join-Path $validationRoot 'build\validation-evidence') -Directory -Filter "$lane-*" |
                    Where-Object { $_.CreationTimeUtc -ge $laneStarted.AddSeconds(-1) } | Sort-Object CreationTimeUtc | Select-Object -Last 1)
                throw "$($_.Exception.Message) (evidence: $(if ($attempt) { $attempt[0].FullName } else { 'none' }))"
            } finally {
                $env:JAVA_HOME = $saved.JAVA_HOME
                $env:PATH = $saved.PATH
            }
            $run = @($outcome | Where-Object { $_ -and $_.PSObject.Properties.Name -contains 'evidenceDirectory' }) | Select-Object -Last 1
            if ($null -eq $run) { throw "Lane $lane returned no evidence directory" }
            [ordered]@{ evidenceDirectory = [string]$run.evidenceDirectory; runReceipt = Get-Artifact $run.runReceipt
                recycledRuntime = $run.recycledRuntime; reused = $run.reused }
        }
        $laneEvidence[$lane] = [string]$result.evidenceDirectory
    }
    return $laneEvidence
}

function Get-RouteReuse($NativeJar, $LibraryBuild = $null) {
    $cacheRoot = Join-Path $validationRoot 'build/strict-case-cache'
    $scopePath = Join-Path $evidenceRoot 'strict-cache-scope.json'
    $snapshot = Join-Path $evidenceRoot 'strict-cache-fingerprint.json'
    $inventory = Join-Path $evidenceRoot 'strict-runtime-classpaths.json'
    $resolver = Join-Path $PSScriptRoot 'port_catalog.py'
    $inputModule = if ($SourceModule) { Join-Path $InputRoot $SourceModule } else { $InputRoot }
    $required = @(Get-RequiredRuntimeMods $inputModule $modId $sourceSet)
    $mods = @(($required + $IntegrationRuntimeMods) | Sort-Object -Unique)
    $runtime = Resolve-RouteRuntimeDependencies -Python $python -CatalogScript $resolver -RequiredMods $mods `
        -CandidateJar $NativeJar.path -DependencyCatalog $DependencyCatalog -PortCatalog $PortCatalog `
        -EvidencePrefix (Join-Path $evidenceRoot 'strict-cache-dependencies')
    $dependencies = @($runtime.runtimeDependencies)
    if ($LibraryBuild) {
        $export = Get-Content -Raw -LiteralPath $LibraryBuild.export.path | ConvertFrom-Json
        $libraryPin = "file:$(Get-PortablePath $LibraryBuild.library.path)#sha256=$($LibraryBuild.library.sha256)"
        $dependencies = @($libraryPin) + @($export.dependencies | ForEach-Object { [string]$_.coordinate } |
            Where-Object { $_ -notin $dependencies }) + $dependencies
    }
    $config = Join-Path $evidenceRoot 'strict-cache.properties'
    [IO.File]::WriteAllLines($config, [string[]]@(
        "targetModId=$modId"
        "targetJarSha256=$($NativeJar.sha256)"
        "expectedContentManifestPath=$manifestRelative"
        "expectedContentManifestSha256=$(Get-Sha256 $manifestPath)"
        "runtimeDependencies=$($dependencies -join ';')"
    ))
    $gradleRunner = Join-Path $PSScriptRoot 'run_gradle.py'
    $exit = Invoke-HiddenProcess $python (@('-B', $gradleRunner, 'gradle', '--', 'writeValidationRuntimeInputs',
        "--project-prop", "validationTargetConfig=$(Get-PortablePath $config)", "--project-prop",
        "validationRuntimeInputs=$(Get-PortablePath $inventory)") + $cacheArguments) `
        $validationRoot (Join-Path $evidenceRoot 'strict-cache-gradle.log') (Get-BuildEnvironment)
    if ($exit -ne 0) { throw "Could not resolve the exact test classpaths ($exit)" }

    $pins = [ordered]@{}
    foreach ($dependency in $dependencies) {
        if ($dependency -cmatch '^file:(.+)#sha256=([0-9a-f]{64})$') {
            $pins[$Matches[2]] = $Matches[1]
        }
    }
    $java = Join-Path $JavaHome $(if ($IsWindows) { 'bin/java.exe' } else { 'bin/java' })
    $files = [ordered]@{
        candidate = $NativeJar.path
        java = $java
        javaModules = Join-Path $JavaHome 'lib/modules'
        verifier = $Verifier
        runtimePolicy = Join-Path $validationRoot 'config/known-log-conditions.json'
        contentManifest = $manifestPath
        cacheCode = Join-Path $PSScriptRoot '../../../../scripts/strict_case_cache.py'
        failureVerifier = Join-Path $PSScriptRoot '../../../../scripts/verify_inherited_build.py'
    }
    if ($env:MODPORTER_CLIENT_DEPENDENCY_CONTROL) {
        $files.clientDependencyControl = Join-Path $env:MODPORTER_CLIENT_DEPENDENCY_CONTROL 'validation-run.json'
        $files.clientControlVerifier = Join-Path $PSScriptRoot '../../../../scripts/external_client_control.py'
    }
    if ($LibraryBuild) {
        $files.library = $LibraryBuild.library.path
        $files.libraryRuntime = Join-Path $libraryGateDirectory 'runtime-classpath.txt'
    }
    Add-PrivateCacheBindings $files
    $optionalFiles = @{
        dependencyCatalog = $DependencyCatalog; portCatalog = $PortCatalog
        dataBaseline = $DatagenBaseline; baselineArchive = $BaselineArchiveRecord
        inputArchive = $InputArchive; expectedContentReceipt = $ExpectedContentReceipt
        acceptedClientLog = $AcceptedClientLog; acceptedGameTestLog = $AcceptedGameTestLog
    }
    foreach ($name in $optionalFiles.Keys) {
        if ($optionalFiles[$name]) { $files[$name] = $optionalFiles[$name] }
    }
    $trees = [ordered]@{
        input = $InputRoot; originalSource = $OriginalSourceRoot; candidateProject = $ProjectRoot
        validation = $validationRoot
    }
    if ($PristineWorldPath) { $trees.pristineWorld = $PristineWorldPath }
    if ($AcceptedGameTestSourceRoot) { $trees.acceptedGameTestSource = $AcceptedGameTestSourceRoot }
    $archive = if (!$LibraryBuild) { Get-Content -Raw -LiteralPath $directBuild.archiveExport.path | ConvertFrom-Json } else { $null }
    if ($archive -and $archive.PSObject.Properties.Name -contains 'gameTestResourceRoots') {
        $index = 0
        foreach ($root in $archive.gameTestResourceRoots) {
            $data = Join-Path $root 'data'
            if (Test-Path -LiteralPath $data -PathType Container) { $trees["gameTestData-$index"] = $data }
            $index++
        }
    }
    Write-JsonOnce $scopePath ([ordered]@{
        target = 'neoforge@26.1.2'; case = $modId; mode = 'native'; sourceModule = $SourceModule
        files = $files; trees = $trees; runtimeDependencies = $pins; runtimeClasspaths = $inventory
        profile = [ordered]@{
            gate = if ($LibraryBuild) { 'library' } else { $Scope.ToLowerInvariant() }
            os = $ledger.runnerOs; architecture = [Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString()
            integrations = @($IntegrationRuntimeMods | Sort-Object -Unique); maxHeap = $MaxHeap
            offline = [bool]$Offline; javaOptions = [string]$env:JAVA_TOOL_OPTIONS; jdkOptions = [string]$env:JDK_JAVA_OPTIONS
            vmOptions = [string]$env:_JAVA_OPTIONS; host = [System.Net.Dns]::GetHostName()
        }
    })
    Open-StrictReceiptCache $python $scopePath $cacheRoot $snapshot
}

function Find-RouteReuse($NativeJar, $LibraryBuild = $null) {
    if ($Fresh) { return $null }
    try { Get-RouteReuse $NativeJar $LibraryBuild } catch { Write-Warning "Strict receipt reuse unavailable: $($_.Exception.Message)" }
}

function Save-RouteReuse([string]$ReceiptPath) {
    if (!$strictReuse) { return }
    $retained = & $python -B $strictReuse.script $strictReuse.scope $strictReuse.cache $strictReuse.snapshot --receipt $ReceiptPath | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or ($retained -and $retained.PSObject.Properties.Name -contains 'unavailable')) {
        Write-Warning "Strict receipt was not cached: $($retained.unavailable)"
    }
}

function Write-RouteReuse($NativeJar) {
    $cached = $strictReuse.hit
    $accepted = Get-Content -Raw -LiteralPath $cached.path | ConvertFrom-Json
    $fileName = if ($Scope -eq 'Strict') { 'acceptance.json' } else { 'candidate.json' }
    $receipt = Join-Path $evidenceRoot $fileName
    Copy-Item -LiteralPath $cached.path -Destination $receipt
    if ((Get-Sha256 $receipt) -cne $cached.sha256) { throw 'Reused acceptance changed while it was copied' }
    $ledger.reuse = [ordered]@{ receipt = $cached; currentCandidate = $NativeJar; acceptedProducer = $accepted.producer }
    $ledger.steps.acceptance = [ordered]@{ passed = $true; reused = $true; result = [ordered]@{ receipt = Get-Artifact $receipt } }
    $ledger.passed = $true
    Save-Ledger
    $lanes = [ordered]@{}
    foreach ($lane in $accepted.lanes.PSObject.Properties) {
        $lanePath = if ($Scope -eq 'Strict') { $lane.Value.receipt.path } else { $lane.Value.path }
        $lanes[$lane.Name] = Split-Path -Parent $lanePath
    }
    if ($Scope -eq 'Strict') {
        Write-WebsiteRecord (Join-Path (Split-Path -Parent $cached.path) 'route-candidate.json')
        [pscustomobject]@{ runId = $RunId; modId = $modId; passed = $true; reused = $true; acceptance = $receipt; ledger = $ledgerPath; lanes = $lanes }
    } else {
        [pscustomobject]@{ runId = $RunId; modId = $modId; scope = $ledger.scope; passed = $true; reused = $true; candidate = $receipt; ledger = $ledgerPath; lanes = $lanes }
    }
}

function Write-WebsiteRecord([string]$AcceptedLedgerPath) {
    if ($LibraryGate -or $SkipWebsiteCatalog) { return }
    $catalogRecorder = Join-Path $PSScriptRoot '../../../../scripts/record_tested_mod.py'
    $catalogArguments = @(if ($AddPublicWebsiteEntry) { '--add-public-entry' }) +
        @(if ($PublishWebsiteCatalog) { '--publish' })
    $websiteRecord = & $python -B $catalogRecorder --ledger $AcceptedLedgerPath @catalogArguments
    if ($LASTEXITCODE -ne 0) { throw 'Strict acceptance passed, but its website record could not be generated' }
    Write-Host $websiteRecord
}

function Write-RouteCheckpoint($NativeJar, $LaneEvidence, [string]$DatagenEvidencePath = '', [string]$EquivalencePath = '') {
    if (-not $LaneEvidence.Contains('server') -or (Get-Sha256 $NativeJar.path) -cne $NativeJar.sha256) {
        throw 'The checkpoint requires an unchanged candidate JAR and a successful server lane'
    }
    $runtimeReceipts = [ordered]@{}
    foreach ($lane in $LaneEvidence.Keys) {
        $runtimeReceipts[$lane] = Get-Artifact (Join-Path ([string]$LaneEvidence[$lane]) 'validation-run.json')
    }
    $receiptPath = Join-Path $evidenceRoot 'candidate.json'
    Write-JsonOnce $receiptPath ([ordered]@{
        schema = 'modporter.neo2612-candidate-checkpoint.v1'
        scope = $ledger.scope
        runnerOs = $ledger.runnerOs
        target = 'neoforge@26.1.2'
        modId = $modId
        sourceModule = $SourceModule
        passed = $true
        build = 'passed'
        server = 'passed'
        gametest = if ($runtimeReceipts.Contains('gametest')) { 'passed' } else { 'not_run' }
        client = 'not_run'
        strict = 'pending'
        candidate = $NativeJar
        producer = $ledger.producer
        provenance = Get-Artifact $provenancePath
        buildLog = $directBuild.buildLog
        resourceReadback = $directBuild.data
        datagen = if ($DatagenEvidencePath) { Get-Artifact $DatagenEvidencePath } else { $null }
        datagenEquivalence = if ($EquivalencePath -and (Test-Path -LiteralPath $EquivalencePath -PathType Leaf)) {
            Get-Artifact $EquivalencePath
        } else { $null }
        lanes = $runtimeReceipts
    })
    $ledger.passed = $true
    Save-Ledger
    Save-RouteReuse $receiptPath
    [pscustomobject]@{ runId = $RunId; modId = $modId; scope = $ledger.scope; passed = $true; candidate = $receiptPath; ledger = $ledgerPath; lanes = $LaneEvidence }
}

# --- preconditions -------------------------------------------------------------------------------------------
if (Test-Path -LiteralPath $evidenceRoot) { throw "Route evidence root already exists: $evidenceRoot" }
$requiredDirectories = @($ProjectRoot, $OriginalSourceRoot, $InputRoot, $JavaHome)
if ($Scope -eq 'Strict') { $requiredDirectories += $PristineWorldPath }
foreach ($required in $requiredDirectories) {
    if (-not (Test-Path -LiteralPath $required -PathType Container)) { throw "Required directory does not exist: $required" }
}
$ProjectRoot = (Resolve-Path -LiteralPath $ProjectRoot).Path
$OriginalSourceRoot = (Resolve-Path -LiteralPath $OriginalSourceRoot).Path
$InputRoot = (Resolve-Path -LiteralPath $InputRoot).Path
$Producer = (Resolve-Path -LiteralPath $Producer).Path
if ([string]::IsNullOrWhiteSpace($Verifier)) {
    $Verifier = [IO.Path]::GetFullPath((Join-Path $validationRoot '..\..\..\scripts\verify_neo2612_acceptance.py'))
}
if (-not (Test-Path -LiteralPath $Verifier -PathType Leaf)) { throw "Acceptance verifier is missing: $Verifier" }
if ($LibraryGate -and $Verifier -like '*verify_neo2612_acceptance.py') {
    $Verifier = [IO.Path]::GetFullPath((Join-Path $validationRoot '..\..\..\scripts\verify_library_gate.py'))
    if (-not (Test-Path -LiteralPath $Verifier -PathType Leaf)) { throw "Library gate verifier is missing: $Verifier" }
}
if (-not [string]::IsNullOrWhiteSpace($PortCatalog) -and -not (Test-Path -LiteralPath $PortCatalog -PathType Leaf)) {
    throw "Port catalog does not exist: $PortCatalog"
}
if (-not [string]::IsNullOrEmpty($DatagenBaseline) -and (Get-Sha256 $DatagenBaseline) -cne $DatagenBaselineSha256) {
    throw '1.21.1 data run baseline record SHA-256 differs from -DatagenBaselineSha256'
}
if (-not [string]::IsNullOrEmpty($BaselineArchiveRecord)) {
    if ($LibraryGate) { throw 'A baseline archive comparison applies to mod candidates, not to the library gate' }
    if ((Get-Sha256 $BaselineArchiveRecord) -cne $BaselineArchiveRecordSha256) { throw 'Baseline archive record SHA-256 differs from -BaselineArchiveRecordSha256' }
}
if (-not [string]::IsNullOrEmpty($InputArchive)) {
    if ($LibraryGate) { throw 'The 1.21.1 build output archive applies to mod candidates, not to the library gate' }
    if ((Get-Sha256 $InputArchive) -cne $InputArchiveSha256) { throw 'Input archive SHA-256 differs from -InputArchiveSha256' }
}
# The mod's own Gradle project: the root of a single-project mod, else -SourceModule. ModPorter migrates (and writes
# MODPORTER-PROVENANCE.json into) this project; its build/libs holds the archive and its src/generated the data output.
$ModuleRoot = Get-CandidateModuleRoot $ProjectRoot $SourceModule
$gradleProjectPath = if ($SourceModule) { ':' + $SourceModule.Replace('/', ':') } else { ':' }
$provenancePath = Join-Path $ModuleRoot 'MODPORTER-PROVENANCE.json'
if (-not (Test-Path -LiteralPath $provenancePath -PathType Leaf)) {
    throw "Candidate has no MODPORTER-PROVENANCE.json in its mod project ($ModuleRoot); its producer cannot be bound"
}
$provenance = Get-Content -Raw -LiteralPath $provenancePath | ConvertFrom-Json
# A library has no mod of its own: the lanes run its test mod, whose id its test resources declare.
$sourceSet = if ($LibraryGate) { 'test' } else { 'main' }
$modId = if ($LibraryGate) { Get-SourceSetModId $ProjectRoot $sourceSet } else { [string]$provenance.candidate.modId }
if ($modId -notmatch '^[a-z][a-z0-9_]{1,63}$') { throw "Candidate mod id is not literal: $modId" }
if ((Get-Sha256 $Producer) -ne [string]$provenance.generator.jarSha256) {
    throw 'Producer JAR is not the one recorded in MODPORTER-PROVENANCE.json'
}
New-Item -ItemType Directory -Path $evidenceRoot | Out-Null
$ledger.modId = $modId
$ledger.libraryGate = [bool]$LibraryGate
$ledger.projectRoot = $ProjectRoot
$ledger.sourceModule = $SourceModule
$ledger.moduleRoot = $ModuleRoot
$ledger.originalSourceRoot = $OriginalSourceRoot
$ledger.inputRoot = $InputRoot
$ledger.producer = Get-Artifact $Producer
Save-Ledger

$python = (Get-Command $(if ($IsWindows) { 'python' } else { 'python3' }) -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
$deriver = Join-Path $PSScriptRoot 'source_registrations.py'

# --- expected-content manifest from the 1.21.1 input and the pinned original source ---------------------------
$manifestRelative = "build/route-candidates/$RunId/$modId.expected-content.json"
$manifestPath = Join-Path $validationRoot $manifestRelative
Invoke-Step 'expected-content-manifest' {
    $fromInput = Join-Path $evidenceRoot 'registrations-input.json'
    $fromOriginal = Join-Path $evidenceRoot 'registrations-original.json'
    $moduleArguments = @(if ($SourceModule) { '--module'; $SourceModule }) + @('--source-set', $sourceSet)
    $archivePin = $null
    if ($OriginalSourceArchive) {
        if ($InputRoot -cne $OriginalSourceRoot -or $sourceSet -cne 'main' -or $ExpectedContentReceipt) {
            throw 'Archive source verification requires the original main input and a static registration proof'
        }
        $archivePin = Read-PinnedSourceArchive -Root $OriginalSourceRoot -Archive $OriginalSourceArchive -ModId $modId
        if ($SourceModule -cne $archivePin.module) { throw 'Source module does not match the pinned archive' }
        if ($archivePin.sharedModule) {
            $moduleArguments += @('--shared-module', [string]$archivePin.sharedModule)
        }
    }
    & $python -B -I $deriver $InputRoot $modId $fromInput @moduleArguments | Out-Null
    $inputExit = $LASTEXITCODE
    $inputDerivation = Get-Content -Raw -LiteralPath $fromInput | ConvertFrom-Json
    & $python -B -I $deriver $OriginalSourceRoot $modId $fromOriginal @moduleArguments | Out-Null
    $originalExit = $LASTEXITCODE
    $originalDerivation = Get-Content -Raw -LiteralPath $fromOriginal | ConvertFrom-Json
    if ($null -ne $archivePin) {
        $commit = $archivePin.commit
        $origin = $archivePin.repository
    } else {
        $commit = git -C $OriginalSourceRoot --no-optional-locks rev-parse --verify 'HEAD^{commit}'
        if ($LASTEXITCODE -ne 0 -or !$commit) { throw 'Original source requires a Git checkout or a plan-pinned source archive' }
        $commit = $commit.Trim().ToLowerInvariant()
        $origin = git -C $OriginalSourceRoot --no-optional-locks remote get-url origin
        if ($LASTEXITCODE -ne 0 -or !$origin) { throw 'Could not read the original source origin' }
        $origin = $origin.Trim()
    }
    $receiptEvidence = $null
    if ([string]::IsNullOrWhiteSpace($ExpectedContentReceipt)) {
        if ($inputExit -ne 0 -or $inputDerivation.refused) { throw "1.21.1 input items are not statically enumerable: $(@($inputDerivation.reasons) -join '; ')" }
        if ($originalExit -ne 0 -or $originalDerivation.refused) { throw "Original source items are not statically enumerable: $(@($originalDerivation.reasons) -join '; ')" }
        $inputIds = @($inputDerivation.itemIds | Sort-Object -CaseSensitive)
        $originalIds = @($originalDerivation.itemIds | Sort-Object -CaseSensitive)
        if (($inputIds -join "`n") -cne ($originalIds -join "`n")) {
            throw "The 1.21.1 input and the pinned original source register different items: $(Compare-Object $inputIds $originalIds | ForEach-Object { "$($_.SideIndicator)$($_.InputObject)" })"
        }
        $noItems = [bool]$originalDerivation.noItemRegistrations
        if ($noItems -ne [bool]$inputDerivation.noItemRegistrations) {
            throw 'The 1.21.1 input and the pinned original source disagree on the zero-item proof'
        }
        $derivationRule = 'modporter.registered-items.v1'
        $derivationText = if ($noItems) {
            'modporter.registered-items.v1 zero-item proof (scripts/source_registrations.py): no item registration mechanism in the scanned module and every item registry use a read; the same proof holds for the 1.21.1 input. The client lane asserts that the namespace registers exactly zero items.'
        } else {
            'modporter.registered-items.v1 (scripts/source_registrations.py): compile-time constant names passed to item DeferredRegisters directly, through same-class wrappers, or to Registrate item chains; equal to the same derivation over the 1.21.1 input.'
        }
        $evidenceFiles = @($originalDerivation.evidenceFiles)
        $expectedIds = $originalIds
    } else {
        # The static rule cannot enumerate this target: the exact runtime registry receipt of the accepted 1.21.1
        # build is the manifest source, bound to this InputRoot and anchored by every registration the rule proves.
        $receiptSource = (Resolve-Path -LiteralPath $ExpectedContentReceipt).Path
        if ((Get-Sha256 $receiptSource) -cne $ExpectedContentReceiptSha256) { throw 'Runtime registry receipt SHA-256 differs from -ExpectedContentReceiptSha256' }
        $registryReceipt = Get-Content -Raw -LiteralPath $receiptSource | ConvertFrom-Json
        if ([string]$registryReceipt.schema -cne 'modporter.runtime-registry-receipt.v1' -or
                [string]$registryReceipt.targetModId -cne $modId -or [string]$registryReceipt.namespace -cne $modId) {
            throw 'Runtime registry receipt schema, target or namespace differs'
        }
        $inputTree = Get-TreeDigest $InputRoot
        if ([string]$registryReceipt.input.treeDigest -cne $inputTree.digest -or [long]$registryReceipt.input.fileCount -ne $inputTree.fileCount) {
            throw "Runtime registry receipt was produced from another 1.21.1 input: receipt $($registryReceipt.input.treeDigest), InputRoot $($inputTree.digest)"
        }
        $receiptIds = [string[]]@($registryReceipt.registeredItemIds)
        $receiptSet = [Collections.Generic.HashSet[string]]::new($receiptIds, [StringComparer]::Ordinal)
        foreach ($derivation in @($inputDerivation, $originalDerivation)) {
            $provable = @(if ($derivation.refused) { $derivation.provableSubsetItemIds } else { $derivation.itemIds })
            if ($provable.Count -eq 0) { throw "No source registration anchors the runtime receipt ($($derivation.sourceRoot))" }
            $outside = @($provable | Where-Object { -not $receiptSet.Contains([string]$_) })
            if ($outside.Count -gt 0) { throw "Source-proven items are missing from the runtime registry receipt ($($derivation.sourceRoot)): $($outside -join ', ')" }
        }
        $evidenceFiles = @(if ($originalDerivation.refused) { $originalDerivation.provableSubsetFiles } else { $originalDerivation.evidenceFiles })
        if ($evidenceFiles.Count -eq 0) { throw 'The pinned original source proves no registration; it cannot anchor the runtime registry receipt' }
        $receiptCopy = Join-Path $evidenceRoot "$modId.runtime-registry-receipt.json"
        Copy-Item -LiteralPath $receiptSource -Destination $receiptCopy
        if ((Get-Sha256 $receiptCopy) -cne $ExpectedContentReceiptSha256) { throw 'Runtime registry receipt copy differs' }
        $noItems = $false
        $derivationRule = 'modporter.runtime-registry-receipt.v1'
        $derivationText = "modporter.runtime-registry-receipt.v1: the exact item registry of namespace $modId recorded by a hidden runtime of the accepted 1.21.1 build (input tree $($inputTree.digest), JAR $($registryReceipt.build.jar.sha256)); every registration modporter.registered-items.v1 proves from the pinned files is in it."
        $expectedIds = @($receiptIds | Sort-Object -CaseSensitive)
        $receiptEvidence = [ordered]@{
            path = "build/route-candidates/$RunId/$modId.runtime-registry-receipt.json"
            sha256 = $ExpectedContentReceiptSha256
            inputTreeDigest = $inputTree.digest
            jarSha256 = [string]$registryReceipt.build.jar.sha256
        }
    }
    if ($null -eq $archivePin) {
        $dirty = git -C $OriginalSourceRoot --no-optional-locks status --porcelain=v1 --untracked-files=all -- @($evidenceFiles)
        if ($LASTEXITCODE -ne 0 -or -not [string]::IsNullOrWhiteSpace(($dirty -join ''))) { throw "Could not verify clean derivation inputs: $dirty" }
    } elseif ($noItems -or !$evidenceFiles.Count) {
        throw 'A source archive requires positive, source-bound registrations'
    }
    $source = [ordered]@{
        repository = $origin
        commit = $commit
        derivation = $derivationText
        files = @($evidenceFiles | ForEach-Object {
            [ordered]@{ path = $_; sha256 = Get-Sha256 (Join-Path $OriginalSourceRoot $_) } })
    }
    if ($null -ne $receiptEvidence) { $source.runtimeReceipt = $receiptEvidence }
    if ($null -ne $archivePin) {
        $source.archive = [ordered]@{ path = $archivePin.path; sha256 = $archivePin.sha256; tree = $archivePin.tree }
    }
    $manifest = [ordered]@{
        schemaVersion = 1
        targetModId = $modId
        derivationRule = $derivationRule
        source = $source
        expectedRegisteredItemIds = $expectedIds
        iconEvidenceExceptions = @()
    }
    if ($noItems) {
        $proof = $originalDerivation.zeroItemProof
        $manifest.noItemRegistrations = $true
        $manifest.noItemRegistrationProof = [ordered]@{
            rule = [string]$proof.rule
            module = [string]$proof.module
            scannedRoot = [string]$proof.scannedRoot
            scannedFileCount = [long]$proof.scannedFileCount
            mechanismsAbsent = @($proof.mechanismsAbsent)
            itemRegistryReads = @($proof.itemRegistryReads)
        }
    }
    Write-JsonOnce $manifestPath $manifest
    [ordered]@{ manifest = Get-Artifact $manifestPath; itemCount = $expectedIds.Count; noItemRegistrations = $noItems
        sharedModule = $(if ($archivePin) { $archivePin.sharedModule } else { '' })
        derivationRule = $derivationRule; runtimeReceipt = $receiptEvidence
        inputDerivation = Get-Artifact $fromInput; originalDerivation = Get-Artifact $fromOriginal }
} | Out-Null

# --- package the migration output before a data run can overwrite checked-in resources -------------------------
$buildScope = Get-RouteBuildScope $ProjectRoot $SourceModule $ledger.steps['expected-content-manifest'].result.sharedModule
$directDataPath = Join-Path $evidenceRoot 'direct-data.json'
$priorBuild = $null
if (!$Fresh -and !$LibraryGate -and @(Get-ChildItem -LiteralPath (Join-Path $ModuleRoot 'build/libs') -File -Filter '*.jar' -ErrorAction SilentlyContinue).Count) {
    # A new integration profile may reuse assembly, even if another profile failed a runtime lane.
    # Verify the pre-datagen source digest, both JARs, the producer, the SDK and build evidence first.
    $reuseTool = Join-Path $PSScriptRoot '../../../../scripts/reuse_candidate_build.py'
    $javaBinary = Join-Path $JavaHome $(if ($IsWindows) { 'bin/java.exe' } else { 'bin/java' })
    $reuseOutput = & $python -B $reuseTool $ledgerPath $javaBinary 2>&1
    if ($LASTEXITCODE -ne 0) { throw "Existing candidate build could not be verified: $reuseOutput" }
    $reusedLedger = ($reuseOutput | ConvertFrom-Json).ledger
    $priorBuild = Get-Content -Raw -LiteralPath $reusedLedger | ConvertFrom-Json
    $ledger.assemblySource = Get-Artifact $reusedLedger
}
$directBuild = if ($priorBuild) {
    $directDataPath = $priorBuild.steps.'direct-build'.result.data.path
    Invoke-Step 'direct-build' { $priorBuild.steps.'direct-build'.result }
} elseif (-not $LibraryGate) {
    Invoke-Step 'direct-build' {
        function Get-DirectDataSourceDigest {
            $sourceRoot = Join-Path $ModuleRoot 'src'
            $rows = @(
                if (Test-Path -LiteralPath $sourceRoot -PathType Container) {
                    Get-ChildItem -LiteralPath $sourceRoot -Recurse -File -Filter '*.json' |
                        Where-Object { $_.FullName -match '[\\/]data[\\/][^\\/]+[\\/](?:recipe|loot_table|worldgen[\\/](?:biome|configured_feature|placed_feature))[\\/]' } |
                        Sort-Object FullName | ForEach-Object {
                            $relative = [IO.Path]::GetRelativePath($sourceRoot, $_.FullName).Replace('\', '/')
                            "$relative`t$(Get-Sha256 $_.FullName)"
                        }
                }
            )
            $bytes = [Text.Encoding]::UTF8.GetBytes(($rows -join "`n"))
            return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
        }
        $libs = Join-Path $ModuleRoot 'build\libs'
        if (Test-Path -LiteralPath $libs -PathType Container) {
            if (@(Get-ChildItem -LiteralPath $libs -File -Filter '*.jar').Count) {
                throw 'Direct candidate build needs a fresh project without existing build/libs JARs'
            }
        }
        $directRoot = Join-Path $evidenceRoot 'direct-build'
        New-Item -ItemType Directory -Path $directRoot | Out-Null
        $directExport = Join-Path $directRoot 'route-archive.json'
        $directLog = Join-Path $directRoot 'assemble.log'
        $task = if ($SourceModule) { "${gradleProjectPath}:modporterRouteArchive" } else { 'modporterRouteArchive' }
        $tasks = @($task, '--init-script', (Join-Path $PSScriptRoot 'route-archive.init.gradle'),
            '--project-prop', "modporterArchiveProject=$gradleProjectPath",
            '--project-prop', "modporterArchiveExport=$(Get-PortablePath $directExport)",
            '--project-prop', 'modporterBuildWithoutDatagen=true',
            '--no-configuration-cache', '--no-daemon', '--console=plain') + $buildScope.options + $cacheArguments
        $sourceBefore = Get-DirectDataSourceDigest
        $command = Get-GradleCommand $ProjectRoot $tasks -UseBuildEntry
        $exit = Invoke-HiddenProcess $command.executable $command.arguments $ProjectRoot $directLog (Get-BuildEnvironment)
        if ($exit -ne 0) { throw "Direct candidate assembly failed ($exit); see $directLog" }
        if ((Get-DirectDataSourceDigest) -cne $sourceBefore) {
            throw "Direct candidate assembly modified checked-in data sources; see $directLog"
        }
        $archive = Get-CandidateArchive $directExport $ModuleRoot $gradleProjectPath
        $archivePath = (Resolve-Path -LiteralPath $archive.path).ProviderPath
        if ((Split-Path -Parent $archivePath) -ne (Resolve-Path -LiteralPath $libs).ProviderPath) {
            throw "Direct archive is outside the candidate build/libs: $archivePath"
        }
        # Move the exact archive before the post-datagen build can overwrite it.
        $archiveFile = Get-Artifact $archivePath
        $directJar = Join-Path $directRoot (Split-Path -Leaf $archivePath)
        [IO.File]::Move($archivePath, $directJar, $false)
        if ((Get-Sha256 $directJar) -cne $archiveFile.sha256) { throw 'Direct candidate archive changed during staging' }
        foreach ($other in @(Get-ChildItem -LiteralPath $libs -File -Filter '*.jar')) {
            [IO.File]::Move($other.FullName, (Join-Path $directRoot $other.Name), $false)
        }
        $auditScript = Join-Path (Split-Path -Parent $Verifier) 'verify_neo2612_direct_data.py'
        $auditLog = Join-Path $directRoot 'data-readback.log'
        & $python -B $auditScript --jar $directJar --provenance $provenancePath --output $directDataPath *> $auditLog
        if ($LASTEXITCODE -ne 0) { throw "Direct candidate resource readback failed; see $auditLog" }
        [ordered]@{ jar = Get-Artifact $directJar; archiveTask = $archive.task; archiveExport = Get-Artifact $directExport
            unchangedSourceDataSha256 = $sourceBefore
            data = Get-Artifact $directDataPath; buildLog = Get-Artifact $directLog }
    }
}

$strictReuse = $null
try {
if (!$LibraryGate) {
    $strictReuse = Find-RouteReuse $directBuild.jar
    if ($strictReuse -and $strictReuse.hit) {
        Write-RouteReuse $directBuild.jar
        return
    }
}
if ($Scope -eq 'Candidate') {
    $laneEvidence = Invoke-RouteLanes $directBuild.jar '' @('server')
    Write-RouteCheckpoint $directBuild.jar $laneEvidence
    return
}

# --- data generation, through the owned-runtime session ------------------------------------------------
$datagenEvidencePath = Join-Path $evidenceRoot 'datagen-evidence.json'
if ($priorBuild) { $datagenEvidencePath = $priorBuild.steps.datagen.result.evidence.path }
Invoke-Step 'datagen' {
    if ($priorBuild) { return $priorBuild.steps.datagen.result }
    $data = Get-DataRuns $ModuleRoot
    $carriedRecord = if ($provenance.PSObject.Properties.Name -contains 'carriedDataOutputs') { $provenance.carriedDataOutputs } else { $null }
    if (@($data.runs).Count -gt 1) { throw "Several data runs need an explicit order: $($data.runs -join ', ')" }
    if (@($data.runs).Count -eq 0 -and $null -ne $carriedRecord) { throw 'Carried data generator outputs are recorded, but the candidate build declares no data run' }
    if (@($data.runs).Count -eq 0) {
        Write-JsonOnce $datagenEvidencePath ([ordered]@{
            schema = 'modporter.neo2612-datagen-evidence.v1'; passed = $true; applicable = $false
            candidate = $ProjectRoot.Replace('\', '/'); dataRuns = @(); buildFile = $data.buildFile
            generatedJsonCount = 0; files = [ordered]@{}; evidenceMode = 'no data run declared by the candidate build'
        })
        return [ordered]@{ applicable = $false; evidence = Get-Artifact $datagenEvidencePath }
    }
    $run = [string]$data.runs[0]
    $task = 'run' + $run.Substring(0, 1).ToUpperInvariant() + $run.Substring(1)
    # Qualified with the mod project, so a multi-project build runs exactly that project's data run.
    $taskPath = if ($SourceModule) { "${gradleProjectPath}:$task" } else { $task }
    $runtime = Join-Path $evidenceRoot 'datagen-runtime'
    $sessionReceipt = Join-Path $evidenceRoot 'datagen-session.json'
    $sessionLog = Join-Path $evidenceRoot 'datagen-session.log'
    $command = Get-GradleCommand $ProjectRoot @($taskPath) -UseBuildEntry
    $command.arguments += @('--init-script', (Join-Path $PSScriptRoot 'route-datagen.init.gradle'),
        '--project-prop', "modporterRuntimeDirectory=$(Get-PortablePath $runtime)",
        '--project-prop', "modporterDataRun=$run", '--project-prop', "modporterDataMaxHeap=$MaxHeap",
        '--console=plain', '--no-daemon') + $buildScope.options + $cacheArguments
    $saved = @{}
    $environment = Get-BuildEnvironment
    $environment.EXACT_ROUTE_COMMAND_JSON = ($command | ConvertTo-Json -Compress -Depth 5)
    foreach ($key in $environment.Keys) { $saved[$key] = [Environment]::GetEnvironmentVariable($key); [Environment]::SetEnvironmentVariable($key, $environment[$key]) }
    try {
        & pwsh -NoProfile -File (Join-Path $PSScriptRoot 'Invoke-ModporterRuntimeSession.ps1') `
            -ProjectRoot $ProjectRoot -RuntimeDirectory $runtime `
            -Executable (Join-Path $PSScriptRoot 'Run-HiddenRouteCommand.ps1') `
            -RuntimeKind other -ReceiptPath $sessionReceipt -TimeoutSeconds 3600 *> $sessionLog
        $exit = $LASTEXITCODE
    } finally {
        foreach ($key in $saved.Keys) { [Environment]::SetEnvironmentVariable($key, $saved[$key]) }
    }
    $session = Get-Content -Raw -LiteralPath $sessionReceipt | ConvertFrom-Json
    if ($exit -ne 0 -or -not $session.passed) { throw "Data generation failed ($exit): $($session.failure); see $sessionLog" }
    $runtimeLog = Join-Path $runtime 'logs\latest.log'
    if (-not (Test-Path -LiteralPath $runtimeLog -PathType Leaf)) { throw "Data generation wrote no runtime log: $runtimeLog" }
    $auditModule = @(if ($SourceModule) { '--module'; $SourceModule })
    # A WARN line that no pinned evidence allows without it gets a control data run (modporter.datagen-control-run.v1):
    # the same NeoForge build and run type, exactly the run's development-only dependency JARs and an empty generated mod.
    $control = Invoke-DatagenControlRun $run $task $runtimeLog $auditModule
    $controlArguments = @(if ($control.record) { '--control-run'; $control.record.path })
    # Every WARN/ERROR/FATAL line is a finding, except a WARN line a pinned datagen known log condition allows for this
    # run: a development-only dependency's line, attributed and bound to its pinned JAR (modporter.datagen-log-audit.v1).
    $logAuditPath = Join-Path $evidenceRoot 'datagen-log-audit.json'
    & $python -B -I (Join-Path $PSScriptRoot 'datagen_log_audit.py') --candidate $ProjectRoot @auditModule `
        --input $InputRoot --runtime-log $runtimeLog @controlArguments --output $logAuditPath | Out-Null
    if ($LASTEXITCODE -notin @(0, 2) -or -not (Test-Path -LiteralPath $logAuditPath -PathType Leaf)) {
        throw "The data-run log audit failed ($LASTEXITCODE) for $runtimeLog"
    }
    $logAudit = Get-Content -Raw -LiteralPath $logAuditPath | ConvertFrom-Json
    $findings = @($logAudit.findings)
    $findingLines = @($findings | Select-Object -First 50 | ForEach-Object { "$($_.line): $($_.text)" })
    $generated = Join-Path $ModuleRoot 'src\generated\resources'
    $files = [ordered]@{}
    if (Test-Path -LiteralPath $generated) {
        foreach ($file in @(Get-ChildItem -LiteralPath $generated -Recurse -File | Sort-Object FullName)) {
            $relative = [IO.Path]::GetRelativePath($generated, $file.FullName).Replace('\', '/')
            if ($relative.Split('/') -contains '.cache') { continue }
            if ($file.Extension -ne '.json') {
                if ($relative -cne 'pack.mcmeta') { throw "Generated output is not JSON: $relative" }
                try {
                    Get-Content -Raw -LiteralPath $file.FullName | ConvertFrom-Json | Out-Null
                } catch {
                    throw "Generated output is not JSON: $relative"
                }
            }
            $files[$relative] = Get-Sha256 $file.FullName
        }
    }
    if ($files.Count -eq 0) {
        # Prove both inputs have no provider and the target run produced no data. Any pre-existing input JSON
        # must be retained byte-for-byte and verified in both exact JARs during the final acceptance step.
        if ($null -ne $carriedRecord) { throw 'Data generation produced no JSON output, but carried data generator outputs are recorded' }
        $proofPath = Join-Path $evidenceRoot 'datagen-not-applicable.json'
        $moduleArguments = @(if ($SourceModule) { '--module'; $SourceModule })
        $retainedArguments = @(if ($InputArchive -and (Test-Path -LiteralPath (Join-Path $ModuleRoot 'src/modporter-retained/resources') -PathType Container)) {
            '--retained-input'
        })
        & $python -B -I (Join-Path $PSScriptRoot 'datagen_applicability.py') --candidate $ProjectRoot --input $InputRoot `
            @moduleArguments @retainedArguments --runtime-log $runtimeLog --output $proofPath | Out-Null
        $proofExit = $LASTEXITCODE
        $proof = Get-Content -Raw -LiteralPath $proofPath | ConvertFrom-Json
        if ($proofExit -ne 0 -or -not $proof.proven) {
            throw "Data generation produced no JSON output and is not proven inapplicable: $(@($proof.reasons) -join '; ')"
        }
        Write-JsonOnce $datagenEvidencePath ([ordered]@{
            schema = 'modporter.neo2612-datagen-evidence.v1'
            passed = $findings.Count -eq 0
            applicable = $false
            candidate = $ProjectRoot.Replace('\', '/')
            dataRuns = @($run)
            buildFile = $data.buildFile
            generatedJsonCount = 0
            files = [ordered]@{}
            notApplicable = [ordered]@{ rule = [string]$proof.rule; proof = Get-Artifact $proofPath }
            receipt = $sessionReceipt.Replace('\', '/')
            runtimeLog = $runtimeLog.Replace('\', '/')
            runtimeLogSha256 = Get-Sha256 $runtimeLog
            runtimeWarnErrorFatalCount = $findings.Count
            runtimeWarnErrorFatalLines = $findingLines
            runtimeAllowedConditionCount = [int]$logAudit.allowedConditionCount
            logAudit = Get-Artifact $logAuditPath
            controlRunPlan = $control.plan
            controlRun = $control.record
            evidenceMode = "actual hidden datagen command in an owned runtime session; $($proof.rule)"
        })
        if ($findings.Count -ne 0) { throw "Data generation logged $($findings.Count) WARN/ERROR/FATAL line(s); see $runtimeLog" }
        return [ordered]@{ applicable = $false; task = $taskPath; evidence = Get-Artifact $datagenEvidencePath; notApplicableProof = Get-Artifact $proofPath }
    }
    # Carried accepted 1.21.1 outputs (MODPORTER-PROVENANCE.json carriedDataOutputs) are packaged from their own resource
    # root: each must match its record and be absent from what the 26.1.2 data run produced.
    $carriedCheck = Test-CarriedDataOutputs $ModuleRoot $carriedRecord @($files.Keys)
    $carried = $carriedCheck.files
    $carriedRootRelative = $carriedCheck.root
    Write-JsonOnce $datagenEvidencePath ([ordered]@{
        schema = 'modporter.neo2612-datagen-evidence.v1'
        passed = $findings.Count -eq 0
        applicable = $true
        candidate = $ProjectRoot.Replace('\', '/')
        dataRuns = @($run)
        buildFile = $data.buildFile
        generatedJsonCount = $files.Count
        files = $files
        carriedRoot = $carriedRootRelative
        carriedJsonCount = $carried.Count
        carried = $carried
        receipt = $sessionReceipt.Replace('\', '/')
        runtimeLog = $runtimeLog.Replace('\', '/')
        runtimeLogSha256 = Get-Sha256 $runtimeLog
        runtimeWarnErrorFatalCount = $findings.Count
        runtimeWarnErrorFatalLines = $findingLines
        runtimeAllowedConditionCount = [int]$logAudit.allowedConditionCount
        logAudit = Get-Artifact $logAuditPath
        controlRunPlan = $control.plan
        controlRun = $control.record
        evidenceMode = 'actual hidden datagen command in an owned runtime session; no native gameplay claim'
    })
    if ($findings.Count -ne 0) { throw "Data generation logged $($findings.Count) WARN/ERROR/FATAL line(s); see $runtimeLog" }
    [ordered]@{ applicable = $true; task = $taskPath; evidence = Get-Artifact $datagenEvidencePath; generatedJsonCount = $files.Count; carriedJsonCount = $carried.Count }
} | Out-Null

# --- recipe and loot table JSON against the 1.21.1 data run of the same input --------------------------------------
$equivalencePath = Join-Path $evidenceRoot 'datagen-equivalence.json'
if (-not [string]::IsNullOrEmpty($DatagenBaseline)) {
    Invoke-Step 'datagen-equivalence' {
        $baselineCopy = Join-Path $evidenceRoot 'datagen-baseline.json'
        Copy-Item -LiteralPath $DatagenBaseline -Destination $baselineCopy
        if ((Get-Sha256 $baselineCopy) -cne $DatagenBaselineSha256) { throw '1.21.1 data run baseline record copy differs' }
        $log = Join-Path $evidenceRoot 'datagen-equivalence.log'
        $airTemplate = Join-Path (Split-Path -Parent $validationRoot) 'src/main/resources/rules/neoforge1211to2612/LegacyAirLootItem.java.template'
        $trimPatternBindings = Join-Path (Split-Path -Parent $airTemplate) 'vanilla-trim-patterns.json'
        & $python -B -I (Join-Path $PSScriptRoot 'datagen_equivalence.py') --baseline $baselineCopy `
            --candidate (Join-Path $ModuleRoot 'src\generated\resources') --project $ModuleRoot --air-loot-template $airTemplate --trim-pattern-bindings $trimPatternBindings `
            --input $InputRoot --output $equivalencePath *> $log
        $exit = $LASTEXITCODE
        if (-not (Test-Path -LiteralPath $equivalencePath -PathType Leaf)) { throw "The data run comparison wrote no report ($exit); see $log" }
        $report = Get-Content -Raw -LiteralPath $equivalencePath | ConvertFrom-Json
        if ($exit -ne 0 -or -not $report.passed) {
            throw "Recipe/loot table JSON differs from the 1.21.1 data run ($(@($report.findings).Count) finding(s)): $(@($report.findings | Select-Object -First 5 | ForEach-Object { "$($_.kind) $($_.path)" }) -join '; '); see $equivalencePath"
        }
        [ordered]@{ report = Get-Artifact $equivalencePath; baseline = Get-Artifact $baselineCopy; compared = $report.comparedCount; log = Get-Artifact $log }
    } | Out-Null
}

# --- canonical candidate build (packages the generated output) ----------------------------------------------
$buildLog = Join-Path $evidenceRoot 'build.log'
$archiveExport = Join-Path $evidenceRoot 'route-archive.json'
$libraryGateDirectory = Join-Path $evidenceRoot 'library-gate'
$inheritedBuildTasksPath = Join-Path $evidenceRoot 'inherited-1211-build-tasks.json'
$jar = if ($priorBuild) {
    $buildLog = $priorBuild.steps.build.result.buildLog.path
    $archiveExport = $priorBuild.steps.build.result.archiveExport.path
    if ($priorBuild.steps.build.result.inheritedBuildTasksProof) {
        $inheritedBuildTasksPath = $priorBuild.steps.build.result.inheritedBuildTasksProof.path
    }
    Invoke-Step 'build' { $priorBuild.steps.build.result }
} elseif ($LibraryGate) {
    Invoke-Step 'build' {
        # The library JAR, its test mod JAR and the exact runtime classpath, from one hidden Gradle invocation.
        $entry = Join-Path $ProjectRoot 'mod-build.ps1'
        $tasks = @('modporterLibraryGate', '--init-script', (Join-Path $PSScriptRoot 'library-gate.init.gradle'),
            '--project-prop', "modporterLibraryGateDirectory=$(Get-PortablePath $libraryGateDirectory)",
            '--no-configuration-cache', '--no-daemon', '--console=plain') + $cacheArguments
        $exit = if (Test-Path -LiteralPath $entry -PathType Leaf) {
            $pwshPath = (Get-Command pwsh -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
            Invoke-HiddenProcess $pwshPath (@('-NoProfile', '-File', $entry, 'gradle') + $tasks) $ProjectRoot $buildLog (Get-BuildEnvironment)
        } else {
            Invoke-HiddenProcess (Join-Path $ProjectRoot 'gradlew.bat') $tasks $ProjectRoot $buildLog (Get-BuildEnvironment)
        }
        if ($exit -ne 0) { throw "Library gate build failed with exit code $exit; see $buildLog" }
        $export = Get-Content -Raw -LiteralPath (Join-Path $libraryGateDirectory 'library-gate.json') | ConvertFrom-Json
        [ordered]@{ jar = Get-Artifact ([string]$export.testModJar); library = Get-Artifact ([string]$export.libraryJar)
            export = Get-Artifact (Join-Path $libraryGateDirectory 'library-gate.json'); buildLog = Get-Artifact $buildLog }
    }
} else {
    Invoke-Step 'build' {
    $libs = Join-Path $ModuleRoot 'build\libs'
    if (Test-Path -LiteralPath $libs) {
        $stale = @(Get-ChildItem -LiteralPath $libs -Filter *.jar -File)
        if ($stale.Count -gt 0) { throw "Candidate build/libs already holds archives; the packaged JAR would be ambiguous: $($stale.Name -join ', ')" }
    }
    # The canonical build, plus the archive record of the same invocation (route-archive.init.gradle): which archive
    # the mod project's build ships and, for a Shadow archive, every input it was assembled from. Source-format lint
    # tasks are disabled by type and recorded: the accepted 1.21.1 baseline's standard is compile, jar, unit tests
    # and the runtime lanes.
    function Invoke-CandidateGradle([string[]]$GradleArgs, [string]$OutLog) {
        $command = Get-GradleCommand $ProjectRoot ($GradleArgs + $cacheArguments) -UseBuildEntry
        return Invoke-HiddenProcess $command.executable $command.arguments $ProjectRoot $OutLog (Get-BuildEnvironment)
    }
    # Keep the complete diagnostics from the original run. A second build here used to run
    # the very same failing test suite again, sometimes for nearly an hour.
    $failureInit = Join-Path $PSScriptRoot 'strict-failures.init.gradle'
    $failureVerifier = Join-Path $PSScriptRoot '../../../../scripts/verify_inherited_build.py'
    $baseArguments = $buildScope.build + $buildScope.options + @('--continue', '--init-script', $failureInit,
        '--init-script', (Join-Path $PSScriptRoot 'route-archive.init.gradle'),
        '--project-prop', "modporterArchiveProject=$gradleProjectPath",
        '--project-prop', "modporterArchiveExport=$(Get-PortablePath $archiveExport)",
        '--no-configuration-cache', '--no-daemon', '--console=plain')
    $exit = Invoke-CandidateGradle $baseArguments $buildLog
    $inheritedTasksRecord = $null
    if ($exit -ne 0) {
        $probeLog = Join-Path $evidenceRoot 'build-failure-probe.log'
        [IO.File]::Copy($buildLog, $probeLog, $false)
        $probeText = Get-Content -Raw -LiteralPath $probeLog
        $failedTasks = @([regex]::Matches($probeText, '(?m)^> Task (:[A-Za-z0-9._:-]+) FAILED\s*$') |
            ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique)
        $forbiddenLeaf = @('assemble', 'jar', 'shadowJar', 'modporterRouteArchive', 'classes', 'testClasses',
            'processResources', 'processTestResources', 'compileJava', 'compileTestJava', 'compileKotlin', 'compileTestKotlin')
        $coreFailed = @($failedTasks | Where-Object { ($_.Split(':')[-1]) -in $forbiddenLeaf })
        if ($failedTasks.Count -eq 0 -or $coreFailed.Count -gt 0) {
            throw "Candidate build failed with exit code $exit; see $probeLog"
        }
        if ($IsLinux) {
            throw "Candidate build failed ($exit) on $($failedTasks -join ', '); see $buildLog"
        }
        if ([string]::IsNullOrWhiteSpace($RecycleHelper)) {
            throw "Candidate build failed ($exit) on $($failedTasks -join ', '); pass -RecycleHelper so inherited 1.21.1 build proof can clean its temporary input copy"
        }
        $jdk21 = if (-not [string]::IsNullOrWhiteSpace($env:MODPORTER_JAVA21_HOME)) { $env:MODPORTER_JAVA21_HOME } else { 'C:\Program Files\Java\jdk-21' }
        if (-not (Test-Path -LiteralPath (Join-Path $jdk21 'bin\java.exe') -PathType Leaf)) {
            throw "JDK 21 is required to verify inherited 1.21.1 build task failures: missing $jdk21\bin\java.exe"
        }
        $inputProbeDir = Join-Path $evidenceRoot 'inherited-1211-probe'
        $robocopyLog = & robocopy $InputRoot $inputProbeDir /E /NFL /NDL /NJH /NJS /NC /NS /NP /XD .gradle build 2>&1
        if ($LASTEXITCODE -gt 7) {
            throw "Failed copying 1.21.1 input for inherited build task proof (robocopy $LASTEXITCODE): $($robocopyLog -join ' ')"
        }
        $inputEnv = @{
            JAVA_HOME = $jdk21
            PATH = (Join-Path $jdk21 'bin') + [IO.Path]::PathSeparator + $env:PATH
            JAVA_TOOL_OPTIONS = '-Duser.language=en -Duser.country=US'
            TEMP = $env:TEMP
            TMP = $env:TMP
        }
        $inheritedAssembleLog = Join-Path $evidenceRoot 'inherited-1211-assemble.log'
        $assembleExit = Invoke-HiddenProcess (Join-Path $inputProbeDir 'gradlew.bat') ($buildScope.assemble + $buildScope.options + @('--no-daemon', '--console=plain') + $cacheArguments) `
            $inputProbeDir $inheritedAssembleLog $inputEnv
        if ($assembleExit -ne 0) {
            throw "1.21.1 input assemble failed ($assembleExit), so candidate failure cannot be proven inherited; see $inheritedAssembleLog"
        }
        $inheritedTasksLog = Join-Path $evidenceRoot 'inherited-1211-tasks.log'
        $upstreamArguments = @()
        $testClasspathProof = $null
        $testPath = $gradleProjectPath.TrimEnd(':') + ':test'
        if ($failedTasks -ccontains $testPath) {
            $buildFile = @('build.gradle', 'build.gradle.kts') | ForEach-Object { Join-Path $ModuleRoot $_ } |
                Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
            if ($buildFile -and (Select-String -LiteralPath $buildFile -CaseSensitive -Pattern '^// modporter-test-modding-classpath$' -Quiet)) {
                $upstreamArguments = @('--project-prop', "modporterInputTestClasspath=$gradleProjectPath")
                $testClasspathProof = [ordered]@{
                    module = $gradleProjectPath
                    candidateBuildScript = Get-Artifact $buildFile
                    initScript = Get-Artifact $failureInit
                }
            }
        }
        $inputExit = Invoke-HiddenProcess (Join-Path $inputProbeDir 'gradlew.bat') ($failedTasks + $buildScope.options + @('--continue',
            '--init-script', $failureInit, '--no-configuration-cache', '--no-daemon', '--console=plain') + $upstreamArguments + $cacheArguments) `
            $inputProbeDir $inheritedTasksLog $inputEnv
        # Retain the sealed logs even if the failure does not reproduce. Clean up the probe
        # before reporting a mismatch so a failed comparison does not leak a project copy.
        $probeAudit = & pwsh -NoProfile -File $RecycleHelper -ScopeRoot $evidenceRoot -LiteralPath $inputProbeDir -AuditOnly
        if ($LASTEXITCODE -ne 0) { throw "Recycle audit failed for ${inputProbeDir}: $probeAudit" }
        $probeSha = (($probeAudit | Select-Object -Last 1) | ConvertFrom-Json).TreeSha256
        & pwsh -NoProfile -File $RecycleHelper -ScopeRoot $evidenceRoot -LiteralPath $inputProbeDir -ExpectedTreeSha256 $probeSha | Out-Null
        if ($LASTEXITCODE -ne 0 -or (Test-Path -LiteralPath $inputProbeDir)) { throw "Failed recycling $inputProbeDir" }
        if ($inputExit -eq 0) { throw "Upstream did not reproduce the candidate failures; see $inheritedTasksLog" }
        $probeModule = if ($SourceModule) { Join-Path $inputProbeDir $SourceModule } else { $inputProbeDir }
        & $python -B $failureVerifier $probeLog $inheritedTasksLog @failedTasks --candidate-root $ModuleRoot --source-root $probeModule
        if ($LASTEXITCODE -ne 0) { throw "Candidate failures differ from upstream; see $probeLog and $inheritedTasksLog" }
        if (Test-Path -LiteralPath $libs) {
            foreach ($partial in @(Get-ChildItem -LiteralPath $libs -Filter *.jar -File)) {
                $jarAudit = & pwsh -NoProfile -File $RecycleHelper -ScopeRoot $libs -LiteralPath $partial.FullName -AuditOnly
                if ($LASTEXITCODE -ne 0) { throw "Recycle audit failed for $($partial.FullName): $jarAudit" }
                $pSha = (($jarAudit | Select-Object -Last 1) | ConvertFrom-Json).TreeSha256
                & pwsh -NoProfile -File $RecycleHelper -ScopeRoot $libs -LiteralPath $partial.FullName -ExpectedTreeSha256 $pSha | Out-Null
                if ($LASTEXITCODE -ne 0 -or (Test-Path -LiteralPath $partial.FullName)) { throw "Failed recycling partial JAR $($partial.FullName)" }
            }
        }
        $inputModuleDir = Get-CandidateModuleRoot $InputRoot $SourceModule
        $inputBuildScript = if (Test-Path -LiteralPath (Join-Path $inputModuleDir 'build.gradle') -PathType Leaf) {
            Join-Path $inputModuleDir 'build.gradle'
        } else {
            Join-Path $inputModuleDir 'build.gradle.kts'
        }
        Write-JsonOnce $inheritedBuildTasksPath ([ordered]@{
            schema = 'modporter.inherited-1211-build-tasks.v2'
            inputRoot = $InputRoot
            sourceModule = $gradleProjectPath
            inputBuildScript = Get-Artifact $inputBuildScript
            inputTestClasspath = $testClasspathProof
            probeLog = Get-Artifact $probeLog
            assembleLog = Get-Artifact $inheritedAssembleLog
            tasksLog = Get-Artifact $inheritedTasksLog
            tasks = @($failedTasks)
        })
        $inheritedTasksRecord = Get-Artifact $inheritedBuildTasksPath
        $retryArguments = $baseArguments + @('--project-prop', "modporterInheritedExcludedTasks=$($failedTasks -join ',')")
        $exit = Invoke-CandidateGradle $retryArguments $buildLog
    }
    if ($exit -ne 0) { throw "Candidate build failed with exit code $exit; see $buildLog" }
    $archive = Get-CandidateArchive $archiveExport $ModuleRoot $gradleProjectPath
    # Native datagen may add, replace and remove files that never appeared in the direct JAR.
    # Seal the complete post-build tree before any lane can start or fail.
    $hashTool = Join-Path $PSScriptRoot '../../../../scripts/reuse_candidate_build.py'
    $packagedSource = & $python -B $hashTool --hash-project $ProjectRoot
    if ($LASTEXITCODE -ne 0 -or $packagedSource -cnotmatch '^[0-9a-f]{64}$') { throw 'Failed to seal the packaged project' }
    [ordered]@{ jar = Get-Artifact $archive.path; archiveTask = $archive.task; archiveExport = Get-Artifact $archiveExport
        packagedSourceSha256 = $packagedSource
        excludedLintTasks = $archive.excludedLintTasks
        inheritedExcludedTasks = $archive.inheritedExcludedTasks
        inheritedBuildTasksProof = $inheritedTasksRecord
        builtArchives = @(Get-ChildItem -LiteralPath $libs -Filter *.jar -File | Sort-Object Name | ForEach-Object { Get-Artifact $_.FullName })
        buildLog = Get-Artifact $buildLog }
    }
}
$nativeJar = if ($LibraryGate) { $jar.jar } else { $directBuild.jar }

# --- library linkage against its exact 26.1.2 runtime classpath -------------------------------------------------
$linkageReport = Join-Path $libraryGateDirectory 'linkage.json'
if ($LibraryGate) {
    $strictReuse = Find-RouteReuse $nativeJar $jar
    if ($strictReuse -and $strictReuse.hit) {
        Write-RouteReuse $nativeJar
        return
    }
    Invoke-Step 'library-linkage' {
        $log = Join-Path $libraryGateDirectory 'linkage.log'
        $exit = Invoke-HiddenProcess (Join-Path $JavaHome 'bin\java.exe') @((Join-Path $PSScriptRoot 'JarLinkage.java'),
            '--jar', [string]$jar.library.path, '--classpath-file', (Join-Path $libraryGateDirectory 'runtime-classpath.txt'),
            '--output', $linkageReport) $libraryGateDirectory $log (Get-BuildEnvironment)
        $report = Get-Content -Raw -LiteralPath $linkageReport | ConvertFrom-Json
        if ($exit -ne 0 -or -not $report.passed) {
            throw "The library JAR does not link against its 26.1.2 runtime classpath: $(@($report.unresolved | Select-Object -First 10 | ForEach-Object { "$($_.kind) $($_.owner).$($_.name)$($_.descriptor) <- $($_.from)" }) -join '; ')"
        }
        [ordered]@{ report = Get-Artifact $linkageReport; classesChecked = $report.classesChecked; log = Get-Artifact $log }
    } | Out-Null
}

$lanes = if ($Scope -eq 'Headless') { @('server', 'gametest') } else { @('server', 'gametest', 'client') }
$laneEvidence = Invoke-RouteLanes $nativeJar $archiveExport $lanes
if ($Scope -eq 'Headless') {
    Write-RouteCheckpoint $nativeJar $laneEvidence -DatagenEvidencePath $datagenEvidencePath -EquivalencePath $equivalencePath
    return
}

# --- sealed per-candidate acceptance --------------------------------------------------------------------------
$receipt = Join-Path $evidenceRoot 'acceptance.json'
Invoke-Step 'acceptance' {
    $log = Join-Path $evidenceRoot 'acceptance-verifier.log'
    $equivalenceArguments = @(if (Test-Path -LiteralPath $equivalencePath -PathType Leaf) { '--datagen-equivalence'; $equivalencePath })
    $libraryArguments = $equivalenceArguments + $(if ($LibraryGate) { @('--library-gate', [string]$jar.export.path, '--linkage', $linkageReport) } else {
        @('--archive-export', $archiveExport, '--direct-data', $directDataPath,
            '--direct-archive-export', [string]$directBuild.archiveExport.path,
            '--direct-build-log', [string]$directBuild.buildLog.path, '--java', (Join-Path $JavaHome 'bin\java.exe')) +
            @(if ($SourceModule) { '--source-module'; $SourceModule }) +
            @(if ($BaselineArchiveRecord) {
                $baselineCopy = Join-Path $evidenceRoot 'baseline-route-archive.json'
                Copy-Item -LiteralPath $BaselineArchiveRecord -Destination $baselineCopy
                if ((Get-Sha256 $baselineCopy) -cne $BaselineArchiveRecordSha256) { throw 'Baseline archive record copy differs' }
                '--baseline-archive-export'; $baselineCopy
            }) +
            # Evidence for an input without a root license file: the pinned upstream checkout at the commit the
            # expected-content manifest recorded, and the 1.21.1 build output archive when one was given.
            @('--upstream-source', $OriginalSourceRoot, '--upstream-commit',
                [string](Get-Content -Raw -LiteralPath $manifestPath | ConvertFrom-Json).source.commit) +
            @(if ($InputArchive) {
                $inputArchiveCopy = Join-Path $evidenceRoot 'input-1211-archive.jar'
                Copy-Item -LiteralPath $InputArchive -Destination $inputArchiveCopy
                if ((Get-Sha256 $inputArchiveCopy) -cne $InputArchiveSha256) { throw 'Input archive copy differs' }
                '--input-archive'; $inputArchiveCopy
            }) +
            @(if (Test-Path -LiteralPath $inheritedBuildTasksPath -PathType Leaf) {
                '--inherited-build-tasks'; $inheritedBuildTasksPath
            })
    })
    & $python -B $Verifier --candidate $ProjectRoot --input $InputRoot --producer $Producer --build-log $buildLog `
        --datagen-evidence $datagenEvidencePath --server $laneEvidence.server --gametest $laneEvidence.gametest `
        --client $laneEvidence.client --receipt $receipt @libraryArguments *> $log
    if ($LASTEXITCODE -ne 0) { throw "Acceptance verifier refused the candidate; see $log" }
    [ordered]@{ receipt = Get-Artifact $receipt; verifierLog = Get-Artifact $log }
} | Out-Null

$ledger.passed = $true
Save-Ledger
Save-RouteReuse $receipt
Write-WebsiteRecord $ledgerPath
[pscustomobject]@{ runId = $RunId; modId = $modId; passed = $true; acceptance = $receipt; ledger = $ledgerPath; lanes = $laneEvidence }
} finally {
    if ($strictReuse) { $strictReuse.lease.Dispose() }
}
