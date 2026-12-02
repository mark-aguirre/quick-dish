<#
.SYNOPSIS
    Seeds a QuickDish demo restaurant and a browsable catalog (categories, products with images,
    tables with chairs and QR ordering codes, and two promotions) through the real operator and staff APIs.

.DESCRIPTION
    This tool builds a repeatable "demo/test data" set by reusing scripts/provision-restaurant.ps1:

      1. Provisions the demo restaurant and its first administrator via the operator-only internal API
         (POST /api/internal/v1/restaurants, authenticated with the operator key). The provisioning helper's
         secret handling, redirect refusal and problem parsing are reused, not re-implemented.
      2. Logs in as that administrator (POST /api/staff/v1/auth/login) and creates a browsable catalog
         through the supported staff API: menu categories, products (names, prices, descriptions and PNG
         images), dining tables with chairs (so QR ordering codes are generated), and two merchant promotions.
      3. Is safe to re-run. Every write is matched by name/label first, so a second run updates in place and
         creates no duplicates. The demo data is namespaced by the restaurant slug (default "demo") and the
         tables/promotions carry a "Demo" prefix, so it is identifiable and removable later.
      4. Prints a summary: restaurant slug, admin login, the customer ordering URL and one table's QR
         ordering link (fetched from the server, so it is the authoritative scene URL).

    Every secret (operator key, admin password, staff session token) is held as a SecureString or an
    in-memory variable and is never printed or logged. Secrets are sent only over HTTPS; plain HTTP is
    refused unless -AllowLoopbackHttp is given AND the host is loopback (local development only). Redirects
    are never followed, so a secret is never resent to another URL.

    IMPORTANT - where to point -ApiBaseUrl:
    The operator/internal API and the staff API are NOT reachable through the public api.<domain> host: the
    public Caddy site answers only the two PayMongo webhook paths and 404s everything else. Always target the
    API directly. Locally that is http://localhost:18080; on the self-hosted production server that is the
    API on the compose network via a loopback proxy (http://127.0.0.1:18080), never https://api.<domain>.

    Operator key on the local e2e stack:
    The e2e api service reads QUICKDISH_OPERATOR_KEY from the environment and may start empty. If provisioning
    returns 401, the key is unset: set QUICKDISH_OPERATOR_KEY in the e2e environment and recreate the api-e2e
    service (docker compose --profile e2e up -d --no-deps --force-recreate api-e2e) so the internal API accepts
    the key, then pass the same value to this script.

.PARAMETER ApiBaseUrl
    Origin of the QuickDish operator/staff API. Local e2e: http://localhost:18080. Production: the internal
    API through a loopback proxy on the server, e.g. http://127.0.0.1:18080. Never the public api.<domain>.

.PARAMETER CustomerBaseUrl
    Customer ordering app origin, printed in the summary only. Local default https://order.localtest.me:8443;
    production https://order.<domain>.

.PARAMETER StaffBaseUrl
    Staff console origin, printed in the summary only. Local default https://app.localtest.me:8443;
    production https://<domain>.

.PARAMETER Slug
    Demo restaurant login slug. Default "demo".

.PARAMETER Name
    Demo restaurant display name. Default "QuickDish Demo".

.PARAMETER AdminEmail
    Email of the demo administrator. Default demo-admin@quickdish.test.

.PARAMETER AdminDisplayName
    Display name of the demo administrator. Default "QuickDish Demo Admin".

.PARAMETER AdminPassword
    Demo administrator password as a SecureString. Falls back to $env:QUICKDISH_DEMO_ADMIN_PASSWORD, then a
    secure prompt. Re-runs must use the same password: the deterministic idempotency key only replays with
    identical answers.

.PARAMETER OperatorKey
    Operator key as a SecureString. Falls back to $env:QUICKDISH_OPERATOR_KEY, then a secure prompt.

.PARAMETER IdempotencyKey
    Idempotency key for the provisioning call. Defaults to "quickdish-seed-<slug>-v1" so re-runs replay the
    same restaurant and admin instead of creating a second one.

.PARAMETER AssetsPath
    Directory holding the product image PNGs. Defaults to the repository's e2e/assets/menu folder.

.PARAMETER AllowLoopbackHttp
    Permit http:// for loopback addresses only (localhost, 127.0.0.1, ::1). Required for the local e2e stack.

.EXAMPLE
    # LOCAL e2e stack (operator key is the e2e default):
    $env:QUICKDISH_OPERATOR_KEY = 'e2e-operator-key-at-least-32-characters'
    $env:QUICKDISH_DEMO_ADMIN_PASSWORD = 'Demo-Password-123!'
    ./scripts/seed-demo-data.ps1 -ApiBaseUrl http://localhost:18080 -AllowLoopbackHttp

.EXAMPLE
    # PRODUCTION: run ON the self-hosted server, against the internal API through a loopback proxy.
    # Open the controlled maintenance path from docs/runbooks/tenant-onboarding.md first (operator key set in
    # the server environment, loopback proxy to the private API). NEVER target https://api.<domain>.
    ./scripts/seed-demo-data.ps1 `
      -ApiBaseUrl http://127.0.0.1:18080 -AllowLoopbackHttp `
      -CustomerBaseUrl https://order.quickdishhub.app -StaffBaseUrl https://quickdishhub.app
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$ApiBaseUrl,
    [string]$CustomerBaseUrl = 'https://order.localtest.me:8443',
    [string]$StaffBaseUrl = 'https://app.localtest.me:8443',
    [string]$Slug = 'demo',
    [string]$Name = 'QuickDish Demo',
    [string]$AdminEmail = 'demo-admin@quickdish.test',
    [string]$AdminDisplayName = 'QuickDish Demo Admin',
    [securestring]$AdminPassword,
    [securestring]$OperatorKey,
    [string]$IdempotencyKey,
    [string]$AssetsPath,
    [switch]$AllowLoopbackHttp
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http

# Capture every seed-owned value BEFORE dot-sourcing the provisioning helper: its param() block rebinds the
# overlapping variables ($ApiBaseUrl, $Slug, $Name, $AdminEmail, $AdminDisplayName, $IdempotencyKey,
# $AllowLoopbackHttp) in this scope. $OperatorKey and $AdminPassword are not helper parameters, so they survive,
# but they are copied here too for clarity.
$seed = @{
    ApiBaseUrl        = $ApiBaseUrl
    CustomerBaseUrl   = $CustomerBaseUrl.TrimEnd('/')
    StaffBaseUrl      = $StaffBaseUrl.TrimEnd('/')
    Slug              = $Slug
    Name              = $Name
    AdminEmail        = $AdminEmail
    AdminDisplayName  = $AdminDisplayName
    IdempotencyKey    = if ([string]::IsNullOrWhiteSpace($IdempotencyKey)) { "quickdish-seed-$Slug-v1" } else { $IdempotencyKey.Trim() }
    AllowLoopbackHttp = $AllowLoopbackHttp.IsPresent
    AssetsPath        = if ([string]::IsNullOrWhiteSpace($AssetsPath)) { Join-Path (Join-Path $PSScriptRoot '..') 'e2e\assets\menu' } else { $AssetsPath }
}
$seedOperatorKey = $OperatorKey
$seedAdminPassword = $AdminPassword

# Dot-source the provisioning helper so its functions are defined here WITHOUT running its interactive flow
# (its trailing guard skips Invoke-Main when InvocationName is '.'). Reused: Resolve-ApiBaseUrl,
# ConvertTo-PlainText, Read-SecretText, Read-ConfirmedPassword, Get-ProblemSummary, Invoke-QuickDishApi.
. (Join-Path $PSScriptRoot 'provision-restaurant.ps1') -ApiBaseUrl $seed.ApiBaseUrl -AllowLoopbackHttp:$seed.AllowLoopbackHttp

# --- Transport helpers (same redirect-refusing, problem-parsing style as the reused Invoke-QuickDishApi) ---

function Invoke-QuickDishGet {
    param(
        [Parameter(Mandatory = $true)][string]$Url,
        [hashtable]$Headers = @{}
    )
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
        $request = New-Object System.Net.Http.HttpRequestMessage([System.Net.Http.HttpMethod]::Get, $Url)
        foreach ($name in $Headers.Keys) {
            [void]$request.Headers.TryAddWithoutValidation([string]$name, [string]$Headers[$name])
        }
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
        throw "Request failed with HTTP ${status}: the server tried to redirect the request. Redirects are refused. Check the ApiBaseUrl."
    }
    if ($status -lt 200 -or $status -ge 300) {
        throw (Get-ProblemSummary -Status $status -Body $text -FailureType $null)
    }
    if ([string]::IsNullOrWhiteSpace($text)) { return $null }
    return ($text | ConvertFrom-Json)
}

