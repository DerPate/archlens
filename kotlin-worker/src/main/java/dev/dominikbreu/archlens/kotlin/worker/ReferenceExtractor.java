package dev.dominikbreu.archlens.kotlin.worker;

import com.intellij.openapi.editor.Document;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceCounts;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceKind;
import dev.dominikbreu.archlens.extractor.frontend.ResolutionStatus;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKind;
import dev.dominikbreu.archlens.extractor.frontend.SymbolReference;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.jetbrains.kotlin.analysis.api.KaSession;
import org.jetbrains.kotlin.analysis.api.projectStructure.KaLibraryModule;
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule;
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule;
import org.jetbrains.kotlin.analysis.api.resolution.KaCall;
import org.jetbrains.kotlin.analysis.api.resolution.KaCallInfo;
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall;
import org.jetbrains.kotlin.analysis.api.resolution.KaCompoundVariableAccessCall;
import org.jetbrains.kotlin.analysis.api.resolution.KaErrorCallInfo;
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall;
import org.jetbrains.kotlin.analysis.api.resolution.KaMultiCall;
import org.jetbrains.kotlin.analysis.api.resolution.KaSuccessCallInfo;
import org.jetbrains.kotlin.analysis.api.resolution.KaVariableAccessCall;
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaJavaFieldSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaSamConstructorSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin;
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol;
import org.jetbrains.kotlin.analysis.api.types.KaClassType;
import org.jetbrains.kotlin.analysis.api.types.KaErrorType;
import org.jetbrains.kotlin.analysis.api.types.KaType;
import org.jetbrains.kotlin.lexer.KtTokens;
import org.jetbrains.kotlin.name.CallableId;
import org.jetbrains.kotlin.name.ClassId;
import org.jetbrains.kotlin.psi.KtAnnotationEntry;
import org.jetbrains.kotlin.psi.KtArrayAccessExpression;
import org.jetbrains.kotlin.psi.KtBinaryExpression;
import org.jetbrains.kotlin.psi.KtCallExpression;
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression;
import org.jetbrains.kotlin.psi.KtClassInitializer;
import org.jetbrains.kotlin.psi.KtClassOrObject;
import org.jetbrains.kotlin.psi.KtConstructor;
import org.jetbrains.kotlin.psi.KtConstructorDelegationCall;
import org.jetbrains.kotlin.psi.KtDeclaration;
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration;
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry;
import org.jetbrains.kotlin.psi.KtElement;
import org.jetbrains.kotlin.psi.KtEnumEntry;
import org.jetbrains.kotlin.psi.KtExpression;
import org.jetbrains.kotlin.psi.KtFile;
import org.jetbrains.kotlin.psi.KtForExpression;
import org.jetbrains.kotlin.psi.KtFunctionLiteral;
import org.jetbrains.kotlin.psi.KtImportList;
import org.jetbrains.kotlin.psi.KtInstanceExpressionWithLabel;
import org.jetbrains.kotlin.psi.KtLambdaExpression;
import org.jetbrains.kotlin.psi.KtNameReferenceExpression;
import org.jetbrains.kotlin.psi.KtNamedFunction;
import org.jetbrains.kotlin.psi.KtPackageDirective;
import org.jetbrains.kotlin.psi.KtParameter;
import org.jetbrains.kotlin.psi.KtParenthesizedExpression;
import org.jetbrains.kotlin.psi.KtProperty;
import org.jetbrains.kotlin.psi.KtPropertyAccessor;
import org.jetbrains.kotlin.psi.KtPropertyDelegate;
import org.jetbrains.kotlin.psi.KtReturnExpression;
import org.jetbrains.kotlin.psi.KtSecondaryConstructor;
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry;
import org.jetbrains.kotlin.psi.KtSuperTypeListEntry;
import org.jetbrains.kotlin.psi.KtTypeReference;
import org.jetbrains.kotlin.psi.KtUnaryExpression;
import org.jetbrains.kotlin.psi.KtValueArgumentName;
import org.jetbrains.kotlin.psi.KtWhenConditionInRange;

