package dev.dominikbreu.archlens.cache;

import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.IndexReport;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Holds the graph that queries read and keeps the snapshots of all workspaces on disk.
 *
 * <p>A workspace retains its latest complete and its latest partial snapshot. Queries get the complete one
 * if there is any. All tool calls go through {@link #graph()} only.
 */
public class ModelCache {

    private static final String WORKSPACES_DIR = "workspaces";
    private static final String ACTIVE_WORKSPACE_FILE = "active-workspace.txt";
    private static final DateTimeFormatter SNAPSHOT_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    /** The only shape {@link #workspaceKey} produces: a hash, then one file-name-safe segment. */
    private static final Pattern WORKSPACE_KEY = Pattern.compile("[0-9a-f]{16}-[A-Za-z0-9._-]+");

    private final String cacheDir;

    /** The graph a call selected through {@link #inWorkspace}, visible only inside that call. */
    private final ScopedValue<Held> selected = ScopedValue.newInstance();

    /** Graph of the active workspace, empty until it is needed. */
    private GraphStore store = new GraphStore();
    /** Where {@link #store} came from, or {@code null}. */
    private Location loaded;

    /** The last explicitly selected other graph, kept to avoid parsing it on every call. */
    private GraphStore otherStore;

    private Location otherLoaded;
    /** Whether {@link #otherStore} was the default snapshot of its workspace. */
    private boolean otherIsDefault;

    private boolean inMemoryOnly = false;

    /** Told about each step of publication, so that tests can end it anywhere. */
    Consumer<SnapshotStore.Step> observer = _ -> {};
    /** Runs between choosing a snapshot and reading it, so that tests can replace it meanwhile. */
    Runnable beforeRead = () -> {};

    /** A graph in memory and the workspace it belongs to. */
    private record Held(GraphStore store, String workspace) {}

    /** Names a snapshot of a workspace. */
    private record Location(String workspace, String snapshot) {}

    /**
     * A retained result.
     *
     * @param id id, usable with {@link #inWorkspace(String, String, Supplier)}
     * @param complete whether it covers all intended input
     */
    public record Snapshot(String id, boolean complete) {}

    /**
     * Outcome of a publication.
     *
     * @param workspaceId id of the workspace
     * @param attempt the new snapshot
     * @param active the snapshot that queries get by default; an older one if the new one is only partial
     */
    public record Publication(String workspaceId, Snapshot attempt, Snapshot active) {}

    /** Creates a cache in the user's cache directory for the current working directory. */
    public ModelCache() {
        this(null);
    }

    /**
     * Creates a cache with an optional custom directory.
     *
     * @param externalCachePath cache directory path, or null to use the default
     */
    public ModelCache(String externalCachePath) {
        this.cacheDir = externalCachePath != null
                ? externalCachePath
                : CacheLocation.current().toString();
    }

    /**
     * Publishes a model and makes its workspace the active one.
     *
     * @param model architecture model to store
     * @return workspace id, usable with {@link #inWorkspace(String, Supplier)}
     * @throws IOException if the graph cannot be written
     */
    public String store(ArchitectureModel model) throws IOException {
        return publish(model, () -> {}).workspaceId();
    }

    /**
     * Stores a model as a snapshot of its workspace and makes the workspace the active one. The new
     * snapshot becomes the default unless it is partial and the workspace has a complete one. If anything
     * fails or gives up on the way, all previous results stay as they were.
     *
     * @param model architecture model with its report
     * @param beforeActivation runs once the snapshot is safe on disk; may throw to give up
     * @return what was stored and what queries get now
     * @throws IOException if the graph cannot be written
     */
    public Publication publish(ArchitectureModel model, Runnable beforeActivation) throws IOException {
        return publish(model, () -> {}, () -> null, beforeActivation);
    }

    /**
     * Makes a workspace the active one again if its complete snapshot was made from the same inputs. If
     * there is none or it cannot be read, nothing changes.
     *
     * @param workspaceId id of the workspace
     * @param inputs digest of the current inputs
     * @param beforeActivation runs once the snapshot is known to be usable; may throw to give up
     * @return the snapshot, or empty if the workspace has to be indexed
     * @throws IOException if the workspace cannot be activated
     */
    public Optional<Publication> reuse(String workspaceId, String inputs, Runnable beforeActivation)
            throws IOException {
        SnapshotStore snapshots = new SnapshotStore(workspaceDir(workspaceId));
        Location found;
        GraphStore usable = store;
        try {
            SnapshotStore.Manifest manifest = snapshots.manifest();
            if (manifest.complete() == null || !inputs.equals(manifest.inputs()) || !snapshots.has(manifest.complete()))
                return Optional.empty();
            found = new Location(workspaceId, manifest.complete());
            if (!found.equals(loaded)) {
                usable = new GraphStore();
                if (!snapshots.load(found.snapshot(), usable)) return Optional.empty();
            }
        } catch (IOException _) {
            // Indexing replaces what is damaged.
            return Optional.empty();
        }
        beforeActivation.run();
        SnapshotStore.replace(activeWorkspaceFile(), workspaceId);
        inMemoryOnly = false;
        store = usable;
        loaded = found;
        Snapshot active = new Snapshot(found.snapshot(), true);
        return Optional.of(new Publication(workspaceId, active, active));
    }

    /**
     * Stores a model like {@link #publish(ArchitectureModel, Runnable)} and lets the caller complete the
     * model's report before it is written.
     *
     * @param model architecture model with its report
     * @param beforeStorage runs once the graph is built; may change the report or throw to give up
     * @param inputs tells what the model was made from, for {@link #reuse}, or gives {@code null} if the
     *     snapshot must not be reused; called after {@code beforeStorage}
     * @param beforeActivation runs once the snapshot is safe on disk; may throw to give up
     * @return what was stored and what queries get now
     * @throws IOException if the graph cannot be written
     */
    public Publication publish(
            ArchitectureModel model, Runnable beforeStorage, Supplier<String> inputs, Runnable beforeActivation)
            throws IOException {
        boolean complete = model.report.status(!model.components.isEmpty()) == IndexReport.Status.COMPLETE;
        String id = SNAPSHOT_TIME.format(Instant.now()) + "-"
                + HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
        model.report.snapshotId = id;
        GraphStore candidate = new GraphStore();
        new GraphProjector().project(model, candidate);
        beforeStorage.run();
        candidate.report = GraphQuery.SnapshotReport.of(model).toJson();
        String madeFrom = inputs.get();

        String workspace = workspaceKey(model);
        Path directory = workspaceDir(workspace);
        createPrivateDirectories(directory);
        SnapshotStore.Manifest retained = new SnapshotStore(directory)
                .publish(id, complete, madeFrom, candidate, step -> {
                    observer.accept(step);
                    if (step == SnapshotStore.Step.PLACED) beforeActivation.run();
                });
        SnapshotStore.replace(activeWorkspaceFile(), workspace);

        Location active = new Location(workspace, retained.active());
        inMemoryOnly = false;
        otherLoaded = null;
        otherStore = null;
        if (id.equals(retained.active())) {
            store = candidate;
            loaded = active;
        } else if (!active.equals(loaded)) {
            store = new GraphStore();
            loaded = null;
        }
        return new Publication(
                workspace,
                new Snapshot(id, complete),
                new Snapshot(retained.active(), retained.active().equals(retained.complete())));
    }

    /**
     * Projects the model into the in-memory graph without writing to disk.
     *
     * <p>Use this in tests to provide a workspace without touching the filesystem.</p>
     *
     * @param model architecture model to index
     */
    public void indexInMemory(ArchitectureModel model) {
        inMemoryOnly = true;
        loaded = null;
        store = new GraphStore();
        if (model != null) new GraphProjector().project(model, store);
    }

    /**
     * Returns a read-only graph query handle.
     *
     * <p>Inside {@link #inWorkspace} this is the selected workspace. Otherwise it is the active one:
     * if the in-memory store is empty, loads the graph from the active workspace's GraphSON
     * file. Tools should always access the workspace through this method.</p>
     *
     * @return graph query over the current architecture model
     * @throws IOException if the GraphSON file cannot be read
     */
    public GraphQuery graph() throws IOException {
        if (selected.isBound()) {
            Held held = selected.get();
            return new GraphQuery(held.store(), () -> retained(held.workspace()));
        }
        if (store.isEmpty() && !inMemoryOnly) {
            String workspace = readActiveWorkspace();
            if (workspace != null) loaded = load(workspace, null, store);
        }
        String workspace = loaded == null ? null : loaded.workspace();
        return new GraphQuery(store, () -> workspace == null ? List.of() : retained(workspace));
    }

    private List<Snapshot> retained(String workspace) {
        try {
            return snapshots(workspace);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /**
     * Runs an action with {@link #graph()} bound to one indexed workspace. The active workspace is
     * not changed.
     *
     * @param workspaceId id returned by {@link #store}
     * @param action action to run; must not return {@code null}
     * @param <T> action result type
     * @return the action's result, or empty when no such workspace is cached for this directory
     * @throws IOException if the workspace cannot be read
     */
    public <T> Optional<T> inWorkspace(String workspaceId, Supplier<T> action) throws IOException {
        return inWorkspace(workspaceId, null, action);
    }

    /**
     * Runs an action with {@link #graph()} bound to one snapshot. Neither the active workspace nor its
     * default snapshot is changed.
     *
     * @param workspaceId id of the workspace, or {@code null} for the active one
     * @param snapshotId id of a retained snapshot, or {@code null} for the default one
     * @param action action to run; must not return {@code null}
     * @param <T> action result type
     * @return the action's result, or empty when the workspace has no such snapshot
     * @throws IOException if the snapshot cannot be read
     */
    public <T> Optional<T> inWorkspace(String workspaceId, String snapshotId, Supplier<T> action) throws IOException {
        String workspace = workspaceId != null ? workspaceId : readActiveWorkspace();
        // The id reaches the file system, so only keys this class could have produced are accepted.
        if (workspace == null || !WORKSPACE_KEY.matcher(workspace).matches()) return Optional.empty();
        GraphStore target;
        if (holds(loaded, true, workspace, snapshotId)) {
            target = store;
        } else if (holds(otherLoaded, otherIsDefault, workspace, snapshotId)) {
            target = otherStore;
        } else {
            target = new GraphStore();
            Location found = load(workspace, snapshotId, target);
            if (found == null) return Optional.empty();
            // A partial snapshot must not answer for the workspace as such.
            otherLoaded = found;
            otherStore = target;
            otherIsDefault = snapshotId == null;
        }
        return Optional.of(
                ScopedValue.where(selected, new Held(target, workspace)).call(action::get));
    }

    /** Tells whether a graph in memory is the one asked for; no snapshot id asks for the default one. */
    private static boolean holds(Location held, boolean isDefault, String workspace, String snapshot) {
        if (held == null || !held.workspace().equals(workspace)) return false;
        return snapshot == null ? isDefault : snapshot.equals(held.snapshot());
    }

    /**
     * Lists the retained snapshots of a workspace.
     *
     * @param workspaceId id of the workspace, or {@code null} for the active one
     * @return at most one complete and one partial snapshot; queries get the first by default
     * @throws IOException if they cannot be determined
     */
    public List<Snapshot> snapshots(String workspaceId) throws IOException {
        String workspace = workspaceId != null ? workspaceId : readActiveWorkspace();
        if (workspace == null || !WORKSPACE_KEY.matcher(workspace).matches()) return List.of();
        SnapshotStore.Manifest manifest = new SnapshotStore(workspaceDir(workspace)).manifest();
        List<Snapshot> snapshots = new ArrayList<>();
        if (manifest.complete() != null) snapshots.add(new Snapshot(manifest.complete(), true));
        if (manifest.partial() != null) snapshots.add(new Snapshot(manifest.partial(), false));
        return snapshots;
    }

    /** Loads a snapshot, or the default one, returning which it was or {@code null} if there is none. */
    private Location load(String workspace, String snapshot, GraphStore target) throws IOException {
        SnapshotStore snapshots = new SnapshotStore(workspaceDir(workspace));
        // Another server may replace the snapshot between the two reads; its successor is there then.
        for (int attempt = 0; attempt < 5; attempt++) {
            SnapshotStore.Manifest manifest = snapshots.manifest();
            String id = snapshot != null ? snapshot : manifest.active();
            if (id == null || !manifest.retains(id)) return null;
            beforeRead.run();
            if (snapshots.load(id, target)) return new Location(workspace, id);
        }
        throw new IOException("The graph of workspace '" + workspace + "' is missing. Run index_workspace again.");
    }

    /**
     * Finds the workspace a run over some paths belongs to.
     *
     * @param workspacePath path as recorded in the model
     * @return workspace id, whether or not it was indexed before
     */
    public static String workspaceId(String workspacePath) {
        return workspaceKey(new ArchitectureModel(workspacePath));
    }

    /**
     * Returns the cache directory path.
     *
     * @return cache directory path
     */
    public String getCacheDir() {
        return cacheDir;
    }

    private Path workspaceDir(String workspace) {
        return Path.of(cacheDir, WORKSPACES_DIR, workspace);
    }

    private static String workspaceKey(ArchitectureModel model) {
        String workspacePath;
        if (model != null && model.workspacePath != null) {
            workspacePath = model.workspacePath;
        } else {
            workspacePath = "unknown";
        }
        String hash = sha256(workspacePath).substring(0, 16);
        String suffix = workspacePath.replace('\\', '/');
        int slash = suffix.lastIndexOf('/');
        if (slash >= 0 && slash < suffix.length() - 1) {
            suffix = suffix.substring(slash + 1);
        }
        suffix = suffix.replaceAll("[^A-Za-z0-9._-]+", "-");
        if (suffix.isBlank()) {
            suffix = "workspace";
        }
        return hash + "-" + suffix;
    }

    private String readActiveWorkspace() throws IOException {
        Path active = activeWorkspaceFile();
        if (!Files.exists(active)) return null;
        String key = Files.readString(active).trim();
        return WORKSPACE_KEY.matcher(key).matches() ? key : null;
    }

    private Path activeWorkspaceFile() {
        return Path.of(cacheDir, ACTIVE_WORKSPACE_FILE);
    }

    /** Creates missing directories readable only by the owner, as the cache describes private source code. */
    private static void createPrivateDirectories(Path directory) throws IOException {
        if (Files.isDirectory(directory)) return;
        try {
            if (directory.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Files.createDirectories(
                        directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            } else {
                Files.createDirectories(directory);
            }
        } catch (IOException error) {
            throw new IOException(
                    "Failed to create cache directory " + directory
                            + " (set ARCHLENS_CACHE_DIR to a writable absolute path)",
                    error);
        }
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
