package dev.dominikbreu.archlens.extractor.frontend;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.build.BuildMetadataService;
import dev.dominikbreu.archlens.build.BuildProject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FrontendModulesTest {

    @TempDir
    Path workspace;

    @Test
    void describesModulesIndependentlyOfTheirLocation() throws Exception {
        List<FrontendModule> modules = FrontendModules.of(List.of(shop("one")), List.of("/libs/a.jar"));
        List<FrontendModule> moved = FrontendModules.of(List.of(shop("two")), List.of("/libs/a.jar"));

        assertThat(modules).extracting(FrontendModule::id).containsExactly("shop/apps/core", "shop/libs/core");
        assertThat(modules.getFirst().visibleModules()).containsExactly("shop/libs/core");
        assertThat(modules.getFirst().classpath()).containsExactly("/libs/a.jar");
        assertThat(modules.getFirst().sources())
                .extracting(SourceFile::language, SourceFile::path)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(Language.JAVA, "src/main/java/p/A.java"),
                        org.assertj.core.groups.Tuple.tuple(Language.KOTLIN, "src/main/kotlin/p/B.kt"));
        assertThat(moved)
                .extracting(FrontendModule::id, FrontendModule::sources, FrontendModule::visibleModules)
                .isEqualTo(modules.stream()
                        .map(m -> org.assertj.core.groups.Tuple.tuple(m.id(), m.sources(), m.visibleModules()))
                        .toList());
    }

    @Test
    void aFingerprintFollowsTheContent() throws Exception {
        BuildProject project = shop("one");
        String before = fingerprint(project);
        assertThat(fingerprint(project)).isEqualTo(before);

        write(project.root().toPath(), "apps/core/src/main/java/p/A.java", "class A { int changed; }");

        assertThat(fingerprint(project)).isNotEqualTo(before);
    }

    @Test
    void anUnreadableFileKeepsItsPlaceWithoutAFingerprint() throws Exception {
        BuildProject project = shop("one");
        Files.delete(project.root().toPath().resolve("apps/core/src/main/java/p/A.java"));

        assertThat(fingerprint(project)).isNull();
    }

    @Test
    void projectsOfTheSameNameGetDistinctModulesInAnyOrder() throws Exception {
        BuildProject one = shop("one");
        BuildProject two = shop("two");

        List<FrontendModule> forward = FrontendModules.of(List.of(one, two), List.of());

        assertThat(forward)
                .extracting(FrontendModule::id)
                .doesNotHaveDuplicates()
                .hasSize(4);
        assertThat(FrontendModules.of(List.of(two, one), List.of())).containsExactlyInAnyOrderElementsOf(forward);
    }

    private static String fingerprint(BuildProject project) {
        return FrontendModules.of(List.of(project), List.of())
                .getFirst()
                .sources()
                .getFirst()
                .fingerprint();
    }

    /** Two modules whose directories share a name. */
    private BuildProject shop(String parent) throws IOException {
        Path root = workspace.resolve(parent).resolve("shop");
        write(root, "settings.gradle", "include 'apps:core', 'libs:core'\n");
        write(root, "apps/core/src/main/java/p/A.java", "class A {}");
        write(root, "apps/core/src/main/kotlin/p/B.kt", "class B");
        write(root, "libs/core/src/main/java/p/C.java", "class C {}");
        return new BuildMetadataService().detect(root.toFile());
    }

    private static void write(Path root, String name, String content) throws IOException {
        Path file = root.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
