package dev.dominikbreu.archlens.kotlin.worker;

import com.intellij.openapi.editor.Document;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import dev.dominikbreu.archlens.extractor.frontend.Invocation;
import dev.dominikbreu.archlens.extractor.frontend.ResolutionStatus;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKind;
import dev.dominikbreu.archlens.extractor.frontend.Value;
import dev.dominikbreu.archlens.extractor.frontend.ValueFlow;
import dev.dominikbreu.archlens.extractor.frontend.ValueKind;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import dev.dominikbreu.archlens.kotlin.worker.ReferenceExtractor.Origin;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jetbrains.kotlin.analysis.api.KaSession;
import org.jetbrains.kotlin.analysis.api.resolution.KaCall;
import org.jetbrains.kotlin.analysis.api.resolution.KaCallInfo;
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall;
import org.jetbrains.kotlin.analysis.api.resolution.KaErrorCallInfo;
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall;
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue;
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue;
import org.jetbrains.kotlin.analysis.api.resolution.KaSmartCastedReceiverValue;
import org.jetbrains.kotlin.analysis.api.resolution.KaSuccessCallInfo;
import org.jetbrains.kotlin.analysis.api.symbols.KaBackingFieldSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaSamConstructorSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin;
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol;
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol;
import org.jetbrains.kotlin.analysis.api.types.KaClassType;
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType;
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType;
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType;
import org.jetbrains.kotlin.analysis.api.types.KaType;
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType;
import org.jetbrains.kotlin.lexer.KtTokens;
import org.jetbrains.kotlin.name.CallableId;
import org.jetbrains.kotlin.name.ClassId;
import org.jetbrains.kotlin.psi.KtAnnotatedExpression;
import org.jetbrains.kotlin.psi.KtArrayAccessExpression;
import org.jetbrains.kotlin.psi.KtBinaryExpression;
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS;
import org.jetbrains.kotlin.psi.KtBlockExpression;
import org.jetbrains.kotlin.psi.KtCallElement;
import org.jetbrains.kotlin.psi.KtCallExpression;
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression;
import org.jetbrains.kotlin.psi.KtCatchClause;
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration;
import org.jetbrains.kotlin.psi.KtElement;
import org.jetbrains.kotlin.psi.KtExpression;
import org.jetbrains.kotlin.psi.KtFile;
import org.jetbrains.kotlin.psi.KtForExpression;
import org.jetbrains.kotlin.psi.KtFunction;
import org.jetbrains.kotlin.psi.KtFunctionLiteral;
import org.jetbrains.kotlin.psi.KtIfExpression;
import org.jetbrains.kotlin.psi.KtLabeledExpression;
import org.jetbrains.kotlin.psi.KtLambdaArgument;
import org.jetbrains.kotlin.psi.KtLambdaExpression;
import org.jetbrains.kotlin.psi.KtNameReferenceExpression;
import org.jetbrains.kotlin.psi.KtNamedFunction;
import org.jetbrains.kotlin.psi.KtParameter;
import org.jetbrains.kotlin.psi.KtParenthesizedExpression;
import org.jetbrains.kotlin.psi.KtProperty;
import org.jetbrains.kotlin.psi.KtPropertyAccessor;
import org.jetbrains.kotlin.psi.KtPropertyDelegate;
import org.jetbrains.kotlin.psi.KtQualifiedExpression;
import org.jetbrains.kotlin.psi.KtReturnExpression;
import org.jetbrains.kotlin.psi.KtStringTemplateEntry;
import org.jetbrains.kotlin.psi.KtStringTemplateExpression;
import org.jetbrains.kotlin.psi.KtThisExpression;
import org.jetbrains.kotlin.psi.KtTryExpression;
import org.jetbrains.kotlin.psi.KtTypeReference;
import org.jetbrains.kotlin.psi.KtUnaryExpression;
import org.jetbrains.kotlin.psi.KtValueArgument;
import org.jetbrains.kotlin.psi.KtVariableDeclaration;
import org.jetbrains.kotlin.psi.KtWhenEntry;
import org.jetbrains.kotlin.psi.KtWhenExpression;
import org.jetbrains.kotlin.psi.ValueArgument;
import org.jetbrains.kotlin.psi.ValueArgumentName;

/**
 * Finds how values move through the code of one file. {@link ReferenceExtractor} visits the code in source
 * order and reports what it passes; local variables are replaced by what they were given until then. A
 * condition decides about a value but is no part of it. In a loop, what a later line assigns does not
 * reach an earlier one.
 */
final class ValueExtractor {
    /** More sources than this say little about where a value comes from. */
    private static final int MOST_SOURCES = 24;

    private static final int DEEPEST_TYPE = 6;
    private static final Pattern CONSTANT = Pattern.compile("[A-Z][A-Z0-9_]*");
    private static final Set<Object> COMPARISONS = Set.of(
            KtTokens.LT,
            KtTokens.GT,
            KtTokens.LTEQ,
            KtTokens.GTEQ,
            KtTokens.EQEQ,
            KtTokens.EXCLEQ,
            KtTokens.EQEQEQ,
            KtTokens.EXCLEQEQEQ);

