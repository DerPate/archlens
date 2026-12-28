package dev.dominikbreu.archlens.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.Component;
import dev.dominikbreu.archlens.model.ComponentType;
import dev.dominikbreu.archlens.model.Dependency;
import dev.dominikbreu.archlens.model.ExternalTypeUse;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.DependencyId;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Library types are answers about a component, but only appear in a diagram on request. */
class ExternalTypesInToolsTest {
    @TempDir
    Path directory;

    private ModelCache cache;

    @BeforeEach
    void index() throws Exception {
        ArchitectureModel model = new ArchitectureModel("ws");
        component(model, "app.Hub");
        component(model, "app.Store");
        Dependency dependency = new Dependency();
        dependency.fromId = ComponentId.of("app.Hub");
        dependency.toId = ComponentId.of("app.Store");
        dependency.id = DependencyId.of(dependency.fromId, dependency.toId);
        dependency.kind = "field-reference";
        model.dependencies.add(dependency);
        use(model, "app.Hub", "lib.Scope");
        use(model, "app.Store", "lib.Driver");
        cache = new ModelCache(directory.toString());
        cache.store(model);
    }

    @Test
    void dependenciesListTheLibraryTypesWithinTheDepth() {
        GetComponentDependenciesTool tool = new GetComponentDependenciesTool(cache);

        ToolResult near = tool.execute(Map.of("componentId", "app.Hub"));
        assertThat(near.text())
                .contains("Store", "[EXTERNAL_TYPE] lib.Scope [call]")
                .doesNotContain("lib.Driver");
        assertThat((List<?>) near.structured()).hasSize(2);
        assertThat(tool.execute(Map.of("componentId", "app.Hub", "depth", 2)).text())
                .contains("lib.Scope", "lib.Driver");
        assertThat(tool.execute(Map.of("componentId", "app.Hub", "includeExternal", false))
                        .text())
                .contains("Store")
                .doesNotContain("lib.");
    }

    @Test
    void diagramsShowLibraryTypesOnlyOnRequest() {
        RenderComponentDependencyDiagramTool slice = new RenderComponentDependencyDiagramTool(cache);
        assertThat(slice.execute(Map.of("name", "app.Hub")).text()).doesNotContain("Scope");
        assertThat(slice.execute(Map.of("name", "app.Hub", "includeExternalTypes", true))
                        .text())
                .contains("Scope", "Driver", "library");

        RenderArchitectureViewTool view = new RenderArchitectureViewTool(cache);
        assertThat(view.call(Map.of()).text()).contains("Hub").doesNotContain("Scope");
        assertThat(view.call(Map.of("includeExternalTypes", true)).text()).contains("Scope", "Driver", "library");
    }

    private static void component(ArchitectureModel model, String name) {
        Component component = new Component();
        component.id = ComponentId.of(name);
        component.type = ComponentType.SERVICE;
        component.name = name.substring(name.indexOf('.') + 1);
        component.qualifiedName = name;
        model.components.add(component);
    }

    private static void use(ArchitectureModel model, String component, String type) {
        ExternalTypeUse use = new ExternalTypeUse();
        use.componentId = ComponentId.of(component);
        use.type = type;
        use.origins.add("call");
        model.externalTypeUses.add(use);
    }
}
