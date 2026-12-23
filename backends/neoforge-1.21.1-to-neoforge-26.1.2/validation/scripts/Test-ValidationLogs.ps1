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
            $prefix = [regex]::Match($Line, '^\[[^\[\]]*\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?\] \[[^\]/]+/(?:WARN|ERROR|FATAL)\] ')
            return $prefix.Success -and [string]::Equals(
                $Line.Substring($prefix.Length), $value, [StringComparison]::Ordinal)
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
$MissingModelTextureRule = 'modporter.inherited-1211-missing-model-texture.v1'
$ExtraFaceDataModelRule = 'modporter.neo2612-extra-face-data-model.v1'
$ExternalMixinRefmapRule = 'modporter.external-dependency-dev-mixin-refmap.v1'
$EmptyTagRecipeRule = 'modporter.unpopulated-optional-tag-recipe-placement.v1'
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
        $evRule = [string]$eventRename.rule
        if ($evRule -ceq 'vanilla-1211-modelbakery-missing-item-model-to-2612-modelmanager') {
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
        } elseif ($evRule -ceq 'vanilla-1211-blockstatemodelloader-missing-variant-to-2612-modelmanager') {
            $blkParts = ([string]$eventRename.block).Split(':', 2)
            if ($blkParts.Count -eq 2) {
                $bNs, $bPath = $blkParts[0], $blkParts[1]
                $vProps = [string]$eventRename.variant
                $oldSuffix = " [minecraft/BlockStateModelLoader]: Exception loading blockstate definition: '${bNs}:blockstates/${bPath}.json' missing model for variant: '${bNs}:${bPath}#${vProps}'"
                $oldGameSuffix = " [net.minecraft.client.resources.model.BlockStateModelLoader/]: Exception loading blockstate definition: '${bNs}:blockstates/${bPath}.json' missing model for variant: '${bNs}:${bPath}#${vProps}'"
                $stateBracket = if ([string]::IsNullOrEmpty($vProps)) { '' } else { "[$vProps]" }
                if ($verbatim.EndsWith($oldSuffix, [StringComparison]::Ordinal)) {
                    $prefix = $verbatim.Substring(0, $verbatim.Length - $oldSuffix.Length)
                    $verbatim = "$prefix [minecraft/ModelManager]: Missing model for variant: 'Block{${bNs}:${bPath}}${stateBracket}'"
                } elseif ($verbatim.EndsWith($oldGameSuffix, [StringComparison]::Ordinal)) {
                    $prefix = $verbatim.Substring(0, $verbatim.Length - $oldGameSuffix.Length)
                    $verbatim = "$prefix [net.minecraft.client.resources.model.ModelManager/]: Missing model for variant: 'Block{${bNs}:${bPath}}${stateBracket}'"
                }
            }
        } elseif ($evRule -ceq 'vanilla-1211-spriteloader-texture-mip-limit-to-2612-atlas-drop') {
            $texParts = ([string]$eventRename.texture).Split(':', 2)
            if ($texParts.Count -eq 2) {
                $tNs, $tPath = $texParts[0], $texParts[1]
                $w = [int]$eventRename.width
                $h = [int]$eventRename.height
                $bFrom = [int]$eventRename.baselineFromMip
                $fromMip = [int]$eventRename.fromMip
                $toMip = [int]$eventRename.toMip
                $minPot = [int]$eventRename.minPowerOfTwo
                $atlas = [string]$eventRename.atlas
                $oldSuffix = " [minecraft/SpriteLoader]: Texture ${tNs}:$tPath with size ${w}x${h} limits mip level from $bFrom to $toMip"
                $oldGameSuffix = " [net.minecraft.client.renderer.texture.SpriteLoader/]: Texture ${tNs}:$tPath with size ${w}x${h} limits mip level from $bFrom to $toMip"
                if ($verbatim.EndsWith($oldSuffix, [StringComparison]::Ordinal)) {
                    $prefix = $verbatim.Substring(0, $verbatim.Length - $oldSuffix.Length)
                    $verbatim = "$prefix [minecraft/SpriteLoader]: ${atlas}: dropping miplevel from $fromMip to $toMip, because of minimum power of two: $minPot"
                } elseif ($verbatim.EndsWith($oldGameSuffix, [StringComparison]::Ordinal)) {
                    $prefix = $verbatim.Substring(0, $verbatim.Length - $oldGameSuffix.Length)
                    $verbatim = "$prefix [net.minecraft.client.renderer.texture.SpriteLoader/]: ${atlas}: dropping miplevel from $fromMip to $toMip, because of minimum power of two: $minPot"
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

function Test-ArchiveExternalMixinMissingRefmap([IO.Compression.ZipArchive]$Zip, [string]$ExpectedModId, [string]$ConfigName, [string]$RefmapName) {
    $tomlEntry = $Zip.GetEntry('META-INF/neoforge.mods.toml')
    if ($null -eq $tomlEntry) { return $false }
    $tomlText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $tomlEntry))
    $blocks = [regex]::Split(($tomlText -replace "`r`n", "`n"), '(?m)^\s*\[\[')
    $declaresMod = $false
    $declaresMixin = $false
    foreach ($blk in $blocks) {
        if ($blk -match '^mods\]\]' -and $blk -match '(?m)^\s*modId\s*=\s*["'']([^"'']+)["'']' -and $Matches[1] -ceq $ExpectedModId) {
            $declaresMod = $true
        }
        if ($blk -match '^mixins\]\]' -and $blk -match '(?m)^\s*config\s*=\s*["'']([^"'']+)["'']' -and $Matches[1] -ceq $ConfigName) {
            $declaresMixin = $true
        }
    }
    if (-not ($declaresMod -and $declaresMixin)) { return $false }
    $cfgEntry = $Zip.GetEntry($ConfigName)
    if ($null -eq $cfgEntry -or $null -ne $Zip.GetEntry($RefmapName)) { return $false }
    $cfgText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $cfgEntry))
    try { $cfgJson = $cfgText | ConvertFrom-Json } catch { return $false }
    return ($cfgJson.PSObject.Properties.Name -contains 'refmap') -and ([string]$cfgJson.refmap -ceq $RefmapName)
}

function Test-PrimaryJarExcludesMixinConfig([IO.Compression.ZipArchive]$TargetZip, [string]$ConfigName) {
    if ($null -ne $TargetZip.GetEntry($ConfigName)) { return $false }
    $tomlEntry = $TargetZip.GetEntry('META-INF/neoforge.mods.toml')
    if ($null -eq $tomlEntry) { return $true }
    $tomlText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $tomlEntry))
    $blocks = [regex]::Split(($tomlText -replace "`r`n", "`n"), '(?m)^\s*\[\[')
    foreach ($blk in $blocks) {
        if ($blk -match '^mixins\]\]' -and $blk -match '(?m)^\s*config\s*=\s*["'']([^"'']+)["'']' -and $Matches[1] -ceq $ConfigName) {
            return $false
        }
    }
    return $true
}

