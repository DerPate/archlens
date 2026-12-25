package dev.dominikbreu.archlens.build;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Settings read from a Groovy or Kotlin build script without running it. Only literal values are found.
 */
final class GradleScript {

    private static final Pattern MAIN_CLASS =
            Pattern.compile("(?:^|\\.)\\s*mainClass(?:Name)?\\s*(?:=|\\.set\\s*\\()\\s*([\"'])([\\w.$]+)\\1");

    /** Blocks that configure what the project starts, unlike those of single tasks. */
    private static final Pattern APPLICATION =
            Pattern.compile("(?:.*\\.)?(?:application|springBoot)|(?:.*\\.)?configure\\s*<\\s*JavaApplication\\s*>.*");

    /** Statements outside such a block that say the same. */
    private static final Pattern APPLICATION_SETTING =
            Pattern.compile("(?:application|springBoot)\\s*\\.\\s*mainClass.*|mainClassName\\b.*");

    private static final Pattern KOTLIN_VERSION = Pattern.compile("\\blanguageVersion\\s*(?:=|\\.set\\s*\\()\\s*"
            + "(?:(?:\\w+\\.)*KotlinVersion\\.KOTLIN_(\\d+_\\d+)|[\"'](\\d+\\.\\d+)[\"'])");

    private GradleScript() {}

    /**
     * Finds the main class of the project's application.
     *
     * @param script build script
     * @return class name, or {@code null} if none or several are set
     */
    static String mainClass(String script) {
        Set<String> found = new LinkedHashSet<>();
        Deque<String> blocks = new ArrayDeque<>();
        StringBuilder statement = new StringBuilder();
        String code = withoutComments(script) + "\n";
        char quote = 0;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (quote != 0) {
                if (c == quote || c == '\n') quote = 0;
                statement.append(c);
                continue;
            }
            switch (c) {
                case '"', '\'' -> {
                    quote = c;
                    statement.append(c);
                }
                case '{' -> {
                    blocks.push(statement.toString().strip());
                    statement.setLength(0);
                }
                case '}', '\n', ';' -> {
                    collect(statement.toString().strip(), blocks.peek(), found);
                    statement.setLength(0);
                    if (c == '}') blocks.poll();
                }
                default -> statement.append(c);
            }
        }
        return found.size() == 1 ? found.iterator().next() : null;
    }

    private static void collect(String statement, String block, Set<String> found) {
        boolean applies = block == null
                ? APPLICATION_SETTING.matcher(statement).matches()
                : APPLICATION.matcher(block).matches();
        if (!applies) return;
        Matcher setting = MAIN_CLASS.matcher(statement);
        if (setting.find()) found.add(setting.group(2));
    }

    /**
     * Finds the Kotlin language version the script sets.
     *
     * @param script build script
     * @return version such as {@code 2.1}, or {@code null}
     */
    static String kotlinVersion(String script) {
        Matcher setting = KOTLIN_VERSION.matcher(withoutComments(script));
        if (!setting.find()) return null;
        return setting.group(1) != null ? setting.group(1).replace('_', '.') : setting.group(2);
    }

    /** Blanks comments, but not what looks like one inside a string, such as a URL. */
    private static String withoutComments(String script) {
        return Pattern.compile("(\"(?:\\\\.|[^\"\\\\\\n])*+\"|'(?:\\\\.|[^'\\\\\\n])*+')|//[^\\n]*|/\\*(?s:.*?)\\*/")
                .matcher(script)
                .replaceAll(match -> match.group(1) == null ? " " : Matcher.quoteReplacement(match.group(1)));
    }
}
