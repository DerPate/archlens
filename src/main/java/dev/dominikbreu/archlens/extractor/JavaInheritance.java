package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.model.Component;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import spoon.reflect.code.CtAssignment;
import spoon.reflect.code.CtBlock;
import spoon.reflect.code.CtExpression;
import spoon.reflect.code.CtFieldRead;
import spoon.reflect.code.CtFieldWrite;
import spoon.reflect.code.CtInvocation;
import spoon.reflect.code.CtLiteral;
import spoon.reflect.code.CtSuperAccess;
import spoon.reflect.code.CtThisAccess;
import spoon.reflect.code.CtVariableRead;
import spoon.reflect.declaration.CtClass;
import spoon.reflect.declaration.CtConstructor;
import spoon.reflect.declaration.CtField;
import spoon.reflect.declaration.CtMethod;
import spoon.reflect.declaration.CtParameter;
import spoon.reflect.declaration.CtType;
import spoon.reflect.declaration.CtTypeParameter;
import spoon.reflect.reference.CtTypeParameterReference;
import spoon.reflect.reference.CtTypeReference;
import spoon.reflect.visitor.filter.TypeFilter;

/**
 * What a type inherits from the types of its module: the code a call on it runs, and the components in the
 * fields of its base classes. A base class serves several subclasses, so both depend on the subclass.
 */
final class JavaInheritance {
    private final CtType<?> type;
    private final Function<String, Component> components;
    private final Function<String, Set<Component>> withSupertype;
    /** The type, its superclasses from the nearest on, then all their interfaces. */
    private final List<CtType<?>> lineage;
    /** What the type parameters of each type in the lineage stand for, by type and parameter. */
    private final Map<String, Map<String, String>> bindings = new HashMap<>();

    private final Map<CtMethod<?>, CtMethod<?>> running = new IdentityHashMap<>();
    private final Map<String, Component> values = new HashMap<>();

    /**
     * Describes the inheritance of a type.
     *
     * @param type the type whose code runs
     * @param components finds the component behind a qualified type name, or returns {@code null}
     * @param withSupertype finds the components with a supertype, written with its type arguments
     */
    JavaInheritance(
            CtType<?> type, Function<String, Component> components, Function<String, Set<Component>> withSupertype) {
        this.type = type;
        this.components = components;
        this.withSupertype = withSupertype;
        this.lineage = lineage(type, bindings);
    }

    /**
     * Lists the supertypes of a type as the type sees them, with its type arguments.
     *
     * @param type a type of the module
     * @return names such as {@code org.example.Store<com.example.Order>}, only of supertypes with arguments
     */
    static Set<String> parameterizedSupertypes(CtType<?> type) {
        Map<String, Map<String, String>> bindings = new HashMap<>();
        Set<String> found = new LinkedHashSet<>();
        for (CtType<?> current : lineage(type, bindings)) {
            for (CtTypeReference<?> supertype : supertypes(current)) {
                String name = name(supertype, bindings.get(current.getQualifiedName()));
                if (name != null && name.contains("<")) found.add(name);
            }
        }
        return found;
    }

    /**
     * Lists the inherited methods with code that others call on the type.
     *
     * @param called tells whether a method, given as {@code type#name}, is called
     * @return methods the type does not override
     */
    List<CtMethod<?>> offered(Predicate<String> called) {
        List<CtMethod<?>> offered = new ArrayList<>();
        for (CtType<?> base : lineage.subList(1, lineage.size())) {
            for (CtMethod<?> method : base.getMethods()) {
                if (method.getBody() == null || method.isPrivate() || method.isStatic()) continue;
                // The caller may know the component by any of its supertypes.
                if (lineage.stream()
                                .anyMatch(seen -> called.test(seen.getQualifiedName() + "#" + method.getSimpleName()))
                        && running(method) == method) offered.add(method);
            }
        }
        return offered;
    }

    /**
     * Finds the code a call on the type's own object runs.
     *
     * @param call a call in the type or in code it inherits
     * @param in type that declares the calling code
     * @return the method with the code, or {@code null} if the call goes elsewhere or fits several methods
     */
    CtMethod<?> called(CtInvocation<?> call, CtType<?> in) {
        CtExpression<?> target = call.getTarget();
        boolean above = target instanceof CtSuperAccess<?>;
        if (target != null && !above && !(target instanceof CtThisAccess<?>)) return null;
        CtMethod<?> bound = call.getExecutable().getDeclaration() instanceof CtMethod<?> method ? method : null;
        // An anonymous class has an object of its own.
        if (above && call.getParent(CtType.class) != in) return null;
        if (bound != null && (bound.isPrivate() || bound.isStatic())) return inherits(bound) ? bound : null;
        List<CtType<?>> searched = above ? lineage.subList(position(in) + 1, lineage.size()) : lineage;
        if (bound != null) return inherits(bound) ? running(bound, searched) : null;
        return named(call, searched);
    }

