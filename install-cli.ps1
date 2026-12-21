$ErrorActionPreference = "Stop"

$projectDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$archive = Join-Path $projectDir "dist\axl-cli.zip"
$installRoot = Join-Path $env:LOCALAPPDATA "AXL"
$launcher = Join-Path $installRoot "axl\bin\axl.bat"

if (-not (Test-Path $archive -PathType Leaf)) {
    throw "AXL CLI archive not found: $archive"
}

$java = Get-Command java -ErrorAction SilentlyContinue
if (-not $java) {
    throw "Java 17 or newer is required. Install a JDK, then rerun this script."
}

$versionOutput = & java -version 2>&1 | Out-String
if ($versionOutput -notmatch 'version "([0-9]+)') {
    throw "Could not determine the installed Java version."
}
if ([int]$Matches[1] -lt 17) {
    throw "Java 17 or newer is required."
}

New-Item -ItemType Directory -Force -Path $installRoot | Out-Null
Expand-Archive -Path $archive -DestinationPath $installRoot -Force
if (-not (Test-Path $launcher -PathType Leaf)) {
    throw "The CLI launcher was not found in the archive: $launcher"
}

$binDir = Split-Path -Parent $launcher
$userPath = [Environment]::GetEnvironmentVariable("Path", "User")
$entries = @($userPath -split ";" | Where-Object { $_ })
if ($entries -notcontains $binDir) {
    $newPath = (@($binDir) + $entries) -join ";"
    [Environment]::SetEnvironmentVariable("Path", $newPath, "User")
}

Write-Output "AXL AGL installed. Open a new terminal, then run: axl"
