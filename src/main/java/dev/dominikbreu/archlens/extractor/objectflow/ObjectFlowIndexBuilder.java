package dev.dominikbreu.archlens.extractor.objectflow;

import dev.dominikbreu.archlens.extractor.sourcefacts.SourceFactIndex;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceType;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.Component;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;
import spoon.reflect.CtModel;
import spoon.reflect.code.CtArrayRead;
import spoon.reflect.code.CtConstructorCall;
import spoon.reflect.code.CtExpression;
import spoon.reflect.code.CtInvocation;
import spoon.reflect.code.CtNewArray;
import spoon.reflect.code.CtSuperAccess;
import spoon.reflect.code.CtVariableRead;
import spoon.reflect.declaration.CtExecutable;
import spoon.reflect.declaration.CtField;
import spoon.reflect.declaration.CtMethod;
import spoon.reflect.declaration.CtType;
import spoon.reflect.declaration.CtVariable;
import spoon.reflect.declaration.ModifierKind;
import spoon.reflect.reference.CtTypeReference;
import spoon.reflect.visitor.filter.TypeFilter;

/**
 * Builds the object-flow index from source and architecture metadata.
 */
/** Builds the object-flow index from source and architecture metadata. */
public class ObjectFlowIndexBuilder {

    /** Span attribute counting architecture-backed project types. */
    private static final String PROJECT_TYPES = "project-types";

    /** Span attribute counting declared types with registered implementations. */
    private static final String IMPLEMENTATION_GROUPS = "implementation-groups";

    /** Creates a builder with default settings. */
    public ObjectFlowIndexBuilder() {}

    /** Returns the global OpenTelemetry tracer used for object-flow indexing spans. */
    private static Tracer tracer() {
        return GlobalOpenTelemetry.getTracer("dev.dominikbreu.archlens");
    }

    /**
     * Builds an object-flow index from the given Spoon model and architecture metadata.
     *
     * @param ctModel the Spoon CT model to analyse
     * @param architecture the extracted architecture model
     * @return the populated object-flow index
     */
    public ObjectFlowIndex build(CtModel ctModel, ArchitectureModel architecture) {
        return build(ctModel, architecture, null);
    }

