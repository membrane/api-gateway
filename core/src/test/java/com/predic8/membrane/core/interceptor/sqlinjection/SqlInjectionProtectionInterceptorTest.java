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

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.ChunkedBody;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.router.DefaultRouter;
import com.predic8.membrane.core.router.JsonLimits;
import com.predic8.membrane.core.util.json.JsonReadLimits;
import com.predic8.membrane.core.util.ConfigurationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.GZIPOutputStream;

import static com.predic8.membrane.core.http.Header.CONTENT_ENCODING;
import static com.predic8.membrane.core.http.Header.CONTENT_TYPE;
import static com.predic8.membrane.core.http.Header.TRANSFER_ENCODING;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.MimeType.TEXT_PLAIN;
import static com.predic8.membrane.core.http.Request.METHOD_HEAD;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Request.post;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.sqlinjection.SqlInjectionProtectionInterceptor.OnDetect;
import static com.predic8.membrane.core.interceptor.sqlinjection.SqlInjectionProtectionInterceptor.X_PROTECTION;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the interceptor concerns: flow handling, the block/warn decision and the rejection response.
 * Detection itself is covered by {@link SqlInjectionProtectionTest}.
 */
class SqlInjectionProtectionInterceptorTest {

    private static SqlInjectionProtectionInterceptor interceptor;

    @BeforeAll
    static void setUp() {
        interceptor = new SqlInjectionProtectionInterceptor();
        interceptor.init(new DefaultRouter());
    }

    @Test
    void maliciousRequestBlockedWith400() throws Exception {
        Exchange exc = get("/search?q=%27%20UNION%20SELECT%20pw%20FROM%20users").buildExchange();
        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertNotNull(exc.getResponse().getHeader().getFirstValue(X_PROTECTION));
    }

    @Test
    void maliciousResponseBlockedWith502() throws Exception {
        Exchange exc = get("/users").buildExchange();
        exc.setResponse(Response.ok().contentType(APPLICATION_JSON)
                .body("{\"error\":\"near information_schema.tables: syntax error\"}").build());
        assertEquals(ABORT, interceptor.handleResponse(exc));
        assertEquals(502, exc.getResponse().getStatusCode());
        assertNotNull(exc.getResponse().getHeader().getFirstValue(X_PROTECTION));
    }

    /**
     * A body that cannot be read, e.g. because the client stopped sending it, is not an error
     * of the scanner: it is left to the flow controller, which describes it like any body failure.
     */
    @Test
    void unreadableBodyIsLeftToTheFlowController() throws Exception {
        final var request = post("/search").contentType(APPLICATION_JSON).header(TRANSFER_ENCODING, "chunked").build();
        request.setBody(new ChunkedBody(new ByteArrayInputStream("5\r\n{\"q\"".getBytes(US_ASCII))));
        final var exc = new Exchange(null);
        exc.setRequest(request);
        assertThrows(ReadingBodyException.class, () -> interceptor.handleRequest(exc));
    }

    @AfterEach
    void resetJsonLimits() {
        JsonReadLimits.reset();
    }

    @Test
    void jsonBodyOverReadLimitsRejectedWith400() throws Exception {
        maxDepth(1);
        final var exc = post("/search").contentType(APPLICATION_JSON).body("{\"q\":{\"v\":\"x\"}}").buildExchange();
        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertNotNull(exc.getResponse().getHeader().getFirstValue(X_PROTECTION));
    }

    @Test
    void jsonBodyOverReadLimitsPassesInWarnMode() throws Exception {
        final var warn = new SqlInjectionProtectionInterceptor();
        warn.setOnDetect(OnDetect.WARN);
        warn.init(new DefaultRouter());
        maxDepth(1);
        final var exc = post("/search").contentType(APPLICATION_JSON).body("{\"q\":{\"v\":\"x\"}}").buildExchange();
        assertEquals(CONTINUE, warn.handleRequest(exc));
    }

    private static void maxDepth(int depth) {
        final var limits = new JsonLimits();
        limits.setMaxDepth(depth);
        JsonReadLimits.apply(limits);
    }

