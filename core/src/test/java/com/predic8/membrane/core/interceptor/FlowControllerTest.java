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
package com.predic8.membrane.core.interceptor;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Body;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.http.ThrowingInputStream;
import com.predic8.membrane.core.interceptor.Interceptor.Flow;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.router.TestRouter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import static com.predic8.membrane.annot.Constants.CRLF;
import static com.predic8.membrane.core.interceptor.FlowController.ABORTION_REASON;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.RESPONSE;
import static com.predic8.membrane.core.interceptor.Outcome.*;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePort;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The reverse walk of a chain: which handler each interceptor gets and what the chain reports
 * back to its caller when the response flow aborts.
 */
class FlowControllerTest {

    private final List<String> calls = new ArrayList<>();

    /**
     * The abortion reason at the time the last abort handler ran.
     */
    private Object reasonSeenByAbortHandler;

    /**
     * Released by the gateway just before it reads the backend's body, so it has received the headers.
     */
    private final CountDownLatch gatewayReadsBody = new CountDownLatch(1);

    /**
     * Unquoted '/' in a parameter value does not parse, and the fallback to the type alone is refused
     * because a charset is declared among the broken parameters (see MimeType.isParsable).
     */
    private static final String UNPARSABLE_CONTENT_TYPE = "application/json; charset=utf-8; a=b/c";

    private Exchange exchange;

    @BeforeEach
    void setUp() throws URISyntaxException {
        exchange = new Request.Builder().get("/foo").buildExchange();
    }

    private FlowController controller() {
        return new FlowController(new DummyTestRouter());
    }

    @Test
    void responseAbortUnwindsRemainingWithAbortHandlers() {
        List<Interceptor> chain = List.of(probe("a"), probe("b"), abortingInResponse("c"));

        assertEquals(ABORT, controller().invokeResponseHandlers(exchange, chain));

        // "c" aborted itself, so it does not get its own abort handler called
        assertEquals(List.of("c:response", "b:abort", "a:abort"), calls);
    }

    @Test
    void responseExceptionAbortsAndBuildsErrorResponse() {
        RuntimeException failure = new RuntimeException("boom");
        List<Interceptor> chain = List.of(probe("a"), probe("b"), throwingInResponse("c", failure));

        assertEquals(ABORT, controller().invokeResponseHandlers(exchange, chain));

        assertEquals(List.of("c:response", "b:abort", "a:abort"), calls);
        assertNotNull(exchange.getResponse());
        assertEquals(500, exchange.getResponse().getStatusCode());
        assertSame(failure, exchange.getProperty(ABORTION_REASON));
    }

    @Test
    void requestErrorAbortsLikeAnException() {
        final var failure = new Error("boom");
        final List<Interceptor> chain = List.of(probe("a"), probe("b"), throwingInRequest("c", failure));

        assertEquals(ABORT, controller().invokeRequestHandlers(exchange, chain));

        assertEquals(List.of("a:request", "b:request", "c:request", "b:abort", "a:abort"), calls);
        assertEquals(500, exchange.getResponse().getStatusCode());
        assertSame(failure, reasonSeenByAbortHandler);
    }

    @Test
    void responseErrorAbortsLikeAnException() {
        final var failure = new Error("boom");
        final List<Interceptor> chain = List.of(probe("a"), probe("b"), throwingInResponse("c", failure));

        assertEquals(ABORT, controller().invokeResponseHandlers(exchange, chain));

        assertEquals(List.of("c:response", "b:abort", "a:abort"), calls);
        assertEquals(500, exchange.getResponse().getStatusCode());
        assertSame(failure, reasonSeenByAbortHandler);
    }

