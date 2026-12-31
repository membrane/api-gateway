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

package com.predic8.membrane.core.interceptor;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.MalformedHeaderException;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.interceptor.flow.DestinationInterceptor;
import com.predic8.membrane.core.interceptor.groovy.GroovyInterceptor;
import com.predic8.membrane.core.interceptor.rewrite.RewriteInterceptor;
import com.predic8.membrane.core.lang.ExchangeExpression.Language;
import com.predic8.membrane.core.openapi.serviceproxy.APIProxy;
import com.predic8.membrane.core.proxies.NullProxy;
import com.predic8.membrane.core.proxies.Proxy;
import com.predic8.membrane.core.proxies.ProxyRule;
import com.predic8.membrane.core.proxies.Target;
import com.predic8.membrane.core.router.DefaultRouter;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.transport.http.ConnectTimeoutException;
import com.predic8.membrane.core.transport.http.EOFWhileReadingLineException;
import com.predic8.membrane.core.transport.http.HttpClient;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.transport.http2.HeaderListTooLargeException;
import com.predic8.membrane.core.util.ConfigurationException;
import com.predic8.membrane.core.util.URIFactory;
import com.predic8.membrane.core.util.text.SerializationUtil.Serialization;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URISyntaxException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

import static com.predic8.membrane.core.http.Header.CONNECTION;
import static com.predic8.membrane.core.http.Header.MAX_HEADER_FIELDS;
import static com.predic8.membrane.core.http.Header.UPGRADE;
import static com.predic8.membrane.core.util.HttpUtil.MAX_LINE_LENGTH;
import static com.predic8.membrane.core.http.Request.*;
import static com.predic8.membrane.core.lang.ExchangeExpression.Language.*;
import static com.predic8.membrane.core.util.HttpUtil.readLine;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePort;
import static com.predic8.membrane.test.TestAppender.captureLog;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static com.predic8.membrane.core.util.text.SerializationUtil.Serialization.SEGMENT;
import static com.predic8.membrane.core.util.text.SerializationUtil.Serialization.TEXT;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;

class HTTPClientInterceptorTest {

    HTTPClientInterceptor hci;
    Router router;

    @BeforeEach
    void setUp() {
        hci = new HTTPClientInterceptor();
        router = new DefaultRouter();
    }

    @Test
    void protocolUpgradeRejected() throws URISyntaxException {
        hci.init(router);

        var exc = get("http://localhost:2000/")
                .header(CONNECTION, "upgrade")
                .header(UPGRADE, "rejected")
                .buildExchange();
        exc.setProxy(new NullProxy());

        hci.handleRequest(exc);

        assertEquals(403, exc.getResponse().getStatusCode());
    }

    @Test
    void passFailOverOn500Default() {
        hci.init(router);
        assertFalse(hci.getHttpClientConfig().getRetryHandler().isFailOverOn5XX());
    }

    @Test
    void passFailOverOn500() {
        hci.setFailOverOn5XX(true);
        hci.init(router);
        assertTrue(hci.getHttpClientConfig().getRetryHandler().isFailOverOn5XX());
    }

    @Test
    void computeTargetUrlWithEncodingGroovy() throws Exception {
        var exc = get("/foo")
                .header("foo", "% ${}")
                .header("bar", "$&:/)")
                .buildExchange();
        testExpression(GROOVY, exc, "http://localhost/foo/${header.foo}: {}${header.bar}", "http://localhost/foo/%25+%24%7B%7D: {}%24%26%3A%2F%29", Serialization.URL);
    }

    @Test
    void computeTargetUrlWithEncodingSpEL() throws Exception {
        var exc = get("/foo")
                .header("foo", "% ${}")
                .header("bar", "$&:/)")
                .buildExchange();
        testExpression(SPEL, exc, "http://localhost/foo/${header.foo}: {}${header.bar}", "http://localhost/foo/%25+%24%7B%7D: {}%24%26%3A%2F%29", Serialization.URL);
    }

