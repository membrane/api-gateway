/*
 *  Copyright 2022 predic8 GmbH, www.predic8.com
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

package com.predic8.membrane.core.openapi.serviceproxy;

import com.predic8.membrane.core.config.security.KeyStore;
import com.predic8.membrane.core.config.security.SSLParser;
import com.predic8.membrane.core.config.security.TrustStore;
import com.predic8.membrane.core.exceptions.ProblemDetails;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Body;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.flow.DestinationInterceptor;
import com.predic8.membrane.core.openapi.OpenAPIValidator;
import com.predic8.membrane.core.resolver.ResolverMap;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.transport.http.HttpClient;
import com.predic8.membrane.core.transport.ssl.StaticSSLContext;
import com.predic8.membrane.core.util.URIFactory;
import io.swagger.v3.oas.models.servers.Server;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static com.predic8.membrane.core.exchange.Exchange.SNI_SERVER_NAME;
import static com.predic8.membrane.core.exchange.Exchange.SSL_CONTEXT;
import static com.predic8.membrane.core.http.Header.ALLOW;
import static com.predic8.membrane.core.http.Header.CONTENT_LENGTH;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.http.Request.put;
import static com.predic8.membrane.core.http.ThrowingInputStream.closedChannel;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.openapi.serviceproxy.OpenAPISpec.YesNoOpenAPIOption.NO;
import static com.predic8.membrane.core.openapi.serviceproxy.OpenAPISpec.YesNoOpenAPIOption.YES;
import static com.predic8.membrane.core.openapi.util.JsonTestUtil.convert2JSON;
import static com.predic8.membrane.core.openapi.util.OpenAPITestUtils.createProxy;
import static com.predic8.membrane.core.openapi.util.OpenAPITestUtils.getMapFromResponse;
import static com.predic8.membrane.core.util.ProblemDetailsTestUtil.parse;
import static com.predic8.membrane.test.TestAppender.captureLog;
import static com.predic8.membrane.test.TestUtil.getPathFromResource;
import static java.net.InetAddress.getLoopbackAddress;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.CompletableFuture.supplyAsync;
import static java.util.concurrent.TimeUnit.SECONDS;
import static java.util.stream.Collectors.joining;
import static org.junit.jupiter.api.Assertions.*;

class OpenAPIInterceptorTest {

    Router router;
    OpenAPISpec specInfoServers;
    OpenAPISpec specInfo3Servers;
    OpenAPISpec specCustomers;

    final Exchange exc = new Exchange(null);
    OpenAPIInterceptor interceptor1Server;
    OpenAPIInterceptor interceptor3Server;

    @BeforeEach
    void setUp() {
        router = new DummyTestRouter();

        specInfoServers = new OpenAPISpec();
        specInfoServers.location = getPathFromResource("openapi/specs/info-servers.yml");

        specInfo3Servers = new OpenAPISpec();
        specInfo3Servers.location = getPathFromResource("openapi/specs/info-3-servers.yml");

        specCustomers = new OpenAPISpec();
        specCustomers.location = getPathFromResource( "openapi/specs/customers.yml");

        exc.setRequest(new Request.Builder().method("GET").build());

        interceptor1Server = new OpenAPIInterceptor(createProxy(router, specInfoServers));
        interceptor1Server.init(router);
        interceptor3Server = new OpenAPIInterceptor(createProxy(router, specInfo3Servers));
        interceptor3Server.init(router);
    }

    @AfterEach
    void tearDown() {
        router.stop();
    }

    @Test
    void getMatchingBasePathOneServer() {
        exc.getRequest().setUri("/base/v2/foo");
        assertEquals("/base/v2/", interceptor1Server.getMatchingBasePath(exc));
    }

    @Test
    void getMatchingBasePathMultipleServers() {
        exc.getRequest().setUri("/foo/boo");
        assertEquals("/foo/", interceptor3Server.getMatchingBasePath(exc));
    }

    @Test
    void getMatchingBasePathExactServerPath() {
        exc.getRequest().setUri("/foo/");
        assertEquals("/foo/", interceptor3Server.getMatchingBasePath(exc));
    }

    @Test
    void nonMatchingBasePathMultipleServers() {
        exc.getRequest().setUri("/goo/boo");
        assertNull( interceptor3Server.getMatchingBasePath(exc));
    }

    @Test
    void nonMatchingBasePathErrorMessage() throws Exception {
        exc.getRequest().setUri("/goo/boo");
        assertEquals(RETURN, interceptor3Server.handleRequest(exc));

        assertEquals(404, exc.getResponse().getStatusCode());
        exc.getResponse().getBody().getContent();

        ProblemDetails pd = parse(exc.getResponse());

        assertEquals("No matching API found!", pd.getTitle());
        assertEquals("https://membrane-api.io/problems/user", pd.getType());
    }

    /**
     * Routing ignores path parameters, see Request.getRoutingPath(). The base path must be found as well.
     */
    @Test
    void getMatchingBasePathIgnoresPathParameters() {
        exc.getRequest().setUri("/base/v2;x=1/foo");
        assertEquals("/base/v2/", interceptor1Server.getMatchingBasePath(exc));
    }

    /**
     * Routing merges duplicate slashes, see Request.getRoutingPath(). The base path must be found as well.
     */
    @Test
    void getMatchingBasePathMergesDuplicateSlashes() {
        exc.getRequest().setUri("//base//v2/foo");
        assertEquals("/base/v2/", interceptor1Server.getMatchingBasePath(exc));
    }

    /**
     * A base path with duplicate slashes or path parameters is compared in routing form, like the request, so it
     * matches both spellings. The configured base path is returned, since it is the key of the OpenAPI record.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/eu/ws//v1;x=1/", "/eu/ws/v1/"})
    void basePathWithDuplicateSlashesAndPathParametersMatches(String basePath) {
        final var rewrite = new Rewrite();
        rewrite.setBasePath(basePath);
        specInfoServers.setRewrite(rewrite);
        final var interceptor = new OpenAPIInterceptor(createProxy(router, specInfoServers));
        interceptor.init(router);

        for (final var uri : List.of("/eu/ws//v1;x=1/foo", "/eu/ws//v1/foo", "/eu/ws/v1/foo")) {
            exc.getRequest().setUri(uri);
            assertEquals(basePath, interceptor.getMatchingBasePath(exc), uri);
        }
        exc.getRequest().setUri("/eu/ws/v2/foo");
        assertNull(interceptor.getMatchingBasePath(exc));
    }

    /**
     * Validation compares the request in routing form, so the base path of the path templates must be in routing
     * form too.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/eu/ws//v1;x=1/foo", "/eu/ws//v1/foo", "/eu/ws/v1/foo"})
    void basePathWithDuplicateSlashesAndPathParametersIsValidated(String uri) {
        final var rewrite = new Rewrite();
        rewrite.setBasePath("/eu/ws//v1;x=1/");
        specInfoServers.setRewrite(rewrite);
        specInfoServers.validateRequests = YES;
        final var interceptor = new OpenAPIInterceptor(createProxy(router, specInfoServers));
        interceptor.init(router);

        exc.getRequest().setUri(uri);
        assertEquals(CONTINUE, interceptor.handleRequest(exc));
    }

    @ParameterizedTest
    @CsvSource({
            "json-pointer, /",
            "relative-json-pointer, 1/"
    })
    void longJsonPointerIsValidated(String property, String start) throws Exception {
        final var spec = new OpenAPISpec();
        spec.location = getPathFromResource("openapi/specs/strings.yml");
        spec.validateRequests = YES;
        final var interceptor = new OpenAPIInterceptor(createProxy(router, spec));
        interceptor.init(router);

        final var pointer = start + "a".repeat(100_000);

        final var valid = post("/strings").json("{\"%s\": \"%s\"}".formatted(property, pointer)).buildExchange();
        assertEquals(CONTINUE, interceptor.handleRequest(valid));

        final var invalid = post("/strings").json("{\"%s\": \"%s~\"}".formatted(property, pointer)).buildExchange();
        assertEquals(RETURN, interceptor.handleRequest(invalid));
        assertEquals(400, invalid.getResponse().getStatusCode());
    }

    /**
     * Of nested server paths the most specific one decides, regardless of the order of the OpenAPI documents.
     */
    @Test
    void nestedBasePathsValidateAgainstMostSpecificOpenAPI() throws Exception {
        exc.getRequest().setUri("/api/admin/users");
        assertEquals(RETURN, createNestedBasePathsInterceptor().handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode()); // Query parameter token of the inner OpenAPI is missing
    }

    /**
     * The backend, like a servlet container, sees /api/admin/users. A path parameter must not get the request
     * validated against the outer OpenAPI instead.
     */
    @Test
    void nestedBasePathsPathParameterDoesNotSelectOuterOpenAPI() throws Exception {
        exc.getRequest().setUri("/api/admin;x=1/users");
        assertEquals(RETURN, createNestedBasePathsInterceptor().handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode()); // Query parameter token of the inner OpenAPI is missing
    }

    /**
     * A backend that decodes ;, / or \ before stripping path parameters, resolving dot-segments or treating \ as /
     * reaches /api/admin/users. The request must not pass the validation of the outer OpenAPI instead.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "/api/admin%3bx=1/users",
            "/api/admin%2f./users",
            "/api/admin%5c./users",
            "/api/admin%2f..%5cx/users", // A backend that keeps \ as data sees /api/admin/..\x/users
    })
    void encodedDelimiterSelectingInnerBasePathIsRejected(String uri) {
        exc.getRequest().setUri(uri);
        assertEquals(RETURN, createNestedBasePathsInterceptor().handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
    }

    /**
     * Decoding the encoded slash selects the same OpenAPI, so the request is validated as usual.
     */
    @Test
    void encodedDelimiterSelectingSameBasePathIsAccepted() {
        exc.getRequest().setUri("/api/projects%2Fx/users");
        assertEquals(CONTINUE, createNestedBasePathsInterceptor().handleRequest(exc));
    }

    /**
     * A backend that decodes / or \ before resolving dot-segments serves /api/admin/users. The request must not pass
     * the validation of /public/{file} instead, which lacks the token of /admin/users.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "/api/public/x%2f..%2f..%2fadmin%2fusers",
            "/api/public/x%5C..%5C..%5Cadmin%5Cusers",
            "/api/public/..%3bx%2fadmin%2fusers", // A backend that decodes ; and / before it removes path parameters
            "/api/public/x;a=b%2f..%2f..%2fadmin%2fusers", // The routing path /api/public/x has nothing encoded left
    })
    void encodedDelimiterSelectingAnotherPathIsRejected(String uri) {
        exc.getRequest().setUri(uri);
        assertEquals(RETURN, createEncodedDelimiterOperationsInterceptor().handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
    }

    /**
     * Decoding selects the same path, or no path of the OpenAPI at all, so the request is validated as usual.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "/api/public/x%3bv=1",
            "/api/public/group%2Ffile",
    })
    void encodedDelimiterNotSelectingAnotherPathIsAccepted(String uri) {
        exc.getRequest().setUri(uri);
        assertEquals(CONTINUE, createEncodedDelimiterOperationsInterceptor().handleRequest(exc));
    }

    /**
     * Without validation the path of the OpenAPI does not matter.
     */
    @Test
    void encodedDelimiterSelectingAnotherPathIsAcceptedWithoutValidation() {
        exc.getRequest().setUri("/api/public/x%2f..%2f..%2fadmin%2fusers");
        assertEquals(CONTINUE, createEncodedDelimiterOperationsInterceptor(NO).handleRequest(exc));
    }

    private OpenAPIInterceptor createEncodedDelimiterOperationsInterceptor() {
        return createEncodedDelimiterOperationsInterceptor(YES);
    }

    private OpenAPIInterceptor createEncodedDelimiterOperationsInterceptor(OpenAPISpec.YesNoOpenAPIOption validateRequests) {
        final var spec = new OpenAPISpec();
        spec.location = getPathFromResource("openapi/specs/encoded-delimiter-operations.yml");
        spec.validateRequests = validateRequests;

        final var interceptor = new OpenAPIInterceptor(createProxy(router, spec));
        interceptor.init(router);
        return interceptor;
    }

    /**
     * The path templates of the OpenAPI are compiled with merged slashes, so the request path must be merged too.
     */
    @Test
    void duplicateSlashesMatchPathTemplate() {
        specInfoServers.validateRequests = YES;
        final var interceptor = new OpenAPIInterceptor(createProxy(router, specInfoServers));
        interceptor.init(router);

        exc.getRequest().setUri("/base/v2//foo");
        assertEquals(CONTINUE, interceptor.handleRequest(exc));
    }

    /**
     * A path parameter like ;jsessionid=1 is not part of the value of a template expression.
     */
    @Test
    void pathParameterIsNotPartOfTemplateExpressionValue() {
        specCustomers.validateRequests = YES;
        final var interceptor = new OpenAPIInterceptor(createProxy(router, specCustomers));
        interceptor.init(router);

        exc.getRequest().setUri("/customers/7;jsessionid=1");
        assertEquals(CONTINUE, interceptor.handleRequest(exc));
    }

    /**
     * The outer OpenAPI comes first, so that a first-match on the base paths picks it.
     */
    private OpenAPIInterceptor createNestedBasePathsInterceptor() {
        final var outer = new OpenAPISpec();
        outer.location = getPathFromResource("openapi/specs/nested-base-paths/outer.yml");
        outer.validateRequests = YES;

        final var inner = new OpenAPISpec();
        inner.location = getPathFromResource("openapi/specs/nested-base-paths/inner.yml");
        inner.validateRequests = YES;

        final var proxy = new APIProxy();
        proxy.setOpenapi(List.of(outer, inner));
        proxy.setKey(new APIProxyKey(2000));
        proxy.init(router);

        final var interceptor = new OpenAPIInterceptor(proxy);
        interceptor.init(router);
        return interceptor;
    }

    @Test
    void destinations() {
        exc.getRequest().setUri("/foo/boo");
        exc.setOriginalRequestUri("/foo/boo");

        assertEquals(CONTINUE, interceptor3Server.handleRequest(exc));
        assertEquals(3, exc.getDestinations().size());

        Collection<String> urls = new ArrayList<>();
        urls.add("https://localhost:3000/foo/boo");
        urls.add("https://localhost:4000/foo/boo");
        urls.add("https://localhost:5000/foo/boo");

        assertEquals(urls, exc.getDestinations());
    }

    /**
     * The backend selects its certificate by the SNI of the TLS handshake, so it has to be the host of the connection.
     */
    @Test
    void sniIsHostOfTheCalledServerIfTheHostsDiffer() throws Exception {
        try (final var backend = createTlsBackend()) {
            final var exc = get("/foo/boo").buildExchange();

            assertEquals(CONTINUE, createInterceptor(backendUrl(backend), "https://other.example.com/foo").handleRequest(exc));

            assertEquals(List.of(new SNIHostName("localhost")), callAndGetSni(backend, exc));
        }
    }

    /**
     * The backend may be called by its IP address, but have a certificate for the host in the OpenAPI only.
     */
    @Test
    void sniStaysTheOnlyHostOfTheOpenAPIForAnotherDestination() throws Exception {
        assertEquals(List.of(new SNIHostName("api.example.com")),
                callBackendByIpAndGetSni("https://api.example.com/foo", "https://api.example.com:8443/foo"));
    }

    /**
     * Host names are case-insensitive, so both servers have the same host.
     */
    @Test
    void sniStaysTheOnlyHostOfTheOpenAPIIfItsCaseDiffers() throws Exception {
        assertEquals(List.of(new SNIHostName("api.example.com")),
                callBackendByIpAndGetSni("https://API.example.com/foo", "https://api.example.com:8443/foo"));
    }

    /**
     * There is no TLS handshake with a http server, so its host does not matter for the SNI.
     */
    @Test
    void sniStaysTheOnlyHttpsHostOfTheOpenAPIForAnotherDestination() throws Exception {
        assertEquals(List.of(new SNIHostName("api.example.com")),
                callBackendByIpAndGetSni("http://localhost:8080/foo", "https://api.example.com/foo"));
    }

    /**
     * The host of a http server says nothing about the certificate of a https destination.
     */
    @Test
    void sniIsHostOfTheDestinationIfTheOpenAPIHasOnlyHttpServers() throws Exception {
        try (final var backend = createTlsBackend()) {
            final var exc = get("/foo/boo").buildExchange();
            final var destination = new DestinationInterceptor();
            destination.setUrl(backendUrl(backend));

            assertEquals(CONTINUE, createInterceptor("http://api.example.com/foo").handleRequest(exc));
            assertEquals(CONTINUE, destination.handleRequest(exc));

            assertEquals(List.of(new SNIHostName("localhost")), callAndGetSni(backend, exc));
        }
    }

    /**
     * Calls the backend by its IP address, set with a destination in the flow after the OpenAPI.
     */
    private List<SNIServerName> callBackendByIpAndGetSni(String... serverUrls) throws Exception {
        try (final var backend = createTlsBackend()) {
            final var exc = get("/foo/boo").buildExchange();
            final var destination = new DestinationInterceptor();
            destination.setUrl(new URI("https", null, backend.getInetAddress().getHostAddress(), backend.getLocalPort(), "/foo/boo", null, null).toString());

            assertEquals(CONTINUE, createInterceptor(serverUrls).handleRequest(exc));
            assertEquals(CONTINUE, destination.handleRequest(exc));

            return callAndGetSni(backend, exc);
        }
    }

    /**
     * The dispatcher sets the serverName configured in the ssl of a target without host and url before the OpenAPI is evaluated.
     */
    @Test
    void configuredSniIsKept() throws Exception {
        try (final var backend = createTlsBackend()) {
            final var exc = get("/foo/boo").buildExchange();
            exc.setProperty(SNI_SERVER_NAME, "configured.example.com");

            assertEquals(CONTINUE, createInterceptor(backendUrl(backend)).handleRequest(exc));

            assertEquals(List.of(new SNIHostName("configured.example.com")), callAndGetSni(backend, exc));
        }
    }

    private OpenAPIInterceptor createInterceptor(String... serverUrls) {
        final var proxy = createProxy(router, specInfo3Servers);
        proxy.getBasePaths().get("/foo/").getApi().setServers(Arrays.stream(serverUrls).map(url -> new Server().url(url)).toList());
        final var interceptor = new OpenAPIInterceptor(proxy);
        interceptor.init(router);
        return interceptor;
    }

    private static String backendUrl(ServerSocket backend) {
        return "https://localhost:%d/foo".formatted(backend.getLocalPort());
    }

    private static SSLServerSocket createTlsBackend() throws IOException {
        final var ssl = new SSLParser();
        ssl.setKeyStore(new KeyStore());
        ssl.getKeyStore().setLocation("classpath:/ssl-rsa.keystore");
        ssl.getKeyStore().setKeyPassword("secret");
        return (SSLServerSocket) new StaticSSLContext(ssl, new ResolverMap(), null).createServerSocket(0, 1, getLoopbackAddress());
    }

    /**
     * @return the server names the backend got in the TLS handshake
     */
    private static List<SNIServerName> callAndGetSni(SSLServerSocket backend, Exchange exc) throws Exception {
        final var ssl = new SSLParser();
        ssl.setTrustStore(new TrustStore());
        ssl.getTrustStore().setLocation("classpath:/ssl-rsa-pub.keystore");
        ssl.getTrustStore().setPassword("secret");
        ssl.setEndpointIdentificationAlgorithm(""); // the certificate was not issued for 'localhost'
        exc.setProperty(SSL_CONTEXT, new StaticSSLContext(ssl, new ResolverMap(), null));

        backend.setSoTimeout(10_000);
        final var sni = supplyAsync(() -> answerRequest(backend));
        try (final var client = new HttpClient()) {
            client.call(exc);
        }
        assertEquals(200, exc.getResponse().getStatusCode());
        return sni.get(10, SECONDS);
    }

    private static List<SNIServerName> answerRequest(SSLServerSocket backend) {
        try (final var socket = (SSLSocket) backend.accept()) {
            final var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), US_ASCII));
            //noinspection StatementWithEmptyBody
            while (!in.readLine().isEmpty()); // up to the end of the header
            socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(US_ASCII));
            return ((ExtendedSSLSession) socket.getSession()).getRequestedServerNames();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void destinationsTargetSet() {
        exc.getRequest().setUri("/foo/boo");
        exc.setOriginalRequestUri("/foo/boo");
        APIProxy proxy = createProxy(router, specInfo3Servers);
        proxy.getTarget().setHost("api.predic8.de");
        OpenAPIInterceptor openAPIInterceptor = new OpenAPIInterceptor(proxy);
        openAPIInterceptor.init(router);
        assertEquals(CONTINUE, openAPIInterceptor.handleRequest(exc));
        assertEquals(0, exc.getDestinations().size());
    }

    /**
     * OpenAPI allows relative server URLs, and without servers the default is "/". They name no backend, so the
     * destination stays as it was. The flow can then answer the request or choose the backend.
     */
    @ParameterizedTest
    @CsvSource(nullValues = "none", value = {
            "none, /pets",
            "/, /pets",
            "/v1, /v1/pets",
            "//localhost:3000/v1, /v1/pets",
    })
    void relativeServerKeepsDestination(String serverUrl, String uri, @TempDir Path dir) throws Exception {
        final var exc = get(uri).buildExchange();
        exc.setDestinations(new ArrayList<>(List.of(uri)));

        assertEquals(CONTINUE, createPetsInterceptor(dir, serverUrl == null ? List.of() : List.of(serverUrl)).handleRequest(exc));

        assertEquals(List.of(uri), exc.getDestinations());
        assertNull(exc.getProperty(SNI_SERVER_NAME));
    }

    @Test
    void relativeServerIsNoDestinationNextToAnAbsoluteOne(@TempDir Path dir) throws Exception {
        final var exc = get("/v1/pets").buildExchange();
        exc.setDestinations(new ArrayList<>(List.of("/v1/pets")));

        assertEquals(CONTINUE, createPetsInterceptor(dir, List.of("https://localhost:3000/v1", "/v1")).handleRequest(exc));

        assertEquals(List.of("https://localhost:3000/v1/pets"), exc.getDestinations());
        assertEquals("localhost", exc.getProperty(SNI_SERVER_NAME));
    }

    private OpenAPIInterceptor createPetsInterceptor(Path dir, List<String> serverUrls) throws IOException {
        final var servers = serverUrls.isEmpty() ? "" : "servers:\n" + serverUrls.stream().map("  - url: %s\n"::formatted).collect(joining());
        final var spec = new OpenAPISpec();
        spec.location = Files.writeString(dir.resolve("pets.oas.yaml"), """
                openapi: 3.0.3
                info:
                  title: Pets
                  version: "1"
                %spaths:
                  /pets:
                    get:
                      responses:
                        "200":
                          description: ok
                """.formatted(servers)).toString();
        final var interceptor = new OpenAPIInterceptor(createProxy(router, spec));
        interceptor.init(router);
        return interceptor;
    }

    @Test
    void validateRequest() throws Exception {

        specCustomers.validateRequests = YES;

        Exchange exc = new Exchange(null);
        exc.setOriginalRequestUri("/customers");
        exc.setRequest(new Request.Builder().method("POST").url(new URIFactory(), "/customers").contentType(APPLICATION_JSON).body(convert2JSON(invalidCustomer())).build());

        OpenAPIInterceptor interceptor = new OpenAPIInterceptor(createProxy(router, specCustomers));
        interceptor.init(router);
        assertEquals(RETURN, interceptor.handleRequest(exc));
        assertEquals(400,exc.getResponse().getStatusCode());

        assertEquals("POST", getMapFromResponse(exc).get("validation").get("method"));
        testValidationResults(getMapFromResponse(exc), "REQUEST");
    }

    @Test
    void manyValidationErrorsAreTruncated() throws Exception {
        specCustomers.validateRequests = YES;
        final var interceptor = new OpenAPIInterceptor(createProxy(router, specCustomers));
        interceptor.init(router);
        final var customer = new HashMap<String, Object>();
        for (int i = 0; i < 1000; i++)
            customer.put("unknown" + i, i);
        final var exc = post("/customers").contentType(APPLICATION_JSON).body(convert2JSON(customer)).buildExchange();

        assertEquals(RETURN, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
        final var validation = getMapFromResponse(exc).get("validation");
        assertEquals(10, ((Map<?, ?>) validation.get("errors")).size());
        assertEquals(true, validation.get("errorsTruncated"));
    }

    @Test
    void requestValidationErrorIsLoggedWithEscapedLineBreaks() throws Exception {
        specCustomers.validateRequests = YES;
        final var interceptor = new OpenAPIInterceptor(createProxy(router, specCustomers));
        interceptor.init(router);
        final var exc = post("/customers").contentType(APPLICATION_JSON)
                .body("{\"id\": \"1\", \"firstName\": \"a\\nFORGED log line\"}").buildExchange();

        final var log = captureLog(() -> interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(log.contains("a\\nFORGED log line"), log.getMessages().toString());
        assertFalse(log.contains("\nFORGED"), log.getMessages().toString());
    }

    /**
     * The statistics are kept as long as the proxy, so their size must not depend on the content of the requests.
     */
    @Test
    void validationStatisticsDoNotDependOnRequestValues() throws Exception {
        specCustomers.validateRequests = YES;
        final var proxy = createProxy(router, specCustomers);
        final var interceptor = new OpenAPIInterceptor(proxy);
        interceptor.init(router);

        for (int i = 0; i < 5; i++) {
            assertRejected(interceptor, get("/customers/a" + i), 400);
            assertRejected(interceptor, get("/unknown" + i), 404);
            assertRejected(interceptor, new Request.Builder().method("FOO" + i).url(new URIFactory(), "/customers"), 405);
            assertRejected(interceptor, post("/customers").contentType("text/x" + i).body("a"), 415);
            assertRejected(interceptor, post("/customers").contentType(APPLICATION_JSON)
                    .body("{\"id\": \"1\", \"firstName\": \"a\", \"unknown%d\": 1}".formatted(i)), 400);
        }

        final var stats = proxy.getValidationStatisticCollector().getStats();
        assertEquals(5, stats.size(), stats::toString);
        assertTrue(stats.values().stream().allMatch(count -> count == 5), stats::toString);
    }

    private static void assertRejected(OpenAPIInterceptor interceptor, Request.Builder request, int statusCode) throws Exception {
        final var exc = request.buildExchange();
        assertEquals(RETURN, interceptor.handleRequest(exc));
        assertEquals(statusCode, exc.getResponse().getStatusCode());
    }

    @Test
    void validateResponse() throws Exception {
        specCustomers.validateResponses = YES;
        Exchange exc = callPut(specCustomers);
        assertEquals("PUT",  getMapFromResponse(exc).get("validation").get("method"));
        testValidationResults(getMapFromResponse(exc), "RESPONSE");
    }

    @Test
    void requestValidationDisabledResponseValidationEnabled() throws Exception {
        specCustomers.validateResponses = YES;

        OpenAPIInterceptor interceptor = new OpenAPIInterceptor(createProxy(router, specCustomers));
        interceptor.init(router);

        Exchange requestExc = new Request.Builder().post("/customers").contentType(APPLICATION_JSON).body(convert2JSON(invalidCustomer())).buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(requestExc));
        assertNull(requestExc.getResponse());


        Exchange responseExc = new Request.Builder().put("/customers").contentType(APPLICATION_JSON).buildExchange();
        assertEquals(CONTINUE, interceptor.handleRequest(responseExc));

        responseExc.setResponse(Response.ok().contentType(APPLICATION_JSON).body(convert2JSON(invalidCustomer())).build());

        assertEquals(RETURN, interceptor.handleResponse(responseExc));
        assertEquals(500, responseExc.getResponse().getStatusCode());
        testValidationResults(getMapFromResponse(responseExc), "RESPONSE");
    }

    @Test
    void requestValidationDisabledResponseValidationEnabled_wrongPathBlocksRequest() throws Exception {
        specCustomers.validateResponses = YES;

        Exchange requestExc = new Request.Builder().get( "/does-not-exist").buildExchange();

        OpenAPIInterceptor interceptor = new OpenAPIInterceptor(createProxy(router, specCustomers));
        interceptor.init(router);

        assertEquals(RETURN, interceptor.handleRequest(requestExc));
        assertEquals(404, requestExc.getResponse().getStatusCode());
        assertEquals("/does-not-exist", getMapFromResponse(requestExc).get("validation").get("path"));
        assertTrue(getMapFromResponse(requestExc).get("validation").containsKey("errors"));
        assertTrue(((Map<?, ?>) getMapFromResponse(requestExc).get("validation").get("errors")).containsKey("REQUEST/PATH"));
    }

    @Test
    void requestValidationDisabledResponseValidationEnabled_wrongMethodBlocksRequest() throws Exception {
        specCustomers.validateResponses = YES;

        Exchange requestExc = new Exchange(null);
        requestExc.setOriginalRequestUri("/customers");
        requestExc.setRequest(new Request.Builder().method("PATCH").url(new URIFactory(), "/customers").build());

        OpenAPIInterceptor interceptor = new OpenAPIInterceptor(createProxy(router, specCustomers));
        interceptor.init(router);

        assertEquals(RETURN, interceptor.handleRequest(requestExc));
        assertEquals(405, requestExc.getResponse().getStatusCode());
        assertEquals("GET, PUT, POST", requestExc.getResponse().getHeader().getFirstValue(ALLOW));
        assertEquals("PATCH", getMapFromResponse(requestExc).get("validation").get("method"));
        assertTrue(((Map<?, ?>) getMapFromResponse(requestExc).get("validation").get("errors")).containsKey("REQUEST/METHOD"));
    }

    @Test
    void requestValidationEnabledResponseValidationDisabled() throws Exception {
        specCustomers.validateRequests = YES;

        OpenAPIInterceptor interceptor = new OpenAPIInterceptor(createProxy(router, specCustomers));
        interceptor.init(router);

        Exchange requestExc = new Exchange(null);
        requestExc.setOriginalRequestUri("/customers");
        requestExc.setRequest(new Request.Builder().method("POST").url(new URIFactory(), "/customers").contentType(APPLICATION_JSON).body(convert2JSON(invalidCustomer())).build());

        assertEquals(RETURN, interceptor.handleRequest(requestExc));
        assertEquals(400, requestExc.getResponse().getStatusCode());
        testValidationResults(getMapFromResponse(requestExc), "REQUEST");

        Exchange responseExc = new Exchange(null);
        responseExc.setOriginalRequestUri("/customers");
        responseExc.setRequest(new Request.Builder().method("PUT").url(new URIFactory(), "/customers").contentType(APPLICATION_JSON).build());

        assertEquals(CONTINUE, interceptor.handleRequest(responseExc));

        responseExc.setResponse(Response.ok().contentType(APPLICATION_JSON).body(convert2JSON(invalidCustomer())).build());

        assertEquals(CONTINUE, interceptor.handleResponse(responseExc));
        assertEquals(200, responseExc.getResponse().getStatusCode());
    }

    @Test
    void storesValidationPlanForResponseChecks() throws Exception {
        specCustomers.validateResponses = YES;

        Exchange exc = new Exchange(null);
        exc.setOriginalRequestUri("/customers");
        exc.setRequest(new Request.Builder().method("PUT").url(new URIFactory(), "/customers").contentType(APPLICATION_JSON).build());

        OpenAPIInterceptor interceptor = new OpenAPIInterceptor(createProxy(router, specCustomers));
        interceptor.init(router);

        assertEquals(CONTINUE, interceptor.handleRequest(exc));
        assertNotNull(exc.getProperty(OpenAPIInterceptor.OPENAPI_VALIDATOR_CTX_PROPERTY, OpenAPIValidator.ValidationPlan.class));
    }

    @Test
    void validateResponseLessDetails() throws Exception {
        specCustomers.validateResponses = YES;
        specCustomers.validationDetails = NO;
        assertEquals("Message validation failed!", getMapFromResponse(callPut(specCustomers)).get("validation").get("error"));
    }

    /**
     * A body failure that is not the request's (here: unattributed) is an internal error. Production
     * hides its detail, so the response has to point to the log entry through a log key.
     */
    @Test
    void nonRequestBodyFailureInProductionGivesLogKey() throws Exception {
        specCustomers.validateRequests = YES;

        var productionRouter = DummyTestRouter.productionRouter();
        try {
            var interceptor = new OpenAPIInterceptor(createProxy(productionRouter, specCustomers));
            interceptor.init(productionRouter);

            var requestExc = post("/customers").contentType(APPLICATION_JSON).buildExchange();
            requestExc.getRequest().setBody(new Body(new byte[0]) {
                @Override
                public void read() {
                    throw new ReadingBodyException("backend went away");
                }
            });

            assertEquals(RETURN, interceptor.handleRequest(requestExc));
            assertEquals(500, requestExc.getResponse().getStatusCode());
            assertEquals("https://membrane-api.io/problems/internal", parse(requestExc.getResponse()).getType());
            assertTrue(requestExc.getResponse().getBodyAsStringDecoded().contains("See server log (key:"),
                    "Expected a log key in the hidden detail, but got: " + requestExc.getResponse().getBodyAsStringDecoded());
        } finally {
            productionRouter.stop();
        }
    }

    /**
     * An unexpected error while validating is the gateway's fault, not the caller's.
     */
    @Test
    void unexpectedValidationErrorIsInternal() throws Exception {
        specCustomers.validateRequests = YES;

        var requestExc = post("/customers").contentType(APPLICATION_JSON).buildExchange();
        requestExc.getRequest().setBody(new Body(new byte[0]) {
            @Override
            public void read() {
                throw new IllegalStateException("validator bug");
            }
        });

        var interceptor = new OpenAPIInterceptor(createProxy(router, specCustomers));
        interceptor.init(router);

        assertEquals(RETURN, interceptor.handleRequest(requestExc));
        assertEquals(500, requestExc.getResponse().getStatusCode());
        assertEquals("https://membrane-api.io/problems/internal", parse(requestExc.getResponse()).getType());
    }

    /**
     * The response flow does not answer a body failure itself. It lets the FlowController report it,
     * which tells the backend's body from the sender's.
     */
    @Test
    void responseBodyFailureIsLeftToTheFlowController() throws Exception {
        specCustomers.validateResponses = YES;

        var interceptor = new OpenAPIInterceptor(createProxy(router, specCustomers));
        interceptor.init(router);

        var exc = put("/customers").contentType(APPLICATION_JSON).buildExchange();
        exc.setOriginalRequestUri("/customers");
        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        var response = Response.ok().contentType(APPLICATION_JSON).build();
        // A Content-Length of 0 makes the validator skip the body
        response.getHeader().removeFields(CONTENT_LENGTH);
        response.setBody(new Body(closedChannel("{"), 1000));
        exc.setResponse(response);

        assertThrows(ReadingBodyException.class, () -> interceptor.handleResponse(exc));
    }

    @NotNull
    private Exchange callPut(OpenAPISpec spec) throws Exception {
        Exchange exc = new Exchange(null);
        exc.setOriginalRequestUri("/customers");
        exc.setRequest(new Request.Builder().method("PUT").url(new URIFactory(), "/customers").contentType(APPLICATION_JSON).build());

        OpenAPIInterceptor interceptor = new OpenAPIInterceptor(createProxy(router, spec));
        interceptor.init(router);

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        exc.setResponse(Response.ok().contentType(APPLICATION_JSON).body(convert2JSON(invalidCustomer())).build());
        assertEquals(RETURN, interceptor.handleResponse(exc));
        assertEquals(500,exc.getResponse().getStatusCode());
        return exc;
    }

    private Map<String, Object> invalidCustomer() {
        Map<String, Object> customer = new HashMap<>();
        customer.put("id", "CUST-7");
        customer.put("age", 110);
        customer.put("foo", 110);
        return customer;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void testValidationResults(Map<String, Map<String,Object>> errors1, String direction) {
        Map<String,Object> errors = errors1.get("validation");

        assertEquals("/customers", errors.get("uriTemplate"));
        assertEquals("/customers", errors.get("path"));

        Map<String,Object> validationErrors = (Map<String, Object>) errors.get("errors");

        assertEquals(3,validationErrors.size());

        Map<String,Object> m1 = (Map<String, Object>) ((List)validationErrors.get( direction + "/BODY#/foo")).getFirst();
        assertEquals("Customer",m1.get("complexType"));
        assertEquals("object",m1.get("schemaType"));

        assertTrue(((String)m1.get("message")).contains("additional properties"));

        Map<String,Object> m2 = (Map<String, Object>) ((List)validationErrors.get(direction + "/BODY#/firstName")).getFirst();

        assertEquals("Customer",m2.get("complexType"));
        assertEquals("object",m2.get("schemaType"));
        assertTrue(((String)m2.get("message")).contains("missing"));

        Map<String,Object> m3 = (Map<String, Object>) ((List)validationErrors.get(direction + "/BODY#/age")).getFirst();

        assertEquals("Customer",m3.get("complexType"));
        assertEquals("integer",m3.get("schemaType"));
        assertTrue(((String)m3.get("message")).contains("maximum"));
    }
}
