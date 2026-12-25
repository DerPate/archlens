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