/**
 * Finds what the declarations of one file use. It runs after the declarations of all files are known,
 * so a target in the same project is named exactly as it was declared.
 */
final class ReferenceExtractor {
    private static final int LONGEST_TEXT = 80;

    private final KaSession session;
    private final Declared declared;
    private final KtFile file;
    private final String path;
    private final Document document;
    private final TypeNames names;
    /** Uses found so far. One line may use the same target twice, which is no further evidence. */
    private final Set<SymbolReference> references = new LinkedHashSet<>();

    private final Map<KtElement, Optional<KaCallInfo>> infos = new IdentityHashMap<>();
    private final Map<KtExpression, Boolean> inPlace = new IdentityHashMap<>();
    private final ValueExtractor values;

    private ReferenceCounts counts = ReferenceCounts.NONE;

    ReferenceExtractor(KaSession session, Declared declared, KtFile file, String path) {
        this.session = session;
        this.declared = declared;
        this.file = file;
        this.path = path;
        this.document = file.getViewProvider().getDocument();
        this.names = new TypeNames(session, file);
        this.values = new ValueExtractor(session, declared, names, document, path, this);
    }

    /** Adds the file's uses to its facts. */
    void extractInto(FileFacts facts) {
        walkChildren(file, List.of());
        facts.references.addAll(references);
        facts.counts = facts.counts.plus(counts);
        values.addTo(facts);
    }

    /** Resolves a call or access once. */
    KaCallInfo info(KtElement element) {
        return infos.computeIfAbsent(element, unresolved -> Optional.ofNullable(session.resolveToCall(unresolved)))
                .orElse(null);
    }

    /**
     * Walks code that belongs to some declarations.
     *
     * @param element syntax tree, or {@code null} for a part the source leaves out
     * @param from declarations that use what the code mentions; several if every constructor runs it
     */
    private void walk(PsiElement element, List<SymbolKey> from) {
        switch (element) {
            case null -> {}
            case KtPackageDirective _ -> {}
            case KtImportList _ -> {}
            case KtAnnotationEntry _ -> {}
            case KtValueArgumentName _ -> {}
            case KtInstanceExpressionWithLabel _ -> {}
            case KtEnumEntry entry -> enumEntry(entry, from);
            case KtClassOrObject type -> type(type, from);
            case KtNamedFunction function -> function(function, from);
            case KtFunctionLiteral lambda -> {
                List<SymbolKey> inside = runsInPlace(lambda) ? from : key(lambda, from);
                values.enter(lambda, from, inside);
                walkChildren(lambda, inside);
                values.leave(lambda, from, inside);
            }
            case KtReturnExpression result -> {
                walkChildren(result, from);
                values.returned(result, from);
            }
            case KtDestructuringDeclaration several -> {
                walkChildren(several, from);
                values.destructured(several, from);
            }
            case KtProperty property -> property(property, from, from);
            case KtTypeReference type -> types(type, null, ReferenceKind.TYPE_USE, from);
            case KtNameReferenceExpression name -> name(name, from);
            case KtCallExpression call -> call(call, from);
            case KtCallableReferenceExpression reference -> {
                resolve(reference, ReferenceKind.CALLABLE_REFERENCE, reference.getCallableReference(), from);
                walk(reference.getReceiverExpression(), from);
            }
            case KtConstructorDelegationCall delegation -> {
                if (!delegation.isImplicit()) resolve(delegation, ReferenceKind.CALL, delegation, from);
                walkChildren(delegation, from);
                if (!delegation.isImplicit()) values.call(delegation, from);
            }
            case KtBinaryExpression binary -> {
                if (isOperatorCall(binary)) resolve(binary, null, binary.getOperationReference(), from);
                walkChildren(binary, from);
                values.operator(binary, from);
            }
            case KtUnaryExpression unary -> {
                if (unary.getOperationToken() != KtTokens.EXCLEXCL) {
                    resolve(unary, null, unary.getOperationReference(), from);
                }
                walkChildren(unary, from);
            }
            case KtArrayAccessExpression _, KtForExpression _, KtWhenConditionInRange _ -> {
                resolve((KtElement) element, null, element, from);
                if (element instanceof KtForExpression loop) values.loop(loop, from);
                walkChildren(element, from);
            }
            case KtDestructuringDeclarationEntry entry -> {
                resolve(entry, null, entry, from);
                walkChildren(entry, from);
            }
            default -> walkChildren(element, from);
        }
    }