    /**
     * Setting the error response discards the previous body, which must not be read again.
     */
    @Test
    void errorWhileReadingResponseBodyAbortsLikeAnException() {
        final var failure = new Error("boom");
        final var response = Response.ok().build();
        response.setBody(new Body(new ThrowingInputStream("partial".getBytes(), failure), 100));
        exchange.setResponse(response);
        final List<Interceptor> chain = List.of(probe("a"), new AbstractInterceptor() {
            @Override
            public Outcome handleResponse(Exchange exc) {
                exc.getResponse().getBody().read();
                return CONTINUE;
            }
        });

        assertEquals(ABORT, controller().invokeResponseHandlers(exchange, chain));

        assertEquals(List.of("a:abort"), calls);
        assertEquals(500, exchange.getResponse().getStatusCode());
        assertSame(failure, reasonSeenByAbortHandler);
    }

    @Test
    void laterExceptionKeepsFirstAbortionReason() {
        final var first = new RuntimeException("first");
        exchange.setProperty(ABORTION_REASON, first);

        // E.g. an if inside an abort block runs its children with the FlowController
        assertEquals(ABORT, controller().invokeResponseHandlers(exchange,
                List.of(throwingInResponse("a", new RuntimeException("second")))));

        assertSame(first, exchange.getProperty(ABORTION_REASON));
    }

    @Test
    void requestAbortWithoutCauseNamesInterceptorAsReason() {
        assertEquals(ABORT, controller().invokeRequestHandlers(exchange, List.of(probe("a"), abortingInRequest("b"))));

        assertEquals("b aborted the REQUEST flow.", reasonMessageSeenByAbortHandler());
    }

    @Test
    void responseAbortWithoutCauseNamesInterceptorAsReason() {
        assertEquals(ABORT, controller().invokeResponseHandlers(exchange, List.of(probe("a"), abortingInResponse("b"))));

        assertEquals("b aborted the RESPONSE flow.", reasonMessageSeenByAbortHandler());
    }

    @Test
    void abortKeepsReasonSetByInterceptor() {
        final var cause = new RuntimeException("cause");
        exchange.setProperty(ABORTION_REASON, cause);

        assertEquals(ABORT, controller().invokeRequestHandlers(exchange, List.of(abortingInRequest("a"))));

        assertSame(cause, exchange.getProperty(ABORTION_REASON));
    }

    @Test
    void returnSetsNoAbortionReason() {
        assertEquals(RETURN, controller().invokeRequestHandlers(exchange, List.of(probe("a"), returningInRequest("b"))));

        assertNull(exchange.getProperty(ABORTION_REASON));
    }

    private String reasonMessageSeenByAbortHandler() {
        return assertInstanceOf(FlowAbortedException.class, reasonSeenByAbortHandler).getMessage();
    }

    @Test
    void abortHandlerFailureDoesNotStopUnwinding() {
        assertAbortHandlerFailureDoesNotStopUnwinding(new RuntimeException("fail in abort"));
    }

    @Test
    void abortHandlerErrorDoesNotStopUnwinding() {
        assertAbortHandlerFailureDoesNotStopUnwinding(new Error("boom"));
    }

    private void assertAbortHandlerFailureDoesNotStopUnwinding(Throwable failure) {
        List<Interceptor> chain = List.of(probe("a"), failingInAbort("b", failure), abortingInResponse("c"));

        assertEquals(ABORT, controller().invokeResponseHandlers(exchange, chain));

        // "a" is still unwound although "b" threw in its abort handler
        assertEquals(List.of("c:response", "b:abort", "a:abort"), calls);
    }

    @Test
    void responseAbortAfterReturnIsReportedAsAbort() {
        List<Interceptor> chain = List.of(probe("a"), abortingInResponse("b"), returningInRequest("c"));

        assertEquals(ABORT, controller().invokeRequestHandlers(exchange, chain));

        assertEquals(List.of("a:request", "b:request", "c:request", "b:response", "a:abort"), calls);
    }

