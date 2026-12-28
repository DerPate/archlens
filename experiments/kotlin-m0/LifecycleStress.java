import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

// Keep test code in the host so the observer never holds a strong reference to a closed loader.
final class LifecycleStress {
    static void main(String[] args) throws Exception {
        var loaders = new ArrayList<WeakReference<ClassLoader>>();
        for (int round = 0; round < 5; round++) {
            int count = round == 0 ? 100 : 2;
            loaders.add(AnalysisThread.run(() -> run(Path.of(args[0]), count)));
            for (int attempt = 0; attempt < 10 && retained(loaders) > 0; attempt++) {
                System.gc();
                Thread.sleep(200);
            }
            sample("closed=" + loaders.size() + " retained=" + retained(loaders));
            Thread.getAllStackTraces().keySet().stream()
                    .filter(t -> loaders.stream().anyMatch(r -> r.refersTo(t.getContextClassLoader())
                            && t.getContextClassLoader() != null))
                    .forEach(t -> System.out.println("loader thread: " + t));
        }
        if (retained(loaders) > 0) throw new AssertionError("Closed loaders still reachable: " + retained(loaders));
    }

    private static long retained(List<WeakReference<ClassLoader>> loaders) {
        return loaders.stream().filter(r -> !r.refersTo(null)).count();
    }

    private static void sample(String label) {
        System.gc();
        var memory = ManagementFactory.getMemoryMXBean();
        var classes = ManagementFactory.getClassLoadingMXBean();
        System.out.printf("%s heap=%.2f MiB nonheap=%.2f MiB threads=%d unloaded=%d%n", label,
                memory.getHeapMemoryUsage().getUsed() / 1048576.0,
                memory.getNonHeapMemoryUsage().getUsed() / 1048576.0,
                ManagementFactory.getThreadMXBean().getThreadCount(), classes.getUnloadedClassCount());
    }

    @SuppressWarnings("unchecked")
    private static WeakReference<ClassLoader> run(Path full, int scans) throws Exception {
        URL jar = Path.of("target/kotlin-m0.jar").toUri().toURL();
        try (var loader = new URLClassLoader(new URL[] {jar}, ClassLoader.getPlatformClassLoader())) {
            ExecutorService pool;
            Object probe = loader.loadClass("Probe").getConstructor().newInstance();
            try (var runtime = (AutoCloseable) probe) {
                var scan = (Function<Path, String>) probe;
                for (int i = 1; i <= scans; i++) {
                    boolean complete = i % 2 == 1;
                    String facts = scan.apply(complete ? full : Path.of("fixture").toAbsolutePath());
                    if (!facts.contains("\tdemo.Transport\tsend\t9")
                            || facts.contains("\tdemo.Extra\tnotifyListener\t10") != complete) {
                        throw new AssertionError(facts);
                    }
                    if (i % 10 == 0) sample("scan=" + i);
                }
                pool = (ExecutorService) loader.loadClass("com.intellij.util.concurrency.AppExecutorUtil")
                        .getMethod("getAppExecutorService").invoke(null);
            }
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) throw new AssertionError("Executor still running");
            return new WeakReference<>(loader);
        }
    }
}