function Invoke-QuickDishUpload {
    param(
        [Parameter(Mandatory = $true)][string]$Url,
        [Parameter(Mandatory = $true)][hashtable]$Headers,
        [Parameter(Mandatory = $true)][string]$FilePath
    )
    $status = $null
    $text = $null
    $handler = $null
    $client = $null
    $request = $null
    $response = $null
    $content = $null
    try {
        $handler = New-Object System.Net.Http.HttpClientHandler
        $handler.AllowAutoRedirect = $false
        $handler.UseCookies = $false
        $client = New-Object System.Net.Http.HttpClient($handler)
        $client.Timeout = [TimeSpan]::FromSeconds(60)
        $request = New-Object System.Net.Http.HttpRequestMessage([System.Net.Http.HttpMethod]::Post, $Url)
        foreach ($name in $Headers.Keys) {
            [void]$request.Headers.TryAddWithoutValidation([string]$name, [string]$Headers[$name])
        }
        $bytes = [System.IO.File]::ReadAllBytes($FilePath)
        $fileContent = New-Object System.Net.Http.ByteArrayContent(, $bytes)
        $fileContent.Headers.ContentType = [System.Net.Http.Headers.MediaTypeHeaderValue]::Parse('image/png')
        $content = New-Object System.Net.Http.MultipartFormDataContent
        # Single part named "file", carrying the original file name; MultipartFormDataContent owns and
        # disposes the part.
        $content.Add($fileContent, 'file', [System.IO.Path]::GetFileName($FilePath))
        $request.Content = $content
        $response = $client.SendAsync($request).GetAwaiter().GetResult()
        $status = [int]$response.StatusCode
        $text = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
    } catch {
        throw (Get-ProblemSummary -Status $null -Body $null -FailureType $_.Exception.GetType().Name)
    } finally {
        foreach ($disposable in $response, $request, $content, $client, $handler) {
            if ($null -ne $disposable) { $disposable.Dispose() }
        }
    }
    if ($status -ge 300 -and $status -lt 400) {
        throw "Request failed with HTTP ${status}: the server tried to redirect the request. Redirects are refused. Check the ApiBaseUrl."
    }
    if ($status -lt 200 -or $status -ge 300) {
        throw (Get-ProblemSummary -Status $status -Body $text -FailureType $null)
    }
    if ([string]::IsNullOrWhiteSpace($text)) { return $null }
    return ($text | ConvertFrom-Json)
}

