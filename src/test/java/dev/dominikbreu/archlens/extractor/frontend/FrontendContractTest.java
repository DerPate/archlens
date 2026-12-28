package dev.dominikbreu.archlens.extractor.frontend;

import static dev.dominikbreu.archlens.extractor.frontend.FrontendFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The contract must be able to cross a process boundary. */
class FrontendContractTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void inputsSurviveSerialization() {
        FrontendModule module = new FrontendModule(
                "shop/app",
                "/work/shop/app",
                List.of(new SourceFile(Language.KOTLIN, "src/main/kotlin/p/Main.kt", "abc")),
                List.of("shop/lib"),
                List.of("/libs/coroutines.jar"),
                new FrontendSettings("2.4", null));

        assertThat(JSON.readValue(JSON.writeValueAsString(module), FrontendModule.class))
                .isEqualTo(module);
    }

    @Test
    void factsSurviveSerialization() {
        SymbolKey function = SymbolKey.callable("app.Logging.kt", "log", "app.Record", List.of("kotlin.String"));
        SymbolKey facade = SymbolKey.callable("app.LoggingKt", "log", null, List.of("app.Record", "java.lang.String"));
        SymbolKey property = SymbolKey.property("app.Record", "text");
        ModuleFacts facts = new ModuleFacts(
                "shop",
                Language.KOTLIN,
                List.of(new TypeDeclaration(
                        SymbolKey.type("app.Record"),
                        List.of(),
                        TypeKind.CLASS,
                        null,
                        List.of("app.Base"),
                        at("R.kt", 3))),
                List.of(new CallableDeclaration(
                        function,
                        List.of(facade),
                        CallableKind.FUNCTION,
                        null,
                        List.of("text"),
                        "kotlin.Unit",
                        at("L.kt", 5))),
                List.of(new PropertyDeclaration(
                        property,
                        List.of(SymbolKey.callable("app.Record", "getText", null, List.of())),
                        "kotlin.String",
                        false,
                        List.of(PropertyTrait.STORED),
                        at("R.kt", 4))),
                List.of(
                        new SymbolReference(
                                function,
                                ReferenceKind.READ,
                                property,
                                ResolutionStatus.RESOLVED,
                                true,
                                "text",
                                at("L.kt", 6)),
                        new SymbolReference(
                                function,
                                ReferenceKind.CALL,
                                null,
                                ResolutionStatus.UNRESOLVED,
                                false,
                                "missing()",
                                at("L.kt", 7))),
                new ReferenceCounts(1, 2, 3, 4),
                List.of(function),
                List.of("Broken.kt"),
                List.of(new FrontendDiagnostic(Severity.ERROR, "syntax", "Unexpected token", at("Broken.kt", 1))));

        assertThat(JSON.readValue(JSON.writeValueAsString(facts), ModuleFacts.class))
                .isEqualTo(facts);
    }

    @Test
    void theContractConsistsOfPlainValues() {
        Set<Type> visited = new HashSet<>();
        assertPlain(FrontendModule.class, visited);
        assertPlain(ModuleFacts.class, visited);
        assertThat(visited).contains(SymbolKey.class, SymbolReference.class, SourceFile.class);
    }

    private static void assertPlain(Type type, Set<Type> visited) {
        if (!visited.add(type)) return;
        if (type instanceof ParameterizedType list) {
            assertThat(list.getRawType()).isEqualTo(List.class);
            assertPlain(list.getActualTypeArguments()[0], visited);
            return;
        }
        Class<?> plain = (Class<?>) type;
        if (plain == String.class || plain == int.class || plain == boolean.class || plain.isEnum()) return;
        assertThat(plain.isRecord()).as(plain.getName()).isTrue();
        for (RecordComponent component : plain.getRecordComponents()) {
            assertPlain(component.getGenericType(), visited);
        }
    }
}
