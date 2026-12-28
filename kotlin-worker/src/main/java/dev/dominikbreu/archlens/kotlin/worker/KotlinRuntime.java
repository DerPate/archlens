package dev.dominikbreu.archlens.kotlin.worker;

import static org.jetbrains.kotlin.analysis.api.standalone.StandaloneAnalysisAPISessionBuilderKt.disposeGlobalStandaloneApplicationServices;

import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import dev.dominikbreu.archlens.extractor.frontend.FrontendDiagnostic;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.Severity;
import dev.dominikbreu.archlens.extractor.frontend.SourceFile;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import kotlin.Unit;
import org.jetbrains.kotlin.analysis.api.session.KaSessionProvider;
import org.jetbrains.kotlin.analysis.api.standalone.StandaloneAnalysisAPISession;
import org.jetbrains.kotlin.analysis.api.standalone.StandaloneAnalysisAPISessionBuilder;
import org.jetbrains.kotlin.analysis.project.structure.builder.KtLibraryModuleBuilder;
import org.jetbrains.kotlin.analysis.project.structure.builder.KtSdkModuleBuilder;
import org.jetbrains.kotlin.analysis.project.structure.builder.KtSourceModuleBuilder;
import org.jetbrains.kotlin.config.ApiVersion;
import org.jetbrains.kotlin.config.LanguageVersion;
import org.jetbrains.kotlin.config.LanguageVersionSettingsImpl;
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms;
import org.jetbrains.kotlin.psi.KtFile;

/**
 * The process's one Kotlin compiler runtime. Every extraction builds its projects from the given
 * modules alone and disposes them before it returns; only compiler infrastructure survives.
 */
final class KotlinRuntime implements AutoCloseable {
    private static final String STANDARD_LIBRARY = "kotlin-stdlib.jar";

    private final Path standardLibrary;

    private KotlinRuntime(Path standardLibrary) {
        this.standardLibrary = standardLibrary;
    }

    /**
     * Prepares the runtime.
     *
     * @param home directory for files the compiler needs on disk
     */
    static KotlinRuntime create(Path home) throws IOException {
        Path library = home.resolve(STANDARD_LIBRARY);
        try (InputStream content = KotlinRuntime.class.getResourceAsStream("/platform/" + STANDARD_LIBRARY)) {
            // A worker that was killed leaves its copy behind.
            Files.copy(Objects.requireNonNull(content, STANDARD_LIBRARY), library, StandardCopyOption.REPLACE_EXISTING);
        }
        return new KotlinRuntime(library);
    }

    /** Stops the compiler's threads. Nothing can be extracted afterwards. */
    @Override
    public void close() {
        disposeGlobalStandaloneApplicationServices();
    }

    /**
     * Extracts the Kotlin declarations of all modules.
     *
     * @param modules modules of the workspace
     * @param cancelled asked between files
     * @return one result per module with Kotlin files
     * @throws CancellationException if cancelled
     */
    List<ModuleFacts> extract(List<FrontendModule> modules, BooleanSupplier cancelled) {
        List<ModuleFacts> facts = new ArrayList<>();
        for (List<FrontendModule> project : projects(modules)) {
            if (project.stream()
                    .anyMatch(module -> !module.pathsIn(Language.KOTLIN).isEmpty())) {
                try {
                    facts.addAll(extractProject(project, cancelled));
                } catch (CancellationException cancellation) {
                    throw cancellation;
                } catch (RuntimeException | LinkageError | StackOverflowError failure) {
                    // The other projects have nothing to do with it.
                    failure.printStackTrace(System.err);
                    project.stream()
                            .filter(module -> !module.pathsIn(Language.KOTLIN).isEmpty())
                            .map(module -> ModuleFacts.failed(module, Language.KOTLIN, "Analysis failed: " + failure))
                            .forEach(facts::add);
                }
            }
        }
        return facts;
    }

