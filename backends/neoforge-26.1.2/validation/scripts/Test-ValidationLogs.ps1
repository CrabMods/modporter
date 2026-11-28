[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('client', 'server', 'gametest')]
    [string]$Lane,

    [Parameter(Mandatory = $true)]
    [string]$LogPath,

    [Parameter(Mandatory = $true)]
    [string]$HarnessReceiptPath,

    [Parameter(Mandatory = $true)]
    [string]$OutputPath,

    # Upstream GameTest mode: the tests derived from the original source that the native report must hold.
    [string]$ExpectedGameTestsPath = '',

    # Client lane with a proven-empty expected-content manifest: the final scenario asserts zero items.
    [switch]$NoItemRegistrations,

    # Folder of the accepted 1.21.1 client logs: a used missing-texture condition's baseline WARN is re-read there.
    [string]$BaselineLogRoot = '',

    # The lane's own game log (logs/latest.log of its runtime directory, copied into the evidence): the full-logger
    # form that an inherited 1.21.1 resource condition compares verbatim with its 1.21.1 baseline log.
    [string]$GameLogPath = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Write-JsonAtomic([string]$PathValue, [object]$Value) {
    if (Test-Path -LiteralPath $PathValue) {
        throw "Immutable log-audit receipt already exists: $PathValue"
    }
    $parent = Split-Path -Parent $PathValue
    New-Item -ItemType Directory -Path $parent -Force | Out-Null
    $temporary = "$PathValue.$([guid]::NewGuid().ToString('N')).tmp"
    try {
        $Value | ConvertTo-Json -Depth 20 |
            Set-Content -LiteralPath $temporary -Encoding utf8
        [IO.File]::Move($temporary, $PathValue, $false)
    } finally {
        if (Test-Path -LiteralPath $temporary) {
            Remove-Item -LiteralPath $temporary -Force
        }
    }
}

function Test-KnownCondition([string]$Line, [object]$Condition) {
    $value = [string]$Condition.value
    switch ([string]$Condition.matchKind) {
        'suffix' {
            return $Line.EndsWith(
                $value, [StringComparison]::Ordinal)
        }
        'regex' {
            return [Text.RegularExpressions.Regex]::IsMatch(
                $Line,
                $value,
                [Text.RegularExpressions.RegexOptions]::CultureInvariant
            )
        }
        # Matched per (model, texture) pair of a multi-line ModelManager WARN, never against a single line.
        'missingTextures' { return $false }
        default {
            throw "Unsupported known-condition matchKind '$($Condition.matchKind)' for '$($Condition.id)'"
        }
    }
}

# Inherited 1.21.1 resource defect (rule modporter.inherited-1211-resource-defect.v1). A runtime line that the candidate's
# own resources produce exactly as the 1.21.1 input's identical resources do in the 1.21.1 baseline run. It passes, at
# WARN or ERROR level, only when all of these hold for the audited run:
#   1. the lane's game log holds the line verbatim (timestamp stripped) as `gameLogText`, at least as often as the console
#      log matched the condition, and the pinned 1.21.1 baseline game log (sha256) holds it verbatim at its pinned line,
#      at least as often;
#   2. the loaded target JAR (harness receipt: path, sha256, mod id) holds every pinned resource entry with its pinned
#      sha256, which is the sha256 of the 1.21.1 input file (re-hashed now);
#   3. no pinned absent entry exists in that JAR, and no assets/*/lang/*.json entry of it defines a pinned absent key,
#      whose pinned lang entries keep their sha256.
$InheritedRule = 'modporter.inherited-1211-resource-defect.v1'
$Sha256Pattern = '^[0-9a-f]{64}$'
$TimestampPattern = '^\[[^\[\]]*\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?\] '

function Get-VerbatimLine([string]$Line) {
    return [Text.RegularExpressions.Regex]::Replace($Line, $TimestampPattern, '')
}

# `[thread/LEVEL] [logger/marker]: message` of a log line (with its timestamp when $Stamped). The console and the game
# log render the logger differently; thread, level and message are the same log event's.
function Get-LogLineParts([string]$Line, [bool]$Stamped) {
    $pattern = if ($Stamped) { '^\[[^\[\]]*\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?\] \[([^\]/]+)/([A-Z]+)\] \[[^\]]*\]: (.*)$' }
        else { '^\[([^\]/]+)/([A-Z]+)\] \[[^\]]*\]: (.*)$' }
    $match = [Text.RegularExpressions.Regex]::Match($Line, $pattern)
    if (-not $match.Success) { return $null }
    return @{ thread = $match.Groups[1].Value; level = $match.Groups[2].Value; message = $match.Groups[3].Value }
}

# A 1.21.1 baseline line in its verbatim form, with a pinned platform thread rename applied to its thread column only (a
# vanilla 26.1.2 change of the thread that runs the same code, such as the resource-reload executor's name).
function Get-BaselineVerbatim([object]$Baseline, [string]$Line) {
    $verbatim = Get-VerbatimLine $Line
    if ($Baseline.PSObject.Properties.Name -contains 'platformThreadRename') {
        $from = "[$([string]$Baseline.platformThreadRename.from)/"
        if ($verbatim.StartsWith($from, [StringComparison]::Ordinal)) {
            $verbatim = "[$([string]$Baseline.platformThreadRename.to)/" + $verbatim.Substring($from.Length)
        }
    }
    return $verbatim
}

