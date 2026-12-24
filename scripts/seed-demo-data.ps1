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
      4. Optionally creates the three public read-only demo accounts - the ones the staff console's demo
         chooser signs anonymous visitors in as - through the operator-only internal API: the visitor
         (QUICKDISH_DEMO_VISITOR_PASSWORD, roles [DEMO], the "Admin dashboard" choice), the cashier
         (QUICKDISH_DEMO_CASHIER_PASSWORD, roles [DEMO, CASHIER], the "Cashier terminal" choice) and the
         kitchen account (QUICKDISH_DEMO_KITCHEN_PASSWORD, roles [DEMO, KITCHEN], the "Kitchen display"
         choice). Each one runs only when its own password is supplied and is reported as skipped otherwise,
         so a deployment that configured only the visitor keeps exactly today's result. All three read every
         area their roles cover and write nothing.
      5. Optionally (-WithActivity) drives the supported staff APIs as the demo ADMINISTRATOR - never as the
         visitor - so every console area looks populated: a shift, counter orders, cash tenders, a spread across
         the kitchen board, one cancellation, one full refund and an X-read. Cash only, so no payment-provider
         credential is ever needed or stored. It refuses to run unless the signed-in restaurant's slug AND name
         both match -Slug and -Name.
      6. Prints a summary: restaurant slug, admin login, each demo account it created, the customer ordering URL and one
         table's QR ordering link (fetched from the server, so it is the authoritative scene URL).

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

.PARAMETER VisitorEmail
    Email of the public read-only demo visitor - the account the staff console's "Admin dashboard" demo choice
    signs anonymous visitors in as. Default demo-visitor@quickdish.test. This is NOT the demo administrator
    (-AdminEmail): the visitor holds the DEMO role, can read every console area and can write nothing.

.PARAMETER VisitorDisplayName
    Display name of the demo visitor. Default "QuickDish Demo Visitor".

.PARAMETER VisitorPassword
    The demo visitor's password as a SecureString. Falls back to $env:QUICKDISH_DEMO_VISITOR_PASSWORD. It is a
    DIFFERENT secret from QUICKDISH_DEMO_ADMIN_PASSWORD, which belongs to the administrator above. When neither
    is supplied the visitor step is skipped (and said so) instead of prompting, so unattended runs still work.
    The same value must be configured as QUICKDISH_DEMO_VISITOR_PASSWORD in the staff-web server environment,
    from Infisical, for that choice to work. Creating the visitor needs the operator key, so the Playwright
    seeder cannot do it: that one step is this script's alone, once per environment.

.PARAMETER CashierEmail
    Email of the read-only demo cashier - the account the "Cashier terminal" demo choice signs visitors in as.
    Default demo-cashier@quickdish.test. It holds DEMO plus CASHIER: the cashier terminal's reads, no writes.

.PARAMETER CashierDisplayName
    Display name of the demo cashier. Default "QuickDish Demo Cashier".

.PARAMETER CashierPassword
    The demo cashier's password as a SecureString. Falls back to $env:QUICKDISH_DEMO_CASHIER_PASSWORD and is
    never prompted for: with neither supplied the cashier account is skipped (and said so), so an unattended
    run and an older deployment are unchanged. The same value must be configured as
    QUICKDISH_DEMO_CASHIER_PASSWORD in the staff-web server environment, from Infisical, together with
    QUICKDISH_DEMO_CASHIER_EMAIL, for that choice to appear.

.PARAMETER KitchenEmail
    Email of the read-only demo kitchen account - the account the "Kitchen display" demo choice signs visitors
    in as. Default demo-kitchen@quickdish.test. It holds DEMO plus KITCHEN: the kitchen board's reads, no writes.

.PARAMETER KitchenDisplayName
    Display name of the demo kitchen account. Default "QuickDish Demo Kitchen".

.PARAMETER KitchenPassword
    The demo kitchen account's password as a SecureString. Falls back to $env:QUICKDISH_DEMO_KITCHEN_PASSWORD
    and is never prompted for: with neither supplied the kitchen account is skipped (and said so). The same
    value must be configured as QUICKDISH_DEMO_KITCHEN_PASSWORD in the staff-web server environment, from
    Infisical, together with QUICKDISH_DEMO_KITCHEN_EMAIL, for that choice to appear.

.PARAMETER WithActivity
    Also drive the supported staff APIs as the demo ADMINISTRATOR to make every area look populated: open a
    shift, place twelve counter orders, take cash on them, move a spread across the kitchen board, cancel one
    unpaid order, refund one paid order in full, and take an X-read. Cash only, so the demo tenant never holds a
    payment-provider credential. It refuses to run unless the signed-in restaurant's slug AND name both match
    -Slug and -Name, so a mistyped -ApiBaseUrl can never write into a live tenant. Idempotent: every write
    carries a deterministic request key derived from the slug, so a re-run replays instead of doubling.

.PARAMETER CloseBusinessDay
    With -WithActivity, also close the shift and take a Z-read. Deliberately separate, because a Z-read locks its
    business date: a shift can no longer be opened for that date, so running it in the same pass would make the
    next -WithActivity run of the same day fail at its first step. Run it once when seeding for the day is done.

.PARAMETER IdempotencyKey
    Idempotency key for the provisioning call. Defaults to "quickdish-seed-<slug>-v1" so re-runs replay the
    same restaurant and admin instead of creating a second one.

.PARAMETER AssetsPath
    Directory holding the product image PNGs. Defaults to the repository's scripts/demo-assets/menu folder,
    which holds one real food photograph per product (see its SOURCES.md for the photo pages and licences).

