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

### Review fix iteration 1

Status: Important finding fixed and verified; awaiting independent re-review
Task base: `1d3588f` (preserved)
Finding addressed:
- Published target, schedule, and code rows can no longer be reparented away from a published revision or into one. The code exception remains limited to same-owner `active`/`updated_at` changes.
Commits:
- `cb4d83f` — `fix(promotions): preserve published child ownership`
Verification:
- RED: focused command failed with 3 expected assertion failures after collision-free fixtures demonstrated allowed target, schedule, and code reparenting.
- GREEN: `services/api/mvnw.cmd -f services/api/pom.xml '-Dtest=PromotionPersistenceIT,ModuleBoundaryTest' test` — 15 passed, 0 failed, 0 errors, 0 skipped; Flyway applied V16 then V17 on fresh PostgreSQL 17.
- Full suite first run: `services/api/mvnw.cmd -f services/api/pom.xml verify` — 911 tests completed and `KitchenSseIT.seed` errored after its Testcontainers PostgreSQL port refused a connection.
- Full suite permitted rerun: same command — PASS, 912 tests, 0 failures, 0 errors, 0 skipped, JAR packaged successfully.
- `git diff --check` — PASS.
Rulings: None.
Risks: Independent re-review is still required. The successful full suite retained shutdown-time Testcontainers connection-refused and Surefire forced-exit warnings after reporting all tests green.