function Get-FileSha256([string]$PathValue) {
    return (Get-FileHash -Algorithm SHA256 -LiteralPath $PathValue).Hash.ToLowerInvariant()
}

function Get-EntrySha256([IO.Compression.ZipArchiveEntry]$Entry) {
    $stream = $Entry.Open()
    try { return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($stream)).ToLowerInvariant() }
    finally { $stream.Dispose() }
}

function Read-StrictLines([string]$PathValue) {
    $decoder = [Text.UTF8Encoding]::new($false, $true)
    return @($decoder.GetString([IO.File]::ReadAllBytes($PathValue)) -split '\r?\n')
}

function Assert-InheritedResourceSchema([object]$Condition) {
    $id = [string]$Condition.id
    $inherited = $Condition.inheritedResource
    $names = @($inherited.PSObject.Properties.Name | Sort-Object)
    $expected = @('absentEntries', 'absentKeys', 'baseline1211', 'gameLogText', 'level', 'modId', 'resources', 'rule')
    if (($names -join ',') -cne ($expected -join ',') -or [string]$inherited.rule -cne $InheritedRule -or
            [string]$inherited.level -cnotin @('WARN', 'ERROR') -or
            [string]$inherited.modId -cnotmatch '^[a-z][a-z0-9_]{1,63}$' -or
            $Condition.PSObject.Properties.Name -notcontains 'reportNote' -or
            [string]::IsNullOrWhiteSpace([string]$Condition.reportNote)) {
        throw "Known log condition '$id': an inherited resource condition is {$($expected -join ', ')} under rule $InheritedRule with a reportNote"
    }
    $text = [string]$inherited.gameLogText
    $parts = Get-LogLineParts $text $false
    if ([string]$Condition.matchKind -cne 'suffix' -or $null -eq $parts -or $parts.level -cne [string]$inherited.level -or
            -not ([string]$Condition.value).EndsWith("]: $($parts.message)", [StringComparison]::Ordinal)) {
        throw "Known log condition '$id': an inherited resource condition is a suffix condition and gameLogText a timestamp-free $($inherited.level) game-log line with its message"
    }
    $baseline = $inherited.baseline1211
    $baselineNames = (@($baseline.PSObject.Properties.Name | Sort-Object)) -join ','
    if ($baselineNames -ceq 'line,log,logSha256,platformThreadRename,session,text') {
        $rename = $baseline.platformThreadRename
        $baselineParts = Get-LogLineParts (Get-VerbatimLine ([string]$baseline.text)) $false
        if (((@($rename.PSObject.Properties.Name | Sort-Object)) -join ',') -cne 'evidence,from,note,to' -or
                $null -eq $baselineParts -or [string]$rename.from -cne $baselineParts.thread -or [string]$rename.to -cne $parts.thread -or
                [string]$rename.from -ceq [string]$rename.to -or [string]$rename.evidence.sha256 -cnotmatch $Sha256Pattern -or
                [string]::IsNullOrWhiteSpace([string]$rename.evidence.path) -or [string]::IsNullOrWhiteSpace([string]$rename.note)) {
            throw "Known log condition '$id': platformThreadRename is {from, to, evidence {path, sha256}, note} from the baseline thread to the game-log thread"
        }
    } elseif ($baselineNames -cne 'line,log,logSha256,session,text') {
        throw "Known log condition '$id': baseline1211 is {log, logSha256, line, text, session} (optionally platformThreadRename)"
    }
    if ([string]$baseline.logSha256 -cnotmatch $Sha256Pattern -or [int]$baseline.line -lt 1 -or
            (Get-BaselineVerbatim $baseline ([string]$baseline.text)) -cne $text -or
            [string]$baseline.session.sha256 -cnotmatch $Sha256Pattern -or [string]::IsNullOrWhiteSpace([string]$baseline.session.path)) {
        throw "Known log condition '$id': baseline1211 is {log, logSha256, line, text, session} with the gameLogText verbatim"
    }
    if (@($inherited.resources).Count -eq 0) {
        throw "Known log condition '$id': an inherited resource condition names the resources that produce the line"
    }
    foreach ($resource in @($inherited.resources)) {
        if ([string]$resource.entry -cnotmatch '^(?:assets|data)/[a-z0-9_.-]+/\S+$' -or [string]$resource.sha256 -cnotmatch $Sha256Pattern -or
                [string]$resource.input.sha256 -cne [string]$resource.sha256 -or [string]::IsNullOrWhiteSpace([string]$resource.input.path)) {
            throw "Known log condition '$id': each resource is {entry, sha256, input {path, sha256}} with the input's own sha256"
        }
    }
    foreach ($entry in @($inherited.absentEntries)) {
        if ([string]$entry -cnotmatch '^(?:assets|data)/[a-z0-9_.-]+/\S+$') { throw "Known log condition '$id': invalid absent entry '$entry'" }
    }
    foreach ($absent in @($inherited.absentKeys)) {
        if ([string]::IsNullOrWhiteSpace([string]$absent.key) -or @($absent.langEntries).Count -eq 0 -or
                @($absent.langEntries | Where-Object { [string]$_.entry -cnotmatch '^assets/[a-z0-9_.-]+/lang/[^/]+\.json$' -or
                    [string]$_.sha256 -cnotmatch $Sha256Pattern }).Count -ne 0) {
            throw "Known log condition '$id': each absent key is {key, langEntries [{entry, sha256}]}"
        }
    }
}

