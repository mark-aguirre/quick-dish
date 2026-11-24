<#
.SYNOPSIS
    Self-contained tests for scripts/provision-restaurant.ps1 (no Pester needed; Windows PowerShell 5.1 and 7).
.DESCRIPTION
    Starts throwaway loopback HTTP servers and proves that Invoke-QuickDishApi never follows a redirect, so the
    operator key, idempotency key and request body are never resent to a redirect target, and that the
    explicitly gated loopback HTTP development mode still works. Exits non-zero when any check fails.
.EXAMPLE
    powershell -NoProfile -File scripts/provision-restaurant.tests.ps1
#>
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading;

public sealed class RawHttpFixture : IDisposable
{
    private readonly TcpListener listener;
    private readonly Thread thread;
    private readonly int status;
    private readonly string reason;
    private readonly string location;
    private readonly string body;
    private readonly List<string> requests = new List<string>();
    private int connections;

    public RawHttpFixture(int status, string reason, string location, string body)
    {
        this.status = status;
        this.reason = reason;
        this.location = location;
        this.body = body;
        listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        thread = new Thread(Loop);
        thread.IsBackground = true;
        thread.Start();
    }

    public int Port { get { return ((IPEndPoint)listener.LocalEndpoint).Port; } }
    public int Connections { get { return Thread.VolatileRead(ref connections); } }
    public string[] Requests { get { lock (requests) { return requests.ToArray(); } } }

    private void Loop()
    {
        while (true)
        {
            TcpClient client;
            try { client = listener.AcceptTcpClient(); }
            catch (Exception) { return; }
            Interlocked.Increment(ref connections);
            try { Serve(client); }
            catch (Exception) { }
            finally { client.Close(); }
        }
    }

    private void Serve(TcpClient client)
    {
        client.ReceiveTimeout = 5000;
        Stream stream = client.GetStream();
        MemoryStream received = new MemoryStream();
        byte[] buffer = new byte[4096];
        int headerEnd = -1;
        int contentLength = 0;
        while (true)
        {
            int read = stream.Read(buffer, 0, buffer.Length);
            if (read <= 0) { break; }
            received.Write(buffer, 0, read);
            string text = Encoding.UTF8.GetString(received.ToArray());
            if (headerEnd < 0)
            {
                headerEnd = text.IndexOf("\r\n\r\n", StringComparison.Ordinal);
                if (headerEnd >= 0)
                {
                    foreach (string line in text.Substring(0, headerEnd).Split(new string[] { "\r\n" }, StringSplitOptions.None))
                    {
                        if (line.StartsWith("Content-Length:", StringComparison.OrdinalIgnoreCase))
                        {
                            contentLength = int.Parse(line.Substring(15).Trim());
                        }
                    }
                }
            }
            if (headerEnd >= 0 && Encoding.UTF8.GetByteCount(text.Substring(headerEnd + 4)) >= contentLength) { break; }
        }
        lock (requests) { requests.Add(Encoding.UTF8.GetString(received.ToArray())); }
        byte[] payload = Encoding.UTF8.GetBytes(body);
        StringBuilder head = new StringBuilder();
        head.Append("HTTP/1.1 ").Append(status).Append(' ').Append(reason).Append("\r\n");
        if (!string.IsNullOrEmpty(location)) { head.Append("Location: ").Append(location).Append("\r\n"); }
        head.Append("Content-Type: application/json\r\nContent-Length: ").Append(payload.Length).Append("\r\nConnection: close\r\n\r\n");
        byte[] headBytes = Encoding.ASCII.GetBytes(head.ToString());
        stream.Write(headBytes, 0, headBytes.Length);
        stream.Write(payload, 0, payload.Length);
        stream.Flush();
    }

    public void Dispose()
    {
        try { listener.Stop(); } catch (Exception) { }
    }
}
'@

$script:failures = New-Object System.Collections.Generic.List[string]
$script:checks = 0
function Assert-That {
    param([bool]$Condition, [string]$Message)
    $script:checks++
    if (-not $Condition) {
        $script:failures.Add($Message)
        Write-Host "  FAIL: $Message" -ForegroundColor Red
    }
}

$helper = Join-Path $PSScriptRoot 'provision-restaurant.ps1'
# Dot-sourcing only defines the functions; the interactive flow is skipped.
. $helper -ApiBaseUrl 'https://api.example.test'

$operatorKey = 'op-key-SECRET-0123456789abcdef0123456789'
$idempotencyKey = 'idem-SECRET-key-0001'
$password = 'pw-SECRET-correct horse battery'
$headers = @{ 'X-Operator-Key' = $operatorKey; 'Idempotency-Key' = $idempotencyKey }
$json = '{"password":"' + $password + '"}'

