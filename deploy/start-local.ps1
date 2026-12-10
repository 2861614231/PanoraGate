[CmdletBinding()]
param(
    [string]$JavaHome,
    [switch]$Background
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$secretPath = Join-Path $projectRoot '.local\local-secrets.clixml'
$runtimePath = Join-Path $projectRoot '.local\runtime'
$jarPath = Join-Path $projectRoot 'panoragate-server\target\panoragate-server.jar'
if (-not $IsWindows) { throw 'This local launcher uses Windows DPAPI. Use the README on other operating systems.' }
if (-not (Test-Path -LiteralPath $secretPath)) { throw 'Missing protected local configuration: .local\local-secrets.clixml' }
if (-not (Test-Path -LiteralPath $jarPath)) { throw 'Build panoragate-server first.' }

$secureConfig = Import-Clixml -LiteralPath $secretPath
if ($secureConfig -isnot [Security.SecureString]) { throw 'Invalid protected local configuration.' }
$plainConfig = [Net.NetworkCredential]::new('', $secureConfig).Password
$config = ConvertFrom-Json -InputObject $plainConfig -AsHashtable
$plainConfig = $null

if (-not $JavaHome) { $JavaHome = $config['JAVA_HOME'] }
if (-not $JavaHome) { $JavaHome = $env:JAVA_HOME }
$java = if ($JavaHome) { Join-Path $JavaHome 'bin\java.exe' } else { (Get-Command java.exe -ErrorAction Stop).Source }
if (-not (Test-Path -LiteralPath $java)) { throw 'Set -JavaHome to a JDK 21 installation.' }
$javaVersion = (& $java -version 2>&1 | Out-String)
if ($LASTEXITCODE -ne 0 -or $javaVersion -notmatch 'version "21\.') { throw 'This project requires JDK 21. Set -JavaHome accordingly.' }

$probe = [Net.Sockets.TcpClient]::new()
try {
    try { $probe.ConnectAsync('127.0.0.1', [int]$config['PANORAGATE_PORT']).Wait(1000) | Out-Null } catch { }
    if ($probe.Connected) { throw 'The backend port is already in use.' }
} finally { $probe.Dispose() }

New-Item -ItemType Directory -Path $runtimePath -Force | Out-Null
$previous = @{}
try {
    foreach ($name in $config.Keys) {
        if ($name.StartsWith('PANORAGATE_')) {
            $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
            [Environment]::SetEnvironmentVariable($name, [string]$config[$name], 'Process')
        }
    }
    if ($Background) {
        $process = Start-Process -FilePath $java -ArgumentList @('-jar', ('"' + $jarPath + '"'), '--server.address=127.0.0.1') -WorkingDirectory $projectRoot -WindowStyle Hidden -RedirectStandardOutput (Join-Path $runtimePath 'backend-stdout.log') -RedirectStandardError (Join-Path $runtimePath 'backend-stderr.log') -PassThru
        Set-Content -LiteralPath (Join-Path $runtimePath 'backend.pid') -Value $process.Id
        Write-Host "Backend process started: PID $($process.Id). Readiness: http://127.0.0.1:$($config['PANORAGATE_PORT'])/captchaImage"
    } else {
        Push-Location -LiteralPath $projectRoot
        try { & $java -jar $jarPath --server.address=127.0.0.1 } finally { Pop-Location }
        if ($LASTEXITCODE -ne 0) { throw "Backend exited with code $LASTEXITCODE." }
    }
} finally {
    foreach ($name in $previous.Keys) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
    $config = $null
}
