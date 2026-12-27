package dev.dominikbreu.archlens.kotlin.worker;

import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.FrontendDiagnostic;
import dev.dominikbreu.archlens.extractor.frontend.Invocation;
import dev.dominikbreu.archlens.extractor.frontend.PropertyDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceCounts;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolReference;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.ValueFlow;
import java.util.ArrayList;
import java.util.List;

/** Facts under construction. A file's facts join its module's only when the whole file succeeded. */
final class FileFacts {
    final List<TypeDeclaration> types = new ArrayList<>();
    final List<CallableDeclaration> callables = new ArrayList<>();
    final List<PropertyDeclaration> properties = new ArrayList<>();
    final List<SymbolReference> references = new ArrayList<>();
    ReferenceCounts counts = ReferenceCounts.NONE;
    final List<Invocation> invocations = new ArrayList<>();
    final List<ValueFlow> flows = new ArrayList<>();
    final List<SymbolKey> mains = new ArrayList<>();
    final List<FrontendDiagnostic> diagnostics = new ArrayList<>();

    void addAll(FileFacts other) {
        types.addAll(other.types);
        callables.addAll(other.callables);
        properties.addAll(other.properties);
        references.addAll(other.references);
        counts = counts.plus(other.counts);
        invocations.addAll(other.invocations);
        flows.addAll(other.flows);
        mains.addAll(other.mains);
        diagnostics.addAll(other.diagnostics);
    }
}
