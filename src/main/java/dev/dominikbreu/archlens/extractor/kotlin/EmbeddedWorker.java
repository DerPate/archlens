package dev.dominikbreu.archlens.extractor.kotlin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Starts the worker JAR that is packaged inside the server's own. A JVM cannot run a nested JAR, so it is
 * copied once into a private directory, which also holds what the worker unpacks.
 */
final class EmbeddedWorker implements KotlinWorker.Command {
    private static final Logger LOG = LoggerFactory.getLogger(EmbeddedWorker.class);
    private static final String RESOURCE = "/worker/archlens-kotlin-worker.jar";

    private Path home;

    /**
     * Copies the worker JAR unless its copy still exists.
     *
     * @return command line that starts it
     * @throws IOException if this build has no worker or the copy fails
     */
    @Override
    public synchronized List<String> prepare() throws IOException {
        if (home == null || !Files.isRegularFile(jar())) unpack();
        return List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx1g",
                // An idle worker collects its last job and returns the memory.
                "-XX:+UseG1GC",
                "-XX:G1PeriodicGCInterval=5000",
                "-XX:MinHeapFreeRatio=10",
                "-XX:MaxHeapFreeRatio=25",
                "-XX:+ExitOnOutOfMemoryError",
                // The compiler uses both; without these the JVM warns on every start.
                "--sun-misc-unsafe-memory-access=allow",
                "--enable-native-access=ALL-UNNAMED",
                "-jar",
                jar().toString(),
                home.toString());
    }

    private Path jar() {
        return home.resolve("worker.jar");
    }

    private void unpack() throws IOException {
        try (InputStream content = EmbeddedWorker.class.getResourceAsStream(RESOURCE)) {
            if (content == null) throw new IOException("This build of ArchLens does not contain the Kotlin worker");
            dispose();
            home = Files.createTempDirectory("archlens-kotlin-");
            Files.copy(content, jar());
        }
    }

    /** Removes the directory. The process must have ended. */
    @Override
    public synchronized void dispose() {
        if (home == null) return;
        try {
            if (Files.isDirectory(home)) {
                try (DirectoryStream<Path> files = Files.newDirectoryStream(home, "*.jar")) {
                    for (Path file : files) Files.deleteIfExists(file);
                }
                Files.deleteIfExists(home);
            }
        } catch (IOException failure) {
            LOG.warn("Could not remove {}", home, failure);
        }
        home = null;
    }
}
