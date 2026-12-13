# Pure helpers of Invoke-RouteCandidate.ps1 (dot-sourced; covered by tests/test_route_candidate.py).

# Prefer the project's POSIX adapter when present, but never skip a declared
# build entry merely because there is no Python counterpart.
function Get-RouteGradleCommand([string]$Root, [string[]]$Arguments, [switch]$UseBuildEntry) {
    $entry = Join-Path $Root 'mod-build.ps1'
    if ($UseBuildEntry -and (Test-Path -LiteralPath $entry -PathType Leaf)) {
        if ($IsLinux) {
            $runner = Join-Path $Root 'scripts/run_gradle.py'
            if (Test-Path -LiteralPath $runner -PathType Leaf) {
                $python = (Get-Command python3 -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
                return @{ executable = $python; arguments = @('-B', $runner, '--project-root', $Root, 'gradle', '--') + $Arguments }
            }
        }
        $pwsh = (Get-Command pwsh -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
        return @{ executable = $pwsh; arguments = @('-NoProfile', '-File', $entry, 'gradle') + $Arguments }
    }
    if ($IsLinux) {
        $sh = (Get-Command sh -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
        return @{ executable = $sh; arguments = @((Join-Path $Root 'gradlew')) + $Arguments }
    }
    return @{ executable = (Join-Path $Root 'gradlew.bat'); arguments = $Arguments }
}

function Get-Sha256([string]$PathValue) {
    return (Get-FileHash -Algorithm SHA256 -LiteralPath $PathValue).Hash.ToLowerInvariant()
}

function Get-Artifact([string]$PathValue) {
    $resolved = (Resolve-Path -LiteralPath $PathValue).Path
    return [ordered]@{ path = $resolved; sha256 = Get-Sha256 $resolved; bytes = (Get-Item -LiteralPath $resolved).Length }
}

function Invoke-RecycleOwnedRuntime([string]$Lane, [string]$Scope, [string]$RecycleHelper) {
    $target = Join-Path $Scope $Lane
    if (-not (Test-Path -LiteralPath $target)) { return $null }
    if ([string]::IsNullOrWhiteSpace($RecycleHelper)) {
        throw "Owned $Lane runtime exists ($target); pass -RecycleHelper with the reviewed recycle-only helper"
    }
    $audit = & pwsh -NoProfile -File $RecycleHelper -ScopeRoot $Scope -LiteralPath $target -AuditOnly
    if ($LASTEXITCODE -ne 0) { throw "Recycle audit refused the owned $Lane runtime: $audit" }
    $audited = ($audit | Select-Object -Last 1) | ConvertFrom-Json
    $result = & pwsh -NoProfile -File $RecycleHelper -ScopeRoot $Scope -LiteralPath $target -ExpectedTreeSha256 $audited.TreeSha256
    if ($LASTEXITCODE -ne 0 -or (Test-Path -LiteralPath $target)) { throw "Recycling the owned $Lane runtime failed: $result" }
    return (($result | Select-Object -Last 1) | ConvertFrom-Json)
}

function Add-PrivateCacheBindings([Collections.IDictionary]$Files) {
    if (!$env:MODPORTER_PRIVATE_FRAMEWORK_ROOT) { return }
    $root = (Resolve-Path -LiteralPath $env:MODPORTER_PRIVATE_FRAMEWORK_ROOT).Path
    $install = Join-Path $root '.minecraft-mod-testing/install.json'
    $manifest = Get-Content -LiteralPath $install -Raw | ConvertFrom-Json -AsHashtable
    if (!$manifest.managed_files -or $manifest.managed_files -isnot [Collections.IDictionary]) {
        throw 'Private framework manifest does not pin managed files'
    }
    $Files.privateInstall = $install
    foreach ($relative in $manifest.managed_files.Keys) {
        $managed = [IO.Path]::GetFullPath((Join-Path $root $relative))
        $inside = [IO.Path]::GetRelativePath($root, $managed).Replace('\', '/')
        if ($inside -eq '..' -or $inside.StartsWith('../') -or [IO.Path]::IsPathRooted($inside) -or
                (Get-Sha256 $managed) -cne $manifest.managed_files[$relative]) {
            throw "Private framework file differs from its verified manifest: $relative"
        }
        $Files["private:$inside"] = $managed
    }
}

function Open-StrictReceiptCache([string]$Python, [string]$Scope, [string]$Cache, [string]$Snapshot) {
    $script = Join-Path $PSScriptRoot '../../../../scripts/strict_route_cache.py'
    $result = & $Python -B $script $Scope $Cache $Snapshot | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0) { throw "Strict receipt cache fingerprint failed ($LASTEXITCODE)" }
    if ($result -and $result.PSObject.Properties.Name -contains 'unavailable') { throw $result.unavailable }
    New-Item -ItemType Directory -Path $Cache -Force | Out-Null
    $lock = Join-Path $Cache "$(Get-Sha256 $Snapshot).lock"
    $deadline = [DateTime]::UtcNow.AddHours(4)
    while ($true) {
        try {
            $lease = [IO.File]::Open($lock, [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
            break
        } catch [IO.IOException] {
            if ([DateTime]::UtcNow -ge $deadline) { throw }
            Start-Sleep -Seconds 2
        }
    }
    try {
        $hit = & $Python -B $script $Scope $Cache $Snapshot --recheck | ConvertFrom-Json
        if ($LASTEXITCODE -ne 0) { throw "Strict receipt cache recheck failed ($LASTEXITCODE)" }
        if ($hit -and $hit.PSObject.Properties.Name -contains 'unavailable') { throw $hit.unavailable }
        [pscustomobject]@{ scope = $Scope; cache = $Cache; snapshot = $Snapshot; script = $script; hit = $hit; lease = $lease }
    } catch {
        $lease.Dispose()
        throw
    }
}

# Canonical tree digest: SHA-256 over one "path<TAB>sha256<TAB>bytes<LF>" line per file (every file, ordinal path
# order, UTF-8). Runtime registry receipts record it for the 1.21.1 input they were produced from.
function Get-TreeDigest([string]$Root) {
    $resolved = (Resolve-Path -LiteralPath $Root).Path
    $rows = [Collections.Generic.List[string]]::new()
    foreach ($file in Get-ChildItem -LiteralPath $resolved -Recurse -File -Force) {
        $relative = [IO.Path]::GetRelativePath($resolved, $file.FullName).Replace('\', '/')
        $rows.Add("$relative`t$(Get-Sha256 $file.FullName)`t$($file.Length)")
    }
    $sorted = $rows.ToArray()
    [Array]::Sort($sorted, [StringComparer]::Ordinal)
    $text = (($sorted | ForEach-Object { $_ + "`n" }) -join '')
    return [ordered]@{
        digest = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($text))).ToLowerInvariant()
        fileCount = $sorted.Count
    }
}

# Exactly one data run or none: a ModDevGradle run that calls data(), clientData() or serverData(), or a NeoGradle
# userdev run of a data run type.
function Get-DataRuns([string]$Project) {
    $buildFiles = @(Get-ChildItem -LiteralPath $Project -File | Where-Object { $_.Name -in @('build.gradle', 'build.gradle.kts') })
    if ($buildFiles.Count -ne 1) { throw "Expected one root build script in $Project" }
    $text = [IO.File]::ReadAllText($buildFiles[0].FullName)
    $runs = @([regex]::Matches($text, '(?m)^\s*(?:(?:create|register)\s*\(\s*"(\w+)"\s*\)|(\w+))\s*\{[^{}]*?\b(?:data|clientData|serverData)\s*\(\s*\)') |
        ForEach-Object { if ($_.Groups[1].Success) { $_.Groups[1].Value } else { $_.Groups[2].Value } })
    if ($text -match '(?m)^\s*id\s*\(?\s*[''"]net\.neoforged\.gradle\.userdev[''"]') { $runs += @(Get-NeoGradleDataRuns $text) }
    return [ordered]@{ buildFile = Get-Artifact $buildFiles[0].FullName; runs = $runs }
}

# NeoGradle userdev (7.x) data runs: the blocks of the top-level `runs { }` container whose run type is data, clientData
# or serverData. A run takes the run type of its own name unless it names another with runType/run (NeoGradle's
# configureFromTypeWithName); a run block this reading cannot classify, or a runs block it cannot delimit, refuses.
function Get-NeoGradleDataRuns([string]$Text) {
    $types = @('data', 'clientData', 'serverData')
    # Comments and string literals out of the way, keeping offsets (no brace in them counts).
    $plain = [regex]::Replace($Text, '//[^\n]*|/\*[\s\S]*?\*/|''(?:\\.|[^''\\\n])*''|"(?:\\.|[^"\\\n])*"', { param($m) ' ' * $m.Length })
    $blocks = @([regex]::Matches($plain, '(?m)^runs\s*\{'))
    if ($blocks.Count -eq 0) { return @() }
    if ($blocks.Count -gt 1) { throw 'Several top-level NeoGradle runs blocks' }
    function Get-BlockEnd([string]$Source, [int]$Open) {
        $depth = 0
        for ($i = $Open; $i -lt $Source.Length; $i++) {
            if ($Source[$i] -eq '{') { $depth++ } elseif ($Source[$i] -eq '}') { $depth--; if ($depth -eq 0) { return $i } }
        }
        throw 'Unbalanced NeoGradle runs block'
    }
    $open = $blocks[0].Index + $blocks[0].Length - 1
    $end = Get-BlockEnd $plain $open
    $found = [Collections.Generic.List[string]]::new()
    $position = $open + 1
    while ($position -lt $end) {
        $child = [regex]::Match($plain.Substring($position, $end - $position), '\A\s*(?:(\w+)\s*\{|(\S))')
        if (-not $child.Success) { break }
        if ($child.Groups[2].Success) { throw "NeoGradle runs block holds something other than run blocks: $($Text.Substring($position, [Math]::Min(80, $end - $position)).Trim())" }
        $name = $child.Groups[1].Value
        $childOpen = $position + $child.Length - 1
        $childEnd = Get-BlockEnd $plain $childOpen
        $body = $Text.Substring($childOpen + 1, $childEnd - $childOpen - 1)
        $named = @([regex]::Matches($body, '(?m)^\s*(?:runType|run)\s*\(?\s*[''"](\w+)[''"]') | ForEach-Object { $_.Groups[1].Value })
        if ($name -ne 'configureEach') {
            $type = if ($named.Count -eq 0) { $name } elseif ($named.Count -eq 1) { $named[0] } else { throw "NeoGradle run $name names several run types" }
            if ($type -in $types) { $found.Add($name) }
        } elseif ($named.Count -gt 0) { throw 'NeoGradle runs.configureEach names a run type' }
        $position = $childEnd + 1
    }
    return $found.ToArray()
}

# Carried accepted 1.21.1 data generator outputs (MODPORTER-PROVENANCE.json carriedDataOutputs, written by the
# Neo2612CarriedOutputs rule): every recorded file matches its SHA-256, none is also an output of the 26.1.2 data run,
# and the carried root holds no other file. Returns the root and the path -> SHA-256 map ($null root without a record).
function Test-CarriedDataOutputs([string]$Project, [object]$Record, [string[]]$GeneratedFiles) {
    $carried = [ordered]@{}
    if ($null -eq $Record) { return [ordered]@{ root = $null; files = $carried } }
    $rootRelative = [string]$Record.root
    if ($rootRelative -notmatch '^[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)*$' -or $rootRelative.Split('/') -contains '..') {
        throw "Carried resource root is not a plain project path: $rootRelative"
    }
    $root = Join-Path $Project $rootRelative.Replace('/', '\')
    $generated = [Collections.Generic.HashSet[string]]::new([string[]]@($GeneratedFiles), [StringComparer]::Ordinal)
    foreach ($entry in @($Record.files)) {
        $name = [string]$entry.path
        if ($generated.Contains($name)) { throw "Carried output is also produced by the 26.1.2 data run: $name" }
        $file = Join-Path $root $name.Replace('/', '\')
        if (-not (Test-Path -LiteralPath $file -PathType Leaf) -or (Get-Sha256 $file) -cne [string]$entry.sha256) {
            throw "Carried output differs from its provenance record: $name"
        }
        $carried[$name] = [string]$entry.sha256
    }
    if ($carried.Count -eq 0) { throw 'Carried data generator output record lists no file' }
    $present = @(Get-ChildItem -LiteralPath $root -Recurse -File -Force | ForEach-Object { [IO.Path]::GetRelativePath($root, $_.FullName).Replace('\', '/') })
    $unrecorded = @($present | Where-Object { -not $carried.Contains($_) })
    if ($unrecorded.Count -gt 0) { throw "Carried resource root holds unrecorded files: $($unrecorded -join ', ')" }
    return [ordered]@{ root = $rootRelative; files = $carried }
}

# The runtimeDependencies of a validation target config. A required mod the candidate JAR provides itself (its own
# [[mods]] or a jar-in-jar mod) needs nothing; every other one comes from exactly one source: the -DependencyCatalog
# {"mods": {"<modId>": {"coordinate": ...} | {"jar": ..., "sha256": ...}}} or a verified port catalog candidate
# (scripts/port_catalog.py resolve: hash-pinned JAR, passed gate receipt for that JAR, and for transitive candidates
# their POM dependencies). A mod pinned by both catalogs, or by neither, is refused.
function Resolve-RouteRuntimeDependencies {
    param(
        [Parameter(Mandatory)][string]$Python,
        [Parameter(Mandatory)][string]$CatalogScript,
        [string[]]$RequiredMods = @(),
        [Parameter(Mandatory)][string]$CandidateJar,
        [string]$DependencyCatalog = '',
        [string]$PortCatalog = '',
        [Parameter(Mandatory)][string]$EvidencePrefix,
        [string]$TargetPlatform = 'neoforge@26.1.2'
    )
    $jarMods = "$EvidencePrefix.candidate-mods.json"
    & $Python -B -I $CatalogScript jar-mods --jar $CandidateJar --output $jarMods | Out-Null
    $listed = Get-Content -Raw -LiteralPath $jarMods | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or ($listed.PSObject.Properties.Name -contains 'refused')) { throw "Cannot read the candidate JAR's mods: $($listed.reason)" }
    $provided = @($listed.mods | ForEach-Object { [string]$_.modId } | Sort-Object -Unique)
    $needed = @($RequiredMods | Where-Object { $_ -notin $provided } | Sort-Object -Unique)
    $legacy = if ([string]::IsNullOrWhiteSpace($DependencyCatalog)) { $null } else { Get-Content -Raw -LiteralPath $DependencyCatalog | ConvertFrom-Json }
    $port = $null
    $resolutionPath = $null
    if (-not [string]::IsNullOrWhiteSpace($PortCatalog) -and $needed.Count -gt 0) {
        $resolutionPath = "$EvidencePrefix.port-catalog-resolution.json"
        $requireArguments = @($needed | ForEach-Object { '--require'; $_ })
        & $Python -B -I $CatalogScript resolve --catalog $PortCatalog --target-platform $TargetPlatform --candidate-jar $CandidateJar @requireArguments --output $resolutionPath | Out-Null
        $port = Get-Content -Raw -LiteralPath $resolutionPath | ConvertFrom-Json
        if ($port.PSObject.Properties.Name -contains 'refused') { throw "Port catalog refused: $($port.reason)" }
    }
    $dependencies = [Collections.Generic.List[string]]::new()
    foreach ($mod in $needed) {
        $entry = if ($null -ne $legacy -and ($legacy.PSObject.Properties.Name -contains 'mods') -and $null -ne $legacy.mods -and
            ($legacy.mods.PSObject.Properties.Name -contains $mod)) { $legacy.mods.$mod } else { $null }
        $resolved = @(if ($null -ne $port) { $port.resolutions | Where-Object { $_.modId -ceq $mod } })
        if ($null -ne $entry -and $resolved.Count -gt 0) { throw "Required runtime mod $mod is pinned by both the dependency catalog and the port catalog" }
        if ($null -ne $entry) {
            if ($entry.PSObject.Properties.Name -contains 'coordinate') {
                if ([string]$entry.coordinate -notmatch '^[\w.\-]+:[\w.\-]+:[\w.\-+]+$') { throw "Unpinned coordinate for ${mod}: $($entry.coordinate)" }
                $dependencies.Add([string]$entry.coordinate)
            } else {
                $dependencyJar = (Resolve-Path -LiteralPath ([string]$entry.jar)).Path
                if ((Get-Sha256 $dependencyJar) -ne ([string]$entry.sha256).ToLowerInvariant()) { throw "Catalog candidate for $mod does not match its pinned SHA-256" }
                $dependencies.Add("file:$([IO.Path]::GetFullPath($dependencyJar).Replace('\', '/'))#sha256=$(([string]$entry.sha256).ToLowerInvariant())")
            }
        } elseif ($resolved.Count -eq 0) {
            throw "Required runtime mod $mod has no pinned 26.1.2 coordinate or port catalog candidate"
        }
    }
    if ($null -ne $port) {
        foreach ($dependency in @($port.runtimeDependencies)) {
            if (-not $dependencies.Contains([string]$dependency)) { $dependencies.Add([string]$dependency) }
        }
    }
    return [ordered]@{
        requiredRuntimeMods = @($RequiredMods)
        providedByCandidate = $provided
        candidateMods = Get-Artifact $jarMods
        portCatalogResolution = if ($resolutionPath) { Get-Artifact $resolutionPath } else { $null }
        runtimeDependencies = @($dependencies)
    }
}

function Get-SourceSetModsToml([string]$ProjectDirectory, [string]$SourceSet) {
    $candidates = @(
        (Join-Path $ProjectDirectory "src\$SourceSet\resources\META-INF\neoforge.mods.toml"),
        (Join-Path $ProjectDirectory "src\$SourceSet\templates\META-INF\neoforge.mods.toml")
    ) | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf }
    if (@($candidates).Count -eq 0) { return $null }
    if (@($candidates).Count -gt 1) { throw "Source set $SourceSet declares multiple neoforge.mods.toml files: $($candidates -join ', ')" }
    return [string]@($candidates)[0]
}

# The one literal mod id a source set's META-INF/neoforge.mods.toml declares (a library's test mod).
function Get-SourceSetModId([string]$ProjectDirectory, [string]$SourceSet) {
    $toml = Get-SourceSetModsToml $ProjectDirectory $SourceSet
    if ($null -eq $toml) { throw "Source set $SourceSet declares no mod: $(Join-Path $ProjectDirectory "src\$SourceSet\resources\META-INF\neoforge.mods.toml")" }
    $ids = @([regex]::Split([IO.File]::ReadAllText($toml), '(?m)^\s*\[\[') | Where-Object { $_ -match '^mods\]\]' } |
        ForEach-Object { [regex]::Match($_, '(?m)^\s*modId\s*=\s*"([^"]+)"').Groups[1].Value })
    if ($ids.Count -ne 1 -or $ids[0] -notmatch '^[a-z][a-z0-9_]{1,63}$') { throw "Source set $SourceSet must declare exactly one literal mod: $($ids -join ', ')" }
    return $ids[0]
}

function Get-RequiredRuntimeMods([string]$InputDirectory, [string]$ModId, [string]$SourceSet = 'main') {
    $toml = Get-SourceSetModsToml $InputDirectory $SourceSet
    if ($null -eq $toml) { throw "1.21.1 input has no neoforge.mods.toml: $(Join-Path $InputDirectory "src\$SourceSet\resources\META-INF\neoforge.mods.toml")" }
    $required = [Collections.Generic.List[string]]::new()
    $blocks = [regex]::Split([IO.File]::ReadAllText($toml), '(?m)^\s*\[\[')
    foreach ($block in $blocks) {
        if ($block -notmatch '^dependencies\.') { continue }
        $id = [regex]::Match($block, '(?m)^\s*modId\s*=\s*"([^"]+)"').Groups[1].Value
        $type = [regex]::Match($block, '(?m)^\s*type\s*=\s*"([^"]+)"').Groups[1].Value
        $mandatory = [regex]::Match($block, '(?m)^\s*mandatory\s*=\s*(true|false)').Groups[1].Value
        if ([string]::IsNullOrWhiteSpace($id)) { throw "Dependency without a literal modId in $toml" }
        if ($id -in @('minecraft', 'neoforge', 'forge', $ModId)) { continue }
        if ($type -eq 'required' -or ($type -eq '' -and $mandatory -eq 'true')) { $required.Add($id) }
        elseif ($type -eq '' -and $mandatory -eq '') { throw "Dependency $id declares neither type nor mandatory in $toml" }
    }
    return @($required | Sort-Object -Unique)
}


# The candidate's mod project: the project root of a single-project mod, else the -SourceModule subproject (a plain
# relative path that stays inside the project root).
function Get-CandidateModuleRoot([string]$ProjectRoot, [string]$SourceModule) {
    if ([string]::IsNullOrEmpty($SourceModule)) { return $ProjectRoot }
    if ($SourceModule -notmatch '^[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)*$' -or $SourceModule.Split('/') -contains '..') {
        throw "Source module is not a plain project path: $SourceModule"
    }
    $module = Join-Path $ProjectRoot $SourceModule.Replace('/', '\')
    if (-not (Test-Path -LiteralPath $module -PathType Container)) { throw "Candidate has no mod project $SourceModule" }
    return (Resolve-Path -LiteralPath $module).Path
}

# Only a pinned shared-source route may scope the Gradle graph to the two
# migrated projects. Both projects still run their full build lifecycle.
function Get-RouteBuildScope([string]$ProjectRoot, [string]$SourceModule, [string]$SharedModule) {
    if (!$SharedModule) {
        return @{ options = @(); build = @('build', 'modporterRouteArchive'); assemble = @('assemble') }
    }
    if (!$SourceModule -or $SharedModule -eq $SourceModule -or
        $SharedModule.Split('/') -contains '.' -or $SourceModule.Split('/') -contains '.') {
        throw 'Shared source scope requires two distinct modules'
    }
    $sdk = Get-Content -LiteralPath (Join-Path $ProjectRoot '.modporter/source-sdk/classpath-current.json') -Raw | ConvertFrom-Json
    foreach ($name in @($SourceModule, $SharedModule)) {
        $root = Get-CandidateModuleRoot $ProjectRoot $name
        $prefix = [IO.Path]::GetFullPath((Join-Path $root 'src/main/java')) + [IO.Path]::DirectorySeparatorChar
        if (!@($sdk.mainCompileSources | Where-Object {
            [IO.Path]::GetFullPath($_).StartsWith($prefix, [StringComparison]::Ordinal) -and (Test-Path -LiteralPath $_ -PathType Leaf)
        }).Count) { throw "No main compile source from pinned project $name" }
    }
    $sharedBuild = Join-Path $ProjectRoot "$SharedModule/build.gradle"
    if (!(Select-String -LiteralPath $sharedBuild -Pattern '^// modporter-shared-compile-inputs-v1$' -CaseSensitive -Quiet)) {
        throw "Unverified shared compile inputs for $SharedModule"
    }
    $main = ':' + $SourceModule.Replace('/', ':')
    $shared = ':' + $SharedModule.Replace('/', ':')
    return @{
        options = @('--configure-on-demand')
        build = @("${shared}:build", "${main}:build", "${main}:modporterRouteArchive")
        assemble = @("${shared}:assemble", "${main}:assemble")
    }
}

# The archive the mod project's build ships, from its route-archive.init.gradle record (modporter.route-archive.v1):
# the record must name that Gradle project and an archive in its build/libs whose bytes are unchanged. It also returns
# the source-format lint tasks the build disabled (path and type; the acceptance verifier re-checks both).
function Get-CandidateArchive([string]$ExportPath, [string]$ModuleRoot, [string]$GradleProjectPath) {
    if (-not (Test-Path -LiteralPath $ExportPath -PathType Leaf)) { throw "The candidate build wrote no archive record: $ExportPath" }
    $record = Get-Content -Raw -LiteralPath $ExportPath | ConvertFrom-Json
    if ([string]$record.schema -cne 'modporter.route-archive.v1' -or [string]$record.project -cne $GradleProjectPath) {
        throw "Archive record schema or project differs: $($record.schema) $($record.project)"
    }
    if ([IO.Path]::GetFullPath([string]$record.projectDir) -ne [IO.Path]::GetFullPath($ModuleRoot)) {
        throw "Archive record names another project directory: $($record.projectDir)"
    }
    $archive = [IO.Path]::GetFullPath([string]$record.archive.path)
    $libs = [IO.Path]::GetFullPath((Join-Path $ModuleRoot 'build\libs'))
    if ([IO.Path]::GetDirectoryName($archive) -ne $libs -or -not (Test-Path -LiteralPath $archive -PathType Leaf)) {
        throw "Recorded archive is not a file in the mod project's build/libs: $archive"
    }
    if ((Get-Sha256 $archive) -cne [string]$record.archive.sha256) { throw "Archive changed after the build recorded it: $archive" }
    if ($null -eq $record.PSObject.Properties['excludedLintTasks']) { throw 'Archive record does not list the excluded lint tasks' }
    $inherited = @(if ($null -ne $record.PSObject.Properties['inheritedExcludedTasks']) {
        $record.inheritedExcludedTasks | ForEach-Object { [ordered]@{ path = [string]$_.path; type = [string]$_.type } }
    })
    return [ordered]@{ path = $archive; task = [string]$record.archiveTask
        excludedLintTasks = @($record.excludedLintTasks | ForEach-Object { [ordered]@{ path = [string]$_.path; type = [string]$_.type } })
        inheritedExcludedTasks = $inherited }
}
