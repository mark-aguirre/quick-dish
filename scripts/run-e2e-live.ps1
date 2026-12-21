<#
.SYNOPSIS
  Runs the live Playwright e2e suite (e2e-live/) against a deployed QuickDish environment.

.DESCRIPTION
  Credentials come from environment variables or from e2e-live/.env (git-ignored), one KEY=value per line:
    LIVE_RESTAURANT_CODE=...
    LIVE_EMAIL=...
    LIVE_PASSWORD=...
    LIVE_STAFF_URL=https://quickdishhub.app
  Any value still missing is prompted for. Write suites (CRUD, settings, diner flow) run unless -ReadOnly is set.

.EXAMPLE
  .\scripts\run-e2e-live.ps1                 # full suite, headless
  .\scripts\run-e2e-live.ps1 -Headed         # full suite, visible browser
  .\scripts\run-e2e-live.ps1 -Spec settings  # one spec file (name filter)
  .\scripts\run-e2e-live.ps1 -ReadOnly       # skip suites that change data
  .\scripts\run-e2e-live.ps1 -Report         # open the last HTML report
  Get-ChildItem Env:LIVE_* | Remove-Item; .\run-e2e-live.ps1 -Headed

#>
[CmdletBinding()]
param(
  [switch]$Headed,
  [string[]]$Spec = @(),
  [switch]$ReadOnly,
  [switch]$Report
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
Set-Location $repoRoot
$cli = Join-Path $repoRoot "node_modules/@playwright/test/cli.js"
if (-not (Test-Path $cli)) { throw "Playwright is not installed. Run the repo's install first." }

if ($Report) {
  node $cli show-report playwright-report-live
  exit $LASTEXITCODE
}

$envFile = Join-Path $repoRoot "e2e-live/.env"
if (Test-Path $envFile) {
  foreach ($line in Get-Content $envFile) {
    if ($line -match '^\s*([A-Z_][A-Z0-9_]*)\s*=\s*(.*?)\s*$' -and -not $line.TrimStart().StartsWith("#")) {
      # e2e-live/.env wins over variables left in this PowerShell session by an earlier run or prompt.
      [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2])
    }
  }
}

if (-not $env:LIVE_STAFF_URL) { $env:LIVE_STAFF_URL = "https://quickdishhub.app" }
if (-not $env:LIVE_RESTAURANT_CODE) { $env:LIVE_RESTAURANT_CODE = Read-Host "Restaurant code" }
if (-not $env:LIVE_EMAIL) { $env:LIVE_EMAIL = Read-Host "Email" }
if (-not $env:LIVE_PASSWORD) {
  $secure = Read-Host "Password" -AsSecureString
  $env:LIVE_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure))
}

if ($ReadOnly) {
  Remove-Item Env:LIVE_ALLOW_WRITES -ErrorAction SilentlyContinue
} else {
  $env:LIVE_ALLOW_WRITES = "1"
}

$targets = $Spec
if ($ReadOnly) {
  # Read-only = spec files that never call requireWrites().
  $readOnlySpecs = Get-ChildItem (Join-Path $repoRoot "e2e-live") -Filter *.spec.ts |
    Where-Object { -not (Select-String -Path $_.FullName -Pattern 'requireWrites\(' -Quiet) } |
    ForEach-Object { $_.BaseName -replace '\.spec$', '' }
  $targets = if ($Spec.Count) { $Spec | Where-Object { $readOnlySpecs -contains $_ } } else { $readOnlySpecs }
  if (-not $targets) { throw "None of the requested specs are read-only: $($Spec -join ', ')" }
}

$pwArgs = @("test", "-c", "playwright.live.config.ts") + $targets
if ($Headed) { $pwArgs += "--headed" }

Write-Host "Target: $($env:LIVE_STAFF_URL)  Writes: $(if ($ReadOnly) { 'off' } else { 'on' })  Headed: $([bool]$Headed)"
node $cli @pwArgs
$code = $LASTEXITCODE
Write-Host "Report: .\scripts\run-e2e-live.ps1 -Report"
exit $code
