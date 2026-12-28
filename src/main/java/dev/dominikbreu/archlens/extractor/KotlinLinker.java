package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.CallableTrait;
import dev.dominikbreu.archlens.extractor.frontend.Invocation;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.PropertyDeclaration;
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
import dev.dominikbreu.archlens.extractor.objectflow.ObjectFlowEvidence;
import dev.dominikbreu.archlens.extractor.objectflow.ObjectFlowIndex;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.CallEdge;
import dev.dominikbreu.archlens.model.Dependency;
import dev.dominikbreu.archlens.model.Entrypoint;
import dev.dominikbreu.archlens.model.EntrypointType;
import dev.dominikbreu.archlens.model.ExternalTypeUse;
import dev.dominikbreu.archlens.model.FieldAccess;
import dev.dominikbreu.archlens.model.SourceInfo;
import dev.dominikbreu.archlens.model.ids.AppId;
import dev.dominikbreu.archlens.model.ids.CallableId;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.DependencyId;
import dev.dominikbreu.archlens.model.ids.EntrypointId;
import dev.dominikbreu.archlens.model.ids.FieldAccessId;
import dev.dominikbreu.archlens.model.ids.FieldBinding;
import dev.dominikbreu.archlens.model.ids.FieldRef;
import dev.dominikbreu.archlens.model.ids.MethodRef;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** Relates Kotlin components to what their code uses, once the components of all languages are known. */
final class KotlinLinker {
    /** More implementations than this make an interface a general extension point. */
    private static final int MOST_IMPLEMENTATIONS = 5;

    private final ArchitectureModel model;
    private final WorkspaceSymbols symbols;
    private final SymbolRegistry registry;
    private final Collection<ModuleFacts> facts;
    private final KotlinFlows flows;
    private final Set<ComponentId> components = new HashSet<>();
    private final Map<DependencyId, Dependency> dependencies = new HashMap<>();
    private final Map<ExternalUse, ExternalTypeUse> externalTypes = new HashMap<>();
    private final Map<String, CallEdge> calls = new HashMap<>();
    /** Called methods whose code a subtype can supply. */
    private final Map<CallableId, Symbol> openMethods = new LinkedHashMap<>();
    /** Technology of each application, which tells what its components are. */
    private final Map<AppId, String> technologies = new HashMap<>();

    private final Map<String, FrameworkComponents> rules = new HashMap<>();
    private final Map<String, ModuleFacts> kotlin = new HashMap<>();
    private Map<KotlinFlows.Site, List<Symbol>> subtypes;

    /** A component and a library type it uses. */
    private record ExternalUse(ComponentId component, String type) {}

    /**
     * Creates a linker.
     *
     * @param model model with all components
     * @param symbols declarations of the workspace
     * @param facts facts of all modules and languages
     * @param run ends the work if it was cancelled
     */
    KotlinLinker(ArchitectureModel model, WorkspaceSymbols symbols, Collection<ModuleFacts> facts, IndexRun run) {
        this.model = model;
        this.symbols = symbols;
        this.registry = symbols.registry();
        this.facts = facts;
        this.flows = new KotlinFlows(facts, symbols, run);
        facts.stream()
                .filter(module -> module.language() == Language.KOTLIN)
                .forEach(module -> kotlin.put(module.module(), module));
        model.components.forEach(component -> components.add(component.id));
        model.applications.forEach(application -> technologies.put(application.id, application.technology));
        model.dependencies.forEach(dependency -> dependencies.put(dependency.id, dependency));
    }

    /** Adds everything Kotlin code uses. */
    void link() {
        facts.stream().filter(module -> module.language() == Language.KOTLIN).forEach(this::link);
        KotlinExecutions executions = new KotlinExecutions(flows);
        executions.started().forEach(this::run);
        executions.collectors().forEach(collector -> collector(collector, executions));
        executions.triggers().forEach((function, triggers) -> triggered(function, triggers, executions));
        flows.accesses().forEach(this::access);
        complete();
    }