# Re-derives an inherited resource condition for this run. Returns the reasons it does not hold (none: allowed) and the
# evidence of the allowed line.
function Test-InheritedResource([object]$Condition, [string[]]$ConsoleLines) {
    $inherited = $Condition.inheritedResource
    $reasons = [Collections.Generic.List[string]]::new()
    $text = [string]$inherited.gameLogText
    $ConsoleCount = $ConsoleLines.Count
    $expectedParts = Get-LogLineParts $text $false
    foreach ($consoleLine in $ConsoleLines) {
        $parts = Get-LogLineParts $consoleLine $true
        if ($null -eq $parts -or $parts.thread -cne $expectedParts.thread -or $parts.level -cne $expectedParts.level -or
                $parts.message -cne $expectedParts.message) {
            $reasons.Add("the console line is not the game-log line's event (thread, level and message): $consoleLine")
        }
    }
    $gameLines = @()
    if ([string]::IsNullOrWhiteSpace($GameLogPath) -or -not (Test-Path -LiteralPath $GameLogPath -PathType Leaf)) {
        $reasons.Add('the lane has no game log to compare with the 1.21.1 baseline')
    } else {
        $gameLines = @(for ($i = 0; $i -lt $script:gameLog.Count; $i++) { if ((Get-VerbatimLine $script:gameLog[$i]) -ceq $text) { $i + 1 } })
        if ($gameLines.Count -lt $ConsoleCount) {
            $reasons.Add("the game log holds the line $($gameLines.Count) times verbatim, the console $ConsoleCount times")
        }
    }
    $baseline = $inherited.baseline1211
    $baselineLines = @()
    $pinnedEvidence = @(@{ path = [string]$baseline.log; sha256 = [string]$baseline.logSha256 },
                        @{ path = [string]$baseline.session.path; sha256 = [string]$baseline.session.sha256 })
    if ($baseline.PSObject.Properties.Name -contains 'platformThreadRename') {
        $pinnedEvidence += @{ path = [string]$baseline.platformThreadRename.evidence.path; sha256 = [string]$baseline.platformThreadRename.evidence.sha256 }
    }
    foreach ($pinned in $pinnedEvidence) {
        if (-not (Test-Path -LiteralPath $pinned.path -PathType Leaf) -or (Get-FileSha256 $pinned.path) -cne $pinned.sha256) {
            $reasons.Add("the 1.21.1 baseline evidence $($pinned.path) is missing or changed")
        }
    }
    if ($reasons.Count -eq 0 -or (Test-Path -LiteralPath ([string]$baseline.log) -PathType Leaf)) {
        $baselineLog = Read-StrictLines ([string]$baseline.log)
        $baselineLines = @(for ($i = 0; $i -lt $baselineLog.Count; $i++) { if ((Get-BaselineVerbatim $baseline $baselineLog[$i]) -ceq $text) { $i + 1 } })
        if ([int]$baseline.line -gt $baselineLog.Count -or $baselineLog[[int]$baseline.line - 1] -cne [string]$baseline.text) {
            $reasons.Add('the pinned 1.21.1 baseline line is not at its pinned position')
        } elseif ($baselineLines.Count -lt [Math]::Max($ConsoleCount, $gameLines.Count)) {
            $reasons.Add("the run logged the line $([Math]::Max($ConsoleCount, $gameLines.Count)) times, the 1.21.1 baseline $($baselineLines.Count) times")
        }
    }
    $target = $script:harnessTarget
    $loadedJarOrigin = 'target'
    if ($null -ne $target -and [string]$target.modId -cne [string]$inherited.modId) {
        $inventory = if ($target.PSObject.Properties.Name -contains 'runtimeModJarInventory') { @($target.runtimeModJarInventory) } else { @() }
        $matches = @($inventory | Where-Object { [string]$_.modId -ceq [string]$inherited.modId })
        $target = $null
        if ($matches.Count -eq 1 -and $matches[0].regularJar -eq $true) {
            $target = [pscustomobject]@{ modId = [string]$matches[0].modId; loadedJarPath = [string]$matches[0].path; jarSha256 = [string]$matches[0].sha256 }
        }
        $loadedJarOrigin = 'runtimeModJarInventory'
    }
    $checkedResources = @()
    $checkedLang = @()
    if ($null -eq $target -or [string]$target.modId -cne [string]$inherited.modId -or
            [string]::IsNullOrWhiteSpace([string]$target.loadedJarPath) -or
            -not (Test-Path -LiteralPath ([string]$target.loadedJarPath) -PathType Leaf) -or
            (Get-FileSha256 ([string]$target.loadedJarPath)) -cne [string]$target.jarSha256) {
        $reasons.Add("the harness receipt does not bind the loaded $($inherited.modId) JAR")
    } else {
        $archive = [IO.Compression.ZipFile]::OpenRead([string]$target.loadedJarPath)
        try {
            if ($loadedJarOrigin -ceq 'runtimeModJarInventory') {
                # A dependency cannot authorize an inherited line for an overlay shipped by the target or another JAR.
                foreach ($other in @($script:harnessTarget.runtimeModJarInventory | Where-Object { $_.regularJar -eq $true })) {
                    if ([string]$other.path -ceq [string]$target.loadedJarPath) { continue }
                    if (-not (Test-Path -LiteralPath ([string]$other.path) -PathType Leaf) -or
                            (Get-FileSha256 ([string]$other.path)) -cne [string]$other.sha256) {
                        $reasons.Add("a loaded JAR in the dependency inventory is missing or changed: $($other.modId)")
                        continue
                    }
                    $otherArchive = [IO.Compression.ZipFile]::OpenRead([string]$other.path)
                    try {
                        foreach ($resource in @($inherited.resources)) {
                            if ($null -ne $otherArchive.GetEntry([string]$resource.entry)) {
                                $reasons.Add("the inherited resource $($resource.entry) is also provided by another loaded JAR: $($other.modId)")
                            }
                        }
                    } finally { $otherArchive.Dispose() }
                }
            }
            foreach ($resource in @($inherited.resources)) {
                if (-not (Test-Path -LiteralPath ([string]$resource.input.path) -PathType Leaf) -or
                        (Get-FileSha256 ([string]$resource.input.path)) -cne [string]$resource.input.sha256) {
                    $reasons.Add("the 1.21.1 input resource $($resource.input.path) is missing or changed")
                }
                $entry = $archive.GetEntry([string]$resource.entry)
                $actual = if ($null -eq $entry) { $null } else { Get-EntrySha256 $entry }
                if ($actual -cne [string]$resource.sha256) {
                    $reasons.Add("the target JAR entry $($resource.entry) is not the 1.21.1 input resource (sha256 $actual)")
                }
                $checkedResources += [ordered]@{ entry = [string]$resource.entry; sha256 = $actual
                    input = [ordered]@{ path = [IO.Path]::GetFullPath([string]$resource.input.path); sha256 = [string]$resource.input.sha256 } }
            }
            foreach ($absent in @($inherited.absentEntries)) {
                if ($null -ne $archive.GetEntry([string]$absent)) { $reasons.Add("the target JAR holds $absent") }
            }
            $langEntries = @($archive.Entries | Where-Object { $_.FullName -cmatch '^assets/[^/]+/lang/[^/]+\.json$' })
            foreach ($absent in @($inherited.absentKeys)) {
                foreach ($pinned in @($absent.langEntries)) {
                    $entry = $archive.GetEntry([string]$pinned.entry)
                    if ($null -eq $entry -or (Get-EntrySha256 $entry) -cne [string]$pinned.sha256) {
                        $reasons.Add("the target JAR lang entry $($pinned.entry) is missing or changed")
                    }
                }
                foreach ($entry in $langEntries) {
                    $reader = [IO.StreamReader]::new($entry.Open(), [Text.UTF8Encoding]::new($false, $true))
                    try { $json = $reader.ReadToEnd() } finally { $reader.Dispose() }
                    try { $table = $json | ConvertFrom-Json -AsHashtable } catch { $table = $null }
                    if ($null -eq $table) { $reasons.Add("the target JAR lang entry $($entry.FullName) does not parse"); continue }
                    if ($table.ContainsKey([string]$absent.key)) { $reasons.Add("the target JAR lang entry $($entry.FullName) defines $($absent.key)") }
                }
                $checkedLang += [ordered]@{ key = [string]$absent.key; langEntriesScanned = @($langEntries | ForEach-Object { $_.FullName }) }
            }
        } finally { $archive.Dispose() }
    }
    $evidence = [ordered]@{
        kind = 'inherited-1211-resource-defect'
        rule = $InheritedRule
        baselineLog = [ordered]@{ path = [IO.Path]::GetFullPath([string]$baseline.log); sha256 = [string]$baseline.logSha256 }
        baselineLines = @($baselineLines)
        platformThreadRename = if ($baseline.PSObject.Properties.Name -contains 'platformThreadRename') {
            [ordered]@{ from = [string]$baseline.platformThreadRename.from; to = [string]$baseline.platformThreadRename.to
                evidence = [ordered]@{ path = [IO.Path]::GetFullPath([string]$baseline.platformThreadRename.evidence.path)
                    sha256 = [string]$baseline.platformThreadRename.evidence.sha256 }
                note = [string]$baseline.platformThreadRename.note }
        } else { $null }
        gameLogLines = @($gameLines)
        targetModId = [string]$inherited.modId
        targetJarSha256 = if ($null -eq $target) { $null } else { [string]$target.jarSha256 }
        loadedJarOrigin = $loadedJarOrigin
        loadedJar = if ($null -ne $target -and (Test-Path -LiteralPath ([string]$target.loadedJarPath) -PathType Leaf)) {
            [ordered]@{ path = [IO.Path]::GetFullPath([string]$target.loadedJarPath); sha256 = [string]$target.jarSha256 }
        } else { $null }
        resources = @($checkedResources)
        absentEntries = @($inherited.absentEntries)
        absentKeys = @($checkedLang)
        note = [string]$Condition.reportNote
    }
    return @{ reasons = @($reasons); evidence = $evidence }
}

$projectRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$conditionsPath = Join-Path $projectRoot 'config\known-log-conditions.json'
if (Test-Path -LiteralPath $OutputPath) {
    throw "Immutable log-audit receipt already exists: $OutputPath"
}
if (-not (Test-Path -LiteralPath $LogPath -PathType Leaf)) {
    throw "Runtime log is missing: $LogPath"
}

$strictUtf8 = [Text.UTF8Encoding]::new($false, $true)
try {
    $text = $strictUtf8.GetString([IO.File]::ReadAllBytes($LogPath))
} catch {
    throw "Runtime log is not strict UTF-8: $($_.Exception.Message)"
}
$lines = $text -split '\r?\n'
$policy = Get-Content -Raw -LiteralPath $conditionsPath |
    ConvertFrom-Json
# Schema 3 adds the datagen lane: its conditions are development-dependency attributions (devDependency) that the
# route runner's data-run audit applies (datagen_log_audit.py checks them in full). They never apply to a runtime lane.
if ([int]$policy.schemaVersion -ne 3) {
    throw "Unsupported known-log-conditions schema: $($policy.schemaVersion)"
}
if ([string]$policy.context.minecraftVersion -ne '26.1.2' -or
        [string]$policy.context.neoForgeVersion -ne '26.1.2.126') {
    throw 'Known log conditions are not pinned to Minecraft 26.1.2 and NeoForge 26.1.2.126'
}
$conditions = @($policy.conditions)
$conditionIds = @{}
foreach ($condition in $conditions) {
    $id = [string]$condition.id
    if ([string]::IsNullOrWhiteSpace($id) -or
            $conditionIds.ContainsKey($id)) {
        throw "Blank or duplicate known log condition id: '$id'"
    }
    $conditionIds[$id] = $true
    if ([string]$condition.matchKind -eq 'missingTextures') {
        # 26.1.2 ModelManager logs one WARN per model with one indented line per missing sprite (ModelManager.java:315-321);
        # 1.21.1 logged one per block state variant or item model with atlas:sprite lines (1.21.1 ModelManager.java:213-222).
        # A pair is allowed only when the accepted 1.21.1 client log has the same texture missing (lead decision, client round 13).
        $baseline = $condition.baseline
        $textures = @($condition.textures)
        if (@($condition.lanes) -join ',' -ne 'client' -or $null -eq $baseline -or $textures.Count -eq 0 -or
                [string]::IsNullOrWhiteSpace([string]$baseline.log) -or [string]$baseline.sha256 -notmatch '^[0-9a-f]{64}$' -or
                [int]$baseline.line -lt 1 -or [string]::IsNullOrWhiteSpace([string]$baseline.model) -or @($baseline.textures).Count -eq 0) {
            throw "Incomplete missing-texture condition: '$id' (client lane only, textures, and the 1.21.1 baseline log, sha256, line, model and textures)"
        }
        foreach ($texture in $textures) {
            if ([string]::IsNullOrWhiteSpace([string]$texture) -or
                    @(@($baseline.textures) | Where-Object { ([string]$_).EndsWith(":$texture", [StringComparison]::Ordinal) }).Count -eq 0) {
                throw "Missing-texture condition '$id': texture '$texture' is not missing in its 1.21.1 baseline WARN"
            }
        }
    }
    if ([string]$condition.matchKind -notin @('suffix', 'regex', 'missingTextures') -or
            [string]::IsNullOrWhiteSpace([string]$condition.value) -or
            [string]::IsNullOrWhiteSpace(
                [string]$condition.provenance)) {
        throw "Incomplete known log condition: '$id'"
    }
    foreach ($conditionLane in @($condition.lanes)) {
        if ([string]$conditionLane -notin @('client', 'server', 'gametest', 'datagen')) {
            throw "Invalid lane '$conditionLane' in known log condition '$id'"
        }
    }
    $hasDevDependency = $condition.PSObject.Properties.Name -contains 'devDependency'
    if (@($condition.lanes) -contains 'datagen') {
        if (@($condition.lanes).Count -ne 1 -or -not $hasDevDependency) {
            throw "Known log condition '$id': a datagen condition applies to the datagen lane alone and needs a devDependency attribution"
        }
    } elseif ($hasDevDependency) {
        throw "Known log condition '$id': devDependency attributions are datagen-only"
    }
    if ($condition.PSObject.Properties.Name -contains 'inheritedResource') {
        if (@($condition.lanes) -contains 'datagen') {
            throw "Known log condition '$id': inherited resource conditions apply to runtime lanes"
        }
        Assert-InheritedResourceSchema $condition
    }
}