    private final KaSession session;
    private final Declared declared;
    private final TypeNames names;
    private final Document document;
    private final String path;
    private final ReferenceExtractor references;

    private final Map<PsiElement, Variable> variables = new IdentityHashMap<>();
    /** What {@code this} means in functions with a receiver. */
    private final Map<PsiElement, Variable> receivers = new IdentityHashMap<>();
    /** The code around the functions that run on their own. */
    private final Map<List<SymbolKey>, List<SymbolKey>> outer = new HashMap<>();

    private final Map<KtElement, Integer> calls = new IdentityHashMap<>();
    private final Map<KtElement, Set<Value>> results = new IdentityHashMap<>();
    private final Map<KtElement, Callee> callees = new IdentityHashMap<>();
    private final Map<PsiElement, TypeNames> otherFiles = new IdentityHashMap<>();
    private final Set<ValueFlow> flows = new LinkedHashSet<>();
    private final List<Invocation> invocations = new ArrayList<>();

    /** A variable or parameter with the code it belongs to and what it holds. */
    private record Variable(List<SymbolKey> in, Set<Value> values) {}

    /**
     * What a call reaches.
     *
     * @param key the callee, or {@code null} if a function value is called
     * @param origin where it is declared
     * @param status how certain it is
     * @param call the resolved call, or {@code null}
     * @param generated whether the compiler generates it, such as a data class's {@code copy}
     */
    private record Callee(
            SymbolKey key, Origin origin, ResolutionStatus status, KaFunctionCall<?> call, boolean generated) {}

    ValueExtractor(
            KaSession session,
            Declared declared,
            TypeNames names,
            Document document,
            String path,
            ReferenceExtractor references) {
        this.session = session;
        this.declared = declared;
        this.names = names;
        this.document = document;
        this.path = path;
        this.references = references;
    }

    /** Adds what was found to the file's facts. */
    void addTo(FileFacts facts) {
        facts.flows.addAll(flows);
        facts.invocations.addAll(invocations);
    }

    // ── declarations ─────────────────────────────────────────────────────────

    /** Makes parameters known to the code that runs with them. */
    void parameters(List<KtParameter> parameters, List<SymbolKey> in) {
        for (KtParameter parameter : parameters) {
            String name = DeclarationExtractor.parameterName(parameter);
            Set<Value> value = name == null ? Set.of() : Set.of(Value.named(ValueKind.PARAMETER, name));
            bind(parameter, in, value);
            SymbolKey property = parameter.hasValOrVar() ? declared.key(parameter) : null;
            if (property != null) flow(in, value, Value.of(ValueKind.PROPERTY, property), parameter);
        }
    }

    private void bind(KtParameter parameter, List<SymbolKey> in, Set<Value> values) {
        variables.put(parameter, new Variable(in, values));
        KtDestructuringDeclaration several = parameter.getDestructuringDeclaration();
        if (several != null) {
            several.getEntries().forEach(entry -> variables.put(entry, new Variable(in, values)));
        }
    }

    /**
     * Starts the code of a function or lambda.
     *
     * @param function the function
     * @param around the code it is written in
     * @param inside the code it is part of, which is the same if it runs in place
     */
    void enter(KtFunction function, List<SymbolKey> around, List<SymbolKey> inside) {
        if (inside.equals(around)) {
            Set<Value> given = givenInPlace(function, around);
            variables.put(function, new Variable(inside, given));
            receivers.put(function, new Variable(inside, given));
            function.getValueParameters().forEach(parameter -> bind(parameter, inside, given));
            return;
        }
        outer.put(inside, around);
        variables.put(function, new Variable(inside, Set.of(Value.named(ValueKind.PARAMETER, "it"))));
        receivers.put(function, new Variable(inside, Set.of(Value.named(ValueKind.PARAMETER, "this"))));
        parameters(function.getValueParameters(), inside);
    }

    /** Ends the code of a function or lambda, whose last expression may be its result. */
    void leave(KtFunction function, List<SymbolKey> around, List<SymbolKey> inside) {
        if (inside.equals(around)) return;
        if (function instanceof KtNamedFunction && function.hasBlockBody()) return;
        flow(inside, of(function.getBodyExpression(), inside), Value.of(ValueKind.RETURN, 0), function);
    }

    /** Collects what an inline function can hand to its lambda: the object it is called on and other arguments. */
    private Set<Value> givenInPlace(KtFunction function, List<SymbolKey> in) {
        KtCallExpression call = PsiTreeUtil.getParentOfType(function, KtCallExpression.class);
        if (call == null) return Set.of();
        Set<Value> given = new LinkedHashSet<>(receiver(call, in));
        for (KtValueArgument argument : call.getValueArguments()) {
            KtExpression passed = argument.getArgumentExpression();
            if (passed == null || PsiTreeUtil.isAncestor(passed, function, false)) continue;
            if (!(passed instanceof KtLambdaExpression)) given.addAll(of(passed, in));
        }
        return limited(given);
    }

