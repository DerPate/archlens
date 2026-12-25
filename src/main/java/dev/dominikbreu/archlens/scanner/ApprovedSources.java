package dev.dominikbreu.archlens.scanner;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/**
 * The files source discovery found, and the folders on the way to them. Folders are compared by real
 * path, as Spoon resolves links while it walks.
 */
final class ApprovedSources {
    private final Set<Path> files = new HashSet<>();
    private final Set<Path> folders = new HashSet<>();

    private ApprovedSources() {}

    static ApprovedSources of(Collection<File> sources) {
        ApprovedSources approved = new ApprovedSources();
        Set<File> visited = new HashSet<>();
        for (File source : sources) {
            File parent = source.getAbsoluteFile().getParentFile();
            approved.files.add(realPath(parent).resolve(source.getName()));
            for (File folder = parent; folder != null && visited.add(folder); folder = folder.getParentFile()) {
                approved.folders.add(realPath(folder));
            }
        }
        return approved;
    }

    /** Tells whether a folder's file is approved. */
    boolean contains(File folder, String fileName) {
        return files.contains(realPath(folder).resolve(fileName));
    }

    /** Tells whether an approved file lies in or below a folder. */
    boolean leadsToSource(File folder) {
        return folders.contains(realPath(folder));
    }

    private static Path realPath(File file) {
        try {
            return file.toPath().toRealPath();
        } catch (IOException _) {
            return file.toPath().toAbsolutePath().normalize();
        }
    }
}
