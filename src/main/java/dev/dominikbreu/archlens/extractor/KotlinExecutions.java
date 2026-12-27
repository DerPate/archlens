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

    private final KotlinFlows flows;
    /** How each function runs those of its parameters that are functions. */
    private final Map<Site, Map<String, Set<Run>>> parameters = new HashMap<>();

    private final Map<Started, Started> started = new LinkedHashMap<>();
    private final Map<Site, Set<Trigger>> triggers = new LinkedHashMap<>();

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

    KotlinExecutions(KotlinFlows flows) {
        this.flows = flows;
        settle();
        flows.bodies().forEach((in, body) -> {
            flows.check();
            for (Value value : List.copyOf(body.targets.keySet())) {
                if (value.kind() == ValueKind.FUNCTION) start(in, value);
            }
        });
    }

    /** Lists what runs or registers which function. */
    List<Started> started() {
        return List.copyOf(started.keySet());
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
            boolean isCompose = ComposeLibrary.owns(call.callee().owner());
            String name = ComposeLibrary.name(call);
            runs.add(new Run(
                    // Nothing tells what any other library does with a function.
                    isCompose ? ComposeLibrary.execution(name, to.name()) : Execution.REGISTERED,
                    Map.of(),
                    names(in, given),
                    isCompose ? ComposeLibrary.trigger(name, to.name()) : null));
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
        for (Run run : uses(in, function, 0)) {
            add(in, target, run.how(), run);
            if (run.trigger() != null) {
                triggers.computeIfAbsent(target, _ -> new LinkedHashSet<>()).add(run.trigger());
            }
        }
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

    private void add(Started found) {
        Started known = started.putIfAbsent(found, found);
        if (known != null) {
            found.flow()
                    .forEach((name, taken) -> known.flow()
                            .computeIfAbsent(name, _ -> new LinkedHashSet<>())
                            .addAll(taken));
        }
    }
}
