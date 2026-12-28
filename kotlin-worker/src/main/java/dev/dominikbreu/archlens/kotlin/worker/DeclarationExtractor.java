package dev.dominikbreu.archlens.kotlin.worker;

import com.intellij.openapi.editor.Document;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiErrorElement;
import com.intellij.psi.util.PsiTreeUtil;
import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.CallableKind;
import dev.dominikbreu.archlens.extractor.frontend.CallableTrait;
import dev.dominikbreu.archlens.extractor.frontend.FrontendDiagnostic;
import dev.dominikbreu.archlens.extractor.frontend.PropertyDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.PropertyTrait;
import dev.dominikbreu.archlens.extractor.frontend.Severity;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKind;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jetbrains.kotlin.analysis.api.KaSession;
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotated;
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue;
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaContextParameterSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality;
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility;
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol;
import org.jetbrains.kotlin.analysis.api.types.KaType;
import org.jetbrains.kotlin.name.ClassId;
import org.jetbrains.kotlin.name.Name;
import org.jetbrains.kotlin.psi.KtAnnotationEntry;
import org.jetbrains.kotlin.psi.KtCallableDeclaration;
import org.jetbrains.kotlin.psi.KtClassInitializer;
import org.jetbrains.kotlin.psi.KtClassOrObject;
import org.jetbrains.kotlin.psi.KtConstructor;
import org.jetbrains.kotlin.psi.KtDeclaration;
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration;
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry;
import org.jetbrains.kotlin.psi.KtEnumEntry;
import org.jetbrains.kotlin.psi.KtFile;
import org.jetbrains.kotlin.psi.KtFunctionLiteral;
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry;
import org.jetbrains.kotlin.psi.KtNamedFunction;
import org.jetbrains.kotlin.psi.KtParameter;
import org.jetbrains.kotlin.psi.KtPrimaryConstructor;
import org.jetbrains.kotlin.psi.KtProperty;
import org.jetbrains.kotlin.psi.KtPropertyAccessor;
import org.jetbrains.kotlin.psi.KtSecondaryConstructor;
import org.jetbrains.kotlin.psi.KtStringTemplateExpression;
import org.jetbrains.kotlin.psi.KtSuperTypeList;
import org.jetbrains.kotlin.psi.KtTypeReference;

/**
 * Finds the declarations of one file. The syntax tree supplies structure and locations, the analysis
 * session types. Types that cannot be resolved keep the name the source gives them.
 */
final class DeclarationExtractor {
    static final String CONSTRUCTOR = "<init>";
    private static final String COMPOSABLE = "androidx.compose.runtime.Composable";
    private static final ClassId JVM_NAME = ClassId.fromString("kotlin/jvm/JvmName");
    private static final ClassId JVM_OVERLOADS = ClassId.fromString("kotlin/jvm/JvmOverloads");
    private static final ClassId JVM_STATIC = ClassId.fromString("kotlin/jvm/JvmStatic");
    private static final ClassId JVM_FIELD = ClassId.fromString("kotlin/jvm/JvmField");

    private final KaSession session;
    private final KtFile file;
    private final Declared declared;
    private final String path;
    private final Document document;
    private final TypeNames names;
    private final FileFacts facts = new FileFacts();
    /** Lambdas found so far by owner and enclosing name, which overloads share. */
    private final Map<String, Integer> lambdas = new HashMap<>();
    /** Keys of functions inside code, which may repeat in separate blocks. */
    private final Set<SymbolKey> localKeys = new HashSet<>();

    DeclarationExtractor(KaSession session, KtFile file, String path, Declared declared) {
        this.session = session;
        this.declared = declared;
        this.file = file;
        this.path = path;
        this.document = file.getViewProvider().getDocument();
        this.names = new TypeNames(session, file);
    }

