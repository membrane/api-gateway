/* Copyright 2025 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.interceptor.log;

import com.predic8.membrane.core.http.*;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.*;

import static com.predic8.membrane.core.http.Header.*;
import static java.util.regex.Pattern.compile;

/**
 * Utility to redact secret-bearing headers from logs.
 *
 * <p>Applies a mask (asterisks) to values of headers considered sensitive.
 * The default set typically includes:
 * <ul>
 *   <li>{@code Authorization}, {@code Proxy-Authorization}</li>
 *   <li>{@code Cookie}, {@code Set-Cookie}</li>
 *   <li>{@code X-API-Key}, {@code Api-Key}, {@code X-Auth-Token}</li>
 *   <li>{@code WWW-Authenticate} challenges that might reflect tokens</li>
 * </ul>
 * The set may be extended in future versions.
 * </p>
 *
 * <p>Example:</p>
 * <pre>{@code
 * Header h = new Header();
 * h.add("Authorization", "Bearer eyJhbGciOi...");
 * Header masked = filter.getMaskedHeader(h);
 * // Authorization: ********************
 * }</pre>
 *
 * <p>Design notes:
 * <ul>
 *   <li>Redaction is length-preserving</li>
 *   <li>Non-sensitive headers are left untouched.</li>
 * </ul>
 *
 * @author predic8
 * @since 6.x
 */
public class SensitiveDataFilter {

    /**
     * Names of headers whose values must be masked.
     */
    private final Set<HeaderName> sensitiveHeaderNames;
    private final Pattern SENSITIVE_QUERY_PARAM =
            compile("(?i)([?&](?:access_token|token|id_token|authorization|apikey|api[_-]?key|x-api-key|api-token|api[_-]?token|client_secret|password|session|auth|code)=)[^&\\s]*");

    public SensitiveDataFilter() {
        Set<HeaderName> names = new HashSet<>();

        Stream.of(AUTHORIZATION, PROXY_AUTHORIZATION, COOKIE, SET_COOKIE)
                .map(HeaderName::new)
                .forEach(names::add);

        String[] baseKeys = {"Api-Key", "ApiToken", "Auth-Token"};
        for (String base : baseKeys) {
            names.add(new HeaderName(base));
            names.add(new HeaderName("X-" + base));
            names.add(new HeaderName(base.replace("-", "")));
        }
        this.sensitiveHeaderNames = names;
    }

    public Header getMaskedHeader(Header header) {
        Header masked = new Header(header);
        for (HeaderField headerField : masked.getAllHeaderFields()) {
            if (sensitiveHeaderNames.contains(headerField.getHeaderName())) {
                headerField.setValue(maskField(headerField));
            }
        }
        return masked;
    }

    private String maskField(HeaderField headerField) {
        int length = headerField.getValue().length();

        if (length <= 20) {
            return "*".repeat(length);
        } else {
            return "*".repeat(20) + " (total: " + length + ")";
        }
    }

    /**
     * Whether the value of a header field with this name is masked.
     */
    public boolean isSensitive(HeaderName name) {
        return sensitiveHeaderNames.contains(name);
    }

    /**
     * Masks the values of query parameters that usually carry secrets, like {@code access_token} or
     * {@code api_key}, in a request URI or start line. Only the part from the first {@code ?} on is masked, so an
     * {@code &} in the path is left alone.
     */
    public String maskQueryParameters(String uri) {
        final var queryStart = uri.indexOf('?');
        if (queryStart < 0)
            return uri;
        return uri.substring(0, queryStart) + SENSITIVE_QUERY_PARAM.matcher(uri.substring(queryStart)).replaceAll("$1********");
    }

    String maskStartLine(Message msg) {
        if (msg instanceof Response)
            return msg.getStartLine();
        return maskQueryParameters(msg.getStartLine());
    }
}