    /** Records the value a property starts with. */
    void initialized(KtProperty property, List<SymbolKey> in) {
        if (property.getInitializer() == null) {
            if (property.isLocal()) variables.put(property, new Variable(in, Set.of()));
            return;
        }
        Set<Value> values = of(property.getInitializer(), in);
        SymbolKey key = property.isLocal() ? null : declared.key(property);
        if (key == null) {
            variables.put(property, new Variable(in, values));
        } else {
            flow(in, values, Value.of(ValueKind.PROPERTY, key), property);
        }
    }

    /**
     * Records which code supplies the value of a delegated property. A delegate that promises a {@code T} and is
     * given nothing but a function returning one, such as {@code lazy}, has to run that function for it.
     */
    void delegated(KtPropertyDelegate delegate, List<SymbolKey> initializing, List<SymbolKey> getter) {
        if (!(delegate.getExpression() instanceof KtCallExpression call)) return;
        Callee callee = callee(call);
        if (callee == null || callee.call() == null || callee.origin() != Origin.PLATFORM) return;
        if (!(ReferenceExtractor.symbol(callee.call()) instanceof KaFunctionSymbol function)) return;
        Set<KaTypeParameterSymbol> promised = new HashSet<>();
        mentioned(function.getReturnType(), promised);
        List<KaValueParameterSymbol> suppliers = function.getValueParameters().stream()
                .filter(parameter -> supplies(parameter.getReturnType(), promised))
                .toList();
        if (suppliers.size() != 1
                || !(suppliers.getFirst().getReturnType() instanceof KaFunctionType supplier)
                || supplier.getArity() != 0) return;
        int number = number(call);
        for (KtValueArgument argument : call.getValueArguments()) {
            for (Value value : of(argument.getArgumentExpression(), initializing)) {
                if (value.kind() != ValueKind.FUNCTION) continue;
                flow(getter, Set.of(value), Value.of(ValueKind.INVOKED, number), delegate);
                flow(getter, Set.of(Value.of(ValueKind.RESULT, number)), Value.of(ValueKind.RETURN, 0), delegate);
            }
        }
    }

    /** Records the result of an accessor written as an expression. */
    void accessor(KtPropertyAccessor accessor, List<SymbolKey> in) {
        if (!accessor.isGetter() || accessor.hasBlockBody()) return;
        flow(in, of(accessor.getBodyExpression(), in), Value.of(ValueKind.RETURN, 0), accessor);
    }

    // ── code ─────────────────────────────────────────────────────────────────

    void returned(KtReturnExpression result, List<SymbolKey> in) {
        if (result.getReturnedExpression() == null) return;
        if (result.getTargetLabel() != null) {
            KtFunctionLiteral lambda = PsiTreeUtil.getParentOfType(result, KtFunctionLiteral.class);
            // Leaving an inline lambda ends nothing else.
            if (lambda != null && references.runsInPlace(lambda)) return;
        }
        flow(in, of(result.getReturnedExpression(), in), Value.of(ValueKind.RETURN, 0), result);
    }

    void destructured(KtDestructuringDeclaration several, List<SymbolKey> in) {
        if (several.getInitializer() == null) return;
        Set<Value> values = of(several.getInitializer(), in);
        several.getEntries().forEach(entry -> variables.put(entry, new Variable(in, values)));
    }

    void loop(KtForExpression loop, List<SymbolKey> in) {
        KtParameter each = loop.getLoopParameter();
        if (each != null) bind(each, in, of(loop.getLoopRange(), in));
    }

    /** Records an assignment, or what an operator declared in the project is given. */
    void operator(KtBinaryExpression binary, List<SymbolKey> in) {
        var operator = binary.getOperationToken();
        if (operator == KtTokens.EQ) {
            assign(binary, false, in);
        } else if (KtTokens.ALL_ASSIGNMENTS.contains(operator)) {
            assign(binary, true, in);
        } else if (operator == KtTokens.IDENTIFIER || operator == KtTokens.PLUS || operator == KtTokens.MINUS) {
            Callee callee = callee(binary);
            if (callee == null || callee.key() == null || callee.origin() == Origin.PLATFORM) return;
            int number = number(binary);
            Set<Value> right = of(binary.getRight(), in);
            String name = callee.call() == null
                    ? null
                    : callee.call().getValueArgumentMapping().values().stream()
                            .map(parameter -> parameter.getName().asString())
                            .findFirst()
                            .orElse(null);
            flow(in, right, new Value(ValueKind.ARGUMENT, number, null, name), binary);
            flow(in, of(binary.getLeft(), in), Value.of(ValueKind.RECEIVER, number), binary);
            invoked(callee, number, binary.getOperationReference(), in);
        }
    }

