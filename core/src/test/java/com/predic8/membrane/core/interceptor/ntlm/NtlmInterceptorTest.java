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
     * The backend executes the request that carries the authenticate message. So that one needs the method, the header
     * fields and the body of the original request, on the connection that carried the negotiate message.
     */
    @ParameterizedTest
    @CsvSource({"GET,", "HEAD,", "DELETE,", "OPTIONS,", "POST, data", "PUT, data", "PATCH, data", "DELETE, data"})
    void requestIsRepeatedOnTheAuthenticatedConnection(final String method, final String body) throws Exception {
        try (final var backend = new NtlmBackend()) {
            assertEquals(200, send(startGateway(backend.getPort()), method, body));

            assertEquals(List.of(0, 1, 3), backend.getMessageTypes());
            assertEquals(List.of(method, method, method), backend.getReceived().stream().map(Received::method).toList());
            final var negotiate = backend.getReceived().get(1);
            assertEquals("", negotiate.body());
            final var request = backend.getReceived().get(2);
            assertEquals(negotiate.connection(), request.connection());
            assertEquals("kept", request.custom());
            assertEquals(body == null ? "" : body, request.body());
        }
    }

    /**
     * Without retries no copy of the body is kept, so the request cannot be repeated. The client must not get a response
     * that looks as if the request was executed.
     */
    @Test
    void requestWithStreamedBodyFails() throws Exception {
        router.getHttpClientConfig().getRetryHandler().setRetries(0);
        try (final var backend = new NtlmBackend()) {
            final var gatewayPort = startGateway(backend.getPort());
            assertEquals(502, send(gatewayPort, "POST", "data"));
            assertEquals(List.of(0), backend.getMessageTypes());

            assertEquals(200, send(gatewayPort, "GET", null));
        }
    }

    /**
     * Only a 401 says that the request was not executed. Any other response may come from a request that was, which must
     * not be sent again.
     */
    @Test
    void executedRequestIsNotRepeated() throws Exception {
        try (final var backend = new NtlmBackend(Behavior.OFFER_LOGIN_ON_SUCCESS)) {
            assertEquals(200, send(startGateway(backend.getPort()), "POST", "data"));

            assertEquals(List.of(0), backend.getMessageTypes());
        }
    }

    @ParameterizedTest
    @CsvSource({"GET,", "POST, data"})
    void wrongPasswordIsAnsweredWith401(final String method, final String body) throws Exception {
        try (final var backend = new NtlmBackend(Behavior.REJECT_LOGIN)) {
            assertEquals(401, send(startGateway(backend.getPort()), method, body));

            assertEquals(List.of(0, 1, 3), backend.getMessageTypes());
        }
    }

    @Test
    void nextRequestOfTheClientConnectionNeedsNoLogin() throws Exception {
        try (final var backend = new NtlmBackend(); final var client = new Client(startGateway(backend.getPort()))) {
            assertEquals(200, client.post("first"));
            assertEquals(200, client.post("second"));

            assertEquals(List.of(0, 1, 3, 0), backend.getMessageTypes());
            final var bound = backend.getReceived().get(2).connection();
            assertEquals(bound, backend.getReceived().get(3).connection());
            assertEquals("second", backend.getReceived().get(3).body());
        }
    }

    /**
     * A backend may challenge a connection it authenticated before, e.g. IIS with <code>authPersistSingleRequest</code>.
     * That connection is bound to the client connection, so the new handshake runs on it: on another connection, it
     * would stay open without being used.
     */
    @Test
    void reChallengeOnTheBoundConnectionIsAnsweredOnIt() throws Exception {
        try (final var backend = new NtlmBackend(Behavior.LOGIN_PER_REQUEST); final var client = new Client(startGateway(backend.getPort()))) {
            assertEquals(200, client.post("first"));
            assertEquals(200, client.post("second"));

            assertEquals(List.of(0, 1, 3, 0, 1, 3), backend.getMessageTypes());
            final var bound = backend.getReceived().get(2).connection();
            assertEquals(List.of(bound, bound, bound, bound), backend.getReceived().subList(2, 6).stream().map(Received::connection).toList());
            assertEquals("second", backend.getReceived().getLast().body());
        }
    }

    @ParameterizedTest
    @EnumSource(value = Behavior.class, names = {"MISSING_CHALLENGE", "CLOSE_AFTER_CHALLENGE", "MALFORMED_NEGOTIATE_RESPONSE", "MALFORMED_AUTHENTICATE_RESPONSE"})
    void failedHandshakeClosesItsConnection(final Behavior behavior) throws Exception {
        try (final var backend = new NtlmBackend(behavior)) {
            assertEquals(500, send(startGateway(backend.getPort()), "GET", null));

            final var expected = behavior == Behavior.MALFORMED_AUTHENTICATE_RESPONSE ? List.of(0, 1, 3) : List.of(0, 1);
            assertEquals(expected, backend.getMessageTypes());
            assertTrue(backend.awaitClosed(backend.getReceived().get(1).connection(), Duration.ofSeconds(5)));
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
                assertEquals(List.of(0, 1, 3), backend.getMessageTypes());
                for (final var request : backend.getReceived()) {
                    assertEquals("/internal?q=1", request.uri());
                    assertEquals("virtual.example", request.host());
                }
            } finally {
                exc.closeTargetConnection();
            }
        }
    }

    private static int send(final int gatewayPort, final String method, final String body) {
        // @formatter:off
        final var request = given()
            .header("X-NTLM-User", "alice")
            .header("X-NTLM-Pass", "secret")
            .header("X-Custom", "kept");
        if (body != null)
            request.body(body);
        return request
        .when()
            .request(method, "http://localhost:%d/".formatted(gatewayPort))
        .then()
            .extract().statusCode();
        // @formatter:on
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
     * @param custom          its <code>X-Custom</code> field
     */
    private record Received(int connection, String method, int ntlmMessageType, String uri, String host, String custom, String body) {
    }

    /**
     * A client that sends all its requests on one connection.
     */
    private static final class Client implements AutoCloseable {

        private final Socket socket;
        private final BufferedInputStream in;

        Client(final int gatewayPort) throws IOException {
            socket = new Socket("localhost", gatewayPort);
            in = new BufferedInputStream(socket.getInputStream());
        }

        /**
         * @return the status code
         */
        int post(final String body) throws Exception {
            socket.getOutputStream().write("POST / HTTP/1.1\r\nHost: localhost\r\nX-NTLM-User: alice\r\nX-NTLM-Pass: secret\r\nContent-Length: %d\r\n\r\n%s"
                    .formatted(body.length(), body).getBytes(US_ASCII));
            final var response = new Response();
            response.read(in, true);
            response.getBody().read();
            return response.getStatusCode();
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    private enum Behavior {
        /** Authenticates the connection, like IIS and Apache do by default. */
        LOGIN_PER_CONNECTION,
        LOGIN_PER_REQUEST,
        REJECT_LOGIN,
        /** Executes a request without credentials, but offers NTLM in the response. */
        OFFER_LOGIN_ON_SUCCESS,
        MISSING_CHALLENGE, CLOSE_AFTER_CHALLENGE, MALFORMED_NEGOTIATE_RESPONSE, MALFORMED_AUTHENTICATE_RESPONSE
    }

    /**
     * A backend protected by NTLM. It challenges a request without credentials, answers a negotiate message (type 1)
     * with a challenge (type 2), and accepts an authenticate message (type 3) only on the connection it challenged.
     * It keeps its connections open and sends a body with the first challenge, except to a HEAD request.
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
        private final Behavior behavior;

        NtlmBackend() throws IOException {
            this(Behavior.LOGIN_PER_CONNECTION);
        }

        NtlmBackend(final Behavior behavior) throws IOException {
            this.behavior = behavior;
            executor.submit(this::accept);
        }

        int getPort() {
            return server.getLocalPort();
        }

        List<Received> getReceived() {
            return List.copyOf(received);
        }

        List<Integer> getMessageTypes() {
            return received.stream().map(Received::ntlmMessageType).toList();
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
                var authenticated = false;
                while (true) {
                    final var request = new Request();
                    try {
                        request.read(in, true);
                    } catch (NoMoreRequestsException e) { // the client closed the connection
                        closedByClient.add(number);
                        return;
                    }
                    final var type = ntlmMessageType(request.getHeader().getAuthorization());
                    received.add(new Received(number, request.getMethod(), type, request.getUri(), request.getHeader().getHost(),
                            request.getHeader().getFirstValue("X-Custom"), request.getBodyAsStringDecoded()));
                    if (type == 3)
                        authenticated = challenged && behavior != Behavior.REJECT_LOGIN;
                    socket.getOutputStream().write(respond(type, authenticated, request.isHEADRequest()).getBytes(US_ASCII));
                    socket.getOutputStream().flush();
                    challenged = type == 1;
                    if (behavior == Behavior.LOGIN_PER_REQUEST)
                        authenticated = false;
                }
            } catch (Exception e) {
                // the client closed the connection
            }
        }

        private String respond(final int type, final boolean granted, final boolean head) {
            if ((type == 1 && behavior == Behavior.MALFORMED_NEGOTIATE_RESPONSE) ||
                (type == 3 && behavior == Behavior.MALFORMED_AUTHENTICATE_RESPONSE))
                return "HTTP/1.1 401 Unauthorized\r\nContent-Length: invalid\r\n\r\n";
            if (granted)
                return response("200 OK", "Content-Type: text/plain", "authenticated", head);
            if (type == 0 && behavior == Behavior.OFFER_LOGIN_ON_SUCCESS)
                return response("200 OK", "WWW-Authenticate: NTLM", "executed", head);
            if (type != 1 || behavior == Behavior.MISSING_CHALLENGE)
                return response("401 Unauthorized", "WWW-Authenticate: NTLM", "Unauthorized", head);
            if (behavior == Behavior.CLOSE_AFTER_CHALLENGE)
                return response("401 Unauthorized", "WWW-Authenticate: NTLM %s\r\nConnection: close".formatted(CHALLENGE), "challenge", head);
            return response("401 Unauthorized", "WWW-Authenticate: NTLM " + CHALLENGE, "", head);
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