$fatalPatterns = @(
    '\[[^\]]*/(?:ERROR|FATAL)\]',
    '^\s*(?:ERROR|FATAL)\s',
    '---- Minecraft Crash Report ----',
    'Crash report saved',
    'Failed to start (?:the )?Minecraft server',
    'ModLoadingException',
    'Mod loading has failed',
    'has failed to load correctly',
    'encountered an error while dispatching',
    'Exception caught during firing event',
    '\[ExactJarValidation\] FAIL'
)
$warningPatterns = @(
    '\[[^\]]*/WARN\]',
    '^WARN\s'
)

$expectedUpstream = $null
if (-not [string]::IsNullOrWhiteSpace($ExpectedGameTestsPath)) {
    if ($Lane -ne 'gametest') {
        throw 'Expected upstream GameTests apply only to the gametest lane'
    }
    $expectedUpstream = Get-Content -Raw -LiteralPath $ExpectedGameTestsPath | ConvertFrom-Json
    if ([bool]$expectedUpstream.refused -or @($expectedUpstream.tests).Count -eq 0) {
        throw "Expected upstream GameTests are refused or empty: $ExpectedGameTestsPath"
    }
}

$findings = [Collections.Generic.List[object]]::new()
$allowed = [Collections.Generic.List[object]]::new()
$missingTexturesWarn = '\[[^\]]*/WARN\] \[minecraft/ModelManager\]: Missing textures in model (.+):$'
# The 1.21.1 baseline WARN of a missing-texture condition, re-read from the accepted 1.21.1 client log (null: verified).
function Test-MissingTextureBaseline([object]$Condition) {
    $baseline = $Condition.baseline
    if ([string]::IsNullOrWhiteSpace($BaselineLogRoot)) {
        return "no -BaselineLogRoot to re-read the 1.21.1 baseline $($baseline.log):$($baseline.line)"
    }
    $path = Join-Path $BaselineLogRoot ([string]$baseline.log)
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return "1.21.1 baseline log $path is missing" }
    if ((Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() -ne [string]$baseline.sha256) {
        return "1.21.1 baseline log $path is not sha256 $($baseline.sha256)"
    }
    $baselineLines = [IO.File]::ReadAllLines($path)
    $at = [int]$baseline.line - 1
    if ($at -ge $baselineLines.Count -or -not $baselineLines[$at].EndsWith("]: Missing textures in model $($baseline.model):", [StringComparison]::Ordinal)) {
        return "1.21.1 baseline $($baseline.log):$($baseline.line) is not the missing-texture WARN of $($baseline.model)"
    }
    $listed = [Collections.Generic.List[string]]::new()
    for ($next = $at + 1; $next -lt $baselineLines.Count -and $baselineLines[$next].StartsWith('    '); $next++) { $listed.Add($baselineLines[$next].Trim()) }
    foreach ($texture in @($baseline.textures)) {
        if (-not $listed.Contains([string]$texture)) { return "1.21.1 baseline $($baseline.log):$($baseline.line) does not list $texture" }
    }
    return $null
}
$script:gameLog = @()
if (-not [string]::IsNullOrWhiteSpace($GameLogPath)) {
    if (-not (Test-Path -LiteralPath $GameLogPath -PathType Leaf)) { throw "Game log is missing: $GameLogPath" }
    $script:gameLog = Read-StrictLines $GameLogPath
}
$script:harnessTarget = $null
if (Test-Path -LiteralPath $HarnessReceiptPath -PathType Leaf) {
    $harnessDocument = Get-Content -Raw -LiteralPath $HarnessReceiptPath | ConvertFrom-Json
    if ($harnessDocument.PSObject.Properties.Name -contains 'target') { $script:harnessTarget = $harnessDocument.target }
}

