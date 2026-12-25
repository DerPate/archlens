# Kotlin compatibility and capability matrix

[Kotlin indexing](../KOTLIN_INDEXING.md) · Design target

No production version range or performance budget has been verified yet. MQTT Discover's reported Kotlin version and JVM target describe one acceptance project. Record exact passing versions and failed combinations before claiming a range.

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
| Discovery | Existing | M2 |
| Components and main entrypoints | Existing | M6 |
| Constructor and property dependencies | Existing type dependencies, verify origins | M7 |
| Basic invocation graph | Existing | M8 |
| Cross-language calls | Planned M8 | M8 |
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
