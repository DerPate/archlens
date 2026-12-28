import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

// Own IntelliJ thread locals for exactly one runtime. Keep the host context loader.
final class AnalysisThread {
    private AnalysisThread() {}

    static <T> T run(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        var thread = Thread.ofPlatform().name("kotlin-m0").inheritInheritableThreadLocals(false).start(task);
        try {
            thread.join();
            return task.get();
        } catch (InterruptedException interrupted) {
            task.cancel(true);
            thread.join();
            throw interrupted;
        }
    }
}
