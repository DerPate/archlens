# Index publication and MCP behavior

[Kotlin indexing](../KOTLIN_INDEXING.md) · Design target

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
