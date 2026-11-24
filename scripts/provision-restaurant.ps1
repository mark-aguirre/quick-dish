<#
.SYNOPSIS
    Provisions a QuickDish restaurant with its first administrator and, optionally, its PayMongo credentials.

.DESCRIPTION
    Calls the operator-only internal API:
      POST /api/internal/v1/restaurants
      PUT  /api/internal/v1/restaurants/{id}/paymongo-credentials

    Every secret (operator key, admin password, PayMongo secret key, webhook secret) is read with
    Read-Host -AsSecureString, so nothing is echoed or written to the console history. Secrets are sent only
    over HTTPS; plain HTTP is refused unless -AllowLoopbackHttp is given AND the host is localhost, 127.0.0.1
    or ::1 (local development, the traffic never leaves the machine). Nothing secret is printed or logged.

    Provisioning is idempotent. The script prints the idempotency key it used; if the request is interrupted,
    run it again with -IdempotencyKey <that key> and the same answers to get the same restaurant back without a
    second admin. Reusing a key with different answers (including a different password) is rejected with 409.

.PARAMETER ApiBaseUrl
    Base URL of the QuickDish API, for example https://api.example.com

.PARAMETER Slug
    Restaurant login identifier (3-63 lowercase letters, digits and single hyphens). Prompted when omitted.

.PARAMETER Name
    Restaurant display name. Prompted when omitted.

.PARAMETER AdminEmail
    Email of the first administrator. Prompted when omitted.

.PARAMETER AdminDisplayName
    Display name of the first administrator. Prompted when omitted.

.PARAMETER IdempotencyKey
    Reuse the key of an earlier, interrupted run. Defaults to a new GUID.

.PARAMETER SkipCredentials
    Provision the restaurant only; do not offer to store PayMongo credentials.

.PARAMETER AllowLoopbackHttp
    Permit http:// for localhost, 127.0.0.1 and ::1 only.

.EXAMPLE
    ./scripts/provision-restaurant.ps1 -ApiBaseUrl https://api.quickdish.example
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$ApiBaseUrl,
    [string]$Slug,
    [string]$Name,
    [string]$AdminEmail,
    [string]$AdminDisplayName,
    [string]$IdempotencyKey,
    [switch]$SkipCredentials,
    [switch]$AllowLoopbackHttp
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http

try {
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
} catch {
    # Newer runtimes negotiate TLS themselves.
}

function Resolve-ApiBaseUrl {
    param([string]$Url, [bool]$AllowLoopback)

    $uri = $null
    if (-not [Uri]::TryCreate($Url, [UriKind]::Absolute, [ref]$uri)) {
        throw "ApiBaseUrl is not a valid absolute URL."
    }
    if ($uri.UserInfo) {
        throw "ApiBaseUrl must not contain credentials."
    }
    $isLoopback = $uri.IsLoopback
    if ($uri.Scheme -eq 'https') {
        # fine
    } elseif ($uri.Scheme -eq 'http' -and $AllowLoopback -and $isLoopback) {
        Write-Warning "Using plain HTTP to a loopback address. Secrets will not leave this machine."
    } else {
        throw "Refusing to send secrets over '$($uri.Scheme)'. Use an https:// URL (http:// is allowed only for loopback with -AllowLoopbackHttp)."
    }
    return $uri.GetLeftPart([UriPartial]::Authority)
}

function ConvertTo-PlainText {
    param([Parameter(Mandatory = $true)][securestring]$Secure)

    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($Secure)
    try {
        return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
    }
}

function Read-RequiredText {
    param([string]$Prompt, [string]$Value)

    while ([string]::IsNullOrWhiteSpace($Value)) {
        $Value = Read-Host -Prompt $Prompt
    }
    return $Value.Trim()
}

function Read-SecretText {
    param([string]$Prompt)

    $secure = Read-Host -Prompt $Prompt -AsSecureString
    if ($null -eq $secure -or $secure.Length -eq 0) {
        throw "$Prompt must not be empty."
    }
    return $secure
}

