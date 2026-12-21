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

package com.predic8.membrane.core.interceptor.sqlinjection;

import com.predic8.membrane.core.util.json.JsonReadLimits.Limited;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.util.URI;
import com.predic8.membrane.core.util.URIFactory;
import com.predic8.membrane.core.util.MessageUtil;

import java.io.IOException;
import java.net.URISyntaxException;
import java.util.Optional;
import java.util.stream.Stream;

import static com.predic8.membrane.core.util.json.JsonReadLimits.limited;
import static com.predic8.membrane.core.http.MimeType.isWWWFormUrlEncoded;
import static com.predic8.membrane.core.util.URLParamUtil.parseQueryString;

/**
 * Inspects an HTTP {@link Message} (request or response) for SQL injection signatures.
 * <p>
 * Detection engine: given a rule set it
 * scans the path, query parameters, body (JSON / form / raw text) and optionally the headers of a message and
 * reports the first rule violated. {@link SqlInjectionProtectionInterceptor} owns configuration, lifecycle and
 * what to do with a {@link Detection};
 */
public class SqlInjectionProtection {

    private static final Limited<ObjectMapper> MAPPER = limited(ObjectMapper::new);

    private final SqlInjectionRuleSet ruleSet;
    private final boolean inspectHeaders;
    private final URIFactory uriFactory;

    public SqlInjectionProtection(SqlInjectionRuleSet ruleSet, boolean inspectHeaders, URIFactory uriFactory) {
        this.ruleSet = ruleSet;
        this.inspectHeaders = inspectHeaders;
        this.uriFactory = uriFactory;
    }

    /**
     * @return the first SQL injection rule the message violates, or empty if it looks clean.
     */
    public Optional<Detection> scan(Message message) throws IOException, URISyntaxException {
        Optional<Detection> hit;

        // Path and query parameters only exist on requests.
        if (message instanceof Request request) {
            URI uri = uriFactory.create(request.getUri());

            hit = inspect("path", uri.getPath());
            if (hit.isPresent()) return hit;

            if (uri.getRawQuery() != null) {
                hit = inspectParams("query", uri.getRawQuery());
                if (hit.isPresent()) return hit;
            }
        }

        if (!message.isBodyEmpty()) {
            String contentType = message.getHeader().getContentType();
            if (message.isJSON()) {
                hit = inspectJsonOrText(message);
                if (hit.isPresent()) return hit;
            } else if (isWWWFormUrlEncoded(contentType)) {
                hit = inspectParams("form", message.getBodyAsStringDecoded());
                if (hit.isPresent()) return hit;
            } else if (!message.isBinary() && !message.isImage()) {
                // Raw text bodies (text/plain, XML, GraphQL, ...): scan the whole body.
                hit = inspect("body", message.getBodyAsStringDecoded());
                if (hit.isPresent()) return hit;
            }
        }

        // Headers (opt-in: higher false-positive risk)
        if (inspectHeaders) {
            for (var f : message.getHeader().getAllHeaderFields()) {
                hit = inspect("header " + f.getHeaderName(), f.getValue());
                if (hit.isPresent()) return hit;
            }
        }

        return Optional.empty();
    }

    /**
     * Whether {@link #scan(Message)} inspects the body of this message: JSON, form or text, but not binary
     * content or images.
     */
    static boolean scansBody(Message message) {
        return message.isJSON() || isWWWFormUrlEncoded(message.getHeader().getContentType())
               || (!message.isBinary() && !message.isImage());
    }

    private Optional<Detection> inspectParams(String location, String queryString) {
        return parseQueryString(queryString).entrySet().stream()
                .flatMap(e -> Stream.concat(Stream.of(e.getKey()), e.getValue().stream()))
                .map(v -> inspect(location, v))
                .filter(Optional::isPresent)
                .map(Optional::get)
                .findFirst();
    }

    /**
     * Inspects a body whose Content-Type claims JSON. The JSON is read from the bytes, so its encoding
     * (UTF-8, UTF-16 or UTF-32) is detected from the content and a charset parameter is ignored: JSON
     * defines none (RFC 8259, section 11), and compliant parsers ignore it. If the bytes do not parse, they
     * are decoded with the declared charset and parsed again, for a sender that encodes JSON in a legacy
     * charset: its JSON escapes are then still resolved before the values are inspected. If the body does
     * not parse as JSON either way ({@link Message#isJSON()} only inspects the header), fall back to
     * scanning that text as is, so a malformed body never breaks inspection.
     *
     * @throws UninspectableBodyException if the body exceeds the JSON read limits. The raw text is no substitute
     *                                    then: it still holds JSON escapes that the recipient decodes.
     */
    private Optional<Detection> inspectJsonOrText(Message message) throws UninspectableBodyException {
        final var body = MessageUtil.getContent(message);
        try {
            return inspectJson(MAPPER.get().createParser(body));
        } catch (StreamConstraintsException e) {
            throw new UninspectableBodyException(e);
        } catch (IOException e) {
            final var text = new String(body, message.getCharsetOrDefault());
            try {
                return inspectJson(MAPPER.get().createParser(text));
            } catch (StreamConstraintsException e2) {
                throw new UninspectableBodyException(e2);
            } catch (IOException e2) {
                return inspect("body", text);
            }
        }
    }

    /**
     * Scans every field name and string value token by token. A tree would keep only one value of a
     * repeated key, and only the first of several top-level values, while recipients may read the others.
     */
    private Optional<Detection> inspectJson(JsonParser jsonParser) throws IOException {
        try (var parser = jsonParser) {
            JsonToken token;
            while ((token = parser.nextToken()) != null) {
                final var hit = switch (token) {
                    case FIELD_NAME -> inspect("json field", parser.currentName());
                    case VALUE_STRING -> inspect("json value", parser.getText());
                    default -> Optional.<Detection>empty();
                };
                if (hit.isPresent())
                    return hit;
            }
        }
        return Optional.empty();
    }

    private Optional<Detection> inspect(String location, String value) {
        return ruleSet.firstMatch(value).map(rule -> new Detection(location, rule));
    }

    /**
     * Where in the message a rule matched (e.g. "query", "json value") and which rule it was.
     */
    public record Detection(String location, SqlInjectionRule rule) {}

    /**
     * The body is JSON, but exceeds the JSON read limits, so its decoded values cannot be inspected.
     */
    public static class UninspectableBodyException extends IOException {
        public UninspectableBodyException(Throwable cause) {
            super(cause.getMessage(), cause);
        }
    }
}
