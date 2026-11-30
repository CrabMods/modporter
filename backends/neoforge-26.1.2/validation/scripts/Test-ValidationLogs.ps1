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
    [string]$GameLogPath = '',

    # Accepted 1.21.1 baseline runClient log, 1.21.1 input module root, and active PortCatalog for dynamic inherited verification.
    [string]$AcceptedClientLog = '',
    [string]$InputModuleRoot = '',
    [string]$PortCatalog = ''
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
    if ($Baseline.PSObject.Properties.Name -contains 'platformThreadRename' -and $null -ne $Baseline.platformThreadRename) {
        $from = "[$([string]$Baseline.platformThreadRename.from)/"
        if ($verbatim.StartsWith($from, [StringComparison]::Ordinal)) {
            $verbatim = "[$([string]$Baseline.platformThreadRename.to)/" + $verbatim.Substring($from.Length)
        }
    }
    if ($Baseline.PSObject.Properties.Name -contains 'platformEventRename' -and $null -ne $Baseline.platformEventRename) {
        $eventRename = $Baseline.platformEventRename
        if ([string]$eventRename.rule -ceq 'vanilla-1211-modelbakery-missing-item-model-to-2612-modelmanager') {
            $itemParts = ([string]$eventRename.item).Split(':', 2)
            if ($itemParts.Count -eq 2) {
                $iNs, $iPath = $itemParts[0], $itemParts[1]
                $oldSuffix = " [minecraft/ModelBakery]: Unable to load model: '${iNs}:item/$iPath' referenced from: ${iNs}:item/${iPath}: java.io.FileNotFoundException: ${iNs}:models/item/$iPath.json"
                $oldGameSuffix = " [net.minecraft.client.resources.model.ModelBakery/]: Unable to load model: '${iNs}:item/$iPath' referenced from: ${iNs}:item/${iPath}: java.io.FileNotFoundException: ${iNs}:models/item/$iPath.json"
                if ($verbatim.EndsWith($oldSuffix, [StringComparison]::Ordinal)) {
                    $prefix = $verbatim.Substring(0, $verbatim.Length - $oldSuffix.Length)
                    $verbatim = "$prefix [minecraft/ModelManager]: Missing item model for location ${iNs}:$iPath"
                } elseif ($verbatim.EndsWith($oldGameSuffix, [StringComparison]::Ordinal)) {
                    $prefix = $verbatim.Substring(0, $verbatim.Length - $oldGameSuffix.Length)
                    $verbatim = "$prefix [net.minecraft.client.resources.model.ModelManager/]: Missing item model for location ${iNs}:$iPath"
                }
            }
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

function Get-LogEventParts([string]$Line, [bool]$Stamped) {
    $pattern = if ($Stamped) { '^\[[^\[\]]*\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?\] \[([^\]/]+)/([A-Z]+)\] \[([^\]]+)\]: (.*)$' }
        else { '^\[([^\]/]+)/([A-Z]+)\] \[([^\]]+)\]: (.*)$' }
    $match = [Text.RegularExpressions.Regex]::Match($Line, $pattern)
    if (-not $match.Success) { return $null }
    return @{ thread = $match.Groups[1].Value; level = $match.Groups[2].Value; logger = $match.Groups[3].Value; message = $match.Groups[4].Value }
}

function Get-EntryBytes([IO.Compression.ZipArchiveEntry]$Entry) {
    $stream = $Entry.Open()
    $ms = [IO.MemoryStream]::new()
    try {
        $stream.CopyTo($ms)
        return $ms.ToArray()
    } finally {
        $ms.Dispose()
        $stream.Dispose()
    }
}

function Find-InputResource([string]$ModuleRoot, [string]$Entry) {
    if ([string]::IsNullOrWhiteSpace($ModuleRoot) -or -not (Test-Path -LiteralPath $ModuleRoot -PathType Container)) {
        return $null
    }
    $rel = $Entry.Replace('/', '\')
    foreach ($sourceDir in @('src\main\resources', 'src\generated\resources')) {
        $candidate = Join-Path (Join-Path $ModuleRoot $sourceDir) $rel
        if (Test-Path -LiteralPath $candidate -PathType Leaf) {
            return $candidate
        }
    }
    return $null
}

function Find-MatchingGameLines([hashtable]$ExpectedParts, [string]$SimpleClass) {
    if ([string]::IsNullOrWhiteSpace($GameLogPath) -or -not (Test-Path -LiteralPath $GameLogPath -PathType Leaf)) {
        return @()
    }
    $suffix = ".$SimpleClass"
    $matched = [Collections.Generic.List[int]]::new()
    for ($i = 0; $i -lt $script:gameLog.Count; $i++) {
        $gParts = Get-LogEventParts $script:gameLog[$i] $true
        if ($null -eq $gParts) { continue }
        $loggerName = $gParts.logger.TrimEnd('/')
        if ($gParts.thread -ceq $ExpectedParts.thread -and $gParts.level -ceq $ExpectedParts.level -and
                $gParts.message -ceq $ExpectedParts.message -and
                ($loggerName.EndsWith($suffix, [StringComparison]::Ordinal) -or $gParts.logger -ceq $ExpectedParts.logger)) {
            $matched.Add($i + 1)
        }
    }
    return @($matched)
}

function Resolve-DynamicInheritedClient([object[]]$GroupEntries) {
    $first = $GroupEntries[0]
    $key = [string]$first.dynamicKey
    $descriptor = $first.dynamicDescriptor
    $consoleLines = @($GroupEntries | ForEach-Object { [string]$_.line })
    $consoleLineNums = @($GroupEntries | ForEach-Object { [int]$_.index + 1 })
    $consoleCount = $GroupEntries.Count
    $reasons = [Collections.Generic.List[string]]::new()

    if ($descriptor.kind -ceq 'dep') {
        $depAllowed = $descriptor.allowed
        $depEv = $depAllowed.evidence
        $depModId = [string]$descriptor.modId
        $depJarSha = [string]$descriptor.jarSha256
        $depJarPath = [string]$descriptor.jarPath
        $curParts = Get-LogEventParts $consoleLines[0] $true
        $simpleClass = if ($curParts.logger -match '/(.+)$') { $Matches[1] } else { $curParts.logger }

        foreach ($entry in $GroupEntries) {
            $eParts = Get-LogEventParts $entry.line $true
            $otherFatal = @($fatalPatterns | Select-Object -Skip 1 | Where-Object { $entry.line -match $_ }).Count -gt 0
            if ($null -eq $eParts -or ($entry.fatal -and ($eParts.level -cne 'ERROR' -or $otherFatal))) {
                $reasons.Add('the dependency log line is not an isolated WARN or ERROR event')
            }
        }
        $gameLineNums = @(Find-MatchingGameLines $curParts $simpleClass)
        if ([string]::IsNullOrWhiteSpace($GameLogPath) -or -not (Test-Path -LiteralPath $GameLogPath -PathType Leaf)) {
            $reasons.Add('the lane has no game log to compare with the dependency baseline')
        } elseif ($gameLineNums.Count -lt $consoleCount) {
            $reasons.Add("the game log holds the dependency event $($gameLineNums.Count) times, the console $consoleCount times")
        }

        $baselinePath = [string]$depEv.baselineLog.path
        $baselineSha = [string]$depEv.baselineLog.sha256
        if (-not (Test-Path -LiteralPath $baselinePath -PathType Leaf) -or (Get-FileSha256 $baselinePath) -cne $baselineSha) {
            $reasons.Add("the dependency 1.21.1 baseline log $baselinePath is missing or changed")
        } else {
            $bLines = Read-StrictLines $baselinePath
            $bLineNums = @($depEv.baselineLines | ForEach-Object { [int]$_ })
            if ($bLineNums.Count -lt [Math]::Max($consoleCount, $gameLineNums.Count)) {
                $reasons.Add("the run logged the dependency line $([Math]::Max($consoleCount, $gameLineNums.Count)) times, the 1.21.1 baseline $($bLineNums.Count) times")
            } else {
                $expectedVerbatim = if ($depEv.PSObject.Properties.Name -contains 'baselineFormat' -and [string]$depEv.baselineFormat -ceq 'console') {
                    Get-VerbatimLine $consoleLines[0]
                } elseif ($gameLineNums.Count -gt 0) {
                    Get-VerbatimLine $script:gameLog[$gameLineNums[0] - 1]
                } else {
                    ''
                }
                foreach ($bn in $bLineNums) {
                    if ($bn -lt 1 -or $bn -gt $bLines.Count -or (Get-BaselineVerbatim $depEv $bLines[$bn - 1]) -cne $expectedVerbatim) {
                        $reasons.Add("the dependency 1.21.1 baseline line $bn does not match verbatim")
                        break
                    }
                }
            }
        }

        $checkedResources = @()
        $checkedLang = @()
        if (-not (Test-Path -LiteralPath $depJarPath -PathType Leaf) -or (Get-FileSha256 $depJarPath) -cne $depJarSha) {
            $reasons.Add("the loaded dependency JAR $depModId is missing or changed")
        } else {
            $depArchive = [IO.Compression.ZipFile]::OpenRead($depJarPath)
            try {
                foreach ($other in @($script:harnessTarget.runtimeModJarInventory | Where-Object { $_.regularJar -eq $true })) {
                    if ([string]$other.path -ceq $depJarPath) { continue }
                    if (-not (Test-Path -LiteralPath ([string]$other.path) -PathType Leaf) -or (Get-FileSha256 ([string]$other.path)) -cne [string]$other.sha256) {
                        $reasons.Add("a loaded JAR in the dependency inventory is missing or changed: $($other.modId)")
                        continue
                    }
                    $otherArchive = [IO.Compression.ZipFile]::OpenRead([string]$other.path)
                    try {
                        foreach ($res in @($depEv.resources)) {
                            if ($null -ne $otherArchive.GetEntry([string]$res.entry)) {
                                $reasons.Add("the inherited dependency resource $($res.entry) is shadowed by loaded JAR $($other.modId)")
                            }
                        }
                        foreach ($abs in @($depEv.absentEntries)) {
                            if ($null -ne $otherArchive.GetEntry([string]$abs)) {
                                $reasons.Add("the inherited absent entry $abs is provided by loaded JAR $($other.modId)")
                            }
                        }
                        $otherLangs = @($otherArchive.Entries | Where-Object { $_.FullName -cmatch '^assets/[^/]+/lang/[^/]+\.json$' })
                        foreach ($absKey in @($depEv.absentKeys)) {
                            foreach ($le in $otherLangs) {
                                $textJson = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $le))
                                try { $tbl = $textJson | ConvertFrom-Json -AsHashtable } catch { $tbl = $null }
                                if ($null -eq $tbl) { $reasons.Add("loaded JAR $($other.modId) lang entry $($le.FullName) does not parse"); continue }
                                if ($tbl.ContainsKey([string]$absKey.key)) {
                                    $reasons.Add("loaded JAR $($other.modId) lang entry $($le.FullName) defines $($absKey.key)")
                                }
                            }
                        }
                    } finally { $otherArchive.Dispose() }
                }

                foreach ($res in @($depEv.resources)) {
                    if (-not (Test-Path -LiteralPath ([string]$res.input.path) -PathType Leaf) -or
                            (Get-FileSha256 ([string]$res.input.path)) -cne [string]$res.input.sha256) {
                        $reasons.Add("the dependency 1.21.1 input resource $($res.input.path) is missing or changed")
                    }
                    $jarEntry = $depArchive.GetEntry([string]$res.entry)
                    $actualSha = if ($null -eq $jarEntry) { $null } else { Get-EntrySha256 $jarEntry }
                    if ($actualSha -cne [string]$res.sha256 -or $actualSha -cne [string]$res.input.sha256) {
                        $reasons.Add("the dependency JAR entry $($res.entry) does not match its 1.21.1 input resource")
                    }
                    $checkedResources += [ordered]@{
                        entry = [string]$res.entry
                        sha256 = $actualSha
                        input = [ordered]@{ path = [IO.Path]::GetFullPath([string]$res.input.path); sha256 = [string]$res.input.sha256 }
                    }
                }
                foreach ($abs in @($depEv.absentEntries)) {
                    if ($null -ne $depArchive.GetEntry([string]$abs)) { $reasons.Add("the dependency JAR holds $abs") }
                }
                $depLangs = @($depArchive.Entries | Where-Object { $_.FullName -cmatch '^assets/[^/]+/lang/[^/]+\.json$' })
                foreach ($absKey in @($depEv.absentKeys)) {
                    foreach ($le in $depLangs) {
                        $textJson = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $le))
                        try { $tbl = $textJson | ConvertFrom-Json -AsHashtable } catch { $tbl = $null }
                        if ($null -eq $tbl) { $reasons.Add("the dependency JAR lang entry $($le.FullName) does not parse"); continue }
                        if ($tbl.ContainsKey([string]$absKey.key)) {
                            $reasons.Add("the dependency JAR lang entry $($le.FullName) defines $($absKey.key)")
                        }
                    }
                    $checkedLang += [ordered]@{ key = [string]$absKey.key; langEntriesScanned = @($depLangs | ForEach-Object { $_.FullName }) }
                }
            } finally { $depArchive.Dispose() }
        }

        $evOut = [ordered]@{
            kind = 'inherited-1211-resource-defect'
            rule = $InheritedRule
            baselineLog = [ordered]@{ path = [IO.Path]::GetFullPath($baselinePath); sha256 = $baselineSha }
            baselineLines = @($depEv.baselineLines | ForEach-Object { [int]$_ })
            platformThreadRename = if ($depEv.PSObject.Properties.Name -contains 'platformThreadRename' -and $null -ne $depEv.platformThreadRename) {
                $depEv.platformThreadRename
            } else { $null }
            platformEventRename = if ($depEv.PSObject.Properties.Name -contains 'platformEventRename' -and $null -ne $depEv.platformEventRename) {
                $depEv.platformEventRename
            } else { $null }
            gameLogLines = @($gameLineNums)
            targetModId = $depModId
            targetJarSha256 = $depJarSha
            loadedJarOrigin = 'runtimeModJarInventory'
            loadedJar = [ordered]@{ path = [IO.Path]::GetFullPath($depJarPath); sha256 = $depJarSha }
            resources = @($checkedResources)
            absentEntries = @($depEv.absentEntries)
            absentKeys = @($checkedLang)
            note = [string]$depEv.note
        }
        if ($depEv.PSObject.Properties.Name -contains 'baselineFormat' -and -not [string]::IsNullOrWhiteSpace([string]$depEv.baselineFormat)) {
            $evOut.baselineFormat = [string]$depEv.baselineFormat
            if ([string]$depEv.baselineFormat -ceq 'console') {
                $evOut.consoleLines = @($consoleLineNums)
            }
        }
        return @{ conditionId = [string]$depAllowed.conditionId; reasons = @($reasons); evidence = $evOut }
    }

    # Case B: Primary target mod dynamic inherited 1.21.1 client resource-defect verification.
    $grammar = $descriptor.grammar
    $conditionId = [string]$descriptor.conditionId
    $curParts = Get-LogEventParts $consoleLines[0] $true
    $simpleClass = if ($curParts.logger -match '/(.+)$') { $Matches[1] } else { $curParts.logger }

    foreach ($entry in $GroupEntries) {
        $eParts = Get-LogEventParts $entry.line $true
        $otherFatal = @($fatalPatterns | Select-Object -Skip 1 | Where-Object { $entry.line -match $_ }).Count -gt 0
        if ($null -eq $eParts -or $eParts.level -cne [string]$descriptor.level -or ($entry.fatal -and ($eParts.level -cne 'ERROR' -or $otherFatal))) {
            $reasons.Add('the log line is not at its allowed level or matches another fatal pattern')
        }
    }

    $gameLineNums = @(Find-MatchingGameLines $curParts $simpleClass)
    if ([string]::IsNullOrWhiteSpace($GameLogPath) -or -not (Test-Path -LiteralPath $GameLogPath -PathType Leaf)) {
        $reasons.Add('the lane has no game log to compare with the 1.21.1 baseline')
    } elseif ($gameLineNums.Count -lt $consoleCount) {
        $reasons.Add("the game log holds the line $($gameLineNums.Count) times, the console $consoleCount times")
    }

    if ([string]::IsNullOrWhiteSpace($AcceptedClientLog) -or -not (Test-Path -LiteralPath $AcceptedClientLog -PathType Leaf)) {
        $reasons.Add('no -AcceptedClientLog baseline log was provided')
    }
    if ([string]::IsNullOrWhiteSpace($InputModuleRoot) -or -not (Test-Path -LiteralPath $InputModuleRoot -PathType Container)) {
        $reasons.Add('no -InputModuleRoot directory was provided')
    }
    $target = $script:harnessTarget
    if ($null -eq $target -or [string]::IsNullOrWhiteSpace([string]$target.modId) -or
            [string]::IsNullOrWhiteSpace([string]$target.loadedJarPath) -or
            -not (Test-Path -LiteralPath ([string]$target.loadedJarPath) -PathType Leaf) -or
            (Get-FileSha256 ([string]$target.loadedJarPath)) -cne [string]$target.jarSha256) {
        $reasons.Add('the harness receipt does not bind the target JAR')
    }

    $matchedBaselineNums = @()
    $matchedBaselineFormat = 'console'
    $platformRename = $null
    $platformEventRename = $null
    $baselineSha = $null
    $expectedBaseMsg = $curParts.message
    $expectedBaseClass = $simpleClass
    if ($grammar -ceq 'missing-item-model') {
        $iNs = [string]$descriptor.itemNs
        $iPath = [string]$descriptor.itemPath
        $expectedBaseMsg = "Unable to load model: '${iNs}:item/$iPath' referenced from: ${iNs}:item/${iPath}: java.io.FileNotFoundException: ${iNs}:models/item/$iPath.json"
        $expectedBaseClass = 'ModelBakery'
        $platformEventRename = [ordered]@{
            rule = 'vanilla-1211-modelbakery-missing-item-model-to-2612-modelmanager'
            item = "${iNs}:$iPath"
        }
    }
    if ((Test-Path -LiteralPath $AcceptedClientLog -PathType Leaf)) {
        $baselineSha = Get-FileSha256 $AcceptedClientLog
        if ($null -eq $script:acceptedClientLines) {
            $script:acceptedClientLines = Read-StrictLines $AcceptedClientLog
        }
        if ($null -ne $target -and -not [string]::IsNullOrWhiteSpace([string]$target.modId)) {
            $escapedMod = [regex]::Escape([string]$target.modId)
            $loadedBaseline = @($script:acceptedClientLines | Where-Object {
                $_ -match "Reloading ResourceManager:.*\bmod/$escapedMod\b" -or
                $_ -match "Found valid mod file .* with \{[^}]*\b$escapedMod\b"
            }).Count -gt 0
            if (-not $loadedBaseline) {
                $reasons.Add("the 1.21.1 baseline client log did not load $($target.modId)")
            }
        }
        $firstThread = $null
        $bNums = [Collections.Generic.List[int]]::new()
        $bFormats = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        for ($i = 0; $i -lt $script:acceptedClientLines.Count; $i++) {
            $bParts = Get-LogEventParts $script:acceptedClientLines[$i] $true
            if ($null -eq $bParts) { continue }
            if ($bParts.level -cne $curParts.level -or $bParts.message -cne $expectedBaseMsg) { continue }
            $fmt = if ($bParts.logger -ceq "minecraft/$expectedBaseClass") { 'console' }
                elseif ($bParts.logger.TrimEnd('/').EndsWith(".$expectedBaseClass", [StringComparison]::Ordinal)) { 'gameLog' }
                else { $null }
            if ($null -eq $fmt) { continue }
            $threadOk = if ($descriptor.allowWorkerThread -eq $true) {
                $bParts.thread -ceq $curParts.thread -or $bParts.thread -cmatch '^Worker-Main-\d+$'
            } else {
                $bParts.thread -ceq $curParts.thread
            }
            if (-not $threadOk) { continue }
            if ($null -eq $firstThread) { $firstThread = $bParts.thread }
            elseif ($bParts.thread -cne $firstThread) {
                $reasons.Add("1.21.1 baseline lines use inconsistent threads ($firstThread vs $($bParts.thread))")
                continue
            }
            [void]$bFormats.Add($fmt)
            $bNums.Add($i + 1)
        }
        $matchedBaselineNums = @($bNums)
        if ($bFormats.Count -eq 1) {
            $matchedBaselineFormat = @($bFormats)[0]
        } elseif ($bFormats.Count -gt 1) {
            $reasons.Add('1.21.1 baseline lines mix console and game-log formats')
        }
        if ($matchedBaselineNums.Count -lt [Math]::Max($consoleCount, $gameLineNums.Count)) {
            $reasons.Add("the 1.21.1 baseline log holds the line $($matchedBaselineNums.Count) times, the run logged $([Math]::Max($consoleCount, $gameLineNums.Count)) times")
        } elseif ($firstThread -cne $curParts.thread) {
            $platformRename = [ordered]@{
                from = $firstThread
                to = $curParts.thread
                note = "Minecraft 26.1.2 runs client resource tasks on $($curParts.thread) instead of $firstThread."
            }
        }
    }

    $checkedResources = @()
    $absentEntries = @()
    $checkedLang = @()
    $note = [string]$descriptor.note
    if ($null -ne $target -and (Test-Path -LiteralPath ([string]$target.loadedJarPath) -PathType Leaf) -and
            -not [string]::IsNullOrWhiteSpace($InputModuleRoot) -and (Test-Path -LiteralPath $InputModuleRoot -PathType Container)) {
        $archive = [IO.Compression.ZipFile]::OpenRead([string]$target.loadedJarPath)
        try {
            $addCheckedResource = {
                param([string]$EntryPath)
                $jarEntry = $archive.GetEntry($EntryPath)
                if ($null -eq $jarEntry) {
                    $reasons.Add("the target JAR is missing resource $EntryPath")
                    return $null
                }
                $actualSha = Get-EntrySha256 $jarEntry
                $inPath = Find-InputResource $InputModuleRoot $EntryPath
                if ($null -eq $inPath) {
                    $reasons.Add("the 1.21.1 input has no resource $EntryPath")
                    return $null
                }
                $inSha = Get-FileSha256 $inPath
                if ($actualSha -cne $inSha) {
                    $reasons.Add("target JAR resource $EntryPath ($actualSha) differs from 1.21.1 input ($inSha)")
                }
                return [ordered]@{
                    entry = $EntryPath
                    sha256 = $actualSha
                    input = [ordered]@{ path = [IO.Path]::GetFullPath($inPath); sha256 = $inSha }
                }
            }

            switch ($grammar) {
                'sound-file-missing' {
                    $soundNs = [string]$descriptor.soundNs
                    $soundPath = [string]$descriptor.soundPath
                    $eventNs = [string]$descriptor.eventNs
                    $eventId = [string]$descriptor.eventId
                    $soundsEntry = "assets/$eventNs/sounds.json"
                    $checked = & $addCheckedResource $soundsEntry
                    if ($null -ne $checked) { $checkedResources += $checked }
                    $jarSoundsEntry = $archive.GetEntry($soundsEntry)
                    if ($null -ne $jarSoundsEntry) {
                        $soundsText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $jarSoundsEntry))
                        try { $soundsMap = $soundsText | ConvertFrom-Json -AsHashtable } catch { $soundsMap = $null }
                        if ($null -eq $soundsMap -or -not $soundsMap.ContainsKey($eventId)) {
                            $reasons.Add("$soundsEntry does not define sound event $eventId")
                        } else {
                            $soundsList = @($soundsMap[$eventId]['sounds'])
                            $expectedNames = [Collections.Generic.List[string]]::new()
                            $expectedNames.Add("${soundNs}:$soundPath")
                            if ($soundNs -ceq $eventNs) { $expectedNames.Add($soundPath) }
                            $foundRef = $false
                            foreach ($sItem in $soundsList) {
                                $sName = if ($sItem -is [Collections.IDictionary]) { [string]$sItem['name'] } else { [string]$sItem }
                                if ($expectedNames.Contains($sName)) { $foundRef = $true; break }
                            }
                            if (-not $foundRef) { $reasons.Add("$soundsEntry event $eventId does not reference ${soundNs}:$soundPath") }
                        }
                    }
                    $oggEntry = "assets/$soundNs/sounds/$soundPath.ogg"
                    if ($null -ne $archive.GetEntry($oggEntry)) { $reasons.Add("the target JAR holds $oggEntry") }
                    if ($null -ne (Find-InputResource $InputModuleRoot $oggEntry)) { $reasons.Add("the 1.21.1 input holds $oggEntry") }
                    $absentEntries = @($oggEntry)
                }
                'missing-subtitle' {
                    $key = [string]$descriptor.key
                    $eventNs = [string]$descriptor.eventNs
                    $eventId = [string]$descriptor.eventId
                    $soundsEntry = "assets/$eventNs/sounds.json"
                    $checked = & $addCheckedResource $soundsEntry
                    if ($null -ne $checked) { $checkedResources += $checked }
                    $jarSoundsEntry = $archive.GetEntry($soundsEntry)
                    if ($null -ne $jarSoundsEntry) {
                        $soundsText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $jarSoundsEntry))
                        try { $soundsMap = $soundsText | ConvertFrom-Json -AsHashtable } catch { $soundsMap = $null }
                        if ($null -eq $soundsMap -or -not $soundsMap.ContainsKey($eventId) -or
                                [string]$soundsMap[$eventId]['subtitle'] -cne $key) {
                            $reasons.Add("$soundsEntry event $eventId does not declare subtitle '$key'")
                        }
                    }
                    $langEntries = @($archive.Entries | Where-Object { $_.FullName -cmatch '^assets/[^/]+/lang/[^/]+\.json$' } | Sort-Object FullName)
                    if ($langEntries.Count -eq 0) { $reasons.Add('the target JAR has no lang entries') }
                    foreach ($le in $langEntries) {
                        $checkedL = & $addCheckedResource $le.FullName
                        if ($null -ne $checkedL) { $checkedResources += $checkedL }
                        $langText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $le))
                        try { $tbl = $langText | ConvertFrom-Json -AsHashtable } catch { $tbl = $null }
                        if ($null -eq $tbl) { $reasons.Add("the target JAR lang entry $($le.FullName) does not parse"); continue }
                        if ($tbl.ContainsKey($key)) { $reasons.Add("the target JAR lang entry $($le.FullName) defines $key") }
                    }
                    $checkedLang = @([ordered]@{ key = $key; langEntriesScanned = @($langEntries | ForEach-Object { $_.FullName }) })
                }
                'missing-sound-event' {
                    $eventNs = [string]$descriptor.eventNs
                    $eventId = [string]$descriptor.eventId
                    $soundsEntry = "assets/$eventNs/sounds.json"
                    $checked = & $addCheckedResource $soundsEntry
                    if ($null -ne $checked) { $checkedResources += $checked }
                    $jarSoundsEntry = $archive.GetEntry($soundsEntry)
                    if ($null -ne $jarSoundsEntry) {
                        $soundsText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $jarSoundsEntry))
                        try { $soundsMap = $soundsText | ConvertFrom-Json -AsHashtable } catch { $soundsMap = $null }
                        if ($null -eq $soundsMap) {
                            $reasons.Add("$soundsEntry does not parse as JSON")
                        } elseif ($soundsMap.ContainsKey($eventId)) {
                            foreach ($sItem in @($soundsMap[$eventId]['sounds'])) {
                                $sType = if ($sItem -is [Collections.IDictionary] -and $sItem.ContainsKey('type')) { [string]$sItem['type'] } else { 'sound' }
                                if ($sType -ceq 'event') { continue }
                                $sName = if ($sItem -is [Collections.IDictionary]) { [string]$sItem['name'] } else { [string]$sItem }
                                $sNs, $sRel = if ($sName.Contains(':')) { $sName.Split(':', 2) } else { @($eventNs, $sName) }
                                $ogg = "assets/$sNs/sounds/$sRel.ogg"
                                if ($null -ne $archive.GetEntry($ogg)) {
                                    $reasons.Add("$soundsEntry event $eventId already has sound file $ogg in target JAR")
                                }
                            }
                        }
                    }
                }
                'nonpower-mip-texture' {
                    $texNs = [string]$descriptor.texNs
                    $texPath = [string]$descriptor.texPath
                    $expW = [int]$descriptor.width
                    $expH = [int]$descriptor.height
                    $cleanPath = if ($texPath.EndsWith('.png', [StringComparison]::OrdinalIgnoreCase)) {
                        $texPath.Substring(0, $texPath.Length - 4)
                    } else { $texPath }
                    $texEntry = "assets/$texNs/textures/$cleanPath.png"
                    $checked = & $addCheckedResource $texEntry
                    if ($null -ne $checked) { $checkedResources += $checked }
                    $jarTexEntry = $archive.GetEntry($texEntry)
                    if ($null -ne $jarTexEntry) {
                        $png = Get-EntryBytes $jarTexEntry
                        if ($png.Length -lt 24 -or $png[0] -ne 0x89 -or $png[1] -ne 0x50 -or $png[2] -ne 0x4E -or $png[3] -ne 0x47 -or
                                $png[12] -ne 0x49 -or $png[13] -ne 0x48 -or $png[14] -ne 0x44 -or $png[15] -ne 0x52) {
                            $reasons.Add("$texEntry is not a valid PNG IHDR image")
                        } else {
                            $w = ([int]$png[16] -shl 24) -bor ([int]$png[17] -shl 16) -bor ([int]$png[18] -shl 8) -bor [int]$png[19]
                            $h = ([int]$png[20] -shl 24) -bor ([int]$png[21] -shl 16) -bor ([int]$png[22] -shl 8) -bor [int]$png[23]
                            if ($w -ne $expW -or $h -ne $expH) {
                                $reasons.Add("$texEntry PNG dimensions ${w}x${h} differ from logged ${expW}x${expH}")
                            }
                        }
                    }
                }
                'missing-item-model' {
                    $iNs = [string]$descriptor.itemNs
                    $iPath = [string]$descriptor.itemPath
                    $clientItemEntry = "assets/$iNs/items/$iPath.json"
                    $legacyModelEntry = "assets/$iNs/models/item/$iPath.json"
                    foreach ($missingEntry in @($clientItemEntry, $legacyModelEntry)) {
                        if ($null -ne $archive.GetEntry($missingEntry)) {
                            $reasons.Add("the target JAR holds $missingEntry")
                        }
                        if ($null -ne (Find-InputResource $InputModuleRoot $missingEntry)) {
                            $reasons.Add("the 1.21.1 input holds $missingEntry")
                        }
                    }
                    $absentEntries = @($clientItemEntry, $legacyModelEntry)
                }
                default { $reasons.Add("Unsupported dynamic inherited grammar: $grammar") }
            }
        } finally { $archive.Dispose() }
    }

    $evOut = [ordered]@{
        kind = 'inherited-1211-resource-defect'
        rule = $InheritedRule
        baselineFormat = $matchedBaselineFormat
        baselineLog = if ($null -ne $baselineSha) { [ordered]@{ path = [IO.Path]::GetFullPath($AcceptedClientLog); sha256 = $baselineSha } } else { $null }
        baselineLines = @($matchedBaselineNums)
        platformThreadRename = $platformRename
        platformEventRename = $platformEventRename
        gameLogLines = @($gameLineNums)
        targetModId = if ($null -ne $target) { [string]$target.modId } else { $null }
        targetJarSha256 = if ($null -ne $target) { [string]$target.jarSha256 } else { $null }
        loadedJarOrigin = 'target'
        loadedJar = if ($null -ne $target -and (Test-Path -LiteralPath ([string]$target.loadedJarPath) -PathType Leaf)) {
            [ordered]@{ path = [IO.Path]::GetFullPath([string]$target.loadedJarPath); sha256 = [string]$target.jarSha256 }
        } else { $null }
        resources = @($checkedResources)
        absentEntries = @($absentEntries)
        absentKeys = @($checkedLang)
        note = $note
    }
    if ($matchedBaselineFormat -ceq 'console') {
        $evOut.consoleLines = @($consoleLineNums)
    }
    return @{ conditionId = $conditionId; reasons = @($reasons); evidence = $evOut }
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