    @Test
    void computeTargetUrlWithEncodingJsonPath() throws Exception {
        var exc = post("/foo")
                .json("""
                        {
                          "foo": "% ${}",
                          "bar": "$&:/)"
                        }
                        """)
                .buildExchange();
        testExpression(JSONPATH, exc, "http://localhost/foo/${$.foo}: {}${$.bar}", "http://localhost/foo/%25+%24%7B%7D: {}%24%26%3A%2F%29", Serialization.URL);
    }

    @Test
    void computeTargetUrlWithEncodingXPath() throws Exception {
        var exc = post("/foo")
                .xml("""
                        <root>
                          <foo>% ${}</foo>
                          <bar>$&amp;:/)</bar>
                        </root>
                        """)
                .buildExchange();
        testExpression(XPATH, exc, "http://localhost/foo/${//foo}: {}${//bar}",
                "http://localhost/foo/%25+%24%7B%7D: {}%24%26%3A%2F%29", Serialization.URL);
    }

    @Test
    void computeTextEscaping() throws Exception {
        var exc = post("/foo").buildExchange();
        testExpression(SPEL, exc, "http://localhost/foo/${'&?äöü!\"=:#/\\'}",
                "http://localhost/foo/&?äöü!\"=:#/\\", TEXT);
    }

    @Test
    void computeSegmentEscaping() throws Exception {
        var exc = post("/foo").buildExchange();
        testExpression(SPEL, exc, "http://localhost/foo/${'&?äöü!\"=:#/\\'}",
                "http://localhost/foo/%26%3F%C3%A4%C3%B6%C3%BC%21%22%3D%3A%23%2F%5C", SEGMENT);
    }

    @Test
    void computeCompletePath() throws Exception {
        var completePath = "https://predic8.com/foo?bar=baz";
        var exc = post("/foo")
                .header("X-URL", completePath)
                .buildExchange();
        testExpression(SPEL, exc, "${header['X-URL']}", completePath, TEXT);
    }

    @Test
    void computeCompletePathURLEncoded() throws Exception {
        var exc = post("/foo").buildExchange();
        testExpression(SPEL, exc, "${'&?äöü!'}",
                "%26%3F%C3%A4%C3%B6%C3%BC%21", Serialization.URL);
    }

    /**
     * The request body could not be read, e.g. the client stopped sending or it exceeded a limit. That is
     * not a backend problem, so it is left to the flow controller instead of becoming a 500 here.
     */
    @Test
    void requestBodyFailureIsLeftToTheFlowController() throws Exception {
        final var exc = post("http://example.com/").buildExchange();
        final var failure = new ReadingBodyException(new IOException("Message body too large."), exc.getRequest());
        final var hci = new HTTPClientInterceptor(new HttpClient() {
            @Override
            public void call(Exchange exc) {
                throw failure;
            }
        });
        hci.init(router);
        exc.setProxy(new NullProxy());
        exc.getDestinations().add("http://example.com/");

        assertSame(failure, assertThrows(ReadingBodyException.class, () -> hci.handleRequest(exc)));
    }

    /**
     * A refused target, a target that never accepts and one that accepts but stays silent used to be
     * logged and reported alike. They have to stay distinguishable by status, subSee and detail.
     */
    @Nested
    class unreachableTarget {

        @Test
        void refusedTargetYields502() throws Exception {
            // nothing listens on a port freePort() returns
            var exc = callTarget("http://localhost:" + freePort() + "/", 0);

            assertEquals(502, exc.getResponse().getStatusCode());
            assertTrue(exc.getResponse().getBodyAsStringDecoded().contains("connect"));
        }

        @Test
        void refusedTargetIsReportedWithMaskedQueryValues() throws Exception {
            final var exc = new AtomicReference<Exchange>();
            final var log = captureLog(() -> exc.getAndSet(callTarget("http://localhost:%d/foo?api-key=secret".formatted(freePort()), 0)));

            assertTrue(log.contains("/foo?api-key=*** is not reachable."), log.getMessages().toString());
            assertFalse(log.contains("secret"), log.getMessages().toString());
            assertFalse(exc.get().getResponse().getBodyAsStringDecoded().contains("secret"));
        }

