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

package com.predic8.membrane.core.multipart;

import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.Response;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.ParseException;
import org.apache.commons.codec.DecoderException;
import org.apache.commons.codec.net.QuotedPrintableCodec;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.util.ByteUtil.removeWhitespace;
import static com.predic8.membrane.core.util.HttpUtil.isToken;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.commons.lang3.StringUtils.containsIgnoreCase;
import static org.apache.commons.lang3.StringUtils.countMatches;
import static org.apache.commons.lang3.StringUtils.indexOfIgnoreCase;

/**
 * Utility for splitting multipart HTTP messages into their individual {@link Part}s.
 *
 * <p>Example:
 * <pre>{@code
 * List<Part> parts = MultipartUtil.split(exchange.getRequest());
 * for (Part part : parts) {
 *     String name = part.getName();          // form field name
 *     String type = part.getContentType();   // e.g. "image/png"
 *     byte[] body = part.getBody();
 * }
 * }</pre>
 *
 * <p>Every part is buffered; see {@link PartScanner} to traverse a message without doing that.</p>
 */
public class MultipartUtil {

    /**
     * Recipients that ignore the charset of a form and those that decode it with the charset read the same ASCII
     * characters. With others, e.g. UTF-16, they would read different fields or values.
     */
    private static final Set<Charset> FORM_CHARSETS =
            Set.of(UTF_8, US_ASCII, ISO_8859_1, Charset.forName("windows-1252"));

    private static final Pattern DISPOSITION_TYPE = Pattern.compile("[^\\s;=\"']++");

    /**
     * Matches only what every recipient splits the same way. A backslash before a quote does not match, as not every
     * recipient reads it as an escape. Nor does a single quote outside of double quotes, which PHP reads as a quote,
     * except for the two of an encoded value, e.g. <code>filename*=UTF-8''a.png</code>.
     */
    private static final Pattern DISPOSITION_PARAMETER = Pattern.compile(
            "\\G\\s*+;\\s*+([^\\s;=\"']++)\\s*+=\\s*+" +
            "(?:\"([^\"]*+)(?<!\\\\)\"" +
            "|(?<=\\*=)[^\\s;\"'\\\\]*+'[^\\s;\"'\\\\]*+'[^\\s;\"'\\\\]*+" +
            "|([^\\s;\"']*+))");

    @FunctionalInterface
    public interface DecodedPartPredicate {
        boolean test(Part part) throws IOException;
    }

    /**
     * Visits transfer-decoded leaf parts in wire order, including nested multipart bodies.
     * Stops visiting parts when the predicate returns false. The original message is
     * preserved. Each encoded part is bounded by maxPartSize; base64 and quoted-printable
     * decoding cannot increase that size. Traversal is limited to 16 levels and 1000 parts.
     * Malformed or unsupported encodings and empty multipart containers fail with IOException.
     */
    public static boolean allDecodedPartsMatch(Message message, int maxPartSize,
                                               DecodedPartPredicate predicate) throws IOException, ParseException {
        if (maxPartSize < 0)
            throw new IllegalArgumentException("maxPartSize must not be negative");
        return allDecodedPartsMatch(message, maxPartSize, predicate, 0, new int[1]);
    }

