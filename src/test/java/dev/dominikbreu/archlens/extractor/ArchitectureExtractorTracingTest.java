package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.tracing.StdoutSpanExporter;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArchitectureExtractorTracingTest extends ExtractorTestBase {

    @AfterEach
    void resetGlobalTracing() {
        GlobalOpenTelemetry.resetForTest();
    }

    @Test
    void reusesPassOneModelAndEmitsDetailedPassTwoSpans() {
        String spans = spansOf(projectPath("plain-java-sample"));

        assertThat(spans)
                .contains("ctmodel.build")
                .contains("phase=pass1-scan")
                .doesNotContain("phase=pass2-callgraph")
                .contains("pass2-enrichment")
                .contains("dependency.extract")
                .contains("objectflow.build")
                .contains("sourcefacts.build")
                .contains("sourcefacts.members")
                .contains("sourcefacts.inheritance");
        assertThat(spans.split("ctmodel\\.build", -1).length - 1).isEqualTo(1);
    }

    @Test
    void buildsNoSpoonModelForAKotlinModuleInEitherPass(@TempDir Path project) throws Exception {
        Files.writeString(project.resolve("build.gradle.kts"), "plugins { kotlin(\"jvm\") }\n");
        Path source =
                Files.createDirectories(project.resolve("src/main/kotlin")).resolve("Main.kt");
        Files.writeString(source, "fun main() {}\n");

        assertThat(spansOf(project.toString())).contains("pass2-enrichment").doesNotContain("ctmodel.build");
    }

    /** Extracts a project and returns the spans it emitted. */
    private static String spansOf(String project) {
        PrintStream originalOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try (PrintStream redirected = new PrintStream(captured)) {
            System.setOut(redirected);
            GlobalOpenTelemetry.resetForTest();
            SdkTracerProvider provider = SdkTracerProvider.builder()
                    .addSpanProcessor(SimpleSpanProcessor.create(new StdoutSpanExporter()))
                    .build();
            GlobalOpenTelemetry.set(
                    OpenTelemetrySdk.builder().setTracerProvider(provider).build());

            new ArchitectureExtractor().extract(List.of(project));

            provider.forceFlush();
        } finally {
            System.setOut(originalOut);
        }

        return captured.toString();
    }
}
