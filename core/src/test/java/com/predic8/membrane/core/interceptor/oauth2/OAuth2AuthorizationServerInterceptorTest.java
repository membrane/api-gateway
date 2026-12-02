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

package com.predic8.membrane.core.interceptor.oauth2;

import com.fasterxml.jackson.databind.*;
import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.authentication.session.*;
import com.predic8.membrane.core.interceptor.authentication.session.StaticUserDataProvider.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.router.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.util.*;

import static com.predic8.membrane.core.http.MimeType.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The authorization server is nested in an API with <code>path: /eu/auth</code>. Routing ignores path parameters and
 * merges duplicate slashes, so each endpoint must accept these spellings too.
 */
class OAuth2AuthorizationServerInterceptorTest {

    private static final String CALLBACK = "http://localhost:2001/oauth2callback";

    private TestRouter router;
    private OAuth2AuthorizationServerInterceptor oasi;

    @BeforeEach
    void setUp() {
        router = new TestRouter();
        router.start();

        oasi = new OAuth2AuthorizationServerInterceptor() {
            @Override
            public String computeBasePath() {
                return "/eu/auth";
            }
        };
        final var users = new StaticUserDataProvider();
        final var john = new UserConfig("john", "password");
        john.getAttributes().put("email", "e@mail.com");
        users.setUsers(new ArrayList<>(List.of(john)));
        oasi.setUserDataProvider(users);
        final var clients = new StaticClientList();
        clients.setClients(new ArrayList<>(List.of(new Client("abc", "def", CALLBACK, "authorization_code,password"))));
        oasi.setClientList(clients);
        final var claims = new ClaimList();
        claims.setValue("username email sub");
        claims.setScopes(new ArrayList<>(List.of(new ClaimList.Scope("profile", "username email"))));
        oasi.setClaimList(claims);
        oasi.setLocation("src/test/resources/oauth2/loginDialog/dialog");
        oasi.setConsentFile("src/test/resources/oauth2/consentFile.json");
        oasi.setPath("/login/");
        oasi.setIssuer("http://localhost:2001/eu/auth");
        oasi.init(router);
    }

    @AfterEach
    void tearDown() {
        router.stop();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/eu/auth", "/eu//auth", "/eu;x=1/auth"})
    void tokenEndpoint(String base) throws Exception {
        final var exc = send(Request.post(base + "/oauth2/token")
                .contentType(APPLICATION_X_WWW_FORM_URLENCODED)
                .body("grant_type=password&username=john&password=password&client_id=abc&client_secret=def"));

        assertEquals(200, exc.getResponse().getStatusCode(), exc.getResponse().getBodyAsStringDecoded());
        assertTrue(json(exc).has("access_token"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/eu/auth", "/eu//auth", "/eu;x=1/auth"})
    void discoveryKeepsConfiguredPath(String base) throws Exception {
        final var exc = send(Request.get(base + "/.well-known/openid-configuration"));

        assertEquals(200, exc.getResponse().getStatusCode(), exc.getResponse().getBodyAsStringDecoded());
        assertEquals("http://localhost:2001/eu/auth/oauth2/token", json(exc).get("token_endpoint").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/eu/auth", "/eu//auth", "/eu;x=1/auth"})
    void certsEndpoint(String base) throws Exception {
        final var exc = send(Request.get(base + "/oauth2/certs"));

        assertEquals(200, exc.getResponse().getStatusCode(), exc.getResponse().getBodyAsStringDecoded());
        assertTrue(json(exc).has("keys"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/eu/auth", "/eu//auth", "/eu;x=1/auth"})
    void loginDialogShowsLoginPage(String base) throws Exception {
        final var exc = Request.get(base + "/login/").buildExchange();
        oasi.getSessionManager().createSession(exc);

        handle(exc);

        assertEquals(200, exc.getResponse().getStatusCode(), exc.getResponse().getBodyAsStringDecoded());
        assertTrue(exc.getResponse().getBodyAsStringDecoded().contains("/eu/auth/login/"), exc.getResponse().getBodyAsStringDecoded());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/eu/auth", "/eu//auth", "/eu;x=1/auth"})
    void codeFlowRedirectsWithStateOfSession(String base) throws Exception {
        final var exc = Request.get(base + "/").buildExchange();
        oasi.getSessionManager().createSession(exc).preAuthorize("john", new HashMap<>(Map.of(
                "response_type", "code",
                "scope", "profile",
                "redirect_uri", CALLBACK,
                "state", "abc123",
                "client_id", "abc")));

        handle(exc);

        assertEquals(302, exc.getResponse().getStatusCode(), exc.getResponse().getBodyAsStringDecoded());
        final var location = exc.getResponse().getHeader().getFirstValue("Location");
        assertTrue(location.startsWith(CALLBACK + "?code="), location);
        assertTrue(location.endsWith("&state=abc123"), location);
    }

    private Exchange send(Request.Builder builder) {
        final var exc = builder.buildExchange();
        handle(exc);
        return exc;
    }

    private void handle(Exchange exc) {
        exc.setOriginalRequestUri(exc.getRequest().getUri());
        exc.setProxy(new NullProxy());
        oasi.handleRequest(exc);
    }

    private static JsonNode json(Exchange exc) throws Exception {
        return new ObjectMapper().readTree(exc.getResponse().getBodyAsStringDecoded());
    }
}
