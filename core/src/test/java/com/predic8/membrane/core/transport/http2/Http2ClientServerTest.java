/* Copyright 2022 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.transport.http2;

import com.predic8.membrane.core.config.security.KeyStore;
import com.predic8.membrane.core.config.security.SSLParser;
import com.predic8.membrane.core.config.security.TrustStore;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Body;
import com.predic8.membrane.core.http.ChunkedBody;
import com.predic8.membrane.core.http.MalformedHeaderException;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.router.TestRouter;
import com.predic8.membrane.core.transport.http.AbstractHttpHandler;
import com.predic8.membrane.core.transport.http.HttpClient;
import com.predic8.membrane.core.transport.http.HttpServerHandler;
import com.predic8.membrane.core.transport.http.HttpTransport;
import com.predic8.membrane.core.transport.http.client.ConnectionConfiguration;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.transport.http.client.protocol.Http2ProtocolHandler;
import com.predic8.membrane.core.util.URIFactory;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.transport.http2.frame.Error.ERROR_INTERNAL_ERROR;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

public class Http2ClientServerTest {
    private volatile Response response;
    private volatile Consumer<Request> requestAsserter;
    private volatile AbstractHttpHandler handler;
    private HttpClient hc;
    private HttpClientConfiguration clientConfiguration;
    private Router router;
    private static final ConcurrentHashMap<String, Boolean> connectionHashes = new ConcurrentHashMap<>();

    @BeforeEach
    public void setup() throws IOException {
        connectionHashes.clear();
        SSLParser sslParser = getSslParser();

        router = new TestRouter();
        router.getConfiguration().setHotDeploy(false);
        ServiceProxy sp = new ServiceProxy(new ServiceProxyKey(3049), "localhost", 80);
        sp.setSslInboundParser(sslParser);
        sp.getFlow().add(new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                handler = exc.getHandler();
                connectionHashes.put("" + ((HttpServerHandler)exc.getHandler()).getSrcOut().hashCode(), true);
                if (requestAsserter != null)
                    requestAsserter.accept(exc.getRequest());
                exc.setResponse(response);
                return RETURN;
            }
        });
        router.add(sp);
        router.start();

        SSLParser sslParser2 = new SSLParser();
        sslParser2.setEndpointIdentificationAlgorithm("");
        sslParser2.setShowSSLExceptions(true);
        sslParser2.setTrustStore(new TrustStore());
        sslParser2.getTrustStore().setLocation("classpath:/ssl-rsa-pub.keystore");
        sslParser2.getTrustStore().setPassword("secret");

        HttpClientConfiguration configuration = clientConfiguration = new HttpClientConfiguration();
        configuration.setUseExperimentalHttp2(true);
        configuration.setSslParser(sslParser2);
        configuration.setBaseLocation("/");
        ConnectionConfiguration connection = new ConnectionConfiguration();
        connection.setKeepAliveTimeout(100);
        configuration.setConnection(connection);
        hc = new HttpClient(configuration);
    }

    private static @NotNull SSLParser getSslParser() {
        SSLParser sslParser = new SSLParser();
        sslParser.setUseExperimentalHttp2(true);
        sslParser.setEndpointIdentificationAlgorithm("");
        sslParser.setShowSSLExceptions(true);
        sslParser.setKeyStore(new KeyStore());
        sslParser.getKeyStore().setLocation("classpath:/ssl-rsa.keystore");
        sslParser.getKeyStore().setKeyPassword("secret");
        return sslParser;
    }

    @AfterEach
    public void done() {
        hc.close();
        router.stop();
    }

    @Test
    public void simple() throws Exception {
        test200("here");
    }


    @Test
    public void emptyBody() throws Exception {
        test200("");
    }

    @Test
    public void longBody() throws Exception {
        // 160k exceeds the max frame size as well as the initial window size
        test200("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789+!@#$%^&*(){}?+S_|".repeat(2000)
                // 160k exceeds the max frame size as well as the initial window size
        );
    }

    @Test
    public void testQuery() throws Exception {
        Response r = test("GET", "/abc?def=ghi&jkl=mno", null, Response.ok().build());
        assertEquals(200, r.getStatusCode());
        assertEquals("", r.getBodyAsStringDecoded());
    }


    @Test
    public void testStreamInfoProperlyClosed() throws Exception {
        test200("");

        // Closed streams are removed. The server closes the stream once the client's END_STREAM has
        // arrived as well, which can happen after the response was received.
        final var streams = ((HttpServerHandler) handler).getHttp2ServerHandler().logic.streams;
        final var deadline = System.nanoTime() + SECONDS.toNanos(2);
        while (!streams.isEmpty() && System.nanoTime() < deadline)
            Thread.sleep(10);
        assertEquals(Map.of(), streams);
    }

    @Test
    public void testParallelStreams() throws Exception {
        CountDownLatch cdl = new CountDownLatch(2);
        CountDownLatch cdl1 = new CountDownLatch(1);
        this.response = Response.ok().build();
        this.requestAsserter = req -> {
            cdl1.countDown();
            cdl.countDown();
            try {
                cdl.await();
            } catch (InterruptedException e) {
                e.printStackTrace();
            }
        };

        Exchange[] e;
        try (ExecutorService es = Executors.newFixedThreadPool(2)) {
            e = new Exchange[2];
            for (int i = 0; i < 2; i++) {
                if (i == 1)
                    cdl1.await();
                e[i] = new Request.Builder().get("https://localhost:3049").buildExchange();
                int j = i;
                es.submit(() -> {
                    Thread.currentThread().setName("Requestor " + j);
                    try {
                        hc.call(e[j]);
                    } catch (Exception ex) {
                        ex.printStackTrace();
                    }
                });
            }

            es.shutdown();
            es.awaitTermination(20, SECONDS);
        }

        for (int i = 0; i < 2; i++) {
            assertNotNull(e[i].getProperty(Http2ProtocolHandler.HTTP2_PROTOCOL));

            Response r = e[i].getResponse();
            assertEquals(200, r.getStatusCode());
            assertEquals("", r.getBodyAsStringDecoded());
        }

        assertEquals(1, connectionHashes.size());
    }

    /**
     * Only open streams count against the concurrent stream limit of 50 (RFC 9113 §5.1.2), so more requests than
     * that, one after another, still share one connection.
     */
    @Test
    void moreSequentialRequestsThanTheConcurrentStreamLimit() throws Exception {
        for (int i = 0; i < 60; i++)
            test200("here");

        assertEquals(1, connectionHashes.size());
    }

    /**
     * A body that is still unread cannot be sent twice unless it is retained, so a retried request
     * has to keep working over HTTP/2 just as it does over HTTP/1.
     */
    @Test
    public void retriedRequestWithStreamedBodyIsReplayed() throws Exception {
        clientConfiguration.getRetryHandler().setFailOverOn5XX(true);
        clientConfiguration.getRetryHandler().setRetries(1);
        clientConfiguration.getRetryHandler().setDelay(1);

        this.response = Response.badGateway("upstream down").build();
        CopyOnWriteArrayList<String> received = new CopyOnWriteArrayList<>();
        this.requestAsserter = req -> received.add(req.getBodyAsStringDecoded());

        byte[] payload = "hello".getBytes(UTF_8);
        Exchange e = new Request.Builder()
                .put("https://localhost:3049")
                .body(payload.length, new ByteArrayInputStream(payload))
                .buildExchange();
        hc.call(e);

        assertNotNull(e.getProperty(Http2ProtocolHandler.HTTP2_PROTOCOL));
        assertEquals(502, e.getResponse().getStatusCode());
        assertEquals(List.of("hello", "hello"), received, "both attempts must carry the body");
    }

    /**
     * The backend would answer the same way again, so a malformed response is not retried on the same node, as for
     * HTTP/1.1.
     */
    @Test
    void malformedResponseIsNotRetriedOnTheSameNode() throws Exception {
        clientConfiguration.getRetryHandler().setRetries(2);
        clientConfiguration.getRetryHandler().setDelay(1);
        final var attempts = new AtomicInteger();
        requestAsserter = req -> attempts.incrementAndGet();
        response = Response.ok().build();
        response.getHeader().setValue("Content-Length", "abc");

        final var exc = new Request.Builder().get("https://localhost:3049").buildExchange();
        final var e = assertThrows(Exception.class, () -> hc.call(exc));

        assertEquals(1, attempts.get());
        assertInstanceOf(MalformedHeaderException.class, e);
    }

    /**
     * 30 headers of 1000 characters each: more than the 16 KB maximum frame size, so the header
     * block is split into CONTINUATION frames, and far more than 8 KB in total.
     */
    @Test
    public void largeResponseHeaderBlockArrivesComplete() throws Exception {
        final var response = Response.ok().build();
        for (var i = 0; i < 30; i++)
            response.getHeader().add("x-large-" + i, largeHeaderValue(i));

        final var received = testGet(response);

        assertEquals(200, received.getStatusCode());
        for (var i = 0; i < 30; i++)
            assertEquals(largeHeaderValue(i), received.getHeader().getFirstValue("x-large-" + i), "x-large-" + i);
    }

    @Test
    public void largeRequestHeaderBlockArrivesComplete() throws Exception {
        this.response = Response.ok().build();
        final var received = new CopyOnWriteArrayList<Request>();
        this.requestAsserter = received::add;

        final var builder = new Request.Builder().get("https://localhost:3049");
        for (var i = 0; i < 30; i++)
            builder.header("x-large-" + i, largeHeaderValue(i));
        final var e = builder.buildExchange();
        hc.call(e);

        assertNotNull(e.getProperty(Http2ProtocolHandler.HTTP2_PROTOCOL));
        assertEquals(200, e.getResponse().getStatusCode());
        for (var i = 0; i < 30; i++)
            assertEquals(largeHeaderValue(i), received.getFirst().getHeader().getFirstValue("x-large-" + i), "x-large-" + i);
    }

    /** 200 KB exceeds the server's initial stream and connection windows, so it has to send WINDOW_UPDATE. */
    @Test
    public void longRequestBody() throws Exception {
        final var body = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789+!@#$%^&*(){}?+S_|".repeat(2500);
        final var r = test("POST", "/", body, Response.ok().build());
        assertEquals(200, r.getStatusCode());
    }

    @Test
    public void requestTrailerArrives() throws Exception {
        this.response = Response.ok().build();
        final var received = new CopyOnWriteArrayList<String>();
        this.requestAsserter = req -> {
            received.add(req.getBodyAsStringDecoded());
            received.add(req.getBody().getTrailer().getFirstValue("x-checksum"));
        };

        final var e = new Request.Builder().post("https://localhost:3049").buildExchange();
        e.getRequest().getHeader().setValue("Transfer-Encoding", "chunked");
        e.getRequest().setBody(new ChunkedBody(new ByteArrayInputStream(
                "5\r\nhello\r\n0\r\nx-checksum: abc\r\n\r\n".getBytes(UTF_8))));
        hc.call(e);

        assertNotNull(e.getProperty(Http2ProtocolHandler.HTTP2_PROTOCOL));
        assertEquals(200, e.getResponse().getStatusCode());
        assertEquals(List.of("hello", "abc"), received);
    }

    @Test
    public void invalidMethodIsRejectedWith501() throws Exception {
        this.response = Response.ok().build();
        final var reached = new CopyOnWriteArrayList<Request>();
        this.requestAsserter = reached::add;

        final var e = new Request.Builder().url(new URIFactory(), "https://localhost:3049/").method("1BAD").buildExchange();
        hc.call(e);

        assertEquals(501, e.getResponse().getStatusCode());
        assertEquals(List.of(), reached, "the request must not reach the flow");
    }

    /** The response headers are already sent when reading the body fails, so the stream can only be reset. */
    @Test
    public void failingResponseBodyResetsStream() throws Exception {
        final var r = testGet(Response.ok().body(new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("backend body broke");
            }
        }, false).build());

        assertEquals(200, r.getStatusCode());
        final var e = assertThrows(ReadingBodyException.class, r::getBodyAsStringDecoded);
        assertTrue(e.getCause().getMessage().contains("error code %d".formatted(ERROR_INTERNAL_ERROR)), e.getCause().getMessage());
    }

    @Test
    public void oversizedRequestHeaderFieldIsRejectedWith431() throws Exception {
        assertRejectedWith431(1, 9000);
    }

    /**
     * A response over the client's SETTINGS_MAX_HEADER_LIST_SIZE would be dropped by the client, or make it close the
     * connection (RFC 9113 §6.5.2). The server answers 502 instead, and the connection stays usable.
     */
    @Test
    void responseOverClientMaxHeaderListSizeIsAnsweredWith502() throws Exception {
        final var builder = Response.ok("too large");
        for (var i = 0; i < 70; i++)
            builder.header("x-large-" + i, largeHeaderValue(i));
        final var r = testGet(builder.build());

        assertEquals(502, r.getStatusCode());
        assertNull(r.getHeader().getFirstValue("x-large-0"));
        test200("still usable");
    }

    /** The 502 does not wait for the rejected response's body, which the backend may be slow to finish. */
    @Test
    void responseOverClientMaxHeaderListSizeIsAnsweredBeforeItsBodyEnds() throws Exception {
        final var bodyEnds = new CountDownLatch(1);
        final var builder = Response.ok();
        for (var i = 0; i < 70; i++)
            builder.header("x-large-" + i, largeHeaderValue(i));
        final var rejected = builder.build();
        rejected.setBody(new Body(new InputStream() {
            @Override
            public int read() throws IOException {
                try {
                    bodyEnds.await();
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                return -1;
            }
        }, 10));

        try (final var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                assertEquals(502, executor.submit(() -> testGet(rejected)).get(10, SECONDS).getStatusCode());
            } finally {
                bodyEnds.countDown();
            }
        }
    }

    private void assertRejectedWith431(int fields, int valueLength) throws Exception {
        this.response = Response.ok().build();
        final var reached = new CopyOnWriteArrayList<Request>();
        this.requestAsserter = reached::add;

        final var builder = new Request.Builder().get("https://localhost:3049");
        for (var i = 0; i < fields; i++)
            builder.header("x-large-" + i, "a".repeat(valueLength));
        final var e = builder.buildExchange();
        hc.call(e);

        assertNotNull(e.getProperty(Http2ProtocolHandler.HTTP2_PROTOCOL));
        assertEquals(431, e.getResponse().getStatusCode());
        assertEquals(List.of(), reached, "the request must not reach the flow");
    }

    private static String largeHeaderValue(int i) {
        return (i + "-abcdefghijklmnopqrstuvwxyz0123456789").repeat(30).substring(0, 1000);
    }

    /**
     * A response sent before the request body was read, e.g. a 413, ends the request with RST_STREAM(NO_ERROR) (RFC
     * 9113 §8.1). Otherwise the client waits for window to send the rest, and the stream stays open. The reset follows
     * the response, which arrives complete.
     */
    @Test
    void responseWithoutReadingTheRequestBodyEndsTheStream() throws Exception {
        // Several DATA frames, but within the stream window: Membrane's client reads the response only after it sent
        // the request body.
        final var responseBody = "0123456789abcdef".repeat(6_000);
        response = Response.statusCode(413).body(responseBody).build();
        requestAsserter = null;
        final var exc = new Request.Builder().post("https://localhost:3049/").body("x".repeat(300_000)).buildExchange();

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> hc.call(exc));

        assertEquals(413, exc.getResponse().getStatusCode());
        assertEquals(responseBody, exc.getResponse().getBodyAsStringDecoded());
        final var streams = ((HttpServerHandler) handler).getHttp2ServerHandler().logic.streams;
        final var deadline = System.nanoTime() + SECONDS.toNanos(2);
        while (!streams.isEmpty() && System.nanoTime() < deadline)
            Thread.sleep(10);
        assertEquals(Map.of(), streams, "the stream is closed");
        test200("next request on the connection");
    }

    /**
     * Like for HTTP/1.1, closeAll(true) waits for running exchanges and, after forceSocketCloseOnHotDeployAfter,
     * interrupts those still running: it returns only once they have ended.
     */
    @Test
    void closeAllInterruptsRunningExchangeAfterForceCloseTime() throws Exception {
        final var entered = new CountDownLatch(1);
        final var finished = new CountDownLatch(1);
        final var release = new CountDownLatch(1);
        response = Response.ok().build();
        requestAsserter = req -> blockUntilReleased(entered, release, finished);
        final var transport = (HttpTransport) router.getTransport();
        transport.setForceSocketCloseOnHotDeployAfter(200);

        final var call = CompletableFuture.runAsync(this::callIgnoringFailure);
        try {
            assertTrue(entered.await(10, SECONDS), "request did not reach the interceptor");
            assertTimeoutPreemptively(Duration.ofSeconds(10), () -> transport.closeAll(true));
            assertEquals(0, finished.getCount(), "closeAll(true) returned while the exchange was still running");
        } finally {
            release.countDown();
            call.get(10, SECONDS);
        }
    }

    /**
     * A stream opened on a connection that is still open while the transport shuts down is refused, rather than
     * processed after closeAll(true) has stopped waiting for exchanges.
     */
    @Test
    void streamOpenedWhileClosingIsNotProcessed() throws Exception {
        final var entered = new CountDownLatch(1);
        final var finished = new CountDownLatch(1);
        final var release = new CountDownLatch(1);
        final var requests = new AtomicInteger();
        response = Response.ok().build();
        requestAsserter = req -> {
            if (requests.incrementAndGet() == 1)
                blockUntilReleased(entered, release, finished);
        };
        final var transport = (HttpTransport) router.getTransport();
        transport.setForceSocketCloseOnHotDeployAfter(2000);

        // Without retries: a retry would open a new connection and hide whether the stream was refused.
        clientConfiguration.getRetryHandler().setRetries(0);
        final var client = new HttpClient(clientConfiguration);
        final var first = CompletableFuture.runAsync(() -> callIgnoringFailure(client));
        try {
            assertTrue(entered.await(10, SECONDS), "request did not reach the interceptor");
            final var closing = CompletableFuture.runAsync(() -> transport.closeAll(true));
            // closeAll(true) shuts the executor down first and keeps the busy HTTP/2 connection open meanwhile.
            final var deadline = System.nanoTime() + SECONDS.toNanos(10);
            while (!transport.getHttp2ExchangeExecutor().isShutdown()) {
                assertTrue(System.nanoTime() < deadline, "closeAll(true) did not shut the executor down");
                Thread.sleep(10);
            }
            // On the existing connection: the listener is closed, so a new connection would fail to connect instead.
            assertThrows(StreamNotProcessedException.class,
                    () -> client.call(new Request.Builder().get("https://localhost:3049").buildExchange()));
            assertEquals(1, requests.get(), "the second request was processed");
            release.countDown();
            closing.get(10, SECONDS);
        } finally {
            release.countDown();
            first.get(10, SECONDS);
            client.close();
        }
    }

    /**
     * maxThreadPoolSize limits the connections, each of which occupies a thread. The exchanges of an HTTP/2 connection
     * do not count against it: otherwise, connections using up the limit could not process any request.
     */
    @Test
    void exchangesDoNotCountAgainstMaxThreadPoolSize() throws Exception {
        final var transport = (HttpTransport) router.getTransport();
        transport.setCoreThreadPoolSize(1);
        transport.setMaxThreadPoolSize(1);

        test200("here");
    }

    private static void blockUntilReleased(CountDownLatch entered, CountDownLatch release, CountDownLatch finished) {
        entered.countDown();
        try {
            release.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            finished.countDown();
        }
    }

    private void callIgnoringFailure() {
        callIgnoringFailure(hc);
    }

    private static void callIgnoringFailure(HttpClient client) {
        try {
            client.call(new Request.Builder().get("https://localhost:3049").buildExchange());
        } catch (Exception e) {
            // The connection is closed or the stream refused while the transport shuts down.
        }
    }

    private void test200(String body) throws Exception {
        Response r = testGet(Response.ok(body).build());

        assertEquals(200, r.getStatusCode());
        assertEquals(body, r.getBodyAsStringDecoded());
    }

    private Response testGet(Response response) throws Exception {
        this.response = response;
        this.requestAsserter = null;

        Exchange e = new Request.Builder().get("https://localhost:3049").buildExchange();
        hc.call(e);

        assertNotNull(e.getProperty(Http2ProtocolHandler.HTTP2_PROTOCOL));

        return e.getResponse();
    }

    private Response test(String method, String path, String body, Response response) throws Exception {
        this.response = response;
        this.requestAsserter = req -> {
            try {
                assertEquals(method, req.getMethod());
                assertEquals(path, req.getUri());
                if (body != null)
                    assertEquals(body, req.getBodyAsStringDecoded());
                // TODO: if body is null, assert empty request body
            } catch (Exception e) {
                e.printStackTrace();
                throw e;
            }
        };

        Request.Builder b = new Request.Builder().url(new URIFactory(), "https://localhost:3049" + path).method(method);
        if (body != null) {
            b.body(body);
        }
        Exchange e = b.buildExchange();
        hc.call(e);

        assertNotNull(e.getProperty(Http2ProtocolHandler.HTTP2_PROTOCOL));

        return e.getResponse();
    }

}
