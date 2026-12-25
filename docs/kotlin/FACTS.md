# Kotlin indexing evidence

[Design overview](../KOTLIN_INDEXING.md) · [Decision records](../adr/README.md)

## Repository observations

Checked against ArchLens revision `84fcea6`. Links open the working tree. To inspect the recorded revision after the code changes, use `git show 84fcea6:path/to/file` with the repository-relative path.

| ID | Observed behavior | Evidence |
| --- | --- | --- |
| F1 | Maven and Gradle look for `src/main/java`. With no source roots Spoon falls back to the module directory. | [Maven detector](../../src/main/java/dev/dominikbreu/archlens/build/MavenBuildProjectDetector.java#L94), [Gradle detector](../../src/main/java/dev/dominikbreu/archlens/build/GradleBuildProjectDetector.java#L90), [SpoonScanner](../../src/main/java/dev/dominikbreu/archlens/scanner/SpoonScanner.java#L96) |
| F2 | The first scan builds a Spoon model. Enrichment rebuilds it when absent. Guarding only the first pass leaves a second route into Spoon. | [First scan](../../src/main/java/dev/dominikbreu/archlens/extractor/ArchitectureExtractor.java#L125), [enrichment](../../src/main/java/dev/dominikbreu/archlens/extractor/ArchitectureExtractor.java#L154) |
| F3 | Call edges store simple method names. Caller matching compares component and method name without parameter types. | [CallEdge](../../src/main/java/dev/dominikbreu/archlens/model/CallEdge.java#L36), [caller matching](../../src/main/java/dev/dominikbreu/archlens/cache/GraphProjector.java#L1134) |
| F4 | Indexing clears the active workspace before extraction. Storage projects into the live store and writes the GraphSON file directly before setting the active pointer. | [IndexWorkspaceTool](../../src/main/java/dev/dominikbreu/archlens/mcp/tools/IndexWorkspaceTool.java#L43), [ModelCache.store](../../src/main/java/dev/dominikbreu/archlens/cache/ModelCache.java#L74), [clearActive](../../src/main/java/dev/dominikbreu/archlens/cache/ModelCache.java#L115) |
| F5 | The structured response contains a workspace ID and application, component and entrypoint counts. The existing ID selects a workspace across restarts. | [Response fields](../../src/main/java/dev/dominikbreu/archlens/mcp/tools/IndexWorkspaceTool.java#L74), [tool contract](../TOOLS.md#L10) |

F3 identifies a risk of conflating overloads. F4 identifies a risk of losing a usable index. Neither observation establishes that a particular user experienced data loss.

## MQTT Discover evidence

**F6 — Recounted from Git.** At revision `2e61ec0`, tracked Kotlin files under `src` total 202 in main, 165 in test, 7 in loadtest and 1 in loadtestTest. Reproduce from the MQTT Discover repository without changing the checkout.

```sh
git ls-tree -r --name-only 2e61ec0 src |
  awk -F/ '/\.kt$/ { count[$2]++ } END { for (s in count) print s, count[s] }'
```

**F7 — Historical observation.** The [original assessment](ACCEPTANCE.md#baseline) reports a timeout on the Windows checkout and one application with zero components on a smaller Linux-local copy. The JAR's exact build revision was not recorded. The timeout cause is unknown. The source recount does not reproduce those runtime results.

## Evidence still needed

The [M0 prototype](IMPLEMENTATION_PLAN.md) must establish version compatibility, memory behavior and packaged execution. Record measured results in [compatibility](COMPATIBILITY.md) and live runs in [acceptance](ACCEPTANCE.md). Keep predictions and release criteria separate from measurements.

## M0 integration observations, 2026-12-25

**F8 — Shutdown.** A thread dump after session disposal showed a non-daemon `ApplicationImpl pooled thread 1` waiting in ThreadPoolExecutor.getTask. The standalone global shutdown helper calls a method absent from the bundled AppExecutorUtil. The [probe instructions](../../experiments/kotlin-m0/README.md) include bytecode checks. Kotlin 2.4.20 with detekt 2.0.0-alpha.7 also lacked the method.

**F9 — Dependency collision.** Adding the pre-existing shaded ArchLens JAR as an extra JAR to the probe's shade execution produced a warning about 122 overlapping Caffeine classes and resources. KotlinCachingPackageProviderFactory then failed with NoSuchMethodError for Caffeine.expireAfterAccess(Duration). This result applies to that flat merge and does not establish that all in-process configurations fail.

**F10 — Isolation.** The [integration test](../../experiments/kotlin-m0/integration.py) retained separate classpaths in one 120,485,254-byte distribution using a freshly built ArchLens JAR. A new MCP process read the persisted edge from demo.Calls.kt#runProbe to demo.Transport#send at line 9. The fixture's missing Extra class contributed no edge. See [live worker measurements](ACCEPTANCE.md#m0-worker-only).

## M0 lifecycle follow-up

**F11 — Controlled shutdown.** With the original dependencies and forced exit removed, the probe completed its scan but timed out after 85 seconds. The pool had one core thread and a one-minute keep-alive for excess threads. This bounds the observation. It does not prove an infinite wait.

Using [JetBrains standalone artifacts](https://analysis-api.kotlinlang.org/topics/Standalone/) at 2.5.0, both the global disposal helper and the target executor shutdown method exist. The [embedded check](../../experiments/kotlin-m0/Integration.java) observed the pool open after two project disposals and verified termination within five seconds of closing the runtime. The host continued through graph persistence and reload. The process returned naturally.

**F12 — Classpath check.** With the 2.5.0 probe, placing the ArchLens JAR first on the same classpath still triggered the missing Caffeine method from F9. Both the isolated platform-parent loader and nested worker passed the same mixed graph and MCP assertions in separate caches. See [ADR 0006](../adr/0006-kotlin-runtime-lifecycle.md).

## Loader stress test

**F13 — Retaining paths.** Diagnostic heap dumps of the synthetic fixture showed a reference from AWT AppContext to the first loader via contextClassLoader. Leaving the context loader alone still left IntelliJ InstalledThreadContext and MessageQueue instances in the host thread's thread-local map. The original host-thread approach retained both loaders in a two-runtime control even with aggressive soft-reference clearing.

**F14 — Dedicated analysis thread.** The [stress test](../../experiments/kotlin-m0/README.md#loader-stress-test) used Java 25 with a 512 MiB heap. The revised adapter leaves the host context loader unchanged and ends the dedicated thread when its runtime closes. All 108 alternating fixture scans returned the expected Java targets and each of five executors terminated. Both embedded and worker integration tests still passed.

| Measurement | Default soft-reference policy | Aggressive clearing in diagnostic JVM |
| --- | ---: | ---: |
| Heap after collection at scans 10 and 100 | 23.75 → 24.02 MiB | 23.34 → 23.15 MiB |
| Live threads at scans 10 and 100 | 12 → 12 | 12 → 12 |
| Closed loaders still reachable after five cycles | 5 | 0 |
| Heap after final close | 51.17 MiB | 7.65 MiB |
| Non-heap after final close | 353.19 MiB | 16.01 MiB |

Default-policy prompt reclamation failed within the test window. The diagnostic run unloaded 50,882 classes. This shows reclamation is possible without proving immediate release under normal GC. Prefer a single server-lifetime runtime and avoid repeated loader creation. For deterministic resource release between runs, retain the worker option.

## Standby worker

**F15 — Process reuse and recovery.** The [standby driver](../../experiments/kotlin-m0/standby.py) passed 100 alternating Kotlin-only and mixed fixture requests plus an edit on one PID. Java-only checks caused no startup or replacement. The client rejected stale, oversized, negative-length and truncated test frames. Forced process death and interrupted requests each resulted in a new worker on the next successful job. Closing the parent pipe while idle or during analysis ended the child within ten seconds. An interrupted read can print ClosedByInterruptException on stderr.

The child measured 470,800 KiB RSS and 52 OS threads at job 10, then 566,632 KiB and 49 OS threads at job 100. The stress driver measured 60,836 and 62,128 KiB respectively with 24 threads. These samples include JVM overhead and do not distinguish retained objects from reusable committed memory. See [timings](ACCEPTANCE.md#standby-worker-comparison).

The [graph experiment](../../experiments/kotlin-m0/integration.py) checked two Java targets in the first workspace and one in the second using the same worker. The second graph retained the expected Kotlin-to-Java call after restart. The prototype operates on trusted input roots and leaves production MCP indexing unchanged.