function Resolve-ExternalDevMixinRefmap([object[]]$GroupEntries) {
    $first = $GroupEntries[0]
    $descriptor = $first.dynamicDescriptor
    $cfgName = [string]$descriptor.config
    $refmapName = [string]$descriptor.refmap
    $consoleLines = @($GroupEntries | ForEach-Object { [string]$_.line })
    $consoleCount = $GroupEntries.Count
    $reasons = [Collections.Generic.List[string]]::new()

    $curParts = Get-LogEventParts $consoleLines[0] $true
    foreach ($entry in $GroupEntries) {
        $eParts = Get-LogEventParts $entry.line $true
        if ($null -eq $eParts -or $eParts.level -cne 'WARN' -or $entry.fatal) {
            $reasons.Add('the mixin refmap log line is not an isolated WARN event')
        }
    }

    $gameLineNums = @()
    if ([string]::IsNullOrWhiteSpace($GameLogPath) -or -not (Test-Path -LiteralPath $GameLogPath -PathType Leaf)) {
        $reasons.Add('the lane has no game log to attribute external mixin refmap warnings')
    } else {
        for ($i = 0; $i -lt $script:gameLog.Count; $i++) {
            $gParts = Get-LogEventParts $script:gameLog[$i] $true
            if ($null -eq $gParts) { continue }
            if ($gParts.thread -ceq $curParts.thread -and $gParts.level -ceq $curParts.level -and
                    $gParts.message -ceq $curParts.message -and
                    ($gParts.logger -ceq 'mixin/' -or $gParts.logger -ceq 'mixin')) {
                $gameLineNums += ($i + 1)
            }
        }
        if ($gameLineNums.Count -lt $consoleCount) {
            $reasons.Add("the game log holds the mixin refmap event $($gameLineNums.Count) times, the console $consoleCount times")
        }
    }

    $allForEnv = if ($script:gameLog.Count -gt 0) { $script:gameLog } else { $lines }
    $isDev = @($allForEnv | Where-Object { $_ -match '\[net\.neoforged\.fml\.loading\.FMLLoader/[^\]]*\]: Starting FancyModLoader version \S+ \([A-Z_]+ in DEV\)$' }).Count -eq 1
    if (-not $isDev) {
        $reasons.Add('run is not a FancyModLoader DEV environment')
    }

    $target = $script:harnessTarget
    if ($null -eq $target -or [string]::IsNullOrWhiteSpace([string]$target.modId) -or
            [string]::IsNullOrWhiteSpace([string]$target.loadedJarPath) -or
            -not (Test-Path -LiteralPath ([string]$target.loadedJarPath) -PathType Leaf) -or
            (Get-FileSha256 ([string]$target.loadedJarPath)) -cne [string]$target.jarSha256) {
        $reasons.Add('the harness receipt does not bind the target JAR')
    }

    $matched = [Collections.Generic.List[hashtable]]::new()
    if ($reasons.Count -eq 0) {
        $targetArchive = [IO.Compression.ZipFile]::OpenRead([string]$target.loadedJarPath)
        try {
            if (-not (Test-PrimaryJarExcludesMixinConfig $targetArchive $cfgName)) {
                $reasons.Add("the target JAR defines or declares mixin config $cfgName")
            } else {
                # 1. Inspect nested jarJar archives listed by FML classloader.
                $sourceLines = if ($script:gameLog.Count -gt 0) { $script:gameLog } else { $lines }
                $seenKeys = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
                for ($idx = 0; $idx -lt $sourceLines.Count; $idx++) {
                    if ($sourceLines[$idx] -notmatch '\[net\.neoforged\.fml\.loading\.FMLLoader/[^\]]*\]: Building game content classloader:\s*$') { continue }
                    for ($j = $idx + 1; $j -lt $sourceLines.Count; $j++) {
                        if ($sourceLines[$j] -notmatch '^ - ([a-z][a-z0-9_.]*) \((.*)\)$') { break }
                        $mId, $src = $Matches[1], $Matches[2]
                        if ($mId -ceq [string]$target.modId -or $mId -in @('minecraft', 'neoforge', 'mixinextras.neoforge', 'exact_jar_validation')) { continue }
                        if ($src -cmatch '^jar\(([^()>]+?) > ([^()>]+?)\)$') {
                            $outerSpec, $nestedName = $Matches[1], $Matches[2]
                            if ($outerSpec -cmatch '(?:^|/)target-under-test\.jar$' -or
                                    ($target.expectedJarPath -and $outerSpec -ceq ([string]$target.expectedJarPath).Replace('\', '/'))) {
                                $nestedPath = "META-INF/jarjar/$nestedName"
                                $nestedEntry = $targetArchive.GetEntry($nestedPath)
                                if ($null -ne $nestedEntry) {
                                    $nestedBytes = Get-EntryBytes $nestedEntry
                                    $nestedSha = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($nestedBytes)).ToLowerInvariant()
                                    $ms = [IO.MemoryStream]::new($nestedBytes)
                                    try {
                                        $nestedZip = [IO.Compression.ZipArchive]::new($ms, [IO.Compression.ZipArchiveMode]::Read)
                                        try {
                                            if (Test-ArchiveExternalMixinMissingRefmap $nestedZip $mId $cfgName $refmapName) {
                                                $dedup = "$mId|$nestedSha"
                                                if ($seenKeys.Add($dedup)) {
                                                    $matched.Add(@{
                                                        origin = 'targetJarJar'
                                                        depModId = $mId
                                                        nestedEntry = $nestedPath
                                                        nestedSha256 = $nestedSha
                                                    })
                                                }
                                            }
                                        } finally { $nestedZip.Dispose() }
                                    } finally { $ms.Dispose() }
                                }
                            }
                        }
                    }
                }
                # 2. Inspect external regular JARs in runtimeModJarInventory.
                $inventory = if ($target.PSObject.Properties.Name -contains 'runtimeModJarInventory') { @($target.runtimeModJarInventory) } else { @() }
                foreach ($inv in @($inventory | Where-Object { $_.regularJar -eq $true -and [string]$_.modId -cne [string]$target.modId })) {
                    $invId = [string]$inv.modId
                    $invPath = [string]$inv.path
                    $invSha = [string]$inv.sha256
                    if ([string]::IsNullOrWhiteSpace($invPath) -or -not (Test-Path -LiteralPath $invPath -PathType Leaf)) { continue }
                    if ((Get-FileSha256 $invPath) -cne $invSha) {
                        $reasons.Add("runtime dependency JAR changed: $invId")
                        continue
                    }
                    $depZip = [IO.Compression.ZipFile]::OpenRead($invPath)
                    try {
                        if (Test-ArchiveExternalMixinMissingRefmap $depZip $invId $cfgName $refmapName) {
                            # FML's nested archive and its extracted inventory path can name the same bytes.
                            $dedup = "$invId|$invSha"
                            if ($seenKeys.Add($dedup)) {
                                $matched.Add(@{
                                    origin = 'runtimeModJarInventory'
                                    depModId = $invId
                                    depJarSha256 = $invSha
                                })
                            }
                        }
                    } finally { $depZip.Dispose() }
                }
            }
        } finally { $targetArchive.Dispose() }
        if ($matched.Count -eq 0 -and $reasons.Count -eq 0) {
            $reasons.Add("no external dependency JAR declares mixin config $cfgName with missing refmap $refmapName")
        } elseif ($matched.Count -gt 1) {
            $reasons.Add("ambiguous external dependency owners for mixin config $cfgName")
        } elseif ($consoleCount -gt 1) {
            $reasons.Add("mixin refmap warning logged $consoleCount times for one dependency archive")
        }
    }

    if ($matched.Count -eq 1 -and $reasons.Count -eq 0) {
        $chosen = $matched[0]
        $ev = [ordered]@{
            kind = 'external-dependency-dev-mixin-refmap'
            rule = $ExternalMixinRefmapRule
            origin = [string]$chosen.origin
            depModId = [string]$chosen.depModId
            targetModId = [string]$target.modId
            targetJarSha256 = [string]$target.jarSha256
            mixinConfig = $cfgName
            refmap = $refmapName
            gameLogLines = @($gameLineNums)
            note = "DEV-only missing mixin refmap '$refmapName' for $cfgName proved against external dependency mod $($chosen.depModId) ($($chosen.origin))."
        }
        if ($chosen.origin -ceq 'targetJarJar') {
            $ev.nestedEntry = [string]$chosen.nestedEntry
            $ev.nestedSha256 = [string]$chosen.nestedSha256
        } else {
            $ev.depJarSha256 = [string]$chosen.depJarSha256
        }
        return @{
            conditionId = "external-dep-dev-mixin-refmap:$($chosen.depModId):$cfgName"
            reasons = @()
            evidence = $ev
        }
    }
    return @{
        conditionId = "external-dep-dev-mixin-refmap:unverified:$cfgName"
        reasons = @($reasons)
        evidence = $null
    }
}

function Collect-IngredientTagIds([object]$Node, [Collections.Generic.List[string]]$Out) {
    if ($null -eq $Node) { return }
    if ($Node -is [string]) {
        if ($Node -cmatch '^#([a-z0-9_.-]+):([a-z0-9_./-]+)$') {
            $tagId = "$($Matches[1]):$($Matches[2])"
            if (-not $Out.Contains($tagId)) { $Out.Add($tagId) }
        }
        return
    }
    if ($Node -is [Collections.IDictionary]) {
        foreach ($val in $Node.Values) {
            Collect-IngredientTagIds $val $Out
        }
        return
    }
    if ($Node -is [Collections.IEnumerable]) {
        foreach ($item in $Node) {
            Collect-IngredientTagIds $item $Out
        }
    }
}

function Resolve-EmptyTagRecipePlacement([object[]]$GroupEntries) {
    $first = $GroupEntries[0]
    $descriptor = $first.dynamicDescriptor
    $rNs = [string]$descriptor.recipeNs
    $rPath = [string]$descriptor.recipePath
    $recipeId = "${rNs}:${rPath}"
    $recipeEntry = "data/$rNs/recipe/$rPath.json"
    $allowedThreads = '^(?:main|Server thread|Render thread|Worker-Main-\d+)$'
    $expectedMsg = "Recipe $recipeId can't be placed due to empty ingredients and will be ignored"
    $consoleLines = @($GroupEntries | ForEach-Object { [string]$_.line })
    $consoleCount = $GroupEntries.Count
    $reasons = [Collections.Generic.List[string]]::new()

    $curParts = Get-LogEventParts $consoleLines[0] $true
    foreach ($entry in $GroupEntries) {
        $eParts = Get-LogEventParts $entry.line $true
        if ($null -eq $eParts -or $eParts.level -cne 'WARN' -or $entry.fatal -or
                $eParts.logger -cne 'minecraft/RecipeManager' -or
                $eParts.thread -cnotmatch $allowedThreads -or
                $eParts.message -cne $expectedMsg) {
            $reasons.Add('the empty-ingredient recipe log line is not an isolated RecipeManager WARN event')
        }
    }

    $gameLineNums = @()
    if ([string]::IsNullOrWhiteSpace($GameLogPath) -or -not (Test-Path -LiteralPath $GameLogPath -PathType Leaf)) {
        $reasons.Add('the lane has no game log to attribute empty-ingredient recipe warnings')
    } else {
        $gameLineNums = @(Find-MatchingGameLines $curParts 'RecipeManager')
        if ($gameLineNums.Count -lt $consoleCount) {
            $reasons.Add("the game log holds the empty-ingredient recipe warning $($gameLineNums.Count) times, the console $consoleCount times")
        }
    }

    $target = $script:harnessTarget
    if ($null -eq $target -or [string]::IsNullOrWhiteSpace([string]$target.modId) -or
            [string]::IsNullOrWhiteSpace([string]$target.loadedJarPath) -or
            -not (Test-Path -LiteralPath ([string]$target.loadedJarPath) -PathType Leaf) -or
            (Get-FileSha256 ([string]$target.loadedJarPath)) -cne [string]$target.jarSha256) {
        $reasons.Add('the harness receipt does not bind the target JAR')
    }

    $verifiedEvidence = $null
    if ($reasons.Count -eq 0) {
        $archives = [Collections.Generic.List[hashtable]]::new()
        $seenPaths = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
        $targetResolved = [IO.Path]::GetFullPath([string]$target.loadedJarPath)
        [void]$seenPaths.Add($targetResolved)
        $archives.Add(@{
            origin = 'target'
            ownerModId = [string]$target.modId
            path = $targetResolved
            sha256 = [string]$target.jarSha256
        })
        $inventory = if ($target.PSObject.Properties.Name -contains 'runtimeModJarInventory') { @($target.runtimeModJarInventory) } else { @() }
        foreach ($inv in @($inventory | Where-Object { $_.regularJar -eq $true })) {
            $invPathRaw = [string]$inv.path
            if ([string]::IsNullOrWhiteSpace($invPathRaw) -or -not (Test-Path -LiteralPath $invPathRaw -PathType Leaf)) {
                $reasons.Add("runtime dependency JAR is missing: $($inv.modId)")
                continue
            }
            $invResolved = [IO.Path]::GetFullPath($invPathRaw)
            if (-not $seenPaths.Add($invResolved)) { continue }
            $invSha = [string]$inv.sha256
            if ((Get-FileSha256 $invResolved) -cne $invSha) {
                $reasons.Add("runtime dependency JAR changed: $($inv.modId)")
                continue
            }
            $archives.Add(@{
                origin = 'runtimeModJarInventory'
                ownerModId = [string]$inv.modId
                path = $invResolved
                sha256 = $invSha
            })
        }

        $owners = [Collections.Generic.List[hashtable]]::new()
        foreach ($arch in $archives) {
            $zip = [IO.Compression.ZipFile]::OpenRead($arch.path)
            try {
                $entry = $zip.GetEntry($recipeEntry)
                if ($null -ne $entry) {
                    $owners.Add(@{
                        archive = $arch
                        recipeSha = (Get-EntrySha256 $entry)
                        recipeText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $entry))
                    })
                }
            } finally { $zip.Dispose() }
        }

        if ($owners.Count -eq 0) {
            $reasons.Add("no bound regular JAR defines $recipeEntry")
        } elseif ($owners.Count -gt 1) {
            $reasons.Add("multiple bound regular JARs define $recipeEntry")
        } elseif ($reasons.Count -eq 0) {
            $ownerInfo = $owners[0]
            $ownerArch = $ownerInfo.archive
            try {
                $recipeDoc = $ownerInfo.recipeText | ConvertFrom-Json -AsHashtable
            } catch {
                $recipeDoc = $null
            }
            if ($null -eq $recipeDoc -or -not ($recipeDoc -is [Collections.IDictionary])) {
                $reasons.Add("$recipeEntry is not a valid JSON object")
            } else {
                $candidateTags = [Collections.Generic.List[string]]::new()
                foreach ($field in @('key', 'ingredients', 'ingredient', 'base', 'template', 'addition')) {
                    if ($recipeDoc.ContainsKey($field)) {
                        Collect-IngredientTagIds $recipeDoc[$field] $candidateTags
                    }
                }
                $nonVanillaTags = @($candidateTags | Where-Object { -not $_.StartsWith('minecraft:', [StringComparison]::Ordinal) })
                if ($nonVanillaTags.Count -eq 0) {
                    $reasons.Add("$recipeEntry references no non-vanilla ingredient tag")
                } else {
                    foreach ($tagId in $nonVanillaTags) {
                        $tNs, $tPath = $tagId.Split(':', 2)
                        $tagEntry = "data/$tNs/tags/item/$tPath.json"
                        $tagSha = $null
                        $ownerHasEmptyTag = $false
                        $otherPopulated = $false
                        $inputPopulated = $false

                        foreach ($arch in $archives) {
                            $zip = [IO.Compression.ZipFile]::OpenRead($arch.path)
                            try {
                                $tEntry = $zip.GetEntry($tagEntry)
                                if ($arch.path -ceq $ownerArch.path) {
                                    if ($null -eq $tEntry) { continue }
                                    $tagSha = Get-EntrySha256 $tEntry
                                    $tagText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $tEntry))
                                    try { $tagDoc = $tagText | ConvertFrom-Json -AsHashtable } catch { $tagDoc = $null }
                                    if ($null -ne $tagDoc -and ($tagDoc -is [Collections.IDictionary]) -and
                                            $tagDoc.ContainsKey('replace') -and $tagDoc['replace'] -is [bool] -and $tagDoc['replace'] -eq $false -and
                                            $tagDoc.ContainsKey('values') -and @($tagDoc['values']).Count -eq 0) {
                                        $ownerHasEmptyTag = $true
                                    }
                                } elseif ($null -ne $tEntry) {
                                    $otherText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $tEntry))
                                    try { $otherDoc = $otherText | ConvertFrom-Json -AsHashtable } catch { $otherDoc = $null }
                                    if ($null -eq $otherDoc -or -not ($otherDoc -is [Collections.IDictionary]) -or
                                            -not $otherDoc.ContainsKey('values') -or @($otherDoc['values']).Count -ne 0) {
                                        $otherPopulated = $true
                                    }
                                }
                            } finally { $zip.Dispose() }
                        }

                        if ($ownerArch.origin -ceq 'target' -and
                                -not [string]::IsNullOrWhiteSpace($InputModuleRoot) -and
                                (Test-Path -LiteralPath $InputModuleRoot -PathType Container)) {
                            foreach ($inCandidateRel in @($tagEntry, "data/$tNs/tags/items/$tPath.json")) {
                                $inPath = Find-InputResource $InputModuleRoot $inCandidateRel
                                if ($null -eq $inPath) { continue }
                                try {
                                    $inDoc = ([Text.UTF8Encoding]::new($false, $true).GetString([IO.File]::ReadAllBytes($inPath))) | ConvertFrom-Json -AsHashtable
                                } catch {
                                    $inDoc = $null
                                }
                                if ($null -eq $inDoc -or -not ($inDoc -is [Collections.IDictionary]) -or
                                        -not $inDoc.ContainsKey('values') -or @($inDoc['values']).Count -ne 0) {
                                    $inputPopulated = $true
                                }
                            }
                        }

                        if ($ownerHasEmptyTag -and -not $otherPopulated -and -not $inputPopulated) {
                            $verifiedEvidence = [ordered]@{
                                kind = 'unpopulated-optional-tag-recipe-placement'
                                rule = $EmptyTagRecipeRule
                                origin = $ownerArch.origin
                                ownerModId = $ownerArch.ownerModId
                                ownerJarSha256 = $ownerArch.sha256
                                targetModId = [string]$target.modId
                                targetJarSha256 = [string]$target.jarSha256
                                recipeId = $recipeId
                                recipeEntry = $recipeEntry
                                recipeSha256 = $ownerInfo.recipeSha
                                emptyTagId = $tagId
                                emptyTagEntry = $tagEntry
                                emptyTagSha256 = $tagSha
                                gameLogLines = @($gameLineNums)
                                note = "Inherited 1.21.1 unpopulated optional tag ingredient (#$tagId) in recipe $recipeId; 1.21.1 RecipeManager kept empty-tag recipes silently, whereas 26.1.2 RecipeManager#finalizeRecipeLoading logs an empty-ingredient warning and ignores the unplaceable recipe."
                            }
                            break
                        }
                    }
                    if ($null -eq $verifiedEvidence) {
                        $reasons.Add("$recipeEntry has no empty optional item tag fallback proven unpopulated across loaded JARs and 1.21.1 input")
                    }
                }
            }
        }
    }

    if ($null -ne $verifiedEvidence -and $reasons.Count -eq 0) {
        return @{
            conditionId = "inherited-1211-empty-tag-recipe:$recipeId"
            reasons = @()
            evidence = $verifiedEvidence
        }
    }
    return @{
        conditionId = "inherited-1211-empty-tag-recipe:unverified:$recipeId"
        reasons = @($reasons)
        evidence = $null
    }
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
    $atlasMipTexNs = $null
    $atlasMipTexPath = $null
    $atlasMipWidth = 0
    $atlasMipHeight = 0
    if ($grammar -ceq 'missing-item-model') {
        $iNs = [string]$descriptor.itemNs
        $iPath = [string]$descriptor.itemPath
        $expectedBaseMsg = "Unable to load model: '${iNs}:item/$iPath' referenced from: ${iNs}:item/${iPath}: java.io.FileNotFoundException: ${iNs}:models/item/$iPath.json"
        $expectedBaseClass = 'ModelBakery'
        $platformEventRename = [ordered]@{
            rule = 'vanilla-1211-modelbakery-missing-item-model-to-2612-modelmanager'
            item = "${iNs}:$iPath"
        }
    } elseif ($grammar -ceq 'missing-blockstate-variant') {
        $bNs = [string]$descriptor.blockNs
        $bPath = [string]$descriptor.blockPath
        $vProps = [string]$descriptor.variantProps
        if ($null -eq $target -or $bNs -cne [string]$target.modId) {
            $reasons.Add("missing blockstate variant block '$bNs`:$bPath' does not belong to target mod")
        }
        $expectedBaseMsg = "Exception loading blockstate definition: '${bNs}:blockstates/${bPath}.json' missing model for variant: '${bNs}:${bPath}#${vProps}'"
        $expectedBaseClass = 'BlockStateModelLoader'
        $platformEventRename = [ordered]@{
            rule = 'vanilla-1211-blockstatemodelloader-missing-variant-to-2612-modelmanager'
            block = "${bNs}:$bPath"
            variant = $vProps
        }
    } elseif ($grammar -ceq 'atlas-miplevel-drop') {
        $fromMip = [int]$descriptor.fromMip
        $toMip = [int]$descriptor.toMip
        $minPot = [int]$descriptor.minPowerOfTwo
        if ($toMip -lt 0 -or $fromMip -le $toMip -or (1 -shl $toMip) -ne $minPot) {
            $reasons.Add("inconsistent miplevel drop parameters: $fromMip -> $toMip (minPot=$minPot)")
        }
        $expectedBaseClass = 'SpriteLoader'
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
        if ($grammar -ceq 'atlas-miplevel-drop' -and $null -ne $target -and -not [string]::IsNullOrWhiteSpace([string]$target.modId)) {
            $targetMod = [string]$target.modId
            $fromMip = [int]$descriptor.fromMip
            $toMip = [int]$descriptor.toMip
            $minPot = [int]$descriptor.minPowerOfTwo
            $mipTexRegex = "^Texture ([a-z0-9_.-]+):([a-z0-9_./-]+) with size (\d+)x(\d+) limits mip level from (\d+) to $toMip$"
            $runMatches = [Collections.Generic.Dictionary[string, object]]::new([StringComparer]::Ordinal)
            foreach ($rLine in $lines) {
                $rp = Get-LogEventParts $rLine $true
                if ($null -eq $rp -or $rp.level -cne 'WARN' -or $rp.logger -cne 'minecraft/SpriteLoader') { continue }
                $rm = [Text.RegularExpressions.Regex]::Match($rp.message, $mipTexRegex)
                if (-not $rm.Success) { continue }
                if ($rm.Groups[1].Value -cne $targetMod) { continue }
                $rw = [int]$rm.Groups[3].Value
                $rh = [int]$rm.Groups[4].Value
                $rFrom = [int]$rm.Groups[5].Value
                $rMinPot = [Math]::Min(($rw -band (-$rw)), ($rh -band (-$rh)))
                if ($rFrom -le $fromMip -and $rFrom -gt $toMip -and $rMinPot -eq $minPot) {
                    $keyTex = "$($rm.Groups[1].Value):$($rm.Groups[2].Value)|${rw}x${rh}"
                    $runMatches[$keyTex] = @{ ns = $rm.Groups[1].Value; path = $rm.Groups[2].Value; w = $rw; h = $rh }
                }
            }
            $baseMatches = [Collections.Generic.List[object]]::new()
            foreach ($bLine in $script:acceptedClientLines) {
                $bp = Get-LogEventParts $bLine $true
                if ($null -eq $bp -or $bp.level -cne 'WARN' -or -not ($bp.logger -ceq 'minecraft/SpriteLoader' -or $bp.logger.TrimEnd('/').EndsWith('.SpriteLoader', [StringComparison]::Ordinal))) { continue }
                $bm = [Text.RegularExpressions.Regex]::Match($bp.message, $mipTexRegex)
                if (-not $bm.Success) { continue }
                $bw = [int]$bm.Groups[3].Value
                $bh = [int]$bm.Groups[4].Value
                $bFrom = [int]$bm.Groups[5].Value
                $keyTex = "$($bm.Groups[1].Value):$($bm.Groups[2].Value)|${bw}x${bh}"
                if ($runMatches.ContainsKey($keyTex) -and $bFrom -le $fromMip -and $bFrom -gt $toMip) {
                    $baseMatches.Add(@{ ns = $bm.Groups[1].Value; path = $bm.Groups[2].Value; w = $bw; h = $bh; bFrom = $bFrom })
                }
            }
            if ($baseMatches.Count -eq 1) {
                $chosen = $baseMatches[0]
                $atlasMipTexNs = [string]$chosen.ns
                $atlasMipTexPath = [string]$chosen.path
                $atlasMipWidth = [int]$chosen.w
                $atlasMipHeight = [int]$chosen.h
                $expectedBaseMsg = "Texture ${atlasMipTexNs}:${atlasMipTexPath} with size ${atlasMipWidth}x${atlasMipHeight} limits mip level from $($chosen.bFrom) to $toMip"
                $platformEventRename = [ordered]@{
                    rule = 'vanilla-1211-spriteloader-texture-mip-limit-to-2612-atlas-drop'
                    atlas = [string]$descriptor.atlas
                    texture = "${atlasMipTexNs}:$atlasMipTexPath"
                    width = $atlasMipWidth
                    height = $atlasMipHeight
                    baselineFromMip = [int]$chosen.bFrom
                    fromMip = $fromMip
                    toMip = $toMip
                    minPowerOfTwo = $minPot
                }
            } else {
                $reasons.Add("the 1.21.1 baseline does not uniquely match a target SpriteLoader mip-limit texture dropping to $toMip (matches=$($baseMatches.Count))")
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
                'missing-blockstate-variant' {
                    $bNs = [string]$descriptor.blockNs
                    $bPath = [string]$descriptor.blockPath
                    $vProps = [string]$descriptor.variantProps
                    $bsEntry = "assets/$bNs/blockstates/$bPath.json"
                    $checked = & $addCheckedResource $bsEntry
                    if ($null -ne $checked) { $checkedResources += $checked }
                    $jarBsEntry = $archive.GetEntry($bsEntry)
                    if ($null -ne $jarBsEntry) {
                        $bsText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $jarBsEntry))
                        try { $bsDoc = $bsText | ConvertFrom-Json -AsHashtable } catch { $bsDoc = $null }
                        if ($null -eq $bsDoc -or -not ($bsDoc -is [Collections.IDictionary]) -or
                                $bsDoc.ContainsKey('multipart') -or
                                -not $bsDoc.ContainsKey('variants') -or
                                -not ($bsDoc['variants'] -is [Collections.IDictionary])) {
                            $reasons.Add("$bsEntry is not a variants blockstate JSON")
                        } else {
                            $stateProps = Parse-BlockStateProps $vProps
                            $covered = $false
                            foreach ($vk in $bsDoc['variants'].Keys) {
                                if (Test-VariantKeyCoversProps ([string]$vk) $stateProps) {
                                    $covered = $true
                                    break
                                }
                            }
                            if ($covered) {
                                $reasons.Add("$bsEntry already defines variant '$vProps'")
                            }
                        }
                    }
                }
                'atlas-miplevel-drop' {
                    if ([string]::IsNullOrWhiteSpace($atlasMipTexNs) -or [string]::IsNullOrWhiteSpace($atlasMipTexPath)) {
                        $reasons.Add('no target mipmap-limiting texture identified')
                    } else {
                        $cleanPath = if ($atlasMipTexPath.EndsWith('.png', [StringComparison]::OrdinalIgnoreCase)) {
                            $atlasMipTexPath.Substring(0, $atlasMipTexPath.Length - 4)
                        } else { $atlasMipTexPath }
                        $texEntry = "assets/$atlasMipTexNs/textures/$cleanPath.png"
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
                                $actualPot = [Math]::Min(($w -band (-$w)), ($h -band (-$h)))
                                if ($w -ne $atlasMipWidth -or $h -ne $atlasMipHeight -or $actualPot -ne [int]$descriptor.minPowerOfTwo) {
                                    $reasons.Add("$texEntry PNG ${w}x${h} (minPot=$actualPot) differs from logged ${atlasMipWidth}x${atlasMipHeight} (minPot=$($descriptor.minPowerOfTwo))")
                                }
                            }
                        }
                    }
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

