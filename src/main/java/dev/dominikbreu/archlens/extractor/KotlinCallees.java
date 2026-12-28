package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.Resolution;
import dev.dominikbreu.archlens.extractor.frontend.ResolutionStatus;
import dev.dominikbreu.archlens.extractor.frontend.Symbol;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKind;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import dev.dominikbreu.archlens.model.ids.CallableId;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import spoon.reflect.code.CtAbstractInvocation;
import spoon.reflect.code.CtConstructorCall;
import spoon.reflect.code.CtExpression;
import spoon.reflect.code.CtFieldRead;
import spoon.reflect.code.CtInvocation;
import spoon.reflect.code.CtLocalVariable;
import spoon.reflect.code.CtSuperAccess;
import spoon.reflect.code.CtThisAccess;
import spoon.reflect.code.CtTypeAccess;
import spoon.reflect.code.CtVariableRead;
import spoon.reflect.declaration.CtImport;
import spoon.reflect.declaration.CtType;
import spoon.reflect.reference.CtTypeReference;

/**
 * Finds the Kotlin declarations that the code of one Java type calls. Spoon reads Java only, so it knows
 * the names in such a call but nothing they stand for.
 */
final class KotlinCallees {
    private static final String CONSTRUCTOR = "<init>";

    private final WorkspaceSymbols symbols;
    private final String module;
    private final CtType<?> caller;
    private static final Pattern IMPORT = Pattern.compile("import\\s+(static\\s+)?([\\w$.]+)\\.([\\w$]+|\\*)\\s*;?");

    private final Map<String, String> imports = new HashMap<>();
    /** Packages imported as a whole. */
    private final List<String> packages = new ArrayList<>();
    /** Types whose static members are imported as a whole. */
    private final List<String> staticTypes = new ArrayList<>();

    private final Map<String, List<String>> staticMembers = new HashMap<>();
    private final Map<String, Optional<Receiver>> receivers = new HashMap<>();

    /**
     * What a call reaches.
     *
     * @param component component of the declaring type, or null if several types fit
     * @param method name in the source, or the name the call uses if no declaration has it
     * @param callable identity, or {@code null} if the member is a plain property or generated
     * @param ambiguous whether several declarations fit
     * @param returnType type of the result, or {@code null} if unknown
     */
    record Callee(ComponentId component, String method, CallableId callable, boolean ambiguous, String returnType) {}

    /**
     * A Kotlin type.
     *
     * @param type its declaration
     * @param ambiguous whether several modules declare it
     */
    private record Receiver(Symbol type, boolean ambiguous) {}

    /**
     * Prepares to read the code of a type.
     *
     * @param symbols declarations of the workspace
     * @param module registry module of the type
     * @param caller the Java type
     */
    KotlinCallees(WorkspaceSymbols symbols, String module, CtType<?> caller) {
        this.symbols = symbols;
        this.module = module;
        this.caller = caller;
        var position = caller.getPosition();
        if (!position.isValidPosition() || position.getCompilationUnit() == null) return;
        for (CtImport imported : position.getCompilationUnit().getImports()) {
            if (imported.getReference() instanceof CtTypeReference<?> type) {
                imports.put(type.getSimpleName(), type.getQualifiedName());
            } else {
                // Spoon only keeps the kind of import for what it knows, but always the text.
                read(imported);
            }
        }
    }

    private void read(CtImport imported) {
        Matcher text = IMPORT.matcher(imported.toString().strip());
        if (!text.matches()) return;
        boolean isStatic = text.group(1) != null;
        String place = text.group(2);
        String name = text.group(3);
        if ("*".equals(name)) {
            (isStatic ? staticTypes : packages).add(place);
        } else if (isStatic) {
            staticMembers.computeIfAbsent(name, _ -> new ArrayList<>()).add(place);
        } else {
            imports.put(name, place + "." + name);
        }
    }

