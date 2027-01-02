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

package com.predic8.membrane.core.interceptor.flow.invocation.internalservice;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.rewrite.RewriteInterceptor;
import com.predic8.membrane.core.interceptor.rewrite.RewriteInterceptor.Mapping;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.proxies.Target;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.flow.invocation.FlowTestInterceptors.RETURN;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePorts;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * An internal API builds the address of its backend like an API with a port does.
 */
class TargetUrlInternalRoutingTest extends AbstractInternalServiceRoutingInterceptorTest {

    private final CaptureAbortionReasonInterceptor captureAbortionReason = new CaptureAbortionReasonInterceptor();

    private int port;

    @Override
    protected void configure() throws Exception {
        final var ports = freePorts(2);
        port = ports[0];
        final var backend = "http://localhost:" + ports[1];

        route("host", new Target("localhost", ports[1]));
        route("url", url(backend));
        route("url-slash", url(backend + "/"));
        route("url-path", url(backend + "/fixed?x=1"));
        route("internal", url("internal://url"));
        route("internal-slash", url("internal://url/"));
        route("internal-path", url("internal://url/fixed"));
        route("rewriter", url(backend), rewriter());
        route("return", url(backend), setUri("/not a uri"), RETURN);
        route("invalid-host", new Target("localhost", ports[1]), captureAbortionReason, setUri("/orders/a b"));
        route("invalid-url", url(backend), captureAbortionReason, setUri("/orders/a b"));
        route("invalid-internal", url("internal://url"), captureAbortionReason, setUri("/orders/a b"));
        route("redirect-url", url(backend), redirect(backend + "/moved"));
        route("redirect-host", new Target("localhost", ports[1]), redirect(backend + "/moved"));

        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", null, ports[1]));
            api.add(captureRoutingTestInterceptor, RETURN);
        });
    }

    /**
     * Routes /name/... to internal://name
     */
    private void route(String name, Target target, Interceptor... flow) throws Exception {
        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", "/" + name + "/.*", port));
            api.getTarget().setUrl("internal://" + name);
        });

        internal(api -> {
            api.setName(name);
            api.add(flow);
            api.setTarget(target);
        });
    }

    @ParameterizedTest
    @CsvSource({
            "/host/foo,           /host/foo",
            "/url/foo,            /url/foo",
            "/url-slash/foo,      /url-slash/foo",
            "/url-path/foo,       /fixed?x=1",
            "/internal/foo,       /internal/foo",
            "/internal-slash/foo, /internal-slash/foo",
            "/internal-path/foo,  /fixed",
            "/rewriter/foo,       /rewritten/foo",
            "/url/foo?q=1,        /url/foo?q=1",
            "/url-path/foo?q=1,   /fixed?x=1"
    })
    void backendGetsPath(String requested, String expected) {
        assertEquals(200, call(requested));
        assertEquals(expected, captureRoutingTestInterceptor.uri);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/url/a%20b",
            "/url/a%25b",
            "/url/a%3Fb",
            "/url/a%23b",
            "/url/%C3%BC",
            "/url/a%20b?q=%26",
            "/internal/a%2520b"
    })
    void backendGetsEncodingUnchanged(String uri) {
        assertEquals(200, call(uri));
        assertEquals(uri, captureRoutingTestInterceptor.uri);
    }

    @Test
    void addressIsNotNeededIfTheFlowReturns() {
        assertEquals(200, call("/return/foo"));
        assertNull(captureRoutingTestInterceptor.uri);
    }

    /**
     * Same answer as from an API with a port, see DispatchingInterceptor
     */
    @ParameterizedTest
    @ValueSource(strings = {"/invalid-host/foo", "/invalid-url/foo", "/invalid-internal/foo"})
    void invalidRequestUriSetInTheFlowIsRejected(String path) {
        given()
            .get("http://localhost:" + port + path)
        .then()
            .statusCode(400)
            .body("title", equalTo("Request path contains an invalid character."))
            .body("path", equalTo("/orders/a b"));
        assertNull(captureRoutingTestInterceptor.uri);
        assertInstanceOf(IllegalArgumentException.class, captureAbortionReason.reason);
    }

    /**
     * The client can't reach the backend, so a redirect to it has to lead to the gateway, see ReverseProxyingInterceptor
     */
    @ParameterizedTest
    @ValueSource(strings = {"/redirect-url/foo", "/redirect-host/foo"})
    void redirectToTargetLeadsToGatewayIfTheFlowReturns(String path) {
        given()
            .redirects().follow(false)
        .when()
            .get("http://localhost:" + port + path)
        .then()
            .statusCode(307)
            .header("Location", "http://localhost:" + port + "/moved");
    }

    private int call(String path) {
        return given().urlEncodingEnabled(false).get("http://localhost:" + port + path).statusCode();
    }

    private static Target url(String url) {
        final var target = new Target();
        target.setUrl(url);
        return target;
    }

    private static RewriteInterceptor rewriter() {
        final var rewriter = new RewriteInterceptor();
        rewriter.getMappings().add(new Mapping("^/rewriter/(.*)", "/rewritten/$1", null));
        return rewriter;
    }

    private static Interceptor redirect(String location) {
        return new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                exc.setResponse(Response.redirect(location).build());
                return Outcome.RETURN;
            }
        };
    }

    private static Interceptor setUri(String uri) {
        return new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                exc.getRequest().setUri(uri);
                return CONTINUE;
            }
        };
    }
}