    @Test
    void abortUnwindingIgnoresTheAppliedFlow() {
        Probe requestOnly = probe("a");
        requestOnly.setAppliedFlow(EnumSet.of(Flow.REQUEST));
        List<Interceptor> chain = List.of(requestOnly, probe("b"), abortingInResponse("c"));

        assertEquals(ABORT, controller().invokeResponseHandlers(exchange, chain));

        // "a" handles no responses, but an aborting chain unwinds it all the same
        assertEquals(List.of("c:response", "b:abort", "a:abort"), calls);
    }

    /**
     * A plugin that reads a body whose Content-Type cannot be parsed: the header failure is attributed
     * to its message, whichever plugin happened to read it.
     */
    @Test
    void unparsableRequestContentTypeIsTheClientsError() throws Exception {
        final var exc = new Request.Builder().post("/foo").contentType(UNPARSABLE_CONTENT_TYPE).body("{}").buildExchange();

        assertEquals(ABORT, controller().invokeRequestHandlers(exc, List.of(readingBody(REQUEST))));

        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(exc.getResponse().getBodyAsStringDecoded().contains("problems/user/content-type"),
                exc.getResponse().getBodyAsStringDecoded());
    }

    @Test
    void unparsableResponseContentTypeIsTheBackendsError() throws Exception {
        final var exc = new Request.Builder().get("/foo").buildExchange();
        exc.setResponse(Response.ok().contentType(UNPARSABLE_CONTENT_TYPE).body("{}").build());

        assertEquals(ABORT, controller().invokeResponseHandlers(exc, List.of(readingBody(RESPONSE))));

        assertEquals(502, exc.getResponse().getStatusCode());
        assertTrue(exc.getResponse().getBodyAsStringDecoded().contains("problems/gateway"),
                exc.getResponse().getBodyAsStringDecoded());
    }

    private static Interceptor readingBody(Flow flow) {
        return new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                return read(exc);
            }

            @Override
            public Outcome handleResponse(Exchange exc) {
                return read(exc);
            }