    /** Adds the dependencies and calls of a module. */
    private void link(ModuleFacts facts) {
        for (SymbolReference reference : facts.references()) {
            ComponentId from = component(facts.module(), typeOf(reference.from()));
            if (from == null || reference.target() == null) continue;
            if (reference.library()) {
                useExternal(from, typeOf(reference.target()), reference.kind());
                continue;
            }
            ComponentId to = component(facts.module(), typeOf(reference.target()));
            if (to != null && !to.equals(from)) depend(from, to, reference);
            // Nothing runs when the property is read unless an implementation has code for it.
            if (reference.kind() == ReferenceKind.READ
                    && reference.target().kind() == SymbolKind.PROPERTY
                    && accessor(facts.module(), reference.target(), true) == null) {
                Symbol property = open(facts.module(), reference.target());
                if (property != null) {
                    dispatch(
                            facts.module(),
                            from,
                            reference.from(),
                            property,
                            null,
                            reference.location().line());
                }
            } else if (to != null) {
                call(
                        facts.module(),
                        from,
                        to,
                        reference.from(),
                        reference.target(),
                        reference.kind(),
                        reference.status(),
                        reference.location());
            }
        }
        for (Invocation invocation : facts.invocations()) {
            flows.check();
            if (invocation.library()) continue;
            ComponentId from = component(facts.module(), typeOf(invocation.in()));
            ComponentId to = component(facts.module(), typeOf(invocation.callee()));
            if (from == null) continue;
            if (to == null) {
                Symbol method = open(facts.module(), invocation.callee());
                if (method != null) {
                    dispatch(
                            facts.module(),
                            from,
                            invocation.in(),
                            method,
                            invocation.call(),
                            invocation.location().line());
                }
                continue;
            }
            CallEdge edge = call(
                    facts.module(),
                    from,
                    to,
                    invocation.in(),
                    invocation.callee(),
                    ReferenceKind.CALL,
                    invocation.status(),
                    invocation.location());
            if (edge == null) continue;
            flows.pass(
                    new KotlinFlows.Site(facts.module(), invocation.in()),
                    invocation.call(),
                    edge.valueFlow,
                    edge.resolvedLiteralArgs);
        }
    }

    /**
     * Adds what only shows once the calls of all modules are known: dependencies of Java code on the Kotlin
     * code it calls, and the implementations behind interfaces.
     */
    private void complete() {
        Set<ComponentId> inKotlin = new HashSet<>();
        model.components.stream()
                .filter(component -> "kotlin".equals(component.language))
                .forEach(component -> inKotlin.add(component.id));
        for (CallEdge edge : List.copyOf(model.callEdges)) {
            if (!inKotlin.contains(edge.toComponentId)) continue;
            Symbol called = symbols.declaration(edge.toCallable);
            if (called != null && isOpen(called)) openMethods.putIfAbsent(edge.toCallable, called);
            if (inKotlin.contains(edge.fromComponentId)) continue;
            depend(
                    edge.fromComponentId,
                    edge.toComponentId,
                    "<init>".equals(edge.toMethod) ? ReferenceKind.CONSTRUCTION : ReferenceKind.CALL,
                    switch (edge.resolution) {
                        case CallEdge.RESOLVED -> ResolutionStatus.RESOLVED;
                        case CallEdge.INFERRED -> ResolutionStatus.INFERRED;
                        default -> ResolutionStatus.AMBIGUOUS;
                    });
        }
        openMethods.forEach(this::implement);
        for (CallEdge edge : calls.values()) {
            edge.valueFlow.forEach((name, parameters) -> {
                if (!name.contains("#"))
                    edge.paramMapping.put(name, parameters.iterator().next());
            });
        }
    }

