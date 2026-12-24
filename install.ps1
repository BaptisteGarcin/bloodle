# Copies bloodle to %LOCALAPPDATA%\Programs\bloodle and puts its bin folder on the user's PATH.
# Works from the sources, after build.sh, and from an unpacked release.
# Usage: powershell -ExecutionPolicy Bypass -File install.ps1 [-NoPath]
param([switch] $NoPath)
$ErrorActionPreference = 'Stop'
$from = $PSScriptRoot
if (-not (Test-Path "$from\bin\bloodle.exe")) { $from = "$PSScriptRoot\dist" }
if (-not (Test-Path "$from\bin\bloodle.exe")) { throw 'run build.sh in Git Bash first' }
$to = Join-Path $env:LOCALAPPDATA 'Programs\bloodle'
# A worker of the version before keeps its files open.
if (Test-Path "$to\bin\bloodle.exe") {
    & "$to\bin\bloodle.exe" --stop | Out-Null
    Start-Sleep -Milliseconds 500
}
New-Item -ItemType Directory -Force "$to\bin", "$to\lib" | Out-Null
foreach ($try in 1..20) {
    try {
        Copy-Item "$from\lib\*" "$to\lib\" -Force
        Copy-Item "$from\bin\bloodle.exe" "$to\bin\bloodle.exe" -Force
        break
    } catch {
        if ($try -eq 20) { throw }
        Start-Sleep -Milliseconds 250
    }
}
"installed: $to\bin\bloodle.exe"
if (-not $NoPath) {
    # Read without expanding, so that entries like %USERPROFILE%\bin stay as they are.
    $key = [Microsoft.Win32.Registry]::CurrentUser.OpenSubKey('Environment', $true)
    $old = [string] $key.GetValue('Path', '', 'DoNotExpandEnvironmentNames')
    if (($old -split ';') -notcontains "$to\bin") {
        $new = (@($old.TrimEnd(';'), "$to\bin") | Where-Object { $_ }) -join ';'
        $key.SetValue('Path', $new, 'ExpandString')
        # Setting any variable this way tells running programs to look again.
        [Environment]::SetEnvironmentVariable('BLOODLE_INSTALLING', '1', 'User')
        [Environment]::SetEnvironmentVariable('BLOODLE_INSTALLING', $null, 'User')
        "added $to\bin to your PATH: open a new terminal"
    }
    $key.Close()
}
if (-not (Get-Command curl.exe -ErrorAction SilentlyContinue)) { 'bloodle needs curl.exe to download dependencies' }