$classified = [Collections.Generic.List[object]]::new()
for ($index = 0; $index -lt $lines.Count; $index++) {
    $line = $lines[$index]
    $isFatal = @($fatalPatterns | Where-Object { $line -match $_ }).Count -gt 0
    $isWarning = @($warningPatterns | Where-Object { $line -match $_ }).Count -gt 0
    if (-not $isFatal -and -not $isWarning) {
        continue
    }
    $missing = [Text.RegularExpressions.Regex]::Match($line, $missingTexturesWarn)
    if ($missing.Success -and -not $isFatal) {
        # One (model, texture) pair per indented line; each needs a condition naming both, backed by the same 1.21.1 texture.
        $model = $missing.Groups[1].Value
        $next = $index + 1
        if ($next -ge $lines.Count -or -not $lines[$next].StartsWith('    ')) {
            $findings.Add([ordered]@{ line = $index + 1; severity = 'warning'; text = "$($line.Trim()) (no texture lines)" })
            continue
        }
        for (; $next -lt $lines.Count -and $lines[$next].StartsWith('    '); $next++) {
            $texture = $lines[$next].Trim()
            $pair = $conditions | Where-Object {
                @($_.lanes) -contains $Lane -and [string]$_.matchKind -eq 'missingTextures' -and
                [string]$_.value -eq $model -and @($_.textures) -contains $texture
            } | Select-Object -First 1
            $unverified = if ($null -ne $pair) { Test-MissingTextureBaseline $pair } else { 'no missing-texture condition names this pair' }
            if ($null -eq $unverified) {
                $allowed.Add([ordered]@{ line = $next + 1; conditionId = [string]$pair.id; text = "$model -> $texture" })
            } else {
                $findings.Add([ordered]@{ line = $next + 1; severity = 'warning'; text = "Missing textures in model $model`: $texture ($unverified)" })
            }
        }
        $index = $next - 1
        continue
    }

    $matchingCondition = $conditions | Where-Object {
        @($_.lanes) -contains $Lane -and
        (Test-KnownCondition $line $_)
    } | Select-Object -First 1
    $classified.Add(@{ index = $index; line = $line; fatal = $isFatal; condition = $matchingCondition })
}
# An inherited resource condition is re-derived once per run over all console lines it matched. Only its ERROR level
# can pass a fatal line, and only when no other fatal pattern (crash, loading failure) matches the line.
$inheritedResults = @{}
foreach ($entry in $classified) {
    $condition = $entry.condition
    if ($null -ne $condition -and $condition.PSObject.Properties.Name -contains 'inheritedResource' -and
            -not $inheritedResults.ContainsKey([string]$condition.id)) {
        $consoleLines = @($classified | Where-Object { $null -ne $_.condition -and [string]$_.condition.id -ceq [string]$condition.id } |
            ForEach-Object { $_.line })
        $inheritedResults[[string]$condition.id] = Test-InheritedResource $condition $consoleLines
    }
}