    /**
     * Adds a call, unless the code only mentions the target or reads a stored value.
     *
     * @return the call's edge, or {@code null} if there is none
     */
    private CallEdge call(
            String module,
            ComponentId from,
            ComponentId to,
            SymbolKey in,
            SymbolKey used,
            ReferenceKind kind,
            ResolutionStatus status,
            SourceLocation location) {
        SymbolKey target = used;
        if (target.kind() == SymbolKind.PROPERTY && (kind == ReferenceKind.READ || kind == ReferenceKind.WRITE)) {
            target = accessor(module, target, kind == ReferenceKind.READ);
            if (target == null) return null;
        } else if (target.kind() != SymbolKind.CALLABLE || !kind.executes()) {
            return null;
        }

        Resolution resolution = registry.resolve(module, target);
        String certainty = resolution.status() == ResolutionStatus.AMBIGUOUS
                ? CallEdge.AMBIGUOUS
                : status == ResolutionStatus.RESOLVED ? CallEdge.RESOLVED : CallEdge.INFERRED;
        CallableId callee = resolution.status() == ResolutionStatus.RESOLVED
                ? symbols.identity(resolution.candidates().getFirst())
                : null;
        MethodRef caller = symbols.caller(module, from, in);
        // A function calling itself is no news.
        if (callee != null && callee.equals(caller.callable())) return null;

        CallEdge edge = edge(caller, to, target.name(), callee, certainty);
        int line = location.line();
        if (edge.callSiteLines.isEmpty()) {
            edge.receiverEvidence = "kotlin-analysis";
            edge.receiverConfidence = CallEdge.RESOLVED.equals(certainty) ? 0.95 : 0.5;
            edge.source =
                    new SourceInfo(symbols.path(module, location.file()), line, "invocation", edge.receiverConfidence);
        }
        if (line > 0 && !edge.callSiteLines.contains(line)) edge.callSiteLines.add(line);
        if (callee != null && isOpen(resolution.candidates().getFirst())) {
            if (isInterface(resolution.candidates().getFirst())) edge.dispatch = "interface";
            openMethods.putIfAbsent(callee, resolution.candidates().getFirst());
        }
        if (resolution.status() == ResolutionStatus.RESOLVED
                && resolution.candidates().getFirst().declaration() instanceof CallableDeclaration called) {
            if (called.traits().contains(CallableTrait.SUSPENDING)) edge.execution = CallEdge.Execution.SUSPENDING;
            if (called.traits().contains(CallableTrait.COMPOSABLE)) edge.execution = CallEdge.Execution.COMPOSED;
        }
        if (used.kind() == SymbolKind.PROPERTY && kind == ReferenceKind.WRITE) {
            String value = resolution.candidates().getFirst().declaration() instanceof CallableDeclaration setter
                            && !setter.parameterNames().isEmpty()
                    ? setter.parameterNames().getFirst()
                    : "value";
            flows.write(new KotlinFlows.Site(module, in), used, value, edge.valueFlow);
        }
        return edge;
    }

    /** Adds what makes a function value run, or arranges for it. */
    private void run(KotlinExecutions.Started started) {
        KotlinFlows.Site in = started.in();
        KotlinFlows.Site function = started.function();
        ComponentId from = component(in.module(), typeOf(in.key()));
        ComponentId to = component(function.module(), typeOf(function.key()));
        SourceLocation location = declaredIn(function);
        Symbol declared = flows.declaration(function.module(), function.key());
        CallableId callee = declared == null ? null : symbols.identity(declared);
        MethodRef caller = from == null ? null : symbols.caller(in.module(), from, in.key());
        if (caller == null || to == null || callee == null || callee.equals(caller.callable())) return;
        CallEdge edge = edge(caller, to, function.key().name(), callee, CallEdge.RESOLVED, started.how());
        if (edge.source == null) {
            edge.receiverEvidence = "kotlin-analysis";
            edge.receiverConfidence = 0.9;
            edge.source = new SourceInfo(
                    symbols.path(function.module(), location.file()), location.line(), "function-value", 0.9);
            edge.callSiteLines.add(location.line());
        }
        started.flow()
                .forEach((name, parameters) -> edge.valueFlow
                        .computeIfAbsent(name, _ -> new LinkedHashSet<>())
                        .addAll(parameters));
    }

    /** Adds the code that runs for each value of a stream as an entrypoint. */
    private void collector(KotlinExecutions.Collector collector, KotlinExecutions executions) {
        KotlinFlows.Site function = collector.function();
        String streams = collector.names().stream().sorted().collect(Collectors.joining(", "));
        Entrypoint entrypoint = entrypoint(function, EntrypointType.STREAM_COLLECTOR, "stream:" + streams, executions);
        if (entrypoint == null) return;
        entrypoint.path = streams.isEmpty() ? null : streams;
        model.entrypoints.add(entrypoint);
        SourceLocation location = declaredIn(function);
        collector
                .streams()
                .forEach(stream -> access(new KotlinFlows.Access(function, stream, null, location.line(), null)));
    }

