package dev.dominikbreu.archlens.kotlin.worker;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.extractor.frontend.CallableKind;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.FrontendSettings;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceCounts;
import dev.dominikbreu.archlens.extractor.frontend.ResolutionStatus;
import dev.dominikbreu.archlens.extractor.frontend.SourceFile;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolReference;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What declarations use, as {@code from kind target:line}. */
class ReferencesTest {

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
    void theOriginOfADependencyIsKept() throws Exception {
        List<String> references = references(Map.of("Publisher.kt", """
                package app

                class Connection
                class Message
                class Encoder { fun encode(message: Message): String = "" }
                interface Port
                class Publisher(private val connection: Connection, spare: Connection?) : Port {
                    var last: Message? = null
                    val inferred = Encoder()
                    fun publish(message: Message): List<Message> {
                        val encoder = Encoder()
                        encoder.encode(message)
                        return listOf(message)
                    }
                    fun check(value: Any) = value is Message
                }
                """));

        assertThat(references)
                .contains(
                        "app.Publisher.<init>(app.Connection,app.Connection) CONSTRUCTOR_PARAMETER app.Connection:7",
                        "app.Publisher.connection PROPERTY_TYPE app.Connection:7",
                        "app.Publisher SUPERTYPE app.Port:7",
                        "app.Publisher.last PROPERTY_TYPE app.Message:8",
                        "app.Publisher.inferred PROPERTY_TYPE app.Encoder:9",
                        "app.Publisher.<init>(app.Connection,app.Connection) CONSTRUCTION app.Encoder.<init>():9",
                        "app.Publisher.publish(app.Message) PARAMETER_TYPE app.Message:10",
                        "app.Publisher.publish(app.Message) RETURN_TYPE app.Message:10",
                        "app.Publisher.publish(app.Message) CONSTRUCTION app.Encoder.<init>():11",
                        "app.Publisher.publish(app.Message) CALL app.Encoder.encode(app.Message):12",
                        "app.Publisher.check(kotlin.Any) TYPE_USE app.Message:15");
        assertThat(references).noneMatch(reference -> reference.contains("kotlin.String:"));
    }

    @Test
    void propertyAccessTellsReadsFromWritesAndCodeFromStorage() throws Exception {
        ModuleFacts facts = extract(Map.of("State.kt", """
                package app

                class State(val id: String) {
                    var count = 0
                    val twice get() = count * 2
                    var checked = 0
                        set(value) { field = value; count = value }
                    val lazy by lazy { Loader().load() }
                }
                class Loader { fun load() = 1 }
                fun use(state: State) {
                    state.count = state.twice
                    state.count += 1
                    state.id
                }
                """), List.of());

        assertThat(facts.properties())
                .extracting(property -> property.key().name() + " " + property.traits())
                .containsExactlyInAnyOrder(
                        "id [CONSTRUCTOR, STORED]",
                        "count [STORED]",
                        "twice [CUSTOM_GETTER]",
                        "checked [STORED, CUSTOM_SETTER]",
                        "lazy [DELEGATED]");
        assertThat(describe(facts))
                .contains(
                        "app.State.<get-twice>() READ app.State.count:5",
                        "app.State.<set-checked>(kotlin.Int) WRITE app.State.count:7",
                        "app.State.lazy$lambda1() CONSTRUCTION app.Loader.<init>():8",
                        "app.State.kt.use(app.State) WRITE app.State.count:12",
                        "app.State.kt.use(app.State) READ app.State.twice:12",
                        "app.State.kt.use(app.State) READ app.State.count:13",
                        "app.State.kt.use(app.State) WRITE app.State.count:13",
                        "app.State.kt.use(app.State) READ app.State.id:14");
    }

