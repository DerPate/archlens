package dev.dominikbreu.archlens.extractor.frontend;

import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import java.util.List;
import java.util.function.Function;

/** Hand-written modules, facts and frontends. */
final class FrontendFixtures {

    private FrontendFixtures() {}

    static SourceLocation at(String file, int line) {
        return new SourceLocation(file, line);
    }

    /** A module with one source file per language. */
    static FrontendModule module(String id, List<String> visible, Language... languages) {
        List<SourceFile> sources = List.of(languages).stream()
                .map(language -> new SourceFile(language, language == Language.JAVA ? "A.java" : "B.kt", "1"))
                .toList();
        return new FrontendModule(id, "/work/" + id, sources, visible, List.of(), FrontendSettings.UNKNOWN);
    }

    static TypeDeclaration type(String name, String file) {
        return new TypeDeclaration(SymbolKey.type(name), List.of(), TypeKind.CLASS, null, List.of(), at(file, 1));
    }

    static CallableDeclaration method(SymbolKey key, String file, int line, SymbolKey... aliases) {
        List<String> names = key.parameterTypes().stream().map(type -> "value").toList();
        return new CallableDeclaration(key, List.of(aliases), CallableKind.METHOD, null, names, "void", at(file, line));
    }

    static SymbolReference call(SymbolKey from, SymbolKey to, int line) {
        return new SymbolReference(
                from, ReferenceKind.CALL, to, ResolutionStatus.RESOLVED, false, to.name() + "()", at("A.java", line));
    }

    static ModuleFacts facts(
            String module, Language language, List<CallableDeclaration> callables, List<SymbolReference> references) {
        return new ModuleFacts(
                module,
                language,
                List.of(),
                callables,
                List.of(),
                references,
                ReferenceCounts.NONE,
                List.of(),
                List.of(),
                List.of());
    }

    /** A frontend answering from memory that records how it was used. */
    static final class FakeFrontend implements LanguageFrontend {
        private final Language language;
        private final Function<List<FrontendModule>, List<ModuleFacts>> extraction;
        int extractions;
        int closed;

        FakeFrontend(Language language, Function<List<FrontendModule>, List<ModuleFacts>> extraction) {
            this.language = language;
            this.extraction = extraction;
        }

        /**
         * Returns the configured language.
         *
         * @return language
         */
        @Override
        public Language language() {
            return language;
        }

        /**
         * Counts the call and answers from memory.
         *
         * @param modules modules to answer for
         * @return configured facts
         */
        @Override
        public List<ModuleFacts> extract(List<FrontendModule> modules) {
            extractions++;
            return extraction.apply(modules);
        }

        /** Counts the call. */
        @Override
        public void close() {
            closed++;
        }
    }
}
