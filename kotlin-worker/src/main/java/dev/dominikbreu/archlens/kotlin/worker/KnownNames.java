package dev.dominikbreu.archlens.kotlin.worker;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What packages of common libraries contain, for files that import such a package as a whole while the
 * library is missing. Only names that say when code runs or what starts it are listed. An unlisted name
 * stays unknown, as it could also be generated code.
 */
final class KnownNames {
    private static final Set<String> MATERIAL = names("""
            AlertDialog AssistChip Button Card Checkbox DropdownMenu DropdownMenuItem ElevatedButton ElevatedCard
            ExtendedFloatingActionButton FilledIconButton FilledTonalButton FilterChip FloatingActionButton IconButton
            IconToggleButton InputChip LeadingIconTab ListItem MaterialTheme ModalBottomSheet ModalNavigationDrawer
            NavigationBar NavigationBarItem NavigationRail NavigationRailItem OutlinedButton OutlinedCard
            OutlinedTextField RadioButton RangeSlider Scaffold Slider Snackbar SnackbarHost Surface Switch Tab TabRow
            Text TextButton TextField TopAppBar TriStateCheckbox BottomNavigation BottomNavigationItem Chip""");

    private static final Map<String, Set<String>> PACKAGES = Map.ofEntries(
            Map.entry("kotlinx.coroutines", names("""
                    CompletableDeferred CoroutineScope Deferred Dispatchers GlobalScope Job MainScope NonCancellable
                    SupervisorJob async awaitAll coroutineScope delay future invokeOnCompletion launch runBlocking
                    runInterruptible supervisorScope suspendCancellableCoroutine withContext withTimeout
                    withTimeoutOrNull""")),
            Map.entry("kotlinx.coroutines.flow", names("""
                    Flow FlowCollector MutableSharedFlow MutableStateFlow SharedFlow SharingStarted StateFlow asFlow
                    asSharedFlow asStateFlow buffer callbackFlow catch channelFlow collect collectIndexed collectLatest
                    combine combineTransform conflate consumeAsFlow count debounce distinctUntilChanged
                    distinctUntilChangedBy drop dropWhile emitAll emptyFlow filter filterIsInstance filterNot
                    filterNotNull first firstOrNull flatMapConcat flatMapLatest flatMapMerge flow flowOf flowOn fold
                    getAndUpdate last launchIn map mapLatest mapNotNull merge onCompletion onEach onEmpty onStart
                    onSubscription receiveAsFlow reduce retry retryWhen runningFold runningReduce sample scan shareIn
                    single stateIn take takeWhile toList transform transformLatest transformWhile update updateAndGet
                    withIndex zip""")),
            Map.entry("kotlinx.coroutines.channels", names("""
                    BroadcastChannel Channel ReceiveChannel SendChannel actor awaitClose consumeEach produce ticker""")),
            Map.entry("kotlinx.coroutines.sync", names("Mutex Semaphore withLock withPermit")),
            Map.entry("androidx.compose.material", MATERIAL),
            Map.entry("androidx.compose.material3", MATERIAL),
            Map.entry("androidx.compose.foundation", names("""
                    BasicTooltipBox Canvas Image clickable combinedClickable focusable hoverable horizontalScroll
                    verticalScroll""")),
            Map.entry("androidx.compose.foundation.gestures", names("""
                    detectDragGestures detectTapGestures detectTransformGestures draggable scrollable""")),
            Map.entry("androidx.compose.foundation.selection", names("""
                    selectable selectableGroup toggleable triStateToggleable""")),
            Map.entry("androidx.compose.foundation.text", names("BasicText BasicTextField ClickableText")),
            Map.entry("androidx.compose.foundation.layout", names("""
                    Box BoxWithConstraints Column FlowColumn FlowRow Row Spacer""")),
            Map.entry("androidx.compose.foundation.lazy", names("""
                    LazyColumn LazyRow items itemsIndexed""")),
            Map.entry("androidx.compose.foundation.lazy.grid", names("""
                    LazyHorizontalGrid LazyVerticalGrid items itemsIndexed""")),
            Map.entry("androidx.compose.foundation.pager", names("HorizontalPager VerticalPager")),
            Map.entry("androidx.compose.animation", names("AnimatedContent AnimatedVisibility Crossfade")),
            Map.entry("androidx.compose.runtime", names("""
                    CompositionLocalProvider DisposableEffect LaunchedEffect MutableState SideEffect State
                    collectAsState derivedStateOf key mutableIntStateOf mutableStateListOf mutableStateMapOf
                    mutableStateOf produceState remember rememberCoroutineScope rememberUpdatedState snapshotFlow""")),
            Map.entry("androidx.compose.runtime.saveable", names("rememberSaveable")),
            Map.entry("androidx.compose.ui.draw", names("drawBehind drawWithCache drawWithContent")),
            Map.entry("androidx.compose.ui.input.key", names("onKeyEvent onPreviewKeyEvent")),
            Map.entry("androidx.compose.ui.input.pointer", names("pointerInput")),
            Map.entry("androidx.compose.ui.platform", names("ComposeView")),
            Map.entry("androidx.compose.ui.window", names("""
                    CanvasBasedWindow ComposeViewport Dialog DialogWindow Popup Tray Window application
                    awaitApplication launchApplication singleWindowApplication""")),
            Map.entry("androidx.activity.compose", names("BackHandler rememberLauncherForActivityResult setContent")),
            Map.entry("androidx.navigation.compose", names("NavHost composable dialog rememberNavController")),
            Map.entry("com.hivemq.client.mqtt", names("MqttClient MqttGlobalPublishFilter")),
            Map.entry("com.hivemq.client.mqtt.mqtt3", names("""
                    Mqtt3AsyncClient Mqtt3BlockingClient Mqtt3Client Mqtt3RxClient""")),
            Map.entry("com.hivemq.client.mqtt.mqtt5", names("""
                    Mqtt5AsyncClient Mqtt5BlockingClient Mqtt5Client Mqtt5RxClient""")));

    private KnownNames() {}

    /**
     * Finds the package a name comes from.
     *
     * @param name simple name
     * @param packages packages imported as a whole
     * @return the full name, or {@code null} unless exactly one of the packages has it
     */
    static String find(String name, List<String> packages) {
        List<String> found = packages.stream()
                .distinct()
                .filter(place -> PACKAGES.getOrDefault(place, Set.of()).contains(name))
                .toList();
        return found.size() == 1 ? found.getFirst() + "." + name : null;
    }

    private static Set<String> names(String text) {
        return Set.of(text.strip().split("\\s+"));
    }
}
