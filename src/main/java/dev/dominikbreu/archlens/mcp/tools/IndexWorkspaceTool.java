package dev.dominikbreu.archlens.mcp.tools;

import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.extractor.ArchitectureExtractor;
import dev.dominikbreu.archlens.extractor.IndexRun;
import dev.dominikbreu.archlens.extractor.IndexRun.Stage;
import dev.dominikbreu.archlens.merger.DeploymentMerger;
import dev.dominikbreu.archlens.model.AppEntry;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.IndexReport;
import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;

/**
 * MCP tool that indexes project roots and publishes the result as a snapshot of the workspace. Whatever was
 * indexed before stays available until the new result is safe.
 */
public class IndexWorkspaceTool {

    private final ArchitectureExtractor extractor;
    private final ModelCache cache;
    private final String version;
    private final DeploymentMerger deploymentMerger = new DeploymentMerger();

    /**
     * Creates the tool with extraction and cache dependencies.
     *
     * @param extractor architecture extractor
     * @param cache model cache to update
     */
    public IndexWorkspaceTool(ArchitectureExtractor extractor, ModelCache cache) {
        this(extractor, cache, "unknown");
    }

    /**
     * Creates the tool with extraction and cache dependencies.
     *
     * @param extractor architecture extractor
     * @param cache model cache to update
     * @param version server version to record with each snapshot
     */
    public IndexWorkspaceTool(ArchitectureExtractor extractor, ModelCache cache, String version) {
        this.extractor = extractor;
        this.cache = cache;
        this.version = version;
    }

    /**
     * Executes workspace indexing.
     *
     * @param args JSON arguments containing a paths array and optionally a classpath array
     * @return indexing summary text (or an error message), plus the workspace id and a structured app/component/entrypoint count
     */
    public ToolResult execute(Map<String, Object> args) {
        return execute(args, new IndexRun());
    }

    /**
     * Executes workspace indexing as a run that can be watched and cancelled.
     *
     * @param args JSON arguments containing a paths array and optionally a classpath array
     * @param run told about progress and asked whether to go on
     * @return summary text or an error message, with the new and the active snapshot and what they cover
     */
    public ToolResult execute(Map<String, Object> args, IndexRun run) {
        long start = System.nanoTime();
        String startedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        try {
            List<String> paths = ToolArgs.getStringList(args, "paths");
            if (paths.isEmpty()) return ToolResult.error("Error: 'paths' array is required.");

            ArchitectureModel model = extractor.extract(paths, ToolArgs.getStringList(args, "classpath"), run);
            run.enter(Stage.DEPLOYMENT);
            deploymentMerger.merge(paths, model);

            IndexReport report = model.report;
            report.startedAt = startedAt;
            report.versions.put("archlens", version);
            IndexReport.Status status = report.status(!model.components.isEmpty());
            if (status == IndexReport.Status.FAILED) {
                report.durationMillis = millisSince(start);
                return failure(model);
            }
            run.enter(Stage.GRAPH);
            ModelCache.Publication published = cache.publish(
                    model,
                    () -> {
                        // How long storing takes is not known before it is over, so only the answer tells.
                        report.stageMillis.putAll(run.stageMillis());
                        report.durationMillis = millisSince(start);
                        run.enter(Stage.STORAGE);
                    },
                    run::commit);
            report.stageMillis.putAll(run.stageMillis());
            report.durationMillis = millisSince(start);
            return new ToolResult(
                    describe(paths.size(), model, published), structured(model, status, published, startedAt));
        } catch (CancellationException _) {
            return ToolResult.error("Indexing was cancelled. The previous results are unchanged.");
        } catch (Exception | StackOverflowError e) {
            // Without an answer the client would wait forever, however unusual the code is.
            return ToolResult.error(
                    "Error indexing workspace: " + (e.getMessage() == null ? e.toString() : e.getMessage())
                            + "\nThe previous results are unchanged.");
        }
    }