    /** Finds a function that the file imports by name or with all others of its type, or {@code null}. */
    private Callee imported(String name, CtAbstractInvocation<?> call) {
        List<String> types = new ArrayList<>(staticMembers.getOrDefault(name, List.of()));
        if (types.isEmpty()) types.addAll(staticTypes);
        for (String type : types) {
            Receiver receiver = named(type);
            if (receiver == null) continue;
            Callee callee = callee(receiver, name, call);
            if (callee.callable() != null || callee.ambiguous()) return callee;
        }
        return null;
    }

    /** Returns what a call reaches in Kotlin, or {@code null} if it does not. */
    Callee of(CtAbstractInvocation<?> call) {
        if (call instanceof CtConstructorCall<?> construction) {
            Receiver created = receiver(construction.getType());
            if (created == null || kind(created.type()) == TypeKind.INTERFACE) return null;
            return callee(created, CONSTRUCTOR, call);
        }
        if (!(call instanceof CtInvocation<?> invocation)) return null;
        CtExpression<?> target = invocation.getTarget();
        boolean own = target == null || target instanceof CtThisAccess<?>;
        String name = invocation.getExecutable().getSimpleName();
        if (!own && !(target instanceof CtSuperAccess<?>)) {
            Receiver receiver = receiver(target);
            return receiver == null ? null : callee(receiver, name, call);
        }
        // Whatever the type does not declare itself may come from a Kotlin superclass.
        if (own && !CONSTRUCTOR.equals(name) && !caller.getMethodsByName(name).isEmpty()) return null;
        if (own && CONSTRUCTOR.equals(name) && !isSuperConstructor(invocation)) return null;
        CtTypeReference<?> superclass = caller.getSuperclass();
        Receiver inherited = superclass == null ? null : receiver(superclass);
        if (inherited == null) return own && !CONSTRUCTOR.equals(name) ? imported(name, call) : null;
        Callee callee = callee(inherited, name, call);
        return callee.callable() == null && !callee.ambiguous() && own ? imported(name, call) : callee;
    }

    private boolean isSuperConstructor(CtInvocation<?> call) {
        CtTypeReference<?> declaring = call.getExecutable().getDeclaringType();
        return declaring != null && !declaring.getQualifiedName().equals(caller.getQualifiedName());
    }

    private Callee callee(Receiver receiver, String name, CtAbstractInvocation<?> call) {
        // The call belongs to Kotlin, but choosing any one of these components would invent a target.
        if (receiver.ambiguous()) return new Callee(null, name, null, true, null);
        List<String> types = call.getArguments().stream()
                .map(argument -> argument.getType() == null ? "?" : JavaCallables.erased(argument.getType()))
                .toList();
        List<Symbol> members = symbols.members(module, receiver.type(), name, types.size(), types);
        if (members.size() > 1) {
            return new Callee(symbols.component(receiver.type()), name, null, true, null);
        }
        if (members.isEmpty()) {
            return new Callee(symbols.component(receiver.type()), name, null, false, null);
        }
        Symbol member = members.getFirst();
        ComponentId component = component(member, receiver.type());
        return member.declaration() instanceof CallableDeclaration callable
                ? new Callee(component, member.key().name(), symbols.identity(member), false, callable.returnType())
                : new Callee(component, name, null, false, null);
    }

    private ComponentId component(Symbol member, Symbol receiver) {
        Resolution declaring = symbols.registry()
                .resolve(member.module(), SymbolKey.type(member.key().owner()));
        if (declaring.status() == ResolutionStatus.AMBIGUOUS) return null;
        return symbols.component(
                declaring.candidates().isEmpty()
                        ? receiver
                        : declaring.candidates().getFirst());
    }

    // ── receivers ────────────────────────────────────────────────────────────

