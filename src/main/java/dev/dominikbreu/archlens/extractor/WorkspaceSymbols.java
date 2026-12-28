package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.CallableTrait;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.Resolution;
import dev.dominikbreu.archlens.extractor.frontend.ResolutionStatus;
import dev.dominikbreu.archlens.extractor.frontend.Symbol;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKind;
import dev.dominikbreu.archlens.extractor.frontend.SymbolRegistry;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import dev.dominikbreu.archlens.model.ids.AppId;
import dev.dominikbreu.archlens.model.ids.CallableId;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.MethodRef;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Resolves names found in one application against the declarations of all modules and languages. It
 * translates between the registry's module ids and the applications known to the architecture model.
 */
final class WorkspaceSymbols {
    private final SymbolRegistry registry;
    private final Map<AppId, String> modules;
    private final Set<String> scopedKotlin;
    private final Map<String, AppId> applications = new HashMap<>();
    private final Map<CallableId, Symbol> identified = new HashMap<>();
    /** Methods that the Java code of each application calls. */
    private final Map<AppId, Set<String>> calledMethods = new HashMap<>();

    /**
     * Creates a view of an open registry.
     *
     * @param registry declarations of the workspace
     * @param modules registry module id of each application
     */
    WorkspaceSymbols(SymbolRegistry registry, Map<AppId, String> modules) {
        this(registry, modules, Set.of());
    }

    WorkspaceSymbols(SymbolRegistry registry, Map<AppId, String> modules, Set<String> scopedKotlin) {
        this.scopedKotlin = Set.copyOf(scopedKotlin);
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
        return component(resolution.candidates().getFirst());
    }

    /** Names the component of a declared type. A companion object belongs to that of the type around it. */
    ComponentId component(Symbol type) {
        if (type.language() != Language.KOTLIN) return ComponentId.of(type.key().name());
        String name = type.declaration() instanceof TypeDeclaration declared && declared.kind() == TypeKind.COMPANION
                ? declared.owner()
                : type.key().name();
        return kotlinComponent(application(type.module()), name);
    }

    ComponentId kotlinComponent(AppId app, String name) {
        return scopedKotlin.contains(name) ? ComponentId.scoped(app, name) : ComponentId.of(name);
    }

    /**
     * Returns the declarations of the workspace.
     *
     * @return the registry, open for as long as extraction runs
     */
    SymbolRegistry registry() {
        return registry;
    }

    /** Returns the registry module of an application, or {@code null} if it has none. */
    String module(AppId application) {
        return application == null ? null : modules.get(application);
    }

    /** Returns the application of a registry module, or {@code null} if it has none. */
    AppId application(String module) {
        return applications.get(module);
    }

    /** Identifies a function, method or constructor, or returns {@code null} for any other declaration. */
    CallableId identity(Symbol symbol) {
        AppId application = applications.get(symbol.module());
        if (application == null || !(symbol.declaration() instanceof CallableDeclaration)) return null;
        CallableId identity = symbol.callable(application.serialize());
        identified.putIfAbsent(identity, symbol);
        return identity;
    }

    /** Returns the declaration that was given an identity, or {@code null} if none was. */
    Symbol declaration(CallableId identity) {
        return identified.get(identity);
    }

    /** Locates a file of a module, whose facts name it relative to the module. */
    String path(String module, String file) {
        return Path.of(registry.root(module)).resolve(file).toString();
    }

    /**
     * Names the caller of a use, which is the initialization of its component unless a callable makes it.
     *
     * @param module registry module containing the code
     * @param component component containing the code
     * @param from declaration containing the code
     * @return the calling method
     */
    MethodRef caller(String module, ComponentId component, SymbolKey from) {
        AppId application = applications.get(module);
        if (from.kind() != SymbolKind.CALLABLE || application == null) return new MethodRef(component, "<init>");
        return new MethodRef(
                component,
                from.name(),
                CallableId.of(
                        application.serialize(), from.owner(), from.receiver(), from.name(), from.parameterTypes()));
    }

    /**
     * Finds the members a call can reach on a type or, if it declares none of that name, on its supertypes.
     *
     * @param module registry module containing the call
     * @param type receiving type
     * @param name name the caller uses
     * @param arguments number of arguments
     * @param parameterTypes erased types of the arguments or bound parameters
     * @return fitting members; all of the name if none fits; empty if no declaration has the name
     */
    List<Symbol> members(String module, Symbol type, String name, int arguments, List<String> parameterTypes) {
        Set<SymbolKey> visited = new HashSet<>();
        Deque<Symbol> open = new ArrayDeque<>(List.of(type));
        while (!open.isEmpty()) {
            Symbol current = open.poll();
            if (!visited.add(current.key())) continue;
            List<String> owners = new ArrayList<>(List.of(current.key().name()));
            current.declaration().aliases().forEach(alias -> owners.add(alias.name()));
            List<Symbol> named = owners.stream()
                    .flatMap(owner -> registry.callables(module, owner, name).stream())
                    .distinct()
                    .toList();
            if (!named.isEmpty()) {
                List<Symbol> fitting = fitting(named, owners, name, arguments, parameterTypes);
                return fitting.isEmpty() ? named : fitting;
            }
            if (current.declaration() instanceof TypeDeclaration declared) {
                for (String supertype : declared.supertypes()) {
                    Resolution resolution = registry.resolve(module, SymbolKey.type(supertype));
                    if (resolution.status() == ResolutionStatus.RESOLVED) {
                        open.add(resolution.candidates().getFirst());
                    }
                }
            }
        }
        return List.of();
    }