    /** Adds a function that a framework runs as an entrypoint. */
    private void triggered(KotlinFlows.Site function, Set<Trigger> triggers, KotlinExecutions executions) {
        Map<EntrypointType, Set<String>> events = new EnumMap<>(EntrypointType.class);
        for (Trigger trigger : triggers) {
            // Much of a UI only changes what it shows.
            if (trigger.type() != EntrypointType.UI_ROOT && !executions.acts(function)) continue;
            events.computeIfAbsent(trigger.type(), _ -> new TreeSet<>()).add(trigger.event());
        }
        events.forEach((type, names) -> {
            String event = String.join(", ", names);
            Entrypoint entrypoint = entrypoint(function, type, "ui:" + event, executions);
            if (entrypoint == null) return;
            entrypoint.path = event;
            model.entrypoints.add(entrypoint);
        });
    }

    private Entrypoint entrypoint(
            KotlinFlows.Site function, EntrypointType type, String discriminator, KotlinExecutions executions) {
        ComponentId component = component(function.module(), typeOf(function.key()));
        Symbol declared = flows.declaration(function.module(), function.key());
        if (component == null || declared == null) return null;
        Entrypoint entrypoint = new Entrypoint();
        entrypoint.componentId = component;
        entrypoint.type = type;
        entrypoint.name = function.key().name();
        entrypoint.id = new EntrypointId(component, function.key().name(), discriminator);
        entrypoint.callable = symbols.identity(declared);
        entrypoint.parameters.addAll(executions.ownParameters(function));
        SourceLocation location = declared.declaration().location();
        entrypoint.source = new SourceInfo(
                symbols.path(function.module(), location.file()), location.line(), "kotlin-analysis", 0.9);
        return entrypoint;
    }

    /** Adds the use of state that code changes. */
    private void access(KotlinFlows.Access found) {
        ComponentId from = component(found.in().module(), typeOf(found.in().key()));
        ComponentId owner =
                component(found.property().module(), typeOf(found.property().key()));
        if (from == null || owner == null) return;
        MethodRef caller = symbols.caller(found.in().module(), from, found.in().key());
        FieldAccess access = new FieldAccess();
        access.kind = found.sources() == null ? FieldAccess.Kind.READ : FieldAccess.Kind.WRITE;
        access.componentId = from;
        access.method = caller.method();
        access.callable = caller.callable();
        String name = found.property().key().name();
        access.fieldBinding = new FieldBinding.CrossComponent(new FieldRef(owner, name));
        access.sources = found.sources();
        access.id = FieldAccessId.of("field:"
                + (caller.callable() == null
                        ? from.serialize() + "#" + caller.method()
                        : caller.callable().serialize())
                + "@" + owner.serialize() + "#" + name + ":"
                + access.kind.name().toLowerCase(Locale.ROOT) + ":" + found.line());
        SourceLocation location = declaredIn(found.in());
        access.source = new SourceInfo(
                location == null ? null : symbols.path(found.in().module(), location.file()),
                found.line(),
                "kotlin-analysis",
                0.9);
        model.fieldAccesses.add(access);
    }

    private SourceLocation declaredIn(KotlinFlows.Site code) {
        List<Symbol> declared = registry.resolve(code.module(), code.key()).candidates();
        return declared.isEmpty() ? null : declared.getFirst().declaration().location();
    }

    /** Finds the code that runs when a property is used, or {@code null} if that only touches its storage. */
    private SymbolKey accessor(String module, SymbolKey property, boolean reads) {
        List<Symbol> declared = registry.resolve(module, property).candidates();
        if (declared.isEmpty() || !(declared.getFirst().declaration() instanceof PropertyDeclaration declaration)) {
            return null;
        }
        SymbolKey accessor =
                reads ? SymbolKey.getter(declaration.key()) : SymbolKey.setter(declaration.key(), declaration.type());
        return registry.resolve(module, accessor).candidates().isEmpty() ? null : accessor;
    }

