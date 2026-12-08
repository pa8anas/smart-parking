[CmdletBinding()]
param(
    [ValidatePattern('^[a-z0-9][a-z0-9_-]*$')][string]$ProjectName = $(if ($env:MQTT_SECURE_PROJECT) { $env:MQTT_SECURE_PROJECT } else { 'smart-parking-secure-demo' }),
    [ValidateSet(1, 2, 3, 1001)][int]$SpaceId = 1,
    [ValidateSet('FREE', 'OCCUPIED')][string]$State = 'OCCUPIED'
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
& "$PSScriptRoot/init-mqtt-secure.ps1" -ProjectName $ProjectName
$compose = @('--context','default','compose','--project-directory',$root,'-p',$ProjectName,
    '-f',(Join-Path $root 'compose.yaml'),'-f',(Join-Path $root 'compose.demo.yaml'),
    '-f',(Join-Path $root 'compose.mqtt-secure.yaml'),'--profile','mqtt-secure')
$payload = [ordered]@{
    eventId=[guid]::NewGuid().ToString()
    spaceId=$SpaceId
    measuredAt=[DateTime]::UtcNow.ToString('o')
    state=$State
    source='simulator'
} | ConvertTo-Json -Compress
$payload | & docker @compose run --rm --no-deps -T --entrypoint mosquitto_pub mqtt-simulator `
    -o /run/secrets/mqtt-simulator-config -h mosquitto -V mqttv5 -q 1 -l `
    -t "smart-parking/v1/spaces/$SpaceId/occupancy"
if ($LASTEXITCODE -ne 0) { throw 'Authenticated telemetry publish failed.' }
Write-Output "Published simulated $State measurement for space $SpaceId with MQTT QoS 1."
