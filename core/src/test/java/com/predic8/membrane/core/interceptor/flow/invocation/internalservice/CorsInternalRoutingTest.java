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
import com.predic8.membrane.core.interceptor.cors.*;
import com.predic8.membrane.core.proxies.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.Response.*;
import static com.predic8.membrane.core.util.NetworkTestUtil.*;
import static io.restassured.RestAssured.*;
import static org.hamcrest.Matchers.*;

/**
 * A shared internal API allows all origins, the public API in front of it only one. The stricter policy of the public
 * API has to win.
 */
class CorsInternalRoutingTest extends AbstractInternalServiceRoutingInterceptorTest {

    private static final String PARTNER = "https://partner.example.com";

    private int port;

    @Override
    protected void configure() throws Exception {
        port = freePort();

        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", null, port));
            final var cors = new CorsInterceptor();
            cors.setOrigins(PARTNER);
            api.add(cors);
            api.getTarget().setUrl("internal://shared");
        });

        internal(api -> {
            api.setName("shared");
            api.add(new CorsInterceptor(), new EndFlowInterceptor());
        });
    }

    @ParameterizedTest
    @EnumSource(value = Outcome.class, names = {"RETURN", "ABORT"})
    void disallowedOriginGetsNoGrant(Outcome outcome) {
        given()
                .header(ORIGIN, "https://evil.example.com")
                .header("X-Outcome", outcome)
        .when()
                .get("http://localhost:%d/".formatted(port))
        .then()
                .statusCode(401)
                .header(ACCESS_CONTROL_ALLOW_ORIGIN, nullValue());
    }

    @ParameterizedTest
    @EnumSource(value = Outcome.class, names = {"RETURN", "ABORT"})
    void allowedOriginGetsGrantOfPublicApi(Outcome outcome) {
        given()
                .header(ORIGIN, PARTNER)
                .header("X-Outcome", outcome)
        .when()
                .get("http://localhost:%d/".formatted(port))
        .then()
                .statusCode(401)
                .header(ACCESS_CONTROL_ALLOW_ORIGIN, PARTNER);
    }

    /**
     * Ends the request flow with the outcome named in the request.
     */
    private static class EndFlowInterceptor extends AbstractInterceptor {
        @Override
        public Outcome handleRequest(Exchange exc) {
            exc.setResponse(unauthorized().build());
            return Outcome.valueOf(exc.getRequest().getHeader().getFirstValue("X-Outcome"));
        }
    }
}
