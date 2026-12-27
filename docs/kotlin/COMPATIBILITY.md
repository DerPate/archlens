# Kotlin compatibility and capability matrix

[Kotlin indexing](../KOTLIN_INDEXING.md) · Tested through M10

The [M10 record](#m10-tested-combinations) lists the tested Kotlin versions, layouts and libraries. The [Java baseline](#m1-java-baseline-on-2026-12-25) sets the regression limits for Java indexing. MQTT Discover's reported Kotlin version and JVM target describe one acceptance project.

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

Java entries describe the existing broad capability. M1 captures the exact behavior. Kotlin entries without "Implemented" are planned. Update this table and MCP diagnostic limitations together as evidence becomes available.

| Capability | Java baseline | Kotlin target |
| --- | --- | --- |
| Discovery | Existing | Implemented in M2 |
| Components and main entrypoints | Existing | Implemented in M6 |
| Constructor and property dependencies | Existing type dependencies, with origins since M7 | Implemented in M7 |
| Types of supplied libraries | Not recognized | Implemented in M7 |
| Basic invocation graph | Existing, without static, constructor and local-variable calls between Java types | Implemented in M8 |
| Cross-language calls | Java to Kotlin implemented in M8 | Kotlin to Java implemented in M8 |
| Framework entrypoints, persistence, messaging, transactions | Existing | Compose only, since M13 |
| Coverage reporting | Files implemented in M9, references not counted | Implemented in M9 |
| Object and data flow | Existing, by name | Implemented in M11, by value |
| Functions passed on | Not told apart from calls | Implemented in M12. What coroutines, flows and other libraries run is not followed |
| Compose detector | Not implemented | Implemented in M13 |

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

**M10 replaced some of these budgets**, see the [current ones](#m10-check-against-the-worker-budgets).

| Measurement | Observed | M6 budget |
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

## M10 tested combinations

Tested on 2026-12-25 with the packaged server on Linux under WSL2, Java 25 and the Kotlin compiler 2.5.0. [PackagedCompatibilityIT](../../src/test/java/dev/dominikbreu/archlens/mcp/PackagedCompatibilityIT.java) repeats all of it except the real libraries. Each case indexes a Java controller, a Kotlin service and a Java repository and expects the same two calls.

| Dimension | Tested | Result |
| --- | --- | --- |
| Declared language version | 2.2, 2.3, 2.4, 2.5, 2.6 | Used as declared |
| | 1.4, 1.8, 1.9, 2.0, 2.1 | Analyzed as 2.2, with an `info` diagnostic. Code that only an older compiler accepts may be misread |
| | 3.0 | Analyzed as the newest stable version, with an `info` diagnostic |
| Layout | Gradle Kotlin DSL with `kotlin("jvm")` and with a catalog alias, Gradle Groovy DSL, Maven, Kotlin in `src/main/java`, Java in `src/main/kotlin`, no build file, Gradle and Maven with several modules | Same graph |
| Library class files | Java 8, 11, 17, 21 and 25, each as JAR and as directory | Types recognized |
| Real Kotlin library | kotlinx-coroutines-core-jvm 1.11.0 | `CoroutineScope` recognized in MQTT Discover |
| No library | | Status `complete`; types of libraries stay unresolved |
| MCP protocol | 2024-11-05, 2025-03-26, 2025-06-18, 2025-11-25 | Text and earlier fields unchanged |

The JVM target a build declares has no influence, because no bytecode is generated. A library compiled for a newer Java version than 25 has not been tested.

### M10 check against the Java limits

Same machine and procedure as M1. Medians with ranges. All are within the limits.

| Measurement | M1 | M10 | Limit |
| --- | ---: | ---: | ---: |
| Startup | 0.71 s | 0.65 s (0.64–0.69) | 1.0 s |
| Cold index | 9.50 s | 9.35 s (9.34–9.57) | 11.0 s |
| Warm index | 5.30 s | 5.27 s (4.71–5.81) | 6.4 s |
| Peak heap | 385 MiB | 379 MiB (363–396) | 512 MiB |
| Peak RSS | 743 MiB | 843 MiB (813–886) | 900 MiB |

### M10 check against the worker budgets

**The budgets in the last column apply since 2026-12-27.** All M10 runs meet them. The M6 budgets were not all met: M6 only read declarations. Since M7 and M8 the worker also resolves the code of every function, 12,200 references in the measured module. That takes 1.96 s of a warm job of about 2.3 s; linking takes 0.13 s.

| Measurement | M6 | M10 | M6 budget | Current budget |
| --- | ---: | ---: | ---: | ---: |
| JAR size | 126.4 MB | 126.5 MB | 135 MB | 135 MB |
| Server startup, no worker | 0.66 s | 0.67 s | 1.0 s | 1.0 s |
| First job, including worker start | 12.5 s | 14.8–15.8 s | **15 s** | 19 s |
| Second job | 4.2 s | 5.0–5.6 s | **5.5 s** | 6.5 s |
| Jobs 11–100, median / 95th percentile | 1.37 / 1.56 s | 2.28 / 2.46 s | **1.8 / 2.2 s** | 2.9 / 3.1 s |
| Peak RSS of both processes | 1,252 MiB | 1,551 MiB | **1,500 MiB** | 1,850 MiB |
| Worker RSS after job 100 / idle | 683 / 659 MiB | 683 / 685 MiB | 850 / 800 MiB | unchanged |
| Retained heap, server / worker | 21.6 / 20.5 MiB | 26.2 / 20.7 MiB | 40 / 40 MiB | unchanged |
| Threads after job 100, server / worker | 47 / 47 | 47 / 47 | 60 / 60 | unchanged |
| Three servers, slowest first job | 19.1 s | 24.1–25.2 s | **25 s** | 30 s |
| Three servers, summed RSS | 2,658 MiB | 3,350–3,478 MiB | **3,300 MiB** | 4,100 MiB |

Bold budgets were exceeded in at least one run. The current ones allow about 20% above the highest observation. The maintainer accepted them as the edge of what is acceptable. Treat them as a ceiling: work that would exceed them has to make the worker faster or smaller, not raise them again.

### M11–M13 check against the worker budgets

On 2026-12-27, one run of 100 jobs with the same project and machine as in M10, plus two short runs. All values are below the ceiling. They predate the removal of all rules for single libraries and have to be measured again.

| Measurement | M10 | M13 | Budget |
| --- | ---: | ---: | ---: |
| JAR size | 126.5 MB | 126.6 MB | 135 MB |
| Server startup, no worker | 0.67 s | 0.66 s | 1.0 s |
| First job, including worker start | 14.8–15.8 s | 15.6–16.1 s | 19 s |
| Second job | 5.0–5.6 s | 5.6–5.7 s | 6.5 s |
| Jobs 11–100, median / 95th percentile | 2.28 / 2.46 s | 2.62 / 2.79 s | 2.9 / 3.1 s |
| Peak RSS of both processes | 1,551 MiB | 1,679 MiB | 1,850 MiB |
| Worker RSS after job 100 / idle | 683 / 685 MiB | 683 / 683 MiB | 850 / 800 MiB |
| Retained heap, server / worker | 26.2 / 20.7 MiB | 27.2 / 20.8 MiB | 40 / 40 MiB |
| Three servers, slowest first job | 24.1–25.2 s | 24.5–25.0 s | 30 s |
| Three servers, summed RSS | 3,350–3,478 MiB | 3,317–3,360 MiB | 4,100 MiB |

Run alternately with the M10 build, a warm job took 2.8 s instead of 2.35 s, about 0.4 s more. That leaves only 0.1 s to the budget in a short run. The table shows the build before the fixes of the final review. Those cost no time: in alternating runs both builds took 2.8–2.9 s. A run of 100 jobs with them had 2.63 / 2.85 s, 1,666 MiB for both processes, 815 MiB for the worker after job 100 and 25.0 s for three servers. After ten idle seconds the worker held 701–736 MiB. Two earlier runs on a busy machine exceeded time budgets (three servers 35.1 s; first job 29.4 s, median 3.04 s), none of which recurred.

The Java measurements stay within their limits: cold 9.53 s, warm 5.18 s, peak heap 360 MiB, peak RSS 782 MiB.

### Large workspaces

Generated Kotlin with dense bodies, first job including the worker start:

| Input | Time | RSS, server / worker |
| --- | ---: | ---: |
| One module, 330 files, 46,500 lines | 33 s | 798 / 950 MiB |
| One module, 900 files, 127,000 lines | 87 s, of which 25 s linking | 1,188 / 686 MiB |
| 2,500 small modules | 21 s | 821 / 595 MiB |

RSS was read after the job. These sizes are outside the budgets above.

### Notes on the M10 run

Memory and threads still level off after ten jobs, so nothing accumulates. The long run came from the build before graphs were streamed to disk. Ranges include three shorter runs, two of them with streaming, which made no clear difference to memory. Analyzing files in parallel could shorten jobs. It was not tried, because concurrent use of the standalone Analysis API has not been verified here.
