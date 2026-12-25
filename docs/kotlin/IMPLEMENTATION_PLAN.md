# Implementation plan

[Kotlin indexing](../KOTLIN_INDEXING.md) · Design target

M0 is in progress. The [standalone fixture](../../experiments/kotlin-m0/README.md) passes. A [dual-mode integration test](ARCHITECTURE.md#m0-recommendation-pending-decision) passed the mixed fixture and MCP reload. Production isolation strategy, full-workspace benchmarks and budgets remain open. Each row builds on the previous row. Keep incomplete capabilities explicit and the existing Java product releasable at every step. Apply the [test and documentation gates](TEST_STRATEGY.md) to each row.

| ID | Deliverable | Evidence required to finish |
| --- | --- | --- |
| M0 | PSI and Analysis API prototype | Packaged semantic resolution, missing dependency and disposal checks below |
| M1 | Java baseline | Reproducible architecture comparisons and performance measurements before production changes |
| M2 | Source discovery | Routing checks below, including standalone Kotlin and Java |
| M3 | Shared frontend contract and registry | Order-independent registration, serializable facts and cleanup on failure |
| M4 | Callable identities and graph schema | Distinct overloads survive projection and reload. Old caches prompt reindexing |
| M5 | Incremental Java migration | M1 comparisons pass with any intentional differences documented |
| M6 | Kotlin declarations and entrypoints | Correct locations, ownership, alternative mains and configured primary selection |
| M7 | Property and dependency analysis | Dependency origins survive queries. External types remain separate |
| M8 | Cross-language calls | Follow Java → Kotlin → Java and facade aliases with no false overload edges |
| M9 | Diagnostics, publication and cancellation | Failure injection, partial indexing, restart and cancellation tests pass |
| M10 | First release | Packaged MCP compatibility, diagrams, diagnostics, performance budgets and [acceptance checks](ACCEPTANCE.md) pass |
| M11 | Object and data flow | Trace receivers through scope functions and delegates without unrelated flows |
| M12 | Asynchronous execution | Separate registration, launch and execution. Exercise suspend, Flow and StateFlow |
| M13 | Compose and HiveMQ | Verify UI extraction, MQTT callbacks and separate MQTT 3 and 5 publish paths |

## M0 — validate the chosen frontend

Exercise PSI and the [Kotlin Analysis API](https://analysis-api.kotlinlang.org/topics/Symbols/) in one end-to-end prototype. Parse a Kotlin declaration, resolve an overloaded call and a Java reference, and export plain declaration and relationship data. Repeat with a missing dependency and check that unrelated declarations survive without false targets.

Run with Java 25 from the shaded JAR over stdio. Record compatible dependency versions, startup time, memory use and session disposal across repeated indexing runs. Compare Java and Kotlin integration where API access affects maintainability. Document blockers before expanding extraction. This phase validates the chosen stack and its boundaries.

During M0 measure cold and warm indexing, peak heap and process memory, retained memory after repeated runs, JAR size and startup time. Compare Java-only performance against the existing build, include mixed-language workspaces and compare MQTT Discover on the Windows mount and Linux-local storage. Set numerical budgets from those measurements.

Record results in [compatibility](COMPATIBILITY.md). Re-estimate after M0. The draft's 21–37 days omitted the prototype and shared identity migration.

## M2 — source discovery and routing

1. Start in [BuildMetadataServiceTest](../../src/test/java/dev/dominikbreu/archlens/build/BuildMetadataServiceTest.java). Add fixtures under `src/test/resources/testprojects/` for Kotlin-only Gradle with plugin aliases, mixed Java/Kotlin, and Maven Kotlin. Assert that tests, load tests, build output and Gradle scripts are excluded. Keep Java-only and standalone source fallback tests.
2. Inspect [BuildModule](../../src/main/java/dev/dominikbreu/archlens/build/BuildModule.java) and the [build detectors](../../src/main/java/dev/dominikbreu/archlens/build/). Track the languages present in each source root. Discover existing production roots under both `src/main/java` and `src/main/kotlin` without executing Gradle. Check source extensions too, since mixed projects can place Kotlin in Java roots.
3. Guard [SpoonScanner](../../src/main/java/dev/dominikbreu/archlens/scanner/SpoonScanner.java). Today an empty source-root list falls back to the module directory. Skip Spoon for Kotlin-only modules. Preserve the existing standalone Java fallback and avoid scanning a whole Gradle checkout when no Java roots exist.
4. Isolate the Java path in [ArchitectureExtractor](../../src/main/java/dev/dominikbreu/archlens/extractor/ArchitectureExtractor.java). Both pass1Scan and pass2Enrichment assume a Spoon CtModel. The second pass rebuilds a missing model, so guard both. Keep module registration and resource processing shared. Leave shared registration to M3.
5. Run the focused tests below, then the full suite. Update [ARCHITECTURE.md](../ARCHITECTURE.md) if package responsibilities change.

```sh
mvn -Dtest=BuildMetadataServiceTest test
mvn test
python3 scripts/check-public-javadoc.py --base HEAD
```

**M2 exit condition** — production discovery finds all 202 Kotlin files at the measured revision, excludes nonproduction files, and routes only Java sources to Spoon. Production graph extraction for Kotlin begins in M6.
