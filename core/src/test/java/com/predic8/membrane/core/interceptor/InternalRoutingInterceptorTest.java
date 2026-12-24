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
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Supplier;

import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.interceptor.FlowController.ABORTION_REASON;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static org.junit.jupiter.api.Assertions.*;

class InternalRoutingInterceptorTest {

    @Test
    void abortInInternalApiNamesPluginAsReason() throws Exception {
        final var exc = callInternalApi(() -> ABORT);

        assertEquals("plugin aborted the REQUEST flow.",
                assertInstanceOf(FlowAbortedException.class, exc.getProperty(ABORTION_REASON)).getMessage());
    }

    @Test
    void exceptionInInternalApiIsTheAbortionReason() throws Exception {
        final var failure = new RuntimeException("boom");

        final var exc = callInternalApi(() -> {
            throw failure;
        });

        assertSame(failure, exc.getProperty(ABORTION_REASON));
    }

    private static Exchange callInternalApi(Supplier<Outcome> behavior) throws Exception {
        final var plugin = new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                return behavior.get();
            }
        };
        plugin.setDisplayName("plugin");

        final var internal = new InternalProxy();
        internal.setName("a");
        internal.setFlow(List.of(plugin));
        final var router = new DummyTestRouter();
        router.add(internal);

        final var routing = new InternalRoutingInterceptor();
        routing.init(router);

        final var exc = get("/foo").buildExchange();
        exc.getDestinations().clear();
        exc.getDestinations().add("internal://a");
        assertEquals(ABORT, routing.handleRequest(exc));
        return exc;
    }
}