    /**
     * Where members are declared.
     *
     * @param name canonical owner of the members
     * @param jvmName class that contains them on the JVM
     * @param outer class that also offers a companion's static members, or {@code null}
     * @param file whether the owner is the file itself
     */
    private record Owner(String name, String jvmName, String outer, boolean file) {}

    FileFacts extract() {
        List<KtDeclaration> declarations = file.getDeclarations();
        String packageName = file.getPackageFqName().asString();
        String name = packageName.isEmpty() ? file.getName() : packageName + "." + file.getName();
        String facade = packageName.isEmpty() ? facade() : packageName + "." + facade();
        if (declarations.stream().anyMatch(KtCallableDeclaration.class::isInstance)) {
            facts.types.add(new TypeDeclaration(
                    SymbolKey.type(name),
                    List.of(SymbolKey.type(facade)),
                    TypeKind.FILE,
                    null,
                    List.of(),
                    new SourceLocation(path, 1)));
        }
        members(declarations, new Owner(name, facade, null, true));

        PsiErrorElement error = PsiTreeUtil.findChildOfType(file, PsiErrorElement.class);
        if (error != null) {
            facts.diagnostics.add(new FrontendDiagnostic(
                    Severity.ERROR, "syntax", error.getErrorDescription(), locate(error.getTextOffset())));
        }
        return facts;
    }

    /** Names the class that holds the file's functions on the JVM, as the compiler derives it. */
    private String facade() {
        for (KtAnnotationEntry annotation : file.getAnnotationEntries()) {
            Name shortName = annotation.getShortName();
            if (shortName == null
                    || !"JvmName".equals(shortName.asString())
                    || annotation.getValueArguments().isEmpty()) continue;
            if (annotation.getValueArguments().getFirst().getArgumentExpression()
                    instanceof KtStringTemplateExpression name) {
                return PsiTreeUtil.getChildrenOfTypeAsList(name, KtLiteralStringTemplateEntry.class).stream()
                        .map(PsiElement::getText)
                        .collect(Collectors.joining());
            }
        }
        String name = file.getName().substring(0, file.getName().lastIndexOf('.'));
        StringBuilder facade = new StringBuilder();
        name.chars().forEach(c -> facade.append(Character.isJavaIdentifierPart(c) ? (char) c : '_'));
        if (!Character.isJavaIdentifierStart(facade.charAt(0))) facade.insert(0, '_');
        facade.setCharAt(0, Character.toUpperCase(facade.charAt(0)));
        return facade.append("Kt").toString();
    }

    private void members(List<KtDeclaration> declarations, Owner owner) {
        Map<KtDeclaration, SymbolKey> keys = keys(declarations, owner);
        keys.forEach(declared::add);
        for (KtDeclaration declaration : declarations) {
            switch (declaration) {
                // An entry's body belongs to an anonymous class; its functions are told apart by its name.
                case KtEnumEntry entry -> enumEntry(entry, owner);
                case KtClassOrObject type -> type(type);
                case KtNamedFunction function -> {
                    if (keys.containsKey(function)) function(function, keys.get(function), owner);
                }
                case KtProperty property -> {
                    if (keys.containsKey(property)) property(property, keys.get(property), owner);
                }
                default -> {}
            }
        }
        mains(declarations, keys, owner);
    }

    private void type(KtClassOrObject type) {
        ClassId id = type.getClassId();
        // Without a name there is nothing to refer to.
        if (id == null || !(session.getClassSymbol(type) instanceof KaNamedClassSymbol symbol)) return;
        String name = TypeNames.of(id);
        ClassId outer = id.getOuterClassId();
        TypeKind kind = kind(symbol);
        facts.types.add(new TypeDeclaration(
                SymbolKey.type(name),
                List.of(),
                kind,
                outer == null ? null : TypeNames.of(outer),
                supertypes(type, symbol),
                annotations(type),
                locate(type.getTextOffset())));

        Owner owner =
                new Owner(name, name, kind == TypeKind.COMPANION && outer != null ? TypeNames.of(outer) : null, false);
        constructors(type, kind, owner);
        members(type.getDeclarations(), owner);
    }

