[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Directory,
    [Parameter(Mandatory)][string]$StartUtc,
    [Parameter(Mandatory)][string]$Jar
)

$ErrorActionPreference = 'Stop'
$Directory = [IO.Path]::GetFullPath($Directory)
$Jar = (Resolve-Path -LiteralPath $Jar).Path
New-Item -ItemType Directory -Path $Directory -Force | Out-Null
$lock = [IO.File]::Open((Join-Path $Directory 'observer.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
$trackerProcess = $null
try {
    if (Get-NetTCPConnection -LocalPort 18081 -State Listen -ErrorAction SilentlyContinue) {
        throw 'Port 18081 is already in use.'
    }
    $localJar = Join-Path $Directory 'tracker.jar'
    Copy-Item -LiteralPath $Jar -Destination $localJar -Force
    $env:POSTGRES_PORT = '55435'
    $env:POSTGRES_DB = 'manga_tracker_m03_observe'
    $env:TRACKER_SYNC_INTERVAL = 'PT15M'
    $env:TRACKER_SYNC_INITIAL_DELAY = 'PT15M'
    $env:MANGADEX_CONNECT_TIMEOUT = '4s'
    $env:MANGADEX_READ_TIMEOUT = '10s'
    $launch = @{
        FilePath = Join-Path $env:JAVA_HOME 'bin/java.exe'
        ArgumentList = '-Djava.net.preferIPv4Stack=true -jar "{0}" --server.port=18081' -f $localJar
        WindowStyle = 'Hidden'
        PassThru = $true
        RedirectStandardOutput = Join-Path $Directory 'tracker.log'
        RedirectStandardError = Join-Path $Directory 'tracker.err.log'
    }
    $trackerProcess = Start-Process @launch
    $healthy = $false
    for ($attempt = 0; $attempt -lt 25 -and -not $trackerProcess.HasExited; $attempt++) {
        try {
            $health = Invoke-RestMethod 'http://127.0.0.1:18081/actuator/health' -TimeoutSec 2
            if ($health.status -eq 'UP') {
                $healthy = $true
                break
            }
        } catch {
            Start-Sleep -Seconds 1
        }
    }
    if (-not $healthy) { throw 'Isolated tracker failed to start.' }
    & (Join-Path $PSScriptRoot 'Observe-M03.ps1') -Directory $Directory -StartUtc $StartUtc
} finally {
    if ($null -ne $trackerProcess) {
        $trackerProcess.Refresh()
        if (-not $trackerProcess.HasExited) {
            Stop-Process -InputObject $trackerProcess
        }
    }
    $lock.Dispose()
}
