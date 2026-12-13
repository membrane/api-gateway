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

package com.predic8.membrane.core.transport.http;

import com.predic8.membrane.core.config.security.*;
import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.router.*;
import com.predic8.membrane.core.transport.http.client.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;
import org.mockito.*;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static com.predic8.membrane.core.http.Header.EXPECT;
import static com.predic8.membrane.core.http.Header.PROXY_AUTHORIZATION;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.util.HttpUtil.readLine;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePorts;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class HttpClientTest {

    private static final int TIMEOUT_MILLIS = 5_000;

    HttpClient client;

    @BeforeEach
    void setUp() {
        client = new HttpClient();
    }

    @Test
    void init() throws Exception {
        var exc = get("/foo").buildExchange();
        client.adjustHostHeader(exc,  new HostColonPort(false,HttpClient.getHostColonPort( "https://example.com")));
        assertEquals("example.com:443",exc.getRequest().getHeader().getHost());
    }

    @Test
    void setRequestURISimple() throws Exception {
        var request = get("/bar").build();
        client.setRequestURI(request, "https://predic8.de/foo", Mockito.mock(Connection.class));
        assertEquals("/foo", request.getUri());
    }

    @Test
    void setRequestURIWithoutPath() throws Exception {
        var request = get("/bar").build();
        client.setRequestURI(request, "https://predic8.de", Mockito.mock(Connection.class));
        assertEquals("/", request.getUri());
    }

    /**
     * A refused connection is the failure the RetryHandler repeats a POST for: it happens before
     * anything was written, so the request cannot have been applied (RFC 9110 §9.2.2). The next node
     * has to receive the complete body.
     */
    @Test
    void postBodyReachesNextNodeAfterConnectionRefused() throws Exception {
        final var refusedPort = closedPort();
        try (final var backend = new ServerSocket(0);
             final var executor = Executors.newSingleThreadExecutor();
             final var httpClient = new HttpClient()) {
            backend.setSoTimeout(TIMEOUT_MILLIS);
            final var receivedBody = executor.submit(() -> {
                try (final var peer = backend.accept()) {
                    peer.setSoTimeout(TIMEOUT_MILLIS);
                    final var request = new Request();
                    request.read(peer.getInputStream(), true);
                    final var body = request.getBodyAsStringDecoded();
                    peer.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".getBytes(US_ASCII));
                    return body;
                }
            });
            final var payload = "hello".getBytes(US_ASCII);
            final var exc = post("/foo").body(payload.length, new ByteArrayInputStream(payload)).buildExchange();
            exc.setDestinations(List.of(
                    "http://localhost:%d/foo".formatted(refusedPort),
                    "http://localhost:%d/foo".formatted(backend.getLocalPort())));

            httpClient.call(exc);

            assertEquals("hello", receivedBody.get(TIMEOUT_MILLIS, MILLISECONDS));
            assertEquals(200, exc.getResponse().getStatusCode());
        }
    }

    /**
     * Whether the backend connection is reused is decided when the response arrives. A transport may replace
     * <code>Connection</code> with the options for the client connection before the body is complete, as the servlet
     * transport does before it streams the body.
     */
    @Test
    void backendCloseHoldsWhenConnectionIsReplacedBeforeTheBodyIsRead() throws Exception {
        try (final var backend = new RecordingBackend("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: 5\r\n\r\nhello");
             final var httpClient = new HttpClient()) {
            for (var i = 0; i < 2; i++) {
                final var exc = get("/").buildExchange();
                exc.setDestinations(List.of("http://localhost:%d/".formatted(backend.getPort())));
                httpClient.call(exc);

                exc.getResponse().getHeader().replaceConnection();
                assertEquals("hello", exc.getResponse().getBodyAsStringDecoded());
            }

            assertEquals(List.of(1, 2), backend.getConnectionNumbers());
        }
    }

    @Test
    void acceptedUpgradeKeepsTheConnectionForTheTunnel() throws Exception {
        final var response = "HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: tcp\r\n\r\n";
        try (final var backend = new RecordingBackend(response);
             final var httpClient = new HttpClient()) {
            final var exc = new Exchange(Mockito.mock(HttpServerHandler.class));
            exc.setRequest(get("/").header(Header.CONNECTION, "Upgrade").header(Header.UPGRADE, "tcp").build());
            exc.setProperty(Exchange.ALLOW_TCP, true);
            exc.setDestinations(List.of("http://localhost:%d/".formatted(backend.getPort())));

            try {
                httpClient.call(exc);
                assertEquals("tcp", exc.getResponse().getHeader().getUpgradeProtocol());
                assertNotNull(exc.getTargetConnection());
                assertFalse(exc.getTargetConnection().isClosed());
            } finally {
                exc.closeTargetConnection();
            }
        }
    }

    /**
     * A request with <code>Expect: 100-continue</code> is sent without its body until the backend answers 100 Continue.
     */
    @Nested
    class ExpectContinue {

        /**
         * A backend that answers with a final status at once may still read the content the request announced
         * (RFC 9110, section 10.1.1). That content was never sent, so the next request must not go over the same
         * connection: the backend would read its beginning as the content. A response without a body, e.g. a 204,
         * is complete as soon as it arrives.
         */
        @ParameterizedTest
        @ValueSource(strings = {
                "HTTP/1.1 401 Unauthorized\r\nContent-Length: 6\r\n\r\ndenied",
                "HTTP/1.1 204 No Content\r\n\r\n"})
        void connectionIsNotReusedWhenTheAnnouncedContentWasNotSent(final String earlyResponse) throws Exception {
            try (final var backend = ExpectingBackend.answeringAtOnceWith(earlyResponse);
                 final var httpClient = new HttpClient()) {
                final var expecting = expectingRequest();
                callBackend(httpClient, expecting, backend.getPort());
                // Completes the body, which hands the connection back or closes it
                expecting.getResponse().getBodyAsStringDecoded();

                final var next = get("/next").buildExchange();
                callBackend(httpClient, next, backend.getPort());
                assertEquals("ok", next.getResponse().getBodyAsStringDecoded());

                assertEquals(List.of("POST /expecting HTTP/1.1", "GET /next HTTP/1.1"), backend.getRequestLines());
                assertEquals(2, backend.getConnections());
            }
        }

        @Test
        void downgradedH2cRequestClosesTheConnectionWhenTheBodyWasNotSent() throws Exception {
            final var response = "HTTP/1.1 417 Expectation Failed\r\nKeep-Alive: timeout=42\r\nContent-Length: 0\r\n\r\n";
            try (final var backend = ExpectingBackend.answeringAtOnceWith(response);
                 final var httpClient = new HttpClient()) {
                final var expecting = expectingRequest();
                final var header = expecting.getRequest().getHeader();
                header.add(Header.CONNECTION, "Upgrade, HTTP2-Settings");
                header.add(Header.UPGRADE, "h2c");
                header.add(Header.HTTP2_SETTINGS, "AAMAAABk");

                callBackend(httpClient, expecting, backend.getPort());
                expecting.getResponse().readBody();

                assertEquals(417, expecting.getResponse().getStatusCode());
                assertNull(header.getUpgradeProtocol());
                assertNull(expecting.getResponse().getHeader().getFirstValue(Header.KEEP_ALIVE));
                assertNull(expecting.getTargetConnection());
                assertEquals(0, httpClient.getConnectionFactory().getConnectionManager().getNumberInPool());
            }
        }

        @Test
        void connectionIsReusedOnceTheContentWasSent() throws Exception {
            try (final var backend = ExpectingBackend.continuingFirst();
                 final var httpClient = new HttpClient()) {
                final var expecting = expectingRequest();
                callBackend(httpClient, expecting, backend.getPort());
                assertEquals("ok", expecting.getResponse().getBodyAsStringDecoded());

                final var next = get("/next").buildExchange();
                callBackend(httpClient, next, backend.getPort());
                assertEquals("ok", next.getResponse().getBodyAsStringDecoded());

                assertEquals(List.of("POST /expecting HTTP/1.1", "GET /next HTTP/1.1"), backend.getRequestLines());
                assertEquals(1, backend.getConnections());
            }
        }

        private static Exchange expectingRequest() throws Exception {
            final var payload = "hello".getBytes(US_ASCII);
            return post("/expecting")
                    .header(EXPECT, "100-continue")
                    .body(payload.length, new ByteArrayInputStream(payload))
                    .buildExchange();
        }

        /**
         * The destination keeps the request's path, which the backend sees in the request line.
         */
        private static void callBackend(final HttpClient httpClient, final Exchange exc, final int port) throws Exception {
            exc.setDestinations(List.of("http://localhost:%d%s".formatted(port, exc.getRequest().getUri())));
            httpClient.call(exc);
        }

        /**
         * A backend that records the request line of every request and counts its connections. It answers a request
         * with <code>Expect: 100-continue</code> either with 100 Continue before it reads the content, or at once with
         * a final response and then reads the content all the same, as RFC 9110, section 10.1.1 allows. It answers
         * 200 otherwise.
         */
        private static final class ExpectingBackend implements AutoCloseable {

            private final ServerSocket server = new ServerSocket(0);
            private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
            private final List<String> requestLines = new CopyOnWriteArrayList<>();
            private final AtomicInteger connections = new AtomicInteger();

            /**
             * The response to a request with <code>Expect: 100-continue</code> before its content is read, or null to
             * answer 100 Continue first.
             */
            private final String earlyResponse;

            private ExpectingBackend(final String earlyResponse) throws IOException {
                this.earlyResponse = earlyResponse;
                executor.submit(this::accept);
            }

            static ExpectingBackend continuingFirst() throws IOException {
                return new ExpectingBackend(null);
            }

            static ExpectingBackend answeringAtOnceWith(final String response) throws IOException {
                return new ExpectingBackend(response);
            }

            int getPort() {
                return server.getLocalPort();
            }

            List<String> getRequestLines() {
                return List.copyOf(requestLines);
            }

            int getConnections() {
                return connections.get();
            }

            private void accept() {
                try {
                    while (true) {
                        final var socket = server.accept();
                        connections.incrementAndGet();
                        executor.submit(() -> answer(socket));
                    }
                } catch (IOException e) {
                    // closed
                }
            }

            private void answer(final Socket socket) {
                try (socket) {
                    socket.setSoTimeout(TIMEOUT_MILLIS);
                    final var in = new BufferedInputStream(socket.getInputStream());
                    final var out = socket.getOutputStream();
                    while (true) {
                        requestLines.add(readLine(in));
                        final var header = new Header(in);
                        final var contentLength = header.hasContentLength() ? (int) header.getContentLength() : 0;
                        if (header.is100ContinueExpected() && earlyResponse != null) {
                            write(out, earlyResponse);
                            in.readNBytes(contentLength);
                            continue;
                        }
                        if (header.is100ContinueExpected())
                            write(out, "HTTP/1.1 100 Continue\r\n\r\n");
                        in.readNBytes(contentLength);
                        write(out, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok");
                    }
                } catch (Exception e) {
                    // the client closed the connection, or the backend was closed
                }
            }

            private static void write(final OutputStream out, final String message) throws IOException {
                out.write(message.getBytes(US_ASCII));
                out.flush();
            }

            @Override
            public void close() throws IOException {
                server.close();
                // Interrupts the reads on connections that are still open, which a virtual thread allows
                executor.shutdownNow();
            }
        }
    }

    @Nested
    class ProxyAuthorization {

        static final String INBOUND = "Basic aW5ib3VuZA==";
        static final String PROXY_CREDENTIALS = "Basic YWxpY2U6c2VjcmV0";

        final AtomicInteger proxyRequests = new AtomicInteger();
        volatile boolean failFirstProxyRequest;
        TestRouter backend;
        TestRouter proxy;
        HttpClient proxiedClient;
        int backendPort;
        int tlsBackendPort;
        int proxyPort;

        @BeforeEach
        void setUp() throws Exception {
            final var ports = freePorts(3);
            backendPort = ports[0];
            tlsBackendPort = ports[1];
            proxyPort = ports[2];

            backend = new TestRouter();
            backend.add(createEchoProxyAuthorizationBackend(backendPort));
            final var tlsBackend = createEchoProxyAuthorizationBackend(tlsBackendPort);
            tlsBackend.setSslInboundParser(keyStoreParser());
            backend.add(tlsBackend);
            backend.start();

            proxy = new TestRouter();
            final var rule = new ProxyRule(new ProxyRuleKey(proxyPort));
            rule.getFlow().add(new AbstractInterceptor() {
                @Override
                public Outcome handleRequest(Exchange exc) {
                    if (proxyRequests.incrementAndGet() == 1 && failFirstProxyRequest) {
                        exc.setResponse(Response.statusCode(408).build());
                        return RETURN;
                    }
                    return super.handleRequest(exc);
                }
            });
            proxy.add(rule);
            proxy.start();

            final var pc = new ProxyConfiguration();
            pc.setHost("localhost");
            pc.setPort(proxyPort);
            pc.setAuthentication(true);
            pc.setUsername("alice");
            pc.setPassword("secret");
            final var hcc = new HttpClientConfiguration();
            hcc.setProxy(pc);
            hcc.setSslParser(trustStoreParser());
            hcc.setBaseLocation("");
            proxiedClient = new HttpClient(hcc);
        }

        @AfterEach
        void tearDown() {
            try {
                if (proxiedClient != null)
                    proxiedClient.close();
            } finally {
                try {
                    if (proxy != null)
                        proxy.stop();
                } finally {
                    if (backend != null)
                        backend.stop();
                }
            }
        }

        @Test
        void proxyCredentialsOfPlainAttemptAreNotSentThroughTunnelOfRetry() throws Exception {
            final var exc = callPlainThenTls(get("/foo"));

            assertEquals(2, proxyRequests.get());
            assertEquals(200, exc.getResponse().getStatusCode());
            assertEquals("", exc.getResponse().getBodyAsStringDecoded());
        }

        @Test
        void inboundProxyAuthorizationIsSentThroughTunnelOfRetry() throws Exception {
            final var exc = callPlainThenTls(get("/foo").header(PROXY_AUTHORIZATION, INBOUND));

            assertEquals(200, exc.getResponse().getStatusCode());
            assertEquals(INBOUND, exc.getResponse().getBodyAsStringDecoded());
        }

        @Test
        void proxyCredentialsAreSentToProxyForPlainHttp() throws Exception {
            final var exc = get("http://localhost:%d/foo".formatted(backendPort))
                    .header(PROXY_AUTHORIZATION, INBOUND)
                    .buildExchange();
            proxiedClient.call(exc);

            assertEquals(1, proxyRequests.get());
            assertEquals(PROXY_CREDENTIALS, exc.getResponse().getBodyAsStringDecoded());
        }

        @Test
        void proxyCredentialsAreRemovedFromRequestAfterProxiedCall() throws Exception {
            final var exc = get("http://localhost:%d/foo".formatted(backendPort)).buildExchange();
            proxiedClient.call(exc);

            assertEquals(1, proxyRequests.get());
            assertNull(exc.getRequest().getHeader().getFirstValue(PROXY_AUTHORIZATION));
        }

        @Test
        void inboundProxyAuthorizationIsRestoredOnRequestAfterProxiedCall() throws Exception {
            final var exc = get("http://localhost:%d/foo".formatted(backendPort))
                    .header(PROXY_AUTHORIZATION, INBOUND)
                    .buildExchange();
            proxiedClient.call(exc);

            assertEquals(1, proxyRequests.get());
            assertEquals(INBOUND, exc.getRequest().getHeader().getFirstValue(PROXY_AUTHORIZATION));
        }

        private Exchange callPlainThenTls(Request.Builder builder) throws Exception {
            failFirstProxyRequest = true;
            final var exc = builder.buildExchange();
            exc.setDestinations(List.of(
                    "http://localhost:%d/foo".formatted(backendPort),
                    "https://localhost:%d/foo".formatted(tlsBackendPort)));
            proxiedClient.call(exc);
            return exc;
        }

        private static ServiceProxy createEchoProxyAuthorizationBackend(int port) {
            final var sp = new ServiceProxy(new ServiceProxyKey(port), null, 0);
            sp.getFlow().add(new AbstractInterceptor() {
                @Override
                public Outcome handleRequest(Exchange exc) {
                    final var proxyAuthorization = exc.getRequest().getHeader().getFirstValue(PROXY_AUTHORIZATION);
                    exc.setResponse(Response.ok(proxyAuthorization != null ? proxyAuthorization : "").build());
                    return RETURN;
                }
            });
            return sp;
        }

        private static SSLParser keyStoreParser() {
            final var ssl = new SSLParser();
            ssl.setKeyStore(new KeyStore());
            ssl.getKeyStore().setLocation("classpath:/ssl-rsa.keystore");
            ssl.getKeyStore().setKeyPassword("secret");
            return ssl;
        }

        private static SSLParser trustStoreParser() {
            final var ssl = new SSLParser();
            ssl.setTrustStore(new TrustStore());
            ssl.getTrustStore().setLocation("classpath:/ssl-rsa-pub.keystore");
            ssl.getTrustStore().setPassword("secret");
            ssl.setEndpointIdentificationAlgorithm(""); // the certificate was not issued for 'localhost'
            return ssl;
        }
    }

    @Nested
    class NoProxy {

        static final String INBOUND = "Basic aW5ib3VuZA==";
        static final String PROXY_CREDENTIALS = "Basic YWxpY2U6c2VjcmV0";

        final AtomicInteger proxyRequests = new AtomicInteger();
        volatile boolean failFirstProxyRequest;
        TestRouter backend;
        TestRouter proxy;
        HttpClient proxiedClient;
        int backendPort;
        int tlsBackendPort;
        int proxyPort;

        @BeforeEach
        void setUp() throws Exception {
            final var ports = freePorts(3);
            backendPort = ports[0];
            tlsBackendPort = ports[1];
            proxyPort = ports[2];

            backend = new TestRouter();
            final var sp = new ServiceProxy(new ServiceProxyKey(backendPort), null, 0);
            sp.getFlow().add(new AbstractInterceptor() {
                @Override
                public Outcome handleRequest(Exchange exc) {
                    final var proxyAuthorization = exc.getRequest().getHeader().getFirstValue(PROXY_AUTHORIZATION);
                    exc.setResponse(Response.ok(proxyAuthorization != null ? proxyAuthorization : "").build());
                    return RETURN;
                }
            });
            backend.add(sp);
            final var tlsBackend = ProxyAuthorization.createEchoProxyAuthorizationBackend(tlsBackendPort);
            tlsBackend.setSslInboundParser(ProxyAuthorization.keyStoreParser());
            backend.add(tlsBackend);
            backend.start();

            proxy = new TestRouter();
            final var rule = new ProxyRule(new ProxyRuleKey(proxyPort));
            rule.getFlow().add(new AbstractInterceptor() {
                @Override
                public Outcome handleRequest(Exchange exc) {
                    if (proxyRequests.incrementAndGet() == 1 && failFirstProxyRequest) {
                        exc.setResponse(Response.statusCode(408).build());
                        return RETURN;
                    }
                    return super.handleRequest(exc);
                }
            });
            proxy.add(rule);
            proxy.start();

            proxiedClient = createProxiedClient("localhost");
        }

        private HttpClient createProxiedClient(String noProxy) {
            final var pc = new ProxyConfiguration();
            pc.setHost("localhost");
            pc.setPort(proxyPort);
            pc.setAuthentication(true);
            pc.setUsername("alice");
            pc.setPassword("secret");
            pc.setNoProxy(List.of(noProxy));
            final var hcc = new HttpClientConfiguration();
            hcc.setProxy(pc);
            hcc.setSslParser(ProxyAuthorization.trustStoreParser());
            hcc.setBaseLocation("");
            return new HttpClient(hcc);
        }

        @AfterEach
        void tearDown() {
            try {
                if (proxiedClient != null)
                    proxiedClient.close();
            } finally {
                try {
                    if (proxy != null)
                        proxy.stop();
                } finally {
                    if (backend != null)
                        backend.stop();
                }
            }
        }

        @Test
        void bypassedHostIsCalledDirectlyWithoutProxyCredentials() throws Exception {
            final var exc = get("http://localhost:%d/foo".formatted(backendPort)).buildExchange();
            proxiedClient.call(exc);

            assertEquals(200, exc.getResponse().getStatusCode());
            assertEquals(0, proxyRequests.get());
            assertEquals("", exc.getResponse().getBodyAsStringDecoded());
        }

        @Test
        void otherHostsGoThroughTheProxy() throws Exception {
            final var exc = get("http://127.0.0.1:%d/foo".formatted(backendPort)).buildExchange();
            proxiedClient.call(exc);

            assertEquals(200, exc.getResponse().getStatusCode());
            assertEquals(1, proxyRequests.get());
            assertEquals(PROXY_CREDENTIALS, exc.getResponse().getBodyAsStringDecoded());
        }

        @Test
        void bypassedHttpsHostIsCalledDirectlyOverTls() throws Exception {
            final var exc = get("https://localhost:%d/foo".formatted(tlsBackendPort)).buildExchange();
            proxiedClient.call(exc);

            assertEquals(200, exc.getResponse().getStatusCode());
            assertEquals(0, proxyRequests.get());
            assertEquals("", exc.getResponse().getBodyAsStringDecoded());
        }

        @Test
        void retryToBypassedHostDropsProxyCredentialsOfProxiedAttempt() throws Exception {
            final var exc = callProxiedThenBypassed(get("/foo"));

            assertEquals(1, proxyRequests.get());
            assertEquals(200, exc.getResponse().getStatusCode());
            assertEquals("", exc.getResponse().getBodyAsStringDecoded());
        }

        @Test
        void inboundProxyAuthorizationIsRestoredForBypassedHostAfterProxiedAttempt() throws Exception {
            final var exc = callProxiedThenBypassed(get("/foo").header(PROXY_AUTHORIZATION, INBOUND));

            assertEquals(1, proxyRequests.get());
            assertEquals(200, exc.getResponse().getStatusCode());
            assertEquals(INBOUND, exc.getResponse().getBodyAsStringDecoded());
        }

        @Test
        void inboundProxyAuthorizationIsKeptForBypassedHost() throws Exception {
            final var exc = get("http://localhost:%d/foo".formatted(backendPort))
                    .header(PROXY_AUTHORIZATION, INBOUND)
                    .buildExchange();
            proxiedClient.call(exc);

            assertEquals(INBOUND, exc.getResponse().getBodyAsStringDecoded());
        }

        @Test
        void inboundProxyAuthorizationEqualToConfiguredCredentialsIsKeptForBypassedHost() throws Exception {
            final var exc = get("http://localhost:%d/foo".formatted(backendPort))
                    .header(PROXY_AUTHORIZATION, PROXY_CREDENTIALS)
                    .buildExchange();
            proxiedClient.call(exc);

            assertEquals(0, proxyRequests.get());
            assertEquals(PROXY_CREDENTIALS, exc.getResponse().getBodyAsStringDecoded());
        }

        @ParameterizedTest
        @ValueSource(strings = {"::1", "::/96"})
        void bypassedIpv6HostIsCalledDirectly(String noProxy) throws Exception {
            assumeTrue(isIpv6LoopbackAvailable(), "IPv6 loopback is not available");
            proxiedClient.close();
            proxiedClient = createProxiedClient(noProxy);

            final var exc = get("http://[::1]:%d/foo".formatted(backendPort)).buildExchange();
            proxiedClient.call(exc);

            assertEquals(200, exc.getResponse().getStatusCode());
            assertEquals(0, proxyRequests.get());
        }

        private Exchange callProxiedThenBypassed(Request.Builder builder) throws Exception {
            failFirstProxyRequest = true;
            final var exc = builder.buildExchange();
            exc.setDestinations(List.of(
                    "http://127.0.0.1:%d/foo".formatted(backendPort),
                    "http://localhost:%d/foo".formatted(backendPort)));
            proxiedClient.call(exc);
            return exc;
        }

        private static boolean isIpv6LoopbackAvailable() {
            try (var ignored = new ServerSocket(0, 1, InetAddress.getByName("::1"))) {
                return true;
            } catch (IOException e) {
                return false;
            }
        }
    }

    /**
     * A port nobody listens on, so connecting to it is refused.
     */
    private static int closedPort() throws IOException {
        try (final var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
