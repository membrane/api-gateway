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

package com.predic8.membrane.core.http;

import jakarta.activation.MimeTypeParseException;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.ParseException;
import org.springframework.http.MediaType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntPredicate;

import static java.util.Comparator.comparingDouble;
import static org.apache.commons.lang3.StringUtils.containsIgnoreCase;
import static org.springframework.http.MediaType.parseMediaTypes;

/**
 * Use javax.mail.internet.ContentType to parse a mime type or the methods using
 * ContenType below.
 */
public class MimeType {

    public static final String APPLICATION = "application";

    public static final String APPLICATION_SOAP_XML = "application/soap+xml";
    public static final String APPLICATION_XML = "application/xml";
    public static final String APPLICATION_PROBLEM_XML = "application/problem+xml";

    public static final String TEXT_XML = "text/xml";
    public static final String TEXT_HTML = "text/html";
    public static final String TEXT_XML_UTF8 = TEXT_XML + ";charset=UTF-8";
    public static final String TEXT_XML_ISO_8859_1 = TEXT_XML + ";charset=ISO-8859-1";

    public static final String TEXT_HTML_UTF8 = "text/html;charset=UTF-8";
    public static final String TEXT_PLAIN = "text/plain";
    public static final String TEXT_PLAIN_UTF8 = "text/plain;charset=UTF-8";
    public static final String TEXT_EVENT_STREAM = "text/event-stream";


    public static final String APPLICATION_JSON = "application/json";

    public static final String APPLICATION_JSON_UTF8 = "application/json;charset=utf-8";

    public static final String APPLICATION_JOSE_JSON = "application/jose+json";

    public static final String APPLICATION_X_YAML = "application/x-yaml";

    /**
     * See <a href="https://www.rfc-editor.org/rfc/rfc7807">Problem Details for HTTP APIs</a>
     */
    public static final String APPLICATION_PROBLEM_JSON = "application/problem+json";

    public static final String APPLICATION_OCTET_STREAM = "application/octet-stream";
    public static final String APPLICATION_APPLY_PATCH_YAML = "application/apply-patch+yaml";

    public static final String APPLICATION_GRAPHQL = "application/graphql";
    public static final String APPLICATION_X_WWW_FORM_URLENCODED = "application/x-www-form-urlencoded";

    public static final String MULTIPART_FORM_DATA = "multipart/form-data";

    public static final String MULTIPART_RELATED = "multipart/related";

    public static final String APPLICATION_X_JAVASCRIPT = "application/x-javascript";

    public static final String TEXT_JAVASCRIPT = "text/javascript";
    public static final String TEXT_X_JAVASCRIPT = "text/x-javascript";
    public static final String TEXT_X_JSON = "text/x-json";

    public static final ContentType APPLICATION_JSON_CONTENT_TYPE = new ContentType(APPLICATION, "json", null);

    private static final List<String> PARAMETERS_READ_BY_JAKARTA_MAIL = List.of("boundary", "charset", "start", "type");

    /**
     * Whether the checks of this class can tell the type: the media type parses without conflicting
     * parameters, or at least its type and subtype do and the parameters that do not parse change
     * nothing about the content (see {@link #parse(String)}).
     */
    public static boolean isParsable(String mediaType) {
        return parse(mediaType) != null;
    }

    /**
     * Parses a media type for the checks of this class with {@link jakarta.activation.MimeType}, not
     * {@link ContentType} of Jakarta Mail. If the parameters do not parse, the type and subtype before
     * the first ';' decide alone, e.g. <code>application/soap+xml</code> for
     * <code>application/soap+xml; action=http://x/y</code> with an unquoted action. Not if the value
     * declares a charset or several media types: other parsers may read those in spite of the broken
     * parameters. Nor for multipart, whose body cannot be split without its parameters: a multipart media
     * type must parse with Jakarta Mail as well, which splits the body. So must one that declares a charset:
     * {@link Header#getCharset()} reads it with Jakarta Mail.
     * <p>
     * A parameter repeated with another value, as in <code>charset=utf-8; charset=iso-8859-1</code>, makes
     * the media type unparsable: Jakarta Activation keeps the last value, other parsers keep the first and
     * decode the content with another charset or split it at another boundary.
     *
     * @return the media type, or null if it has conflicting parameters, or if it does not parse and its
     *         type and subtype alone do not tell the content
     */
    private static jakarta.activation.MimeType parse(String mediaType) {
        final var type = parseIgnoringConflictingParameters(mediaType);
        return type == null || hasConflictingParameters(mediaType) ? null : type;
    }