    /**
     * Joins modules that see each other. Visibility between the modules of a project is mutual, which
     * the compiler does not accept between separate modules, so such a group is analyzed as one.
     */
    private static Collection<List<FrontendModule>> projects(List<FrontendModule> modules) {
        Map<String, FrontendModule> byId = new LinkedHashMap<>();
        modules.forEach(module -> byId.put(module.id(), module));
        Map<String, Set<String>> related = new HashMap<>();
        for (FrontendModule module : modules) {
            for (String other : module.visibleModules()) {
                related.computeIfAbsent(module.id(), _ -> new LinkedHashSet<>()).add(other);
                related.computeIfAbsent(other, _ -> new LinkedHashSet<>()).add(module.id());
            }
        }
        List<List<FrontendModule>> projects = new ArrayList<>();
        while (!byId.isEmpty()) {
            List<FrontendModule> project = new ArrayList<>();
            List<String> open = new ArrayList<>(List.of(byId.keySet().iterator().next()));
            while (!open.isEmpty()) {
                String id = open.removeLast();
                FrontendModule module = byId.remove(id);
                if (module == null) continue;
                project.add(module);
                open.addAll(related.getOrDefault(id, Set.of()));
            }
            projects.add(project);
        }
        return projects;
    }

    /** Where an approved file belongs. */
    private record Origin(FrontendModule module, String path) {}

    private List<ModuleFacts> extractProject(List<FrontendModule> modules, BooleanSupplier cancelled) {
        Map<String, FactCollector> collectors = new LinkedHashMap<>();
        for (FrontendModule module : modules) {
            if (!module.pathsIn(Language.KOTLIN).isEmpty()) {
                collectors.put(module.id(), new FactCollector(module.id(), module.pathsIn(Language.KOTLIN)));
            }
        }
        LanguageVersion version = languageVersion(modules, collectors.values());
        var lifetime = Disposer.newDisposable("kotlin-job");
        try {
            Map<VirtualFile, Origin> origins = new HashMap<>();
            StandaloneAnalysisAPISession session = open(modules, version, origins, lifetime);
            KaSessionProvider analyzer = KaSessionProvider.Companion.getInstance(session.getProject());
            Declared declared = new Declared();
            Map<KtFile, FileFacts> found = new LinkedHashMap<>();
            for (List<PsiFile> files : session.getModulesWithFiles().values()) {
                for (PsiFile file : files) {
                    Origin origin = origins.get(file.getVirtualFile());
                    if (origin == null || !(file instanceof KtFile source)) continue;
                    FactCollector collector = collectors.get(origin.module().id());
                    // One session per file: the compiler may drop what it no longer needs in between.
                    collector.attempt(origin.path(), cancelled, () -> {
                        FileFacts facts = analyzer.analyze(
                                source,
                                analysis ->
                                        new DeclarationExtractor(analysis, source, origin.path(), declared).extract());
                        found.put(source, facts);
                    });
                }
            }
            // References need the names of all declarations, in whatever file they are.
            found.forEach((source, facts) -> {
                Origin origin = origins.get(source.getVirtualFile());
                FactCollector collector = collectors.get(origin.module().id());
                collector.attempt(origin.path(), cancelled, () -> {
                    analyzer.analyze(source, analysis -> {
                        new ReferenceExtractor(analysis, declared, source, origin.path()).extractInto(facts);
                        return null;
                    });
                    collector.add(origin.path(), facts);
                });
            });
        } finally {
            Disposer.dispose(lifetime);
        }
        return collectors.values().stream().map(FactCollector::facts).toList();
    }

    private StandaloneAnalysisAPISession open(
            List<FrontendModule> modules,
            LanguageVersion version,
            Map<VirtualFile, Origin> origins,
            com.intellij.openapi.Disposable lifetime) {
        var builder = new StandaloneAnalysisAPISessionBuilder(lifetime, false);
        builder.buildKtModuleProvider(provider -> {
            var platform = JvmPlatforms.INSTANCE.getDefaultJvmPlatform();
            provider.setPlatform(platform);
            var environment = provider.getCoreApplicationEnvironment();

            var jdk = new KtSdkModuleBuilder(environment, provider.getProject());
            jdk.setPlatform(platform);
            jdk.setLibraryName("jdk");
            jdk.addBinaryRootsFromJdkHome(Path.of(System.getProperty("java.home")), true);

            var libraries = new KtLibraryModuleBuilder(environment, provider.getProject(), false);
            libraries.setPlatform(platform);
            libraries.setLibraryName("libraries");
            libraries.addBinaryRoots(libraries(modules));

            var source = new KtSourceModuleBuilder(environment, provider.getProject());
            source.setPlatform(platform);
            source.setModuleName("main");
            source.setLanguageVersionSettings(
                    new LanguageVersionSettingsImpl(version, ApiVersion.createByLanguageVersion(version)));
            source.addRegularDependency(jdk.build());
            source.addRegularDependency(libraries.build());
            for (FrontendModule module : modules) {
                for (SourceFile approved : module.sources()) {
                    String path =
                            Path.of(module.root(), approved.path()).toString().replace('\\', '/');
                    VirtualFile file = environment.getLocalFileSystem().findFileByPath(path);
                    // An unreadable file stays without facts and is reported as failed.
                    if (file == null || origins.putIfAbsent(file, new Origin(module, approved.path())) != null) {
                        continue;
                    }
                    source.addSourceVirtualFile(file);
                }
            }
            provider.addModule(source.build());
            return Unit.INSTANCE;
        });
        return builder.build();
    }