    @Test
    void callsReachTheDeclarationTheCompilerSelects() throws Exception {
        List<String> references = references(Map.of("a/Text.kt", """
                @file:JvmName("Texts")
                package a

                fun shout(text: String, times: Int = 1) = text
                fun shout(number: Int) = number
                fun String.loud() = this
                @JvmName("renamed") fun original() = 1
                class Money(val amount: Int) {
                    constructor(text: String) : this(text.length)
                    operator fun plus(other: Money) = Money(amount + other.amount)
                    companion object { @JvmStatic fun zero() = Money(0) }
                }
                object Registry { fun add() {} }
                enum class Mode { ON }
                data class Pair2(val one: Money)
                """, "b/Use.kt", """
                package b

                import a.*

                fun use(money: Money) {
                    shout("x")
                    shout(1)
                    "x".loud()
                    original()
                    Money("1") + Money.zero()
                    Registry.add()
                    Mode.ON
                    val (one) = Pair2(money)
                    Pair2(money).copy()
                    listOf(1).forEach { shout(it) }
                    fun local() = original()
                    local()
                }
                """));

        assertThat(references)
                .contains(
                        "b.Use.kt.use(a.Money) CALL a.Text.kt.shout(kotlin.String,kotlin.Int):6",
                        "b.Use.kt.use(a.Money) CALL a.Text.kt.shout(kotlin.Int):7",
                        "b.Use.kt.use(a.Money) CALL a.Text.kt.kotlin.String.loud():8",
                        "b.Use.kt.use(a.Money) CALL a.Text.kt.original():9",
                        "b.Use.kt.use(a.Money) CONSTRUCTION a.Money.<init>(kotlin.String):10",
                        "b.Use.kt.use(a.Money) CALL a.Money.plus(a.Money):10",
                        "b.Use.kt.use(a.Money) CALL a.Money$Companion.zero():10",
                        "b.Use.kt.use(a.Money) CALL a.Registry.add():11",
                        "b.Use.kt.use(a.Money) READ a.Mode.ON:12",
                        "b.Use.kt.use(a.Money) READ a.Pair2.one:13",
                        "b.Use.kt.use(a.Money) CALL a.Pair2.copy(a.Money):14",
                        // An inline function runs its lambda in place.
                        "b.Use.kt.use(a.Money) CALL a.Text.kt.shout(kotlin.Int):15",
                        "b.Use.kt.use$local() CALL a.Text.kt.original():16",
                        "b.Use.kt.use(a.Money) CALL b.Use.kt.use$local():17",
                        "a.Money.<init>(kotlin.String) CALL a.Money.<init>(kotlin.Int):9");
    }

    @Test
    void registeringACallbackDoesNotCallIt() throws Exception {
        List<String> references = references(Map.of("Bus.kt", """
                package app

                class Bus { fun subscribe(handler: (String) -> Unit) {} }
                class Listener { fun on(message: String) {} }
                class Hub(val bus: Bus, val listener: Listener) {
                    fun connect() {
                        bus.subscribe { listener.on(it) }
                        bus.subscribe(listener::on)
                    }
                }
                """));

        assertThat(references)
                .contains(
                        "app.Hub.connect() CALL app.Bus.subscribe(kotlin.Function1):7",
                        "app.Hub.connect$lambda1() CALL app.Listener.on(kotlin.String):7",
                        "app.Hub.connect() CALLABLE_REFERENCE app.Listener.on(kotlin.String):8")
                .doesNotContain(
                        "app.Hub.connect() CALL app.Listener.on(kotlin.String):7",
                        "app.Hub.connect() CALL app.Listener.on(kotlin.String):8");
    }

    @Test
    void javaDeclarationsAreNamedAsJavaNamesThem() throws Exception {
        List<String> references = references(Map.of(
                "j/Repo.java",
                "package j; public class Repo { public static int size; public Repo() {} public String getName() { return \"\"; }"
                        + " public void setName(String n) {} public <T extends Comparable<T>> void save(T a, int[] b, String... c) {}"
                        + " public static class Row {} }",
                "Use.kt",
                """
                package app

                import j.Repo

                fun use() {
                    val repo = Repo()
                    repo.name = repo.name
                    repo.save("a", intArrayOf(), "b")
                    Repo.Row()
                    Repo.size
                }
                """));

        assertThat(references)
                .contains(
                        "app.Use.kt.use() CONSTRUCTION j.Repo.<init>():6",
                        "app.Use.kt.use() CALL j.Repo.getName():7",
                        "app.Use.kt.use() CALL j.Repo.setName(java.lang.String):7",
                        "app.Use.kt.use() CALL j.Repo.save(java.lang.Comparable,int[],java.lang.String[]):8",
                        "app.Use.kt.use() CONSTRUCTION j.Repo$Row.<init>():9",
                        "app.Use.kt.use() READ j.Repo.size:10");
    }

