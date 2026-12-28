package dev.dominikbreu.archlens.extractor.frontend;

import java.util.List;

/**
 * Everything a frontend may know about one module. Source files are those source discovery approved;
 * a frontend reads no others. Classpath entries were named explicitly by the user.
 *
 * @param id module identity, unique within the workspace
 * @param root absolute module root directory
 * @param sources production files of all languages
 * @param visibleModules ids of the other modules whose declarations this one may use
 * @param classpath absolute paths of explicitly supplied libraries
 * @param settings compiler settings
 */
public record FrontendModule(
        String id,
        String root,
        List<SourceFile> sources,
        List<String> visibleModules,
        List<String> classpath,
        FrontendSettings settings) {
    /** Copies the lists. */
    public FrontendModule {
        sources = List.copyOf(sources);
        visibleModules = List.copyOf(visibleModules);
        classpath = List.copyOf(classpath);
    }

    /**
     * Lists the paths of this module's files in one language.
     *
     * @param language source language
     * @return paths relative to the module root
     */
    public List<String> pathsIn(Language language) {
        return sources.stream()
                .filter(source -> source.language() == language)
                .map(SourceFile::path)
                .toList();
    }
}
