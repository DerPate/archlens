package dev.dominikbreu.archlens.extractor.frontend;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * What one frontend found in one module. Files that could not be processed completely are listed apart from
 * the declarations, which may include what could still be read in them.
 *
 * @param module id of the module
 * @param language language of the frontend
 * @param types type declarations
 * @param callables callable declarations
 * @param properties property and field declarations
 * @param references uses of other declarations
 * @param counts how many uses were resolved
 * @param invocations calls that values flow through
 * @param flows how values move within callables; Java only reports which parameters results depend on
 * @param mains keys of the functions the JVM can start; Kotlin only, as Java finds its own
 * @param failedSources paths of the files that could not be processed completely
 * @param diagnostics problems and limitations
 */
public record ModuleFacts(
        String module,
        Language language,
        List<TypeDeclaration> types,
        List<CallableDeclaration> callables,
        List<PropertyDeclaration> properties,
        List<SymbolReference> references,
        ReferenceCounts counts,
        List<Invocation> invocations,
        List<ValueFlow> flows,
        List<SymbolKey> mains,
        List<String> failedSources,
        List<FrontendDiagnostic> diagnostics) {
    /** Most elements of one kind in a part, a few megabytes at most. */
    private static final int PART = 20_000;

    /** Copies the lists. */
    public ModuleFacts {
        types = List.copyOf(types);
        callables = List.copyOf(callables);
        properties = List.copyOf(properties);
        references = List.copyOf(references);
        invocations = List.copyOf(invocations);
        flows = List.copyOf(flows);
        mains = List.copyOf(mains);
        failedSources = List.copyOf(failedSources);
        diagnostics = List.copyOf(diagnostics);
    }

    /**
     * Describes a module without value flows.
     *
     * @param module id of the module
     * @param language language of the frontend
     * @param types type declarations
     * @param callables callable declarations
     * @param properties property and field declarations
     * @param references uses of other declarations
     * @param counts how many uses were resolved
     * @param mains keys of the functions the JVM can start
     * @param failedSources paths of the files that could not be processed completely
     * @param diagnostics problems and limitations
     */
    public ModuleFacts(
            String module,
            Language language,
            List<TypeDeclaration> types,
            List<CallableDeclaration> callables,
            List<PropertyDeclaration> properties,
            List<SymbolReference> references,
            ReferenceCounts counts,
            List<SymbolKey> mains,
            List<String> failedSources,
            List<FrontendDiagnostic> diagnostics) {
        this(
                module,
                language,
                types,
                callables,
                properties,
                references,
                counts,
                List.of(),
                List.of(),
                mains,
                failedSources,
                diagnostics);
    }

    /**
     * Describes a module none of whose files in a language could be processed.
     *
     * @param module the module
     * @param language language that failed
     * @param reason explanation for people
     * @return facts without declarations
     */
    public static ModuleFacts failed(FrontendModule module, Language language, String reason) {
        return new ModuleFacts(
                module.id(),
                language,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                ReferenceCounts.NONE,
                List.of(),
                module.pathsIn(language),
                List.of(new FrontendDiagnostic(Severity.ERROR, "frontend-failure", reason, null)));
    }

    /**
     * Divides the facts so that each part is small enough to be sent, whatever the size of the module.
     *
     * @return parts for {@link #join}, at least one
     */
    public List<ModuleFacts> split() {
        int longest = Stream.of(
                        types, callables, properties, references, invocations, flows, mains, failedSources, diagnostics)
                .mapToInt(List::size)
                .max()
                .orElse(0);
        List<ModuleFacts> parts = new ArrayList<>();
        for (int start = 0; start == 0 || start < longest; start += PART) {
            parts.add(new ModuleFacts(
                    module,
                    language,
                    part(types, start),
                    part(callables, start),
                    part(properties, start),
                    part(references, start),
                    start == 0 ? counts : ReferenceCounts.NONE,
                    part(invocations, start),
                    part(flows, start),
                    part(mains, start),
                    part(failedSources, start),
                    part(diagnostics, start)));
        }
        return parts;
    }

    private static <T> List<T> part(List<T> all, int start) {
        return all.subList(Math.min(start, all.size()), Math.min(start + PART, all.size()));
    }

    /**
     * Puts parts together again.
     *
     * @param parts results of {@link #split} for any number of modules, those of a module in order
     * @return one result per module, in the order of their first parts
     */
    public static List<ModuleFacts> join(List<ModuleFacts> parts) {
        Map<String, List<ModuleFacts>> modules = new LinkedHashMap<>();
        parts.forEach(part ->
                modules.computeIfAbsent(part.module(), _ -> new ArrayList<>()).add(part));
        return modules.values().stream()
                .map(all -> all.size() == 1
                        ? all.getFirst()
                        : new ModuleFacts(
                                all.getFirst().module(),
                                all.getFirst().language(),
                                all(all, ModuleFacts::types),
                                all(all, ModuleFacts::callables),
                                all(all, ModuleFacts::properties),
                                all(all, ModuleFacts::references),
                                all.stream()
                                        .map(ModuleFacts::counts)
                                        .reduce(ReferenceCounts.NONE, ReferenceCounts::plus),
                                all(all, ModuleFacts::invocations),
                                all(all, ModuleFacts::flows),
                                all(all, ModuleFacts::mains),
                                all(all, ModuleFacts::failedSources),
                                all(all, ModuleFacts::diagnostics)))
                .toList();
    }

    private static <T> List<T> all(List<ModuleFacts> parts, Function<ModuleFacts, List<T>> list) {
        return parts.stream().map(list).flatMap(List::stream).toList();
    }

    /** Returns all declarations. */
    Stream<Declaration> declarations() {
        return Stream.of(types, callables, properties).flatMap(List::stream);
    }
}
