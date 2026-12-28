package dev.dominikbreu.archlens.extractor.frontend;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs the frontends of one indexing job, registers everything they found and hands it to linking.
 * Frontends are closed before linking starts, and the registry as soon as linking ends, whether or not
 * either succeeds.
 */
public final class ExtractionSession {
    private static final Logger LOG = LoggerFactory.getLogger(ExtractionSession.class);

    private ExtractionSession() {}

    /**
     * Extracts and links a workspace.
     *
     * @param modules all modules, with distinct ids
     * @param frontends one frontend per language; those without sources are left alone
     * @param linker consumes the result; it must not keep the registry
     * @param <T> linking result type
     * @return the linker's result
     * @throws CancellationException if a frontend was cancelled; nothing is linked then
     */
    public static <T> T run(
            List<FrontendModule> modules, List<LanguageFrontend> frontends, Function<Extraction, T> linker) {
        List<ModuleFacts> facts = new ArrayList<>();
        for (LanguageFrontend frontend : frontends) {
            Map<String, FrontendModule> intended = new LinkedHashMap<>();
            for (FrontendModule module : modules) {
                if (!module.pathsIn(frontend.language()).isEmpty()) intended.put(module.id(), module);
            }
            if (!intended.isEmpty()) facts.addAll(extract(frontend, modules, intended));
        }
        facts.sort(Comparator.comparing(ModuleFacts::module).thenComparing(ModuleFacts::language));
        try (SymbolRegistry registry = SymbolRegistry.of(modules, facts)) {
            return linker.apply(new Extraction(registry, facts));
        }
    }

    /** Returns one result per intended module; a module without a usable one counts as failed. */
    private static List<ModuleFacts> extract(
            LanguageFrontend frontend, List<FrontendModule> modules, Map<String, FrontendModule> intended) {
        Language language = frontend.language();
        Map<String, ModuleFacts> results = new LinkedHashMap<>();
        String reason = "The " + language + " frontend returned no result for this module";
        try {
            for (ModuleFacts result : frontend.extract(modules)) {
                if (result.language() != language || !intended.containsKey(result.module())) {
                    throw new IllegalStateException(
                            "Unexpected " + result.language() + " result for module " + result.module());
                }
                if (results.putIfAbsent(result.module(), result) != null) {
                    throw new IllegalStateException("Two results for module " + result.module());
                }
            }
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException failure) {
            LOG.warn("The {} frontend failed", language, failure);
            results.clear();
            reason = "The " + language + " frontend failed: " + failure;
        } finally {
            close(frontend);
        }
        for (FrontendModule module : intended.values()) {
            if (!results.containsKey(module.id())) {
                results.put(module.id(), ModuleFacts.failed(module, language, reason));
            }
        }
        return List.copyOf(results.values());
    }

    /** Closes a frontend. Its results are plain values, so a failure here does not invalidate them. */
    private static void close(LanguageFrontend frontend) {
        try {
            frontend.close();
        } catch (RuntimeException failure) {
            LOG.warn("The {} frontend did not close cleanly", frontend.language(), failure);
        }
    }
}
