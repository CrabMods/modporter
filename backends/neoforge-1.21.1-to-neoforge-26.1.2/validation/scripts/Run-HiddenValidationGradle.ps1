Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$Lane = $env:EXACT_JAR_VALIDATION_LANE
$RuntimeGroup = $env:EXACT_JAR_VALIDATION_RUNTIME_GROUP
$TargetConfig = $env:EXACT_JAR_VALIDATION_TARGET_CONFIG
$HarnessReceipt = $env:EXACT_JAR_VALIDATION_HARNESS_RECEIPT
$BaselineReceipt = $env:EXACT_JAR_VALIDATION_BASELINE_RECEIPT
if ($Lane -notin @('client', 'server', 'gametest')) {
    throw 'EXACT_JAR_VALIDATION_LANE must be client, server or gametest'
}
if ($RuntimeGroup -and $RuntimeGroup -cnotmatch '^[a-z0-9][a-z0-9._-]{0,38}$') {
    throw 'EXACT_JAR_VALIDATION_RUNTIME_GROUP must name one runtime group'
}
if ([string]::IsNullOrWhiteSpace($TargetConfig)) {
    throw 'EXACT_JAR_VALIDATION_TARGET_CONFIG is required'
}
if ([string]::IsNullOrWhiteSpace($HarnessReceipt)) {
    throw 'EXACT_JAR_VALIDATION_HARNESS_RECEIPT is required'
}
if ([string]::IsNullOrWhiteSpace($BaselineReceipt)) {
    throw 'EXACT_JAR_VALIDATION_BASELINE_RECEIPT is required'
}

$projectRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$gradleRunner = Join-Path $PSScriptRoot 'run_gradle.py'
$hiddenDesktop = Join-Path $PSScriptRoot 'hidden_desktop.ps1'
if (-not (Test-Path -LiteralPath $gradleRunner -PathType Leaf)) {
    throw "Project Gradle runner is missing: $gradleRunner"
}
if ($IsWindows -and -not (Test-Path -LiteralPath $hiddenDesktop -PathType Leaf)) {
    throw "Hidden desktop launcher is missing: $hiddenDesktop"
}

$runtimeRoot = Join-Path $projectRoot 'build\validation-runtime'
if ($RuntimeGroup) { $runtimeRoot = Join-Path $runtimeRoot "groups\$RuntimeGroup" }
$runtimeDirectory = Join-Path $runtimeRoot $Lane
$task = if ($Lane -eq 'client') {
    'runValidationClient'
} elseif ($Lane -eq 'gametest') {
    'runValidationGameTest'
} else {
    'runValidationServer'
}
$python = (Get-Command $(if ($IsWindows) { 'python' } else { 'python3' }) -CommandType Application -ErrorAction Stop |
    Select-Object -First 1).Source
$arguments = @(
    $gradleRunner
    'gradle'
    '--'
    $task
    '--no-daemon'
    "-PvalidationTargetConfig=$TargetConfig"
    "-PvalidationHarnessReceipt=$HarnessReceipt"
    "-PvalidationBaselineReceipt=$BaselineReceipt"
    "-PmodporterRuntimeDirectory=$runtimeDirectory"
)
if ($RuntimeGroup) { $arguments += "-PvalidationRuntimeGroup=$RuntimeGroup" }
if ($env:EXACT_JAR_VALIDATION_OFFLINE -ceq 'true') { $arguments += '--offline' }
if ($Lane -eq 'gametest') {
    # Smoke unless the lane derived upstream tests; the build re-validates both values.
    $mode = if ([string]::IsNullOrWhiteSpace($env:EXACT_JAR_VALIDATION_GAMETEST_MODE)) { 'smoke' } else { $env:EXACT_JAR_VALIDATION_GAMETEST_MODE }
    if ($mode -notin @('smoke', 'upstream')) {
        throw 'EXACT_JAR_VALIDATION_GAMETEST_MODE must be smoke or upstream'
    }
    $arguments += "-PvalidationGameTestMode=$mode"
    if ($mode -eq 'upstream') {
        $namespace = $env:EXACT_JAR_VALIDATION_GAMETEST_NAMESPACE
        if ($namespace -notmatch '^[a-z0-9_.\-]+$' -or $namespace -eq 'exact_jar_validation') {
            throw 'EXACT_JAR_VALIDATION_GAMETEST_NAMESPACE must name one candidate test namespace in upstream mode'
        }
        # The namespace, not a wildcard, crosses the launcher; the build forms <namespace>:*.
        $arguments += "-PvalidationGameTestNamespace=$namespace"
    }
}

if ($IsLinux) {
    if ($Lane -eq 'client') { throw 'The client lane requires a Windows renderer runner' }
    & $python @arguments
    exit $LASTEXITCODE
}

& $hiddenDesktop `
    -Executable $python `
    -ArgumentList $arguments `
    -DesktopName "exact-jar-validation-$Lane-$PID"
exit $LASTEXITCODE



