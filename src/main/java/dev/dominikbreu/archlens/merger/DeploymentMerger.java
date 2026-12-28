package dev.dominikbreu.archlens.merger;

import dev.dominikbreu.archlens.io.ReadBoundary;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.IndexReport;
import java.io.File;
import java.util.List;

/**
 * Orchestrates Docker Compose and Ansible mergers across a list of project roots.
 */
public class DeploymentMerger {

    private final DockerComposeMerger composeMerger = new DockerComposeMerger();
    private final AnsibleMerger ansibleMerger = new AnsibleMerger();

    /** Creates a deployment merger with Docker Compose and Ansible support. */
    public DeploymentMerger() {}

    /**
     * Merges deployment metadata found near each project root into the architecture model.
     *
     * @param projectPaths project roots to inspect
     * @param model architecture model to update
     */
    public void merge(List<String> projectPaths, ArchitectureModel model) {
        ReadBoundary.within(projectPaths, () -> {
            mergeWithin(projectPaths, model);
            return model;
        });
    }

    /** Reads each root's deployment files inside the caller's read boundary. */
    private void mergeWithin(List<String> projectPaths, ArchitectureModel model) {
        for (String path : projectPaths) {
            File root = new File(path);
            composeMerger.merge(root, model);

            // check common Ansible directories
            for (String sub : List.of(".", "ansible", "deploy", "infra")) {
                File candidate;
                if (".".equals(sub)) {
                    candidate = root;
                } else {
                    candidate = new File(root, sub);
                }
                ansibleMerger.merge(candidate, model);
            }
        }
    }

    /**
     * Reports a deployment file that was left out, once even if several formats were tried. Its content may
     * be secret, so the parser's message, which quotes it, is not passed on.
     *
     * @param file the file
     * @param model model whose report is extended
     */
    static void reportUnreadable(File file, ArchitectureModel model) {
        IndexReport.Diagnostic unreadable = new IndexReport.Diagnostic(
                null,
                null,
                "warning",
                "deployment-file",
                "The deployment file could not be read, so what it declares is missing",
                file.getAbsolutePath(),
                0);
        if (!model.report.diagnostics.contains(unreadable)) model.report.diagnostics.add(unreadable);
    }
}
