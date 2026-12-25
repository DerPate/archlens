package dev.dominikbreu.archlens.extractor.frontend;

import java.util.Comparator;

/**
 * A registered declaration.
 *
 * @param module id of the declaring module
 * @param language language it is declared in
 * @param declaration the declaration
 */
public record Symbol(String module, Language language, Declaration declaration) {

    /** Order that does not depend on registration. */
    static final Comparator<Symbol> ORDER = Comparator.comparing(Symbol::module)
            .thenComparing(Symbol::key)
            .thenComparing(Symbol::language)
            .thenComparing(symbol -> symbol.declaration().location().file())
            .thenComparing(symbol -> symbol.declaration().location().line());

    /**
     * Returns the canonical key of the declaration.
     *
     * @return key, unique only together with the module
     */
    public SymbolKey key() {
        return declaration.key();
    }
}