    private boolean isInterface(Symbol method) {
        return registry.resolve(method.module(), SymbolKey.type(method.key().owner())).candidates().stream()
                .anyMatch(type -> type.declaration() instanceof TypeDeclaration declared
                        && declared.kind() == TypeKind.INTERFACE);
    }

    /**
     * Leads from a method without code of its own to its implementations. The rule is that for Java: those that
     * are components are followed, unless there are too many. If none is a component, a few are listed as
     * possible targets, which nothing follows.
     */
    private void implement(CallableId method, Symbol declaration) {
        ComponentId from = component(declaration.module(), declaration.key().owner());
        if (from == null) return;
        MethodRef caller = new MethodRef(from, declaration.key().name(), method);
        Map<CallableId, Symbol> followed = implementations(declaration, true);
        followed.entrySet().stream()
                .limit(ObjectFlowIndex.DEFAULT_POLYMORPHIC_TARGET_CAP)
                .forEach(code -> {
                    CallEdge edge = implementation(
                            caller, code.getKey(), code.getValue(), ObjectFlowEvidence.SMALL_POLYMORPHIC_EXPANSION);
                    if (edge == null) return;
                    edge.receiverExpansionCapped = followed.size() > ObjectFlowIndex.DEFAULT_POLYMORPHIC_TARGET_CAP;
                    parameters(declaration, code.getValue())
                            .forEach((name, parameter) -> edge.valueFlow.put(name, Set.of(parameter)));
                });
        if (!followed.isEmpty()) return;

        Map<CallableId, Symbol> possible = implementations(declaration, false);
        if (possible.size() > MOST_IMPLEMENTATIONS) return;
        boolean sole = possible.size() == 1;
        possible.forEach((callee, code) -> {
            ComponentId to = component(code.module(), code.key().owner());
            if (to == null) return;
            CallEdge edge = edge(caller, to, code.key().name(), callee, sole ? CallEdge.INFERRED : CallEdge.AMBIGUOUS);
            describe(edge, code, sole ? "sole-implementation" : "possible-implementation", sole ? 0.5 : 0.3);
            parameters(declaration, code).forEach((name, parameter) -> edge.valueFlow.put(name, Set.of(parameter)));
        });
    }

    /**
     * Calls the implementations of a method directly where no edge can lead through its declaration: a Java
     * interface that is no component, or a property that only its implementations have code for.
     */
    private void dispatch(String module, ComponentId from, SymbolKey in, Symbol declaration, Integer call, int line) {
        Map<CallableId, Symbol> followed = implementations(declaration, true);
        if (followed.size() > ObjectFlowIndex.DEFAULT_POLYMORPHIC_TARGET_CAP) return;
        MethodRef caller = symbols.caller(module, from, in);
        followed.forEach((callee, code) -> {
            if (callee.equals(caller.callable())) return;
            CallEdge edge = implementation(caller, callee, code, ObjectFlowEvidence.SMALL_POLYMORPHIC_EXPANSION);
            if (edge == null) return;
            if (line > 0 && !edge.callSiteLines.contains(line)) edge.callSiteLines.add(line);
            if (call == null) return;
            Map<String, Set<String>> given = new LinkedHashMap<>();
            Map<String, String> literals = new LinkedHashMap<>();
            flows.pass(new KotlinFlows.Site(module, in), call, given, literals);
            Map<String, String> parameters = parameters(declaration, code);
            given.forEach((name, passed) -> passed.forEach(parameter -> edge.valueFlow
                    .computeIfAbsent(name, _ -> new LinkedHashSet<>())
                    .add(parameters.getOrDefault(parameter, parameter))));
            literals.forEach((parameter, text) ->
                    edge.resolvedLiteralArgs.putIfAbsent(parameters.getOrDefault(parameter, parameter), text));
        });
    }