    /**
     * Like {@link #parse(String)}, but keeps the media type if parameters conflict. For checks the
     * parameters cannot change, as whether the content is binary: <code>image/png; version=1; version=2</code>
     * is an image to every parser.
     */
    private static jakarta.activation.MimeType parseIgnoringConflictingParameters(String mediaType) {
        if (mediaType == null)
            return null;
        try {
            final var type = new jakarta.activation.MimeType(mediaType);
            return needsJakartaMail(type, mediaType) && !parsesWithJakartaMail(mediaType) ? null : type;
        } catch (MimeTypeParseException e) {
            return typeAndSubtype(mediaType);
        }
    }

    /**
     * Whether Jakarta Mail must read the media type as well: for multipart, whose body it splits, and for
     * a declared charset, which {@link Header#getCharset()} reads with it. Jakarta Activation accepts values
     * that Jakarta Mail does not, as <code>application/xml; charset=ISO-8859-1; =b</code> with an empty
     * parameter name. The charset would then be lost, while other parsers decode the content with it.
     */
    private static boolean needsJakartaMail(jakarta.activation.MimeType type, String mediaType) {
        return "multipart".equalsIgnoreCase(type.getPrimaryType()) || declaresCharset(mediaType);
    }

    private static boolean parsesWithJakartaMail(String mediaType) {
        try {
            new ContentType(mediaType);
            return true;
        } catch (ParseException e) {
            return false;
        }
    }

    /**
     * The fallback of {@link #parse(String)} for a media type whose parameters do not parse: parses only
     * what comes before the first ';', e.g. <code>application/soap+xml</code> of
     * <code>application/soap+xml; action=http://x/y</code>. The result carries no parameters, so it is
     * refused for a value that declares a charset: other parsers may skip the parameters that do not
     * parse and decode the content with that charset, as Spring's does for
     * <code>application/xml;;charset=ISO-8859-1</code>.
     *
     * @param mediaType a media type that did not parse as a whole
     * @return the type and subtype, or null if there is no ';' (then the type itself is broken, as in
     *         <code>image/png,application/json</code>), if a quoted string never closes, as in
     *         <code>application/xml; a="x; charset=ISO-8859-1</code> (then nobody can tell whether a later
     *         comma or charset belongs to it), if a comma outside a quoted string separates
     *         several media types, as in <code>image/png; charset=utf-8,application/json</code>, if a
     *         parameter declares a charset, as in <code>application/xml;;charset=ISO-8859-1</code>, if
     *         the part before the ';' does not parse either, or if it is multipart, which cannot be split
     *         without its boundary parameter
     */
    private static jakarta.activation.MimeType typeAndSubtype(String mediaType) {
        final var semicolon = mediaType.indexOf(';');
        if (semicolon < 0 || endsInsideQuote(mediaType) || hasUnquotedComma(mediaType) || declaresCharset(mediaType))
            return null;
        try {
            final var type = new jakarta.activation.MimeType(mediaType.substring(0, semicolon).trim());
            return "multipart".equalsIgnoreCase(type.getPrimaryType()) ? null : type;
        } catch (MimeTypeParseException e) {
            return null;
        }
    }

