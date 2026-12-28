package dev.dominikbreu.archlens.build;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.io.ReadBoundary;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which files of a project are production inputs, and to which module and language they belong. */
class ProductionSourceDiscoveryTest {

    private static final String POM = """
            <project><modelVersion>4.0.0</modelVersion><groupId>g</groupId><artifactId>a</artifactId>
            <version>1</version>%s</project>
            """;

    @TempDir
    Path tempDir;

    private Path project;

    @BeforeEach
    void createProject() throws IOException {
        project = Files.createDirectory(tempDir.resolve("project"));
    }

    @Test
    void mavenKotlinModuleListsOnlyProductionKotlin() throws Exception {
        write("pom.xml", POM.formatted(""));
        write("src/main/kotlin/p/Main.kt");
        write("src/test/kotlin/p/MainTest.kt");
        write("target/generated-sources/kapt/p/Generated.kt");
        write("release.main.kts");

        BuildModule module = onlyModule();

        assertThat(kotlin(module)).containsExactly("src/main/kotlin/p/Main.kt");
        assertThat(java(module)).isEmpty();
        assertThat(module.sourceRoots()).containsExactly(file("src/main/kotlin"));
    }

    @Test
    void mixedRootsAreListedByExtensionNotByDirectory() throws Exception {
        write("pom.xml", POM.formatted(""));
        write("src/main/java/p/A.java");
        write("src/main/java/p/InJavaRoot.kt");
        write("src/main/kotlin/p/B.kt");
        write("src/main/kotlin/p/InKotlinRoot.java");
        write("src/main/kotlin/p/script.kts");
        write("src/main/kotlin/p/notes.txt");

        BuildModule module = onlyModule();

        assertThat(java(module)).containsExactly("src/main/java/p/A.java", "src/main/kotlin/p/InKotlinRoot.java");
        assertThat(kotlin(module)).containsExactly("src/main/java/p/InJavaRoot.kt", "src/main/kotlin/p/B.kt");
        assertThat(module.sourceRoots()).containsExactly(file("src/main/java"), file("src/main/kotlin"));
    }

    @Test
    void gradleKotlinDslResolvesPluginAliasesFromTheVersionCatalog() throws Exception {
        write("settings.gradle.kts", "rootProject.name = \"app\"\n");
        write("gradle/libs.versions.toml", """
                [versions]
                kotlin = "2.4.21"

                [plugins]
                kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
                spring_boot = "org.springframework.boot:4.0.0" # shorthand
                unused = { id = "com.example.unused", version = "1" }

                [libraries]
                other = { module = "com.example:other", version = "1" }
                """);
        write("build.gradle.kts", """
                plugins {
                    alias(libs.plugins.kotlin.jvm)
                    alias(libs.plugins.spring.boot) apply false
                }
                """);
        write("src/main/kotlin/p/Main.kt");
        write("src/loadtest/kotlin/p/Load.kt");

        BuildModule module = onlyModule();

        assertThat(module.plugins()).containsExactly("org.jetbrains.kotlin.jvm");
        assertThat(module.packagingType()).isEqualTo("jar");
        assertThat(kotlin(module)).containsExactly("src/main/kotlin/p/Main.kt");
    }

    @Test
    void gradleModulesResolveAliasesFromTheRootCatalog() throws Exception {
        write("settings.gradle.kts", "include(\":app\", \":lib\")\n");
        write(
                "gradle/libs.versions.toml",
                "[plugins]\nboot = { id = \"org.springframework.boot\", version = \"4\" }\n");
        write(
                "app/build.gradle.kts",
                "plugins {\n    kotlin(\"jvm\")\n    alias(libs.plugins.boot)\n}\n"
                        + "dependencies {\n    testImplementation(kotlin(\"test\"))\n}\n");
        write("app/src/main/kotlin/p/App.kt");
        write("lib/build.gradle.kts", "plugins {\n    java\n}\n");
        write("lib/src/main/java/p/Lib.java");

        List<BuildModule> modules = detect().modules();

        assertThat(modules).extracting(BuildModule::name).containsExactly("app", "lib");
        assertThat(modules.getFirst().plugins())
                .containsExactlyInAnyOrder("org.jetbrains.kotlin.jvm", "org.springframework.boot");
        assertThat(kotlin(modules.getFirst())).containsExactly("app/src/main/kotlin/p/App.kt");
        assertThat(java(modules.getLast())).containsExactly("lib/src/main/java/p/Lib.java");
        assertThat(kotlin(modules.getLast())).isEmpty();
    }

