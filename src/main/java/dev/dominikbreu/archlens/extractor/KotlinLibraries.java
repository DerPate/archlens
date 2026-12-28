package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.frontend.Invocation;
import dev.dominikbreu.archlens.model.CallEdge.Execution;
import java.util.List;
import java.util.Set;

/**
 * Knows how the JDK, the Kotlin standard library and coroutines run the functions they are given. An unknown
 * library may keep them for any use.
 *
 * <p>Only names belong here that these libraries promise to keep: public, and neither experimental, obsolete
 * nor deprecated. A function that is missing counts as keeping what it is given, except in the Kotlin standard
 * library, where nearly every function runs it before returning and {@link #KEEPS} names the others.
 */
final class KotlinLibraries {
    private static final String COROUTINES = "kotlinx.coroutines";
    private static final String FLOW = "kotlinx.coroutines.flow";
    private static final Set<String> STARTS = Set.of(
            "launch",
            "async",
            "future",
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
    /** Libraries whose functions only describe work until an operation needs the result. */
    private static final List<String> LAZY = List.of("kotlin.sequences", "java.util.stream");
    /** Operations of these that need the result, apart from those that fill a given collection. */
    private static final Set<String> TERMINAL = Set.of(
            "all",
            "allMatch",
            "any",
            "anyMatch",
            "associate",
            "associateBy",
            "associateWith",
            "average",
            "collect",
            "contains",
            "count",
            "elementAt",
            "elementAtOrElse",
            "elementAtOrNull",
            "find",
            "findAny",
            "findFirst",
            "findLast",
            "first",
            "firstNotNullOf",
            "firstNotNullOfOrNull",
            "firstOrNull",
            "fold",
            "foldIndexed",
            "forEach",
            "forEachIndexed",
            "forEachOrdered",
            "groupBy",
            "indexOf",
            "indexOfFirst",
            "indexOfLast",
            "joinToString",
            "last",
            "lastIndexOf",
            "lastOrNull",
            "max",
            "maxBy",
            "maxByOrNull",
            "maxOf",
            "maxOfOrNull",
            "maxOrNull",
            "maxWith",
            "maxWithOrNull",
            "min",
            "minBy",
            "minByOrNull",
            "minOf",
            "minOfOrNull",
            "minOrNull",
            "minWith",
            "minWithOrNull",
            "none",
            "noneMatch",
            "partition",
            "reduce",
            "reduceIndexed",
            "reduceIndexedOrNull",
            "reduceOrNull",
            "single",
            "singleOrNull",
            "sum",
            "sumOf",
            "summaryStatistics",
            "toArray",
            "toCollection",
            "toHashSet",
            "toList",
            "toMap",
            "toMutableList",
            "toMutableSet",
            "toSet",
            "unzip");
    /** Functions of the standard library that keep what they are given, though most others run it. */
    private static final Set<String> KEEPS =
            Set.of("lazy", "groupingBy", "withDefault", "createCoroutine", "startCoroutine", "Continuation");
    /** What of the Java library runs a function before it returns. */
    private static final Set<String> JAVA_RUNS = Set.of(
            "compute",
            "computeIfAbsent",
            "computeIfPresent",
            "filter",
            "flatMap",
            "forEach",
            "forEachRemaining",
            "ifPresent",
            "ifPresentOrElse",
            "map",
            "merge",
            "or",
            "orElseGet",
            "orElseThrow",
            "parallelSetAll",
            "removeIf",
            "replaceAll",
            "requireNonNull",
            "requireNonNullElseGet",
            "setAll",
            "sort");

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
        if (isLazy(owner)) return needsResult(call) ? null : Execution.DEFERRED;
        if (in(owner, "kotlin.comparisons") || "java.util.Comparator".equals(owner)) {
            return name.startsWith("maxOf") || name.startsWith("minOf") ? null : Execution.DEFERRED;
        }
        if (in(owner, "java.util") || "java.lang.Iterable".equals(owner)) {
            return JAVA_RUNS.contains(name) ? null : Execution.REGISTERED;
        }
        if (!in(owner, "kotlin") || "kotlin.io.FileTreeWalk".equals(owner)) return Execution.REGISTERED;
        return KEEPS.contains(name) ? Execution.DEFERRED : null;
    }

    private static boolean isLazy(String owner) {
        return LAZY.stream().anyMatch(place -> in(owner, place));
    }

    /** Tells whether a call makes the sequence or stream it is made on run. */
    static boolean needsResult(Invocation call) {
        String name = call.callee().name();
        return isLazy(call.callee().owner()) && (TERMINAL.contains(name) || name.endsWith("To"));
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

    /** Tells whether a call gives the stream it is made on a new value. */
    static boolean changesStream(Invocation call) {
        String owner = call.callee().owner();
        String name = call.callee().name();
        return in(owner, COROUTINES) && EMITS.contains(name) || in(owner, FLOW) && RUNS_AT_ONCE.contains(name);
    }

    /** Tells whether a call hands its argument to whoever collects the stream being built. */
    static boolean emits(Invocation call) {
        return EMITS.contains(call.callee().name())
                && (in(call.callee().owner(), COROUTINES) || in(call.callee().owner(), "kotlin.sequences"));
    }
}
