# Index publication and MCP behavior

[Kotlin indexing](../KOTLIN_INDEXING.md) · Implemented in M9

## Snapshot publication

Follow [atomic index publication](../adr/0005-index-publication.md). Build and validate the candidate graph away from the active graph. Persist it atomically before switching the active snapshot. Scope replacement decisions to the same workspace.

| Refresh outcome | Existing snapshot | Result |
| --- | --- | --- |
| Complete | Any | Activate the new snapshot |
| Partial | Complete | Keep the complete snapshot active and expose the partial snapshot explicitly |
| Partial | Partial only | Replace the previous partial with the newer usable partial and warn |
| Partial | None | Activate the partial snapshot with a warning |
| Failed or cancelled | Any | Preserve the previous state and release resources |

Report which result is active and whether it predates the request. Exercise publication failures and restart recovery. A reader must never see a half-written graph.

## Diagnostics and query compatibility

- Extend `index_workspace` additively. Report status, duration, frontend versions, classpath availability and per-module and per-language counts of discovered, parsed and failed files. Count resolved, inferred, ambiguous and unresolved references separately.
- Persist snapshot diagnostics in the graph. Expose `get_index_diagnostics` through `GraphQuery` with filters for module, language, severity and category. Keep detailed diagnostics out of ordinary query responses.
- Expose declaration language and optional language filters where meaningful. Default to all languages. A filter on starting components must not silently truncate cross-language paths.
- Report stage progress when requested by the MCP client. Support cooperative cancellation, including cleanup of frontend sessions and unpublished candidate data.

## Selection and retention

Keep the existing [workspace contract](../TOOLS.md). Use `workspaceId` to select the workspace and optional `snapshotId` to select a retained result within it. Explicit reads leave the default unchanged. Retain the newest complete snapshot and newest usable partial snapshot independently. A newer usable partial supersedes the older partial even when a complete snapshot stays active. Verify selection across restarts.

## Processing and resolution

A complete run processes all intended production inputs. Unresolved library calls reduce semantic coverage without automatically making the run partial. A partial run has usable results but failed to process some intended input. An attempt with no usable result cannot replace a retained snapshot. Report excluded inputs separately from failures and include [capability limitations](COMPATIBILITY.md) in diagnostics.

## Implementation

- [SnapshotStore](../../src/main/java/dev/dominikbreu/archlens/cache/SnapshotStore.java) writes a candidate to a staging file, reads it back, compares it with the graph in memory, gives it its final name and then replaces `snapshots.v3.json`. That manifest names the latest complete and the latest partial snapshot. Only its replacement makes a result visible. The next publication removes whatever an interrupted one left.
- The manifest also holds a digest of what the complete snapshot was made from. [InputState](../../src/main/java/dev/dominikbreu/archlens/io/InputState.java) computes it before and after a run from all files below the roots, not from a list of files known to matter. `ReadBoundary` records what readers ask for. If that lies outside the compared files, or the two digests differ, the snapshot is stored without a digest and never reused. New readers must therefore ask `ReadBoundary.allows` first.
- A per-workspace lock protects graph publication. A second lock serializes changes to `active-workspace.txt`, including reuse. When switching workspaces, the writer first records the destination, candidate ID and previous workspace in that marker. Readers use the previous workspace until the destination manifest retains the candidate. A crash on either side of the manifest rename therefore has an unambiguous outcome. Once committed, shortening the marker and removing obsolete graphs are best-effort cleanup.
- Each query checks the marker for default selection and the manifest for both cached graphs. If a replacement removes the graph before it can be opened, selection starts over. The query keeps its selected graph and snapshot list until it finishes.
- The report is one line before the graph in the same file. It is not a vertex, so no query, count or export can include it.
- [IndexRun](../../src/main/java/dev/dominikbreu/archlens/extractor/IndexRun.java) carries progress and cancellation. A run checks at each stage and module. Waiting for the Kotlin worker is interrupted at once, and the worker drops the job. Building one module's Java model cannot be interrupted. The last point to cancel is just before the manifest changes.
- [ToolCalls](../../src/main/java/dev/dominikbreu/archlens/mcp/ToolCalls.java) decodes the JSON method before tracking calls and cancellations. Escaping the slash in either method has no effect.
- A file with a syntax error counts as failed, although its readable declarations stay in the graph. Java is parsed at language level 25. Level 21 rejects `_`, so current code would always have been partial. No recorded Java graph changed.
- A module left out because its name is taken, and an unreadable deployment file, are reported as warnings and do not make a run partial.
- Java references are not counted, because Spoon analyzes Java without libraries.
