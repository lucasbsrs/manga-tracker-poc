[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Directory,
    [Parameter(Mandatory)][string]$StartUtc,
    [uri]$Tracker = 'http://127.0.0.1:18081',
    [switch]$Once
)

$ErrorActionPreference = 'Stop'
$start = [DateTimeOffset]::Parse($StartUtc).ToUniversalTime()
$end = $start.AddDays(30)
if ([DateTimeOffset]::UtcNow -ge $end) { throw 'Observation window already ended.' }
$since = $start.AddHours(-48).ToString("yyyy-MM-dd'T'HH:mm:ss", [Globalization.CultureInfo]::InvariantCulture)
$cohort = @(Import-Csv (Join-Path $PSScriptRoot 'm03-cohort.csv'))
New-Item -ItemType Directory -Path $Directory -Force | Out-Null
$outputFile = Join-Path $Directory 'observations.jsonl'
$mappingFile = Join-Path $Directory 'cohort.json'
$seen = @{}
$lastFull = @{}
$lastRun = @{}

function Write-Observation($entry) {
    $entry | ConvertTo-Json -Compress -Depth 6 | Add-Content -LiteralPath $outputFile -Encoding UTF8
}

if (Test-Path -LiteralPath $outputFile) {
    foreach ($line in Get-Content -LiteralPath $outputFile -Encoding UTF8) {
        $entry = ConvertFrom-Json $line
        switch ($entry.kind) {
            'publication' { $seen[$entry.externalId] = $true }
            'tracker' { $lastRun[$entry.mangaId] = [long]$entry.run.id }
            'probe' {
                if ($entry.complete) { $lastFull[$entry.mangaId] = $entry.observedAt }
            }
            'provider-stop' { throw 'Provider paused or blocked. Review its response before contacting it again.' }
        }
    }
}

$trackerRoot = $Tracker.AbsoluteUri.TrimEnd('/')
if (Test-Path -LiteralPath $mappingFile) {
    $works = Get-Content -LiteralPath $mappingFile -Raw -Encoding UTF8 | ConvertFrom-Json
    foreach ($work in $works) {
        $manga = Invoke-RestMethod "$trackerRoot/api/mangas/$($work.mangaId)" -TimeoutSec 10
        if ($manga.externalId -ne $work.externalId) { throw "Tracker mapping changed for $($work.title)." }
    }
} else {
    $works = @(
        foreach ($row in $cohort) {
            $body = @{provider='mangadex'; externalId=$row.externalId} | ConvertTo-Json -Compress
            try {
                $manga = Invoke-RestMethod "$trackerRoot/api/mangas" -Method Post -ContentType 'application/json' -Body $body -TimeoutSec 20
            } catch {
                throw "Cadastro de $($row.title) interrompido: $($_.Exception.Message)"
            }
            [pscustomobject]@{title=$row.title; cadence=$row.cadence; externalId=$row.externalId; mangaId=$manga.id}
            Start-Sleep -Seconds 1
        }
    )
    ConvertTo-Json -InputObject $works -Depth 3 | Set-Content -LiteralPath $mappingFile -Encoding UTF8
}

if ($works.Count -ne $cohort.Count) { throw 'Incomplete cohort mapping.' }
Add-Type -AssemblyName System.Net.Http
$handler = New-Object System.Net.Http.HttpClientHandler
$handler.UseProxy = $false
$handler.AllowAutoRedirect = $false
$client = New-Object System.Net.Http.HttpClient($handler)
$client.Timeout = [TimeSpan]::FromSeconds(12)
$client.DefaultRequestHeaders.UserAgent.ParseAdd('MangaTrackerPOC/0.1 (local M03 observation)')

try {
    $next = [DateTimeOffset]::UtcNow
    if ($next -lt $start) { $next = $start }
    while ($next -lt $end) {
        $wait = ($next - [DateTimeOffset]::UtcNow).TotalMilliseconds
        while ($wait -gt 0) {
            Start-Sleep -Milliseconds ([int][Math]::Min(60000, [Math]::Ceiling($wait)))
            $wait = ($next - [DateTimeOffset]::UtcNow).TotalMilliseconds
        }
        if ([DateTimeOffset]::UtcNow -ge $end) { break }
        foreach ($work in $works) {
            if ([DateTimeOffset]::UtcNow -ge $end) { break }
            $id = $work.mangaId
            try {
                $history = Invoke-RestMethod "$trackerRoot/api/mangas/$id/sync-runs?limit=100" -TimeoutSec 10
                foreach ($run in @($history.data | Sort-Object id)) {
                    if (-not $run.finishedAt -or $run.id -le [long]$lastRun[$id]) { continue }
                    Write-Observation @{kind='tracker'; mangaId=$id; observedAt=[DateTimeOffset]::UtcNow.ToString('o'); run=$run}
                    $lastRun[$id] = [long]$run.id
                }
            } catch {
                Write-Observation @{kind='tracker-gap'; mangaId=$id; observedAt=[DateTimeOffset]::UtcNow.ToString('o')}
            }

            try {
                $uri = "https://api.mangadex.org/manga/$($work.externalId)/feed?limit=100&updatedAtSince=$since&order%5BupdatedAt%5D=desc&translatedLanguage%5B%5D=en&translatedLanguage%5B%5D=pt-br&includeFuturePublishAt=0&includeFutureUpdates=0"
                $response = $client.GetAsync($uri).GetAwaiter().GetResult()
                try {
                    $now = [DateTimeOffset]::UtcNow.ToString('o')
                    $status = [int]$response.StatusCode
                    $type = $response.Content.Headers.ContentType.MediaType
                    if ($status -in 403,429 -or $type -eq 'text/html') {
                        Write-Observation @{kind='provider-stop'; mangaId=$id; observedAt=$now; status=$status}
                        throw 'MangaDex pediu pausa ou bloqueou a consulta.'
                    }
                    if ($status -ne 200 -or $type -ne 'application/json') {
                        Write-Observation @{kind='provider-gap'; mangaId=$id; observedAt=$now; status=$status}
                        continue
                    }
                    $feed = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult() | ConvertFrom-Json
                    if ($feed.result -ne 'ok' -or $feed.response -ne 'collection' -or $null -eq $feed.data) {
                        throw 'Unexpected feed format.'
                    }
                    $complete = $feed.total -le @($feed.data).Count
                    foreach ($item in $feed.data) {
                        if ($seen.ContainsKey($item.id)) { continue }
                        Write-Observation @{
                            kind='publication'; mangaId=$id; externalId=$item.id; observedAt=$now
                            previousCompleteProbeAt=$lastFull[$id]; language=$item.attributes.translatedLanguage
                            chapter=$item.attributes.chapter; volume=$item.attributes.volume; publishAt=$item.attributes.publishAt
                        }
                        $seen[$item.id] = $true
                    }
                    Write-Observation @{kind='probe'; mangaId=$id; observedAt=$now; complete=$complete; total=$feed.total}
                    if ($complete) { $lastFull[$id] = $now }
                } finally {
                    $response.Dispose()
                }
            } catch {
                if ($_.Exception.Message -eq 'MangaDex pediu pausa ou bloqueou a consulta.') { throw }
                Write-Observation @{kind='provider-gap'; mangaId=$id; observedAt=[DateTimeOffset]::UtcNow.ToString('o')}
            } finally {
                Start-Sleep -Seconds 1
            }
        }
        if ($Once) { break }
        $next = $next.AddMinutes(15)
        while ($next -lt [DateTimeOffset]::UtcNow) { $next = $next.AddMinutes(15) }
    }
} finally {
    $client.Dispose()
}
