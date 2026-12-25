package dev.dominikbreu.archlens.mcp.tools;

import dev.dominikbreu.archlens.cache.GraphQuery;
import dev.dominikbreu.archlens.cache.ModelCache;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** MCP tool that tells how complete the indexed graph is and why something may be missing. */
public class GetIndexDiagnosticsTool {
    private static final int DEFAULT_LIMIT = 200;
    private static final int MAX_LIMIT = 5000;

    private final ModelCache cache;

    /**
     * Creates the tool.
     *
     * @param cache model cache to query
     */
    public GetIndexDiagnosticsTool(ModelCache cache) {
        this.cache = cache;
    }

    /**
     * Reports status, coverage and diagnostics of the selected snapshot.
     *
     * @param args optional filters module, language, severity and category, and a limit for diagnostics
     * @return the report as text and structured data
     */
    public ToolResult execute(Map<String, Object> args) {
        try {
            GraphQuery graph = cache.graph();
            GraphQuery.SnapshotReport report = graph.report().orElse(null);
            if (report == null) return ToolResult.error("No workspace indexed yet. Call index_workspace first.");

            String module = ToolArgs.getString(args, "module");
            String language = ToolArgs.getString(args, "language");
            int limit = Math.clamp(ToolArgs.getInt(args, "limit", DEFAULT_LIMIT), 1, MAX_LIMIT);
            List<GraphQuery.Coverage> coverage = report.coverage().stream()
                    .filter(row -> module == null || module.equals(row.module()))
                    .filter(row -> language == null || language.equalsIgnoreCase(row.language()))
                    .toList();
            List<GraphQuery.Diagnostic> found = graph.diagnostics(
                    module, language, ToolArgs.getString(args, "severity"), ToolArgs.getString(args, "category"));
            List<GraphQuery.Diagnostic> shown = found.subList(0, Math.min(limit, found.size()));
            List<ModelCache.Snapshot> snapshots = graph.retainedSnapshots();
            ToolResult result = new ToolResult(
                    text(report, coverage, shown, found.size(), snapshots),
                    structured(report, coverage, shown, found.size(), snapshots));
            return shown.size() == found.size()
                    ? result
                    : result.asTruncated("Raise limit or filter to see the other diagnostics.");
        } catch (Exception e) {
            return ToolResult.error("Error reading index diagnostics: " + e.getMessage());
        }
    }

    private static String text(
            GraphQuery.SnapshotReport report,
            List<GraphQuery.Coverage> coverage,
            List<GraphQuery.Diagnostic> shown,
            int total,
            List<ModelCache.Snapshot> snapshots) {
        StringBuilder text = new StringBuilder("Snapshot ")
                .append(report.snapshotId())
                .append(" is ")
                .append(report.status())
                .append(". Indexed ")
                .append(report.startedAt())
                .append(" in ")
                .append(report.durationMillis())
                .append(" ms with ")
                .append(report.classpathEntries())
                .append(" classpath entries.\n");
        for (ModelCache.Snapshot other : snapshots) {
            if (other.id().equals(report.snapshotId())) continue;
            text.append("Also available: ")
                    .append(other.id())
                    .append(other.complete() ? " (complete)" : " (partial)")
                    .append("\n");
        }
        text.append("Versions: ").append(report.versions()).append("\n");
        text.append("Stages in ms: ").append(report.stageMillis()).append("\n\nCoverage:\n");
        for (GraphQuery.Coverage row : coverage) {
            text.append("- ")
                    .append(row.module())
                    .append(" [")
                    .append(row.language())
                    .append("]: ")
                    .append(row.parsed())
                    .append(" of ")
                    .append(row.discovered())
                    .append(" files");
            if (row.failed() > 0) text.append(", ").append(row.failed()).append(" with problems");
            if (!row.references().isEmpty()) text.append("; references ").append(row.references());
            text.append("\n");
        }
        text.append("\nDiagnostics (").append(total).append("):\n");
        for (GraphQuery.Diagnostic diagnostic : shown) {
            text.append("- ")
                    .append(diagnostic.severity())
                    .append(" [")
                    .append(diagnostic.category())
                    .append("] ")
                    .append(diagnostic.module() == null ? "" : diagnostic.module() + ": ")
                    .append(diagnostic.message());
            if (diagnostic.file() != null) {
                text.append(" (").append(diagnostic.file());
                if (diagnostic.line() > 0) text.append(":").append(diagnostic.line());
                text.append(")");
            }
            text.append("\n");
        }
        if (!report.limitations().isEmpty()) text.append("\nLimitations:\n");
        report.limitations()
                .forEach(limitation -> text.append("- ").append(limitation).append("\n"));
        return text.toString();
    }

    private static Map<String, Object> structured(
            GraphQuery.SnapshotReport report,
            List<GraphQuery.Coverage> coverage,
            List<GraphQuery.Diagnostic> shown,
            int total,
            List<ModelCache.Snapshot> snapshots) {
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("snapshotId", report.snapshotId());
        structured.put("status", report.status());
        structured.put("startedAt", report.startedAt());
        structured.put("durationMillis", report.durationMillis());
        structured.put("stageMillis", report.stageMillis());
        structured.put("versions", report.versions());
        structured.put("classpathEntries", report.classpathEntries());
        structured.put(
                "snapshots",
                snapshots.stream()
                        .map(other -> Map.of("id", other.id(), "status", other.complete() ? "complete" : "partial"))
                        .toList());
        structured.put(
                "coverage",
                coverage.stream()
                        .map(row -> coverageRow(
                                row.module(),
                                row.language(),
                                row.languageVersion(),
                                List.of(row.discovered(), row.parsed(), row.failed()),
                                row.references()))
                        .toList());
        List<Map<String, Object>> diagnostics = new ArrayList<>();
        for (GraphQuery.Diagnostic diagnostic : shown) {
            Map<String, Object> row = new LinkedHashMap<>();
            putIfKnown(row, "module", diagnostic.module());
            putIfKnown(row, "language", diagnostic.language());
            row.put("severity", diagnostic.severity());
            row.put("category", diagnostic.category());
            row.put("message", diagnostic.message());
            putIfKnown(row, "file", diagnostic.file());
            if (diagnostic.line() > 0) row.put("line", diagnostic.line());
            diagnostics.add(row);
        }
        structured.put("diagnostics", diagnostics);
        structured.put("diagnosticCount", total);
        structured.put("limitations", report.limitations());
        structured.values().removeIf(java.util.Objects::isNull);
        return structured;
    }

    /**
     * Shapes coverage the same way for every tool that reports it.
     *
     * @param module module name
     * @param language language in lower case
     * @param languageVersion declared version, or {@code null}
     * @param files discovered, parsed and failed files
     * @param references counts by outcome, empty if not counted
     * @return the structured row
     */
    static Map<String, Object> coverageRow(
            String module,
            String language,
            String languageVersion,
            List<Integer> files,
            Map<String, ? extends Object> references) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("module", module);
        row.put("language", language);
        putIfKnown(row, "languageVersion", languageVersion);
        row.put("discoveredFiles", files.get(0));
        row.put("parsedFiles", files.get(1));
        row.put("failedFiles", files.get(2));
        if (!references.isEmpty()) row.put("references", references);
        return row;
    }

    private static void putIfKnown(Map<String, Object> row, String key, String value) {
        if (value != null) row.put(key, value);
    }
}
