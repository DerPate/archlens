package dev.dominikbreu.archlens.extractor.frontend;

import static dev.dominikbreu.archlens.extractor.frontend.FrontendFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ExtractionSessionTest {

    private static final SymbolKey CONTROLLER = SymbolKey.callable("p.Controller", "post", null, List.of());
    private static final SymbolKey SERVICE = SymbolKey.callable("p.Service", "place", null, List.of("kotlin.String"));
    private static final SymbolKey SERVICE_JVM =
            SymbolKey.callable("p.Service", "place", null, List.of("java.lang.String"));
    private static final SymbolKey REPOSITORY =
            SymbolKey.callable("p.Repository", "save", null, List.of("java.lang.String"));

    private final FrontendModule web = module("web", List.of("core"), Language.JAVA);
    private final FrontendModule core = module("core", List.of(), Language.JAVA, Language.KOTLIN);

    private final FakeFrontend java = new FakeFrontend(
            Language.JAVA,
            modules -> List.of(
                    facts(
                            "web",
                            Language.JAVA,
                            List.of(method(CONTROLLER, "A.java", 1)),
                            List.of(call(CONTROLLER, SERVICE_JVM, 2))),
                    facts("core", Language.JAVA, List.of(method(REPOSITORY, "A.java", 1)), List.of())));
    private final FakeFrontend kotlin = new FakeFrontend(
            Language.KOTLIN,
            modules -> List.of(facts(
                    "core",
                    Language.KOTLIN,
                    List.of(method(SERVICE, "B.kt", 1, SERVICE_JVM)),
                    List.of(call(SERVICE, REPOSITORY, 2)))));

    @Test
    void twoFrontendsLinkTheSameWayInAnyOrder() {
        List<String> expected = List.of(
                "core p.Service#place -> RESOLVED core p.Repository#save JAVA",
                "web p.Controller#post -> RESOLVED core p.Service#place KOTLIN");

        assertThat(ExtractionSession.run(List.of(web, core), List.of(java, kotlin), ExtractionSessionTest::link))
                .isEqualTo(expected);
        assertThat(ExtractionSession.run(List.of(core, web), List.of(kotlin, java), ExtractionSessionTest::link))
                .isEqualTo(expected);
    }

    @Test
    void aFrontendWithoutSourcesIsNeverUsed() {
        FrontendModule plain = module("web", List.of(), Language.JAVA);
        FakeFrontend javaOnly = new FakeFrontend(Language.JAVA, modules -> List.of());

        ExtractionSession.run(List.of(plain), List.of(javaOnly, kotlin), extraction -> extraction.facts());

        assertThat(javaOnly.extractions).isEqualTo(1);
        assertThat(kotlin.extractions).isZero();
        assertThat(kotlin.closed).isZero();
    }

    @Test
    void aFailingFrontendLeavesTheOthersResultsAndNamesItsUnits() {
        FakeFrontend broken = new FakeFrontend(Language.KOTLIN, modules -> {
            throw new IllegalStateException("compiler crashed");
        });

        List<ModuleFacts> facts =
                ExtractionSession.run(List.of(web, core), List.of(java, broken), extraction -> extraction.facts());

        assertThat(facts).filteredOn(fact -> fact.language() == Language.JAVA).hasSize(2);
        assertThat(facts)
                .filteredOn(fact -> fact.language() == Language.KOTLIN)
                .singleElement()
                .satisfies(fact -> {
                    assertThat(fact.module()).isEqualTo("core");
                    assertThat(fact.failedSources()).containsExactly("B.kt");
                    assertThat(fact.callables()).isEmpty();
                    assertThat(fact.diagnostics())
                            .singleElement()
                            .satisfies(diagnostic ->
                                    assertThat(diagnostic.message()).contains("compiler crashed"));
                });
        assertThat(broken.closed).isEqualTo(1);
    }

    @Test
    void aModuleTheFrontendDoesNotAnswerForCountsAsFailed() {
        FakeFrontend silent = new FakeFrontend(Language.KOTLIN, modules -> List.of());

        List<ModuleFacts> facts =
                ExtractionSession.run(List.of(core), List.of(silent), extraction -> extraction.facts());

        assertThat(facts)
                .singleElement()
                .satisfies(fact -> assertThat(fact.failedSources()).containsExactly("B.kt"));
    }

    @Test
    void aFailedUnitDoesNotHideTheOthersOfItsModule() {
        FakeFrontend partial = new FakeFrontend(
                Language.KOTLIN,
                modules -> List.of(new ModuleFacts(
                        "core",
                        Language.KOTLIN,
                        List.of(),
                        List.of(method(SERVICE, "B.kt", 1)),
                        List.of(),
                        List.of(),
                        ReferenceCounts.NONE,
                        List.of(),
                        List.of("Broken.kt"),
                        List.of())));

        Resolution resolution = ExtractionSession.run(
                List.of(core),
                List.of(partial),
                extraction -> extraction.registry().resolve("core", SERVICE));

        assertThat(resolution.status()).isEqualTo(ResolutionStatus.RESOLVED);
    }

    @Test
    void everythingIsReleasedAfterSuccessAndAfterAnException() {
        AtomicReference<SymbolRegistry> leaked = new AtomicReference<>();

        ExtractionSession.run(List.of(web, core), List.of(java, kotlin), extraction -> {
            leaked.set(extraction.registry());
            return extraction.facts().size();
        });
        assertReleased(leaked.get(), 1);

        assertThatThrownBy(() -> ExtractionSession.run(List.of(web, core), List.of(java, kotlin), extraction -> {
                    leaked.set(extraction.registry());
                    throw new IllegalStateException("linking failed");
                }))
                .hasMessage("linking failed");
        assertReleased(leaked.get(), 2);
    }

    private void assertReleased(SymbolRegistry registry, int closed) {
        assertThat(java.closed).isEqualTo(closed);
        assertThat(kotlin.closed).isEqualTo(closed);
        assertThatThrownBy(() -> registry.resolve("core", SERVICE)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void frontendsAreClosedBeforeLinkingStarts() {
        ExtractionSession.run(List.of(web, core), List.of(java, kotlin), extraction -> {
            assertThat(List.of(java.closed, kotlin.closed)).containsExactly(1, 1);
            return true;
        });
    }

    @Test
    void cancellationLinksNothing() {
        FakeFrontend cancelled = new FakeFrontend(Language.KOTLIN, modules -> {
            throw new CancellationException("interrupted");
        });

        assertThatThrownBy(() -> ExtractionSession.run(List.of(core), List.of(cancelled), extraction -> {
                    throw new AssertionError("linked");
                }))
                .isInstanceOf(CancellationException.class);
        assertThat(cancelled.closed).isEqualTo(1);
    }

    @Test
    void anErrorStillClosesTheFrontend() {
        FakeFrontend exhausted = new FakeFrontend(Language.JAVA, modules -> {
            throw new OutOfMemoryError("simulated");
        });

        assertThatThrownBy(() -> ExtractionSession.run(List.of(web), List.of(exhausted), extraction -> true))
                .isInstanceOf(OutOfMemoryError.class);
        assertThat(exhausted.closed).isEqualTo(1);
    }

    /** Resolves every reference the way shared linking will. */
    private static List<String> link(Extraction extraction) {
        List<String> links = new ArrayList<>();
        for (ModuleFacts facts : extraction.facts()) {
            for (SymbolReference reference : facts.references()) {
                Resolution resolution = extraction.registry().resolve(facts.module(), reference.target());
                Symbol target = resolution.candidates().getFirst();
                links.add(facts.module() + " " + name(reference.from()) + " -> " + resolution.status() + " "
                        + target.module() + " " + name(target.key()) + " " + target.language());
            }
        }
        return links;
    }

    private static String name(SymbolKey key) {
        return key.owner() + "#" + key.name();
    }
}
