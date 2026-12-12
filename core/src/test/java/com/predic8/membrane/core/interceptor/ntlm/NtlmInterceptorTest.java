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
package com.predic8.membrane.core.interceptor.ntlm;

import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.flow.ReturnInterceptor;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.router.TestRouter;
import com.predic8.membrane.core.transport.http.HttpClient;
import com.predic8.membrane.core.transport.http.NoMoreRequestsException;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.*;

import static com.predic8.membrane.core.util.NetworkTestUtil.freePort;
import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.when;
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NtlmInterceptorTest {

    private final Router router = new TestRouter();

    @AfterEach
    void stopRouter() {
        router.stop();
    }

    /**
     * A response without a body has released its backend connection before the response flow runs.
     */
    @ParameterizedTest
    @CsvSource({"GET, 204", "GET, 304", "HEAD, 200"})
    void responseWithoutBodyPassesThrough(final String method, final int status) throws Exception {
        final var backendPort = freePort();
        router.add(backendAnswering(backendPort, status));
        final var gatewayPort = startGateway(backendPort);

        // @formatter:off
        when()
            .request(method, "http://localhost:%d/".formatted(gatewayPort))
        .then()
            .statusCode(status);
        // @formatter:on
    }

    /**
     * NTLM authenticates a connection: the backend accepts the authenticate message only on the connection that
     * carried the negotiate message. A challenge without a body, i.e. to a HEAD request, has released its backend
     * connection before the response flow runs, so the handshake must not depend on that connection.
     */
    @ParameterizedTest
    @ValueSource(strings = {"GET", "HEAD"})
    void handshakeRunsOnOneConnection(final String method) throws Exception {
        try (final var backend = new NtlmBackend()) {
            final var gatewayPort = startGateway(backend.getPort());

            // @formatter:off
            given()
                .header("X-NTLM-User", "alice")
                .header("X-NTLM-Pass", "secret")
            .when()
                .request(method, "http://localhost:%d/".formatted(gatewayPort))
            .then()
                .statusCode(200);
            // @formatter:on

            final var received = backend.getReceived();
            assertEquals(List.of(0, 1, 3), received.stream().map(Received::ntlmMessageType).toList());
            assertEquals(received.get(1).connection(), received.get(2).connection());
            assertEquals(List.of(method, method, method), received.stream().map(Received::method).toList());
        }
    }

    /**
     * A backend may challenge a connection it authenticated before, e.g. IIS with <code>authPersistSingleRequest</code>.
     * That connection is bound to the client connection, so the new handshake runs on it: on another connection, it
     * would stay open without being used.
     */
    @Test
    void reChallengeOnTheBoundConnectionIsAnsweredOnIt() throws Exception {
        try (final var backend = new NtlmBackend()) {
            final var gatewayPort = startGateway(backend.getPort());

            try (final var client = new Socket("localhost", gatewayPort)) {
                final var in = new BufferedInputStream(client.getInputStream());
                for (var i = 0; i < 2; i++) {
                    client.getOutputStream().write("""
                            GET / HTTP/1.1\r
                            Host: localhost\r
                            X-NTLM-User: alice\r
                            X-NTLM-Pass: secret\r
                            \r
                            """.getBytes(US_ASCII));
                    final var response = new Response();
                    response.read(in, true);
                    assertEquals(200, response.getStatusCode());
                    assertEquals("authenticated", response.getBodyAsStringDecoded());
                }
            }

            final var received = backend.getReceived();
            assertEquals(List.of(0, 1, 3, 0, 1, 3), received.stream().map(Received::ntlmMessageType).toList());
            final var bound = received.get(2).connection();
            assertEquals(List.of(bound, bound, bound, bound), received.subList(2, 6).stream().map(Received::connection).toList());
        }
    }

    private enum Failure {
        MISSING_CHALLENGE, CLOSE_AFTER_CHALLENGE, MALFORMED_NEGOTIATE_RESPONSE, MALFORMED_AUTHENTICATE_RESPONSE
    }

    @ParameterizedTest
    @EnumSource(Failure.class)
    void failedHandshakeClosesItsConnection(Failure failure) throws Exception {
        try (final var backend = new NtlmBackend(failure)) {
            final var gatewayPort = startGateway(backend.getPort());

            // @formatter:off
            given()
                .header("X-NTLM-User", "alice")
                .header("X-NTLM-Pass", "secret")
            .when()
                .get("http://localhost:%d/".formatted(gatewayPort))
            .then()
                .statusCode(500);
            // @formatter:on

            final var received = backend.getReceived();
            final var expected = failure == Failure.MALFORMED_AUTHENTICATE_RESPONSE ? List.of(0, 1, 3) : List.of(0, 1);
            assertEquals(expected, received.stream().map(Received::ntlmMessageType).toList());
            assertTrue(backend.awaitClosed(received.get(1).connection(), Duration.ofSeconds(5)));
        }
    }

    @Test
    void handshakeUsesTheDestinationThatAnsweredAfterFailoverAndPreservesHost() throws Exception {
        final var config = new HttpClientConfiguration();
        config.setAdjustHostHeader(false);
        try (final var backend = new NtlmBackend(); final var client = new HttpClient(config)) {
            router.start();
            final var ntlm = new NtlmInterceptor();
            ntlm.setUserHeaderName("X-NTLM-User");
            ntlm.setPasswordHeaderName("X-NTLM-Pass");
            ntlm.init(router);
            final var exc = Request.get("/public")
                    .header(Header.HOST, "virtual.example")
                    .header("X-NTLM-User", "alice")
                    .header("X-NTLM-Pass", "secret")
                    .buildExchange();
            exc.setDestinations(List.of("https://localhost:" + freePort() + "/first",
                    "http://localhost:" + backend.getPort() + "/internal?q=1"));
            try {
                client.call(exc);
                assertEquals(401, exc.getResponse().getStatusCode());
                ntlm.handleResponse(exc);
                assertEquals(200, exc.getResponse().getStatusCode());
                assertEquals("authenticated", exc.getResponse().getBodyAsStringDecoded());
                assertEquals(List.of(0, 1, 3), backend.getReceived().stream().map(Received::ntlmMessageType).toList());
                for (final var request : backend.getReceived()) {
                    assertEquals("/internal?q=1", request.uri());
                    assertEquals("virtual.example", request.host());
                }
            } finally {
                exc.closeTargetConnection();
            }
        }
    }

    private int startGateway(final int backendPort) throws Exception {
        final var gatewayPort = freePort();
        final var gateway = new ServiceProxy(new ServiceProxyKey("*", "*", ".*", gatewayPort), "localhost", backendPort);
        final var ntlm = new NtlmInterceptor();
        ntlm.setUserHeaderName("X-NTLM-User");
        ntlm.setPasswordHeaderName("X-NTLM-Pass");
        gateway.getFlow().add(ntlm);
        router.add(gateway);
        router.start();
        return gatewayPort;
    }

    private static ServiceProxy backendAnswering(final int port, final int status) {
        final var backend = new ServiceProxy(new ServiceProxyKey("*", "*", ".*", port), null, 0);
        final var ret = new ReturnInterceptor();
        ret.setStatus(status);
        backend.getFlow().add(ret);
        return backend;
    }

    /**
     * A request the backend received.
     *
     * @param connection      the number of the connection it arrived on, counting from 1
     * @param ntlmMessageType the type of the NTLM message in its <code>Authorization</code> field, or 0 without one
     */
    private record Received(int connection, String method, int ntlmMessageType, String uri, String host) {
    }

    /**
     * A backend protected by NTLM. It challenges a request without credentials, answers a negotiate message (type 1)
     * with a challenge (type 2), and accepts an authenticate message (type 3) only on the connection it challenged.
     * Like IIS, it keeps its connections open and sends a body with the first challenge, except to a HEAD request.
     * It can also omit the challenge or send a malformed response during either handshake call.
     */
    private static final class NtlmBackend implements AutoCloseable {

        private static final String CHALLENGE = Base64.getEncoder().encodeToString(ByteBuffer.allocate(32).order(LITTLE_ENDIAN)
                .put("NTLMSSP\0".getBytes(US_ASCII))
                .putInt(2) // message type
                .putShort((short) 0).putShort((short) 0).putInt(32) // empty target name
                .putInt(0x201) // flags: NEGOTIATE_UNICODE, NEGOTIATE_NTLM
                .put(new byte[8]) // server challenge
                .array());

        private final ServerSocket server = new ServerSocket(0);
        private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        private final List<Socket> connections = new CopyOnWriteArrayList<>();
        private final List<Received> received = new CopyOnWriteArrayList<>();
        private final BlockingQueue<Integer> closedByClient = new LinkedBlockingQueue<>();
        private final Failure failure;

        NtlmBackend() throws IOException {
            this(null);
        }

        NtlmBackend(final Failure failure) throws IOException {
            this.failure = failure;
            executor.submit(this::accept);
        }

        int getPort() {
            return server.getLocalPort();
        }

        List<Received> getReceived() {
            return List.copyOf(received);
        }

        /**
         * @param connection the number of the connection, counting from 1
         * @return whether the client closed that connection within the timeout
         */
        boolean awaitClosed(final int connection, final Duration timeout) throws InterruptedException {
            final var deadline = System.nanoTime() + timeout.toNanos();
            while (true) {
                final var closed = closedByClient.poll(deadline - System.nanoTime(), NANOSECONDS);
                if (closed == null)
                    return false;
                if (closed == connection)
                    return true;
            }
        }

        private void accept() {
            try {
                while (true) {
                    final var socket = server.accept();
                    connections.add(socket);
                    final var number = connections.size();
                    executor.submit(() -> answer(socket, number));
                }
            } catch (IOException e) {
                // closed
            }
        }

        private void answer(final Socket socket, final int number) {
            try (socket) {
                final var in = new BufferedInputStream(socket.getInputStream());
                var challenged = false;
                while (true) {
                    final var request = new Request();
                    try {
                        request.read(in, true);
                    } catch (NoMoreRequestsException e) { // the client closed the connection
                        closedByClient.add(number);
                        return;
                    }
                    final var type = ntlmMessageType(request.getHeader().getAuthorization());
                    received.add(new Received(number, request.getMethod(), type, request.getUri(), request.getHeader().getHost()));
                    if ((type == 1 && failure == Failure.MALFORMED_NEGOTIATE_RESPONSE) ||
                        (type == 3 && failure == Failure.MALFORMED_AUTHENTICATE_RESPONSE)) {
                        socket.getOutputStream().write("HTTP/1.1 401 Unauthorized\r\nContent-Length: invalid\r\n\r\n".getBytes(US_ASCII));
                        continue;
                    }
                    final var challengeField = failure == Failure.MISSING_CHALLENGE
                            ? "WWW-Authenticate: NTLM" : "WWW-Authenticate: NTLM " + CHALLENGE;
                    final var head = request.isHEADRequest();
                    final var response = switch (type) {
                        case 0 -> response("401 Unauthorized", "WWW-Authenticate: NTLM", "Unauthorized", head);
                        case 1 -> failure == Failure.CLOSE_AFTER_CHALLENGE
                                ? response("401 Unauthorized", challengeField + "\r\nConnection: close", "challenge", head)
                                : response("401 Unauthorized", challengeField, "", head);
                        case 3 -> challenged
                                ? response("200 OK", "Content-Type: text/plain", "authenticated", head)
                                : response("401 Unauthorized", "Content-Type: text/plain", "Not challenged", head);
                        default -> throw new IllegalStateException("NTLM message type " + type);
                    };
                    challenged = type == 1;
                    socket.getOutputStream().write(response.getBytes(US_ASCII));
                    socket.getOutputStream().flush();
                }
            } catch (Exception e) {
                // the client closed the connection
            }
        }

        private static int ntlmMessageType(final String authorization) {
            if (authorization == null)
                return 0;
            return Base64.getDecoder().decode(authorization.substring("NTLM ".length()))[8];
        }

        private static String response(final String status, final String field, final String body, final boolean head) {
            return "HTTP/1.1 %s\r\n%s\r\nContent-Length: %d\r\n\r\n%s".formatted(status, field, body.length(), head ? "" : body);
        }

        @Override
        public void close() throws IOException {
            server.close();
            for (final var connection : connections)
                connection.close();
            executor.shutdownNow();
        }
    }
}