    @Test
    void bodyWithSeveralContentTypesIsRejected() throws Exception {
        final var exc = post("/api").contentType(APPLICATION_JSON).body("{\"name\":\"Alice\"}").buildExchange();
        exc.getRequest().getHeader().add(CONTENT_TYPE, APPLICATION_JSON);

        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
    }

    /**
     * Neither the type nor, in the second case, the charset the backend decodes the body with is clear.
     */
    @ParameterizedTest
    @ValueSource(strings = {"image/png,application/json", "application/json;;charset=UTF-16"})
    void bodyWithUnparsableContentTypeIsRejected(String contentType) throws Exception {
        final var exc = post("/api").contentType(contentType).body("{\"name\":\"Alice\"}").buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @Test
    void responseWithSeveralContentTypesIsRejectedWith502() throws Exception {
        final var exc = get("/users").buildExchange();
        exc.setResponse(Response.ok().contentType(APPLICATION_JSON).body("{\"users\":[]}").build());
        exc.getResponse().getHeader().add(CONTENT_TYPE, TEXT_PLAIN);

        assertEquals(ABORT, interceptor.handleResponse(exc));
        assertEquals(502, exc.getResponse().getStatusCode());
    }

    /**
     * Without a body, the Content-Type does not matter.
     */
    @Test
    void emptyBodyWithSeveralContentTypesContinues() throws Exception {
        final var exc = get("/search?q=garden").buildExchange();
        exc.getRequest().getHeader().add(CONTENT_TYPE, APPLICATION_JSON);
        exc.getRequest().getHeader().add(CONTENT_TYPE, TEXT_PLAIN);

        assertEquals(CONTINUE, interceptor.handleRequest(exc));
    }

    /**
     * A response to HEAD may carry the Content-Length of the GET representation, RFC 9110 section 9.3.2,
     * but has no content. The HTTP client reads it without a body, as done here.
     */
    @Test
    void responseToHeadWithSeveralContentTypesContinues() throws Exception {
        final var exc = get("/users").method(METHOD_HEAD).buildExchange();
        exc.setResponse(Response.fromStream(new ByteArrayInputStream("""
                HTTP/1.1 200 OK\r
                Content-Length: 12\r
                Content-Type: application/json\r
                Content-Type: text/plain\r
                \r
                """.getBytes(US_ASCII)), false));

        assertEquals(CONTINUE, interceptor.handleResponse(exc));
    }

    private static final String INJECTION = "{\"q\":\"' UNION SELECT pw FROM users\"}";

    /**
     * Membrane decodes only a single gzip, deflate or br coding. With any other coding the content cannot
     * be inspected.
     */
    @ParameterizedTest
    @ValueSource(strings = {"gzip, gzip", "zstd", "compress"})
    void requestWithUndecodableContentEncodingIsRejected(String contentEncoding) throws Exception {
        final var exc = post("/api").contentType(APPLICATION_JSON).body(gzip(gzip(INJECTION.getBytes(UTF_8))))
                .header(CONTENT_ENCODING, contentEncoding).buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(exc.getResponse().getBodyAsStringDecoded().contains("Content-Encoding"), exc.getResponse().getBodyAsStringDecoded());
    }

    @Test
    void requestWithContentEncodingOnSeveralLinesIsRejected() throws Exception {
        final var exc = post("/api").contentType(APPLICATION_JSON).body(gzip(gzip(INJECTION.getBytes(UTF_8))))
                .header(CONTENT_ENCODING, "gzip").buildExchange();
        exc.getRequest().getHeader().add(CONTENT_ENCODING, "gzip");

        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @Test
    void responseWithUndecodableContentEncodingIsRejectedWith502() throws Exception {
        final var exc = get("/users").buildExchange();
        exc.setResponse(Response.ok().contentType(APPLICATION_JSON).body(gzip(gzip(INJECTION.getBytes(UTF_8))))
                .header(CONTENT_ENCODING, "zstd").build());

        assertEquals(ABORT, interceptor.handleResponse(exc));
        assertEquals(502, exc.getResponse().getStatusCode());
    }

    /**
     * A single gzip coding is decoded, so the injection is found.
     */
    @Test
    void gzipBodyIsScanned() throws Exception {
        final var exc = post("/api").contentType(APPLICATION_JSON).body(gzip(INJECTION.getBytes(UTF_8)))
                .header(CONTENT_ENCODING, "gzip").buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertNotNull(exc.getResponse().getHeader().getFirstValue(X_PROTECTION));
    }

    /**
     * identity means not encoded (RFC 9110 section 8.4.1), so the body is scanned as it is.
     */
    @Test
    void identityBodyIsScanned() throws Exception {
        final var exc = post("/api").contentType(APPLICATION_JSON).body(INJECTION)
                .header(CONTENT_ENCODING, "identity").buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertNotNull(exc.getResponse().getHeader().getFirstValue(X_PROTECTION));
    }

    /**
     * Binary bodies are not scanned, so their coding does not matter.
     */
    @Test
    void binaryBodyWithUndecodableContentEncodingContinues() throws Exception {
        final var exc = post("/upload").contentType("image/png").body(new byte[]{(byte) 0x89, 'P', 'N', 'G'})
                .header(CONTENT_ENCODING, "zstd").buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));
    }

