package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.frontend.Invocation;
import dev.dominikbreu.archlens.model.CallEdge.Execution;
import java.util.List;
import java.util.Set;

/** Knows how libraries run the functions they are given. An unknown library may keep them for any use. */
final class KotlinLibraries {
    private static final String COROUTINES = "kotlinx.coroutines";
    private static final String FLOW = "kotlinx.coroutines.flow";
    private static final Set<String> STARTS = Set.of(
            "launch",
            "async",
            "future",
            "promise",
            "produce",
            "actor",
            "thread",
            "timer",
            "fixedRateTimer",
            "schedule",
            "scheduleAtFixedRate",
            "scheduleWithFixedDelay",
            "execute",
            "submit",
            "runAsync",
            "supplyAsync",
            "startVirtualThread",
            "invokeLater");
    private static final Set<String> AWAITS = Set.of(
            "withContext",
            "coroutineScope",
            "supervisorScope",
            "withTimeout",
            "withTimeoutOrNull",
            "runInterruptible",
            "suspendCancellableCoroutine",
            "withLock",
            "withPermit");
    private static final Set<String> RUNS_AT_ONCE = Set.of("runBlocking", "update", "getAndUpdate", "updateAndGet");
    private static final Set<String> COLLECTS =
            Set.of("collect", "collectLatest", "collectIndexed", "launchIn", "stateIn", "shareIn");
    private static final Set<String> SHARES = Set.of("stateIn", "shareIn");
    private static final Set<String> JOINS = Set.of("combine", "combineTransform", "merge", "zip");
    private static final Set<String> CONSUMES =
            Set.of("first", "firstOrNull", "single", "fold", "reduce", "count", "toList", "last");
    private static final Set<String> BUILDS = Set.of("flow", "callbackFlow", "channelFlow");
    private static final Set<String> EMITS = Set.of("emit", "tryEmit", "send", "trySend", "yield");
    private static final List<String> SYNCHRONOUS =
            List.of("kotlin", "java.util", "java.lang.Iterable", "java.lang.ThreadLocal", "java.nio.file");

    private KotlinLibraries() {}

    /**
     * Tells when a library runs a function passed to it.
     *
     * @param call call of the library
     * @param parameter parameter that takes the function, or {@code null} if unknown
     * @return how it runs, or {@code null} if it has run when the call returns
     */
    static Execution execution(Invocation call, String parameter) {
        String owner = call.callee().owner();
        String name = call.callee().name();
        if (ComposeLibrary.owns(owner)) return ComposeLibrary.execution(ComposeLibrary.name(call), parameter);
        if (in(owner, FLOW)) {
            if (COLLECTS.contains(name)) return Execution.COLLECTED;
            if (CONSUMES.contains(name)) return Execution.SUSPENDING;
            return RUNS_AT_ONCE.contains(name) ? null : Execution.DEFERRED;
        }
        if (in(owner, COROUTINES)) {
            if (STARTS.contains(name)) return Execution.LAUNCHED;
            if (AWAITS.contains(name)) return Execution.SUSPENDING;
            return RUNS_AT_ONCE.contains(name) ? null : Execution.REGISTERED;
        }
        if (in(owner, "kotlin.concurrent") || in(owner, "java.util.concurrent") || in(owner, "java.util.Timer")) {
            if (STARTS.contains(name)) return Execution.LAUNCHED;
            // Atomic references and concurrent collections; the futures and executors only keep the function.
            return name.startsWith("then") || name.startsWith("when") || name.startsWith("handle")
                    ? Execution.REGISTERED
                    : owner.contains("Atomic") || owner.contains("Concurrent") || in(owner, "kotlin")
                            ? null
                            : Execution.REGISTERED;
        }
        if (("java.lang.Thread".equals(owner) || owner.startsWith("javax.swing") || owner.startsWith("java.awt"))
                && STARTS.contains(name)) return Execution.LAUNCHED;
        if (in(owner, "kotlin.properties")) return Execution.REGISTERED;
        if ("kotlin".equals(owner) && "lazy".equals(name)) return Execution.DEFERRED;
        if ("kotlin.sequences".equals(owner) && ("sequence".equals(name) || "iterator".equals(name))) {
            return Execution.DEFERRED;
        }
        return SYNCHRONOUS.stream().anyMatch(known -> in(owner, known)) ? null : Execution.REGISTERED;
    }

    private static boolean in(String owner, String place) {
        return owner.startsWith(place) && (owner.length() == place.length() || owner.charAt(place.length()) == '.');
    }

    /** Tells whether a call makes a flow run. */
    static boolean collects(Invocation call) {
        return in(call.callee().owner(), FLOW)
                && COLLECTS.contains(call.callee().name());
    }

    /** Tells whether a flow made to run by a call does so in a coroutine of its own. */
    static boolean collectsAlongside(Invocation call) {
        return "launchIn".equals(call.callee().name()) || shares(call);
    }

    /** Tells whether a call only turns a flow into a stream that others can collect. */
    static boolean shares(Invocation call) {
        return SHARES.contains(call.callee().name());
    }

    /** Tells whether a call makes one flow of several it is given. */
    static boolean joins(Invocation call) {
        return in(call.callee().owner(), FLOW) && JOINS.contains(call.callee().name());
    }

    /** Tells whether a call makes a flow that runs its code anew for each collector. */
    static boolean buildsFlow(Invocation call) {
        return in(call.callee().owner(), FLOW) && BUILDS.contains(call.callee().name());
    }

    /** Tells whether a call hands its argument to whoever collects the stream being built. */
    static boolean emits(Invocation call) {
        return EMITS.contains(call.callee().name())
                && (in(call.callee().owner(), COROUTINES) || in(call.callee().owner(), "kotlin.sequences"));
    }
}