        @Test
        void silentTargetYields504NamingTheReadPhase() throws Exception {
            try (var silent = new ServerSocket(0)) {
                // accepts the connection but never writes a response, so the client hits its read timeout
                var exc = callTarget("http://localhost:" + silent.getLocalPort() + "/", 250);

                assertEquals(504, exc.getResponse().getStatusCode());
                var body = exc.getResponse().getBodyAsStringDecoded();
                assertTrue(body.contains("socket-timeout"), body);
                assertTrue(body.contains("waiting for the response"), body);
            }
        }

        @Test
        void connectTimeoutYields504NamingTheConnectPhase() throws Exception {
            // A real dropped SYN is not reproducible here, so the client is made to report one
            var hci = new HTTPClientInterceptor(new HttpClient() {
                @Override
                public void call(Exchange exc) throws Exception {
                    throw new ConnectTimeoutException("Connecting to example.com:80 timed out after 10000ms.",
                            new SocketTimeoutException("Connect timed out"));
                }
            });
            hci.init(router);

            var exc = get("http://example.com/").buildExchange();
            exc.setProxy(new NullProxy());
            exc.getDestinations().add("http://example.com/");

            hci.handleRequest(exc);

            assertEquals(504, exc.getResponse().getStatusCode());
            var body = exc.getResponse().getBodyAsStringDecoded();
            assertTrue(body.contains("connect-timeout"), body);
            assertTrue(body.contains("no request was sent"), body);
        }

        private Exchange callTarget(String url, int soTimeout) throws Exception {
            var config = new HttpClientConfiguration();
            config.getConnection().setSoTimeout(soTimeout);
            // a read timeout must not be retried, so the assertions see the first failure
            config.getRetryHandler().setRetries(0);
            hci.setHttpClientConfig(config);
            hci.init(router);

            var exc = get(url).buildExchange();
            exc.setProxy(new NullProxy());
            exc.getDestinations().add(url);

            hci.handleRequest(exc);
            return exc;
        }
    }

    /**
     * The backend is not trusted: what it sends must neither forge log lines nor get the client's query values
     * into logs and problem details.
     */
    @Nested
    class untrustedBackend {

        @Test
        void invalidFramingIsLoggedWithMaskedDestinationAndEscapedReason() throws Exception {
            final var hci = new HTTPClientInterceptor(new HttpClient() {
                @Override
                public void call(Exchange exc) {
                    throw new MalformedHeaderException("Invalid Content-Length header value: \"1\nforged\".");
                }
            });
            hci.init(router);
            final var exc = get("http://example.com/foo?api-key=secret").buildExchange();
            exc.setProxy(new NullProxy());
            exc.getDestinations().add("http://example.com/foo?api-key=secret");

            final var log = captureLog(() -> hci.handleRequest(exc));

            assertTrue(log.contains("Backend http://example.com/foo?api-key=*** returned a response with invalid framing: Invalid Content-Length header value: \"1\\nforged\"."), log.getMessages().toString());
            assertFalse(log.contains("secret"), log.getMessages().toString());
        }

        @Test
        void connectionResetYields502OfTypeGateway() throws Exception {
            final var exc = callFailingClient(new SocketException("Connection reset"));

            assertEquals(502, exc.getResponse().getStatusCode());
            final var body = exc.getResponse().getBodyAsStringDecoded();
            assertTrue(body.contains("https://membrane-api.io/problems/gateway"), body);
            assertTrue(body.contains("socket-exception"), body);
        }

        @Test
        void connectionClosedBeforeTheResponseYields502OfTypeGateway() throws Exception {
            final var exc = callFailingClient(new EOFWhileReadingLineException("HTTP/1.1 2"));

            assertEquals(502, exc.getResponse().getStatusCode());
            final var body = exc.getResponse().getBodyAsStringDecoded();
            assertTrue(body.contains("https://membrane-api.io/problems/gateway"), body);
            assertTrue(body.contains("socket-closed"), body);
        }

        /** Production hides the reason, so the response has to point to the log entry. */
        @Test
        void connectionResetInProductionGivesLogKey() throws Exception {
            router.getConfiguration().setProduction(true);

            final var exc = callFailingClient(new SocketException("Connection reset"));

            assertEquals(502, exc.getResponse().getStatusCode());
            final var body = exc.getResponse().getBodyAsStringDecoded();
            assertTrue(body.contains("See server log (key:"), body);
            assertFalse(body.contains("Connection reset"), body);
            assertFalse(body.contains("example.com"), body);
        }

