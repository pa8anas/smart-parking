[CmdletBinding()]
param([ValidatePattern('^[a-z0-9][a-z0-9_-]*$')][string]$ProjectName = 'smart-parking-secure-demo')

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$directory = Join-Path $root "target/mqtt-secure/$ProjectName"
$files = @('passwords', 'subscriber.password', 'simulator.conf', 'health.conf')
$existing = @($files | Where-Object { Test-Path -LiteralPath (Join-Path $directory $_) })
if ($existing.Count -eq $files.Count) {
    $env:MQTT_SECURE_DIR = $directory.Replace('\','/')
    return
}
if ($existing.Count -gt 0) {
    throw 'Incomplete MQTT credentials. Choose a new Compose project name.'
}

$identities = [ordered]@{'occupancy-reader' = ''; 'parking-simulator' = ''; 'broker-health' = ''}
$random = [Security.Cryptography.RandomNumberGenerator]::Create()
try {
    foreach ($identity in @($identities.Keys)) {
        $bytes = New-Object byte[] 24
        $random.GetBytes($bytes)
        $identities[$identity] = [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
    }
} finally {
    $random.Dispose()
}

# Plaintext travels on stdin inside the disposable task container. Only hashes come back.
$plaintext = foreach ($identity in $identities.Keys) { "${identity}:$($identities[$identity])" }
$brokerImage = 'eclipse-mosquitto@sha256:fa12172a051310efe5bcb7a6a11b77bd5faacb82cbacd7742aa758bf024fd8e4'
$hashes = @($plaintext | docker --context default run --rm -i --entrypoint sh $brokerImage `
    -ec 'umask 077; tr -d ''\015'' > /tmp/mqtt-immediate; mosquitto_passwd -U /tmp/mqtt-immediate; cat /tmp/mqtt-immediate')
$hashResult = $LASTEXITCODE
$actualUsers = @($hashes | ForEach-Object { if ($_ -match '^([a-z-]+):\$[0-9]+\$') { $Matches[1] } })
if ($hashResult -ne 0 -or $hashes.Count -ne $identities.Count -or $actualUsers.Count -ne $identities.Count -or
        (Compare-Object @($identities.Keys) $actualUsers)) {
    throw 'Unable to generate the Mosquitto password file.'
}

New-Item -ItemType Directory -Path $directory -Force | Out-Null
$encoding = New-Object System.Text.UTF8Encoding($false)
[IO.File]::WriteAllLines((Join-Path $directory 'passwords'), [string[]]$hashes, $encoding)
[IO.File]::WriteAllText((Join-Path $directory 'subscriber.password'), $identities['occupancy-reader'], $encoding)
foreach ($definition in @(@('simulator.conf','parking-simulator'), @('health.conf','broker-health'))) {
    $identity = $definition[1]
    [IO.File]::WriteAllLines((Join-Path $directory $definition[0]),
        [string[]]@("-u $identity", "-P $($identities[$identity])"), $encoding)
}
$env:MQTT_SECURE_DIR = $directory.Replace('\','/')
