package dev.dominikbreu.archlens.extractor;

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
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.CallEdge;
import dev.dominikbreu.archlens.model.Dependency;
import dev.dominikbreu.archlens.model.ExternalTypeUse;
import dev.dominikbreu.archlens.model.SourceInfo;
import dev.dominikbreu.archlens.model.ids.CallableId;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.DependencyId;
import dev.dominikbreu.archlens.model.ids.MethodRef;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Relates Kotlin components to what their code uses, once the components of all languages are known. */
final class KotlinLinker {
    private final ArchitectureModel model;
    private final WorkspaceSymbols symbols;
    private final SymbolRegistry registry;
    private final Set<ComponentId> components = new HashSet<>();
    private final Map<DependencyId, Dependency> dependencies = new HashMap<>();
    private final Map<ExternalUse, ExternalTypeUse> externalTypes = new HashMap<>();
    private final Map<String, CallEdge> calls = new HashMap<>();
    /** Called methods of interfaces, each with one edge that calls it. */
    private final Map<CallableId, Symbol> interfaceMethods = new LinkedHashMap<>();

    /** A component and a library type it uses. */
    private record ExternalUse(ComponentId component, String type) {}

    /**
     * Creates a linker.
     *
     * @param model model with all components
     * @param symbols declarations of the workspace
     */
    KotlinLinker(ArchitectureModel model, WorkspaceSymbols symbols) {
        this.model = model;
        this.symbols = symbols;
        this.registry = symbols.registry();
        model.components.forEach(component -> components.add(component.id));
        model.dependencies.forEach(dependency -> dependencies.put(dependency.id, dependency));
    }

    /**
     * Adds the dependencies and calls of a module.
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
            if (to != null) call(facts.module(), from, to, reference);
        }
    }

    /**
     * Adds what only shows once the calls of all modules are known: dependencies of Java code on the Kotlin
     * code it calls, and the implementations behind interfaces.
     *
     * @param facts facts of all modules and languages
     */
    void complete(Collection<ModuleFacts> facts) {
        Set<ComponentId> kotlin = new HashSet<>();
        model.components.stream()
                .filter(component -> "kotlin".equals(component.language))
                .forEach(component -> kotlin.add(component.id));
        for (CallEdge edge : List.copyOf(model.callEdges)) {
            if (!kotlin.contains(edge.toComponentId)) continue;
            Symbol called = symbols.declaration(edge.toCallable);
            if (called != null && isInterface(called)) interfaceMethods.putIfAbsent(edge.toCallable, called);
            if (kotlin.contains(edge.fromComponentId)) continue;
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
        interfaceMethods.forEach((method, declaration) -> implement(method, declaration, facts));
    }

    /** Adds a call, unless the reference only mentions its target or reads a stored value. */
    private void call(String module, ComponentId from, ComponentId to, SymbolReference reference) {
        SymbolKey target = reference.target();
        if (target.kind() == SymbolKind.PROPERTY
                && (reference.kind() == ReferenceKind.READ || reference.kind() == ReferenceKind.WRITE)) {
            target = accessor(module, target, reference.kind() == ReferenceKind.READ);
            if (target == null) return;
        } else if (target.kind() != SymbolKind.CALLABLE || !reference.kind().executes()) {
            return;
        }

        Resolution resolution = registry.resolve(module, target);
        String certainty = resolution.status() == ResolutionStatus.AMBIGUOUS
                ? CallEdge.AMBIGUOUS
                : reference.status() == ResolutionStatus.RESOLVED ? CallEdge.RESOLVED : CallEdge.INFERRED;
        CallableId callee = resolution.status() == ResolutionStatus.RESOLVED
                ? symbols.identity(resolution.candidates().getFirst())
                : null;
        MethodRef caller = symbols.caller(module, from, reference.from());
        // A function calling itself is no news.
        if (callee != null && callee.equals(caller.callable())) return;

        CallEdge edge = edge(caller, to, target.name(), callee, certainty);
        int line = reference.location().line();
        if (edge.callSiteLines.isEmpty()) {
            edge.receiverEvidence = "kotlin-analysis";
            edge.receiverConfidence = CallEdge.RESOLVED.equals(certainty) ? 0.95 : 0.5;
            edge.source = new SourceInfo(
                    symbols.path(module, reference.location().file()), line, "invocation", edge.receiverConfidence);
        }
        if (line > 0 && !edge.callSiteLines.contains(line)) edge.callSiteLines.add(line);
        if (callee != null && isInterface(resolution.candidates().getFirst())) {
            edge.dispatch = "interface";
            interfaceMethods.putIfAbsent(callee, resolution.candidates().getFirst());
        }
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

    /** Leads from an interface method to its implementation if the workspace has exactly one. */
    private void implement(CallableId method, Symbol declaration, Collection<ModuleFacts> facts) {
        String owner = declaration.key().owner();
        List<Symbol> implementations = facts.stream()
                .flatMap(module -> module.types().stream()
                        .filter(type -> type.kind() != TypeKind.INTERFACE)
                        .filter(type -> extend(module.module(), type.key().name(), owner, new HashSet<>()))
                        .map(type -> new Symbol(module.module(), module.language(), type)))
                .limit(2)
                .toList();
        if (implementations.size() != 1) return;
        Symbol implementation = implementations.getFirst();
        ComponentId to = component(implementation.module(), implementation.key().name());
        ComponentId from = component(declaration.module(), owner);
        if (to == null || from == null) return;
        List<String> types = declaration.key().parameterTypes();
        List<Symbol> methods = symbols.members(
                implementation.module(), implementation, declaration.key().name(), types.size(), types);
        CallableId callee = methods.size() == 1 ? symbols.identity(methods.getFirst()) : null;
        if (callee == null || callee.equals(method)) return;

        CallEdge edge = edge(
                new MethodRef(from, declaration.key().name(), method),
                component(methods.getFirst().module(), methods.getFirst().key().owner()),
                methods.getFirst().key().name(),
                callee,
                CallEdge.INFERRED);
        edge.dispatch = "implementation";
        edge.receiverEvidence = "sole-implementation";
        edge.receiverConfidence = 0.5;
        SourceLocation location = methods.getFirst().declaration().location();
        edge.source = new SourceInfo(
                symbols.path(methods.getFirst().module(), location.file()), location.line(), "invocation", 0.5);
    }

    /** Tells whether a type has another among its direct or indirect supertypes. */
    private boolean extend(String module, String type, String supertype, Set<String> visited) {
        if (!visited.add(type)) return false;
        Resolution resolution = registry.resolve(module, SymbolKey.type(type));
        return resolution.status() == ResolutionStatus.RESOLVED
                && resolution.candidates().getFirst().declaration() instanceof TypeDeclaration declared
                && declared.supertypes().stream()
                        .anyMatch(name -> name.equals(supertype) || extend(module, name, supertype, visited));
    }

    /** Returns the edge for calls of one method by another, adding it at the first. */
    private CallEdge edge(MethodRef from, ComponentId to, String method, CallableId callee, String resolution) {
        String id = "call:"
                + (from.callable() == null
                        ? from.component().serialize() + "#" + from.method()
                        : from.callable().serialize())
                + "->" + to.serialize() + "#" + (callee == null ? method : callee.serialize())
                + (CallEdge.RESOLVED.equals(resolution) ? "" : "@" + resolution);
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
        // Several declarations of one name share a component, as components are known by name.
        ComponentId component =
                declared.isEmpty() ? ComponentId.of(type) : WorkspaceSymbols.component(declared.getFirst());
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