    /**
     * Whether a parameter is repeated with another value, as in <code>boundary=a; boundary=b</code>. Names
     * ignore case; values are compared after unquoting, charsets ignoring case. A parameter that does not
     * parse, as in <code>action=http://x/y</code>, is compared by its raw value: lenient parsers still read
     * it. One without '=' is skipped, as those parsers skip it, too.
     * <p>
     * A boundary, charset, start or type in an RFC 2231 form, as in <code>boundary*=''b</code> or
     * <code>charset*0=iso-8859; charset*1=-1</code>, conflicts as well: Jakarta Mail, which reads them,
     * decodes those forms and prefers them, while most other parsers read only the plain name.
     */
    private static boolean hasConflictingParameters(String mediaType) {
        final var semicolons = new ArrayList<Integer>();
        anyUnquoted(mediaType, index -> {
            if (mediaType.charAt(index) == ';')
                semicolons.add(index);
            return false; // visit every index
        });
        semicolons.add(mediaType.length());

        final var values = new HashMap<String, String>();
        for (var i = 0; i < semicolons.size() - 1; i++) {
            final var parameter = mediaType.substring(semicolons.get(i) + 1, semicolons.get(i + 1));
            if (parameter.indexOf('=') < 0)
                continue; // blank, or a bare token like utf-8
            final var nameAndValue = nameAndValue(parameter);
            if (isExtendedFormOfParameterReadByJakartaMail(nameAndValue.getKey()))
                return true;
            final var previous = values.putIfAbsent(nameAndValue.getKey(), nameAndValue.getValue());
            if (previous != null && !sameValue(nameAndValue.getKey(), previous, nameAndValue.getValue()))
                return true;
        }
        return false;
    }

    /**
     * The lower-cased name and the unquoted value of a single parameter with '=', or its raw value if it
     * does not parse.
     */
    private static Map.Entry<String, String> nameAndValue(String parameter) {
        try {
            // Lets Jakarta Activation lower-case the name and unquote the value of this parameter alone
            final var parameters = new jakarta.activation.MimeType("a/b;" + parameter).getParameters();
            final var name = parameters.getNames().nextElement();
            return Map.entry(name, parameters.get(name));
        } catch (MimeTypeParseException e) {
            final var equals = parameter.indexOf('=');
            return Map.entry(parameter.substring(0, equals).trim().toLowerCase(Locale.ROOT),
                    parameter.substring(equals + 1).trim());
        }
    }

    /**
     * Whether a lower-cased parameter name is one that Membrane reads with Jakarta Mail (boundary,
     * charset, and start and type of multipart/related) with an RFC 2231 suffix: '*' for an encoded value,
     * '*0', '*1', ... for a continuation, or both.
     */
    private static boolean isExtendedFormOfParameterReadByJakartaMail(String name) {
        return PARAMETERS_READ_BY_JAKARTA_MAIL.stream().anyMatch(parameter -> name.startsWith(parameter + "*"));
    }

    private static boolean sameValue(String name, String value, String other) {
        return "charset".equals(name) ? value.equalsIgnoreCase(other) : value.equals(other);
    }

    /**
     * Whether a comma separates the value outside a quoted string. A comma inside quotes, as in
     * <code>action="urn:a,b"</code>, belongs to the parameter value.
     */
    private static boolean hasUnquotedComma(String value) {
        return anyUnquoted(value, index -> value.charAt(index) == ',');
    }

    /**
     * Whether a parameter outside a quoted string is a charset with a value, as in
     * <code>application/xml;;charset=ISO-8859-1</code>. A <code>charset</code> without '=' does not
     * count: parsers that skip broken parameters ignore it, too.
     */
    private static boolean declaresCharset(String value) {
        return anyUnquoted(value, index -> value.charAt(index) == ';' && isCharsetParameterAt(value, index + 1));
    }

    /**
     * Whether a quoted string is still open at the end of the value, as in <code>a="x</code> or
     * <code>a="x\</code>.
     */
    private static boolean endsInsideQuote(String value) {
        var quoted = false;
        for (var i = 0; i < value.length(); i++) {
            final var c = value.charAt(i);
            if (quoted && c == '\\')
                i++; // quoted-pair: the next character is taken literally
            else if (c == '"')
                quoted = !quoted;
        }
        return quoted;
    }