    private static boolean allDecodedPartsMatch(Message message, int maxPartSize,
                                                DecodedPartPredicate predicate, int depth, int[] count)
            throws IOException, ParseException {
        if (depth >= 16)
            throw new IOException("Multipart nesting limit exceeded");
        boolean[] accepted = {true};
        int before = count[0];
        PartScanner.forEachRawPart(message, maxPartSize, new PartScanner.PartHandler() {
            @Override
            public PartScanner.PartAction decide(Header header) {
                return accepted[0] ? PartScanner.PartAction.INSPECT : PartScanner.PartAction.STOP;
            }

            @Override
            public void handle(Part part) throws IOException {
                if (++count[0] > 1000)
                    throw new IOException("Multipart part count limit exceeded");
                Part decoded = decodePart(part);
                try {
                    var type = decoded.getHeader().getContentTypeObject();
                    if (type != null && "multipart".equalsIgnoreCase(type.getPrimaryType())) {
                        var nested = Response.ok().body(decoded.getBody()).build();
                        nested.setHeader(decoded.getHeader());
                        accepted[0] = allDecodedPartsMatch(nested, maxPartSize, predicate, depth + 1, count);
                    } else {
                        accepted[0] = predicate.test(decoded);
                    }
                } catch (ParseException e) {
                    throw new IOException("Invalid multipart part Content-Type", e);
                }
            }
        });
        if (count[0] == before)
            throw new IOException("Multipart body contains no parts");
        return accepted[0];
    }

    private static Part decodePart(Part part) throws IOException {
        String encoding = part.getHeader().getFirstValue("Content-Transfer-Encoding");
        if (encoding == null)
            return part;
        try {
            byte[] body = switch (encoding.trim().toLowerCase(Locale.ROOT)) {
                case "binary", "7bit", "8bit" -> part.getBody();
                case "base64" -> Base64.getDecoder().decode(removeWhitespace(part.getBody()));
                case "quoted-printable" -> QuotedPrintableCodec.decodeQuotedPrintable(part.getBody());
                default -> throw new IOException("Unsupported Content-Transfer-Encoding: " + encoding);
            };
            return new Part(part.getHeader(), body);
        } catch (IllegalArgumentException | DecoderException e) {
            throw new IOException("Invalid Content-Transfer-Encoding: " + encoding, e);
        }
    }

    /**
     * @return whether the message's Content-Type has a primary type of {@code multipart}
     */
    public static boolean isMultipart(Message message) throws ParseException {
        var contentType = message.getHeader().getContentTypeObject();
        return contentType != null && "multipart".equalsIgnoreCase(contentType.getPrimaryType());
    }

    static boolean isMultipart(String contentType) {
        if (contentType == null)
            return false;
        try {
            return "multipart".equalsIgnoreCase(new ContentType(contentType).getPrimaryType());
        } catch (ParseException e) {
            return false;
        }
    }

    /**
     * Splits a multipart message into its individual parts.
     * The MIME boundary is read from the message's {@code Content-Type} header.
     *
     * @param message a request or response whose Content-Type is multipart/*
     * @return parts in wire order; never null, may be empty
     * @throws IOException    on I/O or parse errors, or if a part is itself multipart
     * @throws ParseException if the Content-Type header cannot be parsed
     */
    public static List<Part> split(Message message) throws IOException, ParseException {
        return split(message, boundaryOf(message));
    }