    private void walkChildren(PsiElement element, List<SymbolKey> from) {
        for (PsiElement child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            walk(child, from);
        }
    }

    /** Comparisons with {@code ==} reach {@code equals} of nearly every type and say nothing. */
    private static boolean isOperatorCall(KtBinaryExpression binary) {
        var operator = binary.getOperationToken();
        return operator != KtTokens.EQ
                && operator != KtTokens.EQEQ
                && operator != KtTokens.EXCLEQ
                && operator != KtTokens.EQEQEQ
                && operator != KtTokens.EXCLEQEQEQ
                && operator != KtTokens.ANDAND
                && operator != KtTokens.OROR
                && operator != KtTokens.ELVIS;
    }

    // ── declarations ─────────────────────────────────────────────────────────

    /** Names a declaration, or keeps the surrounding ones if it has no name of its own. */
    private List<SymbolKey> key(PsiElement declaration, List<SymbolKey> otherwise) {
        SymbolKey key = declared.key(declaration);
        return key == null ? otherwise : List.of(key);
    }

    private void type(KtClassOrObject type, List<SymbolKey> outer) {
        ClassId id = type.getClassId();
        // An anonymous or local type belongs to the code around it.
        List<SymbolKey> self = id == null ? outer : List.of(SymbolKey.type(TypeNames.of(id)));
        KtConstructor<?> primary = type.getPrimaryConstructor();
        List<SymbolKey> construction = id == null ? outer : construction(type, TypeNames.of(id));

        if (primary != null) values.parameters(primary.getValueParameters(), construction);
        for (KtSuperTypeListEntry entry : type.getSuperTypeListEntries()) {
            types(entry.getTypeReference(), null, ReferenceKind.SUPERTYPE, self);
            if (entry instanceof KtSuperTypeCallEntry call) {
                resolve(call, ReferenceKind.CALL, call, construction);
                walk(call.getValueArgumentList(), construction);
                values.call(call, construction);
            } else {
                // The expression after "by".
                for (KtExpression delegate : PsiTreeUtil.getChildrenOfTypeAsList(entry, KtExpression.class)) {
                    walk(delegate, construction);
                }
            }
        }
        if (primary != null) {
            for (KtParameter parameter : primary.getValueParameters()) {
                parameter(parameter, ReferenceKind.CONSTRUCTOR_PARAMETER, construction);
                if (parameter.hasValOrVar()) {
                    types(
                            parameter.getTypeReference(),
                            null,
                            ReferenceKind.PROPERTY_TYPE,
                            key(parameter, construction));
                }
            }
        }
        for (KtDeclaration member : type.getDeclarations()) {
            switch (member) {
                case KtProperty property ->
                    property(
                            property, key(property, self), isObject(type) ? key(property, construction) : construction);
                case KtClassInitializer initializer -> walkChildren(initializer, construction);
                case KtSecondaryConstructor secondary -> {
                    List<SymbolKey> from = key(secondary, construction);
                    values.parameters(secondary.getValueParameters(), from);
                    secondary
                            .getValueParameters()
                            .forEach(parameter -> parameter(parameter, ReferenceKind.CONSTRUCTOR_PARAMETER, from));
                    walk(secondary.getDelegationCall(), from);
                    walk(secondary.getBodyExpression(), from);
                }
                default -> walk(member, self);
            }
        }
    }

    private static boolean isObject(KtClassOrObject type) {
        return type instanceof org.jetbrains.kotlin.psi.KtObjectDeclaration;
    }

