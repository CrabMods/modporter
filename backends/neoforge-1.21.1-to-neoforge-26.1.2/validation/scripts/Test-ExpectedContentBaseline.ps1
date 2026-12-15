[CmdletBinding()]
param(
    [string]$TargetConfig = 'targets/constructionwand.properties',

    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$OriginalSourceRoot,

    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$OutputPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

. (Join-Path $PSScriptRoot 'ExpectedContentManifest.ps1')

function Read-BaselinePropertyFile([string]$PathValue) {
    $values = @{}
    foreach ($rawLine in [IO.File]::ReadAllLines($PathValue)) {
        $line = $rawLine.Trim()
        if ($line.Length -eq 0 -or $line.StartsWith('#') -or
                $line.StartsWith('!')) {
            continue
        }
        $separator = $line.IndexOf('=')
        if ($separator -lt 1) {
            throw "Invalid property line in ${PathValue}: $rawLine"
        }
        $key = $line.Substring(0, $separator).Trim()
        $value = $line.Substring($separator + 1).Trim()
        if ($values.ContainsKey($key)) {
            throw "Duplicate property '$key' in $PathValue"
        }
        $values[$key] = $value
    }
    return $values
}

function Get-RegexGroupValuesFromContent(
    [string]$Content,
    [string]$Pattern
) {
    return @([regex]::Matches($Content, $Pattern) |
        ForEach-Object { $_.Groups[1].Value })
}

function Normalize-RepositoryUrl([string]$Value) {
    $normalized = $Value.Trim().TrimEnd('/')
    if ($normalized.EndsWith('.git',
            [StringComparison]::OrdinalIgnoreCase)) {
        $normalized = $normalized.Substring(0, $normalized.Length - 4)
    }
    return $normalized.ToLowerInvariant()
}

function Get-BaselineArtifact([string]$PathValue) {
    $resolved = (Resolve-Path -LiteralPath $PathValue).Path
    return [ordered]@{
        path = $resolved
        sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $resolved).
            Hash.ToLowerInvariant()
        bytes = (Get-Item -LiteralPath $resolved).Length
    }
}