.PARAMETER ReplaceImages
    Also replace the image of a product that already has one. Without it a re-run keeps whatever image an
    earlier run attached, so nothing is uploaded; with it every product gets a freshly uploaded image from
    -AssetsPath and the image it replaces is released by the server. Use it after the files in -AssetsPath
    changed. It still refuses to touch anything unless the signed-in restaurant's slug AND name both match
    -Slug and -Name, so the wrong -ApiBaseUrl cannot overwrite a live tenant's menu photos.

.PARAMETER AllowLoopbackHttp
    Permit http:// for loopback addresses only (localhost, 127.0.0.1, ::1). Required for the local e2e stack.

.EXAMPLE
    # LOCAL e2e stack (operator key is the e2e default):
    $env:QUICKDISH_OPERATOR_KEY = 'e2e-operator-key-at-least-32-characters'
    $env:QUICKDISH_DEMO_ADMIN_PASSWORD = 'Demo-Password-123!'
    ./scripts/seed-demo-data.ps1 -ApiBaseUrl http://localhost:18080 -AllowLoopbackHttp

.EXAMPLE
    # LOCAL e2e stack, with the read-only demo visitor and a fully populated console:
    $env:QUICKDISH_OPERATOR_KEY = 'e2e-operator-key-at-least-32-characters'
    $env:QUICKDISH_DEMO_ADMIN_PASSWORD = 'Demo-Password-123!'
    $env:QUICKDISH_DEMO_VISITOR_PASSWORD = 'Demo-Visitor-123!'
    ./scripts/seed-demo-data.ps1 -ApiBaseUrl http://localhost:18080 -AllowLoopbackHttp -WithActivity

.EXAMPLE
    # Re-run against a tenant that is already seeded, to put the current photos on every product:
    ./scripts/seed-demo-data.ps1 -ApiBaseUrl http://127.0.0.1:18080 -AllowLoopbackHttp -ReplaceImages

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
    [string]$VisitorEmail = 'demo-visitor@quickdish.test',
    [string]$VisitorDisplayName = 'QuickDish Demo Visitor',
    [securestring]$VisitorPassword,
    [string]$CashierEmail = 'demo-cashier@quickdish.test',
    [string]$CashierDisplayName = 'QuickDish Demo Cashier',
    [securestring]$CashierPassword,
    [string]$KitchenEmail = 'demo-kitchen@quickdish.test',
    [string]$KitchenDisplayName = 'QuickDish Demo Kitchen',
    [securestring]$KitchenPassword,
    [string]$IdempotencyKey,
    [string]$AssetsPath,
    [switch]$ReplaceImages,
    [switch]$WithActivity,
    [switch]$CloseBusinessDay,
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
    Slug               = $Slug
    Name               = $Name
    AdminEmail         = $AdminEmail
    AdminDisplayName   = $AdminDisplayName
    VisitorEmail       = $VisitorEmail
    VisitorDisplayName = $VisitorDisplayName
    CashierEmail       = $CashierEmail
    CashierDisplayName = $CashierDisplayName
    KitchenEmail       = $KitchenEmail
    KitchenDisplayName = $KitchenDisplayName
    IdempotencyKey    = if ([string]::IsNullOrWhiteSpace($IdempotencyKey)) { "quickdish-seed-$Slug-v1" } else { $IdempotencyKey.Trim() }
    AllowLoopbackHttp = $AllowLoopbackHttp.IsPresent
    WithActivity      = $WithActivity.IsPresent
    CloseBusinessDay  = $CloseBusinessDay.IsPresent
    ReplaceImages     = $ReplaceImages.IsPresent
    AssetsPath        = if ([string]::IsNullOrWhiteSpace($AssetsPath)) { Join-Path (Join-Path $PSScriptRoot 'demo-assets') 'menu' } else { $AssetsPath }
}
$seedOperatorKey = $OperatorKey
$seedAdminPassword = $AdminPassword
$seedVisitorPassword = $VisitorPassword
$seedCashierPassword = $CashierPassword
$seedKitchenPassword = $KitchenPassword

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

# --- Demo dataset (ASCII only; one image file per product, from -AssetsPath) ---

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
    @{ category = 'Mains';   name = 'Crispy Pata';       description = 'Deep-fried pork knuckle with a crackling skin.';     priceCentavos = 48000; position = 4; imageFile = 'crispy-pata.png' },

    @{ category = 'Noodles'; name = 'Pancit Canton';     description = 'Stir-fried egg noodles with pork and vegetables.';   priceCentavos = 22000; position = 1; imageFile = 'pancit-canton.png' },
    @{ category = 'Noodles'; name = 'Pancit Bihon';      description = 'Thin rice noodles tossed with vegetables.';          priceCentavos = 21000; position = 2; imageFile = 'pancit-bihon.png' },
    @{ category = 'Noodles'; name = 'Pancit Palabok';    description = 'Rice noodles in shrimp sauce with toppings.';        priceCentavos = 23500; position = 3; imageFile = 'pancit-palabok.png' },
    @{ category = 'Noodles'; name = 'Lomi';              description = 'Thick noodle soup with pork and egg.';               priceCentavos = 20000; position = 4; imageFile = 'lomi.png' },

    @{ category = 'Sides';   name = 'Lumpiang Shanghai'; description = 'Crisp pork spring rolls with sweet chili dip.';      priceCentavos = 16000; position = 1; imageFile = 'lumpiang-shanghai.png' },
    @{ category = 'Sides';   name = 'Garlic Rice';       description = 'Fragrant rice tossed with toasted garlic.';          priceCentavos = 6000;  position = 2; imageFile = 'garlic-rice.png' },
    @{ category = 'Sides';   name = 'Steamed Rice';      description = 'Freshly steamed white rice.';                        priceCentavos = 4000;  position = 3; imageFile = 'steamed-rice.png' },
    @{ category = 'Sides';   name = 'Chicharon';         description = 'Crunchy pork cracklings with a vinegar dip.';        priceCentavos = 12000; position = 4; imageFile = 'chicharon.png' },

    @{ category = 'Drinks';  name = 'Calamansi Juice';   description = 'A bright Philippine citrus cooler over ice.';        priceCentavos = 9000;  position = 1; imageFile = 'calamansi-juice.png' },
    @{ category = 'Drinks';  name = 'Iced Tea';          description = 'Chilled black tea with lemon.';                      priceCentavos = 8000;  position = 2; imageFile = 'iced-tea.png' },
    @{ category = 'Drinks';  name = 'Buko Juice';        description = 'Fresh young coconut water with tender strips.';      priceCentavos = 10000; position = 3; imageFile = 'buko-juice.png' },
    @{ category = 'Drinks';  name = "Sago't Gulaman";    description = 'A sweet drink with tapioca pearls and jelly.';       priceCentavos = 9500;  position = 4; imageFile = 'sagot-gulaman.png' }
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

