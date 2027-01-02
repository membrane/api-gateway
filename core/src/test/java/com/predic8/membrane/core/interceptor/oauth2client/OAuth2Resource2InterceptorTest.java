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
import com.predic8.membrane.core.HttpRouter;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.exchange.snapshots.AbstractExchangeSnapshot;
import com.predic8.membrane.core.http.HeaderName;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.oauth2.OAuth2AnswerParameters;
import com.predic8.membrane.core.interceptor.oauth2.authorizationservice.AuthorizationService;
import com.predic8.membrane.core.interceptor.session.Session;
import com.predic8.membrane.core.interceptor.session.SessionManager;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URLDecoder;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;

import static com.predic8.membrane.core.http.BodyCollectingMessageObserver.Strategy.ERROR;
import static com.predic8.membrane.core.http.Header.AUTHORIZATION;
import static com.predic8.membrane.core.http.Header.COOKIE;
import static com.predic8.membrane.core.http.Header.SET_COOKIE;
import static com.predic8.membrane.core.http.Header.X_FORWARDED_FOR;
import static com.predic8.membrane.core.http.Header.X_FORWARDED_HOST;
import static com.predic8.membrane.core.http.Header.X_FORWARDED_PROTO;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.interceptor.oauth2client.CookieOriginialExchangeStore.ORIGINAL_REQUEST_PREFIX;
import static com.predic8.membrane.core.interceptor.oauth2client.OAuth2Resource2Interceptor.withoutOA2RedirectParameter;
import static com.predic8.membrane.core.interceptor.oauth2client.rf.OAuthUtils.oa2redictKeyNameInSession;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class OAuth2Resource2InterceptorTest {

    private OAuth2Resource2Interceptor oauth2;

    @BeforeEach
    void setup() throws Exception {
        oauth2 = new OAuth2Resource2Interceptor();
        oauth2.setAuthService(mock(AuthorizationService.class));

        oauth2.setLogoutUrl("/login/logout");
        oauth2.setAfterLogoutUrl("/uebersicht");
        oauth2.setAppendAccessTokenToRequest(true);

        oauth2.init(new HttpRouter());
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
        assertEquals("203.0.113.7", header.getFirstValue(X_FORWARDED_FOR));
        assertEquals("https", header.getFirstValue(X_FORWARDED_PROTO));
        assertEquals("gateway.example.com", header.getFirstValue(X_FORWARDED_HOST));
        assertEquals("demobody", exc.getRequest().getBodyAsStringDecoded());
    }

    @Test
    void oa2RedirectParameterIsRemoved() {
        assertEquals("/foo", withoutOA2RedirectParameter("/foo?oa2redirect=xyz", "xyz"));
        assertEquals("/foo?a=b", withoutOA2RedirectParameter("/foo?a=b&oa2redirect=xyz", "xyz"));
        assertEquals("/foo?a=b", withoutOA2RedirectParameter("/foo?oa2redirect=xyz&a=b", "xyz"));
        assertEquals("/foo?a=b&c=d", withoutOA2RedirectParameter("/foo?a=b&oa2redirect=xyz&c=d", "xyz"));
    }

    @Test
    void sessionCookieIsNotForwarded() throws Exception {
        final var exc = request(null);
        exc.getRequest().getHeader().add(COOKIE, "theme=dark; " + createSessionCookie(validSession()) + "; lang=de");

        assertEquals(CONTINUE, oauth2.handleRequest(exc));

        assertEquals("theme=dark; lang=de", exc.getRequest().getHeader().getNormalizedValue(COOKIE));
        assertEquals("Bearer the-access-token", exc.getRequest().getHeader().getFirstValue(AUTHORIZATION));
    }

    /**
     * "flowInitiator" with "logoutBeforeFlow" removes the cookies, so that the new flow starts without the old session.
     */
    @Test
    void removedSessionCookieIsForgottenOnLogout() throws Exception {
        final var exc = request(null);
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

    @Test
    void originalRequestCookiesAreNotForwarded() throws Exception {
        final var pending = requestWithoutLogin(validSession());
        oauth2.respondWithRedirect(pending, null);
        final var original = getOriginalRequestCookie(pending);
        final var other = ORIGINAL_REQUEST_PREFIX + "abc=x";
        final var exc = request(null);
        exc.getRequest().getHeader().add(COOKIE, "%s; theme=dark; %s; %s".formatted(
                createSessionCookie(pending.getProperty(SessionManager.SESSION, Session.class)), original, other));

        assertEquals(CONTINUE, oauth2.handleRequest(exc));

        assertEquals("theme=dark", exc.getRequest().getHeader().getNormalizedValue(COOKIE));
        assertEquals(CONTINUE, oauth2.handleRequest(exc));
        assertTrue(new CookieOriginialExchangeStore().getCookies(exc).anyMatch(cookie -> cookie.trim().equals(original)),
                "a second OAuth2 client in the flow has to find its original request");
    }

    private static Exchange requestWithoutLogin(Session session) throws Exception {
        final var exc = request(session);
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
        final var exc = request(session);
        oauth2.getSessionManager().postProcess(exc);
        return exc.getResponse().getHeader().getFirstValue(SET_COOKIE).split(";")[0];
    }

    private static Exchange request(Session session) throws Exception {
        final var exc = new Request.Builder().get("/foo").buildExchange();
        exc.setOriginalRequestUri("/foo");
        if (session != null)
            exc.setProperty(SessionManager.SESSION, session);
        return exc;
    }

    /**
     * Authenticated, holding an access token that is good for another hour.
     */
    private static Session validSession() throws Exception {
        final var params = new OAuth2AnswerParameters();
        params.setAccessToken("the-access-token");
        params.setRefreshToken("the-refresh-token");
        params.setExpiration("3600");
        params.setReceivedAt(LocalDateTime.now());

        final var session = new Session("username", new HashMap<>());
        session.setOAuth2Answer(params.serialize());
        session.setAccessToken(null, "the-access-token");
        session.authorize("alice");
        return session;
    }
}
