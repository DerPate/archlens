package dev.dominikbreu.archlens.build;

import dev.dominikbreu.archlens.io.ReadBoundary;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The production Java and Kotlin files of one module.
 *
 * <p>Files are told apart by extension, as both languages may share a root. {@code src/main/java} and
 * {@code src/main/kotlin} are taken as they are. A module with neither is searched as a whole, without
 * its tests, build output, hidden directories and the directories of other modules. Scripts
 * ({@code .kts}) are never listed, and links are followed only inside the indexed projects.
 *
 * @param roots the conventional source roots that exist, empty when the whole module was searched
 * @param java Java files in a stable order, each listed once
 * @param kotlin Kotlin files in a stable order, each listed once
 */
record ProductionSources(List<File> roots, List<File> java, List<File> kotlin) {

    private static final List<String> CONVENTIONAL_ROOTS = List.of("src/main/java", "src/main/kotlin");

    /** Directories holding build output, when they lie directly in a project directory. */
    private static final Set<String> BUILD_OUTPUT = Set.of("build", "target", "out", "bin");

    /** Test directories directly in a project directory, and test source sets below {@code src}. */
    private static final Pattern TESTS = Pattern.compile("(?i:tests?|load-?test|jmh)|testFixtures|\\w+Tests?");

    private static final List<String> BUILD_FILES =
            List.of("pom.xml", "build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts");

    /**
     * Finds the production files of a module.
     *
     * @param module module root directory
     * @param modules roots of all modules of the project, whose files belong to them alone
     * @return the module's sources
     */
    static ProductionSources of(File module, Collection<File> modules) {
        List<File> roots = CONVENTIONAL_ROOTS.stream()
                .map(name -> new File(module, name))
                .filter(File::isDirectory)
                .toList();
        Search search = new Search(module, Set.copyOf(modules));
        if (roots.isEmpty()) {
            search.visit(module, null, true, Set.of());
        } else {
            roots.forEach(root -> search.visit(root, null, false, Set.of()));
        }
        return new ProductionSources(roots, List.copyOf(search.java), List.copyOf(search.kotlin));
    }

    /** Collects files below a module. */
    private static final class Search {
        private final File module;
        private final Set<File> modules;
        private final Set<Path> seen = new HashSet<>();
        private final List<File> java = new ArrayList<>();
        private final List<File> kotlin = new ArrayList<>();

        private Search(File module, Set<File> modules) {
            this.module = module;
            this.modules = modules;
        }

        /**
         * Visits a file or directory.
         *
         * @param file file or directory
         * @param realParent real path of the containing directory, or {@code null} if not known
         * @param selective whether to leave out directories that do not hold production sources
         * @param above real paths of the directories walked to reach it, to end link cycles
         */
        private void visit(File file, Path realParent, boolean selective, Set<Path> above) {
            Path real = resolve(file, realParent);
            if (real == null) return;
            // One listing tells files from directories; asking for every file is slow on network mounts.
            File[] children = file.listFiles();
            if (children == null) {
                add(file, real);
                return;
            }
            if (above.contains(real)) return;
            Set<Path> walked = new HashSet<>(above);
            walked.add(real);
            Arrays.sort(children);
            boolean project = selective && isProject(file);
            for (File child : children) {
                if (selective && isExcluded(child, project) && child.isDirectory()) continue;
                visit(child, real, selective, walked);
            }
        }

        /** Returns the real path, or {@code null} if it may not be read. Only links can lead elsewhere. */
        private static Path resolve(File file, Path realParent) {
            if (realParent != null && !Files.isSymbolicLink(file.toPath())) return realParent.resolve(file.getName());
            if (!ReadBoundary.allows(file)) return null;
            try {
                return file.toPath().toRealPath();
            } catch (IOException _) {
                return null;
            }
        }

        private void add(File file, Path real) {
            List<File> language;
            if (file.getName().endsWith(".java")) {
                language = java;
            } else if (file.getName().endsWith(".kt")) {
                language = kotlin;
            } else {
                return;
            }
            if (file.isFile() && seen.add(real)) language.add(file);
        }

        /** Output and test names count only where a build tool puts them; packages may be called the same. */
        private boolean isExcluded(File directory, boolean inProject) {
            String name = directory.getName();
            if (name.startsWith(".") || "node_modules".equals(name) || modules.contains(directory)) return true;
            if (inProject && BUILD_OUTPUT.contains(name)) return true;
            boolean sourceSet = "src".equals(directory.getParentFile().getName());
            return (inProject || sourceSet) && TESTS.matcher(name).matches();
        }

        private boolean isProject(File directory) {
            return directory.equals(module)
                    || BUILD_FILES.stream().anyMatch(name -> new File(directory, name).isFile());
        }
    }
}
