package dev.dominikbreu.archlens.build;

import java.io.File;
import java.util.List;
import java.util.Optional;

/**
 * Fallback {@link BuildProjectDetector} for source trees with no recognized build system. Treats the
 * directory as a single module with the conventional Java and Kotlin roots (falling back to the root),
 * reported as {@link BuildSystem#UNKNOWN} with low confidence.
 */
public class UnknownBuildProjectDetector implements BuildProjectDetector {

    /**
     * Treats {@code root} as a single module, always succeeding as long as the directory
     * exists (this detector never inspects it for a recognized build system).
     *
     * @param root the project root directory
     * @return the fallback project, or empty if {@code root} is {@code null} or does not exist
     */
    @Override
    public Optional<BuildProject> detect(File root) {
        if (root == null || !root.exists()) return Optional.empty();
        ProductionSources sources = ProductionSources.of(root, List.of());
        File resourceRoot = new File(root, "src/main/resources");
        BuildModule module = new BuildModule(
                root.getName(),
                root,
                null,
                "unknown",
                List.of(),
                sources.roots().isEmpty() ? List.of(root) : sources.roots(),
                resourceRoot.isDirectory() ? List.of(resourceRoot) : List.of(),
                sources.java(),
                sources.kotlin(),
                "plain-java-fallback");
        return Optional.of(new BuildProject(BuildSystem.UNKNOWN, root, List.of(module), "plain-java-fallback", 0.4));
    }
}