function Get-Prop {
    # StrictMode-safe read of an optional property that ConvertFrom-Json may omit (e.g. a null imageId).
    param($Object, [string]$Name)
    if ($null -eq $Object) { return $null }
    $property = $Object.PSObject.Properties[$Name]
    if ($null -eq $property) { return $null }
    return $property.Value
}

# --- Demo dataset (ASCII only; images reused across similar items, uploaded once each) ---

$script:DemoCategories = @(
    @{ name = 'Mains';   position = 1 },
    @{ name = 'Noodles'; position = 2 },
    @{ name = 'Sides';   position = 3 },
    @{ name = 'Drinks';  position = 4 }
)

$script:DemoProducts = @(
    @{ category = 'Mains';   name = 'Chicken Adobo';     description = 'Chicken braised in soy, vinegar and garlic.';        priceCentavos = 25000; position = 1; imageFile = 'chicken-adobo.png' },
    @{ category = 'Mains';   name = 'Beef Tapa';         description = 'Sweet-savory cured beef served with garlic rice.';   priceCentavos = 28000; position = 2; imageFile = 'beef-tapa.png' },
    @{ category = 'Mains';   name = 'Pork Sisig';        description = 'Sizzling chopped pork with calamansi and chilies.';  priceCentavos = 29500; position = 3; imageFile = 'pork-sisig.png' },
    @{ category = 'Mains';   name = 'Crispy Pata';       description = 'Deep-fried pork knuckle with a crackling skin.';     priceCentavos = 48000; position = 4; imageFile = 'pork-sisig.png' },

    @{ category = 'Noodles'; name = 'Pancit Canton';     description = 'Stir-fried egg noodles with pork and vegetables.';   priceCentavos = 22000; position = 1; imageFile = 'pancit-canton.png' },
    @{ category = 'Noodles'; name = 'Pancit Bihon';      description = 'Thin rice noodles tossed with vegetables.';          priceCentavos = 21000; position = 2; imageFile = 'pancit-canton.png' },
    @{ category = 'Noodles'; name = 'Pancit Palabok';    description = 'Rice noodles in shrimp sauce with toppings.';        priceCentavos = 23500; position = 3; imageFile = 'pancit-canton.png' },
    @{ category = 'Noodles'; name = 'Lomi';              description = 'Thick noodle soup with pork and egg.';               priceCentavos = 20000; position = 4; imageFile = 'pancit-canton.png' },

    @{ category = 'Sides';   name = 'Lumpiang Shanghai'; description = 'Crisp pork spring rolls with sweet chili dip.';      priceCentavos = 16000; position = 1; imageFile = 'lumpiang-shanghai.png' },
    @{ category = 'Sides';   name = 'Garlic Rice';       description = 'Fragrant rice tossed with toasted garlic.';          priceCentavos = 6000;  position = 2; imageFile = 'garlic-rice.png' },
    @{ category = 'Sides';   name = 'Steamed Rice';      description = 'Freshly steamed white rice.';                        priceCentavos = 4000;  position = 3; imageFile = 'garlic-rice.png' },
    @{ category = 'Sides';   name = 'Chicharon';         description = 'Crunchy pork cracklings with a vinegar dip.';        priceCentavos = 12000; position = 4; imageFile = 'lumpiang-shanghai.png' },

    @{ category = 'Drinks';  name = 'Calamansi Juice';   description = 'A bright Philippine citrus cooler over ice.';        priceCentavos = 9000;  position = 1; imageFile = 'calamansi-juice.png' },
    @{ category = 'Drinks';  name = 'Iced Tea';          description = 'Chilled black tea with lemon.';                      priceCentavos = 8000;  position = 2; imageFile = 'iced-tea.png' },
    @{ category = 'Drinks';  name = 'Buko Juice';        description = 'Fresh young coconut water with tender strips.';      priceCentavos = 10000; position = 3; imageFile = 'calamansi-juice.png' },
    @{ category = 'Drinks';  name = "Sago't Gulaman";    description = 'A sweet drink with tapioca pearls and jelly.';       priceCentavos = 9500;  position = 4; imageFile = 'iced-tea.png' }
)

