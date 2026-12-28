package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.cache.GraphQuery;
import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.FrontendSettings;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceCounts;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceKind;
import dev.dominikbreu.archlens.extractor.frontend.ResolutionStatus;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolReference;
import dev.dominikbreu.archlens.extractor.frontend.SymbolRegistry;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import dev.dominikbreu.archlens.model.AppEntry;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.Entrypoint;
import dev.dominikbreu.archlens.model.EntrypointType;
import dev.dominikbreu.archlens.model.ids.AppId;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.EntrypointId;
import dev.dominikbreu.archlens.model.ids.GraphNodeId;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KotlinLinkerTest {
    private static final SymbolKey MANAGER = SymbolKey.type("app.SubscriptionManager");
    private static final SymbolKey CONNECTION = SymbolKey.type("app.ConnectionManager");
    private static final SymbolKey COMPANION = SymbolKey.type("app.ConnectionManager$Companion");
    private static final SymbolKey SCOPE = SymbolKey.type("kotlinx.coroutines.CoroutineScope");
    private static final SymbolKey CONSTRUCTOR =
            SymbolKey.callable("app.SubscriptionManager", "<init>", null, List.of("app.ConnectionManager"));

    private final ArchitectureModel model = new ArchitectureModel("ws");

    @Test
    void oneDependencyCarriesAllItsOrigins() {
        link(
                reference(CONSTRUCTOR, ReferenceKind.CONSTRUCTOR_PARAMETER, CONNECTION),
                reference(SymbolKey.property(MANAGER.name(), "manager"), ReferenceKind.PROPERTY_TYPE, CONNECTION),
                reference(CONSTRUCTOR, ReferenceKind.CALL, SymbolKey.callable(COMPANION.name(), "of", null, List.of())),
                // What belongs to a type is no dependency of it.
                reference(COMPANION, ReferenceKind.TYPE_USE, CONNECTION));

        assertThat(model.dependencies).singleElement().satisfies(dependency -> {
            assertThat(dependency.id.serialize()).contains("app.SubscriptionManager", "app.ConnectionManager");
            assertThat(dependency.toId).isEqualTo(ComponentId.of("app.ConnectionManager"));
            assertThat(dependency.kind).isEqualTo("field-reference");
            assertThat(dependency.origins).containsExactly("call", "constructor-parameter", "property-type");
            assertThat(dependency.confidence).isEqualTo(0.9);
        });
        assertThat(model.components).hasSize(2);
    }

    @Test
    void uncertainAndUnknownTargetsAddNoCertainty() {
        link(
                new SymbolReference(
                        CONSTRUCTOR,
                        ReferenceKind.PARAMETER_TYPE,
                        SCOPE,
                        ResolutionStatus.UNRESOLVED,
                        false,
                        "x",
                        at()),
                new SymbolReference(
                        CONSTRUCTOR, ReferenceKind.CALL, null, ResolutionStatus.AMBIGUOUS, false, "x()", at()),
                new SymbolReference(
                        CONSTRUCTOR,
                        ReferenceKind.CALL,
                        SymbolKey.callable(CONNECTION.name(), "open", null, List.of()),
                        ResolutionStatus.INFERRED,
                        false,
                        "open(x)",
                        at()));

        assertThat(model.externalTypeUses).isEmpty();
        assertThat(model.components).hasSize(2);
        assertThat(model.dependencies).singleElement().satisfies(dependency -> {
            assertThat(dependency.derivedFrom).isEqualTo("kotlin-inferred");
            assertThat(dependency.confidence).isEqualTo(0.6);
        });
    }

    @Test
    void provenLibraryTypesAreKeptApartFromComponents(@TempDir Path cacheDir) throws Exception {
        link(
                reference(CONSTRUCTOR, ReferenceKind.CONSTRUCTOR_PARAMETER, CONNECTION),
                new SymbolReference(
                        CONSTRUCTOR,
                        ReferenceKind.CONSTRUCTOR_PARAMETER,
                        SCOPE,
                        ResolutionStatus.RESOLVED,
                        true,
                        null,
                        at()),
                new SymbolReference(
                        CONSTRUCTOR,
                        ReferenceKind.CALL,
                        SymbolKey.callable(SCOPE.name(), "cancel", null, List.of()),
                        ResolutionStatus.RESOLVED,
                        true,
                        null,
                        at()));
        new ModelCache(cacheDir.toString()).store(model);

        GraphQuery graph = new ModelCache(cacheDir.toString()).graph();

        GraphNodeId manager = GraphNodeId.of(MANAGER.name());
        assertThat(graph.externalTypeEdges(Set.of(manager))).singleElement().satisfies(edge -> {
            assertThat(edge.fromId()).isEqualTo(manager);
            assertThat(edge.properties()).containsEntry("origins", "call,constructor-parameter");
            assertThat(graph.node(edge.toId())).isInstanceOfSatisfying(GraphQuery.ExternalTypeNode.class, type -> {
                assertThat(type.name()).isEqualTo("CoroutineScope");
                assertThat(type.qualifiedName()).isEqualTo(SCOPE.name());
                assertThat(type.packageName()).isEqualTo("kotlinx.coroutines");
                assertThat(type.matches("coroutines")).isTrue();
            });
        });
        assertThat(graph.allComponentNodes()).hasSize(2);
        assertThat(graph.findNodes("ExternalType", null, Map.of(), 0)).hasSize(1);
        assertThat(graph.dependencyEdges())
                .singleElement()
                .satisfies(edge -> assertThat(edge.properties()).containsEntry("origins", "constructor-parameter"));
        assertThat(graph.component(ComponentId.of(MANAGER.name())).properties()).containsEntry("language", "kotlin");
    }

    @Test
    void aMentionedTypeIsNotExecuted() {
        link(reference(CONSTRUCTOR, ReferenceKind.CONSTRUCTOR_PARAMETER, CONNECTION));
        Entrypoint main = new Entrypoint();
        main.componentId = ComponentId.of(MANAGER.name());
        main.id = new EntrypointId(main.componentId, "main", "");
        main.name = "main";
        main.type = EntrypointType.MAIN_METHOD;

        assertThat(new RuntimeFlowInferrer().infer(main, 5, model, ModelIndex.build(model)).edges)
                .isEmpty();
    }

    private void link(SymbolReference... references) {
        AppEntry app = new AppEntry();
        app.id = AppId.of("shop");
        app.name = "shop";
        app.rootPath = "/work/shop";
        model.applications.add(app);
        FrontendModule module =
                new FrontendModule("m", "/work/shop", List.of(), List.of(), List.of(), FrontendSettings.UNKNOWN);
        ModuleFacts facts = new ModuleFacts(
                "m",
                Language.KOTLIN,
                List.of(
                        new TypeDeclaration(MANAGER, List.of(), TypeKind.CLASS, null, List.of(), at()),
                        new TypeDeclaration(CONNECTION, List.of(), TypeKind.CLASS, null, List.of(), at()),
                        new TypeDeclaration(
                                COMPANION, List.of(), TypeKind.COMPANION, CONNECTION.name(), List.of(), at())),
                List.of(),
                List.of(),
                List.of(references),
                ReferenceCounts.NONE,
                List.of(),
                List.of(),
                List.of());
        WorkspaceSymbols symbols =
                new WorkspaceSymbols(SymbolRegistry.of(List.of(module), List.of(facts)), Map.of(app.id, "m"));
        new KotlinComponents(model, symbols).add(facts, app, null);
        new KotlinLinker(model, symbols, List.of(facts), new IndexRun()).link();
    }

    private static SymbolReference reference(SymbolKey from, ReferenceKind kind, SymbolKey target) {
        return new SymbolReference(from, kind, target, ResolutionStatus.RESOLVED, false, null, at());
    }

    private static SourceLocation at() {
        return new SourceLocation("src/main/kotlin/app/App.kt", 3);
    }
}
