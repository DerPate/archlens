# Kotlin M0 semantic probe

This isolated Java 25 Maven experiment exercises Kotlin PSI and the standalone Analysis API in a shaded JAR. Run from this directory on Linux.

```sh
mvn clean package
python3 check.py
```

Maven needs the dependencies cached or available on the first build. The check runs offline. It sends eleven fixture paths to one JVM, alternating between a complete source set and one missing Extra.java. It checks every declaration and call against expected output, including both publish overloads, Transport.send and the disappearance and recovery of Extra.notifyListener.

The probe accepts one fixture source directory per line on stdin. Each response ends with DONE, scan milliseconds and used heap bytes after a GC request. The fixture protocol assumes simple single-line calls and named top-level functions. It is separate from ArchLens MCP. Timings include per-request disposal and exclude forced GC. RSS covers the JVM process on Linux.

## Integration barrier

Each scan closes its project disposable before emitting results. On the pinned artifacts, calling StandaloneAnalysisAPISessionBuilderKt.disposeGlobalStandaloneApplicationServices() at EOF throws NoSuchMethodError. Its bytecode invokes AppExecutorUtil.shutdownApplicationScheduledExecutorService(), absent from the bundled class. Inspect with:

```sh
javap -classpath target/kotlin-m0.jar -c org.jetbrains.kotlin.analysis.api.standalone.StandaloneAnalysisAPISessionBuilderKt
javap -classpath target/kotlin-m0.jar com.intellij.util.concurrency.AppExecutorUtil
```

The standalone executable exits explicitly at EOF. Never transfer System.exit or forced GC into the server frontend. Validate compatible lifecycle handling before embedding. See [measurements](../../docs/kotlin/COMPATIBILITY.md).
