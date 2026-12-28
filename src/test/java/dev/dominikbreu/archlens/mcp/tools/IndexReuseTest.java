package dev.dominikbreu.archlens.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;

import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.extractor.ArchitectureExtractor;
import dev.dominikbreu.archlens.extractor.IndexRun;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests when indexing again keeps the last result, and above all when it must not. */
class IndexReuseTest {
    private static final String POM = "<project><modelVersion>4.0.0</modelVersion><groupId>g</groupId>"
            + "<artifactId>shop</artifactId><version>1</version>%s</project>";
    private static final String SERVICE = "src/main/java/app/Service.java";

    @TempDir
    Path directory;

    private Path project;
    private Path library;
    private ModelCache cache;
    private int runs;
    /** Happens while the project is indexed. */
    private Change meanwhile = _ -> {};

    /** Something done to the files of a project. */
    @FunctionalInterface
    interface Change {
        void apply(Path project) throws IOException;
    }

    @BeforeEach
    void createProject() throws IOException {
        project = directory.resolve("work/shop");
        library = write(directory, "lib/classes/Lib.class", "one").getParent();
        cache = new ModelCache(directory.resolve("cache").toString());
        write(project, "pom.xml", POM.formatted(""));
        write(project, SERVICE, "package app; public class Service {}");
        write(project, "src/main/java/app/build/Step.java", "package app.build; public class Step {}");
        write(project, "src/main/resources/application.properties", "a.b=1");
        write(project, "target/Old.java", "class Old {}");
        write(project, "src/main/webui/app.js", "x");
        write(project, ".git/HEAD", "main");
    }

    @Test
    void anUnchangedProjectIsNotIndexedAgain() throws Exception {
        Map<?, ?> first = index();

        Map<?, ?> second = index();

        assertThat(runs).isEqualTo(1);
        assertThat(second.get("reused")).isEqualTo(true);
        assertThat(first.get("reused")).isEqualTo(false);
        for (String same : List.of(
                "workspaceId",
                "snapshotId",
                "activeSnapshotId",
                "status",
                "activeStatus",
                "appCount",
                "componentCount",
                "entrypointCount",
                "coverage",
                "versions",
                "classpathEntries")) {
            assertThat(second.get(same)).as(same).isEqualTo(first.get(same));
        }
        assertThat(cache.graph().findNodes("Component", "Service", Map.of(), 10))
                .hasSize(1);
    }

    @Test
    void theAnswerTellsThatNothingWasIndexed() {
        String first = call(Map.of()).text();

        String second = call(Map.of()).text();

        assertThat(second).contains("unchanged").contains("force");
        assertThat(second).endsWith(first.substring(first.indexOf("Found ")));
    }

    @Test
    void anotherServerUsesTheResultToo() throws Exception {
        index();
        cache = new ModelCache(directory.resolve("cache").toString());

        index();

        assertThat(runs).isEqualTo(1);
        assertThat(cache.graph().findNodes("Component", "Service", Map.of(), 10))
                .hasSize(1);
    }

    @Test
    void queriesReturnToTheWorkspaceThatWasIndexedLast() throws Exception {
        Path other = directory.resolve("work/other");
        write(other, "src/main/java/app/Other.java", "package app; public class Other {}");
        Object shop = index().get("workspaceId");
        call(Map.of("paths", List.of(other.toString())));

        index();

        assertThat(runs).isEqualTo(2);
        assertThat(cache.graph().findNodes("Component", "Service", Map.of(), 10))
                .hasSize(1);
        ModelCache restarted = new ModelCache(directory.resolve("cache").toString());
        assertThat(restarted.graph().findNodes("Component", "Service", Map.of(), 10))
                .hasSize(1);
        assertThat(index().get("workspaceId")).isEqualTo(shop);
    }

    @Test
    void indexingCanBeForced() {
        Map<?, ?> first = index();

        Map<?, ?> second = structured(call(Map.of("force", true)));

        assertThat(runs).isEqualTo(2);
        assertThat(second.get("snapshotId")).isNotEqualTo(first.get("snapshotId"));
    }