    /**
     * Finds the code that runs if a method is called on the type.
     *
     * @param method a method of the type or one of its supertypes
     * @return the method with the code, or {@code null} if there is none in the module
     */
    CtMethod<?> running(CtMethod<?> method) {
        if (!inherits(method)) return null;
        if (method.isPrivate() || method.isStatic()) return method;
        if (!running.containsKey(method)) running.put(method, running(method, lineage));
        return running.get(method);
    }

    private static CtMethod<?> running(CtMethod<?> method, List<CtType<?>> searched) {
        for (CtType<?> candidate : searched) {
            for (CtMethod<?> declared : candidate.getMethodsByName(method.getSimpleName())) {
                if (declared.getBody() != null && (declared == method || overrides(declared, method))) return declared;
            }
        }
        return null;
    }

    private static boolean overrides(CtMethod<?> declared, CtMethod<?> method) {
        return declared.getParameters().size() == method.getParameters().size()
                && !declared.isPrivate()
                && !declared.isStatic()
                && (JavaCallables.parameterTypes(declared).equals(JavaCallables.parameterTypes(method))
                        || declared.isOverriding(method));
    }

    /** Finds the method for a call the compiler could not relate to a declaration. */
    private static CtMethod<?> named(CtInvocation<?> call, List<CtType<?>> searched) {
        for (CtType<?> candidate : searched) {
            List<CtMethod<?>> fitting = candidate
                    .getMethodsByName(call.getExecutable().getSimpleName())
                    .stream()
                    .filter(method -> method.getBody() != null
                            && method.getParameters().size()
                                    == call.getArguments().size())
                    .toList();
            if (!fitting.isEmpty()) return fitting.size() == 1 ? fitting.getFirst() : null;
        }
        return null;
    }

    private boolean inherits(CtMethod<?> method) {
        return position(method.getDeclaringType()) < lineage.size();
    }

    private int position(CtType<?> declaring) {
        for (int i = 0; i < lineage.size(); i++) if (lineage.get(i) == declaring) return i;
        return lineage.size();
    }

    /**
     * Finds the component in a field of a base class: what the constructors of the type pass to it, or what
     * the type arguments make of its declared type.
     *
     * @param field field that code reads
     * @return the component, or {@code null} unless there is exactly one
     */
    Component value(CtField<?> field) {
        CtType<?> owner = field.getDeclaringType();
        int position = position(owner);
        if (position == 0 || position == lineage.size() || owner.isInterface()) return null;
        return values.computeIfAbsent(owner.getQualifiedName() + "#" + field.getSimpleName(), _ -> {
            Set<String> passed = new LinkedHashSet<>();
            if (owner instanceof CtClass<?> declaring) {
                for (CtConstructor<?> constructor : declaring.getConstructors()) {
                    for (CtExpression<?> value : assigned(field, constructor)) {
                        collect(value, constructor, position, passed, new HashSet<>());
                    }
                }
            }
            if (passed.isEmpty()) passed.add(name(field.getType(), bindings.get(owner.getQualifiedName())));
            Set<Component> found = passed.stream().map(this::component).collect(Collectors.toSet());
            return found.size() == 1 ? found.iterator().next() : null;
        });
    }

    private static List<CtExpression<?>> assigned(CtField<?> field, CtConstructor<?> constructor) {
        List<CtExpression<?>> values = new ArrayList<>();
        for (CtAssignment<?, ?> assignment : constructor.getElements(new TypeFilter<>(CtAssignment.class))) {
            if (assignment.getAssigned() instanceof CtFieldWrite<?> write
                    && write.getVariable().getSimpleName().equals(field.getSimpleName())) {
                values.add(assignment.getAssignment());
            }
        }
        return values;
    }

    /**
     * Collects the types of the values an expression in a constructor can have. A parameter stands for what
     * the constructors calling this one pass.
     */
    private void collect(
            CtExpression<?> value,
            CtConstructor<?> constructor,
            int position,
            Set<String> found,
            Set<CtParameter<?>> visited) {
        if (value instanceof CtLiteral<?> literal && literal.getValue() == null) return;
        CtParameter<?> parameter = value instanceof CtVariableRead<?> read ? parameter(read, constructor) : null;
        if (parameter == null) {
            found.add(name(value.getType(), bindings.get(lineage.get(position).getQualifiedName())));
            return;
        }
        if (!visited.add(parameter)) return;
        // Whoever creates the component supplies the parameters of its own constructors.
        if (position == 0) found.add(name(parameter.getType(), bindings.get(type.getQualifiedName())));
        int index = constructor.getParameters().indexOf(parameter);
        for (int level = position; level >= Math.max(0, position - 1); level--) {
            if (!(lineage.get(level) instanceof CtClass<?> declaring)) continue;
            for (CtConstructor<?> caller : declaring.getConstructors()) {
                CtInvocation<?> call = delegation(caller);
                if (call != null && call.getArguments().size() > index && calls(call, constructor, level < position)) {
                    collect(call.getArguments().get(index), caller, level, found, visited);
                }
            }
        }
    }

