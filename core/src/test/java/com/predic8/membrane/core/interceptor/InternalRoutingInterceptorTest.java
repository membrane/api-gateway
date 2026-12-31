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
import com.predic8.membrane.core.proxies.InternalProxy;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.util.UndecodableBody;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.FlowController.ABORTION_REASON;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static org.junit.jupiter.api.Assertions.*;

class InternalRoutingInterceptorTest {

    @Test
    void abortInInternalApiNamesPluginAsReason() throws Exception {
        final var exc = callInternalApi(e -> ABORT);

        assertEquals("plugin aborted the REQUEST flow.",
                assertInstanceOf(FlowAbortedException.class, exc.getProperty(ABORTION_REASON)).getMessage());
    }

    @Test
    void exceptionInInternalApiIsTheAbortionReason() throws Exception {
        final var failure = new RuntimeException("boom");

        final var exc = callInternalApi(e -> {
            throw failure;
        });

        assertSame(failure, exc.getProperty(ABORTION_REASON));
    }

    @Test
    void exceptionInInternalApiIsAnsweredWithErrorNamingThePlugin() throws Exception {
        final var exc = callInternalApi(e -> {
            throw new RuntimeException("boom");
        });

        final var problem = exc.getResponse().getBodyAsStringDecoded();
        assertEquals(500, exc.getResponse().getStatusCode(), problem);
        assertTrue(problem.contains("Exception caused in plugin during REQUEST flow."), problem);
    }

    @Test
    void unreadableRequestInInternalApiIsTheClientsError() throws Exception {
        final var exc = callInternalApi(e -> {
            e.getRequest().getBodyAsStringDecoded();
            return CONTINUE;
        });

        final var problem = exc.getResponse().getBodyAsStringDecoded();
        assertEquals(400, exc.getResponse().getStatusCode(), problem);
        assertTrue(problem.contains("user/body-decoding"), problem);
    }

    @Test
    void errorInInternalApiAbortsAndCallsAbortHandlers() throws Exception {
        final var failure = new StackOverflowError();
        final var aborted = new AtomicInteger();
        final var before = new AbstractInterceptor() {
            @Override
            public void handleAbort(Exchange exc) {
                aborted.incrementAndGet();
            }
        };

        final var exc = callInternalApi(List.of(before, plugin(e -> {
            throw failure;
        })));

        assertSame(failure, exc.getProperty(ABORTION_REASON));
        assertEquals(1, aborted.get());
    }

    @Test
    void unknownInternalApiIsTheAbortionReason() throws Exception {
        final var exc = route(new DummyTestRouter(), "internal://unknown");

        assertEquals("No api found for destination internal://unknown",
                assertInstanceOf(RuntimeException.class, exc.getProperty(ABORTION_REASON)).getMessage());
    }

    private static Exchange callInternalApi(Function<Exchange, Outcome> behavior) throws Exception {
        return callInternalApi(List.of(plugin(behavior)));
    }

    private static Interceptor plugin(Function<Exchange, Outcome> behavior) {
        final var plugin = new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                return behavior.apply(exc);
            }
        };
        plugin.setDisplayName("plugin");
        return plugin;
    }

    private static Exchange callInternalApi(List<Interceptor> flow) throws Exception {
        final var internal = new InternalProxy();
        internal.setName("a");
        internal.setFlow(flow);
        final var router = new DummyTestRouter();
        router.add(internal);
        router.init();
        return route(router, "internal://a");
    }

    private static Exchange route(Router router, String destination) throws Exception {
        final var routing = new InternalRoutingInterceptor();
        routing.init(router);

        final var exc = post("/foo").buildExchange();
        UndecodableBody.NOT_GZIP.applyTo(exc.getRequest(), "<foo/>");
        exc.getDestinations().clear();
        exc.getDestinations().add(destination);
        assertEquals(ABORT, routing.handleRequest(exc));
        return exc;
    }
}