foreach ($entry in $classified) {
    $line = $entry.line
    $condition = $entry.condition
    $refused = @()
    $extra = [ordered]@{}
    $allowable = $null -ne $condition -and -not $entry.fatal
    if ($null -ne $condition -and $condition.PSObject.Properties.Name -contains 'inheritedResource') {
        $result = $inheritedResults[[string]$condition.id]
        $parts = Get-LogLineParts $line $true
        $otherFatal = @($fatalPatterns | Select-Object -Skip 1 | Where-Object { $line -match $_ }).Count -gt 0
        $levelOk = $null -ne $parts -and $parts.level -ceq [string]$condition.inheritedResource.level -and
            (-not $entry.fatal -or ($parts.level -ceq 'ERROR' -and -not $otherFatal))
        $refused = @($result.reasons) + @(if (-not $levelOk) { 'the line is not at the condition''s pinned level, or matches another fatal pattern' })
        $allowable = $refused.Count -eq 0
        if ($allowable) { $extra.evidence = $result.evidence }
    } elseif ($allowable -and $condition.PSObject.Properties.Name -contains 'reportNote') {
        $extra.note = [string]$condition.reportNote
    }
    if ($allowable) {
        $allowed.Add([ordered]@{
            line = $entry.index + 1
            conditionId = [string]$condition.id
            text = $line.Trim()
        } + $extra)
    } else {
        $finding = [ordered]@{
            line = $entry.index + 1
            severity = if ($entry.fatal) { 'fatal' } else { 'warning' }
            text = $line.Trim()
        }
        if ($refused.Count -gt 0) {
            $finding.conditionId = [string]$condition.id
            $finding.refusedBecause = @($refused)
        }
        $findings.Add($finding)
    }
}
# In log order: missing-texture pairs were recorded during the first pass, every other line during the second.
$findings = [Collections.Generic.List[object]]::new([object[]]@($findings | Sort-Object -Stable { [int]$_.line }))
$allowed = [Collections.Generic.List[object]]::new([object[]]@($allowed | Sort-Object -Stable { [int]$_.line }))

$requiredMarkers = if ($Lane -eq 'client') {
    @(
        '[ExactJarValidation] PASS target-jar-origin'
        '[ExactJarValidation] PASS client-world-ready'
        '[ExactJarValidation] PASS creative-inventory-rendered'
        $(if ($NoItemRegistrations) {
            '[ExactJarValidation] PASS target-namespace-registers-no-items'
        } else {
            '[ExactJarValidation] PASS mod-creative-tabs-all-rows-rendered'
        })
        '[ExactJarValidation] client receipt sealed'
    )
} elseif ($Lane -eq 'gametest' -and $null -ne $expectedUpstream) {
    @(
        '[ExactJarValidation] PASS target-jar-origin'
        '[ExactJarValidation] PASS native-gametest-upstream'
        '[ExactJarValidation] gametest receipt sealed'
        "All $(@($expectedUpstream.tests).Count) required tests passed :)"
        'Game test server shutting down'
    )
} elseif ($Lane -eq 'gametest') {
    @(
        '[ExactJarValidation] PASS target-jar-origin'
        '[ExactJarValidation] PASS native-gametest-smoke'
        '[ExactJarValidation] gametest receipt sealed'
        'All 1 required tests passed :)'
        'Game test server shutting down'
    )
} else {
    @(
        '[ExactJarValidation] PASS target-jar-origin'
        '[ExactJarValidation] dedicated server ready tick'
        '[ExactJarValidation] PASS dedicated-server-ready-save-stop'
        '[ExactJarValidation] server receipt sealed'
    )
}
foreach ($marker in $requiredMarkers) {
    if (-not $text.Contains($marker)) {
        $findings.Add([ordered]@{
            line = 0
            severity = 'missing-marker'
            text = $marker
        })
    }
}

if (-not (Test-Path -LiteralPath $HarnessReceiptPath -PathType Leaf)) {
    $findings.Add([ordered]@{
        line = 0
        severity = 'missing-receipt'
        text = $HarnessReceiptPath
    })
} else {
    $receipt = Get-Content -Raw -LiteralPath $HarnessReceiptPath |
        ConvertFrom-Json
    if (-not [bool]$receipt.allScenariosPassed) {
        $findings.Add([ordered]@{
            line = 0
            severity = 'receipt'
            text = 'allScenariosPassed is false'
        })
    }
    if (@($receipt.requestedScenarios).Count -ne
            @($receipt.observedScenarios).Count -or
            (@($receipt.requestedScenarios) -join "`n") -ne
            (@($receipt.observedScenarios) -join "`n")) {
        $findings.Add([ordered]@{
            line = 0
            severity = 'receipt'
            text = 'requestedScenarios and observedScenarios differ'
        })
    }
}