    /** Names the annotations of a type. Broken code can have some without a name. */
    private List<String> annotations(KtClassOrObject type) {
        List<String> found = new ArrayList<>();
        for (KtAnnotationEntry annotation : type.getAnnotationEntries()) {
            KtTypeReference written = annotation.getTypeReference();
            String name = written == null ? null : names.name(session.getType(written), written, false);
            if (name != null) found.add(name);
        }
        return found;
    }

    private static TypeKind kind(KaNamedClassSymbol symbol) {
        return switch (symbol.getClassKind()) {
            case INTERFACE -> TypeKind.INTERFACE;
            case ENUM_CLASS -> TypeKind.ENUM;
            case ANNOTATION_CLASS -> TypeKind.ANNOTATION;
            case OBJECT -> TypeKind.OBJECT;
            case COMPANION_OBJECT -> TypeKind.COMPANION;
            default -> {
                if (symbol.isData()) yield TypeKind.DATA_CLASS;
                yield symbol.isInline() ? TypeKind.VALUE_CLASS : TypeKind.CLASS;
            }
        };
    }

    private List<String> supertypes(KtClassOrObject type, KaNamedClassSymbol symbol) {
        // The written entries, so that unresolved ones count; then what the compiler adds, such as Enum.
        Set<String> supertypes = new java.util.LinkedHashSet<>();
        type.getSuperTypeListEntries().forEach(entry -> {
            KtTypeReference written = entry.getTypeReference();
            String name = written == null ? null : names.name(session.getType(written), written, false);
            if (name != null) supertypes.add(name);
        });
        for (KaType supertype : symbol.getSuperTypes()) {
            String name = names.name(supertype, null, false);
            if (name != null && !"kotlin.Any".equals(name)) supertypes.add(name);
        }
        return List.copyOf(supertypes);
    }

    private void enumEntry(KtEnumEntry entry, Owner owner) {
        SymbolKey key = SymbolKey.property(owner.name(), entry.getName());
        declared.add(entry, key);
        facts.properties.add(new PropertyDeclaration(
                key, List.of(), owner.name(), false, List.of(PropertyTrait.STORED), locate(entry.getTextOffset())));
        code(entry, key, owner, entry.getName());
    }

    private void constructors(KtClassOrObject type, TypeKind kind, Owner owner) {
        SymbolKey primary = SymbolKey.callable(owner.name(), CONSTRUCTOR, null, List.of());
        boolean constructible = kind != TypeKind.INTERFACE && kind != TypeKind.OBJECT && kind != TypeKind.COMPANION;
        KtPrimaryConstructor written = type.getPrimaryConstructor();
        if (written != null) {
            primary = constructor(written, owner);
            for (KtParameter parameter : written.getValueParameters()) {
                if (parameter.hasValOrVar()) constructorProperty(parameter, owner);
            }
        } else if (constructible && type.getSecondaryConstructors().isEmpty()) {
            // The compiler supplies it, and other code can call it.
            declared.add(type, primary);
            facts.callables.add(new CallableDeclaration(
                    primary, List.of(), CallableKind.CONSTRUCTOR, null, List.of(), null, locate(type.getTextOffset())));
        }
        for (KtSecondaryConstructor secondary : type.getSecondaryConstructors()) {
            code(secondary, constructor(secondary, owner), owner, CONSTRUCTOR);
        }

        // Superclass arguments, delegates and initializer blocks run as part of construction.
        KtSuperTypeList supertypes = type.getSuperTypeList();
        if (supertypes != null) code(supertypes, primary, owner, CONSTRUCTOR);
        for (KtDeclaration member : type.getDeclarations()) {
            if (member instanceof KtClassInitializer initializer) code(initializer, primary, owner, CONSTRUCTOR);
        }
        if (written != null) code(written, primary, owner, CONSTRUCTOR);
    }