    /**
     * Reads the fields of a multipart body, usually multipart/form-data, e.g. to validate them. Parts of other fields,
     * such as large uploads, are not copied, but the body of the message as a whole is kept in memory. The content of a
     * wanted field is returned whether it was sent as text or as a file.
     *
     * <p>Fails if recipients may read the body differently, instead of leaving out what it cannot read: if there are
     * no parts, if the boundary or the field name of a part, wanted or not, is missing or not clear, if content follows
     * the closing delimiter, if the body or a wanted part has a charset that {@link #isFormCharset} does not accept, or if
     * a field name or a wanted value is not ASCII although the charset {@link #requiresAscii requires} it.</p>
     *
     * @param wanted decides by the field name whether the content of a part is needed
     * @return the UTF-8 decoded values of the wanted fields in wire order
     * @throws IOException    on I/O or parse errors, see {@link PartScanner#forEachPart(Message, int, PartScanner.PartHandler)}
     * @throws ParseException if the Content-Type header cannot be parsed
     */
    public static Map<String, List<String>> getFormFields(Message message, Predicate<String> wanted) throws IOException, ParseException {
        // Rejects what is malformed or ambiguous. A body that is clear, but that some recipient reads in its own way, is
        // accepted on purpose, as the quirks of every recipient cannot be followed here. Not rejected are, for example:
        // - the delimiter in the middle of a line, which is content (RFC 2046, 5.1.1)
        // - other part headers, also with a similar name such as X-Content-Disposition (RFC 7578, 4.8: to be ignored)
        // - text in a quoted parameter value that looks like another parameter
        // - a ',' or ';' in a quoted boundary, as the quotes show where it ends
        // The recipient has to validate its input as well, see the security hint of formValidation.
        if (!isBoundaryClear(message.getHeader().getContentType()))
            throw new IOException("The Content-Type has no boundary, or one that is not clear");
        if (!isFormCharset(message.getHeader().getCharset()))
            throw new IOException("The charset of the multipart body is not supported");
        final var reader = new FormFieldReader(wanted, requiresAscii(message.getHeader().getCharset()));
        PartScanner.forEachFormPart(message, Integer.MAX_VALUE, reader);
        if (reader.nameProblem != null)
            throw new IOException(reader.nameProblem);
        if (!reader.anyPart)
            throw new IOException("Multipart body contains no parts");
        return reader.fields;
    }

