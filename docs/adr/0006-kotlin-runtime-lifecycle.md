# ADR 0006 — Own the Kotlin runtime and isolate its dependencies

**Status** Accepted for the implementation plan. Standby worker tested in M0.

[Decision index](README.md) · [Evidence F8–F15](../kotlin/FACTS.md)

## Context

The original compiler and detekt combination left a non-daemon IntelliJ pool active after project disposal. Its global cleanup helper referenced a missing method. The official Kotlin Analysis API 2.5.0 distribution supplies the method. A separate Caffeine binary incompatibility still prevents using the tested ArchLens-first flat classpath.

## Decision

Use the [official standalone distribution](https://analysis-api.kotlinlang.org/topics/Standalone/) and give the Kotlin frontend exclusive ownership of an isolated runtime. Plan for [one standby worker JVM per server](../kotlin/ARCHITECTURE.md#standby-kotlin-jvm), launched on the first production Kotlin input. Reuse its isolated classpath and runtime across jobs. Dispose each project after use and stop global services once at worker shutdown.

## Alternatives considered

- The embedded loader passed the mixed fixture. [Retention tests](../kotlin/FACTS.md#loader-stress-test) showed stable heap with reuse but delayed loader reclamation. It shares the host heap and failure boundary.
- A fresh worker for every job releases resources on exit but repeats startup and compiler warm-up.
- A worker per workspace retains multiple warm heaps when users switch projects. Current sequential indexing can share one worker.
- Flat classpaths failed the Caffeine compatibility check.

## Consequences

The first Kotlin request pays startup cost. Later jobs can reuse compiler infrastructure while each gets fresh source and dependency state. Standby consumes idle memory, so since M6 the process ends after ten idle minutes ([measurements](../kotlin/COMPATIBILITY.md#m6-worker-budgets)). The parent must supervise the child, reject stale replies and handle cancellation. The worker can be terminated independently if analysis hangs.

## Verification

The [integration fixture](../../experiments/kotlin-m0/integration.py) verified embedded, one-shot and standby execution through graph persistence and MCP reload. The [stress driver](../../experiments/kotlin-m0/StandbyTest.java) tested repeated requests and restart after crash or interruption. See [timings](../kotlin/ACCEPTANCE.md#standby-worker-comparison) and [remaining validation](../kotlin/IMPLEMENTATION_PLAN.md#review-focus).
