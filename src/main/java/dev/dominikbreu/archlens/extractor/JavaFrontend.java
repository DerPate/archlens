package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.CallableKind;
import dev.dominikbreu.archlens.extractor.frontend.CallableTrait;
import dev.dominikbreu.archlens.extractor.frontend.FrontendDiagnostic;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.LanguageFrontend;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.PropertyDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.PropertyTrait;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceCounts;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import spoon.reflect.CtModel;
import spoon.reflect.declaration.CtAnnotationType;
import spoon.reflect.declaration.CtClass;
import spoon.reflect.declaration.CtConstructor;
import spoon.reflect.declaration.CtElement;
import spoon.reflect.declaration.CtEnum;
import spoon.reflect.declaration.CtExecutable;
import spoon.reflect.declaration.CtField;
import spoon.reflect.declaration.CtMethod;
import spoon.reflect.declaration.CtNamedElement;
import spoon.reflect.declaration.CtRecord;
import spoon.reflect.declaration.CtType;

/**
 * Turns the declarations of Spoon models into plain facts. The models belong to the caller, because
 * framework, object-flow and call analysis read them as well.
 */
final class JavaFrontend implements LanguageFrontend {
    private final Map<String, CtModel> models;
    private final Map<String, List<FrontendDiagnostic>> problems;

    /**
     * Creates a frontend over models that are already built.
     *
     * @param models Spoon models by module id
     */
    JavaFrontend(Map<String, CtModel> models) {
        this(models, Map.of());
    }

    /**
     * Creates a frontend over models that are already built.
     *
     * @param models Spoon models by module id
     * @param problems by module id, what kept files from being read completely; one without a location
     *     concerns all files of the module
     */
    JavaFrontend(Map<String, CtModel> models, Map<String, List<FrontendDiagnostic>> problems) {
        this.models = Map.copyOf(models);
        this.problems = Map.copyOf(problems);
    }

    /**
     * Names the language of the models.
     *
     * @return {@link Language#JAVA}
     */
    @Override
    public Language language() {
        return Language.JAVA;
    }

    /**
     * Reads the declarations of every module that has a model.
     *
     * @param modules all modules of the workspace
     * @return one result per module with Java sources
     */
    @Override
    public List<ModuleFacts> extract(List<FrontendModule> modules) {
        return modules.stream()
                .filter(module -> models.containsKey(module.id())
                        && !module.pathsIn(Language.JAVA).isEmpty())
                .map(module -> facts(module, models.get(module.id()), problems.getOrDefault(module.id(), List.of())))
                .toList();
    }

    /** Leaves the models to their owner. */
    @Override
    public void close() {}

    private static ModuleFacts facts(FrontendModule module, CtModel model, List<FrontendDiagnostic> problems) {
        Path root = Path.of(module.root());
        Set<CtType<?>> declared = new LinkedHashSet<>();
        model.getAllTypes().forEach(type -> collect(type, declared));

        List<TypeDeclaration> types = new ArrayList<>();
        List<CallableDeclaration> callables = new ArrayList<>();
        List<PropertyDeclaration> properties = new ArrayList<>();
        for (CtType<?> type : declared) {
            types.add(type(type, root));
            if (type instanceof CtClass<?> implemented) {
                for (CtConstructor<?> constructor : implemented.getConstructors()) {
                    callables.add(callable(type, constructor, CallableKind.CONSTRUCTOR, null, root));
                }
            }
            for (CtMethod<?> method : type.getMethods()) {
                callables.add(
                        callable(type, method, CallableKind.METHOD, JavaCallables.erased(method.getType()), root));
            }
            for (CtField<?> field : type.getFields()) {
                properties.add(new PropertyDeclaration(
                        SymbolKey.property(type.getQualifiedName(), field.getSimpleName()),
                        List.of(),
                        JavaCallables.erased(field.getType()),
                        !field.isFinal(),
                        List.of(PropertyTrait.STORED),
                        location(field, type, root)));
            }
        }
        List<FrontendDiagnostic> located = problems.stream()
                .map(problem -> problem.location() == null
                        ? problem
                        : new FrontendDiagnostic(
                                problem.severity(),
                                problem.category(),
                                problem.message(),
                                new SourceLocation(
                                        relative(Path.of(problem.location().file()), root),
                                        problem.location().line())))
                .toList();
        List<String> failed = located.stream().anyMatch(problem -> problem.location() == null)
                ? module.pathsIn(Language.JAVA)
                : located.stream()
                        .map(problem -> problem.location().file())
                        .distinct()
                        .toList();
        return new ModuleFacts(
                module.id(),
                Language.JAVA,
                types,
                callables,
                properties,
                List.of(),
                ReferenceCounts.NONE,
                List.of(),
                failed,
                located);
    }

    /** Adds a type and the named types nested in it. */
    private static void collect(CtType<?> type, Set<CtType<?>> declared) {
        if (type.isAnonymous()
                || type.isLocalType()
                || type.isShadow()
                || "package-info".equals(type.getSimpleName())) {
            return;
        }
        if (declared.add(type)) type.getNestedTypes().forEach(nested -> collect(nested, declared));
    }

    private static TypeDeclaration type(CtType<?> type, Path root) {
        List<String> supertypes = new ArrayList<>();
        if (type.getSuperclass() != null) supertypes.add(type.getSuperclass().getQualifiedName());
        type.getSuperInterfaces().stream()
                .map(supertype -> supertype.getQualifiedName())
                .sorted()
                .forEach(supertypes::add);
        CtType<?> owner = type.getDeclaringType();
        return new TypeDeclaration(
                SymbolKey.type(type.getQualifiedName()),
                List.of(),
                kind(type),
                owner == null ? null : owner.getQualifiedName(),
                supertypes,
                location(type, type, root));
    }

    private static TypeKind kind(CtType<?> type) {
        return switch (type) {
            case CtAnnotationType<?> _ -> TypeKind.ANNOTATION;
            case CtRecord _ -> TypeKind.RECORD;
            case CtEnum<?> _ -> TypeKind.ENUM;
            default -> type.isInterface() ? TypeKind.INTERFACE : TypeKind.CLASS;
        };
    }

    private static CallableDeclaration callable(
            CtType<?> owner, CtExecutable<?> executable, CallableKind kind, String returnType, Path root) {
        return new CallableDeclaration(
                SymbolKey.callable(
                        owner.getQualifiedName(),
                        executable.getSimpleName(),
                        null,
                        JavaCallables.parameterTypes(executable)),
                List.of(),
                kind,
                null,
                executable.getParameters().stream()
                        .map(CtNamedElement::getSimpleName)
                        .toList(),
                executable instanceof CtMethod<?> method && method.isAbstract()
                        ? List.of(CallableTrait.ABSTRACT)
                        : List.of(),
                returnType,
                location(executable, owner, root));
    }

    /** Locates an element; one the compiler supplies is attributed to its type. */
    private static SourceLocation location(CtElement element, CtType<?> owner, Path root) {
        var position = element.getPosition();
        if (!position.isValidPosition()) position = owner.getPosition();
        if (!position.isValidPosition() || position.getFile() == null) return new SourceLocation("unknown", 0);
        return new SourceLocation(relative(position.getFile().toPath(), root), position.getLine());
    }

    private static String relative(Path source, Path root) {
        Path file = source.toAbsolutePath().normalize();
        String path = file.startsWith(root) ? root.relativize(file).toString() : file.toString();
        return path.replace('\\', '/');
    }
}
