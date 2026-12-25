# Kotlin compatibility and capability matrix

[Kotlin indexing](../KOTLIN_INDEXING.md) · Design target

No production Kotlin version range has been verified yet. The [Java baseline](#m1-java-baseline-on-2026-12-25) sets the regression limits for Java indexing. MQTT Discover's reported Kotlin version and JVM target describe one acceptance project. Record exact passing versions and failed combinations before claiming a range.

## Environment checks

| Dimension | Evidence to record | Gate |
| --- | --- | --- |
| Server | Java 25, Maven version, shaded JAR startup and repeated disposal | M0 |
| Kotlin tooling | Exact compiler, PSI and Analysis API versions and frontend language choice | M0 |
| Language and bytecode | Lowest and highest tested language versions, sampled intermediate versions and JVM targets | M0, M10 |
| Layout | Gradle Kotlin DSL with aliases, Maven, mixed roots and standalone sources | M2, M10 |
| Classpath | Offline sources, explicit dependencies and missing artifacts | M0, M8, M10 |
| Resources | Hardware, filesystem, heap settings, run counts, measured timings and memory against agreed budgets | M0, M1, M10 |

## Capability targets

Java entries describe the existing broad capability. M1 captures the exact behavior. Kotlin milestones are planned gates. Update this table and MCP diagnostic limitations together as evidence becomes available.

| Capability | Java baseline | Kotlin target |
| --- | --- | --- |
| Discovery | Existing | Implemented in M2 |
| Components and main entrypoints | Existing | Implemented in M6 |
| Constructor and property dependencies | Existing type dependencies, with origins since M7 | Implemented in M7 |
| Types of supplied libraries | Not recognized | Implemented in M7 |
| Basic invocation graph | Existing, without static, constructor and local-variable calls between Java types | Implemented in M8 |
| Cross-language calls | Java to Kotlin implemented in M8 | Kotlin to Java implemented in M8 |
| Coverage reporting | Planned M9–M10 | M9–M10 |
| Object and data flow | Existing | M11 |
| Coroutine and Flow semantics | Outside Java language scope | M12 |
| Compose and HiveMQ detectors | Share applicable rules when implemented | M13 |

## Outside the first release

Defer incremental indexing, automatic local artifact discovery, build-assisted indexing, custom Gradle source sets, Android-specific build semantics, Multiplatform, Kotlin/Native and Kotlin/JS. Spring and Ktor integration milestones remain unassigned. Track any additional limitations discovered during [acceptance](ACCEPTANCE.md).

## M0 isolated run on 2026-12-25

[Reproduction and lifecycle findings](../../experiments/kotlin-m0/README.md). Java 25.0.4, Maven 3.9.12, Linux under WSL, Kotlin compiler and reflect 2.4.10, detekt Analysis API and standalone artifacts 2.0.0-alpha.6. A Java frontend invoked both APIs directly. The standalone shaded JAR was 81,213,250 bytes.

One JVM with a 512 MiB heap limit passed eleven alternating fixture scans. The first took 1,854 ms and subsequent scans took 80–255 ms. Total process time was 3.32 s and peak RSS was 365.1 MiB. Used heap after requested GC was 23.2 MiB initially and 31.3–31.4 MiB thereafter. This small sample cannot establish leak freedom or workspace performance.

Per-session disposal succeeded. Global shutdown threw NoSuchMethodError for an absent IntelliJ executor method. The probe explicitly exits at EOF. Java also warned about IntelliJ use of sun.misc.Unsafe. Verify natural shutdown, real ArchLens packaging, peak heap and representative Java and MQTT Discover workloads before selecting production versions or budgets.

## Official standalone 2.5.0 follow-up

The clean Java 25 build uses kotlin-analysis-api and kotlin-stdlib 2.5.0. The Maven experiment exposes the matching IntelliJ implementation components and kotlinx-collections-immutable-jvm 0.5.1 at compile time for javac's annotated PSI signatures. This replaces the original detekt pairing in the experiment.

Eleven scans passed in 4.24 s with natural shutdown. The first took 2,435 ms, subsequent scans 106–363 ms and heap after requested GC settled at 20.5 MiB. Peak process RSS was 364.1 MiB. The probe JAR was 93,867,279 bytes and the dual-mode test bundle was 133,141,058 bytes. Single runs are descriptive. The IntelliJ Unsafe warning persists. Earlier MQTT measurements used the original dependency set.

## M1 Java baseline on 2026-12-25

Production code at `ecdb198`, packaged with `mvn package`. OpenJDK 25.0.5.1, Maven 3.9.12, 24 processors, Linux-local storage under WSL2, `-Xmx1g`. [benchmark-java-indexing.py](../../scripts/benchmark-java-indexing.py) indexes this repository's production source pinned at `ecdb198` (240 components) in three fresh servers, once cold and twice warm each. Run it alone on an otherwise idle machine:

```sh
python3 scripts/benchmark-java-indexing.py target/archlens.jar
```

| Measurement | Median | Range | Limit for the median |
| --- | ---: | ---: | ---: |
| Startup to the initialize response | 0.71 s | 0.71–0.74 s | 1.0 s |
| Cold index | 9.50 s | 9.37–9.56 s | 11.0 s |
| Warm index | 5.30 s | 4.97–5.65 s | 6.4 s |
| Peak heap | 385 MiB | 329–511 MiB | 512 MiB |
| Peak RSS | 743 MiB | 674–871 MiB | 900 MiB |
| JAR size | 39,262,573 bytes | | 41,000,000 bytes without the embedded worker |

The limits allow 15–20% for time and RSS and more for heap, where collection timing dominates the spread. They apply to this machine and corpus. On other hardware measure `ecdb198` first and apply the same ratios. [M6](#m6-worker-budgets) sets a separate size and memory budget for the worker.

[JavaBaselineTest](../../src/test/java/dev/dominikbreu/archlens/mcp/JavaBaselineTest.java) freezes the graph and tool answers for seven Java projects. The baseline records current behavior, including these gaps in `plain-java-calls-sample`, which later milestones may correct deliberately:

- Calls between methods of one component through a local variable produce no edge, so `main` ends after one step.
- The static call `PriceTable.lookup` and constructor calls produce no edge.
- Corrected in M4: `price(String)` and `price(int)` shared the target name `price`, and two calls to `price(int)` in one method yielded one edge carrying only the first line.

### M4 changes to the Java baseline

The expected files were regenerated and compared with the added identity properties removed.

- Six of seven projects have the same nodes, edges and properties. Some text answers list the same flow edges in another order.
- `gradle-springboot-sample` has a controller with `get()` and `get(String id)`. Both used to share parameters and callees. Now `get()` has no parameter `id`, and `GET /api/orders/{id}` has the data-flow path to the repository that was missing. The graph grows from 135 nodes and 209 edges to 149 and 233.
- Calls from one overload to another within a component now yield an edge.

## Discovery limits after M2

- `src/main/java` and `src/main/kotlin` are read by file extension. Without either, the module is searched without tests, build output, hidden directories and other modules. Before M2 this Java fallback also analyzed tests and build output.
- Modules with only Kotlin report technology `kotlin` unless their build names a framework.
- Plugin aliases resolve through `gradle/libs.versions.toml` only. Projects applying Spring Boot through an alias now report it and its `boot-jar` packaging without relying on annotations.
- Unchanged from before: Gradle `include` calls spanning several lines are not recognized, sources of a Gradle root project with included modules are ignored, and of two modules with the same directory name only the first is indexed.

### M2 check against the Java limits

Same machine and procedure as M1, 2026-12-25. Medians with ranges.

| Measurement | M1 | M2 |
| --- | ---: | ---: |
| Startup | 0.71 s | 0.74 s (0.73–0.76) |
| Cold index | 9.50 s | 9.79 s (9.69–9.94) |
| Warm index | 5.30 s | 5.40 s (5.08–5.79) |
| Peak heap | 385 MiB | 352 MiB (329–360) |
| Peak RSS | 743 MiB | 723 MiB (697–737) |
| JAR size | 39,262,573 bytes | 39,272,979 bytes |

### M5 check against the Java limits

Same machine and procedure, 2026-12-25. Medians with ranges.

| Measurement | M1 | M5 |
| --- | ---: | ---: |
| Startup | 0.71 s | 0.68 s (0.67–0.81) |
| Cold index | 9.50 s | 9.30 s (9.22–9.78) |
| Warm index | 5.30 s | 5.36 s (4.77–5.96) |
| Peak heap | 385 MiB | 394 MiB (333–483) |
| Peak RSS | 743 MiB | 762 MiB (688–845) |
| JAR size | 39,262,573 bytes | 39,332,850 bytes |

A first run directly after the build gave a cold median of 11.57 s, above the limit of 11.0 s. Alternating runs of the M3, M4 and M5 JARs then overlapped at 9.4–10.4 s, 9.6–9.7 s and 9.6–10.3 s, which points to machine load. The table shows the repeated full run.

### M6 check against the Java limits

Same machine and procedure, 2026-12-25. Medians with ranges.

| Measurement | M1 | M6 |
| --- | ---: | ---: |
| Startup | 0.71 s | 0.69 s (0.67–0.71) |
| Cold index | 9.50 s | 9.40 s (9.08–9.40) |
| Warm index | 5.30 s | 5.14 s (4.72–5.43) |
| Peak heap | 385 MiB | 365 MiB (346–396) |
| Peak RSS | 743 MiB | 732 MiB (729–788) |

## M6 worker budgets

Measured once on 2026-12-25 with [benchmark-kotlin-indexing.py](../../scripts/benchmark-kotlin-indexing.py) on the M1 machine. One server indexed a generated module of 200 Kotlin and 10 Java files 100 times with one worker process. Both JVMs had a 1 GiB heap limit. The budgets apply to this machine and input.

| Measurement | Observed | Budget |
| --- | ---: | ---: |
| JAR size | 126,405,608 bytes | 135,000,000 bytes |
| Server startup, no worker | 0.66 s | 1.0 s |
| First job, including worker start | 12.5 s | 15 s |
| Second job | 4.2 s | 5.5 s |
| Jobs 11–100, median / 95th percentile | 1.37 s / 1.56 s | 1.8 s / 2.2 s |
| Peak RSS of both processes | 1,252 MiB | 1,500 MiB |
| Worker RSS after job 1 / 10 / 100 | 566 / 662 / 683 MiB | 850 MiB |
| Worker RSS after ten idle seconds | 659 MiB | 800 MiB |
| Retained heap, server / worker | 21.6 / 20.5 MiB | 40 / 40 MiB |
| Threads after job 100, server / worker | 47 / 47 | 60 / 60 |
| Three servers indexing at once, slowest first job | 19.1 s | 25 s |
| Three servers, summed RSS | 2,658 MiB | 3,300 MiB |

Memory and threads level off after about ten jobs, so the worker is not recycled by job count. It ends after ten idle minutes, because the memory it holds is compiler code and metadata that a collection cannot free. The next job then takes as long as a first one.

The worker uses G1 with periodic collection. With the serial collector the same input peaked at 1,887 MiB for both processes and the worker held 792 MiB when idle, at the same speed.
