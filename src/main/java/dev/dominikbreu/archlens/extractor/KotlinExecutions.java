package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.KotlinFlows.Body;
import dev.dominikbreu.archlens.extractor.KotlinFlows.Site;
import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.CallableTrait;
import dev.dominikbreu.archlens.extractor.frontend.Invocation;
import dev.dominikbreu.archlens.extractor.frontend.Symbol;
import dev.dominikbreu.archlens.extractor.frontend.Value;
import dev.dominikbreu.archlens.extractor.frontend.ValueKind;
import dev.dominikbreu.archlens.model.CallEdge.Execution;
import dev.dominikbreu.archlens.model.EntrypointType;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Finds out when the lambdas and function references of Kotlin code run, by following them to the code that
 * calls them: directly, in another function of the workspace, or in a library. A function kept in a property
 * is not followed.
 */
final class KotlinExecutions {
    private static final int MOST_ROUNDS = 8;
    private static final int MOST_RUNS = 8;
    private static final int DEEPEST = 6;
    /** Name of a parameter that the code does not use. */
    private static final String IGNORED = "_";
    /** What the worker reports for a coroutine that waits until its result is needed. */
    private static final Value LAZY_START = Value.named(ValueKind.LITERAL, "LAZY");

    private final KotlinFlows flows;
    /** How each function runs those of its parameters that are functions. */
    private final Map<Site, Map<String, Set<Run>>> parameters = new HashMap<>();

    private final Map<Started, Started> started = new LinkedHashMap<>();
    private final Map<Site, Collector> collectors = new LinkedHashMap<>();
    private final Map<Site, Set<Trigger>> triggers = new LinkedHashMap<>();
    private final HiveMqCalls messages;

    /**
     * One way a function value runs.
     *
     * @param how when, or {@code null} if at once
     * @param arguments names of the values handed to it, by position
     * @param any names of values that any of its parameters may take over
     * @param trigger what makes a framework run it, or {@code null}
     */
    private record Run(Execution how, Map<Integer, Set<String>> arguments, Set<String> any, Trigger trigger) {
        Run(Execution how, Map<Integer, Set<String>> arguments, Set<String> any) {
            this(how, arguments, any, null);
        }
    }

    /**
     * Code that makes a function run or arranges for it.
     *
     * @param in the code
     * @param function the function
     * @param how when it runs, or {@code null} if at once
     * @param flow parameters of the function by names in the code
     */
    record Started(Site in, Site function, Execution how, Map<String, Set<String>> flow) {
        /**
         * Compares everything but the flow, which grows as more is found.
         *
         * @param other object to compare with
         * @return whether both describe the same code and function
         */
        @Override
        public boolean equals(Object other) {
            return other instanceof Started same
                    && in.equals(same.in)
                    && function.equals(same.function)
                    && how == same.how;
        }

        /**
         * Hashes what {@link #equals(Object)} compares.
         *
         * @return the hash
         */
        @Override
        public int hashCode() {
            return in.hashCode() * 31 + function.hashCode();
        }
    }

    /**
     * A function that runs for each value of a stream that lives on its own.
     *
     * @param function the function
     * @param names the properties by which the code knows the streams, empty if unknown
     * @param streams the properties holding what the streams are made of
     */
    record Collector(Site function, Set<String> names, Set<Site> streams) {}

    /** What a flow is made of: streams that live on their own, and code that runs once it is collected. */
    private static final class Origin {
        final Set<Site> streams = new LinkedHashSet<>();
        final Set<String> names = new LinkedHashSet<>();
        /** Each piece of code with names of the values its captured variables hold. */
        final Map<Site, Map<String, Set<String>>> code = new LinkedHashMap<>();
        /** Whether all of it is code that only runs for a collector. */
        boolean built;

        boolean unknown;
    }

    KotlinExecutions(KotlinFlows flows) {
        this.flows = flows;
        this.messages = new HiveMqCalls(flows);
        settle();
        flows.bodies().forEach((in, body) -> {
            flows.check();
            for (Value value : List.copyOf(body.targets.keySet())) {
                if (value.kind() == ValueKind.FUNCTION) start(in, value);
            }
            for (Invocation call : List.copyOf(body.calls.values())) {
                if (call.library() && KotlinLibraries.collects(call)) collect(in, body, call);
            }
        });
    }

    /** Lists what runs or registers which function. */
    List<Started> started() {
        return List.copyOf(started.keySet());
    }

