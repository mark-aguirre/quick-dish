# Test the order flow from a phone

## Overview
Run QuickDish's deterministic HTTPS order flow from a phone. Tailscale Serve is the recommended path because it provides browser-trusted HTTPS without opening a Windows Public-profile firewall port. A same-Wi-Fi Caddy setup remains available as a fallback.

## Prerequisites
- Docker Desktop and Node.js 24 are running on the laptop.
- The repository `.env` contains the secrets required by the E2E profile.
- For the recommended path, the laptop and phone are connected to the same private tailnet.
- For the LAN fallback, the laptop and phone are on the same trusted Wi-Fi network and you are authorized to install a development CA on the phone.

## Configuration

| Setting | Default | Description |
|---|---:|---|
| Tailscale customer port | `13000` | Loopback-only Docker port proxied by Tailscale Serve. |
| `--no-build` | Off | Reuse existing Compose images. Do not use after application changes. |
| LAN HTTPS port | `8443` | Caddy port used by the same-Wi-Fi fallback. |
| LAN CA certificate | `.data/mobile-e2e/caddy-root.crt` | Development root CA exported only by the LAN launcher. |

## Steps

### 1. Start the recommended Tailscale environment

Confirm that Tailscale is connected on both devices, then run from the repository root:

```powershell
node scripts/start-tailscale-e2e.mjs
```

The launcher:

1. Reads the laptop's `*.ts.net` device name.
2. Builds and starts the E2E Compose profile.
3. Publishes the customer container only on `127.0.0.1:13000`.
4. Configures Tailscale Serve to provide tailnet-only HTTPS on port `443`.
5. Sets table, payment, and return URLs to the same Tailscale origin.

### 2. Test the order flow

1. Open the **Customer URL** printed by the launcher on the phone.
2. Open or scan a seeded table URL under `/t/<scene>`.
3. Add dishes and continue to checkout.
4. Complete the deterministic payment on `/test-payments/<session>`.
5. Verify that the return page shows the paid order and tracks its status.

No development certificate is needed for the Tailscale URL.

### 3. Clean up Tailscale Serve

Remove the private proxy when testing is finished:

```powershell
tailscale serve --https=443 off
```

Stop QuickDish separately when needed:

```powershell
docker compose --profile e2e down
```

Add `--volumes` only when you intend to erase all local E2E data.

## Same-Wi-Fi fallback

Use this only when Tailscale is unavailable and the host firewall permits local devices to reach Caddy.

1. Run `node scripts/start-mobile-e2e.mjs`.
2. If address detection is ambiguous, rerun with `--address <Wi-Fi-IPv4-address>`.
3. Transfer `.data/mobile-e2e/caddy-root.crt` to the phone over a trusted channel.
4. Compare its SHA-256 fingerprint with the launcher output.
5. Install the certificate as a trusted CA. On iPhone or iPad, also enable it under **Settings > General > About > Certificate Trust Settings**.
6. Open the printed `https://order.<private-address>.nip.io:8443` URL.
7. Remove the development CA from the phone after testing.

## Validation

| Check | Expected result |
|---|---|
| Tailscale Serve | `tailscale serve status` shows HTTPS forwarding to `http://127.0.0.1:13000`. |
| Customer endpoint | The printed `https://<device>.<tailnet>.ts.net` URL returns HTTP `200`. |
| Docker exposure | Customer port `13000` is bound to `127.0.0.1`, not `0.0.0.0`. |
| Checkout | Fake checkout and payment return remain on the same trusted HTTPS origin. |
| Acceptance journey | Cart, fake payment, kitchen progression, and final customer status complete successfully. |

## Troubleshooting

### Tailscale is not connected

1. Open Tailscale on both devices.
2. Confirm that both devices are signed into the same tailnet.
3. Rerun `node scripts/start-tailscale-e2e.mjs`.

### The Tailscale URL does not open

1. Run `tailscale serve status` on the laptop.
2. Confirm that the phone still shows Tailscale as connected.
3. Confirm that `http://127.0.0.1:13000` opens on the laptop.
4. Rerun the launcher without `--no-build`.

### Checkout is rejected after using `--no-build`

Rebuild so the customer image includes the Tailscale checkout policy:

```powershell
node scripts/start-tailscale-e2e.mjs
```

### The LAN fallback cannot connect

1. Confirm that both devices use the same non-guest Wi-Fi network.
2. Confirm that the laptop's IP address has not changed.
3. Check Windows Firewall and router client-isolation policies.
4. Prefer Tailscale Serve if endpoint security prevents LAN ingress.

### The LAN certificate is untrusted

1. Confirm that the installed certificate is `caddy-root.crt`, not a site certificate.
2. Compare the fingerprint with the launcher output.
3. On iPhone or iPad, enable full trust separately.
4. Close and reopen the browser.

## Known limitations

- Tailscale Serve is reachable by authorized devices in the same tailnet until it is reset.
- The same-Wi-Fi fallback requires private-address DNS, local firewall access, and a trusted development CA.
- Both paths are only for the `local-e2e` profile. Never expose its test routes to the public internet.

## References

- [Tailscale Serve command](https://tailscale.com/kb/1242/tailscale-serve)
- [Docker Desktop networking](https://docs.docker.com/desktop/features/networking/)
- [nip.io embedded-IP DNS](https://nip.io/)
- [Caddy local HTTPS](https://caddyserver.com/docs/automatic-https#local-https)
- [Local development](local-development.md)
