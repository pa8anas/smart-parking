[CmdletBinding()]
param([ValidatePattern('^[a-z0-9][a-z0-9_-]*$')][string]$ProjectName = 'smart-parking-secure-demo')

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
& "$PSScriptRoot/init-mqtt-secure.ps1" -ProjectName $ProjectName
$compose = @('--context','default','compose','--project-directory',$root,'-p',$ProjectName,
    '-f',(Join-Path $root 'compose.yaml'),'-f',(Join-Path $root 'compose.demo.yaml'),
    '-f',(Join-Path $root 'compose.mqtt-secure.yaml'),'--profile','mqtt-secure')
& docker @compose config --quiet
if ($LASTEXITCODE -ne 0) { throw 'Invalid authenticated MQTT Compose configuration. Check .env and generated credentials.' }
& docker @compose up -d --build --wait --wait-timeout 180 recommendation-service occupancy-service forecast-service
if ($LASTEXITCODE -ne 0) { throw 'Services did not become ready in the authenticated MQTT project.' }

$ports = @{auth=8083; parking=8081; booking=8082; occupancy=8084; forecast=8085; payment=8086; recommendation=8087}
foreach ($service in $ports.Keys) {
    $endpoint = & docker @compose port "$service-service" $ports[$service]
    if ($LASTEXITCODE -ne 0 -or -not $endpoint) { throw "No published port for $service-service." }
    $address = 'http://' + $endpoint.Trim()
    $variable = $service.ToUpperInvariant() + '_SERVICE_URL'
    [Environment]::SetEnvironmentVariable($variable, $address, 'Process')
    Write-Output "$variable = $address"
}
$env:MQTT_SECURE_PROJECT = $ProjectName
Write-Output "Authenticated MQTT project: $ProjectName"
