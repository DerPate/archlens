package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.CallableKind;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.FrontendSettings;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.PropertyDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.PropertyTrait;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceCounts;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceKind;
import dev.dominikbreu.archlens.extractor.frontend.ResolutionStatus;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolReference;
import dev.dominikbreu.archlens.extractor.frontend.SymbolRegistry;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import dev.dominikbreu.archlens.model.AppEntry;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.CallEdge;
import dev.dominikbreu.archlens.model.Component;
import dev.dominikbreu.archlens.model.ComponentType;
import dev.dominikbreu.archlens.model.ids.AppId;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import spoon.Launcher;
import spoon.reflect.CtModel;

/** Calls between Java read by Spoon and Kotlin facts as the worker reports them. */
class CrossLanguageCallsTest {

    @TempDir
    Path root;

    private final ArchitectureModel model = new ArchitectureModel("ws");
    private final List<TypeDeclaration> types = new ArrayList<>();
    private final java.util.Map<String, List<String>> annotations = new java.util.HashMap<>();
    private String technology;
    private final List<CallableDeclaration> callables = new ArrayList<>();
    private final List<PropertyDeclaration> properties = new ArrayList<>();
    private final List<SymbolReference> references = new ArrayList<>();

    @Test
    void javaReachesKotlinUnderItsJvmNames() throws Exception {
        type("lib.Text.kt", TypeKind.FILE, null, SymbolKey.type("lib.Texts"));
        callable("lib.Text.kt", "shout", List.of("kotlin.String"), "lib.Texts", "shout", List.of("java.lang.String"));
        callable("lib.Text.kt", "original", List.of(), "lib.Texts", "renamed", List.of());
        type("lib.Money", TypeKind.CLASS, null);
        callable("lib.Money", "<init>", List.of("kotlin.Int"), "lib.Money", "<init>", List.of("int"));
        callable("lib.Money", "plus", List.of("lib.Money"), "lib.Money", null, List.of(), "lib.Money");
        type("lib.Money$Companion", TypeKind.COMPANION, "lib.Money");
        callable("lib.Money$Companion", "zero", List.of(), "lib.Money", "zero", List.of());
        callable("lib.Money$Companion", "of", List.of("lib.Money"), null, null, List.of());
        type("lib.Registry", TypeKind.OBJECT, null);
        callable("lib.Registry", "add", List.of(), null, null, List.of());

        index("app/Shop.java", """
                package app;
                import static lib.Texts.shout;
                import lib.Money;
                import lib.Registry;
                import lib.Texts;
                public class Shop {
                    private final Money start = new Money(1);
                    void run(Money given) {
                        Texts.shout("a");
                        shout("b");
                        Texts.renamed();
                        Money.zero();
                        Money.Companion.of(given);
                        Registry.INSTANCE.add();
                        Money made = new Money(2);
                        made.plus(given).plus(start);
                    }
                }
                """);

        assertThat(calls())
                .containsExactlyInAnyOrder(
                        "app.Shop#<init> -> lib.Money|shop|lib.Money#<init>(kotlin.Int) [7]",
                        "app.Shop#run -> lib.Text.kt|shop|lib.Text.kt#shout(kotlin.String) [9, 10]",
                        "app.Shop#run -> lib.Text.kt|shop|lib.Text.kt#original() [11]",
                        "app.Shop#run -> lib.Money|shop|lib.Money$Companion#zero() [12]",
                        "app.Shop#run -> lib.Money|shop|lib.Money$Companion#of(lib.Money) [13]",
                        "app.Shop#run -> lib.Registry|shop|lib.Registry#add() [14]",
                        "app.Shop#run -> lib.Money|shop|lib.Money#<init>(kotlin.Int) [15]",
                        "app.Shop#run -> lib.Money|shop|lib.Money#plus(lib.Money) [16]");
        assertThat(model.dependencies)
                .extracting(dependency -> dependency.toId.serialize() + " " + dependency.origins)
                .containsExactlyInAnyOrder(
                        "lib.Text.kt [call]",
                        "lib.Registry [call]",
                        "lib.Money [call, construction, parameter-type, property-type]");
    }

