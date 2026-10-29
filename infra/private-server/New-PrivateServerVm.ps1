[CmdletBinding(SupportsShouldProcess)]
param(
    [Parameter(Mandatory)][string]$IsoPath,
    [Parameter(Mandatory)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ExpectedSha256,
    [string]$Name = 'TorX-One-Private-Server',
    [string]$VmDirectory = (Join-Path $PSScriptRoot 'state\vms'),
    [ValidateRange(1024,4096)][int]$MemoryMB = 3072,
    [ValidateRange(1024,65535)][int]$SshPort = 2222,
    [string]$VBoxManage = 'C:\Program Files\Oracle\VirtualBox\VBoxManage.exe'
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
if ($Name -notmatch '^[A-Za-z0-9_-]{1,64}$') { throw 'Use a simple VM name without path separators.' }
if (-not (Test-Path -LiteralPath $VBoxManage)) { throw 'VirtualBox is not installed at VBoxManage path.' }
$IsoPath = (Resolve-Path -LiteralPath $IsoPath).Path
if ((Get-FileHash -LiteralPath $IsoPath -Algorithm SHA256).Hash -ine $ExpectedSha256) { throw 'ISO checksum does not match trusted manifest.' }
function Invoke-VBox([string[]]$Arguments) {
    & $VBoxManage @Arguments
    if ($LASTEXITCODE -ne 0) { throw "VBoxManage failed ($LASTEXITCODE): $($Arguments[0]). Partial VM is preserved for inspection; no automatic deletion." }
}
$registered = & $VBoxManage list vms
if ($LASTEXITCODE -ne 0) { throw 'Could not query registered VMs.' }
if ($registered | Where-Object { $_ -match ('^"' + [regex]::Escape($Name) + '" ') }) { throw 'VM already registered; refusing to overwrite.' }
$vmRoot = [IO.Path]::GetFullPath($VmDirectory)
$vmFolder = Join-Path $vmRoot $Name
if (Test-Path -LiteralPath $vmFolder) { throw 'VM directory already exists; refusing to overwrite.' }
if (Get-NetTCPConnection -State Listen -LocalPort $SshPort -ErrorAction SilentlyContinue) { throw 'SSH forwarding port is already in use.' }
if (-not $PSCmdlet.ShouldProcess($vmFolder, 'Create stopped 2 CPU / dynamic 32 GiB Ubuntu VM with NAT and localhost-only SSH')) { return }
New-Item -ItemType Directory -Force -Path $vmRoot | Out-Null
Invoke-VBox @('createvm','--name',$Name,'--ostype','Ubuntu_64','--basefolder',$vmRoot,'--register')
Invoke-VBox @('modifyvm',$Name,'--cpus','2','--memory',"$MemoryMB",'--vram','16','--nic1','nat','--cable-connected1','on','--nat-pf1',"ssh,tcp,127.0.0.1,$SshPort,,22",'--clipboard-mode','disabled','--drag-and-drop','disabled','--boot1','dvd','--boot2','disk','--boot3','none','--boot4','none')
$disk = Join-Path $vmFolder 'server.vdi'
Invoke-VBox @('createmedium','disk','--filename',$disk,'--size','32768','--format','VDI','--variant','Standard')
Invoke-VBox @('storagectl',$Name,'--name','SATA','--add','sata','--controller','IntelAhci')
Invoke-VBox @('storageattach',$Name,'--storagectl','SATA','--port','0','--device','0','--type','hdd','--medium',$disk)
Invoke-VBox @('storageattach',$Name,'--storagectl','SATA','--port','1','--device','0','--type','dvddrive','--medium',$IsoPath)
Write-Output "Created stopped VM '$Name'. Start in VirtualBox and install Ubuntu Server using the README. SSH is host-only via 127.0.0.1:$SshPort. No relay or VPN port exposed."
