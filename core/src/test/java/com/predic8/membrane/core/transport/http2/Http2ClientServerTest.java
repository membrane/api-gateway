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
import com.predic8.membrane.core.http.ChunkedBody;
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
import com.predic8.membrane.core.transport.http.client.ConnectionConfiguration;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.transport.http.client.protocol.Http2ProtocolHandler;
import com.predic8.membrane.core.transport.http2.frame.Frame;
import com.predic8.membrane.core.util.URIFactory;
import com.twitter.hpack.Encoder;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.transport.http2.Http2ExchangeHandler.createHeadersFrames;
import static com.predic8.membrane.core.transport.http2.Http2ServerHandler.PREFACE;
import static com.predic8.membrane.core.transport.http2.frame.DataFrame.FLAG_END_STREAM;
import static com.predic8.membrane.core.transport.http2.frame.Error.ERROR_INTERNAL_ERROR;
import static com.predic8.membrane.core.transport.http2.frame.Error.ERROR_NO_ERROR;
import static com.predic8.membrane.core.transport.http2.frame.Frame.*;
import static com.predic8.membrane.core.transport.http2.frame.SettingsFrame.FLAG_ACK;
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

    /**
     * The flow answers without reading the request body while the client still uploads. Nobody gives the stream's
     * window back, so the client would wait for it forever: the server resets the stream with NO_ERROR after the
     * complete response (RFC 9113 §8.1).
     */
    @Test
    void unreadRequestBodyResetsStreamAfterResponse() throws Exception {
        this.response = Response.ok("rejected").build();
        this.requestAsserter = null;

        try (final var socket = openHttp2Connection()) {
            final var out = socket.getOutputStream();
            final var encoder = new Encoder(4096);
            sendHeaders(out, encoder, Request.post("/upload").build(), 1, false);
            // Uses up the stream's initial window of 65535 bytes, so the client cannot send more.
            for (final var length : List.of(16384, 16384, 16384, 16383))
                frame(TYPE_DATA, 0, 1, new byte[length]).write(out);
            out.flush();

            final var upload = readStream(socket, 1, true);
            assertEquals(TYPE_HEADERS, upload.getFirst().getType());
            assertEquals(TYPE_RST_STREAM, upload.getLast().getType(), "frames: " + types(upload));
            assertEquals(ERROR_NO_ERROR, upload.getLast().asRstStream().getErrorCode());
            final var lastData = upload.get(upload.size() - 2);
            assertEquals(TYPE_DATA, lastData.getType(), "frames: " + types(upload));
            assertNotEquals(0, lastData.getFlags() & FLAG_END_STREAM, "the response must be complete before the reset");

            sendHeaders(out, encoder, Request.get("/next").build(), 3, true);
            out.flush();
            assertEquals(TYPE_HEADERS, readStream(socket, 3, false).getFirst().getType());
        }
    }

    private static SSLSocket openHttp2Connection() throws Exception {
        final var context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[]{new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] chain, String authType) {}
            public void checkServerTrusted(X509Certificate[] chain, String authType) {}
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, null);
        final var socket = (SSLSocket) context.getSocketFactory().createSocket("localhost", 3049);
        final var parameters = socket.getSSLParameters();
        parameters.setApplicationProtocols(new String[]{"h2"});
        socket.setSSLParameters(parameters);
        socket.setSoTimeout(5000);
        socket.startHandshake();
        assertEquals("h2", socket.getApplicationProtocol());

        final var out = socket.getOutputStream();
        out.write(PREFACE);
        frame(TYPE_SETTINGS, 0, 0, new byte[0]).write(out);
        out.flush();
        return socket;
    }

    private static void sendHeaders(OutputStream out, Encoder encoder, Request request, int streamId, boolean endStream) throws IOException {
        for (final var frame : createHeadersFrames(request, request.getHeader(), streamId, encoder, new Settings(), endStream))
            frame.write(out);
    }

    /**
     * Reads the frames of one stream until it is reset or, unless a reset is expected, until it ends.
     */
    private static List<Frame> readStream(SSLSocket socket, int streamId, boolean untilReset) throws IOException {
        final var frames = new ArrayList<Frame>();
        try {
            while (true) {
                final var frame = new Frame(new Settings());
                frame.read(socket.getInputStream());
                if (frame.getType() == TYPE_SETTINGS && (frame.getFlags() & FLAG_ACK) == 0) {
                    frame(TYPE_SETTINGS, FLAG_ACK, 0, new byte[0]).write(socket.getOutputStream());
                    socket.getOutputStream().flush();
                }
                if (frame.getStreamId() != streamId)
                    continue;
                frames.add(frame);
                if (frame.getType() == TYPE_RST_STREAM)
                    return frames;
                if (!untilReset && (frame.getFlags() & FLAG_END_STREAM) != 0)
                    return frames;
            }
        } catch (SocketTimeoutException e) {
            return fail("No more frames on stream %d within 5s, got %s".formatted(streamId, types(frames)));
        }
    }

    private static Frame frame(int type, int flags, int streamId, byte[] content) {
        final var frame = new Frame();
        frame.fill(type, flags, streamId, content, 0, content.length);
        return frame;
    }

    private static List<String> types(List<Frame> frames) {
        return frames.stream().map(Frame::getTypeString).toList();
    }

    @Test
    public void oversizedRequestHeaderFieldIsRejectedWith431() throws Exception {
        assertRejectedWith431(1, 9000);
    }

    @Test
    public void oversizedRequestHeaderBlockIsRejectedWith431() throws Exception {
        // 70 fields below the per-field limit, but more than 64 KB in total
        assertRejectedWith431(70, 1000);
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