function Read-ConfirmedPassword {
    $first = Read-SecretText -Prompt 'Admin password (12-128 characters)'
    $second = Read-SecretText -Prompt 'Repeat admin password'
    $a = ConvertTo-PlainText $first
    $b = ConvertTo-PlainText $second
    $same = [string]::Equals($a, $b, [StringComparison]::Ordinal)
    $a = $null
    $b = $null
    if (-not $same) {
        throw "The passwords do not match."
    }
    return $first
}

function Get-ProblemSummary {
    param([Nullable[int]]$Status, [string]$Body, [string]$FailureType)
    $summary = "Request failed" + $(if ($Status) { " with HTTP $Status" } else { " ($FailureType)" })
    if ($Body) {
        try {
            $problem = $Body | ConvertFrom-Json
            if ($problem.detail) { $summary += ": $($problem.detail)" }
            if ($problem.PSObject.Properties['errors'] -and $problem.errors) {
                foreach ($e in $problem.errors) { $summary += "`n  - $($e.field): $($e.message)" }
            }
            if ($problem.requestId) { $summary += "`n  requestId: $($problem.requestId)" }
        } catch {
            # Body was not a problem document; say nothing about its content.
        }
    }
    return $summary
}
function Invoke-QuickDishApi {
    param(
        [Parameter(Mandatory = $true)][string]$Method,
        [Parameter(Mandatory = $true)][string]$Url,
        [Parameter(Mandatory = $true)][hashtable]$Headers,
        [Parameter(Mandatory = $true)][string]$Json
    )
    # Redirects are never followed: a redirect could resend the operator key, idempotency key and body to
    # another URL (for example https -> http). Invoke-RestMethod cannot refuse them reliably across PowerShell
    # versions (-MaximumRedirection 0 still follows 303/307/308 on Windows PowerShell 5.1), so HttpClient is
    # used with AllowAutoRedirect disabled and any 3xx is treated as a failure.
    $status = $null
    $text = $null
    $handler = $null
    $client = $null
    $request = $null
    $response = $null
    try {
        $handler = New-Object System.Net.Http.HttpClientHandler
        $handler.AllowAutoRedirect = $false
        $handler.UseCookies = $false
        $client = New-Object System.Net.Http.HttpClient($handler)
        $client.Timeout = [TimeSpan]::FromSeconds(60)
        $request = New-Object System.Net.Http.HttpRequestMessage((New-Object System.Net.Http.HttpMethod($Method)), $Url)
        foreach ($name in $Headers.Keys) {
            [void]$request.Headers.TryAddWithoutValidation([string]$name, [string]$Headers[$name])
        }
        $request.Content = New-Object System.Net.Http.ByteArrayContent(, [Text.Encoding]::UTF8.GetBytes($Json))
        $request.Content.Headers.ContentType = [System.Net.Http.Headers.MediaTypeHeaderValue]::Parse('application/json; charset=utf-8')
        $response = $client.SendAsync($request).GetAwaiter().GetResult()
        $status = [int]$response.StatusCode
        $text = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
    } catch {
        throw (Get-ProblemSummary -Status $null -Body $null -FailureType $_.Exception.GetType().Name)
    } finally {
        foreach ($disposable in $response, $request, $client, $handler) {
            if ($null -ne $disposable) { $disposable.Dispose() }
        }
    }
    if ($status -ge 300 -and $status -lt 400) {
        throw "Request failed with HTTP ${status}: the server tried to redirect the request. Redirects are refused so that secrets are never resent to another URL. Check the ApiBaseUrl."
    }
    if ($status -lt 200 -or $status -ge 300) {
        throw (Get-ProblemSummary -Status $status -Body $text -FailureType $null)
    }
    if ([string]::IsNullOrWhiteSpace($text)) { return $null }
    return ($text | ConvertFrom-Json)
}function Set-PaymongoCredentials {
    param([string]$BaseUrl, [securestring]$OperatorKey, [string]$RestaurantId, [string]$Environment)

    $secretKey = Read-SecretText -Prompt "PayMongo $Environment secret key (sk_$($Environment.ToLowerInvariant())_...)"
    $webhookEndpointId = Read-RequiredText -Prompt "PayMongo $Environment webhook endpoint id (hook_...)" -Value $null
    $webhookSecret = Read-SecretText -Prompt "PayMongo $Environment webhook signing secret"
    $methodsText = Read-Host -Prompt 'Enabled payment methods, comma separated [card,gcash,paymaya,qrph]'
    if ([string]::IsNullOrWhiteSpace($methodsText)) { $methodsText = 'card,gcash,paymaya,qrph' }
    $methods = @($methodsText.Split(',') | ForEach-Object { $_.Trim().ToLowerInvariant() } | Where-Object { $_ })

    $plainSecretKey = ConvertTo-PlainText $secretKey
    $plainWebhookSecret = ConvertTo-PlainText $webhookSecret
    $plainOperatorKey = ConvertTo-PlainText $OperatorKey
    try {
        $json = [ordered]@{
            environment       = $Environment
            secretKey         = $plainSecretKey
            webhookEndpointId = $webhookEndpointId
            webhookSecret     = $plainWebhookSecret
            enabledMethods    = $methods
        } | ConvertTo-Json -Compress
        $result = Invoke-QuickDishApi -Method 'PUT' -Url "$BaseUrl/api/internal/v1/restaurants/$RestaurantId/paymongo-credentials" `
            -Headers @{ 'X-Operator-Key' = $plainOperatorKey } -Json $json
        Write-Host ("Stored {0} credentials (methods: {1}, webhook: {2}, key version {3})." -f `
                $result.environment, ($result.enabledMethods -join ','), $result.webhookEndpointId, $result.keyVersion)
    } finally {
        $plainSecretKey = $null
        $plainWebhookSecret = $null
        $plainOperatorKey = $null
        $json = $null
    }
}