    /** Lists the functions that streams run. */
    List<Collector> collectors() {
        return List.copyOf(collectors.values());
    }

    /** Lists the functions that a framework runs, with what makes it do so. */
    Map<Site, Set<Trigger>> triggers() {
        return triggers;
    }

    /** Tells whether a function does something in the workspace itself instead of only calling what it is given. */
    boolean acts(Site function) {
        return acts(function, new HashSet<>());
    }

    private boolean acts(Site function, Set<Site> asked) {
        if (!asked.add(function)) return false;
        Body body = flows.body(function);
        return body.calls.values().stream().anyMatch(call -> !call.library())
                || body.targets.values().stream()
                        .flatMap(Set::stream)
                        .anyMatch(value -> value.kind() == ValueKind.PROPERTY)
                || started.keySet().stream()
                        .anyMatch(inner -> inner.in().equals(function) && acts(inner.function(), asked));
    }

    /** Tells whether a function calls another one it is given. */
    boolean handsOn(Site function) {
        return flows.body(function).targets.values().stream()
                .flatMap(Set::stream)
                .anyMatch(value -> value.kind() == ValueKind.INVOKED);
    }

    /** Names the values a function takes itself. A lambda has {@code it} only if it is used. */
    List<String> ownParameters(Site function) {
        Symbol declared = flows.declaration(function.module(), function.key());
        boolean named = declared != null
                && declared.declaration() instanceof CallableDeclaration callable
                && !callable.parameterNames().isEmpty();
        boolean used = flows.body(function).targets.keySet().stream()
                .anyMatch(value -> value.kind() == ValueKind.PARAMETER && "it".equals(value.name()));
        return named || used
                ? parameterNames(declared).stream()
                        .filter(name -> !IGNORED.equals(name))
                        .toList()
                : List.of();
    }

    // ── functions handed on ──────────────────────────────────────────────────

    private void settle() {
        boolean changed = true;
        for (int round = 0; changed && round < MOST_ROUNDS; round++) {
            changed = false;
            for (var entry : flows.bodies().entrySet()) {
                flows.check();
                for (Value value : List.copyOf(entry.getValue().targets.keySet())) {
                    if (value.kind() != ValueKind.PARAMETER) continue;
                    Set<Run> runs = uses(entry.getKey(), value, 0);
                    if (runs.isEmpty()) continue;
                    Set<Run> known = parameters
                            .computeIfAbsent(entry.getKey(), _ -> new HashMap<>())
                            .computeIfAbsent(value.name(), _ -> new LinkedHashSet<>());
                    for (Run run : runs) changed |= known.size() < MOST_RUNS && known.add(run);
                }
            }
        }
    }

    /** Finds how code makes a function value run. */
    private Set<Run> uses(Site in, Value value, int depth) {
        Set<Run> runs = new LinkedHashSet<>();
        if (depth > DEEPEST) return runs;
        Body body = flows.body(in);
        for (Value to : body.targets.getOrDefault(value, Set.of())) {
            switch (to.kind()) {
                case INVOKED -> runs.add(new Run(null, arguments(in, body, to.call()), Set.of()));
                case ARGUMENT -> passed(in, body, to, value, runs);
                case CAPTURE -> captured(in, body, to, depth, runs);
                default -> {}
            }
        }
        return runs;
    }

    private Map<Integer, Set<String>> arguments(Site in, Body body, int call) {
        Map<Integer, Set<String>> arguments = new HashMap<>();
        body.sources.forEach((to, from) -> {
            if (to.kind() != ValueKind.ARGUMENT || to.call() != call || to.name() == null) return;
            if (to.name().startsWith("#"))
                arguments.put(Integer.parseInt(to.name().substring(1)), names(in, from));
        });
        return arguments;
    }

    private Set<String> names(Site in, Set<Value> values) {
        Set<String> names = new LinkedHashSet<>();
        values.forEach(value -> names.addAll(flows.names(in, value)));
        return names;
    }