    /**
     * Whether the test holds at an index outside a quoted string.
     */
    private static boolean anyUnquoted(String value, IntPredicate test) {
        var quoted = false;
        for (var i = 0; i < value.length(); i++) {
            final var c = value.charAt(i);
            if (quoted && c == '\\')
                i++; // quoted-pair: the next character is taken literally
            else if (c == '"')
                quoted = !quoted;
            else if (!quoted && test.test(i))
                return true;
        }
        return false;
    }

    /**
     * Whether the parameter that starts at {@code index} is named charset and has a '=', with whitespace
     * or control characters around the name.
     */
    private static boolean isCharsetParameterAt(String value, int index) {
        var i = skipWhitespaceAndControlCharacters(value, index);
        if (!value.regionMatches(true, i, "charset", 0, "charset".length()))
            return false;
        i = skipWhitespaceAndControlCharacters(value, i + "charset".length());
        return i < value.length() && value.charAt(i) == '=';
    }

    /**
     * Skips more than the optional whitespace of HTTP, which is only SP and HTAB: Jakarta Activation also
     * skips the other whitespace of {@link Character#isWhitespace(char)}, such as FF or U+2003 in a value
     * set by a configuration, and other parsers trim every character up to SP, as {@link String#trim()} does.
     */
    private static int skipWhitespaceAndControlCharacters(String value, int index) {
        var i = index;
        while (i < value.length() && (value.charAt(i) <= ' ' || Character.isWhitespace(value.charAt(i))))
            i++;
        return i;
    }

    public static boolean isXML(String mediaType) {
        return isXML(parse(mediaType));
    }

    public static boolean isXML(jakarta.activation.MimeType mediaType) {
        if (mediaType == null) {
            return false;
        }
        if (mediaType.getSubType().contains("xml")) {
            return true;
        }
        if (mediaType.getSubType().contains("xhtml")) {
            return true;
        }
        if (mediaType.getSubType().contains("svg")) {
            return true;
        }
        return false;
    }

    public static boolean isText(String mediaType) {
        return isText(parse(mediaType));
    }

    public static boolean isText(jakarta.activation.MimeType mediaType) {
        if (mediaType == null) {
            return false;
        }
        if (mediaType.getPrimaryType().equals("text")) {
            return true;
        }
        String st = mediaType.getSubType();
        return st.contains("text");
    }

    public static boolean isJson(String mediaType) {
        return isJson(parse(mediaType));
    }

    /**
     * Whether the media type is one JSON document: <code>application/json</code>, or a type with the
     * <code>+json</code> structured syntax suffix (RFC 6839, section 3.1) such as
     * <code>application/problem+json</code>. Unlike {@link #isJson(String)}, not JSON sequences such as
     * <code>application/json-seq</code> or <code>application/x-ndjson</code>.
     */
    public static boolean isJsonDocument(String mediaType) {
        final var type = parse(mediaType);
        if (type == null)
            return false;
        final var subtype = type.getSubType(); // jakarta.activation.MimeType lower-cases it
        return subtype.equals("json") || subtype.endsWith("+json");
    }

    public static boolean isJson(jakarta.activation.MimeType type) {
        if (type == null)
            return false;
        return containsIgnoreCase(type.getSubType(), "json");
    }

    public static boolean isImage(String mediaType) {
        return isImage(parse(mediaType));
    }

    public static boolean isImage(jakarta.activation.MimeType mediaType) {
        if (mediaType == null) {
            return false;
        }
        if (mediaType.getPrimaryType().equals("image")) {
            return true;
        }
        return false;
    }

    public static boolean isHtml(String mediaType) {
        return isHtml(parse(mediaType));
    }

    public static boolean isHtml(jakarta.activation.MimeType mediaType) {
        if (mediaType == null) {
            return false;
        }
        if (mediaType.getSubType().contains("html")) {
            return true;
        }
        return false;
    }

