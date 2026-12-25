import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

// Run in an empty temporary working directory with the combined artifact on the classpath.
final class StandbyTest {
    static void main(String[] args) throws Exception {
        var fixture = Path.of(args[0]);
        var javaRoot = Files.createDirectories(Path.of("java"));
        var kotlin = Files.createDirectories(Path.of("kotlin"));
        Files.copy(fixture.resolve("demo/Transport.java"), javaRoot.resolve("Transport.java"));
        var source = kotlin.resolve("Calls.kt");
        Files.copy(fixture.resolve("demo/Calls.kt"), source);
        reject(2, 0);
        reject(1, -1);
        reject(1, 9000000);
        reject(1, 12);
        long recovered;
        try (var client = new StandbyClient()) {
            if (!client.scan(javaRoot).isEmpty() || client.pid() != 0) throw new AssertionError("Eager launch");
            long pid = 0;
            for (int i = 0; i < 100; i++) {
                boolean mixed = i % 2 == 1;
                var facts = client.scan(mixed ? fixture : kotlin);
                if (i == 0) pid = client.pid();
                if (pid != client.pid() || facts.size() != (mixed ? 2 : 1)
                        || mixed && !facts.getLast().contains("demo.Transport\tsend")) {
                    throw new AssertionError(facts);
                }
                if (i == 9 || i == 99) {
                    System.out.println("job " + (i + 1) + " child " + stats(pid)
                            + " host " + stats(ProcessHandle.current().pid()));
                }
                if (!client.scan(javaRoot).isEmpty() || pid != client.pid()) throw new AssertionError("Java");
            }
            Files.writeString(source, "package changed\nfun edited() = 0\n");
            var changed = client.scan(kotlin);
            if (!changed.equals(java.util.List.of("FILE\tchanged.Calls.kt\tCalls.kt"))) {
                throw new AssertionError(changed);
            }
            System.out.println("100 alternating scans and edit OK pid=" + pid);
            for (boolean cancel : new boolean[] {false, true}) {
                var old = ProcessHandle.of(client.pid()).orElseThrow();
                var failure = new AtomicReference<Exception>();
                var request = Thread.startVirtualThread(() -> {
                    try {
                        client.scan(fixture);
                    } catch (Exception e) {
                        failure.set(e);
                    }
                });
                Thread.sleep(10);
                if (cancel) request.interrupt();
                else old.destroyForcibly();
                request.join(10000);
                if (request.isAlive() || !(cancel ? failure.get() instanceof InterruptedException
                        : failure.get() instanceof IOException)) throw new AssertionError(failure.get());
                old.onExit().get(5, TimeUnit.SECONDS);
                if (client.scan(fixture).size() != 2 || client.pid() == old.pid()) throw new AssertionError();
                System.out.println((cancel ? "Cancel" : "Crash") + " recovered pid=" + client.pid());
            }
            recovered = client.pid();
        }
        if (ProcessHandle.of(recovered).isPresent()) throw new AssertionError("Orphan");
    }

    private static String stats(long pid) throws IOException {
        var path = Path.of("/proc", Long.toString(pid), "status");
        if (!Files.exists(path)) return "unavailable";
        return Files.readAllLines(path).stream()
                .filter(row -> row.startsWith("VmRSS:") || row.startsWith("Threads:"))
                .toList().toString();
    }

    private static void reject(long id, int size) throws IOException {
        var frame = ByteBuffer.allocate(12).putLong(id).putInt(size).array();
        try {
            StandbyClient.readReply(new DataInputStream(new ByteArrayInputStream(frame)), 1);
            throw new AssertionError("Invalid response accepted");
        } catch (IOException expected) {
            // Expected for stale, invalid length or incomplete frames.
        }
    }
}
