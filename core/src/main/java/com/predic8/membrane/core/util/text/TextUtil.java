/* Copyright 2009, 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.util.text;


import com.predic8.xml.beautifier.HtmlBeautifierFormatter;
import com.predic8.xml.beautifier.StandardXMLBeautifierFormatter;
import com.predic8.xml.beautifier.XMLBeautifier;
import com.predic8.xml.beautifier.XMLBeautifierFormatter;
import org.apache.commons.text.StringEscapeUtils;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.xml.stream.XMLStreamException;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Optional;
import java.util.function.Function;

import static java.lang.Integer.MAX_VALUE;
import static java.nio.charset.StandardCharsets.UTF_16BE;
import static java.nio.charset.StandardCharsets.UTF_16LE;
import static java.nio.charset.StandardCharsets.UTF_8;


public class TextUtil {
    private static final Logger log = LoggerFactory.getLogger(TextUtil.class.getName());

    private static final Charset UTF_32BE = Charset.forName("UTF-32BE");
    private static final Charset UTF_32LE = Charset.forName("UTF-32LE");

    // Guess for a very short XML
    private static final int STRING_BUFFER_INITIAL_CAPACITY_FOR_XML = 250;

    private static final char[] source;
    private static final String[] replace;

    static {
        source = new char[]{'*', '?', '.', '\\', '(', ')', '+', '|', '^', '$', '%', '@'};
        replace = new String[]{".*", ".", "\\.", "\\\\", "\\(", "\\)", "\\+", "\\|", "\\^", "\\$", "\\%", "\\@"};
    }

    /**
     * Returns a {@link Charset} for a given encoding name.
     * <p>
     * Behavior:
     * <ul>
     *   <li>If {@code encoding} is {@code null}, blank, or cannot be resolved, {@code defaultCharset} is returned.</li>
     * </ul>
     *
     * <h4>Examples</h4>
     * <pre>
     * getCharset(null, UTF_8)                  → UTF_8
     * getCharset("latin1", UTF_8)              → ISO_8859-1
     * getCharset("unknown-xyz", UTF_8)         → UTF_8
     * </pre>
     *
     * @param encoding       the charset name as it appears; may be {@code null}
     * @param defaultCharset the charset to fall back to; must be non-null
     * @return the resolved {@link Charset}, or {@code defaultCharset} if resolution fails
     */
    public static Charset getCharset(String encoding, Charset defaultCharset) {
        if (encoding == null || encoding.isEmpty())
            return defaultCharset;
        try {
            return Optional.of(encoding).map(Charset::forName).orElse(defaultCharset);
        } catch (Exception e) {
            log.info("Encoding '{}' caused error: {}, Use default: {}", encoding, e.getMessage(), defaultCharset);
            return defaultCharset;
        }
    }

    public static Charset getCharset(String encoding) {
        return getCharset(encoding, UTF_8);
    }

    public static Charset getCharsetOrDefault(Charset charset) {
        return charset == null ? UTF_8 : charset;
    }

    /**
     * Removes one leading byte order mark (U+FEFF), as left by decoding a UTF-8 body that starts with one.
     *
     * @param s the string, must not be null
     * @return s without its leading byte order mark, or s itself if it does not start with one
     */
    public static String withoutByteOrderMark(String s) {
        return s.startsWith("\uFEFF") ? s.substring(1) : s;
    }

    /**
     * Tells the encoding of a text from its first bytes: from a byte order mark, which it skips, or from
     * where the zero bytes of an ASCII character fall (XML 1.0, Appendix F; RFC 4627, section 3). Anything
     * else is reported as UTF-8, which is enough to recognise ASCII characters such as the
     * {@code <}, <code>{</code> or {@code [} a document starts with.
     * <p>
     * Reads at most four bytes. Afterwards the stream stands at the first character, after a byte
     * order mark if there is one.
     *
     * <h4>Examples</h4>
     * <pre>
     * EF BB BF 3C …   → UTF-8, byte order mark skipped
     * FF FE 3C 00 …   → UTF-16LE, byte order mark skipped
     * 00 3C 00 61 …   → UTF-16BE
     * 3C 00 00 00 …   → UTF-32LE
     * FF D8 FF E0 …   → UTF-8 (JPEG: no text, nothing skipped)
     * </pre>
     *
     * @param stream the text; must support mark and reset, which a {@link BufferedInputStream} does
     * @return the detected encoding, never null
     */
    public static Charset detectEncoding(BufferedInputStream stream) throws IOException {
        stream.mark(4);
        var b = new int[4];
        for (int i = 0; i < 4; i++)
            b[i] = stream.read();
        stream.reset();

        if (b[0] == 0xEF && b[1] == 0xBB && b[2] == 0xBF)
            return skip(stream, 3, UTF_8);
        if (b[0] == 0x00 && b[1] == 0x00 && b[2] == 0xFE && b[3] == 0xFF)
            return skip(stream, 4, UTF_32BE);
        if (b[0] == 0xFF && b[1] == 0xFE && b[2] == 0x00 && b[3] == 0x00)
            return skip(stream, 4, UTF_32LE);
        if (b[0] == 0xFE && b[1] == 0xFF)
            return skip(stream, 2, UTF_16BE);
        if (b[0] == 0xFF && b[1] == 0xFE)
            return skip(stream, 2, UTF_16LE);

        if (b[0] == 0x00 && b[1] == 0x00 && b[2] == 0x00 && b[3] > 0x00)
            return UTF_32BE;
        if (b[0] > 0x00 && b[1] == 0x00 && b[2] == 0x00 && b[3] == 0x00)
            return UTF_32LE;
        if (b[0] == 0x00 && b[1] > 0x00)
            return UTF_16BE;
        if (b[0] > 0x00 && b[1] == 0x00)
            return UTF_16LE;
        return UTF_8;
    }

    private static Charset skip(InputStream in, int bytes, Charset charset) throws IOException {
        in.skipNBytes(bytes);
        return charset;
    }

    /**
     * As HTML is needed for the AdminConsole
     *
     * @param reader XML
     * @param asHTML Should output formatted as XML
     * @return Formatted string
     * @throws Exception
     */
    public static String formatXML(Reader reader, boolean asHTML) throws Exception {
        try {
            StringWriter out = new StringWriter(STRING_BUFFER_INITIAL_CAPACITY_FOR_XML);
            new XMLBeautifier(getXmlBeautifierFormatter(asHTML, out)).parse(reader);
            return out.toString();
        } catch (XMLStreamException e) {
            log.info("Error parsing XML: {}", e.getMessage());
            throw e;
        }
    }

    private static @NotNull XMLBeautifierFormatter getXmlBeautifierFormatter(boolean asHTML, StringWriter out) {
        return asHTML ? new HtmlBeautifierFormatter(out, 0) : new StandardXMLBeautifierFormatter(out, 4);
    }

    public static boolean isNullOrEmpty(String str) {
        return str == null || str.isEmpty();
    }

    public static String globToRegExp(String glob) {
        StringBuilder buf = new StringBuilder();
        buf.append("^");
        for (int i = 0; i < glob.length(); i++) {
            appendReplacement(glob.charAt(i), buf);
        }
        buf.append("$");
        return buf.toString();
    }

    private static void appendReplacement(char c, StringBuilder buf) {
        for (int j = 0; j < source.length; j++) {
            if (c == source[j]) {
                buf.append(replace[j]);
                return;
            }
        }
        buf.append(c);
    }

    public static String toEnglishList(String conjunction, String... args) {
        ArrayList<String> l = new ArrayList<>();
        for (String arg : args)
            if (arg != null && !arg.isEmpty())
                l.add(arg);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size(); i++) {
            sb.append(l.get(i));
            if (i == l.size() - 2) {
                sb.append(" ");
                sb.append(conjunction);
                sb.append(" ");
            }
            if (i < l.size() - 2)
                sb.append(", ");
        }
        return sb.toString();
    }

    public static String capitalizeFirstCharacter(String s) {
        if (s.isEmpty())
            return "";
        return (s.charAt(0) + "").toUpperCase() + s.substring(1);
    }

    public static String linkURL(String url) {
        if (url.startsWith("http://") || url.startsWith("https://")) {
            url = StringEscapeUtils.escapeHtml4(url);
            return "<a href=\"" + url + "\">" + url + "</a>";
        }
        return StringEscapeUtils.escapeHtml4(url);
    }

    public static String removeFinalChar(String s) {
        if (s == null || s.isEmpty())
            return "";
        int end = s.offsetByCodePoints(s.length(), -1);
        return s.substring(0, end);
    }

    /**
     * Counts from 1 cause this is needed for getting lines from Javascript source code.
     *
     * @param s          Multiline string
     * @param lineNumber number of line to return. Counts from 1
     * @return line
     */
    public static String getLineFromMultilineString(String s, int lineNumber) {
        String[] lines = s.split("\\r?\\n");
        if (lineNumber <= 0 || lineNumber > lines.length) return "";
        return lines[lineNumber - 1];
    }

    /**
     * Escapes a value for a single-line log entry so that user-provided content cannot forge log lines or inject
     * terminal escape sequences: backslashes and quotes are backslash-escaped, CR/LF/TAB become \r, \n, \t, and
     * other control characters and the Unicode line separators U+2028/U+2029 become \\uXXXX.
     */
    public static String escapeForLog(String s) {
        return escape(s, TextUtil::logEscape);
    }

    /**
     * Escapes the control characters of an untrusted value that is embedded in a log message, so that it cannot
     * forge log lines or inject terminal escape sequences: CR/LF become \r and \n, other control characters except
     * TAB and the Unicode line separators U+2028/U+2029 become \\uXXXX. Unlike {@link #escapeForLog(String)} quotes
     * and backslashes are kept, so the message stays readable.
     *
     * @return the escaped value, the value itself if nothing needs escaping, or null for null
     */
    public static String escapeControlCharsForLog(String s) {
        if (s == null)
            return null;
        return escape(s, TextUtil::controlCharEscape);
    }

    private static String escape(String s, Function<Character, String> escaper) {
        StringBuilder sb = null;
        for (int i = 0; i < s.length(); i++) {
            String replacement = escaper.apply(s.charAt(i));
            if (replacement == null) {
                if (sb != null) sb.append(s.charAt(i));
                continue;
            }
            if (sb == null) sb = new StringBuilder(s.length() + 16).append(s, 0, i);
            sb.append(replacement);
        }
        return sb == null ? s : sb.toString();
    }

    private static String logEscape(char c) {
        return switch (c) {
            case '\\' -> "\\\\";
            case '"' -> "\\\"";
            case '\n' -> "\\n";
            case '\r' -> "\\r";
            case '\t' -> "\\t";
            default -> Character.isISOControl(c) || c == ' ' || c == ' '
                    ? "\\u%04x".formatted((int) c)
                    : null;
        };
    }

    private static String controlCharEscape(char c) {
        return switch (c) {
            case '\n' -> "\\n";
            case '\r' -> "\\r";
            case '\t' -> null;
            default -> Character.isISOControl(c) || c == '\u2028' || c == '\u2029'
                    ? "\\u%04x".formatted((int) c)
                    : null;
        };
    }

    /**
     * Adjusts the indentation of each line in a multiline string to match the minimum indentation found.
     *
     * @param multilineString The input multiline string to process.
     * @return A string with adjusted indentation.
     */
    public static String unifyIndent(String multilineString) {
        String[] lines = getLines(multilineString);
        return trimLines(lines, getMinIndent(lines)).toString().replaceFirst("\\s*$", "");
    }

    /**
     * Splits a multiline string into an array of strings
     * @param multilineString to split
     * @return array of strings
     */
    public static String @NotNull [] getLines(String multilineString) {
        return multilineString.split("\r?\n");
    }

    public static byte[] unifyIndent(byte[] data, Charset charset) {
        return unifyIndent(new String(data, charset)).getBytes(charset);
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    /**
     * how many characters to remove from start to drop `columns` of indent (tab = 4).
     */
    private static int charsToRemoveForColumns(String s, int columns) {
        int cols = 0, i = 0;
        while (i < s.length() && cols < columns) {
            char c = s.charAt(i);
            if (c == ' ') {
                cols += 1;
                i++;
            } else if (c == '\t') {
                cols += 4;
                i++;
            } else break;
        }
        return i;
    }

    /**
     * Trims excess indentation from each line based on minIndent (columns),
     * drops leading/trailing blank lines, preserves internal blank lines,
     * and produces no trailing newline.
     */
    public static StringBuilder trimLines(String[] lines, int minIndent) {
        // find first/last non-blank lines
        int first = -1, last = -1;
        for (int i = 0; i < lines.length; i++) {
            if (!isBlank(lines[i])) {
                first = i;
                break;
            }
        }
        if (first == -1) return new StringBuilder(); // all blank
        for (int i = lines.length - 1; i >= 0; i--) {
            if (!isBlank(lines[i])) {
                last = i;
                break;
            }
        }

        StringBuilder result = new StringBuilder();
        for (int i = first; i <= last; i++) {
            String line = lines[i];
            if (!isBlank(line)) {
                int curIndent = getCurrentIndent(line);               // tab = 4 per your method
                int cutCols = Math.min(minIndent, curIndent);
                int cutChars = charsToRemoveForColumns(line, cutCols);
                result.append(line.substring(cutChars));
            }
            if (i < last) result.append("\n"); // newline only between kept lines
        }
        return result;
    }

    /**
     * Calculates the current indentation level (number of leading spaces) of a given line.
     *
     * @param line The line to calculate the indentation for.
     * @return The number of leading spaces in the line.
     */
    public static int getCurrentIndent(String line) {
        return line.length() - line.replaceFirst("^\\s+", "").length();
    }

    /**
     * Determines the minimum indentation level (number of leading spaces) across all non-empty lines in an array of lines.
     *
     * @param lines The array of lines to analyze.
     * @return The minimum indent level found among the lines.
     */
    public static int getMinIndent(String[] lines) {
        if (lines == null || lines.length == 0)
            return 0;
        int minIndent = MAX_VALUE;
        for (String line : lines) {
            if (!line.trim().isEmpty()) {
                int leadingSpaces = getCurrentIndent(line);
                minIndent = Math.min(minIndent, leadingSpaces);
            }
        }
        return minIndent == MAX_VALUE ? 0 : minIndent;
    }

}
