package dev.dominikbreu.archlens.extractor.frontend;

import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;

/**
 * A call that values flow through.
 *
 * @param in callable containing the call
 * @param call number of the call, unique within {@code in}
 * @param callee what is called. The owner of a library's top-level function is its package. Parameter
 *     types are only given for declarations of the workspace
 * @param library whether the callee lies outside the workspace
 * @param status whether the compiler proved the callee or an import names it ({@code RESOLVED}), or it was
 *     concluded from the type of the object ({@code INFERRED}); {@code UNRESOLVED} if only its name is known
 * @param location source location
 */
public record Invocation(
        SymbolKey in, int call, SymbolKey callee, boolean library, ResolutionStatus status, SourceLocation location) {}
