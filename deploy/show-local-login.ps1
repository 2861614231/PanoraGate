[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
if (-not $IsWindows) { throw 'This local configuration uses Windows DPAPI.' }
$secretPath = Join-Path (Split-Path -Parent $PSScriptRoot) '.local\local-secrets.clixml'
$secureConfig = Import-Clixml -LiteralPath $secretPath
if ($secureConfig -isnot [Security.SecureString]) { throw 'Invalid protected local configuration.' }
$config = ConvertFrom-Json -InputObject ([Net.NetworkCredential]::new('', $secureConfig).Password) -AsHashtable
Write-Host 'Local test login: admin'
$recordedPassword = if ($config.ContainsKey('LOCAL_ADMIN_PASSWORD')) { $config['LOCAL_ADMIN_PASSWORD'] } else { $config['PANORAGATE_BOOTSTRAP_ADMIN_PASSWORD'] }
Write-Host ('Recorded local password: ' + $recordedPassword)
Write-Host 'Changing the password in the application does not update this local record.'
$recordedPassword = $null
$config = $null