    private static long millisSince(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    /** Explains a run without any usable result, which must not replace an earlier one. */
    private ToolResult failure(ArchitectureModel model) throws IOException {
        String workspaceId = ModelCache.workspaceId(model.workspacePath);
        StringBuilder text = new StringBuilder("Error indexing workspace: none of the sources gave a result.\n");
        warnings(model, text);
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("workspaceId", workspaceId);
        structured.put("status", "failed");
        List<ModelCache.Snapshot> retained = List.of();
        try {
            retained = cache.snapshots(workspaceId);
        } catch (IOException unreadable) {
            text.append("Earlier results cannot be read: ")
                    .append(unreadable.getMessage())
                    .append("\n");
        }
        if (!retained.isEmpty()) {
            text.append("The earlier snapshot ")
                    .append(retained.getFirst().id())
                    .append(" of this workspace is unchanged.\n");
            structured.put("activeSnapshotId", retained.getFirst().id());
            structured.put("activeStatus", status(retained.getFirst()));
        }
        structured.put("durationMillis", model.report.durationMillis);
        structured.put("coverage", coverage(model.report));
        structured.put("versions", model.report.versions);
        structured.put("classpathEntries", model.report.classpathEntries);
        return new ToolResult(text.toString(), structured, true);
    }

    private static String describe(int projects, ArchitectureModel model, ModelCache.Publication published) {
        StringBuilder sb = new StringBuilder();
        sb.append("Indexed ").append(projects).append(" project(s).\n");
        sb.append("Found ").append(model.applications.size()).append(" application(s), ");
        sb.append(model.components.size()).append(" component(s), ");
        sb.append(model.entrypoints.size()).append(" entrypoint(s), ");
        sb.append(model.interfaces.size()).append(" interface(s), ");
        sb.append(model.runtimeFlows.size()).append(" runtime flow(s)");
        if (!model.deployments.isEmpty()) {
            sb.append(", ").append(model.deployments.size()).append(" deployment(s)");
        }
        sb.append(".\n");
        warnings(model, sb);
        ModelCache.Snapshot attempt = published.attempt();
        sb.append("Workspace ID: ").append(published.workspaceId()).append("\n");
        sb.append("Snapshot: ")
                .append(attempt.id())
                .append(" (")
                .append(status(attempt))
                .append(")\n");
        if (!attempt.equals(published.active())) {
            sb.append("Queries still use the earlier complete snapshot ")
                    .append(published.active().id())
                    .append(". Pass snapshotId to query the new, partial one.\n");
        }
        if (!attempt.complete()) sb.append("Call get_index_diagnostics with this snapshotId for the reasons.\n");
        sb.append("\n");

        for (AppEntry app : model.applications) {
            sb.append("App: ")
                    .append(app.name)
                    .append(" [")
                    .append(app.technology)
                    .append(", ")
                    .append(app.packagingType)
                    .append("]\n");
            sb.append("  Root: ").append(app.rootPath).append("\n");
            sb.append("  Components: ").append(app.componentIds.size()).append("\n");
        }
        return sb.toString();
    }

    private static void warnings(ArchitectureModel model, StringBuilder text) {
        for (String warning : model.warnings)
            text.append("Warning: ").append(warning).append("\n");
        // Failures of source files are summed up above, one line per module.
        for (IndexReport.Diagnostic found : model.report.diagnostics) {
            if (!"warning".equals(found.severity())) continue;
            text.append("Warning: ").append(found.message());
            if (found.file() != null) text.append(" (").append(found.file()).append(")");
            text.append("\n");
        }
    }

    private static Map<String, Object> structured(
            ArchitectureModel model, IndexReport.Status status, ModelCache.Publication published, String startedAt) {
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("workspaceId", published.workspaceId());
        structured.put("appCount", model.applications.size());
        structured.put("componentCount", model.components.size());
        structured.put("entrypointCount", model.entrypoints.size());
        structured.put("status", status.name().toLowerCase(Locale.ROOT));
        structured.put("snapshotId", published.attempt().id());
        structured.put("activeSnapshotId", published.active().id());
        structured.put("activeStatus", status(published.active()));
        structured.put("activePredatesRequest", !published.attempt().equals(published.active()));
        structured.put("startedAt", startedAt);
        structured.put("durationMillis", model.report.durationMillis);
        structured.put("stageMillis", model.report.stageMillis);
        structured.put("versions", model.report.versions);
        structured.put("classpathEntries", model.report.classpathEntries);
        structured.put("coverage", coverage(model.report));
        return structured;
    }

    private static String status(ModelCache.Snapshot snapshot) {
        return snapshot.complete() ? "complete" : "partial";
    }

    private static List<Map<String, Object>> coverage(IndexReport report) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (IndexReport.Coverage covered : report.coverage) {
            Map<String, Object> references = new LinkedHashMap<>();
            if (covered.references() != null) {
                references.put("resolved", covered.references().resolved());
                references.put("inferred", covered.references().inferred());
                references.put("ambiguous", covered.references().ambiguous());
                references.put("unresolved", covered.references().unresolved());
            }
            rows.add(GetIndexDiagnosticsTool.coverageRow(
                    covered.module(),
                    covered.language(),
                    covered.languageVersion(),
                    List.of(covered.discovered(), covered.parsed(), covered.failed()),
                    references));
        }
        return rows;
    }
}
