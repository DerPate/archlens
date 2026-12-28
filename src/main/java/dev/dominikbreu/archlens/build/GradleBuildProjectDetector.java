package dev.dominikbreu.archlens.build;

import dev.dominikbreu.archlens.io.ReadBoundary;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** {@link BuildProjectDetector} implementation that recognises Gradle projects. */
public class GradleBuildProjectDetector implements BuildProjectDetector {

    /** Creates a detector with default settings. */
    public GradleBuildProjectDetector() {}

    private static final String JAVA_LIBRARY = "java-library";

    private static final Pattern INCLUDE_QUOTED = Pattern.compile("[\"']:?([^\"']+)[\"']");
    private static final Pattern GROOVY_PLUGIN = Pattern.compile("id\\s+[\"']([^\"']+)[\"']");
    private static final Pattern KOTLIN_PLUGIN = Pattern.compile("id\\([\"']([^\"']+)[\"']\\)");

    private static final String KOTLIN_JVM = "org.jetbrains.kotlin.jvm";

    /** {@code kotlin("jvm")} as a statement; as an argument it names a dependency. */
    private static final Pattern KOTLIN_LANGUAGE_PLUGIN = Pattern.compile("(?m)(?:^|[{;])\\s*kotlin\\(\"([^\"]+)\"\\)");

    /**
     * Detects a Gradle project by the presence of a Groovy or Kotlin DSL settings/build script,
     * resolving its {@code include} declarations into per-module source/resource roots and plugin
     * lists.
     *
     * @param root the project root directory
     * @return the detected Gradle project, or empty if no {@code settings.gradle(.kts)} or {@code
     *     build.gradle(.kts)} file is present
     */
    @Override
    public Optional<BuildProject> detect(File root) {
        boolean groovy = new File(root, "settings.gradle").isFile() || new File(root, "build.gradle").isFile();
        boolean kotlin = new File(root, "settings.gradle.kts").isFile() || new File(root, "build.gradle.kts").isFile();
        if (!groovy && !kotlin) return Optional.empty();
        BuildSystem system;

        if (groovy && kotlin) {
            system = BuildSystem.MIXED;
        } else {
            system = kotlin ? BuildSystem.GRADLE_KOTLIN : BuildSystem.GRADLE_GROOVY;
        }
        List<String> includes = readIncludes(root);
        List<BuildModule> modules = new ArrayList<>();
        GradleVersionCatalog catalog = GradleVersionCatalog.read(root);
        if (includes.isEmpty()) {
            modules.add(toModule(root, null, List.of(), catalog));
        } else {
            List<File> moduleRoots = includes.stream()
                    .map(include -> new File(root, include.replace(':', File.separatorChar)))
                    .toList();
            for (File moduleRoot : moduleRoots) {
                if (!ReadBoundary.allows(moduleRoot) && moduleRoot.exists()) continue;
                modules.add(toModule(moduleRoot, root.getName(), moduleRoots, catalog));
            }
        }
        return Optional.of(new BuildProject(system, root, modules, "gradle-settings", 0.9));
    }

    private List<String> readIncludes(File root) {
        String settings = readFirstExisting(root, "settings.gradle", "settings.gradle.kts");
        if (settings.isBlank()) return List.of();
        List<String> includes = new ArrayList<>();
        for (String line : settings.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.startsWith("include")) continue;
            Matcher matcher = INCLUDE_QUOTED.matcher(trimmed);
            while (matcher.find()) includes.add(matcher.group(1));
        }
        return includes;
    }

    private BuildModule toModule(File root, String parentName, List<File> moduleRoots, GradleVersionCatalog catalog) {
        Set<String> plugins = new LinkedHashSet<>();
        String build = readFirstExisting(root, "build.gradle", "build.gradle.kts");
        Matcher groovyMatcher = GROOVY_PLUGIN.matcher(build);
        while (groovyMatcher.find()) plugins.add(groovyMatcher.group(1));
        Matcher kotlinMatcher = KOTLIN_PLUGIN.matcher(build);
        while (kotlinMatcher.find()) plugins.add(kotlinMatcher.group(1));
        Matcher languageMatcher = KOTLIN_LANGUAGE_PLUGIN.matcher(build);
        while (languageMatcher.find()) plugins.add("org.jetbrains.kotlin." + languageMatcher.group(1));
        plugins.addAll(catalog.appliedPlugins(build));
        if (build.contains(JAVA_LIBRARY)) plugins.add(JAVA_LIBRARY);

        // Kotlin DSL bare plugin shorthand: just "java" on its own line
        for (String line : build.lines().toList()) {
            String t = line.trim();
            if ("java".equals(t)) plugins.add("java");
        }

        String packaging = classifyPackaging(plugins);
        ProductionSources sources = ProductionSources.of(root, moduleRoots);
        File resourceRoot = new File(root, "src/main/resources");
        return new BuildModule(
                root.getName(),
                root,
                parentName,
                packaging,
                List.copyOf(plugins),
                sources.roots(),
                resourceRoot.isDirectory() ? List.of(resourceRoot) : List.of(),
                sources.java(),
                sources.kotlin(),
                GradleScript.mainClass(build),
                GradleScript.kotlinVersion(build),
                "gradle-build-script");
    }

    private String classifyPackaging(Set<String> plugins) {
        if (plugins.contains("war")) return "war";
        if (plugins.contains("org.springframework.boot")) return "boot-jar";
        if (plugins.contains("java") || plugins.contains(JAVA_LIBRARY) || plugins.contains(KOTLIN_JVM)) return "jar";
        return "unknown";
    }

    private String readFirstExisting(File root, String first, String second) {
        File firstFile = new File(root, first);
        File secondFile = new File(root, second);
        try {
            if (firstFile.isFile() && ReadBoundary.allows(firstFile)) return Files.readString(firstFile.toPath());
            if (secondFile.isFile() && ReadBoundary.allows(secondFile)) return Files.readString(secondFile.toPath());
        } catch (Exception _) {
        }
        return "";
    }
}
