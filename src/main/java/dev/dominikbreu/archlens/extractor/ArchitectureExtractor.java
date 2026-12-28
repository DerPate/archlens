package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.build.BuildMetadataService;
import dev.dominikbreu.archlens.build.BuildModule;
import dev.dominikbreu.archlens.build.BuildProject;
import dev.dominikbreu.archlens.extractor.IndexRun.Stage;
import dev.dominikbreu.archlens.extractor.frontend.ExtractionSession;
import dev.dominikbreu.archlens.extractor.frontend.FrontendDiagnostic;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModules;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.LanguageFrontend;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.Severity;
import dev.dominikbreu.archlens.extractor.kotlin.KotlinFrontend;
import dev.dominikbreu.archlens.extractor.kotlin.KotlinWorker;
import dev.dominikbreu.archlens.extractor.objectflow.ObjectFlowIndex;
import dev.dominikbreu.archlens.extractor.objectflow.ObjectFlowIndexBuilder;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceFactIndex;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceFactIndexBuilder;
import dev.dominikbreu.archlens.io.ReadBoundary;
import dev.dominikbreu.archlens.model.*;
import dev.dominikbreu.archlens.model.ids.AppId;
import dev.dominikbreu.archlens.scanner.SpoonScanner;
import dev.dominikbreu.archlens.tracing.Spans;
import io.opentelemetry.api.trace.Span;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import spoon.Launcher;
import spoon.reflect.CtModel;
import spoon.reflect.declaration.CtType;

/**
 * Coordinates source scanning, framework extraction, dependency extraction, and model enrichment.
 */
public class ArchitectureExtractor {
    private static final Logger LOG = LoggerFactory.getLogger(ArchitectureExtractor.class);

    /** Technology label for non-Boot Spring applications. */
    static final String SPRING = "spring";

    /** Technology label for Spring Boot applications. */
    static final String SPRING_BOOT = "spring-boot";

    /** Technology label for Java EE and Jakarta EE applications. */
    static final String JAVAEE = "javaee";

    /** Technology label for Quarkus applications. */
    static final String QUARKUS = "quarkus";

    /** Fallback technology label for recognized Java build modules. */
    private static final String JAVA = "java";

    /** Technology label for modules whose production sources are all Kotlin. */
    private static final String KOTLIN = "kotlin";

    /** Adds configured source roots to Spoon launchers and reads Maven packaging metadata. */
    private final SpoonScanner scanner = new SpoonScanner();

    /** Extracts Quarkus, JAX-RS, CDI, and MicroProfile constructs. */
    private final QuarkusExtractor quarkusExtractor = new QuarkusExtractor();

    /** Extracts Java EE and Jakarta EE components and entrypoints. */
    private final JavaEEExtractor javaEEExtractor = new JavaEEExtractor();

    /** Extracts framework-independent Java components when no supported framework is detected. */
    private final GenericJavaExtractor genericJavaExtractor = new GenericJavaExtractor();

    /** Groups extracted components into inferred runtime containers. */
    private final ContainerInferrer containerInferrer = new ContainerInferrer();

    /** Classifies child modules inside deployment units by their extracted contents. */
    private final InternalModuleClassifier moduleClassifier = new InternalModuleClassifier();

    /** Extracts and links CDI event-bus producers and consumers. */
    private final EventBusExtractor eventBusExtractor = new EventBusExtractor();

    /** Infers bounded runtime flows from each workflow-root entrypoint. */
    private final RuntimeFlowInferrer runtimeFlowInferrer = new RuntimeFlowInferrer();

    /** Resolves channel brokers and topics from application properties. */
    private final MessagingConfigResolver messagingConfigResolver = new MessagingConfigResolver();

    /** Adds external systems implied by outbound component interfaces. */
    private final ExternalSystemInferrer externalSystemInferrer = new ExternalSystemInferrer();

    /** Traces entrypoint data through calls, fields, and architectural sinks. */
    private final DataFlowTracer dataFlowTracer = new DataFlowTracer();