    private CallEdge implementation(MethodRef caller, CallableId callee, Symbol code, ObjectFlowEvidence evidence) {
        ComponentId to = component(code.module(), code.key().owner());
        if (to == null) return null;
        CallEdge edge = edge(caller, to, code.key().name(), callee, CallEdge.RESOLVED);
        if (edge.source == null) {
            describe(edge, code, evidence.name().toLowerCase(Locale.ROOT).replace('_', '-'), evidence.confidence());
        }
        return edge;
    }

    private void describe(CallEdge edge, Symbol code, String evidence, double confidence) {
        edge.dispatch = "implementation";
        edge.receiverEvidence = evidence;
        edge.receiverConfidence = confidence;
        SourceLocation location = code.declaration().location();
        edge.source =
                new SourceInfo(symbols.path(code.module(), location.file()), location.line(), "invocation", confidence);
    }

    /** Pairs the parameters of a method with those of an implementation, which may name them differently. */
    private static Map<String, String> parameters(Symbol method, Symbol implementation) {
        Map<String, String> parameters = new LinkedHashMap<>();
        if (method.declaration() instanceof CallableDeclaration declared
                && implementation.declaration() instanceof CallableDeclaration running) {
            int shared = Math.min(
                    declared.parameterNames().size(), running.parameterNames().size());
            for (int i = 0; i < shared; i++) {
                parameters.put(
                        declared.parameterNames().get(i),
                        running.parameterNames().get(i));
            }
        }
        return parameters;
    }

    /**
     * Finds the code behind a method in the subtypes of its owner. Subclasses can share inherited code, and a
     * class that delegates to another object has none of its own.
     */
    private Map<CallableId, Symbol> implementations(Symbol method, boolean components) {
        SymbolKey key = method.key();
        // The getter of an abstract property is known by the property only.
        String name = key.kind() == SymbolKind.PROPERTY ? SymbolKey.getter(key).name() : key.name();
        List<String> types = key.parameterTypes() == null ? List.of() : key.parameterTypes();
        Map<CallableId, Symbol> found = new LinkedHashMap<>();
        KotlinFlows.Site owner = new KotlinFlows.Site(method.module(), SymbolKey.type(key.owner()));
        for (Symbol type : subtypes().getOrDefault(owner, List.of())) {
            if (components && !isComponent(type)) continue;
            List<Symbol> methods = symbols.members(type.module(), type, name, types.size(), types);
            CallableId callee = methods.size() == 1 ? symbols.identity(methods.getFirst()) : null;
            if (callee == null || methods.getFirst().key().equals(key) || isAbstract(methods.getFirst())) continue;
            found.putIfAbsent(callee, methods.getFirst());
        }
        return found;
    }

    /** Applies the rule for Java components. Kotlin classes of any kind are in the graph, so that tells nothing. */
    private boolean isComponent(Symbol type) {
        if (type.language() != Language.KOTLIN)
            return component(type.module(), type.key().name()) != null;
        FrameworkComponents rule = rules.computeIfAbsent(
                type.module(),
                module -> FrameworkComponents.of(
                        technologies.get(symbols.application(module)),
                        kotlin.get(module).types().stream()
                                .flatMap(declared -> declared.annotations().stream())
                                .toList()));
        return rule.include(((TypeDeclaration) type.declaration()).annotations());
    }

    /** Lists the types below each type that are no interfaces themselves. */
    private Map<KotlinFlows.Site, List<Symbol>> subtypes() {
        if (subtypes != null) return subtypes;
        subtypes = new HashMap<>();
        for (ModuleFacts module : facts) {
            for (TypeDeclaration declared : module.types()) {
                if (declared.kind() == TypeKind.INTERFACE) continue;
                Symbol type = new Symbol(module.module(), module.language(), declared);
                Set<KotlinFlows.Site> above = new LinkedHashSet<>();
                supertypes(module.module(), declared, above);
                above.forEach(supertype -> subtypes.computeIfAbsent(supertype, _ -> new ArrayList<>())
                        .add(type));
            }
        }
        return subtypes;
    }