    private SymbolKey constructor(KtConstructor<?> constructor, Owner owner) {
        KaConstructorSymbol symbol = session.getSymbol(constructor);
        SymbolKey key = SymbolKey.callable(owner.name(), CONSTRUCTOR, null, parameterTypes(symbol, constructor, false));
        declared.add(constructor, key);
        List<SymbolKey> aliases = new ArrayList<>();
        for (List<String> overload : overloads(symbol, constructor, jvmParameterTypes(symbol, constructor))) {
            aliases.addAll(aliases(key, SymbolKey.callable(owner.name(), CONSTRUCTOR, null, overload)));
        }
        facts.callables.add(new CallableDeclaration(
                key,
                aliases,
                CallableKind.CONSTRUCTOR,
                null,
                parameterNames(symbol),
                null,
                locate(constructor.getTextOffset())));
        return key;
    }

    private void constructorProperty(KtParameter parameter, Owner owner) {
        if (!(session.getSymbol(parameter) instanceof KaValueParameterSymbol symbol)) return;
        KaPropertySymbol property = symbol.getPrimaryConstructorProperty();
        SymbolKey key = SymbolKey.property(owner.name(), parameter.getName());
        declared.add(parameter, key);
        facts.properties.add(new PropertyDeclaration(
                key,
                property == null
                        ? List.of()
                        : propertyAliases(key, property, parameter, owner).all(),
                names.name(
                        property == null ? symbol.getReturnType() : property.getReturnType(),
                        parameter.getTypeReference(),
                        false),
                parameter.isMutable(),
                List.of(PropertyTrait.CONSTRUCTOR, PropertyTrait.STORED),
                locate(parameter.getTextOffset())));
    }

    private void property(KtProperty property, SymbolKey key, Owner owner) {
        String type = names.name(session.getSymbol(property).getReturnType(), property.getTypeReference(), false);
        PropertyAliases names = session.getSymbol(property) instanceof KaPropertySymbol symbol
                ? propertyAliases(key, symbol, property, owner)
                : new PropertyAliases(null, null, null);
        List<PropertyTrait> traits = traits(property);
        boolean delegated = traits.contains(PropertyTrait.DELEGATED);
        List<SymbolKey> aliases = new ArrayList<>();
        if (names.field() != null) aliases.add(names.field());
        if (delegated || traits.contains(PropertyTrait.CUSTOM_GETTER)) {
            SymbolKey getter = SymbolKey.getter(key);
            accessor(property, property.getGetter(), key, getter, names.getter(), type);
        } else if (names.getter() != null) {
            aliases.add(names.getter());
        }
        if (property.isVar() && (delegated || traits.contains(PropertyTrait.CUSTOM_SETTER))) {
            accessor(property, property.getSetter(), key, SymbolKey.setter(key, type), names.setter(), null);
        } else if (names.setter() != null) {
            aliases.add(names.setter());
        }
        facts.properties.add(new PropertyDeclaration(
                key, aliases, type, property.isVar(), traits, locate(property.getTextOffset())));
        code(property, key, owner, property.getName());
    }

    private void accessor(
            KtProperty property,
            KtPropertyAccessor written,
            SymbolKey enclosing,
            SymbolKey key,
            SymbolKey alias,
            String type) {
        declared.addAccessor(property, key, type != null);
        facts.callables.add(new CallableDeclaration(
                key,
                alias == null ? List.of() : List.of(alias),
                CallableKind.ACCESSOR,
                enclosing,
                type != null ? List.of() : List.of("value"),
                type,
                locate((written == null ? property : written).getTextOffset())));
    }