    /** Detects Maven and Gradle projects and their constituent modules. */
    private final BuildMetadataService buildMetadataService = new BuildMetadataService();

    /** Builds reusable source-level method, field, annotation, and code-flow facts. */
    private final SourceFactIndexBuilder sourceFactIndexBuilder = new SourceFactIndexBuilder();

    /** Extracts persistence units, data sources, entities, and their usage relationships. */
    private final PersistenceTopologyExtractor persistenceTopologyExtractor = new PersistenceTopologyExtractor();

    /** Substitutes application configuration values into extracted architecture metadata. */
    private final ConfigPropertyResolver configPropertyResolver = new ConfigPropertyResolver();

    /** Extracts annotation- and descriptor-defined transaction policies. */
    private final TransactionPolicyExtractor transactionPolicyExtractor = new TransactionPolicyExtractor();

    /** Analyzes Kotlin sources, or {@code null} to leave them out. */
    private final KotlinWorker kotlinWorker;

    /** Creates an extractor that leaves Kotlin sources out. */
    public ArchitectureExtractor() {
        this(null);
    }

    /**
     * Creates an extractor for Java and Kotlin.
     *
     * @param kotlinWorker process that analyzes Kotlin sources; it is started only if there are any
     */
    public ArchitectureExtractor(KotlinWorker kotlinWorker) {
        this.kotlinWorker = kotlinWorker;
    }

    /**
     * Extracts an architecture model from one or more project roots.
     *
     * @param projectPaths project or workspace roots to analyze
     * @return extracted architecture model
     * @throws IllegalArgumentException if a root does not exist, or leaves its Git checkout through a
     *     symbolic link
     */
    public ArchitectureModel extract(List<String> projectPaths) {
        return extract(projectPaths, List.of());
    }

    /**
     * Extracts an architecture model, resolving Kotlin types against supplied libraries as well.
     *
     * @param projectPaths project or workspace roots to analyze
     * @param classpath absolute paths of JARs or class directories, which are only read by the Kotlin
     *     analysis
     * @return extracted architecture model
     * @throws IllegalArgumentException if a root or library does not exist, or a root leaves its Git
     *     checkout through a symbolic link
     */
    public ArchitectureModel extract(List<String> projectPaths, List<String> classpath) {
        return extract(projectPaths, classpath, new IndexRun());
    }

    /**
     * Extracts an architecture model as part of a run that can be watched and cancelled. The model's report
     * says what was covered.
     *
     * @param projectPaths project or workspace roots to analyze
     * @param classpath absolute paths of JARs or class directories, which are only read by the Kotlin
     *     analysis
     * @param run told about progress and asked whether to go on
     * @return extracted architecture model
     * @throws IllegalArgumentException if a root or library does not exist, or a root leaves its Git
     *     checkout through a symbolic link
     * @throws java.util.concurrent.CancellationException if the run was cancelled
     */
    public ArchitectureModel extract(List<String> projectPaths, List<String> classpath, IndexRun run) {
        for (String entry : classpath) {
            File library = new File(entry);
            if (!library.isAbsolute() || !library.isDirectory() && !(library.isFile() && entry.endsWith(".jar"))) {
                throw new IllegalArgumentException(
                        "Classpath entry is not the absolute path of a JAR or class directory: " + entry);
            }
        }
        return ReadBoundary.within(projectPaths, () -> extractWithin(projectPaths, classpath, run));
    }

    /**
     * Names the workspace that a list of projects forms.
     *
     * @param projectPaths project roots as passed to {@link #extract}
     * @return the model's workspace path
     */
    public static String workspacePath(List<String> projectPaths) {
        return String.join(",", projectPaths);
    }

