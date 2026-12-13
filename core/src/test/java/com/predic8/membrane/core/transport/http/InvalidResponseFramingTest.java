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

import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.router.TestRouter;
import com.predic8.membrane.test.HttpAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.predic8.membrane.annot.Constants.CRLF;
import static com.predic8.membrane.core.http.Header.MAX_HEADER_FIELDS;
import static com.predic8.membrane.core.util.HttpUtil.readLine;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePort;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A backend response whose framing cannot be determined (RFC 9112 §6.3) must not be forwarded.
 * The gateway rejects it with 502 Bad Gateway — as opposed to a malformed *request*, which is
 * answered with 400 by the HttpServerHandler.
 */
class InvalidResponseFramingTest {

    private static final String CONFLICTING_CONTENT_LENGTH =
            "HTTP/1.1 200 OK" + CRLF +
            "Content-Type: text/plain" + CRLF +
            "Content-Length: 5" + CRLF +
            "Content-Length: 6" + CRLF +
            "Connection: close" + CRLF +
            CRLF +
            "hello";

    private Router router;
    private ServerSocket backend;
    private int frontendPort;
    private volatile boolean running;

    /** The raw bytes the backend answers with. Set by a test before it sends its request. */
    private volatile String backendResponse;

    @BeforeEach
    void setUp() throws IOException {
        // Raw backend: answers every connection with backendResponse.
        // An accept-loop is used because the client retries idempotent GETs (retries=2 by default).
        backendResponse = CONFLICTING_CONTENT_LENGTH;
        backend = new ServerSocket(0);
        running = true;
        Thread t = new Thread(() -> {
            while (running) {
                try (Socket s = backend.accept()) {
                    OutputStream out = s.getOutputStream();
                    out.write(backendResponse.getBytes(US_ASCII));
                    out.flush();
                } catch (IOException e) {
                    // ServerSocket closed on teardown -> leave the loop.
                }
            }
        });
        t.setDaemon(true);
        t.start();

        frontendPort = freePort();
        router = new TestRouter();
        router.add(new ServiceProxy(new ServiceProxyKey(frontendPort), "localhost", backend.getLocalPort()));
        router.start();
    }

    @AfterEach
    void tearDown() throws IOException {
        running = false;
        backend.close();
        router.stop();
    }

    @Test
    void backendWithConflictingContentLengthYields502() throws Exception {
        assertGatewayRejects();
    }

    /**
     * The two field lines combine to "chunked, identity", whose final coding is not "chunked", so
     * the body length is undetermined. Reading only the first field line makes Membrane frame the
     * response as chunked and forward it, while an RFC-correct backend framed it differently -
     * the disagreement response smuggling relies on (#3327).
     */
    @Test
    void backendWithChunkedNotFinalTransferCodingYields502() throws Exception {
        backendResponse =
                "HTTP/1.1 200 OK" + CRLF +
                "Content-Type: text/plain" + CRLF +
                "Transfer-Encoding: chunked" + CRLF +
                "Transfer-Encoding: identity" + CRLF +
                "Connection: close" + CRLF +
                CRLF +
                "5" + CRLF +
                "hello" + CRLF +
                "0" + CRLF +
                CRLF;

        assertGatewayRejects();
    }

    /**
     * RFC 9112 §6.3: Transfer-Encoding overrides Content-Length. A Transfer-Encoding that does not
     * end in "chunked" leaves the body length undetermined, so the Content-Length must not be used
     * to frame the response instead (#3327).
     */
    @Test
    void backendWithNonChunkedTransferCodingAndContentLengthYields502() throws Exception {
        backendResponse =
                "HTTP/1.1 200 OK" + CRLF +
                "Content-Type: text/plain" + CRLF +
                "Transfer-Encoding: gzip" + CRLF +
                "Content-Length: 4" + CRLF +
                "Connection: close" + CRLF +
                CRLF +
                "abcd";

        assertGatewayRejects();
    }

    /**
     * RFC 9112 §6.3: a response with both Transfer-Encoding and Content-Length might indicate an
     * attempt at response splitting and ought to be handled as an error.
     */
    @Test
    void backendWithChunkedTransferCodingAndContentLengthYields502() throws Exception {
        backendResponse =
                "HTTP/1.1 200 OK" + CRLF +
                "Content-Type: text/plain" + CRLF +
                "Transfer-Encoding: chunked" + CRLF +
                "Content-Length: 0" + CRLF +
                "Connection: close" + CRLF +
                CRLF +
                "5" + CRLF +
                "hello" + CRLF +
                "0" + CRLF +
                CRLF;

        assertGatewayRejects();
    }

