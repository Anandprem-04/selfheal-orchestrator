# Called by mvnw.cmd. Downloads Maven once, then runs it with the same arguments.
$ErrorActionPreference = "Stop"
$baseDir = Resolve-Path (Join-Path $PSScriptRoot "..\..")
$props = Get-Content (Join-Path $PSScriptRoot "maven-wrapper.properties")
$url = ($props | Where-Object { $_ -match "^distributionUrl=" }) -replace "^distributionUrl=", ""
$name = [System.IO.Path]::GetFileName($url) -replace "-bin\.zip$", ""
$userHome = if ($env:MAVEN_USER_HOME) { $env:MAVEN_USER_HOME } else { Join-Path $env:USERPROFILE ".m2" }
$distDir = Join-Path $userHome "wrapper\dists"
$mavenHome = Join-Path $distDir $name
$mvn = Join-Path $mavenHome "bin\mvn.cmd"

if (-not (Test-Path $mvn)) {
    Write-Host "Downloading $name (first run only)..."
    New-Item -ItemType Directory -Force -Path $distDir | Out-Null
    $zip = Join-Path $env:TEMP "$name-bin.zip"
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    Invoke-WebRequest -Uri $url -OutFile $zip -UseBasicParsing
    Expand-Archive -Path $zip -DestinationPath $distDir -Force
    Remove-Item $zip
}

if (-not $env:JAVA_HOME) {
    Write-Warning "JAVA_HOME is not set; Maven will use the java found on PATH."
}
Set-Location $baseDir
& $mvn @args
exit $LASTEXITCODE
