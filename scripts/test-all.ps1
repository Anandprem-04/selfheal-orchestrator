# =============================================================================
# Runs every unit test of every module. Only Docker is needed: each language's
# tests run inside a matching container, so Python, Node.js, PHP and Maven do not
# have to be installed on this computer.
#     powershell -ExecutionPolicy Bypass -File scripts\test-all.ps1
# =============================================================================
$ErrorActionPreference = "Continue"
$root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$results = @()

function Run($name, $image, $workdir, $command) {
    Write-Host ""
    Write-Host "=== $name ===" -ForegroundColor Cyan
    docker run --rm -v "${root}:/src" -v "selfheal-test-cache:/cache" -w "/src/$workdir" $image sh -c $command
    $script:results += [pscustomobject]@{ Module = $name; Result = $(if ($LASTEXITCODE -eq 0) { "passed" } else { "FAILED" }) }
}

$maven = "mvn -B -q -Dmaven.repo.local=/cache/m2 verify"
Run "gateway"              "maven:3.9-eclipse-temurin-17" "gateway"                     $maven
Run "orchestrator"         "maven:3.9-eclipse-temurin-17" "orchestrator"                $maven
Run "auth-java"            "maven:3.9-eclipse-temurin-17" "services/auth-java"          $maven
Run "payment-java"         "maven:3.9-eclipse-temurin-17" "services/payment-java"       $maven
Run "catalogue-python"     "python:3.12-slim"             "services/catalogue-python"   "pip install -q --cache-dir /cache/pip -r requirements-dev.txt && python -m pytest -q -p no:cacheprovider"
Run "order-php"            "php:8.3-cli"                  "services/order-php"          "for f in src/*.php public/*.php; do php -l `$f >/dev/null || exit 1; done && php tests/run_tests.php"
Run "notification-node"    "node:22-alpine"               "services/notification-node"  "npm ci --cache /cache/npm --no-audit --no-fund >/dev/null && npm test"

Write-Host ""
$results | Format-Table -AutoSize
if ($results.Result -contains "FAILED") { exit 1 }
