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
import com.predic8.membrane.core.interceptor.flow.*;
import com.predic8.membrane.core.proxies.*;
import io.restassured.response.*;
import org.junit.jupiter.api.*;

import java.util.regex.*;

import static com.predic8.membrane.core.interceptor.flow.invocation.FlowTestInterceptors.*;
import static io.restassured.RestAssured.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * internalRouting in the flow of an API, in addition to the one every request passes before the HTTP client. Each
 * handler of the internal API has to run only once on the way back.
 */
class InFlowInternalRoutingTest extends AbstractInternalServiceRoutingInterceptorTest {

    @Override
    protected void configure() throws Exception {
        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", "/backend", 2000));
            api.add(ECHO);
        });

        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", "/response", 2000));
            api.add(A, destination("internal://with-target"), new InternalRoutingInterceptor(), D);
        });

        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", "/abort", 2000));
            api.add(A, destination("internal://without-target"), new InternalRoutingInterceptor(), D);
        });

        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", "/nested", 2000));
            api.add(A);
            api.getTarget().setUrl("internal://nested");
        });

        internal(api -> {
            api.setId("nested");
            api.add(B, destination("internal://with-target"), new InternalRoutingInterceptor());
            api.getTarget().setUrl("http://localhost:2000/backend");
        });

        internal(api -> {
            api.setId("with-target");
            api.add(C);
            api.getTarget().setUrl("http://localhost:2000/backend");
        });

        internal(api -> {
            api.setId("without-target");
            api.add(C);
        });
    }

    @Test
    void responseHandlersRunOnce() {
        final var body = postExpectingOk("/response");

        assertOnce("<c", body);
        assertOnce("<d", body);
        assertOnce("<a", body);
    }

    @Test
    void abortHandlersRunOnce() {
        final var body = post("/abort").getBody().asString();

        assertOnce("?c", body);
        assertOnce("?d", body);
        assertOnce("?a", body);
    }

    /**
     * The internal API uses internalRouting itself.
     */
    @Test
    void responseHandlersOfNestedRoutingRunOnce() {
        final var body = postExpectingOk("/nested");

        assertOnce("<c", body);
        assertOnce("<b", body);
        assertOnce("<a", body);
    }

    private static DestinationInterceptor destination(String url) {
        final var destination = new DestinationInterceptor();
        destination.setUrl(url);
        return destination;
    }

    private static String postExpectingOk(String path) {
        final var response = post(path);
        final var body = response.getBody().asString();
        assertEquals(200, response.getStatusCode(), body);
        return body;
    }

    private static Response post(String path) {
        return given().post("http://localhost:2000" + path);
    }

    private static void assertOnce(String handler, String body) {
        assertEquals(1, body.split(Pattern.quote(handler), -1).length - 1, () -> "%s in %s".formatted(handler, body));
    }
}
