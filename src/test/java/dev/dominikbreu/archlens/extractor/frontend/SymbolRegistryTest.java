package dev.dominikbreu.archlens.extractor.frontend;

import static dev.dominikbreu.archlens.extractor.frontend.FrontendFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class SymbolRegistryTest {

    private static final SymbolKey SAVE = SymbolKey.callable("p.Store", "save", null, List.of("java.lang.String"));

    @Test
    void aJvmAliasAndTheSourceNameReachOneDeclaration() {
        SymbolKey source = SymbolKey.callable("p.Log.kt", "log", null, List.of("kotlin.String"));
        SymbolKey facade = SymbolKey.callable("p.LogKt", "log", null, List.of("java.lang.String"));
        SymbolRegistry registry = SymbolRegistry.of(
                List.of(module("m", List.of(), Language.KOTLIN)),
                List.of(facts("m", Language.KOTLIN, List.of(method(source, "Log.kt", 3, facade)), List.of())));

        Resolution bySource = registry.resolve("m", source);
        assertThat(bySource.status()).isEqualTo(Resolution.Status.RESOLVED);
        assertThat(registry.resolve("m", facade)).isEqualTo(bySource);
        assertThat(bySource.candidates()).singleElement().satisfies(symbol -> {
            assertThat(symbol.key()).isEqualTo(source);
            assertThat(symbol.module()).isEqualTo("m");
            assertThat(symbol.language()).isEqualTo(Language.KOTLIN);
        });
    }

    @Test
    void anAliasCollisionStaysAmbiguousInEveryOrder() {
        SymbolKey first = SymbolKey.callable("p.A.kt", "run", null, List.of());
        SymbolKey second = SymbolKey.callable("p.B.kt", "run", null, List.of());
        SymbolKey facade = SymbolKey.callable("p.Shared", "run", null, List.of());
        CallableDeclaration a = method(first, "A.kt", 1, facade);
        CallableDeclaration b = method(second, "B.kt", 1, facade);
        List<FrontendModule> modules = List.of(module("m", List.of(), Language.KOTLIN));

        Resolution forward = SymbolRegistry.of(modules, List.of(facts("m", Language.KOTLIN, List.of(a, b), List.of())))
                .resolve("m", facade);
        Resolution backward = SymbolRegistry.of(modules, List.of(facts("m", Language.KOTLIN, List.of(b, a), List.of())))
                .resolve("m", facade);

        assertThat(forward.status()).isEqualTo(Resolution.Status.AMBIGUOUS);
        assertThat(forward.candidates()).extracting(Symbol::key).containsExactly(first, second);
        assertThat(backward).isEqualTo(forward);
    }

    @Test
    void overloadsAreDistinct() {
        SymbolKey bytes = SymbolKey.callable("p.Store", "save", null, List.of("byte[]"));
        SymbolRegistry registry = SymbolRegistry.of(
                List.of(module("m", List.of(), Language.JAVA)),
                List.of(facts(
                        "m",
                        Language.JAVA,
                        List.of(method(SAVE, "Store.java", 2), method(bytes, "Store.java", 5)),
                        List.of())));

        assertThat(registry.resolve("m", bytes).candidates())
                .singleElement()
                .satisfies(symbol ->
                        assertThat(symbol.declaration().location().line()).isEqualTo(5));
    }

    @Test
    void identicalNamesResolveByModuleVisibility() {
        List<FrontendModule> modules = List.of(
                module("a", List.of(), Language.JAVA),
                module("b", List.of(), Language.JAVA),
                module("usesA", List.of("a"), Language.JAVA),
                module("usesBoth", List.of("b", "a"), Language.JAVA),
                module("isolated", List.of(), Language.JAVA));
        List<ModuleFacts> facts = List.of(
                facts("b", Language.JAVA, List.of(method(SAVE, "Store.java", 1)), List.of()),
                facts("a", Language.JAVA, List.of(method(SAVE, "Store.java", 1)), List.of()));

        for (List<ModuleFacts> order : List.of(facts, facts.reversed())) {
            SymbolRegistry registry = SymbolRegistry.of(modules, order);

            assertThat(registry.resolve("usesA", SAVE).candidates())
                    .extracting(Symbol::module)
                    .containsExactly("a");
            assertThat(registry.resolve("a", SAVE).candidates())
                    .extracting(Symbol::module)
                    .containsExactly("a");
            assertThat(registry.resolve("usesBoth", SAVE).status()).isEqualTo(Resolution.Status.AMBIGUOUS);
            assertThat(registry.resolve("usesBoth", SAVE).candidates())
                    .extracting(Symbol::module)
                    .containsExactly("a", "b");
            assertThat(registry.resolve("isolated", SAVE)).isEqualTo(Resolution.UNRESOLVED);
        }
    }

    @Test
    void aModulesOwnDeclarationHidesAVisibleOne() {
        SymbolRegistry registry = SymbolRegistry.of(
                List.of(module("a", List.of(), Language.JAVA), module("b", List.of("a"), Language.JAVA)),
                List.of(
                        facts("a", Language.JAVA, List.of(method(SAVE, "Store.java", 1)), List.of()),
                        facts("b", Language.JAVA, List.of(method(SAVE, "Store.java", 1)), List.of())));

        assertThat(registry.resolve("b", SAVE).candidates())
                .extracting(Symbol::module)
                .containsExactly("b");
    }

    @Test
    void aMissingVisibleModuleIsReportedAndResolvesNothing() {
        SymbolRegistry registry = SymbolRegistry.of(List.of(module("a", List.of("gone"), Language.JAVA)), List.of());

        assertThat(registry.missingModules()).containsExactly("gone");
        assertThat(registry.resolve("a", SAVE)).isEqualTo(Resolution.UNRESOLVED);
    }

    @Test
    void factsOfAnUnknownModuleAreRejected() {
        List<ModuleFacts> stray = List.of(facts("other", Language.JAVA, List.of(), List.of()));
        List<FrontendModule> modules = List.of(module("a", List.of(), Language.JAVA));

        assertThatThrownBy(() -> SymbolRegistry.of(modules, stray)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aClosedRegistryAnswersNothing() {
        SymbolRegistry registry = SymbolRegistry.of(List.of(module("a", List.of(), Language.JAVA)), List.of());
        registry.close();

        assertThatThrownBy(() -> registry.resolve("a", SAVE)).isInstanceOf(IllegalStateException.class);
    }
}
