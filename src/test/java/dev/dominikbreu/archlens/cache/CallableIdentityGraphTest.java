package dev.dominikbreu.archlens.cache;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.CallableKind;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.FrontendSettings;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceCounts;
import dev.dominikbreu.archlens.extractor.frontend.Resolution;
import dev.dominikbreu.archlens.extractor.frontend.ResolutionStatus;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolRegistry;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.CallEdge;
import dev.dominikbreu.archlens.model.Component;
import dev.dominikbreu.archlens.model.ComponentType;
import dev.dominikbreu.archlens.model.ids.AppId;
import dev.dominikbreu.archlens.model.ids.CallableId;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Identities no Java call graph contains yet: aliases, extensions and constructors. */
class CallableIdentityGraphTest {
    private static final String FILE = "app.Text.kt";
    private static final SymbolKey PLAIN = SymbolKey.callable(FILE, "shout", null, List.of("kotlin.String"));
    private static final SymbolKey EXTENSION = SymbolKey.callable(FILE, "shout", "kotlin.String", List.of());
    private static final SymbolKey CONSTRUCTOR =
            SymbolKey.callable(FILE, CallableId.CONSTRUCTOR, null, List.of("kotlin.Int"));
    private static final SymbolKey FACADE =
            SymbolKey.callable("app.TextKt", "shoutPlain", null, List.of("java.lang.String"));

    @TempDir
    Path temp;

    @Test
    void anAliasAddsNoSecondTargetAndEveryKindOfCallableStaysDistinct() throws Exception {
        FrontendModule module =
                new FrontendModule("work/shop", "/work", List.of(), List.of(), List.of(), FrontendSettings.UNKNOWN);
        ModuleFacts facts = new ModuleFacts(
                "work/shop",
                Language.KOTLIN,
                List.of(),
                List.of(declaration(PLAIN, FACADE), declaration(EXTENSION), declaration(CONSTRUCTOR)),
                List.of(),
                List.of(),
                ReferenceCounts.NONE,
                List.of(),
                List.of(),
                List.of());
        ArchitectureModel model = new ArchitectureModel("ws");
        model.components.add(component("app.JavaCaller"));
        model.components.add(component(FILE));
        CallableId shared;
        try (SymbolRegistry registry = SymbolRegistry.of(List.of(module), List.of(facts))) {
            shared = identity(registry, PLAIN);
            call(model, "fromKotlin", shared, 3);
            call(model, "fromJava", identity(registry, FACADE), 9);
            call(model, "extension", identity(registry, EXTENSION), 4);
            call(model, "constructor", identity(registry, CONSTRUCTOR), 5);
        }
        ModelCache cache = new ModelCache(temp.toString());
        cache.store(model);

        for (GraphQuery graph : List.of(cache.graph(), new ModelCache(temp.toString()).graph())) {
            assertThat(callers(graph, shared)).containsExactlyInAnyOrder("fromKotlin", "fromJava");
            assertThat(callers(graph, CallableId.of("shop", FILE, "kotlin.String", "shout", List.of())))
                    .containsExactly("extension");
            assertThat(callers(graph, CallableId.of("shop", FILE, null, "<init>", List.of("kotlin.Int"))))
                    .containsExactly("constructor");
            assertThat(graph.callables(ComponentId.of(FILE), "shout")).hasSize(2);
        }
    }

    private static CallableDeclaration declaration(SymbolKey key, SymbolKey... aliases) {
        return new CallableDeclaration(
                key, List.of(aliases), CallableKind.FUNCTION, null, List.of(), null, new SourceLocation("Text.kt", 1));
    }

    private static CallableId identity(SymbolRegistry registry, SymbolKey name) {
        Resolution resolution = registry.resolve("work/shop", name);
        assertThat(resolution.status()).isEqualTo(ResolutionStatus.RESOLVED);
        return resolution.candidates().getFirst().callable("shop");
    }

    private static Component component(String name) {
        Component component = new Component();
        component.id = ComponentId.of(name);
        component.name = name;
        component.qualifiedName = name;
        component.type = ComponentType.SERVICE;
        component.module = AppId.of("shop");
        return component;
    }

    private static void call(ArchitectureModel model, String from, CallableId target, int line) {
        CallEdge edge = new CallEdge();
        edge.id = from;
        edge.fromComponentId = ComponentId.of("app.JavaCaller");
        edge.fromMethod = from;
        edge.toComponentId = ComponentId.of(FILE);
        edge.toMethod = "constructor".equals(from) ? CallableId.CONSTRUCTOR : "shout";
        edge.toCallable = target;
        edge.callSiteLines.add(line);
        model.callEdges.add(edge);
    }

    private static List<Object> callers(GraphQuery graph, CallableId target) {
        return graph.callersOf(target).stream()
                .map(edge -> edge.properties().get("fromMethod"))
                .toList();
    }
}