    /** Runs every extraction pass; all file reads happen inside the caller's read boundary. */
    private ArchitectureModel extractWithin(List<String> projectPaths, List<String> classpath, IndexRun run) {
        ArchitectureModel model = new ArchitectureModel(workspacePath(projectPaths));
        Spans.traced("extract", () -> {
            Span.current().setAttribute("workspace-path", model.workspacePath);
            run.enter(Stage.DISCOVERY);
            model.report.classpathEntries = classpath.size();
            List<BuildProject> projects = projectPaths.stream()
                    .map(path -> buildMetadataService.detect(new File(path)))
                    .toList();
            List<ModuleWork> modules = collectAllModules(projects, model);
            startKotlinWorker(modules);
            run.enter(Stage.JAVA_SCAN);
            Spans.traced("pass1-scan", () -> pass1Scan(modules, model, run));
            run.enter(Stage.DECLARATIONS);
            Spans.traced("pass2-enrichment", () -> link(projects, classpath, modules, model, run));
            run.enter(Stage.DATA_FLOW);
            ModelIndex modelIndex = ModelIndex.build(model);
            Spans.traced("pass2c-dataflow", () -> pass2cDataflow(model, modelIndex));
            run.enter(Stage.RUNTIME);
            Spans.traced("pass3-4-runtime", () -> pass34Runtime(model, modelIndex));
        });
        return model;
    }

    /** Lets the compiler start while Java is scanned. Whether that worked shows when it is needed. */
    private void startKotlinWorker(List<ModuleWork> modules) {
        if (kotlinWorker == null
                || modules.stream()
                        .allMatch(work -> work.module().kotlinSources().isEmpty())) return;
        try {
            kotlinWorker.start();
        } catch (IOException failure) {
            LOG.debug("The Kotlin worker did not start", failure);
        }
    }

    /** Phase 1: lightweight scan of all modules, then components + entrypoints of each. */
    private void pass1Scan(List<ModuleWork> modules, ArchitectureModel model, IndexRun run) {
        int scanned = 0;
        for (ModuleWork work : modules) {
            run.step(scanned++, modules.size(), work.module().name());
            work.ctModel = buildCtModel(work, "pass1-scan");
        }
        RepositoryTypes repositories = new RepositoryTypes(modules.stream()
                .<CtType<?>>flatMap(work -> work.ctModel.getAllTypes().stream())
                .toList());
        for (ModuleWork work : modules) {
            run.check();
            CtModel ctModel = work.ctModel;
            Collection<CtType<?>> types = ctModel.getAllTypes();
            String tech = detectTechnology(types, work.module());
            work.app().technology = tech;

            if ("internal_module".equals(work.app().role)) {
                work.app().role = moduleClassifier.classify(types, work.app());
            }

            int sitesBefore = model.outboundSinkSites.size();
            dispatchExtractors(types, model, work.app().id, work.module(), tech, repositories);
            JavaCallables.identify(types, model, work.app().id);
            markPrimaryMain(model, work);
            persistenceTopologyExtractor.extract(work.module(), types, model, work.app().id);
            File resources = new File(work.module().root(), "src/main/resources");
            Map<String, PropertyFileReader.PropertyEntry> flatProperties = PropertyFileReader.readAll(resources);
            configPropertyResolver.resolve(flatProperties, work.app().id, model);

            Map<String, MessagingConfigResolver.ChannelConfig> resolved =
                    messagingConfigResolver.resolve(flatProperties);
            applyMessagingBrokers(model, work.app().id, resolved);
            new MessagingTopicResolver(15).resolve(model, ctModel, sitesBefore);
        }
        eventBusExtractor.linkCrossModuleEvents(model);
        Span.current().setAttribute("modules", modules.size());
    }

    /** Marks the Java main method the module's build starts. */
    private void markPrimaryMain(ArchitectureModel model, ModuleWork work) {
        String mainClass = work.module().mainClass();
        if (mainClass == null) return;
        for (Entrypoint entrypoint : model.entrypoints) {
            if (entrypoint.type == EntrypointType.MAIN_METHOD
                    && mainClass.equals(entrypoint.componentId.qualifiedName())
                    && work.app().componentIds.contains(entrypoint.componentId)) entrypoint.primary = true;
        }
    }

