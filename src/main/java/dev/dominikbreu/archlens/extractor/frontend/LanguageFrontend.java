package dev.dominikbreu.archlens.extractor.frontend;

import java.util.List;

/**
 * Analyzes the sources of one language. An instance serves one indexing job and is closed afterwards;
 * it is not used at all when a workspace has no sources in its language.
 */
public interface LanguageFrontend extends AutoCloseable {

    /**
     * Returns the language this frontend extracts.
     *
     * @return source language
     */
    Language language();

    /**
     * Extracts facts from every module with sources in this frontend's language. Files of other
     * languages are present to resolve references only. A file that cannot be processed is reported in
     * {@link ModuleFacts#failedSources()}; an exception fails all of the frontend's modules.
     *
     * @param modules all modules of the workspace
     * @return one result per module with sources in this language
     */
    List<ModuleFacts> extract(List<FrontendModule> modules);

    /** Releases compiler state. */
    @Override
    void close();
}