# Detect severity independently of the parser for exact platform notices.
# A missing thread or logger must never hide an unclassified diagnostic.
$fatalPatterns = @(
    '\[(?:[^\]]*/)?(?:ERROR|FATAL|SEVERE)\]',
    '^\s*(?:ERROR|FATAL|SEVERE)\b',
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
    '\[(?:[^\]]*/)?WARN(?:ING)?\]',
    '^\s*WARN(?:ING)?\b'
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
function Parse-BlockStateProps([string]$PropsText) {
    $map = @{}
    if ([string]::IsNullOrWhiteSpace($PropsText)) { return $map }
    foreach ($part in ($PropsText -split ',')) {
        $trimmed = $part.Trim()
        if ($trimmed -eq '') { continue }
        $kv = $trimmed.Split('=', 2)
        if ($kv.Count -eq 2) { $map[$kv[0].Trim()] = $kv[1].Trim() }
    }
    return $map
}

function Test-VariantKeyCoversProps([string]$VariantKey, [hashtable]$StateProps) {
    $vMap = Parse-BlockStateProps $VariantKey
    foreach ($k in $vMap.Keys) {
        if (-not $StateProps.ContainsKey($k) -or $StateProps[$k] -cne $vMap[$k]) {
            return $false
        }
    }
    return $true
}

function Collect-BlockStateModelRefs([object]$ApplyNode, [Collections.Generic.List[string]]$Out) {
    if ($null -eq $ApplyNode) { return }
    if ($ApplyNode -is [Collections.IDictionary]) {
        if ($ApplyNode.ContainsKey('model') -and $ApplyNode['model'] -is [string]) {
            $raw = [string]$ApplyNode['model']
            $norm = if ($raw.Contains(':')) { $raw } else { "minecraft:$raw" }
            if (-not $Out.Contains($norm)) { $Out.Add($norm) }
        }
        return
    }
    if ($ApplyNode -is [Collections.IEnumerable] -and -not ($ApplyNode -is [string])) {
        foreach ($item in $ApplyNode) {
            Collect-BlockStateModelRefs $item $Out
        }
    }
}

function ConvertTo-CanonicalJsonString([object]$Node) {
    if ($null -eq $Node) { return 'null' }
    if ($Node -is [bool]) { return $(if ($Node) { 'true' } else { 'false' }) }
    if ($Node -is [string]) { return (ConvertTo-Json -InputObject $Node -Compress) }
    if ($Node -is [sbyte] -or $Node -is [byte] -or $Node -is [int16] -or $Node -is [uint16] -or
            $Node -is [int] -or $Node -is [uint32] -or $Node -is [long] -or $Node -is [uint64]) {
        return ([Convert]::ToInt64($Node)).ToString([Globalization.CultureInfo]::InvariantCulture)
    }
    if ($Node -is [single] -or $Node -is [double] -or $Node -is [decimal]) {
        return ([Convert]::ToDouble($Node)).ToString('R', [Globalization.CultureInfo]::InvariantCulture)
    }
    if ($Node -is [Collections.IDictionary]) {
        $keys = @($Node.Keys | Sort-Object { [string]$_ } -CaseSensitive)
        $parts = foreach ($k in $keys) {
            $ek = ConvertTo-Json -InputObject ([string]$k) -Compress
            $ev = ConvertTo-CanonicalJsonString $Node[$k]
            "${ek}:${ev}"
        }
        return '{' + ($parts -join ',') + '}'
    }
    if ($Node -is [Collections.IEnumerable]) {
        $items = foreach ($item in $Node) { ConvertTo-CanonicalJsonString $item }
        return '[' + ($items -join ',') + ']'
    }
    return (ConvertTo-Json -InputObject ([string]$Node) -Compress)
}

function Get-LightLevelInt([object]$Value, [ref]$Ok) {
    if ($null -eq $Value) { return 0 }
    if ($Value -is [bool] -or $Value -is [string]) { $Ok.Value = $false; return 0 }
    if ($Value -is [int] -or $Value -is [long] -or $Value -is [int16] -or $Value -is [byte] -or
            $Value -is [uint16] -or $Value -is [uint32]) {
        $iv = [Convert]::ToInt64($Value)
        if ($iv -lt 0 -or $iv -gt 15) { $Ok.Value = $false; return 0 }
        return [int]$iv
    }
    $Ok.Value = $false
    return 0
}

function ConvertTo-Neo2612FaceData([object]$Data) {
    if ($null -eq $Data -or -not ($Data -is [Collections.IDictionary])) { return $null }
    $allowedKeys = @('color', 'block_light', 'sky_light', 'ambient_occlusion')
    foreach ($k in $Data.Keys) {
        if ([string]$k -cnotin $allowedKeys) { return $null }
    }
    $okB = $true
    $okS = $true
    $bVal = if ($Data.ContainsKey('block_light')) { Get-LightLevelInt $Data['block_light'] ([ref]$okB) } else { 0 }
    $sVal = if ($Data.ContainsKey('sky_light')) { Get-LightLevelInt $Data['sky_light'] ([ref]$okS) } else { 0 }
    if (-not $okB -or -not $okS -or $bVal -ne $sVal -or ($bVal -ne 0 -and $bVal -ne 15)) {
        return $null
    }
    $out = @{}
    if ($Data.ContainsKey('color')) { $out['color'] = $Data['color'] }
    if ($bVal -ne 0) { $out['light_emission'] = $bVal }
    if ($Data.ContainsKey('ambient_occlusion')) { $out['ambient_occlusion'] = $Data['ambient_occlusion'] }
    return $out
}

function ConvertTo-Neo2612FaceDataModel([object]$Model) {
    if ($null -eq $Model -or -not ($Model -is [Collections.IDictionary])) { return $null }
    $result = @{}
    foreach ($k in $Model.Keys) { $result[$k] = $Model[$k] }
    if ($Model.ContainsKey('elements') -and $Model['elements'] -is [Collections.IEnumerable] -and -not ($Model['elements'] -is [string])) {
        $newElements = [Collections.Generic.List[object]]::new()
        foreach ($el in $Model['elements']) {
            if (-not ($el -is [Collections.IDictionary])) { $newElements.Add($el); continue }
            $mEl = @{}
            foreach ($ek in $el.Keys) { $mEl[$ek] = $el[$ek] }
            if ($el.ContainsKey('neoforge_data')) {
                $conv = ConvertTo-Neo2612FaceData $el['neoforge_data']
                if ($null -eq $conv) { return $null }
                $mEl['neoforge_data'] = $conv
            }
            if ($el.ContainsKey('faces') -and $el['faces'] -is [Collections.IDictionary]) {
                $mFaces = @{}
                foreach ($side in $el['faces'].Keys) {
                    $face = $el['faces'][$side]
                    if ($face -is [Collections.IDictionary] -and $face.ContainsKey('neoforge_data')) {
                        $fConv = ConvertTo-Neo2612FaceData $face['neoforge_data']
                        if ($null -eq $fConv) { return $null }
                        $mFace = @{}
                        foreach ($fk in $face.Keys) { $mFace[$fk] = $face[$fk] }
                        $mFace['neoforge_data'] = $fConv
                        $mFaces[$side] = $mFace
                    } else {
                        $mFaces[$side] = $face
                    }
                }
                $mEl['faces'] = $mFaces
            }
            $newElements.Add($mEl)
        }
        $result['elements'] = @($newElements)
    }
    foreach ($nestedKey in @('children', 'perspectives')) {
        if ($Model.ContainsKey($nestedKey) -and $Model[$nestedKey] -is [Collections.IDictionary]) {
            $mNested = @{}
            foreach ($nk in $Model[$nestedKey].Keys) {
                $child = $Model[$nestedKey][$nk]
                if ($child -is [Collections.IDictionary]) {
                    $mChild = ConvertTo-Neo2612FaceDataModel $child
                    if ($null -eq $mChild) { return $null }
                    $mNested[$nk] = $mChild
                } else {
                    $mNested[$nk] = $child
                }
            }
            $result[$nestedKey] = $mNested
        }
    }
    if ($Model.ContainsKey('base') -and $Model['base'] -is [Collections.IDictionary]) {
        $mBase = ConvertTo-Neo2612FaceDataModel $Model['base']
        if ($null -eq $mBase) { return $null }
        $result['base'] = $mBase
    }
    return $result
}

function Resolve-DynamicMissingModelTexture(
    [string]$ConsoleHeaderLine,
    [int]$ConsoleHeaderLineNum,
    [string]$ModelId,
    [string]$TextureId,
    [int]$ConsoleTextureLineNum
) {
    $reasons = [Collections.Generic.List[string]]::new()
    $curParts = Get-LogEventParts $ConsoleHeaderLine $true
    if ($null -eq $curParts -or $curParts.level -cne 'WARN' -or $curParts.logger -cne 'minecraft/ModelManager') {
        $reasons.Add('the missing-texture header line is not a ModelManager WARN event')
    }
    if ($ModelId -cnotmatch '^([a-z0-9_.-]+):([a-z0-9_./-]+)$') {
        $reasons.Add("invalid model identifier '$ModelId'")
        return @{ conditionId = "inherited-1211-missing-model-texture:invalid:$ModelId"; reasons = @($reasons); evidence = $null }
    }
    $mNs, $mPath = $Matches[1], $Matches[2]
    if ($TextureId -cnotmatch '^([a-z0-9_.-]+):([a-z0-9_./-]+)$') {
        $reasons.Add("invalid missing texture identifier '$TextureId'")
        return @{ conditionId = "inherited-1211-missing-model-texture:invalid:$TextureId"; reasons = @($reasons); evidence = $null }
    }
    $tNs, $tPath = $Matches[1], $Matches[2]

    $target = $script:harnessTarget
    if ($null -eq $target -or [string]::IsNullOrWhiteSpace([string]$target.modId) -or
            [string]::IsNullOrWhiteSpace([string]$target.loadedJarPath) -or
            -not (Test-Path -LiteralPath ([string]$target.loadedJarPath) -PathType Leaf) -or
            (Get-FileSha256 ([string]$target.loadedJarPath)) -cne [string]$target.jarSha256) {
        $reasons.Add('the harness receipt does not bind the target JAR')
    } elseif ($mNs -cne [string]$target.modId) {
        $reasons.Add("missing-texture model '$ModelId' does not belong to target mod $($target.modId)")
    }
    if ([string]::IsNullOrWhiteSpace($AcceptedClientLog) -or -not (Test-Path -LiteralPath $AcceptedClientLog -PathType Leaf)) {
        $reasons.Add('no -AcceptedClientLog baseline log was provided')
    }
    if ([string]::IsNullOrWhiteSpace($InputModuleRoot) -or -not (Test-Path -LiteralPath $InputModuleRoot -PathType Container)) {
        $reasons.Add('no -InputModuleRoot directory was provided')
    }

    $gameHeaderLineNum = 0
    $gameTextureLineNum = 0
    if ([string]::IsNullOrWhiteSpace($GameLogPath) -or -not (Test-Path -LiteralPath $GameLogPath -PathType Leaf)) {
        $reasons.Add('the lane has no game log to compare with the 1.21.1 baseline')
    } else {
        $expectedHeaderMsg = "Missing textures in model ${ModelId}:"
        for ($i = 0; $i -lt $script:gameLog.Count - 1; $i++) {
            $gp = Get-LogEventParts $script:gameLog[$i] $true
            if ($null -eq $gp -or $gp.thread -cne $curParts.thread -or $gp.level -cne 'WARN') { continue }
            if ($gp.logger -cne 'net.minecraft.client.resources.model.ModelManager/' -and -not ($gp.logger.TrimEnd('/').EndsWith('.ModelManager', [StringComparison]::Ordinal))) { continue }
            if ($gp.message -cne $expectedHeaderMsg) { continue }
            for ($j = $i + 1; $j -lt $script:gameLog.Count -and $script:gameLog[$j].StartsWith('    '); $j++) {
                if ($script:gameLog[$j].Trim() -ceq $TextureId) {
                    $gameHeaderLineNum = $i + 1
                    $gameTextureLineNum = $j + 1
                    break
                }
            }
            if ($gameHeaderLineNum -gt 0) { break }
        }
        if ($gameHeaderLineNum -eq 0) {
            $reasons.Add("the game log does not contain the Missing textures pair ($ModelId -> $TextureId)")
        }
    }

    $checkedResources = [Collections.Generic.List[object]]::new()
    $recordedEntries = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $texEntry = "assets/$tNs/textures/$tPath.png"
    $absentEntries = @($texEntry)
    $baselineSha = $null
    $baselineHeaderLine = 0
    $baselineTextureLine = 0
    $baselineModel = $null
    $baselineAtlasTex = $null

    if ($reasons.Count -eq 0) {
        $archive = [IO.Compression.ZipFile]::OpenRead([string]$target.loadedJarPath)
        try {
            $checkAndAddResource = {
                param([string]$EntryPath)
                $je = $archive.GetEntry($EntryPath)
                if ($null -eq $je) {
                    $reasons.Add("the target JAR is missing resource $EntryPath")
                    return $null
                }
                $aSha = Get-EntrySha256 $je
                $iPath = Find-InputResource $InputModuleRoot $EntryPath
                if ($null -eq $iPath) {
                    $reasons.Add("the 1.21.1 input has no resource $EntryPath")
                    return $null
                }
                $iSha = Get-FileSha256 $iPath
                $migratedRule = $null
                if ($aSha -cne $iSha) {
                    $matchedMigrated = $false
                    if ($EntryPath -cmatch '^assets/[a-z0-9_.-]+/models/[a-z0-9_./-]+\.json$') {
                        $jarJsonText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $je))
                        $inJsonText = [Text.UTF8Encoding]::new($false, $true).GetString([IO.File]::ReadAllBytes($iPath))
                        try { $jarJsonDoc = $jarJsonText | ConvertFrom-Json -AsHashtable } catch { $jarJsonDoc = $null }
                        try { $inJsonDoc = $inJsonText | ConvertFrom-Json -AsHashtable } catch { $inJsonDoc = $null }
                        $migratedDoc = if ($null -ne $inJsonDoc) { ConvertTo-Neo2612FaceDataModel $inJsonDoc } else { $null }
                        if ($null -ne $jarJsonDoc -and $null -ne $migratedDoc) {
                            $inCanon = ConvertTo-CanonicalJsonString $inJsonDoc
                            $migCanon = ConvertTo-CanonicalJsonString $migratedDoc
                            $jarCanon = ConvertTo-CanonicalJsonString $jarJsonDoc
                            if ($migCanon -cne $inCanon -and $migCanon -ceq $jarCanon) {
                                $migratedRule = $ExtraFaceDataModelRule
                                $matchedMigrated = $true
                            }
                        }
                    }
                    if (-not $matchedMigrated) {
                        $reasons.Add("target JAR resource $EntryPath ($aSha) differs from 1.21.1 input ($iSha)")
                    }
                }
                if ($recordedEntries.Add($EntryPath)) {
                    $rec = [ordered]@{
                        entry = $EntryPath
                        sha256 = $aSha
                        input = [ordered]@{ path = [IO.Path]::GetFullPath($iPath); sha256 = $iSha }
                    }
                    if ($null -ne $migratedRule) {
                        $rec.migratedRule = $migratedRule
                    }
                    $checkedResources.Add($rec)
                }
                return $je
            }

            $modelEntryPath = "assets/$mNs/models/$mPath.json"
            $visitedModels = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
            $curModelPath = $modelEntryPath
            $foundTexRef = $false
            while ($null -ne $curModelPath -and $visitedModels.Add($curModelPath)) {
                $mZipEntry = & $checkAndAddResource $curModelPath
                if ($null -eq $mZipEntry) { break }
                $mText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $mZipEntry))
                try { $mDoc = $mText | ConvertFrom-Json -AsHashtable } catch { $mDoc = $null }
                if ($null -eq $mDoc -or -not ($mDoc -is [Collections.IDictionary])) {
                    $reasons.Add("$curModelPath does not parse as a model JSON object")
                    break
                }
                if ($mDoc.ContainsKey('textures') -and $mDoc['textures'] -is [Collections.IDictionary]) {
                    foreach ($tv in $mDoc['textures'].Values) {
                        if ($tv -is [string]) {
                            $rawTv = [string]$tv
                            if ($rawTv.StartsWith('#', [StringComparison]::Ordinal)) { continue }
                            $normTv = if ($rawTv.Contains(':')) { $rawTv } else { "minecraft:$rawTv" }
                            if ($normTv -ceq $TextureId) {
                                $foundTexRef = $true
                                break
                            }
                        }
                    }
                }
                if ($foundTexRef) { break }
                if ($mDoc.ContainsKey('parent') -and $mDoc['parent'] -is [string]) {
                    $rawParent = [string]$mDoc['parent']
                    $normParent = if ($rawParent.Contains(':')) { $rawParent } else { "minecraft:$rawParent" }
                    $pNs, $pPath = $normParent.Split(':', 2)
                    if ($pNs -ceq $mNs) {
                        $curModelPath = "assets/$pNs/models/$pPath.json"
                    } else {
                        break
                    }
                } else {
                    break
                }
            }
            if (-not $foundTexRef) {
                $reasons.Add("$modelEntryPath does not reference missing texture '$TextureId'")
            }

            if ($null -ne $archive.GetEntry($texEntry)) { $reasons.Add("the target JAR holds $texEntry") }
            if ($null -ne (Find-InputResource $InputModuleRoot $texEntry)) { $reasons.Add("the 1.21.1 input holds $texEntry") }
            $inventory = if ($target.PSObject.Properties.Name -contains 'runtimeModJarInventory') { @($target.runtimeModJarInventory) } else { @() }
            foreach ($other in @($inventory | Where-Object { $_.regularJar -eq $true -and [string]$_.path -cne [string]$target.loadedJarPath })) {
                $oPath = [string]$other.path
                if (-not (Test-Path -LiteralPath $oPath -PathType Leaf) -or (Get-FileSha256 $oPath) -cne [string]$other.sha256) {
                    $reasons.Add("loaded JAR $($other.modId) is missing or changed")
                    continue
                }
                $oZip = [IO.Compression.ZipFile]::OpenRead($oPath)
                try {
                    if ($null -ne $oZip.GetEntry($texEntry)) {
                        $reasons.Add("loaded JAR $($other.modId) provides $texEntry")
                    }
                } finally { $oZip.Dispose() }
            }

            $baselineSha = Get-FileSha256 $AcceptedClientLog
            if ($null -eq $script:acceptedClientLines) {
                $script:acceptedClientLines = Read-StrictLines $AcceptedClientLog
            }
            $escapedMod = [regex]::Escape([string]$target.modId)
            $loadedBaseline = @($script:acceptedClientLines | Where-Object {
                $_ -match "Reloading ResourceManager:.*\bmod/$escapedMod\b" -or
                $_ -match "Found valid mod file .* with \{[^}]*\b$escapedMod\b"
            }).Count -gt 0
            if (-not $loadedBaseline) {
                $reasons.Add("the 1.21.1 baseline client log did not load $($target.modId)")
            } else {
                $escapedTex = [regex]::Escape($TextureId)
                for ($bi = 0; $bi -lt $script:acceptedClientLines.Count - 1; $bi++) {
                    $bp = Get-LogEventParts $script:acceptedClientLines[$bi] $true
                    if ($null -eq $bp -or $bp.level -cne 'WARN') { continue }
                    if ($bp.logger -cne 'minecraft/ModelManager' -and -not ($bp.logger.TrimEnd('/').EndsWith('.ModelManager', [StringComparison]::Ordinal))) { continue }
                    if ($bp.message -cnotmatch '^Missing textures in model (.+):$') { continue }
                    $bModelCandidate = $Matches[1]
                    $matchedAtlasTex = $null
                    $matchedTexLine = 0
                    for ($bj = $bi + 1; $bj -lt $script:acceptedClientLines.Count -and $script:acceptedClientLines[$bj].StartsWith('    '); $bj++) {
                        $trimmedTex = $script:acceptedClientLines[$bj].Trim()
                        if ($trimmedTex -cmatch "^([a-z0-9_.-]+:[a-z0-9_./-]+):${escapedTex}$") {
                            $matchedAtlasTex = $trimmedTex
                            $matchedTexLine = $bj + 1
                            break
                        }
                    }
                    if ($null -eq $matchedAtlasTex) { continue }
                    if ($bModelCandidate -ceq $ModelId) {
                        $baselineHeaderLine = $bi + 1
                        $baselineTextureLine = $matchedTexLine
                        $baselineModel = $bModelCandidate
                        $baselineAtlasTex = $matchedAtlasTex
                        break
                    }
                    if ($bModelCandidate -cmatch "^$([regex]::Escape($mNs)):([a-z0-9_./-]+)#([a-z0-9_=,]*)$") {
                        $bBlock, $bVariantProps = $Matches[1], $Matches[2]
                        $bsEntryPath = "assets/$mNs/blockstates/$bBlock.json"
                        $bsZipEntry = & $checkAndAddResource $bsEntryPath
                        if ($null -eq $bsZipEntry) { continue }
                        $bsText = [Text.UTF8Encoding]::new($false, $true).GetString((Get-EntryBytes $bsZipEntry))
                        try { $bsDoc = $bsText | ConvertFrom-Json -AsHashtable } catch { $bsDoc = $null }
                        if ($null -eq $bsDoc -or -not ($bsDoc -is [Collections.IDictionary])) { continue }
                        $bStateProps = Parse-BlockStateProps $bVariantProps
                        $linksToModel = $false
                        if ($bsDoc.ContainsKey('variants') -and $bsDoc['variants'] -is [Collections.IDictionary]) {
                            foreach ($vk in $bsDoc['variants'].Keys) {
                                if (-not (Test-VariantKeyCoversProps ([string]$vk) $bStateProps)) { continue }
                                $refs = [Collections.Generic.List[string]]::new()
                                Collect-BlockStateModelRefs $bsDoc['variants'][$vk] $refs
                                if ($refs.Contains($ModelId)) { $linksToModel = $true; break }
                            }
                        }
                        if (-not $linksToModel -and $bsDoc.ContainsKey('multipart') -and $bsDoc['multipart'] -is [Collections.IEnumerable]) {
                            foreach ($mp in $bsDoc['multipart']) {
                                if ($mp -is [Collections.IDictionary] -and $mp.ContainsKey('apply')) {
                                    $refs = [Collections.Generic.List[string]]::new()
                                    Collect-BlockStateModelRefs $mp['apply'] $refs
                                    if ($refs.Contains($ModelId)) { $linksToModel = $true; break }
                                }
                            }
                        }
                        if ($linksToModel) {
                            $baselineHeaderLine = $bi + 1
                            $baselineTextureLine = $matchedTexLine
                            $baselineModel = $bModelCandidate
                            $baselineAtlasTex = $matchedAtlasTex
                            break
                        }
                    }
                }
                if ($baselineHeaderLine -eq 0) {
                    $reasons.Add("no matching 1.21.1 baseline Missing textures WARN links to $ModelId -> $TextureId")
                }
            }
        } finally { $archive.Dispose() }
    }

    if ($reasons.Count -eq 0) {
        return @{
            conditionId = "inherited-1211-missing-model-texture:${ModelId}->${TextureId}"
            reasons = @()
            evidence = [ordered]@{
                kind = 'inherited-1211-missing-model-texture'
                rule = $MissingModelTextureRule
                targetModId = [string]$target.modId
                targetJarSha256 = [string]$target.jarSha256
                loadedJar = [ordered]@{ path = [IO.Path]::GetFullPath([string]$target.loadedJarPath); sha256 = [string]$target.jarSha256 }
                model = $ModelId
                texture = $TextureId
                baselineLog = [ordered]@{ path = [IO.Path]::GetFullPath($AcceptedClientLog); sha256 = $baselineSha }
                baselineHeaderLine = $baselineHeaderLine
                baselineTextureLine = $baselineTextureLine
                baselineModel = $baselineModel
                baselineAtlasTexture = $baselineAtlasTex
                consoleHeaderLine = $ConsoleHeaderLineNum
                consoleTextureLine = $ConsoleTextureLineNum
                gameLogHeaderLine = $gameHeaderLineNum
                gameLogTextureLine = $gameTextureLineNum
                resources = @($checkedResources)
                absentEntries = @($absentEntries)
                note = "Inherited 1.21.1 missing texture reference in model $ModelId ($TextureId), backed by byte-identical model/blockstate JSON and absent texture entries."
            }
        }
    }
    return @{
        conditionId = "inherited-1211-missing-model-texture:unverified:${ModelId}->${TextureId}"
        reasons = @($reasons)
        evidence = $null
    }
}

