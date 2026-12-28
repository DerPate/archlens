package dev.dominikbreu.archlens.mcp.tools;

import dev.dominikbreu.archlens.cache.GraphQuery;
import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.extractor.ArchitectureExtractor;
import dev.dominikbreu.archlens.extractor.IndexRun;
import dev.dominikbreu.archlens.extractor.IndexRun.Stage;
import dev.dominikbreu.archlens.io.InputState;
import dev.dominikbreu.archlens.io.ReadBoundary;
import dev.dominikbreu.archlens.merger.DeploymentMerger;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.IndexReport;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
     * @param args JSON arguments containing a paths array and optionally a classpath array and force
     * @return indexing summary text (or an error message), plus the workspace id and a structured app/component/entrypoint count
     */
    public ToolResult execute(Map<String, Object> args) {
        return execute(args, new IndexRun());
    }

    /**
     * Executes workspace indexing as a run that can be watched and cancelled.
     *
     * @param args JSON arguments containing a paths array and optionally a classpath array and force
     * @param run told about progress and asked whether to go on
     * @return summary text or an error message, with the new and the active snapshot and what they cover
     */
    public ToolResult execute(Map<String, Object> args, IndexRun run) {
        long start = System.nanoTime();
        String startedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        ModelCache.Publication committed = null;
        try {
            List<String> paths = ToolArgs.getStringList(args, "paths");
            if (paths.isEmpty()) return ToolResult.error("Error: 'paths' array is required.");

            List<String> classpath = ToolArgs.getStringList(args, "classpath");
            run.enter(Stage.CHANGES);
            InputState before = InputState.of(paths, classpath, version);
            if (!ToolArgs.getBool(args, "force", false) && before.digest().isPresent()) {
                Optional<ModelCache.Publication> unchanged = cache.reuse(
                        ModelCache.workspaceId(ArchitectureExtractor.workspacePath(paths)),
                        before.digest().get(),
                        run::commit);
                if (unchanged.isPresent()) {
                    committed = unchanged.get();
                    return reused(paths.size(), committed, run, startedAt, start);
                }
            }

            List<Path> read = new ArrayList<>();
            ArchitectureModel model = ReadBoundary.within(paths, () -> {
                ArchitectureModel extracted = extractor.extract(paths, classpath, run);
                run.enter(Stage.DEPLOYMENT);
                deploymentMerger.merge(paths, extracted);
                read.addAll(ReadBoundary.asked());
                return extracted;
            });

            IndexReport report = model.report;
            report.startedAt = startedAt;
            report.versions.put("archlens", version);
            IndexReport.Status status = report.status(!model.components.isEmpty());
            if (status == IndexReport.Status.FAILED) {
                report.durationMillis = millisSince(start);
                return failure(model);
            }
            run.enter(Stage.GRAPH);
            committed = cache.publish(
                    model,
                    () -> {
                        // How long storing takes is not known before it is over, so only the answer tells.
                        report.stageMillis.putAll(run.stageMillis());
                        report.durationMillis = millisSince(start);
                        run.enter(Stage.STORAGE);
                    },
                    () -> status == IndexReport.Status.COMPLETE
                            ? comparable(before, InputState.of(paths, classpath, version), read)
                            : null,
                    run::commit);
            report.stageMillis.putAll(run.stageMillis());
            report.durationMillis = millisSince(start);
            return new ToolResult(
                    "Indexed " + paths.size() + " project(s).\n" + describe(Result.of(model), committed),
                    structured(Result.of(model), committed, startedAt, false));
        } catch (CancellationException _) {
            return ToolResult.error("Indexing was cancelled. The previous results are unchanged.");
        } catch (Exception | StackOverflowError e) {
            if (committed != null) {
                return ToolResult.error("Snapshot " + committed.attempt().id()
                        + " was stored, but its summary could not be produced. Active snapshot "
                        + committed.active().id() + ". " + e);
            }
            // Without an answer the client would wait forever, however unusual the code is.
            return ToolResult.error(
                    "Error indexing workspace: " + (e.getMessage() == null ? e.toString() : e.getMessage())
                            + "\nThe previous results are unchanged.");
        }
    }

    /** Returns the digest a later run can be compared with, or {@code null} if it would not tell enough. */
    private static String comparable(InputState before, InputState after, List<Path> read) {
        // What changed during the run may have been read before or after the change.
        return before.digest().equals(after.digest()) && after.covers(read)
                ? after.digest().orElse(null)
                : null;
    }

    /** Answers with the last result, which is still true. */
    private ToolResult reused(
            int projects, ModelCache.Publication published, IndexRun run, String startedAt, long start)
            throws IOException {
        Result result = Result.of(cache.graph(), run.stageMillis(), millisSince(start));
        return new ToolResult(
                "The " + projects + " project(s) are unchanged since the last index, so its result is used."
                        + " Pass force: true to index anyway.\n" + describe(result, published),
                structured(result, published, startedAt, true));
    }

    /** What an answer tells about a graph, whether it was just made or not. */
    private record Result(
            List<App> apps,
            long components,
            long entrypoints,
            long interfaces,
            long runtimeFlows,
            long deployments,
            List<String> warnings,
            long durationMillis,
            Map<String, Long> stageMillis,
            Map<String, String> versions,
            int classpathEntries,
            List<Map<String, Object>> coverage) {

        private record App(String name, String technology, String packagingType, String rootPath, int components) {}

        private static Result of(ArchitectureModel model) {
            IndexReport report = model.report;
            return new Result(
                    model.applications.stream()
                            .map(app -> new App(
                                    app.name, app.technology, app.packagingType, app.rootPath, app.componentIds.size()))
                            .toList(),
                    model.components.size(),
                    model.entrypoints.size(),
                    model.interfaces.size(),
                    model.runtimeFlows.size(),
                    model.deployments.size(),
                    IndexWorkspaceTool.warnings(model),
                    report.durationMillis,
                    report.stageMillis,
                    report.versions,
                    report.classpathEntries,
                    IndexWorkspaceTool.coverage(report));
        }

        private static Result of(GraphQuery graph, Map<String, Long> stageMillis, long durationMillis) {
            GraphQuery.SnapshotReport report = graph.report().orElseThrow();
            return new Result(
                    graph.allApplicationNodes().stream()
                            .map(app -> new App(
                                    app.name(),
                                    app.technology(),
                                    app.packagingType(),
                                    app.rootPath(),
                                    graph.componentIdsOwnedBy(app.id()).size()))
                            .toList(),
                    graph.countByLabel("Component"),
                    graph.countByLabel("Entrypoint"),
                    graph.countByLabel("Interface"),
                    graph.countByLabel("RuntimeFlow"),
                    graph.countByLabel("Deployment"),
                    report.diagnostics().stream()
                            .filter(found -> "warning".equals(found.severity()))
                            .map(found -> warning(found.message(), found.file()))
                            .toList(),
                    durationMillis,
                    stageMillis,
                    report.versions(),
                    report.classpathEntries(),
                    report.coverage().stream()
                            .map(covered -> GetIndexDiagnosticsTool.coverageRow(
                                    covered.module(),
                                    covered.language(),
                                    covered.languageVersion(),
                                    List.of(covered.discovered(), covered.parsed(), covered.failed()),
                                    covered.references()))
                            .toList());
        }
    }

    private static long millisSince(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    /** Explains a run without any usable result, which must not replace an earlier one. */
    private ToolResult failure(ArchitectureModel model) throws IOException {
        String workspaceId = ModelCache.workspaceId(model.workspacePath);
        StringBuilder text = new StringBuilder("Error indexing workspace: none of the sources gave a result.\n");
        warnings(model).forEach(text::append);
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

    private static String describe(Result result, ModelCache.Publication published) {
        StringBuilder sb = new StringBuilder();
        sb.append("Found ").append(result.apps().size()).append(" application(s), ");
        sb.append(result.components()).append(" component(s), ");
        sb.append(result.entrypoints()).append(" entrypoint(s), ");
        sb.append(result.interfaces()).append(" interface(s), ");
        sb.append(result.runtimeFlows()).append(" runtime flow(s)");
        if (result.deployments() > 0) {
            sb.append(", ").append(result.deployments()).append(" deployment(s)");
        }
        sb.append(".\n");
        result.warnings().forEach(sb::append);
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

        for (Result.App app : result.apps()) {
            sb.append("App: ")
                    .append(app.name())
                    .append(" [")
                    .append(app.technology())
                    .append(", ")
                    .append(app.packagingType())
                    .append("]\n");
            sb.append("  Root: ").append(app.rootPath()).append("\n");
            sb.append("  Components: ").append(app.components()).append("\n");
        }
        return sb.toString();
    }

    /** Renders each warning as a line. */
    private static List<String> warnings(ArchitectureModel model) {
        List<String> lines = new ArrayList<>();
        for (String warning : model.warnings) lines.add(warning(warning, null));
        // Failures of source files are summed up above, one line per module.
        for (IndexReport.Diagnostic found : model.report.diagnostics) {
            if ("warning".equals(found.severity())) lines.add(warning(found.message(), found.file()));
        }
        return lines;
    }

    private static String warning(String message, String file) {
        return "Warning: " + message + (file == null ? "" : " (" + file + ")") + "\n";
    }

    private static Map<String, Object> structured(
            Result result, ModelCache.Publication published, String startedAt, boolean reused) {
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("workspaceId", published.workspaceId());
        structured.put("appCount", result.apps().size());
        structured.put("componentCount", result.components());
        structured.put("entrypointCount", result.entrypoints());
        structured.put("status", status(published.attempt()));
        structured.put("reused", reused);
        structured.put("snapshotId", published.attempt().id());
        structured.put("activeSnapshotId", published.active().id());
        structured.put("activeStatus", status(published.active()));
        structured.put("activePredatesRequest", !published.attempt().equals(published.active()));
        structured.put("startedAt", startedAt);
        structured.put("durationMillis", result.durationMillis());
        structured.put("stageMillis", result.stageMillis());
        structured.put("versions", result.versions());
        structured.put("classpathEntries", result.classpathEntries());
        structured.put("coverage", result.coverage());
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
