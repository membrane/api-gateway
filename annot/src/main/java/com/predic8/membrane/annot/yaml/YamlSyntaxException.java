/* Copyright 2026 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.annot.yaml;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonParser;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.reader.ReaderException;

import java.nio.file.Path;
import java.util.List;

import static com.predic8.membrane.common.TerminalColorsMini.*;
import static java.lang.Math.max;
import static java.lang.Math.min;

/**
 * A configuration file that is not well-formed YAML. There is no parsed node a
 * {@link ParsingContext} could point at, so the exception keeps the source lines around the error
 * and shows them in the report instead.
 */
public class YamlSyntaxException extends ConfigurationParsingException {

    private static final int LINES_BEFORE = 5;
    private static final int LINES_AFTER = 1;

    private final int line;
    private final int firstExcerptLine;
    private final List<String> excerpt;

    private YamlSyntaxException(String message, JsonParseException cause, int line, List<String> lines, Path sourceFile) {
        super(message, cause, null);
        this.line = line;
        firstExcerptLine = max(1, line - LINES_BEFORE);
        final var lastExcerptLine = min(lines.size(), line + LINES_AFTER);
        excerpt = firstExcerptLine <= lastExcerptLine ? List.copyOf(lines.subList(firstExcerptLine - 1, lastExcerptLine)) : List.of();
        setSourceFile(sourceFile);
    }

    /**
     * @param yaml       the text that failed to parse
     * @param sourceFile the file the text was read from, or {@code null} if unknown
     */
    public static YamlSyntaxException of(JsonParseException e, String yaml, Path sourceFile) {
        final var lines = yaml.lines().toList();
        final var location = Location.of(e, yaml);
        return new YamlSyntaxException(
                describe(e, location, lines, sourceFile),
                e,
                location.line(),
                lines,
                sourceFile);
    }

    public int getLine() {
        return line;
    }

    /**
     * The lines before and after the error, numbered, with the line of the error marked.
     */
    @Override
    public String getFormattedReport() {
        final var width = String.valueOf(firstExcerptLine + excerpt.size() - 1).length();
        final var report = new StringBuilder();
        for (int i = 0; i < excerpt.size(); i++) {
            final var number = firstExcerptLine + i;
            if (!report.isEmpty())
                report.append("\n");
            report.append(number == line ? RED() + "> " : CYAN() + "  ")
                    .append(("%" + width + "d | %s").formatted(number, excerpt.get(i)))
                    .append(RESET());
        }
        return report.toString();
    }

    private static String describe(JsonParseException e, Location location, List<String> lines, Path sourceFile) {
        final var message = "Invalid YAML%s at line %d, column %d: %s".formatted(
                sourceFile == null ? "" : " in " + sourceFile.toAbsolutePath().normalize(),
                location.line(),
                location.column(),
                location.problem());
        final var hint = hint(e, location, lines);
        if (hint == null)
            return message;
        return (message.endsWith(".") ? message.substring(0, message.length() - 1) : message) + ". " + hint;
    }

    /**
     * Hints at a document separator only where it was obviously meant (#3576): a second top-level
     * key of the same name, or a line of dashes that is not exactly {@code ---}. A single
     * {@code -} is reported on its own line; longer dashes start a key, so the error is reported on
     * the next line and the dashes are the line of its context.
     */
    private static String hint(JsonParseException e, Location location, List<String> lines) {
        if (isDuplicateTopLevelKey(e))
            return "Multiple configurations must be separated by '---'.";
        if (isMalformedSeparator(lineAt(lines, location.line())) || isMalformedSeparator(lineAt(lines, location.contextLine())))
            return "To separate configurations, use a line with exactly '---'.";
        return null;
    }

    private static boolean isMalformedSeparator(String lineText) {
        return lineText.matches("-+\\s*") && !lineText.matches("---\\s*");
    }

    private static boolean isDuplicateTopLevelKey(JsonParseException e) {
        return e.getOriginalMessage().startsWith("Duplicate field")
               && e.getProcessor() instanceof JsonParser parser
               && parser.getParsingContext().getParent() != null
               && parser.getParsingContext().getParent().inRoot();
    }

    private static String lineAt(List<String> lines, int line) {
        return line >= 1 && line <= lines.size() ? lines.get(line - 1) : "";
    }

    /**
     * SnakeYAML's own message repeats the position of the problem and of its context in several
     * lines. Only the problem and, if the parser was inside a construct, where that construct
     * starts, are kept.
     */
    private record Location(int line, int column, String problem, int contextLine) {

        static Location of(JsonParseException e, String yaml) {
            if (e.getCause() instanceof MarkedYAMLException m && m.getProblemMark() != null && m.getProblem() != null) {
                // SnakeYAML counts from 0, Jackson and editors from 1
                return new Location(m.getProblemMark().getLine() + 1, m.getProblemMark().getColumn() + 1, m.getProblem() + context(m),
                        m.getContextMark() == null ? 0 : m.getContextMark().getLine() + 1);
            }
            if (e.getCause() instanceof ReaderException r)
                return at(yaml, r.getPosition(), r.getMessage());
            return new Location(e.getLocation().getLineNr(), e.getLocation().getColumnNr(), e.getOriginalMessage(), 0);
        }

        /**
         * SnakeYAML reports a character it does not accept by its offset from the start of the text,
         * in code points. Lines end where {@link String#lines()}, which cuts the excerpt, ends them.
         */
        private static Location at(String yaml, int position, String problem) {
            var line = 1;
            var lineStart = 0;
            var offset = 0;
            for (var i = 0; i < yaml.length() && offset < position; offset++) {
                final var c = yaml.codePointAt(i);
                i += Character.charCount(c);
                if (c == '\r' && i < yaml.length() && yaml.charAt(i) == '\n')
                    continue; // the '\n' ends the line
                if (c == '\n' || c == '\r') {
                    line++;
                    lineStart = offset + 1;
                }
            }
            return new Location(line, position - lineStart + 1, problem, 0);
        }

        private static String context(MarkedYAMLException m) {
            if (m.getContext() == null)
                return "";
            if (m.getContextMark() == null)
                return " (%s)".formatted(m.getContext());
            return " (%s that starts at line %d)".formatted(m.getContext(), m.getContextMark().getLine() + 1);
        }
    }
}