$script:DemoTables = @(
    @{ label = 'Demo Table 01'; chairLabels = @('Chair 01', 'Chair 02', 'Chair 03', 'Chair 04') },
    @{ label = 'Demo Table 02'; chairLabels = @('Chair 01', 'Chair 02', 'Chair 03', 'Chair 04') },
    @{ label = 'Demo Table 03'; chairLabels = @('Chair 01', 'Chair 02', 'Chair 03', 'Chair 04') },
    @{ label = 'Demo Table 04'; chairLabels = @('Chair 01', 'Chair 02', 'Chair 03', 'Chair 04') },
    @{ label = 'Demo Table 05'; chairLabels = @('Chair 01', 'Chair 02', 'Chair 03', 'Chair 04') },
    @{ label = 'Demo Table 06'; chairLabels = @('Chair 01', 'Chair 02', 'Chair 03', 'Chair 04') }
)

$script:DemoPromotions = @(
    @{ name = 'Demo 10% Off';     type = 'PERCENTAGE';   minimumSpendCentavos = 0;     reward = @{ percentageBasisPoints = 1000 } },
    @{ name = 'Demo PHP 50 Off';  type = 'FIXED_AMOUNT'; minimumSpendCentavos = 50000; reward = @{ fixedDiscountCentavos = 5000 } }
)

# --- Orchestration ---

function Resolve-SeedSecret {
    param([securestring]$Provided, [string]$EnvName, [string]$Prompt, [switch]$Confirm)
    if ($Provided -and $Provided.Length -gt 0) { return $Provided }
    $fromEnv = [Environment]::GetEnvironmentVariable($EnvName)
    if (-not [string]::IsNullOrWhiteSpace($fromEnv)) {
        return (ConvertTo-SecureString $fromEnv -AsPlainText -Force)
    }
    if ($Confirm) { return (Read-ConfirmedPassword) }
    return (Read-SecretText -Prompt $Prompt)
}

