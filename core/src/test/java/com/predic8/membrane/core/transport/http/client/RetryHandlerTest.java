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

package com.predic8.membrane.core.transport.http.client;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.MalformedHeaderException;
import com.predic8.membrane.core.interceptor.balancer.ExchangeNodeStatusTracker;
import com.predic8.membrane.core.http.TooManyHeaderFieldsException;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.http.UnsupportedTransferCodingException;
import com.predic8.membrane.core.transport.http.ConnectTimeoutException;
import com.predic8.membrane.core.transport.http.EOFWhileReadingFirstLineException;
import com.predic8.membrane.core.transport.http.HttpClientStatusEventBus;
import com.predic8.membrane.core.transport.http.HttpClientStatusEventListener;
import com.predic8.membrane.core.transport.http.LineTooLongException;
import com.predic8.membrane.core.transport.http.NoResponseException;
import com.predic8.membrane.core.transport.http2.HeaderListTooLargeException;
import com.predic8.membrane.core.transport.http2.StreamNotProcessedException;
import org.apache.logging.log4j.Level;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static com.predic8.membrane.core.http.Request.METHOD_PATCH;
import static com.predic8.membrane.core.http.Request.METHOD_POST;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.test.TestAppender.captureLog;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class RetryHandlerTest {

    private static final Logger log = LoggerFactory.getLogger(RetryHandlerTest.class);

    RetryHandler rh;

    @BeforeEach
    void setUp() {
        rh = new RetryHandler();
        rh.setRetries(2);
    }


    @Test
    void retryPossibleOnlyWhenAnAttemptFollowsTheInitialCall() {
        rh.setRetries(0);
        assertFalse(rh.isRetryPossible());
        rh.setRetries(1);
        assertTrue(rh.isRetryPossible());
    }

    @Test
    void noRetries() throws Exception {
        rh.setRetries(0);
        RetryableExchangeCallMock mock = new RetryableExchangeCallMock(false);
        rh.executeWithRetries(get("/foo").buildExchange(), mock);
        assertEquals(1, mock.attempts);
    }

    /**
     * A negative configuration value is clamped, so only the initial call is made instead of the
     * destination lookup running off the end of the attempt count.
     */
    @Test
    void negativeRetriesDisableRetrying() throws Exception {
        rh.setRetries(-1);
        assertEquals(0, rh.getRetries());
        assertFalse(rh.isRetryPossible());

        RetryableExchangeCallMock mock = new RetryableExchangeCallMock(504);
        rh.executeWithRetries(get("/foo").buildExchange(), mock);
        assertEquals(1, mock.attempts);
    }

    @Test
    void tenRetries() throws Exception {
        rh.setRetries(10);
        rh.setDelay(2);
        rh.setBackoffMultiplier(1.5);
        rh.setFailOverOn5XX(true);
        RetryableExchangeCallMock mock = new RetryableExchangeCallMock(504);
        rh.executeWithRetries(get("/foo").buildExchange(), mock);
        assertEquals(11, mock.attempts);
    }

    @Test
    void success() throws Exception {

        RetryableExchangeCallMock mock = new RetryableExchangeCallMock(true);
        Exchange exc = get("/foo").buildExchange();

        HttpClientStatusEventListenerMock listener = registerHttpClientStatusEventBus(exc);

        rh.executeWithRetries(exc, mock);
        assertEquals(1, mock.attempts);

        assertEquals(200, listener.statusCodes.get("/foo"));
    }

    /**
     * The response of the last attempt is what the caller gets, so it has to reach the event bus even
     * though every attempt was retryable.
     */
    @Test
    void statusIsReportedWhenRetriesAreExhausted() throws Exception {
        rh.setFailOverOn5XX(true);
        rh.setDelay(1);
        RetryableExchangeCallMock mock = new RetryableExchangeCallMock(504);
        Exchange exc = get("/foo").buildExchange();
        exc.setDestinations(List.of("http://node1.example.com/"));
        HttpClientStatusEventListenerMock listener = registerHttpClientStatusEventBus(exc);

        rh.executeWithRetries(exc, mock);

        assertEquals(3, mock.attempts);
        assertEquals(504, listener.statusCodes.get("http://node1.example.com/"));
    }

    /**
     * The last attempt decides: when it answered with a response, an exception from an earlier attempt
     * is no longer the outcome of the call.
     */
    @Test
    void responseOfLastAttemptWinsOverEarlierException() throws Exception {
        rh.setFailOverOn5XX(true);
        rh.setRetries(1);
        rh.setDelay(1);
        Exchange exc = get("/foo").buildExchange();
        exc.setDestinations(List.of("http://node1.example.com/"));
        HttpClientStatusEventListenerMock listener = registerHttpClientStatusEventBus(exc);

        rh.executeWithRetries(exc, (e, dest, attempt) -> {
            if (attempt == 0)
                throw new SocketException("reset");
            e.setResponse(Response.statusCode(503).build());
            return false;
        });

        assertEquals(503, exc.getResponse().getStatusCode());
        assertEquals(503, listener.statusCodes.get("http://node1.example.com/"));
    }

    /**
     * Whoever interrupted the call does not want another attempt. The response that would be retried is its outcome,
     * also with a single node, where the delay between the attempts would throw an InterruptedException.
     */
    @ParameterizedTest
    @CsvSource({"408, 1", "503, 1", "408, 2", "503, 2"})
    void interruptedCallWithRetryableStatusIsNotRetried(int statusCode, int nodes) throws Exception {
        rh.setFailOverOn5XX(true);
        final var mock = new RetryableExchangeCallMock(statusCode);
        final var exc = get("/foo").buildExchange();
        exc.setDestinations(List.of("http://node1.example.com/", "http://node2.example.com/").subList(0, nodes));
        final var listener = registerHttpClientStatusEventBus(exc);
        Thread.currentThread().interrupt();
        try {
            rh.executeWithRetries(exc, mock);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted(); // clear the flag for the next test
        }
        assertEquals(1, mock.attempts);
        assertEquals(statusCode, exc.getResponse().getStatusCode());
        assertEquals(Map.of("http://node1.example.com/", statusCode), listener.statusCodes);
    }

    @Nested
    class ExceptionIsThrown {

        @Test
        void socketExceptionGet() throws Exception {
            SocketException exception = new SocketException("Not today!");
            RetryableExchangeCallMock mock = new RetryableExchangeCallMock(exception);
            Exchange exc = get("/foo").buildExchange();
            HttpClientStatusEventListenerMock listener = registerHttpClientStatusEventBus(exc);

            assertThrows(SocketException.class, () -> rh.executeWithRetries(exc, mock));
            assertEquals(3, mock.attempts);

            assertEquals(exception, listener.exceptions.get("/foo"));
        }

        /**
         * A SocketException does not necessarily carry a message, e.g. when the socket was closed
         * while it was being read.
         */
        @Test
        void socketExceptionWithoutMessage() {
            RetryableExchangeCallMock mock = new RetryableExchangeCallMock(new SocketException());
            assertThrows(SocketException.class, () -> rh.executeWithRetries(get("/foo").buildExchange(), mock));
            assertEquals(3, mock.attempts);
        }

        @Test
        void interruptedCallIsNotRetried() {
            final var mock = new RetryableExchangeCallMock(new SocketException("Closed by interrupt"));
            Thread.currentThread().interrupt();
            try {
                assertThrows(SocketException.class, () -> rh.executeWithRetries(get("/foo").buildExchange(), mock));
            } finally {
                Thread.interrupted(); // clear the flag for the next test
            }
            assertEquals(1, mock.attempts);
        }

        /**
         * Waiting for an HTTP/2 response ends with an InterruptedException, which clears the interrupt flag.
         */
        @Test
        void callInterruptedWhileWaitingForResponseIsNotRetried() {
            final var mock = new RetryableExchangeCallMock(new InterruptedException());
            assertThrows(InterruptedException.class, () -> rh.executeWithRetries(get("/foo").buildExchange(), mock));
            assertEquals(1, mock.attempts);
        }

        /**
         * Waiting for the HTTP/2 flow-control window ends with an InterruptedIOException and keeps the flag. With
         * several nodes there is no delay between the attempts that would fail because of the flag.
         */
        @Test
        void callInterruptedWhileSendingIsNotRetriedOnAnotherNode() throws Exception {
            final var mock = new RetryableExchangeCallMock(new InterruptedIOException("Interrupted"));
            final var exc = get("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/", "http://node2.example.com/"));
            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedIOException.class, () -> rh.executeWithRetries(exc, mock));
            } finally {
                Thread.interrupted(); // clear the flag for the next test
            }
            assertEquals(1, mock.attempts);
        }

        @Test
        void socketExceptionPost() {
            RetryableExchangeCallMock mock = new RetryableExchangeCallMock(new SocketException("Problem!"));
            assertThrows(SocketException.class, () -> rh.executeWithRetries(post("/foo").buildExchange(), mock));
            assertEquals(1, mock.attempts);
        }

        /**
         * An unreachable host is a known outage, not an unknown condition: a warning with the masked destination,
         * not the line with a stack trace logged for an unexpected SocketException. GET is still retried.
         */
        @Test
        void noRouteToHostIsLoggedAsWarningWithoutStackTrace() throws Exception {
            final var mock = new RetryableExchangeCallMock(new NoRouteToHostException("Host is unreachable"));
            final var exc = get("/foo?api-key=secret").buildExchange();

            final var log = captureLog(() -> assertThrows(NoRouteToHostException.class, () -> rh.executeWithRetries(exc, mock)));

            final var warnings = log.eventsContaining("No route to /foo?api-key=***: Host is unreachable");
            assertEquals(3, warnings.size(), log.getMessages().toString());
            assertTrue(warnings.stream().allMatch(event -> event.getLevel() == Level.WARN && event.getThrown() == null), warnings.toString());
            assertFalse(log.contains("Unexpected SocketException"), log.getMessages().toString());
            assertFalse(log.contains("secret"), log.getMessages().toString());
            assertEquals(3, mock.attempts);
        }

        /**
         * The backend did not process the request (RFC 9113 §8.7), so sending it again is safe for every method.
         */
        @Test
        void streamNotProcessedIsRetriedForPost() {
            RetryableExchangeCallMock mock = new RetryableExchangeCallMock(new StreamNotProcessedException("GOAWAY"));
            assertThrows(StreamNotProcessedException.class, () -> rh.executeWithRetries(post("/foo").buildExchange(), mock));
            assertEquals(3, mock.attempts);
        }

        /**
         * A request body that could not be read cannot be sent again, so not even an idempotent request is
         * retried: another attempt would only send the header fields again.
         */
        @Test
        void requestBodyFailureIsNotRetried() throws Exception {
            final var exc = get("/foo").buildExchange();
            final var mock = new RetryableExchangeCallMock(new ReadingBodyException(new IOException("Message body too large."), exc.getRequest()));
            assertThrows(ReadingBodyException.class, () -> rh.executeWithRetries(exc, mock));
            assertEquals(1, mock.attempts);
        }

        /**
         * A response body that could not be read is the backend's failure, not the sender's. With another
         * node available an idempotent request is sent there, unlike a failing request body.
         */
        @Test
        void responseBodyFailureIsRetriedOnAnotherNode() throws Exception {
            final var exc = get("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/", "http://node2.example.com/"));
            final var destinations = new ArrayList<String>();

            rh.executeWithRetries(exc, (e, dest, attempt) -> {
                destinations.add(dest);
                if (attempt == 0)
                    throw new ReadingBodyException(new IOException("Connection reset"), ok().build());
                e.setResponse(ok().build());
                return false;
            });

            assertEquals(List.of("http://node1.example.com/", "http://node2.example.com/"), destinations);
            assertEquals(200, exc.getResponse().getStatusCode());
        }

        /**
         * The admin console shows the node the request went to, not the first one configured.
         */
        @Test
        void usedDestinationIsTheNodeOfTheLastAttempt() throws Exception {
            final var exc = get("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/", "http://node2.example.com/"));

            rh.executeWithRetries(exc, (e, dest, attempt) -> {
                if (attempt == 0)
                    throw new ConnectException("Connection refused");
                e.setResponse(ok().build());
                return false;
            });

            assertEquals("http://node2.example.com/", exc.getUsedDestination());
        }

        @Test
        void responseBodyFailureIsNotRetriedForPost() throws Exception {
            final var exc = post("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/", "http://node2.example.com/"));
            final var mock = new RetryableExchangeCallMock(new ReadingBodyException(new IOException("Connection reset"), ok().build()));

            assertThrows(ReadingBodyException.class, () -> rh.executeWithRetries(exc, mock));
            assertEquals(1, mock.attempts);
        }

        /**
         * A response with invalid framing or an unsupported transfer coding is rejected the same way on
         * every attempt, so the same node is not asked again.
         */
        @Test
        void malformedResponseIsNotRetriedOnOneNode() throws Exception {
            final var exc = get("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/"));
            final var mock = new RetryableExchangeCallMock(new UnsupportedTransferCodingException("gzip, chunked"));

            assertThrows(UnsupportedTransferCodingException.class, () -> rh.executeWithRetries(exc, mock));
            assertEquals(1, mock.attempts);
        }

        /**
         * Another node might send a well-formed response, so an idempotent request is sent there.
         */
        @Test
        void malformedResponseIsRetriedOnAnotherNode() throws Exception {
            final var exc = get("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/", "http://node2.example.com/"));
            final var destinations = new ArrayList<String>();

            rh.executeWithRetries(exc, (e, dest, attempt) -> {
                destinations.add(dest);
                if (attempt == 0)
                    throw new MalformedHeaderException("Conflicting Content-Length");
                e.setResponse(ok().build());
                return false;
            });

            assertEquals(List.of("http://node1.example.com/", "http://node2.example.com/"), destinations);
            assertEquals(200, exc.getResponse().getStatusCode());
        }

        /**
         * Once every node has sent a malformed response, the retries left would go to a node that
         * already answered that way, so the last exception is thrown.
         */
        @Test
        void malformedResponseIsNotRetriedOnANodeAgain() throws Exception {
            final var exc = get("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/", "http://node2.example.com/"));
            final var destinations = new ArrayList<String>();

            assertThrows(MalformedHeaderException.class, () -> rh.executeWithRetries(exc, (e, dest, attempt) -> {
                destinations.add(dest);
                throw new MalformedHeaderException("Conflicting Content-Length");
            }));

            assertEquals(List.of("http://node1.example.com/", "http://node2.example.com/"), destinations);
        }

        /**
         * The node would send the same header section again, so it is not asked a second time.
         */
        @Test
        void responseWithTooManyHeaderFieldsIsNotRetriedOnANodeAgain() throws Exception {
            final var exc = get("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/"));
            final var mock = new RetryableExchangeCallMock(new TooManyHeaderFieldsException("More than 100 header fields."));

            assertThrows(TooManyHeaderFieldsException.class, () -> rh.executeWithRetries(exc, mock));
            assertEquals(1, mock.attempts);
        }

        /**
         * The node would send the same over-long line again, so it is not asked a second time.
         */
        @Test
        void responseWithTooLongLineIsNotRetriedOnANodeAgain() throws Exception {
            final var exc = get("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/"));
            final var mock = new RetryableExchangeCallMock(new LineTooLongException("X-Long: aaa"));

            assertThrows(LineTooLongException.class, () -> rh.executeWithRetries(exc, mock));
            assertEquals(1, mock.attempts);
        }

        /**
         * After a failover the warning names the node that sent the response, not the first node.
         */
        @ParameterizedTest
        @MethodSource("oversizedResponses")
        void oversizedResponseIsLoggedWithTheNodeThatSentIt(Exception oversized, String warning) throws Exception {
            final var exc = get("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/", "http://node2.example.com/"));

            final var log = captureLog(() -> assertThrows(oversized.getClass(), () -> rh.executeWithRetries(exc, (e, dest, attempt) -> {
                if (attempt == 0)
                    throw new ConnectException("Connection refused");
                throw oversized;
            })));

            final var warnings = log.eventsContaining(warning);
            assertEquals(1, warnings.size(), log.getMessages().toString());
            assertEquals(Level.WARN, warnings.getFirst().getLevel());
            assertTrue(warnings.getFirst().getMessage().getFormattedMessage().startsWith("Backend http://node2.example.com/ "), warnings.toString());
        }

        static Stream<Arguments> oversizedResponses() {
            return Stream.of(
                    arguments(new TooManyHeaderFieldsException("More than 100 header fields."), "returned a response with too many header fields"),
                    arguments(new LineTooLongException("X-Long: aaa"), "returned a response with a line of"));
        }

        @Test
        void malformedResponseIsNotRetriedForPost() throws Exception {
            final var exc = post("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/", "http://node2.example.com/"));
            final var mock = new RetryableExchangeCallMock(new MalformedHeaderException("Conflicting Content-Length"));

            assertThrows(MalformedHeaderException.class, () -> rh.executeWithRetries(exc, mock));
            assertEquals(1, mock.attempts);
        }

    }

    @Nested
    class ConnectFailures {

        @Test
        void connectionRefusedIsRetriedForPostOnOneNode() {
            RetryableExchangeCallMock mock = new RetryableExchangeCallMock(new ConnectException("Firewall blocks!"));
            assertThrows(ConnectException.class, () -> rh.executeWithRetries(post("/foo").buildExchange(), mock));
            assertEquals(3, mock.attempts);
        }

        @Test
        void connectionRefusedIsNotRetriedWhenDisabled() {
            rh.setRetryOnConnectFailure(false);
            RetryableExchangeCallMock mock = new RetryableExchangeCallMock(new ConnectException("Firewall blocks!"));
            assertThrows(ConnectException.class, () -> rh.executeWithRetries(post("/foo").buildExchange(), mock));
            assertEquals(1, mock.attempts);
        }

        /**
         * Request header fields over a node's HTTP/2 SETTINGS_MAX_HEADER_LIST_SIZE are refused before anything is sent:
         * tried on the other node, also for POST, but not reported as a failure of the node.
         */
        @Test
        void requestOverTheHeaderListLimitIsNotReportedAsNodeFailure() throws Exception {
            final var mock = new RetryableExchangeCallMock(new HeaderListTooLargeException("The header fields exceed the limit."));
            final var exc = post("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/", "http://node2.example.com/"));
            exc.setNodeStatusTracker(new ExchangeNodeStatusTracker(2));
            final var listener = registerHttpClientStatusEventBus(exc);

            assertThrows(HeaderListTooLargeException.class, () -> rh.executeWithRetries(exc, mock));

            assertEquals(2, mock.attempts);
            assertEquals(Map.of(), listener.exceptions);
            assertNull(exc.getNodeStatusTracker().getNodeExceptions());
        }

        @Test
        void connectionRefusedIsRetriedOnMultipleNodes() throws Exception {
            RetryableExchangeCallMock mock = new RetryableExchangeCallMock(new ConnectException("Firewall blocks!"));
            Exchange exc = post("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/", "http://node2.example.com/"));
            assertThrows(ConnectException.class, () -> rh.executeWithRetries(exc, mock));
            assertEquals(3, mock.attempts);
        }
    }

    /**
     * A timeout while connecting means nothing was sent, so it is retried for POST on a single node
     * too. A timeout while reading might have been processed by the backend and stays restricted.
     */
    @Nested
    class Timeouts {

        @Test
        void connectTimeoutIsRetriedForPostOnOneNode() {
            RetryableExchangeCallMock mock = new RetryableExchangeCallMock(connectTimeout());
            assertThrows(ConnectTimeoutException.class, () -> rh.executeWithRetries(post("/foo").buildExchange(), mock));
            assertEquals(3, mock.attempts);
        }

        @Test
        void connectTimeoutIsNotRetriedWhenDisabled() {
            rh.setRetryOnConnectTimeout(false);
            RetryableExchangeCallMock mock = new RetryableExchangeCallMock(connectTimeout());
            assertThrows(ConnectTimeoutException.class, () -> rh.executeWithRetries(post("/foo").buildExchange(), mock));
            assertEquals(1, mock.attempts);
        }

        @Test
        void readTimeoutIsNotRetriedForPostOnOneNode() {
            RetryableExchangeCallMock mock = new RetryableExchangeCallMock(new SocketTimeoutException("Read timed out"));
            assertThrows(SocketTimeoutException.class, () -> rh.executeWithRetries(post("/foo").buildExchange(), mock));
            assertEquals(1, mock.attempts);
        }

        @Test
        void readTimeoutIsRetriedForGetOnMultipleNodes() throws Exception {
            RetryableExchangeCallMock mock = new RetryableExchangeCallMock(new SocketTimeoutException("Read timed out"));
            Exchange exc = get("/foo").buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/", "http://node2.example.com/"));
            assertThrows(SocketTimeoutException.class, () -> rh.executeWithRetries(exc, mock));
            assertEquals(3, mock.attempts);
        }

        private static ConnectTimeoutException connectTimeout() {
            return new ConnectTimeoutException("Connecting to example.com:80 timed out after 10000ms.",
                    new SocketTimeoutException("Connect timed out"));
        }
    }

    /**
     * A non-idempotent request must not be repeated once it may have been applied (RFC 9110 §9.2.2).
     * Each of these failures can happen after the request was written, so retrying a POST or PATCH
     * could apply it twice. Several nodes are configured because that is where a retry would be most
     * tempting.
     */
    @Nested
    class NonIdempotentAfterWrite {

        @ParameterizedTest(name = "{0} after {1}")
        @MethodSource("com.predic8.membrane.core.transport.http.client.RetryHandlerTest#failuresAfterWrite")
        void isNotRetried(String method, Exception failure) throws Exception {
            final var mock = new RetryableExchangeCallMock(failure);
            final var exc = onTwoNodes(method);

            assertThrows(failure.getClass(), () -> rh.executeWithRetries(exc, mock));
            assertEquals(1, mock.attempts);
        }

        @ParameterizedTest
        @ValueSource(strings = {METHOD_POST, METHOD_PATCH})
        void isNotRetriedAfterServerError(String method) throws Exception {
            rh.setFailOverOn5XX(true);
            final var mock = new RetryableExchangeCallMock(503);

            rh.executeWithRetries(onTwoNodes(method), mock);

            assertEquals(1, mock.attempts);
        }

        private static Exchange onTwoNodes(String method) throws URISyntaxException {
            final var exc = post("/foo").method(method).buildExchange();
            exc.setDestinations(List.of("http://node1.example.com/", "http://node2.example.com/"));
            return exc;
        }
    }

    static Stream<Arguments> failuresAfterWrite() {
        return Stream.of(METHOD_POST, METHOD_PATCH).flatMap(method -> Stream.<Exception>of(
                new SocketTimeoutException("Read timed out"),
                new SocketException("Connection reset"),
                new EOFWhileReadingFirstLineException(""),
                new NoResponseException(new IOException("Connection closed")),
                new IOException("Unexpected failure")
        ).map(failure -> arguments(method, failure)));
    }

    @Test
    void internalError() throws Exception {
        RetryableExchangeCallMock mock = new RetryableExchangeCallMock(500);
        rh.setFailOverOn5XX(true);
        rh.executeWithRetries(get("/foo").buildExchange(), mock);
        assertEquals(3, mock.attempts);
    }

    @Nested()
    class Balancing {

        @Test
        void internalError() throws Exception {
            RetryableExchangeCallMock mock = new RetryableExchangeCallMock(502);
            Exchange exc = get("/foo").buildExchange();
            List<String> destinations = List.of("http://node1.example.com/", "http://node2.example.com/", "http://node3.example.com/");
            exc.setDestinations(destinations);
            rh.setFailOverOn5XX(true);
            rh.executeWithRetries(exc, mock);
            assertEquals(3, mock.attempts);
            assertEquals(destinations, mock.destinations);
        }

    }

    @Nested
    class EqualsHashcode {

        @Test
        void equals_returnsFalseForDifferentRetries() {
            assertNotEquals(new RetryHandler(), new RetryHandler() {{
                setRetries(3);
            }});
        }

        @Test
        void equals_returnsFalseForDifferentDelay() {
            assertNotEquals(new RetryHandler(), new RetryHandler() {{
                setDelay(500);
            }});
        }

        @Test
        void equals_returnsFalseForDifferentBackoffMultiplier() {
            assertNotEquals(new RetryHandler(), new RetryHandler() {{
                setBackoffMultiplier(99.9);
            }});
        }

        @Test
        void equals_returnsFalseForDifferent500FailOverOn5XX() {
            assertNotEquals(new RetryHandler(), new RetryHandler() {{
                setFailOverOn5XX(false);
            }});
        }

        @Test
        void equals_returnsFalseForDifferentRetryOnConnectTimeout() {
            // Plain instances, not anonymous subclasses: equals() compares getClass(), so a subclass
            // would differ regardless of the field.
            RetryHandler withRetry = new RetryHandler();
            RetryHandler withoutRetry = new RetryHandler();
            withoutRetry.setRetryOnConnectTimeout(false);
            assertNotEquals(withRetry, withoutRetry);
            assertNotEquals(withRetry.hashCode(), withoutRetry.hashCode());
        }

        @Test
        void equals_returnsFalseForDifferentRetryOnConnectFailure() {
            RetryHandler withRetry = new RetryHandler();
            RetryHandler withoutRetry = new RetryHandler();
            withoutRetry.setRetryOnConnectFailure(false);
            assertNotEquals(withRetry, withoutRetry);
            assertNotEquals(withRetry.hashCode(), withoutRetry.hashCode());
        }

        @Test
        @DisplayName("Transitivity: if a==b and b==c then a==c")
        void equals_isTransitive() {
            RetryHandler a = new RetryHandler();
            RetryHandler b = new RetryHandler();
            RetryHandler c = new RetryHandler();
            assertTrue(a.equals(b) && b.equals(c) && a.equals(c));
        }
    }

    @Test
    void bus() throws Exception {
        RetryableExchangeCallMock mock = new RetryableExchangeCallMock(200);
        Exchange exc = get("/foo").buildExchange();
        HttpClientStatusEventListenerMock listener = registerHttpClientStatusEventBus(exc);
        List<String> destinations = List.of("http://node1.example.com/");
        exc.setDestinations(destinations);
        rh.executeWithRetries(exc, mock);
        assertEquals(200, listener.statusCodes.get("http://node1.example.com/"));
    }

    private @NotNull HttpClientStatusEventListenerMock registerHttpClientStatusEventBus(Exchange exc) {
        HttpClientStatusEventListenerMock listenerMock = new HttpClientStatusEventListenerMock();
        HttpClientStatusEventBus.engage(exc);
        HttpClientStatusEventBus bus = HttpClientStatusEventBus.getHttpClientStatusEventBus(exc);
        bus.registerListener(listenerMock);
        return listenerMock;
    }

    static class RetryableExchangeCallMock implements RetryableCall {

        int attempts;
        boolean success;
        Exception exception;
        int statusCode;
        List<String> destinations = new ArrayList<>();

        public RetryableExchangeCallMock(boolean success) {
            this.success = success;
        }

        public RetryableExchangeCallMock(Exception exception) {
            this.exception = exception;
        }

        public RetryableExchangeCallMock(int statusCode) {
            this.statusCode = statusCode;
        }

        @Override
        public boolean execute(Exchange exc, String dest, int attempt) throws Exception {
            attempts++;

            destinations.add(dest);

            if (exception != null) {
                throw exception;
            }

            if (statusCode != 0) {
                exc.setResponse(Response.statusCode(statusCode).build());
                return false;
            }

            if (!success) {
                return false;
            }

            exc.setResponse(ok().build());
            return false;
        }
    }

    static class HttpClientStatusEventListenerMock implements HttpClientStatusEventListener {

        Map<String, Integer> statusCodes = new HashMap<>();
        Map<String, Exception> exceptions = new HashMap<>();

        @Override
        public void onResponse(long timestamp, String destination, int responseCode) {
            log.info("onResponse");
            statusCodes.put(destination, responseCode);
        }

        @Override
        public void onException(long timestamp, String destination, Exception exception) {
            log.info("onException");
            exceptions.put(destination, exception);
        }
    }
}