    @Test
    void overloadsPropertiesAndCallbacksStayApart() throws Exception {
        type("lib.Store", TypeKind.CLASS, null);
        callable("lib.Store", "put", List.of("kotlin.String"), "lib.Store", "put", List.of("java.lang.String"));
        callable("lib.Store", "put", List.of("kotlin.Int"), "lib.Store", "put", List.of("int"));
        property("lib.Store", "size", "getSize", PropertyTrait.STORED);
        accessor("lib.Store", "free", "getFree");

        index("app/Shop.java", """
                package app;
                import lib.Store;
                public class Shop {
                    private final Store store;
                    Shop(Store store) { this.store = store; }
                    void run(java.util.concurrent.Executor executor, Unknown unknown) {
                        store.put("a");
                        store.put(1);
                        store.put(unknown.get());
                        store.getSize();
                        store.getFree();
                        executor.execute(() -> store.put("later"));
                        store.copy();
                    }
                }
                """);

        assertThat(calls())
                .containsExactlyInAnyOrder(
                        "app.Shop#run -> lib.Store|shop|lib.Store#put(kotlin.String) [7]",
                        "app.Shop#run -> lib.Store|shop|lib.Store#put(kotlin.Int) [8]",
                        "app.Shop#run -> lib.Store|put [9] ambiguous",
                        "app.Shop#run -> lib.Store|getSize [10]",
                        "app.Shop#run -> lib.Store|shop|lib.Store#<get-free>() [11]",
                        "app.Shop#run -> lib.Store|shop|lib.Store#put(kotlin.String) [12] inferred",
                        "app.Shop#run -> lib.Store|copy [13]");
        assertThat(model.callEdges)
                .filteredOn(edge -> !CallEdge.RESOLVED.equals(edge.resolution))
                .allMatch(edge -> edge.ambiguous);
    }

    @Test
    void kotlinReachesJavaAndTheCodeBehindProperties() throws Exception {
        type("lib.Service", TypeKind.CLASS, null);
        callable("lib.Service", "run", List.of(), null, null, List.of());
        callable("lib.Service", "help", List.of(), null, null, List.of());
        type("lib.State", TypeKind.CLASS, null);
        property("lib.State", "size", "getSize", PropertyTrait.STORED);
        accessor("lib.State", "free", "getFree");
        SymbolKey run = SymbolKey.callable("lib.Service", "run", null, List.of());
        use(run, ReferenceKind.CONSTRUCTION, SymbolKey.callable("app.Repo", "<init>", null, List.of()), 3);
        use(run, ReferenceKind.CALL, SymbolKey.callable("app.Repo", "save", null, List.of("java.lang.String")), 4);
        use(run, ReferenceKind.CALL, SymbolKey.callable("app.Repo", "save", null, List.of("java.lang.String")), 5);
        use(run, ReferenceKind.READ, SymbolKey.property("lib.State", "size"), 6);
        use(run, ReferenceKind.READ, SymbolKey.property("lib.State", "free"), 7);
        use(run, ReferenceKind.CALL, SymbolKey.callable("lib.Service", "help", null, List.of()), 8);
        use(run, ReferenceKind.CALLABLE_REFERENCE, SymbolKey.callable("app.Repo", "drop", null, List.of()), 9);
        use(run, ReferenceKind.PARAMETER_TYPE, SymbolKey.type("app.Repo"), 10);
        references.add(new SymbolReference(
                run,
                ReferenceKind.CALL,
                SymbolKey.callable("app.Repo", "drop", null, List.of()),
                ResolutionStatus.INFERRED,
                false,
                "drop(x)",
                at(11)));
        references.add(
                new SymbolReference(run, ReferenceKind.CALL, null, ResolutionStatus.AMBIGUOUS, false, "x()", at(12)));

        index("app/Repo.java", """
                package app;
                public class Repo {
                    public void save(String id) {}
                    public void save(int id) {}
                    public void drop() {}
                }
                """);

        assertThat(calls())
                .containsExactlyInAnyOrder(
                        "lib.Service#run -> app.Repo|shop|app.Repo#<init>() [3]",
                        "lib.Service#run -> app.Repo|shop|app.Repo#save(java.lang.String) [4, 5]",
                        "lib.Service#run -> lib.State|shop|lib.State#<get-free>() [7]",
                        "lib.Service#run -> lib.Service|shop|lib.Service#help() [8]",
                        "lib.Service#run -> app.Repo|shop|app.Repo#drop() [11] inferred");
        assertThat(model.callEdges)
                .filteredOn(edge -> "help".equals(edge.toMethod))
                .singleElement()
                .satisfies(edge -> assertThat(edge.callKind).isEqualTo("intra"));
    }

