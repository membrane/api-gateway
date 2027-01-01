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

package com.predic8.membrane.core.transport.http;

import com.predic8.membrane.core.config.security.KeyStore;
import com.predic8.membrane.core.config.security.SSLParser;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.AbstractMessageObserver;
import com.predic8.membrane.core.http.Chunk;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.tunnel.TCPInterceptor;
import com.predic8.membrane.core.interceptor.tunnel.WebSocketInterceptor;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.router.TestRouter;
import com.predic8.membrane.test.TestAppender;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Logger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.*;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Stream;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.transport.http.HttpServerHandler.DRAIN_TIME_LIMIT_MILLIS;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePort;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static org.junit.jupiter.api.Assertions.*;

class HttpServerHandlerTest {

    private static final int PORT = 3077;
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private static Router router;

    @BeforeAll
    static void startTlsListener() throws Exception {
        router = new TestRouter();
        router.getConfiguration().setHotDeploy(false);
        final var sp = new ServiceProxy();
        sp.setPort(PORT);
        final var ks = new KeyStore();
        ks.setLocation("classpath:/alias-keystore.p12");
        ks.setKeyPassword("secret");
        ks.setKeyAlias("key1");
        final var ssl = new SSLParser();
        ssl.setKeyStore(ks);
        sp.setSslInboundParser(ssl);
        sp.getFlow().add(new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                exc.getRequest().getBody().readUpTo(1024); // leaves a longer body unread
                final var response = Response.ok("hello").build();
                response.getHeader().removeFields(CONTENT_LENGTH); // the body ends with the connection
                exc.setResponse(response);
                return RETURN;
            }
        });
        router.add(sp);
        router.start();
    }

    @AfterAll
    static void stopTlsListener() {
        router.stop();
    }

    private static final String HANDSHAKE_FAILED = "TLS handshake with client failed: ";

    /**
     * A client that sends its ClientHello and then hangs up makes the JDK report "Remote host terminated the
     * handshake". The log line must say that the handshake with the client failed, because the JDK message alone
     * reads as if the backend was the problem.
     */
    @Test
    void clientHangingUpDuringHandshakeIsLogged() throws Exception {
        final var log = startCapture();
        try {
            sendClientHelloAndHangUp();
            log.awaitContainsOrThrow(HANDSHAKE_FAILED + "Remote host terminated the handshake", TIMEOUT);
        } finally {
            stopCapture(log);
        }
    }

    /**
     * The client aborts the handshake because it does not trust the certificate. Depending on timing the server sees
     * the client's alert or a reset connection, before the fix the latter was only logged at debug.
     */
    @Test
    void clientRejectingTheCertificateIsLogged() throws Exception {
        final var log = startCapture();
        try {
            // The JDK default trust store does not trust the test certificate.
            try (final var socket = (SSLSocket) SSLSocketFactory.getDefault().createSocket("localhost", PORT)) {
                assertThrows(SSLHandshakeException.class, socket::startHandshake);
            }
            log.awaitContainsOrThrow(HANDSHAKE_FAILED, TIMEOUT);
        } finally {
            stopCapture(log);
        }
    }

    /**
     * Closing an established connection without sending a request, e.g. a browser's unused preconnect, is not a
     * failed handshake.
     */
    @Test
    void closingAfterSuccessfulHandshakeIsNotLogged() throws Exception {
        final var log = startCapture();
        try {
            try (final var socket = (SSLSocket) trustingSocketFactory().createSocket("localhost", PORT)) {
                socket.startHandshake();
                socket.shutdownOutput();
                socket.getInputStream().readAllBytes();
            }
            // A failing connection afterwards, so the server has handled the first one by the time its line is logged.
            sendClientHelloAndHangUp();
            log.awaitContainsOrThrow(HANDSHAKE_FAILED + "Remote host terminated the handshake", TIMEOUT);
            assertEquals(1, log.eventsContaining(HANDSHAKE_FAILED).size(), log.getMessages().toString());
        } finally {
            stopCapture(log);
        }
    }

    /**
     * RFC 9112 9.6: before it closes a TLS connection, too, the server reads and discards the rest of a rejected
     * request, so a client that is still sending is not reset (#3857). It sends <code>close_notify</code> first,
     * after which a TLS 1.2 peer must not send more, so both versions are checked.
     */
    @ParameterizedTest
    @ValueSource(strings = {"TLSv1.2", "TLSv1.3"})
    void inputIsDrainedBeforeTlsConnectionIsClosed(String protocol) throws Exception {
        try (final var socket = (SSLSocket) trustingSocketFactory().createSocket("localhost", PORT)) {
            socket.setEnabledProtocols(new String[]{protocol});
            socket.setSoTimeout(3000);
            final var out = socket.getOutputStream();
            out.write("POST / HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: gzip, chunked\r\n\r\n".getBytes(US_ASCII));
            out.write(new byte[64 * 1024]);
            out.flush();

            final var response = new Response();
            response.read(socket.getInputStream(), false);
            assertEquals(501, response.getStatusCode());

            // Writing fails once the server has closed the connection and reset it.
            for (var i = 0; i < 30; i++) {
                out.write(new byte[1024]);
                out.flush();
                Thread.sleep(10);
            }
        }
    }

    /**
     * A response with neither <code>Content-Length</code> nor chunked framing ends with the connection. When the
     * server drains the unread request body before it closes a TLS connection, its <code>close_notify</code> ends
     * the response, so the client does not wait for the drain to end (#3857).
     */
    @ParameterizedTest
    @ValueSource(strings = {"TLSv1.2", "TLSv1.3"})
    void closeDelimitedResponseOverTlsEndsBeforeInputIsDrained(String protocol) throws Exception {
        try (final var socket = (SSLSocket) trustingSocketFactory().createSocket("localhost", PORT)) {
            socket.setEnabledProtocols(new String[]{protocol});
            socket.setSoTimeout(3000);
            final var out = socket.getOutputStream();
            out.write("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: 500000\r\n\r\n".getBytes(US_ASCII));
            out.write(new byte[64 * 1024]);
            out.flush();

            final var start = System.nanoTime();
            final var response = new String(socket.getInputStream().readAllBytes(), US_ASCII);
            final var elapsedMillis = NANOSECONDS.toMillis(System.nanoTime() - start);

            assertTrue(response.startsWith("HTTP/1.1 200 "), response);
            assertTrue(response.endsWith("\r\n\r\nhello"), response);
            assertTrue(elapsedMillis < DRAIN_TIME_LIMIT_MILLIS / 2, "took %d ms".formatted(elapsedMillis));
        }
    }

    /**
     * RFC 9112, section 6.3: the client ends a response to HEAD after its header fields, whatever they announce.
     * Anything sent after them is read as the start of the next response on the connection.
     */
    @Nested
    class HeadRequest {

        private static final int TIMEOUT_MILLIS = 5000;

        private final Router gateway = new TestRouter();

        @AfterEach
        void stopGateway() {
            gateway.stop();
        }

        @Test
        void bodySetInTheFlowIsNotSent() throws Exception {
            final var port = freePort();
            gateway.add(responding(port, "*", exc -> Response.ok("hello").build()));
            gateway.start();

            try (final var client = new Socket("localhost", port)) {
                client.setSoTimeout(TIMEOUT_MILLIS);
                final var in = new BufferedInputStream(client.getInputStream());

                // The length a GET gets
                assertEquals(5, sendHead(client, in).getHeader().getContentLength());
                assertNextResponseStartsWithStatusLine(client, in);
            }
        }

        /**
         * Plugins such as json2Soap send a request on as POST, but the client still sent HEAD.
         */
        @Test
        void methodChangedByTheFlowStillGetsNoBody() throws Exception {
            final var port = freePort();
            gateway.add(responding(port, "*", exc -> {
                exc.getRequest().setMethod("POST");
                return Response.ok("hello").build();
            }));
            gateway.start();

            try (final var client = new Socket("localhost", port)) {
                client.setSoTimeout(TIMEOUT_MILLIS);
                final var in = new BufferedInputStream(client.getInputStream());

                assertEquals(200, sendHead(client, in).getStatusCode());
                assertNextResponseStartsWithStatusLine(client, in);
            }
        }

        @Test
        void chunkedResponseFromBackendGetsNoLastChunk() throws Exception {
            try (final var backend = new ServerSocket(0);
                 final var executor = Executors.newSingleThreadExecutor()) {
                backend.setSoTimeout(TIMEOUT_MILLIS);
                final var backendTask = executor.submit(() -> {
                    try (final var peer = backend.accept()) {
                        new Request().read(peer.getInputStream(), true);
                        peer.getOutputStream().write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n".getBytes(US_ASCII));
                        peer.getOutputStream().flush();
                    }
                    return null;
                });
                final var port = freePort();
                gateway.add(new ServiceProxy(new ServiceProxyKey("*", "HEAD", ".*", port), "localhost", backend.getLocalPort()));
                gateway.add(responding(port, "GET", exc -> Response.ok("hello").build()));
                gateway.start();

                try (final var client = new Socket("localhost", port)) {
                    client.setSoTimeout(TIMEOUT_MILLIS);
                    final var in = new BufferedInputStream(client.getInputStream());

                    assertEquals(200, sendHead(client, in).getStatusCode());
                    backendTask.get(TIMEOUT_MILLIS, MILLISECONDS);
                    assertNextResponseStartsWithStatusLine(client, in);
                }
            }
        }

        private static ServiceProxy responding(final int port, final String method, final Function<Exchange, Response> response) {
            final var proxy = new ServiceProxy(new ServiceProxyKey("*", method, ".*", port), "", -1);
            proxy.getFlow().add(new AbstractInterceptor() {
                @Override
                public Outcome handleRequest(Exchange exc) {
                    exc.setResponse(response.apply(exc));
                    return RETURN;
                }
            });
            return proxy;
        }

        private static Response sendHead(final Socket client, final InputStream in) throws Exception {
            client.getOutputStream().write("HEAD / HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(US_ASCII));
            final var response = new Response();
            response.read(in, false);
            return response;
        }

        /**
         * Sends a GET on the same connection and reads the first line of its response as is, because
         * <code>Response.read()</code> skips bytes in front of the status line.
         */
        private static void assertNextResponseStartsWithStatusLine(final Socket client, final InputStream in) throws Exception {
            client.getOutputStream().write("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(US_ASCII));
            final var line = new ByteArrayOutputStream();
            for (var b = in.read(); b != '\n' && b != -1; b = in.read())
                line.write(b);
            final var statusLine = line.toString(US_ASCII);
            assertTrue(statusLine.startsWith("HTTP/1.1 200 "), statusLine);
        }
    }

    /**
     * RFC 9112, section 3.2: a request without <code>Host</code> in HTTP/1.1, with several <code>Host</code> lines or
     * with an invalid one is answered with 400.
     */
    @Nested
    class Host {

        private static final int TIMEOUT_MILLIS = 5000;

        private final Router gateway = new TestRouter();

        @AfterEach
        void stopGateway() {
            gateway.stop();
        }

        @ParameterizedTest
        @ValueSource(strings = {
                "GET / HTTP/1.1\r\n\r\n",
                "GET / HTTP/1.1\r\nHost: a.example\r\nHost: b.example\r\n\r\n",
                "GET / HTTP/1.1\r\nHost: user@a.example\r\n\r\n",
                "GET / HTTP/1.0\r\nHost: a.example:x\r\n\r\n"})
        void rejected(String request) throws Exception {
            final var response = send(request);
            assertTrue(response.startsWith("HTTP/1.1 400 "), response);
            assertTrue(response.contains("invalid-host"), response);
        }

        @ParameterizedTest
        @ValueSource(strings = {
                "GET / HTTP/1.0\r\n\r\n",
                "GET / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n",
                "GET / HTTP/1.1\r\nHost: [::1]:80\r\nConnection: close\r\n\r\n",
                "GET / HTTP/1.1\r\nHost: \r\nConnection: close\r\n\r\n"})
        void accepted(String request) throws Exception {
            assertTrue(send(request).startsWith("HTTP/1.1 200 "));
        }

        private String send(String request) throws Exception {
            final var port = freePort();
            gateway.add(HeadRequest.responding(port, "*", exc -> Response.ok("hello").build()));
            gateway.start();

            try (final var client = new Socket("localhost", port)) {
                client.setSoTimeout(TIMEOUT_MILLIS);
                client.getOutputStream().write(request.getBytes(US_ASCII));
                return new String(client.getInputStream().readAllBytes(), US_ASCII);
            }
        }
    }

    /**
     * RFC 9110, section 7.6.1: the fields <code>Connection</code> names apply to the connection they arrived on, and
     * are removed before the message is forwarded. They are removed on arrival, so a client can only remove fields it
     * sent itself, never one Membrane adds, such as <code>X-Forwarded-For</code>.
     */
    @Nested
    class FieldsNamedInConnection {

        private static final int TIMEOUT_MILLIS = 5000;
        private static final int KEEP_ALIVE_PROBE_MILLIS = 500;

        private final Router gateway = new TestRouter();

        @AfterEach
        void stopGateway() {
            gateway.stop();
        }

        @ParameterizedTest
        @ValueSource(booleans = {true, false})
        void expectNamedInConnectionStillAppliesToTheClient(boolean readBody) throws Exception {
            final var port = freePort();
            final var proxy = new ServiceProxy(new ServiceProxyKey("*", "*", ".*", port), null, 0);
            proxy.getFlow().add(new AbstractInterceptor() {
                @Override
                public Outcome handleRequest(Exchange exc) {
                    final var request = exc.getRequest();
                    if (request.getHeader().is100ContinueExpected())
                        throw new IllegalStateException("Expect should have been removed before the flow");
                    exc.setResponse(Response.ok(readBody ? request.getBodyAsStringDecoded() : "early").build());
                    return RETURN;
                }
            });
            gateway.add(proxy);
            gateway.start();

            try (final var client = new Socket("localhost", port)) {
                client.setSoTimeout(TIMEOUT_MILLIS);
                final var in = new BufferedInputStream(client.getInputStream());
                final var out = client.getOutputStream();
                out.write("""
                        POST / HTTP/1.1\r
                        Host: localhost\r
                        Connection: Expect\r
                        Expect: 100-continue\r
                        Content-Length: 5\r
                        \r
                        """.getBytes(US_ASCII));
                if (readBody) {
                    assertEquals(100, Response.fromStream(in, true).getStatusCode());
                    out.write("hello".getBytes(US_ASCII));
                }
                final var response = Response.fromStream(in, true);
                assertEquals(200, response.getStatusCode());
                assertEquals(readBody ? "hello" : "early", response.getBodyAsStringDecoded());
                assertEquals(!readBody, response.getHeader().isConnectionClose());
            }
        }

        /**
         * The client's options are for its own connection. Forwarding them would let a proxy behind Membrane remove
         * the fields they name, among them <code>X-Forwarded-For</code>, which Membrane adds.
         */
        @Test
        void clientOptionsAreNotForwardedButStillApplyToTheClientConnection() throws Exception {
            final var forwarded = forward("""
                    GET / HTTP/1.1\r
                    Host: localhost\r
                    Connection: close, X-Forwarded-For\r
                    Keep-Alive: timeout=5\r
                    TE: trailers\r
                    \r
                    """, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");

            final var header = forwarded.request().getHeader();
            assertNull(header.getFirstValue(CONNECTION));
            assertNull(header.getFirstValue(KEEP_ALIVE));
            assertNull(header.getFirstValue("TE"));
            assertNotNull(header.getFirstValue("X-Forwarded-For"));
            assertTrue(forwarded.clientConnectionClosed());
        }

        /**
         * <code>Proxy-Connection</code> is read like <code>Connection</code>, with the options of every field line.
         */
        @Test
        void proxyConnectionOptionsOfEveryLineApply() throws Exception {
            final var forwarded = forward("""
                    GET / HTTP/1.1\r
                    Host: localhost\r
                    Proxy-Connection: keep-alive\r
                    Proxy-Connection: close, X-Hop\r
                    X-Hop: 1\r
                    \r
                    """, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");

            assertNull(forwarded.request().getHeader().getFirstValue("X-Hop"));
            assertTrue(forwarded.clientConnectionClosed());
        }

        @Test
        void backendOptionsAreNotForwarded() throws Exception {
            final var forwarded = forward("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n", """
                    HTTP/1.1 200 OK\r
                    Connection: keep-alive, X-Secret\r
                    Keep-Alive: timeout=5\r
                    Content-Length: 0\r
                    \r
                    """);

            final var header = forwarded.response().getHeader();
            assertNull(header.getFirstValue(CONNECTION));
            assertNull(header.getFirstValue(KEEP_ALIVE));
            assertFalse(forwarded.clientConnectionClosed());
        }

        @Test
        void clientConnectionStaysOpenWithoutClose() throws Exception {
            assertFalse(forward("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n", "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
                    .clientConnectionClosed());
        }

        @Test
        void requestFieldsAreNotForwardedButForwardingFieldsAre() throws Exception {
            final var forwarded = forward("""
                    GET / HTTP/1.1\r
                    Host: localhost\r
                    Connection: X-Hop, X-Forwarded-For\r
                    X-Hop: for this connection only\r
                    X-Forwarded-For: 192.0.2.1\r
                    \r
                    """, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");

            final var header = forwarded.request().getHeader();
            assertNull(header.getFirstValue("X-Hop"));
            // Kept although named in Connection, with Membrane's own entry appended
            final var xForwardedFor = header.getFirstValue("X-Forwarded-For");
            assertNotNull(xForwardedFor);
            assertTrue(xForwardedFor.startsWith("192.0.2.1, "), xForwardedFor);
            assertTrue(xForwardedFor.length() > "192.0.2.1, ".length(), xForwardedFor);
        }

        @Test
        void responseFieldsAreNotForwarded() throws Exception {
            final var forwarded = forward("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n", """
                    HTTP/1.1 200 OK\r
                    Connection: X-Secret\r
                    X-Secret: for this connection only\r
                    X-Kept: 1\r
                    Content-Length: 0\r
                    \r
                    """);

            final var header = forwarded.response().getHeader();
            assertNull(header.getFirstValue("X-Secret"));
            assertEquals("1", header.getFirstValue("X-Kept"));
        }

        /**
         * RFC 9110, section 7.6.1 applies to the trailer of a chunked body as well. The fixed hop-by-hop fields are
         * removed from it, as from the header.
         */
        @Test
        void requestTrailerFieldsAreNotForwarded() throws Exception {
            final var forwarded = forward("""
                    POST / HTTP/1.1\r
                    Host: localhost\r
                    Connection: X-Hop\r
                    Transfer-Encoding: chunked\r
                    \r
                    5\r
                    hello\r
                    0\r
                    X-Hop: for this connection only\r
                    Keep-Alive: timeout=5\r
                    X-Kept: 1\r
                    \r
                    """, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");

            final var trailer = forwarded.request().getBody().getTrailer();
            assertNull(trailer.getFirstValue("X-Hop"));
            assertNull(trailer.getFirstValue(KEEP_ALIVE));
            assertEquals("1", trailer.getFirstValue("X-Kept"));
        }

        /**
         * RFC 9110, section 7.8: a 101 lists <code>upgrade</code> in <code>Connection</code>, even when the client
         * asked to close the connection afterwards, or the client fails the upgrade (RFC 6455, section 4.1).
         */
        @Test
        void acceptedUpgradeKeepsUpgradeOptionWhenClientAsksToClose() throws Exception {
            final var forwarded = forward("""
                    GET / HTTP/1.1\r
                    Host: localhost\r
                    Connection: close, Upgrade\r
                    Upgrade: websocket\r
                    \r
                    """, """
                    HTTP/1.1 101 Switching Protocols\r
                    Connection: Upgrade\r
                    Upgrade: websocket\r
                    \r
                    """, new WebSocketInterceptor());

            assertEquals(101, forwarded.response().getStatusCode());
            assertEquals(UPGRADE, forwarded.response().getHeader().getFirstValue(CONNECTION));
            assertEquals("websocket", forwarded.response().getHeader().getUpgradeProtocol());
        }

        /**
         * RFC 9110, section 15.5.22: a 426 lists the acceptable protocols in <code>Upgrade</code>. A plain request gets
         * the protocols from the backend's list that the API accepts for an upgrade, and <code>upgrade</code> in
         * <code>Connection</code> (section 7.8).
         */
        @ParameterizedTest
        @MethodSource("upgradeRequiredWithPlugin")
        void upgradeRequiredKeepsProtocolsTheApiAccepts(final String offered, final Interceptor plugin, final String kept) throws Exception {
            final var forwarded = forward("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n", upgradeRequired(offered), plugin);

            final var header = forwarded.response().getHeader();
            assertEquals(426, forwarded.response().getStatusCode());
            assertEquals(kept, header.getFirstValue(UPGRADE));
            assertEquals(UPGRADE, header.getFirstValue(CONNECTION));
            assertFalse(forwarded.clientConnectionClosed());
        }

        static Stream<Arguments> upgradeRequiredWithPlugin() {
            return Stream.of(
                    Arguments.of("websocket", new WebSocketInterceptor(), "websocket"),
                    Arguments.of("h2c, WebSocket", new WebSocketInterceptor(), "WebSocket"),
                    Arguments.of("websocket/13, websocket", new WebSocketInterceptor(), "websocket"),
                    Arguments.of("tcp/1, tcp", new TCPInterceptor(), "tcp"),
                    Arguments.of("tcp, websocket", new TCPInterceptor(), "tcp"));
        }

        /**
         * <code>Upgrade</code> is hop-by-hop (RFC 9110, section 7.8): a protocol the API would refuse on the client
         * connection is not offered to the client.
         */
        @Test
        void upgradeRequiredDropsProtocolsTheApiRefuses() throws Exception {
            final var forwarded = forward("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n", upgradeRequired("websocket, tcp"));

            final var header = forwarded.response().getHeader();
            assertEquals(426, forwarded.response().getStatusCode());
            assertNull(header.getFirstValue(UPGRADE));
            assertNull(header.getFirstValue(CONNECTION));
        }

        /**
         * A request for <code>websocket/13</code> is denied with 403, so the client is not offered it either.
         */
        @Test
        void upgradeRequiredDropsProtocolsWithVersion() throws Exception {
            final var forwarded = forward("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n", upgradeRequired("websocket/13"),
                    new WebSocketInterceptor());

            final var header = forwarded.response().getHeader();
            assertEquals(426, forwarded.response().getStatusCode());
            assertNull(header.getFirstValue(UPGRADE));
            assertNull(header.getFirstValue(CONNECTION));
        }

        @Test
        void upgradeRequiredKeepsUpgradeOptionWhenClientAsksToClose() throws Exception {
            final var forwarded = forward("GET / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n",
                    upgradeRequired("websocket"), new WebSocketInterceptor());

            final var header = forwarded.response().getHeader();
            assertEquals("websocket", header.getFirstValue(UPGRADE));
            assertEquals("%s, %s".formatted(UPGRADE, CLOSE), header.getFirstValue(CONNECTION));
            assertTrue(forwarded.clientConnectionClosed());
        }

        private static String upgradeRequired(final String protocols) {
            return """
                    HTTP/1.1 426 Upgrade Required\r
                    Connection: Upgrade\r
                    Upgrade: %s\r
                    Content-Length: 0\r
                    \r
                    """.formatted(protocols);
        }

        @Test
        void responseTrailerFieldsAreNotForwarded() throws Exception {
            final var forwarded = forward("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n", """
                    HTTP/1.1 200 OK\r
                    Connection: X-Secret\r
                    Transfer-Encoding: chunked\r
                    \r
                    5\r
                    hello\r
                    0\r
                    X-Secret: for this connection only\r
                    Keep-Alive: timeout=5\r
                    X-Kept: 1\r
                    \r
                    """);

            final var trailer = forwarded.response().getBody().getTrailer();
            assertNull(trailer.getFirstValue("X-Secret"));
            assertNull(trailer.getFirstValue(KEEP_ALIVE));
            assertEquals("1", trailer.getFirstValue("X-Kept"));
        }

        /**
         * Sends the request through the gateway to a backend that answers with the given response.
         *
         * @return the request as the backend received it and the response as the client received it
         */
        private Forwarded forward(final String request, final String backendResponse, final Interceptor... flow) throws Exception {
            try (final var backend = new ServerSocket(0);
                 final var executor = Executors.newSingleThreadExecutor()) {
                backend.setSoTimeout(TIMEOUT_MILLIS);
                final var backendTask = executor.submit(() -> {
                    try (final var peer = backend.accept()) {
                        final var received = new Request();
                        received.read(peer.getInputStream(), true);
                        received.readBody();
                        peer.getOutputStream().write(backendResponse.getBytes(US_ASCII));
                        peer.getOutputStream().flush();
                        return received;
                    }
                });
                final var port = freePort();
                final var proxy = new ServiceProxy(new ServiceProxyKey("*", "*", ".*", port), "localhost", backend.getLocalPort());
                proxy.getFlow().addAll(List.of(flow));
                gateway.add(proxy);
                gateway.start();

                try (final var client = new Socket("localhost", port)) {
                    client.setSoTimeout(TIMEOUT_MILLIS);
                    client.getOutputStream().write(request.getBytes(US_ASCII));
                    final var in = new BufferedInputStream(client.getInputStream());
                    final var response = new Response();
                    response.read(in, true);
                    response.readBody();
                    return new Forwarded(backendTask.get(TIMEOUT_MILLIS, MILLISECONDS), response, isClosed(client, in));
                }
            }
        }

        /**
         * Whether Membrane closed the client connection after the response. A connection kept alive sends nothing
         * more, so the read times out. Any byte after the response fails the test: it would be read as the start of
         * the next response.
         */
        private static boolean isClosed(final Socket client, final InputStream in) throws Exception {
            client.setSoTimeout(KEEP_ALIVE_PROBE_MILLIS);
            final int b;
            try {
                b = in.read();
            } catch (SocketTimeoutException e) {
                return false;
            }
            if (b != -1)
                fail("Unexpected byte 0x%02x after the response.".formatted(b));
            return true;
        }

        private record Forwarded(Request request, Response response, boolean clientConnectionClosed) {}
    }

    /**
     * Whether the backend connection is reused depends on the backend's options only. They are read when the
     * response arrives: before its body is complete, the response's <code>Connection</code> is replaced with the
     * options for the client connection, and <code>Proxy-Connection</code> is removed.
     */
    @Nested
    class BackendConnectionReuse {

        private static final int TIMEOUT_MILLIS = 5000;
        private static final String REQUEST = "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n";

        private final Router gateway = new TestRouter();

        @AfterEach
        void stopGateway() {
            gateway.stop();
        }

        @ParameterizedTest
        @ValueSource(strings = {"hello", ""})
        void clientCloseKeepsTheBackendConnection(final String body) throws Exception {
            try (final var backend = new RecordingBackend(response("", body))) {
                final var port = startGatewayTo(backend);

                final var closingRequest = "GET / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n";
                assertEquals(body, sendOnNewConnectionThatIsClosed(port, closingRequest));
                assertEquals(body, sendOnNewConnectionThatIsClosed(port, closingRequest));

                assertEquals(List.of(1, 1), backend.getConnectionNumbers());
            }
        }

        /**
         * The client connection is closed as well.
         */
        @ParameterizedTest
        @ValueSource(strings = {"hello", ""})
        void backendCloseClosesTheBackendConnection(final String body) throws Exception {
            try (final var backend = new RecordingBackend(response("Connection: close\r\n", body))) {
                final var port = startGatewayTo(backend);

                assertEquals(body, sendOnNewConnectionThatIsClosed(port, REQUEST));
                assertEquals(body, sendOnNewConnectionThatIsClosed(port, REQUEST));

                assertEquals(List.of(1, 2), backend.getConnectionNumbers());
            }
        }

        /**
         * Also when the response has no <code>Connection</code>, or one that would keep the connection.
         */
        @ParameterizedTest
        @MethodSource("proxyConnectionCloseResponses")
        void backendProxyConnectionCloseClosesTheBackendConnection(final String fields, final String body) throws Exception {
            try (final var backend = new RecordingBackend(response(fields, body))) {
                final var port = startGatewayTo(backend);

                // One client connection, so the second request reaches the gateway after the first exchange is done
                try (final var client = new Socket("localhost", port)) {
                    client.setSoTimeout(TIMEOUT_MILLIS);
                    final var in = new BufferedInputStream(client.getInputStream());
                    assertEquals(body, send(client, in, REQUEST));
                    assertEquals(body, send(client, in, REQUEST));
                }

                assertEquals(List.of(1, 2), backend.getConnectionNumbers());
            }
        }

        static Stream<Arguments> proxyConnectionCloseResponses() {
            return Stream.of("Proxy-Connection: close\r\n", "Connection: keep-alive\r\nProxy-Connection: close\r\n")
                    .flatMap(fields -> Stream.of(Arguments.of(fields, "hello"), Arguments.of(fields, "")));
        }

        /**
         * A body is complete only after the response arrived. Without one, the response is a 204, whose body ends with
         * its header fields, so it is complete when the response arrives.
         */
        private static String response(final String fields, final String body) {
            if (body.isEmpty())
                return "HTTP/1.1 204 No Content\r\n%s\r\n".formatted(fields);
            return "HTTP/1.1 200 OK\r\n%sContent-Length: %d\r\n\r\n%s".formatted(fields, body.length(), body);
        }

        /**
         * Membrane sends its own <code>Connection</code> options to the backend, and the client connection depends on
         * the client's.
         */
        @ParameterizedTest
        @ValueSource(strings = {"hello", ""})
        void requestCloseSetInTheFlowClosesNoConnection(final String body) throws Exception {
            try (final var backend = new RecordingBackend(response("", body))) {
                final var port = startGatewayTo(backend, new AbstractInterceptor() {
                    @Override
                    public Outcome handleRequest(final Exchange exc) {
                        exc.getRequest().getHeader().setValue(CONNECTION, "close");
                        return Outcome.CONTINUE;
                    }
                });

                try (final var client = new Socket("localhost", port)) {
                    client.setSoTimeout(TIMEOUT_MILLIS);
                    final var in = new BufferedInputStream(client.getInputStream());
                    assertEquals(body, send(client, in, REQUEST));
                    assertEquals(body, send(client, in, REQUEST));
                }

                assertEquals(List.of(1, 1), backend.getConnectionNumbers());
            }
        }

        /**
         * Whether the backend connection is reused was decided when the response arrived, before the flow.
         */
        @ParameterizedTest
        @ValueSource(strings = {"hello", ""})
        void responseCloseSetInTheFlowClosesOnlyTheClientConnection(final String body) throws Exception {
            try (final var backend = new RecordingBackend(response("", body))) {
                final var port = startGatewayTo(backend, new AbstractInterceptor() {
                    @Override
                    public Outcome handleResponse(final Exchange exc) {
                        exc.getResponse().getHeader().setValue(CONNECTION, "close");
                        return Outcome.CONTINUE;
                    }
                });

                for (var i = 0; i < 2; i++) {
                    try (final var client = new Socket("localhost", port)) {
                        client.setSoTimeout(TIMEOUT_MILLIS);
                        client.getOutputStream().write(REQUEST.getBytes(US_ASCII));
                        final var in = new BufferedInputStream(client.getInputStream());
                        final var response = new Response();
                        response.read(in, true);
                        assertEquals(body, response.getBodyAsStringDecoded());
                        assertEquals(List.of("close"), response.getHeader().getSingleValues(CONNECTION).toList());
                        assertEquals(-1, in.read(), "the gateway closes the client connection");
                    }
                }

                assertEquals(List.of(1, 1), backend.getConnectionNumbers());
            }
        }

        private int startGatewayTo(final RecordingBackend backend, final AbstractInterceptor... flow) throws Exception {
            final var port = freePort();
            final var proxy = new ServiceProxy(new ServiceProxyKey("*", "*", ".*", port), "localhost", backend.getPort());
            proxy.getFlow().addAll(List.of(flow));
            gateway.add(proxy);
            gateway.start();
            return port;
        }

        /**
         * Waits until the gateway closes the client connection, so the exchange is done before the next request.
         *
         * @return the response body
         */
        private static String sendOnNewConnectionThatIsClosed(final int port, final String request) throws Exception {
            try (final var client = new Socket("localhost", port)) {
                client.setSoTimeout(TIMEOUT_MILLIS);
                final var in = new BufferedInputStream(client.getInputStream());
                final var body = send(client, in, request);
                assertEquals(-1, in.read(), "the gateway closes the client connection");
                return body;
            }
        }

        /**
         * @return the response body
         */
        private static String send(final Socket client, final InputStream in, final String request) throws Exception {
            client.getOutputStream().write(request.getBytes(US_ASCII));
            final var response = new Response();
            response.read(in, true);
            assertEquals(2, response.getStatusCode() / 100, "status %d".formatted(response.getStatusCode()));
            return response.getBodyAsStringDecoded();
        }
    }

    /**
     * RFC 6585, section 5: a request with more header fields than Membrane accepts gets 431.
     */
    @Nested
    class TooManyHeaderFields {

        private final Router gateway = new TestRouter();

        @AfterEach
        void stopGateway() {
            gateway.stop();
        }

        @Test
        void requestIsRejected() throws Exception {
            final var port = freePort();
            gateway.add(HeadRequest.responding(port, "*", exc -> Response.ok("hello").build()));
            gateway.start();

            final var request = new StringBuilder("GET / HTTP/1.1\r\nHost: localhost\r\n");
            for (var i = 0; i < MAX_HEADER_FIELDS; i++)
                request.append("X-%d: v\r\n".formatted(i));

            try (final var client = new Socket("localhost", port)) {
                client.setSoTimeout(5000);
                client.getOutputStream().write(request.append("\r\n").toString().getBytes(US_ASCII));
                final var response = new String(client.getInputStream().readAllBytes(), US_ASCII);
                assertTrue(response.startsWith("HTTP/1.1 431 "), response);
                assertTrue(response.contains("header-fields-too-large"), response);
            }
        }
    }

    /**
     * After an Error while the request body is read, the position in the stream is unknown. The client gets the
     * error response without waiting for the socket timeout, and the connection is closed.
     */
    @Nested
    class ErrorWhileReadingRequestBody {

        private final Router gateway = new TestRouter();

        @AfterEach
        void stopGateway() {
            gateway.stop();
        }

        @Test
        void clientGetsErrorResponseAndConnectionIsClosed() throws Exception {
            final var port = freePort();
            final var api = new ServiceProxy(new ServiceProxyKey(port), null, 0);
            api.getFlow().add(new AbstractInterceptor() {
                @Override
                public Outcome handleRequest(Exchange exc) {
                    final var body = exc.getRequest().getBody();
                    body.addObserver(failingOnFirstChunk());
                    body.read();
                    return RETURN;
                }
            });
            gateway.add(api);
            gateway.start();

            final var body = new byte[100_000]; // more than is read at once
            try (final var client = new Socket("localhost", port)) {
                client.setSoTimeout(5000);
                final var out = client.getOutputStream();
                out.write("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: %d\r\n\r\n".formatted(body.length).getBytes(US_ASCII));
                out.write(body);
                out.flush();

                final var response = new String(client.getInputStream().readAllBytes(), US_ASCII);
                assertTrue(response.startsWith("HTTP/1.1 500 "), response);
                assertTrue(response.contains("Connection: close"), response);
            }
        }

        private static AbstractMessageObserver failingOnFirstChunk() {
            return new AbstractMessageObserver() {
                private boolean failed;

                @Override
                public void bodyChunk(Chunk chunk) {
                    if (failed)
                        return;
                    failed = true;
                    throw new Error("boom");
                }
            };
        }
    }

    private static TestAppender startCapture() {
        final var appender = new TestAppender("tlsHandshake");
        appender.start();
        ((Logger) LogManager.getRootLogger()).addAppender(appender);
        return appender;
    }

    private static void stopCapture(TestAppender appender) {
        ((Logger) LogManager.getRootLogger()).removeAppender(appender);
        appender.stop();
    }

    private static SSLSocketFactory trustingSocketFactory() throws Exception {
        final var trustStore = java.security.KeyStore.getInstance("PKCS12");
        try (final var in = HttpServerHandlerTest.class.getResourceAsStream("/alias-truststore.p12")) {
            trustStore.load(in, "secret".toCharArray());
        }
        final var tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);
        final var context = SSLContext.getInstance("TLS");
        context.init(null, tmf.getTrustManagers(), null);
        return context.getSocketFactory();
    }

    private static void sendClientHelloAndHangUp() throws Exception {
        final var engine = SSLContext.getDefault().createSSLEngine("localhost", PORT);
        engine.setUseClientMode(true);
        final var clientHello = ByteBuffer.allocate(engine.getSession().getPacketBufferSize());
        engine.wrap(ByteBuffer.allocate(0), clientHello);
        clientHello.flip();

        try (final var socket = new Socket("localhost", PORT)) {
            socket.getOutputStream().write(clientHello.array(), 0, clientHello.limit());
            // Half-close (FIN, not RST), then drain the server's flight until it closes the connection.
            socket.shutdownOutput();
            socket.getInputStream().readAllBytes();
        }
    }
}
