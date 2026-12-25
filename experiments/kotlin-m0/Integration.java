import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.extractor.ArchitectureExtractor;
import dev.dominikbreu.archlens.mcp.tools.IndexWorkspaceTool;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.CallEdge;
import dev.dominikbreu.archlens.model.Component;
import dev.dominikbreu.archlens.model.ComponentType;
import dev.dominikbreu.archlens.model.SourceInfo;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

// Fixture-only adapter. Compile against the combined artifact, outside production sources.
final class Integration extends ArchitectureExtractor {
    static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]).toAbsolutePath();
        var tool = new IndexWorkspaceTool(new Integration(), new ModelCache());
        var result = tool.execute(Map.of("paths", List.of(root.toString())));
        if (result.error()) throw new AssertionError(result.text());
        var graph = new ModelCache().graph();
        var edges = graph.findEdges("CALLS", Map.of(), 10);
        if (edges.size() != 1) throw new AssertionError(edges);
        var edge = edges.getFirst();
        if (!edge.fromId().value().equals("demo.Calls.kt")
                || !edge.toId().value().equals("demo.Transport")
                || !"runProbe".equals(edge.properties().get("fromMethod"))
                || !"send".equals(edge.properties().get("toMethod"))
                || !"9".equals(String.valueOf(edge.properties().get("sourceLine")))) {
            throw new AssertionError(edge);
        }
        System.out.println("Reloaded " + edge);
    }

    /**
     * Adds the controlled fixture's Kotlin facts before the normal indexing tool projects the graph.
     *
     * @param paths single mixed fixture root
     * @return the enriched extraction model
     */
    @Override
    public ArchitectureModel extract(List<String> paths) {
        var model = super.extract(paths);
        try {
            merge(model, worker(Path.of(paths.getFirst())));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
        return model;
    }

    private static void merge(ArchitectureModel model, List<String> facts) {
        String source = null;
        if (model.applications.size() != 1) throw new AssertionError("Expected one module");
        var app = model.applications.getFirst();
        for (String line : facts) {
            var fields = line.split("\t");
            if (fields.length == 3 && fields[0].equals("FILE")) {
                var file = new Component();
                file.id = ComponentId.of(fields[1]);
                file.qualifiedName = fields[1];
                source = fields[2];
                file.name = Path.of(source).getFileName().toString();
                file.source = new SourceInfo(source, 1, "psi", 1);
                file.module = app.id;
                file.type = ComponentType.UNKNOWN;
                file.technology = "kotlin";
                model.components.add(file);
                app.componentIds.add(file.id);
            } else if (fields.length == 6 && fields[0].equals("CALL")) {
                var target = ComponentId.of(fields[3]);
                if (!app.componentIds.contains(target)) continue;
                var call = new CallEdge();
                call.fromComponentId = ComponentId.of(fields[1]);
                call.fromMethod = fields[2];
                call.toComponentId = target;
                call.toMethod = fields[4];
                call.callKind = "direct";
                call.source = new SourceInfo(source, Integer.parseInt(fields[5]), "analysis-api", 1);
                model.callEdges.add(call);
            } else {
                throw new IllegalStateException("Unexpected worker output " + line);
            }
        }
    }

    private static List<String> worker(Path root) throws java.io.IOException, InterruptedException {
        Path output = Files.createTempFile("kotlin-facts", ".txt");
        Path jar = Files.createTempFile("kotlin-worker", ".jar");
        try (var nested = Integration.class.getResourceAsStream("/worker/kotlin-m0.jar")) {
            Files.copy(nested, jar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Xmx512m", "-cp", jar.toString(), "Probe", "--worker", root.toString())
                    .redirectError(ProcessBuilder.Redirect.INHERIT)
                    .redirectOutput(output.toFile()).start();
            try {
                if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
                    throw new IllegalStateException("Worker failed or timed out");
                }
                return Files.readAllLines(output);
            } finally {
                if (process.isAlive()) process.destroyForcibly().waitFor();
            }
        } finally {
            Files.deleteIfExists(jar);
            Files.deleteIfExists(output);
        }
    }
}
