/* Copyright 2024 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.proxies;

import com.predic8.membrane.core.config.Path;
import com.predic8.membrane.core.config.security.KeyStore;
import com.predic8.membrane.core.config.security.SSLParser;
import com.predic8.membrane.core.config.security.TrustStore;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.SpringInterceptor;
import com.predic8.membrane.core.interceptor.authentication.BasicAuthenticationInterceptor;
import com.predic8.membrane.core.interceptor.authentication.session.StaticUserDataProvider;
import com.predic8.membrane.core.interceptor.chain.ChainInterceptor;
import com.predic8.membrane.core.interceptor.flow.IfInterceptor;
import com.predic8.membrane.core.interceptor.flow.ReturnInterceptor;
import com.predic8.membrane.core.interceptor.schemavalidation.ValidatorInterceptor;
import com.predic8.membrane.core.interceptor.server.WebServerInterceptor;
import com.predic8.membrane.core.interceptor.templating.StaticInterceptor;
import com.predic8.membrane.core.openapi.serviceproxy.APIProxy;
import com.predic8.membrane.core.openapi.serviceproxy.APIProxyKey;
import com.predic8.membrane.core.openapi.util.OpenAPITestUtils;
import com.predic8.membrane.core.router.DefaultRouter;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.transport.http.client.AuthenticationConfiguration;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.transport.http.client.ProxyConfiguration;
import com.predic8.membrane.core.util.ConfigurationException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.support.GenericApplicationContext;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.TrustManagerFactory;
import javax.xml.transform.TransformerFactory;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import static com.predic8.membrane.core.http.Header.AUTHORIZATION;
import static com.predic8.membrane.core.http.MimeType.TEXT_XML;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.router.YamlRouterBootstrap.loadIntoRouter;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePorts;
import static io.restassured.RestAssured.given;
import static io.restassured.filter.log.LogDetail.ALL;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.Files.copy;
import static java.nio.file.Files.createDirectory;
import static java.nio.file.Files.writeString;
import static java.util.Collections.synchronizedMap;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class SOAPProxyTest {

    static final String IMPORT = "<xsd:import namespace=\"http://example.com/%d\" schemaLocation=\"%s\"/>";
    static final String INCLUDE = "<xsd:include id=\"i%d\" schemaLocation=\"%s\"/>";
    static final String SCHEMATRON = """
            <schema xmlns="http://www.ascc.net/xml/schematron">
                <pattern name="Order">
                    <rule context="order">
                        <assert test="item">An order must contain an item.</assert>
                    </rule>
                </pattern>
            </schema>
            """;
    static final String TWO_SERVICES = "classpath:/ws/two-separated-services.wsdl";
    static final String ALICE = "Basic YWxpY2U6c2VjcmV0";

    Router router;
    Router metadataRouter;

    SOAPProxy proxy;
    int port, backendPort, metadataPort, wsdlPort, otherPort;

    final AtomicReference<String> backendUri = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        router = new DefaultRouter();
        // Ports picked later could be the same as one of these, which are not bound until the router starts.
        int[] ports = freePorts(5);
        port = ports[0];
        backendPort = ports[1];
        metadataPort = ports[2];
        wsdlPort = ports[3];
        otherPort = ports[4];
        proxy = new SOAPProxy();
        proxy.setPort(port);

        APIProxy backend = new APIProxy();
        backend.setKey(new APIProxyKey(backendPort));
        backend.getFlow().add(new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                backendUri.set(exc.getRequest().getUri());
                return super.handleRequest(exc);
            }
        });
        StaticInterceptor e = new StaticInterceptor();
        e.setSrc("<foo></foo>");
        e.setContentType(TEXT_XML);
        backend.getFlow().add(e);
        backend.getFlow().add(new ReturnInterceptor());
        router.add(backend);
    }

    @AfterEach
    void shutDown() {
        router.stop();
        if (metadataRouter != null)
            metadataRouter.stop();
    }

    @Test
    void parseWSDL() throws Exception {
        proxy.setWsdl("classpath:/ws/cities.wsdl");
        router.add(proxy);
        router.start();
    }

    @Test
    void parseWSDLWithMultiplePortsPerService() throws Exception {
        proxy.setWsdl("classpath:/blz-service.wsdl");
        router.add(proxy);
        router.start();
    }

    @Test
    void parseWSDLWithMultipleServices() throws Exception {
        proxy.setWsdl("classpath:/ws/cities-2-services.wsdl");
        proxy.setServiceName("CityServiceA");
        router.add(proxy);
        router.start();
    }

    @Test
    void parseWSDLWithMultipleServicesForAGivenServiceA() throws Exception {
        proxy.setServiceName("CityServiceA");
        proxy.setWsdl("classpath:/ws/cities-2-services.wsdl");
        router.add(proxy);
        router.start();
    }

    @Test
    void abstractWSDL() throws Exception {
        proxy.setWsdl("classpath:/ws/abstract-service-no-binding.wsdl");
        router.add(proxy);
        assertThrows(ConfigurationException.class,
                () -> router.start());
    }

    @Test
    void aPortWithoutAddressIsAConfigurationError() throws Exception {
        proxy.setWsdl("classpath:/ws/port-without-address.wsdl");
        router.add(proxy);

        var e = assertThrows(ConfigurationException.class, () -> router.start());
        assertTrue(e.getMessage().contains("@location"), e.getMessage());
    }

    @Test
    void aPortWithAnEmptyLocationIsAConfigurationError() throws Exception {
        proxy.setWsdl("classpath:/ws/port-empty-location.wsdl");
        router.add(proxy);

        var e = assertThrows(ConfigurationException.class, () -> router.start());
        assertTrue(e.getMessage().contains("@location"), e.getMessage());
    }

    @Test
    void theExplorerListsAPortWithoutAddress() throws Exception {
        proxy.setWsdl("classpath:/ws/navigation.wsdl");
        router.add(proxy);
        router.start();

        // @formatter: off
        given().when()
                .get("http://localhost:" + port + "/order")
                .then()
                .log().ifValidationFails(ALL)
                .statusCode(200)
                .body(containsString("OrderPortWithoutAddress"));
        // @formatter: on
    }

    @Test
    void parseWSDLWithMultipleServicesForAGivenServiceB() throws Exception {
        proxy.setServiceName("CityServiceB");
        proxy.setWsdl("classpath:/ws/cities-2-services.wsdl");
        router.add(proxy);
        router.start();

        // SOAP initialization reads the target port from the shared WSDL fixture.
        proxy.getTarget().setPort(backendPort);

        // @formatter: off
        given().when()
                .body(OpenAPITestUtils.getResourceAsStream(this, "/soap-sample/soap-request-bonn.xml"))
                .post("http://localhost:" + port + "/city-service")
                .then()
                .log().ifValidationFails(ALL)
                .statusCode(200)
                .contentType(TEXT_XML);
        // @formatter: on
    }

    @Test
    void parseWSDLWithMultipleServicesForAWrongService() {
        proxy.setServiceName("WrongService");
        proxy.setWsdl("classpath:/ws/cities-2-services.wsdl");

        assertThrows(ConfigurationException.class, () -> {
            router.add(proxy);
            router.start();
        });
    }

    /**
     * Every request that routing sends to the soapProxy reaches the endpoint path from the WSDL, whatever duplicate
     * slashes or path parameters the request contains.
     */
    @ParameterizedTest
    @CsvSource({
            "/eu/soap,      /eu/soap,                /services/cities",
            "/eu/soap,      /eu//soap,               /services/cities",
            "/eu/soap,      //eu/soap,               /services/cities",
            "/eu/soap,      /eu;x=1/soap,            /services/cities",
            "/eu/soap,      /eu/soap?wsdl=1,         /services/cities?wsdl=1",
            "/eu/soap,      /eu/soap;jsessionid=1,   /services/cities;jsessionid=1",
            "/eu/soap,      /eu/soap/orders,         /services/cities/orders",
            "/eu//soap,     /eu/soap,                /services/cities",
            "/eu//soap,     /eu//soap,               /services/cities",
            "/eu;v=1/soap,  /eu/soap,                /services/cities",
            "/eu;v=1/soap,  /eu;v=1/soap,            /services/cities",
    })
    void theConfiguredPathIsRewrittenToTheEndpointPath(String configuredPath, String requestPath, String expectedBackendPath) throws Exception {
        proxy.setPath(new Path(false, configuredPath));
        proxy.setWsdl("classpath:/ws/cities.wsdl");
        router.add(proxy);
        router.start();

        // SOAP initialization reads the target port from the shared WSDL fixture.
        proxy.getTarget().setPort(backendPort);

        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + requestPath))
                    .header("Content-Type", TEXT_XML)
                    .POST(HttpRequest.BodyPublishers.ofString("<foo/>"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response.body());
        }
        assertEquals(expectedBackendPath, backendUri.get());
    }

    /**
     * The address in the WSDL is not reachable
     */
    @ParameterizedTest
    @CsvSource({
            "http://localhost:1/services/cities,  ,        /services/cities",
            "https://localhost:1/services/cities, ,        /services/cities",
            "http://localhost:1/services/cities,  /eu/soap, /eu/soap",
            "https://localhost:1/services/cities, /eu/soap, /eu/soap"
    })
    void hostAndPortOfTheTargetAreCalledWithThePathFromTheWsdl(String address, String configuredPath, String requestPath, @TempDir java.nio.file.Path dir) throws Exception {
        proxy.setTarget(new Target("localhost", backendPort));
        assertBackendIsCalled(address, configuredPath, requestPath, dir);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:1/services/cities", "https://localhost:1/services/cities"})
    void theUrlOfTheTargetIsCalled(String address, @TempDir java.nio.file.Path dir) throws Exception {
        proxy.getTarget().setUrl("http://localhost:" + backendPort);
        assertBackendIsCalled(address, null, "/services/cities", dir);
    }

    private void assertBackendIsCalled(String address, String configuredPath, String requestPath, java.nio.file.Path dir) throws Exception {
        if (configuredPath != null)
            proxy.setPath(new Path(false, configuredPath));
        startProxyWithAddress(dir, address);

        // @formatter: off
        given()
                .contentType(TEXT_XML)
                .body("<foo/>")
                .post("http://localhost:" + port + requestPath)
                .then()
                .log().ifValidationFails(ALL)
                .statusCode(200);
        // @formatter: on
        assertEquals("/services/cities", backendUri.get());
    }

    @ParameterizedTest
    @CsvSource({
            "http://wsdl:81/cities,  ,        -1,   false, http,  wsdl,    81",
            "https://wsdl/cities,    ,        -1,   false, https, wsdl,    443",
            "https://wsdl/cities,    ,        -1,   true,  https, wsdl,    443",
            "http://wsdl:81/cities,  backend, 8443, true,  https, backend, 8443",
            "http://wsdl:81/cities,  backend, -1,   true,  https, backend, 443",
            "https://wsdl/cities,    backend, -1,   false, http,  backend, 80"
    })
    void theTargetWinsOverTheAddressInTheWsdl(String address, String host, int targetPort, boolean ssl,
                                              String expectedScheme, String expectedHost, int expectedPort, @TempDir java.nio.file.Path dir) throws Exception {
        final var sslParser = ssl ? new SSLParser() : null;
        proxy.setTarget(new Target(host, targetPort));
        proxy.getTarget().setSslParser(sslParser);
        startProxyWithAddress(dir, address);

        assertEquals(expectedScheme, proxy.getTargetScheme());
        assertEquals(expectedHost, proxy.getTargetHost());
        assertEquals(expectedPort, proxy.getTargetPort());
        if (ssl)
            assertSame(sslParser, proxy.getTarget().getSslParser());
    }

    @Test
    void sslOfTheTargetIsRejectedIfTheAddressInTheWsdlIsCalledWithoutTls(@TempDir java.nio.file.Path dir) {
        proxy.getTarget().setSslParser(new SSLParser());

        final var e = assertThrows(ConfigurationException.class, () -> startProxyWithAddress(dir, "HTTP://backend:8443/cities"));
        assertTrue(e.getMessage().contains("http://backend:8443/cities"), e.getMessage());
    }

    @Test
    void aTargetWithAPortButNoHostIsRejected(@TempDir java.nio.file.Path dir) {
        proxy.getTarget().setPort(8080);

        final var e = assertThrows(ConfigurationException.class, () -> startProxyWithAddress(dir, "http://wsdl/cities"));
        assertTrue(e.getMessage().contains("has a port, but no host"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " "})
    void aTargetWithAnEmptyHostIsRejected(String host, @TempDir java.nio.file.Path dir) {
        proxy.setTarget(new Target(host, 8080));

        final var e = assertThrows(ConfigurationException.class, () -> startProxyWithAddress(dir, "http://wsdl/cities"));
        assertTrue(e.getMessage().contains("host of the target"), e.getMessage());
    }

    @Test
    void anEmptyHostIsIgnoredIfTheTargetHasAUrl(@TempDir java.nio.file.Path dir) throws Exception {
        proxy.setTarget(new Target(""));
        proxy.getTarget().setUrl("http://localhost:" + backendPort);
        assertBackendIsCalled("http://localhost:1/services/cities", null, "/services/cities", dir);
    }

    /**
     * init() writes the address into the target. It must not be taken for a configured one in the next init().
     */
    @Test
    void aChangedAddressInTheWsdlIsUsedAfterAReinit(@TempDir java.nio.file.Path dir) throws Exception {
        startProxyWithAddress(dir, "https://first:8443/cities");
        assertEquals("https", proxy.getTargetScheme());

        citiesWsdl(dir, "http://second:8080/cities");
        final var clone = (SOAPProxy) proxy.clone();
        assertEquals("http", clone.getTargetScheme());
        assertEquals("second", clone.getTargetHost());
        assertEquals(8080, clone.getTargetPort());
    }

    @Test
    void aTargetCorrectedAfterAFailedInitIsUsed(@TempDir java.nio.file.Path dir) throws Exception {
        proxy.getTarget().setPort(8080);
        assertThrows(ConfigurationException.class, () -> startProxyWithAddress(dir, "http://wsdl/cities"));

        proxy.getTarget().setHost("backend");
        proxy.init(router);
        assertEquals("backend", proxy.getTargetHost());
        assertEquals(8080, proxy.getTargetPort());
    }

    @Test
    void aTargetReplacedAfterAnInitIsUsed(@TempDir java.nio.file.Path dir) throws Exception {
        startProxyWithAddress(dir, "http://wsdl/cities");
        assertEquals("wsdl", proxy.getTargetHost());

        final var ssl = new SSLParser();
        proxy.setTarget(new Target("backend", 8443));
        proxy.getTarget().setSslParser(ssl);
        proxy.init(router);
        assertEquals("backend", proxy.getTargetHost());
        assertEquals(8443, proxy.getTargetPort());
        assertSame(ssl, proxy.getTargetSSL());
    }

    @Test
    void aTargetWithoutSslReplacingATlsAddressIsCalledWithoutTls(@TempDir java.nio.file.Path dir) throws Exception {
        startProxyWithAddress(dir, "https://wsdl:8443/cities");
        assertEquals("https", proxy.getTargetScheme());

        proxy.setTarget(new Target("backend", 8080));
        proxy.init(router);
        assertEquals("http", proxy.getTargetScheme());
    }

    private void startProxyWithAddress(java.nio.file.Path dir, String address) throws Exception {
        proxy.setWsdl(citiesWsdl(dir, address));
        router.add(proxy);
        router.start();
    }

    /**
     * Writes cities.wsdl with another address and returns its location.
     */
    private static String citiesWsdl(java.nio.file.Path dir, String address) throws IOException {
        final var wsdl = dir.resolve("cities.wsdl");
        try (final var in = SOAPProxyTest.class.getResourceAsStream("/ws/cities.wsdl")) {
            writeString(wsdl, new String(Objects.requireNonNull(in).readAllBytes(), UTF_8)
                    .replace("http://localhost:2001/services/cities", address));
        }
        return wsdl.toUri().toString();
    }

    @Test
    void protectedWsdlIsPublished() throws Exception {
        startProxyForProtectedWsdl();

        // @formatter:off
        given()
            .get("http://localhost:%d/material/ArticleService?wsdl".formatted(port))
        .then()
            .log().ifValidationFails(ALL)
            .statusCode(200)
            .body("definitions.@targetNamespace", equalTo("http://predic8.com/wsdl/material/ArticleService/1/"));
        // @formatter:on
    }

    @Test
    void schemasImportedByAProtectedWsdlArePublished() throws Exception {
        startProxyForProtectedWsdl();

        // @formatter:off
        given()
            .get("http://localhost:%d/material/ArticleService?wsdl".formatted(port))
        .then()
            .statusCode(200);

        given()
            .get("http://localhost:%d/material/ArticleService?xsd=1".formatted(port))
        .then()
            .log().ifValidationFails(ALL)
            .statusCode(200)
            .body("schema.@targetNamespace", equalTo("http://predic8.com/material/1/"));
        // @formatter:on
    }

    @Test
    void theExplorerShowsAProtectedWsdl() throws Exception {
        startProxyForProtectedWsdl();

        // @formatter:off
        given()
            .get("http://localhost:%d/material/ArticleService".formatted(port))
        .then()
            .log().ifValidationFails(ALL)
            .statusCode(200)
            .body(containsString("ArticleService"));
        // @formatter:on
    }

    @Test
    void theValidatorLoadsAProtectedWsdl() throws Exception {
        proxy.getFlow().add(new ValidatorInterceptor());
        startProxyForProtectedWsdl();
        assertTrue(proxy.isActive(), proxy.getErrorState());
    }

    @ParameterizedTest
    @CsvSource({
            "false, name,  200, ''",
            "false, wrong, 500, starting with element 'wrong'",
            "true,  name,  200, ''",
            "true,  wrong, 500, starting with element 'wrong'",
    })
    void aValidatorNestedInIfValidatesAgainstTheWsdlOfTheProxy(boolean inElse, String element, int expectedStatus, String expectedContent) throws Exception {
        proxy.getFlow().add(ifWith(new ValidatorInterceptor(), inElse));
        proxy.getFlow().add(new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                exc.setResponse(Response.ok().build());
                return Outcome.RETURN;
            }
        });
        proxy.setWsdl("classpath:/ws/cities.wsdl");
        router.add(proxy);
        router.start();

        // @formatter:off
        given()
            .contentType(TEXT_XML)
            .body("""
                <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
                    <s:Body>
                        <c:getCity xmlns:c="https://predic8.de/cities"><%1$s>Bonn</%1$s></c:getCity>
                    </s:Body>
                </s:Envelope>""".formatted(element))
            .post("http://localhost:%d/services/cities".formatted(port))
        .then()
            .log().ifValidationFails(ALL)
            .statusCode(expectedStatus)
            .body(containsString(expectedContent));
        // @formatter:on
    }

    /**
     * ServiceA is the first service in the WSDL. Its body element is a, that of ServiceB is b.
     */
    @ParameterizedTest
    @CsvSource({
            "        ,         , a, a, 200",
            "        ,         , a, b, 500",
            "ServiceA,         , a, a, 200",
            "ServiceA,         , a, b, 500",
            "ServiceB,         , b, b, 200",
            "ServiceB,         , b, a, 500",
            "ServiceA, ServiceB, a, b, 200",
            "ServiceA, ServiceB, a, a, 500",
    })
    void aValidatorWithoutASchemaValidatesAgainstTheServiceOfTheProxy(String serviceOfProxy, String serviceOfValidator, String path, String element, int expectedStatus) throws Exception {
        final var validator = new ValidatorInterceptor();
        validator.setServiceName(serviceOfValidator);
        proxy.getFlow().add(validator);
        proxy.getFlow().add(new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                exc.setResponse(Response.ok().build());
                return RETURN;
            }
        });
        proxy.setWsdl(TWO_SERVICES);
        proxy.setServiceName(serviceOfProxy);
        router.add(proxy);
        router.start();

        // @formatter:off
        given()
            .contentType(TEXT_XML)
            .body("""
                <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
                    <s:Body>
                        <%1$s xmlns="https://predic8.de/">1</%1$s>
                    </s:Body>
                </s:Envelope>""".formatted(element))
            .post("http://localhost:%d/services/%s".formatted(port, path))
        .then()
            .log().ifValidationFails(ALL)
            .statusCode(expectedStatus);
        // @formatter:on
    }

    private static IfInterceptor ifWith(ValidatorInterceptor validator, boolean inElse) {
        final var ifInterceptor = new IfInterceptor();
        ifInterceptor.setTest(inElse ? "false" : "true");
        if (inElse)
            ifInterceptor.setElse(List.of(validator));
        else
            ifInterceptor.setFlow(List.of(validator));
        return ifInterceptor;
    }

    @Test
    void aValidatorWithoutASchemaSharedByProxiesWithDifferentWsdlsIsAConfigurationError() {
        final var exception = assertThrows(ConfigurationException.class,
                () -> startTwoProxiesSharingAValidator("classpath:/ws/cities.wsdl", "classpath:/ws/cities-2-services.wsdl"));
        assertTrue(exception.getMessage().contains("cities-2-services.wsdl"), exception.getMessage());
    }

    @Test
    void aValidatorWithoutASchemaCanBeSharedByProxiesWithTheSameWsdl() throws Exception {
        final var second = startTwoProxiesSharingAValidator("classpath:/ws/cities.wsdl", "classpath:/ws/cities.wsdl");
        assertTrue(proxy.isActive(), proxy.getErrorState());
        assertTrue(second.isActive(), second.getErrorState());
    }

    @Test
    void aValidatorWithoutASchemaSharedByProxiesWithDifferentServicesIsAConfigurationError() {
        proxy.setServiceName("ServiceB");
        final var exception = assertThrows(ConfigurationException.class,
                () -> startTwoProxiesSharingAValidator(TWO_SERVICES, TWO_SERVICES));
        assertTrue(exception.getMessage().contains("ServiceA"), exception.getMessage());
        assertTrue(exception.getMessage().contains("ServiceB"), exception.getMessage());
    }

    @Test
    void aValidatorWithAServiceNameCanBeSharedByProxiesWithDifferentServices() throws Exception {
        final var validator = new ValidatorInterceptor();
        validator.setServiceName("ServiceA");
        proxy.setServiceName("ServiceB");
        final var second = startTwoProxiesSharing(validator, TWO_SERVICES, TWO_SERVICES);
        assertTrue(proxy.isActive(), proxy.getErrorState());
        assertTrue(second.isActive(), second.getErrorState());
    }

    /**
     * The first WSDL is good enough for the soapProxy, but not for the validator.
     */
    @Test
    void aValidatorWithoutASchemaCanBeReusedWithAnotherWsdlAfterAFailedInit() throws Exception {
        final var shared = chainWith(new ValidatorInterceptor());
        router.start();

        proxy.setWsdl("classpath:/ws/fault-message-without-part.wsdl");
        proxy.getFlow().add(shared);
        final var exception = assertThrows(ConfigurationException.class, () -> router.add(proxy));
        assertTrue(exception.getMessage().contains("has no part"), exception.getMessage());

        final var replacement = new SOAPProxy();
        replacement.setPort(metadataPort);
        replacement.setWsdl("classpath:/ws/cities.wsdl");
        replacement.getFlow().add(shared);
        router.add(replacement);
        assertTrue(replacement.isActive(), replacement.getErrorState());
    }

    private SOAPProxy startTwoProxiesSharingAValidator(String firstWsdl, String secondWsdl) throws Exception {
        return startTwoProxiesSharing(new ValidatorInterceptor(), firstWsdl, secondWsdl);
    }

    private SOAPProxy startTwoProxiesSharing(ValidatorInterceptor validator, String firstWsdl, String secondWsdl) throws Exception {
        final var shared = chainWith(validator);
        proxy.setWsdl(firstWsdl);
        proxy.getFlow().add(shared);
        final var second = new SOAPProxy();
        second.setPort(metadataPort);
        second.setWsdl(secondWsdl);
        second.getFlow().add(shared);
        router.add(proxy);
        router.add(second);
        router.start();
        return second;
    }

    /**
     * Like a chain in the components, which all APIs that reference it share.
     */
    private static ChainInterceptor chainWith(ValidatorInterceptor validator) {
        final var chain = new ChainInterceptor();
        chain.setFlow(List.of(validator));
        return chain;
    }

    @Test
    void theMetadataServerRequiresAuthentication() throws Exception {
        startMetadataServer();

        // @formatter:off
        given()
            .get("http://localhost:%d/validation/ArticleService.wsdl".formatted(metadataPort))
        .then()
            .statusCode(401);
        // @formatter:on
    }

    private void startProxyForProtectedWsdl() throws Exception {
        startMetadataServer();
        proxy.setWsdl("http://localhost:%d/validation/ArticleService.wsdl".formatted(metadataPort));
        proxy.setWsdlHttpClientConfig(clientConfigWithCredentials());
        router.add(proxy);
        router.start();
    }

    private void startMetadataServer() throws IOException {
        var user = new StaticUserDataProvider.UserConfig();
        user.setUsername("alice");
        user.setPassword("secret");
        var basicAuth = new BasicAuthenticationInterceptor();
        basicAuth.setUsers(List.of(user));

        var webServer = new WebServerInterceptor();
        webServer.setDocBase(Objects.requireNonNull(getClass().getResource("/")).toString());

        var metadata = new APIProxy();
        metadata.setKey(new APIProxyKey(metadataPort));
        metadata.getFlow().add(basicAuth);
        metadata.getFlow().add(webServer);
        metadataRouter = new DefaultRouter();
        metadataRouter.add(metadata);
        metadataRouter.start();
    }

    @ParameterizedTest
    @ValueSource(strings = {IMPORT, INCLUDE})
    void credentialsAreSentOnlyToTheOriginOfTheWsdl(String reference) throws Exception {
        proxy.setWsdlHttpClientConfig(clientConfigWithCredentials());
        assertNull(authorizationSeenByOtherOrigin(reference, List.of()));
    }

    @ParameterizedTest
    @ValueSource(strings = {IMPORT, INCLUDE})
    void credentialsAreSentToCredentialOrigins(String reference) throws Exception {
        proxy.setWsdlHttpClientConfig(clientConfigWithCredentials());
        assertEquals(ALICE, authorizationSeenByOtherOrigin(reference, List.of("http://localhost:%d")));
    }

    @Test
    void globalCredentialsAreSentOnlyToTheOriginOfTheWsdl() throws Exception {
        router.getConfiguration().setHttpClientConfig(clientConfigWithCredentials());
        assertNull(authorizationSeenByOtherOrigin(IMPORT, List.of()));
    }

    @Test
    void globalCredentialsAreSentToCredentialOrigins() throws Exception {
        router.getConfiguration().setHttpClientConfig(clientConfigWithCredentials());
        assertEquals(ALICE, authorizationSeenByOtherOrigin(IMPORT, List.of("http://localhost:%d")));
    }

    @Test
    void globalCredentialsAreNotUsedWithALocalHttpClientConfig() throws Exception {
        final var global = clientConfigWithCredentials();
        global.getAuthentication().setUsername("global");
        router.getConfiguration().setHttpClientConfig(global);
        proxy.setWsdlHttpClientConfig(clientConfigWithCredentials());
        assertNull(authorizationSeenByOtherOrigin(IMPORT, List.of()));
    }

    @Test
    void credentialOriginsWithAWsdlFromAFile(@TempDir java.nio.file.Path dir) throws Exception {
        assertEquals(ALICE, authorizationSeenWithWsdlFromFile(dir, List.of("http://localhost:%d")));
    }

    @Test
    void noCredentialsWithAWsdlFromAFile(@TempDir java.nio.file.Path dir) throws Exception {
        assertNull(authorizationSeenWithWsdlFromFile(dir, List.of()));
    }

    @Test
    void aSchemaOfTheValidatorOnAnotherOriginIsLoadedWithoutCredentials() throws Exception {
        assertNull(authorizationSeenForSchemaOfValidator(List.of()));
    }

    @Test
    void aSchemaOfTheValidatorIsLoadedWithCredentialsFromCredentialOrigins() throws Exception {
        assertEquals(ALICE, authorizationSeenForSchemaOfValidator(List.of("http://localhost:%d")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSchemaOfAValidatorNestedInIfIsLoadedWithoutGlobalCredentials(boolean inElse) throws Exception {
        router.getConfiguration().setHttpClientConfig(clientConfigWithCredentials());
        assertNull(authorizationSeenForSchemaOfNestedValidator(inElse, List.of()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSchemaOfAValidatorNestedInIfIsLoadedWithCredentialsFromCredentialOrigins(boolean inElse) throws Exception {
        proxy.setWsdlHttpClientConfig(clientConfigWithCredentials());
        assertEquals(ALICE, authorizationSeenForSchemaOfNestedValidator(inElse, List.of("http://localhost:%d")));
    }

    @Test
    void aSchemaOfAValidatorReferencedByRefidIsLoadedWithoutGlobalCredentials() throws Exception {
        router.getConfiguration().setHttpClientConfig(clientConfigWithCredentials());
        assertNull(authorizationSeenForSchemaOfReferencedValidator(List.of()));
    }

    @Test
    void aSchemaOfAValidatorReferencedByRefidIsLoadedWithCredentialsFromCredentialOrigins() throws Exception {
        proxy.setWsdlHttpClientConfig(clientConfigWithCredentials());
        assertEquals(ALICE, authorizationSeenForSchemaOfReferencedValidator(List.of("http://localhost:%d")));
    }

    @Test
    void theSchemaOfASharedValidatorIsLoadedWithTheSettingsOfEachApi() throws Exception {
        final var authorization = new AtomicReference<String>();
        metadataRouter = new DefaultRouter();
        metadataRouter.add(metadataServer(wsdlPort, wsdl(wsdlPort, ""), true, null, null));
        metadataRouter.add(metadataServer(otherPort, null, false, authorization, null));
        metadataRouter.start();

        final var validator = new ValidatorInterceptor();
        validator.setSchema("http://localhost:%d/other.xsd".formatted(otherPort));
        final var shared = chainWith(validator);

        proxy.setWsdl("http://localhost:%d/service.wsdl".formatted(wsdlPort));
        proxy.setWsdlHttpClientConfig(clientConfigWithCredentials());
        proxy.setCredentialOrigins(List.of("http://localhost:%d".formatted(otherPort)));
        proxy.getFlow().add(shared);
        router.add(proxy);
        router.start();
        assertEquals(ALICE, authorization.get());

        final var api = new APIProxy();
        api.setKey(new APIProxyKey(metadataPort));
        api.getFlow().add(shared);
        authorization.set("The api has not loaded the schema.");
        router.add(api);
        assertTrue(api.isActive(), api.getErrorState());
        assertNull(authorization.get());
    }

    /**
     * With {@code retryInit}, the router keeps running when an API cannot be initialized.
     */
    @Test
    void aSharedValidatorKeepsWorkingWhenAnotherApiCannotLoadTheSchema() throws Exception {
        metadataRouter = new DefaultRouter();
        metadataRouter.add(metadataServer(wsdlPort, wsdl(wsdlPort, ""), true, null, null));
        metadataRouter.start();

        final var validator = new ValidatorInterceptor();
        validator.setSchema("http://localhost:%d/same.xsd".formatted(wsdlPort));
        final var shared = chainWith(validator);

        proxy.setWsdl("http://localhost:%d/service.wsdl".formatted(wsdlPort));
        proxy.setWsdlHttpClientConfig(clientConfigWithCredentials());
        proxy.getFlow().add(shared);
        proxy.getFlow().add(new ReturnInterceptor());
        router.getConfiguration().setRetryInit(true);
        router.add(proxy);
        router.start();
        assertTrue(proxy.isActive(), proxy.getErrorState());

        final var withoutCredentials = new APIProxy();
        withoutCredentials.setKey(new APIProxyKey(metadataPort));
        withoutCredentials.getFlow().add(shared);
        router.add(withoutCredentials);
        assertFalse(withoutCredentials.isActive());

        // @formatter:off
        given()
            .contentType(TEXT_XML)
            .body("<e%d xmlns='http://example.com/%d'>1</e%d>".formatted(wsdlPort, wsdlPort, wsdlPort))
        .when()
            .post("http://localhost:%d/service".formatted(port))
        .then()
            .statusCode(200);

        given()
            .contentType(TEXT_XML)
            .body("<unknown/>")
        .when()
            .post("http://localhost:%d/service".formatted(port))
        .then()
            .statusCode(400)
            .body(containsString("validation"));
        // @formatter:on
    }

    @Test
    void aSchematronSchemaOnAnotherOriginIsLoadedWithoutGlobalCredentials() throws Exception {
        router.getConfiguration().setHttpClientConfig(clientConfigWithCredentials());
        assertNull(authorizationSeenForSchematronSchema(List.of()));
    }

    @Test
    void aSchematronSchemaIsLoadedWithCredentialsFromCredentialOrigins() throws Exception {
        proxy.setWsdlHttpClientConfig(clientConfigWithCredentials());
        assertEquals(ALICE, authorizationSeenForSchematronSchema(List.of("http://localhost:%d")));
    }

    /**
     * The hosts don't exist, so every document must come through the proxy of the httpClientConfig.
     */
    @Test
    void theProxyIsUsedForAllOriginsButCredentialsOnlyForTheWsdl() throws Exception {
        final var authorization = synchronizedMap(new HashMap<String, String>());
        final var httpProxy = HttpServer.create(new InetSocketAddress("localhost", otherPort), 0);
        httpProxy.createContext("/", exchange -> {
            final var url = exchange.getRequestURI().toString();
            authorization.put(url, exchange.getRequestHeaders().getFirst(AUTHORIZATION));
            respond(exchange, url.endsWith(".wsdl") ? wsdl(80, IMPORT.formatted(81, "http://other.invalid/other.xsd")) : schema(url.endsWith("/same.xsd") ? 80 : 81));
        });
        httpProxy.start();
        try {
            final var config = clientConfigWithCredentials();
            final var proxyConfiguration = new ProxyConfiguration();
            proxyConfiguration.setHost("localhost");
            proxyConfiguration.setPort(otherPort);
            config.setProxy(proxyConfiguration);
            proxy.setWsdl("http://wsdl.invalid/service.wsdl");
            proxy.setWsdlHttpClientConfig(config);
            router.add(proxy);
            router.start();

            assertTrue(proxy.isActive(), proxy.getErrorState());
            assertEquals(ALICE, authorization.get("http://wsdl.invalid/service.wsdl"));
            assertEquals(ALICE, authorization.get("http://wsdl.invalid/same.xsd"));
            assertTrue(authorization.containsKey("http://other.invalid/other.xsd"), "Not loaded through the proxy.");
            assertNull(authorization.get("http://other.invalid/other.xsd"));
        } finally {
            httpProxy.stop(0);
        }
    }

    @Test
    void theClientCertificateIsSentOnlyToTheOriginOfTheWsdl() throws Exception {
        assertEquals(Map.of("/service.wsdl", true, "/same.xsd", true, "/other.xsd", false), clientCertificatesSeen(List.of()));
    }

    @Test
    void theClientCertificateIsSentToCredentialOrigins() throws Exception {
        assertEquals(Map.of("/service.wsdl", true, "/same.xsd", true, "/other.xsd", true), clientCertificatesSeen(List.of("https://localhost:%d")));
    }

    /**
     * The client for other origins has to resolve the truststore against the same file as the client with the
     * credentials. The soapProxy is in an included file, because in the root file the location of the configuration
     * would be the right one by chance.
     */
    @Test
    void theTruststoreNextToAnIncludedFileIsUsedForOtherOrigins(@TempDir java.nio.file.Path dir) throws Exception {
        final var seen = synchronizedMap(new HashMap<String, Boolean>());
        final var other = httpsServer(otherPort, seen, schema(1));
        final var wsdlServer = httpsServer(wsdlPort, seen, wsdl(2, IMPORT.formatted(1, "https://localhost:%d/other.xsd".formatted(otherPort))));
        final var yamlRouter = new DefaultRouter();
        try {
            loadIntoRouter(yamlRouter, writeConfigurationWithIncludedSoapProxy(dir, wsdlPort).toString());
            yamlRouter.start();
            final var included = yamlRouter.getRuleManager().getRules().getFirst();
            assertTrue(included.isActive(), included.getErrorState());
            assertEquals(Map.of("/service.wsdl", true, "/same.xsd", true, "/other.xsd", false), seen);
        } finally {
            yamlRouter.stop();
            wsdlServer.stop(0);
            other.stop(0);
        }
    }

    private java.nio.file.Path writeConfigurationWithIncludedSoapProxy(java.nio.file.Path dir, int wsdlPort) throws IOException {
        final var included = createDirectory(dir.resolve("included"));
        copyResource("/ssl-rsa.keystore", included.resolve("client.p12"));
        copyResource("/ssl-rsa-pub.keystore", included.resolve("trust.p12"));
        writeString(included.resolve("soap.yaml"), """
                soapProxy:
                  port: %d
                  wsdl: https://localhost:%d/service.wsdl
                  httpClientConfig:
                    ssl:
                      endpointIdentificationAlgorithm: ""
                      keystore:
                        location: client.p12
                        keyPassword: secret
                      truststore:
                        location: trust.p12
                        password: secret
                """.formatted(port, wsdlPort));
        return writeString(dir.resolve("apis.yaml"), """
                include:
                  - included/soap.yaml
                """);
    }

    private static void copyResource(String resource, java.nio.file.Path target) throws IOException {
        try (final var in = SOAPProxyTest.class.getResourceAsStream(resource)) {
            copy(Objects.requireNonNull(in), target);
        }
    }

    @Test
    void credentialOriginsNeedAnHttpClientConfig() {
        assertCredentialOriginsAreRejected();
    }

    @Test
    void credentialOriginsNeedCredentials() {
        proxy.setWsdlHttpClientConfig(new HttpClientConfiguration());
        assertCredentialOriginsAreRejected();
    }

    private void assertCredentialOriginsAreRejected() {
        proxy.setWsdl("classpath:/ws/cities.wsdl");
        proxy.setCredentialOrigins(List.of("https://schemas.example.com"));
        assertThrows(ConfigurationException.class, () -> {
            router.add(proxy);
            router.start();
        });
    }

    @Test
    void aCredentialOriginWithAPathIsAConfigurationError() {
        assertThrows(ConfigurationException.class, () -> proxy.setCredentialOrigins(List.of("https://schemas.example.com/schemas")));
    }

    /**
     * Starts the proxy with a protected WSDL that references one schema on its own origin and one on another origin.
     *
     * @param reference         {@link #IMPORT} or {@link #INCLUDE}, used for the schema on the other origin.
     * @param credentialOrigins {@code %d} is replaced by the port of the other origin.
     * @return the Authorization header the other origin received.
     */
    private String authorizationSeenByOtherOrigin(String reference, List<String> credentialOrigins) throws Exception {
        final var wsdl = wsdl(wsdlPort, reference.formatted(otherPort, "http://localhost:%d/other.xsd".formatted(otherPort)));
        proxy.setWsdl("http://localhost:%d/service.wsdl".formatted(wsdlPort));
        return authorizationSeenBy(credentialOrigins, metadataServer(wsdlPort, wsdl, true, null, null));
    }

    private String authorizationSeenWithWsdlFromFile(java.nio.file.Path dir, List<String> credentialOrigins) throws Exception {
        writeString(dir.resolve("same.xsd"), schema(1));
        final var wsdl = writeString(dir.resolve("service.wsdl"), wsdl(1, IMPORT.formatted(otherPort, "http://localhost:%d/other.xsd".formatted(otherPort))));
        proxy.setWsdl(wsdl.toUri().toString());
        proxy.setWsdlHttpClientConfig(clientConfigWithCredentials());
        return authorizationSeenBy(credentialOrigins);
    }

    /**
     * The WSDL does not reference the other origin, only the validator in the flow of the soapProxy does.
     */
    private String authorizationSeenForSchemaOfValidator(List<String> credentialOrigins) throws Exception {
        final var validator = new ValidatorInterceptor();
        validator.setSchema("http://localhost:%d/other.xsd".formatted(otherPort));
        proxy.getFlow().add(validator);
        proxy.setWsdl("http://localhost:%d/service.wsdl".formatted(wsdlPort));
        proxy.setWsdlHttpClientConfig(clientConfigWithCredentials());
        return authorizationSeenBy(credentialOrigins, metadataServer(wsdlPort, wsdl(wsdlPort, ""), true, null, null));
    }

    private String authorizationSeenForSchemaOfNestedValidator(boolean inElse, List<String> credentialOrigins) throws Exception {
        final var validator = new ValidatorInterceptor();
        validator.setSchema("http://localhost:%d/other.xsd".formatted(otherPort));
        proxy.getFlow().add(ifWith(validator, inElse));
        proxy.setWsdl("http://localhost:%d/service.wsdl".formatted(wsdlPort));
        return authorizationSeenBy(credentialOrigins, metadataServer(wsdlPort, wsdl(wsdlPort, ""), true, null, null));
    }

    /**
     * The validator is a Spring bean, referenced with {@code <interceptor refid="..."/>}.
     */
    private String authorizationSeenForSchemaOfReferencedValidator(List<String> credentialOrigins) throws Exception {
        final var validator = new ValidatorInterceptor();
        validator.setSchema("http://localhost:%d/other.xsd".formatted(otherPort));

        final var applicationContext = new GenericApplicationContext();
        applicationContext.getBeanFactory().registerSingleton("sharedValidator", validator);
        applicationContext.refresh();
        final var reference = new SpringInterceptor();
        reference.setRefId("sharedValidator");
        reference.setApplicationContext(applicationContext);

        proxy.getFlow().add(reference);
        proxy.setWsdl("http://localhost:%d/service.wsdl".formatted(wsdlPort));
        return authorizationSeenBy(credentialOrigins, metadataServer(wsdlPort, wsdl(wsdlPort, ""), true, null, null));
    }

    private String authorizationSeenForSchematronSchema(List<String> credentialOrigins) throws Exception {
        final var applicationContext = new GenericApplicationContext();
        applicationContext.getBeanFactory().registerSingleton("transformerFactory", TransformerFactory.newInstance());
        applicationContext.refresh();

        final var validator = new ValidatorInterceptor();
        validator.setApplicationContext(applicationContext);
        validator.setSchematron("http://localhost:%d/other.sch".formatted(otherPort));
        proxy.getFlow().add(validator);
        proxy.setWsdl("http://localhost:%d/service.wsdl".formatted(wsdlPort));
        return authorizationSeenBy(credentialOrigins, metadataServer(wsdlPort, wsdl(wsdlPort, ""), true, null, null));
    }

    private String authorizationSeenBy(List<String> credentialOrigins, APIProxy... wsdlServer) throws Exception {
        final var authorization = new AtomicReference<String>();
        final var otherOriginCalled = new AtomicReference<>(false);

        metadataRouter = new DefaultRouter();
        for (final var server : wsdlServer)
            metadataRouter.add(server);
        metadataRouter.add(metadataServer(otherPort, null, false, authorization, otherOriginCalled));
        metadataRouter.start();

        proxy.setCredentialOrigins(credentialOrigins.stream().map(origin -> origin.formatted(otherPort)).toList());
        router.add(proxy);
        router.start();

        assertTrue(proxy.isActive(), proxy.getErrorState());
        assertTrue(otherOriginCalled.get(), "The schema on the other origin was not fetched.");
        return authorization.get();
    }

    /**
     * Loads a WSDL and its schemas from two HTTPS servers that ask for a client certificate.
     *
     * @param credentialOrigins {@code %d} is replaced by the port of the other origin.
     * @return for each path whether the client sent a certificate.
     */
    private Map<String, Boolean> clientCertificatesSeen(List<String> credentialOrigins) throws Exception {
        final var seen = synchronizedMap(new HashMap<String, Boolean>());
        final var other = httpsServer(otherPort, seen, schema(1));
        try {
            final var wsdlServer = httpsServer(wsdlPort, seen, wsdl(2, IMPORT.formatted(1, "https://localhost:%d/other.xsd".formatted(otherPort))));
            try {
                final var config = new HttpClientConfiguration();
                config.setBaseLocation("");
                config.setSslParser(clientTls());
                proxy.setWsdl("https://localhost:%d/service.wsdl".formatted(wsdlPort));
                proxy.setWsdlHttpClientConfig(config);
                proxy.setCredentialOrigins(credentialOrigins.stream().map(origin -> origin.formatted(otherPort)).toList());
                router.add(proxy);
                router.start();
                assertTrue(proxy.isActive(), proxy.getErrorState());
                return Map.copyOf(seen);
            } finally {
                wsdlServer.stop(0);
            }
        } finally {
            other.stop(0);
        }
    }

    private static SSLParser clientTls() {
        final var keyStore = new KeyStore();
        keyStore.setLocation("classpath:/ssl-rsa.keystore");
        keyStore.setKeyPassword("secret");
        final var trustStore = new TrustStore();
        trustStore.setLocation("classpath:/ssl-rsa-pub.keystore");
        trustStore.setPassword("secret");
        final var tls = new SSLParser();
        tls.setKeyStore(keyStore);
        tls.setTrustStore(trustStore);
        tls.setEndpointIdentificationAlgorithm("");
        return tls;
    }

    /**
     * Serves {@code document} at /service.wsdl and /other.xsd and a schema at every other path.
     */
    private static HttpsServer httpsServer(int port, Map<String, Boolean> clientCertificates, String document) throws Exception {
        final var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(loadKeyStore("/ssl-rsa.keystore"), "secret".toCharArray());
        final var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(loadKeyStore("/ssl-rsa-pub.keystore"));
        final var context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);

        final var server = HttpsServer.create(new InetSocketAddress("localhost", port), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context) {
            @Override
            public void configure(HttpsParameters params) {
                final var parameters = getSSLContext().getDefaultSSLParameters();
                parameters.setWantClientAuth(true);
                params.setSSLParameters(parameters);
            }
        });
        server.createContext("/", exchange -> {
            final var path = exchange.getRequestURI().getPath();
            clientCertificates.put(path, hasClientCertificate((HttpsExchange) exchange));
            respond(exchange, path.equals("/same.xsd") ? schema(2) : document);
        });
        server.start();
        return server;
    }

    private static boolean hasClientCertificate(HttpsExchange exchange) {
        try {
            return exchange.getSSLSession().getPeerCertificates().length > 0;
        } catch (SSLPeerUnverifiedException e) {
            return false;
        }
    }

    private static java.security.KeyStore loadKeyStore(String resource) throws Exception {
        try (final var in = SOAPProxyTest.class.getResourceAsStream(resource)) {
            final var keyStore = java.security.KeyStore.getInstance("PKCS12");
            keyStore.load(in, "secret".toCharArray());
            return keyStore;
        }
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        final var bytes = body.getBytes(UTF_8);
        exchange.getResponseHeaders().set("Content-Type", TEXT_XML);
        exchange.sendResponseHeaders(200, bytes.length);
        try (final var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /**
     * Serves {@code wsdl} at /service.wsdl, a Schematron schema at /other.sch and an XML Schema at every other path. Records the Authorization header.
     */
    private static APIProxy metadataServer(int port, String wsdl, boolean requireAuthentication,
                                           AtomicReference<String> authorization, AtomicReference<Boolean> called) {
        final var api = new APIProxy();
        api.setKey(new APIProxyKey(port));
        if (requireAuthentication) {
            final var user = new StaticUserDataProvider.UserConfig();
            user.setUsername("alice");
            user.setPassword("secret");
            final var basicAuth = new BasicAuthenticationInterceptor();
            basicAuth.setUsers(List.of(user));
            api.getFlow().add(basicAuth);
        }
        api.getFlow().add(new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                if (called != null)
                    called.set(true);
                if (authorization != null)
                    authorization.set(exc.getRequest().getHeader().getFirstValue(AUTHORIZATION));
                exc.setResponse(Response.ok().contentType(TEXT_XML).body(document(exc.getRequest().getUri())).build());
                return RETURN;
            }

            private String document(String uri) {
                if (uri.startsWith("/service.wsdl"))
                    return wsdl;
                return uri.equals("/other.sch") ? SCHEMATRON : schema(port);
            }
        });
        return api;
    }

    private static String schema(int port) {
        return """
                <xsd:schema xmlns:xsd="http://www.w3.org/2001/XMLSchema" targetNamespace="http://example.com/%d">
                    <xsd:element name="e%d" type="xsd:string"/>
                </xsd:schema>
                """.formatted(port, port);
    }

    /**
     * @param sameOrigin number in the namespace of same.xsd, which is loaded from the origin of the WSDL.
     * @param reference  a further xsd:import or xsd:include.
     */
    private static String wsdl(int sameOrigin, String reference) {
        return """
                <wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/" xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
                                  xmlns:xsd="http://www.w3.org/2001/XMLSchema" xmlns:tns="http://example.com/service"
                                  targetNamespace="http://example.com/service">
                    <wsdl:types>
                        <xsd:schema targetNamespace="http://example.com/service">
                            <xsd:import namespace="http://example.com/%d" schemaLocation="same.xsd"/>
                            %s
                        </xsd:schema>
                    </wsdl:types>
                    <wsdl:portType name="PortType"/>
                    <wsdl:binding name="Binding" type="tns:PortType">
                        <soap:binding transport="http://schemas.xmlsoap.org/soap/http"/>
                    </wsdl:binding>
                    <wsdl:service name="Service">
                        <wsdl:port name="Port" binding="tns:Binding">
                            <soap:address location="http://localhost:9999/service"/>
                        </wsdl:port>
                    </wsdl:service>
                </wsdl:definitions>
                """.formatted(sameOrigin, reference);
    }

    private static HttpClientConfiguration clientConfigWithCredentials() {
        final var authentication = new AuthenticationConfiguration();
        authentication.setUsername("alice");
        authentication.setPassword("secret");
        final var config = new HttpClientConfiguration();
        config.setAuthentication(authentication);
        return config;
    }
}
