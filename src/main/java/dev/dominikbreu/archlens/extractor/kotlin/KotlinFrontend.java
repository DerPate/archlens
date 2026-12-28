package dev.dominikbreu.archlens.extractor.kotlin;

import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.LanguageFrontend;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CancellationException;

/** One indexing job's access to the {@link KotlinWorker}, which outlives it. */
public final class KotlinFrontend implements LanguageFrontend {
    private final KotlinWorker worker;

    /**
     * Creates a frontend.
     *
     * @param worker the server's worker
     */
    public KotlinFrontend(KotlinWorker worker) {
        this.worker = worker;
    }

    /**
     * Names the language the worker analyzes.
     *
     * @return {@link Language#KOTLIN}
     */
    @Override
    public Language language() {
        return Language.KOTLIN;
    }

    /**
     * Has the worker analyze the modules.
     *
     * @param modules all modules of the workspace
     * @return one result per module with Kotlin sources
     * @throws CancellationException if the calling thread was interrupted; it stays interrupted
     */
    @Override
    public List<ModuleFacts> extract(List<FrontendModule> modules) {
        try {
            return worker.analyze(modules);
        } catch (IOException failure) {
            throw new IllegalStateException(failure.getMessage(), failure);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Kotlin analysis was cancelled");
        }
    }

    /** Leaves the worker running for the next job. It has already dropped this one's state. */
    @Override
    public void close() {}
}