    /** Registers the declarations of all modules, then relates components on that basis. */
    private void link(
            List<BuildProject> projects,
            List<String> classpath,
            List<ModuleWork> modules,
            ArchitectureModel model,
            IndexRun run) {
        List<FrontendModule> inputs = FrontendModules.of(projects, classpath);
        Map<String, String> idByRoot = new HashMap<>();
        inputs.forEach(input -> idByRoot.put(input.root(), input.id()));
        Map<AppId, String> moduleByApp = new HashMap<>();
        Map<String, CtModel> spoonModels = new HashMap<>();
        Map<String, List<FrontendDiagnostic>> javaProblems = new HashMap<>();
        Map<String, ModuleWork> workByModule = new HashMap<>();
        for (ModuleWork work : modules) {
            String id = idByRoot.get(
                    work.module().root().toPath().toAbsolutePath().normalize().toString());
            moduleByApp.put(work.app().id, id);
            spoonModels.put(id, work.ctModel);
            javaProblems.put(id, work.javaProblems);
            workByModule.put(id, work);
        }
        // A module dropped for its duplicate name has no application to attribute declarations to.
        inputs = inputs.stream()
                .filter(input -> spoonModels.containsKey(input.id()))
                .toList();
        List<LanguageFrontend> frontends = new ArrayList<>(List.of(new JavaFrontend(spoonModels, javaProblems)));
        if (kotlinWorker != null) frontends.add(new KotlinFrontend(kotlinWorker));
        Map<String, FrontendModule> inputById = new HashMap<>();
        inputs.forEach(input -> inputById.put(input.id(), input));
        List<FrontendModule> known = inputs;
        run.interruptibly(() -> ExtractionSession.run(known, frontends, extraction -> {
            run.enter(Stage.LINKING);
            // Java may depend on Kotlin components, so they come first.
            WorkspaceSymbols symbols = new WorkspaceSymbols(
                    extraction.registry(), moduleByApp, KotlinComponents.collisions(model, extraction.facts()));
            KotlinComponents kotlin = new KotlinComponents(model, symbols);
            for (ModuleFacts facts : extraction.facts()) {
                ModuleWork work = workByModule.get(facts.module());
                warnAboutFailures(facts, work, model);
                Set<String> conflicts = facts.language() == Language.KOTLIN
                        ? kotlin.add(facts, work.app(), work.module().mainClass())
                        : Set.of();
                RunCoverage.add(facts, inputById.get(facts.module()), work.app().name, model.report, conflicts);
            }
            pass2Enrichment(modules, model, symbols, run);
            run.check();
            new KotlinLinker(model, symbols, extraction.facts(), run).link();
            return model;
        }));
        RunCoverage.describe(model.report, kotlinWorker);
    }

    /** Names the module whose results are incomplete and the first reason; the log has the rest. */
    private void warnAboutFailures(ModuleFacts facts, ModuleWork work, ArchitectureModel model) {
        if (facts.failedSources().isEmpty()) return;
        String reason = facts.diagnostics().stream()
                .filter(diagnostic -> diagnostic.severity() == Severity.ERROR)
                .map(FrontendDiagnostic::message)
                .findFirst()
                .orElse("unknown reason");
        model.warnings.add(
                facts.failedSources().size() + " " + facts.language().name().toLowerCase(Locale.ROOT) + " file(s) of "
                        + work.app().name + " could not be analyzed completely: " + reason);
    }

