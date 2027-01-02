/* Copyright 2009, 2021 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.soap;

import com.predic8.membrane.core.config.*;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.interceptor.server.*;
import com.predic8.membrane.core.proxies.AbstractServiceProxy.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.router.*;
import org.jetbrains.annotations.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.io.*;
import java.util.*;

import static io.restassured.RestAssured.*;
import static java.nio.charset.StandardCharsets.*;
import static java.util.Objects.*;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Checks the combination of a soapProxy and internalProxy, using "internal://internalProxyName/path/to/the?wsdl".
 * <p>
 */
public class SoapAndInternalProxyTest {

    Router router;

    /**
     * Separate router: the backend has to listen already while the soapProxy loads its WSDL through it.
     */
    Router backendRouter;

    private final List<String> internalApiPostUris = new ArrayList<>();

    @BeforeEach
    void setup() {
        router = new TestRouter();
    }

    @AfterEach
    void teardown() {
        router.stop();
        if (backendRouter != null)
            backendRouter.stop();
    }

    @Test
    void test() throws Exception {
        router.add(createInternalProxy());
        router.add(createServiceProxyWithWSDLInterceptors());
        router.start();
        runCheck();
    }

    @ParameterizedTest
    @CsvSource({
            ",           /cities",
            "/my-cities, /my-cities"
    })
    void soapProxyWithWsdlFromInternalProxy(String configuredPath, String requestPath) throws Exception {
        router.add(createSampleSoapInternalProxy());
        router.add(createSoapProxy(configuredPath));
        router.start();

        // @formatter:off
        given()
            .body(getBody())
            .contentType("text/xml")
            .post("http://localhost:3047" + requestPath)
        .then()
            .statusCode(200)
            .body("Envelope.Body.getCityResponse.country", equalTo("Germany"));
        // @formatter:on

        assertEquals(List.of("/cities"), internalApiPostUris);
    }

    @Test
    void httpsSoapAddressDoesNotEnableTlsForPlainHttpTargetOfInternalProxy() throws Exception {
        startBackend(new ArrayList<>());
        router.add(createForwardingInternalProxyWithHttpsSoapAddress());
        router.add(createSoapProxy(null));
        router.start();

        // @formatter:off
        given()
            .body(getBody())
            .contentType("text/xml")
            .post("http://localhost:3047/cities")
        .then()
            .statusCode(200)
            .body("Envelope.Body.getCityResponse.country", equalTo("Germany"));
        // @formatter:on
    }

    @Test
    void configuredTargetUrlIsNotReplacedByInternalWsdl() throws Exception {
        final var backendPostUris = new ArrayList<String>();
        startBackend(backendPostUris);
        router.add(createSampleSoapInternalProxy());
        final var soapProxy = createSoapProxy(null);
        soapProxy.getTarget().setUrl("http://localhost:3048/configured");
        router.add(soapProxy);
        router.start();

        // @formatter:off
        given()
            .body(getBody())
            .contentType("text/xml")
            .post("http://localhost:3047/cities")
        .then()
            .statusCode(200)
            .body("Envelope.Body.getCityResponse.country", equalTo("Germany"));
        // @formatter:on

        assertEquals(List.of("/configured"), backendPostUris);
        assertEquals(List.of(), internalApiPostUris);
    }

    /**
     * As with every target URL without a path, the request path is appended.
     */
    @ParameterizedTest
    @CsvSource({
            "internal://soapbackend?wsdl,            , /cities",
            "internal://soapbackend/?wsdl,           , /cities",
            "internal://soapbackend/?wsdl, /my-cities, /my-cities"
    })
    void internalWsdlWithoutPathUsesPathOfSoapAddress(String wsdl, String configuredPath, String requestPath) throws Exception {
        final var backendPostUris = new ArrayList<String>();
        startBackend(backendPostUris);
        router.add(createForwardingInternalProxyWithHttpsSoapAddress());
        final var soapProxy = createSoapProxy(configuredPath);
        soapProxy.setWsdl(wsdl);
        router.add(soapProxy);
        router.start();

        // @formatter:off
        given()
            .body(getBody())
            .contentType("text/xml")
            .post("http://localhost:3047" + requestPath)
        .then()
            .statusCode(200)
            .body("Envelope.Body.getCityResponse.country", equalTo("Germany"));
        // @formatter:on

        assertEquals(List.of("/cities"), backendPostUris);
    }

