package dev.dominikbreu.archlens.cache;

import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.IndexReport;
import java.io.IOException;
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

    private static final DateTimeFormatter SNAPSHOT_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    /** The only shape {@link #workspaceKey} produces: a hash, then one file-name-safe segment. */
    private static final Pattern WORKSPACE_KEY = Pattern.compile("[0-9a-f]{16}-[A-Za-z0-9._-]+");

    private final String cacheDir;

    /** The graph a call selected through {@link #inWorkspace}, visible only inside that call. */
    private final ScopedValue<GraphQuery> selected = ScopedValue.newInstance();

    /** Graph of the active workspace, empty until it is needed. */
    private GraphStore store = new GraphStore();
    /** Where {@link #store} came from, or {@code null}. */
    private Location loaded;

    /** The last explicitly selected other graph, kept to avoid parsing it on every call. */
    private GraphStore otherStore;

    private Location otherLoaded;
    private boolean inMemoryOnly = false;

    /** Told about each step of publication, so that tests can end it anywhere. */
    Consumer<SnapshotStore.Step> observer = _ -> {};
    /** Runs between choosing a snapshot and reading it, so that tests can replace it meanwhile. */
    Runnable beforeRead = () -> {};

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
        if (!validWorkspace(workspaceId)) return Optional.empty();
        SnapshotStore snapshots = new SnapshotStore(Path.of(cacheDir), workspaceId);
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
        if (!snapshots.reactivate(found.snapshot(), beforeActivation)) return Optional.empty();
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
        SnapshotStore snapshots = new SnapshotStore(Path.of(cacheDir), workspace);
        createPrivateDirectories(snapshots.directory());
        SnapshotStore.Manifest retained = snapshots.publish(id, complete, madeFrom, candidate, step -> {
            observer.accept(step);
            if (step == SnapshotStore.Step.MARKED) beforeActivation.run();
        });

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
     * the marker and manifest are checked on each selection, even for graphs already in memory.
     * Tools should always access the workspace through this method.</p>
     *
     * @return graph query over the current architecture model
     * @throws IOException if the GraphSON file cannot be read
     */
    public GraphQuery graph() throws IOException {
        if (selected.isBound()) return selected.get();
        if (inMemoryOnly) return new GraphQuery(store);
        String workspace = readActiveWorkspace();
        GraphQuery query = workspace == null ? null : select(workspace, null, true);
        return query == null ? new GraphQuery(new GraphStore()) : query;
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
        GraphQuery query;
        if (workspaceId == null && snapshotId == null) {
            // Even a tool that can run before indexing gets a consistent view for the whole call.
            query = graph();
        } else {
            String workspace = workspaceId != null ? workspaceId : readActiveWorkspace();
            if (!validWorkspace(workspace)) return Optional.empty();
            query = select(workspace, snapshotId, false);
            if (query == null) return Optional.empty();
        }
        return Optional.of(ScopedValue.where(selected, query).call(action::get));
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
        if (!validWorkspace(workspace)) return List.of();
        return retained(new SnapshotStore(Path.of(cacheDir), workspace).manifest());
    }

    private static List<Snapshot> retained(SnapshotStore.Manifest manifest) {
        List<Snapshot> snapshots = new ArrayList<>();
        if (manifest.complete() != null) snapshots.add(new Snapshot(manifest.complete(), true));
        if (manifest.partial() != null) snapshots.add(new Snapshot(manifest.partial(), false));
        return List.copyOf(snapshots);
    }

    /** Resolve the requested id against the manifest before consulting either cached graph. */
    private GraphQuery select(String workspace, String snapshot, boolean active) throws IOException {
        SnapshotStore snapshots = new SnapshotStore(Path.of(cacheDir), workspace);
        // Another server may replace the snapshot between the two reads; its successor is there then.
        for (int attempt = 0; attempt < 5; attempt++) {
            SnapshotStore.Manifest manifest = snapshots.manifest();
            String id = snapshot != null ? snapshot : manifest.active();
            if (id == null || !manifest.retains(id)) return null;
            Location found = new Location(workspace, id);
            GraphStore target;
            if (found.equals(loaded)) {
                target = store;
            } else if (found.equals(otherLoaded)) {
                target = otherStore;
            } else {
                beforeRead.run();
                target = new GraphStore();
                if (!snapshots.load(id, target)) continue;
                if (active) {
                    store = target;
                    loaded = found;
                } else {
                    otherStore = target;
                    otherLoaded = found;
                }
            }
            return new GraphQuery(target, retained(manifest));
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

    static boolean validWorkspace(String workspace) {
        return workspace != null && WORKSPACE_KEY.matcher(workspace).matches();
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
        return SnapshotStore.activeWorkspace(Path.of(cacheDir));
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
