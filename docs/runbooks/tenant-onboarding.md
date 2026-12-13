# Tenant onboarding and credential rotation

## Controlled production maintenance access
The operator API stays disabled unless `QUICKDISH_OPERATOR_KEY` is set, and public Caddy never routes `/api/internal/**`. Enable it only for a provisioning or rotation window:

1. Generate a new 32+ character operator key in the deployment secret store. Do not put the value in a command, Compose file, or shell history. Make the secret available to Compose as `QUICKDISH_OPERATOR_KEY`.
2. Recreate only the private API, then verify that the key reached the container without printing it:
   ```sh
   docker compose --profile production up -d --no-deps --force-recreate api
   docker compose exec -T api sh -c 'test -n "$QUICKDISH_OPERATOR_KEY"'
   ```
3. On the deployment host, start a temporary proxy bound only to loopback. It joins the private Compose network but does not change public Caddy:
   ```sh
   docker run --detach --rm --name quickdish-operator-loopback \
     --network quickdish_default --publish 127.0.0.1:18080:18080 \
     quickdish-caddy caddy reverse-proxy --from :18080 --to http://api:8080
   ```
4. Run the provisioning helper on that host. It prompts securely for the same operator key:
   ```powershell
   pwsh ./scripts/provision-restaurant.ps1 `
     -ApiBaseUrl http://127.0.0.1:18080 -AllowLoopbackHttp
   ```
   For remote operation, first create an SSH local forward to the deployment host's `127.0.0.1:18080`; never bind the maintenance proxy to a non-loopback address.
5. Verify the helper reports the intended restaurant or credential update. Also verify `https://api.<domain>/api/internal/v1/restaurants` still returns 404 through public Caddy.
6. Stop the proxy, remove `QUICKDISH_OPERATOR_KEY` from the deployment secret source, recreate the API, and verify the key is absent. This disables the internal endpoints again:
   ```sh
   docker stop quickdish-operator-loopback
   docker compose --profile production up -d --no-deps --force-recreate api
   docker compose exec -T api sh -c 'test -z "$QUICKDISH_OPERATOR_KEY"'
   ```

## Onboarding
1. Confirm the restaurant owns separate PayMongo test and live accounts and approved payment methods.
2. Open the controlled production maintenance path above and run `scripts/provision-restaurant.ps1` through its loopback endpoint. The script does not echo credentials and refuses cross-origin redirects.
3. Store TEST credentials first. Configure the PayMongo test webhook for `https://api.<domain>/api/webhooks/paymongo/test` and subscribe only to `checkout_session.payment.paid`.
4. Verify table QR, menu, test payment, webhook release, kitchen workflow, and tenant isolation.
5. Store LIVE credentials and configure `https://api.<domain>/api/webhooks/paymongo/live`. Switch `QUICKDISH_PAYMENT_ENVIRONMENT=LIVE` only during an approved deployment.
6. Hand the restaurant over. The owner adds their own team from the Staff screen: they invite a person by email and role, and that person sets their own password from the link. An operator never creates a second account for a restaurant and never types someone else's password, so provisioning stays the only path that creates a tenant. If an owner is locked out of their own console, send them a reset from the Staff screen of another administrator, or use the maintenance path above only when a restaurant has no active administrator left.

## Rotation
1. Create the replacement PayMongo key or webhook endpoint/secret.
2. Update encrypted credentials through the private operator API.
3. Send a signed test event and confirm inbox processing before disabling the old endpoint.
4. Rotate the QuickDish credential master key by adding a higher key version while retaining old keys for decryption. Re-encrypt before removing an old version.
5. Rotate JWT or staff-session keys in a maintenance window; either rotation signs users out.

Never paste PayMongo secrets into tickets, chat, command history, browser tools, or logs. Internal provisioning must not be reachable through Caddy.

## Related
To populate a demo restaurant with a browsable catalog (categories, products, tables with QR codes and promotions) through the same loopback path, see [seed-demo-data.md](seed-demo-data.md).