        @Test
        void connectionClosedBeforeTheResponseInProductionGivesLogKey() throws Exception {
            router.getConfiguration().setProduction(true);

            final var exc = callFailingClient(new EOFWhileReadingLineException("Set-Cookie: session=secret"));

            assertEquals(502, exc.getResponse().getStatusCode());
            final var body = exc.getResponse().getBodyAsStringDecoded();
            assertTrue(body.contains("See server log (key:"), body);
            assertFalse(body.contains("secret"), body);
            assertFalse(body.contains("example.com"), body);
        }

        /** The request exceeds the backend's HTTP/2 SETTINGS_MAX_HEADER_LIST_SIZE and was not sent: like a refused connection. */
        @Test
        void requestOverTheBackendHeaderListLimitYields502() throws Exception {
            final var exc = callFailingClient(new HeaderListTooLargeException("The header fields on HTTP/2 stream 1 take 70000 bytes, more than the SETTINGS_MAX_HEADER_LIST_SIZE of 65536 bytes the peer announced."));

            assertEquals(502, exc.getResponse().getStatusCode());
            final var body = exc.getResponse().getBodyAsStringDecoded();
            assertTrue(body.contains("https://membrane-api.io/problems/gateway"), body);
            assertTrue(body.contains("header-fields-too-large"), body);
        }

        private Exchange callFailingClient(Exception failure) throws Exception {
            final var hci = new HTTPClientInterceptor(new HttpClient() {
                @Override
                public void call(Exchange exc) throws Exception {
                    throw failure;
                }
            });
            hci.init(router);
            final var exc = get("http://example.com/").buildExchange();
            exc.setProxy(new NullProxy());
            exc.getDestinations().add("http://example.com/");
            hci.handleRequest(exc);
            return exc;
        }

        @Test
        void responseWithTooManyHeaderFieldsYields502() throws Exception {
            final var fields = new StringBuilder();
            for (var i = 0; i <= MAX_HEADER_FIELDS; i++)
                fields.append("X-%d: v\r\n".formatted(i));

            final var exc = callBackend("/foo", requestLine -> "HTTP/1.1 200 OK\r\n%sContent-Length: 0\r\n\r\n".formatted(fields));

            assertEquals(502, exc.getResponse().getStatusCode());
            assertTrue(exc.getResponse().getBodyAsStringDecoded().contains("header-fields-too-large"));
        }

        @Test
        void responseWithTooLongHeaderLineYields502() throws Exception {
            final var exc = callBackend("/foo", requestLine -> "HTTP/1.1 200 OK\r\nX-Long: %s\r\nContent-Length: 0\r\n\r\n".formatted("a".repeat(MAX_LINE_LENGTH)));

            assertEquals(502, exc.getResponse().getStatusCode());
            final var body = exc.getResponse().getBodyAsStringDecoded();
            assertTrue(body.contains("header-fields-too-large"), body);
            assertFalse(body.contains("aaaa"), body);
        }

        @Test
        void echoedRequestLineDoesNotLeakQueryValues() throws Exception {
            final var exc = new AtomicReference<Exchange>();
            final var log = captureLog(() -> exc.getAndSet(callBackend("/foo?api-key=secret", requestLine -> requestLine + "\r\n\r\n")));

            final var body = exc.get().getResponse().getBodyAsStringDecoded();
            assertTrue(log.contains("Invalid server response: GET /foo?api-key=***"), log.getMessages().toString());
            assertFalse(log.contains("secret"), log.getMessages().toString());
            assertTrue(body.contains("Invalid server response"), body);
            assertFalse(body.contains("secret"), body);
        }