    @Test
    void standaloneTreesExcludeTestsBuildOutputAndScripts() throws Exception {
        write("Main.kt");
        write("code/p/A.java");
        write("code/p/build/Builder.java");
        write("code/p/test/Probe.kt");
        write("test/p/ATest.java");
        write("tests/p/BTest.kt");
        write("src/integrationTest/kotlin/p/C.kt");
        write("src/loadtest/kotlin/p/D.kt");
        write("src/loadtestTest/kotlin/p/E.kt");
        write("src/testFixtures/java/p/F.java");
        write("build/generated/p/G.java");
        write("out/p/H.kt");
        write(".cache/p/I.kt");
        write("setup.kts");

        BuildModule module = onlyModule();

        assertThat(java(module)).containsExactly("code/p/A.java", "code/p/build/Builder.java");
        assertThat(kotlin(module)).containsExactly("Main.kt", "code/p/test/Probe.kt");
    }

    @Test
    void unconventionalMavenLayoutFallsBackToTheModuleWithoutNestedBuildOutput() throws Exception {
        write("pom.xml", POM.formatted(""));
        write("sources/p/A.java");
        write("nested/build.gradle");
        write("nested/sources/p/B.java");
        write("nested/build/generated/p/C.java");

        assertThat(java(onlyModule())).containsExactly("nested/sources/p/B.java", "sources/p/A.java");
    }

    @Test
    void aFallbackModuleLeavesTheFilesOfOtherModulesToThem() throws Exception {
        write("settings.gradle", "include 'a', 'a:b'\n");
        write("a/sources/p/A.java");
        write("a/b/sources/p/B.java");

        List<BuildModule> modules = detect().modules();

        assertThat(modules).hasSize(2);
        assertThat(java(modules.getFirst())).containsExactly("a/sources/p/A.java");
        assertThat(java(modules.getLast())).containsExactly("a/b/sources/p/B.java");
    }

    @Test
    void emptyModulesHaveNoSources() throws Exception {
        write("pom.xml", POM.formatted(""));
        write("src/test/java/p/OnlyATest.java");

        BuildModule module = onlyModule();

        assertThat(java(module)).isEmpty();
        assertThat(kotlin(module)).isEmpty();
    }

    @Test
    void linkedFilesAreListedOnceAndOnlyInsideTheProject() throws Exception {
        write("pom.xml", POM.formatted(""));
        write("src/main/kotlin/p/Real.kt");
        Path outside = Files.writeString(tempDir.resolve("Outside.kt"), "");
        Files.createSymbolicLink(
                project.resolve("src/main/kotlin/p/Alias.kt"), project.resolve("src/main/kotlin/p/Real.kt"));
        Files.createSymbolicLink(project.resolve("src/main/kotlin/p/Outside.kt"), outside);
        Path directory = Files.createDirectory(tempDir.resolve("elsewhere"));
        Files.writeString(directory.resolve("OutsideDirectory.kt"), "");
        Files.createSymbolicLink(project.resolve("src/main/kotlin/linked"), directory);
        Files.createSymbolicLink(project.resolve("src/main/kotlin/p/again"), project.resolve("src/main/kotlin/p"));

        BuildModule module = ReadBoundary.within(List.of(project.toString()), this::onlyModule);

        assertThat(kotlin(module)).singleElement().asString().endsWith(".kt").doesNotContain("Outside");
    }

    private BuildProject detect() {
        return new BuildMetadataService().detect(project.toFile());
    }

    private BuildModule onlyModule() {
        List<BuildModule> modules = detect().modules();
        assertThat(modules).hasSize(1);
        return modules.getFirst();
    }

    private List<String> java(BuildModule module) {
        return relative(module.javaSources());
    }

    private List<String> kotlin(BuildModule module) {
        return relative(module.kotlinSources());
    }

    private List<String> relative(List<File> files) {
        return files.stream()
                .map(file -> project.relativize(file.toPath()).toString())
                .toList();
    }

    private File file(String name) {
        return project.resolve(name).toFile();
    }

    private void write(String name) throws IOException {
        write(name, "");
    }

    private void write(String name, String content) throws IOException {
        Path file = project.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
