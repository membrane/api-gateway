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
import com.predic8.membrane.core.interceptor.balancer.Cluster;
import com.predic8.membrane.core.interceptor.balancer.LoadBalancingInterceptor;
import com.predic8.membrane.core.interceptor.balancer.Node;
import com.predic8.membrane.core.interceptor.flow.DestinationInterceptor;
import com.predic8.membrane.core.interceptor.rest.REST2SOAPInterceptor;
import com.predic8.membrane.core.interceptor.rewrite.RewriteInterceptor;
import com.predic8.membrane.core.interceptor.rewrite.RewriteInterceptor.Mapping;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.proxies.Target;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePorts;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A backend chosen in the flow of an internal API is called instead of the target, like in an API with a port.
 */
class FlowDestinationInternalRoutingTest extends AbstractInternalServiceRoutingInterceptorTest {

    private final AtomicInteger selfCalls = new AtomicInteger();
    private int port;

    @Override
    protected void configure() throws Exception {
        final var ports = freePorts(4);
        port = ports[0];
        final var flowPort = ports[1];
        final var targetPort = ports[2];
        final var closedPort = ports[3];
        final var flowBackend = "http://localhost:" + flowPort;
        final var targetBackend = "http://localhost:" + targetPort;

        backend("flow", flowPort);
        backend("target", targetPort);

        route("destination", new Target(), destination(flowBackend + "/set"));
        route("destination-target", url(targetBackend), destination(flowBackend + "/set"));
        route("destination-target-host", new Target("localhost", targetPort), destination(flowBackend + "/set"));
        route("destination-return", url(targetBackend), destination(flowBackend + "/set"), answer("internal API"));
        route("balancer", new Target(), balancer(flowPort));
        route("balancer-target", url(targetBackend), balancer(flowPort));
        route("balancer-failover", new Target(), balancer(closedPort, flowPort));
        route("rewriter-absolute", url(targetBackend), rewriter("^/rewriter-absolute/(.*)", flowBackend + "/$1", "rewrite"));

        // Called by another internal API, whose target has no path
        route("chained-rewriter", url("internal://second-rewriter"));
        internal("second-rewriter", url(targetBackend), rewriter("^/chained-rewriter/(.*)", flowBackend + "/$1", "rewrite"));
        route("chained-rewriter-any", url("internal://second-rewriter-any"));
        internal("second-rewriter-any", url(targetBackend), rewriter("^/(.*)", flowBackend + "/$1", "rewrite"));
        route("chained-destination", url("internal://second-destination"));
        internal("second-destination", new Target(), captureRoutingTestInterceptor, answer("second"));

        // The flow chooses another internal API
        route("next", url(targetBackend), destination("internal://destination"));
        route("next-target", new Target(), destination("internal://target"));
        route("next-immutable", url(targetBackend), immutableDestination("internal://next"));

        // The flow does not choose a backend
        route("target", url(targetBackend + "/configured"));
        route("rewriter", new Target("localhost", targetPort), rewriter("^/rewriter/(.*)", "/rewritten/$1", null));
        route("path", new Target("localhost", targetPort), immutableDestination("/path-only"));
        route("rest2soap", url(targetBackend + "/configured"), rest2Soap());
        route("rest2soap-url", url(targetBackend), rest2Soap());
        route("rest2soap-host", new Target("localhost", targetPort), rest2Soap());
        final var urlAndHost = new Target("localhost", flowPort);
        urlAndHost.setUrl(targetBackend);
        route("rest2soap-url-host", urlAndHost, rest2Soap());

        // Called by its id, the flow names the same API by its name
        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", "/self/.*", port));
            api.getTarget().setUrl("internal://self");
        });
        internal(api -> {
            api.setId("self");
            api.setName("Self-API");
            api.add(count(selfCalls), destination("internal://Self-API/v2"));
            api.setTarget(new Target("localhost", targetPort));
        });

        // For comparison, an API with a port
        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", "/normal/.*", port));
            api.add(destination(flowBackend + "/set"));
            api.setTarget(url(targetBackend));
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

        internal(name, target, flow);
    }

    private void internal(String name, Target target, Interceptor... flow) throws Exception {
        internal(api -> {
            api.setName(name);
            api.add(flow);
            api.setTarget(target);
        });
    }

    private void backend(String name, int port) throws Exception {
        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", null, port));
            api.add(answer(name));
        });
    }

    @ParameterizedTest
    @CsvSource({
            "/normal/foo,                  flow /set",
            "/destination/foo,             flow /set",
            "/destination-target/foo,      flow /set",
            "/destination-target-host/foo, flow /set",
            "/balancer/foo,                flow /balancer/foo",
            "/balancer-target/foo,         flow /balancer-target/foo",
            "/rewriter-absolute/foo,       flow /foo",
            "/chained-rewriter/foo,        flow /foo",
            "/chained-rewriter-any/foo,    flow /chained-rewriter-any/foo",
            "/next/foo,                    flow /set",
            "/next-target/foo,             target /configured",
            "/next-immutable/foo,          flow /set"
    })
    void backendChosenInTheFlowIsCalled(String path, String expected) {
        assertEquals(expected, get(path));
    }

    @ParameterizedTest
    @CsvSource({
            "/target/foo,             target /configured",
            "/rewriter/foo,           target /rewritten/foo",
            "/path/foo,               target /path/foo",
            "/rest2soap/foo,          target /configured",
            "/rest2soap-url/foo,      target /service",
            "/rest2soap-host/foo,     target /service",
            "/rest2soap-url-host/foo, target /service"
    })
    void targetIsCalledIfTheFlowChoosesNoBackend(String path, String expected) {
        assertEquals(expected, get(path));
    }

    @Test
    void flowRunsOnceIfItNamesItsOwnApi() {
        assertEquals("target /self/foo", get("/self/foo"));
        assertEquals(1, selfCalls.get());
    }

    /**
     * Plugins such as webServer take the request path from the destination.
     */
    @Test
    void destinationOfAChainedApiHasTheRequestPath() {
        get("/chained-destination/foo");
        assertEquals("internal://second-destination/chained-destination/foo", captureRoutingTestInterceptor.destination);
    }

    /**
     * The balancer starts with another node on every call, so one of the calls has to fail over.
     */
    @Test
    void otherNodesOfTheBalancerAreTried() {
        for (var i = 0; i < 2; i++)
            assertEquals("flow /balancer-failover/foo", get("/balancer-failover/foo"));
    }

    @Test
    void noBackendIsCalledIfTheFlowReturns() {
        assertEquals("internal API /destination-return/foo", get("/destination-return/foo"));
    }

    private String get(String path) {
        return given()
            .get("http://localhost:" + port + path)
        .then()
            .statusCode(200)
            .extract().asString();
    }

    private static Target url(String url) {
        final var target = new Target();
        target.setUrl(url);
        return target;
    }

    private static Interceptor destination(String url) {
        final var destination = new DestinationInterceptor();
        destination.setUrl(url);
        return destination;
    }

    private static Interceptor balancer(int... ports) {
        final var cluster = new Cluster(Cluster.DEFAULT_NAME);
        for (final var port : ports)
            cluster.getNodes().add(new Node("localhost", port));
        final var balancer = new LoadBalancingInterceptor();
        balancer.setClusters(List.of(cluster));
        return balancer;
    }

    private static Interceptor rewriter(String from, String to, String action) {
        final var rewriter = new RewriteInterceptor();
        rewriter.getMappings().add(new Mapping(from, to, action));
        return rewriter;
    }

    private static Interceptor rest2Soap() {
        final var mapping = new REST2SOAPInterceptor.Mapping();
        mapping.regex = "/rest2soap.*";
        mapping.soapAction = "";
        mapping.soapURI = "/service";
        mapping.requestXSLT = "classpath:/blz-httpget2soap-request.xsl";
        mapping.responseXSLT = "";
        final var rest2Soap = new REST2SOAPInterceptor();
        rest2Soap.setMappings(List.of(mapping));
        return rest2Soap;
    }

    /**
     * Replaces the destinations with a list that can't be changed, like wsdl2openapi does
     */
    private static Interceptor immutableDestination(String url) {
        return new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                exc.setDestinations(List.of(url));
                return CONTINUE;
            }
        };
    }

    private static Interceptor count(AtomicInteger calls) {
        return new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                calls.incrementAndGet();
                return CONTINUE;
            }
        };
    }

    /**
     * Answers with the label and the path of the request
     */
    private static Interceptor answer(String label) {
        return new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                exc.setResponse(Response.ok("%s %s".formatted(label, exc.getRequest().getUri())).build());
                return Outcome.RETURN;
            }
        };
    }
}
