package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceKind;
import dev.dominikbreu.archlens.extractor.frontend.ResolutionStatus;
import dev.dominikbreu.archlens.extractor.frontend.Symbol;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKind;
import dev.dominikbreu.archlens.extractor.frontend.SymbolReference;
import dev.dominikbreu.archlens.extractor.frontend.SymbolRegistry;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.Dependency;
import dev.dominikbreu.archlens.model.ExternalTypeUse;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.DependencyId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Relates Kotlin components to what their code uses, once the components of all languages are known. */
final class KotlinLinker {
    private final ArchitectureModel model;
    private final SymbolRegistry registry;
    private final Set<ComponentId> components = new HashSet<>();
    private final Map<DependencyId, Dependency> dependencies = new HashMap<>();
    private final Map<ExternalUse, ExternalTypeUse> externalTypes = new HashMap<>();

    /** A component and a library type it uses. */
    private record ExternalUse(ComponentId component, String type) {}

    /**
     * Creates a linker.
     *
     * @param model model with all components
     * @param registry declarations of the workspace
     */
    KotlinLinker(ArchitectureModel model, SymbolRegistry registry) {
        this.model = model;
        this.registry = registry;
        model.components.forEach(component -> components.add(component.id));
        model.dependencies.forEach(dependency -> dependencies.put(dependency.id, dependency));
    }

    /**
     * Adds the dependencies of a module.
     *
     * @param facts Kotlin facts of the module
     */
    void link(ModuleFacts facts) {
        for (SymbolReference reference : facts.references()) {
            ComponentId from = component(facts.module(), typeOf(reference.from()));
            if (from == null || reference.target() == null) continue;
            if (reference.library()) {
                useExternal(from, typeOf(reference.target()), reference.kind());
                continue;
            }
            ComponentId to = component(facts.module(), typeOf(reference.target()));
            if (to != null && !to.equals(from)) depend(from, to, reference);
        }
    }

    /** Names the type or file a declaration belongs to. */
    private static String typeOf(SymbolKey key) {
        return key.kind() == SymbolKind.TYPE ? key.name() : key.owner();
    }

    /** Finds the component a type belongs to, or {@code null} if it is none of the workspace. */
    private ComponentId component(String module, String type) {
        List<Symbol> declared = registry.resolve(module, SymbolKey.type(type)).candidates();
        // Several declarations of one name share a component, as components are known by name.
        ComponentId component = declared.isEmpty()
                ? ComponentId.of(type)
                : declared.getFirst().declaration() instanceof TypeDeclaration declaration
                                && declaration.kind() == TypeKind.COMPANION
                        ? ComponentId.of(declaration.owner())
                        : ComponentId.of(declared.getFirst().key().name());
        return components.contains(component) ? component : null;
    }

    private void depend(ComponentId from, ComponentId to, SymbolReference reference) {
        double confidence =
                switch (reference.status()) {
                    case RESOLVED -> 0.9;
                    case INFERRED -> 0.6;
                    // Another project of the workspace has a component of the imported name.
                    case AMBIGUOUS, UNRESOLVED -> 0.3;
                };
        Dependency dependency = dependencies.computeIfAbsent(DependencyId.of(from, to), id -> {
            Dependency added = new Dependency();
            added.id = id;
            added.fromId = from;
            added.toId = to;
            added.mayExecute = false;
            model.dependencies.add(added);
            return added;
        });
        dependency.origins.add(origin(reference.kind()));
        if (dependency.mayExecute) return;
        dependency.kind = kind(dependency.origins);
        if (confidence > dependency.confidence) {
            dependency.confidence = confidence;
            dependency.derivedFrom = reference.status() == ResolutionStatus.RESOLVED
                    ? "kotlin-analysis"
                    : reference.status() == ResolutionStatus.INFERRED ? "kotlin-inferred" : "name-match";
        }
    }

    private void useExternal(ComponentId from, String type, ReferenceKind kind) {
        externalTypes
                .computeIfAbsent(new ExternalUse(from, type), _ -> {
                    ExternalTypeUse use = new ExternalTypeUse();
                    use.componentId = from;
                    use.type = type;
                    model.externalTypeUses.add(use);
                    return use;
                })
                .origins
                .add(origin(kind));
    }

    private static String origin(ReferenceKind kind) {
        return kind.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /** Names the strongest relationship among several. */
    private static String kind(Set<String> origins) {
        if (origins.contains("property-type")) return "field-reference";
        if (origins.contains("supertype")) return "supertype";
        if (origins.contains("construction")) return "construction";
        if (origins.contains("call") || origins.contains("read") || origins.contains("write")) return "usage";
        return "type-usage";
    }
}
