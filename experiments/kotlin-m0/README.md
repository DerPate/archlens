# Kotlin M0 semantic probe

This isolated Java 25 Maven experiment exercises Kotlin PSI and the standalone Analysis API in a shaded JAR. Run from this directory on Linux.

```sh
mvn clean package
python3 check.py
```

Maven needs the dependencies cached or available on the first build. The check runs offline. It sends eleven fixture paths to one JVM, alternating between a complete source set and one missing Extra.java. It checks every declaration and call against expected output, including both publish overloads, Transport.send and the disappearance and recovery of Extra.notifyListener.

The probe accepts one fixture source directory per line on stdin. Each response ends with DONE, scan milliseconds and used heap bytes after a GC request. The fixture protocol assumes simple single-line calls and named top-level functions. It is separate from ArchLens MCP. Timings include per-request disposal and exclude forced GC. RSS covers the JVM process on Linux.

## Lifecycle

The [official standalone distribution](https://analysis-api.kotlinlang.org/topics/Standalone/) at 2.5.0 supplies the previously missing executor shutdown method. Each scan disposes its project. Probe.close releases global services once at the end of the runtime's lifetime. Both modes return normally. See [ADR 0006](../../docs/adr/0006-kotlin-runtime-lifecycle.md).

## Single-file integration experiment

Build the production JAR with `mvn package` at the repository root. From this directory run:

```sh
mvn clean package
python3 check.py
python3 integration.py
```

The integration script compiles [Integration.java](Integration.java) against the actual ArchLens JAR and packages the adapter and the intact worker JAR inside a **copy** at `target/archlens-m0.jar`. The original entry point and production artifact stay unchanged.

1. The fixture driver calls the real IndexWorkspaceTool with an experimental ArchitectureExtractor subclass. Spoon handles the Java source.
2. The adapter copies the nested worker into a temporary file and tests two modes in independent caches. Embedded mode uses an isolated class loader, scans twice and verifies that the IntelliJ pool terminates before the host continues. Worker mode starts a separate JVM with only that JAR on its classpath. A failed or timed-out worker aborts the experiment before merging output.
3. The worker emits tab-separated FILE and CALL rows. The adapter adds a Kotlin file component and links resolved calls to existing workspace targets. IndexWorkspaceTool persists the result through the regular graph projection.
4. The test reopens the graph, then launches a fresh MCP server from the same package and checks the exact CALLS edge, methods and source line. All cache writes use an isolated temporary directory.

This adapter is limited to the trusted fixture. It assumes one module, simple names, top-level callers and zero-parameter member targets. It cannot represent escaped delimiters, ambiguous dispatch or callback timing. It does not install a Kotlin scanner in the normal MCP index_workspace path.

For the read-only source scan only, pass an absolute production source directory without symlinks. Count rows without storing project content.

```sh
set -o pipefail
java -Xmx512m -jar target/kotlin-m0.jar --worker "$SOURCE_ROOT" |
  awk -F '\t' '{ count[$1]++ } END { for (kind in count) print kind, count[kind] }'
```

## Loader stress test

After building both JARs, run from this directory on Linux with Java 25.

```sh
mkdir -p target/full/demo
cp fixture/demo/* optional/demo/* target/full/demo/
javac -d target AnalysisThread.java LifecycleStress.java
timeout 150 java -Xmx512m -cp target:../../target/archlens.jar LifecycleStress "$PWD/target/full"
```

The test alternates complete and incomplete sources for 100 scans, then starts four more isolated runtimes for two scans each. It checks call targets, waits for each executor to terminate and tracks all five loaders with weak references. An assertion reports loaders still reachable after repeated collection requests. The JVM may retain soft references beyond that short window. Repeat with the following diagnostic policy to distinguish this behavior from persistent strong references.

```sh
timeout 150 java -XX:SoftRefLRUPolicyMSPerMB=0 -Xmx512m -cp target:../../target/archlens.jar LifecycleStress "$PWD/target/full"
```

Keep these GC settings in the test harness. The proposed server owns one runtime for its lifetime and closes it only at shutdown.
