Set-StrictMode -Version Latest

# The Linux runner has no robocopy. Preserve the data root, including empty
# subdirectories and dotfiles, without following links out of staged fixtures.
function Copy-GameTestFixtureData([string]$Source, [string]$Destination) {
    $root = Get-Item -LiteralPath $Source -Force -ErrorAction Stop
    if (-not $root.PSIsContainer -or ($root.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "GameTest fixture data must be a directory, not a link: $Source"
    }
    if (Test-Path -LiteralPath $Destination) {
        throw "GameTest fixture data destination already exists: $Destination"
    }
    $pending = [Collections.Generic.Stack[IO.DirectoryInfo]]::new()
    $pending.Push($root)
    while ($pending.Count -gt 0) {
        $parent = $pending.Pop()
        foreach ($entry in Get-ChildItem -LiteralPath $parent.FullName -Force -ErrorAction Stop) {
            if ($entry.Attributes -band [IO.FileAttributes]::ReparsePoint) {
                throw "GameTest fixture data must not contain links: $($entry.FullName)"
            }
            if ($entry.PSIsContainer) { $pending.Push($entry) }
        }
    }
    New-Item -ItemType Directory -Path $Destination -ErrorAction Stop | Out-Null
    foreach ($entry in Get-ChildItem -LiteralPath $root.FullName -Force -ErrorAction Stop) {
        Copy-Item -LiteralPath $entry.FullName -Destination $Destination -Recurse -Force -ErrorAction Stop
    }
}

function Write-GameTestCustomDimensionsPack {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string[]]$JarPaths,

        [Parameter(Mandatory = $true)]
        [string]$PacksDirectory,

        [Parameter(Mandatory = $true)]
        [string]$FlatPresetFixturePath
    )

    Add-Type -AssemblyName System.IO.Compression.FileSystem
    New-Item -ItemType Directory -Path $PacksDirectory -Force | Out-Null
    foreach ($existing in Get-ChildItem -LiteralPath $PacksDirectory -Force) {
        Remove-Item -LiteralPath $existing.FullName -Recurse -Force
    }

    $discovered = @{}
    $vanillaBuiltins = [System.Collections.Generic.HashSet[string]]::new(
        [string[]]@('minecraft:overworld', 'minecraft:the_nether', 'minecraft:the_end'),
        [StringComparer]::Ordinal
    )
    $utf8NoBom = [Text.UTF8Encoding]::new($false)

    foreach ($jarPath in $JarPaths) {
        if (-not (Test-Path -LiteralPath $jarPath -PathType Leaf)) {
            throw "GameTest JAR does not exist: $jarPath"
        }
        $archive = [IO.Compression.ZipFile]::OpenRead($jarPath)
        try {
            foreach ($entry in $archive.Entries) {
                $entryName = $entry.FullName.Replace('\', '/')
                if ($entryName -notmatch '^(?-i)data/([a-z0-9_.-]+)/dimension/([a-z0-9_./-]+)\.json$') {
                    continue
                }
                $dimId = "$($matches[1]):$($matches[2])"
                if ($vanillaBuiltins.Contains($dimId)) {
                    continue
                }
                $stream = $entry.Open()
                try {
                    $reader = [IO.StreamReader]::new($stream, [Text.Encoding]::UTF8, $true)
                    try {
                        $rawJson = $reader.ReadToEnd()
                    } finally {
                        $reader.Dispose()
                    }
                } finally {
                    $stream.Dispose()
                }
                $parsed = [System.Text.Json.Nodes.JsonNode]::Parse($rawJson)
                if ($null -eq $parsed) {
                    throw "Custom dimension JSON parsed to null in ${jarPath}: ${entryName}"
                }
                $discovered[$dimId] = $parsed
            }
        } finally {
            $archive.Dispose()
        }
    }

    if ($discovered.Count -eq 0) {
        return [ordered]@{
            packWritten = $false
            dimensionIds = @()
        }
    }

    if (-not (Test-Path -LiteralPath $FlatPresetFixturePath -PathType Leaf)) {
        throw "Vanilla flat world preset fixture does not exist: $FlatPresetFixturePath"
    }
    $fixtureJson = [IO.File]::ReadAllText($FlatPresetFixturePath, [Text.Encoding]::UTF8)
    $presetNode = [System.Text.Json.Nodes.JsonNode]::Parse($fixtureJson)
    $dimensionsNode = $presetNode['dimensions']
    if ($null -eq $dimensionsNode -or
            $null -eq $dimensionsNode['minecraft:overworld'] -or
            $null -eq $dimensionsNode['minecraft:the_end'] -or
            $null -eq $dimensionsNode['minecraft:the_nether']) {
        throw "Vanilla flat world preset fixture is missing required vanilla dimensions: $FlatPresetFixturePath"
    }

    $sortedIds = @($discovered.Keys | Sort-Object { $_ })
    foreach ($dimId in $sortedIds) {
        $dimensionsNode[$dimId] = $discovered[$dimId]
    }

    $packRoot = Join-Path $PacksDirectory 'modporter_gametest_dimensions'
    $flatFile = Join-Path $packRoot 'data\minecraft\worldgen\world_preset\flat.json'
    New-Item -ItemType Directory -Path (Split-Path -Parent $flatFile) -Force | Out-Null

    $jsonOptions = [System.Text.Json.JsonSerializerOptions]::new()
    $jsonOptions.WriteIndented = $true
    [IO.File]::WriteAllText($flatFile, $presetNode.ToJsonString($jsonOptions) + "`n", $utf8NoBom)

    $packMcmetaFile = Join-Path $packRoot 'pack.mcmeta'
    $packMcmetaNode = [System.Text.Json.Nodes.JsonNode]::Parse(
        '{"pack":{"description":"ModPorter GameTest custom dimensions","min_format":[101,1],"max_format":[101,1]}}'
    )
    [IO.File]::WriteAllText($packMcmetaFile, $packMcmetaNode.ToJsonString($jsonOptions) + "`n", $utf8NoBom)

    return [ordered]@{
        packWritten = $true
        packRoot = $packRoot
        dimensionIds = $sortedIds
    }
}
