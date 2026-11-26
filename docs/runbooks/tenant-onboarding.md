# Tenant onboarding and credential rotation

## Onboarding
1. Confirm the restaurant owns separate PayMongo test and live accounts and approved payment methods.
2. Generate a 32+ character operator key and run `scripts/provision-restaurant.ps1` over HTTPS. The script does not echo credentials and refuses cross-origin redirects.
3. Store TEST credentials first. Configure the PayMongo test webhook for `https://api.<domain>/api/webhooks/paymongo/test` and subscribe only to `checkout_session.payment.paid`.
4. Verify table QR, menu, test payment, webhook release, kitchen workflow, and tenant isolation.
5. Store LIVE credentials and configure `https://api.<domain>/api/webhooks/paymongo/live`. Switch `QUICKDISH_PAYMENT_ENVIRONMENT=LIVE` only during an approved deployment.

## Rotation
1. Create the replacement PayMongo key or webhook endpoint/secret.
2. Update encrypted credentials through the private operator API.
3. Send a signed test event and confirm inbox processing before disabling the old endpoint.
4. Rotate the QuickDish credential master key by adding a higher key version while retaining old keys for decryption. Re-encrypt before removing an old version.
5. Rotate JWT or staff-session keys in a maintenance window; either rotation signs users out.

Never paste PayMongo secrets into tickets, chat, command history, browser tools, or logs. Internal provisioning must not be reachable through Caddy.