    /**
     * Builds an object-flow index with an optional source-fact index for enhanced resolution.
     *
     * @param ctModel the Spoon CT model to analyse
     * @param architecture the extracted architecture model
     * @param sourceFacts the source-fact index, or {@code null} to skip source-fact lookups
     * @return the populated object-flow index
     */
    public ObjectFlowIndex build(CtModel ctModel, ArchitectureModel architecture, SourceFactIndex sourceFacts) {
        Span span = tracer().spanBuilder("objectflow.build").startSpan();
        try (var _ = span.makeCurrent()) {
            Map<String, Component> componentByQualifiedName = componentByQualifiedName(architecture);
            span.setAttribute("components", componentByQualifiedName.size());

            Map<String, ObjectFlowIndex.TypeFact> types = new LinkedHashMap<>();
            Map<String, List<ObjectFlowIndex.TypeFact>> implementations = new LinkedHashMap<>();
            Map<String, CtType<?>> projectTypeByQualifiedName = new LinkedHashMap<>();

            List<CtType<?>> modelTypes = ctModel.getAllTypes().stream()
                    .sorted(Comparator.comparing(CtType::getQualifiedName))
                    .toList();
            for (CtType<?> type : modelTypes) {
                projectTypeByQualifiedName.put(type.getQualifiedName(), type);
            }
            span.setAttribute("model-types", modelTypes.size());

            List<CtType<?>> projectTypes = modelTypes.stream()
                    .filter(type -> componentByQualifiedName.containsKey(type.getQualifiedName()))
                    .toList();
            span.setAttribute(PROJECT_TYPES, projectTypes.size());

            if (sourceFacts == null) {
                indexTypes(projectTypes, componentByQualifiedName, types);
                indexImplementations(projectTypes, projectTypeByQualifiedName, types, implementations);
            } else {
                indexTypes(sourceFacts, componentByQualifiedName, types);
                indexImplementations(sourceFacts, types, implementations);
            }

            Map<CtInvocation<?>, List<ReceiverTarget>> receiverTargets =
                    receiverTargets(ctModel, projectTypes, types, implementations);
            ObjectFlowIndex index = new ObjectFlowIndex(types, implementations, receiverTargets);
            span.setAttribute(IMPLEMENTATION_GROUPS, implementations.size());
            span.setAttribute("receiver-target-map-size", receiverTargets.size());
            return index;
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getMessage());
            throw e;
        } finally {
            span.end();
        }
    }

    /** Builds type facts from source facts that correspond to extracted architecture components. */
    private static void indexTypes(
            SourceFactIndex sourceFacts,
            Map<String, Component> componentByQualifiedName,
            Map<String, ObjectFlowIndex.TypeFact> types) {
        Span span = tracer().spanBuilder("objectflow.type-index").startSpan();
        try (var _ = span.makeCurrent()) {
            long projectTypes = 0;
            long abstractOrInterfaceCount = 0;
            for (SourceType sourceType : sourceFacts.types()) {
                Component component = componentByQualifiedName.get(sourceType.qualifiedName());
                if (component == null) continue;
                projectTypes++;
                boolean abstractOrInterface = sourceType.interfaceType() || sourceType.abstractType();
                if (abstractOrInterface) {
                    abstractOrInterfaceCount++;
                }
                ObjectFlowIndex.TypeFact typeFact = new ObjectFlowIndex.TypeFact(
                        sourceType.qualifiedName(), component.id.serialize(), abstractOrInterface);
                types.put(typeFact.qualifiedName(), typeFact);
            }
            span.setAttribute(PROJECT_TYPES, projectTypes);
            span.setAttribute("indexed-types", types.size());
            span.setAttribute("abstract-or-interface-types", abstractOrInterfaceCount);
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getMessage());
            throw e;
        } finally {
            span.end();
        }
    }

    /** Builds type facts directly from Spoon project types and their architecture components. */
    private static void indexTypes(
            List<CtType<?>> projectTypes,
            Map<String, Component> componentByQualifiedName,
            Map<String, ObjectFlowIndex.TypeFact> types) {
        Span span = tracer().spanBuilder("objectflow.type-index").startSpan();
        try (var _ = span.makeCurrent()) {
            long abstractOrInterfaceCount = 0;
            for (CtType<?> type : projectTypes) {
                Component component = componentByQualifiedName.get(type.getQualifiedName());
                boolean abstractOrInterface = type.isInterface() || type.hasModifier(ModifierKind.ABSTRACT);
                if (abstractOrInterface) {
                    abstractOrInterfaceCount++;
                }
                ObjectFlowIndex.TypeFact typeFact = new ObjectFlowIndex.TypeFact(
                        type.getQualifiedName(), component.id.serialize(), abstractOrInterface);
                types.put(typeFact.qualifiedName(), typeFact);
            }
            span.setAttribute(PROJECT_TYPES, projectTypes.size());
            span.setAttribute("indexed-types", types.size());
            span.setAttribute("abstract-or-interface-types", abstractOrInterfaceCount);
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getMessage());
            throw e;
        } finally {
            span.end();
        }
    }

    /** Computes concrete implementation groups from Spoon supertype closures. */
    private static void indexImplementations(
            List<CtType<?>> projectTypes,
            Map<String, CtType<?>> projectTypeByQualifiedName,
            Map<String, ObjectFlowIndex.TypeFact> types,
            Map<String, List<ObjectFlowIndex.TypeFact>> implementations) {
        Span span = tracer().spanBuilder("objectflow.implementation-index").startSpan();
        try (var _ = span.makeCurrent()) {
            long concreteTypes = 0;
            long supertypeEdges = 0;
            long implementationLinks = 0;
            long duplicateImplementationLinks = 0;
            for (CtType<?> type : projectTypes) {
                ObjectFlowIndex.TypeFact concreteType = types.get(type.getQualifiedName());
                if (concreteType == null || concreteType.abstractOrInterface()) {
                    continue;
                }
                concreteTypes++;
                for (String supertype : supertypeClosure(type, projectTypeByQualifiedName)) {
                    supertypeEdges++;
                    if (registerImplementation(implementations, supertype, concreteType)) {
                        implementationLinks++;
                    } else {
                        duplicateImplementationLinks++;
                    }
                }
            }
            span.setAttribute("concrete-types", concreteTypes);
            span.setAttribute("supertype-edges", supertypeEdges);
            span.setAttribute(IMPLEMENTATION_GROUPS, implementations.size());
            span.setAttribute("implementation-links", implementationLinks);
            span.setAttribute("duplicate-implementation-links", duplicateImplementationLinks);
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getMessage());
            throw e;
        } finally {
            span.end();
        }
    }

    /** Populates implementation groups from the precomputed source-fact implementation index. */
    private static void indexImplementations(
            SourceFactIndex sourceFacts,
            Map<String, ObjectFlowIndex.TypeFact> types,
            Map<String, List<ObjectFlowIndex.TypeFact>> implementations) {
        Span span = tracer().spanBuilder("objectflow.implementation-index").startSpan();
        try (var _ = span.makeCurrent()) {
            long implementationLinks = 0;
            long duplicateImplementationLinks = 0;
            long supertypeEdges = 0;
            for (SourceType supertype : sourceFacts.types()) {
                for (SourceType implementation : sourceFacts.implementations(supertype.qualifiedName())) {
                    supertypeEdges++;
                    ObjectFlowIndex.TypeFact concreteType = types.get(implementation.qualifiedName());
                    if (concreteType == null) continue;
                    if (registerImplementation(implementations, supertype.qualifiedName(), concreteType)) {
                        implementationLinks++;
                    } else {
                        duplicateImplementationLinks++;
                    }
                }
            }
            span.setAttribute(
                    "concrete-types",
                    types.values().stream()
                            .filter(t -> !t.abstractOrInterface())
                            .count());
            span.setAttribute("supertype-edges", supertypeEdges);
            span.setAttribute(IMPLEMENTATION_GROUPS, implementations.size());
            span.setAttribute("implementation-links", implementationLinks);
            span.setAttribute("duplicate-implementation-links", duplicateImplementationLinks);
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getMessage());
            throw e;
        } finally {
            span.end();
        }
    }

    /** Resolves receiver targets for every Spoon invocation and records resolution statistics. */
    private static Map<CtInvocation<?>, List<ReceiverTarget>> receiverTargets(
            CtModel ctModel,
            List<CtType<?>> projectTypes,
            Map<String, ObjectFlowIndex.TypeFact> types,
            Map<String, List<ObjectFlowIndex.TypeFact>> implementations) {
        Span span = tracer().spanBuilder("objectflow.receiver-targets").startSpan();
        try (var _ = span.makeCurrent()) {
            ObjectFlowIndex typeIndex = new ObjectFlowIndex(types, implementations);
            Map<CtInvocation<?>, List<ReceiverTarget>> targets = new IdentityHashMap<>();
            ReceiverResolutionStats stats = new ReceiverResolutionStats();
            List<CtInvocation<?>> invocations = ctModel.getElements(new TypeFilter<>(CtInvocation.class));
            span.setAttribute("executable-bodies", (long)
                    ctModel.getElements(new TypeFilter<>(CtExecutable.class)).size());
            span.setAttribute("invocations", invocations.size());
            for (CtInvocation<?> invocation : invocations) {
                ReceiverResolution resolved = resolveInvocation(invocation, projectTypes, typeIndex);
                stats.record(resolved);
                if (!resolved.targets().isEmpty()) {
                    targets.put(invocation, resolved.targets());
                }
            }
            stats.apply(span);
            span.setAttribute("receiver-target-map-size", targets.size());
            return targets;
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getMessage());
            throw e;
        } finally {
            span.end();
        }
    }

    /** Resolves an invocation receiver through arrays, accessors, locals, fields, then declared types. */
    private static ReceiverResolution resolveInvocation(
            CtInvocation<?> invocation, List<CtType<?>> projectTypes, ObjectFlowIndex typeIndex) {
        CtExpression<?> target = invocation.getTarget();
        if (target == null) {
            return ReceiverResolution.unresolved();
        }
        String methodName = invocation.getExecutable().getSimpleName();

        if (target instanceof CtSuperAccess<?>) {
            // The object itself: type arguments of the superclass say nothing about it.
            CtType<?> caller = invocation.getParent(CtType.class);
            CtTypeReference<?> superclass = caller == null ? null : caller.getSuperclass();
            return superclass == null
                    ? ReceiverResolution.unresolved()
                    : ReceiverResolution.of(
                            typeIndex.expandDeclaredType(superclass.getQualifiedName(), methodName),
                            ReceiverResolutionPath.DECLARED_VARIABLE);
        }

        if (target instanceof CtArrayRead<?> arrayRead) {
            String arrayName = variableName(arrayRead.getTarget());
            if (arrayName != null) {
                return ReceiverResolution.of(
                        resolveArrayField(invocation, arrayName, methodName, typeIndex),
                        ReceiverResolutionPath.ARRAY_FIELD);
            }
        }

        if (target instanceof CtInvocation<?> targetInvocation) {
            List<ReceiverTarget> accessorTargets =
                    resolveAccessorTarget(targetInvocation, projectTypes, methodName, typeIndex);
            if (!accessorTargets.isEmpty()) {
                return ReceiverResolution.of(accessorTargets, ReceiverResolutionPath.ACCESSOR);
            }
        }

        String variableName = variableName(target);
        if (variableName == null) {
            return ReceiverResolution.unresolved();
        }

        List<ReceiverTarget> localTargets =
                ObjectFlowMethodAnalyzer.resolveLocalVariableTargets(invocation, variableName, methodName);
        if (!localTargets.isEmpty()) {
            return ReceiverResolution.of(localTargets, ReceiverResolutionPath.LOCAL);
        }

        List<ReceiverTarget> fieldTargets = resolveField(invocation, variableName, methodName, typeIndex);
        if (!fieldTargets.isEmpty()) {
            return ReceiverResolution.of(fieldTargets, ReceiverResolutionPath.FIELD);
        }

        CtVariable<?> variable = variable(target);
        if (variable != null && variable.getType() != null) {
            return ReceiverResolution.of(
                    typeIndex.expandDeclaredType(receiverTypeForCall(variable.getType(), methodName), methodName),
                    ReceiverResolutionPath.DECLARED_VARIABLE);
        }
        if (target instanceof CtVariableRead<?> variableRead
                && variableRead.getVariable() != null
                && variableRead.getVariable().getType() != null) {
            return ReceiverResolution.of(
                    typeIndex.expandDeclaredType(
                            receiverTypeForCall(variableRead.getVariable().getType(), methodName), methodName),
                    ReceiverResolutionPath.DECLARED_VARIABLE);
        }
        return ReceiverResolution.unresolved();
    }

    /** Resolves an inherited or local field from its allocation before falling back to its declared type. */
    private static List<ReceiverTarget> resolveField(
            CtInvocation<?> invocation, String fieldName, String methodName, ObjectFlowIndex typeIndex) {
        CtType<?> owner = invocation.getParent(CtType.class);
        if (owner == null) {
            return List.of();
        }
        CtField<?> field = field(owner, fieldName);
        if (field == null) {
            return List.of();
        }
        String allocatedType = constructorType(field.getDefaultExpression());
        if (allocatedType != null) {
            return targetFor(allocatedType, methodName, ObjectFlowEvidence.CONSTRUCTOR_ASSIGNMENT);
        }
        if (field.getType() != null) {
            return typeIndex.expandDeclaredType(receiverTypeForCall(field.getType(), methodName), methodName);
        }
        return List.of();
    }

    /** Resolves array-field element allocations, falling back to expansion of the array's declared type. */
    private static List<ReceiverTarget> resolveArrayField(
            CtInvocation<?> invocation, String fieldName, String methodName, ObjectFlowIndex typeIndex) {
        CtType<?> owner = invocation.getParent(CtType.class);
        if (owner == null) {
            return List.of();
        }
        CtField<?> field = field(owner, fieldName);
        if (field == null) {
            return List.of();
        }
        CtExpression<?> defaultExpression = field.getDefaultExpression();
        if (defaultExpression instanceof CtNewArray<?> newArray) {
            List<ReceiverTarget> targets = new ArrayList<>();
            for (CtExpression<?> element : newArray.getElements()) {
                String allocatedType = constructorType(element);
                if (allocatedType != null) {
                    targets.addAll(targetFor(allocatedType, methodName, ObjectFlowEvidence.ARRAY_ELEMENT_ALLOCATION));
                }
            }
            if (!targets.isEmpty()) {
                return targets;
            }
        }
        if (field.getType() != null) {
            return typeIndex.expandDeclaredType(receiverTypeForCall(field.getType(), methodName), methodName);
        }
        return List.of();
    }

    // Java API method names that are too generic to reliably identify a project-component accessor.
    // When a method chain passes through one of these (e.g. Optional.get(), Stream.findFirst()),
    // the project-type name scan would pick whichever component happens to have a method by that
    // name — producing spurious accessor fallback edges (Lombok-blindness false positives).
    private static final Set<String> GENERIC_JAVA_API_METHODS = Set.of(
            // java.util.Optional
            "get",
            "orElse",
            "orElseGet",
            "orElseThrow",
            "isPresent",
            "ifPresent",
            "ifPresentOrElse",
            "isEmpty",
            // java.util.stream.Stream / Collectors
            "stream",
            "findFirst",
            "findAny",
            "filter",
            "map",
            "flatMap",
            "mapToInt",
            "mapToLong",
            "mapToDouble",
            "mapToObj",
            "boxed",
            "takeWhile",
            "dropWhile",
            "collect",
            "toList",
            "toSet",
            "count",
            "sorted",
            "distinct",
            "limit",
            "skip",
            "anyMatch",
            "allMatch",
            "noneMatch",
            "min",
            "max",
            "reduce",
            "forEach",
            // java.util.Collection / List / Iterator
            "size",
            "indexOf",
            "lastIndexOf",
            "subList",
            "toArray",
            "containsAll",
            "iterator",
            "listIterator",
            "first",
            "last",
            "peek",
            "poll",
            // java.util.Map
            "values",
            "keySet",
            "entrySet");

    private static final Set<String> COLLECTION_STATE_ACCESS_METHODS = Set.of(
            "put",
            "putAll",
            "putIfAbsent",
            "compute",
            "computeIfAbsent",
            "computeIfPresent",
            "merge",
            "remove",
            "replace",
            "clear",
            "add",
            "addAll",
            "offer",
            "poll",
            "get",
            "containsKey",
            "containsValue",
            "values",
            "keySet",
            "entrySet",
            "size",
            "isEmpty",
            "contains",
            "iterator",
            "stream",
            "forEach");

    /** Resolves chained-call receivers from declared return types or guarded project-accessor name fallback. */
    private static List<ReceiverTarget> resolveAccessorTarget(
            CtInvocation<?> targetInvocation,
            List<CtType<?>> projectTypes,
            String outerMethodName,
            ObjectFlowIndex typeIndex) {
        if (targetInvocation.getType() != null) {
            // A generic container's own API — Optional.get, Stream.filter, List.size — runs on the
            // container, not on its element, so unwrapping to the element type would attribute the
            // call to a type that never declares it (PayrollService -> Payroll: stream).
            // receiverTypeForCall yields nothing in that case, which leaves the collection-state
            // fallthrough below intact for shared-field-owner detection.
            List<ReceiverTarget> declaredTargets = typeIndex.expandDeclaredType(
                    receiverTypeForCall(targetInvocation.getType(), outerMethodName), outerMethodName);
            if (!declaredTargets.isEmpty()) {
                return declaredTargets.stream()
                        .map(target -> new ReceiverTarget(
                                target.componentId(),
                                outerMethodName,
                                ObjectFlowEvidence.ACCESSOR_RETURN,
                                ObjectFlowEvidence.ACCESSOR_RETURN.confidence(),
                                target.expansionCapped()))
                        .toList();
            }
            if (!COLLECTION_STATE_ACCESS_METHODS.contains(outerMethodName)) {
                return List.of();
            }
        }
        String accessorName = targetInvocation.getExecutable().getSimpleName();
        if (GENERIC_JAVA_API_METHODS.contains(accessorName)) {
            return List.of();
        }
        ObjectFlowEvidence fallbackEvidence;
        if (COLLECTION_STATE_ACCESS_METHODS.contains(outerMethodName)) {
            fallbackEvidence = ObjectFlowEvidence.ACCESSOR_STATE_OWNER;
            CtExpression<?> called = targetInvocation.getTarget();
            if (called != null && called.getType() != null) {
                String owner = called.getType().getQualifiedName();
                if (projectTypes.stream().anyMatch(type -> owner.equals(type.getQualifiedName()))) {
                    return targetFor(owner, outerMethodName, fallbackEvidence);
                }
            }
        } else {
            fallbackEvidence = ObjectFlowEvidence.ACCESSOR_NAME_FALLBACK;
        }
        return projectTypes.stream()
                .filter(type -> hasMethod(type, accessorName))
                .findFirst()
                .map(type -> targetFor(type.getQualifiedName(), outerMethodName, fallbackEvidence))
                .orElse(List.of());
    }

    /**
     * True when {@code outerMethodName} is invoked on a parameterized container rather than on the
     * element the container holds. Only parameterized receivers qualify, so a project type that
     * happens to declare {@code filter} or {@code map} keeps its edge.
     */
    /**
     * Resolves the type a call actually dispatches on. A parameterized receiver is unwrapped to its
     * element type — which is what makes {@code List<Order>} usable as {@code Order} — except when
     * the method belongs to the container's own API, where the element never receives the call.
     *
     * @return the qualified type name to resolve against, or {@code ""} to resolve nothing
     */
    private static String receiverTypeForCall(CtTypeReference<?> receiverType, String methodName) {
        if (receiverType == null || isContainerApiCall(receiverType, methodName)) {
            return "";
        }
        return elementOrDeclaredType(receiverType);
    }

    /**
     * True when {@code methodName} is invoked on a parameterized container rather than on the
     * element it holds. Only parameterized receivers qualify, so a project type that happens to
     * declare {@code filter} or {@code map} keeps its edge.
     *
     * <p>{@link #COLLECTION_STATE_ACCESS_METHODS} is deliberately not exempted here. That set
     * exists so {@code resolveAccessorTarget} can fall through to shared-field-owner detection,
     * which is a different question from which type receives the call: {@code cache.put(k, v)}
     * identifies {@code cache} as written state, but {@code put} still runs on the Map, never on
     * the value type.
     */
    private static boolean isContainerApiCall(CtTypeReference<?> receiverType, String methodName) {
        return !receiverType.getActualTypeArguments().isEmpty() && GENERIC_JAVA_API_METHODS.contains(methodName);
    }

    /** Returns an array component, first generic argument, or the declared qualified type name. */
    private static String elementOrDeclaredType(CtTypeReference<?> type) {
        if (type == null) return "";
        if (type instanceof spoon.reflect.reference.CtArrayTypeReference<?> arrayType) {
            return arrayType.getComponentType().getQualifiedName();
        }
        if (!type.getActualTypeArguments().isEmpty()) {
            return type.getActualTypeArguments().getFirst().getQualifiedName();
        }
        return type.getQualifiedName();
    }

    /** Finds a named field on a type or its resolvable superclass chain. */
    private static CtField<?> field(CtType<?> owner, String fieldName) {
        CtType<?> current = owner;
        while (current != null) {
            for (CtField<?> field : current.getFields()) {
                if (fieldName.equals(field.getSimpleName())) {
                    return field;
                }
            }
            CtTypeReference<?> superclass = current.getSuperclass();
            current = superclass != null ? superclass.getTypeDeclaration() : null;
        }
        return null;
    }

    /** Reports whether a type exposes a method with the requested simple name. */
    private static boolean hasMethod(CtType<?> type, String methodName) {
        for (CtMethod<?> method : type.getMethods()) {
            if (methodName.equals(method.getSimpleName())) {
                return true;
            }
        }
        return false;
    }

    /** Extracts the allocated qualified type from a constructor-call expression. */
    private static String constructorType(CtExpression<?> expression) {
        if (expression instanceof CtConstructorCall<?> constructorCall && constructorCall.getType() != null) {
            return constructorCall.getType().getQualifiedName();
        }
        return null;
    }

    /** Creates a single receiver target for a nonblank qualified type and evidence kind. */
    private static List<ReceiverTarget> targetFor(
            String qualifiedName, String methodName, ObjectFlowEvidence evidence) {
        if (StringUtils.isBlank(qualifiedName)) {
            return List.of();
        }
        return List.of(new ReceiverTarget(qualifiedName, methodName, evidence, evidence.confidence(), false));
    }

    /** Resolves the simple variable name represented by an expression. */
    private static String variableName(CtExpression<?> expression) {
        if (expression instanceof CtVariableRead<?> variableRead && variableRead.getVariable() != null) {
            return variableRead.getVariable().getSimpleName();
        }
        CtVariable<?> variable = variable(expression);
        if (variable != null) {
            return variable.getSimpleName();
        } else {
            return null;
        }
    }

    /** Resolves a variable-read declaration, tolerating no-classpath Spoon lookup failures. */
    private static CtVariable<?> variable(CtExpression<?> expression) {
        if (expression instanceof CtVariableRead<?> variableRead) {
            var reference = variableRead.getVariable();
            if (reference == null) {
                return null;
            }
            try {
                CtVariable<?> declaration = reference.getDeclaration();
                if (declaration != null) {
                    return declaration;
                }
            } catch (RuntimeException _) {
                // Spoon can fail declaration lookup for unresolved no-classpath locals.
            }
        }
        return null;
    }

    /** Indexes the first architecture component for each nonblank qualified name. */
    private static Map<String, Component> componentByQualifiedName(ArchitectureModel architecture) {
        Span span = tracer().spanBuilder("objectflow.component-index").startSpan();
        try (var _ = span.makeCurrent()) {
            Map<String, Component> components = new LinkedHashMap<>();
            for (Component component : architecture.components) {
                if (StringUtils.isNotBlank(component.qualifiedName)) {
                    components.putIfAbsent(component.qualifiedName, component);
                }
            }
            span.setAttribute("architecture-components", architecture.components.size());
            span.setAttribute("qualified-components", components.size());
            return components;
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getMessage());
            throw e;
        } finally {
            span.end();
        }
    }

    /** Returns a stable transitive closure of a type's superclass and interfaces. */
    private static List<String> supertypeClosure(CtType<?> type, Map<String, CtType<?>> projectTypeByQualifiedName) {
        Set<String> closure = new LinkedHashSet<>();
        Set<String> visited = new LinkedHashSet<>();
        collectSupertype(type.getSuperclass(), type.getQualifiedName(), projectTypeByQualifiedName, closure, visited);
        for (CtTypeReference<?> superInterface : sortedTypeReferences(type.getSuperInterfaces())) {
            collectSupertype(superInterface, type.getQualifiedName(), projectTypeByQualifiedName, closure, visited);
        }
        return List.copyOf(closure);
    }

    /** Recursively collects a supertype once while excluding the concrete type itself. */
    private static void collectSupertype(
            CtTypeReference<?> supertype,
            String concreteQualifiedName,
            Map<String, CtType<?>> projectTypeByQualifiedName,
            Set<String> closure,
            Set<String> visited) {
        if (supertype == null) {
            return;
        }
        String qualifiedName = supertype.getQualifiedName();
        if (StringUtils.isBlank(qualifiedName) || !visited.add(qualifiedName)) {
            return;
        }
        if (!qualifiedName.equals(concreteQualifiedName)) {
            closure.add(qualifiedName);
        }

        CtType<?> declaration = projectTypeByQualifiedName.get(qualifiedName);
        if (declaration == null) {
            return;
        }
        collectSupertype(
                declaration.getSuperclass(), concreteQualifiedName, projectTypeByQualifiedName, closure, visited);
        for (CtTypeReference<?> superInterface : sortedTypeReferences(declaration.getSuperInterfaces())) {
            collectSupertype(superInterface, concreteQualifiedName, projectTypeByQualifiedName, closure, visited);
        }
    }

    /** Sorts type references deterministically by nullable qualified name. */
    private static List<CtTypeReference<?>> sortedTypeReferences(Set<CtTypeReference<?>> typeReferences) {
        return typeReferences.stream()
                .sorted(Comparator.comparing(
                        CtTypeReference::getQualifiedName, Comparator.nullsLast(String::compareTo)))
                .toList();
    }

    /** Registers a distinct concrete implementation under a different declared type. */
    private static boolean registerImplementation(
            Map<String, List<ObjectFlowIndex.TypeFact>> implementations,
            String declaredQualifiedName,
            ObjectFlowIndex.TypeFact concreteType) {
        if (declaredQualifiedName == null || declaredQualifiedName.equals(concreteType.qualifiedName())) {
            return false;
        }
        List<ObjectFlowIndex.TypeFact> typeImplementations =
                implementations.computeIfAbsent(declaredQualifiedName, ignored -> new ArrayList<>());
        if (!typeImplementations.contains(concreteType)) {
            typeImplementations.add(concreteType);
            return true;
        }
        return false;
    }

    /**
     * Receiver targets paired with the strategy that resolved them.
     *
     * @param targets candidate runtime receivers
     * @param path resolution strategy used for metrics
     */
    private record ReceiverResolution(List<ReceiverTarget> targets, ReceiverResolutionPath path) {
        /** Normalizes an empty successful lookup to the unresolved result. */
        private static ReceiverResolution of(List<ReceiverTarget> targets, ReceiverResolutionPath path) {
            if (targets.isEmpty()) {
                return unresolved();
            }
            return new ReceiverResolution(targets, path);
        }

        /** Returns the canonical empty unresolved result. */
        private static ReceiverResolution unresolved() {
            return new ReceiverResolution(List.of(), ReceiverResolutionPath.UNRESOLVED);
        }
    }

    /** High-level strategy used to resolve an invocation receiver. */
    private enum ReceiverResolutionPath {
        ARRAY_FIELD,
        ACCESSOR,
        LOCAL,
        FIELD,
        DECLARED_VARIABLE,
        UNRESOLVED
    }

    /** Accumulates receiver-resolution outcomes and evidence counts for tracing telemetry. */
    private static final class ReceiverResolutionStats {
        private long unresolvedInvocations;
        private long resolvedInvocations;
        private long receiverTargets;
        private long fieldTargets;
        private long constructorAssignmentTargets;
        private long localAssignmentTargets;
        private long collectionElementTargets;
        private long arrayElementTargets;
        private long accessorTargets;
        private long accessorNameFallbackTargets;
        private long declaredTypeTargets;
        private long declaredInterfaceOnlyTargets;
        private long polymorphicTargets;

        /** Incorporates one invocation resolution into aggregate counters. */
        private void record(ReceiverResolution resolved) {
            if (resolved.targets().isEmpty()) {
                unresolvedInvocations++;
                return;
            }
            resolvedInvocations++;
            receiverTargets += resolved.targets().size();
            if (resolved.path() == ReceiverResolutionPath.FIELD
                    || resolved.path() == ReceiverResolutionPath.ARRAY_FIELD) {
                fieldTargets += resolved.targets().size();
            }
            for (ReceiverTarget target : resolved.targets()) {
                switch (target.evidence()) {
                    case CONSTRUCTOR_ASSIGNMENT -> constructorAssignmentTargets++;
                    case LOCAL_ASSIGNMENT -> localAssignmentTargets++;
                    case COLLECTION_ELEMENT_ALLOCATION -> collectionElementTargets++;
                    case ARRAY_ELEMENT_ALLOCATION -> arrayElementTargets++;
                    case ACCESSOR_RETURN, ACCESSOR_STATE_OWNER -> accessorTargets++;
                    case ACCESSOR_NAME_FALLBACK -> accessorNameFallbackTargets++;
                    case DECLARED_FIELD_TYPE, GENERIC_ELEMENT_TYPE -> declaredTypeTargets++;
                    case DECLARED_INTERFACE_ONLY -> declaredInterfaceOnlyTargets++;
                    case SMALL_POLYMORPHIC_EXPANSION -> polymorphicTargets++;
                }
            }
        }

        /** Writes all aggregate counters to an OpenTelemetry span. */
        private void apply(Span span) {
            span.setAttribute("resolved-invocations", resolvedInvocations);
            span.setAttribute("unresolved-invocations", unresolvedInvocations);
            span.setAttribute("receiver-targets", receiverTargets);
            span.setAttribute("constructor-assignment-targets", constructorAssignmentTargets);
            span.setAttribute("field-targets", fieldTargets);
            span.setAttribute("local-assignment-targets", localAssignmentTargets);
            span.setAttribute("collection-element-targets", collectionElementTargets);
            span.setAttribute("array-element-targets", arrayElementTargets);
            span.setAttribute("accessor-targets", accessorTargets);
            span.setAttribute("accessor-name-fallback-targets", accessorNameFallbackTargets);
            span.setAttribute("declared-type-targets", declaredTypeTargets);
            span.setAttribute("declared-interface-only-targets", declaredInterfaceOnlyTargets);
            span.setAttribute("polymorphic-targets", polymorphicTargets);
        }
    }
}
