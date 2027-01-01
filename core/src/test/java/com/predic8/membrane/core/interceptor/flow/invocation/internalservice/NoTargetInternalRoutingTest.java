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
import org.junit.jupiter.api.*;

import static com.predic8.membrane.core.interceptor.flow.invocation.FlowTestInterceptors.*;
import static io.restassured.RestAssured.*;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The flow of the internal API orders ends without a response, and orders has no target.
 */
class NoTargetInternalRoutingTest extends AbstractInternalServiceRoutingInterceptorTest {

    private final CaptureAbortionReasonInterceptor captureAbortionReason = new CaptureAbortionReasonInterceptor();

    @Override
    protected void configure() throws Exception {
        api(api -> {
            api.setId("direct");
            api.setKey(new ServiceProxyKey("*", "*", "/direct", 2000));
            api.add(A);
            api.getTarget().setUrl("internal://orders");
        });

        api(api -> {
            api.setId("indirect");
            api.setKey(new ServiceProxyKey("*", "*", "/indirect", 2000));
            api.add(A);
            api.getTarget().setUrl("internal://middle");
        });

        api(api -> {
            api.setId("routed-in-flow");
            api.setKey(new ServiceProxyKey("*", "*", "/routed-in-flow", 2000));
            api.add(destination("internal://orders"), new InternalRoutingInterceptor());
        });

        api(api -> {
            api.setId("routed-in-flow-with-return");
            api.setKey(new ServiceProxyKey("*", "*", "/with-return", 2000));
            api.add(A, destination("internal://orders"), new InternalRoutingInterceptor(), D, RETURN);
        });

        api(api -> {
            api.setId("destination-after-routing");
            api.setKey(new ServiceProxyKey("*", "*", "/destination-after-routing", 2000));
            api.add(destination("internal://orders"), new InternalRoutingInterceptor(), destination("/backend"));
        });

        internal(api -> {
            api.setId("middle");
            api.add(B);
            api.getTarget().setUrl("internal://orders");
        });

        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", "/empty-host", 2000));
            api.add(A);
            api.getTarget().setUrl("internal://empty-host");
        });

        internal(api -> {
            api.setId("empty-host");
            api.add(C, captureAbortionReason);
            api.getTarget().setHost("");
        });

        internal(api -> {
            api.setId("orders");
            api.add(C, captureAbortionReason);
        });
    }

    @Test
    void calledByApi() {
        assertNoTarget("/direct", "}?c?a");
    }

    @Test
    void calledByInternalApi() {
        assertNoTarget("/indirect", "}?c?b?a");
    }

    @Test
    void internalApiWithEmptyTargetHost() {
        assertNoTarget("/empty-host", "}?c?a");
    }

    /**
     * Shared logic in an internal API: the calling flow continues after internalRouting and answers itself.
     */
    @Test
    void callingFlowAnswersAfterInternalRouting() {
        given()
                .post("http://localhost:2000/with-return")
        .then()
                .statusCode(200)
                .body(equalTo(">a>c>d<d<c<a"));
    }

    @Test
    void callingFlowEndsWithoutResponseAfterInternalRouting() {
        given()
                .post("http://localhost:2000/routed-in-flow")
        .then()
                .statusCode(500)
                .body(containsString("The flow of routed-in-flow ended without a response"));
    }

    @Test
    void callingFlowSetsDestinationWithoutHostAfterInternalRouting() {
        given()
                .post("http://localhost:2000/destination-after-routing")
        .then()
                .statusCode(500)
                .body(containsString("'/backend' is not a complete URL"));
    }

    private static DestinationInterceptor destination(String url) {
        final var destination = new DestinationInterceptor();
        destination.setUrl(url);
        return destination;
    }

    /**
     * The body is the problem details document followed by one entry for each abort handler that ran.
     */
    private void assertNoTarget(String path, String abortHandlers) {
        given()
                .post("http://localhost:2000" + path)
        .then()
                .statusCode(500)
                .body(containsString("No target configured"))
                .body(endsWith(abortHandlers));
        assertEquals("http client aborted the REQUEST flow.",
                assertInstanceOf(FlowAbortedException.class, captureAbortionReason.reason).getMessage());
    }
}
