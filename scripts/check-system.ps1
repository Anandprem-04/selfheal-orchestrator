# Prints what this computer has for the project: Java, Docker, Compose, WSL, Git,
# memory, disk, and whether the ports the project uses are free.
# Run:  powershell -ExecutionPolicy Bypass -File scripts\check-system.ps1
$ErrorActionPreference = "Continue"
function Show($label, $block) {
    try { $value = & $block 2>&1 | Select-Object -First 1 } catch { $value = "not found" }
    "{0,-22} {1}" -f $label, $value
}
Write-Host "=== Tools ==="
Show "Java"            { java -version }
Show "JAVA_HOME"       { if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "not set" } }
Show "Docker"          { docker --version }
Show "Docker Compose"  { docker compose version }
Show "Docker engine"   { docker info --format "{{.ServerVersion}} on {{.OperatingSystem}}, {{.NCPU}} CPUs" }
Show "Docker context"  { docker context show }
Show "Git"             { git --version }
Write-Host ""
Write-Host "=== Machine ==="
"{0,-22} {1:N1} GB" -f "Memory", ((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1GB)
"{0,-22} {1:N1} GB" -f "Free on C:", ((Get-PSDrive C).Free / 1GB)
Write-Host ""
Write-Host "=== Ports this project needs (must be free) ==="
foreach ($port in 8080, 9090, 8025) {
    $used = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue
    "{0,-22} {1}" -f "Port $port", $(if ($used) { "IN USE by process $($used[0].OwningProcess)" } else { "free" })
}
Write-Host ""
Write-Host "Needed: Java 17 or newer, Docker engine running, Docker Compose v2, ports free."