    private List<PropertyTrait> traits(KtProperty property) {
        List<PropertyTrait> traits = new ArrayList<>();
        if (property.hasDelegate()) {
            traits.add(PropertyTrait.DELEGATED);
        } else if (session.getSymbol(property) instanceof KaPropertySymbol symbol && symbol.getHasBackingField()) {
            traits.add(PropertyTrait.STORED);
        }
        KtPropertyAccessor getter = property.getGetter();
        KtPropertyAccessor setter = property.getSetter();
        if (getter != null && getter.hasBody()) traits.add(PropertyTrait.CUSTOM_GETTER);
        if (setter != null && setter.hasBody()) traits.add(PropertyTrait.CUSTOM_SETTER);
        return traits;
    }

    private void function(KtNamedFunction function, SymbolKey key, Owner owner) {
        KaFunctionSymbol symbol = session.getSymbol(function);
        List<String> parameters = jvmParameterTypes(symbol, function);
        String jvmName = jvmName(symbol, function.getName());
        List<SymbolKey> aliases = new ArrayList<>();
        List<List<String>> overloads = overloads(symbol, function, parameters);
        for (List<String> overload : overloads) {
            aliases.addAll(aliases(key, SymbolKey.callable(owner.jvmName(), jvmName, null, overload)));
        }
        if (owner.outer() != null && isAnnotated(symbol, JVM_STATIC)) {
            for (List<String> overload : overloads) {
                aliases.add(SymbolKey.callable(owner.outer(), jvmName, null, overload));
            }
        }
        facts.callables.add(new CallableDeclaration(
                key,
                aliases,
                owner.file() ? CallableKind.FUNCTION : CallableKind.METHOD,
                null,
                parameterNames(symbol),
                traits(function, symbol),
                names.name(symbol.getReturnType(), function.getTypeReference(), false),
                locate(function.getTextOffset())));
        code(function, key, owner, function.getName());
    }

    /**
     * Finds the functions and lambdas inside code, including those of its local classes and objects.
     *
     * @param code syntax tree to search below
     * @param enclosing declaration the code belongs to
     * @param owner owner of that declaration
     * @param prefix name of that declaration, which starts the names of those found
     */
    private void code(PsiElement code, SymbolKey enclosing, Owner owner, String prefix) {
        for (PsiElement child = code.getFirstChild(); child != null; child = child.getNextSibling()) {
            switch (child) {
                case KtNamedFunction function
                when function.getName() != null -> {
                    String name = prefix + "$" + function.getName();
                    KaFunctionSymbol symbol = session.getSymbol(function);
                    List<String> types = parameterTypes(symbol, function, false);
                    String receiver = receiver(symbol, function, false);
                    SymbolKey key = SymbolKey.callable(owner.name(), name, receiver, types);
                    for (int i = 2; !localKeys.add(key); i++) {
                        key = SymbolKey.callable(owner.name(), name + "$" + i, receiver, types);
                    }
                    nested(function, symbol, key, CallableKind.LOCAL_FUNCTION, enclosing, owner);
                }
                case KtNamedFunction anonymous ->
                    lambda(anonymous, session.getSymbol(anonymous), enclosing, owner, prefix);
                case KtFunctionLiteral lambda -> lambda(lambda, session.getSymbol(lambda), enclosing, owner, prefix);
                default -> code(child, enclosing, owner, prefix);
            }
        }
    }

    private void lambda(
            KtDeclaration declaration, KaFunctionSymbol symbol, SymbolKey enclosing, Owner owner, String prefix) {
        int number = lambdas.merge(owner.name() + "#" + prefix, 1, Integer::sum);
        // Parameter types may be inferred from missing libraries; the number alone identifies a lambda.
        SymbolKey key = SymbolKey.callable(owner.name(), prefix + "$lambda" + number, null, List.of());
        nested(declaration, symbol, key, CallableKind.LAMBDA, enclosing, owner);
    }