function Invoke-Main {
    $baseUrl = Resolve-ApiBaseUrl -Url $ApiBaseUrl -AllowLoopback $AllowLoopbackHttp.IsPresent

    $slugValue = Read-RequiredText -Prompt 'Restaurant slug (e.g. casa-verde)' -Value $Slug
    $nameValue = Read-RequiredText -Prompt 'Restaurant name' -Value $Name
    $emailValue = Read-RequiredText -Prompt 'Admin email' -Value $AdminEmail
    $displayValue = Read-RequiredText -Prompt 'Admin display name' -Value $AdminDisplayName
    $operatorKey = Read-SecretText -Prompt 'Operator key'
    $password = Read-ConfirmedPassword

    $key = if ([string]::IsNullOrWhiteSpace($IdempotencyKey)) { [guid]::NewGuid().ToString() } else { $IdempotencyKey.Trim() }
    Write-Host "Idempotency key: $key  (pass -IdempotencyKey to retry safely)"

    $plainPassword = ConvertTo-PlainText $password
    $plainOperatorKey = ConvertTo-PlainText $operatorKey
    try {
        $json = [ordered]@{
            slug  = $slugValue
            name  = $nameValue
            admin = [ordered]@{ email = $emailValue; displayName = $displayValue; password = $plainPassword }
        } | ConvertTo-Json -Compress -Depth 4
        $restaurant = Invoke-QuickDishApi -Method 'POST' -Url "$baseUrl/api/internal/v1/restaurants" `
            -Headers @{ 'X-Operator-Key' = $plainOperatorKey; 'Idempotency-Key' = $key } -Json $json
    } finally {
        $plainPassword = $null
        $plainOperatorKey = $null
        $json = $null
    }

    Write-Host ("Restaurant '{0}' ready. id={1}  admin={2}" -f $restaurant.slug, $restaurant.id, $restaurant.admin.email)

    if ($SkipCredentials) { return }
    foreach ($environment in 'TEST', 'LIVE') {
        $answer = Read-Host -Prompt "Store PayMongo $environment credentials now? [y/N]"
        if ($answer -match '^(y|yes)$') {
            Set-PaymongoCredentials -BaseUrl $baseUrl -OperatorKey $operatorKey -RestaurantId $restaurant.id -Environment $environment
        }
    }
}

# Allows dot-sourcing the file (for tests) without running the interactive flow.
if ($MyInvocation.InvocationName -ne '.') {
    Invoke-Main
}
