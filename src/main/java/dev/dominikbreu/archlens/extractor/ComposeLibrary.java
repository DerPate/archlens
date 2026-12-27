package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.frontend.Invocation;
import dev.dominikbreu.archlens.model.CallEdge.Execution;
import dev.dominikbreu.archlens.model.EntrypointType;
import java.util.List;
import java.util.Set;

/**
 * Knows when Compose runs the functions it is given. Only names matter, so it works without the library on
 * the classpath. Then the last lambda of a call, written behind it, is all that is known of its parameter.
 */
final class ComposeLibrary {
    /** Stands for the parameter of a lambda written behind the call if the parameter is unknown. */
    static final String TRAILING = "{}";

    private static final List<String> PLACES = List.of(
            "androidx.compose.",
            "org.jetbrains.compose.",
            "androidx.activity.compose",
            "androidx.navigation.compose",
            "androidx.lifecycle.compose");
    private static final Set<String> ROOTS = Set.of(
            "application",
            "awaitApplication",
            "launchApplication",
            "singleWindowApplication",
            "setContent",
            "ComposeViewport",
            "CanvasBasedWindow",
            "renderComposable");
    private static final Set<String> EVENT_MODIFIERS =
            Set.of("clickable", "combinedClickable", "toggleable", "triStateToggleable", "selectable");
    private static final Set<String> LAUNCHES = Set.of("LaunchedEffect", "produceState", "pointerInput");
    private static final Set<String> DEFERS = Set.of("derivedStateOf", "snapshotFlow");
    private static final Set<String> RUNS_AT_ONCE =
            Set.of("remember", "rememberSaveable", "buildAnnotatedString", "withStyle");
    /** Asks for something to be drawn, measured or laid out. */
    private static final Set<String> DRAWS = Set.of(
            "item",
            "items",
            "itemsIndexed",
            "stickyHeader",
            "drawBehind",
            "drawWithContent",
            "drawWithCache",
            "graphicsLayer",
            "layout",
            "composed",
            "semantics");
    /** Names that look like events but tell of drawing, layout or cleaning up. */
    private static final Set<String> NO_EVENTS = Set.of(
            "onDispose",
            "onDraw",
            "onDrawBehind",
            "onDrawWithContent",
            "onFrame",
            "onGloballyPositioned",
            "onPlaced",
            "onSizeChanged",
            "onTextLayout");

    private ComposeLibrary() {}

    /** Tells whether a package or type belongs to Compose. */
    static boolean owns(String owner) {
        return PLACES.stream().anyMatch(owner::startsWith);
    }

    /** Names the function or, for a constructor, the type that a call uses. */
    static String name(Invocation call) {
        String owner = call.callee().owner();
        return "<init>".equals(call.callee().name())
                ? owner.substring(owner.lastIndexOf('.') + 1)
                : call.callee().name();
    }

    /**
     * Tells when Compose runs a function.
     *
     * @param name function of Compose that takes it
     * @param parameter parameter that takes it, {@link #TRAILING}, or {@code null} if unknown
     * @return how it runs, or {@code null} if it has run when the call returns
     */
    static Execution execution(String name, String parameter) {
        if (ROOTS.contains(name)) return Execution.COMPOSED;
        if (LAUNCHES.contains(name)) return Execution.LAUNCHED;
        if (DEFERS.contains(name)) return Execution.DEFERRED;
        if (RUNS_AT_ONCE.contains(name)) return null;
        if (isEvent(name, parameter) || "onDispose".equals(name)) return Execution.REGISTERED;
        // Without the library, a function that is neither named nor written behind the call could be a handler.
        if (Character.isUpperCase(name.charAt(0)) && parameter != null) return Execution.COMPOSED;
        return DRAWS.contains(name) ? Execution.COMPOSED : Execution.REGISTERED;
    }

    /**
     * Tells what makes Compose run a function.
     *
     * @param name function of Compose that takes it
     * @param parameter parameter that takes it, {@link #TRAILING}, or {@code null} if unknown
     * @return the event, or {@code null} if it is none of the user's
     */
    static Trigger trigger(String name, String parameter) {
        if (ROOTS.contains(name)) return new Trigger(EntrypointType.UI_ROOT, name, null);
        if (!isEvent(name, parameter)) return null;
        // The main event of a modifier is what the modifier is called.
        boolean own = parameter == null
                || TRAILING.equals(parameter)
                || parameter.equals(name)
                || EVENT_MODIFIERS.contains(name)
                        && Set.of("onClick", "onValueChange").contains(parameter);
        return new Trigger(EntrypointType.UI_EVENT, own ? name : name + "." + parameter, null);
    }

    private static boolean isEvent(String name, String parameter) {
        if (NO_EVENTS.contains(name) || parameter != null && NO_EVENTS.contains(parameter)) return false;
        return EVENT_MODIFIERS.contains(name) || namesEvent(name) || parameter != null && namesEvent(parameter);
    }

    private static boolean namesEvent(String name) {
        return name.length() > 2 && name.startsWith("on") && Character.isUpperCase(name.charAt(2));
    }
}
