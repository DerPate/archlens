package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.Entrypoint;
import dev.dominikbreu.archlens.model.PersistenceOperation;
import dev.dominikbreu.archlens.model.TransactionPolicy;
import dev.dominikbreu.archlens.model.ids.AppId;
import dev.dominikbreu.archlens.model.ids.CallableId;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import spoon.reflect.CtModel;
import spoon.reflect.code.CtInvocation;
import spoon.reflect.declaration.CtExecutable;
import spoon.reflect.declaration.CtMethod;
import spoon.reflect.declaration.CtType;
import spoon.reflect.declaration.CtTypeMember;
import spoon.reflect.reference.CtArrayTypeReference;
import spoon.reflect.reference.CtTypeParameterReference;
import spoon.reflect.reference.CtTypeReference;
import spoon.reflect.visitor.filter.TypeFilter;

/** Derives callable identities from Spoon declarations. */
final class JavaCallables {
    private static final String OBJECT = "java.lang.Object";

    private JavaCallables() {}

    /**
     * Identifies a declared method or constructor.
     *
     * @return the identity, or {@code null} for a lambda or a method without a declaring type
     */
    static CallableId id(CtExecutable<?> executable, AppId module) {
        if (module == null || !(executable instanceof CtTypeMember member) || member.getDeclaringType() == null) {
            return null;
        }
        return CallableId.of(
                module.serialize(),
                member.getDeclaringType().getQualifiedName(),
                null,
                executable.getSimpleName(),
                parameterTypes(executable));
    }

    /** Lists the methods that code calls on other objects as {@code type#name}, with the type the caller sees. */
    static Set<String> calledMethods(CtModel model) {
        Set<String> called = new HashSet<>();
        for (CtInvocation<?> call : model.getElements(new TypeFilter<CtInvocation<?>>(CtInvocation.class))) {
            CtTypeReference<?> type =
                    call.getTarget() == null ? null : call.getTarget().getType();
            if (type != null) {
                called.add(type.getQualifiedName() + "#" + call.getExecutable().getSimpleName());
            }
        }
        return called;
    }

    /** Lists the erased types of the declared parameters. */
    static List<String> parameterTypes(CtExecutable<?> executable) {
        return executable.getParameters().stream()
                .map(parameter -> erased(parameter.getType()))
                .toList();
    }

    /** Names a type as the JVM sees it: without type arguments, a type variable as its bound. */
    static String erased(CtTypeReference<?> type) {
        return switch (type) {
            case null -> OBJECT;
            case CtArrayTypeReference<?> array -> erased(array.getComponentType()) + "[]";
            case CtTypeParameterReference variable -> {
                CtTypeReference<?> bound = variable.getBoundingType();
                yield bound == null || bound.equals(variable) ? OBJECT : erased(bound);
            }
            default -> type.getQualifiedName();
        };
    }

    /**
     * Adds the identity of the declaring method to entrypoints, persistence operations and transaction policies of a module,
     * which framework extractors record by name. An entry that fits no single method stays without one.
     */
    static void identify(Collection<CtType<?>> types, ArchitectureModel model, AppId module) {
        Map<ComponentId, CtType<?>> declared = new HashMap<>();
        for (CtType<?> type : types) declared.putIfAbsent(ComponentId.of(type.getQualifiedName()), type);

        for (Entrypoint entrypoint : model.entrypoints) {
            if (entrypoint.callable != null || entrypoint.source == null) continue;
            entrypoint.callable = onlyMethod(
                    declared.get(entrypoint.componentId),
                    entrypoint.name,
                    module,
                    method -> method.getPosition().isValidPosition()
                            && method.getPosition().getLine() == entrypoint.source.line);
        }
        for (PersistenceOperation operation : model.persistenceOperations) {
            if (operation.callable != null) continue;
            operation.callable = onlyMethod(
                    declared.get(operation.componentId),
                    operation.methodName,
                    module,
                    method -> method.getSignature().equals(operation.methodSignature));
        }
        for (TransactionPolicy policy : model.transactionPolicies) {
            if (policy.callable != null) continue;
            policy.callable = onlyMethod(
                    declared.get(policy.componentId),
                    policy.methodName,
                    module,
                    method -> method.getSignature().equals(policy.methodSignature));
        }
    }

    private static CallableId onlyMethod(CtType<?> type, String name, AppId module, Predicate<CtMethod<?>> matches) {
        if (type == null || name == null) return null;
        List<CtMethod<?>> methods =
                type.getMethodsByName(name).stream().filter(matches).toList();
        return methods.size() == 1 ? id(methods.getFirst(), module) : null;
    }
}
