[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$tailscale = Join-Path $env:ProgramFiles 'Tailscale\tailscale.exe'
if (-not (Test-Path -LiteralPath $tailscale)) { throw 'Install and sign in to Tailscale first.' }
$raw = & $tailscale status --json
if ($LASTEXITCODE -ne 0) { throw 'Tailscale status failed. Run this helper in your own Windows PowerShell window.' }
$state = ($raw -join "`n") | ConvertFrom-Json
if ($state.BackendState -ne 'Running') { throw 'Finish signing in to Tailscale first.' }
$dns = ([string]$state.Self.DNSName).TrimEnd('.')
if ($dns -notmatch '^[a-z0-9-]+\.[a-z0-9.-]+\.ts\.net$') { throw 'No valid Tailscale public DNS name was found.' }
$local = Join-Path $PSScriptRoot 'local'
New-Item -ItemType Directory -Force -Path $local | Out-Null
@{ hostname = $dns; endpoint = "https://$dns"; target = 'tcp://127.0.0.1:18443' } |
    ConvertTo-Json | Set-Content -LiteralPath (Join-Path $local 'laptop-tunnel.json') -Encoding UTF8
$raw = & $tailscale funnel status --json
if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect existing Funnel configuration.' }
$existing = ($raw -join "`n") | ConvertFrom-Json
if ($existing.TCP) {
    foreach ($entry in $existing.TCP.PSObject.Properties) {
        if ($entry.Value.TCPForward -ne '127.0.0.1:18443') {
            throw 'An existing Tailscale service is configured. Preserve it and review before changing Funnel.'
        }
    }
}
# Do not publish an unrelated process already listening on the chosen local port.
$listeners = @(Get-NetTCPConnection -State Listen -LocalPort 18443 -ErrorAction SilentlyContinue)
if ($listeners.Count -gt 0) { throw 'Port 18443 is already in use. Have Codex inspect it before enabling Funnel.' }
Write-Host 'If Tailscale prints an approval link, open it and enable Funnel for this laptop.'
& $tailscale funnel --bg --tcp=443 tcp://127.0.0.1:18443
if ($LASTEXITCODE -ne 0) { throw 'Funnel was not enabled. Server configuration and phone apps were not changed.' }
Write-Host "Tunnel address: https://$dns"
Write-Host 'Tunnel prepared. Tell Codex: tunnel enabled. Messaging starts after the VM bridge and trusted TLS configuration are installed.'