        /**
         * Sends a GET for {@code pathAndQuery} to a backend that reads the request line and writes the raw
         * response {@code response} builds from it. Retries are off, so the exchange shows the first answer.
         */
        private Exchange callBackend(String pathAndQuery, UnaryOperator<String> response) throws Exception {
            try (final var backend = new ServerSocket(0)) {
                Thread.ofVirtual().start(() -> {
                    try (final var socket = backend.accept()) {
                        final var requestLine = readLine(socket.getInputStream());
                        socket.getOutputStream().write(response.apply(requestLine).getBytes(ISO_8859_1));
                        socket.getOutputStream().flush();
                    } catch (IOException ignored) {
                        // the test fails on the missing response
                    }
                });
                final var config = new HttpClientConfiguration();
                config.getRetryHandler().setRetries(0);
                hci.setHttpClientConfig(config);
                hci.init(router);
                final var url = "http://localhost:%d%s".formatted(backend.getLocalPort(), pathAndQuery);
                final var exc = get(url).buildExchange();
                exc.setProxy(new NullProxy());
                exc.getDestinations().add(url);

                hci.handleRequest(exc);
                return exc;
            }
        }
    }

    /**
     * With several destinations the failure comes from the last attempt of the RetryHandler, which often
     * went to another node than the first destination. Logs and problem details name the node that failed.
     */
    @Timeout(value = 15, threadMode = SEPARATE_THREAD) // a blocked socket read ignores interrupts
    @Nested
    class failedNode {

        @Test
        void invalidFramingNamesTheNodeOfTheLastAttempt() throws Exception {
            try (final var a = new ServerSocket(0); final var b = new ServerSocket(0)) {
                serveOnce(a, "HTTP/1.1 200 OK\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\n");
                serveOnce(b, "HTTP/1.1 200 OK\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\n");
                final var urlA = "http://localhost:%d/".formatted(a.getLocalPort());
                final var urlB = "http://localhost:%d/".formatted(b.getLocalPort());
                final var exc = get(urlA).buildExchange();

                final var log = captureLog(() -> callWithRetries(exc, 5000, urlA, urlB));

                assertEquals(502, exc.getResponse().getStatusCode());
                assertTrue(log.contains("Backend %s returned a response with invalid framing".formatted(urlB)), log.getMessages().toString());
                assertFalse(log.contains("Backend %s returned".formatted(urlA)), log.getMessages().toString());
            }
        }

        @Test
        void timeoutAfterRefusedConnectionNamesTheNodeThatTimedOut() throws Exception {
            try (final var silent = new ServerSocket(0)) {
                // nothing listens on a port freePort() returns, so A refuses and the POST is retried on B
                final var urlA = "http://localhost:%d/".formatted(freePort());
                final var urlB = "http://localhost:%d/".formatted(silent.getLocalPort());
                final var exc = post(urlA).body("x").buildExchange();

                final var log = captureLog(() -> callWithRetries(exc, 250, urlA, urlB));

                assertEquals(504, exc.getResponse().getStatusCode());
                final var body = exc.getResponse().getBodyAsStringDecoded();
                assertTrue(body.contains("Target %s timed out".formatted(urlB)), body);
                assertTrue(log.contains("Target %s timed out".formatted(urlB)), log.getMessages().toString());
                assertFalse(log.contains("Target %s timed out".formatted(urlA)), log.getMessages().toString());
            }
        }

        @Test
        void socketExceptionNamesOnlyTheNodeThatFailed() throws Exception {
            final var hci = new HTTPClientInterceptor(new HttpClient() {
                @Override
                public void call(Exchange exc) throws Exception {
                    exc.setUsedDestination("http://b.example.com/");
                    throw new SocketException("Connection reset");
                }
            });
            hci.init(router);
            final var exc = get("http://a.example.com/").buildExchange();
            exc.setProxy(new NullProxy());
            exc.getDestinations().add("http://b.example.com/");

            hci.handleRequest(exc);

            final var body = exc.getResponse().getBodyAsStringDecoded();
            assertTrue(body.contains("Error communicating with target http://b.example.com/."), body);
            assertFalse(body.contains("a.example.com"), body);
        }