    /** Lists the constructors that run the initializers of a type. */
    private List<SymbolKey> construction(KtClassOrObject type, String name) {
        SymbolKey withoutArguments = SymbolKey.callable(name, DeclarationExtractor.CONSTRUCTOR, null, List.of());
        if (type.getPrimaryConstructor() != null) {
            return key(type.getPrimaryConstructor(), List.of(withoutArguments));
        }
        List<SymbolKey> constructors = new ArrayList<>();
        for (KtSecondaryConstructor secondary : type.getSecondaryConstructors()) {
            // One that delegates to another of the type leaves the initializers to it.
            if (secondary.getDelegationCall().isCallToThis()) continue;
            constructors.addAll(key(secondary, List.of()));
        }
        return constructors.isEmpty() ? List.of(withoutArguments) : constructors;
    }

    private void enumEntry(KtEnumEntry entry, List<SymbolKey> outer) {
        List<SymbolKey> from = key(entry, outer);
        walk(entry.getInitializerList(), from);
        entry.getDeclarations().forEach(member -> walk(member, from));
    }

    private void function(KtNamedFunction function, List<SymbolKey> outer) {
        List<SymbolKey> from = function.getName() == null && runsInPlace(function) ? outer : key(function, outer);
        values.enter(function, outer, from);
        types(function.getReceiverTypeReference(), null, ReferenceKind.PARAMETER_TYPE, from);
        function.getValueParameters().forEach(parameter -> parameter(parameter, ReferenceKind.PARAMETER_TYPE, from));
        types(
                function.getTypeReference(),
                session.getSymbol(function).getReturnType(),
                ReferenceKind.RETURN_TYPE,
                from,
                function);
        walk(function.getBodyExpression(), from);
        values.leave(function, outer, from);
    }

    private void parameter(KtParameter parameter, ReferenceKind kind, List<SymbolKey> from) {
        types(parameter.getTypeReference(), null, kind, from);
        walk(parameter.getDefaultValue(), from);
    }

    /**
     * Walks a property.
     *
     * @param self the property if it is a member, otherwise the code around it
     * @param initialization what runs its initializer
     */
    private void property(KtProperty property, List<SymbolKey> self, List<SymbolKey> initialization) {
        List<SymbolKey> named = key(property, self);
        List<SymbolKey> initializing = initialization.isEmpty() ? named : initialization;
        boolean member = !property.isLocal();
        types(property.getReceiverTypeReference(), null, ReferenceKind.PARAMETER_TYPE, named);
        if (member) {
            KaType type = session.getSymbol(property).getReturnType();
            types(property.getTypeReference(), type, ReferenceKind.PROPERTY_TYPE, named, property);
        } else {
            types(property.getTypeReference(), null, ReferenceKind.TYPE_USE, named);
        }
        walk(property.getInitializer(), initializing);
        values.initialized(property, initializing);
        delegate(property, initializing);
        for (KtPropertyAccessor accessor : property.getAccessors()) {
            List<SymbolKey> from = accessor(property, accessor.isGetter(), named);
            values.parameters(accessor.getValueParameters(), from);
            walk(accessor.getBodyExpression(), from);
            values.accessor(accessor, from);
        }
    }

    private List<SymbolKey> accessor(KtProperty property, boolean reads, List<SymbolKey> otherwise) {
        SymbolKey key = declared.accessor(property, reads);
        return key == null ? otherwise : List.of(key);
    }

    /** Walks a delegate, which is created with the property and called whenever that is used. */
    private void delegate(KtProperty property, List<SymbolKey> initializing) {
        KtPropertyDelegate delegate = property.getDelegate();
        if (delegate == null) return;
        walkChildren(delegate, initializing);
        values.delegated(
                delegate, initializing, accessor(property, true, List.of()), accessor(property, false, List.of()));
        KaCallInfo info = info(delegate);
        if (!(info instanceof KaSuccessCallInfo success)) {
            resolve(delegate, info, null, delegate, initializing);
            return;
        }
        count(ResolutionStatus.RESOLVED);
        for (KaCallableMemberCall<?, ?> call : parts(success.getCall())) {
            List<SymbolKey> from =
                    switch (nameOf(symbol(call))) {
                        case "getValue" -> accessor(property, true, initializing);
                        case "setValue" -> accessor(property, false, initializing);
                        default -> initializing;
                    };
            use(call, null, ResolutionStatus.RESOLVED, delegate, from);
        }
    }