function Get-Utf8Sha256([string]$Value) {
    $bytes = [Text.Encoding]::UTF8.GetBytes($Value)
    return [Convert]::ToHexString(
        [Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
}

function Get-BytesSha256([byte[]]$Value) {
    return [Convert]::ToHexString(
        [Security.Cryptography.SHA256]::HashData($Value)).ToLowerInvariant()
}

function New-ReadOnlyGitStartInfo([string[]]$Arguments) {
    $startInfo = [Diagnostics.ProcessStartInfo]::new()
    $startInfo.FileName = 'git'
    $startInfo.UseShellExecute = $false
    $startInfo.CreateNoWindow = $true
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true
    $startInfo.Environment['GIT_OPTIONAL_LOCKS'] = '0'
    $startInfo.ArgumentList.Add('--no-optional-locks')
    foreach ($argument in $Arguments) {
        $startInfo.ArgumentList.Add($argument)
    }
    return $startInfo
}

function Invoke-ReadOnlyGitText(
    [string]$RepositoryRoot,
    [string[]]$Arguments
) {
    $allArguments = @('-C', $RepositoryRoot) + $Arguments
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = New-ReadOnlyGitStartInfo $allArguments
    try {
        if (-not $process.Start()) {
            throw 'Git process did not start'
        }
        $stdoutTask = $process.StandardOutput.ReadToEndAsync()
        $stderrTask = $process.StandardError.ReadToEndAsync()
        $process.WaitForExit()
        $stdout = $stdoutTask.GetAwaiter().GetResult()
        $stderr = $stderrTask.GetAwaiter().GetResult()
        if ($process.ExitCode -ne 0) {
            throw "Read-only git command failed (exit $($process.ExitCode)): git $($allArguments -join ' '): $($stderr.Trim())"
        }
        return $stdout.TrimEnd([char]13, [char]10)
    } finally {
        $process.Dispose()
    }
}

function Read-PinnedGitBlob(
    [string]$RepositoryRoot,
    [string]$BlobId
) {
    $allArguments = @('-C', $RepositoryRoot, 'cat-file', 'blob', $BlobId)
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = New-ReadOnlyGitStartInfo $allArguments
    $memory = [IO.MemoryStream]::new()
    try {
        if (-not $process.Start()) {
            throw 'Git blob process did not start'
        }
        $copyTask = $process.StandardOutput.BaseStream.CopyToAsync($memory)
        $stderrTask = $process.StandardError.ReadToEndAsync()
        $process.WaitForExit()
        [void]$copyTask.GetAwaiter().GetResult()
        $stderr = $stderrTask.GetAwaiter().GetResult()
        if ($process.ExitCode -ne 0) {
            throw "Read-only git blob read failed (exit $($process.ExitCode)): $($stderr.Trim())"
        }
        return ,$memory.ToArray()
    } finally {
        $memory.Dispose()
        $process.Dispose()
    }
}

function Write-BaselineJsonAtomic([string]$PathValue, [object]$Value) {
    if (-not [IO.Path]::IsPathRooted($PathValue)) {
        throw "OutputPath must be absolute: $PathValue"
    }
    $absolute = [IO.Path]::GetFullPath($PathValue)
    if ([IO.Path]::GetExtension($absolute) -cne '.json') {
        throw "OutputPath must end in .json: $absolute"
    }
    if (Test-Path -LiteralPath $absolute) {
        throw "Immutable original-source baseline already exists: $absolute"
    }
    $parent = Split-Path -Parent $absolute
    New-Item -ItemType Directory -Path $parent -Force | Out-Null
    $temporary = "$absolute.$([guid]::NewGuid().ToString('N')).tmp"
    try {
        $Value | ConvertTo-Json -Depth 30 |
            Set-Content -LiteralPath $temporary -Encoding utf8
        [IO.File]::Move($temporary, $absolute, $false)
    } finally {
        if (Test-Path -LiteralPath $temporary) {
            Remove-Item -LiteralPath $temporary -Force
        }
    }
    return Get-BaselineArtifact $absolute
}

$projectRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$configPath = if ([IO.Path]::IsPathRooted($TargetConfig)) {
    [IO.Path]::GetFullPath($TargetConfig)
} else {
    [IO.Path]::GetFullPath((Join-Path $projectRoot $TargetConfig))
}
if (-not (Test-Path -LiteralPath $configPath -PathType Leaf)) {
    throw "Target config does not exist: $configPath"
}
$properties = Read-BaselinePropertyFile $configPath
$modId = Get-ManifestRequiredProperty $properties 'targetModId'
$manifestEvidence = Get-ModporterExpectedContentManifestEvidence `
    -Values $properties `
    -ProjectRoot $projectRoot `
    -ExpectedModId $modId
$manifest = Get-Content -Raw -LiteralPath $manifestEvidence.path |
    ConvertFrom-Json -AsHashtable
$expectedIds = @($manifest.expectedRegisteredItemIds)

if ([string]::IsNullOrWhiteSpace($OriginalSourceRoot)) {
    throw 'OriginalSourceRoot is required for accepted validation runs'
}
if (-not (Test-Path -LiteralPath $OriginalSourceRoot -PathType Container)) {
    throw "OriginalSourceRoot does not exist: $OriginalSourceRoot"
}
$sourceRoot = (Resolve-Path -LiteralPath $OriginalSourceRoot).Path
$archivePin = $null
$pinnedCommit = ([string]$manifest.source.commit).ToLowerInvariant()
if ($manifest.source.Contains('archive')) {
    $archivePin = Read-PinnedSourceArchive -Root $sourceRoot -Archive $manifest.source.archive.path -ModId $modId
    if ($manifestEvidence.noItemRegistrations -or $manifest.derivationRule -cne 'modporter.registered-items.v1' -or
        $archivePin.commit -cne $pinnedCommit -or $archivePin.repository -cne $manifest.source.repository -or
        $archivePin.sha256 -cne $manifest.source.archive.sha256 -or $archivePin.tree -cne $manifest.source.archive.tree) {
        throw 'The source archive must match the pinned tree and a positive static registration proof'
    }
    $tree = $archivePin.tree
    $origin = $archivePin.repository
} else {
    $repositoryTopLevel = Invoke-ReadOnlyGitText $sourceRoot @(
        'rev-parse', '--show-toplevel')
    $repositoryTopLevel = (Resolve-Path -LiteralPath $repositoryTopLevel).Path
    if ([IO.Path]::GetFullPath($repositoryTopLevel) -cne
            [IO.Path]::GetFullPath($sourceRoot)) {
        throw "OriginalSourceRoot must be the repository root: expected $repositoryTopLevel, observed $sourceRoot"
    }

    $head = (Invoke-ReadOnlyGitText $sourceRoot @(
        'rev-parse', '--verify', 'HEAD^{commit}')).ToLowerInvariant()
    if ($head -cne $pinnedCommit) {
        throw "Original source commit mismatch: expected $pinnedCommit, observed $head"
    }
    $tree = (Invoke-ReadOnlyGitText $sourceRoot @(
        'rev-parse', '--verify', ($pinnedCommit + '^{tree}'))).
        ToLowerInvariant()
    $headTree = (Invoke-ReadOnlyGitText $sourceRoot @(
        'rev-parse', '--verify', 'HEAD^{tree}')).ToLowerInvariant()
    if ($headTree -cne $tree) {
        throw "Original source tree mismatch: expected $tree, observed $headTree"
    }
    $origin = Invoke-ReadOnlyGitText $sourceRoot @(
        'remote', 'get-url', 'origin')
    if ((Normalize-RepositoryUrl $origin) -cne
            (Normalize-RepositoryUrl ([string]$manifest.source.repository))) {
        throw "Original source repository mismatch: expected $($manifest.source.repository), observed $origin"
    }
}

$sourceFiles = @($manifest.source.files)
$gitPaths = @($sourceFiles | ForEach-Object {
    ([string]$_.path).Replace('\', '/')
})
if ($null -eq $archivePin) {
    $relevantStatus = Invoke-ReadOnlyGitText $sourceRoot (
        @('status', '--porcelain=v1', '--untracked-files=all', '--') +
            $gitPaths)
    if (-not [string]::IsNullOrWhiteSpace($relevantStatus)) {
        throw "Relevant original-source derivation inputs are dirty or untracked:$([Environment]::NewLine)$relevantStatus"
    }
}

$sourceFileEvidence = @()
$sourceContent = @{}
$strictUtf8 = [Text.UTF8Encoding]::new($false, $true)
foreach ($sourceFile in $sourceFiles) {
    $relativeSourcePath = ([string]$sourceFile.path).Replace('\', '/')
    if ([IO.Path]::IsPathRooted($relativeSourcePath) -or
            $relativeSourcePath.StartsWith('../') -or
            $relativeSourcePath.Contains('/../')) {
        throw "Pinned original source path escapes the repository: $relativeSourcePath"
    }
    $sourcePath = [IO.Path]::GetFullPath(
        (Join-Path -Path $sourceRoot -ChildPath $relativeSourcePath))
    Assert-ManifestChildPath $sourcePath $sourceRoot
    if (-not (Test-Path -LiteralPath $sourcePath -PathType Leaf)) {
        throw "Pinned original source file is missing: $sourcePath"
    }

    if ($null -ne $archivePin) {
        $record = $archivePin.files[$relativeSourcePath]
        if ($null -eq $record -or $record.sha256 -cne $record.exportedSha256) {
            throw "Registration evidence must match an exact Git blob: $relativeSourcePath"
        }
        $blobId = $record.blob
        $blobBytes = [IO.File]::ReadAllBytes($sourcePath)
        if ((Get-BytesSha256 $blobBytes) -cne $record.sha256) { throw 'Pinned source changed after archive verification' }
    } else {
        $blobId = (Invoke-ReadOnlyGitText $sourceRoot @(
            'rev-parse', '--verify',
            ($pinnedCommit + ':' + $relativeSourcePath))).ToLowerInvariant()
        $indexBlobId = (Invoke-ReadOnlyGitText $sourceRoot @(
            'rev-parse', '--verify',
            (':' + $relativeSourcePath))).ToLowerInvariant()
        if ($indexBlobId -cne $blobId) {
            throw "Relevant original-source index entry differs from the pinned blob: $relativeSourcePath"
        }

        $blobBytes = Read-PinnedGitBlob $sourceRoot $blobId
    }
    $blobSha256 = Get-BytesSha256 $blobBytes
    $worktreeBytes = [IO.File]::ReadAllBytes($sourcePath)
    $worktreeSha256 = Get-BytesSha256 $worktreeBytes
    $expectedSha256 = ([string]$sourceFile.sha256).ToLowerInvariant()
    if ($blobSha256 -cne $expectedSha256) {
        throw "Pinned git blob SHA-256 differs from the expected manifest: $relativeSourcePath"
    }
    if ($worktreeSha256 -cne $blobSha256 -or
            $worktreeBytes.Length -ne $blobBytes.Length) {
        throw "Relevant original-source worktree input differs from the pinned blob: $relativeSourcePath"
    }

    try {
        $sourceContent[$relativeSourcePath] =
            $strictUtf8.GetString($blobBytes)
    } catch {
        throw "Pinned source blob is not strict UTF-8: $relativeSourcePath"
    }
    $entry = [ordered]@{
        path = $relativeSourcePath
        expectedSha256 = $expectedSha256
        pinnedBlobSha256 = $blobSha256
        worktreeSha256 = $worktreeSha256
        pinnedBlobId = $blobId
        bytes = $blobBytes.Length
        worktreeMatchesPinnedBlob = $true
    }
    if ($null -ne $archivePin) {
        $entry.archiveMatchesPinnedBlob = $true
    } else {
        $entry.indexBlobId = $indexBlobId
        $entry.indexMatchesPinnedBlob = $true
    }
    $sourceFileEvidence += $entry
}

$derivedIds = @()
$runtimeReceiptEvidence = $null
$noItemCompleteness = $null
$derivationRule = if ($manifest.Contains('derivationRule')) { [string]$manifest.derivationRule } else { '' }
$noItemRegistrations = [bool]$manifestEvidence.noItemRegistrations
$sourceModule = if ($noItemRegistrations) { [string]$manifestEvidence.noItemRegistrationProof.module } else { '' }

# Generic static derivation (scripts/source_registrations.py) re-run over exactly the pinned files the manifest
# records; each was verified above to equal its pinned blob in a clean pinned tree.
function Invoke-PinnedDerivation {
    $python = (Get-Command $(if ($IsWindows) { 'python' } else { 'python3' }) -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
    $derivationOutput = Join-Path ([IO.Path]::GetTempPath()) ("modporter-registrations-$([guid]::NewGuid().ToString('N')).json")
    $moduleArguments = if ($sourceModule) { @('--module', $sourceModule) } else { @() }
    try {
        & $python -B -I (Join-Path $PSScriptRoot 'source_registrations.py') $sourceRoot $modId $derivationOutput @moduleArguments --files @($gitPaths) | Out-Null
        $exitCode = $LASTEXITCODE
        $document = Get-Content -Raw -LiteralPath $derivationOutput | ConvertFrom-Json
    } finally {
        if (Test-Path -LiteralPath $derivationOutput) { Remove-Item -LiteralPath $derivationOutput -Force }
    }
    return [pscustomobject]@{ exitCode = $exitCode; document = $document }
}

if ($noItemRegistrations -and $derivationRule -ne 'modporter.registered-items.v1') {
    throw 'A noItemRegistrations manifest must use derivation rule modporter.registered-items.v1'
}
if ($noItemRegistrations) {
    # Match source_registrations.py: every Java source under the module's src/ tree outside the
    # conventional unit-test set must be pinned. Other JVM languages still prevent the proof.
    $sourcePrefix = if ($sourceModule) { "$sourceModule/src/" } else { 'src/' }
    $tracked = @((Invoke-ReadOnlyGitText $sourceRoot @(
        'ls-tree', '-r', '-z', '--name-only', $pinnedCommit, '--', $sourcePrefix.TrimEnd('/'))) -split [char]0 |
        Where-Object { $_ })
    $trackedJava = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $unscanned = @()
    foreach ($path in $tracked) {
        if ($path.StartsWith("${sourcePrefix}test/", [StringComparison]::Ordinal)) { continue }
        $extension = [IO.Path]::GetExtension($path)
        if ($extension -ceq '.java') {
            [void]$trackedJava.Add($path)
        } elseif ($extension -cin @('.kt', '.kts', '.scala', '.groovy', '.clj')) {
            $unscanned += $path
        }
    }
    if ($unscanned.Count -gt 0) {
        throw "Zero-item proof cannot cover these JVM source files: $($unscanned -join ', ')"
    }
    $pinnedSet = [Collections.Generic.HashSet[string]]::new([string[]]$gitPaths, [StringComparer]::Ordinal)
    if (-not $pinnedSet.SetEquals($trackedJava)) {
        throw "Zero-item proof does not pin the complete Java source inventory of ${sourcePrefix}: pinned $($pinnedSet.Count), tracked $($trackedJava.Count)"
    }
    $noItemCompleteness = [ordered]@{
        module = $sourceModule
        trackedJavaFileCount = $trackedJava.Count
        pinnedFileCount = $pinnedSet.Count
        otherJvmSourceCount = 0
    }
}

if ($derivationRule -eq 'modporter.registered-items.v1') {
    $result = Invoke-PinnedDerivation
    $derivation = $result.document
    if ($result.exitCode -ne 0 -or [bool]$derivation.refused) {
        throw "Pinned source items are not statically enumerable: $(@($derivation.reasons) -join '; ')"
    }
    if ([bool]$derivation.noItemRegistrations -ne $noItemRegistrations) {
        throw "Pinned source zero-item proof ($([bool]$derivation.noItemRegistrations)) differs from the manifest ($noItemRegistrations)"
    }
    $derivedIds = @($derivation.itemIds | Sort-Object -CaseSensitive -Unique)
} elseif ($derivationRule -eq 'modporter.runtime-registry-receipt.v1') {
    # The item set is the exact runtime registry receipt of the accepted 1.21.1 build; the pinned source anchors
    # it: every registration the static rule proves from the pinned files must be in the receipt.
    if (-not $manifest.source.Contains('runtimeReceipt') -or
            $manifest.source.runtimeReceipt -isnot [Collections.IDictionary]) {
        throw 'Runtime-receipt manifest lacks source.runtimeReceipt'
    }
    $receiptReference = $manifest.source.runtimeReceipt
    $receiptRelative = Get-ManifestJsonString $receiptReference 'path' 'Runtime registry receipt'
    if ($receiptRelative.Contains('\') -or [IO.Path]::IsPathRooted($receiptRelative)) {
        throw "Runtime registry receipt path must be portable and relative: $receiptRelative"
    }
    $receiptPath = [IO.Path]::GetFullPath((Join-Path $projectRoot $receiptRelative))
    Assert-ManifestChildPath $receiptPath $projectRoot
    if (-not (Test-Path -LiteralPath $receiptPath -PathType Leaf)) {
        throw "Runtime registry receipt is missing: $receiptPath"
    }
    $receiptSha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $receiptPath).Hash.ToLowerInvariant()
    if ($receiptSha256 -cne ([string]$receiptReference.sha256).ToLowerInvariant()) {
        throw "Runtime registry receipt SHA-256 differs from the manifest: $receiptSha256"
    }
    $registryReceipt = Get-Content -Raw -LiteralPath $receiptPath | ConvertFrom-Json -AsHashtable
    if ([string]$registryReceipt.schema -cne 'modporter.runtime-registry-receipt.v1' -or
            [string]$registryReceipt.targetModId -cne $modId -or [string]$registryReceipt.namespace -cne $modId) {
        throw 'Runtime registry receipt schema, target or namespace differs'
    }
    $receiptIds = [string[]]@($registryReceipt.registeredItemIds)
    $ordinalIds = [string[]]$receiptIds.Clone()
    [Array]::Sort($ordinalIds, [StringComparer]::Ordinal)
    $uniqueReceiptIds = [Collections.Generic.HashSet[string]]::new($receiptIds, [StringComparer]::Ordinal)
    if ($receiptIds.Count -eq 0 -or $uniqueReceiptIds.Count -ne $receiptIds.Count -or
            [long]$registryReceipt.registeredItemCount -ne $receiptIds.Count -or
            (($receiptIds -join "`n") -cne ($ordinalIds -join "`n"))) {
        throw 'Runtime registry receipt item IDs must be a nonempty, unique, ordinally sorted list matching their count'
    }
    foreach ($itemId in $receiptIds) {
        if ($itemId -cnotmatch ('^' + [regex]::Escape($modId) + ':[a-z0-9/._-]+$')) {
            throw "Runtime registry receipt lists an item outside namespace ${modId}: $itemId"
        }
    }
    $result = Invoke-PinnedDerivation
    $derivation = $result.document
    $provable = @(if ([bool]$derivation.refused) { $derivation.provableSubsetItemIds } else { $derivation.itemIds })
    if ($provable.Count -eq 0) {
        throw 'The pinned source files prove no registration; they do not anchor the runtime receipt'
    }
    $outside = @($provable | Where-Object { -not $uniqueReceiptIds.Contains([string]$_) })
    if ($outside.Count -gt 0) {
        throw "Source-proven items are missing from the runtime registry receipt: $($outside -join ', ')"
    }
    if (-not [bool]$derivation.refused -and $provable.Count -ne $receiptIds.Count) {
        throw 'The pinned source fully derives a different item set than the runtime registry receipt'
    }
    $derivedIds = @($receiptIds | Sort-Object -CaseSensitive -Unique)
    $runtimeReceiptEvidence = [ordered]@{
        path = $receiptPath
        sha256 = $receiptSha256
        bytes = (Get-Item -LiteralPath $receiptPath).Length
        registeredItemCount = $receiptIds.Count
        inputTreeDigest = [string]$registryReceipt.input.treeDigest
        jarSha256 = [string]$registryReceipt.build.jar.sha256
        sourceProvenSubsetCount = $provable.Count
        sourceDerivationRefused = [bool]$derivation.refused
    }
} elseif ($derivationRule -ne '') {
    throw "Unknown expected-content derivation rule: $derivationRule"
} elseif ($modId -eq 'constructionwand') {
    $relative = 'src/main/java/thetadev/constructionwand/items/ModItems.java'
    $ids = Get-RegexGroupValuesFromContent $sourceContent[$relative] (
        'ITEMS\.register\("([a-z0-9_]+)"')
    $derivedIds = @($ids | ForEach-Object {
        '{0}:{1}' -f $modId, $_
    } | Sort-Object -CaseSensitive -Unique)
} elseif ($modId -eq 'sakura') {
    $directIds = @()
    $relative = 'src/main/java/cn/mcmod/sakura/item/ItemRegistry.java'
    $directIds += Get-RegexGroupValuesFromContent $sourceContent[$relative] (
        '\bregister\("([a-z0-9_]+)"')
    foreach ($relative in @(
            'src/main/java/cn/mcmod/sakura/block/BlockItemRegistry.java',
            'src/main/java/cn/mcmod/sakura/fluid/BucketItemRegistry.java')) {
        $directIds += Get-RegexGroupValuesFromContent $sourceContent[$relative] (
            'ITEMS\.register\("([a-z0-9_]+)"')
    }
    $relative = 'src/main/java/cn/mcmod/sakura/item/enums/SakuraNormalItemSet.java'
    $enumIds = Get-RegexGroupValuesFromContent $sourceContent[$relative] (
        '(?m)^\s*[A-Z0-9_]+\("([a-z0-9_]+)"\)')
    foreach ($relative in @(
            'src/main/java/cn/mcmod/sakura/item/enums/SakuraFoodSet.java',
            'src/main/java/cn/mcmod/sakura/item/enums/SakuraCuisineSet.java')) {
        $enumIds += Get-RegexGroupValuesFromContent $sourceContent[$relative] (
            '\.name\("([a-z0-9_]+)"\)')
    }
    $derivedIds = @(($directIds + $enumIds) |
        ForEach-Object { '{0}:{1}' -f $modId, $_ } |
        Sort-Object -CaseSensitive -Unique)
} else {
    throw "No independent source derivation is defined for targetModId $modId"
}

if ($derivedIds.Count -ne $expectedIds.Count) {
    throw "Source-derived item count mismatch: expected $($expectedIds.Count), derived $($derivedIds.Count)"
}
for ($index = 0; $index -lt $expectedIds.Count; $index++) {
    if ([string]$derivedIds[$index] -cne
            [string]$expectedIds[$index]) {
        throw "Source-derived registered item set differs at index $($index): expected $($expectedIds[$index]), derived $($derivedIds[$index])"
    }
}

$lineFeed = [char]10
$tab = [char]9
$derivedIdsCanonical = ($derivedIds -join $lineFeed) + $lineFeed
$derivationInputsCanonical = (($sourceFileEvidence | ForEach-Object {
    '{0}{1}{2}{1}{3}{1}{4}' -f $_.path, $tab, $_.pinnedBlobId,
        $_.pinnedBlobSha256, $_.bytes
}) -join $lineFeed) + $lineFeed
$configArtifact = Get-BaselineArtifact $configPath
$receipt = [ordered]@{
    schemaVersion = 2
    targetModId = $modId
    targetConfig = $configArtifact
    expectedContentManifest = $manifestEvidence
    expectedRegisteredItemCount = $expectedIds.Count
    iconEvidenceExceptionCount = $manifestEvidence.iconEvidenceExceptionCount
    originalSourceVerified = $true
    originalSource = [ordered]@{
        rootPath = $sourceRoot
        repository = [string]$manifest.source.repository
        observedOrigin = $origin
        commit = $pinnedCommit
        tree = $tree
        derivation = [string]$manifest.source.derivation
        relevantInputStatusClean = $true
        files = $sourceFileEvidence
        derivationInputsCanonicalSha256 =
            Get-Utf8Sha256 $derivationInputsCanonical
        derivedRegisteredItemIds = $derivedIds
        derivedRegisteredItemIdsCanonicalSha256 =
            Get-Utf8Sha256 $derivedIdsCanonical
        derivationRule = $derivationRule
        noItemRegistrations = $noItemRegistrations
        noItemRegistrationCompleteness = $noItemCompleteness
        runtimeRegistryReceipt = $runtimeReceiptEvidence
    }
    capturedAtUtc = [DateTime]::UtcNow.ToString('o')
}
if ($null -ne $archivePin) {
    $receipt.originalSource.derivationInputMode = 'exact-pinned-archive-blobs'
    $receipt.originalSource.archive = $manifest.source.archive
    $receipt.originalSource.observedArchiveCommit = $archivePin.commit
    $receipt.originalSource.observedArchiveTree = $archivePin.tree
} else {
    $receipt.originalSource.derivationInputMode = 'exact-pinned-git-blobs'
    $receipt.originalSource.observedHead = $head
    $receipt.originalSource.observedHeadTree = $headTree
    $receipt.originalSource.gitOptionalLocksDisabled = $true
}
$receiptArtifact = Write-BaselineJsonAtomic -PathValue $OutputPath -Value $receipt

[pscustomobject][ordered]@{
    targetModId = $modId
    originalSourceVerified = $true
    sourceCommit = $pinnedCommit
    sourceTree = $tree
    sourceDerivationInputCount = $sourceFileEvidence.Count
    sourceDerivationInputsCanonicalSha256 =
        $receipt.originalSource.derivationInputsCanonicalSha256
    sourceDerivedRegisteredItemCount = $derivedIds.Count
    sourceDerivedRegisteredItemIdsCanonicalSha256 =
        $receipt.originalSource.derivedRegisteredItemIdsCanonicalSha256
    baselineReceipt = $receiptArtifact
}