$script:gameLog = @()
$script:acceptedClientLines = $null
if (-not [string]::IsNullOrWhiteSpace($GameLogPath)) {
    if (-not (Test-Path -LiteralPath $GameLogPath -PathType Leaf)) { throw "Game log is missing: $GameLogPath" }
    $script:gameLog = Read-StrictLines $GameLogPath
}
$script:harnessTarget = $null
if (Test-Path -LiteralPath $HarnessReceiptPath -PathType Leaf) {
    $harnessDocument = Get-Content -Raw -LiteralPath $HarnessReceiptPath | ConvertFrom-Json
    if ($harnessDocument.PSObject.Properties.Name -contains 'target') { $script:harnessTarget = $harnessDocument.target }
}

$vanillaLines = @{}
if ($Lane -eq 'client' -and $script:gameLog.Count -gt 0 -and
        @($lines -cmatch 'Unable to play empty soundEvent: minecraft:').Count -gt 0) {
    $proofScript = Join-Path $PSScriptRoot '../../../../scripts/vanilla_sound_evidence.py'
    if (Test-Path -LiteralPath $proofScript -PathType Leaf) {
        $pythonExe = (Get-Command $(if ($IsWindows) { 'python' } else { 'python3' }) -CommandType Application | Select-Object -First 1).Source
        $records = & $pythonExe -B $proofScript $LogPath $GameLogPath $HarnessReceiptPath
        if ($LASTEXITCODE -ne 0) { throw 'Could not verify vanilla sound diagnostics' }
        foreach ($row in @($records | ConvertFrom-Json)) {
            $vanillaLines["$($row.log)/$($row.line)"] = $row
        }
    }
}

