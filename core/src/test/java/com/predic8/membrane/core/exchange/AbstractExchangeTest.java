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

package com.predic8.membrane.core.exchange;

import com.predic8.membrane.core.http.Body;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AbstractExchangeTest {

    private static final byte[] PAYLOAD = "0123456789abcdefghij".getBytes();

    private static Body body(String s) {
        return new Body(new ByteArrayInputStream(s.getBytes()), s.getBytes().length);
    }

    private static <M extends Message> void assertOldBodyDrainedOnReplace(Function<Body, M> msgFactory, BiConsumer<Exchange, M> setter) {
        Exchange exc = new Exchange(null);

        Body oldBody = body("old");
        M m1 = msgFactory.apply(oldBody);
        setter.accept(exc, m1);

        assertFalse(oldBody.isRead());

        Body newBody = body("new");
        M m2 = msgFactory.apply(newBody);
        setter.accept(exc, m2);

        assertTrue(oldBody.isRead(), "old body must be read/drained when message is replaced");
    }

    @Test
    void setResponse_readsOldBodyOnReplace() {
        assertOldBodyDrainedOnReplace(
                b -> {
                    Response r = Response.ok().build();
                    r.setBody(b);
                    return r;
                },
                Exchange::setResponse
        );
    }

    @Test
    void setRequest_readsOldBodyOnReplace() {
        assertOldBodyDrainedOnReplace(
                b -> new Request() {{setBody(b);}},
                Exchange::setRequest
        );
    }

    @Test
    void setRequest_keepsBodyWhenSameMessageIsSetAgain() {
        assertSameMessageKeepsBody(
                b -> {
                    final var request = new Request() {{setBody(b);}};
                    request.getHeader().setContentLength(PAYLOAD.length);
                    return request;
                },
                Exchange::setRequest
        );
    }

    @Test
    void setResponse_keepsBodyWhenSameMessageIsSetAgain() {
        assertSameMessageKeepsBody(
                b -> {
                    final var response = Response.ok().build();
                    response.setBody(b);
                    response.getHeader().setContentLength(PAYLOAD.length);
                    return response;
                },
                Exchange::setResponse
        );
    }

    @Test
    void setRequest_discardsBodyWhenCleared() {
        assertBodyDiscardedWhenCleared(
                b -> new Request() {{setBody(b);}},
                Exchange::setRequest
        );
    }

    @Test
    void setResponse_discardsBodyWhenCleared() {
        assertBodyDiscardedWhenCleared(
                b -> {
                    final var response = Response.ok().build();
                    response.setBody(b);
                    return response;
                },
                Exchange::setResponse
        );
    }

    private static <M extends Message> void assertSameMessageKeepsBody(Function<Body, M> msgFactory, BiConsumer<Exchange, M> setter) {
        final var exc = new Exchange(null);
        final var body = new Body(new ByteArrayInputStream(PAYLOAD), PAYLOAD.length);
        final var message = msgFactory.apply(body);
        setter.accept(exc, message);

        assertFalse(body.isRead());

        setter.accept(exc, message);

        assertFalse(body.isRead(), "same message must keep its unread body");
        assertEquals(String.valueOf(PAYLOAD.length), message.getHeader().getFirstValue("Content-Length"));
        assertArrayEquals(PAYLOAD, body.getContent());
    }

    private static <M extends Message> void assertBodyDiscardedWhenCleared(Function<Body, M> msgFactory, BiConsumer<Exchange, M> setter) {
        final var exc = new Exchange(null);
        final var body = body("old");
        setter.accept(exc, msgFactory.apply(body));

        assertFalse(body.isRead());

        setter.accept(exc, null);

        assertTrue(body.isRead(), "previous body must be discarded when the message is cleared");
    }

    /**
     * With failover the request may go to another node than the first destination.
     */
    @Test
    void targetIsTheDestinationTheRequestWasSentTo() {
        final var exc = new Exchange(null);
        exc.setDestinations(List.of("http://node1.example.com/orders", "http://node2.example.com/orders"));
        exc.setUsedDestination("http://node2.example.com/orders?token=secret");

        assertEquals("http://node2.example.com/orders?token=secret", exc.getTargetUrl());
        assertEquals("http://node2.example.com", exc.getTarget());
    }

    @Test
    void targetHidesUserAndPasswordButTargetUrlShowsThem() {
        final var exc = new Exchange(null);
        exc.setUsedDestination("http://user:secret@node1.example.com/orders?id=7");

        assertEquals("http://user:secret@node1.example.com/orders?id=7", exc.getTargetUrl());
        assertEquals("http://node1.example.com", exc.getTarget());
    }

    @Test
    void targetBeforeSendingIsTheFirstDestination() {
        final var exc = new Exchange(null);
        exc.setDestinations(List.of("http://node1.example.com/orders?id=7", "http://node2.example.com/orders"));

        assertEquals("http://node1.example.com/orders?id=7", exc.getTargetUrl());
        assertEquals("http://node1.example.com", exc.getTarget());
    }

    /**
     * E.g. a cache hit, a rejected authentication or a rate limit: the request was dispatched but never sent.
     */
    @Test
    void callAnsweredByMembraneHasNoTarget() {
        final var exc = new Exchange(null);
        exc.setProxy(new ServiceProxy(new ServiceProxyKey(3000), "node1.example.com", 80));
        exc.setDestinations(List.of("http://node1.example.com/orders"));
        exc.setResponse(Response.ok().build());

        assertNull(exc.getTargetUrl());
        assertNull(exc.getTarget());
    }

    @Test
    void failedCallKeepsTheDestinationItWasSentTo() {
        final var exc = new Exchange(null);
        exc.setDestinations(List.of("http://node1.example.com/orders"));
        exc.setUsedDestination("http://node1.example.com/orders");
        exc.setResponse(Response.badGateway("Connection refused").build());

        assertEquals("http://node1.example.com", exc.getTarget());
    }

    /**
     * An API without target answers itself; its destination is only the path of the request.
     */
    @Test
    void relativeDestinationIsNoTarget() {
        final var exc = new Exchange(null);
        exc.setProxy(new ServiceProxy(new ServiceProxyKey(3000), null, 0));
        exc.setDestinations(List.of("/orders"));

        assertNull(exc.getTarget());
    }

    /**
     * The client sets the used destination before it finds out that there is no host to connect to.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/orders?id=7", "//orders/7", "orders", "orders:7", "/orders?callback=http://example.com"})
    void usedDestinationWithoutHostIsNoTarget(String destination) throws Exception {
        final var exc = Request.get("/orders").buildExchange();
        exc.setProxy(new ServiceProxy(new ServiceProxyKey(3000), null, 0));
        exc.setDestinations(List.of(destination));
        exc.setUsedDestination(destination);
        exc.setResponse(Response.internalServerError().build());

        assertNull(exc.getTargetUrl());
        assertNull(exc.getTarget());
    }

    @Test
    void urlInTheQueryOfARelativeDestinationIsNoTarget() {
        final var exc = new Exchange(null);
        exc.setProxy(new ServiceProxy(new ServiceProxyKey(3000), null, 0));
        exc.setDestinations(List.of("/orders?callback=http://example.com"));

        assertNull(exc.getTarget());
    }

    /**
     * The destination of a CONNECT is host:port, without a scheme.
     */
    @ParameterizedTest
    @ValueSource(strings = {"node1.example.com:443", "192.0.2.1:443"})
    void connectKeepsItsTarget(String destination) {
        final var request = new Request();
        request.setMethod(Request.METHOD_CONNECT);
        final var exc = new Exchange(null);
        exc.setRequest(request);
        exc.setUsedDestination(destination);

        assertEquals(destination, exc.getTargetUrl());
        assertEquals(destination, exc.getTarget());
    }

    @Test
    void targetWithoutDestinationIsTheTargetHost() {
        final var exc = new Exchange(null);
        exc.setProxy(new ServiceProxy(new ServiceProxyKey(3000), "backend.example.com", 8080));

        assertEquals("backend.example.com", exc.getTarget());
    }

    @Test
    void targetWithHttpsAndPort() {
        final var exc = new Exchange(null);
        exc.setUsedDestination("https://user:secret@node1.example.com:8443/orders#top");

        assertEquals("https://node1.example.com:8443", exc.getTarget());
    }

    @Test
    void targetOfAnExchangeWithoutProxyIsEmpty() {
        assertEquals("", new Exchange(null).getTarget());
    }

    @Test
    void targetOfAnUnknownServerIsNull() {
        final var exc = new Exchange(null);
        exc.setProxy(new ServiceProxy(new ServiceProxyKey(3000), null, 0));

        assertNull(exc.getTarget());
    }

    @Test
    void snapshotKeepsTheUsedDestination() {
        final var exc = new Exchange(null);
        exc.setUsedDestination("http://node2.example.com/orders");

        assertEquals("http://node2.example.com/orders", exc.createSnapshot(null, null, 0).getUsedDestination());
    }
}