    /**
     * RFC 9112 &sect;2.2: a bare CR must not be read as a line terminator or be skipped together with the byte
     * after it (#3378).
     */
    @Test
    void backendWithBareCrInHeaderYields502() throws Exception {
        backendResponse =
                "HTTP/1.1 200 OK" + CRLF +
                "Content-Type: text/plain\rContent-Length: 99" + CRLF +
                "Content-Length: 5" + CRLF +
                "Connection: close" + CRLF +
                CRLF +
                "hello";

        assertGatewayRejects();
    }

    /**
     * The rest of a rejected response stays on the backend connection. Were the connection kept, the next request on
     * the same client connection would be sent on it and get that rest as its response, here a forged one. So the
     * connection is closed and the next request goes on a new one.
     */
    @Test
    void connectionOfRejectedResponseIsNotReused() throws Exception {
        final var fields = new StringBuilder();
        for (var i = 0; i <= MAX_HEADER_FIELDS; i++)
            fields.append("X-%d: v".formatted(i)).append(CRLF);
        // Rejected at the 101st field, so the complete response after it is left on the connection.
        final var rejected = "HTTP/1.1 200 OK" + CRLF + fields + "HTTP/1.1 200 OK" + CRLF + "Content-Length: 6" + CRLF + CRLF + "forged";
        final var ok = "HTTP/1.1 200 OK" + CRLF + "Content-Length: 2" + CRLF + CRLF + "ok";

        final var firstRequest = new AtomicBoolean(true);
        final var connections = new AtomicInteger();
        final var firstConnectionClosed = new CountDownLatch(1);
        try (final var keepAliveBackend = new ServerSocket(0)) {
            Thread.ofVirtual().start(() -> {
                while (!keepAliveBackend.isClosed()) {
                    try {
                        final var socket = keepAliveBackend.accept();
                        final var connection = connections.incrementAndGet();
                        Thread.ofVirtual().start(() -> {
                            try (socket) {
                                // answers every request on the connection until the gateway closes it
                                while (readRequestHead(socket.getInputStream())) {
                                    socket.getOutputStream().write((firstRequest.getAndSet(false) ? rejected : ok).getBytes(US_ASCII));
                                    socket.getOutputStream().flush();
                                }
                                if (connection == 1)
                                    firstConnectionClosed.countDown();
                            } catch (IOException ignored) {
                                // the test fails on the missing response
                            }
                        });
                    } catch (IOException e) {
                        // ServerSocket closed at the end of the test -> leave the loop.
                    }
                }
            });

            final var port = freePort();
            final var gateway = new TestRouter();
            gateway.add(new ServiceProxy(new ServiceProxyKey(port), "localhost", keepAliveBackend.getLocalPort()));
            gateway.start();
            try (final var client = new Socket("localhost", port)) {
                client.setSoTimeout(5000);

                assertEquals(502, send(client, "/first").getStatusCode());

                final var second = send(client, "/second");
                assertEquals(200, second.getStatusCode());
                assertEquals("ok", second.getBodyAsStringDecoded());
                assertTrue(firstConnectionClosed.await(5, SECONDS), "the connection of the rejected response is still open");
                assertEquals(2, connections.get());
            } finally {
                gateway.stop();
            }
        }
    }

    /**
     * @return false at the end of the input
     */
    private static boolean readRequestHead(InputStream in) throws IOException {
        try {
            while (!readLine(in).isEmpty()) {
                // the request has no body
            }
            return true;
        } catch (EOFWhileReadingLineException e) {
            return false;
        }
    }

    private static Response send(Socket client, String path) throws Exception {
        client.getOutputStream().write(("GET %s HTTP/1.1%sHost: localhost%s%s".formatted(path, CRLF, CRLF, CRLF)).getBytes(US_ASCII));
        client.getOutputStream().flush();
        final var response = new Response();
        response.read(client.getInputStream(), true);
        response.getBody().read();
        return response;
    }

    private void assertGatewayRejects() throws Exception {
        try (HttpAssertions ha = new HttpAssertions()) {
            ha.getAndAssert(502, "http://localhost:" + frontendPort + "/");
        }
    }
}
