$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$configuration = Join-Path $root '.env'
if (Test-Path -LiteralPath $configuration) {
    Write-Output 'Using the existing local .env.'
    return
}

$example = Join-Path $root '.env.example'
$keys = Get-Content -LiteralPath $example |
    ForEach-Object { if ($_ -match '^([A-Z][A-Z0-9_]*)=$') { $Matches[1] } }
if (-not $keys) { throw 'No database settings found in .env.example.' }
$random = [Security.Cryptography.RandomNumberGenerator]::Create()
try {
    $settings = foreach ($key in $keys) {
        $bytes = New-Object byte[] 24
        $random.GetBytes($bytes)
        $key + '=' + [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
    }
} finally {
    $random.Dispose()
}

$file = [IO.File]::Open($configuration, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write)
try {
    $writer = [IO.StreamWriter]::new($file)
    try { $writer.WriteLine(($settings -join [Environment]::NewLine)) }
    finally { $writer.Dispose() }
} finally {
    $file.Dispose()
}
Write-Output 'Created .env with local database credentials.'
