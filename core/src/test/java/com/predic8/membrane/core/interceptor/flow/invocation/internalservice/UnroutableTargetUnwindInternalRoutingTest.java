/*
 *  Copyright 2026 predic8 GmbH, www.predic8.com
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package com.predic8.membrane.core.interceptor.flow.invocation.internalservice;

import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.util.*;
import org.junit.jupiter.api.*;

import static com.predic8.membrane.core.interceptor.FlowController.*;
import static com.predic8.membrane.core.interceptor.flow.invocation.FlowTestInterceptors.*;
import static io.restassured.RestAssured.*;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * When a later hop can't be routed to, all APIs entered before must be unwound with their abort handlers.
 */
class UnroutableTargetUnwindInternalRoutingTest extends AbstractInternalServiceRoutingInterceptorTest {

    private final CaptureAbortionReasonInterceptor captureAbortionReason = new CaptureAbortionReasonInterceptor();

    @Override
    protected void configure() throws Exception {
        router.getConfiguration().setRetryInit(true);

        chain("inactive");
        chain("unknown");

        internal(api -> {
            api.setName("inactive");
            api.add(new FailingInitInterceptor(), RETURN);
        });
    }

    /**
     * Routes /target over two internal APIs to internal://target
     */
    private void chain(String target) throws Exception {
        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", "/" + target, 2000));
            api.add(A);
            api.getTarget().setUrl("internal://b-" + target);
        });

        internal(api -> {
            api.setName("b-" + target);
            api.add(B);
            api.getTarget().setUrl("internal://c-" + target);
        });

        internal(api -> {
            api.setName("c-" + target);
            api.add(C, captureAbortionReason);
            api.getTarget().setUrl("internal://" + target);
        });
    }

    @Test
    void inactiveTarget() {
        assertUnwound("/inactive", "API inactive is not active");
    }

    @Test
    void unknownTarget() {
        assertUnwound("/unknown", "No api found for destination internal://unknown");
    }

    /**
     * The body is the problem details document followed by one entry for each abort handler that ran.
     */
    private void assertUnwound(String path, String message) {
        given()
                .post("http://localhost:2000" + path)
        .then()
                .statusCode(500)
                .body(containsString(message))
                .body(endsWith("}?c?b?a"));
        assertTrue(assertInstanceOf(Exception.class, captureAbortionReason.reason).getMessage().contains(message));
    }

    private static class CaptureAbortionReasonInterceptor extends AbstractInterceptor {
        volatile Object reason;

        @Override
        public void handleAbort(Exchange exchange) {
            reason = exchange.getProperty(ABORTION_REASON);
        }
    }

    private static class FailingInitInterceptor extends AbstractInterceptor {
        @Override
        public void init() {
            super.init();
            throw new ConfigurationException("Initialization failed on purpose.");
        }
    }
}
