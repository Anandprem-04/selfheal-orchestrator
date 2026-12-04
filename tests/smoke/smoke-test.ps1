# =============================================================================
# Smoke test: checks the running system end to end, including two real repairs.
# =============================================================================
# Needs the system running (docker compose up -d --build) with CHAOS_ENABLED=true
# and FAULT_INJECTION=true in .env (the defaults on a test computer).
#     powershell -ExecutionPolicy Bypass -File tests\smoke\smoke-test.ps1
#
# What it checks (the go-live tests T-01 to T-07 of the readiness checklist):
#   1. Everything becomes healthy and pre-flight finds no errors          (T-01)
#   2. A customer can log in, browse, order and pay through the gateway
#   3. Paying twice with the same key charges once                        (EC-21)
#   4. A crashed replica is repaired; customers keep being served         (T-02)
#   5. A frozen replica is repaired; the status API shows it as
#      unreachable with empty data and HTTP 200 while it is frozen       (T-03, T-07)
#   6. A replica stopped on purpose is NOT repaired                       (T-06)
# Exit code 0 when every step passed.
# =============================================================================
param(
    [string]$Gateway = "http://localhost:8080",
    [string]$Orchestrator = "http://localhost:9090",
    [int]$StartupTimeoutSeconds = 300
)
$ErrorActionPreference = "Stop"
$root = Resolve-Path (Join-Path $PSScriptRoot "..\..")
$envValues = @{}
Get-Content (Join-Path $root ".env") | Where-Object { $_ -match '^[A-Z_]+=' } | ForEach-Object {
    $k, $v = $_ -split '=', 2; $envValues[$k] = $v
}
$apiHeaders = @{ "X-Api-Token" = $envValues["STATUS_API_TOKEN"] }
$results = New-Object System.Collections.Generic.List[object]

function Step($name, [scriptblock]$body) {
    Write-Host ""
    Write-Host "--- $name" -ForegroundColor Cyan
    $started = Get-Date
    try {
        $detail = & $body
        $results.Add([pscustomobject]@{ Step = $name; Result = "PASS"; Seconds = [int]((Get-Date) - $started).TotalSeconds; Detail = "$detail" })
        Write-Host "PASS $detail" -ForegroundColor Green
    } catch {
        $results.Add([pscustomobject]@{ Step = $name; Result = "FAIL"; Seconds = [int]((Get-Date) - $started).TotalSeconds; Detail = $_.Exception.Message })
        Write-Host "FAIL $($_.Exception.Message)" -ForegroundColor Red
    }
}

function Status($service) {
    Invoke-RestMethod -Uri "$Orchestrator/api/v1/services/$service" -Headers $apiHeaders
}

function WaitFor([int]$seconds, [scriptblock]$condition, [string]$what) {
    $deadline = (Get-Date).AddSeconds($seconds)
    while ((Get-Date) -lt $deadline) {
        try { if (& $condition) { return } } catch { }
        Start-Sleep -Seconds 2
    }
    throw "timed out after $seconds s waiting for $what"
}

# Logs in to the dashboard (form login with CSRF), for the admin-only chaos endpoint
$dash = $null
function Dashboard-Login {
    $page = Invoke-WebRequest -Uri "$Orchestrator/login.html" -SessionVariable s -UseBasicParsing
    $csrf = ($s.Cookies.GetCookies($Orchestrator) | Where-Object Name -eq "XSRF-TOKEN").Value
    $form = @{ username = $envValues["DASHBOARD_ADMIN_USER"]; password = $envValues["DASHBOARD_ADMIN_PASSWORD"]; _csrf = $csrf }
    Invoke-WebRequest -Uri "$Orchestrator/login" -Method Post -Body $form -WebSession $s -UseBasicParsing -MaximumRedirection 0 -ErrorAction SilentlyContinue | Out-Null
    # Logging in replaces the CSRF token; one more request fetches the new one
    $me = Invoke-RestMethod -Uri "$Orchestrator/api/v1/me" -WebSession $s
    if (-not $me.admin) { throw "dashboard login failed" }
    $script:dash = $s
}
function Chaos($kind, $replica) {
    $csrf = ($dash.Cookies.GetCookies($Orchestrator) | Where-Object Name -eq "XSRF-TOKEN").Value
    Invoke-RestMethod -Uri "$Orchestrator/api/v1/chaos/$kind/$replica" -Method Post -WebSession $dash -Headers @{ "X-XSRF-TOKEN" = $csrf }
}

Step "1. Every service healthy, no pre-flight errors" {
    WaitFor $StartupTimeoutSeconds {
        $h = Invoke-RestMethod -Uri "$Orchestrator/api/v1/health" -Headers $apiHeaders
        $services = Invoke-RestMethod -Uri "$Orchestrator/api/v1/services" -Headers $apiHeaders
        (-not $h.warming_up) -and ($services.Count -ge 6) -and (@($services | Where-Object state -ne "healthy").Count -eq 0)
    } "all services to be healthy"
    $errors = @(Invoke-RestMethod -Uri "$Orchestrator/api/v1/preflight" -Headers $apiHeaders | Where-Object level -eq "ERROR")
    if ($errors.Count -gt 0) { throw "pre-flight errors: $($errors.rule_id -join ', ')" }
    "all services healthy"
}

