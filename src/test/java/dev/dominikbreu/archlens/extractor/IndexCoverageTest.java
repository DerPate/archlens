package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.dominikbreu.archlens.merger.DeploymentMerger;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.IndexReport;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** What a run says about its input when some of it is damaged. */
class IndexCoverageTest {

    @TempDir
    Path workspace;

    @Test
    void currentJavaSyntaxAndMissingLibrariesDoNotMakeARunPartial() throws IOException {
        module("shop");
        source("shop", "Modern.java", """
                package app;
                import module java.base;
                import org.missing.Library;
                public class Modern extends Library {
                    sealed interface Shape permits Dot {}
                    record Dot(int x) implements Shape {}
                    int size(Shape shape) {
                        try {
                            return switch (shape) { case Dot(int _) -> unknown.call(); };
                        } catch (RuntimeException _) {
                            return 0;
                        }
                    }
                }
                """);

        IndexReport report = extract().report;

        assertThat(report.coverage).containsExactly(new IndexReport.Coverage("shop", "java", null, 1, 1, 0, null));
        assertThat(report.status(true)).isEqualTo(IndexReport.Status.COMPLETE);
        assertThat(report.versions.get("spoon")).matches("\\d+\\..*");
        assertThat(report.limitations).isNotEmpty();
    }

    @Test
    void aMalformedFileIsNamedAndTheRestIsKept() throws IOException {
        module("shop");
        module("orders");
        source("shop", "Broken.java", "package app;\npublic class Broken { void a() { int x = ; } void b( {} \n");
        source("shop", "Trash.java", "this is not Java {{{ ((");
        source("shop", "Empty.java", "");
        source("shop", "Fine.java", "package app; public class Fine { void go() {} }");
        source("orders", "Order.java", "package orders; public class Order { void go() {} }");

        ArchitectureModel model = extract();

        assertThat(model.components).extracting(component -> component.name).contains("Fine", "Order");
        assertThat(model.report.coverage)
                .containsExactlyInAnyOrder(
                        new IndexReport.Coverage("shop", "java", null, 4, 2, 2, null),
                        new IndexReport.Coverage("orders", "java", null, 1, 1, 0, null));
        assertThat(model.report.status(true)).isEqualTo(IndexReport.Status.PARTIAL);
        assertThat(model.report.diagnostics).hasSize(2).allSatisfy(found -> {
            assertThat(found.module()).isEqualTo("shop");
            assertThat(found.severity()).isEqualTo("error");
            assertThat(found.category()).isEqualTo("syntax");
        });
        assertThat(model.report.diagnostics)
                .extracting(IndexReport.Diagnostic::file, IndexReport.Diagnostic::line)
                .contains(org.assertj.core.groups.Tuple.tuple("src/main/java/app/Broken.java", 2));
    }

    @Test
    void aModuleLeftOutForItsNameAndADamagedDeploymentFileAreReported() throws IOException {
        module("shop");
        source("shop", "Fine.java", "package app; public class Fine {}");
        Path twin = workspace.resolve("twin/shop");
        Files.createDirectories(twin.resolve("src/main/java/app"));
        Files.writeString(twin.resolve("pom.xml"), pom("shop"));
        Files.writeString(twin.resolve("src/main/java/app/Lost.java"), "package app; class Lost {}");
        Files.writeString(workspace.resolve("shop/docker-compose.yml"), "services: {db: {password: hunter2\n  -");
        List<String> roots = List.of(workspace.resolve("shop").toString(), twin.toString());

        ArchitectureModel model = new ArchitectureExtractor().extract(roots);
        new DeploymentMerger().merge(roots, model);

        assertThat(model.report.diagnostics)
                .extracting(IndexReport.Diagnostic::category)
                .containsExactlyInAnyOrder("excluded-module", "deployment-file");
        assertThat(model.report.diagnostics).noneMatch(found -> found.message().contains("hunter2"));
        assertThat(model.report.status(true)).isEqualTo(IndexReport.Status.COMPLETE);
    }

    @ParameterizedTest
    @EnumSource(
            value = IndexRun.Stage.class,
            names = {"CHANGES", "DEPLOYMENT", "GRAPH", "STORAGE"},
            mode = EnumSource.Mode.EXCLUDE)
    void aRunCanBeCancelledInEachStage(IndexRun.Stage end) throws IOException {
        module("shop");
        source("shop", "Fine.java", "package app; public class Fine {}");
        List<IndexRun> self = new ArrayList<>();
        List<Double> seen = new ArrayList<>();
        IndexRun run = new IndexRun((done, _, _) -> {
            seen.add(done);
            if (done >= end.ordinal()) self.getFirst().cancel();
        });
        self.add(run);

        if (end == IndexRun.Stage.RUNTIME) {
            // The extractor's last stage has no check after it; the caller's next stage has.
            extract(run);
            assertThatThrownBy(() -> run.enter(IndexRun.Stage.DEPLOYMENT)).isInstanceOf(CancellationException.class);
        } else {
            assertThatThrownBy(() -> extract(run)).isInstanceOf(CancellationException.class);
        }

        assertThat(seen).isSorted();
        assertThat(seen.getLast()).isGreaterThanOrEqualTo(end.ordinal()).isLessThan(end.ordinal() + 1.0);
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void cancellingWakesARunThatWaitsAndLeavesNoInterruptBehind() {
        IndexRun run = new IndexRun();
        Thread.ofVirtual().start(run::cancel);

        assertThatThrownBy(() -> run.interruptibly(() -> {
                    try {
                        Thread.sleep(60_000);
                        return "slept";
                    } catch (InterruptedException _) {
                        Thread.currentThread().interrupt();
                        throw new CancellationException();
                    }
                }))
                .isInstanceOf(CancellationException.class);

        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        assertThat(run.isCancelled()).isTrue();
    }

    @Test
    void aResultThatIsBeingActivatedCannotBeCancelled() {
        IndexRun run = new IndexRun();
        run.commit();
        run.cancel();
        assertThat(run.isCancelled()).isFalse();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private ArchitectureModel extract() {
        return extract(new IndexRun());
    }

    private ArchitectureModel extract(IndexRun run) {
        try (var modules = Files.list(workspace)) {
            return new ArchitectureExtractor()
                    .extract(modules.map(Path::toString).sorted().toList(), List.of(), run);
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void module(String name) throws IOException {
        Files.createDirectories(workspace.resolve(name).resolve("src/main/java/app"));
        Files.writeString(workspace.resolve(name).resolve("pom.xml"), pom(name));
    }

    private static String pom(String name) {
        return "<project><modelVersion>4.0.0</modelVersion><groupId>g</groupId><artifactId>" + name
                + "</artifactId><version>1</version></project>";
    }

    private void source(String module, String file, String content) throws IOException {
        Files.writeString(
                workspace.resolve(module).resolve("src/main/java/app").resolve(file), content, StandardCharsets.UTF_8);
    }
}