        private Outcome callWithRetries(Exchange exc, int soTimeout, String... destinations) {
            final var config = new HttpClientConfiguration();
            config.getConnection().setSoTimeout(soTimeout);
            config.getRetryHandler().setRetries(destinations.length - 1);
            config.getRetryHandler().setDelay(0);
            hci.setHttpClientConfig(config);
            hci.init(router);
            exc.setProxy(new NullProxy());
            // buildExchange() already added the request URL
            exc.getDestinations().clear();
            exc.getDestinations().addAll(List.of(destinations));
            return hci.handleRequest(exc);
        }

        /**
         * Accepts one connection on {@code backend}, reads the request header and writes {@code response}.
         */
        private static void serveOnce(ServerSocket backend, String response) {
            Thread.ofVirtual().start(() -> {
                try (final var socket = backend.accept()) {
                    final var in = socket.getInputStream();
                    while (!readLine(in).isEmpty()) {
                        // skip the request header
                    }
                    socket.getOutputStream().write(response.getBytes(ISO_8859_1));
                    socket.getOutputStream().flush();
                } catch (IOException ignored) {
                    // the test fails on the missing response
                }
            });
        }
    }

    @Nested
    class noTarget {

        @Test
        void flowWithoutReturnYields500NamingBothWaysOut() throws Exception {
            final var api = new APIProxy();
            api.setName("orders");

            final var exc = call(api);

            assertEquals(500, exc.getResponse().getStatusCode());
            final var body = exc.getResponse().getBodyAsStringDecoded();
            assertTrue(body.contains("No target configured"), body);
            assertTrue(body.contains("orders"), body);
            assertTrue(body.contains("'return'"), body);
            assertTrue(body.contains("'target'"), body);
        }

        /**
         * A target with only a port is there, but it names no backend.
         */
        @Test
        void messageSaysWhatTheTargetNeeds() throws Exception {
            final var api = new APIProxy();
            api.getTarget().setPort(8080);

            final var body = call(api).getResponse().getBodyAsStringDecoded();

            assertTrue(body.contains("'url'"), body);
            assertTrue(body.contains("'host'"), body);
        }

        /**
         * E.g. from a placeholder that resolves to an empty value.
         */
        @Test
        void emptyTargetUrlYields500() throws Exception {
            final var api = new APIProxy();
            api.getTarget().setUrl("");

            assertEquals(500, call(api).getResponse().getStatusCode());
        }

        /**
         * The destination has a scheme and a port then, but no host.
         */
        @Test
        void emptyTargetHostYields500() throws Exception {
            final var api = new APIProxy();
            api.getTarget().setHost("");

            final var exc = call(api);

            assertEquals(500, exc.getResponse().getStatusCode());
            final var body = exc.getResponse().getBodyAsStringDecoded();
            assertTrue(body.contains("No target configured"), body);
            assertTrue(body.contains("http://:80/foo"), body);
        }

        /**
         * The internal fields are logged in production mode.
         */
        @Test
        void queryValuesAreMasked() throws Exception {
            final var exc = call(get("/foo?access_token=secret").buildExchange(), new APIProxy());

            final var body = exc.getResponse().getBodyAsStringDecoded();
            assertTrue(body.contains("/foo?access_token="), body);
            assertFalse(body.contains("secret"), body);
        }

        /**
         * OPTIONS * is routed to an API without a path. Its target is no path, but no backend either.
         */
        @Test
        void asteriskFormYields500() throws Exception {
            final var exc = options("/").buildExchange();
            exc.getRequest().setUri("*");

            assertEquals(500, call(exc, new APIProxy()).getResponse().getStatusCode());
        }

        /**
         * A forward proxy never has a target. There the client has to send the complete URL.
         */
        @Test
        void requestWithoutHostToForwardProxyStaysAClientError() throws Exception {
            assertEquals(400, call(new ProxyRule()).getResponse().getStatusCode());
        }

        /**
         * The expression can take the host from the request, so the request can be wrong.
         */
        @Test
        void targetExpressionWithoutHostStaysAClientError() throws Exception {
            final var api = new APIProxy();
            api.getTarget().setUrl("${header.backend}");
            api.getTarget().init(router);

            assertEquals(400, call(get("/foo").header("backend", "/bar").buildExchange(), api).getResponse().getStatusCode());
        }