    private Receiver receiver(CtExpression<?> expression) {
        return switch (expression) {
            case CtTypeAccess<?> type -> receiver(type.getAccessedType());
            case CtFieldRead<?> field when field.getVariable().getDeclaration() == null -> writtenPath(field);
            case CtInvocation<?> call -> {
                Callee callee = of(call);
                if (callee == null) yield receiver(call.getType());
                yield callee.returnType() == null ? null : named(callee.returnType());
            }
            case CtVariableRead<?> variable
            when variable.getType() == null
                    && variable.getVariable().getDeclaration() instanceof CtLocalVariable<?> local
                    && local.getDefaultExpression() != null -> receiver(local.getDefaultExpression());
            default -> receiver(expression.getType());
        };
    }

    /** Reads what looks like a field of an unknown type: a companion or nested object, or a package's class. */
    private Receiver writtenPath(CtFieldRead<?> field) {
        CtTypeReference<?> owner = field.getVariable().getDeclaringType();
        String name = field.getVariable().getSimpleName();
        if (owner == null) return named(name);
        if ("INSTANCE".equals(name)) {
            Receiver object = receiver(owner);
            if (object != null && kind(object.type()) == TypeKind.OBJECT) return object;
        }
        return named(owner.getQualifiedName() + "." + name);
    }

    private Receiver receiver(CtTypeReference<?> type) {
        return type == null ? null : named(type.getQualifiedName());
    }

    /** Finds the Kotlin type a name stands for in the file, or {@code null}. */
    private Receiver named(String written) {
        return receivers.computeIfAbsent(written, this::find).orElse(null);
    }

    private Optional<Receiver> find(String written) {
        String raw = written.replace('$', '.');
        boolean named = caller.getPackage() != null && !caller.getPackage().isUnnamedPackage();
        String own = named ? caller.getPackage().getQualifiedName() + "." : "";
        // For an unknown name, Spoon guesses a place among those that an import could mean.
        Set<String> names = new LinkedHashSet<>(List.of(raw));
        Stream.concat(Stream.of(own), staticTypes.stream().map(type -> type + "."))
                .filter(place -> !place.isEmpty() && raw.startsWith(place))
                .forEach(place -> names.add(raw.substring(place.length())));
        List<String> readings = new ArrayList<>(List.of(raw));
        for (String name : names) {
            int dot = name.indexOf('.');
            String imported = imports.get(dot < 0 ? name : name.substring(0, dot));
            if (imported != null) readings.add(imported.replace('$', '.') + (dot < 0 ? "" : name.substring(dot)));
        }
        readings.add(own + raw);
        for (String reading : readings) {
            Receiver found = declared(reading);
            if (found != null) return Optional.of(found).filter(type -> isKotlin(type.type()));
        }
        // A package imported as a whole only counts if nothing else explains the name.
        List<Receiver> found = packages.stream()
                .flatMap(place -> names.stream().map(name -> declared(place + "." + name)))
                .filter(Objects::nonNull)
                .toList();
        if (found.isEmpty() || !isKotlin(found.getFirst().type())) return Optional.empty();
        return Optional.of(
                new Receiver(found.getFirst().type(), found.getFirst().ambiguous() || found.size() > 1));
    }

    private static boolean isKotlin(Symbol type) {
        return type.language() == Language.KOTLIN && type.key().kind() == SymbolKind.TYPE;
    }

    /** Finds the type of a full name, whose last parts may be nested types, or {@code null}. */
    private Receiver declared(String reading) {
        String[] parts = reading.split("\\.");
        for (int nested = 0; nested < parts.length; nested++) {
            int outer = parts.length - nested;
            String name = String.join(".", Arrays.copyOf(parts, outer))
                    + (nested == 0 ? "" : "$" + String.join("$", Arrays.copyOfRange(parts, outer, parts.length)));
            Resolution resolution = symbols.registry().resolve(module, SymbolKey.type(name));
            if (resolution.candidates().isEmpty()) continue;
            return new Receiver(resolution.candidates().getFirst(), resolution.status() != ResolutionStatus.RESOLVED);
        }
        return null;
    }

    private static TypeKind kind(Symbol type) {
        return ((TypeDeclaration) type.declaration()).kind();
    }
}
