package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.Component;
import dev.dominikbreu.archlens.model.ComponentType;
import dev.dominikbreu.archlens.model.Entrypoint;
import dev.dominikbreu.archlens.model.EntrypointType;
import dev.dominikbreu.archlens.model.SourceInfo;
import dev.dominikbreu.archlens.model.ids.AppId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import spoon.reflect.declaration.CtElement;
import spoon.reflect.declaration.CtMethod;
import spoon.reflect.declaration.CtType;
import spoon.reflect.declaration.ModifierKind;

/**
 * Conservative fallback extractor for plain Java projects without framework annotations.
 */
public class GenericJavaExtractor {

    /**
     * Type-name suffixes that denote a component which <em>does</em> something, as opposed to one
     * that holds data. Annotation-free code offers no declaration of intent, so the name is the
     * only signal available; every entry here is a widely used Java role suffix rather than a
     * convention private to one codebase.
     *
     * <p>Kept deliberately behavioural. A suffix naming a value — {@code Result}, {@code View},
     * {@code Context}, {@code Evidence} — is left unclassified on purpose: calling those
     * {@code ENTITY} would hide them from workflow diagrams via the boundary-crossing filter, and
     * they are not domain objects in the sense that type means.
     */
    private static final Set<String> SERVICE_SUFFIXES = Set.of(
            "service",
            "server",
            "tool",
            "cache",
            "renderer",
            "extractor",
            "scanner",
            "merger",
            "resolver",
            "builder",
            "factory",
            "provider",
            "manager",
            "handler",
            "listener",
            "validator",
            "mapper",
            "converter",
            "adapter",
            "registry",
            "detector",
            "inferrer",
            "analyzer",
            "parser",
            "projector",
            "normalizer",
            "classifier",
            "linker",
            "tracer",
            "processor",
            "dispatcher",
            "router",
            "executor",
            "collector",
            "generator",
            "planner",
            "recorder",
            "scorer",
            "answerer",
            "condenser",
            "promoter",
            "publisher",
            "subscriber",
            "interceptor");

    /** Creates a fallback extractor using conservative Java naming heuristics. */
    public GenericJavaExtractor() {}

    /**
     * Extracts conservative components from plain Java classes when no framework-specific extractor applies.
     *
     * @param types Spoon types to classify
     * @param model architecture model to update
     * @param appId owning application identifier
     */
    public void extract(Collection<CtType<?>> types, ArchitectureModel model, AppId appId) {
        Set<dev.dominikbreu.archlens.model.ids.ComponentId> existingIds = new HashSet<>();
        for (Component component : model.components) {
            existingIds.add(component.id);
        }

        for (CtType<?> type : types) {
            if (!isApplicationType(type)) continue;

            Component component = toComponent(type, appId);
            if (!existingIds.add(component.id)) continue;

            model.components.add(component);
            model.applications.stream()
                    .filter(app -> app.id.equals(appId))
                    .findFirst()
                    .ifPresent(app -> app.componentIds.add(component.id));

            extractMainEntrypoint(type, component, model);
        }
    }

    private void extractMainEntrypoint(CtType<?> type, Component component, ArchitectureModel model) {
        for (CtMethod<?> method : type.getMethods()) {
            if (isMainMethod(method)) {
                Entrypoint ep = new Entrypoint();
                ep.id = new dev.dominikbreu.archlens.model.ids.EntrypointId(
                        dev.dominikbreu.archlens.model.ids.ComponentId.of(type.getQualifiedName()), "main", "");
                ep.type = EntrypointType.MAIN_METHOD;
                ep.name = "main";
                ep.componentId = component.id;
                ep.source = new SourceInfo(getFile(method), getLine(method), "signature", 1.0);
                model.entrypoints.add(ep);
            }
        }
    }

    private boolean isMainMethod(CtMethod<?> method) {
        return "main".equals(method.getSimpleName())
                && method.isStatic()
                && method.getModifiers().contains(ModifierKind.PUBLIC)
                && "void".equals(method.getType().getSimpleName())
                && method.getParameters().size() == 1
                && method.getParameters().getFirst().getType().toString().contains("String");
    }

    private boolean isApplicationType(CtType<?> type) {
        if (type.isAnonymous() || type.isLocalType() || type.isShadow()) return false;
        String qualifiedName = type.getQualifiedName();
        return qualifiedName != null
                && !qualifiedName.isBlank()
                && !qualifiedName.contains("$")
                && !"package-info".equals(type.getSimpleName());
    }

    private Component toComponent(CtType<?> type, AppId appId) {
        Component component = new Component();
        component.id = dev.dominikbreu.archlens.model.ids.ComponentId.of(type.getQualifiedName());
        component.type = classify(type.getQualifiedName(), type.getSimpleName());
        component.name = type.getSimpleName();
        component.qualifiedName = type.getQualifiedName();
        component.module = appId;
        component.technology = "java";
        component.stereotypes = stereotypes(type);
        component.source = new SourceInfo(getFile(type), getLine(type), "type-relation", 0.55);
        return component;
    }

    /** Guesses a role from names alone, for any language. */
    static ComponentType classify(String type, String name) {
        String qualifiedName = type.toLowerCase(Locale.ROOT);
        String simpleName = name.toLowerCase(Locale.ROOT);

        if (qualifiedName.contains(".model.") || qualifiedName.contains(".dto.")) {
            return ComponentType.ENTITY;
        }
        if (simpleName.endsWith("repository") || simpleName.endsWith("dao")) {
            return ComponentType.REPOSITORY;
        }
        if (simpleName.endsWith("client") || simpleName.endsWith("proxy")) {
            return ComponentType.HTTP_CLIENT;
        }
        if (SERVICE_SUFFIXES.stream().anyMatch(simpleName::endsWith)) {
            return ComponentType.SERVICE;
        }
        if (qualifiedName.contains(".util.") || simpleName.endsWith("utils")) {
            return ComponentType.UTILITY;
        }
        return ComponentType.UNKNOWN;
    }

    private List<String> stereotypes(CtType<?> type) {
        List<String> stereotypes = new ArrayList<>();
        stereotypes.add("plain-java");

        String qualifiedName = type.getQualifiedName();
        int packageEnd = qualifiedName.lastIndexOf('.');
        if (packageEnd > 0) {
            String packageName = qualifiedName.substring(0, packageEnd);
            int segmentStart = packageName.lastIndexOf('.');
            stereotypes.add(segmentStart >= 0 ? packageName.substring(segmentStart + 1) : packageName);
        }
        return stereotypes;
    }

    private String getFile(CtElement element) {
        var position = element.getPosition();
        // isValidPosition() can be true while getFile() is null — Spoon reports a line but no
        // file for sources it did not read from disk (in-memory input, generated types).
        if (position.isValidPosition() && position.getFile() != null) {
            return position.getFile().getAbsolutePath();
        } else {
            return "unknown";
        }
    }

    private int getLine(CtElement element) {
        var position = element.getPosition();
        if (position.isValidPosition()) {
            return position.getLine();
        } else {
            return 0;
        }
    }
}