        @Test
        void destinationWithoutHostSetByTheFlowYields500() throws Exception {
            final var destination = new DestinationInterceptor();
            destination.setUrl("/backend");

            final var exc = call(get("/foo").buildExchange(), new APIProxy(), destination);

            assertEquals(500, exc.getResponse().getStatusCode());
            final var body = exc.getResponse().getBodyAsStringDecoded();
            assertTrue(body.contains("/backend"), body);
            assertTrue(body.contains("'destination'"), body);
        }

        @ParameterizedTest
        @ValueSource(strings = {"exc.setDestinations(['/backend'])", "exc.destinations[0] = '/backend'"})
        void destinationWithoutHostSetByAScriptYields500(String script) throws Exception {
            final var groovy = new GroovyInterceptor();
            groovy.setSrc(script + "; CONTINUE");
            groovy.init(router);

            assertEquals(500, call(get("/foo").buildExchange(), new APIProxy(), groovy).getResponse().getStatusCode());
        }

        /**
         * A rewriter only changes the path, there is still no backend.
         */
        @ParameterizedTest
        @ValueSource(strings = {"/bar", "bar", "bar?url=http://example.com/"})
        void rewrittenPathYields500(String rewritten) throws Exception {
            final var rewriter = new RewriteInterceptor();
            rewriter.getMappings().add(new RewriteInterceptor.Mapping("^/foo", rewritten, "rewrite"));
            rewriter.init(router);

            assertEquals(500, call(get("/foo").buildExchange(), new APIProxy(), rewriter).getResponse().getStatusCode());
        }

        private Exchange call(Proxy proxy) throws Exception {
            return call(get("/foo").buildExchange(), proxy);
        }

        private Exchange call(Exchange exc, Proxy proxy, Interceptor... flow) {
            exc.getDestinations().clear();
            exc.setProxy(proxy);
            final var dispatching = new DispatchingInterceptor();
            dispatching.init(router);
            assertEquals(Outcome.CONTINUE, dispatching.handleRequest(exc));
            for (final var interceptor : flow)
                assertEquals(Outcome.CONTINUE, interceptor.handleRequest(exc));
            hci.init(router);
            assertEquals(Outcome.ABORT, hci.handleRequest(exc));
            return exc;
        }
    }

    @Nested
    class injection {

        @Test
        void illegalCharactersAndTemplateInTargetURL() throws URISyntaxException {
            allowIllegalURICharacters();
            var exc = get("/foo").buildExchange();
            assertThrows(ConfigurationException.class, () -> invokeDispatching(SPEL, exc, "https://${'hostname'}", Serialization.URL));
        }

        @Test
        void illegalCharacterWithoutTemplate() {
            allowIllegalURICharacters();
            var exc = new Request.Builder().method(METHOD_GET).uri("/foo/${555}").buildExchange();
            invokeDispatching(SPEL, exc, "https://localhost", Serialization.URL);
            if (!(exc.getProxy() instanceof APIProxy apiProxy)) {
                fail();
                return;
            }
            assertFalse(apiProxy.getTarget().isUrlIsTemplate());
            assertEquals(1, exc.getDestinations().size());

            // The template should not be evaluated, cause illegal characters are allowed!
            assertEquals("https://localhost/foo/${555}", exc.getDestinations().getFirst());
        }
    }

    private void allowIllegalURICharacters() {
        router.getConfiguration().setUriFactory(new URIFactory(true));
    }

    private void testExpression(Language language, Exchange exc, String url, String expected, Serialization escaping) {
        invokeDispatching(language, exc, url, escaping);
        assertEquals(1, exc.getDestinations().size());
        assertEquals(expected, exc.getDestinations().getFirst());
    }

    private void invokeDispatching(Language language, Exchange exc, String url, Serialization escaping) {
        var target = new Target();
        target.setUrl(url);
        target.setLanguage(language);
        target.setEscaping(escaping);
        target.init(router);

        var api = new APIProxy();
        api.setTarget(target);
        exc.setProxy(api);
        hci.init(router);
        var di = new DispatchingInterceptor();
        di.init(router);
        di.handleRequest(exc);
        hci.applyTargetModifications(exc);
    }

}