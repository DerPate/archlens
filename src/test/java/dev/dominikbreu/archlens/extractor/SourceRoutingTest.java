package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.build.BuildMetadataService;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.scanner.SpoonScanner;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which modules reach the Java frontend. */
class SourceRoutingTest {

    private static final String POM = """
            <project><modelVersion>4.0.0</modelVersion><groupId>g</groupId><artifactId>a</artifactId>
            <version>1</version>%s</project>
            """;

    @TempDir
    Path project;

    @Test
    void aKotlinModuleIsRegisteredWithItsResourcesButNeverEntersSpoon() throws Exception {
        write("pom.xml", POM.formatted("<modules><module>k</module><module>j</module></modules>"));
        write("k/pom.xml", POM.formatted(""));
        write("k/src/main/kotlin/p/Main.kt", "package p\nfun main() {}\n");
        write("k/src/main/resources/application.properties", "service.url=http://example\n");
        write("k/src/test/java/p/KotlinModuleTest.java", "package p; public class KotlinModuleTest {}");
        write("j/pom.xml", POM.formatted(""));
        write("j/src/main/java/p/Service.java", "package p; public class Service {}");

        ArchitectureModel model = new ArchitectureExtractor().extract(List.of(project.toString()));

        assertThat(model.applications).extracting(app -> app.name).containsExactly("k", "j");
        assertThat(model.applications).extracting(app -> app.technology).containsExactly("kotlin", "java");
        assertThat(model.components).extracting(component -> component.name).containsExactly("Service");
        assertThat(model.configProperties)
                .singleElement()
                .satisfies(property -> assertThat(property.key).isEqualTo("service.url"));
    }

    @Test
    void theScannerGivesSpoonNothingForAModuleWithoutJava() throws Exception {
        write("pom.xml", POM.formatted(""));
        write("src/main/kotlin/p/Main.kt", "package p\nfun main() {}\n");
        write("scratch/Old.java", "public class Old {}");

        var modules = new BuildMetadataService().detect(project.toFile()).modules();

        assertThat(new SpoonScanner().scanModules(modules).getAllTypes()).isEmpty();
    }

    @Test
    void javaInAKotlinRootIsAnalyzed() throws Exception {
        write("pom.xml", POM.formatted(""));
        write("src/main/kotlin/p/Main.kt", "package p\nfun main() {}\n");
        write("src/main/kotlin/p/Helper.java", "package p; public class Helper {}");

        ArchitectureModel model = new ArchitectureExtractor().extract(List.of(project.toString()));

        assertThat(model.components).extracting(component -> component.name).containsExactly("Helper");
        assertThat(model.applications).extracting(app -> app.technology).containsExactly("java");
    }

    @Test
    void theJavaFallbackIgnoresTestsAndBuildOutput() throws Exception {
        write("code/p/Service.java", "package p; public class Service {}");
        write("test/p/ServiceTest.java", "package p; public class ServiceTest {}");
        write("build/generated/p/Generated.java", "package p; public class Generated {}");

        ArchitectureModel model = new ArchitectureExtractor().extract(List.of(project.toString()));

        assertThat(model.components).extracting(component -> component.name).containsExactly("Service");
    }

    private void write(String name, String content) throws IOException {
        Path file = project.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