    /**
     * Whether the media type is binary content. Conflicting parameters do not make it unknown, as they
     * do for {@link #parse(String)}: callers that find it not binary may decode the content as text and
     * write it back.
     */
    public static boolean isBinary(String mediaType) {
        return isBinary(parseIgnoringConflictingParameters(mediaType));
    }

    public static boolean isBinary(jakarta.activation.MimeType mediaType) {
        if (mediaType == null) {
            return false;
        }
        switch (mediaType.getPrimaryType()) {
            case "image", "video", "audio":
                return true;
            default:
        }
        String st = mediaType.getSubType();
        return st.contains("octet-stream") || st.contains("zip");
    }

    public static boolean isWWWFormUrlEncoded(String mediaType) {
        return isOfMediaType(APPLICATION_X_WWW_FORM_URLENCODED, mediaType);
    }

    /**
     * Whether the primary type is multipart, as the MIME parsers read it: also with whitespace around the
     * '/', as in <code>multipart /form-data</code>, which a check of the raw text would miss.
     *
     * @return false as well if the media type is not parsable (see {@link #isParsable(String)})
     */
    public static boolean isMultipart(String mediaType) {
        final var type = parse(mediaType);
        return type != null && "multipart".equalsIgnoreCase(type.getPrimaryType());
    }

    public static boolean isMultipartFormData(String mediaType) {
        return isOfMediaType(MULTIPART_FORM_DATA, mediaType);
    }

    /**
     * Like {@link #isOfMediaType(String, String)}, but reads the media type as the checks of this class do:
     * if only its parameters do not parse, its type and subtype still decide, e.g. <code>text/plain</code>
     * for <code>text/plain; a=b/c</code>. Conflicting parameters don't change the type, either. What
     * {@link #isOfMediaType(String, String)} matches still matches, as <code>text/plain (note)</code> with a
     * comment, which Jakarta Mail accepts and Jakarta Activation does not.
     *
     * @param expectedType a media type without parameters, e.g. <code>text/plain</code>
     * @return false as well if the type cannot be told (see {@link #parse(String)})
     */
    public static boolean hasMediaType(String expectedType, String mediaType) {
        if (mediaType == null)
            return false;
        if (isOfMediaType(expectedType, mediaType))
            return true;
        final var type = parseIgnoringConflictingParameters(mediaType);
        if (type == null)
            return false;
        try {
            return type.match(expectedType);
        } catch (MimeTypeParseException e) {
            return false;
        }
    }

    public static boolean isOfMediaType(String expectedType, String actualType) {
        try {
            return new ContentType(actualType).match(expectedType);
        } catch (ParseException e) {
            // ignore
        }
        return false;
    }

    /**
     * True if the media type is a range like {@code application/*} or {@code *}{@code /*}, i.e. its type
     * or subtype is a wildcard. Parameters are ignored.
     */
    public static boolean isMediaRange(String mediaType) {
        return mediaType.split(";", 2)[0].contains("*");
    }

    /**
     * Matches an actual media type against one or more expected media types or ranges given as a
     * comma-separated list, e.g. {@code "image/png, image/jpeg"} or {@code "image/*"}.
     */
    public static boolean isOfAnyMediaType(String expectedTypes, String actualType) {
        for (String expected : expectedTypes.split(",")) {
            if (isOfMediaType(expected.trim(), actualType))
                return true;
        }
        return false;
    }

    /**
     * Sorts a string of media types like the one in Accept
     *
     * @param s with MediaTypes e.g. text/html;q=0.9, application/json, application/xml;q=0.9, image/webp;q=0.8
     * @return List of sorted MediaTypes by quality
     */
    public static List<MediaType> sortMimeTypeByQualityFactorDescending(String s) {
        List<MediaType> m = parseMediaTypes(s);
        // Stable sort: media types with equal quality keep the order the client listed them in
        m.sort(comparingDouble(MediaType::getQualityValue).reversed());
        return m;
    }
}
