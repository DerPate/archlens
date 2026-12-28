package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.ResolutionStatus;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import dev.dominikbreu.archlens.model.AppEntry;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.Component;
import dev.dominikbreu.archlens.model.Entrypoint;
import dev.dominikbreu.archlens.model.EntrypointType;
import dev.dominikbreu.archlens.model.IndexReport;
import dev.dominikbreu.archlens.model.SourceInfo;
import dev.dominikbreu.archlens.model.ids.CallableId;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.EntrypointId;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Adds Kotlin declarations to the model: every named type, and every file with functions or properties
 * of its own, is a component. A companion object is part of the type around it.
 */
final class KotlinComponents {
    private final ArchitectureModel model;
    private final WorkspaceSymbols symbols;
    private final Set<ComponentId> known = new HashSet<>();

    /**
     * Creates a writer for one model.
     *
     * @param model model holding the components found so far
     * @param symbols workspace declarations and their component ids
     */
    KotlinComponents(ArchitectureModel model, WorkspaceSymbols symbols) {
        this.model = model;
        this.symbols = symbols;
        model.components.forEach(component -> known.add(component.id));
    }

    /** Decide all names before writing the first component so that project order cannot affect ids. */
    static Set<String> collisions(ArchitectureModel model, Collection<ModuleFacts> modules) {
        Set<String> seen = new HashSet<>();
        model.components.forEach(component -> seen.add(component.id.serialize()));
        model.applications.forEach(app -> seen.add(app.id.serialize()));
        Set<String> shared = new HashSet<>();
        for (ModuleFacts facts : modules) {
            if (facts.language() != Language.KOTLIN) continue;
            for (TypeDeclaration type : facts.types()) {
                String name = type.key().name();
                if (type.kind() != TypeKind.COMPANION && !seen.add(name)) shared.add(name);
            }
        }
        return shared;
    }

    /**
     * Adds the components and main functions of a module.
     *
     * @param facts Kotlin facts of the module
     * @param app application the module belongs to
     * @param mainClass JVM name of the class the build starts, or {@code null}
     * @return files with conflicting declarations within the module
     */
    Set<String> add(ModuleFacts facts, AppEntry app, String mainClass) {
        Set<String> failed = new HashSet<>();
        Set<ComponentId> java = new HashSet<>(app.componentIds);
        Map<SymbolKey, TypeDeclaration> types = new HashMap<>();
        for (TypeDeclaration type : facts.types()) {
            types.putIfAbsent(type.key(), type);
            if (type.kind() == TypeKind.COMPANION) continue;
            for (SymbolKey alias : type.aliases()) {
                if (symbols.registry().resolve(facts.module(), alias).status() == ResolutionStatus.AMBIGUOUS) {
                    collision(app, alias.name(), type.location(), failed);
                }
            }
            Component component = component(type, app);
            if (java.contains(ComponentId.of(type.key().name())) || !known.add(component.id)) {
                collision(app, component.id.serialize(), type.location(), failed);
                continue;
            }
            model.components.add(component);
            app.componentIds.add(component.id);
        }

        Map<SymbolKey, CallableDeclaration> callables = new HashMap<>();
        facts.callables().forEach(callable -> callables.putIfAbsent(callable.key(), callable));
        Set<EntrypointId> mains = new HashSet<>();
        for (SymbolKey main : facts.mains()) {
            TypeDeclaration owner = types.get(SymbolKey.type(main.owner()));
            String component = owner.kind() == TypeKind.COMPANION ? owner.owner() : main.owner();
            // The JVM knows a file by the class generated for it, which is the file's only alias.
            String started =
                    owner.kind() == TypeKind.FILE ? owner.aliases().getFirst().name() : component;

            Entrypoint entrypoint = new Entrypoint();
            entrypoint.componentId = symbols.kotlinComponent(app.id, component);
            if (!known.contains(entrypoint.componentId)) continue;
            entrypoint.id = new EntrypointId(entrypoint.componentId, "main", "");
            if (!mains.add(entrypoint.id)) {
                collision(app, entrypoint.id.serialize(), callables.get(main).location(), failed);
                continue;
            }
            entrypoint.type = EntrypointType.MAIN_METHOD;
            entrypoint.name = "main";
            entrypoint.primary = started.equals(mainClass);
            entrypoint.callable = CallableId.of(
                    app.id.serialize(), main.owner(), main.receiver(), main.name(), main.parameterTypes());
            entrypoint.source = source(callables.get(main).location(), app, "signature", 1.0);
            model.entrypoints.add(entrypoint);
        }
        return failed;
    }

    private void collision(AppEntry app, String id, SourceLocation location, Set<String> failed) {
        failed.add(location.file());
        model.report.diagnostics.add(new IndexReport.Diagnostic(
                app.name,
                "kotlin",
                "error",
                "identity-collision",
                "Multiple declarations in the same module have id " + id,
                location.file(),
                location.line()));
    }

    private Component component(TypeDeclaration type, AppEntry app) {
        String qualifiedName = type.key().name();
        String path = type.location().file();
        String file = path.substring(path.lastIndexOf('/') + 1);
        String simpleName = type.kind() == TypeKind.FILE
                ? file
                : qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1).replace('$', '.');
        String packageName = qualifiedName.length() == simpleName.length()
                ? ""
                : qualifiedName.substring(0, qualifiedName.length() - simpleName.length() - 1);

        Component component = new Component();
        component.id = symbols.kotlinComponent(app.id, qualifiedName);
        component.name = simpleName;
        component.qualifiedName = qualifiedName;
        component.packageName = packageName;
        component.module = app.id;
        component.technology = "kotlin";
        component.language = "kotlin";
        component.type = GenericJavaExtractor.classify(
                qualifiedName,
                type.kind() == TypeKind.FILE
                        ? file.substring(0, file.lastIndexOf('.'))
                        : simpleName.substring(simpleName.lastIndexOf('.') + 1));
        component.stereotypes.add("plain-kotlin");
        component.stereotypes.add(type.kind().name().toLowerCase(Locale.ROOT).replace('_', '-'));
        if (!packageName.isEmpty()) {
            component.stereotypes.add(packageName.substring(packageName.lastIndexOf('.') + 1));
        }
        component.source = source(type.location(), app, "type-relation", 0.55);
        return component;
    }

    private static SourceInfo source(SourceLocation location, AppEntry app, String evidence, double confidence) {
        return new SourceInfo(Path.of(app.rootPath, location.file()).toString(), location.line(), evidence, confidence);
    }
}
