package dev.dominikbreu.archlens.build;

import dev.dominikbreu.archlens.io.ReadBoundary;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;
import org.apache.maven.model.Model;
import org.apache.maven.model.Plugin;
import org.apache.maven.model.io.xpp3.MavenXpp3Reader;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.codehaus.plexus.util.xml.pull.XmlPullParserException;

/** {@link BuildProjectDetector} implementation that recognises Maven projects. */
public class MavenBuildProjectDetector implements BuildProjectDetector {

    /** Creates a detector with default settings. */
    public MavenBuildProjectDetector() {}

    private static final String POM_XML = "pom.xml";

    /** Plugins that write the main class into the packaged application. */
    private static final Set<String> PACKAGING_PLUGINS =
            Set.of("spring-boot-maven-plugin", "maven-jar-plugin", "maven-shade-plugin", "maven-assembly-plugin");

    /**
     * Detects a Maven project by the presence of a {@code pom.xml}, recursively resolving declared
     * {@code <modules>} into leaf modules with their packaging and plugin lists.
     *
     * @param root the project root directory
     * @return the detected Maven project, or empty if no readable {@code pom.xml} is present
     */
    @Override
    public Optional<BuildProject> detect(File root) {
        Model model = readModel(root).orElse(null);
        if (model == null) return Optional.empty();

        List<BuildModule> modules = new ArrayList<>();
        collectLeafModules(root, null, modules);
        if (modules.isEmpty()) {
            modules.add(toModule(root, null, model));
        }
        return Optional.of(new BuildProject(BuildSystem.MAVEN, root, modules, POM_XML, 0.95));
    }

    /**
     * Reads the declared sub-module names from the POM at the given root.
     *
     * @param root the module root directory
     * @return the module names, or an empty list if the POM is absent or has none
     */
    public List<String> readModules(File root) {
        return readModel(root).map(model -> List.copyOf(model.getModules())).orElseGet(List::of);
    }

    /**
     * Reads the packaging type from the POM at the given root.
     *
     * @param root the module root directory
     * @return the packaging type, defaulting to {@code "jar"} if absent or blank
     */
    public String readPackaging(File root) {
        return readModel(root)
                .map(Model::getPackaging)
                .filter(StringUtils::isNotBlank)
                .orElse("jar");
    }

    private void collectLeafModules(File root, String parentName, List<BuildModule> out) {
        Model model = readModel(root).orElse(null);
        if (model == null) return;
        List<String> children = model.getModules();
        if (children == null || children.isEmpty()) {
            out.add(toModule(root, parentName, model));
            return;
        }
        String thisName = root.getName();
        for (String child : children) {
            collectLeafModules(new File(root, child), thisName, out);
        }
    }

    private BuildModule toModule(File root, String parentName, Model model) {
        Set<String> plugins = new LinkedHashSet<>();
        if (model.getBuild() != null && model.getBuild().getPlugins() != null) {
            for (Plugin plugin : model.getBuild().getPlugins()) {
                if (plugin.getArtifactId() != null) plugins.add(plugin.getArtifactId());
                if (plugin.getGroupId() != null && plugin.getArtifactId() != null) {
                    plugins.add(plugin.getGroupId() + ":" + plugin.getArtifactId());
                }
            }
        }
        ProductionSources sources = ProductionSources.of(root, List.of());
        File resourceRoot = new File(root, "src/main/resources");
        return new BuildModule(
                root.getName(),
                root,
                parentName,
                StringUtils.isBlank(model.getPackaging()) ? "jar" : model.getPackaging(),
                List.copyOf(plugins),
                sources.roots(),
                resourceRoot.isDirectory() ? List.of(resourceRoot) : List.of(),
                sources.java(),
                sources.kotlin(),
                mainClass(model),
                kotlinVersion(model),
                POM_XML);
    }

    /** Finds the main class of the packaged application; plugins that run something else do not count. */
    private static String mainClass(Model model) {
        Set<String> found = new LinkedHashSet<>();
        String startClass = model.getProperties().getProperty("start-class");
        if (startClass != null) found.add(resolve(startClass, model));
        for (Plugin plugin : plugins(model)) {
            if (PACKAGING_PLUGINS.contains(plugin.getArtifactId())) {
                settings(plugin, "mainClass").forEach(value -> found.add(resolve(value, model)));
            }
        }
        return found.size() == 1 ? found.iterator().next() : null;
    }

    private static String kotlinVersion(Model model) {
        for (Plugin plugin : plugins(model)) {
            if (!"kotlin-maven-plugin".equals(plugin.getArtifactId())) continue;
            for (String value : settings(plugin, "languageVersion")) return resolve(value, model);
        }
        return resolve(model.getProperties().getProperty("kotlin.compiler.languageVersion"), model);
    }

    private static List<Plugin> plugins(Model model) {
        return model.getBuild() == null ? List.of() : model.getBuild().getPlugins();
    }

    /** Collects a setting from a plugin's configuration and its executions, at any depth. */
    private static List<String> settings(Plugin plugin, String name) {
        List<String> values = new ArrayList<>();
        collect(plugin.getConfiguration(), name, values);
        plugin.getExecutions().forEach(execution -> collect(execution.getConfiguration(), name, values));
        return values;
    }

    private static void collect(Object configuration, String name, List<String> values) {
        if (!(configuration instanceof Xpp3Dom element)) return;
        if (name.equals(element.getName()) && element.getValue() != null) {
            values.add(element.getValue().strip());
        }
        for (Xpp3Dom child : element.getChildren()) collect(child, name, values);
    }

    /** Replaces a reference to a property of the same POM; {@code null} if it is defined elsewhere. */
    private static String resolve(String value, Model model) {
        if (value == null || !value.contains("${")) return value;
        return value.startsWith("${") && value.endsWith("}")
                ? model.getProperties().getProperty(value.substring(2, value.length() - 1))
                : null;
    }

    private Optional<Model> readModel(File root) {
        File pom = new File(root, POM_XML);
        if (!ReadBoundary.allows(pom) || !pom.isFile()) return Optional.empty();
        try (InputStreamReader reader = new InputStreamReader(new FileInputStream(pom), StandardCharsets.UTF_8)) {
            return Optional.of(new MavenXpp3Reader().read(reader));
        } catch (java.io.IOException | XmlPullParserException _) {
            return Optional.empty();
        }
    }
}
