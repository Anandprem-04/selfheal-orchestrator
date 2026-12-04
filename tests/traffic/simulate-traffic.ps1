# =============================================================================
# Customer traffic simulator: sends a steady stream of realistic shop requests
# through the gateway, so you can watch what customers experience while you
# break replicas on the dashboard, and how quickly the orchestrator repairs them.
# =============================================================================
#     powershell -ExecutionPolicy Bypass -File tests\traffic\simulate-traffic.ps1
#     powershell -ExecutionPolicy Bypass -File tests\traffic\simulate-traffic.ps1 -Rate 8 -Seconds 300
#
# Mix of requests (like real shoppers): 60% product list, 10% one product,
# 15% place an order, 10% pay for an order, 5% log in. Two demo customers take
# turns (priya and rahul, password Demo@123 from the seed data).
#
# Every second it prints one line: requests sent, answered OK, failed, rejected,
# average time, and which replicas answered. Stop with Ctrl+C; it then prints a
# summary per service and saves every request in tests\traffic\results\*.csv
# (time, service, method, path, status, milliseconds, replica, outcome).
#
# Outcomes:
#   ok        answered with 2xx
#   rejected  a business answer with 4xx: out of stock (409), token expired (401),
#             rate limit (429). The service worked; it said no.
#   failed    no answer, timeout, or 5xx (including the gateway's 502/503/504).
#             This is what an outage looks like to a customer.
# Availability in the summary = ok / (ok + failed).
#
# The chaos kinds "error" and "slow" are detected from the gateway's figures, so
# they need traffic like this to be noticed at all.
# =============================================================================
param(
    [string]$Gateway = "http://localhost:8080",
    [double]$Rate = 5,          # requests per second (the gateway allows 50 per second per client)
    [int]$Seconds = 0,          # how long to run; 0 = until Ctrl+C
    [int]$TimeoutMs = 5000,     # give up on a request after this long
    [switch]$NoCsv              # do not save the per-request CSV
)
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Net.Http

$client = New-Object System.Net.Http.HttpClient
$client.Timeout = [TimeSpan]::FromMilliseconds($TimeoutMs)
$users = @("priya", "rahul")
$tokens = @{}
$pendingOrders = New-Object System.Collections.Generic.Queue[object]
$log = New-Object System.Collections.Generic.List[object]
$intervalMs = [math]::Max(10, [int](1000 / $Rate))

function Send([string]$method, [string]$path, [string]$json, [hashtable]$headers) {
    $request = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::new($method), "$Gateway$path")
    if ($json) {
        $request.Content = [System.Net.Http.StringContent]::new($json, [Text.Encoding]::UTF8, "application/json")
    }
    if ($headers) {
        foreach ($k in $headers.Keys) { [void]$request.Headers.TryAddWithoutValidation($k, [string]$headers[$k]) }
    }
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $code = 0
    $body = ""
    try {
        $response = $client.SendAsync($request).GetAwaiter().GetResult()
        $code = [int]$response.StatusCode
        $body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
    } catch {
        $inner = $_.Exception
        while ($inner.InnerException) { $inner = $inner.InnerException }
        $body = if ($inner -is [System.Threading.Tasks.TaskCanceledException]) { "timeout after $TimeoutMs ms" } else { $inner.Message }
    }
    $watch.Stop()
    $servedBy = ""
    if ($body -match '"served_by"\s*:\s*"([^"]+)"') { $servedBy = $Matches[1] }
    $outcome = if ($code -ge 200 -and $code -lt 300) { "ok" } elseif ($code -ge 400 -and $code -lt 500) { "rejected" } else { "failed" }
    return [pscustomobject]@{ Code = $code; Ms = $watch.ElapsedMilliseconds; Body = $body; ServedBy = $servedBy; Outcome = $outcome }
}

function Record([string]$service, [string]$method, [string]$path, $r) {
    $log.Add([pscustomobject]@{
        time = (Get-Date).ToString("o"); service = $service; method = $method; path = $path
        status = $r.Code; ms = $r.Ms; replica = $r.ServedBy; outcome = $r.Outcome
    })
    if ($r.Outcome -eq "failed") {
        $detail = $r.Body
        if ($detail.Length -gt 90) { $detail = $detail.Substring(0, 90) }
        Write-Host ("    FAIL {0} {1} -> {2} {3}" -f $method, $path, $(if ($r.Code) { $r.Code } else { "no answer" }), $detail) -ForegroundColor Red
    }
}

function Login([string]$user) {
    $r = Send "POST" "/api/auth/login" ('{"username":"' + $user + '","password":"Demo@123"}') $null
    Record "auth" "POST" "/api/auth/login" $r
    if ($r.Outcome -eq "ok" -and $r.Body -match '"token"\s*:\s*"([^"]+)"') { $tokens[$user] = $Matches[1] }
}

function Auth([string]$user) {
    if (-not $tokens.ContainsKey($user)) { Login $user }
    if ($tokens.ContainsKey($user)) { return @{ Authorization = "Bearer " + $tokens[$user] } }
    return $null
}