    private void passed(Site in, Body body, Value to, Value function, Set<Run> runs) {
        Invocation call = body.calls.get(to.call());
        // Another function value takes this one; what that does is unknown.
        if (call == null) {
            runs.add(new Run(Execution.REGISTERED, Map.of(), Set.of()));
            return;
        }
        Symbol callee = call.library() ? null : flows.declaration(in.module(), call.callee());
        if (callee == null) {
            Set<Value> given = new LinkedHashSet<>(body.given.getOrDefault(to.call(), Set.of()));
            given.remove(function);
            Trigger trigger = call.library() ? messages.trigger(in, call) : null;
            if (trigger == null && ComposeLibrary.owns(call.callee().owner())) {
                trigger = ComposeLibrary.trigger(ComposeLibrary.name(call), to.name());
            }
            boolean message = trigger != null && trigger.type() == EntrypointType.MESSAGING_CONSUMER;
            runs.add(new Run(
                    call.library() && !message ? execution(body, call, to, function) : Execution.REGISTERED,
                    Map.of(),
                    names(in, given),
                    trigger));
            return;
        }
        Site target = new Site(callee.module(), callee.key());
        if (!flows.bodies().containsKey(target)) {
            // Only an interface is known, or the function ignores what it is given.
            runs.add(new Run(Execution.REGISTERED, Map.of(), Set.of()));
            return;
        }
        for (Run run : parameters.getOrDefault(target, Map.of()).getOrDefault(to.name(), Set.of())) {
            // What describes a part of the screen does so whenever the whole is described.
            Execution how = run.how() == null && isComposable(callee) ? Execution.COMPOSED : run.how();
            runs.add(translate(run, how, run.trigger(), name -> {
                return names(in, body.sources.getOrDefault(place(to.call(), name), Set.of()));
            }));
        }
    }

    /** Tells when a library runs a function, given what else the calling code does with the call. */
    private static Execution execution(Body body, Invocation call, Value to, Value function) {
        Execution how = KotlinLibraries.execution(call, to.name());
        if (how == Execution.LAUNCHED
                && body.given.getOrDefault(call.call(), Set.of()).contains(LAZY_START)) return Execution.DEFERRED;
        // The worker passes the function of a lazy operation on to those applied to its result.
        boolean needed = how == Execution.DEFERRED
                && body.targets.getOrDefault(function, Set.of()).stream()
                        .filter(target -> target.kind() == ValueKind.RECEIVER)
                        .map(target -> body.calls.get(target.call()))
                        .anyMatch(later -> later != null && later.library() && KotlinLibraries.needsResult(later));
        return needed ? null : how;
    }

    private static boolean isComposable(Symbol callee) {
        return callee.declaration() instanceof CallableDeclaration callable
                && callable.traits().contains(CallableTrait.COMPOSABLE);
    }

    /** A lambda that takes a function over runs it whenever it runs itself. */
    private void captured(Site in, Body body, Value to, int depth, Set<Run> runs) {
        Site lambda = new Site(in.module(), to.symbol());
        Set<Run> inside = parameters.getOrDefault(lambda, Map.of()).getOrDefault(to.name(), Set.of());
        if (inside.isEmpty()) return;
        for (Run around : uses(in, Value.of(ValueKind.FUNCTION, to.symbol()), depth + 1)) {
            for (Run run : inside) {
                boolean event = around.how() == Execution.REGISTERED
                        && (run.how() == null || run.how().runs());
                Trigger trigger = event ? around.trigger() : run.trigger();
                runs.add(translate(run, later(around.how(), run.how()), trigger, name -> {
                    Value place = new Value(ValueKind.CAPTURE, 0, to.symbol(), name);
                    Set<String> names = new LinkedHashSet<>(names(in, body.sources.getOrDefault(place, Set.of())));
                    int position = parameterNames(lambda).indexOf(name);
                    if (position >= 0) {
                        names.addAll(around.arguments().getOrDefault(position, Set.of()));
                        names.addAll(around.any());
                    }
                    return names;
                }));
            }
        }
    }

    private static Run translate(Run run, Execution how, Trigger trigger, Function<String, Set<String>> names) {
        Map<Integer, Set<String>> arguments = new HashMap<>();
        run.arguments().forEach((position, given) -> arguments.put(position, translate(given, names)));
        return new Run(how, arguments, translate(run.any(), names), trigger);
    }

    private static Map<String, Set<String>> visible(
            Map<String, Set<String>> held, Function<String, Set<String>> names) {
        Map<String, Set<String>> visible = new LinkedHashMap<>();
        held.forEach((variable, given) -> visible.put(variable, translate(given, names)));
        return visible;
    }

