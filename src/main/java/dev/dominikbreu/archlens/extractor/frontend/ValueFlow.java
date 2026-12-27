package dev.dominikbreu.archlens.extractor.frontend;

/**
 * A value reaching a place within one callable, possibly after being transformed.
 *
 * @param in the callable, or the property whose initializer it is
 * @param from where the value comes from
 * @param to where it goes
 * @param line line of the place, or 0 if unknown
 */
public record ValueFlow(SymbolKey in, Value from, Value to, int line) {}