$classified = [Collections.Generic.List[object]]::new()
for ($index = 0; $index -lt $lines.Count; $index++) {
    $line = $lines[$index]
    $isFatal = @($fatalPatterns | Where-Object { $line -match $_ }).Count -gt 0
    $isWarning = @($warningPatterns | Where-Object { $line -match $_ }).Count -gt 0
    if (-not $isFatal -and -not $isWarning) {
        continue
    }
    if (!$isFatal -and $vanillaLines.ContainsKey("console/$($index + 1)")) {
        $allowed.Add($vanillaLines["console/$($index + 1)"])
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
            if ($null -ne $pair) {
                $unverified = Test-MissingTextureBaseline $pair
                if ($null -eq $unverified) {
                    $allowed.Add([ordered]@{ line = $next + 1; conditionId = [string]$pair.id; text = "$model -> $texture"; provenance = [string]$pair.provenance })
                } else {
                    $findings.Add([ordered]@{ line = $next + 1; severity = 'warning'; text = "Missing textures in model $model`: $texture ($unverified)" })
                }
            } elseif ($Lane -eq 'client') {
                $dynMissing = Resolve-DynamicMissingModelTexture $line ($index + 1) $model $texture ($next + 1)
                if (@($dynMissing.reasons).Count -eq 0) {
                    $allowed.Add([ordered]@{
                        line = $next + 1
                        conditionId = [string]$dynMissing.conditionId
                        text = "$model -> $texture"
                        evidence = $dynMissing.evidence
                    })
                } else {
                    $findings.Add([ordered]@{
                        line = $next + 1
                        severity = 'warning'
                        conditionId = [string]$dynMissing.conditionId
                        text = "Missing textures in model $model`: $texture"
                        refusedBecause = @($dynMissing.reasons)
                    })
                }
            } else {
                $findings.Add([ordered]@{ line = $next + 1; severity = 'warning'; text = "Missing textures in model $model`: $texture (no missing-texture condition names this pair)" })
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
# Re-derive inherited defects once per run. An unmatched occurrence remains blocking.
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
        } elseif ($parts.level -ceq 'WARN' -and $parts.logger -ceq 'minecraft/ModelManager' -and
                $parts.message -cmatch "^Missing model for variant: 'Block\{([a-z0-9_.-]+):([a-z0-9_./-]+)\}(?:\[([a-z0-9_=,]+)\])?'$") {
            $bNs, $bPath = $Matches[1], $Matches[2]
            $vProps = if ($Matches.Count -gt 3 -and $null -ne $Matches[3]) { [string]$Matches[3] } else { '' }
            $dynKey = "target:missing-blockstate-variant:${bNs}:${bPath}:${vProps}"
            $dynDesc = @{
                kind = 'target'; grammar = 'missing-blockstate-variant'; level = 'WARN'; allowWorkerThread = $true
                conditionId = "inherited-1211-missing-blockstate-variant:${bNs}:${bPath}:${vProps}"
                blockNs = $bNs; blockPath = $bPath; variantProps = $vProps
                note = 'Inherited 1.21.1 missing blockstate variant defect, reproduced dynamically against the accepted 1.21.1 BlockStateModelLoader log and byte-identical blockstate JSON.'
            }
        } elseif ($parts.thread -cmatch '^(?:resourceLoad|Worker-Main-\d+)$' -and $parts.level -ceq 'WARN' -and $parts.logger -ceq 'minecraft/SpriteLoader' -and
                $parts.message -cmatch '^([a-z0-9_.-]+:[a-z0-9_./-]+): dropping miplevel from (\d+) to (\d+), because of minimum power of two: (\d+)$') {
            $atlas, $fromMip, $toMip, $minPot = $Matches[1], [int]$Matches[2], [int]$Matches[3], [int]$Matches[4]
            $dynKey = "target:atlas-miplevel-drop:${atlas}:${fromMip}:${toMip}:${minPot}"
            $dynDesc = @{
                kind = 'target'; grammar = 'atlas-miplevel-drop'; level = 'WARN'; allowWorkerThread = $true
                conditionId = "inherited-1211-atlas-miplevel-drop:${atlas}:${fromMip}->${toMip}"
                atlas = $atlas; fromMip = $fromMip; toMip = $toMip; minPowerOfTwo = $minPot
                note = 'Inherited 1.21.1 atlas miplevel drop from non-power-of-two sprite, reproduced dynamically against the accepted 1.21.1 SpriteLoader log and byte-identical texture.'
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
foreach ($entry in $classified) {
    if ($null -ne $entry.condition -or $entry.ContainsKey('dynamicKey') -or $entry.fatal) { continue }
    $parts = Get-LogEventParts $entry.line $true
    if ($null -eq $parts) { continue }
    if ($parts.thread -ceq 'main' -and $parts.level -ceq 'WARN' -and ($parts.logger -ceq 'mixin/' -or $parts.logger -ceq 'mixin') -and
            $parts.message -cmatch "^Reference map '([A-Za-z0-9_./-]+)' for ([A-Za-z0-9_./-]+) could not be read\. If this is a development environment you can ignore this message$") {
        $refmapName, $cfgName = $Matches[1], $Matches[2]
        $dynKey = "ext-mixin-refmap:${cfgName}:${refmapName}"
        $entry.dynamicKey = $dynKey
        $entry.dynamicDescriptor = @{ kind = 'ext-mixin-refmap'; refmap = $refmapName; config = $cfgName }
        if (-not $dynamicGroups.ContainsKey($dynKey)) {
            $dynamicGroups[$dynKey] = [Collections.Generic.List[object]]::new()
        }
        $dynamicGroups[$dynKey].Add($entry)
    } elseif ($parts.thread -cmatch '^(?:main|Server thread|Render thread|Worker-Main-\d+)$' -and
            $parts.level -ceq 'WARN' -and $parts.logger -ceq 'minecraft/RecipeManager' -and
            $parts.message -cmatch "^Recipe ([a-z0-9_.-]+):([a-z0-9_./-]+) can't be placed due to empty ingredients and will be ignored$") {
        $rNs, $rPath = $Matches[1], $Matches[2]
        $dynKey = "empty-tag-recipe:${rNs}:${rPath}"
        $entry.dynamicKey = $dynKey
        $entry.dynamicDescriptor = @{ kind = 'empty-tag-recipe'; recipeNs = $rNs; recipePath = $rPath }
        if (-not $dynamicGroups.ContainsKey($dynKey)) {
            $dynamicGroups[$dynKey] = [Collections.Generic.List[object]]::new()
        }
        $dynamicGroups[$dynKey].Add($entry)
    }
}
$dynamicResults = @{}
foreach ($dynKey in @($dynamicGroups.Keys)) {
    $firstEntry = $dynamicGroups[$dynKey][0]
    if ($firstEntry.dynamicDescriptor.kind -ceq 'ext-mixin-refmap') {
        $dynamicResults[$dynKey] = Resolve-ExternalDevMixinRefmap @($dynamicGroups[$dynKey])
    } elseif ($firstEntry.dynamicDescriptor.kind -ceq 'empty-tag-recipe') {
        $dynamicResults[$dynKey] = Resolve-EmptyTagRecipePlacement @($dynamicGroups[$dynKey])
    } else {
        $dynamicResults[$dynKey] = Resolve-DynamicInheritedClient @($dynamicGroups[$dynKey])
    }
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
        if ($refused.Count -eq 0) { $extra.evidence = $result.evidence }
        $allowable = $refused.Count -eq 0 -and $null -ne $result.evidence
    } elseif ($allowable -and $condition.PSObject.Properties.Name -contains 'reportNote') {
        $extra.note = [string]$condition.reportNote
    } elseif ($null -eq $condition -and $entry.ContainsKey('dynamicKey')) {
        $dynRes = $dynamicResults[$entry.dynamicKey]
        $condId = [string]$dynRes.conditionId
        $refused = @($dynRes.reasons)
        if ($refused.Count -eq 0) { $extra.evidence = $dynRes.evidence }
        $allowable = $refused.Count -eq 0 -and $null -ne $dynRes.evidence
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
        if ($null -ne $condId) { $finding.conditionId = $condId }
        if ($refused.Count -gt 0) {
            $finding.refusedBecause = @($refused)
        }
        $findings.Add($finding + $extra)
    }
}
# The console may omit entries from latest.log. Consume mirrored events one-for-one and
# report the remaining diagnostics. Log4j abbreviates the logger's package in the console.
function Get-DiagnosticKey([string]$Line, $Parts) {
    if ($null -eq $Parts) { return Get-VerbatimLine $Line }
    $logger = ($Parts.logger.TrimEnd('/') -split '[./]')[-1]
    # A foreign class with the same simple name cannot mirror an allowed platform event.
    if ($logger -ceq 'MinecraftServer' -and
            $Parts.logger -cnotin @('minecraft/MinecraftServer', 'net.minecraft.server.MinecraftServer/')) {
        $logger = "foreign:$($Parts.logger)"
    }
    if ($logger -ceq 'ClientPacketListener' -and
            $Parts.logger -cnotin @('minecraft/ClientPacketListener', 'net.minecraft.client.multiplayer.ClientPacketListener/')) {
        $logger = "foreign:$($Parts.logger)"
    }
    if ($logger -ceq 'Commands' -and
            $Parts.logger -cnotin @('minecraft/Commands', 'net.minecraft.commands.Commands/')) {
        $logger = "foreign:$($Parts.logger)"
    }
    if ($logger -ceq 'GlProgram' -and
            $Parts.logger -cnotin @('mojang/GlProgram', 'com.mojang.blaze3d.opengl.GlProgram/')) {
        $logger = "foreign:$($Parts.logger)"
    }
    return "$($Parts.thread)|$($Parts.level)|$logger|$($Parts.message)"
}
if ($script:gameLog.Count -gt 0) {
    $mirrored = [Collections.Generic.Dictionary[string, int]]::new([StringComparer]::Ordinal)
    foreach ($entry in $classified) {
        $key = Get-DiagnosticKey $entry.line (Get-LogEventParts $entry.line $true)
        if (!$mirrored.ContainsKey($key)) { $mirrored[$key] = 0 }
        $mirrored[$key]++
    }
    # The multi-line texture headers were handled before $classified was populated.
    foreach ($line in $lines) {
        if ($line -cmatch $missingTexturesWarn) {
            $key = Get-DiagnosticKey $line (Get-LogEventParts $line $true)
            if (!$mirrored.ContainsKey($key)) { $mirrored[$key] = 0 }
            $mirrored[$key]++
        }
    }
    $lagCondition = $conditions | Where-Object id -ceq 'vanilla-server-overload-warning' | Select-Object -First 1
    for ($i = 0; $i -lt $script:gameLog.Count; $i++) {
        $line = $script:gameLog[$i]
        $fatal = @($fatalPatterns | Where-Object { $line -match $_ }).Count -gt 0
        if (!$fatal -and !@($warningPatterns | Where-Object { $line -match $_ }).Count) { continue }
        $parts = Get-LogEventParts $line $true
        if (!$fatal -and $vanillaLines.ContainsKey("game/$($i + 1)")) {
            $allowed.Add($vanillaLines["game/$($i + 1)"])
            continue
        }
        $key = Get-DiagnosticKey $line $parts
        if ($mirrored.ContainsKey($key) -and $mirrored[$key] -gt 0) {
            $mirrored[$key]--
            continue
        }
        if (!$fatal -and $null -ne $lagCondition -and $null -ne $parts -and
                $parts.logger.TrimEnd('/') -ceq 'net.minecraft.server.MinecraftServer' -and
                (Test-KnownCondition "[00:00:00] [$($parts.thread)/$($parts.level)] [minecraft/MinecraftServer]: $($parts.message)" $lagCondition)) {
            $allowed.Add([ordered]@{ line = $i + 1; log = 'game'; conditionId = $lagCondition.id
                text = $line.Trim(); note = $lagCondition.reportNote })
            continue
        }
        $findings.Add([ordered]@{ line = $i + 1; log = 'game'
            severity = if ($fatal) { 'fatal' } else { 'warning' }; text = $line.Trim() })
    }
}

# Only pre-world diagnostics reproduced by an independent client with the same
# external JARs are eligible. Never remove game-only findings or missing markers.
$clientDependencyControl = $null
if ($Lane -eq 'client' -and $findings.Count -gt 0 -and $env:MODPORTER_CLIENT_DEPENDENCY_CONTROL) {
    $control = Join-Path $PSScriptRoot '../../../../scripts/external_client_control.py'
    $pythonExe = (Get-Command python -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
    $raw = & $pythonExe -B $control (Split-Path -Parent $LogPath) $env:MODPORTER_CLIENT_DEPENDENCY_CONTROL
    if ($LASTEXITCODE -ne 0) { throw 'Dependency control validation failed' }
    $comparison = $raw | ConvertFrom-Json
    $byLine = @{}
    foreach ($match in $comparison.matches) { $byLine[[int]$match.line] = $match }
    $unmatched = [Collections.Generic.List[object]]::new()
    foreach ($finding in $findings) {
        $number = [int]$finding.line
        if ($byLine.ContainsKey($number) -and !$finding.Contains('log') -and
                $finding.severity -in @('warning','fatal')) {
            $allowed.Add($byLine[$number])
            $byLine.Remove($number)
            $clientDependencyControl = $comparison.record
        } else {
            $unmatched.Add($finding)
        }
    }
    $findings = $unmatched
}

# Keep entries in line order within each log.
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

if ($Lane -eq 'gametest' -and $null -ne $expectedUpstream -and $null -ne $nativeTestReport -and
    $nativeTestReport.passed -and @($findings | Where-Object { $_.severity -eq 'warning' }).Count -gt 0) {
    $pythonExe = (Get-Command $(if ($IsWindows) { 'python' } else { 'python3' }) -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
    $proofScript = Join-Path $PSScriptRoot '../../../../scripts/verify_gametest_warnings.py'
    $raw = & $pythonExe -B $proofScript (Split-Path -Parent $LogPath)
    if ($LASTEXITCODE -ne 0) { throw 'GameTest upstream warning verification failed' }
    $matchesByLine = @{}
    foreach ($entry in ($raw | ConvertFrom-Json).matches) { $matchesByLine[[int]$entry.line] = $entry }
    $unmatched = [Collections.Generic.List[object]]::new()
    foreach ($finding in $findings) {
        $number = [int]$finding.line
        if ($matchesByLine.ContainsKey($number) -and !$finding.Contains('log') -and $finding.severity -ceq 'warning' -and
                $matchesByLine[$number].text -ceq $finding.text) {
            $allowed.Add($matchesByLine[$number])
            $matchesByLine.Remove($number)
        } else { $unmatched.Add($finding) }
    }
    $findings = $unmatched
}

# Preserve the release audit's resource, control and GameTest proofs. A platform
# baseline is specific to the original logger, level, thread and full message.
$reviewed = [Collections.Generic.List[object]]::new()
$seenPlatform = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
foreach ($row in $allowed) {
    $id = [string]$row.conditionId
    if ($id -cnotmatch '^vanilla-2612-(?:command-ambiguity-(?:[1-9]|10)|client-diagnostic-1[123])$' -and
            $id -cne 'vanilla-server-overload-warning') {
        $reviewed.Add($row)
        continue
    }
    $event = Get-LogEventParts ([string]$row.text) $true
    $ok = $false
    if ($null -ne $event -and $event.level -ceq 'WARN') {
        if ($id -ceq 'vanilla-server-overload-warning') {
            $ok = $event.thread -ceq 'Server thread' -and
                $event.logger -cin @('minecraft/MinecraftServer', 'net.minecraft.server.MinecraftServer/') -and
                $event.message -cmatch "^Can't keep up! Is the server overloaded\? Running \d+ms or \d+ ticks behind$"
        } elseif ($id -clike 'vanilla-2612-command-*') {
            $ok = $event.logger -ceq 'minecraft/Commands' -and $event.thread -cin @('main','Server thread','Render thread')
        } else {
            $expectedLogger = if ($id -ceq 'vanilla-2612-client-diagnostic-13') {
                'minecraft/ClientPacketListener'
            } else { 'mojang/GlProgram' }
            $ok = $Lane -ceq 'client' -and $event.thread -ceq 'Render thread' -and $event.logger -ceq $expectedLogger
        }
        if ($ok -and $id -cne 'vanilla-server-overload-warning') {
            $def = $conditions | Where-Object id -CEQ $id | Select-Object -First 1
            $ok = $null -ne $def -and $def.value -ceq "[$($event.logger)]: $($event.message)" -and
                $seenPlatform.Add("$($event.thread)|$id")
        }
    }
    if ($ok) { $reviewed.Add($row) }
    else {
        $findings.Add([ordered]@{ line = $row.line; severity = 'warning'; text = $row.text
            refusedBecause = @('The diagnostic differs from the pinned platform occurrence') })
    }
}
$allowed = $reviewed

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
    runtimeWarningPolicy = 'verified-upstream-and-vanilla.v4'
    replayInputs = [ordered]@{
        expectedGameTests = $ExpectedGameTestsPath
        noItems = [bool]$NoItemRegistrations
        baselineLogs = $BaselineLogRoot
        acceptedClientLog = $AcceptedClientLog
        inputModule = $InputModuleRoot
        portCatalog = $PortCatalog
        clientControl = [string]$env:MODPORTER_CLIENT_DEPENDENCY_CONTROL
    }
    clientDependencyControl = $clientDependencyControl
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