    /** Phase 2: enrich the component registry using the pass-1 Spoon models. */
    private void pass2Enrichment(
            List<ModuleWork> modules, ArchitectureModel model, WorkspaceSymbols symbols, IndexRun run) {
        if (modules.size() > 1) {
            for (ModuleWork work : modules) symbols.calls(work.app().id, JavaCallables.calledMethods(work.ctModel));
        }
        int linked = 0;
        for (ModuleWork work : modules) {
            run.step(linked++, modules.size(), work.module().name());
            CtModel ctModel = work.ctModel;
            extractDependencies(ctModel, model, work.module(), symbols);
            SourceFactIndex sourceFacts = sourceFactIndexBuilder.build(
                    ctModel, work.module().name(), work.module().sourceRoots().size());
            Span.current().setAttribute("sourceFactTypes." + work.module().name(), sourceFacts.typeCount());
            transactionPolicyExtractor.extract(sourceFacts, model, work.app().id, work.module());
            JavaCallables.identify(ctModel.getAllTypes(), model, work.app().id);
            ObjectFlowIndex objectFlowIndex = new ObjectFlowIndexBuilder().build(ctModel, model, sourceFacts);
            new CallGraphExtractor(objectFlowIndex, sourceFacts, symbols).extract(ctModel, model);
            new TransactionPolicyPostProcessor().apply(model);
            work.ctModel = null;
        }
        Span.current().setAttribute("modules", modules.size());
    }

    /** Pass 2c: data-flow tracing — parameter propagation to sinks. */
    private void pass2cDataflow(ArchitectureModel model, ModelIndex modelIndex) {
        List<DataFlowPath> paths = dataFlowTracer.trace(model, modelIndex);
        model.dataFlowPaths.addAll(paths);
        Span.current().setAttribute("paths-found", paths.size());
    }

    /** Pass 3-4: container inference + runtime flows. */
    private void pass34Runtime(ArchitectureModel model, ModelIndex modelIndex) {
        model.containers.addAll(containerInferrer.infer(model.components));
        externalSystemInferrer.infer(model);
        for (Entrypoint entrypoint : model.entrypoints) {
            RuntimeFlow flow = runtimeFlowInferrer.infer(entrypoint, 5, model, modelIndex);
            if (flow != null) {
                model.runtimeFlows.add(flow);
            }
        }
        new TransactionScopeInferrer().infer(model);
    }

    /**
     * Builds a no-classpath Spoon model for one module and attributes its work to an extraction phase.
     * A module without Java yields an empty model without a scan, so that its resources are still read.
     */
    private CtModel buildCtModel(ModuleWork work, String phase) {
        BuildModule module = work.module();
        if (module.javaSources().isEmpty()) return new Launcher().getModel();
        return Spans.traced("ctmodel.build", () -> {
            Span.current().setAttribute("phase", phase);
            Span.current().setAttribute("module", module.name());
            Span.current().setAttribute("source-roots", module.sourceRoots().size());
            Launcher launcher = new Launcher();
            launcher.getEnvironment().setNoClasspath(true);
            launcher.getEnvironment().setAutoImports(true);
            launcher.getEnvironment().setComplianceLevel(25);
            launcher.getEnvironment().setShouldCompile(false);
            scanner.addSourceRoots(launcher, module);
            try {
                launcher.buildModel();
                work.javaProblems = JavaProblems.in(launcher);
                return launcher.getModel();
            } catch (RuntimeException | StackOverflowError failure) {
                // The other modules are still worth having.
                LOG.warn("Cannot read the Java sources of {}", module.name(), failure);
                work.javaProblems = List.of(JavaProblems.wholeModule(failure));
                return new Launcher().getModel();
            }
        });
    }

    /** Runs dependency extraction under a module-labelled tracing span. */
    private void extractDependencies(
            CtModel ctModel, ArchitectureModel model, BuildModule module, WorkspaceSymbols symbols) {
        Spans.traced("dependency.extract", () -> {
            Span.current().setAttribute("module", module.name());
            new DependencyExtractor(symbols).extract(ctModel, model);
        });
    }

    /** Holds a module's application entry and its temporary pass-1 Spoon model between extraction phases. */
    private static final class ModuleWork {
        private final AppEntry app;
        private final BuildModule module;
        private CtModel ctModel;
        /** What Spoon could not read; an entry without location stands for the whole module. */
        private List<FrontendDiagnostic> javaProblems = List.of();