    static Stream<Named<Change>> changes() {
        return Stream.of(
                named("source edited, with size and time as before", project -> {
                    Path source = project.resolve(SERVICE);
                    FileTime time = Files.getLastModifiedTime(source);
                    Files.writeString(source, "package app; public class Servant {}");
                    Files.setLastModifiedTime(source, time);
                }),
                named("source added", project -> write(project, "src/main/java/app/New.java", "class New {}")),
                named("source deleted", project -> Files.delete(project.resolve(SERVICE))),
                named(
                        "source renamed",
                        project -> Files.move(
                                project.resolve(SERVICE), project.resolve("src/main/java/app/Renamed.java"))),
                named(
                        "source in a package named like build output",
                        project -> write(project, "src/main/java/app/build/Step.java", "class Stop {}")),
                named(
                        "source in a hidden package",
                        project -> write(project, "src/main/java/.gen/G.java", "class G {}")),
                named("Kotlin source added", project -> write(project, "src/main/kotlin/app/K.kt", "class K")),
                named("Maven build", project -> write(project, "pom.xml", POM.formatted("<packaging>war</packaging>"))),
                named("Gradle build added", project -> write(project, "settings.gradle.kts", "include(\"a\")")),
                named("version catalog", project -> write(project, "gradle/libs.versions.toml", "[versions]")),
                named("configuration", project -> write(project, "src/main/resources/application.properties", "a.b=2")),
                named(
                        "descriptor",
                        project -> write(project, "conf/META-INF/persistence.xml", "<persistence></persistence>")),
                named("Compose file", project -> write(project, "docker-compose.yml", "services: {}")),
                named("inventory without extension", project -> write(project, "ansible/hosts", "[web]\none")),
                named("Git checkout around the project", project -> {
                    Files.move(project.resolve(".git"), project.getParent().resolve(".git"));
                }));
    }

    @ParameterizedTest
    @MethodSource("changes")
    void aChangedInputIsIndexed(Change change) throws Exception {
        index();
        index();
        assertThat(runs).as("unchanged").isEqualTo(1);

        change.apply(project);
        index();

        assertThat(runs).as("changed").isEqualTo(2);
        index();
        assertThat(runs).as("unchanged again").isEqualTo(2);
    }

    static Stream<Named<Change>> irrelevantChanges() {
        return Stream.of(
                named("build output", project -> write(project, "target/classes/New.java", "class New {}")),
                named("Git data", project -> write(project, ".git/index", "x")),
                named("tool state", project -> write(project, ".idea/workspace.xml", "<x/>")),
                named("packages of a web client", project -> write(project, "src/main/webui/node_modules/a/a.js", "x")),
                named(
                        "time stamp",
                        project -> Files.setLastModifiedTime(
                                project.resolve(SERVICE), FileTime.from(Instant.parse("2020-01-01T00:00:00Z")))));
    }

    @ParameterizedTest
    @MethodSource("irrelevantChanges")
    void whatIndexingNeverReadsDoesNotMatter(Change change) throws Exception {
        index();
        change.apply(project);

        index();

        assertThat(runs).isEqualTo(1);
    }

    @Test
    void otherLibrariesAreIndexed() throws Exception {
        Map<String, Object> withLibrary = Map.of("classpath", List.of(library.toString()));
        call(withLibrary);
        call(withLibrary);
        assertThat(runs).as("unchanged").isEqualTo(1);

        write(library, "Lib.class", "two");
        call(withLibrary);
        assertThat(runs).as("changed library").isEqualTo(2);

        index();
        assertThat(runs).as("no library").isEqualTo(3);
    }

    @Test
    void anotherVersionOfArchLensIndexes() {
        index();

        tool("2").execute(arguments(Map.of()));

        assertThat(runs).isEqualTo(2);
    }

    @Test
    void aPartialResultIsNotReused() throws Exception {
        write(project, SERVICE, "package app; public class Service {");

        assertThat(index().get("status")).isEqualTo("partial");
        index();

        assertThat(runs).isEqualTo(2);
    }

    @Test
    void undoingABrokenEditReturnsToTheCompleteResult() throws Exception {
        Object complete = index().get("snapshotId");
        String source = Files.readString(project.resolve(SERVICE));
        write(project, SERVICE, "package app; public class Service {");
        index();
        write(project, SERVICE, source);

        assertThat(index().get("snapshotId")).isEqualTo(complete);
        assertThat(runs).isEqualTo(2);
    }

