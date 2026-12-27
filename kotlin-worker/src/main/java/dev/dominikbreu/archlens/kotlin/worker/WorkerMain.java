package dev.dominikbreu.archlens.kotlin.worker;

import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.wire.Frame;
import dev.dominikbreu.archlens.extractor.frontend.wire.FrameChannel;
import dev.dominikbreu.archlens.extractor.frontend.wire.Job;
import dev.dominikbreu.archlens.extractor.frontend.wire.RecordCodec;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import kotlin.KotlinVersion;

/**
 * Serves the jobs of one server until it asks to stop or disappears. The main thread listens, so that a
 * cancellation or the loss of the server is noticed while the analysis thread works.
 */
public final class WorkerMain {
    private static final byte[] EMPTY = new byte[0];

    private final FrameChannel channel;
    private final KotlinRuntime runtime;
    private final ExecutorService analysis = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("kotlin-analysis").factory());

    private volatile long cancelled;

    private WorkerMain(FrameChannel channel, KotlinRuntime runtime) {
        this.channel = channel;
        this.runtime = runtime;
    }

    /**
     * Runs the worker on stdin and stdout.
     *
     * @param args the directory this process may use and, if the server dies, has to remove
     * @throws Exception if the worker cannot start
     */
    public static void main(String[] args) throws Exception {
        PrintStream replies = System.out;
        // Whatever compiler code prints must not end up between frames.
        System.setOut(System.err);
        System.setProperty("java.awt.headless", "true");
        Path home = Path.of(args[0]);
        WorkerMain worker = new WorkerMain(new FrameChannel(System.in, replies), KotlinRuntime.create(home));
        boolean asked = worker.serve();
        if (!asked) remove(home);
        System.exit(0);
    }

    /** Returns whether the server asked to stop, as opposed to having disappeared. */
    private boolean serve() throws InterruptedException {
        boolean asked = false;
        try {
            channel.write(Frame.text(Frame.Type.READY, 0, Frame.VERSION + " " + KotlinVersion.CURRENT));
            for (Frame frame; !asked && (frame = channel.read()) != null; ) {
                long id = frame.job();
                byte[] body = frame.body();
                switch (frame.type()) {
                    case JOB -> analysis.execute(() -> work(id, body));
                    case CANCEL -> cancelled = id;
                    case STOP -> asked = true;
                    default -> throw new IOException("Unexpected " + frame.type() + " frame");
                }
            }
        } catch (IOException failure) {
            System.err.println("Kotlin worker: " + failure);
        }
        cancelled = Long.MAX_VALUE;
        analysis.execute(runtime::close);
        analysis.shutdown();
        // A compiler that cannot be interrupted must not outlive the server.
        if (!analysis.awaitTermination(4, TimeUnit.SECONDS))
            Runtime.getRuntime().halt(2);
        return asked;
    }

    private void work(long id, byte[] body) {
        try {
            Frame end;
            try {
                Job job = RecordCodec.decode(Job.class, body);
                for (ModuleFacts facts : runtime.extract(job.modules(), () -> cancelled >= id)) {
                    for (ModuleFacts part : facts.split()) {
                        channel.write(new Frame(Frame.Type.FACTS, id, RecordCodec.encode(part)));
                    }
                }
                end = new Frame(Frame.Type.DONE, id, EMPTY);
            } catch (CancellationException _) {
                end = new Frame(Frame.Type.CANCELLED, id, EMPTY);
            } catch (Exception | LinkageError | StackOverflowError failure) {
                failure.printStackTrace(System.err);
                end = Frame.text(Frame.Type.FAILED, id, failure.toString());
            }
            channel.write(end);
        } catch (IOException _) {
            // The server is gone, which the main thread notices as well.
        }
    }

    /** Removes the files the server left behind, including the JAR this process runs from. */
    private static void remove(Path home) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(home, "*.jar")) {
            for (Path file : files) Files.deleteIfExists(file);
        } catch (IOException _) {
            // Some systems do not let a process delete its own JAR.
        }
        try {
            Files.deleteIfExists(home);
        } catch (IOException _) {
            // Something else is in there.
        }
    }
}
