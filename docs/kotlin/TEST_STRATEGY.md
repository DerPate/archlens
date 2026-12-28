# Kotlin indexing test strategy

[Kotlin indexing](../KOTLIN_INDEXING.md) · Implemented through M10

## Regression baseline

Before changing production extraction, capture plain Java, Spring, Quarkus and Java EE fixtures through extraction, graph projection, reload and MCP. Compare components, dependencies, entrypoints, calls, workflows and data-flow paths. Normalize temporary roots and unordered collections. Preserve identities, source lines and edge direction. Review each difference against the baseline and document intentional corrections.

Start with BuildMetadataServiceTest, ArchitectureExtractorTest, GenericJavaExtractorTest, SpringExtractorTest and CallGraphExtractorTest. Extend IndexWorkspaceToolTest, ModelCacheGraphBackendTest, ModelCacheSchemaVersionTest and ModelCacheTypedIdRoundTripTest for publication and persistence.

## Equivalent applications

Under `src/test/resources/testprojects/`, create `equivalent-java`, `equivalent-kotlin` and `equivalent-mixed`. Use a controller calling an order service that calls a repository and notification client. In the mixed fixture use a Java controller and repository with a Kotlin service. Compare the same expected roles and directed edges after mapping language-specific names. Assert native names and locations separately. Exercise both source-only and explicit classpath runs offline.

## Focused fixture matrix

Give each feature a small independent case with a positive assertion and a forbidden result. Keep the external checkout out of automated tests.

| Gate | Fixture | Required evidence | Forbidden result |
| --- | --- | --- | --- |
| M2 | Maven, Gradle aliases, mixed roots, standalone | Each production file routed once | Test, load-test, generated output or build script scanned |
| M4–M8 | Overloads, default arguments, JVM aliases, constructors | Correct callable after reload | Duplicate generated member or merged overload |
| M6 | Interfaces, objects, companions, data, sealed, enum and value types | Kind, owner and location | Companion displayed twice |
| M6 | Multiple mains and conflicting task metadata | All production mains and justified primary | Load-test runner selected |
| M7 | Mutable, computed, delegated and constructor properties | Reads, writes and dependency origins | Invented backing field for a computed property |
| M8 | Generics, nullability, aliases, inferred types, extensions | Correct receiver and declaration owner | Selection by simple name alone |
| M8 | Missing libraries and interface dispatch | Uncertain targets reported | Arbitrary implementation traversed |
| M8–M12 | Lambdas, callable references and anonymous functions | Stable nested identity or referenced callable | Registration counted as execution |
| M9 | Malformed file, failed module, cancelled run, interrupted write | Diagnostics and restart recovery | Half-written or cross-workspace result |
| M10 | Packaged stdio with existing and new clients | Existing fields, optional filters, progress and diagnostics | Language filter breaks mixed path |
| M11–M12 | Scope functions, delegation, suspend, launch, Flow and StateFlow | Evidence-backed propagation | Unrelated sink or a synchronous launch inferred |
| M13 | Compose | UI evidence | Registration creates immediate delivery |
| All | The same program in Java and Kotlin | The same sinks | Kotlin reaches a sink that Java does not |
| Future | Kotlin Spring and Ktor integration | Dedicated framework cases when scheduled | Generic recognition advertised as framework support |

## Milestone gates

At every milestone run focused tests and preserve a working Java build. Run `mvn test` for MCP changes and `mvn verify` for completed integration milestones and release. Keep Spotless and SpotBugs enabled. Use Java 25 and Maven 3.9 or later. Follow [AGENTS.md](../../AGENTS.md) for Javadoc checks and the mandatory stdio handshake.

Update the [implementation plan](IMPLEMENTATION_PLAN.md) with evidence and the [capability matrix](COMPATIBILITY.md) with tested limits. Update [tool documentation](../TOOLS.md) for shipped MCP changes and [architecture documentation](../ARCHITECTURE.md) for changed package responsibilities. Apply the graph catalog, workflow and data-flow documentation rules in AGENTS.md when relevant.
