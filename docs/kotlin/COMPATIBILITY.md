# Kotlin compatibility and capability matrix

[Kotlin indexing](../KOTLIN_INDEXING.md) · Design target

No Kotlin version or performance budget has been verified yet. MQTT Discover's reported Kotlin version and JVM target describe one acceptance project. Record exact passing versions and failed combinations before claiming a range.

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
