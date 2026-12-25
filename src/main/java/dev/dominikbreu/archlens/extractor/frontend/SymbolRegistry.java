package dev.dominikbreu.archlens.extractor.frontend;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * All declarations of one workspace, by canonical name and JVM alias. It is complete from the start, so
 * no reference can be resolved before every module and language is registered. It lives for one indexing
 * run only.
 */
public final class SymbolRegistry implements AutoCloseable {

    private final Map<String, FrontendModule> modules = new HashMap<>();
    private final Map<SymbolKey, List<Symbol>> symbols = new HashMap<>();
    private boolean closed;

    private SymbolRegistry() {}

    /**
     * Registers the declarations of a workspace.
     *
     * @param modules all modules, with distinct ids
     * @param facts results of all frontends, in any order
     * @return the complete registry
     * @throws IllegalArgumentException if a module id occurs twice or facts belong to no module
     */
    public static SymbolRegistry of(Collection<FrontendModule> modules, Collection<ModuleFacts> facts) {
        SymbolRegistry registry = new SymbolRegistry();
        for (FrontendModule module : modules) {
            if (registry.modules.putIfAbsent(module.id(), module) != null) {
                throw new IllegalArgumentException("Module id is not unique: " + module.id());
            }
        }
        for (ModuleFacts result : facts) {
            if (!registry.modules.containsKey(result.module())) {
                throw new IllegalArgumentException("Facts for an unknown module: " + result.module());
            }
            result.declarations()
                    .forEach(declaration ->
                            registry.register(new Symbol(result.module(), result.language(), declaration)));
        }
        return registry;
    }

    private void register(Symbol symbol) {
        Set<SymbolKey> names = new HashSet<>(symbol.declaration().aliases());
        names.add(symbol.key());
        for (SymbolKey name : names) {
            symbols.computeIfAbsent(name, _ -> new ArrayList<>()).add(symbol);
        }
    }

    /**
     * Finds the declaration a name refers to in a module. The module's own declarations come first, as
     * on a compiler's classpath, then those of its visible modules. Several matches stay ambiguous.
     *
     * @param fromModule id of the module containing the reference
     * @param name canonical key or alias
     * @return the resolution
     * @throws IllegalStateException if the registry is closed
     * @throws IllegalArgumentException if the module is unknown
     */
    public Resolution resolve(String fromModule, SymbolKey name) {
        requireOpen();
        FrontendModule module = modules.get(fromModule);
        if (module == null) throw new IllegalArgumentException("Unknown module: " + fromModule);
        List<Symbol> named = symbols.getOrDefault(name, List.of());
        List<Symbol> own = named.stream()
                .filter(symbol -> fromModule.equals(symbol.module()))
                .toList();
        List<Symbol> candidates = own.isEmpty()
                ? named.stream()
                        .filter(symbol -> module.visibleModules().contains(symbol.module()))
                        .toList()
                : own;
        if (candidates.isEmpty()) return Resolution.UNRESOLVED;
        return new Resolution(
                candidates.size() == 1 ? Resolution.Status.RESOLVED : Resolution.Status.AMBIGUOUS,
                candidates.stream().sorted(Symbol.ORDER).toList());
    }

    /**
     * Lists modules that others are meant to see but that are not part of the workspace. References to
     * them stay unresolved.
     *
     * @return missing module ids, sorted
     * @throws IllegalStateException if the registry is closed
     */
    public List<String> missingModules() {
        requireOpen();
        return modules.values().stream()
                .flatMap(module -> module.visibleModules().stream())
                .filter(id -> !modules.containsKey(id))
                .distinct()
                .sorted()
                .toList();
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("The symbol registry is closed");
    }

    /** Drops all declarations. */
    @Override
    public void close() {
        closed = true;
        modules.clear();
        symbols.clear();
    }
}
