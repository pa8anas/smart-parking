[CmdletBinding()]
param([string]$ProjectName = 'smart-parking-iot-demo')

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$compose = @('--context','default','compose','-p',$ProjectName,
    '-f',(Join-Path $root 'compose.yaml'),'-f',(Join-Path $root 'compose.demo.yaml'))
& docker @compose config --quiet
if ($LASTEXITCODE -ne 0) { throw 'Invalid Compose configuration. Check the database passwords in .env.' }
& docker @compose up -d --build --wait --wait-timeout 180 recommendation-service occupancy-service forecast-service
if ($LASTEXITCODE -ne 0) { throw 'Demo services did not become ready.' }

# Export to this PowerShell session so javafx:run talks only to this project.
$ports = @{auth=8083; parking=8081; booking=8082; occupancy=8084; forecast=8085; payment=8086; recommendation=8087}
foreach ($service in $ports.Keys) {
    $endpoint = & docker @compose port "$service-service" $ports[$service]
    if ($LASTEXITCODE -ne 0 -or -not $endpoint) { throw "No published port for $service-service." }
    $variable = $service.ToUpperInvariant() + '_SERVICE_URL'
    [Environment]::SetEnvironmentVariable($variable, ('http://' + $endpoint.Trim()), 'Process')
    Write-Output ("{0} = http://{1}" -f $variable,$endpoint.Trim())
}
$env:IOT_DEMO_PROJECT = $ProjectName
Write-Output "MQTT simulator project: $ProjectName"