    // ── types ────────────────────────────────────────────────────────────────

    private void types(KtTypeReference written, KaType inferred, ReferenceKind kind, List<SymbolKey> from) {
        types(written, inferred, kind, from, written);
    }

    /** Records a type with its type arguments, as written or else as inferred. */
    private void types(
            KtTypeReference written, KaType inferred, ReferenceKind kind, List<SymbolKey> from, PsiElement place) {
        if (written != null) {
            mention(session.getType(written), written, kind, from, written);
            for (KtTypeReference part : PsiTreeUtil.findChildrenOfType(written, KtTypeReference.class)) {
                mention(session.getType(part), part, kind, from, part);
            }
        } else if (inferred != null) {
            inferred(inferred, kind, from, place, 0);
        }
    }

    private void inferred(KaType type, ReferenceKind kind, List<SymbolKey> from, PsiElement place, int depth) {
        if (depth > 5 || !(names.classOf(type) instanceof KaClassType named)) return;
        mention(named, null, kind, from, place);
        named.getTypeArguments().forEach(argument -> {
            if (argument.getType() != null) inferred(argument.getType(), kind, from, place, depth + 1);
        });
    }

    private void mention(
            KaType type, KtTypeReference written, ReferenceKind kind, List<SymbolKey> from, PsiElement place) {
        if (type instanceof KaErrorType) {
            String name = names.written(written);
            count(ResolutionStatus.UNRESOLVED);
            // An import tells the package; without one the name could be anything.
            SymbolKey target = name != null && name.indexOf('.') > 0 ? SymbolKey.type(name) : null;
            add(from, kind, target, ResolutionStatus.UNRESOLVED, false, place);
            return;
        }
        if (!(names.classOf(type) instanceof KaClassType named)) return;
        count(ResolutionStatus.RESOLVED);
        mention(named.getSymbol(), kind, from, place);
    }

    private void mention(KaClassLikeSymbol symbol, ReferenceKind kind, List<SymbolKey> from, PsiElement place) {
        ClassId id = symbol.getClassId();
        if (id == null) return;
        Origin origin = origin(symbol);
        if (origin == Origin.PLATFORM) return;
        add(from, kind, SymbolKey.type(TypeNames.of(id)), ResolutionStatus.RESOLVED, origin == Origin.LIBRARY, place);
    }

    // ── code ─────────────────────────────────────────────────────────────────

    private void call(KtCallExpression call, List<SymbolKey> from) {
        resolve(call, null, call.getCalleeExpression() == null ? call : call.getCalleeExpression(), from);
        for (PsiElement child = call.getFirstChild(); child != null; child = child.getNextSibling()) {
            // The name of a called function is part of the call; a called value is read first.
            if (child == call.getCalleeExpression() && child instanceof KtNameReferenceExpression name) {
                if (info(call) instanceof KaSuccessCallInfo success
                        && success.getCall() instanceof KaFunctionCall<?> function
                        && isInvokeOfValue(function, name)) name(name, from);
                continue;
            }
            walk(child, from);
        }
        values.call(call, from);
    }

    static boolean isInvokeOfValue(KaFunctionCall<?> call, KtNameReferenceExpression callee) {
        return symbol(call) instanceof KaNamedFunctionSymbol function
                && "invoke".equals(function.getName().asString())
                && !"invoke".equals(callee.getReferencedName());
    }