    /**
     * @param charset the charset a form or one of its parts declares, or null
     * @return whether all recipients read the ASCII characters of the form the same way
     */
    public static boolean isFormCharset(String charset) {
        if (charset == null)
            return true;
        try {
            return FORM_CHARSETS.contains(Charset.forName(charset));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Some recipients decode a form with the charset it declares, others ignore the charset and use UTF-8. With a
     * charset other than UTF-8, they read only ASCII characters the same way.
     *
     * @param charset a charset that {@link #isFormCharset} accepts, or null
     * @return whether field names and values must be ASCII to be read the same way by all recipients
     */
    public static boolean requiresAscii(String charset) {
        return charset != null && !UTF_8.equals(Charset.forName(charset));
    }

    public static boolean isAscii(String text) {
        return text.chars().allMatch(c -> c < 128);
    }

    /**
     * Some recipients do not parse the parameters, but search the Content-Type for "boundary". So its first occurrence
     * must be the name of the parameter, not e.g. in <code>xboundary=c; boundary=b</code> or in a quoted value. As the
     * search may be case-sensitive, a name in another case must be the only occurrence. Whitespace around the '=' is
     * not allowed (RFC 9110, 5.6.6), and some recipients read it as part of the boundary.
     */
    private static boolean isBoundaryClear(String contentType) {
        final var start = indexOfIgnoreCase(contentType, "boundary");
        if (start == -1 || contentType.contains("\\"))
            return false;
        final var before = contentType.substring(0, start);
        final var after = contentType.substring(start + "boundary".length());
        return before.stripTrailing().endsWith(";")
               && countMatches(before, '"') % 2 == 0
               && after.matches("=\\S.*")
               && (contentType.startsWith("boundary", start) || !containsIgnoreCase(after, "boundary"));
    }

    private static class FormFieldReader implements PartScanner.PartHandler {

        private final Predicate<String> wanted;
        /** Whether the charset of the message requires ASCII. A part can declare its own charset for its value. */
        private final boolean asciiOnly;
        private final Map<String, List<String>> fields = new HashMap<>();
        private boolean anyPart;
        /** Why the field name of a part cannot be used, or null. */
        private String nameProblem;
        private String name;

        private FormFieldReader(Predicate<String> wanted, boolean asciiOnly) {
            this.wanted = wanted;
            this.asciiOnly = asciiOnly;
        }

        @Override
        public PartScanner.PartAction decide(Header partHeader) {
            anyPart = true;
            name = formFieldName(partHeader);
            if (name == null) {
                nameProblem = "A part has no field name, or one that is not clear";
                return PartScanner.PartAction.STOP;
            }
            // Some recipients decode the encoded words of RFC 2047, e.g. =?UTF-8?B?YQ==?=, so they read another name.
            if (name.contains("=?")) {
                nameProblem = "The name in 'Content-Disposition: form-data; name=...' of a part contains '=?'";
                return PartScanner.PartAction.STOP;
            }
            if (asciiOnly && !isAscii(name)) {
                nameProblem = "The field name of a part is not ASCII, but the charset of the form is not UTF-8";
                return PartScanner.PartAction.STOP;
            }
            return wanted.test(name) ? PartScanner.PartAction.INSPECT : PartScanner.PartAction.SKIP;
        }

        @Override
        public void handle(Part part) throws IOException {
            if (part.getHeader().isContentTypeAmbiguous() || !isFormCharset(part.getHeader().getCharset()))
                throw new IOException("A part has an ambiguous Content-Type or a charset that is not supported");
            final var value = part.getBodyAsString();
            if ((asciiOnly || requiresAscii(part.getHeader().getCharset())) && !isAscii(value))
                throw new IOException("The value of a field is not ASCII, but the charset of the form or the part is not UTF-8");
            fields.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
        }
    }

    /**
     * Stricter than {@link Part#nameOf(Header)}: accepts only a name that every recipient reads the same way.
     *
     * @return null if there is no name, if there are several, if it is encoded (name*), contains a backslash or
     * starts with whitespace, or if recipients may split the parameters differently
     */
    private static String formFieldName(Header partHeader) {
        // "Content-Disposition :" is another field here, but some recipients ignore the whitespace.
        if (partHeader.getNumberOf("Content-Disposition") != 1
            || partHeader.getFields().stream().anyMatch(f -> !isToken(f.getHeaderName().toString())))
            return null;
        final var disposition = partHeader.getFirstValue("Content-Disposition").trim();
        final var type = DISPOSITION_TYPE.matcher(disposition);
        if (!type.lookingAt())
            return null;

        String name = null;
        var end = type.end();
        final var parameter = DISPOSITION_PARAMETER.matcher(disposition).region(end, disposition.length());
        while (parameter.find()) {
            end = parameter.end();
            final var key = parameter.group(1).toLowerCase(Locale.ROOT);
            if (key.startsWith("name*") || (key.equals("name") && name != null))
                return null;
            if (key.equals("name"))
                name = parameter.group(2) != null ? parameter.group(2) : parameter.group(3);
        }
        if (end != disposition.length() || name == null || name.contains("\\") || !name.equals(name.stripLeading()))
            return null;
        return name;
    }

    static String boundaryOf(Message message) throws IOException, ParseException {
        var contentType = message.getHeader().getContentTypeObject();
        if (contentType == null) {
            throw new IOException("No Content-Type header");
        }
        var boundary = contentType.getParameter("boundary");
        if (boundary == null) {
            throw new IOException("No boundary parameter in Content-Type: " + contentType);
        }
        return boundary;
    }

    /**
     * Splits a multipart message into its individual parts using an explicit boundary.
     *
     * <p>Buffers every part, so use {@link PartScanner#forEachPart} when the parts can be large or
     * when only some of them are needed.</p>
     *
     * @param message  a request or response with a multipart body
     * @param boundary the MIME boundary string (without leading {@code --})
     * @return parts in wire order; never null, may be empty
     * @throws IOException on I/O errors, on unsupported Content-Transfer-Encoding, or if a part is
     *                     itself multipart
     */
    public static List<Part> split(Message message, String boundary) throws IOException {
        List<Part> result = new ArrayList<>();
        PartScanner.forEachPart(message, boundary, Integer.MAX_VALUE, new PartScanner.PartHandler() {
            @Override
            public PartScanner.PartAction decide(Header partHeader) {
                return PartScanner.PartAction.INSPECT;
            }

            @Override
            public void handle(Part part) {
                result.add(part);
            }
        });
        return result;
    }

}
