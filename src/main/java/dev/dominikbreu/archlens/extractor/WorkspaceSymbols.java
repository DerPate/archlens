package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.Resolution;
import dev.dominikbreu.archlens.extractor.frontend.ResolutionStatus;
import dev.dominikbreu.archlens.extractor.frontend.Symbol;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolRegistry;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import dev.dominikbreu.archlens.model.ids.AppId;
import dev.dominikbreu.archlens.model.ids.CallableId;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Resolves names found in one application against the declarations of all modules and languages. It
 * translates between the registry's module ids and the applications known to the architecture model.
 */
final class WorkspaceSymbols {
    private final SymbolRegistry registry;
    private final Map<AppId, String> modules;
    private final Map<String, AppId> applications = new HashMap<>();

    /**
     * Creates a view of an open registry.
     *
     * @param registry declarations of the workspace
     * @param modules registry module id of each application
     */
    WorkspaceSymbols(SymbolRegistry registry, Map<AppId, String> modules) {
        this.registry = registry;
        this.modules = Map.copyOf(modules);
        modules.forEach((application, module) -> applications.put(module, application));
    }

    /** Knows no declarations, for analyzing a single Spoon model. */
    static WorkspaceSymbols none() {
        return new WorkspaceSymbols(SymbolRegistry.of(List.<FrontendModule>of(), List.of()), Map.of());
    }

    /**
     * Finds the component behind a type name that is not a component itself, such as the class the
     * Kotlin compiler generates for a file.
     *
     * @param from application containing the reference
     * @param type qualified type name
     * @return the component id, or {@code null} unless exactly one declaration has the name
     */
    ComponentId aliasedComponent(AppId from, String type) {
        String module = from == null ? null : modules.get(from);
        if (module == null) return null;
        Resolution resolution = registry.resolve(module, SymbolKey.type(type));
        if (resolution.status() != ResolutionStatus.RESOLVED) return null;
        // A companion object belongs to the component of the type around it.
        return resolution.candidates().getFirst().declaration() instanceof TypeDeclaration declared
                        && declared.kind() == TypeKind.COMPANION
                ? ComponentId.of(declared.owner())
                : ComponentId.of(resolution.candidates().getFirst().key().name());
    }

    /**
     * Identifies the method a call reaches in a component.
     *
     * @param from application containing the call
     * @param owner type receiving the call
     * @param name method name
     * @param arguments number of arguments
     * @param parameterTypes erased parameter types the call was bound to, or {@code null} if unknown
     * @return the identity, or {@code null} unless exactly one declared method fits
     */
    CallableId method(AppId from, String owner, String name, int arguments, List<String> parameterTypes) {
        String module = from == null ? null : modules.get(from);
        if (module == null) return null;
        List<Symbol> named = registry.callables(module, owner, name);
        List<Symbol> fitting = named.stream()
                .filter(symbol -> parameters(symbol).size() == arguments)
                .toList();
        if (fitting.isEmpty()) {
            fitting = named.stream()
                    .filter(symbol -> takesVariableArguments(parameters(symbol), arguments))
                    .toList();
        }
        if (fitting.size() > 1 && parameterTypes != null) {
            fitting = fitting.stream()
                    .filter(symbol -> parameters(symbol).equals(parameterTypes))
                    .toList();
        }
        if (fitting.size() != 1) return null;
        Symbol target = fitting.getFirst();
        AppId application = applications.get(target.module());
        return application == null ? null : target.callable(application.serialize());
    }

    private static List<String> parameters(Symbol symbol) {
        return ((CallableDeclaration) symbol.declaration()).key().parameterTypes();
    }

    /** An array in last position may be a variable argument list; the facts do not tell. */
    private static boolean takesVariableArguments(List<String> parameters, int arguments) {
        return !parameters.isEmpty() && parameters.getLast().endsWith("[]") && arguments >= parameters.size() - 1;
    }
}
