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
package com.predic8.membrane.core.interceptor.oauth2client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.oauth2.authorizationservice.DynamicRegistration;
import com.predic8.membrane.core.interceptor.oauth2.authorizationservice.MembraneAuthorizationService;
import com.predic8.membrane.core.interceptor.oauth2client.rf.PublicUrlManager;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.router.TestRouter;
import com.predic8.membrane.core.util.ConfigurationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static com.predic8.membrane.core.http.Header.LOCATION;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Response.internalServerError;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePort;
import static java.net.http.HttpResponse.BodyHandlers.discarding;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

/**
 * An oauth2Resource2 that registers itself as a client at the authorization server.
 */
class OAuth2DynamicRegistrationTest {

    /** The redirect_uris of each registration the authorization server received. */
    private final List<List<String>> registrations = new CopyOnWriteArrayList<>();
    private volatile boolean registrationFails;
    private volatile long registrationDelay;
    private final AtomicInteger registrationAttempts = new AtomicInteger();
    private TestRouter router;
    private String authorizationServer;
    private String registrationEndpoint;

    @BeforeEach
    void setUp() throws Exception {
        final var port = freePort();
        authorizationServer = "http://localhost:%d".formatted(port);
        registrationEndpoint = authorizationServer + "/register";
        router = new TestRouter();
        router.add(authorizationServerProxy(port));
        router.start();
    }

    @AfterEach
    void tearDown() {
        router.stop();
    }

