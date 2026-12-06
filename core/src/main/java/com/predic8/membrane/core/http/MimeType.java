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

import java.util.List;

import static java.util.Comparator.comparingDouble;
import static java.util.Locale.ROOT;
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

    /**
     * Whether the checks of this class can tell the type: the media type parses, or at least its type
     * and subtype do (see {@link #parse(String)}).
     */
    public static boolean isParsable(String mediaType) {
        return parse(mediaType) != null;
    }

    /**
     * Parses a media type for the checks of this class with {@link jakarta.activation.MimeType}, not
     * {@link ContentType} of Jakarta Mail. If the parameters do not parse, the type and subtype before
     * the first ';' decide alone: Spring, Tomcat and SOAP stacks accept such values, e.g.
     * <code>application/soap+xml; action=http://x/y</code> with an unquoted action. Not for multipart,
     * whose body cannot be split without its parameters.
     *
     * @return the media type, or null if not even the type and subtype parse
     */
    private static jakarta.activation.MimeType parse(String mediaType) {
        if (mediaType == null)
            return null;
        try {
            return new jakarta.activation.MimeType(mediaType);
        } catch (MimeTypeParseException e) {
            return typeAndSubtype(mediaType);
        }
    }

    /**
     * The fallback of {@link #parse(String)} for a media type whose parameters do not parse: parses only
     * what comes before the first ';', e.g. <code>application/soap+xml</code> of
     * <code>application/soap+xml; action=http://x/y</code>. The result carries no parameters, so a
     * charset given there is lost.
     *
     * @param mediaType a media type that did not parse as a whole
     * @return the type and subtype, or null if there is no ';' (then the type itself is broken, as in
     *         <code>image/png,application/json</code>), if a comma outside a quoted string separates
     *         several media types, as in <code>image/png; charset=utf-8,application/json</code>, if the
     *         part before the ';' does not parse either, or if it is multipart, which cannot be split
     *         without its boundary parameter
     */
    private static jakarta.activation.MimeType typeAndSubtype(String mediaType) {
        int semicolon = mediaType.indexOf(';');
        if (semicolon < 0 || hasUnquotedComma(mediaType))
            return null;
        try {
            var type = new jakarta.activation.MimeType(mediaType.substring(0, semicolon).trim());
            return "multipart".equalsIgnoreCase(type.getPrimaryType()) ? null : type;
        } catch (MimeTypeParseException e) {
            return null;
        }
    }

    /**
     * Whether a comma separates the value outside a quoted string. A comma inside quotes, as in
     * <code>action="urn:a,b"</code>, belongs to the parameter value.
     */
    private static boolean hasUnquotedComma(String value) {
        boolean quoted = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (quoted && c == '\\')
                i++; // quoted-pair: the next character is taken literally
            else if (c == '"')
                quoted = !quoted;
            else if (c == ',' && !quoted)
                return true;
        }
        return false;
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
        var type = parse(mediaType);
        if (type == null)
            return false;
        var subtype = type.getSubType().toLowerCase(ROOT);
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

    public static boolean isBinary(String mediaType) {
        return isBinary(parse(mediaType));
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

    public static boolean isMultipartFormData(String mediaType) {
        return isOfMediaType(MULTIPART_FORM_DATA, mediaType);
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