function OneRequest([int]$n) {
    $user = $users[$n % $users.Count]
    $roll = Get-Random -Maximum 100
    if ($roll -lt 60) {
        $r = Send "GET" "/api/catalogue/products" $null $null
        Record "catalogue" "GET" "/api/catalogue/products" $r
    } elseif ($roll -lt 70) {
        $id = Get-Random -Minimum 1 -Maximum 9
        $r = Send "GET" "/api/catalogue/products/$id" $null $null
        Record "catalogue" "GET" "/api/catalogue/products/{id}" $r
    } elseif ($roll -lt 85) {
        $headers = Auth $user
        if (-not $headers) { return }
        $product = Get-Random -Minimum 1 -Maximum 9
        $json = '{"items":[{"product_id":' + $product + ',"quantity":1}],"request_key":"' + [guid]::NewGuid() + '"}'
        $r = Send "POST" "/api/orders" $json $headers
        Record "orders" "POST" "/api/orders" $r
        if ($r.Code -eq 401) { $tokens.Remove($user) }
        if ($r.Outcome -eq "ok") {
            try {
                $placed = ($r.Body | ConvertFrom-Json).order
                if ($placed.id) { $pendingOrders.Enqueue([pscustomobject]@{ Id = [long]$placed.id; User = $user }) }
            } catch { }
            while ($pendingOrders.Count -gt 50) { [void]$pendingOrders.Dequeue() }
        }
    } elseif ($roll -lt 95) {
        if ($pendingOrders.Count -eq 0) {
            $r = Send "GET" "/api/catalogue/products" $null $null
            Record "catalogue" "GET" "/api/catalogue/products" $r
            return
        }
        # An order is paid by the customer who placed it
        $order = $pendingOrders.Dequeue()
        $headers = Auth $order.User
        if (-not $headers) { return }
        $headers["Idempotency-Key"] = [guid]::NewGuid().ToString()
        $r = Send "POST" "/api/payments" ('{"order_id":' + $order.Id + '}') $headers
        Record "payment" "POST" "/api/payments" $r
        if ($r.Code -eq 401) { $tokens.Remove($order.User) }
    } else {
        Login $user
    }
}

Write-Host "Sending about $Rate requests per second to $Gateway. Press Ctrl+C to stop." -ForegroundColor Cyan
Write-Host "Break a replica on the dashboard (http://localhost:9090) and watch the lines below." -ForegroundColor Cyan
Write-Host ""

$started = Get-Date
$n = 0
try {
    while ($Seconds -le 0 -or ((Get-Date) - $started).TotalSeconds -lt $Seconds) {
        $secondStart = Get-Date
        $before = $log.Count
        while (((Get-Date) - $secondStart).TotalMilliseconds -lt 1000) {
            $t0 = Get-Date
            OneRequest $n
            $n++
            $left = $intervalMs - [int]((Get-Date) - $t0).TotalMilliseconds
            if ($left -gt 0) { Start-Sleep -Milliseconds $left }
        }
        $batch = @($log | Select-Object -Skip $before)
        if ($batch.Count -eq 0) { continue }
        $ok = @($batch | Where-Object outcome -eq "ok").Count
        $failed = @($batch | Where-Object outcome -eq "failed").Count
        $rejected = @($batch | Where-Object outcome -eq "rejected").Count
        $avg = [int](($batch | Measure-Object ms -Average).Average)
        $replicas = ($batch | Where-Object replica | Group-Object replica | Sort-Object Name |
            ForEach-Object { "$($_.Name -replace '^selfheal-', ''):$($_.Count)" }) -join " "
        $line = "{0}  sent {1,2}  ok {2,2}  failed {3,2}  rejected {4,2}  avg {5,5} ms  | {6}" -f `
            (Get-Date).ToString("HH:mm:ss"), $batch.Count, $ok, $failed, $rejected, $avg, $replicas
        $colour = if ($failed -gt 0) { "Red" } elseif ($rejected -gt 0) { "Yellow" } else { "Green" }
        Write-Host $line -ForegroundColor $colour
    }
} finally {
    Write-Host ""
    Write-Host "Summary over $([int]((Get-Date) - $started).TotalSeconds) s" -ForegroundColor Cyan
    $summary = $log | Group-Object service | Sort-Object Name | ForEach-Object {
        $rows = $_.Group
        $ok = @($rows | Where-Object outcome -eq "ok").Count
        $failed = @($rows | Where-Object outcome -eq "failed").Count
        $times = @($rows | Sort-Object ms | ForEach-Object { $_.ms })
        $p95 = if ($times.Count) { $times[[math]::Min($times.Count - 1, [int][math]::Ceiling(0.95 * $times.Count) - 1)] } else { 0 }
        [pscustomobject]@{
            Service      = $_.Name
            Requests     = $rows.Count
            OK           = $ok
            Failed       = $failed
            Rejected     = @($rows | Where-Object outcome -eq "rejected").Count
            Availability = if ($ok + $failed) { "{0:N2} %" -f (100.0 * $ok / ($ok + $failed)) } else { "-" }
            AvgMs        = [int](($rows | Measure-Object ms -Average).Average)
            P95Ms        = $p95
        }
    }
    $summary | Format-Table -AutoSize | Out-String -Width 200 | Write-Host
    if (-not $NoCsv -and $log.Count -gt 0) {
        $dir = Join-Path $PSScriptRoot "results"
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
        $file = Join-Path $dir ("traffic-" + $started.ToString("yyyyMMdd-HHmmss") + ".csv")
        $log | Export-Csv -NoTypeInformation -Path $file
        Write-Host "Every request saved in $file"
    }
    $client.Dispose()
}