    private void assign(KtBinaryExpression assignment, boolean adds, List<SymbolKey> in) {
        Set<Value> values = of(assignment.getRight(), in);
        KtExpression target = assignment.getLeft();
        while (target instanceof KtParenthesizedExpression inner) target = inner.getExpression();
        if (target instanceof KtArrayAccessExpression element) {
            Set<Value> all = new LinkedHashSet<>(values);
            element.getIndexExpressions().forEach(index -> all.addAll(of(index, in)));
            change(of(element.getArrayExpression(), in), all, assignment, in);
            return;
        }
        KtExpression name =
                target instanceof KtQualifiedExpression qualified ? qualified.getSelectorExpression() : target;
        if (!(name instanceof KtNameReferenceExpression written)) return;
        PsiElement variable = variable(written);
        if (variable != null && variables.containsKey(variable)) {
            Variable known = variables.get(variable);
            if (!known.in().equals(in)) return;
            Set<Value> held = new LinkedHashSet<>();
            // Only an assignment that surely runs replaces what the variable held.
            if (adds || assignment.getParent() != variable.getParent()) held.addAll(known.values());
            held.addAll(values);
            variables.put(variable, new Variable(in, limited(held)));
            return;
        }
        SymbolKey property = property(written);
        if (property != null) {
            write(property, values, assignment, in);
        } else if (target instanceof KtQualifiedExpression qualified) {
            // Changing an object changes what the property holding it stands for.
            change(of(qualified.getReceiverExpression(), in), values, assignment, in);
        }
    }

    /** Records that objects held by properties take over values. */
    private void change(Set<Value> objects, Set<Value> values, PsiElement place, List<SymbolKey> in) {
        for (Value object : objects) {
            if (object.kind() == ValueKind.PROPERTY) write(object.symbol(), values, place, in);
        }
    }

    private void write(SymbolKey property, Set<Value> values, PsiElement place, List<SymbolKey> in) {
        Set<Value> written = values.isEmpty() ? Set.of(Value.of(ValueKind.UNKNOWN, 0)) : values;
        flow(in, written, Value.of(ValueKind.PROPERTY, property), place);
    }

    /** Records what a call is given. */
    void call(KtCallElement call, List<SymbolKey> in) {
        Callee callee = callee(call);
        if (callee == null) return;
        int number = number(call);
        Set<Value> receiver = call instanceof KtCallExpression ? receiver(call, in) : Set.of();
        if (callee.key() == null) {
            // A function value: a variable, a property or the result of another call.
            KtExpression function = call.getCalleeExpression();
            Set<Value> called =
                    function instanceof KtNameReferenceExpression name && "invoke".equals(name.getReferencedName())
                            ? receiver
                            : of(function, in);
            if (called.isEmpty()) return;
            flow(in, called, Value.of(ValueKind.INVOKED, number), call);
        }

        List<ValueFlow> found = new ArrayList<>();
        boolean functions = false;
        int position = 0;
        for (var argument : call.getValueArguments()) {
            KtExpression passed = argument.getArgumentExpression();
            String name = callee.key() == null ? "#" + position : parameter(callee, argument, passed);
            position++;
            Set<Value> values = of(passed, in);
            if (values.isEmpty() && callee.origin() == Origin.LIBRARY) values = constant(passed);
            for (Value value : values) {
                functions |= value.kind() == ValueKind.FUNCTION;
                found.add(new ValueFlow(null, value, new Value(ValueKind.ARGUMENT, number, null, name), line(call)));
            }
        }
        // Results of the platform are replaced by what they are made of. What remains is functions it may keep,
        // including those an earlier call was given, and changes of the objects that properties hold.
        boolean changes =
                !receiver.isEmpty() && receiver.stream().allMatch(value -> value.kind() == ValueKind.PROPERTY);
        boolean continued = receiver.stream().anyMatch(value -> value.kind() == ValueKind.FUNCTION);
        if (callee.key() != null && callee.origin() == Origin.PLATFORM && !functions && !changes && !continued) return;
        for (Value value : receiver) {
            found.add(new ValueFlow(null, value, Value.of(ValueKind.RECEIVER, number), line(call)));
        }
        for (SymbolKey caller : in) {
            found.forEach(flow -> flows.add(new ValueFlow(caller, flow.from(), flow.to(), flow.line())));
        }
        if (callee.key() != null) {
            PsiElement name = call.getCalleeExpression();
            invoked(callee, number, name == null ? call : name, in);
        }
    }

    /** Names a constant of a library, such as an option, which may be missing. */
    private static Set<Value> constant(KtExpression expression) {
        KtExpression name =
                expression instanceof KtQualifiedExpression qualified ? qualified.getSelectorExpression() : expression;
        return name instanceof KtNameReferenceExpression written
                        && CONSTANT.matcher(written.getReferencedName()).matches()
                ? Set.of(Value.named(ValueKind.LITERAL, written.getReferencedName()))
                : Set.of();
    }

    private void invoked(Callee callee, int number, PsiElement place, List<SymbolKey> in) {
        for (SymbolKey caller : in) {
            invocations.add(new Invocation(
                    caller,
                    number,
                    callee.key(),
                    callee.origin() != Origin.PROJECT || callee.generated(),
                    callee.status(),
                    new SourceLocation(path, line(place))));
        }
    }

    private static String parameter(Callee callee, ValueArgument argument, KtExpression passed) {
        if (callee.call() != null) {
            for (var entry : callee.call().getValueArgumentMapping().entrySet()) {
                if (entry.getKey() == passed || PsiTreeUtil.isAncestor(passed, entry.getKey(), false)) {
                    return entry.getValue().getName().asString();
                }
            }
        }
        ValueArgumentName name = argument.getArgumentName();
        if (name != null) return name.getAsName().asString();
        // All that is known of an unknown function is that its last parameter takes the lambda behind the call.
        return argument instanceof KtLambdaArgument ? "{}" : null;
    }

