[CmdletBinding()]
param(
    [string]$Destination = (Join-Path $PSScriptRoot 'state\images'),
    [switch]$VerifySignature,
    [string]$TrustedKeyring,
    [string]$PythonPath = 'python'
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$baseUri = 'https://releases.ubuntu.com/24.04/'
function Get-VerifiedHttpsFile([string]$Uri, [string]$Path) {
    try {
        Invoke-WebRequest $Uri -OutFile $Path
    } catch {
        Write-Warning 'Windows HTTPS request failed. Retrying with Python standard-library TLS certificate validation enabled.'
        $downloadCode = @'
import ssl,sys,urllib.request
url,path=sys.argv[1:]
context=ssl.create_default_context()
request=urllib.request.Request(url, headers={'User-Agent':'TorX-One-VM-Setup/1.0'})
with urllib.request.urlopen(request, context=context, timeout=60) as response:
    if not response.url.startswith('https://'): raise RuntimeError('Refusing non-HTTPS redirect')
    with open(path,'wb') as out:
        count=0
        while True:
            block=response.read(1024*1024)
            if not block: break
            out.write(block); count += len(block)
            if count % (256*1024*1024) == 0: print('Downloaded %d MiB' % (count//1024//1024), file=sys.stderr, flush=True)
'@
        & $PythonPath -c $downloadCode $Uri $Path
        if ($LASTEXITCODE -ne 0) { throw 'Verified HTTPS download failed through Python too; TLS validation has not been disabled.' }
    }
}
New-Item -ItemType Directory -Force -Path $Destination | Out-Null
$Destination = (Resolve-Path -LiteralPath $Destination).Path
$sums = Join-Path $Destination 'SHA256SUMS'
$signature = Join-Path $Destination 'SHA256SUMS.gpg'
Get-VerifiedHttpsFile ($baseUri + 'SHA256SUMS') $sums
Get-VerifiedHttpsFile ($baseUri + 'SHA256SUMS.gpg') $signature
if ($VerifySignature) {
    if (-not $TrustedKeyring -or -not (Test-Path -LiteralPath $TrustedKeyring)) {
        throw 'Pass an independently trusted Ubuntu signing keyring using -TrustedKeyring.'
    }
    & gpgv --keyring $TrustedKeyring $signature $sums
    if ($LASTEXITCODE -ne 0) { throw 'Ubuntu checksum signature verification failed.' }
} else {
    Write-Warning 'Checksum obtained over official Ubuntu HTTPS. Signature has NOT been independently verified; use -VerifySignature -TrustedKeyring for release setup.'
}
$images = @(Get-Content -LiteralPath $sums | ForEach-Object {
    if ($_ -match '^([a-fA-F0-9]{64})\s+\*?(ubuntu-(24\.04(?:\.\d+)?)-live-server-amd64\.iso)$') {
        [pscustomobject]@{ Hash=$Matches[1]; Name=$Matches[2]; Version=[version]$Matches[3] }
    }
} | Sort-Object Version -Descending)
if ($images.Count -eq 0) { throw 'No Ubuntu 24.04 LTS amd64 server ISO in official manifest.' }
$selected = $images[0]
$iso = Join-Path $Destination $selected.Name
if (-not (Test-Path -LiteralPath $iso)) {
    $partial = $iso + '.partial'
    Get-VerifiedHttpsFile ($baseUri + $selected.Name) $partial
    if ((Get-FileHash -LiteralPath $partial -Algorithm SHA256).Hash -ine $selected.Hash) {
        throw "ISO checksum mismatch; quarantined as $partial. Do not boot it."
    }
    Move-Item -LiteralPath $partial -Destination $iso
}
if ((Get-FileHash -LiteralPath $iso -Algorithm SHA256).Hash -ine $selected.Hash) { throw 'Existing ISO checksum mismatch.' }
[pscustomobject]@{ IsoPath=$iso; Sha256=$selected.Hash; SignatureVerified=[bool]$VerifySignature }