    private void nested(
            KtDeclaration declaration,
            KaFunctionSymbol symbol,
            SymbolKey key,
            CallableKind kind,
            SymbolKey enclosing,
            Owner owner) {
        declared.add(declaration, key);
        KtTypeReference returned = declaration instanceof KtNamedFunction function ? function.getTypeReference() : null;
        facts.callables.add(new CallableDeclaration(
                key,
                List.of(),
                kind,
                enclosing,
                parameterNames(symbol),
                traits(declaration, symbol),
                names.name(symbol.getReturnType(), returned, false),
                locate(declaration.getTextOffset())));
        code(declaration, key, owner, key.name());
    }

    /**
     * Names the functions and properties of one owner. Those that differ only in type arguments, which
     * {@code @JvmName} allows, keep the arguments in their names.
     */
    private Map<KtDeclaration, SymbolKey> keys(List<KtDeclaration> declarations, Owner owner) {
        Map<KtDeclaration, SymbolKey> keys = new HashMap<>();
        Map<SymbolKey, Integer> uses = new HashMap<>();
        for (KtDeclaration declaration : declarations) {
            SymbolKey key = key(declaration, owner, false);
            if (key == null) continue;
            keys.put(declaration, key);
            uses.merge(key, 1, Integer::sum);
        }
        keys.replaceAll((declaration, key) -> uses.get(key) > 1 ? key(declaration, owner, true) : key);
        return keys;
    }

    private SymbolKey key(KtDeclaration declaration, Owner owner, boolean arguments) {
        return switch (declaration) {
            case KtNamedFunction function
            when function.getName() != null -> {
                KaFunctionSymbol symbol = session.getSymbol(function);
                yield SymbolKey.callable(
                        owner.name(),
                        function.getName(),
                        receiver(symbol, function, arguments),
                        parameterTypes(symbol, function, arguments));
            }
            case KtProperty property
            when property.getName() != null ->
                new SymbolKey(
                        SymbolKind.PROPERTY,
                        owner.name(),
                        property.getName(),
                        receiver(session.getSymbol(property), property, arguments),
                        List.of());
            default -> null;
        };
    }

    private String receiver(KaCallableSymbol symbol, KtCallableDeclaration source, boolean arguments) {
        KaReceiverParameterSymbol receiver = symbol.getReceiverParameter();
        if (receiver == null) return null;
        return TypeNames.known(names.name(receiver.getReturnType(), source.getReceiverTypeReference(), arguments));
    }

    private List<String> parameterTypes(KaFunctionSymbol symbol, KtCallableDeclaration source, boolean arguments) {
        List<String> types = new ArrayList<>();
        for (KaContextParameterSymbol context : symbol.getContextParameters()) {
            types.add(TypeNames.known(names.name(context.getReturnType(), null, arguments)));
        }
        List<KtParameter> written = source.getValueParameters();
        List<KaValueParameterSymbol> parameters = symbol.getValueParameters();
        for (int i = 0; i < parameters.size(); i++) {
            KtTypeReference type = written.get(i).getTypeReference();
            String name = TypeNames.known(names.name(typeOf(parameters.get(i)), type, arguments));
            boolean unresolvedArray =
                    parameters.get(i).isVararg() && names.name(parameters.get(i).getReturnType(), null, false) == null;
            types.add(unresolvedArray ? "kotlin.Array<" + TypeNames.known(names.written(type)) + ">" : name);
        }
        return types;
    }

    private List<String> jvmParameterTypes(KaFunctionSymbol symbol, KtCallableDeclaration source) {
        List<String> types = new ArrayList<>();
        for (KaContextParameterSymbol context : symbol.getContextParameters()) {
            types.add(TypeNames.known(names.jvmName(context.getReturnType(), null)));
        }
        KaReceiverParameterSymbol receiver = symbol.getReceiverParameter();
        if (receiver != null) {
            types.add(TypeNames.known(names.jvmName(receiver.getReturnType(), source.getReceiverTypeReference())));
        }
        List<KtParameter> written = source.getValueParameters();
        List<KaValueParameterSymbol> parameters = symbol.getValueParameters();
        for (int i = 0; i < parameters.size(); i++) {
            types.add(TypeNames.known(
                    names.jvmName(typeOf(parameters.get(i)), written.get(i).getTypeReference())));
        }
        if (symbol instanceof KaNamedFunctionSymbol named && named.isSuspend()) {
            types.add("kotlin.coroutines.Continuation");
        }
        return types;
    }

