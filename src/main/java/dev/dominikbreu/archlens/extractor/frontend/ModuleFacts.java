package dev.dominikbreu.archlens.extractor.frontend;

import java.util.List;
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
    static ModuleFacts failed(FrontendModule module, Language language, String reason) {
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

    /** Returns all declarations. */
    Stream<Declaration> declarations() {
        return Stream.of(types, callables, properties).flatMap(List::stream);
    }
}
