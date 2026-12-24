# Installs a published bloodle on Windows: no Blood and no C compiler needed, only a JDK.
# Usage: powershell -ExecutionPolicy Bypass -File get.ps1 [-Version 1.2.3], the latest one by default.
param([string] $Version = '')
$ErrorActionPreference = 'Stop'
# Its progress bar makes Windows PowerShell download many times slower.
$ProgressPreference = 'SilentlyContinue'
if ($env:PROCESSOR_ARCHITECTURE -ne 'AMD64') { throw "no published bloodle for Windows on $env:PROCESSOR_ARCHITECTURE" }
[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
$name = 'bloodle-windows-x86_64'
$base = if ($env:BLOODLE_RELEASES) { $env:BLOODLE_RELEASES } else { 'https://github.com/BaptisteGarcin/bloodle/releases' }
$base = if ($Version) { "$base/download/v$($Version -replace '^v', '')" } else { "$base/latest/download" }
$tmp = Join-Path ([IO.Path]::GetTempPath()) ([IO.Path]::GetRandomFileName())
New-Item -ItemType Directory $tmp | Out-Null
try {
    foreach ($f in "$name.zip", 'SHA256SUMS') { Invoke-WebRequest -UseBasicParsing "$base/$f" -OutFile "$tmp\$f" }
    $want = foreach ($l in Get-Content "$tmp\SHA256SUMS") { $p = $l -split '\s+\*?'; if ($p[1] -eq "$name.zip") { $p[0] } }
    if (-not $want -or (Get-FileHash "$tmp\$name.zip" -Algorithm SHA256).Hash -ne $want) { throw "checksum mismatch: $name.zip" }
    Expand-Archive "$tmp\$name.zip" $tmp
    & "$tmp\$name\install.ps1"
} finally {
    Remove-Item -Recurse -Force $tmp
}
