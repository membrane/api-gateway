/* Copyright 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.util;

import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.Request;
import org.slf4j.*;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;

import static com.predic8.membrane.core.http.MimeType.*;
import static com.predic8.membrane.core.util.URLParamUtil.DuplicateKeyOrInvalidFormStrategy.*;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static java.net.URLDecoder.*;
import static java.nio.charset.StandardCharsets.*;
import static java.util.Collections.*;

public class URLParamUtil {

    private static final Logger log = LoggerFactory.getLogger(URLParamUtil.class);

    /**
     * DOTALL: a form body may carry a raw CR or LF in a value. Without it such a pair would not match and be dropped,
     * while the backend's form parser still reads it. With it the pattern matches every string.
     */
    private static final Pattern paramsPat = Pattern.compile("([^=]*)=?(.*)", Pattern.DOTALL);

    public static Map<String, List<String>> getParams(URIFactory uriFactory, Exchange exc) throws URISyntaxException, IOException {
        var uri = exc.getRequest().getUri();

        if (uri == null || uri.isEmpty())
            return emptyMap();

        return parseQueryString(getParametersString(uriFactory,exc,uri));
    }

    public static Map<String, String> getParams(URIFactory uriFactory, Exchange exc, DuplicateKeyOrInvalidFormStrategy duplicateKeyOrInvalidFormStrategy) throws URISyntaxException, IOException {
        var uri = exc.getRequest().getUri();

        if (uri == null || uri.isEmpty())
            return emptyMap();

        return parseQueryString(getParametersString(uriFactory, exc, uri), duplicateKeyOrInvalidFormStrategy);
    }

    /**
     * Returns the parameters of the query string and of the form body. {@link #getParams(URIFactory, Exchange)} reads
     * the form body only if the URI has no query. A caller that checks the parameters before they reach the backend
     * needs both, as the backend may read either. A body without a Content-Type is read as a form as well, as some
     * backends do, unless it does not parse as one.
     *
     * @return all values of each parameter, those of the query first
     * @throws IllegalArgumentException if the query string or the form contains invalid percent-encoding
     */
    public static Map<String, List<String>> getQueryAndFormParams(URIFactory uriFactory, Exchange exc) throws URISyntaxException {
        final var params = parseQueryString(getUri(uriFactory, exc.getRequest().getUri()).getRawQuery());
        getFormParams(exc.getRequest())
                .forEach((name, values) -> params.computeIfAbsent(name, k -> new ArrayList<>()).addAll(values));
        return params;
    }

    /**
     * Returns the parameters of the form body only, see {@link #getQueryAndFormParams(URIFactory, Exchange)}.
     *
     * @return all values of each parameter, empty if the body is not an urlencoded form
     * @throws IllegalArgumentException if the form contains invalid percent-encoding
     */
    public static Map<String, List<String>> getFormParams(Request request) {
        if (request.isBodyEmpty())
            return emptyMap();

        final var contentType = request.getHeader().getContentType();
        // hasNoFormParams() misses a form whose Content-Type has a parameter that does not parse
        if (hasMediaType(APPLICATION_X_WWW_FORM_URLENCODED, contentType))
            return parseQueryString(request.getBodyAsStringDecoded());
        if (contentType != null)
            return emptyMap();

        final var body = request.getBodyAsStringDecoded();
        try {
            return parseQueryString(body);
        } catch (IllegalArgumentException e) {
            log.debug("Body without Content-Type is not a form: {}", e.getMessage());
            return emptyMap();
        }
    }

    /**
     * Retrieves the parameter string from the provided URI or HTTP request body.
     *
     * If the URI contains a query component, the raw query string is returned.
     * Otherwise, if the request does not contain form parameters, it returns null.
     * If form parameters exist, it retrieves and decodes the parameters from the request body.
     *
     * @param uriFactory the factory used to create and manipulate URIs
     * @param exc the HTTP exchange object containing request and response information
     * @param uri the URI string from which parameters may be extracted
     * @return the parameter string from the URI or request body, or null if no parameters are found
     * @throws URISyntaxException if the URI syntax is invalid
     * @throws IOException if an I/O error occurs while reading the request body
     */
    private static String getParametersString(URIFactory uriFactory, Exchange exc, String uri) throws URISyntaxException, IOException {
        var q = getUri(uriFactory, uri).getRawQuery();
        if (q != null)
            return q;

        if (hasNoFormParams(exc))
            return null;

        return exc.getRequest().getBodyAsStringDecoded(); // WWW-Form-URLEncoded parameters are in the body
    }

    private static URI getUri(URIFactory uriFactory, String uri) throws URISyntaxException {
        try {
            return uriFactory.create(uri);
        } catch (URISyntaxException e) {
            log.info("Error parsing query params: {} URI: {}", escapeControlCharsForLog(e.getReason()), escapeControlCharsForLog(maskQueryValues(uri)));
            throw e;
        }
    }

    /**
     * Masks the values of the query string so that a URI can be logged without the credentials it may carry,
     * e.g. {@code /foo?api-key=abc&x} becomes {@code /foo?api-key=***&***}. The query is split
     * textually, not parsed, so this also works for a query that failed to parse. Parameters without a
     * {@code =} are masked completely, as the whole segment might be the secret. The user info of an absolute
     * URI, as a forward proxy receives it, is masked too: {@code http://user:password@host/} becomes
     * {@code http://***@host/}.
     */
    public static String maskQueryValues(String uri) {
        if (uri == null)
            return null;
        final var idx = uri.indexOf('?');
        if (idx == -1)
            return maskUserInfo(uri);
        final var masked = new StringJoiner("&");
        for (final var segment : uri.substring(idx + 1).split("&", -1)) {
            masked.add(maskSegment(segment));
        }
        return maskUserInfo(uri.substring(0, idx + 1)) + masked;
    }

    /**
     * Prepares a URI, e.g. a destination, for a log message at info or above: masks its query values and user info
     * (see {@link #maskQueryValues(String)}) and escapes control characters.
     */
    public static String uriForLog(String uri) {
        return escapeControlCharsForLog(maskQueryValues(uri));
    }

    /**
     * @param uri the part of a URI before its query
     */
    private static String maskUserInfo(String uri) {
        final var schemeEnd = uri.indexOf("://");
        if (schemeEnd <= 0 || containsAny(uri.substring(0, schemeEnd), "/#"))
            return uri; // not an absolute URI
        final var authorityStart = schemeEnd + 3;
        var authorityEnd = uri.length();
        for (final var delimiter : "/?#".toCharArray()) {
            final var i = uri.indexOf(delimiter, authorityStart);
            if (i != -1 && i < authorityEnd)
                authorityEnd = i;
        }
        final var at = uri.lastIndexOf('@', authorityEnd - 1);
        if (at < authorityStart)
            return uri;
        return uri.substring(0, authorityStart) + "***" + uri.substring(at);
    }

    private static boolean containsAny(String s, String chars) {
        return s.chars().anyMatch(c -> chars.indexOf(c) != -1);
    }

    private static String maskSegment(String segment) {
        if (segment.isEmpty())
            return segment;
        final var eq = segment.indexOf('=');
        if (eq == -1)
            return "***";
        return segment.substring(0, eq) + "=***";
    }

    public static String getStringParam(URIFactory uriFactory, Exchange exc, String name) throws Exception {
        return getParams(uriFactory, exc, ERROR).get(name);
    }

    public static int getIntParam(URIFactory uriFactory, Exchange exc, String name) throws Exception {
        return Integer.parseInt(getParams(uriFactory, exc, ERROR).get(name));
    }

    public enum DuplicateKeyOrInvalidFormStrategy {
        ERROR,
        MERGE_USING_COMMA
    }

    public static boolean hasNoFormParams(Exchange exc) throws IOException {
        // @TODO turn around in hasFormParams!
        return !isWWWFormUrlEncoded(exc.getRequest().getHeader().getContentType()) || exc.getRequest().isBodyEmpty();
    }

    public static String createQueryString(String... params) {
        StringBuilder buf = new StringBuilder();
        for (int i = 0; i < params.length; i += 2) {
            if (i != 0) buf.append('&');
            buf.append(URLEncoder.encode(params[i], UTF_8));
            buf.append('=');
            buf.append(URLEncoder.encode(params[i + 1], UTF_8));
        }
        return buf.toString();
    }

    public static String createQueryStringOmitNullValues(String... params) {
        if (params.length % 2 != 0)
            throw new IllegalArgumentException("params must contain key/value pairs");

        StringBuilder buf = new StringBuilder();
        boolean first = true;
        for (int i = 0; i < params.length; i += 2) {
            if (params[i + 1] == null)
                continue;
            if (first)
                first = false;
            else
                buf.append('&');
            buf.append(URLEncoder.encode(params[i], UTF_8));
            buf.append('=');
            buf.append(URLEncoder.encode(params[i + 1], UTF_8));
        }
        return buf.toString();
    }

    /**
     * Parse a URL query into parameter pairs. The query is expected to be application/x-www-form-urlencoded .
     * <p>
     * Note that this method does not really support multiple parameters with the same key. <b>This method should
     * therefore only be used in contexts where this is not an issue.</b>
     * <p>
     * Background:
     * Note that according to the original RFC 3986 Section 3.4, there is no defined format of the query string.
     * <p>
     * HTML5 defines in <a href="https://html.spec.whatwg.org/#form-submission">form-submission</a> how HTML forms should be serialized.
     * The URLSearchParams class behaviour is defined in <a href="https://url.spec.whatwg.org/#concept-urlsearchparams-list">URLSearchParams</a>
     * where handling of parameters with the same key is supported.
     */
    public static Map<String, String> parseQueryString(String query, DuplicateKeyOrInvalidFormStrategy duplicateKeyOrInvalidFormStrategy) {
        var params = new HashMap<String, String>();

        if (query == null || query.isEmpty())
            return params;

        for (String p : query.split("&")) {
            var m = paramsPat.matcher(p);
            if (m.matches()) {
                var key = decode(m.group(1), UTF_8);
                var value = decode(m.group(2), UTF_8);
                var oldValue = params.get(key);

                if (oldValue == null)
                    params.put(key, value);
                else
                    switch (duplicateKeyOrInvalidFormStrategy) {
                        case ERROR -> throw new RuntimeException("Could not parse query: " + query);
                        case MERGE_USING_COMMA -> params.put(key, oldValue + "," + value);
                    }
            }
        }
        return params;
    }

    public static Map<String, List<String>> parseQueryString(String query) {
        var params = new HashMap<String, List<String>>();

        if (query == null || query.isEmpty())
            return params;

        for (String p : query.split("&")) {
            var m = paramsPat.matcher(p);
            if (m.matches()) {
                var key = decode(m.group(1), UTF_8);
                var value = decode(m.group(2), UTF_8);
                params.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
            }
        }
        return params;
    }

    public static String encode(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;

        for (Map.Entry<String, String> p : params.entrySet()) {
            if (first)
                first = false;
            else
                sb.append("&");
            sb.append(URLEncoder.encode(p.getKey(), UTF_8));
            sb.append("=");
            sb.append(URLEncoder.encode(p.getValue(), UTF_8));
        }

        return sb.toString();
    }
}