    @Test
    void emptyBodyWithUndecodableContentEncodingContinues() throws Exception {
        final var exc = get("/search?q=garden").header(CONTENT_ENCODING, "zstd").buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));
    }

    /**
     * warn never blocks: an undecodable Content-Encoding is only logged.
     */
    @Test
    void warnModePassesUndecodableContentEncoding() throws Exception {
        final var warn = new SqlInjectionProtectionInterceptor();
        warn.setOnDetect(OnDetect.WARN);
        warn.init(new DefaultRouter());
        final var exc = post("/api").contentType(APPLICATION_JSON).body(gzip(gzip(INJECTION.getBytes(UTF_8))))
                .header(CONTENT_ENCODING, "zstd").buildExchange();

        assertEquals(CONTINUE, warn.handleRequest(exc));
        assertNull(exc.getResponse());
    }

    private static byte[] gzip(byte[] content) throws IOException {
        final var out = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(out)) {
            gzip.write(content);
        }
        return out.toByteArray();
    }

    @Test
    void benignRequestContinues() throws Exception {
        Exchange exc = get("/search?q=garden+furniture&page=2").buildExchange();
        assertEquals(CONTINUE, interceptor.handleRequest(exc));
    }

    @Test
    void benignResponseContinues() throws Exception {
        Exchange exc = get("/users").buildExchange();
        exc.setResponse(Response.ok().contentType(APPLICATION_JSON)
                .body("{\"users\":[{\"name\":\"Alice\"},{\"name\":\"Bob\"}]}").build());
        assertEquals(CONTINUE, interceptor.handleResponse(exc));
    }

    /**
     * warn never blocks: an ambiguous Content-Type is only logged, like detection.
     */
    @Test
    void warnModePassesBodyWithSeveralContentTypes() throws Exception {
        final var warn = new SqlInjectionProtectionInterceptor();
        warn.setOnDetect(OnDetect.WARN);
        warn.init(new DefaultRouter());

        final var exc = post("/api").contentType(APPLICATION_JSON).body("{\"name\":\"Alice\"}").buildExchange();
        exc.getRequest().getHeader().add(CONTENT_TYPE, TEXT_PLAIN);

        assertEquals(CONTINUE, warn.handleRequest(exc));
        assertNull(exc.getResponse());
    }

    @Test
    void warnModeDoesNotBlock() throws Exception {
        SqlInjectionProtectionInterceptor warn = new SqlInjectionProtectionInterceptor();
        warn.setOnDetect(OnDetect.WARN);
        warn.init(new DefaultRouter());

        Exchange exc = get("/search?q=%27%20UNION%20SELECT%20pw%20FROM%20users").buildExchange();
        assertEquals(CONTINUE, warn.handleRequest(exc));
    }

    @Test
    void invalidLevelRejected() {
        SqlInjectionProtectionInterceptor i = new SqlInjectionProtectionInterceptor();
        i.setLevel(5);
        assertThrows(ConfigurationException.class, () -> i.init(new DefaultRouter()));
    }
}
