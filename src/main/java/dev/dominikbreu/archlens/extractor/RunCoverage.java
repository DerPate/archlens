package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.frontend.FrontendDiagnostic;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceCounts;
import dev.dominikbreu.archlens.extractor.kotlin.KotlinWorker;
import dev.dominikbreu.archlens.model.IndexReport;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import spoon.Launcher;

/** Fills an indexing report from what the frontends returned. */
final class RunCoverage {
    private static final Logger LOG = LoggerFactory.getLogger(RunCoverage.class);

    private RunCoverage() {}

    /**
     * Adds the coverage and diagnostics of one module in one language.
     *
     * @param facts what the frontend returned
     * @param input what it was given
     * @param module name of the module in the graph
     * @param report report to extend
     * @param conflicts files whose declarations could not be distinguished
     */
    static void add(ModuleFacts facts, FrontendModule input, String module, IndexReport report, Set<String> conflicts) {
        String language = name(facts.language());
        boolean kotlin = facts.language() == Language.KOTLIN;
        int discovered = input.pathsIn(facts.language()).size();
        Set<String> failures = new HashSet<>(facts.failedSources());
        failures.addAll(conflicts);
        int failed = failures.size();
        ReferenceCounts counts = facts.counts();
        report.coverage.add(new IndexReport.Coverage(
                module,
                language,
                kotlin ? input.settings().languageVersion() : null,
                discovered,
                discovered - failed,
                failed,
                // Spoon works without libraries, so an unresolved Java reference would mean nothing.
                kotlin
                        ? new IndexReport.References(
                                counts.resolved(), counts.inferred(), counts.ambiguous(), counts.unresolved())
                        : null));
        for (FrontendDiagnostic found : facts.diagnostics()) {
            report.diagnostics.add(new IndexReport.Diagnostic(
                    module,
                    language,
                    found.severity().name().toLowerCase(Locale.ROOT),
                    found.category(),
                    found.message(),
                    found.location() == null ? null : found.location().file(),
                    found.location() == null ? 0 : found.location().line()));
        }
    }

    /**
     * Adds what holds for the run as a whole, once all coverage is known.
     *
     * @param report report to complete
     * @param worker the Kotlin worker, or {@code null} if Kotlin is left out
     */
    static void describe(IndexReport report, KotlinWorker worker) {
        if (covers(report, Language.JAVA)) {
            report.versions.put("spoon", spoonVersion());
            report.limitations.add("Java sources are analyzed without libraries, so Java references are not counted.");
        }
        if (covers(report, Language.KOTLIN)) {
            String compiler = worker == null ? null : worker.compilerVersion();
            if (compiler != null) report.versions.put("kotlin-compiler", compiler);
            report.limitations.addAll(List.of(
                    "Kotlin code yields components, dependencies, calls, data flow and these entrypoints: main functions,"
                            + " stream collectors and Compose UI. Other frameworks, messaging and persistence are only found in Java.",
                    "What a library does with a Kotlin function it is given is unknown, unless it is an inline"
                            + " function, the JDK, the Kotlin standard library, coroutines or Compose. Calls inside such"
                            + " functions are not followed.",
                    "A call on a Kotlin interface runs every implementation that is a component. Overrides of open"
                            + " methods that have code themselves are not followed.",
                    "The modules of one project are analyzed as if each could see all others."));
            if (report.classpathEntries == 0) {
                report.limitations.add("No classpath was supplied, so Kotlin uses of library types stay unresolved.");
            }
        }
    }

    private static boolean covers(IndexReport report, Language language) {
        return report.coverage.stream().anyMatch(coverage -> coverage.language().equals(name(language)));
    }

    private static String name(Language language) {
        return language.name().toLowerCase(Locale.ROOT);
    }

    private static String spoonVersion() {
        try (InputStream in =
                Launcher.class.getResourceAsStream("/META-INF/maven/fr.inria.gforge.spoon/spoon-core/pom.properties")) {
            if (in != null) {
                Properties properties = new Properties();
                properties.load(in);
                return properties.getProperty("version", "unknown");
            }
        } catch (IOException failure) {
            LOG.debug("Cannot read the version of Spoon", failure);
        }
        return "unknown";
    }
}