    private static List<Symbol> fitting(
            List<Symbol> named, List<String> owners, String name, int arguments, List<String> parameterTypes) {
        List<Symbol> fitting = named.stream()
                .filter(symbol ->
                        signatures(symbol, owners, name).stream().anyMatch(types -> types.size() == arguments))
                .toList();
        if (fitting.isEmpty()) {
            fitting = named.stream()
                    .filter(symbol -> signatures(symbol, owners, name).stream()
                            .anyMatch(types -> takesVariableArguments(types, arguments)))
                    .toList();
        }
        if (fitting.size() < 2 || parameterTypes == null) return fitting;
        List<Symbol> exact = fitting.stream()
                .filter(symbol -> signatures(symbol, owners, name).contains(parameterTypes))
                .toList();
        return exact.isEmpty() ? fitting : exact;
    }

    /** Lists the parameter types under which a declaration is known by a name. */
    private static List<List<String>> signatures(Symbol symbol, List<String> owners, String name) {
        return Stream.concat(Stream.of(symbol.key()), symbol.declaration().aliases().stream())
                .filter(key -> key.kind() == SymbolKind.CALLABLE
                        && key.receiver() == null
                        && owners.contains(key.owner())
                        && key.name().equals(name))
                .map(SymbolKey::parameterTypes)
                .toList();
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
        List<Symbol> fitting =
                fitting(registry.callables(module, owner, name), List.of(owner), name, arguments, parameterTypes);
        return fitting.size() == 1 ? identity(fitting.getFirst()) : null;
    }

    /**
     * Records the methods that the Java code of an application calls.
     *
     * @param application application with the calls
     * @param methods called methods as {@code type#name}, with the type the caller sees
     */
    void calls(AppId application, Set<String> methods) {
        calledMethods.put(application, methods);
    }

    /**
     * Tells whether Java code of another application calls a method.
     *
     * @param application application that declares the method
     * @param method the method as {@code type#name}
     * @return whether another application calls it
     */
    boolean calledElsewhere(AppId application, String method) {
        return calledMethods.entrySet().stream()
                .anyMatch(calls ->
                        !calls.getKey().equals(application) && calls.getValue().contains(method));
    }

    /**
     * Identifies the code a type inherits under a name, in the nearest superclass or else in an interface.
     *
     * @param from application containing the call
     * @param owner type receiving the call, which has no fitting method itself
     * @param name method name
     * @param arguments number of arguments
     * @param parameterTypes erased parameter types the call was bound to, or {@code null} if unknown
     * @return the identity, or {@code null} unless exactly one method with code fits
     */
    CallableId inherited(AppId from, String owner, String name, int arguments, List<String> parameterTypes) {
        String module = from == null ? null : modules.get(from);
        if (module == null) return null;
        Set<String> visited = new HashSet<>();
        Deque<String> classes = new ArrayDeque<>(List.of(owner));
        Deque<String> interfaces = new ArrayDeque<>();
        while (!classes.isEmpty() || !interfaces.isEmpty()) {
            String current = classes.isEmpty() ? interfaces.poll() : classes.poll();
            if (!visited.add(current)) continue;
            Resolution type = registry.resolve(module, SymbolKey.type(current));
            if (type.status() != ResolutionStatus.RESOLVED
                    || !(type.candidates().getFirst().declaration() instanceof TypeDeclaration declared)) continue;
            if (!current.equals(owner)) {
                List<Symbol> withCode = registry.callables(module, current, name).stream()
                        .filter(symbol -> symbol.declaration() instanceof CallableDeclaration callable
                                && !callable.traits().contains(CallableTrait.ABSTRACT))
                        .toList();
                List<Symbol> fitting = fitting(withCode, List.of(current), name, arguments, parameterTypes);
                if (!fitting.isEmpty()) return fitting.size() == 1 ? identity(fitting.getFirst()) : null;
            }
            for (String supertype : declared.supertypes()) {
                (isInterface(module, supertype) ? interfaces : classes).add(supertype);
            }
        }
        return null;
    }

    private boolean isInterface(String module, String type) {
        return registry.resolve(module, SymbolKey.type(type)).candidates().stream()
                .anyMatch(candidate -> candidate.declaration() instanceof TypeDeclaration declared
                        && declared.kind() == TypeKind.INTERFACE);
    }

    /** An array in last position may be a variable argument list; the facts do not tell. */
    private static boolean takesVariableArguments(List<String> parameters, int arguments) {
        return !parameters.isEmpty() && parameters.getLast().endsWith("[]") && arguments >= parameters.size() - 1;
    }
}
