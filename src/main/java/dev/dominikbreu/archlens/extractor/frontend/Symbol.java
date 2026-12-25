package dev.dominikbreu.archlens.extractor.frontend;

import dev.dominikbreu.archlens.model.ids.CallableId;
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

    /**
     * Identifies a callable in the graph. All of its aliases lead here, so they share one identity.
     *
     * @param application name under which the graph knows the declaring module
     * @return the identity
     * @throws IllegalStateException if this is not a callable
     */
    public CallableId callable(String application) {
        SymbolKey key = key();
        if (key.kind() != SymbolKind.CALLABLE) throw new IllegalStateException("Not a callable: " + key);
        return CallableId.of(application, key.owner(), key.receiver(), key.name(), key.parameterTypes());
    }
}
