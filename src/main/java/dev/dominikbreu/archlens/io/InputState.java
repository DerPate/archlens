package dev.dominikbreu.archlens.io;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Everything an index run depends on, reduced to a digest: two runs with the same digest give the same
 * result.
 *
 * <p>Files are not selected by what readers are known to look for, so that a new reader cannot be
 * forgotten here. All files below the project roots count, except in directories no reader enters. What
 * readers asked for beyond that shows in {@link ReadBoundary#asked()}, and {@link #covers} tells whether
 * the digest can stand for it.
 */
public final class InputState {
    /** Larger files count by size and time. They are data rather than sources. */
    private static final long LARGE = 8L << 20;

    /** Reading waits for the disk, above all on network mounts. */
    private static final int READERS = 8;

    /** Output of build tools, when it lies directly in a project directory. */
    private static final Set<String> BUILD_OUTPUT = Set.of("build", "target", "bin");

    private static final List<String> BUILD_FILES =
            List.of("pom.xml", "build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts");

    /** Directories that readers search completely, whatever the names in them. */
    private static final List<Path> SEARCHED_COMPLETELY =
            List.of(Path.of("src/main/java"), Path.of("src/main/kotlin"), Path.of("src/main/resources"));

    private final Set<Path> roots;
    private final Set<Path> skipped;
    private final String digest;

    private InputState(Set<Path> roots, Set<Path> skipped, String digest) {
        this.roots = Set.copyOf(roots);
        this.skipped = Set.copyOf(skipped);
        this.digest = digest;
    }

    /**
     * Reads the current state.
     *
     * @param projectPaths project roots, in the order they are indexed
     * @param classpath supplied libraries, in order
     * @param version version of the server
     * @return the state; without a digest if something could not be read
     * @throws IllegalArgumentException if a root leaves its Git checkout through a symbolic link
     */
    public static InputState of(List<String> projectPaths, List<String> classpath, String version) {
        Collector found = new Collector();
        found.note("archlens", version, Code.IDENTITY);
        // The Kotlin analysis reads the classes of the running JDK.
        found.note("java", System.getProperty("java.home"), Runtime.version().toString());
        ReadBoundary.within(projectPaths, ReadBoundary::areas).stream()
                .map(Path::toString)
                .sorted()
                .forEach(area -> found.note("area", area));
        Set<Path> roots = new HashSet<>();
        for (String path : projectPaths) {
            found.note("project", path);
            Path root = found.real(path);
            if (root != null) {
                roots.add(root);
                found.walk(root, true);
            }
        }
        for (String path : classpath) {
            found.note("library", path);
            Path library = found.real(path);
            if (library != null) found.walk(library, false);
        }
        return new InputState(roots, found.skipped, found.digest());
    }

    /**
     * Returns the digest.
     *
     * @return digest of all inputs, or empty if some could not be read
     */
    public Optional<String> digest() {
        return Optional.ofNullable(digest);
    }

    /**
     * Tells whether the digest changes whenever one of the given files does.
     *
     * @param paths real paths of files or directories, existing or not
     * @return whether all lie where files were compared
     */
    public boolean covers(Collection<Path> paths) {
        return paths.stream()
                .allMatch(path -> roots.stream().anyMatch(path::startsWith)
                        && skipped.stream().noneMatch(path::startsWith));
    }

    /** Gathers entries in a fixed order while other threads read the files. */
    private static final class Collector {
        private final List<Future<String>> entries = new ArrayList<>();
        private final Set<Path> skipped = new HashSet<>();
        private final ExecutorService readers = Executors.newFixedThreadPool(READERS);
        private boolean incomplete;

        private void note(String... parts) {
            entries.add(CompletableFuture.completedFuture(String.join("\0", parts)));
        }

        private Path real(String path) {
            try {
                return new File(path).toPath().toRealPath();
            } catch (IOException _) {
                incomplete = true;
                return null;
            }
        }

        private void walk(Path root, boolean project) {
            try {
                List<Path> files = new ArrayList<>();
                List<BasicFileAttributes> attributes = new ArrayList<>();
                Files.walkFileTree(root, new SimpleFileVisitor<>() {
                    /**
                     * Records a directory unless no reader enters it.
                     *
                     * @param directory the directory
                     * @param attrs its attributes
                     * @return whether to look inside
                     */
                    @Override
                    public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attrs) {
                        if (project && isSkipped(root, directory)) {
                            skipped.add(directory);
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        files.add(directory);
                        attributes.add(attrs);
                        return FileVisitResult.CONTINUE;
                    }

                    /**
                     * Records a file, link or other entry.
                     *
                     * @param file the entry
                     * @param attrs its attributes
                     * @return always to go on
                     */
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        files.add(file);
                        attributes.add(attrs);
                        return FileVisitResult.CONTINUE;
                    }

                    /**
                     * Notes that the state cannot be known completely.
                     *
                     * @param file what could not be read
                     * @param failure the reason
                     * @return always to go on
                     */
                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException failure) {
                        incomplete = true;
                        return FileVisitResult.CONTINUE;
                    }
                });
                // The order in which a directory lists its files may differ from one time to the next.
                List<Integer> order = new ArrayList<>();
                for (int i = 0; i < files.size(); i++) order.add(i);
                order.sort(Comparator.comparing(files::get));
                for (int i : order) add(root, files.get(i), attributes.get(i), project);
            } catch (IOException _) {
                incomplete = true;
            }
        }

        private void add(Path root, Path file, BasicFileAttributes attributes, boolean project) {
            String name = root.relativize(file).toString();
            if (attributes.isDirectory()) {
                note("directory", name);
            } else if (attributes.isSymbolicLink()) {
                // A linked library file is read, but lies elsewhere.
                if (!project) incomplete = true;
                note("link", name, target(file));
            } else if (!attributes.isRegularFile()) {
                note("other", name);
            } else if (attributes.size() > LARGE) {
                note(
                        "large",
                        name,
                        Long.toString(attributes.size()),
                        attributes.lastModifiedTime().toString());
            } else {
                entries.add(readers.submit(() -> "file\0" + name + "\0" + hash(Files.readAllBytes(file))));
            }
        }

        private static String target(Path link) {
            try {
                return link.toRealPath().toString();
            } catch (IOException _) {
                return "missing";
            }
        }

        private String digest() {
            try (readers) {
                StringBuilder all = new StringBuilder();
                for (Future<String> entry : entries) all.append(entry.get()).append("\0\0");
                return incomplete ? null : hash(all.toString().getBytes(StandardCharsets.UTF_8));
            } catch (ExecutionException _) {
                return null;
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
    }

    /** Tells whether no reader enters a directory. */
    private static boolean isSkipped(Path root, Path directory) {
        if (directory.equals(root)) return false;
        String name = String.valueOf(directory.getFileName());
        if (".git".equals(name)) return true;
        Path inside = root.relativize(directory);
        for (Path parent = inside; parent != null; parent = parent.getParent()) {
            if (SEARCHED_COMPLETELY.stream().anyMatch(parent::endsWith)) return false;
        }
        if (name.startsWith(".") || "node_modules".equals(name)) return true;
        Path parent = directory.getParent();
        return BUILD_OUTPUT.contains(name)
                && (root.equals(parent)
                        || BUILD_FILES.stream().anyMatch(file -> Files.isRegularFile(parent.resolve(file))));
    }

    private static String hash(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is not available", error);
        }
    }

    /** Tells builds of the same version apart. */
    private static final class Code {
        private static final String IDENTITY = identity();

        private static String identity() {
            try {
                CodeSource source = InputState.class.getProtectionDomain().getCodeSource();
                if (source == null) return "unknown";
                List<String> files = new ArrayList<>();
                try (var classes = Files.walk(Path.of(source.getLocation().toURI()))) {
                    for (Path file : classes.sorted().toList()) {
                        BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
                        files.add(file + " " + attributes.size() + " " + attributes.lastModifiedTime());
                    }
                }
                return hash(String.join("\0", files).getBytes(StandardCharsets.UTF_8));
            } catch (IOException | URISyntaxException _) {
                return "unknown";
            }
        }
    }
}