            private Outcome read(Exchange exc) {
                try (final var body = exc.getMessage(flow).getBodyAsStreamDecoded()) {
                    body.readAllBytes();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                return CONTINUE;
            }
        };
    }

    @Test
    void responseFlowWithoutAbortContinues() {
        List<Interceptor> chain = List.of(probe("a"), probe("b"));

        assertEquals(CONTINUE, controller().invokeResponseHandlers(exchange, chain));

        assertEquals(List.of("b:response", "a:response"), calls);
    }

    @Test
    void productionModeKeepsExceptionDetailOutOfTheResponse() {
        Router production = DummyTestRouter.productionRouter();
        List<Interceptor> chain = List.of(probe("a"), throwingInResponse("c", new RuntimeException("boom")));

        assertEquals(ABORT, new FlowController(production).invokeResponseHandlers(exchange, chain));

        String body = exchange.getResponse().getBodyAsStringDecoded();
        assertFalse(body.contains("boom"), body);
    }

    /**
     * The backend announces more body bytes than it sends and resets the connection, so reading the
     * body fails on the gateway's side of the exchange, not the client's. In production the detail
     * is hidden, so the response has to point to the log entry through a log key.
     * <p>
     * Cause: java.net.SocketException: Connection reset
     */
    @Test
    void backendBodyTruncatedOverNetworkInProductionGivesLogKey() throws Exception {
        HttpResponse<String> response = getThroughGateway(true, this::resetMidBody);

        assertEquals(502, response.statusCode(), response.body());
        assertTrue(response.body().contains("See server log (key:"),
                "Expected a log key in the hidden detail, but got: " + response.body());
    }

    /**
     * A reset connection is explained by its message and the place named in the detail, so the
     * response carries no stack trace.
     * <p>
     * Cause: java.net.SocketException: Connection reset
     */
    @Test
    void backendResetsConnectionMidBody() throws Exception {
        HttpResponse<String> response = getThroughGateway(false, this::resetMidBody);

        assertBackendBodyFailure(response);
        assertTrue(response.body().contains("Connection reset"), response.body());
        assertFalse(response.body().contains("stackTrace"), response.body());
    }

    /**
     * A clean close before the announced Content-Length is an I/O error whose message says it all,
     * so the response carries no stack trace.
     * <p>
     * Cause: java.io.EOFException: Stream ended after 7 of 1000 expected bytes
     */
    @Test
    void backendClosesCleanlyBeforeContentLength() throws Exception {
        HttpResponse<String> response = getThroughGateway(false, socket -> {
            drainRequest(socket);
            socket.getOutputStream().write((JSON_HEADER_1000 + "[{\"id\":").getBytes(US_ASCII));
        });

        assertBackendBodyFailure(response);
        assertFalse(response.body().contains("stackTrace"), response.body());
    }

    /**
     * Cause: java.io.EOFException: Stream ended after 7 of 100 expected bytes
     */
    @Test
    void backendClosesInTheMiddleOfAChunk() throws Exception {
        HttpResponse<String> response = getThroughGateway(false, socket -> {
            drainRequest(socket);
            socket.getOutputStream().write(("HTTP/1.1 200 OK" + CRLF +
                    "Content-Type: application/json" + CRLF +
                    "Transfer-Encoding: chunked" + CRLF +
                    "Connection: close" + CRLF + CRLF +
                    "64" + CRLF + "[{\"id\":").getBytes(US_ASCII));
        });

        assertBackendBodyFailure(response);
        assertFalse(response.body().contains("stackTrace"), response.body());
    }

    /**
     * Cause: java.io.IOException: Chunk-size exceeds limit
     */
    @Test
    void backendSendsGarbageAsChunkSize() throws Exception {
        HttpResponse<String> response = getThroughGateway(false, socket -> {
            drainRequest(socket);
            socket.getOutputStream().write(("HTTP/1.1 200 OK" + CRLF +
                    "Content-Type: application/json" + CRLF +
                    "Transfer-Encoding: chunked" + CRLF +
                    "Connection: close" + CRLF + CRLF +
                    "not-a-size" + CRLF + "[{\"id\":1}]" + CRLF + "0" + CRLF + CRLF).getBytes(US_ASCII));
        });

        assertBackendBodyFailure(response);
    }

    private static void assertBackendBodyFailure(HttpResponse<String> response) {
        assertEquals(502, response.statusCode(), response.body());
        assertTrue(response.body().contains("Could not read the response body from the backend."), response.body());
    }

    private static final String JSON_HEADER_1000 = "HTTP/1.1 200 OK" + CRLF +
            "Content-Type: application/json" + CRLF +
            "Content-Length: 1000" + CRLF +
            "Connection: close" + CRLF + CRLF;

    /**
     * What a raw backend does with an accepted connection.
     */
    private interface BackendBehavior {
        void serve(Socket socket) throws IOException;
    }

    /**
     * Calls a gateway whose only interceptor reads the backend's response body, so a broken body
     * fails inside the flow. The backend answers every connection with the given behavior, because
     * the client retries idempotent GETs.
     */
    private HttpResponse<String> getThroughGateway(boolean production, BackendBehavior behavior) throws Exception {
        try (ServerSocket backend = new ServerSocket(0)) {
            Thread backendThread = new Thread(() -> {
                while (!backend.isClosed()) {
                    try (Socket socket = backend.accept()) {
                        behavior.serve(socket);
                    } catch (IOException e) {
                        // Socket closed on teardown or peer gone
                    }
                }
            });
            backendThread.setDaemon(true);
            backendThread.start();

            int frontendPort = freePort();
            Router gateway = new TestRouter();
            gateway.getConfiguration().setProduction(production);
            try {
                ServiceProxy proxy = new ServiceProxy(new ServiceProxyKey(frontendPort), "localhost", backend.getLocalPort());
                proxy.getFlow().add(new AbstractInterceptor() {
                    @Override
                    public Outcome handleResponse(Exchange exc) {
                        gatewayReadsBody.countDown();
                        exc.getResponse().getBody().getContent();
                        return CONTINUE;
                    }
                });
                gateway.add(proxy);
                gateway.start();

                return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build().send(
                        HttpRequest.newBuilder(URI.create("http://localhost:" + frontendPort + "/")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
            } finally {
                gateway.stop();
            }
        }
    }

    /**
     * Sends the headers and the start of the body, then resets the connection once the gateway reads the body.
     */
    private void resetMidBody(Socket socket) throws IOException {
        drainRequest(socket);
        socket.getOutputStream().write((JSON_HEADER_1000 + "[{\"id\":").getBytes(US_ASCII));
        socket.getOutputStream().flush();
        awaitGatewayReadsBody();
        socket.setSoLinger(true, 0); // close() sends RST instead of FIN
    }

    /**
     * Reads the request up to the empty line. Closing a socket with unread request bytes makes the
     * OS reset the connection instead of closing it cleanly.
     */
    private static void drainRequest(Socket socket) throws IOException {
        StringBuilder read = new StringBuilder();
        int b;
        while ((b = socket.getInputStream().read()) != -1) {
            read.append((char) b);
            if (read.length() >= 4 && read.substring(read.length() - 4).equals(CRLF + CRLF))
                return;
        }
    }

    /**
     * A reset sent before the gateway has read the response headers can discard them, as on Windows, and
     * the failure would no longer happen while reading the body.
     */
    private void awaitGatewayReadsBody() {
        try {
            gatewayReadsBody.await(5, SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private Probe probe(String name) {
        return new Probe(name);
    }

    private Probe returningInRequest(String name) {
        return new Probe(name).requestOutcome(RETURN);
    }

    private Probe abortingInRequest(String name) {
        return new Probe(name).requestOutcome(ABORT);
    }

    private Probe abortingInResponse(String name) {
        return new Probe(name).responseOutcome(ABORT);
    }

    private Probe throwingInRequest(String name, Throwable failure) {
        return new Probe(name).requestFailure(failure);
    }

    private Probe throwingInResponse(String name, Throwable failure) {
        return new Probe(name).responseFailure(failure);
    }

    private Probe failingInAbort(String name, Throwable failure) {
        return new Probe(name).abortFailure(failure);
    }

    /**
     * Throws the given failure, which has to be unchecked.
     */
    private static void throwIfSet(Throwable failure) {
        switch (failure) {
            case null -> {
            }
            case RuntimeException e -> throw e;
            case Error e -> throw e;
            default -> throw new IllegalArgumentException(failure);
        }
    }

    /**
     * Records every handler it receives into the enclosing test's call log.
     */
    private class Probe extends AbstractInterceptor {

        private Outcome requestOutcome = CONTINUE;
        private Outcome responseOutcome = CONTINUE;
        private Throwable requestFailure;
        private Throwable responseFailure;
        private Throwable abortFailure;

        private Probe(String name) {
            setDisplayName(name);
        }

        private Probe requestOutcome(Outcome outcome) {
            requestOutcome = outcome;
            return this;
        }

        private Probe responseOutcome(Outcome outcome) {
            responseOutcome = outcome;
            return this;
        }

        private Probe requestFailure(Throwable failure) {
            requestFailure = failure;
            return this;
        }

        private Probe responseFailure(Throwable failure) {
            responseFailure = failure;
            return this;
        }

        private Probe abortFailure(Throwable failure) {
            abortFailure = failure;
            return this;
        }

        @Override
        public Outcome handleRequest(Exchange exc) {
            calls.add(getDisplayName() + ":request");
            throwIfSet(requestFailure);
            return requestOutcome;
        }

        @Override
        public Outcome handleResponse(Exchange exc) {
            calls.add(getDisplayName() + ":response");
            throwIfSet(responseFailure);
            return responseOutcome;
        }

        @Override
        public void handleAbort(Exchange exc) {
            calls.add(getDisplayName() + ":abort");
            reasonSeenByAbortHandler = exc.getProperty(ABORTION_REASON);
            throwIfSet(abortFailure);
        }
    }
}