        private ModuleWork(AppEntry app, BuildModule module) {
            this.app = app;
            this.module = module;
        }

        /** Returns the architecture application registered for this module. */
        private AppEntry app() {
            return app;
        }

        /** Returns the detected build module to scan. */
        private BuildModule module() {
            return module;
        }
    }

    /** Detects all requested projects and registers their modules in stable input order. */
    private List<ModuleWork> collectAllModules(List<BuildProject> projects, ArchitectureModel model) {
        List<ModuleWork> result = new ArrayList<>();
        for (BuildProject project : projects) {
            collectProjectModules(project, model, result);
        }
        return result;
    }

    /** Registers an optional WAR parent followed by every detected child or standalone module. */
    private void collectProjectModules(BuildProject project, ArchitectureModel model, List<ModuleWork> result) {
        List<BuildModule> modules = project.modules();
        registerWarParent(project, modules, model);
        for (BuildModule module : modules) {
            registerModule(module, model, result);
        }
    }

    /**
     * Pre-registers a WAR parent when all modules share the same parent name and the project root
     * has WAR packaging — mirrors the old Maven parent-pom handling.
     */
    private void registerWarParent(BuildProject project, List<BuildModule> modules, ArchitectureModel model) {
        if (modules.isEmpty()) return;
        String sharedParent = modules.getFirst().parentName();
        if (sharedParent == null || !modules.stream().allMatch(m -> sharedParent.equals(m.parentName()))) return;
        String rootPackaging = detectMavenPackagingType(project.root().getAbsolutePath());
        if (!"war".equals(rootPackaging)) return;
        AppId parentId = AppId.of(sharedParent);
        if (model.applications.stream().anyMatch(a -> a.id.equals(parentId))) return;
        AppEntry parent = new AppEntry();
        parent.id = parentId;
        parent.name = sharedParent;
        parent.rootPath = project.root().getAbsolutePath();
        parent.packagingType = rootPackaging;
        parent.role = "deployment_unit";
        model.applications.add(parent);
    }

    /** Registers a unique module and marks it internal when its parent is a WAR deployment unit. */
    private void registerModule(BuildModule module, ArchitectureModel model, List<ModuleWork> result) {
        AppEntry app = buildAppEntry(module);
        if (model.applications.stream().anyMatch(a -> a.id.equals(app.id))) {
            model.report.diagnostics.add(new IndexReport.Diagnostic(
                    module.name(),
                    null,
                    "warning",
                    "excluded-module",
                    "Another module has the same name, so this one was left out: "
                            + module.root().getAbsolutePath(),
                    null,
                    0));
            return;
        }
        app.role = "deployment_unit";

        // Assign internal_module role when parent is a WAR deployment unit
        if (module.parentName() != null) {
            model.applications.stream()
                    .filter(a -> a.name.equals(module.parentName()) && "war".equals(a.packagingType))
                    .findFirst()
                    .ifPresent(parent -> {
                        app.role = "internal_module";
                        app.parentAppId = parent.id;
                    });
        }

        model.applications.add(app);
        result.add(new ModuleWork(app, module));
    }

    /** Converts build-module identity, root, and packaging metadata into an application entry. */
    private AppEntry buildAppEntry(BuildModule module) {
        AppEntry app = new AppEntry();
        app.id = AppId.of(module.name());
        app.name = module.name();
        app.rootPath = module.root().getAbsolutePath();
        app.packagingType = module.packagingType();
        return app;
    }

    /** Runs the detected framework extractor, then the framework-independent event-bus pass. */
    private void dispatchExtractors(
            Collection<CtType<?>> types,
            ArchitectureModel model,
            AppId appId,
            BuildModule module,
            String tech,
            RepositoryTypes repositories) {
        switch (tech) {
            case SPRING_BOOT, SPRING ->
                new SpringExtractor(new SpringConfigResolver().resolve(module.root()))
                        .extract(types, model, appId, repositories);
            case JAVAEE -> javaEEExtractor.extract(types, model, appId);
            case QUARKUS -> quarkusExtractor.extract(types, model, appId);
            default -> genericJavaExtractor.extract(types, model, appId);
        }
        eventBusExtractor.extract(types, model, appId);
    }