    private ServiceProxy authorizationServerProxy(int port) {
        final var sp = new ServiceProxy(new ServiceProxyKey(port), null, 0);
        sp.getFlow().add(new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                if (exc.getRequest().getUri().equals("/register")) {
                    registrationAttempts.incrementAndGet();
                    sleep(registrationDelay);
                }
                if (registrationFails && exc.getRequest().getUri().equals("/register")) {
                    exc.setResponse(internalServerError().build());
                    return RETURN;
                }
                exc.setResponse(ok().contentType(APPLICATION_JSON).body(answer(exc)).build());
                return RETURN;
            }
        });
        return sp;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String answer(Exchange exc) {
        if (!exc.getRequest().getUri().equals("/register"))
            return """
                    {"token_endpoint":"%1$s/token","authorization_endpoint":"%1$s/auth","registration_endpoint":"%2$s"}"""
                    .formatted(authorizationServer, registrationEndpoint);
        try {
            registrations.add(List.of(new ObjectMapper().convertValue(
                    new ObjectMapper().readTree(exc.getRequest().getBodyAsStringDecoded()).get("redirect_uris"), String[].class)));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return """
                {"client_id":"client-%d","client_secret":"secret"}""".formatted(registrations.size());
    }

    @Test
    void publicURLIsRequired() {
        final var e = assertThrows(ConfigurationException.class, () -> createOAuth2Client(null));

        assertTrue(e.getMessage().contains("publicURL"), e.getMessage());
        assertEquals(List.of(), registrations);
    }

    @Test
    void configuredPublicURLsAreRegisteredOnce() throws Exception {
        final var oauth2 = createOAuth2Client("https://a.example.com https://b.example.com/");

        final var location = loginLocation(oauth2, "a.example.com");
        loginLocation(oauth2, "a.example.com");

        assertEquals(List.of(List.of("https://a.example.com/oauth2callback", "https://b.example.com/oauth2callback")), registrations);
        assertTrue(location.contains("client_id=client-1&"), location);
    }

    /**
     * Only the configured URLs are registered, whatever the URL of the request is.
     */
    @Test
    void hostOfTheRequestIsNotRegistered() throws Exception {
        final var oauth2 = createOAuth2Client("https://a.example.com");

        final var location = loginLocation(oauth2, "other.example.net");

        assertEquals(List.of(List.of("https://a.example.com/oauth2callback")), registrations);
        assertTrue(location.contains("redirect_uri=https://a.example.com/oauth2callback&"), location);
    }

    /**
     * All APIs are initialized before the first port is opened, so the registration has to wait until a login.
     */
    @Test
    void registrationEndpointIsRoutedThroughTheSameRouter() throws Exception {
        final var registrationPort = freePort();
        registrationEndpoint = "http://localhost:%d/register".formatted(registrationPort);
        final var port = freePort();
        final var api = new ServiceProxy(new ServiceProxyKey(port), null, 0);
        api.getFlow().add(newOAuth2Client("https://a.example.com"));

        final var gateway = new TestRouter();
        try (var client = HttpClient.newHttpClient()) {
            gateway.add(api);
            gateway.add(authorizationServerProxy(registrationPort));
            gateway.start();

            final var response = client.send(HttpRequest.newBuilder(URI.create("http://localhost:%d/foo".formatted(port))).build(), discarding());

            assertEquals(302, response.statusCode());
            final var location = response.headers().firstValue(LOCATION).orElseThrow();
            assertTrue(location.contains("client_id=client-1&"), location);
            assertEquals(List.of(List.of("https://a.example.com/oauth2callback")), registrations);
        } finally {
            gateway.stop();
        }
    }

    @Test
    void concurrentFirstLoginsRegisterOnce() throws Exception {
        final var oauth2 = createOAuth2Client("https://a.example.com");
        final var start = new CountDownLatch(1);
        final var logins = new ArrayList<Future<String>>();

        try (var executor = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 8; i++)
                logins.add(executor.submit(() -> {
                    start.await();
                    return loginLocation(oauth2, "a.example.com");
                }));
            start.countDown();
            for (final var login : logins) {
                final var location = login.get(30, SECONDS);
                assertTrue(location.contains("client_id=client-1&"), location);
            }
        }

        assertEquals(List.of(List.of("https://a.example.com/oauth2callback")), registrations);
    }

    /**
     * Logins that wait for a registration do not repeat it one after another if it fails.
     */
    @Test
    void waitingLoginsShareAFailedRegistration() throws Exception {
        final var oauth2 = createOAuth2Client("https://a.example.com");
        registrationFails = true;
        registrationDelay = 2_000;
        final var logins = new ArrayList<Future<String>>();

        try (var executor = Executors.newFixedThreadPool(5)) {
            for (int i = 0; i < 5; i++)
                logins.add(executor.submit(() -> loginLocation(oauth2, "a.example.com")));
            for (final var login : logins)
                assertNull(login.get(30, SECONDS));
        }

        assertEquals(1, registrationAttempts.get());
    }

    /**
     * A client can be configured together with "registration", whose plugins and ssl are also used for the discovery.
     */
    @Test
    void configuredClientIsNotReplaced() throws Exception {
        final var oauth2 = newOAuth2Client(null);
        oauth2.getAuthService().setClientId("configured");
        oauth2.getAuthService().setClientSecret("secret");
        oauth2.init(router);

        final var location = loginLocation(oauth2, "a.example.com");

        assertTrue(location.contains("client_id=configured&"), location);
        assertEquals(0, registrationAttempts.get());
    }

    /**
     * With "retryInit" the interceptors of an API that could not be started are initialized again.
     */
    @Test
    void secondInitDoesNotRegisterAgain() throws Exception {
        final var oauth2 = createOAuth2Client("https://a.example.com");
        loginLocation(oauth2, "a.example.com");

        oauth2.init(router);
        final var location = loginLocation(oauth2, "a.example.com");

        assertEquals(List.of(List.of("https://a.example.com/oauth2callback")), registrations);
        assertTrue(location.contains("client_id=client-1&"), location);
    }

    @Test
    void failedRegistrationIsRepeatedByTheNextLogin() throws Exception {
        final var oauth2 = createOAuth2Client("https://a.example.com");
        registrationFails = true;
        assertNull(loginLocation(oauth2, "a.example.com"));
        assertEquals(List.of(), registrations);

        registrationFails = false;
        final var location = loginLocation(oauth2, "a.example.com");

        assertEquals(List.of(List.of("https://a.example.com/oauth2callback")), registrations);
        assertTrue(location.contains("client_id=client-1&"), location);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", " \t\n "})
    void blankPublicURLCountsAsMissing(String publicURL) {
        final var e = assertThrows(ConfigurationException.class, () -> createOAuth2Client(publicURL));

        assertTrue(e.getMessage().contains("publicURL"), e.getMessage());
        assertEquals(List.of(), registrations);
    }

    @Test
    void whitespaceAroundPublicURLsIsIgnored() throws Exception {
        final var oauth2 = createOAuth2Client("  https://a.example.com\n https://b.example.com ");

        final var location = loginLocation(oauth2, "other.example.net");

        assertEquals(List.of(List.of("https://a.example.com/oauth2callback", "https://b.example.com/oauth2callback")), registrations);
        assertTrue(location.contains("redirect_uri=https://a.example.com/oauth2callback&"), location);
    }

    private OAuth2Resource2Interceptor createOAuth2Client(String publicURL) {
        final var oauth2 = newOAuth2Client(publicURL);
        oauth2.init(router);
        return oauth2;
    }

    private OAuth2Resource2Interceptor newOAuth2Client(String publicURL) {
        final var auth = new MembraneAuthorizationService();
        auth.setSrc(authorizationServer);
        auth.setDynamicRegistration(new DynamicRegistration());

        final var oauth2 = new OAuth2Resource2Interceptor();
        oauth2.setAuthService(auth);
        if (publicURL != null) {
            final var publicUrlManager = new PublicUrlManager();
            publicUrlManager.setPublicURL(publicURL);
            oauth2.setPublicUrlManager(publicUrlManager);
        }
        return oauth2;
    }

    private static String loginLocation(OAuth2Resource2Interceptor oauth2, String host) throws Exception {
        final var exc = get("/foo").header("Host", host).buildExchange();
        exc.setOriginalRequestUri("/foo");
        exc.setProxy(new ServiceProxy(new ServiceProxyKey(2000), "backend.example.com", 80));
        exc.getDestinations().clear();
        exc.getDestinations().add("http://backend.example.com/foo");

        oauth2.handleRequest(exc);

        return exc.getResponse().getHeader().getFirstValue(LOCATION);
    }
}
