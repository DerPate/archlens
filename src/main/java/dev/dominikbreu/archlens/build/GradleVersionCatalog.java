package dev.dominikbreu.archlens.build;

import dev.dominikbreu.archlens.io.ReadBoundary;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Plugin aliases of a project's default version catalog, {@code gradle/libs.versions.toml}.
 *
 * @param plugins plugin ids by the accessor a build script uses, such as {@code kotlin.jvm}
 */
record GradleVersionCatalog(Map<String, String> plugins) {

    private static final Pattern SECTION = Pattern.compile("\\s*\\[([^\\[\\]]+)]\\s*(?:#.*)?");
    private static final Pattern ENTRY = Pattern.compile("\\s*([\\w-]+)\\s*=\\s*(.*)");
    private static final Pattern ID = Pattern.compile("\\bid\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern SHORTHAND = Pattern.compile("[\"']([^\"':]+):[^\"']*[\"'].*");

    /** An applied alias; {@code apply false} only makes a plugin available to other modules. */
    private static final Pattern ALIAS = Pattern.compile(
            "\\balias\\s*\\(?\\s*libs\\.plugins\\.([\\w.]++)\\s*+\\)?+(?!\\s*\\.?\\s*apply\\s*\\(?\\s*false)");

    /**
     * Reads the default catalog of a project.
     *
     * @param project root of the Gradle build
     * @return the catalog, empty if there is none to read
     */
    static GradleVersionCatalog read(File project) {
        File file = new File(project, "gradle/libs.versions.toml");
        if (!file.isFile() || !ReadBoundary.allows(file)) return new GradleVersionCatalog(Map.of());
        Map<String, String> plugins = new HashMap<>();
        try {
            String section = "";
            for (String line : Files.readAllLines(file.toPath())) {
                Matcher header = SECTION.matcher(line);
                if (header.matches()) {
                    section = header.group(1).trim();
                } else if ("plugins".equals(section)) {
                    addPlugin(line, plugins);
                }
            }
        } catch (IOException _) {
            return new GradleVersionCatalog(Map.of());
        }
        return new GradleVersionCatalog(Map.copyOf(plugins));
    }

    private static void addPlugin(String line, Map<String, String> plugins) {
        Matcher entry = ENTRY.matcher(line);
        if (!entry.matches()) return;
        Matcher id = ID.matcher(entry.group(2));
        Matcher shorthand = SHORTHAND.matcher(entry.group(2));
        String accessor = entry.group(1).replace('-', '.').replace('_', '.');
        if (id.find()) {
            plugins.put(accessor, id.group(1));
        } else if (shorthand.matches()) {
            plugins.put(accessor, shorthand.group(1));
        }
    }

    /**
     * Lists the plugins a build script applies through the catalog.
     *
     * @param script content of a Groovy or Kotlin build script
     * @return known plugin ids in script order
     */
    List<String> appliedPlugins(String script) {
        List<String> applied = new ArrayList<>();
        Matcher alias = ALIAS.matcher(script);
        while (alias.find()) {
            String id = plugins.get(alias.group(1));
            if (id != null) applied.add(id);
        }
        return applied;
    }
}
