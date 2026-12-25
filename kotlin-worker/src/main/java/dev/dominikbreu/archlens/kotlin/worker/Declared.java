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

    /** Remembers the name of a declaration. */
    void add(PsiElement declaration, SymbolKey key) {
        keys.put(declaration, key);
    }

    /** Returns the name of a declaration, or {@code null} if it has none. */
    SymbolKey key(PsiElement declaration) {
        return keys.get(declaration);
    }
}
