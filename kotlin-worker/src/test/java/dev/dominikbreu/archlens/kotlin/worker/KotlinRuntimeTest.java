package dev.dominikbreu.archlens.kotlin.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.CallableTrait;
import dev.dominikbreu.archlens.extractor.frontend.Declaration;
import dev.dominikbreu.archlens.extractor.frontend.FrontendDiagnostic;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.FrontendSettings;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.PropertyDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.SourceFile;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KotlinRuntimeTest {

    @TempDir
    static Path home;

    private static KotlinRuntime runtime;

    @TempDir
    Path root;

    @BeforeAll
    static void start() throws IOException {
        runtime = KotlinRuntime.create(home);
    }

    @AfterAll
    static void stop() {
        runtime.close();
    }

    @Test
    void everyNamedTypeHasItsKindOwnerAndLocation() throws Exception {
        ModuleFacts facts = extract(Map.of("Types.kt", """
                package app

                interface Port
                abstract class Base
                class Impl : Base(), Port {
                    class Nested
                    companion object { val x = 1 }
                }
                data class Record(val id: String)
                sealed interface State {
                    object Idle : State
                    data object Busy : State
                }
                enum class Mode { ON }
                @JvmInline value class Id(val raw: String)
                annotation class Marker
                """));

        assertThat(facts.types())
                .extracting(type -> type.key().name() + " " + type.kind() + " " + type.owner() + " " + type.supertypes()
                        + " " + type.location().line())
                .containsExactlyInAnyOrder(
                        "app.Port INTERFACE null [] 3",
                        "app.Base CLASS null [] 4",
                        "app.Impl CLASS null [app.Base, app.Port] 5",
                        "app.Impl$Nested CLASS app.Impl [] 6",
                        "app.Impl$Companion COMPANION app.Impl [] 7",
                        "app.Record DATA_CLASS null [] 9",
                        "app.State INTERFACE null [] 10",
                        "app.State$Idle OBJECT app.State [app.State] 11",
                        "app.State$Busy OBJECT app.State [app.State] 12",
                        "app.Mode ENUM null [kotlin.Enum] 14",
                        "app.Id VALUE_CLASS null [] 15",
                        "app.Marker ANNOTATION null [kotlin.Annotation] 16");
        assertThat(facts.types())
                .allSatisfy(type -> assertThat(type.location().file()).isEqualTo("Types.kt"));
        assertThat(facts.failedSources()).isEmpty();
    }

    @Test
    void aProjectThatCannotBeOpenedCostsNoOtherProject() throws Exception {
        Files.writeString(root.resolve("A.kt"), "class A");
        SourceFile source = new SourceFile(Language.KOTLIN, "A.kt", null);
        FrontendModule good = new FrontendModule(
                "good", root.toString(), List.of(source), List.of(), List.of(), FrontendSettings.UNKNOWN);
        FrontendModule bad = new FrontendModule(
                "bad", "/no\0where", List.of(source), List.of(), List.of(), FrontendSettings.UNKNOWN);

        List<ModuleFacts> facts = runtime.extract(List.of(bad, good), () -> false);

        assertThat(facts).extracting(ModuleFacts::module).containsExactly("bad", "good");
        assertThat(facts.getFirst().failedSources()).containsExactly("A.kt");
        assertThat(facts.getFirst().diagnostics()).hasSize(1);
        assertThat(facts.getLast().types()).hasSize(1);
        assertThat(facts.getLast().failedSources()).isEmpty();
    }

    @Test
    void functionsKeepTheirSourceIdentityAndTheirNameInJava() throws Exception {
        ModuleFacts facts = extract(Map.of("Text.kt", """
                @file:JvmName("Texts")
                package app
                import java.time.Instant

                fun shout(text: String?, times: Int = 2): String = text!!
                fun String.shout(vararg marks: String) {}
                suspend fun <T : Comparable<T>> load(at: Instant, items: List<T>) {}
                @JvmName("sumInts") fun total(items: List<Int>) = 0
                fun total(items: List<Long>) = 0L
                var level = 1
                val String.size2 get() = length
                const val LIMIT = 3
                class Pricing(val base: Int, private var name: String) {
                    constructor() : this(1, "")
                    companion object {
                        @JvmStatic fun create() = Pricing()
                        const val MAX = 1
                    }
                }
                """));

        assertThat(facts.types())
                .filteredOn(type -> type.kind() == TypeKind.FILE)
                .singleElement()
                .satisfies(type -> {
                    assertThat(type.key()).isEqualTo(SymbolKey.type("app.Text.kt"));
                    assertThat(type.aliases()).containsExactly(SymbolKey.type("app.Texts"));
                });
        assertThat(facts.callables())
                .extracting(KotlinRuntimeTest::describe)
                .containsExactlyInAnyOrder(
                        "FUNCTION app.Text.kt#shout(kotlin.String, kotlin.Int) = app.Texts#shout(java.lang.String, int)",
                        "FUNCTION app.Text.kt#kotlin.String.shout(kotlin.Array<kotlin.String>)"
                                + " = app.Texts#shout(java.lang.String, java.lang.String[])",
                        "FUNCTION app.Text.kt#load(java.time.Instant, kotlin.collections.List)"
                                + " = app.Texts#load(java.time.Instant, java.util.List, kotlin.coroutines.Continuation)",
                        "FUNCTION app.Text.kt#total(kotlin.collections.List<kotlin.Int>) = app.Texts#sumInts(java.util.List)",
                        "FUNCTION app.Text.kt#total(kotlin.collections.List<kotlin.Long>) = app.Texts#total(java.util.List)",
                        "ACCESSOR app.Text.kt#kotlin.String.<get-size2>()" + " = app.Texts#getSize2(java.lang.String)",
                        "CONSTRUCTOR app.Pricing#<init>(kotlin.Int, kotlin.String)"
                                + " = app.Pricing#<init>(int, java.lang.String)",
                        "CONSTRUCTOR app.Pricing#<init>()",
                        "METHOD app.Pricing$Companion#create() = app.Pricing#create()");
        assertThat(callable(facts, "shout")).satisfies(shout -> {
            assertThat(shout.parameterNames()).containsExactly("text", "times");
            assertThat(shout.returnType()).isEqualTo("kotlin.String");
            assertThat(shout.location().line()).isEqualTo(5);
        });

        assertThat(facts.properties())
                .extracting(
                        property -> describe(property) + " : " + property.type() + (property.mutable() ? " var" : ""))
                .containsExactlyInAnyOrder(
                        "app.Text.kt#level = app.Texts#getLevel(), app.Texts#setLevel(int) : kotlin.Int var",
                        "app.Text.kt#kotlin.String.size2 : kotlin.Int",
                        "app.Text.kt#LIMIT = app.Texts#LIMIT : kotlin.Int",
                        "app.Pricing#base = app.Pricing#getBase() : kotlin.Int",
                        "app.Pricing#name : kotlin.String var",
                        "app.Pricing$Companion#MAX = app.Pricing#MAX : kotlin.Int");
    }

    @Test
    void aFileClassIsNamedAfterItsFile() throws Exception {
        ModuleFacts facts = extract(Map.of("my-tools.kt", "package p\nfun a() {}", "2nd.kt", "val b = 1"));

        assertThat(facts.types())
                .flatExtracting(TypeDeclaration::aliases)
                .containsExactlyInAnyOrder(SymbolKey.type("p.My_toolsKt"), SymbolKey.type("_2ndKt"));
    }

    @Test
    void callablesInsideCodeAreNumberedInTheirEnclosingOne() throws Exception {
        ModuleFacts facts = extract(Map.of("Nested.kt", """
                package app
                interface Listener { fun onMessage(text: String) }
                class Hub(val filter: (String) -> Boolean = { true }) {
                    val sink = { text: String -> println(text) }
                    init { listOf(1).forEach { println(it) } }
                    fun publish(text: String) {
                        fun retry(times: Int) = run { times }
                        listOf(1).map { it + 1 }.map(fun(x: Int): Int { return x })
                        val listener = object : Listener {
                            override fun onMessage(text: String) { run { } }
                        }
                    }
                    fun publish(bytes: ByteArray) = run { bytes }
                }
                """));

        assertThat(facts.callables())
                .filteredOn(callable -> callable.enclosing() != null)
                .extracting(callable -> callable.kind() + " " + callable.key().name()
                        + callable.key().parameterTypes() + " in "
                        + callable.enclosing().name() + " "
                        + callable.location().line())
                .containsExactlyInAnyOrder(
                        "LAMBDA <init>$lambda1[] in <init> 5",
                        "LAMBDA <init>$lambda2[] in <init> 3",
                        "LAMBDA sink$lambda1[] in sink 4",
                        "LOCAL_FUNCTION publish$retry[kotlin.Int] in publish 7",
                        "LAMBDA publish$retry$lambda1[] in publish$retry 7",
                        "LAMBDA publish$lambda1[] in publish 8",
                        "LAMBDA publish$lambda2[] in publish 8",
                        "LOCAL_FUNCTION publish$onMessage[kotlin.String] in publish 10",
                        "LAMBDA publish$onMessage$lambda1[] in publish$onMessage 10",
                        "LAMBDA publish$lambda3[] in publish 13");
        assertThat(facts.callables()).extracting(CallableDeclaration::key).doesNotHaveDuplicates();
        assertThat(facts.types()).extracting(type -> type.key().name()).containsOnly("app.Listener", "app.Hub");
    }

    @Test
    void allFunctionsTheJvmCanStartAreMains() throws Exception {
        ModuleFacts facts = extract(Map.of(
                "Main.kt", "package a\nfun main() {}",
                "Args.kt", "package b\nfun main(args: Array<String>) {}\nfun main() {}",
                "Suspending.kt", "package c\nsuspend fun main(vararg args: String) {}",
                "Holder.kt", """
                        package d
                        object Tool { @JvmStatic fun main(args: Array<String>) {} }
                        class App { companion object { @JvmStatic fun main(args: Array<String>) {} } }
                        object NoTool { fun main(args: Array<String>) {} }
                        class Instance { fun main() {} }
                        """,
                "No.kt", """
                        package e
                        fun main(count: Int) {}
                        fun String.main() {}
                        fun main(args: Array<String>): Int = 1
                        """,
                "Private.kt", "package f\nprivate fun main() {}"));

        assertThat(facts.mains())
                .extracting(key -> key.owner() + key.parameterTypes())
                .containsExactlyInAnyOrder(
                        "a.Main.kt[]",
                        "b.Args.kt[kotlin.Array<kotlin.String>]",
                        "c.Suspending.kt[kotlin.Array<kotlin.String>]",
                        "d.Tool[kotlin.Array<kotlin.String>]",
                        "d.App$Companion[kotlin.Array<kotlin.String>]");
    }

    @Test
    void missingLibrariesLeaveTheNamesTheSourceGives() throws Exception {
        ModuleFacts facts = extract(Map.of("Client.kt", """
                package app
                import com.lib.Client
                import com.lib.Message as Note
                class Hub(private val client: Client) : com.lib.Base(), Unknown {
                    fun send(note: Note.Body?, vararg all: Client, done: (Note) -> Unit) = client.send(note)
                }
                """));

        assertThat(callable(facts, "send").key().parameterTypes())
                .containsExactly("com.lib.Message.Body", "kotlin.Array<com.lib.Client>", "kotlin.Function1");
        assertThat(callable(facts, "send").returnType()).isNull();
        assertThat(callable(facts, "<init>").key().parameterTypes()).containsExactly("com.lib.Client");
        assertThat(facts.types().getFirst().supertypes()).containsExactly("com.lib.Base", "Unknown");
    }

    @Test
    void annotationsAndMissingCodeOfTypesAreReported() throws Exception {
        ModuleFacts facts = extract(Map.of("Port.kt", """
                package app
                import org.springframework.stereotype.Service
                import org.springframework.stereotype.Component as Bean
                import org.unknown.*
                annotation class Own
                typealias Alias = Own
                interface Port { val name: String; fun send(); fun ready() = true }
                @Service class First : Port { override val name = ""; override fun send() {} }
                @Bean @Alias class Second
                @jakarta.inject.Singleton @Scoped class Third
                abstract class Base { abstract fun run(); open fun stop() {} }
                """));

        assertThat(facts.types())
                .filteredOn(type -> !type.annotations().isEmpty())
                .extracting(type -> type.key().name() + " " + type.annotations())
                .containsExactly(
                        "app.First [org.springframework.stereotype.Service]",
                        "app.Second [org.springframework.stereotype.Component, app.Own]",
                        "app.Third [jakarta.inject.Singleton, Scoped]");
        assertThat(facts.callables())
                .filteredOn(callable -> callable.traits().contains(CallableTrait.ABSTRACT))
                .extracting(callable ->
                        callable.key().owner() + "." + callable.key().name())
                .containsExactly("app.Port.send", "app.Base.run");
    }

    @Test
    void suppliedLibrariesAndJavaSourcesResolveInferredTypes() throws Exception {
        Path library = library();
        write("A.kt", "package app\nimport com.lib.Client\nval made = Client().open()\nval own = Local().port()");
        write("Local.java", "package app; public class Local { public java.net.URI port() { return null; } }");

        assertThat(runtime.extract(List.of(module("m", List.of(), "A.kt", "Local.java")), () -> false)
                        .getFirst()
                        .properties())
                .extracting(PropertyDeclaration::type)
                .containsExactly(null, "java.net.URI");
        FrontendModule supplied = new FrontendModule(
                "m",
                root.toString(),
                sources("A.kt", "Local.java"),
                List.of(),
                List.of(library.toString()),
                FrontendSettings.UNKNOWN);
        assertThat(runtime.extract(List.of(supplied), () -> false).getFirst().properties())
                .extracting(PropertyDeclaration::type)
                .containsExactly("com.lib.Session", "java.net.URI");
        // Nothing of the library may remain for the next job.
        assertThat(runtime.extract(List.of(module("m", List.of(), "A.kt")), () -> false)
                        .getFirst()
                        .properties())
                .extracting(PropertyDeclaration::type)
                .containsExactly(null, null);
    }

    @Test
    void modulesOfAProjectSeeEachOtherAndNoOthers() throws Exception {
        write("a/A.kt", "package a\nval seen = b.B()\nval unseen = c.C()");
        write("b/B.kt", "package b\nclass B(val a: a.Missing)");
        write("c/C.kt", "package c\nclass C");

        List<ModuleFacts> facts = runtime.extract(
                List.of(
                        module("a", List.of("b"), "a/A.kt"),
                        module("b", List.of("a"), "b/B.kt"),
                        module("c", List.of(), "c/C.kt")),
                () -> false);

        assertThat(facts).extracting(ModuleFacts::module).containsExactlyInAnyOrder("a", "b", "c");
        ModuleFacts a = facts.stream()
                .filter(fact -> fact.module().equals("a"))
                .findFirst()
                .orElseThrow();
        assertThat(a.properties()).extracting(PropertyDeclaration::type).containsExactly("b.B", null);
        assertThat(a.types()).extracting(type -> type.key().name()).containsExactly("a.A.kt");
    }

    @Test
    void onlyApprovedFilesAreRead() throws Exception {
        write("Listed.kt", "package app\nclass Listed : Hidden()");
        write("Hidden.kt", "package app\nopen class Hidden");

        ModuleFacts facts = runtime.extract(List.of(module("m", List.of(), "Listed.kt", "Gone.kt")), () -> false)
                .getFirst();

        assertThat(facts.types()).extracting(TypeDeclaration::key).containsExactly(SymbolKey.type("app.Listed"));
        assertThat(facts.types().getFirst().supertypes()).containsExactly("Hidden");
        assertThat(facts.failedSources()).containsExactly("Gone.kt");
    }

    @Test
    void malformedFilesKeepWhatIsReadable() throws Exception {
        ModuleFacts facts =
                extract(Map.of("Broken.kt", "package app\nclass Good\nfun broken( {\nclass", "Fine.kt", "class Fine"));

        assertThat(facts.types()).extracting(type -> type.key().name()).contains("app.Good", "Fine");
        assertThat(facts.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.category()).isEqualTo("syntax");
            assertThat(diagnostic.location().file()).isEqualTo("Broken.kt");
            assertThat(diagnostic.location().line()).isEqualTo(3);
        });
        assertThat(facts.failedSources()).containsExactly("Broken.kt");
    }

    @Test
    void theDeclaredLanguageVersionIsUsedIfSupported() throws Exception {
        write("A.kt", "class A");
        assertThat(diagnostics("2.4")).isEmpty();
        assertThat(diagnostics("1.3"))
                .singleElement()
                .satisfies(diagnostic -> assertThat(diagnostic.message()).contains("1.3"));
    }

    @Test
    void cancellationReleasesTheProject() throws Exception {
        write("A.kt", "class A");
        FrontendModule module = module("m", List.of(), "A.kt");

        assertThatThrownBy(() -> runtime.extract(List.of(module), () -> true))
                .isInstanceOf(CancellationException.class);

        assertThat(runtime.extract(List.of(module), () -> false).getFirst().types())
                .hasSize(1);
    }

    private List<FrontendDiagnostic> diagnostics(String version) {
        FrontendModule module = new FrontendModule(
                "m", root.toString(), sources("A.kt"), List.of(), List.of(), new FrontendSettings(version, null));
        return runtime.extract(List.of(module), () -> false).getFirst().diagnostics();
    }

    private ModuleFacts extract(Map<String, String> files) throws IOException {
        for (Map.Entry<String, String> file : files.entrySet()) write(file.getKey(), file.getValue());
        return runtime.extract(List.of(module("m", List.of(), files.keySet().toArray(String[]::new))), () -> false)
                .getFirst();
    }

    private FrontendModule module(String id, List<String> visible, String... files) {
        return new FrontendModule(id, root.toString(), sources(files), visible, List.of(), FrontendSettings.UNKNOWN);
    }

    private static List<SourceFile> sources(String... files) {
        return Stream.of(files)
                .map(file -> new SourceFile(file.endsWith(".kt") ? Language.KOTLIN : Language.JAVA, file, null))
                .toList();
    }

    private void write(String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /** Compiles a small library the way a user would supply one. */
    private Path library() throws Exception {
        Path source = Files.createDirectories(root.resolve("lib/com/lib"));
        Files.writeString(
                source.resolve("Client.java"),
                "package com.lib; public class Client { public Session open() { return null; } }");
        Files.writeString(source.resolve("Session.java"), "package com.lib; public class Session {}");
        int result = javax.tools.ToolProvider.getSystemJavaCompiler()
                .run(
                        null,
                        null,
                        null,
                        source.resolve("Client.java").toString(),
                        source.resolve("Session.java").toString());
        assertThat(result).isZero();
        Path jar = root.resolve("lib.jar");
        try (var output = new java.util.jar.JarOutputStream(Files.newOutputStream(jar))) {
            for (String name : List.of("Client", "Session")) {
                output.putNextEntry(new java.util.zip.ZipEntry("com/lib/" + name + ".class"));
                output.write(Files.readAllBytes(source.resolve(name + ".class")));
            }
        }
        return jar;
    }

    private static CallableDeclaration callable(ModuleFacts facts, String name) {
        return facts.callables().stream()
                .filter(callable -> callable.key().name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static String describe(Declaration declaration) {
        List<String> names = new ArrayList<>();
        declaration.aliases().forEach(alias -> names.add(describe(alias)));
        String kind = declaration instanceof CallableDeclaration callable ? callable.kind() + " " : "";
        return kind + describe(declaration.key()) + (names.isEmpty() ? "" : " = " + String.join(", ", names));
    }

    private static String describe(SymbolKey key) {
        String receiver = key.receiver() == null ? "" : key.receiver() + ".";
        String parameters = key.kind() == dev.dominikbreu.archlens.extractor.frontend.SymbolKind.CALLABLE
                ? "(" + String.join(", ", key.parameterTypes()) + ")"
                : "";
        return key.owner() + "#" + receiver + key.name() + parameters;
    }
}
