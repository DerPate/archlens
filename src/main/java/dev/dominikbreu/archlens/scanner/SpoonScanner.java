package dev.dominikbreu.archlens.scanner;

import dev.dominikbreu.archlens.build.BuildMetadataService;
import dev.dominikbreu.archlens.build.BuildModule;
import dev.dominikbreu.archlens.build.MavenBuildProjectDetector;
import dev.dominikbreu.archlens.io.ReadBoundary;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import spoon.Launcher;
import spoon.reflect.CtModel;

/**
 * Builds Spoon models for Maven or plain Java project roots.
 */
public class SpoonScanner {

    /** Creates a scanner with default Spoon configuration. */
    public SpoonScanner() {}

    /**
     * Scans all supplied project roots into a single Spoon model.
     *
     * @param projectPaths project root directories
     * @return Spoon model containing all discovered source types
     */
    public CtModel scan(List<String> projectPaths) {
        return ReadBoundary.within(projectPaths, () -> {
            List<BuildModule> modules = new ArrayList<>();
            BuildMetadataService metadataService = new BuildMetadataService();
            for (String path : projectPaths) {
                modules.addAll(metadataService.detect(new File(path)).modules());
            }
            return scanModules(modules);
        });
    }

    /**
     * Scans normalized build modules into a single Spoon model.
     *
     * @param modules the build modules to scan
     * @return the Spoon model built from all module source roots
     */
    public CtModel scanModules(List<BuildModule> modules) {
        Launcher launcher = new Launcher();
        launcher.getEnvironment().setNoClasspath(true);
        launcher.getEnvironment().setAutoImports(true);
        launcher.getEnvironment().setComplianceLevel(21);
        launcher.getEnvironment().setShouldCompile(false);

        for (BuildModule module : modules) {
            addSourceRoots(launcher, module);
        }

        if (modules.stream().allMatch(module -> module.javaSources().isEmpty())) return launcher.getModel();
        launcher.buildModel();
        return launcher.getModel();
    }

    /**
     * Adds a normalized module's production Java files to the Spoon launcher. Folders are walked in
     * Spoon's usual order, but only as far as they lead to one of those files.
     *
     * @param launcher the Spoon launcher to configure
     * @param module the build module whose Java files should be added
     */
    public void addSourceRoots(Launcher launcher, BuildModule module) {
        if (module == null || module.javaSources().isEmpty()) return;
        ApprovedSources approved = ApprovedSources.of(module.javaSources());
        List<File> roots = module.sourceRoots().isEmpty() ? List.of(module.root()) : module.sourceRoots();
        for (File root : roots) {
            if (root.isFile()) {
                launcher.addInputResource(root.getAbsolutePath());
            } else if (approved.leadsToSource(root)) {
                launcher.addInputResource(new ContainedFolder(root, approved));
            }
        }
    }

    /**
     * Returns the list of Maven submodule directory names declared in &lt;modules&gt;,
     * or an empty list if none are found.
     *
     * @param projectRoot Maven project root
     * @return declared Maven module directory names
     */
    public List<String> readMavenModules(File projectRoot) {
        return new MavenBuildProjectDetector().readModules(projectRoot);
    }

    /**
     * Reads the Maven packaging type from a project root.
     *
     * @param projectRoot Maven project root
     * @return packaging type, defaulting to jar when no POM value exists
     */
    public String readPackagingType(File projectRoot) {
        return new MavenBuildProjectDetector().readPackaging(projectRoot);
    }
}