    @Test
    void interfacesOfPlainCodeLeadToEveryImplementation() throws Exception {
        implementedPort("lib.First", "lib.Second");

        assertThat(calls())
                .containsExactlyInAnyOrder(
                        "lib.Service#run -> lib.Port|shop|lib.Port#send() [3]",
                        "lib.Port#send -> app.Mail|shop|app.Mail#send() []",
                        "lib.Port#send -> lib.First|shop|lib.First#send() []",
                        "lib.Port#send -> lib.Second|shop|lib.Second#send() []");
        assertThat(model.callEdges)
                .filteredOn(edge -> "implementation".equals(edge.dispatch))
                .hasSize(3)
                .allSatisfy(edge -> {
                    assertThat(edge.receiverEvidence).isEqualTo("small-polymorphic-expansion");
                    assertThat(edge.receiverConfidence).isEqualTo(0.65);
                    assertThat(edge.receiverExpansionCapped).isFalse();
                });
    }

    @Test
    void frameworkModulesOnlyLeadToAnnotatedImplementations() throws Exception {
        technology = "spring";
        annotated("lib.First", "Service");
        implementedPort("lib.First", "lib.Second");

        assertThat(calls())
                .containsExactlyInAnyOrder(
                        "lib.Service#run -> lib.Port|shop|lib.Port#send() [3]",
                        "lib.Port#send -> app.Mail|shop|app.Mail#send() []",
                        "lib.Port#send -> lib.First|shop|lib.First#send() []");
    }

    @Test
    void implementationsThatAreNoComponentsAreOnlyListed() throws Exception {
        technology = "quarkus";
        type("lib.Port", TypeKind.INTERFACE, null);
        callable("lib.Port", "send", List.of(), null, null, List.of());
        implementation("lib.First");
        implementation("lib.Second");
        use(run(), ReferenceKind.CALL, SymbolKey.callable("lib.Port", "send", null, List.of()), 3);
        index("app/Other.java", "package app; public class Other {}");

        assertThat(calls())
                .containsExactlyInAnyOrder(
                        "lib.Service#run -> lib.Port|shop|lib.Port#send() [3]",
                        "lib.Port#send -> lib.First|shop|lib.First#send() [] ambiguous",
                        "lib.Port#send -> lib.Second|shop|lib.Second#send() [] ambiguous");
    }

    @Test
    void tooManyImplementationsAreMarkedAsInJava() throws Exception {
        implementedPort(java.util.stream.IntStream.range(0, 30)
                .mapToObj(i -> "lib.Port" + i)
                .toArray(String[]::new));

        assertThat(model.callEdges)
                .filteredOn(edge -> "implementation".equals(edge.dispatch))
                .hasSize(25)
                .allMatch(edge -> edge.receiverExpansionCapped);
    }

    /** Calls an interface with an implementation in Java and some in Kotlin. */
    private void implementedPort(String... implementations) throws Exception {
        type("lib.Port", TypeKind.INTERFACE, null);
        callable("lib.Port", "send", List.of(), null, null, List.of());
        for (String name : implementations) implementation(name);
        use(run(), ReferenceKind.CALL, SymbolKey.callable("lib.Port", "send", null, List.of()), 3);
        index("app/Mail.java", """
                package app;
                import lib.Port;
                public class Mail implements Port { public void send() {} }
                """);
    }

    private SymbolKey run() {
        type("lib.Service", TypeKind.CLASS, null);
        callable("lib.Service", "run", List.of(), null, null, List.of());
        return SymbolKey.callable("lib.Service", "run", null, List.of());
    }

    private void annotated(String type, String annotation) {
        annotations.put(type, List.of(annotation));
    }

    private void implementation(String name) {
        types.add(new TypeDeclaration(
                SymbolKey.type(name),
                List.of(),
                TypeKind.CLASS,
                null,
                List.of("lib.Port"),
                annotations.getOrDefault(name, List.of()),
                at(1)));
        callable(name, "send", List.of(), null, null, List.of());
    }

    // ── workspace ────────────────────────────────────────────────────────────

