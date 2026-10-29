[CmdletBinding()]
param(
    [string]$KeyPath = (Join-Path $env:USERPROFILE '.ssh\torx_vm_admin'),
    [string]$Admin = 'torxadmin',
    [ValidateRange(1,65535)][int]$Port = 2222
)
$ErrorActionPreference = 'Stop'
if ($Admin -notmatch '^[a-z_][a-z0-9_-]{0,31}$') { throw 'Invalid guest administrator' }
$projectRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$binary = Join-Path $projectRoot 'server\private-relay\bin\torx-private-relay'
$script = Join-Path $PSScriptRoot 'upgrade-relay.sh'
if (-not (Test-Path -LiteralPath $binary) -or -not (Test-Path -LiteralPath $KeyPath)) { throw 'Built Linux relay and existing SSH key required' }
$binaryHash = (Get-FileHash -LiteralPath $binary -Algorithm SHA256).Hash.ToLowerInvariant()
$target = "$Admin@127.0.0.1"
Write-Host 'Copying the relay update. Enter your SSH key passphrase when prompted.'
& scp -i $KeyPath -P $Port $binary $script "${target}:"
if ($LASTEXITCODE -ne 0) { throw 'Copy failed; running guest service was not modified' }
Write-Host 'Applying the update. Enter the SSH key passphrase, then your Ubuntu sudo password if prompted.'
& ssh -t -i $KeyPath -o IdentitiesOnly=yes -o PasswordAuthentication=no -o KbdInteractiveAuthentication=no -p $Port $target "sudo bash ~/upgrade-relay.sh ~/torx-private-relay $binaryHash"
if ($LASTEXITCODE -ne 0) { throw 'Upgrade failed; inspect the displayed guest output and retained backup' }
Write-Host 'Update complete. Phones with the new app configuration can authenticate automatically.'