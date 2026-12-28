package dev.dominikbreu.archlens.build;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The main class a build starts, and the Kotlin version it asks for. */
class MainClassTest {

    @TempDir
    Path root;

    @ParameterizedTest
    @ValueSource(
            strings = {
                "application {\n    mainClass.set(\"app.MainKt\")\n}",
                "application { mainClass = 'app.MainKt' }",
                "configure<JavaApplication> { mainClass = \"app.MainKt\" }",
                "application.mainClass.set(\"app.MainKt\")",
                "mainClassName = 'app.MainKt'",
                "springBoot {\n    mainClass = \"app.MainKt\"\n}",
                "compose.desktop {\n  application {\n    mainClass = \"app.MainKt\"\n    nativeDistributions { }\n  }\n}"
            })
    void gradleNamesTheApplicationsMainClass(String script) throws IOException {
        assertThat(gradle(script).mainClass()).isEqualTo("app.MainKt");
    }

    @Test
    void otherTasksAndDisabledSettingsDoNotCount() throws IOException {
        assertThat(gradle("""
                        val loadTest by tasks.registering(JavaExec::class) {
                            mainClass.set("load.RunnerKt")
                        }
                        // application { mainClass.set("old.MainKt") }
                        /* application { mainClass.set("older.MainKt") } */
                        val url = "https://example.org/{x"
                        compose.desktop {
                            application {
                                mainClass = "app.MainKt"
                            }
                        }
                        tasks.register<JavaExec>("soak") { mainClass = "load.SoakKt" }
                        """).mainClass()).isEqualTo("app.MainKt");
        assertThat(gradle("tasks.register<JavaExec>(\"load\") { mainClass.set(\"load.RunnerKt\") }")
                        .mainClass())
                .isNull();
    }

    @Test
    void severalApplicationsLeaveTheMainClassOpen() throws IOException {
        assertThat(gradle(
                                "application { mainClass = \"a.A\" }\ncompose.desktop { application { mainClass = \"b.B\" } }")
                        .mainClass())
                .isNull();
        assertThat(gradle("application { mainClass.set(providers.gradleProperty(\"main\")) }")
                        .mainClass())
                .isNull();
    }

    @Test
    void mavenNamesItInThePackagingPlugins() throws IOException {
        String plugin = """
                <plugin><artifactId>%s</artifactId><configuration><archive><manifest>
                <mainClass>%s</mainClass></manifest></archive></configuration></plugin>
                """;
        String property = "<properties><main>app.MainKt</main></properties>";
        assertThat(maven(property, plugin.formatted("maven-jar-plugin", "${main}"))
                        .mainClass())
                .isEqualTo("app.MainKt");
        assertThat(maven("", plugin.formatted("maven-jar-plugin", "${main}")).mainClass())
                .isNull();
        assertThat(maven("", plugin.formatted("exec-maven-plugin", "load.RunnerKt"))
                        .mainClass())
                .isNull();
        assertThat(maven(
                                "",
                                plugin.formatted("maven-jar-plugin", "a.A")
                                        + plugin.formatted("maven-shade-plugin", "b.B"))
                        .mainClass())
                .isNull();
        assertThat(maven("<properties><start-class>app.MainKt</start-class></properties>", "")
                        .mainClass())
                .isEqualTo("app.MainKt");
    }

    @Test
    void theKotlinVersionIsTheOneSetForTheLanguage() throws IOException {
        assertThat(gradle("kotlin { compilerOptions { languageVersion.set(KotlinVersion.KOTLIN_2_4) } }")
                        .kotlinVersion())
                .isEqualTo("2.4");
        assertThat(gradle("kotlinOptions { languageVersion = '1.9' }").kotlinVersion())
                .isEqualTo("1.9");
        assertThat(gradle("java { toolchain { languageVersion.set(JavaLanguageVersion.of(25)) } }")
                        .kotlinVersion())
                .isNull();
        assertThat(maven(
                                "<properties><kotlin.compiler.languageVersion>2.3</kotlin.compiler.languageVersion></properties>",
                                "")
                        .kotlinVersion())
                .isEqualTo("2.3");
        assertThat(maven("", """
                        <plugin><artifactId>kotlin-maven-plugin</artifactId>
                        <configuration><languageVersion>2.4</languageVersion></configuration></plugin>
                        """).kotlinVersion()).isEqualTo("2.4");
    }

    private BuildModule gradle(String script) throws IOException {
        Files.writeString(root.resolve("build.gradle.kts"), script);
        return new GradleBuildProjectDetector()
                .detect(root.toFile())
                .orElseThrow()
                .modules()
                .getFirst();
    }

    private BuildModule maven(String properties, String plugins) throws IOException {
        Files.writeString(
                root.resolve("pom.xml"),
                "<project><artifactId>a</artifactId>" + properties + "<build><plugins>" + plugins
                        + "</plugins></build></project>");
        return new MavenBuildProjectDetector()
                .detect(root.toFile())
                .orElseThrow()
                .modules()
                .getFirst();
    }
}