    /** Lists the parameter types of all methods the compiler generates for a function or constructor. */
    private static List<List<String>> overloads(
            KaFunctionSymbol symbol, KtCallableDeclaration source, List<String> jvmTypes) {
        List<KtParameter> written = source.getValueParameters();
        List<Integer> optional = IntStream.range(0, written.size())
                .filter(i -> written.get(i).hasDefaultValue())
                .boxed()
                .toList();
        List<List<String>> overloads = new ArrayList<>(List.of(jvmTypes));
        if (isAnnotated(symbol, JVM_OVERLOADS)) {
            // Context parameters and the receiver come first and are never left out.
            int first = symbol.getContextParameters().size() + (symbol.getReceiverParameter() == null ? 0 : 1);
            List<String> types = new ArrayList<>(jvmTypes);
            for (int parameter : optional.reversed()) {
                types.remove(first + parameter);
                overloads.add(List.copyOf(types));
            }
        } else if (source instanceof KtPrimaryConstructor && !written.isEmpty() && optional.size() == written.size()) {
            overloads.add(List.of());
        }
        return overloads;
    }

    private KaType typeOf(KaValueParameterSymbol parameter) {
        KaType array = parameter.isVararg() ? session.getVarargArrayType(parameter) : null;
        return array != null ? array : parameter.getReturnType();
    }

    private static List<String> parameterNames(KaFunctionSymbol symbol) {
        List<String> parameters = new ArrayList<>();
        symbol.getContextParameters()
                .forEach(parameter -> parameters.add(parameter.getName().asString()));
        symbol.getValueParameters()
                .forEach(parameter -> parameters.add(
                        parameter.getPsi() instanceof KtParameter source && parameterName(source) != null
                                ? parameterName(source)
                                : parameter.getName().asString()));
        return parameters;
    }

    /** Names a parameter. One that is taken apart is known by its parts, such as {@code (key, value)}. */
    static String parameterName(KtParameter parameter) {
        KtDestructuringDeclaration several = parameter.getDestructuringDeclaration();
        return several == null
                ? parameter.getName()
                : several.getEntries().stream()
                        .map(KtDestructuringDeclarationEntry::getName)
                        .collect(Collectors.joining(", ", "(", ")"));
    }

    /**
     * Names under which Java reaches a property, each {@code null} if there is none.
     *
     * @param field field Java accesses directly
     * @param getter method returning the value
     * @param setter method changing the value
     */
    private record PropertyAliases(SymbolKey field, SymbolKey getter, SymbolKey setter) {
        List<SymbolKey> all() {
            return Stream.of(field, getter, setter).filter(Objects::nonNull).toList();
        }
    }

    private PropertyAliases propertyAliases(
            SymbolKey key, KaPropertySymbol property, KtCallableDeclaration source, Owner owner) {
        boolean field = isAnnotated(property, JVM_FIELD)
                || source.hasModifier(org.jetbrains.kotlin.lexer.KtTokens.CONST_KEYWORD);
        if (field) {
            SymbolKey alias = SymbolKey.property(owner.outer() == null ? owner.jvmName() : owner.outer(), key.name());
            return new PropertyAliases(alias.equals(key) ? null : alias, null, null);
        }
        if (property.getVisibility() == KaSymbolVisibility.PRIVATE) return new PropertyAliases(null, null, null);
        KaReceiverParameterSymbol extended = property.getReceiverParameter();
        List<String> receiver = extended == null
                ? List.of()
                : List.of(TypeNames.known(names.jvmName(extended.getReturnType(), source.getReceiverTypeReference())));
        SymbolKey getter = SymbolKey.callable(
                owner.jvmName(), session.getJavaGetterName(property).asString(), null, receiver);
        Name name = session.getJavaSetterName(property);
        if (name == null) return new PropertyAliases(null, getter, null);
        List<String> parameters = new ArrayList<>(receiver);
        parameters.add(TypeNames.known(names.jvmName(property.getReturnType(), source.getTypeReference())));
        return new PropertyAliases(
                null, getter, SymbolKey.callable(owner.jvmName(), name.asString(), null, parameters));
    }

