[CmdletBinding()]
param([string]$ForecastUrl = $(if ($env:FORECAST_SERVICE_URL) { $env:FORECAST_SERVICE_URL } else { 'http://localhost:8085' }))

$ErrorActionPreference = 'Stop'
$fixtures = Get-Content -Raw (Join-Path $PSScriptRoot '../ml/model/parity.json') | ConvertFrom-Json
if (-not $fixtures) { throw 'Generate the reference cases in the notebook first.' }
$largest = 0.0
foreach ($example in $fixtures) {
    $request = @{timestamp=$example.timestamp; occupancyRate=$example.occupancyRate} | ConvertTo-Json -Compress
    $answer = Invoke-RestMethod -Method Post -Uri "$ForecastUrl/api/forecast" -ContentType 'application/json' -Body $request
    if ($answer.horizonMinutes -ne 30 -or $null -eq $answer.predictedRate) { throw 'Unexpected forecast response.' }
    $errorRate = [Math]::Abs([double]$answer.predictedRate - [double]$example.predictedRate)
    if ([double]::IsNaN($errorRate) -or $errorRate -gt 0.00001) { throw "Notebook mismatch for $($example.timestamp)." }
    $largest = [Math]::Max($largest,$errorRate)
}
Write-Output ("PASS {0} HTTP forecasts | max absolute difference {1:g6} | tolerance 1e-5" -f $fixtures.Count,$largest)
