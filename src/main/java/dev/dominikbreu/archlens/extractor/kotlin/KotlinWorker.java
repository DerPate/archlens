package dev.dominikbreu.archlens.extractor.kotlin;

import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.wire.Frame;
import dev.dominikbreu.archlens.extractor.frontend.wire.FrameChannel;
import dev.dominikbreu.archlens.extractor.frontend.wire.Job;
import dev.dominikbreu.archlens.extractor.frontend.wire.ProtocolException;
import dev.dominikbreu.archlens.extractor.frontend.wire.RecordCodec;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The server's one Kotlin worker process. It starts with the first job, serves one job at a time and
 * stays for later ones until it has been idle for a while. A process that breaks the protocol, misses a deadline or ignores a
 * cancellation is killed, its unfinished results are dropped, and the next job starts another.
 */
public final class KotlinWorker implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(KotlinWorker.class);

    /**
     * How long to wait.
     *
     * @param startup for a new process to announce itself
     * @param job for all results of a job
     * @param cleanup for a job to end after cancellation, and for the process to exit
     * @param idle for another job before the process is ended to free its memory
     */
    record Limits(Duration startup, Duration job, Duration cleanup, Duration idle) {
        static final Limits DEFAULT = new Limits(
                Duration.ofMinutes(1), Duration.ofMinutes(10), Duration.ofSeconds(5), Duration.ofMinutes(10));
    }

    /** Prepares the command that starts a worker. */
    @FunctionalInterface
    interface Command {
        List<String> prepare() throws IOException;

        /** Removes what the command needed, once no process uses it any more. */
        default void dispose() {}
    }

    private final Command command;
    private final Limits limits;
    /** Held for the length of a job. */
    private final ReentrantLock job = new ReentrantLock();
    /** Guards {@link #session} and {@link #closed}; never held while waiting for the worker. */
    private final Object state = new Object();

    private Session session;
    private boolean closed;
    private final AtomicLong jobs = new AtomicLong();

    KotlinWorker(Command command, Limits limits) {
        this.command = command;
        this.limits = limits;
    }

    /**
     * Creates the worker of a packaged server. It ends with this JVM at the latest.
     *
     * @return a worker that has not started yet
     */
    public static KotlinWorker embedded() {
        KotlinWorker worker = new KotlinWorker(new EmbeddedWorker(), Limits.DEFAULT);
        Runtime.getRuntime().addShutdownHook(new Thread(worker::close, "kotlin-worker-shutdown"));
        return worker;
    }

    /**
     * Starts the process without waiting for it, so that it warms up while other work goes on. Does
     * nothing if it is running.
     *
     * @throws IOException if no process can be started
     */
    public void start() throws IOException {
        session();
        endWhenIdle();
    }

    private volatile String compiler;

    /**
     * Analyzes the Kotlin files of a workspace. Interrupt the calling thread to cancel.
     *
     * @param modules all modules of the workspace
     * @return one result per module with Kotlin sources
     * @throws IOException if the job failed; the next call works with a healthy process
     * @throws InterruptedException if the job was cancelled
     */
    public List<ModuleFacts> analyze(List<FrontendModule> modules) throws IOException, InterruptedException {
        job.lockInterruptibly();
        try {
            Session current = session();
            long id = jobs.incrementAndGet();
            try {
                current.awaitReady(limits.startup());
                compiler = current.compiler;
                return current.run(id, modules, limits.job());
            } catch (JobFailure failure) {
                throw new IOException(failure.getMessage());
            } catch (InterruptedException cancelled) {
                if (!current.cancel(id, limits.cleanup())) retire(current);
                throw cancelled;
            } catch (IOException | RuntimeException failure) {
                retire(current);
                throw failure;
            }
        } finally {
            job.unlock();
            endWhenIdle();
        }
    }

    /** Ends the process later unless another job comes first. That job starts a new one if it is late. */
    private void endWhenIdle() {
        long last = jobs.get();
        CompletableFuture.delayedExecutor(limits.idle().toMillis(), TimeUnit.MILLISECONDS)
                .execute(() -> {
                    if (!job.tryLock()) return;
                    try {
                        if (jobs.get() == last) stopSession();
                    } finally {
                        job.unlock();
                    }
                });
    }

    /**
     * Returns the process id.
     *
     * @return id of the running worker, or 0
     */
    public long pid() {
        synchronized (state) {
            return session == null || !session.process.isAlive() ? 0 : session.process.pid();
        }
    }

    /**
     * Returns the version of the Kotlin compiler.
     *
     * @return version the worker last announced, or {@code null} if it has not run
     */
    public String compilerVersion() {
        return compiler;
    }

    /** Ends the process, also during a job, which fails. No further jobs are accepted. */
    @Override
    public void close() {
        synchronized (state) {
            closed = true;
        }
        stopSession();
        command.dispose();
    }

    private void stopSession() {
        Session last;
        synchronized (state) {
            last = session;
            session = null;
        }
        if (last != null) last.stop(limits.cleanup());
    }

    private Session session() throws IOException {
        synchronized (state) {
            if (closed) throw new IOException("The Kotlin worker is closed");
            if (session == null || !session.process.isAlive()) session = new Session(command.prepare());
            return session;
        }
    }

    private void retire(Session broken) {
        LOG.warn("Stopping Kotlin worker {}", broken.process.pid());
        synchronized (state) {
            if (session == broken) session = null;
        }
        broken.kill();
    }

    /** The worker is fine, the job is not. */
    private static final class JobFailure extends Exception {
        private static final long serialVersionUID = 1L;

        private JobFailure(String message) {
            super(message);
        }
    }

    /** What the reading thread saw: a frame, or the end of the stream with its cause. */
    private record Event(Frame frame, IOException end) {}

    /** One process. Pipes are only touched by their own threads, so no wait here can outlast its limit. */
    private static final class Session {
        private final Process process;
        private final FrameChannel channel;
        private final BlockingQueue<Event> events = new ArrayBlockingQueue<>(16);
        private final Thread reader;
        /** Writes in order; a worker that does not read must not block anyone else. */
        private final ExecutorService requests;

        private boolean ready;
        /** Version of the Kotlin compiler, once the worker has announced it. */
        private String compiler;

        private Session(List<String> command) throws IOException {
            process = new ProcessBuilder(command).start();
            channel = new FrameChannel(process.getInputStream(), process.getOutputStream());
            String name = "kotlin-worker-" + process.pid();
            reader = Thread.ofPlatform().daemon().name(name + "-replies").start(this::readReplies);
            Thread.ofPlatform().daemon().name(name + "-log").start(this::copyLog);
            requests = Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name(name + "-requests").factory());
            LOG.info("Started Kotlin worker {}", process.pid());
        }

        private void readReplies() {
            try {
                IOException end = null;
                while (end == null) {
                    try {
                        Frame frame = channel.read();
                        if (frame != null) {
                            events.put(new Event(frame, null));
                            continue;
                        }
                        end = new IOException("The Kotlin worker ended unexpectedly");
                    } catch (IOException failure) {
                        end = failure;
                    }
                }
                events.put(new Event(null, end));
            } catch (InterruptedException _) {
                // Killed. A job may still be waiting, and must learn that nothing more will come.
                events.clear();
                events.add(new Event(null, new IOException("The Kotlin worker was stopped")));
            }
        }

        /** Passes the worker's messages on; the server's stderr is free for logs, its stdout is not. */
        private void copyLog() {
            try (BufferedReader log =
                    new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = log.readLine()) != null; ) LOG.info("{}", line);
            } catch (IOException _) {
                // The process was killed.
            }
        }

        private void awaitReady(Duration limit) throws IOException, InterruptedException {
            if (ready) return;
            Frame first = next(System.nanoTime() + limit.toNanos());
            if (first == null) throw new IOException("The Kotlin worker did not start within " + seconds(limit));
            String[] versions = first.text().split(" ", 2);
            if (first.type() != Frame.Type.READY || !Frame.VERSION.equals(versions[0])) {
                throw new ProtocolException("The Kotlin worker does not speak " + Frame.VERSION);
            }
            if (versions.length > 1) compiler = versions[1];
            ready = true;
        }

        private List<ModuleFacts> run(long id, List<FrontendModule> modules, Duration limit)
                throws IOException, InterruptedException, JobFailure {
            long deadline = System.nanoTime() + limit.toNanos();
            byte[] job = RecordCodec.encode(new Job(modules));
            if (job.length > FrameChannel.MAX_BODY) {
                throw new JobFailure("The description of " + modules.size() + " modules is too large for the Kotlin"
                        + " worker (" + job.length + " bytes); index parts of the workspace separately");
            }
            send(new Frame(Frame.Type.JOB, id, job));
            List<ModuleFacts> facts = new ArrayList<>();
            while (true) {
                Frame frame = next(deadline);
                if (frame == null) {
                    throw new IOException("Kotlin analysis did not finish within " + seconds(limit));
                }
                if (frame.job() != id) throw new ProtocolException("The Kotlin worker answered another job");
                switch (frame.type()) {
                    case FACTS -> facts.add(RecordCodec.decode(ModuleFacts.class, frame.body()));
                    case DONE -> {
                        return ModuleFacts.join(facts);
                    }
                    case FAILED -> throw new JobFailure("Kotlin analysis failed: " + frame.text());
                    default -> throw new ProtocolException("Unexpected " + frame.type() + " frame");
                }
            }
        }

        /** Asks for the job to end and drops what it still sends. Returns whether the worker is idle again. */
        private boolean cancel(long id, Duration limit) {
            if (!ready) return false;
            long deadline = System.nanoTime() + limit.toNanos();
            send(new Frame(Frame.Type.CANCEL, id, new byte[0]));
            try {
                while (true) {
                    Frame frame = next(deadline);
                    if (frame == null || frame.job() != id) return false;
                    switch (frame.type()) {
                        case FACTS -> {}
                        case DONE, CANCELLED, FAILED -> {
                            return true;
                        }
                        default -> {
                            return false;
                        }
                    }
                }
            } catch (IOException | InterruptedException _) {
                return false;
            }
        }

        /** Sends without waiting. If the worker is gone, reading reports it. */
        private void send(Frame frame) {
            requests.execute(() -> {
                try {
                    channel.write(frame);
                } catch (IOException failure) {
                    LOG.debug("The Kotlin worker did not take a request", failure);
                }
            });
        }

        /** Returns the next frame, or {@code null} at the deadline. */
        private Frame next(long deadline) throws IOException, InterruptedException {
            Event event = events.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            if (event == null) return null;
            if (event.end() != null) throw new IOException(event.end().getMessage(), event.end());
            return event.frame();
        }

        private void stop(Duration limit) {
            send(new Frame(Frame.Type.STOP, 0, new byte[0]));
            try {
                if (process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS)) {
                    requests.shutdownNow();
                    return;
                }
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
            kill();
        }

        private void kill() {
            process.destroyForcibly();
            requests.shutdownNow();
            reader.interrupt();
            // Reap it, so that no later job overlaps with it. An interrupted caller must not skip this.
            boolean interrupted = Thread.interrupted();
            try {
                process.waitFor(5, TimeUnit.SECONDS);
            } catch (InterruptedException _) {
                interrupted = true;
            }
            if (interrupted) Thread.currentThread().interrupt();
        }

        private static String seconds(Duration limit) {
            return limit.toSeconds() + " seconds";
        }
    }
}
