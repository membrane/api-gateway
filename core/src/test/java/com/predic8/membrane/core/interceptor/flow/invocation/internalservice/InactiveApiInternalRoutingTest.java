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

import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.util.*;
import org.junit.jupiter.api.*;

import static com.predic8.membrane.core.interceptor.flow.invocation.FlowTestInterceptors.*;
import static io.restassured.RestAssured.*;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * With retryInit an API whose initialization failed stays registered, but its flow must not run.
 */
class InactiveApiInternalRoutingTest extends AbstractInternalServiceRoutingInterceptorTest {

    @Override
    protected void configure() throws Exception {
        router.getConfiguration().setRetryInit(true);

        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", null, 2000));
            api.getTarget().setUrl("internal://b");
        });

        internal(api -> {
            api.setName("b");
            api.add(captureRoutingTestInterceptor, new FailingInitInterceptor(), RETURN);
        });
    }

    @Test
    void flowOfInactiveApiIsNotRun() {
        given()
                .post("http://localhost:2000/")
        .then()
                .statusCode(500)
                .body(containsString("API b is not active"));
        assertNull(captureRoutingTestInterceptor.uri);
    }

    private static class FailingInitInterceptor extends AbstractInterceptor {
        @Override
        public void init() {
            super.init();
            throw new ConfigurationException("Initialization failed on purpose.");
        }
    }
}