    private static CtParameter<?> parameter(CtVariableRead<?> read, CtConstructor<?> constructor) {
        if (read instanceof CtFieldRead<?>) return null;
        for (CtParameter<?> parameter : constructor.getParameters()) {
            if (parameter.getSimpleName().equals(read.getVariable().getSimpleName())) return parameter;
        }
        return null;
    }

    /** Returns the call of another constructor that a constructor starts with. */
    private static CtInvocation<?> delegation(CtConstructor<?> constructor) {
        CtBlock<?> body = constructor.getBody();
        return body != null
                        && !body.getStatements().isEmpty()
                        && body.getStatement(0) instanceof CtInvocation<?> call
                        && call.getExecutable().isConstructor()
                ? call
                : null;
    }

    /** Tells whether a constructor call reaches a constructor of the same class or of the one above. */
    private static boolean calls(CtInvocation<?> call, CtConstructor<?> constructor, boolean above) {
        if (call.getExecutable().getDeclaration() != null) {
            return call.getExecutable().getDeclaration() == constructor;
        }
        if (above == (call.getTarget() instanceof CtThisAccess<?>)) return false;
        // Not bound: only the number of arguments can tell.
        CtTypeReference<?> named = call.getExecutable().getDeclaringType();
        return call.getArguments().size() == constructor.getParameters().size()
                && (named == null
                        || named.getQualifiedName()
                                .equals(constructor.getDeclaringType().getQualifiedName()));
    }

    /** Finds the component of a type, or the only one that has it as a supertype with the same arguments. */
    private Component component(String type) {
        if (type == null) return null;
        int arguments = type.indexOf('<');
        Component found = components.apply(arguments < 0 ? type : type.substring(0, arguments));
        if (found != null || arguments < 0) return found;
        Set<Component> implementing = withSupertype.apply(type);
        return implementing.size() == 1 ? implementing.iterator().next() : null;
    }

    private static List<CtType<?>> lineage(CtType<?> type, Map<String, Map<String, String>> bindings) {
        bindings.put(type.getQualifiedName(), Map.of());
        List<CtType<?>> lineage = new ArrayList<>(List.of(type));
        for (CtType<?> current = type; current != null; ) {
            current = inherit(current, current.getSuperclass(), bindings);
            if (current != null) lineage.add(current);
        }
        for (int i = 0; i < lineage.size(); i++) {
            CtType<?> current = lineage.get(i);
            for (CtTypeReference<?> reference : sorted(current.getSuperInterfaces())) {
                CtType<?> declared = inherit(current, reference, bindings);
                if (declared != null) lineage.add(declared);
            }
        }
        return lineage;
    }

    /** Returns the declaration of a supertype with source code unless it was seen before. */
    private static CtType<?> inherit(
            CtType<?> from, CtTypeReference<?> supertype, Map<String, Map<String, String>> bindings) {
        CtType<?> declared = supertype == null ? null : supertype.getDeclaration();
        if (declared == null || bindings.containsKey(declared.getQualifiedName())) return null;
        Map<String, String> bound = new LinkedHashMap<>();
        List<CtTypeParameter> parameters = declared.getFormalCtTypeParameters();
        List<CtTypeReference<?>> arguments = supertype.getActualTypeArguments();
        for (int i = 0; i < parameters.size() && i < arguments.size(); i++) {
            bound.put(parameters.get(i).getSimpleName(), name(arguments.get(i), bindings.get(from.getQualifiedName())));
        }
        bindings.put(declared.getQualifiedName(), bound);
        return declared;
    }

    private static List<CtTypeReference<?>> supertypes(CtType<?> type) {
        List<CtTypeReference<?>> supertypes = new ArrayList<>(sorted(type.getSuperInterfaces()));
        if (type.getSuperclass() != null) supertypes.addFirst(type.getSuperclass());
        return supertypes;
    }

    private static List<CtTypeReference<?>> sorted(Collection<CtTypeReference<?>> types) {
        return types.stream()
                .sorted(Comparator.comparing(CtTypeReference::getQualifiedName))
                .toList();
    }

    /**
     * Writes a type with its arguments, replacing type parameters by what they stand for.
     *
     * @return the name, or {@code null} if it depends on a type parameter nothing is known about
     */
    private static String name(CtTypeReference<?> type, Map<String, String> bound) {
        if (type == null) return null;
        if (type instanceof CtTypeParameterReference) return bound.get(type.getSimpleName());
        List<String> arguments = new ArrayList<>();
        for (CtTypeReference<?> argument : type.getActualTypeArguments()) {
            String name = name(argument, bound);
            if (name == null) return type.getQualifiedName();
            arguments.add(name);
        }
        return type.getQualifiedName() + (arguments.isEmpty() ? "" : "<" + String.join(",", arguments) + ">");
    }
}
