package dev.dominikbreu.archlens.kotlin.worker;

import com.intellij.psi.PsiElement;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Names of a project's Kotlin declarations, for looking up what the compiler found. The syntax tree has
 * one object per declaration for as long as this refers to it.
 */
final class Declared {
    private final Map<PsiElement, SymbolKey> keys = new IdentityHashMap<>();
    private final Map<PsiElement, SymbolKey> getters = new IdentityHashMap<>();
    private final Map<PsiElement, SymbolKey> setters = new IdentityHashMap<>();

    /** Remembers the name of a declaration. */
    void add(PsiElement declaration, SymbolKey key) {
        keys.put(declaration, key);
    }

    /** Remembers the name of the code that runs when a property is read or written. */
    void addAccessor(PsiElement property, SymbolKey key, boolean reads) {
        (reads ? getters : setters).put(property, key);
    }

    /** Returns the name of the code that runs when a property is read or written, or {@code null}. */
    SymbolKey accessor(PsiElement property, boolean reads) {
        return (reads ? getters : setters).get(property);
    }

    /** Returns the name of a declaration, or {@code null} if it has none. */
    SymbolKey key(PsiElement declaration) {
        return keys.get(declaration);
    }
}
