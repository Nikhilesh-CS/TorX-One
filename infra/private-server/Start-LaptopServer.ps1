[CmdletBinding()]
param(
    [string]$KeyPath = (Join-Path $env:USERPROFILE '.ssh\torx_vm_admin'),
    [string]$Admin = 'torxadmin',
    [ValidateRange(1,65535)][int]$Port = 2222
)
$ErrorActionPreference = 'Stop'
if ($Admin -notmatch '^[a-z_][a-z0-9_-]{0,31}$' -or -not (Test-Path -LiteralPath $KeyPath)) { throw 'Existing administrator and SSH key required.' }
$tailscale = Join-Path $env:ProgramFiles 'Tailscale\tailscale.exe'
$raw = & $tailscale status --json
if ($LASTEXITCODE -ne 0) { throw 'Cannot access Tailscale. Run in your own Windows PowerShell session.' }
$state = ($raw -join "`n") | ConvertFrom-Json
if ($state.BackendState -ne 'Running') { throw 'Sign in and connect Tailscale first.' }
$clientPath = Join-Path $PSScriptRoot 'local\torx-laptop-server.json'
if (-not (Test-Path -LiteralPath $clientPath)) { throw 'Complete server setup with Codex first.' }
$client = Get-Content -LiteralPath $clientPath -Raw | ConvertFrom-Json
$expectedHost = ([uri]$client.endpoint).DnsSafeHost
if (([string]$state.Self.DNSName).TrimEnd('.') -ne $expectedHost) { throw 'Tailscale hostname changed. Update the trusted server configuration before reconnecting.' }
$raw = & $tailscale funnel status --json
if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect Funnel.' }
$funnel = ($raw -join "`n") | ConvertFrom-Json
if ($funnel.TCP.'443'.TCPForward -ne '127.0.0.1:18443') { throw 'Funnel must forward TCP 443 to 127.0.0.1:18443. Complete Enable-LaptopTunnel.ps1 first.' }
$vbox = Join-Path $env:ProgramFiles 'Oracle\VirtualBox\VBoxManage.exe'
$running = & $vbox list runningvms
if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect VirtualBox. Keep the VM running and use your own Windows PowerShell session.' }
if (-not (($running -join "`n") -match '(?m)^"TorX-One-Private-Server"\s' )) {
    & $vbox startvm 'TorX-One-Private-Server' --type headless
    if ($LASTEXITCODE -ne 0) { throw 'Cannot start the existing server VM. Start it in VirtualBox, then retry.' }
    Write-Host 'Ubuntu is starting. The SSH bridge will connect once it is ready.'
}
if (@(Get-NetTCPConnection -State Listen -LocalPort 18443 -ErrorAction SilentlyContinue).Count) { throw 'The server bridge may already be running on port 18443. Do not start a second copy.' }
Write-Host 'Keep Ubuntu and Tailscale running. Enter your SSH key passphrase when prompted.'
Write-Host 'Leave this window open while hosting. Press Ctrl+C to stop the bridge; apps can then fall back to Tor.'
& ssh -N -T -i $KeyPath -o IdentitiesOnly=yes -o PasswordAuthentication=no -o KbdInteractiveAuthentication=no -o StrictHostKeyChecking=yes -o ExitOnForwardFailure=yes -o ConnectionAttempts=30 -o ConnectTimeout=2 -o ServerAliveInterval=15 -o ServerAliveCountMax=3 -L 127.0.0.1:18443:127.0.0.1:8443 -p $Port "$Admin@127.0.0.1"
if ($LASTEXITCODE -ne 0) { throw 'The VM bridge disconnected. Check Ubuntu, then run this helper again.' }
