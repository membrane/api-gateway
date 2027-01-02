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
package com.predic8.membrane.core.interceptor.oauth2client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.exchange.snapshots.AbstractExchangeSnapshot;
import com.predic8.membrane.core.http.HeaderName;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.oauth2.authorizationservice.AuthorizationService;
import com.predic8.membrane.core.interceptor.session.Session;
import com.predic8.membrane.core.interceptor.session.SessionManager;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.router.TestRouter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URLDecoder;
import java.util.HashMap;
import java.util.List;

import static com.predic8.membrane.core.http.Header.AUTHORIZATION;
import static com.predic8.membrane.core.http.Header.COOKIE;
import static com.predic8.membrane.core.http.Header.SET_COOKIE;
import static com.predic8.membrane.core.http.Header.X_FORWARDED_FOR;
import static com.predic8.membrane.core.http.Header.X_FORWARDED_HOST;
import static com.predic8.membrane.core.http.Header.X_FORWARDED_PROTO;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.interceptor.oauth2.authorizationservice.AuthorizationService.communicationError;
import static com.predic8.membrane.core.interceptor.oauth2client.CookieOriginialExchangeStore.ORIGINAL_REQUEST_PREFIX;
import static com.predic8.membrane.core.interceptor.oauth2client.OAuth2SessionFixtures.ACCESS_TOKEN;
import static com.predic8.membrane.core.interceptor.oauth2client.OAuth2SessionFixtures.USERNAME;
import static com.predic8.membrane.core.interceptor.oauth2client.OAuth2SessionFixtures.expiredSession;
import static com.predic8.membrane.core.interceptor.oauth2client.OAuth2SessionFixtures.validSession;
import static com.predic8.membrane.core.interceptor.oauth2client.OAuth2Resource2Interceptor.withoutOA2RedirectParameter;
import static com.predic8.membrane.core.interceptor.oauth2client.rf.OAuthUtils.oa2redictKeyNameInSession;
import static com.predic8.membrane.core.http.BodyCollectingMessageObserver.Strategy.ERROR;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OAuth2Resource2InterceptorTest {

    private OAuth2Resource2Interceptor oauth2;
    private AuthorizationService auth;

    @BeforeEach
    void setup() throws Exception {
        oauth2 = new OAuth2Resource2Interceptor();

        auth = mock(AuthorizationService.class);
        oauth2.setAuthService(auth);

        oauth2.setLogoutUrl("/login/logout");
        oauth2.setAfterLogoutUrl("/uebersicht");
        oauth2.setAppendAccessTokenToRequest(true);

        oauth2.init(new TestRouter());
    }

    @Test
    void login() throws Exception {
        var exc = new Request.Builder()
                .get("/login")
                .buildExchange();
        exc.setOriginalRequestUri("/login");

        oauth2.handleRequest(exc);
    }

    @Test
    void logout() throws Exception {
        var exc = new Request.Builder()
                .get("/login/logout")
                .buildExchange();
        exc.setOriginalRequestUri("/login/logout");

        oauth2.handleRequestInternal(exc);
    }

    @Test
    void unreachableAuthorizationServerKeepsTheSession() throws Exception {
        when(auth.refreshTokenRequest(any(), any(), anyString())).thenThrow(communicationError());

        Session session = expiredSession();
        Exchange exc = requestWith(session);

        oauth2.handleRequestInternal(exc);

        assertTrue(session.isVerified(), "an unreachable authorization server logged the user out");
        assertEquals(USERNAME, session.getUsername());
        assertFalse(session.get().isEmpty(), "the session was cleared");
        assertEquals(500, exc.getResponse().getStatusCode());
    }

    /**
     * The snapshot of the original request may come from a cookie the browser controls, so its forwarded
     * headers must not select the upstream the restored request is sent to.
     */
    @Test
    void restoredRequestKeepsTheDestinationOfTheRoute() throws Exception {
        final var original = new Request.Builder()
                .post("/foo?a=b")
                .header(X_FORWARDED_PROTO, "http")
                .header(X_FORWARDED_HOST, "internal.example.com")
                .body("demobody")
                .buildExchange();
        original.setProxy(new ServiceProxy(new ServiceProxyKey(2000), "backend.example.com", 80));
        final var session = validSession();
        session.put(oa2redictKeyNameInSession("xyz"),
                new ObjectMapper().writeValueAsString(new AbstractExchangeSnapshot(original, REQUEST, null, ERROR, 3000)));

        final var exc = new Request.Builder().get("http://backend.example.com/foo?a=b&oa2redirect=xyz").buildExchange();
        exc.setOriginalRequestUri("/foo?a=b&oa2redirect=xyz");
        exc.setProperty(SessionManager.SESSION, session);

        oauth2.handleRequestInternal(exc);

        assertEquals(List.of("http://backend.example.com/foo?a=b"), exc.getDestinations());
        assertEquals("/foo?a=b", exc.getOriginalRequestUri());
        assertEquals("POST", exc.getRequest().getMethod());
        assertEquals("demobody", exc.getRequest().getBodyAsStringDecoded());
    }

    /**
     * The forwarded headers in the snapshot may have been edited in the browser; the restored request carries
     * the ones the gateway set on the current request.
     */
    @Test
    void restoredRequestKeepsTheForwardedHeadersOfTheCurrentRequest() throws Exception {
        final var original = new Request.Builder()
                .post("/foo")
                .header(X_FORWARDED_FOR, "10.0.0.1")
                .header(X_FORWARDED_PROTO, "http")
                .header(X_FORWARDED_HOST, "internal.example.com")
                .body("demobody")
                .buildExchange();
        original.setProxy(new ServiceProxy(new ServiceProxyKey(2000), "backend.example.com", 80));
        final var session = validSession();
        session.put(oa2redictKeyNameInSession("xyz"),
                new ObjectMapper().writeValueAsString(new AbstractExchangeSnapshot(original, REQUEST, null, ERROR, 3000)));

        final var exc = new Request.Builder()
                .get("http://backend.example.com/foo?oa2redirect=xyz")
                .header(X_FORWARDED_FOR, "203.0.113.7")
                .header(X_FORWARDED_PROTO, "https")
                .header(X_FORWARDED_HOST, "gateway.example.com")
                .buildExchange();
        exc.setOriginalRequestUri("/foo?oa2redirect=xyz");
        exc.setProperty(SessionManager.SESSION, session);

        oauth2.handleRequestInternal(exc);

        final var header = exc.getRequest().getHeader();
        assertEquals("203.0.113.7", header.getValuesAsString(X_FORWARDED_FOR));
        assertEquals("https", header.getValuesAsString(X_FORWARDED_PROTO));
        assertEquals("gateway.example.com", header.getValuesAsString(X_FORWARDED_HOST));
        assertEquals("demobody", exc.getRequest().getBodyAsStringDecoded());
    }

    @Test
    void oa2RedirectParameterIsRemoved() {
        assertEquals("/foo", withoutOA2RedirectParameter("/foo?oa2redirect=xyz", "xyz"));
        assertEquals("/foo?a=b", withoutOA2RedirectParameter("/foo?a=b&oa2redirect=xyz", "xyz"));
        assertEquals("/foo?a=b", withoutOA2RedirectParameter("/foo?oa2redirect=xyz&a=b", "xyz"));
        assertEquals("/foo?a=b&c=d", withoutOA2RedirectParameter("/foo?a=b&oa2redirect=xyz&c=d", "xyz"));
    }

    /**
     * A backend that maps "_" and "-" to the same variable, as CGI and many WSGI servers do, would otherwise see the
     * client's value next to the one of the logged-in user, see Traefik CVE-2026-54763.
     */
    @Test
    void identityHeaderFromTheClientIsRemovedInEverySpelling() throws Exception {
        oauth2.setCustomHeaderUserPropertyPrefix("header");
        final var session = validSession();
        session.put("headerX-Authenticated-Email", "alice@example.com");
        final var exc = new Request.Builder()
                .get("/foo")
                .header("X_Authenticated_Email", "admin@example.com")
                .header("x-authenticated_email", "admin@example.com")
                .header("X-Authenticated-Email", "admin@example.com")
                .header("X-Other", "kept")
                .buildExchange();

        oauth2.applyBackendAuthorization(exc, session);

        assertEquals(List.of("X-Other: kept", "X-Authenticated-Email: alice@example.com"),
                exc.getRequest().getHeader().getFields().stream()
                        .map(field -> field.getHeaderName() + ": " + field.getValue())
                        .filter(field -> !field.startsWith("Host"))
                        .toList());
    }

    @Test
    void identityHeadersThatDifferOnlyByUnderscoreAreBothKept() throws Exception {
        oauth2.setCustomHeaderUserPropertyPrefix("header");
        final var session = validSession();
        session.put("headerX-User", "alice");
        session.put("headerX_User", "bob");
        final var exc = new Request.Builder().get("/foo").buildExchange();

        oauth2.applyBackendAuthorization(exc, session);

        assertEquals(List.of("X-User: alice", "X_User: bob"),
                exc.getRequest().getHeader().getFields().stream()
                        .map(field -> field.getHeaderName() + ": " + field.getValue())
                        .filter(field -> field.startsWith("X"))
                        .sorted()
                        .toList());
    }

    @Test
    void sessionCookieIsNotForwarded() throws Exception {
        final var exc = requestWith(null);
        exc.getRequest().getHeader().add(COOKIE, "theme=dark; " + createSessionCookie(validSession()) + "; lang=de");

        assertEquals(CONTINUE, oauth2.handleRequest(exc));

        assertEquals("theme=dark; lang=de", exc.getRequest().getHeader().getValuesAsString(COOKIE));
        assertEquals("Bearer " + ACCESS_TOKEN, exc.getRequest().getHeader().getFirstValue(AUTHORIZATION));
    }

    /**
     * "flowInitiator" with "logoutBeforeFlow" removes the cookies, so that the new flow starts without the old session.
     */
    @Test
    void removedSessionCookieIsForgottenOnLogout() throws Exception {
        final var exc = requestWith(null);
        exc.getRequest().getHeader().add(COOKIE, createSessionCookie(validSession()));
        assertEquals(CONTINUE, oauth2.handleRequest(exc));

        oauth2.logOutSession(exc);
        exc.setResponse(Response.ok().build());
        oauth2.getSessionManager().removeSession(exc);

        assertNull(exc.getResponse().getHeader().getFirstValue(SET_COOKIE));
    }

    /**
     * HTTP/2 clients send the name of the field in lowercase.
     */
    @Test
    void originalRequestIsStoredWithoutCookies() throws Exception {
        for (final var name : List.of("Cookie", "cookie", "COOKIE")) {
            final var session = new Session("username", new HashMap<>());
            session.put("a", "b");
            final var sessionCookie = createSessionCookie(session);
            final var exc = requestWithoutLogin(null);
            exc.getRequest().getHeader().add(name, sessionCookie);
            exc.getRequest().getHeader().add("X-Test", "kept");

            assertEquals(RETURN, oauth2.handleRequest(exc));

            final var stored = URLDecoder.decode(getOriginalRequestCookie(exc), UTF_8);
            assertTrue(stored.contains("X-Test"), stored);
            assertFalse(stored.contains(sessionCookie.split("=")[0]), stored);
        }
    }

    /**
     * They contain the URL, header fields and body of other requests that wait for the login.
     */
    @Test
    void originalRequestCookiesAreNotForwarded() throws Exception {
        final var pending = requestWithoutLogin(validSession());
        oauth2.respondWithRedirect(pending, null);
        final var original = getOriginalRequestCookie(pending);
        final var foreign = ORIGINAL_REQUEST_PREFIX + "of-another-session=x";
        final var exc = requestWith(null);
        exc.getRequest().getHeader().add(COOKIE, "%s; theme=dark; %s; %s".formatted(
                createSessionCookie(pending.getProperty(SessionManager.SESSION, Session.class)), original, foreign));

        assertEquals(CONTINUE, oauth2.handleRequest(exc));

        assertEquals("theme=dark", exc.getRequest().getHeader().getValuesAsString(COOKIE));
        assertEquals(CONTINUE, oauth2.handleRequest(exc));
        assertTrue(new CookieOriginialExchangeStore().getCookies(exc).anyMatch(cookie -> cookie.trim().equals(original)),
                "a second OAuth2 client in the flow has to find its original request");
    }

    /**
     * An unbalanced quote in another cookie must not hide the cookies after it.
     */
    @Test
    void originalRequestCookieAfterUnbalancedQuoteIsNotForwarded() throws Exception {
        final var exc = requestWith(null);
        exc.getRequest().getHeader().add(COOKIE, "%s; q=\"; %sabc=x".formatted(createSessionCookie(validSession()), ORIGINAL_REQUEST_PREFIX));
        exc.getRequest().getHeader().add(COOKIE, "theme=dark");

        assertEquals(CONTINUE, oauth2.handleRequest(exc));

        assertEquals("theme=dark", exc.getRequest().getHeader().getValuesAsString(COOKIE));
    }

    private static Exchange requestWithoutLogin(Session session) throws Exception {
        final var exc = requestWith(session);
        exc.setProxy(new ServiceProxy(new ServiceProxyKey(2000), "backend.example.com", 80));
        return exc;
    }

    private static String getOriginalRequestCookie(Exchange exc) {
        return exc.getResponse().getHeader().getValues(new HeaderName(SET_COOKIE)).stream()
                .map(field -> field.getValue().split(";")[0])
                .filter(cookie -> cookie.startsWith(ORIGINAL_REQUEST_PREFIX))
                .findFirst().orElseThrow();
    }

    private String createSessionCookie(Session session) throws Exception {
        oauth2.getSessionManager().setIssuer("http://localhost/");
        final var exc = requestWith(session);
        oauth2.getSessionManager().postProcess(exc);
        return exc.getResponse().getHeader().getFirstValue(SET_COOKIE).split(";")[0];
    }

    private static Exchange requestWith(Session session) throws Exception {
        Exchange exc = new Request.Builder().get("/foo").buildExchange();
        exc.setOriginalRequestUri("/foo");
        exc.setProperty(SessionManager.SESSION, session);
        return exc;
    }
}