    private void name(KtNameReferenceExpression name, List<SymbolKey> from) {
        KaCallInfo info = info(name);
        if (info != null) {
            if (info instanceof KaSuccessCallInfo success && isLocal(success.getCall())) return;
            resolve(name, info, null, name, from);
            return;
        }
        Collection<KaSymbol> symbols = session.resolveSymbols(name);
        if (symbols.isEmpty()) {
            count(ResolutionStatus.UNRESOLVED);
            add(from, ReferenceKind.READ, null, ResolutionStatus.UNRESOLVED, false, name);
        }
        for (KaSymbol symbol : symbols) {
            if (symbol instanceof KaClassLikeSymbol type) {
                count(ResolutionStatus.RESOLVED);
                mention(type, ReferenceKind.TYPE_USE, from, name);
            }
        }
    }

    /** Tells whether a name is a variable or parameter of the code itself. */
    static boolean isLocal(KaCall call) {
        return call instanceof KaVariableAccessCall access
                && !(symbol(access) instanceof KaPropertySymbol)
                && !(symbol(access) instanceof KaJavaFieldSymbol)
                && !(symbol(access) instanceof KaEnumEntrySymbol);
    }

    private void resolve(KtElement element, ReferenceKind kind, PsiElement place, List<SymbolKey> from) {
        resolve(element, info(element), kind, place, from);
    }

    /**
     * Records what an element calls or accesses.
     *
     * @param element the element
     * @param info what the compiler made of it, or {@code null}
     * @param kind how it uses the target, or {@code null} to derive that from the target
     * @param place element to report
     * @param from what uses the target
     */
    private void resolve(
            KtElement element, KaCallInfo info, ReferenceKind kind, PsiElement place, List<SymbolKey> from) {
        switch (info) {
            case KaSuccessCallInfo success -> {
                count(ResolutionStatus.RESOLVED);
                parts(success.getCall()).forEach(call -> use(call, kind, ResolutionStatus.RESOLVED, place, from));
                if (success.getCall() instanceof KaCompoundVariableAccessCall compound
                        && !isLocal(compound.getVariableCall())) {
                    use(compound.getVariableCall(), ReferenceKind.WRITE, ResolutionStatus.RESOLVED, place, from);
                }
            }
            case KaErrorCallInfo error -> {
                List<KaCallableMemberCall<?, ?>> candidates = error.getCandidateCalls().stream()
                        .flatMap(call -> parts(call).stream())
                        .toList();
                // The error names only one of several overloads that do not fit.
                long targets = Stream.concat(
                                candidates.stream(),
                                session.resolveToCallCandidates(element).stream()
                                        .flatMap(candidate -> parts(candidate.getCandidate()).stream()))
                        .map(ReferenceExtractor::symbol)
                        .distinct()
                        .count();
                if (targets == 1) {
                    count(ResolutionStatus.INFERRED);
                    use(candidates.getFirst(), kind, ResolutionStatus.INFERRED, place, from);
                } else {
                    ResolutionStatus status = targets == 0 ? ResolutionStatus.UNRESOLVED : ResolutionStatus.AMBIGUOUS;
                    count(status);
                    add(from, kind == null ? ReferenceKind.CALL : kind, null, status, false, place);
                }
            }
            case null, default -> {
                count(ResolutionStatus.UNRESOLVED);
                add(from, kind == null ? ReferenceKind.CALL : kind, null, ResolutionStatus.UNRESOLVED, false, place);
            }
        }
    }

    /** Splits an operation such as {@code a.b += 1} into its accesses and calls. */
    static List<KaCallableMemberCall<?, ?>> parts(KaCall call) {
        if (call instanceof KaCallableMemberCall<?, ?> simple) return List.of(simple);
        List<KaCallableMemberCall<?, ?>> parts = new ArrayList<>();
        if (call instanceof KaMultiCall several) {
            several.getCalls().forEach(part -> {
                if (part instanceof KaCallableMemberCall<?, ?> simple) parts.add(simple);
            });
        }
        return parts;
    }

    static KaCallableSymbol symbol(KaCallableMemberCall<?, ?> call) {
        return call.getPartiallyAppliedSymbol().getSignature().getSymbol();
    }