    private static List<SymbolKey> aliases(SymbolKey key, SymbolKey alias) {
        return alias.equals(key) ? List.of() : List.of(alias);
    }

    /** Records the functions the JVM can start, by the rules of the Kotlin compiler. */
    private void mains(List<KtDeclaration> declarations, Map<KtDeclaration, SymbolKey> keys, Owner owner) {
        SymbolKey withoutParameters = null;
        boolean withParameters = false;
        for (KtDeclaration declaration : declarations) {
            if (!(declaration instanceof KtNamedFunction function) || !keys.containsKey(function)) continue;
            SymbolKey key = keys.get(function);
            KaFunctionSymbol symbol = session.getSymbol(function);
            if (!isMain(function, symbol, key, owner)) continue;
            if (key.parameterTypes().isEmpty()) {
                withoutParameters = key;
            } else {
                facts.mains.add(key);
                withParameters = true;
            }
        }
        // The compiler ignores the short form next to the long one.
        if (withoutParameters != null && !withParameters) facts.mains.add(withoutParameters);
    }

    private boolean isMain(KtNamedFunction function, KaFunctionSymbol symbol, SymbolKey key, Owner owner) {
        if (!"main".equals(jvmName(symbol, function.getName()))
                || key.receiver() != null
                || !symbol.getTypeParameters().isEmpty()
                || symbol.getVisibility() == KaSymbolVisibility.PRIVATE
                || !"kotlin.Unit".equals(names.name(symbol.getReturnType(), null, false))) return false;
        boolean arguments = key.parameterTypes().equals(List.of("kotlin.Array<kotlin.String>"));
        if (owner.file()) return arguments || key.parameterTypes().isEmpty();
        return arguments && isAnnotated(symbol, JVM_STATIC);
    }

    private List<CallableTrait> traits(KtDeclaration declaration, KaFunctionSymbol symbol) {
        List<CallableTrait> traits = new ArrayList<>();
        if (symbol instanceof KaNamedFunctionSymbol named && named.isSuspend()) traits.add(CallableTrait.SUSPENDING);
        if (symbol.getModality() == KaSymbolModality.ABSTRACT) traits.add(CallableTrait.ABSTRACT);
        // The import tells which annotation it is, even without the library.
        for (KtAnnotationEntry annotation : declaration.getAnnotationEntries()) {
            if (COMPOSABLE.equals(names.written(annotation.getTypeReference()))) traits.add(CallableTrait.COMPOSABLE);
        }
        return traits;
    }

    private static boolean isAnnotated(KaAnnotated symbol, ClassId annotation) {
        return symbol.getAnnotations().contains(annotation);
    }

    private static String jvmName(KaAnnotated symbol, String name) {
        return symbol.getAnnotations().get(JVM_NAME).stream()
                .flatMap(annotation -> annotation.getArguments().stream())
                .map(argument -> argument.getExpression() instanceof KaAnnotationValue.ConstantValue constant
                        ? String.valueOf(constant.getValue().getValue())
                        : name)
                .findFirst()
                .orElse(name);
    }

    private SourceLocation locate(int offset) {
        return new SourceLocation(path, document.getLineNumber(offset) + 1);
    }
}