    // ── values ───────────────────────────────────────────────────────────────

    /** Finds what an expression's value consists of. */
    private Set<Value> of(KtExpression expression, List<SymbolKey> in) {
        return switch (expression) {
            case null -> Set.of();
            case KtParenthesizedExpression inner -> of(inner.getExpression(), in);
            case KtLabeledExpression inner -> of(inner.getBaseExpression(), in);
            case KtAnnotatedExpression inner -> of(inner.getBaseExpression(), in);
            case KtBinaryExpressionWithTypeRHS cast -> of(cast.getLeft(), in);
            case KtStringTemplateExpression text -> text(text, in);
            case KtNameReferenceExpression name -> name(name, in);
            case KtThisExpression self -> self(self, in);
            case KtCallExpression call -> result(call, in);
            case KtQualifiedExpression qualified -> qualified(qualified, in);
            case KtArrayAccessExpression element -> of(element.getArrayExpression(), in);
            case KtUnaryExpression unary ->
                unary.getOperationToken() == KtTokens.EXCL ? Set.of() : of(unary.getBaseExpression(), in);
            case KtBinaryExpression binary -> binary(binary, in);
            case KtIfExpression choice -> all(Arrays.asList(choice.getThen(), choice.getElse()), in);
            case KtWhenExpression choice ->
                all(choice.getEntries().stream().map(KtWhenEntry::getExpression).toList(), in);
            case KtTryExpression attempt -> {
                List<KtExpression> outcomes = new ArrayList<>(List.of(attempt.getTryBlock()));
                attempt.getCatchClauses().stream()
                        .map(KtCatchClause::getCatchBody)
                        .forEach(outcomes::add);
                yield all(outcomes, in);
            }
            case KtBlockExpression block ->
                block.getStatements().isEmpty()
                        ? Set.of()
                        : of(block.getStatements().getLast(), in);
            case KtLambdaExpression lambda -> function(lambda.getFunctionLiteral(), in);
            case KtNamedFunction function when function.getName() == null -> function(function, in);
            case KtCallableReferenceExpression reference -> referenced(reference);
            default -> Set.of();
        };
    }

    private Set<Value> all(Collection<KtExpression> expressions, List<SymbolKey> in) {
        Set<Value> values = new LinkedHashSet<>();
        expressions.forEach(expression -> values.addAll(of(expression, in)));
        return limited(values);
    }

    private static Set<Value> limited(Set<Value> values) {
        return values.size() <= MOST_SOURCES
                ? values
                : new LinkedHashSet<>(values.stream().limit(MOST_SOURCES).toList());
    }

    private Set<Value> text(KtStringTemplateExpression text, List<SymbolKey> in) {
        if (!text.hasInterpolation()) {
            StringBuilder content = new StringBuilder();
            for (KtStringTemplateEntry entry : text.getEntries()) content.append(entry.getText());
            return Set.of(Value.named(ValueKind.LITERAL, content.toString()));
        }
        Set<Value> values = new LinkedHashSet<>();
        for (KtStringTemplateEntry entry : text.getEntries()) values.addAll(of(entry.getExpression(), in));
        return limited(values);
    }

    /** Comparisons and conditions only decide; whatever else an operator does, it uses both sides. */
    private Set<Value> binary(KtBinaryExpression binary, List<SymbolKey> in) {
        var operator = binary.getOperationToken();
        if (operator == KtTokens.ANDAND
                || operator == KtTokens.OROR
                || operator == KtTokens.IN_KEYWORD
                || operator == KtTokens.NOT_IN
                || COMPARISONS.contains(operator)
                || KtTokens.ALL_ASSIGNMENTS.contains(operator)) return Set.of();
        if (calls.containsKey(binary)) return Set.of(Value.of(ValueKind.RESULT, number(binary)));
        List<KtExpression> sides = new ArrayList<>();
        sides.add(binary.getLeft());
        sides.add(binary.getRight());
        return all(sides, in);
    }

    private Set<Value> function(KtFunction function, List<SymbolKey> in) {
        if (references.runsInPlace(function)) return of(function.getBodyExpression(), in);
        SymbolKey key = declared.key(function);
        return key == null ? Set.of() : Set.of(Value.of(ValueKind.FUNCTION, key));
    }

    private Set<Value> referenced(KtCallableReferenceExpression reference) {
        KaCallableSymbol symbol = symbol(references.info(reference));
        if (symbol == null) symbol = symbol(references.info(reference.getCallableReference()));
        if (symbol == null || references.origin(symbol) != Origin.PROJECT) return Set.of();
        SymbolKey key = references.target(symbol, Origin.PROJECT);
        return key == null || key.kind() != SymbolKind.CALLABLE ? Set.of() : Set.of(Value.of(ValueKind.FUNCTION, key));
    }

    private Set<Value> qualified(KtQualifiedExpression qualified, List<SymbolKey> in) {
        return of(qualified.getSelectorExpression(), in);
    }

    private static KtExpression receiverOf(KtElement selector) {
        return selector.getParent() instanceof KtQualifiedExpression qualified
                        && qualified.getSelectorExpression() == selector
                ? qualified.getReceiverExpression()
                : null;
    }

