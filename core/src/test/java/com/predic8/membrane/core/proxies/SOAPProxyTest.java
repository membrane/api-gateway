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
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.authentication.BasicAuthenticationInterceptor;
import com.predic8.membrane.core.interceptor.authentication.session.StaticUserDataProvider;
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
import com.predic8.membrane.core.util.ConfigurationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import static com.predic8.membrane.core.http.Header.AUTHORIZATION;
import static com.predic8.membrane.core.http.MimeType.TEXT_XML;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePorts;
import static io.restassured.RestAssured.given;
import static io.restassured.filter.log.LogDetail.ALL;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class SOAPProxyTest {

    Router router;
    Router metadataRouter;

    SOAPProxy proxy;
    int port, backendPort, metadataPort;

    final AtomicReference<String> backendUri = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        router = new DefaultRouter();
        int[] ports = freePorts(3);
        port = ports[0];
        backendPort = ports[1];
        metadataPort = ports[2];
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

    @Test
    void wsdlCredentialsAreSentOnlyToTheOriginOfTheWsdl() throws Exception {
        assertNull(authorizationSeenByOtherOrigin(List.of()));
    }

    @Test
    void wsdlCredentialsAreSentToImportOrigins() throws Exception {
        assertEquals("Basic YWxpY2U6c2VjcmV0", authorizationSeenByOtherOrigin(List.of("http://localhost:%d")));
    }

    @Test
    void importOriginsNeedAnHttpClientConfig() throws Exception {
        proxy.setWsdl("classpath:/ws/cities.wsdl");
        proxy.setImportOrigins(List.of("https://schemas.example.com"));
        router.add(proxy);
        assertThrows(ConfigurationException.class, () -> router.start());
    }

    @Test
    void anImportOriginWithAPathIsAConfigurationError() {
        assertThrows(ConfigurationException.class, () -> proxy.setImportOrigins(List.of("https://schemas.example.com/schemas")));
    }

    /**
     * Starts the proxy with a protected WSDL that imports one schema from its own origin and one from another origin.
     *
     * @param importOrigins {@code %d} is replaced by the port of the other origin.
     * @return the Authorization header the other origin received.
     */
    private String authorizationSeenByOtherOrigin(List<String> importOrigins) throws Exception {
        final var importPorts = freePorts(2);
        final var wsdlPort = importPorts[0];
        final var otherPort = importPorts[1];
        final var authorization = new AtomicReference<String>();
        final var otherOriginCalled = new AtomicReference<>(false);

        final var importRouter = new DefaultRouter();
        try {
            importRouter.add(metadataServer(wsdlPort, protectedWsdl(wsdlPort, otherPort), true, null, null));
            importRouter.add(metadataServer(otherPort, null, false, authorization, otherOriginCalled));
            importRouter.start();

            proxy.setWsdl("http://localhost:%d/service.wsdl".formatted(wsdlPort));
            proxy.setWsdlHttpClientConfig(clientConfigWithCredentials());
            proxy.setImportOrigins(importOrigins.stream().map(origin -> origin.formatted(otherPort)).toList());
            router.add(proxy);
            router.start();

            assertTrue(proxy.isActive(), proxy.getErrorState());
            assertTrue(otherOriginCalled.get(), "The schema on the other origin was not fetched.");
            return authorization.get();
        } finally {
            importRouter.stop();
        }
    }

    /**
     * Serves {@code wsdl} at /service.wsdl and a schema at every other path. Records the Authorization header.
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
                final var body = exc.getRequest().getUri().startsWith("/service.wsdl") ? wsdl : schema(port);
                exc.setResponse(Response.ok().contentType(TEXT_XML).body(body).build());
                return RETURN;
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
     * Imports one schema from its own origin and one from {@code otherPort}.
     */
    private static String protectedWsdl(int wsdlPort, int otherPort) {
        return """
                <wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/" xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
                                  xmlns:xsd="http://www.w3.org/2001/XMLSchema" xmlns:tns="http://example.com/service"
                                  targetNamespace="http://example.com/service">
                    <wsdl:types>
                        <xsd:schema targetNamespace="http://example.com/service">
                            <xsd:import namespace="http://example.com/%2$d" schemaLocation="same.xsd"/>
                            <xsd:import namespace="http://example.com/%1$d" schemaLocation="http://localhost:%1$d/other.xsd"/>
                        </xsd:schema>
                    </wsdl:types>
                    <wsdl:portType name="PortType"/>
                    <wsdl:binding name="Binding" type="tns:PortType">
                        <soap:binding transport="http://schemas.xmlsoap.org/soap/http"/>
                    </wsdl:binding>
                    <wsdl:service name="Service">
                        <wsdl:port name="Port" binding="tns:Binding">
                            <soap:address location="http://localhost:%1$d/service"/>
                        </wsdl:port>
                    </wsdl:service>
                </wsdl:definitions>
                """.formatted(otherPort, wsdlPort);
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
