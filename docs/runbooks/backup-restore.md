# Backup and restore

## Daily encrypted backup
1. Put PostgreSQL in the provider's consistent snapshot mode or run `pg_dump --format=custom --no-owner` against a read-consistent point.
2. Snapshot the object bucket at the same release window and write a manifest of keys, sizes, and checksums.
3. Encrypt database, object, and manifest artifacts with the backup KMS key before upload. Keep KMS access separate from storage access.
4. Copy to a separate account/region with retention lock. Record timestamp, database LSN, object manifest checksum, image digest, and encryption key version.
5. Alert on missing backups, checksum mismatch, age over 26 hours, or retention-policy failure.

## Quarterly restore drill
1. Create an isolated network and fresh PostgreSQL/object storage. Never restore over production.
2. Decrypt and restore both artifacts from the same backup set.
3. Start the recorded application images with outbound PayMongo disabled.
4. Verify Flyway state, tenant row counts, catalog images/checksums, order/payment totals, status timelines, and tenant isolation.
5. Run read-only menu, admin list, kitchen snapshot, and order-status smoke checks.
6. Record recovery time, recovery point, missing/corrupt objects, evidence, and remediation owner. Destroy the isolated environment after approval.

Product-image cleanup is bounded. Monitor deletion jobs older than one hour and unattached uploads older than 24 hours. Refresh-token cleanup is also bounded; monitor rows eligible for deletion older than two hours.
