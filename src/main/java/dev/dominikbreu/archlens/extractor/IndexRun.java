package dev.dominikbreu.archlens.extractor;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;

/**
 * One indexing run as seen from outside: how far it is, and whether it is still wanted. The run itself
 * stays on one thread; {@link #cancel} may be called from any other.
 */
public final class IndexRun {
    /** Parts of a run, in order. */
    public enum Stage {
        /** Compares the inputs with those of the last result. */
        CHANGES("Looking for changes"),
        /** Reads build files and lists source files. */
        DISCOVERY("Finding modules and sources"),
        /** Parses Java and finds components and entrypoints. */
        JAVA_SCAN("Reading Java sources"),
        /** Collects the declarations of all languages. Kotlin is analyzed here. */
        DECLARATIONS("Analyzing declarations"),
        /** Relates components to each other. */
        LINKING("Linking dependencies and calls"),
        /** Traces data from entrypoints. */
        DATA_FLOW("Tracing data flow"),
        /** Infers containers and runtime flows. */
        RUNTIME("Inferring runtime flows"),
        /** Reads deployment files. */
        DEPLOYMENT("Reading deployment files"),
        /** Turns the results into the graph and derives pipelines from it. */
        GRAPH("Building the graph"),
        /** Compares the inputs again, then writes and checks the snapshot. */
        STORAGE("Storing the graph");

        private final String description;

        Stage(String description) {
            this.description = description;
        }

        /**
         * Names the stage in reports.
         *
         * @return lower-case name with hyphens
         */
        public String id() {
            return name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        }
    }

    /** Receives progress. */
    @FunctionalInterface
    public interface Listener {
        /**
         * Reports that work has moved on.
         *
         * @param done stages completed, with a fraction for the current one; never decreases
         * @param total number of stages
         * @param message what is happening
         */
        void progressed(double done, double total, String message);
    }

    private final Listener listener;
    private final Map<String, Long> stageMillis = new LinkedHashMap<>();
    private Stage stage;
    private long stageStart;

    private boolean cancelled;
    private boolean committed;
    /** The run's thread while it waits for something that only an interrupt ends. */
    private Thread waiting;

    /** Creates a run nobody watches. */
    public IndexRun() {
        this((_, _, _) -> {});
    }

    /**
     * Creates a run.
     *
     * @param listener told about progress, on the run's thread
     */
    public IndexRun(Listener listener) {
        this.listener = listener;
    }

    /**
     * Asks the run to end. It does so at its next check, and at once while Kotlin is analyzed. A run whose
     * result is already being activated completes.
     */
    public synchronized void cancel() {
        if (committed) return;
        cancelled = true;
        if (waiting != null) waiting.interrupt();
    }

    /**
     * Tells whether the run was cancelled.
     *
     * @return whether its result is unwanted
     */
    public synchronized boolean isCancelled() {
        return cancelled;
    }

    /**
     * Ends the run here if it was cancelled.
     *
     * @throws CancellationException if so
     */
    public synchronized void check() {
        if (cancelled) throw new CancellationException("Indexing was cancelled");
    }

    /**
     * Passes the last point at which the run can be cancelled.
     *
     * @throws CancellationException if it already was
     */
    public synchronized void commit() {
        check();
        committed = true;
    }

    /**
     * Starts a stage.
     *
     * @param next the stage
     * @throws CancellationException if the run was cancelled
     */
    public void enter(Stage next) {
        synchronized (this) {
            check();
            finishStage();
            stage = next;
            stageStart = System.nanoTime();
        }
        listener.progressed(next.ordinal(), Stage.values().length, next.description);
    }

    /**
     * Reports progress inside a stage.
     *
     * @param done finished parts of the stage
     * @param total number of its parts
     * @param part name of the part that starts now
     * @throws CancellationException if the run was cancelled
     */
    public void step(int done, int total, String part) {
        Stage current;
        synchronized (this) {
            check();
            current = stage;
        }
        listener.progressed(
                current.ordinal() + (double) done / total, Stage.values().length, current.description + ": " + part);
    }

    /**
     * Runs a part that waits for another process, which cancelling interrupts.
     *
     * @param action the part; runs on this thread
     * @param <T> result type
     * @return its result
     * @throws CancellationException if the run was cancelled
     */
    <T> T interruptibly(Supplier<T> action) {
        synchronized (this) {
            check();
            waiting = Thread.currentThread();
        }
        try {
            return action.get();
        } finally {
            synchronized (this) {
                waiting = null;
                // The interrupt was meant for this action, not for whatever the thread does next.
                if (cancelled) Thread.interrupted();
            }
        }
    }

    private synchronized void finishStage() {
        if (stage != null) stageMillis.put(stage.id(), (System.nanoTime() - stageStart) / 1_000_000);
    }

    /**
     * Returns the duration of each stage so far. The current one counts until now.
     *
     * @return milliseconds by stage id, in order
     */
    public synchronized Map<String, Long> stageMillis() {
        finishStage();
        return new LinkedHashMap<>(stageMillis);
    }
}