    /** Names what the captured variables of a function hold in the code it is written in. */
    private Map<String, Set<String>> captured(Site in, Site function) {
        Map<String, Set<String>> captured = new LinkedHashMap<>();
        flows.body(in).sources.forEach((to, from) -> {
            if (to.kind() == ValueKind.CAPTURE && function.key().equals(to.symbol())) {
                captured.put(to.name(), names(in, from));
            }
        });
        return captured;
    }

    /** Returns where a call takes a parameter; {@code this} is the receiver of an extension. */
    private static Value place(int call, String parameter) {
        return "this".equals(parameter)
                ? Value.of(ValueKind.RECEIVER, call)
                : new Value(ValueKind.ARGUMENT, call, null, parameter);
    }

    private static Set<String> translate(Set<String> given, Function<String, Set<String>> names) {
        Set<String> translated = new LinkedHashSet<>();
        given.forEach(name -> translated.addAll(name.contains("#") ? Set.of(name) : names.apply(name)));
        return translated;
    }

    /** What is arranged inside something that itself runs later happens no sooner than either. */
    private static Execution later(Execution one, Execution other) {
        if (one == null) return other;
        return other == null || one.compareTo(other) > 0 ? one : other;
    }

    /** Names a function's parameters; a lambda without any may have {@code it}. */
    private static List<String> parameterNames(Symbol declared) {
        return declared != null
                        && declared.declaration() instanceof CallableDeclaration callable
                        && !callable.parameterNames().isEmpty()
                ? callable.parameterNames()
                : List.of("it");
    }

    private List<String> parameterNames(Site function) {
        return parameterNames(flows.declaration(function.module(), function.key()));
    }

    private void start(Site in, Value function) {
        Site target = flows.site(in.module(), function.symbol());
        // Collecting depends on the flow, not only on the call.
        for (Run run : uses(in, function, 0)) {
            if (run.how() == Execution.COLLECTED && isCollected(in, function)) continue;
            add(in, target, run.how(), run);
            if (run.trigger() != null) {
                triggers.computeIfAbsent(target, _ -> new LinkedHashSet<>()).add(run.trigger());
            }
        }
    }

    private boolean isCollected(Site in, Value function) {
        Body body = flows.body(in);
        return body.targets.getOrDefault(function, Set.of()).stream()
                .anyMatch(to -> to.kind() == ValueKind.ARGUMENT
                        && body.calls.get(to.call()) != null
                        && KotlinLibraries.collects(body.calls.get(to.call())));
    }

    private void add(Site in, Site function, Execution how, Run run) {
        Map<String, Set<String>> flow = new LinkedHashMap<>();
        flows.capture(in, function.key(), flow);
        List<String> names = parameterNames(function);
        for (int i = 0; i < names.size(); i++) {
            if (IGNORED.equals(names.get(i))) continue;
            Set<String> given = new LinkedHashSet<>(run.any());
            given.addAll(run.arguments().getOrDefault(i, Set.of()));
            for (String name : given) {
                if (!name.endsWith(KotlinFlows.CALLED)) {
                    flow.computeIfAbsent(name, _ -> new LinkedHashSet<>()).add(names.get(i));
                }
            }
        }
        add(new Started(in, function, how, flow));
    }

    private void add(Site in, Site function, Execution how, Map<String, Set<String>> held) {
        Map<String, Set<String>> flow = new LinkedHashMap<>();
        held.forEach((variable, names) -> names.forEach(
                name -> flow.computeIfAbsent(name, _ -> new LinkedHashSet<>()).add(variable)));
        add(new Started(in, function, how, flow));
    }

    private void add(Started found) {
        Started known = started.putIfAbsent(found, found);
        if (known != null) {
            found.flow()
                    .forEach((name, taken) -> known.flow()
                            .computeIfAbsent(name, _ -> new LinkedHashSet<>())
                            .addAll(taken));
        }
    }

    // ── streams ──────────────────────────────────────────────────────────────

