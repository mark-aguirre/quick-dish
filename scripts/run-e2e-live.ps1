<#
.SYNOPSIS
  Runs the live Playwright e2e suite (e2e-live/) against a deployed QuickDish environment.

.DESCRIPTION
  Credentials come from environment variables or from e2e-live/.env (git-ignored), one KEY=value per line:
    LIVE_RESTAURANT_CODE=...
    LIVE_EMAIL=...
    LIVE_PASSWORD=...
    LIVE_STAFF_URL=https://quickdishhub.app
  Any value still missing is prompted for.
  -Deploy first deploys the latest pushed main to the self-hosted server (192.168.100.50) over PuTTY plink, rebuilding only
  the chosen side, then runs the suite. The SSH password comes from LIVE_SSH_PASSWORD (env or e2e-live/.env) or a prompt. Write suites (CRUD, settings, diner flow) run unless -ReadOnly is set.

.EXAMPLE
  .\scripts\run-e2e-live.ps1                 # full suite, headless
  .\scripts\run-e2e-live.ps1 -Headed         # full suite, visible browser
  .\scripts\run-e2e-live.ps1 -Spec settings  # one spec file (name filter)
  .\scripts\run-e2e-live.ps1 -ReadOnly       # skip suites that change data
  .\scripts\run-e2e-live.ps1 -Report         # open the last HTML report
  .\scripts\run-e2e-live.ps1 -Deploy frontend            # rebuild customer-web + staff-web, then run the suite
  .\scripts\run-e2e-live.ps1 -Deploy backend -DeployOnly # rebuild the API only, skip the tests
  Get-ChildItem Env:LIVE_* | Remove-Item; .\run-e2e-live.ps1 -Headed

.\scripts\run-e2e-live.ps1 -Deploy frontend -DeployOnly             # deploy, then run the suite
.\scripts\run-e2e-live.ps1 -Deploy backend -DeployOnly   # deploy only, skip the tests

#>
[CmdletBinding()]
param(
  [switch]$Headed,
  [string[]]$Spec = @(),
  [switch]$ReadOnly,
  [switch]$Report,
  [ValidateSet('frontend', 'backend', 'all')][string]$Deploy,
  [switch]$DeployOnly
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
Set-Location $repoRoot
function Invoke-RemoteDeploy([string]$Scope) {
  $plink = "C:\Program Files\PuTTY\plink.exe"
  if (-not (Test-Path $plink)) { throw "PuTTY plink not found at $plink" }
  $remoteHost = "koi@192.168.100.50"
  $hostKey = "SHA256:LwzBZFnvRYjqdnQQ3zGcrGNM2y3tCXpTUYOK+F7NU8Y"

  # The server pulls from GitHub, so local commits that are not pushed would not be deployed.
  $unpushed = git rev-list --count "@{upstream}..HEAD" 2>$null
  if ($unpushed -and [int]$unpushed -gt 0) { throw "$unpushed local commit(s) are not pushed. Push main first; the server deploys from GitHub." }

  $password = $env:LIVE_SSH_PASSWORD
  if (-not $password) {
    $secure = Read-Host "SSH password for $remoteHost" -AsSecureString
    $password = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure))
  }

  $tmp = Join-Path ([IO.Path]::GetTempPath()) ("qd-deploy-" + [guid]::NewGuid().ToString("N"))
  New-Item -ItemType Directory -Path $tmp | Out-Null
  $pwFile = Join-Path $tmp "pw"
  $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
  $log = "/home/koi/qd-deploy-logs/deploy-$stamp.log"
  try {
    [IO.File]::WriteAllText($pwFile, $password)
    $common = @("-batch", "-hostkey", $hostKey, "-pwfile", $pwFile, $remoteHost)

    # Runs one remote script (LF endings) and returns its combined output.
    function Invoke-Remote([string[]]$Lines) {
      $script = Join-Path $tmp "cmd.sh"
      [IO.File]::WriteAllText($script, ($Lines -join "`n") + "`n")
      $out = Join-Path $tmp "out.txt"
      $err = Join-Path $tmp "err.txt"
      Start-Process -FilePath $plink -ArgumentList (@("-m", "`"$script`"") + $common) -NoNewWindow -Wait `
        -RedirectStandardOutput $out -RedirectStandardError $err
      ((Get-Content $out -Raw), (Get-Content $err -Raw) | Where-Object { $_ }) -join "`n"
    }

    Write-Host "Deploying '$Scope' to $remoteHost (log: $log)"
    $start = Invoke-Remote @(
      "set -e",
      "mkdir -p /home/koi/qd-deploy-logs",
      "cd /home/koi/quick-dish",
      "git pull --ff-only",
      "nohup bash scripts/deploy.sh --yes --only $Scope > $log 2>&1 < /dev/null &",
      "echo started"
    )
    Write-Host $start
    if ($start -notmatch "started") { throw "Could not start the remote deploy." }

    # A deploy takes 5-10 minutes; poll the log in short sessions instead of holding one open.
    $deadline = (Get-Date).AddMinutes(25)
    while ((Get-Date) -lt $deadline) {
      Start-Sleep -Seconds 20
      $tail = Invoke-Remote @("tail -n 15 $log")
      if ($tail -match "Deployment complete") { Write-Host $tail; Write-Host "Deploy finished."; return }
      if ($tail -match "(?m)^error:") { Write-Host $tail; throw "Remote deploy failed. Full log: $log" }
      Write-Host "  ... still deploying"
    }
    throw "Remote deploy did not finish within 25 minutes. Check $log on the server."
  }
  finally {
    Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
  }
}
$cli = Join-Path $repoRoot "node_modules/@playwright/test/cli.js"
if (-not (Test-Path $cli)) { throw "Playwright is not installed. Run the repo's install first." }

if ($Deploy) {
  Invoke-RemoteDeploy $Deploy
  if ($DeployOnly) { exit 0 }
}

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