    @Test
    void aChangeDuringTheRunIsIndexedNextTime() throws Exception {
        meanwhile = files -> write(files, SERVICE, "package app; public class Other {}");
        index();
        meanwhile = _ -> {};

        index();

        assertThat(runs).isEqualTo(2);
        assertThat(cache.graph().findNodes("Component", "Other", Map.of(), 10)).hasSize(1);
    }

    @Test
    void aResultIsNotReusedIfItsInputChangedMeanwhile() throws Exception {
        String source = Files.readString(project.resolve(SERVICE));
        meanwhile = files -> write(files, SERVICE, "package app; public class Other {}");
        index();
        meanwhile = _ -> {};
        // Back to what the run saw at first, though maybe not when it read this file.
        write(project, SERVICE, source);

        index();

        assertThat(runs).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aLostGraphIsIndexedAgain(boolean restarted) throws Exception {
        index();
        try (Stream<Path> files = Files.walk(directory.resolve("cache"))) {
            for (Path graph :
                    files.filter(file -> file.toString().endsWith(".graphson")).toList()) Files.delete(graph);
        }
        if (restarted) cache = new ModelCache(directory.resolve("cache").toString());

        index();

        assertThat(runs).isEqualTo(2);
        assertThat(cache.graph().findNodes("Component", "Service", Map.of(), 10))
                .hasSize(1);
    }

    static Stream<Named<Change>> layoutsReachingFurther() {
        return Stream.of(
                named("module beside the project", project -> {
                    module(project, "../side");
                    write(project, "../side/pom.xml", POM.formatted(""));
                }),
                named("missing module beside the project", project -> module(project, "../later")),
                named("module below build output", project -> {
                    module(project, "target/made");
                    write(project, "target/made/pom.xml", POM.formatted(""));
                }),
                named("missing Gradle module beside the project", project -> {
                    Files.delete(project.resolve("pom.xml"));
                    write(project, "settings.gradle", "include '../later'");
                }),
                named("linked source beside the project", project -> {
                    Path target = write(project, "../side/Side.java", "package app; class Side {}");
                    Files.createSymbolicLink(project.resolve("src/main/java/app/Side.java"), target.toRealPath());
                }));
    }

    @ParameterizedTest
    @MethodSource("layoutsReachingFurther")
    void aProjectReachingBeyondWhatIsComparedIsAlwaysIndexed(Change layout) throws Exception {
        index();
        index();
        assertThat(runs).as("before").isEqualTo(1);
        write(project.getParent(), ".git/HEAD", "main");
        layout.apply(project);

        index();
        index();

        assertThat(runs).isEqualTo(3);
    }

    @Test
    void aMissingProjectIsReportedAsBefore() {
        ToolResult result = tool("1")
                .execute(Map.of("paths", List.of(directory.resolve("gone").toString())));

        assertThat(runs).isEqualTo(1);
        assertThat(result.error()).isTrue();
    }

    private static void module(Path project, String name) throws IOException {
        write(project, "pom.xml", POM.formatted("<modules><module>" + name + "</module></modules>"));
    }

    private Map<?, ?> index() {
        return structured(call(Map.of()));
    }

    private ToolResult call(Map<String, Object> more) {
        return tool("1").execute(arguments(more));
    }

    private Map<String, Object> arguments(Map<String, Object> more) {
        Map<String, Object> arguments = new HashMap<>(Map.of("paths", List.of(project.toString())));
        arguments.putAll(more);
        return arguments;
    }

    private static Map<?, ?> structured(ToolResult result) {
        assertThat(result.structured()).as(result.text()).isNotNull();
        return (Map<?, ?>) result.structured();
    }

    private IndexWorkspaceTool tool(String version) {
        ArchitectureExtractor counting = new ArchitectureExtractor() {
            /**
             * Counts the run and lets something happen during it.
             *
             * @param paths project roots
             * @param classpath libraries
             * @param run the run
             * @return the model
             */
            @Override
            public ArchitectureModel extract(List<String> paths, List<String> classpath, IndexRun run) {
                runs++;
                ArchitectureModel model = super.extract(paths, classpath, run);
                try {
                    meanwhile.apply(project);
                } catch (IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
                return model;
            }
        };
        return new IndexWorkspaceTool(counting, cache, version);
    }

    private static Path write(Path root, String name, String content) throws IOException {
        Path file = root.resolve(name).normalize();
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content);
    }
}
