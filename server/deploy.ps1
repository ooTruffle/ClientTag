<#
.SYNOPSIS
  Deploys server.mjs and admin.html to the live ClientTag server and restarts it.

.DESCRIPTION
  1. Uploads both files to a temporary folder on the server and syntax-checks server.mjs there.
  2. Backs up the live files (server.mjs.bak-<time>, admin.html.bak-<time>) and swaps the new ones in.
  3. Restarts the pm2 app and checks /health. If the server doesn't come back, it puts the backups
     back and restarts again.
  4. Keeps the newest 10 backups of each file.
  Does nothing if the server already has these exact files, unless -Force is given.

.EXAMPLE
  ./server/deploy.ps1
.EXAMPLE
  ./server/deploy.ps1 -Force
#>
param(
    [string]$RemoteHost = "truffle@192.168.40.152",
    [string]$RemoteDir = "/home/truffle/ClientTag Server",
    [string]$PublicHealthUrl = "https://clienttags.fluffykiwi.net/health",
    [int]$KeepBackups = 10,
    [switch]$Force
)

$ErrorActionPreference = "Stop"
$files = "server.mjs", "admin.html"
$ssh = "-o", "BatchMode=yes", "-o", "ConnectTimeout=8"

# MD5 of a file as the server will store it (git checks these out with CRLF; the server has LF).
function Get-LfMd5([string]$path) {
    $text = [IO.File]::ReadAllText($path) -replace "`r`n", "`n"
    $md5 = [Security.Cryptography.MD5]::Create()
    -join ($md5.ComputeHash([Text.UTF8Encoding]::new($false).GetBytes($text)) | ForEach-Object { $_.ToString("x2") })
}

$local = @{}
foreach ($f in $files) {
    $p = Join-Path $PSScriptRoot $f
    if (-not (Test-Path $p)) { throw "Missing $p" }
    $local[$f] = Get-LfMd5 $p
}

$qDir = "'" + ($RemoteDir -replace "'", "'\''") + "'"
if (-not $Force) {
    $remote = ssh @ssh $RemoteHost "cd $qDir && md5sum $($files -join ' ')"
    if ($LASTEXITCODE -ne 0) { throw "Couldn't reach $RemoteHost" }
    $same = $true
    foreach ($line in $remote) {
        $hash, $name = $line -split "\s+", 2
        if ($local[$name.Trim()] -ne $hash) { $same = $false }
    }
    if ($same) { Write-Host "Server already has these files. Use -Force to deploy anyway."; exit 0 }
}

# Stage the files with LF line endings, plus the script the server runs.
$ts = Get-Date -Format "yyyyMMdd-HHmmss"
$stageLocal = Join-Path ([IO.Path]::GetTempPath()) "clienttag-deploy-$ts"
New-Item -ItemType Directory $stageLocal | Out-Null
$utf8 = [Text.UTF8Encoding]::new($false)
foreach ($f in $files) {
    $text = [IO.File]::ReadAllText((Join-Path $PSScriptRoot $f)) -replace "`r`n", "`n"
    [IO.File]::WriteAllText((Join-Path $stageLocal $f), $text, $utf8)
}

$apply = @'
set -u
STAGE="$1"; DIR="$2"; TS="$3"; KEEP="$4"; shift 4
PM2=$(ls ~/.nvm/versions/node/*/bin/pm2 2>/dev/null | tail -1)
[ -n "$PM2" ] || { echo "pm2 not found"; exit 1; }
export PATH="$(dirname "$PM2"):$PATH"

node --check "$STAGE/server.mjs" || { echo "server.mjs failed the syntax check, nothing changed"; exit 1; }
cd "$DIR" || exit 1

for f in "$@"; do cp -p "$f" "$f.bak-$TS" || exit 1; done
echo "Backed up as *.bak-$TS"
for f in "$@"; do cp "$STAGE/$f" "$f" || exit 1; done

healthy() {
  pm2 restart ecosystem.config.cjs --update-env >/dev/null || return 1
  for i in 1 2 3 4 5 6 7 8 9 10; do
    sleep 1
    curl -sf -m 2 http://127.0.0.1:8787/health >/dev/null && return 0
  done
  return 1
}

if healthy; then
  echo "Restarted, local health check OK"
  for f in "$@"; do ls -1t "$f".bak-* 2>/dev/null | tail -n +$((KEEP + 1)) | xargs -r rm -f; done
  rm -rf "$STAGE"
  md5sum "$@"
else
  echo "Health check FAILED, restoring backups"
  for f in "$@"; do cp "$f.bak-$TS" "$f"; done
  healthy && echo "Rolled back, old version is running" || echo "Rollback restart ALSO failed, check pm2 logs clienttags"
  rm -rf "$STAGE"
  exit 1
fi
'@ -replace "`r`n", "`n"
[IO.File]::WriteAllText((Join-Path $stageLocal "apply.sh"), $apply, $utf8)

# Upload to a folder without spaces, so scp's path quoting doesn't matter.
$stageRemote = "/tmp/clienttag-deploy-$ts"
try {
    ssh @ssh $RemoteHost "mkdir -p $stageRemote"
    if ($LASTEXITCODE -ne 0) { throw "Couldn't reach $RemoteHost" }
    scp -q @ssh (Get-ChildItem $stageLocal).FullName "${RemoteHost}:$stageRemote/"
    if ($LASTEXITCODE -ne 0) { throw "Upload failed" }
} finally {
    Remove-Item -Recurse -Force $stageLocal
}

ssh @ssh $RemoteHost "bash $stageRemote/apply.sh $stageRemote $qDir $ts $KeepBackups $($files -join ' ')"
if ($LASTEXITCODE -ne 0) { Write-Host "Deploy failed." -ForegroundColor Red; exit 1 }

try {
    $r = Invoke-RestMethod -Uri $PublicHealthUrl -TimeoutSec 10
    if ($r.ok) { Write-Host "Public health check OK. Deployed." -ForegroundColor Green }
    else { Write-Host "Public health check returned: $r" -ForegroundColor Yellow }
} catch {
    Write-Host "Server restarted, but the public health check failed: $($_.Exception.Message)" -ForegroundColor Yellow
}