function Invoke-RedirectCase {
    param([int]$Status, [string]$Reason)
    Write-Host "Redirect $Status is refused and never followed"
    $target = New-Object RawHttpFixture 200, 'OK', '', '{"leaked":true}'
    $redirector = $null
    try {
        $location = "http://127.0.0.1:$($target.Port)/stolen"
        $redirector = New-Object RawHttpFixture $Status, $Reason, $location, '{}'
        $thrown = $null
        try {
            Invoke-QuickDishApi -Method 'POST' -Url "http://127.0.0.1:$($redirector.Port)/api/internal/v1/restaurants" `
                -Headers $headers -Json $json | Out-Null
        } catch {
            $thrown = $_
        }
        Assert-That ($null -ne $thrown) "HTTP $Status must raise an error"
        Assert-That ($redirector.Connections -eq 1) "HTTP ${Status}: the original endpoint is contacted exactly once"
        Assert-That ($target.Connections -eq 0) "HTTP ${Status}: the redirect target receives no connection (got $($target.Connections))"
        Assert-That ($target.Requests.Count -eq 0) "HTTP ${Status}: the redirect target receives no request"
        foreach ($secret in $operatorKey, $idempotencyKey, $password) {
            Assert-That (-not (($target.Requests -join "`n").Contains($secret))) "HTTP ${Status}: no secret reaches the redirect target"
        }
        if ($thrown) {
            $message = [string]$thrown.Exception.Message
            Assert-That ($message -match "HTTP $Status") "HTTP ${Status}: error names the status ('$message')"
            Assert-That ($message -match 'redirect') "HTTP ${Status}: error says the redirect was refused ('$message')"
            foreach ($secret in $operatorKey, $idempotencyKey, $password, $location) {
                Assert-That (-not $message.Contains($secret)) "HTTP ${Status}: error does not echo a secret or the redirect target"
            }
        }
    } finally {
        if ($redirector) { $redirector.Dispose() }
        $target.Dispose()
    }
}

Invoke-RedirectCase -Status 301 -Reason 'Moved Permanently'
Invoke-RedirectCase -Status 302 -Reason 'Found'
Invoke-RedirectCase -Status 303 -Reason 'See Other'
Invoke-RedirectCase -Status 307 -Reason 'Temporary Redirect'
Invoke-RedirectCase -Status 308 -Reason 'Permanent Redirect'

Write-Host 'Loopback HTTP development mode still reaches a non-redirecting endpoint'
$ok = New-Object RawHttpFixture 201, 'Created', '', '{"id":"11111111-1111-1111-1111-111111111111","slug":"casa"}'
try {
    $result = Invoke-QuickDishApi -Method 'POST' -Url "http://127.0.0.1:$($ok.Port)/api/internal/v1/restaurants" `
        -Headers $headers -Json $json
    Assert-That ($result.slug -eq 'casa') 'a 201 response is parsed and returned'
    Assert-That ($ok.Requests.Count -eq 1) 'the endpoint receives exactly one request'
    $received = $ok.Requests -join "`n"
    Assert-That ($received -match '(?im)^X-Operator-Key: ' + [regex]::Escape($operatorKey)) 'the operator key header is sent to the endpoint'
    Assert-That ($received -match '(?im)^Idempotency-Key: ' + [regex]::Escape($idempotencyKey)) 'the idempotency key header is sent to the endpoint'
    Assert-That ($received.Contains($password)) 'the body is sent to the endpoint'
} finally {
    $ok.Dispose()
}

Write-Host 'A problem+json error is still summarised without echoing secrets'
$bad = New-Object RawHttpFixture 409, 'Conflict', '', '{"detail":"Slug is taken","requestId":"req-1"}'
try {
    $thrown = $null
    try {
        Invoke-QuickDishApi -Method 'POST' -Url "http://127.0.0.1:$($bad.Port)/x" -Headers $headers -Json $json | Out-Null
    } catch { $thrown = $_ }
    Assert-That ($null -ne $thrown) 'HTTP 409 raises an error'
    if ($thrown) {
        $message = [string]$thrown.Exception.Message
        Assert-That ($message -match 'HTTP 409' -and $message -match 'Slug is taken' -and $message -match 'req-1') "409 summary keeps status, detail and requestId ('$message')"
        Assert-That (-not $message.Contains($operatorKey) -and -not $message.Contains($password)) '409 summary does not echo secrets'
    }
} finally {
    $bad.Dispose()
}

Write-Host 'Resolve-ApiBaseUrl gating is unchanged'
Assert-That ((Resolve-ApiBaseUrl -Url 'https://api.example.test/ignored' -AllowLoopback $false) -eq 'https://api.example.test') 'https is accepted'
Assert-That ((Resolve-ApiBaseUrl -Url 'http://127.0.0.1:8080' -AllowLoopback $true 3>$null) -eq 'http://127.0.0.1:8080') 'loopback http is accepted with the switch'
foreach ($case in @(
        @{ Url = 'http://127.0.0.1:8080'; Loopback = $false; Why = 'loopback http without the switch' },
        @{ Url = 'http://api.example.test'; Loopback = $true; Why = 'non-loopback http even with the switch' },
        @{ Url = 'ftp://127.0.0.1'; Loopback = $true; Why = 'other schemes' })) {
    $refused = $false
    try { Resolve-ApiBaseUrl -Url $case.Url -AllowLoopback $case.Loopback | Out-Null } catch { $refused = $true }
    Assert-That $refused "refuses $($case.Why)"
}

Write-Host ''
if ($script:failures.Count -gt 0) {
    Write-Host "$($script:failures.Count) of $($script:checks) checks FAILED" -ForegroundColor Red
    exit 1
}
Write-Host "All $($script:checks) checks passed" -ForegroundColor Green
exit 0
