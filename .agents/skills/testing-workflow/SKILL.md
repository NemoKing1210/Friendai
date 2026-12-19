---
name: testing-workflow
description: Use when writing or running tests in Friendai: batching edits and Gradle invocations, keeping tests honest (TDD, what a test must prove, reusable fakes), reading CI checks, and triaging red GameTest shards or CI runs.
---

# Testing workflow

`AGENTS.md` "Testing" holds the test-scope rules that always apply and the GameTest rules; this skill is the mechanics for batching the edit/run loop, keeping tests honest and triaging CI. The [`writing-gametests`](../writing-gametests/SKILL.md) skill covers GameTest arenas, chunks, `TaskTrace` and shards.

## Reading Gradle output

- Unit results: `build/test-results/test/*.xml` and `engine/build/test-results/test/*.xml` (one XML per class; sum `tests`/`failures`).
- GameTest results: console output — `========= N GAME TESTS COMPLETE` and `N required tests failed` (or `All N required tests passed`). Gradle may run `runGameTest` before `test`; if a GameTest fails, run `./gradlew test` separately for the unit count.
- Only one Gradle run per checkout at a time: parallel builds fight over the lock and the shared `run/` directory. The first build downloads Minecraft (minutes); later builds are fast.

## Batch the loop: write everything, run once

1. Write the whole slice first: logic, tests that pin it, language keys, call sites, the doc line.
2. Run the covering group and read failures before editing again. Broaden verification after the fixes are batched.
3. Fix all of them in one pass, then re-run. Do not restart the loop after each individual fix.
4. Treat compilation as part of the batch: write against the type system, not the compiler's first error message.
5. Format as part of the batch: one `spotlessApply -PspotlessFiles=<your files>` before the single test run, never after it.
6. **One Gradle invocation per batch of edits, not per edit.** Finish the edits, then run one `compileJava` (`compileGametestJava` when you touched GameTest sources). Read every error, fix them in one pass, and rerun once.
7. **One filtered test invocation per batch.** Pass each affected package as another `--tests` flag instead of starting a second run; run the full `test` or `check` at most once, at the end.
8. **One GameTest boot per batch**, after the fixture code is complete; tuning one constant per boot turns a minute of work into an hour. A full engine pass takes under a minute — the cost is the number of invocations, not a single run.

## Keep the tests honest while batching

- **A test that passes on the first run has proven nothing.** Write it against the current behavior when you can; otherwise change the one guarded line, watch the red, then restore it.
- **A failure that is not the one you are testing hides the truth.** A missing floor, an unregistered GameTest class, a throwing fixture — each makes a green run meaningless.
- **TDD, batched.** Write the test before the implementation, but do not run it alone after each edit. Reusable pure fakes live in `engine/src/testFixtures/java/dev/friendai/testutil`; root tests keep any adapter-local helpers beside their package under `src/test/java/dev/friendai/`. No mocking frameworks.
- **What a test must prove:** behavior, boundaries, state transitions, precedence, error paths — nothing else. Do not pin translation wording, assert that a helper was called, echo a fake's own input, or re-pin incidental defaults. A test that only proves the code still says what it says is deleted with the change it guards.
- **Reusable fakes:** `MockHttpServer`, `FakeGateway`, `FakeToolExecutor`, `ManualScheduler`, `GridCellView`, `RecordingSpeaker`.

## CI checks and red runs

- **The required checks are `CI gate` and `Commit lint gate`.** `CI gate` runs the unit suites, GameTest shards, `spotlessCheck`, packaging, `verifyGametestShards` and `Docs links`. Nothing merges on a red or pending gate.
- **The guides are checked too.** `Docs links` runs `scripts/check-docs.sh`; a broken relative link, a bad `#anchor`, a wrong table cell count or a Java package with no row in `architecture/PACKAGE_MAP.md` fails it. `Workflow lint` runs `shellcheck` over `scripts/*.sh`.
- **A red GameTest shard names its class.** Reproduce it with that class's glob described in `AGENTS.md` "Commands"; read the uploaded `build/gametest-shards/<class>.log` before changing code.
- **Nightly and unfiltered local runs cover cross-class interactions.** Inspect shared-world state and timing when a failure appears only there.
- **Triage before rerunning.** Fix what is yours and report what is not with evidence; never merge around a red gate.
