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

package com.predic8.membrane.core.transport.http.client.protocol;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.MalformedHeaderException;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.http.TooManyHeaderFieldsException;
import com.predic8.membrane.core.transport.http.Connection;
import com.predic8.membrane.core.transport.http.ConnectionFactory.OutgoingConnectionType;
import com.predic8.membrane.core.transport.http.HostColonPort;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.transport.http.client.ProxyConfiguration;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.*;
import java.io.*;
import java.security.KeyStore;
import java.util.concurrent.FutureTask;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;

import static com.predic8.membrane.core.exchange.Exchange.ALLOW_WEBSOCKET;
import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.Request.*;
import static com.predic8.membrane.core.http.Response.continue100;
import static com.predic8.membrane.core.transport.http.client.protocol.AbstractProtocolHandler.UPGRADED_PROTOCOL;
import static com.predic8.membrane.core.util.HttpUtil.MAX_LINE_LENGTH;
import static java.lang.Boolean.TRUE;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class Http1ProtocolHandlerTest {

    Http1ProtocolHandler handler;

    @BeforeEach
    void setUp() {
        handler = new Http1ProtocolHandler(new HttpClientConfiguration(), null);
    }

    @Nested
    class UpgradeResponse {

        /**
         * <code>Connection</code> is a list of tokens (RFC 9110 7.6.1); "Upgrade" need not come first.
         */
        @ParameterizedTest
        @ValueSource(strings = {"Upgrade", "upgrade", "keep-alive, Upgrade", "Upgrade, keep-alive"})
        void webSocketUpgradeIsRecognized(String connection) throws Exception {
            final var exc = webSocketUpgrade();
            exc.setResponse(switchingProtocols(connection, "websocket"));

            handler.checkUpgradeResponse(exc);

            assertEquals("websocket", exc.getProperty(UPGRADED_PROTOCOL, String.class));
        }

        @Test
        void webSocketUpgradeNotAllowed() throws Exception {
            final var exc = get("/ws").buildExchange();
            exc.setResponse(switchingProtocols("keep-alive, Upgrade", "websocket"));

            handler.checkUpgradeResponse(exc);

            assertNull(exc.getProperty(UPGRADED_PROTOCOL));
        }

        @Test
        void connectionWithoutUpgradeToken() throws Exception {
            final var exc = get("/ws").buildExchange();
            exc.setProperty(ALLOW_WEBSOCKET, TRUE);
            exc.setResponse(switchingProtocols("keep-alive", "websocket"));

            handler.checkUpgradeResponse(exc);

            assertNull(exc.getProperty(UPGRADED_PROTOCOL));
        }

        /**
         * A server may only switch to a protocol the client asked for (RFC 9110 §7.8). What follows a 101 is not
         * HTTP, so the connection cannot be used for the next request.
         */
        @ParameterizedTest
        @ValueSource(strings = {
                "HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\nHTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n",
                "HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: tcp\r\n\r\n",
                "HTTP/1.1 101 Switching Protocols\r\n\r\n"})
        void switchNotAskedForIsRejected(String response) throws Exception {
            final var ct = getConnectionType(getInputStreamFor(response), new CollectingOutputStream());
            final var exc = get("/foo").buildExchange();
            exc.setTargetConnection(ct.con());

            assertThrows(MalformedHeaderException.class, () -> handler.handle(exc, ct, new HostColonPort("localhost", 8080)));

            verify(ct.con()).close();
            assertNull(exc.getTargetConnection(), "a closed connection must not be reused");
            assertNull(exc.getProperty(UPGRADED_PROTOCOL));
        }

        @Test
        void switchToAnotherProtocolThanAllowedIsRejected() throws Exception {
            final var ct = getConnectionType(getInputStreamFor("HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: tcp\r\n\r\n"), new CollectingOutputStream());
            final var exc = webSocketUpgrade();
            exc.setTargetConnection(ct.con());

            assertThrows(MalformedHeaderException.class, () -> handler.handle(exc, ct, new HostColonPort("localhost", 8080)));

            verify(ct.con()).close();
            assertNull(exc.getProperty(UPGRADED_PROTOCOL));
        }

        /**
         * A plugin after the one that allowed the upgrade may remove it from the request: the flag alone does not
         * accept the backend's switch.
         */
        @Test
        void switchAllowedButNotAskedForIsRejected() throws Exception {
            final var ct = getConnectionType(getInputStreamFor("HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n"), new CollectingOutputStream());
            final var exc = get("/ws").buildExchange();
            exc.setProperty(ALLOW_WEBSOCKET, TRUE);
            exc.setTargetConnection(ct.con());

            assertThrows(MalformedHeaderException.class, () -> handler.handle(exc, ct, new HostColonPort("localhost", 8080)));

            verify(ct.con()).close();
            assertNull(exc.getTargetConnection());
            assertNull(exc.getProperty(UPGRADED_PROTOCOL));
        }

        @Test
        void allowedSwitchKeepsConnection() throws Exception {
            final var ct = getConnectionType(getInputStreamFor("HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n"), new CollectingOutputStream());
            final var exc = webSocketUpgrade();
            exc.setTargetConnection(ct.con());

            handler.handle(exc, ct, new HostColonPort("localhost", 8080));

            verify(ct.con(), never()).close();
            assertSame(ct.con(), exc.getTargetConnection());
            assertEquals("websocket", exc.getProperty(UPGRADED_PROTOCOL, String.class));
        }

        private static Exchange webSocketUpgrade() throws Exception {
            final var exc = get("/ws").header(CONNECTION, UPGRADE).header(UPGRADE, "websocket").buildExchange();
            exc.setProperty(ALLOW_WEBSOCKET, TRUE);
            return exc;
        }

        private static Response switchingProtocols(String connection, String upgrade) {
            final var res = new Response();
            res.setStatusCode(101);
            res.getHeader().add(CONNECTION, connection);
            res.getHeader().add(UPGRADE, upgrade);
            return res;
        }
    }

    @Nested
    class continueRequests {

        @Test
        void connectRequest() throws Exception {
            Exchange exc = connect("/foo").buildExchange();
            handler.handle(exc, getConnectionType(getInputStreamFor(""), new CollectingOutputStream()),
                    new HostColonPort("localhost", 8080));

            Response res = exc.getResponse();
            assertEquals(200, res.getStatusCode());
            assertEquals(METHOD_CONNECT, exc.getProperty(UPGRADED_PROTOCOL, String.class));
        }

        @ParameterizedTest
        @ValueSource(strings = {
                "",
                "HTTP/1.1 103 Early Hints\r\n\r\n",
                "HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 103 Early Hints\r\n\r\n"
        })
        void connectThroughProxyAccepted(String interim) throws Exception {
            OutgoingConnectionType ct = getConnectionType(
                    getInputStreamFor(interim + "HTTP/1.1 200 Connection established\r\n\r\nX"), new CollectingOutputStream());
            Exchange exc = sendConnectThroughProxy(ct);

            assertEquals(200, exc.getResponse().getStatusCode());
            assertEquals(METHOD_CONNECT, exc.getProperty(UPGRADED_PROTOCOL, String.class));
            // The connection is handed over to the stream pump, so it must stay open.
            verify(ct.con(), never()).close();
            assertEquals('X', ct.con().in.read());
        }

        /**
         * A proxy refusing the tunnel must not be reported to the client as a working tunnel. As no
         * tunnel is set up, nothing downstream owns the connection to the proxy - it has to be closed here. Only a 2xx
         * sets up a tunnel (RFC 9110, section 9.3.6): a 1xx, such as a 101 the proxy was not asked for, does not.
         */
        @ParameterizedTest
        @ValueSource(strings = {
                "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n",
                "HTTP/1.1 103 Early Hints\r\n\r\nHTTP/1.1 403 Forbidden\r\n\r\n",
                "HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n",
                "HTTP/1.1 100 Continue\r\n\r\n",
        })
        void connectThroughProxyRejected(String response) throws Exception {
            final var ct = getConnectionType(getInputStreamFor(response), new CollectingOutputStream());
            final var exc = sendConnectThroughProxy(ct);

            assertEquals(502, exc.getResponse().getStatusCode());
            assertNull(exc.getProperty(UPGRADED_PROTOCOL, String.class), "no tunnel was established");
            verify(ct.con()).close();
        }

        /**
         * The proxy gets Membrane's own <code>Connection</code> options, not the client's. Otherwise it would remove
         * the fields the client named, which may have been added by Membrane.
         */
        @Test
        void connectThroughProxySendsOwnConnectionOptions() throws Exception {
            final var wire = new CollectingOutputStream();
            final var ct = getConnectionType(
                    getInputStreamFor("HTTP/1.1 200 Connection established\r\n\r\n"), wire);

            sendConnectThroughProxy(ct, connect("/foo")
                    .header(CONNECTION, "X-Added")
                    .header("X-Added", "by Membrane")
                    .buildExchange());

            final var sent = new String(wire.toByteArray(), ISO_8859_1);
            assertFalse(sent.contains(CONNECTION + ":"), sent);
            assertTrue(sent.contains("X-Added: by Membrane"), sent);
        }

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void connectDeadlineSurvivesInterimResponses(boolean keepSending) throws Exception {
            try (var listener = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress());
                 var client = new Socket(listener.getInetAddress(), listener.getLocalPort());
                 var proxy = listener.accept()) {
                client.setSoTimeout(2000); // Safety net if the handler fails to apply its deadline.
                var ct = getConnectionType(client.getInputStream(), new CollectingOutputStream());
                ct.con().socket = client;
                when(ct.con().getProxyConfiguration()).thenReturn(new ProxyConfiguration());
                var config = new HttpClientConfiguration();
                config.getConnection().setSoTimeout(150);
                var handler = new Http1ProtocolHandler(config, null);
                var exc = connect("/foo").buildExchange();
                var hints = "HTTP/1.1 103 Early Hints\r\n\r\n".getBytes(ISO_8859_1);
                proxy.getOutputStream().write(hints);
                var sender = Thread.startVirtualThread(() -> {
                    try {
                        for (int i = 0; keepSending && i < 50; i++) {
                            Thread.sleep(20);
                            proxy.getOutputStream().write(hints);
                        }
                    } catch (IOException | InterruptedException ignored) {
                        // Test finished.
                    }
                });
                try {
                    assertTimeout(java.time.Duration.ofMillis(800), () ->
                            assertThrows(SocketTimeoutException.class, () ->
                                    handler.handle(exc, ct, new HostColonPort("localhost", 8080))));
                    verify(ct.con()).close();
                    assertNull(exc.getProperty(UPGRADED_PROTOCOL));
                } finally {
                    sender.interrupt();
                    sender.join();
                }
            }
        }

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void tlsConnectDeadline(boolean successful) throws Exception {
            var factory = testTlsContext().getSocketFactory();
            try (var listener = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress());
                 var client = (SSLSocket) factory.createSocket(listener.getInetAddress(), listener.getLocalPort());
                 var wire = listener.accept();
                 var proxy = (SSLSocket) factory.createSocket(wire, "localhost", wire.getPort(), false)) {
                client.setSoTimeout(3000);
                proxy.setSoTimeout(3000);
                proxy.setUseClientMode(false);
                var handshake = new FutureTask<Void>(() -> {
                    proxy.startHandshake();
                    return null;
                });
                Thread.startVirtualThread(handshake);
                client.startHandshake();
                handshake.get();

                var ct = getConnectionType(client.getInputStream(), new CollectingOutputStream());
                ct.con().socket = client;
                ct.con().out = client.getOutputStream();
                when(ct.con().getProxyConfiguration()).thenReturn(new ProxyConfiguration());
                var config = new HttpClientConfiguration();
                config.getConnection().setSoTimeout(200);
                var handler = new Http1ProtocolHandler(config, null);
                var exc = connect("/foo").buildExchange();
                var target = new HostColonPort("localhost", 8080);
                proxy.getOutputStream().write("HTTP/1.1 103 Early Hints\r\n\r\n".getBytes(ISO_8859_1));
                if (successful) {
                    proxy.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".getBytes(ISO_8859_1));
                    handler.handle(exc, ct, target);
                    assertEquals(METHOD_CONNECT, exc.getProperty(UPGRADED_PROTOCOL));
                    Thread.sleep(400);
                    proxy.getOutputStream().write('X');
                    assertEquals('X', client.getInputStream().read());
                    assertEquals(3000, client.getSoTimeout());
                    return;
                }

                // Send only part of a 1024-byte TLS application record, with no long idle gap.
                var raw = wire.getOutputStream();
                raw.write(new byte[]{23, 3, 3, 4, 0});
                var sender = Thread.startVirtualThread(() -> {
                    try {
                        for (int i = 0; i < 60; i++) {
                            raw.write(0);
                            Thread.sleep(20);
                        }
                    } catch (IOException | InterruptedException ignored) {
                        // The deadline or test cleanup stopped the sender.
                    }
                });
                try {
                    assertTimeout(java.time.Duration.ofMillis(900), () ->
                            assertThrows(SocketTimeoutException.class, () -> handler.handle(exc, ct, target)));
                    verify(ct.con()).close();
                    assertTrue(client.isClosed());
                    assertNull(exc.getProperty(UPGRADED_PROTOCOL));
                } finally {
                    sender.interrupt();
                    sender.join();
                }
            }
        }

        private static SSLContext testTlsContext() throws Exception {
            var store = KeyStore.getInstance("JKS");
            var password = "secret".toCharArray();
            try (var in = Http1ProtocolHandlerTest.class.getResourceAsStream("/ssl-rsa.keystore")) {
                store.load(in, password);
            }
            var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(store, password);
            var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(store);
            var context = SSLContext.getInstance("TLS");
            context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
            return context;
        }

        private static Exchange sendConnectThroughProxy(OutgoingConnectionType ct) throws Exception {
            return sendConnectThroughProxy(ct, connect("/foo").buildExchange());
        }

        private static Exchange sendConnectThroughProxy(OutgoingConnectionType ct, Exchange exc) throws Exception {
            when(ct.con().getProxyConfiguration()).thenReturn(new ProxyConfiguration());

            new Http1ProtocolHandler(new HttpClientConfiguration(), null).handle(exc, ct, new HostColonPort("localhost", 8080));
            return exc;
        }
    }

    @Nested
    class complete100Continue {

        @Test
        void expectContinueHandshake() throws Exception {
            Exchange exc = post("/foo")
                    .header(EXPECT, "100-Continue")
                    .body("hello")
                    .buildExchange();

            // outbound stream that records everything the client writes
            CollectingOutputStream wire = new CollectingOutputStream();

            // make the first reader call return the interim 100‑Continue
            handler.responseReader = (e, ct) -> continue100().build();

            // Prepare to answer the 100-Continue
            handler.handle(exc, getConnectionType(
                    getInputStreamFor("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"), wire),
                    new HostColonPort("localhost", 8080));

            assertEquals(200, exc.getResponse().getStatusCode(), "Final 200 OK");

            // Check what the client has written
            String sent = new String(wire.toByteArray(), ISO_8859_1);
            assertTrue(sent.contains("POST /foo HTTP/1.1"), "request line must be written");
            assertTrue(sent.contains("Expect: 100-Continue"), "headers must be written");
            assertTrue(sent.contains("hello"), "body must be streamed after 100‑Continue");
        }

        /**
         * The 100 Continue that releases the body need not be the first interim response.
         */
        @Test
        void continueAfterOtherInterimResponse() throws Exception {
            String sent = sendExpectingContinue("""
                    HTTP/1.1 103 Early Hints\r
                    \r
                    HTTP/1.1 100 Continue\r
                    \r
                    HTTP/1.1 200 OK\r
                    Content-Length: 0\r
                    \r
                    """, true);
            assertEquals(1, countOf("hello", sent), sent);
        }

        /**
         * A 100 Continue may carry header fields; all of them must be consumed before the next response is read.
         */
        @Test
        void continueWithHeaderFields() throws Exception {
            String sent = sendExpectingContinue("""
                    HTTP/1.1 103 Early Hints\r
                    Link: </style.css>; rel=preload; as=style\r
                    \r
                    HTTP/1.1 100 Continue\r
                    Server: example\r
                    X-Trace: abc\r
                    \r
                    HTTP/1.1 200 OK\r
                    Content-Length: 0\r
                    \r
                    """, true);
            assertEquals(1, countOf("hello", sent), sent);
        }

        @Test
        void repeatedContinueSendsBodyOnce() throws Exception {
            String sent = sendExpectingContinue("""
                    HTTP/1.1 100 Continue\r
                    \r
                    HTTP/1.1 100 Continue\r
                    \r
                    HTTP/1.1 200 OK\r
                    Content-Length: 0\r
                    \r
                    """, true);
            assertEquals(1, countOf("hello", sent), sent);
        }

        /**
         * Without <code>Expect: 100-continue</code> the body went out with the request, so a 100 must
         * not send it a second time.
         */
        @Test
        void unsolicitedContinueDoesNotResendBody() throws Exception {
            String sent = sendExpectingContinue("""
                    HTTP/1.1 100 Continue\r
                    \r
                    HTTP/1.1 200 OK\r
                    Content-Length: 0\r
                    \r
                    """, false);
            assertEquals(1, countOf("hello", sent), sent);
        }

        private String sendExpectingContinue(String responses, boolean expectContinue) throws Exception {
            var builder = post("/foo").body("hello");
            if (expectContinue)
                builder.header(EXPECT, "100-continue");
            Exchange exc = builder.buildExchange();
            CollectingOutputStream wire = new CollectingOutputStream();
            handler.handle(exc, getConnectionType(getInputStreamFor(responses), wire), new HostColonPort("localhost", 8080));
            assertEquals(200, exc.getResponse().getStatusCode());
            return new String(wire.toByteArray(), ISO_8859_1);
        }

        private static int countOf(String needle, String haystack) {
            return haystack.split(needle, -1).length - 1;
        }
    }

    /**
     * An interim response is followed by the final one on the same connection. Taking it as the final
     * response would leave the real one unread for the next request on that connection.
     */
    @Test
    void interimResponseIsSkipped() throws Exception {
        Exchange exc = get("/foo").buildExchange();
        handler.handle(exc, getConnectionType(getInputStreamFor("""
                HTTP/1.1 103 Early Hints\r
                Link: </style.css>; rel=preload; as=style\r
                \r
                HTTP/1.1 102 Processing\r
                \r
                HTTP/1.1 200 OK\r
                Content-Length: 5\r
                \r
                hello"""), new CollectingOutputStream()), new HostColonPort("localhost", 8080));

        assertEquals(200, exc.getResponse().getStatusCode());
        assertEquals("hello", exc.getResponse().getBodyAsStringDecoded());
    }

    /**
     * A backend that announces content in a 205 may not send it, so the content is not read. The connection
     * is then out of sync and must be closed rather than pooled.
     */
    @Nested
    class ResetContent {

        @Test
        void announcedContentClosesConnection() throws Exception {
            OutgoingConnectionType ct = getConnectionType(getInputStreamFor("""
                    HTTP/1.1 205 Reset Content\r
                    Content-Length: 5\r
                    \r
                    """), new CollectingOutputStream());
            Exchange exc = handle205(ct);
            verify(ct.con()).close();
            assertNull(exc.getTargetConnection(), "a closed connection must not be released again");
        }

        /**
         * The response is complete when the connection is closed, so a failing close must not turn it into an
         * error, which the retry handler would act on.
         */
        @Test
        void failingCloseKeepsResponse() throws Exception {
            OutgoingConnectionType ct = getConnectionType(getInputStreamFor("""
                    HTTP/1.1 205 Reset Content\r
                    Content-Length: 5\r
                    \r
                    """), new CollectingOutputStream());
            doThrow(new IOException("close failed")).when(ct.con()).close();
            Exchange exc = handle205(ct);
            assertNull(exc.getTargetConnection());
        }

        @Test
        void zeroLengthKeepsConnection() throws Exception {
            OutgoingConnectionType ct = getConnectionType(getInputStreamFor("""
                    HTTP/1.1 205 Reset Content\r
                    Content-Length: 0\r
                    \r
                    """), new CollectingOutputStream());
            Exchange exc = handle205(ct);
            verify(ct.con(), never()).close();
            assertSame(ct.con(), exc.getTargetConnection());
        }

        private Exchange handle205(OutgoingConnectionType ct) throws Exception {
            Exchange exc = get("/foo").buildExchange();
            exc.setTargetConnection(ct.con());
            handler.handle(exc, ct, new HostColonPort("localhost", 8080));
            assertEquals(205, exc.getResponse().getStatusCode());
            return exc;
        }
    }

    /**
     * A response that is rejected while it is read leaves the rest of it on the connection, where it would be read as
     * the response to the next request. So the connection is closed, whether a retry or the next request on the same
     * client connection would use it otherwise.
     */
    @Nested
    class RejectedResponse {

        @ParameterizedTest
        @MethodSource("com.predic8.membrane.core.transport.http.client.protocol.Http1ProtocolHandlerTest#rejectedResponses")
        void closesConnection(String response) throws Exception {
            final var ct = getConnectionType(getInputStreamFor(response), new CollectingOutputStream());
            final var exc = get("/foo").buildExchange();
            exc.setTargetConnection(ct.con());

            assertThrows(Exception.class, () -> handler.handle(exc, ct, new HostColonPort("localhost", 8080)));

            verify(ct.con()).close();
            assertNull(exc.getTargetConnection(), "a closed connection must not be reused");
        }

        /**
         * A proxy response to CONNECT that is rejected while it is read sets up no tunnel, so nothing downstream owns
         * the connection to the proxy. A 2xx answer to CONNECT has no content, so only the header limits apply.
         */
        @ParameterizedTest
        @MethodSource("com.predic8.membrane.core.transport.http.client.protocol.Http1ProtocolHandlerTest#responsesOverHeaderLimits")
        void connectThroughProxyClosesConnection(String response) throws Exception {
            final var ct = getConnectionType(getInputStreamFor(response), new CollectingOutputStream());
            when(ct.con().getProxyConfiguration()).thenReturn(new ProxyConfiguration());
            final var exc = connect("/foo").buildExchange();
            exc.setTargetConnection(ct.con());

            assertThrows(Exception.class, () -> handler.handle(exc, ct, new HostColonPort("localhost", 8080)));

            verify(ct.con()).close();
            assertNull(exc.getTargetConnection());
            assertNull(exc.getProperty(UPGRADED_PROTOCOL, String.class), "no tunnel was established");
        }

        /**
         * The backend may still send the response after the read timed out.
         */
        @Test
        void readTimeoutClosesConnection() throws Exception {
            final var ct = getConnectionType(new InputStream() {
                @Override
                public int read() throws IOException {
                    throw new SocketTimeoutException("Read timed out");
                }
            }, new CollectingOutputStream());
            final var exc = get("/foo").buildExchange();
            exc.setTargetConnection(ct.con());

            assertThrows(SocketTimeoutException.class, () -> handler.handle(exc, ct, new HostColonPort("localhost", 8080)));

            verify(ct.con()).close();
            assertNull(exc.getTargetConnection());
        }

        /**
         * The rejection is what the retry handler and the client interceptor act on, so a failing close must not
         * replace it.
         */
        @Test
        void failingCloseKeepsRejection() throws Exception {
            final var ct = getConnectionType(getInputStreamFor(rejectedResponses().getFirst()), new CollectingOutputStream());
            doThrow(new IOException("close failed")).when(ct.con()).close();
            final var exc = get("/foo").buildExchange();
            exc.setTargetConnection(ct.con());

            assertThrows(TooManyHeaderFieldsException.class, () -> handler.handle(exc, ct, new HostColonPort("localhost", 8080)));

            assertNull(exc.getTargetConnection());
        }
    }

    static List<String> rejectedResponses() {
        final var responses = new ArrayList<>(responsesOverHeaderLimits());
        responses.add("HTTP/1.1 200 OK\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\nab");
        return List.copyOf(responses);
    }

    static List<String> responsesOverHeaderLimits() {
        final var fields = new StringBuilder();
        for (var i = 0; i <= MAX_HEADER_FIELDS; i++)
            fields.append("X-%d: v\r\n".formatted(i));
        return List.of(
                "HTTP/1.1 200 OK\r\n%sContent-Length: 0\r\n\r\n".formatted(fields),
                "HTTP/1.1 200 OK\r\nX-Long: %s\r\nContent-Length: 0\r\n\r\n".formatted("a".repeat(MAX_LINE_LENGTH)));
    }

    @Nested
    class RetryBodyRetention {

        private static final String RESPONSE = "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n";

        /**
         * With retries=1 the RetryHandler still performs a second attempt, so the request body has to
         * be retained for the replay.
         */
        @Test
        void bodyIsReplayedWhenOneRetryIsConfigured() throws Exception {
            Http1ProtocolHandler handler = handlerWithRetries(1);
            Exchange exc = streamedPostExchange("hello");

            assertTrue(sendOnFreshConnection(handler, exc).contains("hello"), "body on first attempt");
            assertTrue(sendOnFreshConnection(handler, exc).contains("hello"), "body on the retry");
        }

        @Test
        void bodyIsReplayedWithDefaultRetries() throws Exception {
            Http1ProtocolHandler handler = handlerWithRetries(2);
            Exchange exc = streamedPostExchange("hello");

            assertTrue(sendOnFreshConnection(handler, exc).contains("hello"), "body on first attempt");
            assertTrue(sendOnFreshConnection(handler, exc).contains("hello"), "body on the retry");
        }

        private static Http1ProtocolHandler handlerWithRetries(int retries) {
            HttpClientConfiguration configuration = new HttpClientConfiguration();
            configuration.getRetryHandler().setRetries(retries);
            return new Http1ProtocolHandler(configuration, null);
        }

        /**
         * A body that is still unread and backed by a stream - the case where the retainBody flag decides
         * whether the body survives the first write.
         */
        private static Exchange streamedPostExchange(String body) throws Exception {
            byte[] payload = body.getBytes(ISO_8859_1);
            return post("/foo").body(payload.length, new ByteArrayInputStream(payload)).buildExchange();
        }

        /**
         * Runs one attempt against a fresh connection and returns everything written to the wire.
         */
        private static String sendOnFreshConnection(Http1ProtocolHandler handler, Exchange exc) throws Exception {
            CollectingOutputStream wire = new CollectingOutputStream();
            handler.handle(exc, getConnectionType(getInputStreamFor(RESPONSE), wire), new HostColonPort("localhost", 8080));
            return new String(wire.toByteArray(), ISO_8859_1);
        }
    }

    @Nested
    class KeepAliveTimeout {

        @Test
        void timeoutFromBackendIsApplied() throws Exception {
            assertEquals(5_000, timeoutAfterResponseWith("timeout=5"));
        }

        @Test
        void timeoutIsCappedAtOneHour() throws Exception {
            assertEquals(3_600_000, timeoutAfterResponseWith("timeout=100000000"));
        }

        /**
         * 10^16 seconds fits into a long, but multiplied by 1000 it does not.
         */
        @Test
        void hugeTimeoutDoesNotOverflow() throws Exception {
            assertEquals(3_600_000, timeoutAfterResponseWith("timeout=10000000000000000"));
        }

        private long timeoutAfterResponseWith(String keepAlive) throws Exception {
            Exchange exc = get("/foo").buildExchange();
            exc.setResponse(Response.ok().header(KEEP_ALIVE, keepAlive).build());
            // setTimeout()/getTimeout() are final, so the mock runs the real implementations
            Connection con = mock(Connection.class);
            exc.setTargetConnection(con);

            handler.cleanup(exc);

            return con.getTimeout();
        }
    }

    private static @NotNull ByteArrayInputStream getInputStreamFor(String s) {
        return new ByteArrayInputStream(s.getBytes(ISO_8859_1));
    }

    private static @NotNull OutgoingConnectionType getConnectionType(InputStream respIn, CollectingOutputStream wire) throws Exception {
        return new OutgoingConnectionType(getConnectionMock(respIn, wire), false, null, null, "");
    }

    private static @NotNull Socket getSocketMock(InputStream respIn, CollectingOutputStream wire) throws Exception {
        Socket sock = mock(Socket.class);
        when(sock.getInputStream()).thenReturn(respIn);
        when(sock.getOutputStream()).thenReturn(wire);
        return sock;
    }

    private static @NotNull Connection getConnectionMock(InputStream respIn, CollectingOutputStream wire) throws Exception {
        Connection con = mock(Connection.class);
        con.in = respIn;
        con.out = wire;
        con.socket = getSocketMock(respIn, wire);
        return con;
    }

    /**
     * Collects every byte the handler writes; close() is a harmless no‑op. (JDK 21‑safe)
     */
    private static final class CollectingOutputStream extends OutputStream {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();

        @Override
        public void write(int b) {
            buf.write(b);
        }

        @Override
        public void write(byte[] b, int o, int l) {
            buf.write(b, o, l);
        }

        @Override
        public void write(byte[] b) {
            buf.write(b, 0, b.length);
        }

        @Override
        public void flush() { /* ignore */ }

        @Override
        public void close() { /* ignore */ }

        byte[] toByteArray() {
            return buf.toByteArray();
        }
    }


}