    private void collect(Site in, Body body, Invocation call) {
        Origin origin = new Origin();
        Set<Value> collected = body.sources.getOrDefault(Value.of(ValueKind.RECEIVER, call.call()), Set.of());
        collected.forEach(value -> trace(in, value, origin, new HashSet<>()));
        Set<Site> own = new LinkedHashSet<>();
        body.sources.forEach((to, from) -> {
            if (to.kind() != ValueKind.ARGUMENT || to.call() != call.call()) return;
            from.stream()
                    .filter(value -> value.kind() == ValueKind.FUNCTION)
                    .forEach(value -> own.add(flows.site(in.module(), value.symbol())));
        });
        Run run = new Run(null, Map.of(), names(in, collected));
        if (origin.built && !origin.unknown && origin.streams.isEmpty()) {
            Execution how = KotlinLibraries.collectsAlongside(call) ? Execution.LAUNCHED : Execution.SUSPENDING;
            own.forEach(function -> add(in, function, how, run));
            origin.code.forEach((function, held) -> add(in, function, how, held));
            return;
        }
        // The stream runs these whenever it has a value, no matter when this code asked for it.
        own.forEach(function -> add(in, function, Execution.COLLECTED, run));
        origin.code.forEach((function, held) -> add(in, function, Execution.COLLECTED, held));
        if (KotlinLibraries.shares(call)) return;
        for (Site function : own.isEmpty() ? origin.code.keySet() : own) {
            if ("<init>".equals(function.key().name())) continue;
            Collector collector = collectors.computeIfAbsent(
                    function, _ -> new Collector(function, new LinkedHashSet<>(), new LinkedHashSet<>()));
            collector.names().addAll(origin.names);
            collector.streams().addAll(origin.streams);
        }
    }

    private void trace(Site in, Value value, Origin origin, Set<List<Object>> visited) {
        if (!visited.add(List.of(in, value))) return;
        switch (value.kind()) {
            case PROPERTY -> property(flows.site(in.module(), value.symbol()), origin, visited);
            case RESULT -> result(in, value.call(), origin, visited);
            case PARAMETER -> origin.unknown = true;
            default -> {}
        }
    }

    /** A property holds a stream, unless all it holds is a description of a flow or another stream. */
    private void property(Site property, Origin origin, Set<List<Object>> visited) {
        Origin held = new Origin();
        flows.initial(property).forEach((in, values) -> values.forEach(value -> trace(in, value, held, visited)));
        if (held.streams.isEmpty() && !held.built) {
            origin.streams.add(property);
            origin.names.add(property.key().name());
        } else {
            origin.streams.addAll(held.streams);
            if (!held.streams.isEmpty()) origin.names.add(property.key().name());
            origin.built |= held.built;
        }
        // State is what other code can still see of the variables around the code.
        held.code.forEach((function, names) -> origin.code.put(function, visible(names, _ -> Set.of())));
    }

    private void result(Site in, int number, Origin origin, Set<List<Object>> visited) {
        Body body = flows.body(in);
        Invocation call = body.calls.get(number);
        if (call == null) {
            origin.unknown = true;
            return;
        }
        Symbol callee = call.library() ? null : flows.declaration(in.module(), call.callee());
        if (callee == null) {
            if (KotlinLibraries.buildsFlow(call)) origin.built = true;
            Set<Value> objects = body.sources.getOrDefault(Value.of(ValueKind.RECEIVER, number), Set.of());
            for (Value given : body.given.getOrDefault(number, Set.of())) {
                if (given.kind() == ValueKind.FUNCTION) {
                    if (KotlinLibraries.execution(call, null) == Execution.DEFERRED) {
                        Site code = flows.site(in.module(), given.symbol());
                        origin.code.put(code, captured(in, code));
                    }
                } else if (objects.contains(given) || KotlinLibraries.joins(call)) {
                    // A flow that is a parameter could be anything.
                    trace(in, given, origin, visited);
                }
            }
            return;
        }
        Site target = new Site(callee.module(), callee.key());
        Set<Value> returned = flows.body(target).sources.getOrDefault(Value.of(ValueKind.RETURN, 0), Set.of());
        if (returned.isEmpty()) origin.unknown = true;
        for (Value value : returned) {
            if (value.kind() != ValueKind.PARAMETER) {
                Origin inside = new Origin();
                trace(target, value, inside, visited);
                origin.streams.addAll(inside.streams);
                origin.names.addAll(inside.names);
                origin.built |= inside.built;
                origin.unknown |= inside.unknown;
                inside.code.forEach((function, names) -> origin.code.put(
                        function,
                        visible(names, name -> names(in, body.sources.getOrDefault(place(number, name), Set.of())))));
                continue;
            }
            body.sources
                    .getOrDefault(place(number, value.name()), Set.of())
                    .forEach(given -> trace(in, given, origin, visited));
        }
    }
}