$nativeTestReport = $null
if ($Lane -eq 'gametest') {
    $reportPath = Join-Path (Split-Path -Parent $HarnessReceiptPath) 'gametest-results.xml'
    try {
        # Native JUnit output is independent of the harness's succeed observation.
        $xmlSettings = [Xml.XmlReaderSettings]::new()
        $xmlSettings.DtdProcessing = [Xml.DtdProcessing]::Prohibit
        $xmlSettings.XmlResolver = $null
        $xmlReader = [Xml.XmlReader]::Create($reportPath, $xmlSettings)
        try {
            $document = [Xml.XmlDocument]::new()
            $document.XmlResolver = $null
            $document.Load($xmlReader)
        } finally { $xmlReader.Dispose() }
        $cases = @($document.SelectNodes('//testcase'))
        if ($null -ne $expectedUpstream) {
            # Every upstream test exactly once, with its 1.21.1 structure; nothing skipped, failed or extra.
            # Native optional-test failures are reported as <skipped>, so no test may fail at all.
            $expected = @{}
            foreach ($test in @($expectedUpstream.tests)) { $expected[[string]$test.id] = [string]$test.structure }
            $seen = @{}
            foreach ($case in $cases) {
                $name = $case.GetAttribute('name')
                if (-not $expected.ContainsKey($name)) { throw "Native report holds an unexpected test: $name" }
                if ($seen.ContainsKey($name)) { throw "Native report holds a test twice: $name" }
                if ($case.GetAttribute('classname') -cne $expected[$name]) {
                    throw "Native test $name ran structure $($case.GetAttribute('classname')), expected $($expected[$name])"
                }
                if ($case.SelectNodes('failure|error|skipped').Count -ne 0) { throw "Native test did not pass: $name" }
                $seen[$name] = $true
            }
            $missing = @($expected.Keys | Where-Object { -not $seen.ContainsKey($_) } | Sort-Object)
            if ($missing.Count -ne 0) { throw "Native report is missing $($missing.Count) upstream test(s): $($missing -join ', ')" }
            if ($document.SelectNodes('//failure|//error|//skipped').Count -ne 0) { throw 'Native report holds failed or skipped results' }
            $nativeTestReport = [ordered]@{
                path = [IO.Path]::GetFullPath($reportPath)
                sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $reportPath).Hash.ToLowerInvariant()
                testCount = $cases.Count
                expectedUpstreamTests = [IO.Path]::GetFullPath($ExpectedGameTestsPath)
                expectedUpstreamTestsSha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $ExpectedGameTestsPath).Hash.ToLowerInvariant()
                passed = $true
            }
        } else {
            if ($cases.Count -ne 1 -or
                    $cases[0].GetAttribute('name') -cne 'exact_jar_validation:modporter_smoke' -or
                    $cases[0].GetAttribute('classname') -cne 'minecraft:empty' -or
                    $document.SelectNodes('//failure|//error|//skipped').Count -ne 0) {
                throw 'Expected exactly one successful native smoke test with the pinned ID and structure'
            }
            $nativeTestReport = [ordered]@{
                path = [IO.Path]::GetFullPath($reportPath)
                sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $reportPath).Hash.ToLowerInvariant()
                testCount = $cases.Count
                testId = $cases[0].GetAttribute('name')
                passed = $true
            }
        }
    } catch {
        $findings.Add([ordered]@{
            line = 0
            severity = 'native-gametest-report'
            text = $_.Exception.Message
        })
    }
}

$audit = [ordered]@{
    schemaVersion = 1
    lane = $Lane
    policyContext = [ordered]@{
        minecraftVersion = [string]$policy.context.minecraftVersion
        neoForgeVersion = [string]$policy.context.neoForgeVersion
        evidenceRun = [string]$policy.context.evidenceRun
    }
    policySha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath (
        $conditionsPath)).Hash.ToLowerInvariant()
    logPath = [IO.Path]::GetFullPath($LogPath)
    logSha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $LogPath).
        Hash.ToLowerInvariant()
    gameLog = if ([string]::IsNullOrWhiteSpace($GameLogPath)) { $null } else {
        [ordered]@{ path = [IO.Path]::GetFullPath($GameLogPath); sha256 = Get-FileSha256 $GameLogPath }
    }
    harnessReceiptPath = [IO.Path]::GetFullPath($HarnessReceiptPath)
    harnessReceiptSha256 = if (Test-Path -LiteralPath (
            $HarnessReceiptPath) -PathType Leaf) {
        (Get-FileHash -Algorithm SHA256 -LiteralPath $HarnessReceiptPath).
            Hash.ToLowerInvariant()
    } else {
        $null
    }
    findingCount = $findings.Count
    allowedConditionCount = $allowed.Count
    findings = @($findings)
    allowedConditions = @($allowed)
    nativeTestReport = $nativeTestReport
    passed = $findings.Count -eq 0
    auditedAtUtc = [DateTime]::UtcNow.ToString('o')
}
Write-JsonAtomic $OutputPath $audit

if ($findings.Count -gt 0) {
    throw "Strict runtime log audit found $($findings.Count) issue(s)"
}

