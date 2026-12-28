package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.ComponentType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Repositories whose base interface is declared in another module. */
class RepositoryAcrossModulesTest {

    @TempDir
    Path temp;

    @Test
    void aBaseInAnotherModuleMakesARepository() throws Exception {
        Files.writeString(temp.resolve("pom.xml"), """
                <project><groupId>g</groupId><artifactId>all</artifactId><version>1</version>
                <packaging>pom</packaging><modules><module>app</module><module>common</module></modules></project>
                """);
        module("app", "app", """
                interface OrderProvider extends common.Base<String> {}
                interface Unrelated extends common.Plain {}
                """);
        module("common", "common", """
                import org.springframework.data.repository.*;
                @NoRepositoryBean public interface Base<T> extends CrudRepository<T, Long> {}
                interface Plain {}
                """);

        ArchitectureModel model = new ArchitectureExtractor().extract(List.of(temp.toString()));

        assertThat(model.components)
                .extracting(component -> component.qualifiedName + " " + component.type)
                .containsExactly("app.OrderProvider " + ComponentType.REPOSITORY);
    }

    private void module(String name, String javaPackage, String source) throws Exception {
        Path root = Files.createDirectories(temp.resolve(name));
        Files.writeString(root.resolve("pom.xml"), """
                <project><parent><groupId>g</groupId><artifactId>all</artifactId><version>1</version></parent>
                <artifactId>%s</artifactId><dependencies><dependency><groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-starter-data-jpa</artifactId></dependency></dependencies></project>
                """.formatted(name));
        Path sources = Files.createDirectories(root.resolve("src/main/java").resolve(javaPackage));
        Files.writeString(sources.resolve("Types.java"), "package " + javaPackage + ";\n" + source);
    }
}
