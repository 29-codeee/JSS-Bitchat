$pgRoot = Join-Path $env:LOCALAPPDATA 'PostgreSQL\16'
$pgBin = Join-Path $pgRoot 'pgsql\bin'
$pgData = Join-Path $pgRoot 'data'
$pgLog = Join-Path $pgRoot 'postgres.log'

if (-not (Test-Path (Join-Path $pgBin 'pg_ctl.exe'))) {
  Write-Error "PostgreSQL 16 binaries not found at $pgBin"
  exit 1
}

& (Join-Path $pgBin 'pg_ctl.exe') -D $pgData status *> $null
if ($LASTEXITCODE -eq 0) {
  Write-Output "PostgreSQL 16 is already running on localhost:5432."
  exit 0
}

& (Join-Path $pgBin 'pg_ctl.exe') -D $pgData -l $pgLog -w start
if ($LASTEXITCODE -ne 0) {
  Write-Error "Failed to start PostgreSQL 16. Check $pgLog"
  exit 1
}
Write-Output "PostgreSQL 16 started on localhost:5432."
