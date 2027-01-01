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

import com.predic8.membrane.core.config.security.KeyStore;
import com.predic8.membrane.core.config.security.SSLParser;
import com.predic8.membrane.core.config.security.TrustStore;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.balancer.Cluster;
import com.predic8.membrane.core.interceptor.balancer.LoadBalancingInterceptor;
import com.predic8.membrane.core.interceptor.balancer.Node;
import com.predic8.membrane.core.interceptor.flow.DestinationInterceptor;
import com.predic8.membrane.core.interceptor.lang.SetHeaderInterceptor;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.proxies.Target;
import com.predic8.membrane.core.schedule.Schedule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import static com.predic8.membrane.core.exchange.Exchange.SNI_SERVER_NAME;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePorts;
import static com.predic8.membrane.core.util.text.SerializationUtil.Serialization.TEXT;
import static io.restassured.RestAssured.given;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * ssl in the target of an internal API is used for the backend of that API, like in an API with a port. Only an API
 * with a port passes it on to the next API.
 */
class TargetSslInternalRoutingTest extends AbstractInternalServiceRoutingInterceptorTest {

    private int port;

    /**
     * Answer of the backend and server name for every scheduled call
     */
    private final BlockingQueue<String> scheduledCalls = new LinkedBlockingQueue<>();

    private final Schedule schedule = new Schedule();

    @AfterEach
    void stopSchedule() {
        schedule.stop(); // TestRouter does not stop it
    }

    @Override
    protected void configure() throws Exception {
        final var ports = freePorts(3);
        port = ports[0];
        final var tlsPort = ports[1];
        final var plainPort = ports[2];

        backend("plain", plainPort, null);
        backend("tls", tlsPort, serverSsl());

        route("host", null, target("localhost", tlsPort, clientSsl(null)));
        route("url", null, target("https://localhost:" + tlsPort, clientSsl(null)));

        // The settings of an internal API are not used for the backend of the next one
        route("chain", null, target("internal://plain-backend", clientSsl("first")));
        internal("plain-backend", target("http://localhost:" + plainPort, null));

        // The flow chooses another backend than the target
        route("flow-https", null, target("localhost", plainPort, clientSsl(null)), destination("https://localhost:" + tlsPort));
        route("flow-http", null, target("localhost", tlsPort, clientSsl(null)), destination("http://localhost:" + plainPort));
        route("flow-internal", null, target("localhost", tlsPort, clientSsl(null)), destination("internal://plain-backend"));

        // The same in an API with a port
        regular("regular-flow-http", target("https://localhost:" + tlsPort, clientSsl(null)), destination("http://localhost:" + plainPort));
        regular("regular-flow-https", target("https://localhost:" + plainPort, clientSsl(null)), destination("https://localhost:" + tlsPort));
        regular("regular-flow-internal", target("https://localhost:" + tlsPort, clientSsl(null)), destination("internal://plain-backend"));
        regular("regular-flow-balancer", target("localhost", plainPort, clientSsl(null)), balancer(tlsPort));
        final var template = target("${header.backend}", clientSsl(null));
        template.setEscaping(TEXT);
        regular("regular-template", template, setHeader("backend", "http://localhost:" + plainPort));

        // Without own settings, the ones of the calling API are used
        route("caller", clientSsl(null), target("localhost", tlsPort, null));
        route("caller-chain", clientSsl(null), target("internal://tls-backend", clientSsl("first")));
        internal("tls-backend", target("https://localhost:" + tlsPort, null));
        route("caller-http", clientSsl(null), target("http://localhost:" + plainPort, null));

        // The settings of a regular API are used for the backend of the next one
        routeOverRegularApi("regular", null, clientSsl(null), target("http://localhost:" + plainPort, null));
        routeOverRegularApi("regular-host", null, clientSsl(null), target("localhost", tlsPort, null));
        routeOverRegularApi("regular-https", null, clientSsl(null), target("https://localhost:" + tlsPort, null));

        // The answer is the server name that is used for the backend
        route("name", null, target("localhost", tlsPort, clientSsl("own")), serverName());
        route("name-caller", clientSsl("caller"), target("localhost", tlsPort, null), serverName());
        route("name-own", clientSsl("caller"), target("localhost", tlsPort, clientSsl("own")), serverName());
        route("name-none", clientSsl("caller"), target("localhost", tlsPort, clientSsl(null)), serverName());
        route("name-chain", clientSsl("caller"), target("internal://name-last", clientSsl("own")));
        internal("name-last", target("localhost", tlsPort, null), serverName());
        routeOverRegularApi("name-regular", clientSsl("caller"), clientSsl("regular"), target("localhost", tlsPort, null), serverName());
        // Set by the flow of an internal API without own settings
        route("name-flow", null, target("internal://name-last", null), setServerName("flow"));

        // A schedule starts with the internal API, there is no calling API
        scheduled("scheduled", target("internal://scheduled-last", clientSsl("scheduled")));
        internal("scheduled-last", target("http://localhost:" + plainPort, null), recordScheduledCall());
    }

    private void scheduled(String name, Target target) throws Exception {
        schedule.setInterval("PT0.1S");
        internal(api -> {
            api.setName(name);
            api.setSchedule(schedule);
            api.setTarget(target);
        });
    }

    /**
     * Routes /name/... to internal://name
     */
    private void route(String name, SSLParser callerSsl, Target target, Interceptor... flow) throws Exception {
        caller(name, callerSsl);
        internal(name, target, flow);
    }