    /** Lists the supplied libraries, and the bundled standard library unless they include one. */
    private Set<Path> libraries(List<FrontendModule> modules) {
        Set<Path> libraries = new LinkedHashSet<>();
        for (FrontendModule module : modules) {
            module.classpath().forEach(entry -> libraries.add(Path.of(entry)));
        }
        boolean supplied = libraries.stream()
                .map(library -> String.valueOf(library.getFileName()))
                .anyMatch(name -> name.matches("kotlin-stdlib(-\\d.*)?\\.jar"));
        if (!supplied) libraries.add(standardLibrary);
        return libraries;
    }

    /**
     * Uses the newest version the modules ask for, or the compiler's own if none does. A version that the
     * compiler no longer accepts is replaced by the closest one.
     */
    private static LanguageVersion languageVersion(List<FrontendModule> modules, Collection<FactCollector> collectors) {
        List<LanguageVersion> used = new ArrayList<>();
        for (FrontendModule module : modules) {
            String declared = module.settings().languageVersion();
            if (declared == null) continue;
            LanguageVersion version = LanguageVersion.fromVersionString(declared);
            if (version == null) {
                version = LanguageVersion.LATEST_STABLE;
            } else if (version.isUnsupported()) {
                version = LanguageVersion.FIRST_SUPPORTED;
            }
            used.add(version);
            if (version.getVersionString().equals(declared)) continue;
            FrontendDiagnostic replaced = new FrontendDiagnostic(
                    Severity.INFO,
                    "language-version",
                    "The compiler does not support Kotlin " + declared + "; analyzed as Kotlin "
                            + version.getVersionString(),
                    null);
            collectors.stream()
                    .filter(collector -> collector.module().equals(module.id()))
                    .forEach(collector -> collector.add(replaced));
        }
        return used.stream().max(Comparator.naturalOrder()).orElse(LanguageVersion.LATEST_STABLE);
    }

    /** Gathers the results of one module. */
    private static final class FactCollector {
        private final String module;
        private final Set<String> missing;
        private final FileFacts all = new FileFacts();
        private final List<String> failed = new ArrayList<>();

        private FactCollector(String module, List<String> files) {
            this.module = module;
            this.missing = new LinkedHashSet<>(files);
        }

        private String module() {
            return module;
        }

        private void add(FrontendDiagnostic diagnostic) {
            all.diagnostics.add(diagnostic);
        }

        private void add(String file, FileFacts facts) {
            missing.remove(file);
            all.addAll(facts);
            // What could be read is kept, but nobody must take the file for covered.
            if (facts.diagnostics.stream().anyMatch(found -> found.severity() == Severity.ERROR)) failed.add(file);
        }

        /** Runs a step for one file, which alone is lost if it fails. */
        private void attempt(String file, BooleanSupplier cancelled, Runnable step) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            try {
                step.run();
            } catch (RuntimeException | LinkageError | StackOverflowError failure) {
                failure.printStackTrace(System.err);
                fail(file, "Extraction failed: " + failure);
            }
        }

        private void fail(String file, String reason) {
            missing.remove(file);
            failed.add(file);
            add(new FrontendDiagnostic(Severity.ERROR, "source-failure", reason, new SourceLocation(file, 0)));
        }

        private ModuleFacts facts() {
            List.copyOf(missing).forEach(file -> fail(file, "The file could not be read"));
            return new ModuleFacts(
                    module,
                    Language.KOTLIN,
                    all.types,
                    all.callables,
                    all.properties,
                    all.references,
                    all.counts,
                    all.invocations,
                    all.flows,
                    all.mains,
                    failed,
                    all.diagnostics);
        }
    }
}