    private Set<Value> name(KtNameReferenceExpression name, List<SymbolKey> in) {
        PsiElement variable = variable(name);
        if (variable != null && variables.containsKey(variable)) {
            return seen(variables.get(variable), name.getReferencedName(), in);
        }
        Set<Value> values = new LinkedHashSet<>();
        for (Value value : receiver(name, in)) {
            if (value.kind() != ValueKind.PROPERTY || property(name) == null) values.add(value);
        }
        SymbolKey property = property(name);
        if (property != null) values.add(Value.of(ValueKind.PROPERTY, property));
        return limited(values);
    }

    /** Reads a variable. A function that runs on its own takes over what it reads from the code around it. */
    private Set<Value> seen(Variable variable, String name, List<SymbolKey> in) {
        if (variable.in().equals(in)) return variable.values();
        List<SymbolKey> around = outer.get(in);
        if (around == null) return Set.of();
        Set<Value> values = seen(variable, name, around);
        if (values.isEmpty()) return values;
        for (SymbolKey function : in) {
            for (SymbolKey from : around) {
                values.forEach(value ->
                        flows.add(new ValueFlow(from, value, new Value(ValueKind.CAPTURE, 0, function, name), 0)));
            }
        }
        return Set.of(Value.named(ValueKind.PARAMETER, name));
    }

    private Set<Value> self(KtThisExpression self, List<SymbolKey> in) {
        for (KaSymbol symbol : session.resolveSymbols(self.getInstanceReference())) {
            if (symbol instanceof KaReceiverParameterSymbol receiver) return self(receiver, in);
        }
        return Set.of();
    }

    private Set<Value> self(KaReceiverParameterSymbol receiver, List<SymbolKey> in) {
        Variable variable = receivers.get(receiver.getOwningCallableSymbol().getPsi());
        return variable == null ? Set.of() : seen(variable, "this", in);
    }

    /** Finds what a call or property access is made on, whether written or not. */
    private Set<Value> receiver(KtElement selector, List<SymbolKey> in) {
        KtExpression written = receiverOf(selector);
        if (written != null) return of(written, in);
        KaCallableMemberCall<?, ?> call = member(references.info(selector));
        if (call == null) return Set.of();
        Set<Value> values = new LinkedHashSet<>();
        var applied = call.getPartiallyAppliedSymbol();
        for (KaReceiverValue receiver : Arrays.asList(applied.getDispatchReceiver(), applied.getExtensionReceiver())) {
            KaReceiverValue plain = receiver instanceof KaSmartCastedReceiverValue cast ? cast.getOriginal() : receiver;
            if (plain instanceof KaImplicitReceiverValue implicit
                    && implicit.getSymbol() instanceof KaReceiverParameterSymbol symbol) {
                values.addAll(self(symbol, in));
            }
        }
        return values;
    }

    private Set<Value> result(KtCallExpression call, List<SymbolKey> in) {
        Set<Value> known = results.get(call);
        if (known != null) return known;
        Set<Value> values = findResult(call, in);
        results.put(call, values);
        return values;
    }

    private Set<Value> findResult(KtCallExpression call, List<SymbolKey> in) {
        Callee callee = callee(call);
        if (callee == null) return Set.of();
        if (callee.key() == null || callee.origin() != Origin.PLATFORM) {
            return Set.of(Value.of(ValueKind.RESULT, number(call)));
        }
        List<KtExpression> made = madeOf(call, callee.call());
        Set<Value> values = new LinkedHashSet<>();
        if (made == null || made.contains(null)) values.addAll(receiver(call, in));
        for (KtValueArgument argument : call.getValueArguments()) {
            KtExpression passed = argument.getArgumentExpression();
            if (made == null || made.contains(passed)) values.addAll(of(passed, in));
        }
        return limited(values);
    }

    /**
     * Finds what a generic function makes its result of. If it promises a {@code T}, only what holds or returns
     * a {@code T} can supply it: {@code also} returns the object it is called on, {@code let} what its lambda does.
     *
     * @return arguments, with {@code null} for the object it is called on; {@code null} if the types do not tell
     */
    private List<KtExpression> madeOf(KtCallExpression call, KaFunctionCall<?> resolved) {
        if (resolved == null || !(ReferenceExtractor.symbol(resolved) instanceof KaFunctionSymbol function))
            return null;
        Set<KaTypeParameterSymbol> promised = new HashSet<>();
        mentioned(function.getReturnType(), promised);
        if (promised.isEmpty()) return null;
        List<KtExpression> made = new ArrayList<>();
        KaReceiverParameterSymbol extended = function.getReceiverParameter();
        // What a member promises beyond its own type parameters belongs to its object.
        if (extended != null && supplies(extended.getReturnType(), promised)
                || !new HashSet<>(function.getTypeParameters()).containsAll(promised)) made.add(null);
        for (var passed : resolved.getValueArgumentMapping().entrySet()) {
            if (!supplies(passed.getValue().getSymbol().getReturnType(), promised)) continue;
            for (KtValueArgument argument : call.getValueArguments()) {
                KtExpression expression = argument.getArgumentExpression();
                if (expression == null || !PsiTreeUtil.isAncestor(expression, passed.getKey(), false)) continue;
                // Its result only exists once it runs.
                if (expression instanceof KtLambdaExpression lambda
                        && !references.runsInPlace(lambda.getFunctionLiteral())) return null;
                made.add(expression);
            }
        }
        return made.isEmpty() ? null : made;
    }

