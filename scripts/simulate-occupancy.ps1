[CmdletBinding()]
param(
    [ValidateSet('Demo', 'Free', 'Occupied')] [string]$Step = 'Demo',
    [string]$ProjectName = $(if ($env:IOT_DEMO_PROJECT) { $env:IOT_DEMO_PROJECT } else { 'smart-parking-iot-demo' }),
    [ValidateRange(1, 300)] [int]$DelaySeconds = 8,
    [switch]$SeedHistory
)

$ErrorActionPreference = 'Stop'
$compose = Join-Path $PSScriptRoot '../compose.yaml'
$topicPrefix = 'smart-parking/v1/spaces'

function Send-Measurements([int]$SpaceId, [object[]]$Measurements) {
    $lines = foreach ($sample in $Measurements) {
        $sample | ConvertTo-Json -Compress
    }
    $lines | docker --context default compose -p $ProjectName -f $compose exec -T mosquitto mosquitto_pub -h 127.0.0.1 -q 1 -l -t "$topicPrefix/$SpaceId/occupancy"
    if ($LASTEXITCODE -ne 0) { throw "MQTT publish failed for space $SpaceId." }
}

function New-Measurement([int]$SpaceId, [string]$State, [DateTimeOffset]$Time, [switch]$Historical) {
    $timestamp = $Time.UtcDateTime.ToString('o')
    $eventId = [guid]::NewGuid()
    if ($Historical) {
        # Replaying demo history preserves the event ID for the same space and instant.
        $hash = [Security.Cryptography.SHA256]::Create()
        try { $digest = $hash.ComputeHash([Text.Encoding]::UTF8.GetBytes("simulator/$SpaceId/$timestamp")) }
        finally { $hash.Dispose() }
        $eventId = New-Object Guid (,[byte[]]$digest[0..15])
    }
    [ordered]@{eventId=$eventId.ToString(); spaceId=$SpaceId; measuredAt=$timestamp; state=$State; source='simulator'}
}

function Send-Current([int]$SpaceId, [string]$State) {
    $sample = New-Measurement $SpaceId $State ([DateTimeOffset]::UtcNow)
    Send-Measurements $SpaceId @($sample)
    Write-Output ("MQTT QoS 1 | space {0} | {1} | {2} | {3}" -f $SpaceId,$State,$sample.measuredAt,$sample.eventId)
}

if ($SeedHistory) {
    $now = [DateTimeOffset]::UtcNow
    $hour = [DateTimeOffset]::new($now.Year,$now.Month,$now.Day,$now.Hour,0,0,[TimeSpan]::Zero)
    foreach ($spaceId in 1..3) {
        $batch = foreach ($halfHour in 0..11) {
            $time = $hour.AddHours(-6).AddMinutes(30*$halfHour + 20)
            $count = ($time.Hour + [int]($time.Minute -ge 30)) % 4
            $state = if ($spaceId -le $count) {'OCCUPIED'} else {'FREE'}
            New-Measurement $spaceId $state $time -Historical
        }
        Send-Measurements $spaceId $batch
    }
    Write-Output 'Published six hours of explicitly simulated history for Syntagma.'
    Send-Current 2 'OCCUPIED'
    Send-Current 3 'FREE'
}

if ($Step -ne 'Occupied') { Send-Current 1 'FREE' }
if ($Step -eq 'Demo') { Start-Sleep -Seconds $DelaySeconds }
if ($Step -ne 'Free') { Send-Current 1 'OCCUPIED' }
