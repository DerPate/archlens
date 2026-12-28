import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Server-owned, sequential M0 worker. Interrupt the requesting thread to cancel a job. */
final class StandbyClient implements AutoCloseable {
    private Path jar;
    private Process child;
    private DataInputStream replies;
    private DataOutputStream requests;
    private long sequence;
    private boolean closed;

    long pid() {
        return child == null ? 0 : child.pid();
    }

    private void start() throws IOException {
        if (jar == null) {
            jar = Files.createTempFile("archlens-kotlin-", ".jar");
            try (var nested = StandbyClient.class.getResourceAsStream("/worker/kotlin-m0.jar")) {
                Files.copy(nested, jar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException failure) {
                Files.deleteIfExists(jar);
                jar = null;
                throw failure;
            }
        }
        child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx512m", "-jar", jar.toString(), "--standby")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        replies = new DataInputStream(child.getInputStream());
        requests = new DataOutputStream(child.getOutputStream());
    }

    synchronized List<String> scan(Path root) throws IOException, InterruptedException {
        if (closed) throw new IllegalStateException("Closed client");
        try (var files = Files.walk(root)) {
            if (files.noneMatch(p -> Files.isRegularFile(p) && p.toString().endsWith(".kt"))) return List.of();
        }
        boolean fresh = child == null || !child.isAlive();
        if (fresh) start();
        long id = ++sequence;
        var exchange = new FutureTask<>(() -> {
            if (fresh && !"M0/1".equals(replies.readUTF())) throw new IOException("Worker version mismatch");
            requests.writeLong(id);
            requests.writeUTF(root.toAbsolutePath().toString());
            requests.flush();
            return readReply(replies, id);
        });
        var thread = Thread.startVirtualThread(exchange);
        try {
            return exchange.get(60, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException | InterruptedException failure) {
            // EOF interrupts the worker's analysis thread. Retire the entire session
            // so that no late reply can be mistaken for the next job.
            try {
                requests.close();
            } catch (IOException alreadyExited) {
                failure.addSuppressed(alreadyExited);
            }
            if (!child.waitFor(6, TimeUnit.SECONDS)) child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            thread.join(5000);
            child = null;
            if (failure instanceof InterruptedException interrupted) throw interrupted;
            throw new IOException("Kotlin job " + id + " failed", failure);
        }
    }

    static List<String> readReply(DataInputStream input, long expected) throws IOException {
        if (input.readLong() != expected) throw new IOException("Stale response");
        int length = input.readInt();
        if (length < 0 || length > 8388608) throw new IOException("Invalid frame size");
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8).lines().toList();
    }

    /** Release the worker and extracted artifact at server shutdown. */
    @Override
    public synchronized void close() throws IOException {
        closed = true;
        try {
            if (child != null && child.isAlive()) {
                requests.writeLong(0);
                requests.flush();
                if (!child.waitFor(10, TimeUnit.SECONDS) || child.exitValue() != 0) {
                    throw new IOException("Worker did not exit cleanly");
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        } finally {
            if (child != null && child.isAlive()) child.destroyForcibly();
            if (jar != null) Files.deleteIfExists(jar);
        }
    }
}
