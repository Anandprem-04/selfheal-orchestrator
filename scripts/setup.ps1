# =============================================================================
# Creates .env from .env.example with a fresh random value for every secret.
# Run once, from the project folder:
#     powershell -ExecutionPolicy Bypass -File scripts\setup.ps1
# Use -Force to replace an existing .env (all secrets change; databases created with
# the old passwords must then be removed: docker compose down -v).
# =============================================================================
param([switch]$Force)
$ErrorActionPreference = "Stop"
$root = Resolve-Path (Join-Path $PSScriptRoot "..")
$envFile = Join-Path $root ".env"
$example = Join-Path $root ".env.example"

if ((Test-Path $envFile) -and -not $Force) {
    Write-Host ".env already exists. Nothing changed. Use -Force to make a new one."
    exit 0
}

function New-Secret([int]$bytes = 24) {
    $buffer = New-Object byte[] $bytes
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($buffer)
    # Letters and digits only, so the value is safe in URLs, YAML and shells
    return ([Convert]::ToBase64String($buffer) -replace '[^A-Za-z0-9]', '')
}

$lines = Get-Content $example | ForEach-Object {
    if ($_ -match '^([A-Z_]+)=CHANGE_ME$') {
        $name = $Matches[1]
        $value = if ($name -eq 'AUTH_TOKEN_SECRET') { (New-Secret 32) + (New-Secret 16) } else { New-Secret }
        "$name=$value"
    } else {
        $_
    }
}
# Write without a byte-order mark, which docker compose cannot read
[System.IO.File]::WriteAllLines($envFile, $lines, (New-Object System.Text.UTF8Encoding $false))

$password = ($lines | Where-Object { $_ -like 'DASHBOARD_ADMIN_PASSWORD=*' }) -replace '^DASHBOARD_ADMIN_PASSWORD=', ''
Write-Host ""
Write-Host "Created .env with new random secrets."
Write-Host "Dashboard login:  admin / $password"
Write-Host "(It is in .env. Keep that file private; it is never committed to Git.)"
Write-Host ""
Write-Host "Next:  docker compose up -d --build"