function Invoke-SeedProvision {
    param([string]$BaseUrl, [securestring]$OperatorKey, [securestring]$Password, [hashtable]$Seed)
    $plainPassword = ConvertTo-PlainText $Password
    $plainOperatorKey = ConvertTo-PlainText $OperatorKey
    try {
        $json = [ordered]@{
            slug  = $Seed.Slug
            name  = $Seed.Name
            admin = [ordered]@{ email = $Seed.AdminEmail; displayName = $Seed.AdminDisplayName; password = $plainPassword }
        } | ConvertTo-Json -Compress -Depth 4
        try {
            return Invoke-QuickDishApi -Method 'POST' -Url "$BaseUrl/api/internal/v1/restaurants" `
                -Headers @{ 'X-Operator-Key' = $plainOperatorKey; 'Idempotency-Key' = $Seed.IdempotencyKey } -Json $json
        } catch {
            if ($_.Exception.Message -match 'HTTP 409') {
                Write-Host "Note: slug '$($Seed.Slug)' was already provisioned with different details; continuing to log in."
                return $null
            }
            throw
        }
    } finally {
        $plainPassword = $null
        $plainOperatorKey = $null
        $json = $null
    }
}

function Get-SeedStaffToken {
    param([string]$BaseUrl, [securestring]$Password, [hashtable]$Seed)
    $plainPassword = ConvertTo-PlainText $Password
    try {
        $json = [ordered]@{ restaurantSlug = $Seed.Slug; email = $Seed.AdminEmail; password = $plainPassword } | ConvertTo-Json -Compress
        $session = Invoke-QuickDishApi -Method 'POST' -Url "$BaseUrl/api/staff/v1/auth/login" -Headers @{} -Json $json
        return $session.accessToken
    } finally {
        $plainPassword = $null
        $json = $null
    }
}

function Sync-Categories {
    param([string]$BaseUrl, [hashtable]$AuthHeaders)
    $existing = Invoke-QuickDishGet -Url "$BaseUrl/api/staff/v1/categories?size=100" -Headers $AuthHeaders
    $items = @(Get-Prop $existing 'items')
    $ids = @{}
    $created = 0
    $updated = 0
    foreach ($category in $script:DemoCategories) {
        $current = $items | Where-Object { $_.name -eq $category.name } | Select-Object -First 1
        $body = [ordered]@{ name = $category.name; position = $category.position; available = $true } | ConvertTo-Json -Compress
        if ($current) {
            $saved = Invoke-QuickDishApi -Method 'PUT' -Url "$BaseUrl/api/staff/v1/categories/$($current.id)" -Headers $AuthHeaders -Json $body
            $updated++
        } else {
            $saved = Invoke-QuickDishApi -Method 'POST' -Url "$BaseUrl/api/staff/v1/categories" -Headers $AuthHeaders -Json $body
            $created++
        }
        $ids[$category.name] = $saved.id
    }
    return @{ Ids = $ids; Created = $created; Updated = $updated }
}

function Sync-Products {
    param([string]$BaseUrl, [hashtable]$AuthHeaders, [hashtable]$CategoryIds, [string]$AssetsPath)
    $existing = Invoke-QuickDishGet -Url "$BaseUrl/api/staff/v1/products?size=100" -Headers $AuthHeaders
    $items = @(Get-Prop $existing 'items')
    $created = 0
    $updated = 0
    $uploaded = 0
    foreach ($product in $script:DemoProducts) {
        $current = $items | Where-Object { $_.name -eq $product.name } | Select-Object -First 1
        $currentImageId = Get-Prop $current 'imageId'

        $imageId = $null
        if ($currentImageId) {
            # Keep the image a previous run already attached, so re-runs upload nothing.
            $imageId = $currentImageId
        } else {
            # Each product needs its own image row: the server rejects attaching one imageId to two products,
            # so the same source file is uploaded once per product (identical bytes, distinct ids).
            $filePath = Join-Path $AssetsPath $product.imageFile
            if (-not (Test-Path -LiteralPath $filePath)) { throw "Image asset not found: $filePath" }
            $image = Invoke-QuickDishUpload -Url "$BaseUrl/api/staff/v1/product-images" -Headers $AuthHeaders -FilePath $filePath
            $imageId = $image.id
            $uploaded++
        }

        $categoryId = $CategoryIds[$product.category]
        if (-not $categoryId) { throw "No category id resolved for '$($product.category)'." }
        $body = [ordered]@{
            categoryId                = $categoryId
            name                      = $product.name
            description               = $product.description
            priceCentavos             = $product.priceCentavos
            taxTreatment              = 'VATABLE'
            statutoryDiscountEligible = $true
            position                  = $product.position
            available                 = $true
            chefRecommended           = $false
            imageId                   = $imageId
            modifierGroups            = @()
        } | ConvertTo-Json -Compress -Depth 5
        if ($current) {
            Invoke-QuickDishApi -Method 'PUT' -Url "$BaseUrl/api/staff/v1/products/$($current.id)" -Headers $AuthHeaders -Json $body | Out-Null
            $updated++
        } else {
            Invoke-QuickDishApi -Method 'POST' -Url "$BaseUrl/api/staff/v1/products" -Headers $AuthHeaders -Json $body | Out-Null
            $created++
        }
    }
    return @{ Created = $created; Updated = $updated; Uploaded = $uploaded }
}

function Sync-Tables {
    param([string]$BaseUrl, [hashtable]$AuthHeaders)
    $existing = Invoke-QuickDishGet -Url "$BaseUrl/api/staff/v1/tables?size=100" -Headers $AuthHeaders
    $items = @(Get-Prop $existing 'items')
    $created = 0
    $firstTable = $null
    foreach ($table in $script:DemoTables) {
        $current = $items | Where-Object { $_.label -eq $table.label } | Select-Object -First 1
        if (-not $current) {
            $body = [ordered]@{ label = $table.label; chairLabels = $table.chairLabels; tokenExpiresAt = $null } | ConvertTo-Json -Compress
            $current = Invoke-QuickDishApi -Method 'POST' -Url "$BaseUrl/api/staff/v1/tables" -Headers $AuthHeaders -Json $body
            $created++
        }
        if ($null -eq $firstTable) { $firstTable = $current }
    }
    return @{ Created = $created; FirstTable = $firstTable }
}

function Sync-Promotions {
    param([string]$BaseUrl, [hashtable]$AuthHeaders)
    $existing = Invoke-QuickDishGet -Url "$BaseUrl/api/staff/v1/promotions?page=0&size=100" -Headers $AuthHeaders
    $items = @(Get-Prop $existing 'items')
    $created = 0
    $startsAt = (Get-Date).ToUniversalTime().AddHours(-1).ToString("yyyy-MM-ddTHH:mm:ssZ")
    $endsAt = (Get-Date).ToUniversalTime().AddYears(1).ToString("yyyy-MM-ddTHH:mm:ssZ")
    foreach ($promotion in $script:DemoPromotions) {
        $live = $items | Where-Object { $_.name -eq $promotion.name -and $_.lifecycle -ne 'ARCHIVED' } | Select-Object -First 1
        if ($live) { continue }

        $reward = [ordered]@{
            percentageBasisPoints     = $null
            fixedDiscountCentavos     = $null
            maximumDiscountCentavos   = $null
            buyQuantity               = $null
            qualifierScope            = $null
            rewardQuantity            = $null
            rewardProductId           = $null
            rewardDiscountBasisPoints = $null
            bundlePriceCentavos       = $null
            bundleGroups              = $null
        }
        foreach ($key in $promotion.reward.Keys) { $reward[$key] = $promotion.reward[$key] }

        $body = [ordered]@{
            name                 = $promotion.name
            type                 = $promotion.type
            activation           = 'AUTOMATIC'
            code                 = $null
            stacking             = 'EXCLUSIVE'
            priority             = 100
            startsAt             = $startsAt
            endsAt               = $endsAt
            minimumSpendCentavos = $promotion.minimumSpendCentavos
            reward               = $reward
            includeAddOns        = $false
            targets              = @()
            schedules            = @()
            usageLimits          = [ordered]@{ maximumRedemptions = $null; maximumBudgetCentavos = $null }
            compliance           = [ordered]@{ permitRequirement = 'NOT_SURE'; agency = $null; permitNumber = $null; validFrom = $null; validUntil = $null }
        } | ConvertTo-Json -Compress -Depth 6

        $draft = Invoke-QuickDishApi -Method 'POST' -Url "$BaseUrl/api/staff/v1/promotions" -Headers $AuthHeaders -Json $body
        $publishBody = [ordered]@{ expectedVersion = $draft.version } | ConvertTo-Json -Compress
        Invoke-QuickDishApi -Method 'POST' -Url "$BaseUrl/api/staff/v1/promotions/$($draft.id)/publish" -Headers $AuthHeaders -Json $publishBody | Out-Null
        $created++
    }
    return @{ Created = $created }
}

function Invoke-SeedMain {
    param([hashtable]$Seed, [securestring]$OperatorKey, [securestring]$AdminPassword)

    $baseUrl = Resolve-ApiBaseUrl -Url $Seed.ApiBaseUrl -AllowLoopback $Seed.AllowLoopbackHttp
    Write-Host "Target API       : $baseUrl"
    Write-Host "Idempotency key  : $($Seed.IdempotencyKey)"

    $restaurant = Invoke-SeedProvision -BaseUrl $baseUrl -OperatorKey $OperatorKey -Password $AdminPassword -Seed $Seed
    if ($restaurant) {
        Write-Host ("Restaurant '{0}' ready. id={1} admin={2}" -f $restaurant.slug, $restaurant.id, $restaurant.admin.email)
    }

    $token = Get-SeedStaffToken -BaseUrl $baseUrl -Password $AdminPassword -Seed $Seed
    $authHeaders = @{ Authorization = "Bearer $token" }

    $categoryResult = Sync-Categories -BaseUrl $baseUrl -AuthHeaders $authHeaders
    Write-Host ("Categories       : {0} created, {1} updated" -f $categoryResult.Created, $categoryResult.Updated)

    $productResult = Sync-Products -BaseUrl $baseUrl -AuthHeaders $authHeaders -CategoryIds $categoryResult.Ids -AssetsPath $Seed.AssetsPath
    Write-Host ("Products         : {0} created, {1} updated ({2} images uploaded)" -f $productResult.Created, $productResult.Updated, $productResult.Uploaded)

    $tableResult = Sync-Tables -BaseUrl $baseUrl -AuthHeaders $authHeaders
    Write-Host ("Tables           : {0} created" -f $tableResult.Created)

    $promotionResult = Sync-Promotions -BaseUrl $baseUrl -AuthHeaders $authHeaders
    Write-Host ("Promotions       : {0} published" -f $promotionResult.Created)

    $orderingUrl = $null
    $qrTableLabel = $null
    $firstTable = $tableResult.FirstTable
    if ($firstTable) {
        $chairs = @(Get-Prop $firstTable 'chairs')
        if ($chairs.Count -gt 0) {
            $chair = $chairs[0]
            $link = Invoke-QuickDishGet -Url "$baseUrl/api/staff/v1/tables/$($firstTable.id)/chairs/$($chair.id)/ordering-link" -Headers $authHeaders
            $orderingUrl = $link.url
            $qrTableLabel = "$($firstTable.label) / $($chair.label)"
        }
    }

    Write-Host ''
    Write-Host '=== Demo data ready ==='
    Write-Host ("Restaurant slug  : {0}" -f $Seed.Slug)
    Write-Host ("Admin login      : {0}  at  {1}/login" -f $Seed.AdminEmail, $Seed.StaffBaseUrl)
    Write-Host ("Customer app     : {0}" -f $Seed.CustomerBaseUrl)
    if ($orderingUrl) {
        Write-Host ("QR ordering link : {0}  ({1})" -f $orderingUrl, $qrTableLabel)
    }
    Write-Host ("Catalog          : {0} categories, {1} products, {2} tables, {3} promotions" -f `
            $script:DemoCategories.Count, $script:DemoProducts.Count, $script:DemoTables.Count, $script:DemoPromotions.Count)
}

$operatorKeySecret = Resolve-SeedSecret -Provided $seedOperatorKey -EnvName 'QUICKDISH_OPERATOR_KEY' -Prompt 'Operator key'
$adminPasswordSecret = Resolve-SeedSecret -Provided $seedAdminPassword -EnvName 'QUICKDISH_DEMO_ADMIN_PASSWORD' -Prompt 'Admin password (12-128 characters)' -Confirm

Invoke-SeedMain -Seed $seed -OperatorKey $operatorKeySecret -AdminPassword $adminPasswordSecret
