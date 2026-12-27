package dev.dominikbreu.archlens.kotlin.worker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jetbrains.kotlin.analysis.api.KaSession;
import org.jetbrains.kotlin.analysis.api.types.KaClassType;
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType;
import org.jetbrains.kotlin.analysis.api.types.KaErrorType;
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType;
import org.jetbrains.kotlin.analysis.api.types.KaIntersectionType;
import org.jetbrains.kotlin.analysis.api.types.KaType;
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType;
import org.jetbrains.kotlin.name.ClassId;
import org.jetbrains.kotlin.name.FqName;
import org.jetbrains.kotlin.psi.KtFile;
import org.jetbrains.kotlin.psi.KtFunctionType;
import org.jetbrains.kotlin.psi.KtImportDirective;
import org.jetbrains.kotlin.psi.KtNullableType;
import org.jetbrains.kotlin.psi.KtTypeElement;
import org.jetbrains.kotlin.psi.KtTypeReference;
import org.jetbrains.kotlin.psi.KtUserType;

/** Names types of one file the way symbol keys spell them. */
final class TypeNames {
    private static final String ARRAY = "kotlin.Array";

    private final KaSession session;
    private final Map<String, String> imports = new HashMap<>();
    /** Packages imported as a whole. */
    private final List<String> packages = new ArrayList<>();

    TypeNames(KaSession session, KtFile file) {
        this.session = session;
        for (KtImportDirective directive : file.getImportDirectives()) {
            FqName imported = directive.getImportedFqName();
            if (imported == null) continue;
            if (directive.isAllUnder()) {
                packages.add(imported.asString());
                continue;
            }
            String name = imported.asString();
            String alias = directive.getAliasName();
            imports.put(alias != null ? alias : name.substring(name.lastIndexOf('.') + 1), name);
        }
    }

    /**
     * Returns the full name an import gives a name that the compiler could not resolve.
     *
     * @param name simple name
     * @return the full name, or {@code null}; for an import of a whole package only if that is known to have it
     */
    String imported(String name) {
        String written = imports.get(name);
        return written != null ? written : KnownNames.find(name, packages);
    }

    /** Tells whether an import spells a name out. */
    boolean isWritten(String name) {
        return imports.containsKey(name);
    }

    /** Names a type that may be unknown. */
    static String known(String name) {
        return name == null ? "?" : name;
    }

    /** Returns the class a type stands for, or the type itself if there is none. */
    KaType classOf(KaType type) {
        return switch (type) {
            case KaFlexibleType flexible -> classOf(flexible.getLowerBound());
            case KaDefinitelyNotNullType definite -> classOf(definite.getOriginal());
            default -> type;
        };
    }

    /** Names a class with {@code $} between nested classes, as the JVM and the Java frontend do. */
    static String of(ClassId id) {
        String nested = id.getRelativeClassName().asString().replace('.', '$');
        return id.getPackageFqName().isRoot() ? nested : id.getPackageFqName().asString() + "." + nested;
    }

    /**
     * Names a type without nullability.
     *
     * @param type the type
     * @param source where it is written, or {@code null} if it is inferred
     * @param arguments whether to include type arguments; arrays always have them, as on the JVM
     * @return the name; what is written if it cannot be resolved; {@code null} if nothing is
     */
    String name(KaType type, KtTypeReference source, boolean arguments) {
        String name = name(type, arguments, 0);
        return name != null ? name : written(source);
    }

    private String name(KaType type, boolean arguments, int depth) {
        // A type parameter can be bounded by itself.
        if (depth > 5) return "kotlin.Any";
        return switch (type) {
            case KaErrorType _ -> null;
            case KaClassType named -> {
                String name = of(named.getClassId());
                if (named.getTypeArguments().isEmpty() || !arguments && !ARRAY.equals(name)) yield name;
                yield named.getTypeArguments().stream()
                        .map(argument ->
                                argument.getType() == null ? "*" : name(argument.getType(), arguments, depth + 1))
                        .collect(Collectors.joining(",", name + "<", ">"));
            }
            case KaTypeParameterType parameter -> {
                List<KaType> bounds = parameter.getSymbol().getUpperBounds();
                yield bounds.isEmpty() ? "kotlin.Any" : name(bounds.getFirst(), arguments, depth + 1);
            }
            case KaFlexibleType flexible -> name(flexible.getLowerBound(), arguments, depth + 1);
            case KaDefinitelyNotNullType definite -> name(definite.getOriginal(), arguments, depth + 1);
            case KaIntersectionType joined -> name(joined.getConjuncts().getFirst(), arguments, depth + 1);
            default -> null;
        };
    }

    /**
     * Names a type as Java callers see it.
     *
     * @param type the type
     * @param source where it is written, or {@code null}
     * @return erased Java name, such as {@code int} or {@code java.lang.String[]}, or {@code null}
     */
    String jvmName(KaType type, KtTypeReference source) {
        if (!(type instanceof KaErrorType)) {
            String descriptor = session.mapToJvmTypeDescriptor(type);
            int dimensions = descriptor.lastIndexOf('[') + 1;
            String element = element(descriptor.substring(dimensions));
            if (!element.startsWith("error.")) return element + "[]".repeat(dimensions);
        }
        return written(source);
    }

    private static String element(String descriptor) {
        return switch (descriptor.charAt(0)) {
            case 'Z' -> "boolean";
            case 'B' -> "byte";
            case 'C' -> "char";
            case 'S' -> "short";
            case 'I' -> "int";
            case 'J' -> "long";
            case 'F' -> "float";
            case 'D' -> "double";
            case 'V' -> "void";
            default -> descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
        };
    }

    /** Names a type whose class is missing from its source text, completed by the file's imports. */
    String written(KtTypeReference source) {
        KtTypeElement element = source == null ? null : source.getTypeElement();
        while (element instanceof KtNullableType nullable) element = nullable.getInnerType();
        if (element instanceof KtFunctionType function) {
            int receiver = function.getReceiverTypeReference() == null ? 0 : 1;
            return "kotlin.Function" + (function.getParameters().size() + receiver);
        }
        if (!(element instanceof KtUserType named)) return element == null ? null : element.getText();
        StringBuilder nested = new StringBuilder();
        for (KtUserType outer = named.getQualifier(); outer != null; outer = named.getQualifier()) {
            nested.insert(0, "." + named.getReferencedName());
            named = outer;
        }
        String first = named.getReferencedName();
        String full = imported(first);
        return (full == null ? first : full) + nested;
    }
}