    private void use(
            KaCallableMemberCall<?, ?> call,
            ReferenceKind asked,
            ResolutionStatus status,
            PsiElement place,
            List<SymbolKey> from) {
        KaCallableSymbol symbol = symbol(call);
        ReferenceKind kind = asked;
        if (symbol instanceof KaSamConstructorSymbol) return;
        if (kind == null) {
            if (call instanceof KaVariableAccessCall access) {
                kind = access.getKind() instanceof KaVariableAccessCall.Kind.Write
                        ? ReferenceKind.WRITE
                        : ReferenceKind.READ;
            } else {
                kind = symbol instanceof KaConstructorSymbol ? ReferenceKind.CONSTRUCTION : ReferenceKind.CALL;
            }
        }
        if (symbol instanceof KaSyntheticJavaPropertySymbol property) {
            // Java code runs here, although it looks like a property.
            symbol = kind == ReferenceKind.WRITE ? property.getJavaSetterSymbol() : property.getJavaGetterSymbol();
            if (symbol == null) return;
            if (kind != ReferenceKind.CALLABLE_REFERENCE) kind = ReferenceKind.CALL;
        }
        symbol = session.getFakeOverrideOriginal(symbol);

        Origin origin = origin(symbol);
        if (origin == Origin.PLATFORM) return;
        SymbolKey target = target(symbol, origin);
        if (target == null) return;
        // Destructuring calls a function that only returns the property.
        if (origin == Origin.PROJECT && target.kind() == SymbolKind.PROPERTY && kind == ReferenceKind.CALL) {
            kind = ReferenceKind.READ;
        }
        add(from, kind, target, status, origin == Origin.LIBRARY, place);
    }

    /** Names what a symbol outside the platform stands for, or returns {@code null} if it has no owner. */
    SymbolKey target(KaCallableSymbol symbol, Origin origin) {
        // Asking a library's symbol for its source would start the decompiler.
        PsiElement source = origin == Origin.PROJECT ? symbol.getPsi() : null;
        SymbolKey target = source == null ? null : declared.key(source);
        // A data class's copy is placed at the constructor it was generated from.
        boolean generated = symbol instanceof KaNamedFunctionSymbol
                && symbol.getOrigin() == KaSymbolOrigin.SOURCE_MEMBER_GENERATED
                && target != null
                && target.kind() == SymbolKind.CALLABLE;
        if (target != null && !generated) return target;
        ClassId owner = classOf(symbol);
        // What remains without an owner is local to some code or a library's top-level function.
        return owner == null ? null : member(symbol, TypeNames.of(owner));
    }

    /** Returns the class declaring a member, or {@code null} if there is none. */
    static ClassId classOf(KaCallableSymbol symbol) {
        if (symbol instanceof KaConstructorSymbol constructor) return constructor.getContainingClassId();
        CallableId id = symbol.getCallableId();
        return id == null ? null : id.getClassId();
    }

    static String nameOf(KaCallableSymbol member) {
        CallableId id = member.getCallableId();
        return id == null ? "?" : id.getCallableName().asString();
    }

    /** Names a member of a Java class, a generated member or one of a library. */
    private SymbolKey member(KaCallableSymbol symbol, String owner) {
        boolean java =
                symbol.getOrigin() == KaSymbolOrigin.JAVA_SOURCE || symbol.getOrigin() == KaSymbolOrigin.JAVA_LIBRARY;
        return switch (symbol) {
            case KaFunctionSymbol function -> {
                List<String> types = function.getValueParameters().stream()
                        .map(parameter -> TypeNames.known(
                                java
                                        ? names.jvmName(typeOf(parameter), null)
                                        : names.name(typeOf(parameter), null, false)))
                        .toList();
                String name = symbol instanceof KaConstructorSymbol ? DeclarationExtractor.CONSTRUCTOR : nameOf(symbol);
                yield SymbolKey.callable(owner, name, null, types);
            }
            default -> SymbolKey.property(owner, nameOf(symbol));
        };
    }

