# Kotlin indexing review follow-up

Review of `feature/kotlin-indexing` at `d858b7f` against `main`. Resolve R1–R3 before merging. R4 is a lower-priority protocol compatibility issue.

The original clean build passed 1,247 server tests, 30 worker tests, 34 packaged integration tests, Spotless, SpotBugs and the public Javadoc check. R1–R3 were reproduced against that build. R4 came from code inspection. Recheck each finding on the current branch and capture the failure in a regression test before changing the implementation.

## Regression results

Rechecked on `3335b37`. The first run of the regression tests had eight failures across all four findings. The focused reruns passed after the fixes.

| Finding | Evidence |
| --- | --- |
| R1 | `PackagedKotlinIT` reproduced the two apps sharing one component. Both now own separate main files and entrypoints. Calls through identical classes, matching Kotlin file facades called from Java and interfaces stay in the correct project in either input order, after restart and on reuse. A duplicate class within one module produces a partial result with an `identity-collision` diagnostic. All seven `JavaBaselineTest` fixtures passed unchanged. |
| R2 | `SnapshotPublicationTest` reproduced the manifest change after a marker failure. The manifest rename now commits publication. Tests cover interruption before and after that rename, reloading the previous graph and cleanup after a later success. |
| R3 | `SnapshotPublicationTest` reproduced a retired ID returning `First`. Both caches now follow complete and partial replacements while a running query retains its selected graph. `McpServerTest` verified that the error lists the retained ID. |
| R4 | Both escaped spellings previously returned the cancelled request's reply. `ToolCallsTest` passed queued and running cases. `PackagedKotlinIT` passed ordinary and both escaped wire spellings with the previous graph intact and the next request answered. |

A separate stdio check started two packaged JVMs with a disposable cache. The first server saw
the second server's complete replacement and rejected the retired ID. A later partial result was
selectable by ID while the complete result remained the default. After a forced marker failure,
a third JVM could still read both snapshots.

## R1 · High · Preserve Kotlin component ownership across projects

Investigate [KotlinComponents.java](../../src/main/java/dev/dominikbreu/archlens/extractor/KotlinComponents.java#L56). Global deduplication by qualified name can discard the second component while both main functions still receive entrypoint IDs based on the same component.

- [x] Create separate Gradle projects named `shop` and `billing`. Give each an empty `build.gradle.kts` and a default-package `src/main/kotlin/Main.kt` with a top-level `fun main()` that prints its project name.
- [x] Index both paths in one request with `force: true`. The reviewed build reported two apps, one component, two entrypoints and a complete index. One app had no components.
- [x] Check component ownership, entrypoint IDs and call targets in the persisted graph. Repeat with reversed project order, identical fully qualified classes and matching JVM file facades.
- [x] Disambiguate collisions using stable project or module identity throughout extraction, linking and graph projection. Preserve existing unambiguous IDs where possible. Report any unresolved collision in coverage and diagnostics.
- [x] Verify each app owns its own component and entrypoint, calls stay within the intended app, and results survive restart and index reuse. Check Java compatibility fixtures for unintended ID changes.

## R2 · High · Preserve the previous snapshot when activation fails

Investigate [ModelCache.publish](../../src/main/java/dev/dominikbreu/archlens/cache/ModelCache.java#L195) and [SnapshotStore.publish](../../src/main/java/dev/dominikbreu/archlens/cache/SnapshotStore.java#L134). The manifest changes and cleanup removes the previous graph before the active workspace marker is updated.

- [x] Extend `SnapshotPublicationTest` using an isolated temporary cache. Publish a complete snapshot and record its ID and contents.
- [x] Force a second publication to fail when replacing `active-workspace.txt`. Prefer failure injection. The original reproduction moved the marker aside and created a directory at its path in the temporary cache.
- [x] Confirm the reviewed behavior. The error says previous results are unchanged, but the original GraphSON file is gone and the manifest names the replacement.
- [x] Define when publication becomes final. Coordinate manifest and marker updates, preserve the old graph until activation succeeds, and handle interruption between writes. Ensure error messages reflect the committed state.
- [x] Verify the previous snapshot remains queryable by ID and by default after failed activation, both in memory and after restart. Restore the marker fixture first if needed. Verify a later successful publication cleans up obsolete files.

## R3 · Medium · Refresh cached graphs when another server publishes

Investigate [ModelCache.graph](../../src/main/java/dev/dominikbreu/archlens/cache/ModelCache.java#L242) and [ModelCache.inWorkspace](../../src/main/java/dev/dominikbreu/archlens/cache/ModelCache.java#L293). See the [snapshot selection contract](../TOOLS.md#L19).

- [x] Create two independent `ModelCache` instances sharing a temporary directory. Have A publish and read a complete snapshot containing `First`. Have B publish a complete replacement containing `Second` for the same workspace.
- [x] Confirm A lists only the new ID but still accepts the old ID and returns `First` by default on the reviewed build.
- [x] Validate both cached graph locations against the current manifest before reuse. Refresh changed defaults, reject retired IDs and keep an individual query bound to a consistent graph.
- [x] Verify A returns `Second` by default and rejects the retired ID with the retained IDs in the MCP error. Cover explicit workspace selection and the secondary cache.
- [x] Repeat with a partial replacement. The last complete snapshot must remain the default and the retained partial snapshot must be accessible by ID.

## R4 · Low · Track cancellation for escaped JSON method names

Investigate [ToolCalls.receive](../../src/main/java/dev/dominikbreu/archlens/mcp/ToolCalls.java#L87). The raw substring check can skip valid JSON before the method is decoded.

- [x] Send a tool call with the literal JSON spelling `"tools\/call"` and cancel it by request ID. Separately test an ordinary call with `"notifications\/cancelled"`. Ensure the test sends the escape on the wire.
- [x] Confirm whether the SDK accepts each message while the tracking layer misses it. Test queued and running calls.
- [x] If confirmed, dispatch on the decoded method name and preserve existing handling of malformed messages.
- [x] Verify escaped and ordinary spellings behave identically. Cancellation before commit must leave the previous snapshot active, suppress the cancelled response and allow the next request to complete.

## Final checks

Fixes committed locally as `d9b124c`. Both public Javadoc checks passed with zero violations.
`mvn verify -Djava.io.tmpdir=/var/tmp` passed all 1,278 server tests, 30 worker tests and
38 packaged integration tests with no skips. Spotless passed. SpotBugs reported zero bugs
and logged that `io.opentelemetry.api.incubator.config.ConfigProvider` was unavailable for analysis.
The isolated temp directory avoids the sandbox's `/tmp/.git` marker, which caused 25 checkout
boundary assertions to fail in the first run.

- [x] Run the focused regression tests for each fix and record the results in the review.
- [x] Follow the [project MCP scripting instructions](../../AGENTS.md) for packaged-server checks. Use disposable caches for failure tests.
- [x] Update [TOOLS.md](../TOOLS.md) and relevant Kotlin documentation if public behavior or identifiers change.
- [x] Run `python3 scripts/check-public-javadoc.py --base HEAD` before committing Java changes.
- [x] Run `mvn verify` with Spotless, SpotBugs and packaged integration tests enabled.
- [x] Run `python3 scripts/check-public-javadoc.py --base main --head HEAD` after committing the fixes.