$script:acceptedClientLines = $null
$depInheritedIndex = @{}
if ($Lane -eq 'client' -and -not [string]::IsNullOrWhiteSpace($PortCatalog) -and
        (Test-Path -LiteralPath $PortCatalog -PathType Leaf) -and $null -ne $script:harnessTarget -and
        ($script:harnessTarget.PSObject.Properties.Name -contains 'runtimeModJarInventory')) {
    $catalogDir = Split-Path -Parent ([IO.Path]::GetFullPath($PortCatalog))
    $catalogDoc = Get-Content -Raw -LiteralPath $PortCatalog | ConvertFrom-Json
    $inventory = @($script:harnessTarget.runtimeModJarInventory | Where-Object { $_.regularJar -eq $true })
    foreach ($cand in @($catalogDoc.candidates)) {
        $candSha = [string]$cand.sha256
        $invMatches = @($inventory | Where-Object { [string]$_.sha256 -ceq $candSha -and [string]$_.modId -cne [string]$script:harnessTarget.modId })
        if ($invMatches.Count -ne 1) { continue }
        $inv = $invMatches[0]
        $relReceipt = [string]$cand.validationReceipt
        if ([string]::IsNullOrWhiteSpace($relReceipt)) { continue }
        $receiptPath = if ([IO.Path]::IsPathRooted($relReceipt)) { $relReceipt } else { Join-Path $catalogDir ($relReceipt.Replace('/', '\')) }
        if (-not (Test-Path -LiteralPath $receiptPath -PathType Leaf) -or
                (Get-FileSha256 $receiptPath) -cne [string]$cand.validationReceiptSha256) { continue }
        $receiptDoc = Get-Content -Raw -LiteralPath $receiptPath | ConvertFrom-Json
        if ($receiptDoc.PSObject.Properties.Name -notcontains 'lanes' -or
                $receiptDoc.lanes.PSObject.Properties.Name -notcontains 'client') { continue }
        $clientLane = $receiptDoc.lanes.client
        if ($clientLane.passed -ne $true -or -not (Test-Path -LiteralPath ([string]$clientLane.receipt.path) -PathType Leaf) -or
                (Get-FileSha256 ([string]$clientLane.receipt.path)) -cne [string]$clientLane.receipt.sha256) { continue }
        $valRunDoc = Get-Content -Raw -LiteralPath ([string]$clientLane.receipt.path) | ConvertFrom-Json
        if ($valRunDoc.passed -ne $true) { continue }
        $depAuditRef = $valRunDoc.artifacts.logAuditReceipt
        if ($null -eq $depAuditRef -or -not (Test-Path -LiteralPath ([string]$depAuditRef.path) -PathType Leaf) -or
                (Get-FileSha256 ([string]$depAuditRef.path)) -cne [string]$depAuditRef.sha256) { continue }
        $depAuditDoc = Get-Content -Raw -LiteralPath ([string]$depAuditRef.path) | ConvertFrom-Json
        if ($depAuditDoc.passed -ne $true) { continue }
        foreach ($depAllowed in @($depAuditDoc.allowedConditions)) {
            if ($depAllowed.PSObject.Properties.Name -notcontains 'evidence' -or $null -eq $depAllowed.evidence) { continue }
            $depEv = $depAllowed.evidence
            if ([string]$depEv.kind -cne 'inherited-1211-resource-defect' -or
                    [string]$depEv.targetJarSha256 -cne $candSha -or
                    [string]$depEv.targetModId -cne [string]$inv.modId) { continue }
            $depParts = Get-LogEventParts ([string]$depAllowed.text) $true
            if ($null -eq $depParts) { continue }
            $sig = "$($depParts.thread)|$($depParts.level)|$($depParts.logger)|$($depParts.message)"
            if (-not $depInheritedIndex.ContainsKey($sig)) {
                $depInheritedIndex[$sig] = @{
                    kind = 'dep'
                    modId = [string]$inv.modId
                    jarSha256 = $candSha
                    jarPath = [string]$inv.path
                    allowed = $depAllowed
                }
            }
        }
    }
}

$dynamicGroups = @{}
if ($Lane -eq 'client') {
    foreach ($entry in $classified) {
        if ($null -ne $entry.condition) { continue }
        $parts = Get-LogEventParts $entry.line $true
        if ($null -eq $parts) { continue }
        $sig = "$($parts.thread)|$($parts.level)|$($parts.logger)|$($parts.message)"
        $dynKey = $null
        $dynDesc = $null
        if ($depInheritedIndex.ContainsKey($sig)) {
            $depInfo = $depInheritedIndex[$sig]
            $dynKey = "dep:$($depInfo.modId):$([string]$depInfo.allowed.conditionId)"
            $dynDesc = $depInfo
        } elseif ($parts.thread -ceq 'resourceLoad' -and $parts.level -ceq 'WARN' -and $parts.logger -ceq 'minecraft/SoundManager' -and
                $parts.message -cmatch '^File ([a-z0-9_.-]+):sounds/([a-z0-9_./-]+)\.ogg does not exist, cannot add it to event ([a-z0-9_.-]+):([a-z0-9_./-]+)$') {
            $sNs, $sPath, $eNs, $eId = $Matches[1], $Matches[2], $Matches[3], $Matches[4]
            $dynKey = "target:sound-file-missing:${eNs}:${eId}:${sNs}:${sPath}"
            $dynDesc = @{
                kind = 'target'; grammar = 'sound-file-missing'; level = 'WARN'; allowWorkerThread = $true
                conditionId = "inherited-1211-sound-file-missing:${eNs}:$eId"
                soundNs = $sNs; soundPath = $sPath; eventNs = $eNs; eventId = $eId
                note = 'Inherited 1.21.1 resource defect, reproduced dynamically against the accepted 1.21.1 client log and byte-identical resources.'
            }
        } elseif ($parts.thread -ceq 'Render thread' -and $parts.level -ceq 'ERROR' -and $parts.logger -ceq 'minecraft/SoundManager' -and
                $parts.message -cmatch "^Missing subtitle translation\{key='([^']+)', args=\[\]\} for sound event: ([a-z0-9_.-]+):([a-z0-9_./-]+)$") {
            $sKey, $eNs, $eId = $Matches[1], $Matches[2], $Matches[3]
            $dynKey = "target:missing-subtitle:${eNs}:${eId}:${sKey}"
            $dynDesc = @{
                kind = 'target'; grammar = 'missing-subtitle'; level = 'ERROR'; allowWorkerThread = $false
                conditionId = "inherited-1211-missing-subtitle-translation:${eNs}:$eId"
                key = $sKey; eventNs = $eNs; eventId = $eId
                note = 'Inherited 1.21.1 resource defect, reproduced dynamically against the accepted 1.21.1 client log and byte-identical resources.'
            }
        } elseif ($parts.thread -ceq 'Render thread' -and $parts.level -ceq 'WARN' -and $parts.logger -ceq 'minecraft/SoundEngine' -and
                $parts.message -cmatch '^Missing sound for event: ([a-z0-9_.-]+):([a-z0-9_./-]+)$') {
            $eNs, $eId = $Matches[1], $Matches[2]
            $dynKey = "target:missing-sound-event:${eNs}:${eId}"
            $dynDesc = @{
                kind = 'target'; grammar = 'missing-sound-event'; level = 'WARN'; allowWorkerThread = $false
                conditionId = "inherited-1211-missing-sound-event:${eNs}:$eId"
                eventNs = $eNs; eventId = $eId
                note = 'Inherited 1.21.1 resource defect, reproduced dynamically against the accepted 1.21.1 client log and byte-identical resources.'
            }
        } elseif ($parts.thread -cmatch '^(?:resourceLoad|Worker-Main-\d+)$' -and $parts.level -ceq 'WARN' -and $parts.logger -ceq 'minecraft/SpriteLoader' -and
                $parts.message -cmatch '^Texture ([a-z0-9_.-]+):([a-z0-9_./-]+) with size (\d+)x(\d+) limits mip level from (\d+) to (\d+)$') {
            $tNs, $tPath, $w, $h = $Matches[1], $Matches[2], $Matches[3], $Matches[4]
            $dynKey = "target:nonpower-mip-texture:${tNs}:${tPath}"
            $dynDesc = @{
                kind = 'target'; grammar = 'nonpower-mip-texture'; level = 'WARN'; allowWorkerThread = $true
                conditionId = "inherited-1211-nonpower-mip-texture:${tNs}:$tPath"
                texNs = $tNs; texPath = $tPath; width = [int]$w; height = [int]$h
                note = 'Inherited 1.21.1 texture-size mipmap warning, reproduced dynamically against the accepted 1.21.1 client log and byte-identical texture.'
            }
        } elseif ($parts.level -ceq 'WARN' -and $parts.logger -ceq 'minecraft/ModelManager' -and
                $parts.message -cmatch '^Missing item model for location ([a-z0-9_.-]+):([a-z0-9_./-]+)$') {
            $iNs, $iPath = $Matches[1], $Matches[2]
            $dynKey = "target:missing-item-model:${iNs}:$iPath"
            $dynDesc = @{
                kind = 'target'; grammar = 'missing-item-model'; level = 'WARN'; allowWorkerThread = $true
                conditionId = "inherited-1211-missing-item-model:${iNs}:$iPath"
                itemNs = $iNs; itemPath = $iPath
                note = 'Inherited 1.21.1 missing item model defect, reproduced dynamically against the accepted 1.21.1 client ModelBakery log and absent asset entries.'
            }
        }
        if ($null -ne $dynKey) {
            $entry.dynamicKey = $dynKey
            $entry.dynamicDescriptor = $dynDesc
            if (-not $dynamicGroups.ContainsKey($dynKey)) {
                $dynamicGroups[$dynKey] = [Collections.Generic.List[object]]::new()
            }
            $dynamicGroups[$dynKey].Add($entry)
        }
    }
}
$dynamicResults = @{}
foreach ($dynKey in @($dynamicGroups.Keys)) {
    $dynamicResults[$dynKey] = Resolve-DynamicInheritedClient @($dynamicGroups[$dynKey])
}

foreach ($entry in $classified) {
    $line = $entry.line
    $condition = $entry.condition
    $refused = @()
    $extra = [ordered]@{}
    $allowable = $null -ne $condition -and -not $entry.fatal
    $condId = if ($null -ne $condition) { [string]$condition.id } else { $null }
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
    } elseif ($null -eq $condition -and $entry.ContainsKey('dynamicKey')) {
        $dynRes = $dynamicResults[$entry.dynamicKey]
        $condId = [string]$dynRes.conditionId
        $refused = @($dynRes.reasons)
        $allowable = $refused.Count -eq 0
        if ($allowable) { $extra.evidence = $dynRes.evidence }
    }
    if ($allowable) {
        $allowed.Add([ordered]@{
            line = $entry.index + 1
            conditionId = $condId
            text = $line.Trim()
        } + $extra)
    } else {
        $finding = [ordered]@{
            line = $entry.index + 1
            severity = if ($entry.fatal) { 'fatal' } else { 'warning' }
            text = $line.Trim()
        }
        if ($refused.Count -gt 0) {
            $finding.conditionId = $condId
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

