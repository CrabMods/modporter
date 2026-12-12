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

function Write-GameTestDimensionInventory {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string[]]$JarPaths,

        [Parameter(Mandatory = $true)]
        [string]$RuntimeDirectory
    )

    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $inventory = Join-Path $RuntimeDirectory 'gametest-dimensions.json'
    if (Test-Path -LiteralPath $inventory) { throw "Existing GameTest inventory: $inventory" }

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

    # Do not inline level stems into the flat preset. Loader conditions and late-bound
    # generator settings are only valid in the dimension registry loading phase.
    $entries = [ordered]@{}
    foreach ($id in @($discovered.Keys | Sort-Object)) { $entries[$id] = $discovered[$id] }
    [IO.File]::WriteAllText($inventory, ([System.Text.Json.JsonSerializer]::Serialize($entries, $entries.GetType())), $utf8NoBom)
}
