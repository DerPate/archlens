package dev.dominikbreu.archlens.extractor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import spoon.reflect.declaration.CtElement;
import spoon.reflect.declaration.CtImportKind;
import spoon.reflect.declaration.CtInterface;
import spoon.reflect.declaration.CtMethod;
import spoon.reflect.declaration.CtType;
import spoon.reflect.reference.CtTypeReference;

/**
 * Tells which types are repositories although no annotation says so, by what they inherit in any module of the
 * workspace.
 *
 * <p>A type that inherits from a repository is one, whatever its name. Where the code of a base is not available
 * and its name is unknown, for example because a library moved it, an interface is judged by its signs: what its
 * bases are called, whether they are given a type of the project, and whether it declares queries. One sign alone
 * is not enough, because services declare {@code findByName} too. Those are implemented in the project, while a
 * repository is implemented by the library.
 */
final class RepositoryTypes {
    /** How sure it is that a type is a repository. */
    enum Evidence {
        /** Nothing indicates it. */
        NONE,
        /** Several signs together do. */
        SIGNS,
        /** It inherits from a repository. */
        INHERITED
    }

    private static final Set<String> SPRING_DATA = Set.of(
            "org.springframework.data.repository.Repository",
            "org.springframework.data.repository.CrudRepository",
            "org.springframework.data.repository.ListCrudRepository",
            "org.springframework.data.repository.PagingAndSortingRepository",
            "org.springframework.data.repository.ListPagingAndSortingRepository",
            "org.springframework.data.repository.reactive.ReactiveCrudRepository",
            "org.springframework.data.repository.reactive.ReactiveSortingRepository",
            "org.springframework.data.jpa.repository.JpaRepository",
            "org.springframework.data.mongodb.repository.MongoRepository",
            "org.springframework.data.mongodb.repository.ReactiveMongoRepository");

    /** Annotations by simple name, as those of libraries are often known by that only. */
    private static final String REPOSITORY = "Repository";

    private static final String NO_REPOSITORY = "NoRepositoryBean";
    private static final Set<String> QUERY_ANNOTATIONS = Set.of("Query", "Modifying");

    /** Names from which Spring Data derives queries, such as {@code findAllByCity}. */
    private static final Pattern DERIVED_QUERY =
            Pattern.compile("(find|read|get|query|search|stream|count|exists|delete|remove)\\w*By[A-Z]\\w*");

    /** Types by qualified name, without those that several modules declare. */
    private final Map<String, CtType<?>> declared = new HashMap<>();

    private final Set<String> implemented;

    /**
     * Prepares the decision for the types of a workspace.
     *
     * @param types types of all modules
     */
    RepositoryTypes(Collection<CtType<?>> types) {
        Map<String, List<CtType<?>>> byName = new HashMap<>();
        for (CtType<?> type : types) {
            byName.computeIfAbsent(type.getQualifiedName(), _ -> new ArrayList<>())
                    .add(type);
        }
        byName.forEach((name, found) -> {
            if (found.size() == 1) declared.put(name, found.getFirst());
        });
        implemented = types.stream()
                .filter(type -> !(type instanceof CtInterface<?>))
                .flatMap(type -> lineage(type).keySet().stream())
                .collect(Collectors.toSet());
    }

    /**
     * Judges a type by its supertypes.
     *
     * @param type type without the annotation of a repository
     * @return the evidence that it is a repository, none if it is marked as a mere base of others
     */
    Evidence evidence(CtType<?> type) {
        if (isAnnotated(type, Set.of(NO_REPOSITORY))) return Evidence.NONE;
        Map<String, CtType<?>> lineage = lineage(type);
        if (inheritsRepository(type, lineage)) return Evidence.INHERITED;
        for (CtType<?> base : lineage.values()) {
            if (base != null && base != type && hasSigns(base, lineage(base))) return Evidence.INHERITED;
        }
        return hasSigns(type, lineage) ? Evidence.SIGNS : Evidence.NONE;
    }

