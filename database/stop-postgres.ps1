$pgRoot = Join-Path $env:LOCALAPPDATA 'PostgreSQL\16'
$pgBin = Join-Path $pgRoot 'pgsql\bin'
$pgData = Join-Path $pgRoot 'data'

if (-not (Test-Path (Join-Path $pgBin 'pg_ctl.exe'))) {
  Write-Error "PostgreSQL 16 binaries not found at $pgBin"
  exit 1
}

& (Join-Path $pgBin 'pg_ctl.exe') -D $pgData status *> $null
if ($LASTEXITCODE -ne 0) {
  Write-Output "PostgreSQL 16 is not running."
  exit 0
}

& (Join-Path $pgBin 'pg_ctl.exe') -D $pgData -m fast stop
