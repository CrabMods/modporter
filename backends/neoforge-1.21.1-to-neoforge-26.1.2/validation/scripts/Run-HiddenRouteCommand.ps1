Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# Runs one route command (the candidate's data generation) on the private hidden desktop. The owned-runtime
# session launches this script; the command is passed through EXACT_ROUTE_COMMAND_JSON so arguments with
# spaces and drive colons cross the process boundary unchanged.
$json = $env:EXACT_ROUTE_COMMAND_JSON
if ([string]::IsNullOrWhiteSpace($json)) {
    throw 'EXACT_ROUTE_COMMAND_JSON is required'
}
$command = $json | ConvertFrom-Json
$executable = [string]$command.executable
if (-not [IO.Path]::IsPathRooted($executable) -or -not (Test-Path -LiteralPath $executable -PathType Leaf)) {
    throw "Route command executable must be an existing absolute path: $executable"
}
$arguments = @($command.arguments | ForEach-Object { [string]$_ })
if ($IsLinux) {
    & $executable @arguments
    exit $LASTEXITCODE
}
$hiddenDesktop = Join-Path $PSScriptRoot 'hidden_desktop.ps1'
if (-not (Test-Path -LiteralPath $hiddenDesktop -PathType Leaf)) {
    throw "Hidden desktop launcher is missing: $hiddenDesktop"
}
& $hiddenDesktop `
    -Executable $executable `
    -ArgumentList $arguments `
    -DesktopName "exact-route-command-$PID"
exit $LASTEXITCODE