    /** Applies configured messaging destinations and then marks unresolved local producer-consumer pairs in-memory. */
    private void applyMessagingBrokers(
            ArchitectureModel model, AppId appId, Map<String, MessagingConfigResolver.ChannelConfig> resolved) {
        applyResolvedBrokers(model, appId, resolved);
        Set<String> inMemory = detectInMemoryChannels(model, appId, resolved);
        if (inMemory.isEmpty()) return;
        applyInMemoryBroker(model, appId, inMemory);
    }

    /** Pass A: apply config-resolved broker + topic to entrypoints and interfaces. */
    private void applyResolvedBrokers(
            ArchitectureModel model, AppId appId, Map<String, MessagingConfigResolver.ChannelConfig> resolved) {
        for (Entrypoint ep : model.entrypoints) {
            if (!appId.equals(componentModule(model, ep.componentId))) continue;
            applyResolvedToEntrypoint(ep, resolved);
        }
        for (InterfaceEntry iface : model.interfaces) {
            if (!appId.equals(iface.module)) continue;
            applyResolvedToInterface(iface, resolved);
        }
    }

    /** Copies a resolved channel's broker and optional topic to one entrypoint. */
    private void applyResolvedToEntrypoint(Entrypoint ep, Map<String, MessagingConfigResolver.ChannelConfig> resolved) {
        if (ep.channelName == null) return;
        MessagingConfigResolver.ChannelConfig cfg = resolved.get(ep.channelName);
        if (cfg == null) return;
        ep.broker = cfg.broker;
        if (cfg.topic != null) ep.topic = cfg.topic;
    }

    /** Copies a resolved channel's broker and optional topic to one component interface. */
    private void applyResolvedToInterface(
            InterfaceEntry iface, Map<String, MessagingConfigResolver.ChannelConfig> resolved) {
        if (iface.path == null) return;
        MessagingConfigResolver.ChannelConfig cfg = resolved.get(iface.path);
        if (cfg == null) return;
        iface.broker = cfg.broker;
        if (cfg.topic != null) iface.topic = cfg.topic;
    }

    /**
     * Pass B: a channel referenced by both an {@code @Incoming} consumer and an {@code @Outgoing}
     * producer in this app, with no resolved connector, is an in-memory channel.
     */
    private Set<String> detectInMemoryChannels(
            ArchitectureModel model, AppId appId, Map<String, MessagingConfigResolver.ChannelConfig> resolved) {
        Set<String> producerChannels = new HashSet<>();
        Set<String> consumerChannels = new HashSet<>();
        for (Entrypoint ep : model.entrypoints) {
            if (!appId.equals(componentModule(model, ep.componentId))) continue;
            if (ep.channelName == null) continue;
            if (ep.type == EntrypointType.MESSAGING_PRODUCER) producerChannels.add(ep.channelName);
            if (ep.type == EntrypointType.MESSAGING_CONSUMER) consumerChannels.add(ep.channelName);
        }
        Set<String> inMemory = new HashSet<>(producerChannels);
        inMemory.retainAll(consumerChannels);
        inMemory.removeIf(ch -> {
            MessagingConfigResolver.ChannelConfig cfg = resolved.get(ch);
            return cfg != null && cfg.broker != MessagingBroker.UNKNOWN;
        });
        return inMemory;
    }