function Get-SeedStaffSession {
    # Returns the whole session, not just the token: profile.restaurantId is what the operator-only
    # demo-visitor route is addressed by, and it comes from the server rather than from a parameter.
    param([string]$BaseUrl, [securestring]$Password, [hashtable]$Seed)
    $plainPassword = ConvertTo-PlainText $Password
    try {
        $json = [ordered]@{ restaurantSlug = $Seed.Slug; email = $Seed.AdminEmail; password = $plainPassword } | ConvertTo-Json -Compress
        return Invoke-QuickDishApi -Method 'POST' -Url "$BaseUrl/api/staff/v1/auth/login" -Headers @{} -Json $json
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
    <#
      Creates or updates every demo product and attaches its image.

      By default a product that already carries an image keeps it, so a re-run uploads nothing and converges.
      With -ReplaceImages a fresh image is uploaded for every product and the update swaps it in: the server
      releases the image it replaced once the update commits (CatalogService releases the previous image when
      imageId changes), so "replace" is upload-then-set, never delete-then-upload, and a failed upload leaves
      the product with the image it already had.
    #>
    param([string]$BaseUrl, [hashtable]$AuthHeaders, [hashtable]$CategoryIds, [string]$AssetsPath,
        [switch]$ReplaceImages)
    $existing = Invoke-QuickDishGet -Url "$BaseUrl/api/staff/v1/products?size=100" -Headers $AuthHeaders
    $items = @(Get-Prop $existing 'items')
    $created = 0
    $updated = 0
    $uploaded = 0
    $replaced = 0
    foreach ($product in $script:DemoProducts) {
        $current = $items | Where-Object { $_.name -eq $product.name } | Select-Object -First 1
        $currentImageId = Get-Prop $current 'imageId'

        $imageId = $null
        if ($currentImageId -and -not $ReplaceImages) {
            # Keep the image a previous run already attached, so re-runs upload nothing.
            $imageId = $currentImageId
        } else {
            if ($currentImageId) { $replaced++ }
            # Each product needs its own image row: the server rejects attaching one imageId to two products,
            # so every product's file is uploaded for that product alone.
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
    return @{ Created = $created; Updated = $updated; Uploaded = $uploaded; Replaced = $replaced }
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

# --- Demo visitor and activity stage (opt-in; see -WithActivity and the visitor parameters) ---

function New-DemoSeedUuid {
    <#
      A deterministic UUID for one seeded write. The activity stage has no marker of its own to count — a staff
      order carries no order-level note and the order list cannot search item notes — so convergence is built on
      the idempotency the endpoints already implement: POST /orders, the cash tender, the cancel, the refund and
      the shift open all answer 200 with "replayed" for a repeat of the same clientRequestId and content. Deriving
      that key from the slug, the kind of write and its ordinal makes a re-run replay instead of double.
    #>
    param(
        [Parameter(Mandatory = $true)][string]$Slug,
        [Parameter(Mandatory = $true)][string]$Kind,
        [int]$Index = 0
    )
    $name = 'quickdish-demo-seed:{0}:{1}:{2}' -f $Slug, $Kind, $Index
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $digest = $sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($name))
    } finally {
        $sha.Dispose()
    }
    $bytes = $digest[0..15]
    # RFC 4122 version 5 and the IETF variant, so the value is a well-formed UUID the API's canonical
    # deserializer and the console's own route guards both accept.
    $bytes[6] = [byte](($bytes[6] -band 0x0F) -bor 0x50)
    $bytes[8] = [byte](($bytes[8] -band 0x3F) -bor 0x80)
    $hex = -join ($bytes | ForEach-Object { $_.ToString('x2') })
    return '{0}-{1}-{2}-{3}-{4}' -f $hex.Substring(0, 8), $hex.Substring(8, 4), $hex.Substring(12, 4),
        $hex.Substring(16, 4), $hex.Substring(20, 12)
}

function Invoke-SeedCall {
    <#
      One API call that reports its outcome instead of throwing. Every step of the activity stage is idempotent
      and several of them have an expected "already done" answer (409 shift-already-open, 409 on replaying an
      order that was cancelled), so the stage decides what a failure means rather than aborting the whole seed.
    #>
    param(
        [Parameter(Mandatory = $true)][string]$Method,
        [Parameter(Mandatory = $true)][string]$Url,
        [Parameter(Mandatory = $true)][hashtable]$Headers,
        [string]$Json
    )
    try {
        if ($Method -eq 'GET') {
            $value = Invoke-QuickDishGet -Url $Url -Headers $Headers
        } else {
            $value = Invoke-QuickDishApi -Method $Method -Url $Url -Headers $Headers -Json $Json
        }
        return @{ Ok = $true; Status = 200; Value = $value; Message = $null }
    } catch {
        $message = $_.Exception.Message
        $status = 0
        if ($message -match 'HTTP (\d{3})') { $status = [int]$Matches[1] }
        return @{ Ok = $false; Status = $status; Value = $null; Message = $message }
    }
}

function Assert-DemoTenant {
    <#
      The guard that makes every write below safe: the stage refuses to run unless the restaurant it is signed
      in to really is the one the operator named. A mistyped -ApiBaseUrl that happens to accept the same
      credentials can therefore never put demo orders, cancellations and refunds into a live tenant.
    #>
    param([string]$BaseUrl, [hashtable]$AuthHeaders, [hashtable]$Seed)
    $settings = Invoke-QuickDishGet -Url "$BaseUrl/api/staff/v1/settings" -Headers $AuthHeaders
    $slug = Get-Prop $settings 'slug'
    $name = Get-Prop $settings 'name'
    if ($slug -ne $Seed.Slug -or $name -ne $Seed.Name) {
        throw ("Refusing to seed demo activity: the signed-in restaurant is '{0}' ({1}), not '{2}' ({3}). " +
            'Check -ApiBaseUrl, -Slug and -Name.') -f $name, $slug, $Seed.Name, $Seed.Slug
    }
    Write-Host ("Tenant guard     : slug and name both match '{0}'" -f $Seed.Slug)
}

function Set-DemoVisitor {
    <#
      Creates or updates one of the read-only accounts the public demo chooser signs visitors in as. Neither
      existing path can produce such an account: provisioning creates an ADMIN, and an invited member has no
      password until they follow a mailed link, so nobody could sign a stranger in. The route is operator-only
      and derives the roles from -Experience server-side (FULL -> [DEMO], CASHIER -> [DEMO, CASHIER],
      KITCHEN -> [DEMO, KITCHEN]), so it cannot be used to mint an administrator, and a station demo gains the
      station's reads without any write or any live ordering credential.
    #>
    param(
        [string]$BaseUrl, [securestring]$OperatorKey, [securestring]$VisitorPassword,
        [string]$RestaurantId,
        [Parameter(Mandatory = $true)][string]$Email,
        [Parameter(Mandatory = $true)][string]$DisplayName,
        [ValidateSet('FULL', 'CASHIER', 'KITCHEN')][string]$Experience = 'FULL'
    )
    $plainPassword = ConvertTo-PlainText $VisitorPassword
    $plainOperatorKey = ConvertTo-PlainText $OperatorKey
    try {
        $json = [ordered]@{
            email       = $Email
            displayName = $DisplayName
            password    = $plainPassword
            experience  = $Experience
        } | ConvertTo-Json -Compress
        $visitor = Invoke-QuickDishApi -Method 'PUT' `
            -Url "$BaseUrl/api/internal/v1/restaurants/$RestaurantId/demo-visitor" `
            -Headers @{ 'X-Operator-Key' = $plainOperatorKey } -Json $json
        return $visitor
    } finally {
        $plainPassword = $null
        $plainOperatorKey = $null
        $json = $null
    }
}

function Get-DemoOrderPlan {
    <#
      What the activity stage sells, as a fixed list so the ordinals - and therefore the idempotency keys - never
      move between runs. 'target' is where the order should end up: an unpaid cancellation, a paid refund, and a
      spread across the four statuses the kitchen board actually shows (NEW, ACCEPTED, PREPARING and READY;
      COMPLETED is not a board status, so a completed order is visible in Orders, Transactions and Reports
      instead).
    #>
    return @(
        @{ index = 1;  channel = 'TAKEOUT';       product = 'Chicken Adobo';     quantity = 2; target = 'NEW' },
        @{ index = 2;  channel = 'TAKEOUT';       product = 'Beef Tapa';         quantity = 1; target = 'ACCEPTED' },
        @{ index = 3;  channel = 'DINE_IN_STAFF'; product = 'Pork Sisig';        quantity = 2; target = 'PREPARING' },
        @{ index = 4;  channel = 'DINE_IN_STAFF'; product = 'Pancit Canton';     quantity = 3; target = 'READY' },
        @{ index = 5;  channel = 'TAKEOUT';       product = 'Lumpiang Shanghai'; quantity = 4; target = 'COMPLETED' },
        @{ index = 6;  channel = 'DINE_IN_STAFF'; product = 'Crispy Pata';       quantity = 1; target = 'ACCEPTED' },
        @{ index = 7;  channel = 'TAKEOUT';       product = 'Calamansi Juice';   quantity = 2; target = 'PREPARING' },
        @{ index = 8;  channel = 'DINE_IN_STAFF'; product = 'Pancit Palabok';    quantity = 2; target = 'READY' },
        @{ index = 9;  channel = 'TAKEOUT';       product = 'Iced Tea';          quantity = 1; target = 'CANCELLED' },
        @{ index = 10; channel = 'TAKEOUT';       product = 'Garlic Rice';       quantity = 2; target = 'REFUNDED' },
        @{ index = 11; channel = 'DINE_IN_STAFF'; product = 'Lomi';              quantity = 1; target = 'NEW' },
        @{ index = 12; channel = 'TAKEOUT';       product = "Sago't Gulaman";    quantity = 2; target = 'COMPLETED' }
    )
}

function Open-DemoShift {
    param([string]$BaseUrl, [hashtable]$AuthHeaders, [hashtable]$Seed)
    $current = Invoke-SeedCall -Method 'GET' -Url "$BaseUrl/api/staff/v1/shifts/current" -Headers $AuthHeaders
    if ($current.Ok -and $current.Value) {
        $shiftId = Get-Prop (Get-Prop $current.Value 'shift') 'id'
        if ($shiftId) {
            Write-Host "Shift            : already open"
            return $shiftId
        }
    }
    $body = [ordered]@{
        clientRequestId      = (New-DemoSeedUuid -Slug $Seed.Slug -Kind 'shift-open')
        openingFloatCentavos = 200000
    } | ConvertTo-Json -Compress
    $opened = Invoke-SeedCall -Method 'POST' -Url "$BaseUrl/api/staff/v1/shifts" -Headers $AuthHeaders -Json $body
    if (-not $opened.Ok) {
        # 409 shift-already-open or business-day-locked. Neither is an error for a seed: the drawer state the
        # console shows is already decided, and the order steps below do not need an open shift.
        Write-Host ("Shift            : not opened (HTTP {0}); continuing" -f $opened.Status)
        return $null
    }
    Write-Host 'Shift            : opened with a PHP 2,000.00 float'
    return (Get-Prop $opened.Value 'id')
}

function Sync-DemoOrders {
    param([string]$BaseUrl, [hashtable]$AuthHeaders, [hashtable]$Seed, $FirstTable)
    $catalog = Invoke-QuickDishGet -Url "$BaseUrl/api/staff/v1/products?size=100" -Headers $AuthHeaders
    $products = @{}
    foreach ($item in @(Get-Prop $catalog 'items')) { $products[$item.name] = $item.id }
    $tableId = if ($FirstTable) { Get-Prop $FirstTable 'id' } else { $null }

    $placed = @()
    $created = 0
    $replayed = 0
    $skipped = 0
    foreach ($plan in (Get-DemoOrderPlan)) {
        $productId = $products[$plan.product]
        if (-not $productId) { throw "No product id resolved for '$($plan.product)'. Run the catalog stage first." }
        $channel = $plan.channel
        if ($channel -eq 'DINE_IN_STAFF' -and -not $tableId) { $channel = 'TAKEOUT' }
        $body = [ordered]@{
            clientRequestId = (New-DemoSeedUuid -Slug $Seed.Slug -Kind 'order' -Index $plan.index)
            channel         = $channel
            tableId         = if ($channel -eq 'DINE_IN_STAFF') { $tableId } else { $null }
            items           = @(
                [ordered]@{ productId = $productId; quantity = $plan.quantity; note = $null; modifierOptionIds = @() }
            )
            bundles         = @()
            promoCode       = $null
            statutoryClaim  = $null
        } | ConvertTo-Json -Compress -Depth 5

        $result = Invoke-SeedCall -Method 'POST' -Url "$BaseUrl/api/staff/v1/orders" -Headers $AuthHeaders -Json $body
        if (-not $result.Ok) {
            # The one carve-out the replay cannot cover: replaying the request key of an order the restaurant
            # cancelled is refused, because the caller would be handed an order nobody is making. That is the
            # cancelled order from an earlier run, which is exactly the state the demo wants, so it is skipped.
            if ($result.Status -eq 409) {
                Write-Host ("  order {0,2}       : already placed and cancelled; left as it is" -f $plan.index)
                $skipped++
                continue
            }
            throw "Seeding order $($plan.index) failed: $($result.Message)"
        }
        if (Get-Prop $result.Value 'replayed') { $replayed++ } else { $created++ }
        $placed += @{ Plan = $plan; Order = $result.Value }
    }
    Write-Host ("Orders           : {0} created, {1} replayed, {2} already cancelled" -f $created, $replayed, $skipped)
    return $placed
}

function Set-DemoPayments {
    param([string]$BaseUrl, [hashtable]$AuthHeaders, [hashtable]$Seed, [array]$Placed)
    $collected = 0
    $replayed = 0
    foreach ($entry in $Placed) {
        if ($entry.Plan.target -eq 'CANCELLED') { continue }
        $due = [int64](Get-Prop $entry.Order 'amountDueCentavos')
        if ($due -le 0) { continue }
        # Cash only, deliberately: it is what keeps the demo tenant free of any payment-provider credential.
        # Tender the next whole hundred pesos so the console shows real change due.
        $tendered = [int64]([math]::Ceiling($due / 10000.0) * 10000)
        $body = [ordered]@{
            clientRequestId           = (New-DemoSeedUuid -Slug $Seed.Slug -Kind 'cash' -Index $entry.Plan.index)
            tenderedCentavos          = $tendered
            expectedAmountDueCentavos = $due
        } | ConvertTo-Json -Compress
        $orderId = Get-Prop $entry.Order 'orderId'
        $paid = Invoke-SeedCall -Method 'POST' -Url "$BaseUrl/api/staff/v1/orders/$orderId/cash-payment" `
            -Headers $AuthHeaders -Json $body
        if (-not $paid.Ok) {
            # Already paid by an earlier run under a different key, or no longer payable. Not a seed failure.
            continue
        }
        if (Get-Prop $paid.Value 'replayed') { $replayed++ } else { $collected++ }
    }
    Write-Host ("Cash taken       : {0} collected, {1} replayed" -f $collected, $replayed)
}

function Move-DemoKitchen {
    <#
      Walks each paid order to the status its plan names, one transition at a time, re-reading the order's
      version from the kitchen view before every step. A transition needs both the version the caller last saw
      and which of the order's tickets it moves, and the board only ever shows NEW, ACCEPTED, PREPARING and
      READY - so the two COMPLETED orders are walked past the board on purpose, to populate Orders, Transactions
      and Reports rather than the board.
    #>
    param([string]$BaseUrl, [hashtable]$AuthHeaders, [array]$Placed)
    $ladder = @('NEW', 'ACCEPTED', 'PREPARING', 'READY', 'COMPLETED')
    $moved = 0
    foreach ($entry in $Placed) {
        $target = $entry.Plan.target
        if ($ladder -notcontains $target) { continue }
        $orderId = Get-Prop $entry.Order 'orderId'
        for ($guard = 0; $guard -lt $ladder.Count; $guard++) {
            $view = Invoke-SeedCall -Method 'GET' -Url "$BaseUrl/api/staff/v1/kitchen/orders/$orderId" `
                -Headers $AuthHeaders
            if (-not $view.Ok) { break }
            $status = Get-Prop $view.Value 'status'
            $at = $ladder.IndexOf([string]$status)
            $want = $ladder.IndexOf($target)
            if ($at -lt 0 -or $at -ge $want) { break }
            $tickets = @(Get-Prop $view.Value 'tickets')
            $stationId = if ($tickets.Count -gt 0) { Get-Prop $tickets[0] 'stationId' } else { $null }
            $body = [ordered]@{
                expectedVersion = [int64](Get-Prop $view.Value 'version')
                stationId       = $stationId
                targetStatus    = $ladder[$at + 1]
            } | ConvertTo-Json -Compress
            $step = Invoke-SeedCall -Method 'POST' `
                -Url "$BaseUrl/api/staff/v1/kitchen/orders/$orderId/transitions" -Headers $AuthHeaders -Json $body
            if (-not $step.Ok) { break }
            $moved++
        }
    }
    Write-Host ("Kitchen board    : {0} transitions applied" -f $moved)
}

function Stop-DemoOrder {
    param([string]$BaseUrl, [hashtable]$AuthHeaders, [hashtable]$Seed, [array]$Placed)
    $entry = $Placed | Where-Object { $_.Plan.target -eq 'CANCELLED' } | Select-Object -First 1
    if (-not $entry) {
        Write-Host "Cancellation     : already present"
        return
    }
    $orderId = Get-Prop $entry.Order 'orderId'
    $detail = Invoke-SeedCall -Method 'GET' -Url "$BaseUrl/api/staff/v1/orders/$orderId" -Headers $AuthHeaders
    if (-not $detail.Ok) { return }
    if ((Get-Prop $detail.Value 'status') -eq 'CANCELLED') {
        Write-Host "Cancellation     : already cancelled"
        return
    }
    $body = [ordered]@{
        clientRequestId      = (New-DemoSeedUuid -Slug $Seed.Slug -Kind 'cancel' -Index $entry.Plan.index)
        expectedVersion      = [int64](Get-Prop $detail.Value 'version')
        reasonCode           = 'CUSTOMER_CANCELLED'
        note                 = 'Demo data: cancelled so the trail shows one.'
        managerOverrideToken = $null
    } | ConvertTo-Json -Compress
    $cancelled = Invoke-SeedCall -Method 'POST' -Url "$BaseUrl/api/staff/v1/orders/$orderId/cancel" `
        -Headers $AuthHeaders -Json $body
    Write-Host ("Cancellation     : {0}" -f $(if ($cancelled.Ok) { 'one unpaid order cancelled' } else { "skipped (HTTP $($cancelled.Status))" }))
}

function Request-DemoRefund {
    param([string]$BaseUrl, [hashtable]$AuthHeaders, [hashtable]$Seed, [array]$Placed)
    $entry = $Placed | Where-Object { $_.Plan.target -eq 'REFUNDED' } | Select-Object -First 1
    if (-not $entry) {
        Write-Host "Refund           : already present"
        return
    }
    $orderId = Get-Prop $entry.Order 'orderId'
    $detail = Invoke-SeedCall -Method 'GET' -Url "$BaseUrl/api/staff/v1/orders/$orderId" -Headers $AuthHeaders
    if (-not $detail.Ok) { return }
    if (@(Get-Prop $detail.Value 'refunds').Count -gt 0) {
        Write-Host "Refund           : already refunded"
        return
    }
    $body = [ordered]@{
        clientRequestId      = (New-DemoSeedUuid -Slug $Seed.Slug -Kind 'refund' -Index $entry.Plan.index)
        expectedVersion      = [int64](Get-Prop $detail.Value 'version')
        reasonCode           = 'WRONG_ORDER'
        note                 = 'Demo data: refunded so Transactions shows one.'
        mode                 = 'FULL'
        amountCentavos       = $null
        lines                = @()
        managerOverrideToken = $null
    } | ConvertTo-Json -Compress
    $refunded = Invoke-SeedCall -Method 'POST' -Url "$BaseUrl/api/staff/v1/orders/$orderId/refunds" `
        -Headers $AuthHeaders -Json $body
    Write-Host ("Refund           : {0}" -f $(if ($refunded.Ok) { 'one paid order refunded in full' } else { "skipped (HTTP $($refunded.Status))" }))
}

function Read-DemoRegister {
    param([string]$BaseUrl, [hashtable]$AuthHeaders, [string]$ShiftId)
    if (-not $ShiftId) {
        Write-Host "X-read           : no open shift; skipped"
        return
    }
    # An X-read stores nothing, so re-running it is free and needs no request key.
    $read = Invoke-SeedCall -Method 'POST' -Url "$BaseUrl/api/staff/v1/shifts/$ShiftId/x-reads" `
        -Headers $AuthHeaders -Json '{}'
    Write-Host ("X-read           : {0}" -f $(if ($read.Ok) { 'taken' } else { "skipped (HTTP $($read.Status))" }))
}

function Close-DemoBusinessDay {
    <#
      Opt-in and deliberately separate from -WithActivity. A Z-read locks its business date, so a shift can no
      longer be opened for that date: running it in the same pass would make the next -WithActivity run of the
      same day fail at its first step. Run it once, when seeding for the day is finished; the demo then shows a
      closed day in Z-reads and the next day's run opens a fresh drawer.
    #>
    param([string]$BaseUrl, [hashtable]$AuthHeaders, [hashtable]$Seed, [string]$ShiftId)
    if (-not $ShiftId) {
        Write-Host "Day close        : no open shift; skipped"
        return
    }
    $closeBody = [ordered]@{
        clientRequestId = (New-DemoSeedUuid -Slug $Seed.Slug -Kind 'shift-close')
        countedCentavos = 200000
        note            = 'Demo data: blind count entered by the seed.'
    } | ConvertTo-Json -Compress
    $closed = Invoke-SeedCall -Method 'POST' -Url "$BaseUrl/api/staff/v1/shifts/$ShiftId/close" `
        -Headers $AuthHeaders -Json $closeBody
    if (-not $closed.Ok) {
        Write-Host ("Day close        : shift not closed (HTTP {0}); skipped" -f $closed.Status)
        return
    }
    $zBody = [ordered]@{
        clientRequestId = (New-DemoSeedUuid -Slug $Seed.Slug -Kind 'z-read')
        businessDate    = $null
    } | ConvertTo-Json -Compress
    $zRead = Invoke-SeedCall -Method 'POST' -Url "$BaseUrl/api/staff/v1/z-reads" -Headers $AuthHeaders -Json $zBody
    Write-Host ("Day close        : shift closed, Z-read {0}" -f $(if ($zRead.Ok) { 'taken' } else { "skipped (HTTP $($zRead.Status))" }))
}

function Invoke-SeedActivity {
    param([string]$BaseUrl, [hashtable]$AuthHeaders, [hashtable]$Seed, $FirstTable, [switch]$CloseBusinessDay)
    Assert-DemoTenant -BaseUrl $BaseUrl -AuthHeaders $AuthHeaders -Seed $Seed
    $shiftId = Open-DemoShift -BaseUrl $BaseUrl -AuthHeaders $AuthHeaders -Seed $Seed
    $placed = Sync-DemoOrders -BaseUrl $BaseUrl -AuthHeaders $AuthHeaders -Seed $Seed -FirstTable $FirstTable
    Set-DemoPayments -BaseUrl $BaseUrl -AuthHeaders $AuthHeaders -Seed $Seed -Placed $placed
    Move-DemoKitchen -BaseUrl $BaseUrl -AuthHeaders $AuthHeaders -Placed $placed
    Stop-DemoOrder -BaseUrl $BaseUrl -AuthHeaders $AuthHeaders -Seed $Seed -Placed $placed
    Request-DemoRefund -BaseUrl $BaseUrl -AuthHeaders $AuthHeaders -Seed $Seed -Placed $placed
    Read-DemoRegister -BaseUrl $BaseUrl -AuthHeaders $AuthHeaders -ShiftId $shiftId
    if ($CloseBusinessDay) {
        Close-DemoBusinessDay -BaseUrl $BaseUrl -AuthHeaders $AuthHeaders -Seed $Seed -ShiftId $shiftId
    }
}

function Invoke-SeedMain {
    param([hashtable]$Seed, [securestring]$OperatorKey, [securestring]$AdminPassword,
        [securestring]$VisitorPassword, [securestring]$CashierPassword, [securestring]$KitchenPassword)

    $baseUrl = Resolve-ApiBaseUrl -Url $Seed.ApiBaseUrl -AllowLoopback $Seed.AllowLoopbackHttp
    Write-Host "Target API       : $baseUrl"
    Write-Host "Idempotency key  : $($Seed.IdempotencyKey)"

    $restaurant = Invoke-SeedProvision -BaseUrl $baseUrl -OperatorKey $OperatorKey -Password $AdminPassword -Seed $Seed
    if ($restaurant) {
        Write-Host ("Restaurant '{0}' ready. id={1} admin={2}" -f $restaurant.slug, $restaurant.id, $restaurant.admin.email)
    }

    $session = Get-SeedStaffSession -BaseUrl $baseUrl -Password $AdminPassword -Seed $Seed
    $authHeaders = @{ Authorization = "Bearer $($session.accessToken)" }
    $restaurantId = $session.profile.restaurantId

    $categoryResult = Sync-Categories -BaseUrl $baseUrl -AuthHeaders $authHeaders
    Write-Host ("Categories       : {0} created, {1} updated" -f $categoryResult.Created, $categoryResult.Updated)

    # Replacing images rewrites menu photos a tenant already has, so it goes through the same guard the
    # activity stage uses: the signed-in restaurant must be the one that was asked for, by slug AND name.
    if ($Seed.ReplaceImages) {
        Assert-DemoTenant -BaseUrl $baseUrl -AuthHeaders $authHeaders -Seed $Seed
    }

    $productResult = Sync-Products -BaseUrl $baseUrl -AuthHeaders $authHeaders -CategoryIds $categoryResult.Ids `
        -AssetsPath $Seed.AssetsPath -ReplaceImages:$Seed.ReplaceImages
    Write-Host ("Products         : {0} created, {1} updated ({2} images uploaded, {3} replaced)" -f `
            $productResult.Created, $productResult.Updated, $productResult.Uploaded, $productResult.Replaced)

    $tableResult = Sync-Tables -BaseUrl $baseUrl -AuthHeaders $authHeaders
    Write-Host ("Tables           : {0} created" -f $tableResult.Created)

    $promotionResult = Sync-Promotions -BaseUrl $baseUrl -AuthHeaders $authHeaders
    Write-Host ("Promotions       : {0} published" -f $promotionResult.Created)

    # The read-only accounts the public demo chooser signs visitors in as, one per choice. They need the
    # operator key, so the Playwright seeder - which deliberately has none - cannot create them; this step is
    # this script's alone. Each account is independent: a run that was given only one password creates only
    # that one, which is why an existing deployment's run is unchanged.
    $visitor = $null
    $cashier = $null
    $kitchen = $null
    if ($VisitorPassword -and $VisitorPassword.Length -gt 0) {
        Assert-DemoTenant -BaseUrl $baseUrl -AuthHeaders $authHeaders -Seed $Seed
        $visitor = Set-DemoVisitor -BaseUrl $baseUrl -OperatorKey $OperatorKey -VisitorPassword $VisitorPassword `
            -RestaurantId $restaurantId -Email $Seed.VisitorEmail -DisplayName $Seed.VisitorDisplayName -Experience 'FULL'
        Write-Host ("Demo visitor     : {0} roles={1}" -f $visitor.email, ($visitor.roles -join ','))
    } else {
        Write-Host 'Demo visitor     : skipped (no -VisitorPassword and no QUICKDISH_DEMO_VISITOR_PASSWORD)'
    }
    if ($CashierPassword -and $CashierPassword.Length -gt 0) {
        Assert-DemoTenant -BaseUrl $baseUrl -AuthHeaders $authHeaders -Seed $Seed
        $cashier = Set-DemoVisitor -BaseUrl $baseUrl -OperatorKey $OperatorKey -VisitorPassword $CashierPassword `
            -RestaurantId $restaurantId -Email $Seed.CashierEmail -DisplayName $Seed.CashierDisplayName -Experience 'CASHIER'
        Write-Host ("Demo cashier     : {0} roles={1}" -f $cashier.email, ($cashier.roles -join ','))
    } else {
        Write-Host 'Demo cashier     : skipped (no -CashierPassword and no QUICKDISH_DEMO_CASHIER_PASSWORD)'
    }
    if ($KitchenPassword -and $KitchenPassword.Length -gt 0) {
        Assert-DemoTenant -BaseUrl $baseUrl -AuthHeaders $authHeaders -Seed $Seed
        $kitchen = Set-DemoVisitor -BaseUrl $baseUrl -OperatorKey $OperatorKey -VisitorPassword $KitchenPassword `
            -RestaurantId $restaurantId -Email $Seed.KitchenEmail -DisplayName $Seed.KitchenDisplayName -Experience 'KITCHEN'
        Write-Host ("Demo kitchen     : {0} roles={1}" -f $kitchen.email, ($kitchen.roles -join ','))
    } else {
        Write-Host 'Demo kitchen     : skipped (no -KitchenPassword and no QUICKDISH_DEMO_KITCHEN_PASSWORD)'
    }

    if ($Seed.WithActivity) {
        Write-Host ''
        Write-Host '--- Activity stage (orders, cash, kitchen, cancellation, refund, X-read) ---'
        Invoke-SeedActivity -BaseUrl $baseUrl -AuthHeaders $authHeaders -Seed $Seed `
            -FirstTable $tableResult.FirstTable -CloseBusinessDay:$Seed.CloseBusinessDay
    }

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
    if ($visitor) {
        Write-Host ("Demo visitor     : {0} (read-only; the Admin dashboard choice signs in as this account)" -f $visitor.email)
    }
    if ($cashier) {
        Write-Host ("Demo cashier     : {0} (read-only; the Cashier terminal choice signs in as this account)" -f $cashier.email)
    }
    if ($kitchen) {
        Write-Host ("Demo kitchen     : {0} (read-only; the Kitchen display choice signs in as this account)" -f $kitchen.email)
    }
    Write-Host ("Customer app     : {0}" -f $Seed.CustomerBaseUrl)
    if ($orderingUrl) {
        Write-Host ("QR ordering link : {0}  ({1})" -f $orderingUrl, $qrTableLabel)
    }
    Write-Host ("Catalog          : {0} categories, {1} products, {2} tables, {3} promotions" -f `
            $script:DemoCategories.Count, $script:DemoProducts.Count, $script:DemoTables.Count, $script:DemoPromotions.Count)
}

$operatorKeySecret = Resolve-SeedSecret -Provided $seedOperatorKey -EnvName 'QUICKDISH_OPERATOR_KEY' -Prompt 'Operator key'
$adminPasswordSecret = Resolve-SeedSecret -Provided $seedAdminPassword -EnvName 'QUICKDISH_DEMO_ADMIN_PASSWORD' -Prompt 'Admin password (12-128 characters)' -Confirm

# None of the three demo-account passwords is prompted for: each is optional, and an unattended run that has
# not been given one should seed the catalog and the activity and say that account was skipped, rather than
# block on a prompt. Note the names: QUICKDISH_DEMO_VISITOR_PASSWORD, QUICKDISH_DEMO_CASHIER_PASSWORD and
# QUICKDISH_DEMO_KITCHEN_PASSWORD belong to the three public demo accounts, and all three are different
# secrets from QUICKDISH_DEMO_ADMIN_PASSWORD, which belongs to the demo administrator this script signs in as.
function Resolve-OptionalSecret {
    param([securestring]$Provided, [string]$EnvName)
    if ($Provided -and $Provided.Length -gt 0) { return $Provided }
    $fromEnv = [Environment]::GetEnvironmentVariable($EnvName)
    if ([string]::IsNullOrWhiteSpace($fromEnv)) { return $null }
    return (ConvertTo-SecureString $fromEnv -AsPlainText -Force)
}

$visitorPasswordSecret = Resolve-OptionalSecret -Provided $seedVisitorPassword -EnvName 'QUICKDISH_DEMO_VISITOR_PASSWORD'
$cashierPasswordSecret = Resolve-OptionalSecret -Provided $seedCashierPassword -EnvName 'QUICKDISH_DEMO_CASHIER_PASSWORD'
$kitchenPasswordSecret = Resolve-OptionalSecret -Provided $seedKitchenPassword -EnvName 'QUICKDISH_DEMO_KITCHEN_PASSWORD'

Invoke-SeedMain -Seed $seed -OperatorKey $operatorKeySecret -AdminPassword $adminPasswordSecret `
    -VisitorPassword $visitorPasswordSecret -CashierPassword $cashierPasswordSecret `
    -KitchenPassword $kitchenPasswordSecret
