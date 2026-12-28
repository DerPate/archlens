package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.CallableKind;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.FrontendSettings;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.PropertyDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.SourceFile;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import spoon.Launcher;

class JavaFrontendTest {

    @TempDir
    Path root;

    @Test
    void declarationsBecomePlainFacts() throws Exception {
        ModuleFacts facts = extract("""
                package p;
                import java.util.List;
                public class Store<T extends Number> extends Base implements Runnable {
                    private int size;
                    static final String NAME = "s";
                    Store(int size) { this.size = size; }
                    public void run() {}
                    <E> void add(List<E> many, T one, String... names) {}
                    enum Mode { ON }
                    interface Port { void open(byte[] data); }
                    record Entry(String id) {}
                }
                class Base {}
                """);

        assertThat(facts.module()).isEqualTo("m");
        assertThat(facts.language()).isEqualTo(Language.JAVA);
        assertThat(facts.types())
                .extracting(type -> type.key().name(), TypeDeclaration::kind, TypeDeclaration::owner)
                .containsExactlyInAnyOrder(
                        tuple("p.Store", TypeKind.CLASS, null),
                        tuple("p.Base", TypeKind.CLASS, null),
                        tuple("p.Store$Mode", TypeKind.ENUM, "p.Store"),
                        tuple("p.Store$Port", TypeKind.INTERFACE, "p.Store"),
                        tuple("p.Store$Entry", TypeKind.RECORD, "p.Store"));
        TypeDeclaration store = facts.types().stream()
                .filter(type -> type.key().equals(SymbolKey.type("p.Store")))
                .findFirst()
                .orElseThrow();
        assertThat(store.supertypes()).containsExactly("p.Base", "java.lang.Runnable");
        assertThat(store.location().file()).isEqualTo("src/main/java/p/Store.java");
        assertThat(store.location().line()).isEqualTo(3);

        CallableDeclaration add = callable(
                facts,
                SymbolKey.callable(
                        "p.Store", "add", null, List.of("java.util.List", "java.lang.Number", "java.lang.String[]")));
        assertThat(add.kind()).isEqualTo(CallableKind.METHOD);
        assertThat(add.parameterNames()).containsExactly("many", "one", "names");
        assertThat(add.returnType()).isEqualTo("void");
        assertThat(add.location().line()).isEqualTo(8);
        assertThat(callable(facts, SymbolKey.callable("p.Store", "<init>", null, List.of("int")))
                        .kind())
                .isEqualTo(CallableKind.CONSTRUCTOR);
        // The compiler supplies this constructor, and other code can call it.
        assertThat(callable(facts, SymbolKey.callable("p.Base", "<init>", null, List.of())))
                .isNotNull();

        assertThat(facts.properties())
                .filteredOn(property -> "p.Store".equals(property.key().owner()))
                .extracting(property -> property.key().name(), PropertyDeclaration::type, PropertyDeclaration::mutable)
                .containsExactlyInAnyOrder(tuple("size", "int", true), tuple("NAME", "java.lang.String", false));
    }

    private ModuleFacts extract(String source) throws Exception {
        String path = "src/main/java/p/Store.java";
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        Launcher launcher = new Launcher();
        launcher.getEnvironment().setNoClasspath(true);
        launcher.getEnvironment().setComplianceLevel(21);
        launcher.addInputResource(file.toString());
        FrontendModule module = new FrontendModule(
                "m",
                root.toString(),
                List.of(new SourceFile(Language.JAVA, path, "1")),
                List.of(),
                List.of(),
                FrontendSettings.UNKNOWN);
        try (JavaFrontend frontend = new JavaFrontend(Map.of("m", launcher.buildModel()))) {
            return frontend.extract(List.of(module)).getFirst();
        }
    }

    private static CallableDeclaration callable(ModuleFacts facts, SymbolKey key) {
        return facts.callables().stream()
                .filter(callable -> callable.key().equals(key))
                .findFirst()
                .orElseThrow(() -> new AssertionError(key + " not in " + facts.callables()));
    }
}
