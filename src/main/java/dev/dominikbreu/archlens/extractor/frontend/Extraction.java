package dev.dominikbreu.archlens.extractor.frontend;

import java.util.List;

/**
 * What all frontends found in a workspace, ready for linking.
 *
 * @param registry declarations of all modules and languages, open while linking runs
 * @param facts results ordered by module and language
 */
public record Extraction(SymbolRegistry registry, List<ModuleFacts> facts) {
    /** Copies the facts. */
    public Extraction {
        facts = List.copyOf(facts);
    }
}
