package dev.dominikbreu.archlens.cache;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * The retained snapshots of one workspace: the latest complete one and the latest partial one. Graph files
 * never change. A small manifest names the retained ones and is replaced in one step, so that a reader sees
 * either the previous state or the next.
 */
final class SnapshotStore {
    private static final Logger LOG = LoggerFactory.getLogger(SnapshotStore.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String GRAPH_PREFIX = "architecture-graph.v3.";
    private static final String GRAPH_SUFFIX = ".graphson";
    private static final String MARKER = "active-workspace.txt";
    private static final String MANIFEST = "snapshots.v3.json";
    private static final String STAGING_PREFIX = ".staging-";
    /** Graph files of versions before snapshots. */
    private static final Pattern OTHER_VERSION = Pattern.compile("architecture-graph\\.v\\d+\\.graphson");
    /** The only shape of an id, which becomes part of a file name. */
    private static final Pattern SNAPSHOT_ID = Pattern.compile("\\d{8}T\\d{6}Z-[0-9a-f]{8}");

    /** File locks exclude other processes only. */
    private static final ConcurrentHashMap<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();

    /** Points at which publication can end. All but the last leave the previous state. */
    enum Step {
        /** The graph is in a file nobody reads. */
        WRITTEN,
        /** That file was read back. */
        VALIDATED,
        /** The file has its final name, but no manifest mentions it. */
        PLACED,
        /** Readers still use the previous workspace until the manifest names the new graph. */
        MARKED,
        /** The manifest names it. */
        ACTIVATED
    }

    /**
     * Ids of the retained snapshots.
     *
     * @param complete latest complete one, or {@code null}
     * @param partial latest partial one, or {@code null}
     * @param inputs digest of what the complete one was made from, or {@code null} if it must not be reused
     */
    record Manifest(String complete, String partial, String inputs) {
        static final Manifest EMPTY = new Manifest(null, null, null);

        /** Returns the snapshot readers get by default, or {@code null}. */
        String active() {
            return complete != null ? complete : partial;
        }

        private Manifest with(String id, boolean isComplete, String madeFrom) {
            return isComplete ? new Manifest(id, partial, madeFrom) : new Manifest(complete, id, inputs);
        }

        boolean retains(String id) {
            return id.equals(complete) || id.equals(partial);
        }
    }

    /** Something that can be written to a file. */
    @FunctionalInterface
    private interface Content {
        void writeTo(OutputStream out) throws IOException;
    }

    private final Path root;
    private final String workspace;
    private final Path directory;

    /**
     * Opens the snapshots of a workspace.
     *
     * @param root cache directory
     * @param workspace workspace key
     */
    SnapshotStore(Path root, String workspace) {
        this.root = root.toAbsolutePath().normalize();
        this.workspace = workspace;
        this.directory = this.root.resolve("workspaces").resolve(workspace);
    }

    Path directory() {
        return directory;
    }

    /**
     * A switch in progress records the destination, candidate id and fallback workspace in the marker.
     * The manifest rename commits both changes, even if the writer dies before simplifying the marker.
     */
    static String activeWorkspace(Path root) throws IOException {
        String marker;
        try {
            marker = Files.readString(root.resolve(MARKER));
        } catch (NoSuchFileException _) {
            return null;
        }
        String[] parts = marker.strip().split("\n", -1);
        if (!ModelCache.validWorkspace(parts[0])) return null;
        if (parts.length == 1) return parts[0];
        if (parts.length != 3 || !SNAPSHOT_ID.matcher(parts[1]).matches()) return null;
        if (new SnapshotStore(root, parts[0]).readForUpdate().retains(parts[1])) return parts[0];
        return ModelCache.validWorkspace(parts[2]) ? parts[2] : null;
    }

    /** Serialize changes to the shared marker, including activation of an existing snapshot. */
    boolean reactivate(String id, Runnable beforeActivation) throws IOException {
        return locked(root, () -> {
            if (!id.equals(manifest().complete())) return false;
            beforeActivation.run();
            replace(root.resolve(MARKER), workspace);
            return true;
        });
    }

    private void activate(String id, Manifest after, Consumer<Step> observer) throws IOException {
        locked(root, () -> {
            Path marker = root.resolve(MARKER);
            String previous = activeWorkspace(root);
            boolean switching = !workspace.equals(previous);
            replace(marker, switching ? workspace + "\n" + id + "\n" + Objects.toString(previous, "-") : workspace);
            observer.accept(Step.MARKED);
            replace(directory.resolve(MANIFEST), JSON.writeValueAsString(after));
            if (switching) {
                try {
                    replace(marker, workspace);
                } catch (IOException | RuntimeException failure) {
                    LOG.warn("Snapshot committed, keeping the conditional workspace marker", failure);
                }
            }
            return null;
        });
    }

    /**
     * Publishes a graph. Until the last step an exception leaves the previous state in place.
     *
     * @param id id of the snapshot
     * @param complete whether it covers all input
     * @param inputs digest of what it was made from, or {@code null} if it must not be reused
     * @param graph the graph; its content is written, not changed
     * @param observer told about each step; may throw to give up
     * @return the retained snapshots afterwards
     * @throws IOException if the graph cannot be written or read back
     */
    Manifest publish(String id, boolean complete, String inputs, GraphStore graph, Consumer<Step> observer)
            throws IOException {
        return locked(directory, () -> {
            Manifest before = readForUpdate();
            // Nobody else publishes now, so whatever the manifest does not name is left over. Without a usable
            // manifest that is only certain once there is a new one.
            if (before.retains(id)) throw new IOException("Snapshot id is already in use: " + id);
            if (!Manifest.EMPTY.equals(before)) removeAllBut(before);
            Path staged = directory.resolve(STAGING_PREFIX + id);
            Path placed = file(id);
            Manifest after = before.with(id, complete, inputs);
            try {
                writeAndValidate(staged, graph, observer);
                Files.move(staged, placed, StandardCopyOption.ATOMIC_MOVE);
                observer.accept(Step.PLACED);
                activate(id, after, observer);
            } catch (IOException | RuntimeException failure) {
                Files.deleteIfExists(staged);
                Files.deleteIfExists(placed);
                throw failure;
            }
            try {
                removeAllBut(after);
                observer.accept(Step.ACTIVATED);
            } catch (IOException | RuntimeException failure) {
                LOG.warn("Snapshot committed, deferring cleanup", failure);
            }
            return after;
        });
    }

    @FunctionalInterface
    private interface Update<T> {
        T run() throws IOException;
    }

    /** Writers in one JVM also need a local lock. A close failure cannot undo a committed update. */
    private static <T> T locked(Path directory, Update<T> update) throws IOException {
        ReentrantLock lock = LOCKS.computeIfAbsent(directory, _ -> new ReentrantLock());
        lock.lock();
        T result = null;
        boolean done = false;
        try (FileChannel channel = FileChannel.open(
                        directory.resolve(".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock _ = channel.lock()) {
            result = update.run();
            done = true;
        } catch (IOException | RuntimeException failure) {
            if (!done) throw failure;
            LOG.warn("Could not close the cache lock", failure);
        } finally {
            lock.unlock();
        }
        return result;
    }

    private static void writeAndValidate(Path staged, GraphStore graph, Consumer<Step> observer) throws IOException {
        try {
            write(staged, graph::writeTo);
            observer.accept(Step.WRITTEN);
            GraphStore stored = new GraphStore();
            try (InputStream in = Files.newInputStream(staged)) {
                stored.readFrom(in);
            }
            if (stored.vertexCount() != graph.vertexCount()
                    || stored.edgeCount() != graph.edgeCount()
                    || !Objects.equals(stored.report, graph.report)) {
                throw new IOException("the stored graph differs from the extracted one");
            }
            observer.accept(Step.VALIDATED);
        } catch (RuntimeException given) {
            throw given;
        } catch (Exception failure) {
            throw new IOException("Failed to serialize graph: " + failure.getMessage(), failure);
        }
    }

    /**
     * Reads the manifest.
     *
     * @return the retained snapshots, without any if none was published
     * @throws IOException if the manifest is damaged, or only another version of ArchLens published here
     */
    Manifest manifest() throws IOException {
        Path file = directory.resolve(MANIFEST);
        try {
            Manifest manifest = JSON.readValue(Files.readString(file), Manifest.class);
            if (manifest != null && valid(manifest.complete()) && valid(manifest.partial())) return manifest;
        } catch (NoSuchFileException _) {
            if (hasOtherVersion()) {
                throw new UnusableManifest("Workspace '" + directory.getFileName() + "' was indexed by another ArchLens"
                        + " version whose graph format is incompatible. Run index_workspace again.");
            }
            return Manifest.EMPTY;
        } catch (JacksonException _) {
            // Reported below.
        }
        throw new UnusableManifest("The snapshot list " + file + " is damaged. Run index_workspace again.");
    }

    private static boolean valid(String id) {
        return id == null || SNAPSHOT_ID.matcher(id).matches();
    }

    /** A manifest that will not become usable again, unlike one that cannot be read at the moment. */
    private static final class UnusableManifest extends IOException {
        private static final long serialVersionUID = 1L;

        private UnusableManifest(String message) {
            super(message);
        }
    }

    private Manifest readForUpdate() throws IOException {
        try {
            return manifest();
        } catch (UnusableManifest replaced) {
            LOG.info("Starting without earlier snapshots: {}", replaced.getMessage());
            return Manifest.EMPTY;
        }
    }

    private boolean hasOtherVersion() throws IOException {
        if (!Files.isDirectory(directory)) return false;
        try (var files = Files.list(directory)) {
            return files.anyMatch(file -> OTHER_VERSION.matcher(name(file)).matches());
        }
    }

    /**
     * Reads a snapshot's graph.
     *
     * @param id id named by a manifest
     * @param target receives the graph
     * @return whether the file still exists; it does not if a newer snapshot has replaced it
     * @throws IOException if it cannot be read
     */
    boolean load(String id, GraphStore target) throws IOException {
        try {
            try (InputStream in = Files.newInputStream(file(id))) {
                target.readFrom(in);
            }
            return true;
        } catch (NoSuchFileException _) {
            return false;
        } catch (Exception failure) {
            throw new IOException("Failed to load graph: " + failure.getMessage(), failure);
        }
    }

    /**
     * Tells whether a snapshot's graph is on disk.
     *
     * @param id id named by a manifest
     * @return whether its file exists
     */
    boolean has(String id) {
        return Files.isRegularFile(file(id));
    }

    private static String name(Path file) {
        return String.valueOf(file.getFileName());
    }

    private Path file(String id) {
        return directory.resolve(GRAPH_PREFIX + id + GRAPH_SUFFIX);
    }

    /** Removes unretained graphs. One that is still being read on Windows stays until the next run. */
    private void removeAllBut(Manifest retained) throws IOException {
        List<Path> obsolete = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
            for (Path file : files) {
                String name = name(file);
                boolean graph = name.startsWith(GRAPH_PREFIX) && name.endsWith(GRAPH_SUFFIX);
                if (name.startsWith(STAGING_PREFIX)
                        || graph
                                && !retained.retains(
                                        name.substring(GRAPH_PREFIX.length(), name.length() - GRAPH_SUFFIX.length()))) {
                    obsolete.add(file);
                }
            }
        }
        for (Path file : obsolete) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException busy) {
                LOG.debug("Cannot delete {} yet", file, busy);
            }
        }
    }

    /**
     * Replaces a small text file in one step.
     *
     * @param file file to replace
     * @param content its new content
     * @throws IOException if that is impossible; the previous content then remains
     */
    private static void replace(Path file, String content) throws IOException {
        Path next = Files.createTempFile(Objects.requireNonNull(file.getParent()), STAGING_PREFIX, null);
        try {
            write(next, out -> out.write(content.getBytes(StandardCharsets.UTF_8)));
            Files.move(next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            Files.deleteIfExists(next);
            throw failure;
        }
    }

    /** Writes a file and waits until it is on the disk, so that a later rename cannot overtake it. */
    private static void write(Path file, Content content) throws IOException {
        try (FileChannel channel = FileChannel.open(
                file, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            OutputStream out = new BufferedOutputStream(Channels.newOutputStream(channel), 1 << 16);
            content.writeTo(out);
            out.flush();
            channel.force(true);
        }
    }
}