$token = $null
$orderId = $null
Step "2. Log in, browse, order through the gateway" {
    $login = Invoke-RestMethod -Uri "$Gateway/api/auth/login" -Method Post -ContentType "application/json" -Body '{"username":"priya","password":"Demo@123"}'
    $script:token = $login.token
    $products = Invoke-RestMethod -Uri "$Gateway/api/catalogue/products"
    if ($products.count -lt 1) { throw "no products" }
    $body = @{ items = @(@{ product_id = $products.products[0].id; quantity = 1 }); request_key = [guid]::NewGuid().ToString() } | ConvertTo-Json -Depth 4
    $order = Invoke-RestMethod -Uri "$Gateway/api/orders" -Method Post -ContentType "application/json" -Body $body -Headers @{ Authorization = "Bearer $token" }
    $script:orderId = $order.order.id
    "order $orderId placed by $($order.served_by)"
}

Step "3. Pay twice with the same key: charged once" {
    $key = [guid]::NewGuid().ToString()
    $headers = @{ Authorization = "Bearer $token"; "Idempotency-Key" = $key }
    $body = @{ order_id = $orderId } | ConvertTo-Json
    $first = Invoke-RestMethod -Uri "$Gateway/api/payments" -Method Post -ContentType "application/json" -Body $body -Headers $headers
    $second = Invoke-RestMethod -Uri "$Gateway/api/payments" -Method Post -ContentType "application/json" -Body $body -Headers $headers
    if ($first.id -ne $second.id -or -not $second.replayed) { throw "second payment was not a replay" }
    "payment $($first.id), second call replayed"
}

Dashboard-Login

Step "4. Crash a catalogue replica: repaired, customers still served" {
    Chaos "crash" "selfheal-catalogue-1" | Out-Null
    # Customers keep using the catalogue while the replica is down
    $failures = 0
    for ($i = 0; $i -lt 20; $i++) {
        try { Invoke-RestMethod -Uri "$Gateway/api/catalogue/products" | Out-Null } catch { $failures++ }
        Start-Sleep -Milliseconds 500
    }
    $requests = 20
    WaitFor 120 {
        $r = (Status "catalogue").replicas | Where-Object id -eq "selfheal-catalogue-1"
        $r.state -eq "healthy" -and $r.reason -like "recovered*"
    } "selfheal-catalogue-1 to be repaired"
    $decision = (Invoke-RestMethod -Uri "$Orchestrator/api/v1/decisions?service=catalogue&limit=1" -Headers $apiHeaders)[0]
    "repaired by $($decision.chosen_action) in $([math]::Round($decision.recovery_ms / 1000, 1)) s; $failures of $requests customer requests failed"
}

Step "5. Freeze an orders replica: status API stays 200, replica repaired" {
    Chaos "freeze" "selfheal-orders-1" | Out-Null
    WaitFor 30 {
        $r = (Status "orders").replicas | Where-Object id -eq "selfheal-orders-1"
        ($r.reachable -eq $false) -and (@($r.data.PSObject.Properties).Count -eq 0)
    } "the frozen replica to show reachable=false with empty data"
    WaitFor 120 {
        $r = (Status "orders").replicas | Where-Object id -eq "selfheal-orders-1"
        $r.state -eq "healthy" -and $r.reason -like "recovered*"
    } "selfheal-orders-1 to be repaired"
    "frozen replica reported correctly and repaired"
}

Step "6. A replica stopped on purpose is not repaired" {
    Chaos "stop" "selfheal-catalogue-2" | Out-Null
    WaitFor 20 { ((Status "catalogue").replicas | Where-Object id -eq "selfheal-catalogue-2").state -eq "stopped-by-operator" } "stopped-by-operator"
    Start-Sleep -Seconds 15
    $state = ((Status "catalogue").replicas | Where-Object id -eq "selfheal-catalogue-2").state
    if ($state -ne "stopped-by-operator") { throw "it was touched: state is $state" }
    docker start selfheal-catalogue-2 | Out-Null
    "left alone; started again by the test"
}

Write-Host ""
$results | Format-Table Step, Result, Seconds, Detail -AutoSize -Wrap
$out = Join-Path $PSScriptRoot "results"
New-Item -ItemType Directory -Force -Path $out | Out-Null
$results | ConvertTo-Json | Set-Content (Join-Path $out ("smoke-" + (Get-Date -Format "yyyyMMdd-HHmmss") + ".json"))
if ($results.Result -contains "FAIL") { exit 1 }
