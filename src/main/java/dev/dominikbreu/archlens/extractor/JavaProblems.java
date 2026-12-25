package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.frontend.FrontendDiagnostic;
import dev.dominikbreu.archlens.extractor.frontend.Severity;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.core.compiler.IProblem;
import spoon.Launcher;
import spoon.support.compiler.jdt.JDTBasedSpoonCompiler;

/**
 * Finds Java files that Spoon could read only in part. Unknown types do not count, because sources are
 * analyzed without their libraries.
 */
final class JavaProblems {
    private JavaProblems() {}

    /**
     * Lists the files with syntax errors after a model was built.
     *
     * @param launcher the launcher that built it
     * @return the first error of each such file, with absolute paths
     */
    static List<FrontendDiagnostic> in(Launcher launcher) {
        if (!(launcher.getModelBuilder() instanceof JDTBasedSpoonCompiler compiler)) return List.of();
        Map<String, FrontendDiagnostic> first = new LinkedHashMap<>();
        for (CategorizedProblem problem : compiler.getProblems()) {
            if (!problem.isError() || (problem.getID() & IProblem.Syntax) == 0) continue;
            String file = new String(problem.getOriginatingFileName());
            first.putIfAbsent(
                    file,
                    new FrontendDiagnostic(
                            Severity.ERROR,
                            "syntax",
                            problem.getMessage(),
                            new SourceLocation(file, problem.getSourceLineNumber())));
        }
        return List.copyOf(first.values());
    }

    /**
     * Describes a module without any Java model.
     *
     * @param failure why there is none
     * @return a diagnostic without location
     */
    static FrontendDiagnostic wholeModule(Throwable failure) {
        return new FrontendDiagnostic(
                Severity.ERROR, "frontend-failure", "The Java sources could not be read: " + failure, null);
    }
}