    private KaType typeOf(KaValueParameterSymbol parameter) {
        KaType array = parameter.isVararg() ? session.getVarargArrayType(parameter) : null;
        return array != null ? array : parameter.getReturnType();
    }

    /**
     * Tells whether a lambda or anonymous function runs while the call it is passed to runs. Only an
     * inline function guarantees that; any other may keep it for later or never use it.
     */
    boolean runsInPlace(KtExpression function) {
        Boolean known = inPlace.get(function);
        if (known == null) {
            known = findWhetherInPlace(function);
            inPlace.put(function, known);
        }
        return known;
    }

    private boolean findWhetherInPlace(KtExpression function) {
        PsiElement argument = function;
        while (argument.getParent() instanceof KtLambdaExpression
                || argument.getParent() instanceof KtParenthesizedExpression) argument = argument.getParent();
        KtCallExpression call = PsiTreeUtil.getParentOfType(argument, KtCallExpression.class, true);
        if (call == null) return false;
        if (argument == call.getCalleeExpression()) return true;
        if (!(info(call) instanceof KaSuccessCallInfo success)
                || !(success.getCall() instanceof KaFunctionCall<?> resolved)
                || !(symbol(resolved) instanceof KaNamedFunctionSymbol target)
                || !target.isInline()) return false;
        for (var passed : resolved.getValueArgumentMapping().entrySet()) {
            if (passed.getKey() != argument && !PsiTreeUtil.isAncestor(argument, passed.getKey(), false)) continue;
            KaValueParameterSymbol parameter = passed.getValue().getSymbol();
            return !parameter.isNoinline() && !parameter.isCrossinline();
        }
        return false;
    }

    // ── results ──────────────────────────────────────────────────────────────

    /** Where a symbol comes from. */
    enum Origin {
        PROJECT,
        LIBRARY,
        /** JDK or Kotlin standard library. */
        PLATFORM
    }

    Origin origin(KaSymbol symbol) {
        KaModule module = session.getContainingModule(symbol);
        if (module instanceof KaSourceModule) return Origin.PROJECT;
        // Whatever is neither source nor an ordinary library is built into the language.
        if (!(module instanceof KaLibraryModule library) || library.isSdk()) return Origin.PLATFORM;
        CallableId callable = symbol instanceof KaCallableSymbol named ? named.getCallableId() : null;
        ClassId type =
                switch (symbol) {
                    case KaClassLikeSymbol declared -> declared.getClassId();
                    case KaConstructorSymbol constructor -> constructor.getContainingClassId();
                    default -> null;
                };
        String owner = "";
        if (type != null) {
            owner = type.getPackageFqName().asString() + ".";
        } else if (callable != null) {
            owner = callable.getPackageName().asString() + ".";
        }
        return owner.startsWith("kotlin.") ? Origin.PLATFORM : Origin.LIBRARY;
    }

    private void count(ResolutionStatus status) {
        counts = counts.plus(
                switch (status) {
                    case RESOLVED -> new ReferenceCounts(1, 0, 0, 0);
                    case INFERRED -> new ReferenceCounts(0, 1, 0, 0);
                    case AMBIGUOUS -> new ReferenceCounts(0, 0, 1, 0);
                    case UNRESOLVED -> new ReferenceCounts(0, 0, 0, 1);
                });
    }

    private void add(
            List<SymbolKey> from,
            ReferenceKind kind,
            SymbolKey target,
            ResolutionStatus status,
            boolean library,
            PsiElement place) {
        String text = null;
        if (status != ResolutionStatus.RESOLVED) {
            text = place.getText();
            if (text.length() > LONGEST_TEXT) text = text.substring(0, LONGEST_TEXT);
        }
        SourceLocation location = new SourceLocation(path, document.getLineNumber(place.getTextOffset()) + 1);
        for (SymbolKey user : from) {
            references.add(new SymbolReference(user, kind, target, status, library, text, location));
        }
    }
}
