import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

// Private protocol for trusted, single-source-root M0 fixtures.
final class Standby {
    static void serve(Probe runtime) throws IOException {
        var input = new DataInputStream(System.in);
        var output = new DataOutputStream(System.out);
        var analysis = Executors.newSingleThreadExecutor();
        try {
            output.writeUTF("M0/1");
            output.flush();
            long previous = 0;
            while (true) {
                long id;
                try {
                    id = input.readLong();
                } catch (EOFException lostParent) {
                    break;
                }
                if (id == 0) break;
                if (id <= previous) throw new IOException("Non-increasing job ID");
                previous = id;
                var root = Path.of(input.readUTF());
                analysis.execute(() -> {
                    try {
                        byte[] bytes = runtime.apply(root).getBytes(StandardCharsets.UTF_8);
                        if (bytes.length > 8388608) throw new IOException("Oversized result");
                        output.writeLong(id);
                        output.writeInt(bytes.length);
                        output.write(bytes);
                        output.flush();
                    } catch (Throwable failure) {
                        failure.printStackTrace(System.err);
                        // Signal failure even if the request reader is blocked on the next job.
                        System.out.close();
                    }
                });
            }
        } finally {
            analysis.shutdownNow();
            try {
                if (!analysis.awaitTermination(5, TimeUnit.SECONDS)) {
                    // A wedged compiler after pipe loss must not leave an orphan.
                    Runtime.getRuntime().halt(2);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
        }
    }
}
