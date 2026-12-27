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
package com.predic8.membrane.core.interceptor.chain;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.FlowController;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.router.DummyTestRouter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ChainInterceptorTest {

    private final List<String> calls = new ArrayList<>();
    private DummyTestRouter router;
    private Exchange exchange;

    @BeforeEach
    void setUp() throws Exception {
        router = new DummyTestRouter();
        exchange = new Request.Builder().get("/foo").buildExchange();
    }

    @Test
    void abortAfterChainUnwindsChainChildren() {
        var chain = chain(probe("a"), probe("b"));

        Outcome outcome = new FlowController(router)
                .invokeRequestHandlers(exchange, List.of(chain, aborting("c")));

        assertEquals(ABORT, outcome);
        assertEquals(List.of("a:request", "b:request", "c:request", "b:abort", "a:abort"), calls);
    }

    @Test
    void abortInsideChainUnwindsChildrenOnce() {
        var chain = chain(probe("a"), aborting("b"));

        Outcome outcome = new FlowController(router)
                .invokeRequestHandlers(exchange, List.of(chain));

        assertEquals(ABORT, outcome);
        assertEquals(List.of("a:request", "b:request", "a:abort"), calls);
    }

    private ChainInterceptor chain(Interceptor... children) {
        var chain = new ChainInterceptor();
        chain.setFlow(List.of(children));
        chain.init(router);
        return chain;
    }

    private Probe probe(String name) {
        return new Probe(name, CONTINUE);
    }

    private Probe aborting(String name) {
        return new Probe(name, ABORT);
    }

    private class Probe extends AbstractInterceptor {

        private final Outcome requestOutcome;

        private Probe(String name, Outcome requestOutcome) {
            setDisplayName(name);
            this.requestOutcome = requestOutcome;
        }

        @Override
        public Outcome handleRequest(Exchange exc) {
            calls.add(getDisplayName() + ":request");
            return requestOutcome;
        }

        @Override
        public void handleAbort(Exchange exc) {
            calls.add(getDisplayName() + ":abort");
        }
    }
}