    private static boolean supplies(KaType type, Set<KaTypeParameterSymbol> promised) {
        Set<KaTypeParameterSymbol> held = new HashSet<>();
        mentioned(type instanceof KaFunctionType function ? function.getReturnType() : type, held);
        return !Collections.disjoint(held, promised);
    }

    private static void mentioned(KaType type, Set<KaTypeParameterSymbol> found) {
        switch (type) {
            case KaTypeParameterType parameter -> found.add(parameter.getSymbol());
            case KaFlexibleType flexible -> mentioned(flexible.getLowerBound(), found);
            case KaDefinitelyNotNullType definite -> mentioned(definite.getOriginal(), found);
            case KaClassType named ->
                named.getTypeArguments().forEach(argument -> {
                    if (argument.getType() != null) mentioned(argument.getType(), found);
                });
            case null, default -> {}
        }
    }

    // ── callees ──────────────────────────────────────────────────────────────

    private int number(KtElement call) {
        return calls.computeIfAbsent(call, _ -> calls.size() + 1);
    }

    private Callee callee(KtElement call) {
        if (callees.containsKey(call)) return callees.get(call);
        Callee callee = findCallee(call);
        callees.put(call, callee);
        return callee;
    }

    private Callee findCallee(KtElement call) {
        KaCallInfo info = references.info(call);
        KaCallableMemberCall<?, ?> member = member(info);
        if (!(member instanceof KaFunctionCall<?> function)) return unresolved(call);
        if (call instanceof KtCallExpression written
                && written.getCalleeExpression() != null
                && (!(written.getCalleeExpression() instanceof KtNameReferenceExpression name)
                        || ReferenceExtractor.isInvokeOfValue(function, name))
                && "invoke".equals(ReferenceExtractor.nameOf(ReferenceExtractor.symbol(function)))) {
            return new Callee(null, Origin.PLATFORM, ResolutionStatus.RESOLVED, function, false);
        }
        KaCallableSymbol symbol = ReferenceExtractor.symbol(function);
        ResolutionStatus status =
                info instanceof KaSuccessCallInfo ? ResolutionStatus.RESOLVED : ResolutionStatus.INFERRED;
        // An object made of a lambda stands for the lambda.
        if (symbol instanceof KaSamConstructorSymbol) {
            return new Callee(SymbolKey.callable("", "SAM", null, List.of()), Origin.PLATFORM, status, function, false);
        }
        boolean invoke = "invoke".equals(ReferenceExtractor.nameOf(symbol));
        symbol = session.getFakeOverrideOriginal(symbol);
        Origin origin = references.origin(symbol);
        if (invoke && origin == Origin.PLATFORM) return new Callee(null, origin, status, function, false);
        if (origin == Origin.PROJECT) {
            SymbolKey key = references.target(symbol, origin);
            return key == null
                    ? null
                    : new Callee(
                            key,
                            origin,
                            status,
                            function,
                            symbol.getOrigin() == KaSymbolOrigin.SOURCE_MEMBER_GENERATED
                                    && !(symbol instanceof KaConstructorSymbol));
        }
        ClassId owner = ReferenceExtractor.classOf(symbol);
        CallableId id = symbol.getCallableId();
        String place = owner != null
                ? TypeNames.of(owner)
                : id == null ? "" : id.getPackageName().asString();
        String name = symbol instanceof KaConstructorSymbol
                ? DeclarationExtractor.CONSTRUCTOR
                : ReferenceExtractor.nameOf(symbol);
        return new Callee(SymbolKey.callable(place, name, null, List.of()), origin, status, function, false);
    }

    /** Identifies a function of a missing library by an import or by the type of the object, as far as written. */
    private Callee unresolved(KtElement call) {
        if (!(call instanceof KtCallExpression written)
                || !(written.getCalleeExpression() instanceof KtNameReferenceExpression callee)) return null;
        String name = callee.getReferencedName();
        String imported = names.imported(name);
        String owner = "";
        ResolutionStatus status = ResolutionStatus.UNRESOLVED;
        if (imported != null && imported.indexOf('.') > 0) {
            owner = imported.substring(0, imported.lastIndexOf('.'));
            name = imported.substring(imported.lastIndexOf('.') + 1);
            status = ResolutionStatus.RESOLVED;
        } else {
            String type = type(receiverOf(call), names, 0);
            if (type != null) {
                owner = type;
                status = ResolutionStatus.INFERRED;
            }
        }
        return new Callee(SymbolKey.callable(owner, name, null, List.of()), Origin.LIBRARY, status, null, false);
    }

