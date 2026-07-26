# Task 1 Report: SQL Migration And Model Default

## Implemented

- Added `bootstrap/src/main/resources/sql/2026-07-25-agent-capability-centers.sql` with the exact incremental migration from the task brief:
  - `t_model_config.enabled`, defaulting to `0`.
  - `t_mcp_config`, `t_skill_package`, `t_agent_skill`, and `t_agent_mcp_config` tables.
- Added `enabled` to `ModelConfigDO` (`Integer`) and `ModelConfigVO` (`Boolean`).
- Added `ModelConfigService.enable(String)` and `getDefaultForUser(String)`.
- Implemented current-user default selection: enable clears enabled on all undeleted records owned by the current user, then enables the selected record.
- Implemented default lookup scoped to user, enabled records, and logical deletion.
- Exposed `enabled` through `listByUser()` and added `POST /model-configs/{id}/enable`.
- Added the specified service test class with `UserContext` cleanup.

## TDD Evidence

### RED

1. Created `infer-ai/src/test/java/com/hh/ai/model/service/impl/ModelConfigServiceImplTest.java` before production code.
2. Ran the specified command:

   ```powershell
   mvn -pl infer-ai -Dtest=ModelConfigServiceImplTest test
   ```

   Result: unable to start because `mvn` is not on `PATH`.
3. Retried with the installed Maven binary. Result: build failed before test compilation because `org.hh:framework:1.0-SNAPSHOT` is not installed.
4. Retried with the reactor (`-am`). Result: build failed before compilation because the only available Java runtime is 8 (and Java 11 is also installed), while the project requires Java 21.

### GREEN

Production implementation was added after the failing test. A green test run could not be performed because Java 21 is not available in this environment. The same Maven command remains blocked before compilation.

## Tests And Results

- `git diff --check`: passed (exit code 0).
- `mvn -pl infer-ai -Dtest=ModelConfigServiceImplTest test`: blocked; Maven unavailable on `PATH`.
- Explicit Maven invocation: blocked by missing installed `framework` dependency.
- Reactor Maven invocation: blocked by Java 8, while project compiler source/target are Java 21.

## Files Changed

- `bootstrap/src/main/resources/sql/2026-07-25-agent-capability-centers.sql`
- `infer-ai/src/main/java/com/hh/ai/model/dao/entity/ModelConfigDO.java`
- `infer-ai/src/main/java/com/hh/ai/model/controller/vo/ModelConfigVO.java`
- `infer-ai/src/main/java/com/hh/ai/model/service/ModelConfigService.java`
- `infer-ai/src/main/java/com/hh/ai/model/service/impl/ModelConfigServiceImpl.java`
- `bootstrap/src/main/java/com/hh/ai/model/controller/ModelConfigController.java`
- `infer-ai/src/test/java/com/hh/ai/model/service/impl/ModelConfigServiceImplTest.java`
- `.superpowers/sdd/2026-07-25-agent-capability-centers/task-1-report.md`

## Self-Review Findings

- Implementation matches the task brief’s required method signatures, SQL, controller mapping, ownership checks, and boolean VO mapping.
- Existing `t_agent.skill_path` and `t_agent.mcp_config` were not modified.
- No arbitrary filesystem browsing or AgentScope source modification was introduced.
- The brief’s supplied test has an internal mismatch: it asserts `verify(mapper, times(2)).update(any(), any())`, while the supplied `enable` implementation invokes `update(...)` once and `updateById(...)` once. The test was preserved verbatim as requested.

## Follow-up Fix

- Changed `ModelConfigServiceImplTest` to expect one bulk `update(...)` call, matching the implementation's single default-clearing update, followed by one `updateById(...)` call that enables the selected model with `enabled=1`.
- Verification command:

  ```powershell
  mvn -pl infer-ai -am -Dtest=ModelConfigServiceImplTest "-Dsurefire.failIfNoSpecifiedTests=false" test
  ```

- Result: passed. `ModelConfigServiceImplTest` ran 2 tests with 0 failures and 0 errors; the Maven reactor reported `BUILD SUCCESS`.

## Concerns

1. Java 21 is required to compile and run the tests, but only Java 8 and Java 11 are installed.
2. After Java 21 is available, the supplied test’s `times(2)` assertion is expected to fail against the prescribed implementation. It should be changed to `times(1)` unless the implementation contract is intentionally changed to issue a redundant second bulk update.
