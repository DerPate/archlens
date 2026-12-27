package dev.dominikbreu.archlens.extractor;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Tells which types of a module are architecture components by the rules for Java: those a framework
 * manages, or every type if the module uses no known framework. The annotations are those the extractors for
 * Java look for.
 */
final class FrameworkComponents {
    /** Annotations of components by qualified and simple name, or {@code null} if every type is one. */
    private final Set<String> annotations;

    private FrameworkComponents(Set<String> annotations) {
        this.annotations = annotations;
    }

    /**
     * Finds the rules for a module.
     *
     * @param technology technology found for the module
     * @param used annotations on types of the module, which reveal a framework that the build does not
     * @return the rules of the framework, or those for plain code
     */
    static FrameworkComponents of(String technology, Collection<String> used) {
        FrameworkComponents known = of(technology);
        if (known.annotations != null) return known;
        return used.stream()
                .map(ArchitectureExtractor::technologyFromAnnotationName)
                .map(FrameworkComponents::of)
                .filter(rules -> rules.annotations != null)
                .findFirst()
                .orElse(known);
    }

    private static FrameworkComponents of(String technology) {
        Set<String> names =
                switch (technology) {
                    case ArchitectureExtractor.SPRING, ArchitectureExtractor.SPRING_BOOT ->
                        SpringExtractor.COMPONENT_ANNOTATIONS;
                    case ArchitectureExtractor.QUARKUS -> QuarkusExtractor.COMPONENT_ANNOTATIONS;
                    case ArchitectureExtractor.JAVAEE -> JavaEEExtractor.COMPONENT_ANNOTATIONS;
                    case null, default -> null;
                };
        if (names == null) return new FrameworkComponents(null);
        Set<String> all = new HashSet<>(names);
        all.addAll(PersistenceEntityTypes.ENTITY_ANNOTATIONS);
        // Without the framework on the classpath only the simple name may be known, as in Java.
        all.addAll(all.stream().map(FrameworkComponents::simple).collect(Collectors.toSet()));
        return new FrameworkComponents(all);
    }

    /** Tells whether a type with these annotations is a component. */
    boolean include(Collection<String> found) {
        return annotations == null
                || found.stream().anyMatch(name -> annotations.contains(name) || annotations.contains(simple(name)));
    }

    private static String simple(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }
}
