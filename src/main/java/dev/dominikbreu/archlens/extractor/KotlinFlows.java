package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.Invocation;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceKind;
import dev.dominikbreu.archlens.extractor.frontend.Resolution;
import dev.dominikbreu.archlens.extractor.frontend.ResolutionStatus;
import dev.dominikbreu.archlens.extractor.frontend.Symbol;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKind;
import dev.dominikbreu.archlens.extractor.frontend.SymbolReference;
import dev.dominikbreu.archlens.extractor.frontend.SymbolRegistry;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import dev.dominikbreu.archlens.extractor.frontend.Value;
import dev.dominikbreu.archlens.extractor.frontend.ValueFlow;
import dev.dominikbreu.archlens.extractor.frontend.ValueKind;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Follows values through the Kotlin code of a workspace, using what the worker reports about each function.
 * A value is known by a name within one function: that of a parameter or captured variable, {@code this}
 * for the receiver of an extension, or {@code owner#property} for state that code changes after its
 * construction. The result of a library call, and of a function without a known body, is taken to depend
 * on everything the call is given.
 */
final class KotlinFlows {
    /** Follows a parameter's name if what counts is the result of calling it. */
    static final String CALLED = "()";
    /** Results settle after as many rounds as the longest chain of returns; more hardly adds anything. */
    private static final int MOST_ROUNDS = 12;

    private static final Set<String> CHANGES = Set.of(
            "add",
            "addAll",
            "addFirst",
            "addLast",
            "addAndGet",
            "clear",
            "compareAndSet",
            "compute",
            "computeIfAbsent",
            "computeIfPresent",
            "emit",
            "getAndSet",
            "getAndUpdate",
            "merge",
            "offer",
            "offerFirst",
            "offerLast",
            "plusAssign",
            "push",
            "put",
            "putAll",
            "putIfAbsent",
            "remove",
            "removeAll",
            "removeIf",
            "replace",
            "retainAll",
            "send",
            "set",
            "tryEmit",
            "trySend",
            "update",
            "updateAndGet");

    private static final List<String> STATE_LIBRARIES =
            List.of("java.util.", "kotlin.collections", "kotlinx.coroutines", "androidx.compose.runtime");

    private static final Body NOTHING = new Body();

    private final IndexRun run;
    private final SymbolRegistry registry;
    private final Map<Site, Body> bodies = new LinkedHashMap<>();
    private final Map<Site, Set<String>> returns = new HashMap<>();
    /** What a property's name stands for: itself if it is changed, and state it is only a view of. */
    private final Map<Site, Set<String>> state = new HashMap<>();

    /** What properties start with, by the code that sets it. */
    private final Map<Site, Map<Site, Set<Value>>> initial = new LinkedHashMap<>();

    private final Map<String, Site> stateByName = new HashMap<>();
    private final List<Access> accesses = new ArrayList<>();
    private final Map<Named, Site> sites = new HashMap<>();

    /** A declaration of a module. */
    record Site(String module, SymbolKey key) {}

    /** A name as used in a module. */
    private record Named(String module, SymbolKey key) {}

    /** What is known about the code of a function. */
    static final class Body {
        final Map<Integer, Invocation> calls = new HashMap<>();
        final Map<Value, Set<Value>> sources = new LinkedHashMap<>();
        /** Where each value goes. */
        final Map<Value, Set<Value>> targets = new LinkedHashMap<>();
        /** Arguments and receiver of each call. */
        final Map<Integer, Set<Value>> given = new HashMap<>();
    }

    /**
     * Code that reads or changes state.
     *
     * @param in the code
     * @param property the state's property
     * @param sources names of the values it takes over; {@code null} for reading
     * @param line source line
     * @param file source file, or {@code null} if only the line is known
     */
    record Access(Site in, Site property, Set<String> sources, int line, String file) {}

    /**
     * Prepares the facts of a workspace.
     *
     * @param modules facts of all modules; those of other languages are ignored
     * @param symbols declarations of the workspace
     * @param run ends the work if it was cancelled
     */
    KotlinFlows(Collection<ModuleFacts> modules, WorkspaceSymbols symbols, IndexRun run) {
        this.run = run;
        this.registry = symbols.registry();
        List<ModuleFacts> kotlin = modules.stream()
                .filter(facts -> facts.language() == Language.KOTLIN)
                .toList();
        for (ModuleFacts facts : kotlin) {
            for (Invocation call : facts.invocations()) {
                bodies.computeIfAbsent(new Site(facts.module(), call.in()), _ -> new Body())
                        .calls
                        .put(call.call(), call);
            }
            for (ValueFlow flow : facts.flows()) {
                Body body = bodies.computeIfAbsent(new Site(facts.module(), flow.in()), _ -> new Body());
                body.sources
                        .computeIfAbsent(flow.to(), _ -> new LinkedHashSet<>())
                        .add(flow.from());
                body.targets
                        .computeIfAbsent(flow.from(), _ -> new LinkedHashSet<>())
                        .add(flow.to());
                if (flow.to().kind() == ValueKind.ARGUMENT || flow.to().kind() == ValueKind.RECEIVER) {
                    body.given
                            .computeIfAbsent(flow.to().call(), _ -> new LinkedHashSet<>())
                            .add(flow.from());
                }
            }
        }
        List<Access> changes = changes(kotlin);
        settle();
        // What a value consists of is only known now.
        for (Access change : changes) {
            run.check();
            for (Access named : named(change)) accesses.add(named);
        }
        reads(kotlin, changes);
    }

    /** Returns what is known about the code of each function. */
    Map<Site, Body> bodies() {
        return bodies;
    }

    /** Ends the work if it was cancelled. */
    void check() {
        run.check();
    }

    /** Returns what is known about a function, which may be nothing. */
    Body body(Site site) {
        return bodies.getOrDefault(site, NOTHING);
    }

    /** Lists the uses of state. */
    List<Access> accesses() {
        return accesses;
    }

    // ── state ────────────────────────────────────────────────────────────────

    /** Finds the code that changes properties after construction and marks those as state. */
    private List<Access> changes(List<ModuleFacts> modules) {
        List<Access> changes = new ArrayList<>();
        for (ModuleFacts facts : modules) {
            Set<Access> seen = new HashSet<>();
            for (ValueFlow flow : facts.flows()) {
                Site in = new Site(facts.module(), flow.in());
                if (constructs(flow.in())) continue;
                Value changed = flow.to();
                if (changed.kind() == ValueKind.RECEIVER) {
                    if (flow.from().kind() != ValueKind.PROPERTY
                            || !changes(body(in).calls.get(changed.call()))) {
                        continue;
                    }
                    changed = flow.from();
                }
                if (changed.kind() != ValueKind.PROPERTY) continue;
                Site property = site(facts.module(), changed.symbol());
                if (isData(property)) continue;
                Access change = new Access(in, property, null, flow.line(), null);
                if (seen.add(change)) changes.add(change);
            }
        }
        changes.forEach(change -> state.put(change.property(), new LinkedHashSet<>(Set.of(name(change.property())))));
        return changes;
    }

    /** Data moves through the code as a value; it is not where the code keeps things. */
    private boolean isData(Site property) {
        Symbol owner =
                declaration(property.module(), SymbolKey.type(property.key().owner()));
        return owner != null
                && owner.declaration() instanceof TypeDeclaration type
                && (type.kind() == TypeKind.DATA_CLASS || type.kind() == TypeKind.VALUE_CLASS);
    }

    /** Initializers and constructors give a property its first value, which no other code has seen. */
    private static boolean constructs(SymbolKey in) {
        return in.kind() != SymbolKind.CALLABLE || "<init>".equals(in.name());
    }

    private static boolean changes(Invocation call) {
        return call != null
                && call.library()
                && CHANGES.contains(call.callee().name())
                && STATE_LIBRARIES.stream().anyMatch(call.callee().owner()::startsWith);
    }

    /** Names what a change stores, for each state it reaches. */
    private List<Access> named(Access change) {
        Set<String> sources = new LinkedHashSet<>();
        Body body = body(change.in());
        body.sources.forEach((to, from) -> {
            if (to.kind() == ValueKind.PROPERTY
                    && site(change.in().module(), to.symbol()).equals(change.property())) {
                from.forEach(value -> sources.addAll(names(change.in(), value)));
            }
            if (to.kind() == ValueKind.RECEIVER
                    && changes(body.calls.get(to.call()))
                    && from.stream()
                            .anyMatch(value -> value.kind() == ValueKind.PROPERTY
                                    && site(change.in().module(), value.symbol())
                                            .equals(change.property()))) {
                body.sources.forEach((argument, values) -> {
                    if (argument.kind() == ValueKind.ARGUMENT && argument.call() == to.call()) {
                        values.forEach(value -> sources.addAll(contents(change.in(), value)));
                    }
                });
            }
        });
        sources.remove(name(change.property()));
        return List.of(new Access(change.in(), change.property(), sources, change.line(), null));
    }

    private void reads(List<ModuleFacts> modules, List<Access> changes) {
        // Naming a collection in order to change it is not reading it.
        Set<List<Object>> changed = new HashSet<>();
        changes.forEach(change -> changed.add(List.of(change.in(), change.property(), change.line())));
        Set<List<Object>> seen = new HashSet<>();
        for (ModuleFacts facts : modules) {
            for (SymbolReference reference : facts.references()) {
                if (reference.kind() != ReferenceKind.READ
                        || reference.target() == null
                        || reference.library()
                        || reference.target().kind() != SymbolKind.PROPERTY
                        || constructs(reference.from())) continue;
                Site in = new Site(facts.module(), reference.from());
                Site property = site(facts.module(), reference.target());
                if (changed.contains(List.of(in, property, reference.location().line()))) continue;
                for (String name : state.getOrDefault(property, Set.of())) {
                    Site read = stateByName.get(name);
                    if (read == null || !seen.add(List.of(in, read))) continue;
                    accesses.add(new Access(
                            in,
                            read,
                            null,
                            reference.location().line(),
                            reference.location().file()));
                }
            }
        }
    }

    /** Names state as the tracer knows it. */
    private String name(Site property) {
        String name = component(property) + "#" + property.key().name();
        stateByName.putIfAbsent(name, property);
        return name;
    }

    private String component(Site property) {
        Resolution owner = registry.resolve(
                property.module(), SymbolKey.type(property.key().owner()));
        return owner.candidates().isEmpty()
                ? property.key().owner()
                : WorkspaceSymbols.component(owner.candidates().getFirst()).serialize();
    }

    // ── values ───────────────────────────────────────────────────────────────

    /** Finds what functions return and which properties are views of state, each depending on the other. */
    private void settle() {
        bodies.forEach((site, body) -> body.sources.forEach((to, from) -> {
            if (to.kind() == ValueKind.PROPERTY && constructs(site.key())) {
                initial.computeIfAbsent(site(site.module(), to.symbol()), _ -> new LinkedHashMap<>())
                        .computeIfAbsent(site, _ -> new LinkedHashSet<>())
                        .addAll(from);
            }
        }));
        boolean changed = true;
        for (int round = 0; changed && round < MOST_ROUNDS; round++) {
            changed = false;
            for (var entry : bodies.entrySet()) {
                run.check();
                Set<Value> returned = returned(entry.getValue());
                if (returned.isEmpty()) continue;
                Set<String> names = new LinkedHashSet<>();
                returned.forEach(value -> names.addAll(names(entry.getKey(), value)));
                changed |= returns.computeIfAbsent(entry.getKey(), _ -> new LinkedHashSet<>())
                        .addAll(names);
                Site property = property(entry.getKey());
                if (property != null) changed |= view(property, names);
            }
            for (var entry : initial.entrySet()) {
                Set<String> names = new LinkedHashSet<>();
                entry.getValue().forEach((at, values) -> values.forEach(value -> names.addAll(names(at, value))));
                changed |= view(entry.getKey(), names);
            }
        }
    }

    /** Lists what a function returns. The code of a flow hands on what it emits instead. */
    private static Set<Value> returned(Body body) {
        Set<Value> returned = new LinkedHashSet<>(body.sources.getOrDefault(Value.of(ValueKind.RETURN, 0), Set.of()));
        body.sources.forEach((to, from) -> {
            Invocation call = to.kind() == ValueKind.ARGUMENT ? body.calls.get(to.call()) : null;
            if (call == null || !KotlinLibraries.emits(call)) return;
            // Something kept elsewhere has collectors of its own.
            boolean kept = body.sources.getOrDefault(Value.of(ValueKind.RECEIVER, to.call()), Set.of()).stream()
                    .anyMatch(value -> value.kind() == ValueKind.PROPERTY);
            if (!kept) returned.addAll(from);
        });
        return returned;
    }

    private boolean view(Site property, Set<String> names) {
        List<String> shown = names.stream().filter(name -> name.contains("#")).toList();
        return !shown.isEmpty()
                && state.computeIfAbsent(property, _ -> new LinkedHashSet<>()).addAll(shown);
    }

    /** Returns the property an accessor reads, or {@code null}. */
    private static Site property(Site accessor) {
        String name = accessor.key().name();
        return name.startsWith("<get-")
                ? new Site(
                        accessor.module(),
                        new SymbolKey(
                                SymbolKind.PROPERTY,
                                accessor.key().owner(),
                                name.substring(5, name.length() - 1),
                                accessor.key().receiver(),
                                List.of()))
                : null;
    }

    /** Returns what a property starts with, by the code that sets it. */
    Map<Site, Set<Value>> initial(Site property) {
        return initial.getOrDefault(property, Map.of());
    }

    /** Names what a value consists of within a function. */
    Set<String> names(Site in, Value value) {
        return names(in, value, new HashSet<>());
    }

    private Set<String> names(Site in, Value value, Set<Integer> asked) {
        return switch (value.kind()) {
            case PARAMETER -> Set.of(value.name());
            case PROPERTY -> state.getOrDefault(site(in.module(), value.symbol()), Set.of());
            case RESULT -> result(in, value.call(), asked);
            default -> Set.of();
        };
    }

    /** Names what a value consists of, or for a function what it would return. */
    private Set<String> contents(Site in, Value value) {
        return value.kind() == ValueKind.FUNCTION ? result(in, value.symbol(), new HashSet<>()) : names(in, value);
    }

    /** Names what a call returns. Everything adds up, so a call already asked for has nothing more to add. */
    private Set<String> result(Site in, int call, Set<Integer> asked) {
        if (!asked.add(call)) return Set.of();
        Body body = body(in);
        Set<String> names = new LinkedHashSet<>();
        Invocation invocation = body.calls.get(call);
        Set<Value> called = body.sources.getOrDefault(Value.of(ValueKind.INVOKED, call), Set.of());
        Symbol callee =
                invocation == null || invocation.library() ? null : declaration(in.module(), invocation.callee());
        if (callee == null || !hasBody(callee)) {
            if (callee != null && !carries(callee)) return names;
            for (Value given : body.given.getOrDefault(call, Set.of())) names.addAll(given(in, given, asked));
            for (Value function : called) {
                if (function.kind() == ValueKind.PARAMETER) names.add(function.name() + CALLED);
                if (function.kind() == ValueKind.FUNCTION) names.addAll(result(in, function.symbol(), asked));
            }
        } else {
            for (String name : returns.getOrDefault(new Site(callee.module(), callee.key()), Set.of())) {
                if (name.contains("#")) {
                    names.add(name);
                } else if (name.endsWith(CALLED)) {
                    String parameter = name.substring(0, name.length() - CALLED.length());
                    for (Value function : argument(body, call, parameter)) {
                        if (function.kind() == ValueKind.PARAMETER) names.add(function.name() + CALLED);
                        if (function.kind() == ValueKind.FUNCTION) names.addAll(result(in, function.symbol(), asked));
                    }
                } else {
                    for (Value given : argument(body, call, name)) names.addAll(names(in, given, asked));
                }
            }
        }
        return names;
    }

    private Set<String> given(Site in, Value given, Set<Integer> asked) {
        return given.kind() == ValueKind.FUNCTION ? result(in, given.symbol(), asked) : names(in, given, asked);
    }

    /** Names what a function written here returns, as far as it took that over from here. */
    private Set<String> result(Site in, SymbolKey function, Set<Integer> asked) {
        Set<String> names = new LinkedHashSet<>();
        for (String name : returns.getOrDefault(site(in.module(), function), Set.of())) {
            if (name.contains("#")) {
                names.add(name);
            } else {
                body(in).sources
                        .getOrDefault(new Value(ValueKind.CAPTURE, 0, function, name), Set.of())
                        .forEach(value -> names.addAll(names(in, value, asked)));
            }
        }
        return names;
    }

    /** Returns the values given for a parameter; {@code this} is the receiver of an extension. */
    private static Set<Value> argument(Body body, int call, String parameter) {
        Value place = "this".equals(parameter)
                ? Value.of(ValueKind.RECEIVER, call)
                : new Value(ValueKind.ARGUMENT, call, null, parameter);
        return body.sources.getOrDefault(place, Set.of());
    }

    private boolean hasBody(Symbol callee) {
        // An object is made of what its constructor is given.
        return !"<init>".equals(callee.key().name()) && bodies.containsKey(new Site(callee.module(), callee.key()));
    }

    /** Tells whether a function whose code is unknown can return something of what it is given. */
    private static boolean carries(Symbol callee) {
        return !(callee.declaration() instanceof CallableDeclaration declared)
                || !("kotlin.Unit".equals(declared.returnType()) || "kotlin.Boolean".equals(declared.returnType()));
    }

    /** Finds the only declaration of a name, or {@code null}. */
    Symbol declaration(String module, SymbolKey key) {
        Resolution resolution = registry.resolve(module, key);
        return resolution.status() == ResolutionStatus.RESOLVED
                ? resolution.candidates().getFirst()
                : null;
    }

    /** Finds where a name is declared, as far as known. */
    Site site(String module, SymbolKey key) {
        return sites.computeIfAbsent(new Named(module, key), _ -> {
            Symbol declared = declaration(module, key);
            return declared == null ? new Site(module, key) : new Site(declared.module(), declared.key());
        });
    }

    // ── calls ────────────────────────────────────────────────────────────────

    /**
     * Tells which parameters of a callee a call's values reach.
     *
     * @param in calling code
     * @param call number of the call
     * @param into receives the callee's parameters by name in the calling code
     * @param literals receives constant texts by parameter
     */
    void pass(Site in, int call, Map<String, Set<String>> into, Map<String, String> literals) {
        body(in).sources.forEach((to, from) -> {
            if (to.call() != call) return;
            String parameter = to.kind() == ValueKind.RECEIVER ? "this" : to.name();
            if (parameter == null || to.kind() != ValueKind.RECEIVER && to.kind() != ValueKind.ARGUMENT) return;
            connect(in, from, parameter, into);
            if (from.size() == 1 && from.iterator().next().kind() == ValueKind.LITERAL) {
                literals.putIfAbsent(parameter, from.iterator().next().name());
            }
        });
    }

    /** Tells which captured variables of a function hold which values of the code it is written in. */
    void capture(Site in, SymbolKey function, Map<String, Set<String>> into) {
        body(in).sources.forEach((to, from) -> {
            if (to.kind() == ValueKind.CAPTURE && function.equals(to.symbol())) connect(in, from, to.name(), into);
        });
    }

    /** Tells which values a write to a property hands to its setter. */
    void write(Site in, SymbolKey property, String parameter, Map<String, Set<String>> into) {
        connect(in, body(in).sources.getOrDefault(Value.of(ValueKind.PROPERTY, property), Set.of()), parameter, into);
    }

    private void connect(Site in, Set<Value> from, String parameter, Map<String, Set<String>> into) {
        for (Value value : from) {
            for (String name : names(in, value)) {
                // State keeps its name wherever it goes.
                if (!name.endsWith(CALLED)) {
                    into.computeIfAbsent(name, _ -> new LinkedHashSet<>()).add(parameter);
                }
            }
        }
    }
}