    /**
     * Routes /name/... to the API name with a port, and from there to internal://name-last
     */
    private void routeOverRegularApi(String name, SSLParser callerSsl, SSLParser regularSsl, Target target, Interceptor... flow) throws Exception {
        caller(name, callerSsl);
        api(api -> {
            api.setName(name);
            api.setKey(new ServiceProxyKey("*", "*", "/only-called-internally/" + name, port));
            api.setTarget(target("internal://" + name + "-last", regularSsl));
        });
        internal(name + "-last", target, flow);
    }

    /**
     * Answers /name/... with an API that has a port
     */
    private void regular(String name, Target target, Interceptor... flow) throws Exception {
        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", "/" + name + "/.*", port));
            api.add(flow);
            api.setTarget(target);
        });
    }

    private void caller(String name, SSLParser ssl) throws Exception {
        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", "/" + name + "/.*", port));
            api.setTarget(target("internal://" + name, ssl));
        });
    }

    private void internal(String name, Target target, Interceptor... flow) throws Exception {
        internal(api -> {
            api.setName(name);
            api.add(flow);
            api.setTarget(target);
        });
    }

    private void backend(String answer, int port, SSLParser ssl) throws Exception {
        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", null, port));
            api.setSslInboundParser(ssl);
            api.add(new AbstractInterceptor() {
                @Override
                public Outcome handleRequest(Exchange exc) {
                    exc.setResponse(Response.ok(answer).build());
                    return RETURN;
                }
            });
        });
    }

    @ParameterizedTest
    @CsvSource({
            "host,          tls",
            "url,           tls",
            "chain,         plain",
            "flow-https,    tls",
            "flow-http,     plain",
            "flow-internal, plain",
            "caller,        tls",
            "caller-http,   plain",
            "caller-chain,  tls",
            "regular,       plain",
            "regular-host,  tls",
            "regular-https, tls",
            "regular-flow-http,     plain",
            "regular-flow-https,    tls",
            "regular-flow-internal, plain",
            "regular-flow-balancer, tls",
            "regular-template,      plain"
    })
    void backendIsCalled(String name, String expected) {
        assertEquals(expected, get(name));
    }

    @ParameterizedTest
    @CsvSource({
            "name,         own",
            "name-caller,  caller",
            "name-own,     own",
            "name-none,    none",
            "name-chain,   caller",
            "name-regular, regular",
            "name-flow,    flow"
    })
    void serverName(String name, String expected) {
        assertEquals(expected, get(name));
    }

    @Test
    void scheduledApi() throws Exception {
        assertEquals("plain, server name: none", scheduledCalls.poll(10, SECONDS));
    }

    private String get(String name) {
        return given()
            .get("http://localhost:" + port + "/" + name + "/foo")
        .then()
            .statusCode(200)
            .extract().asString();
    }

    private static Target target(String url, SSLParser ssl) {
        final var target = new Target();
        target.setUrl(url);
        target.setSslParser(ssl);
        return target;
    }

    private static Target target(String host, int port, SSLParser ssl) {
        final var target = new Target(host, port);
        target.setSslParser(ssl);
        return target;
    }

    private static SSLParser clientSsl(String serverName) {
        final var trustStore = new TrustStore();
        trustStore.setLocation("classpath:/ssl-rsa-pub.keystore");
        trustStore.setPassword("secret");
        final var ssl = new SSLParser();
        ssl.setTrustStore(trustStore);
        ssl.setEndpointIdentificationAlgorithm("");
        ssl.setServerName(serverName);
        return ssl;
    }

    private static SSLParser serverSsl() {
        final var keyStore = new KeyStore();
        keyStore.setLocation("classpath:/ssl-rsa.keystore");
        keyStore.setKeyPassword("secret");
        final var ssl = new SSLParser();
        ssl.setKeyStore(keyStore);
        return ssl;
    }

    private static Interceptor destination(String url) {
        final var destination = new DestinationInterceptor();
        destination.setUrl(url);
        return destination;
    }

    private static Interceptor balancer(int port) {
        final var cluster = new Cluster(Cluster.DEFAULT_NAME);
        cluster.getNodes().add(new Node("localhost", port));
        final var balancer = new LoadBalancingInterceptor();
        balancer.setClusters(List.of(cluster));
        return balancer;
    }

    private static Interceptor setHeader(String name, String value) {
        final var setHeader = new SetHeaderInterceptor();
        setHeader.setFieldName(name);
        setHeader.setValue(value);
        return setHeader;
    }

    private static Interceptor serverName() {
        return new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                exc.setResponse(Response.ok(getServerName(exc)).build());
                return RETURN;
            }
        };
    }

    private static Interceptor setServerName(String serverName) {
        return new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                exc.setProperty(SNI_SERVER_NAME, serverName);
                return CONTINUE;
            }
        };
    }

    private Interceptor recordScheduledCall() {
        return new AbstractInterceptor() {
            @Override
            public Outcome handleResponse(Exchange exc) {
                scheduledCalls.add("%s, server name: %s".formatted(exc.getResponse().getBodyAsStringDecoded(), getServerName(exc)));
                return CONTINUE;
            }
        };
    }

    private static String getServerName(Exchange exc) {
        final var serverName = exc.getProperty(SNI_SERVER_NAME, String.class);
        return serverName != null ? serverName : "none";
    }
}
