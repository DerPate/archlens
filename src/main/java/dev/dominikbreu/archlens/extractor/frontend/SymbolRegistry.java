package dev.dominikbreu.archlens.extractor.frontend;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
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
    private final Map<MemberName, List<Symbol>> overloads = new HashMap<>();
    private final Set<Language> languages = EnumSet.noneOf(Language.class);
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
        languages.add(symbol.language());
        Set<SymbolKey> names = new HashSet<>(symbol.declaration().aliases());
        names.add(symbol.key());
        for (SymbolKey name : names) {
            symbols.computeIfAbsent(name, _ -> new ArrayList<>()).add(symbol);
        }
        names.stream()
                .filter(name -> name.kind() == SymbolKind.CALLABLE && name.receiver() == null)
                .map(name -> new MemberName(name.owner(), name.name()))
                .distinct()
                .forEach(name ->
                        overloads.computeIfAbsent(name, _ -> new ArrayList<>()).add(symbol));
    }

    /** A callable's owner and name, shared by its overloads. */
    private record MemberName(String owner, String name) {}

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
        FrontendModule module = module(fromModule);
        List<Symbol> candidates = visible(module, symbols.getOrDefault(name, List.of()));
        if (candidates.isEmpty()) return Resolution.UNRESOLVED;
        return new Resolution(
                candidates.size() == 1 ? ResolutionStatus.RESOLVED : ResolutionStatus.AMBIGUOUS, candidates);
    }

    /**
     * Lists the overloads a name stands for in a module, for callers that know a call's arguments but
     * not the parameter types of its target. Visibility works as in {@link #resolve}.
     *
     * @param fromModule id of the module containing the reference
     * @param owner declaring type or source file, or a JVM alias of it
     * @param name simple name
     * @return callables without an extension receiver, in a stable order
     * @throws IllegalStateException if the registry is closed
     * @throws IllegalArgumentException if the module is unknown
     */
    public List<Symbol> callables(String fromModule, String owner, String name) {
        FrontendModule module = module(fromModule);
        return visible(module, overloads.getOrDefault(new MemberName(owner, name), List.of()));
    }

    /**
     * Returns the directory a module's source locations are relative to.
     *
     * @param module id of the module
     * @return absolute path
     * @throws IllegalArgumentException if the module is unknown
     */
    public String root(String module) {
        return module(module).root();
    }

    /**
     * Tells whether the workspace has declarations in a language.
     *
     * @param language the language
     * @return whether any is registered
     */
    public boolean contains(Language language) {
        return languages.contains(language);
    }

    private FrontendModule module(String id) {
        requireOpen();
        FrontendModule module = modules.get(id);
        if (module == null) throw new IllegalArgumentException("Unknown module: " + id);
        return module;
    }

    /** Keeps a module's own declarations, or else those of its visible modules, in a stable order. */
    private static List<Symbol> visible(FrontendModule module, List<Symbol> named) {
        List<Symbol> own = named.stream()
                .filter(symbol -> module.id().equals(symbol.module()))
                .toList();
        List<Symbol> candidates = own.isEmpty()
                ? named.stream()
                        .filter(symbol -> module.visibleModules().contains(symbol.module()))
                        .toList()
                : own;
        return candidates.stream().sorted(Symbol.ORDER).toList();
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
        overloads.clear();
    }
}
