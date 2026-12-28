/**
 * The language-neutral contract between language frontends and shared JVM linking.
 *
 * <p>A {@link dev.dominikbreu.archlens.extractor.frontend.LanguageFrontend} turns
 * {@link dev.dominikbreu.archlens.extractor.frontend.FrontendModule} inputs into
 * {@link dev.dominikbreu.archlens.extractor.frontend.ModuleFacts}. Both are plain values that can cross
 * a process boundary; compiler objects stay inside the frontend.
 * {@link dev.dominikbreu.archlens.extractor.frontend.ExtractionSession} registers all facts in a
 * {@link dev.dominikbreu.archlens.extractor.frontend.SymbolRegistry} before anything is linked and
 * releases everything afterwards.
 *
 * <p>The records in {@code extractor.sourcefacts} describe Java method bodies for the existing Java
 * analysis. They identify types by qualified name within one module and are not part of this contract.
 */
package dev.dominikbreu.archlens.extractor.frontend;
