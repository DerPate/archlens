package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.cache.GraphQuery;
import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.CallableKind;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.FrontendSettings;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceCounts;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolRegistry;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import dev.dominikbreu.archlens.model.AppEntry;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.Component;
import dev.dominikbreu.archlens.model.ids.AppId;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KotlinComponentsTest {

    private static final String ARGUMENTS = "kotlin.Array<kotlin.String>";
    private static final SymbolKey MAIN = SymbolKey.callable("app.Main.kt", "main", null, List.of());
    private static final SymbolKey TOOL = SymbolKey.callable("app.Tool$Companion", "main", null, List.of(ARGUMENTS));

    private final ArchitectureModel model = new ArchitectureModel("ws");
    private final AppEntry app = new AppEntry();

    KotlinComponentsTest() {
        app.id = AppId.of("shop");
        app.name = "shop";
        app.rootPath = "/work/shop";
        model.applications.add(app);
    }

    @Test
    void typesAndFilesBecomeComponentsButCompanionsDoNot() {
        new KotlinComponents(model, symbols()).add(facts(), app, null);

        assertThat(model.components)
                .extracting(component -> component.id.serialize() + " " + component.name + " " + component.type)
                .containsExactly(
                        "app.Main.kt Main.kt UNKNOWN",
                        "app.Tool Tool SERVICE",
                        "app.OrderService$Retry OrderService.Retry UNKNOWN",
                        "app.OrderService OrderService SERVICE");
        assertThat(model.components).allSatisfy(component -> {
            assertThat(component.technology).isEqualTo("kotlin");
            assertThat(component.module).isEqualTo(app.id);
            assertThat(component.source.file)
                    .startsWith(Path.of("/work/shop", "src").toString());
        });
        assertThat(model.components.getLast().stereotypes).containsExactly("plain-kotlin", "data-class", "app");
        assertThat(app.componentIds).hasSize(4);
    }

    @Test
    void aTypeAlsoFoundInJavaKeepsItsComponent() {
        Component java = new Component();
        java.id = ComponentId.of("app.Tool");
        java.technology = "java";
        model.components.add(java);
        java.module = app.id;
        app.componentIds.add(java.id);

        assertThat(new KotlinComponents(model, symbols()).add(facts(), app, null))
                .containsExactly(at(7).file());

        assertThat(model.components)
                .filteredOn(component -> component.id.equals(java.id))
                .containsExactly(java);
    }

    @Test
    void mainsAndTheirComponentsSurviveAReload(@TempDir Path cache) throws Exception {
        new KotlinComponents(model, symbols()).add(facts(), app, "app.MainKt");
        ModelCache writer = new ModelCache(cache.toString());
        writer.store(model);
        GraphQuery graph = new ModelCache(cache.toString()).graph();

        assertThat(graph.allEntrypoints())
                .map(GraphQuery.EntrypointNode.class::cast)
                .extracting(node -> node.componentId().serialize() + " " + node.primary() + " "
                        + node.callable().serialize() + " " + node.source().line)
                .containsExactlyInAnyOrder(
                        "app.Main.kt true shop|app.Main.kt#main() 3",
                        "app.Tool false shop|app.Tool$Companion#main(kotlin.Array<kotlin.String>) 9");
        assertThat(((GraphQuery.ComponentNode) graph.component(ComponentId.of("app.Main.kt"))).packageName())
                .isEqualTo("app");
    }

    @Test
    void theMainClassOfACompanionIsTheTypeAroundIt() {
        new KotlinComponents(model, symbols()).add(facts(), app, "app.Tool");

        assertThat(model.entrypoints)
                .filteredOn(entrypoint -> entrypoint.primary)
                .singleElement()
                .satisfies(entrypoint -> assertThat(entrypoint.componentId).isEqualTo(ComponentId.of("app.Tool")));
    }

    private WorkspaceSymbols symbols() {
        FrontendModule module =
                new FrontendModule("m", "/work/shop", List.of(), List.of(), List.of(), FrontendSettings.UNKNOWN);
        return new WorkspaceSymbols(
                SymbolRegistry.of(List.of(module), List.of(facts())),
                Map.of(app.id, "m"),
                KotlinComponents.collisions(model, List.of(facts())));
    }

    @Test
    void namesOnlyTheJvmKnowsLeadToTheComponent() {
        WorkspaceSymbols symbols = symbols();
        assertThat(symbols.aliasedComponent(app.id, "app.MainKt")).isEqualTo(ComponentId.of("app.Main.kt"));
        assertThat(symbols.aliasedComponent(app.id, "app.Tool$Companion")).isEqualTo(ComponentId.of("app.Tool"));
    }

    private static ModuleFacts facts() {
        return new ModuleFacts(
                "m",
                Language.KOTLIN,
                List.of(
                        type("app.Main.kt", TypeKind.FILE, null, 1, SymbolKey.type("app.MainKt")),
                        type("app.Tool", TypeKind.CLASS, null, 7),
                        type("app.Tool$Companion", TypeKind.COMPANION, "app.Tool", 8),
                        type("app.OrderService$Retry", TypeKind.OBJECT, "app.OrderService", 13),
                        type("app.OrderService", TypeKind.DATA_CLASS, null, 12)),
                List.of(main(MAIN, 3), main(TOOL, 9)),
                List.of(),
                List.of(),
                ReferenceCounts.NONE,
                List.of(MAIN, TOOL),
                List.of(),
                List.of());
    }

    private static TypeDeclaration type(String name, TypeKind kind, String owner, int line, SymbolKey... aliases) {
        return new TypeDeclaration(SymbolKey.type(name), List.of(aliases), kind, owner, List.of(), at(line));
    }

    private static CallableDeclaration main(SymbolKey key, int line) {
        return new CallableDeclaration(key, List.of(), CallableKind.FUNCTION, null, List.of(), "kotlin.Unit", at(line));
    }

    private static SourceLocation at(int line) {
        return new SourceLocation("src/main/kotlin/app/Main.kt", line);
    }
}