    /** Marks matching entrypoints and interfaces in one application as in-memory messaging. */
    private void applyInMemoryBroker(ArchitectureModel model, AppId appId, Set<String> inMemory) {
        for (Entrypoint ep : model.entrypoints) {
            if (!appId.equals(componentModule(model, ep.componentId))) continue;
            if (ep.channelName != null && inMemory.contains(ep.channelName)) {
                ep.broker = MessagingBroker.IN_MEMORY;
            }
        }
        for (InterfaceEntry iface : model.interfaces) {
            if (!appId.equals(iface.module)) continue;
            if (iface.path != null && inMemory.contains(iface.path)) {
                iface.broker = MessagingBroker.IN_MEMORY;
            }
        }
    }

    /** Resolves a component identifier to its owning application module. */
    private AppId componentModule(ArchitectureModel model, dev.dominikbreu.archlens.model.ids.ComponentId componentId) {
        if (componentId == null) return null;
        for (Component c : model.components) if (componentId.equals(c.id)) return c.module;
        return null;
    }

    /** Detects framework technology from plugins, Maven content, annotations, and build-file presence. */
    private String detectTechnology(Collection<CtType<?>> types, BuildModule module) {
        String pluginText = String.join(" ", module.plugins()).toLowerCase();
        if (pluginText.contains("org.springframework.boot")) return SPRING_BOOT;

        File pom = new File(module.root(), "pom.xml");
        boolean hasMaven = pom.exists() && ReadBoundary.allows(pom);
        if (hasMaven) {
            try {
                String content = Files.readString(pom.toPath()).toLowerCase();
                if (content.contains(SPRING_BOOT)) return SPRING_BOOT;
                if (content.contains("springframework")) return SPRING;
                if (content.contains(QUARKUS)) return QUARKUS;
                if (content.contains("wildfly")
                        || content.contains("jboss")
                        || content.contains(JAVAEE)
                        || content.contains("java-ee")) return JAVAEE;
            } catch (Exception _) {
            }
        }

        String fromAnnotations = detectTechnologyFromAnnotations(types);
        if (fromAnnotations != null && !"unknown".equals(fromAnnotations)) return fromAnnotations;
        if (module.javaSources().isEmpty() && !module.kotlinSources().isEmpty()) return KOTLIN;
        return hasMaven || new File(module.root(), "build.gradle").exists() ? JAVA : "unknown";
    }

    /** Returns the first supported framework found on a type, method, or field annotation. */
    private String detectTechnologyFromAnnotations(Collection<CtType<?>> types) {
        for (CtType<?> type : types) {
            String tech = technologyFromAnnotations(type.getAnnotations());
            if (tech != null) return tech;
            for (var method : type.getMethods()) {
                tech = technologyFromAnnotations(method.getAnnotations());
                if (tech != null) return tech;
            }
            for (var field : type.getFields()) {
                tech = technologyFromAnnotations(field.getAnnotations());
                if (tech != null) return tech;
            }
        }
        return null;
    }

    /** Maps the first recognized annotation in an iterable to its framework technology. */
    private String technologyFromAnnotations(
            Iterable<? extends spoon.reflect.declaration.CtAnnotation<?>> annotations) {
        for (var annotation : annotations) {
            String technology =
                    technologyFromAnnotationName(annotation.getAnnotationType().getQualifiedName());
            if (technology != null) return technology;
        }
        return null;
    }

    /** Maps supported annotation-package prefixes to framework technology labels. */
    static String technologyFromAnnotationName(String qualifiedName) {
        if (qualifiedName.startsWith("org.springframework.boot")) return SPRING_BOOT;
        if (qualifiedName.startsWith("org.springframework")) return SPRING;
        if (qualifiedName.startsWith("io.quarkus")) return QUARKUS;
        if (qualifiedName.startsWith("javax.ejb") || qualifiedName.startsWith("jakarta.ejb")) return JAVAEE;
        return null;
    }

    /** Reads Maven packaging for a project root, returning {@code unknown} when no POM exists. */
    private String detectMavenPackagingType(String path) {
        File root = new File(path);
        if (!new File(root, "pom.xml").exists()) return "unknown";
        return scanner.readPackagingType(root);
    }
}