    private void runCheck() throws Exception {

        // @formatter:off
        given()
            .get("http://localhost:3047/b?wsdl")
        .then()
            .body("definitions.service.port.address.@location", equalTo("https://a.b.local/"));

        given()
            .body(getBody())
            .post("http://localhost:3047")
        .then()
            .body("Envelope.Body.getCityResponse.country", equalTo("Germany"));
        // @formatter:on
    }

    private @NotNull String getBody() throws IOException {
        return new String(requireNonNull(this.getClass().getResourceAsStream("/get-city.xml")).readAllBytes(), UTF_8);
    }

    private Proxy createInternalProxy() {
        InternalProxy ip = new InternalProxy();
        ip.setName("int");
        ip.getFlow().add(new SampleSoapServiceInterceptor());
        ip.setTarget(new Target("localhost", 9501));
        return ip;
    }

    private Proxy createServiceProxyWithWSDLInterceptors() {
        ServiceProxy sp = new ServiceProxy();
        sp.setPort(3047);
        Target target = new Target();
        target.setUrl("internal://int");
        sp.setTarget(target);

        WSDLInterceptor e = new WSDLInterceptor();
        e.setPort("443");
        e.setProtocol("https");
        e.setHost("a.b.local");
        sp.getFlow().add(e);

        WSDLPublisherInterceptor publisher = new WSDLPublisherInterceptor();
        publisher.setWsdl("internal://int/?wsdl");
        sp.getFlow().add(publisher);
        return sp;
    }

    private Proxy createSampleSoapInternalProxy() {
        InternalProxy ip = new InternalProxy();
        ip.setName("soapbackend");
        ip.getFlow().add(recordPostUris(internalApiPostUris));
        ip.getFlow().add(new SampleSoapServiceInterceptor());
        return ip;
    }

    /**
     * Serves a WSDL with an https soap:address and forwards everything else to the plain HTTP backend.
     */
    private Proxy createForwardingInternalProxyWithHttpsSoapAddress() throws IOException {
        final var ip = new InternalProxy();
        ip.setName("soapbackend");
        final var wsdl = new String(requireNonNull(this.getClass().getResourceAsStream("/wsdl/city.wsdl")).readAllBytes(), UTF_8)
                .replace("http://localhost:2000/cities", "https://localhost:3048/cities");
        ip.getFlow().add(new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                if (!exc.getRequest().isGETRequest())
                    return Outcome.CONTINUE;
                exc.setResponse(Response.ok().contentType("text/xml").body(wsdl).build());
                return Outcome.RETURN;
            }
        });
        ip.setTarget(new Target("localhost", 3048));
        return ip;
    }

    private void startBackend(List<String> postUris) throws Exception {
        final var backend = new ServiceProxy();
        backend.setPort(3048);
        backend.getFlow().add(recordPostUris(postUris));
        backend.getFlow().add(new SampleSoapServiceInterceptor());
        backendRouter = new TestRouter();
        backendRouter.add(backend);
        backendRouter.start();
    }

    private Interceptor recordPostUris(List<String> uris) {
        return new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                if (exc.getRequest().isPOSTRequest())
                    uris.add(exc.getRequest().getUri());
                return Outcome.CONTINUE;
            }
        };
    }

    private SOAPProxy createSoapProxy(String path) {
        SOAPProxy sp = new SOAPProxy();
        sp.setPort(3047);
        sp.setWsdl("internal://soapbackend/cities?wsdl");
        if (path != null)
            sp.setPath(new Path(false, path));
        return sp;
    }
}
