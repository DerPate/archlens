import com.intellij.openapi.util.Disposer;
import com.intellij.psi.util.PsiTreeUtil;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import kotlin.Unit;
import org.jetbrains.kotlin.analysis.api.session.KaSessionProvider;
import org.jetbrains.kotlin.analysis.api.standalone.StandaloneAnalysisAPISessionBuilder;
import org.jetbrains.kotlin.analysis.api.types.KaClassType;
import org.jetbrains.kotlin.analysis.project.structure.builder.KtSdkModuleBuilder;
import org.jetbrains.kotlin.analysis.project.structure.builder.KtSourceModuleBuilder;
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms;
import org.jetbrains.kotlin.psi.KtCallExpression;
import org.jetbrains.kotlin.psi.KtFile;
import org.jetbrains.kotlin.psi.KtNamedFunction;

final class Probe {
    static void main(String[] args) {
        int status = 0;
        try {
            if (args.length == 2 && args[0].equals("--worker")) {
                var facts = new StringBuilder();
                scan(Path.of(args[1]), facts);
                System.out.print(facts);
            } else {
                runBenchmark();
            }
        } catch (Exception | LinkageError failure) {
            failure.printStackTrace(System.err);
            status = 1;
        }
        // Only this standalone process owns the JVM.
        System.exit(status);
    }

    private static void runBenchmark() throws java.io.IOException {
        var input = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
        for (String line; (line = input.readLine()) != null; ) {
            long start = System.nanoTime();
            var facts = scan(Path.of(line).toAbsolutePath(), null);
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            facts.forEach(System.out::println);
            // Probe only. Exclude forced collection from the scan time.
            System.gc();
            long heap = java.lang.management.ManagementFactory.getMemoryMXBean()
                    .getHeapMemoryUsage().getUsed();
            System.out.println("DONE " + elapsed + " " + heap);
        }
    }

    private static List<String> scan(Path root, StringBuilder worker) {
        var lifetime = Disposer.newDisposable();
        try {
            var builder = new StandaloneAnalysisAPISessionBuilder(lifetime, false);
            builder.buildKtModuleProvider(provider -> {
                var platform = JvmPlatforms.INSTANCE.getDefaultJvmPlatform();
                provider.setPlatform(platform);
                var env = provider.getCoreApplicationEnvironment();
                var sdk = new KtSdkModuleBuilder(env, provider.getProject());
                sdk.setPlatform(platform);
                sdk.setLibraryName("jdk");
                sdk.addBinaryRootsFromJdkHome(Path.of(System.getProperty("java.home")), true);
                var source = new KtSourceModuleBuilder(env, provider.getProject());
                source.setModuleName("probe");
                source.setPlatform(platform);
                source.addRegularDependency(sdk.build());
                source.addSourceRoot(root);
                provider.addModule(source.build());
                return Unit.INSTANCE;
            });
            var session = builder.build();
            var analyzer = KaSessionProvider.Companion.getInstance(session.getProject());
            var facts = new ArrayList<String>();
            for (var files : session.getModulesWithFiles().values()) {
                for (var file : files) {
                    if (!(file instanceof KtFile kt)) continue;
                    String id = kt.getPackageFqName().child(
                            org.jetbrains.kotlin.name.Name.identifier(kt.getName())).asString();
                    if (worker != null) worker.append("FILE\t").append(id).append('\t')
                            .append(root.relativize(Path.of(kt.getVirtualFilePath()))).append('\n');
                    for (var declaration : kt.getDeclarations()) {
                        if (!(declaration instanceof KtNamedFunction function)) continue;
                        String owner = kt.getName() + "#" + function.getName();
                        facts.add("DECL " + owner + " " + function.getValueParameterList().getText());
                        for (var call : PsiTreeUtil.findChildrenOfType(function, KtCallExpression.class)) {
                            String target = analyzer.analyze(call, analysis -> {
                                var symbol = analysis.resolveSymbol(call);
                                if (symbol == null || symbol.getCallableId() == null) return "UNRESOLVED";
                                var callable = symbol.getCallableId();
                                if (worker != null && callable.getClassId() != null
                                        && symbol.getValueParameters().isEmpty()) {
                                    int line = kt.getViewProvider().getDocument().getLineNumber(call.getTextOffset()) + 1;
                                    worker.append("CALL\t").append(id).append('\t')
                                            .append(function.getName()).append('\t')
                                            .append(callable.getClassId().asFqNameString()).append('\t')
                                            .append(callable.getCallableName().asString()).append('\t')
                                            .append(line).append('\n');
                                }
                                var types = symbol.getValueParameters().stream()
                                        .map(p -> p.getReturnType() instanceof KaClassType type
                                                ? type.getClassId().asFqNameString() : "?")
                                        .collect(Collectors.joining(","));
                                return symbol.getCallableId().asSingleFqName().asString() + "(" + types + ")";
                            });
                            facts.add("CALL " + owner + " " + call.getText() + " -> " + target);
                        }
                    }
                }
            }
            return facts;
        } finally {
            Disposer.dispose(lifetime);
        }
    }
}
