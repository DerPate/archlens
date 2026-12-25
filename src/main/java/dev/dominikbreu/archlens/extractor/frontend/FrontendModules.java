package dev.dominikbreu.archlens.extractor.frontend;

import dev.dominikbreu.archlens.build.BuildModule;
import dev.dominikbreu.archlens.build.BuildProject;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** Describes detected build modules as frontend inputs. */
public final class FrontendModules {

    private FrontendModules() {}

    /**
     * Describes all modules of the indexed projects.
     *
     * <p>A module is identified by its project's directory name and its path in the project, so equal
     * directory names in different places stay apart and an id does not depend on where a project lies.
     * Module dependencies are not read from the build: every module may see the others of its project,
     * which can make a reference ambiguous but never hides a target.
     *
     * @param projects detected projects; one listed twice counts once
     * @param classpath absolute paths of explicitly supplied libraries, visible to all modules
     * @return module inputs in project order
     */
    public static List<FrontendModule> of(List<BuildProject> projects, List<String> classpath) {
        List<FrontendModule> result = new ArrayList<>();
        Set<Path> described = new HashSet<>();
        for (BuildProject project : projects) {
            Path root = absolute(project.root());
            if (!described.add(root)) continue;
            String name = projectName(root, projects);
            Map<String, BuildModule> modules = new LinkedHashMap<>();
            for (BuildModule module : project.modules()) {
                String path = relative(root, absolute(module.root()));
                modules.putIfAbsent(path.isEmpty() ? name : name + "/" + path, module);
            }
            modules.forEach((id, module) -> result.add(new FrontendModule(
                    id,
                    absolute(module.root()).toString(),
                    sources(module),
                    modules.keySet().stream()
                            .filter(other -> !other.equals(id))
                            .sorted()
                            .toList(),
                    classpath,
                    new FrontendSettings(module.kotlinVersion(), null))));
        }
        return result;
    }

    /** Numbers projects that share a directory name by path, whatever order they were passed in. */
    private static String projectName(Path root, List<BuildProject> projects) {
        String name = String.valueOf(root.getFileName());
        int position = projects.stream()
                .map(project -> absolute(project.root()))
                .filter(other -> name.equals(String.valueOf(other.getFileName())))
                .distinct()
                .sorted()
                .toList()
                .indexOf(root);
        return position == 0 ? name : name + "#" + (position + 1);
    }

    private static List<SourceFile> sources(BuildModule module) {
        return Stream.concat(
                        module.javaSources().stream().map(file -> source(module, Language.JAVA, file)),
                        module.kotlinSources().stream().map(file -> source(module, Language.KOTLIN, file)))
                .toList();
    }

    private static SourceFile source(BuildModule module, Language language, File file) {
        return new SourceFile(language, relative(absolute(module.root()), absolute(file)), fingerprint(file));
    }

    private static String fingerprint(File file) {
        try {
            byte[] content = Files.readAllBytes(file.toPath());
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (IOException _) {
            return null;
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is not available", error);
        }
    }

    private static Path absolute(File file) {
        return file.toPath().toAbsolutePath().normalize();
    }

    private static String relative(Path root, Path path) {
        return root.relativize(path).toString().replace(File.separatorChar, '/');
    }
}
