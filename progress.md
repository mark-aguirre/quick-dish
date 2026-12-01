# Merchant Promotions V1 progress

Plan: `docs/superpowers/plans/2026-11-30-merchant-promotions-v1.md`
Branch base: `a384e67e7651d9e1e059dd31aec8e356f9b84ed8`

## Task 1: Persist versioned promotion definitions

Status: Implementation complete; focused verification passed; awaiting independent task review
Task base: `1d3588f`
Commits:
- `eb52b5e` — `feat(promotions): persist versioned campaign definitions`
Verification:
- RED: focused command failed because the promotion tables did not exist (1 failure, 5 errors in `PromotionPersistenceIT`; architecture checks passed).
- GREEN: `services/api/mvnw.cmd -f services/api/pom.xml '-Dtest=PromotionPersistenceIT,ModuleBoundaryTest' test` — 12 passed, 0 failed, 0 errors, 0 skipped.
- Flyway applied V16 then V17 successfully on fresh PostgreSQL 17.
Rulings: None
Risks: Independent Task 1 review gate pending; `.agents/tasks/merchant-promotions-v1/task-1-review.json` was absent at implementation start.
