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

import static io.restassured.RestAssured.*;
import static java.nio.charset.StandardCharsets.*;
import static java.util.Objects.*;
import static org.hamcrest.Matchers.*;

/**
 * Checks the combination of a soapProxy and internalProxy, using "internal://internalProxyName/path/to/the?wsdl".
 * <p>
 */
public class SoapAndInternalProxyTest {

    Router router;

    @BeforeEach
    void setup() {
        router = new TestRouter();
    }

    @AfterEach
    void teardown() {
        router.stop();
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
        ip.getFlow().add(new SampleSoapServiceInterceptor());
        return ip;
    }

    private Proxy createSoapProxy(String path) {
        SOAPProxy sp = new SOAPProxy();
        sp.setPort(3047);
        sp.setWsdl("internal://soapbackend/cities?wsdl");
        if (path != null)
            sp.setPath(new Path(false, path));
        return sp;
    }
}