    private void index(String path, String source) throws Exception {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        Launcher launcher = new Launcher();
        launcher.getEnvironment().setNoClasspath(true);
        launcher.getEnvironment().setAutoImports(true);
        launcher.getEnvironment().setComplianceLevel(21);
        launcher.addInputResource(root.toString());
        CtModel java = launcher.buildModel();

        AppEntry app = new AppEntry();
        app.id = AppId.of("shop");
        app.name = "shop";
        app.rootPath = root.toString();
        app.technology = technology;
        model.applications.add(app);
        java.getAllTypes().forEach(type -> {
            Component component = new Component();
            component.id = ComponentId.of(type.getQualifiedName());
            component.name = type.getSimpleName();
            component.qualifiedName = type.getQualifiedName();
            component.type = ComponentType.SERVICE;
            component.module = app.id;
            model.components.add(component);
        });

        FrontendModule module = new FrontendModule(
                "m",
                root.toString(),
                List.of(new dev.dominikbreu.archlens.extractor.frontend.SourceFile(Language.JAVA, path, null)),
                List.of(),
                List.of(),
                FrontendSettings.UNKNOWN);
        ModuleFacts kotlin = new ModuleFacts(
                "m",
                Language.KOTLIN,
                types,
                callables,
                properties,
                references,
                ReferenceCounts.NONE,
                List.of(),
                List.of(),
                List.of());
        List<ModuleFacts> facts = new ArrayList<>(new JavaFrontend(Map.of("m", java)).extract(List.of(module)));
        facts.add(kotlin);
        WorkspaceSymbols symbols = new WorkspaceSymbols(SymbolRegistry.of(List.of(module), facts), Map.of(app.id, "m"));
        new KotlinComponents(model, symbols).add(kotlin, app, null);
        new DependencyExtractor(symbols).extract(java, model);
        new CallGraphExtractor(null, null, symbols).extract(java, model);
        new KotlinLinker(model, symbols, facts, new IndexRun()).link();
    }

    private List<String> calls() {
        return model.callEdges.stream()
                .map(edge -> edge.fromComponentId.serialize() + "#" + edge.fromMethod + " -> "
                        + edge.toComponentId.serialize() + "|"
                        + (edge.toCallable == null ? edge.toMethod : edge.toCallable.serialize()) + " "
                        + edge.callSiteLines
                        + (CallEdge.RESOLVED.equals(edge.resolution) ? "" : " " + edge.resolution))
                .toList();
    }

    private void type(String name, TypeKind kind, String owner, SymbolKey... aliases) {
        types.add(new TypeDeclaration(SymbolKey.type(name), Arrays.asList(aliases), kind, owner, List.of(), at(1)));
    }

    private void callable(
            String owner, String name, List<String> parameters, String javaOwner, String javaName, List<String> java) {
        callable(owner, name, parameters, javaOwner, javaName, java, null);
    }

    private void callable(
            String owner,
            String name,
            List<String> parameters,
            String javaOwner,
            String javaName,
            List<String> java,
            String returnType) {
        callables.add(new CallableDeclaration(
                SymbolKey.callable(owner, name, null, parameters),
                javaName == null ? List.of() : List.of(SymbolKey.callable(javaOwner, javaName, null, java)),
                CallableKind.METHOD,
                null,
                List.of(),
                returnType,
                at(1)));
    }

    private void property(String owner, String name, String getter, PropertyTrait... traits) {
        properties.add(new PropertyDeclaration(
                SymbolKey.property(owner, name),
                List.of(SymbolKey.callable(owner, getter, null, List.of())),
                "kotlin.Int",
                false,
                Arrays.asList(traits),
                at(1)));
    }

    private void accessor(String owner, String name, String getter) {
        SymbolKey property = SymbolKey.property(owner, name);
        properties.add(new PropertyDeclaration(
                property, List.of(), "kotlin.Int", false, List.of(PropertyTrait.CUSTOM_GETTER), at(1)));
        callables.add(new CallableDeclaration(
                SymbolKey.getter(property),
                List.of(SymbolKey.callable(owner, getter, null, List.of())),
                CallableKind.ACCESSOR,
                property,
                List.of(),
                "kotlin.Int",
                at(1)));
    }

    private void use(SymbolKey from, ReferenceKind kind, SymbolKey target, int line) {
        references.add(new SymbolReference(from, kind, target, ResolutionStatus.RESOLVED, false, null, at(line)));
    }

    private static SourceLocation at(int line) {
        return new SourceLocation("src/main/kotlin/lib/Lib.kt", line);
    }
}