    private void supertypes(String module, TypeDeclaration type, Set<KotlinFlows.Site> found) {
        for (String supertype : type.supertypes()) {
            Resolution resolution = registry.resolve(module, SymbolKey.type(supertype));
            if (resolution.status() != ResolutionStatus.RESOLVED) continue;
            Symbol base = resolution.candidates().getFirst();
            if (found.add(new KotlinFlows.Site(base.module(), base.key()))
                    && base.declaration() instanceof TypeDeclaration declared) {
                supertypes(base.module(), declared, found);
            }
        }
    }

    private static boolean isAbstract(Symbol method) {
        return switch (method.declaration()) {
            case CallableDeclaration callable -> callable.traits().contains(CallableTrait.ABSTRACT);
            // Neither stored nor computed.
            case PropertyDeclaration property -> property.traits().isEmpty();
            default -> false;
        };
    }

    /** Tells whether a subtype decides what a call of the method runs. */
    private boolean isOpen(Symbol method) {
        return isAbstract(method) || isInterface(method);
    }

    /** Finds the method or property a use refers to if a subtype decides what runs. */
    private Symbol open(String module, SymbolKey used) {
        Resolution resolution = registry.resolve(module, used);
        if (resolution.status() != ResolutionStatus.RESOLVED) return null;
        Symbol declared = resolution.candidates().getFirst();
        return isOpen(declared) ? declared : null;
    }

    /** Returns the edge for calls of one method by another, adding it at the first. */
    private CallEdge edge(MethodRef from, ComponentId to, String method, CallableId callee, String resolution) {
        return edge(from, to, method, callee, resolution, null);
    }

    private CallEdge edge(
            MethodRef from,
            ComponentId to,
            String method,
            CallableId callee,
            String resolution,
            CallEdge.Execution execution) {
        String id = "call:"
                + (from.callable() == null
                        ? from.component().serialize() + "#" + from.method()
                        : from.callable().serialize())
                + "->" + to.serialize() + "#" + (callee == null ? method : callee.serialize())
                + (CallEdge.RESOLVED.equals(resolution) ? "" : "@" + resolution)
                + (execution == null ? "" : "!" + execution);
        return calls.computeIfAbsent(id, _ -> {
            CallEdge edge = new CallEdge();
            edge.id = id;
            edge.fromComponentId = from.component();
            edge.fromMethod = from.method();
            edge.fromCallable = from.callable();
            edge.toComponentId = to;
            edge.toMethod = method;
            edge.toCallable = callee;
            edge.callKind = to.equals(from.component()) ? "intra" : "direct";
            edge.resolution = resolution;
            edge.ambiguous = !CallEdge.RESOLVED.equals(resolution);
            edge.valueFlow = new LinkedHashMap<>();
            edge.execution = execution;
            model.callEdges.add(edge);
            return edge;
        });
    }

    /** Names the type or file a declaration belongs to. */
    private static String typeOf(SymbolKey key) {
        return key.kind() == SymbolKind.TYPE ? key.name() : key.owner();
    }

    /** Finds the component a type belongs to, or {@code null} if it is none of the workspace. */
    private ComponentId component(String module, String type) {
        List<Symbol> declared = registry.resolve(module, SymbolKey.type(type)).candidates();
        if (declared.size() > 1) return null;
        ComponentId component = declared.isEmpty() ? ComponentId.of(type) : symbols.component(declared.getFirst());
        return components.contains(component) ? component : null;
    }

    private void depend(ComponentId from, ComponentId to, SymbolReference reference) {
        depend(from, to, reference.kind(), reference.status());
    }

    private void depend(ComponentId from, ComponentId to, ReferenceKind kind, ResolutionStatus status) {
        double confidence =
                switch (status) {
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
        dependency.origins.add(origin(kind));
        if (dependency.mayExecute) return;
        dependency.kind = kind(dependency.origins);
        if (confidence > dependency.confidence) {
            dependency.confidence = confidence;
            dependency.derivedFrom = switch (status) {
                case RESOLVED -> "kotlin-analysis";
                case INFERRED -> "kotlin-inferred";
                case AMBIGUOUS, UNRESOLVED -> "name-match";
            };
            dependency.resolution =
                    status == ResolutionStatus.RESOLVED ? null : status.name().toLowerCase(Locale.ROOT);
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
