# ADR 0005 — Publish validated snapshots atomically

**Status** Accepted for the Kotlin indexing design

[Decision index](README.md) · [Supporting evidence](../kotlin/FACTS.md)

## Context

The current tool clears active state before extraction and writes GraphSON directly to the workspace file (F4). A failed refresh can interrupt access to prior results. A single workspace identifier (F5) also cannot select between a complete graph and a newer partial result.

## Decision

Build and validate a candidate separately, persist it atomically, then activate it according to the [publication policy](../kotlin/INDEXING_LIFECYCLE.md). Keep workspaceId stable and assign each published result a snapshotId. Retain the latest complete and latest usable partial snapshot per workspace.

Prefer the complete snapshot for default queries. A newer usable partial replaces the prior partial. When no complete result exists, activate the partial with a warning. Failed or cancelled runs leave published results intact.

## Alternatives considered

- Always replace the active graph. This maximizes freshness but can silently reduce coverage.
- Discard every partial result. This protects the complete graph but prevents inspection of successful modules.
- Retain every run. This enables history at unbounded storage cost.

## Consequences

Storage must accommodate two retained graphs plus staging space. The default may predate the latest attempt, so the response must identify the attempted and active results. Explicit reads must leave the default unchanged. Unresolved references alone do not make a run partial under [ADR 0001](0001-offline-source-indexing.md).

## Verification

Exercise complete → partial → partial → complete across restarts. Verify both retained IDs and active selection at each step. Inject write failures and cancellation before activation and confirm that readers see only intact published graphs.