    /**
     * Names the type of an expression, or the library its type must come from.
     *
     * @param expression the expression
     * @param names names in the file of the expression
     * @param depth how many declarations led here
     * @return a qualified name, or {@code null} if nothing tells
     */
    private String type(KtExpression expression, TypeNames names, int depth) {
        KtExpression plain = expression;
        while (plain instanceof KtParenthesizedExpression inner) plain = inner.getExpression();
        if (plain == null || depth > DEEPEST_TYPE) return null;
        if (plain instanceof KtQualifiedExpression qualified) {
            String type = type(qualified.getSelectorExpression(), names, depth + 1);
            if (type != null) return type;
            // A name written in full, which no import repeats.
            String text = qualified.getText();
            return text.matches("[a-z]\\w*(\\.\\w+)+") && variable(first(qualified)) == null ? text : null;
        }
        KaType known = session.getExpressionType(plain);
        if (known != null && this.names.classOf(known) instanceof KaClassType named) {
            return TypeNames.of(named.getClassId());
        }
        if (plain instanceof KtCallExpression call) {
            Callee callee = names == this.names ? callee(call) : null;
            if (callee != null && callee.key() != null) {
                if (callee.origin() == Origin.PROJECT || callee.key().owner().isEmpty()) return null;
                return callee.key().owner();
            }
            if (call.getCalleeExpression() instanceof KtNameReferenceExpression name) {
                String imported = names.imported(name.getReferencedName());
                return imported != null ? imported : type(receiverOf(call), names, depth + 1);
            }
            return null;
        }
        if (!(plain instanceof KtNameReferenceExpression name)) return null;
        PsiElement source = source(name);
        if (source == null) return names.imported(name.getReferencedName());
        TypeNames there = otherFiles.computeIfAbsent(
                source.getContainingFile(),
                file -> file instanceof KtFile other ? new TypeNames(session, other) : names);
        KtTypeReference written = source instanceof KtVariableDeclaration variable
                ? variable.getTypeReference()
                : source instanceof KtParameter parameter ? parameter.getTypeReference() : null;
        if (written != null) return there.written(written);
        return source instanceof KtProperty property ? type(property.getInitializer(), there, depth + 1) : null;
    }

    private static KtNameReferenceExpression first(KtQualifiedExpression qualified) {
        KtExpression first = qualified;
        while (first instanceof KtQualifiedExpression outer) first = outer.getReceiverExpression();
        return first instanceof KtNameReferenceExpression name ? name : null;
    }

    // ── symbols ──────────────────────────────────────────────────────────────

    /** Returns the only call the compiler considers, or {@code null}. */
    private KaCallableMemberCall<?, ?> member(KaCallInfo info) {
        KaCall call =
                switch (info) {
                    case KaSuccessCallInfo success -> success.getCall();
                    case KaErrorCallInfo error
                    when error.getCandidateCalls().size() == 1 ->
                        error.getCandidateCalls().getFirst();
                    case null, default -> null;
                };
        if (call == null) return null;
        List<KaCallableMemberCall<?, ?>> parts = ReferenceExtractor.parts(call);
        return parts.isEmpty() ? null : parts.getFirst();
    }

    private KaCallableSymbol symbol(KaCallInfo info) {
        KaCallableMemberCall<?, ?> call = member(info);
        return call == null ? null : ReferenceExtractor.symbol(call);
    }

    /** Finds where a name is declared, if that is in the project. */
    private PsiElement source(KtNameReferenceExpression name) {
        KaCallableSymbol symbol = symbol(references.info(name));
        if (symbol == null) return null;
        if (symbol instanceof KaBackingFieldSymbol field)
            return field.getOwningProperty().getPsi();
        return references.origin(symbol) == Origin.PROJECT ? symbol.getPsi() : null;
    }

    /** Finds the local variable or parameter a name stands for. */
    private PsiElement variable(KtNameReferenceExpression name) {
        if (name == null) return null;
        KaCallableMemberCall<?, ?> call = member(references.info(name));
        if (call == null && "it".equals(name.getReferencedName())) return implicitParameter(name);
        if (call == null || !ReferenceExtractor.isLocal(call)) return null;
        return ReferenceExtractor.symbol(call) instanceof KaBackingFieldSymbol ? null : source(name);
    }

    /** Finds the lambda whose {@code it} is meant, if a missing library keeps the compiler from knowing. */
    private static PsiElement implicitParameter(KtNameReferenceExpression it) {
        KtFunctionLiteral lambda = PsiTreeUtil.getParentOfType(it, KtFunctionLiteral.class);
        while (lambda != null && !lambda.getValueParameters().isEmpty()) {
            lambda = PsiTreeUtil.getParentOfType(lambda, KtFunctionLiteral.class);
        }
        return lambda;
    }

    /** Names the property of the project a name stands for. */
    private SymbolKey property(KtNameReferenceExpression name) {
        PsiElement source = source(name);
        SymbolKey key = source == null ? null : declared.key(source);
        return key != null && key.kind() == SymbolKind.PROPERTY ? key : null;
    }

    // ── results ──────────────────────────────────────────────────────────────

    private void flow(List<SymbolKey> in, Set<Value> values, Value to, PsiElement place) {
        if (values.isEmpty()) return;
        int line = line(place);
        for (SymbolKey callable : in) {
            values.forEach(value -> flows.add(new ValueFlow(callable, value, to, line)));
        }
    }

    private int line(PsiElement place) {
        return document.getLineNumber(place.getTextOffset()) + 1;
    }
}