    private static boolean inheritsRepository(CtType<?> type, Map<String, CtType<?>> lineage) {
        return lineage.entrySet().stream()
                .anyMatch(base -> base.getValue() == null
                        ? SPRING_DATA.contains(base.getKey())
                        : base.getValue() != type && isAnnotated(base.getValue(), Set.of(REPOSITORY)));
    }

    /** Judges an interface with at least one base whose code is not available. */
    private boolean hasSigns(CtType<?> type, Map<String, CtType<?>> lineage) {
        // With type parameters of its own, it is a base for others.
        if (!(type instanceof CtInterface<?>)
                || !type.getFormalCtTypeParameters().isEmpty()
                || implemented.contains(type.getQualifiedName())
                || !lineage.containsValue(null)) return false;
        boolean named = lineage.entrySet().stream()
                .anyMatch(base -> base.getValue() == null && base.getKey().endsWith(REPOSITORY));
        List<CtType<?>> domain = lineage.values().stream()
                .filter(base -> base != null)
                .flatMap(base -> supertypes(base)
                        .flatMap(supertype ->
                                supertype.getActualTypeArguments().stream().map(argument -> declaration(argument))))
                .filter(argument -> argument != null)
                .<CtType<?>>map(argument -> argument)
                .toList();
        boolean queries = lineage.values().stream()
                .filter(base -> base != null)
                .flatMap(base -> base.getMethods().stream())
                .anyMatch(RepositoryTypes::isQuery);
        return named && (queries || !domain.isEmpty())
                || queries && domain.stream().anyMatch(PersistenceEntityTypes::isEntity);
    }

    private static boolean isQuery(CtMethod<?> method) {
        return method.getBody() == null
                && (DERIVED_QUERY.matcher(method.getSimpleName()).matches() || isAnnotated(method, QUERY_ANNOTATIONS));
    }

    /** Lists a type and all its supertypes by name, with {@code null} for those whose code is not available. */
    private Map<String, CtType<?>> lineage(CtType<?> type) {
        Map<String, CtType<?>> found = new LinkedHashMap<>();
        found.put(type.getQualifiedName(), type);
        collect(type, found);
        return found;
    }

    private void collect(CtType<?> type, Map<String, CtType<?>> found) {
        supertypes(type).forEach(supertype -> {
            CtType<?> declaration = declaration(supertype);
            String name = declaration != null ? declaration.getQualifiedName() : libraryName(type, supertype);
            if (found.containsKey(name)) return;
            found.put(name, declaration);
            if (declaration != null) collect(declaration, found);
        });
    }

    private static Stream<CtTypeReference<?>> supertypes(CtType<?> type) {
        Stream<CtTypeReference<?>> interfaces =
                type.getSuperInterfaces().stream().map(supertype -> supertype);
        return type.getSuperclass() == null ? interfaces : Stream.concat(Stream.of(type.getSuperclass()), interfaces);
    }

    /** Finds the declaration of a type in its own module, or else in the only other one that has it. */
    private CtType<?> declaration(CtTypeReference<?> type) {
        CtType<?> own = type.getDeclaration();
        return own != null ? own : declared.get(type.getQualifiedName());
    }

    /** Completes the name of a library type that is imported with its whole package, which Spoon can't do. */
    private static String libraryName(CtType<?> user, CtTypeReference<?> type) {
        String name = type.getQualifiedName();
        if (!name.equals(type.getSimpleName()) || !user.getPosition().isValidPosition()) return name;
        return user.getPosition().getCompilationUnit().getImports().stream()
                .filter(imported -> imported.getImportKind() == CtImportKind.UNRESOLVED)
                .map(imported -> imported.toString().strip())
                .filter(text -> text.startsWith("import ") && text.endsWith(".*;"))
                .map(text -> text.substring("import ".length(), text.length() - "*;".length()) + name)
                .filter(SPRING_DATA::contains)
                .findFirst()
                .orElse(name);
    }

    private static boolean isAnnotated(CtElement element, Set<String> simpleNames) {
        return element.getAnnotations().stream()
                .anyMatch(annotation ->
                        simpleNames.contains(annotation.getAnnotationType().getSimpleName()));
    }
}
