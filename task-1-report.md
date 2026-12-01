# Task 1 report

Plan: `docs/superpowers/plans/2026-11-30-merchant-promotions-v1.md`
Task: Persist versioned promotion definitions
Task base: `1d3588f`

## Status

Implementation and the requested review fix are complete. Focused and full API verification pass. Ready for independent Task 1 re-review.

## Verification

### Initial implementation

- RED: `services/api/mvnw.cmd -f services/api/pom.xml '-Dtest=PromotionPersistenceIT,ModuleBoundaryTest' test`
  - Result: failed as expected. `PromotionPersistenceIT` reported 1 failure and 5 errors because `promotions` did not exist; all 6 `ModuleBoundaryTest` checks passed.
  - PowerShell requires quoting the comma-containing `-Dtest` value; the first unquoted invocation stopped at the shell parser and did not run Maven.
- GREEN: `services/api/mvnw.cmd -f services/api/pom.xml '-Dtest=PromotionPersistenceIT,ModuleBoundaryTest' test`
  - Result: PASS. 12 tests, 0 failures, 0 errors, 0 skipped.
  - Flyway validated 17 migrations and applied V16 followed by V17 to a fresh PostgreSQL 17 database.

### Review fix: published child reparenting

- Finding: target, schedule, and code rows could move from a published revision to a draft revision because the triggers checked only the destination owner during an update.
- Test correction: the first reparenting fixtures collided with destination uniqueness constraints and passed for the wrong reason. The fixtures were corrected to avoid those collisions before accepting RED evidence.
- RED: `services/api/mvnw.cmd -f services/api/pom.xml '-Dtest=PromotionPersistenceIT,ModuleBoundaryTest' test`
  - Result: failed as expected with 3 assertion failures: `targetCannotBeReparentedFromOrIntoPublishedRevision`, `scheduleCannotBeReparentedFromOrIntoPublishedRevision`, and `codeCannotBeReparentedFromOrIntoPublishedRevision` observed allowed reparenting.
- GREEN: same focused command.
  - Result: PASS. 15 tests, 0 failures, 0 errors, 0 skipped.
  - Flyway applied the full V1-V17 chain to fresh PostgreSQL 17, including V16 then V17.
- Full API verification: `services/api/mvnw.cmd -f services/api/pom.xml verify`
  - First result: FAIL after 912 tests with one `KitchenSseIT.seed` JDBC connection error when its Testcontainers PostgreSQL port refused the connection. No assertion failures occurred.
  - Permitted rerun result: PASS. 912 tests, 0 failures, 0 errors, 0 skipped; JAR packaging completed with `BUILD SUCCESS`.
- Diff hygiene: `git diff --check`
  - Result: PASS.

## Commits

- `eb52b5e` — `feat(promotions): persist versioned campaign definitions`
- `cb4d83f` — `fix(promotions): preserve published child ownership`

## Rulings

None.

## Risks

- Independent re-review remains required before Task 1 can pass its review gate.
- The first full API verification encountered a transient Testcontainers connection refusal. The complete rerun passed all 912 tests, but the test JVM still logged shutdown-time connection-refused and forced-exit warnings after the successful test result.
