# ADR 0006 — Own the Kotlin runtime and isolate its dependencies

**Status** Tested in M0. Proposed for production.

[Decision index](README.md) · [Evidence F8–F12](../kotlin/FACTS.md)

## Context

The original compiler and detekt combination left a non-daemon IntelliJ pool active after project disposal. Its global cleanup helper referenced a missing method. The official Kotlin Analysis API 2.5.0 distribution supplies the method. A separate Caffeine binary incompatibility still prevents using the tested ArchLens-first flat classpath.

## Decision

Use the [official standalone distribution](https://analysis-api.kotlinlang.org/topics/Standalone/) and give the Kotlin frontend exclusive ownership of an isolated runtime. Prefer testing an in-process class loader with the platform loader as parent. Load it lazily on a dedicated analysis thread. Leave the host context class loader unchanged and exchange plain data across the boundary. Reuse the runtime across requests and end its thread after global cleanup. See [retention evidence](../kotlin/FACTS.md#loader-stress-test).

Dispose each project in a finally block. Keep application services alive across scans. Once the owner stops accepting jobs and outstanding sessions finish, call `disposeGlobalStandaloneApplicationServices()` once before closing the loader. Never call System.exit from the frontend.

## Alternatives considered

- A worker JVM with a private classpath also passed. Keep it as a fallback for hard cancellation, memory limits or crashes. It adds startup and process management costs.
- The previous worker forced exit at EOF. That hid the lifecycle failure and could terminate an embedding application.
- A flat classpath is simpler but failed the current compatibility check. Reconsider if shared dependencies can converge.

## Consequences

The loader isolates dependencies but shares the host heap and process. The host must coordinate shutdown and prevent compiler objects, threads and context loaders from retaining sessions. Global disposal is terminal for that runtime.

## Verification

The [integration fixture](../../experiments/kotlin-m0/integration.py) checks executor termination, continued host operation, graph reload and MCP results. Before production adoption test long-running server reuse, failure and cancellation paths, class-loader retention and simultaneous memory demand on representative projects.