    @Test
    void incompleteEvidenceIsNeverResolved() throws Exception {
        write("Hub.kt", """
                package app

                import com.lib.Client

                fun one(value: String) {}
                fun many(value: Int) {}
                fun many(value: Long) {}
                class Hub(val client: Client) {
                    fun run() {
                        client.open()
                        one(client.name)
                        one(1)
                        many("x")
                        missing()
                    }
                }
                """);
        ModuleFacts facts = runtime.extract(List.of(module(List.of(), "Hub.kt")), () -> false)
                .getFirst();

        assertThat(facts.references())
                .filteredOn(reference -> reference.status() != ResolutionStatus.RESOLVED)
                .extracting(ReferencesTest::describe)
                .contains(
                        "app.Hub.client PROPERTY_TYPE com.lib.Client:8 UNRESOLVED",
                        "app.Hub.run() CALL open:10 UNRESOLVED",
                        "app.Hub.run() CALL app.Hub.kt.one(kotlin.String):12 INFERRED",
                        "app.Hub.run() CALL many:13 AMBIGUOUS",
                        "app.Hub.run() CALL missing:14 UNRESOLVED");
        ReferenceCounts counts = facts.counts();
        assertThat(counts.inferred()).isPositive();
        assertThat(counts.ambiguous()).isEqualTo(1);
        assertThat(counts.unresolved()).isGreaterThanOrEqualTo(4);
        assertThat(counts.resolved()).isPositive();
    }

    @Test
    void codeOfAPropertyIsACallableOfItsOwn() throws Exception {
        ModuleFacts facts = extract(Map.of("Settings.kt", """
                package app

                import kotlin.reflect.KProperty

                class Stored {
                    operator fun getValue(owner: Any?, property: KProperty<*>) = 1
                    operator fun setValue(owner: Any?, property: KProperty<*>, value: Int) {}
                }
                class Settings {
                    var port by Stored()
                    var name = ""
                        get() = field
                    var plain = 1
                }
                """), List.of());

        assertThat(facts.callables())
                .filteredOn(callable -> callable.kind() == CallableKind.ACCESSOR)
                .extracting(callable -> name(callable.key()) + " of "
                        + callable.enclosing().name() + " as "
                        + callable.aliases().stream().map(ReferencesTest::name).toList())
                .containsExactlyInAnyOrder(
                        "app.Settings.<get-port>() of port as [app.Settings.getPort()]",
                        "app.Settings.<set-port>(kotlin.Int) of port as [app.Settings.setPort(int)]",
                        "app.Settings.<get-name>() of name as [app.Settings.getName()]");
        assertThat(facts.properties())
                .filteredOn(property -> !property.aliases().isEmpty())
                .extracting(property -> property.key().name() + " as "
                        + property.aliases().stream().map(ReferencesTest::name).toList())
                .containsExactlyInAnyOrder(
                        "name as [app.Settings.setName(java.lang.String)]",
                        "plain as [app.Settings.getPlain(), app.Settings.setPlain(int)]");
        assertThat(describe(facts))
                .contains(
                        "app.Settings.<init>() CONSTRUCTION app.Stored.<init>():10",
                        "app.Settings.<get-port>() CALL app.Stored.getValue(kotlin.Any,kotlin.reflect.KProperty):10",
                        "app.Settings.<set-port>(kotlin.Int) CALL"
                                + " app.Stored.setValue(kotlin.Any,kotlin.reflect.KProperty,kotlin.Int):10")
                .noneMatch(reference -> reference.startsWith("app.Settings.<init>() CALL"));
    }

    @Test
    void javaSeesOneOverloadPerOmittedDefault() throws Exception {
        ModuleFacts facts = extract(Map.of("Job.kt", """
                package app

                class Job @JvmOverloads constructor(val id: Int, val name: String = "", val size: Long = 1) {
                    @JvmOverloads fun run(times: Int = 1, target: String, force: Boolean = false) {}
                    fun once(times: Int = 1) {}
                }
                class Options(val a: Int = 1, val b: Int = 2)
                """), List.of());

        assertThat(facts.callables())
                .extracting(callable -> callable.key().name() + " as "
                        + callable.aliases().stream()
                                .map(SymbolKey::parameterTypes)
                                .toList())
                .containsExactlyInAnyOrder(
                        "<init> as [[int, java.lang.String, long], [int, java.lang.String], [int]]",
                        "run as [[int, java.lang.String, boolean], [int, java.lang.String], [java.lang.String]]",
                        "once as [[int]]",
                        "<init> as [[int, int], []]");
    }

    @Test
    void onlyASuppliedLibraryProvesAnExternalType() throws Exception {
        Map<String, String> files = Map.of("Hub.kt", """
                package app

                import com.lib.Client

                class Hub(private val client: Client) { fun run() { client.open(); Client() } }
                """);
        assertThat(extract(files, List.of()).references()).noneMatch(SymbolReference::library);

        Path source = Files.createDirectories(root.resolve("lib/com/lib"));
        Files.writeString(
                source.resolve("Client.java"), "package com.lib; public class Client { public void open() {} }");
        assertThat(javax.tools.ToolProvider.getSystemJavaCompiler()
                        .run(null, null, null, source.resolve("Client.java").toString()))
                .isZero();

        assertThat(extract(files, List.of(root.resolve("lib").toString())).references())
                .filteredOn(SymbolReference::library)
                .extracting(ReferencesTest::describe)
                .containsExactlyInAnyOrder(
                        "app.Hub.client PROPERTY_TYPE com.lib.Client:5",
                        "app.Hub.<init>(com.lib.Client) CONSTRUCTOR_PARAMETER com.lib.Client:5",
                        "app.Hub.run() CALL com.lib.Client.open():5",
                        "app.Hub.run() CONSTRUCTION com.lib.Client.<init>():5");
    }

    private List<String> references(Map<String, String> files) throws IOException {
        return describe(extract(files, List.of()));
    }

    private ModuleFacts extract(Map<String, String> files, List<String> classpath) throws IOException {
        for (Map.Entry<String, String> file : files.entrySet()) write(file.getKey(), file.getValue());
        ModuleFacts facts = runtime.extract(
                        List.of(module(classpath, files.keySet().toArray(String[]::new))), () -> false)
                .getFirst();
        assertThat(facts.failedSources()).as(facts.diagnostics().toString()).isEmpty();
        return facts;
    }

    private FrontendModule module(List<String> classpath, String... files) {
        List<SourceFile> sources = java.util.Arrays.stream(files)
                .map(file -> new SourceFile(file.endsWith(".kt") ? Language.KOTLIN : Language.JAVA, file, null))
                .toList();
        return new FrontendModule("m", root.toString(), sources, List.of(), classpath, FrontendSettings.UNKNOWN);
    }

    private void write(String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static List<String> describe(ModuleFacts facts) {
        return facts.references().stream().map(ReferencesTest::describe).toList();
    }

    private static String describe(SymbolReference reference) {
        return name(reference.from()) + " " + reference.kind() + " "
                + (reference.target() == null ? reference.text() : name(reference.target())) + ":"
                + reference.location().line()
                + (reference.status() == ResolutionStatus.RESOLVED ? "" : " " + reference.status());
    }

    private static String name(SymbolKey key) {
        return (key.owner().isEmpty() ? "" : key.owner() + ".")
                + (key.receiver() == null ? "" : key.receiver() + ".")
                + key.name()
                + switch (key.kind()) {
                    case CALLABLE -> "(" + String.join(",", key.parameterTypes()) + ")";
                    default -> "";
                };
    }
}
