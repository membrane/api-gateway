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
package com.predic8.membrane.core.interceptor.session;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.HeaderField;
import com.predic8.membrane.core.http.HeaderName;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.router.TestRouter;
import org.jose4j.jwk.RsaJwkGenerator;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.NumericDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.predic8.membrane.core.http.Header.COOKIE;
import static com.predic8.membrane.core.http.Header.SET_COOKIE;
import static com.predic8.membrane.core.interceptor.session.SessionManager.VALUE_TO_EXPIRE_SESSION_IN_BROWSER;
import static java.util.stream.Collectors.joining;
import static java.util.stream.Collectors.toSet;
import static org.jose4j.jws.AlgorithmIdentifiers.RSA_USING_SHA256;
import static org.jose4j.jwt.NumericDate.now;
import static org.junit.jupiter.api.Assertions.*;

class SessionManagerTest {

    static Stream<SessionManager> sessionManagers() throws Exception {
        final var managers = List.of(new InMemorySessionManager(), new JwtSessionManager(),
                new FakeSyncRedisSessionManager(), new FakeSyncSessionStoreManager());
        for (final var manager : managers) {
            manager.setIssuer("http://localhost/");
            manager.init(new TestRouter());
        }
        return managers.stream();
    }

    @ParameterizedTest
    @MethodSource("sessionManagers")
    void onlySessionCookiesAreRemovedFromTheRequest(SessionManager manager) throws Exception {
        final var first = createSessionCookie(manager, "a");
        final var second = createSessionCookie(manager, "b");

        assertEquals(List.of("theme=dark; lang=de"), removeCookies(manager, "theme=dark; " + first + "; lang=de"));
        assertEquals(List.of("theme=dark;lang=de"), removeCookies(manager, "theme=dark;" + first + ";lang=de"));
        assertEquals(List.of("theme=dark", "lang=de"), removeCookies(manager, first + "; theme=dark", second, "lang=de"));
        assertEquals(List.of("theme=dark"), removeCookies(manager, first + "; theme=dark; " + second + "; " + first));
        assertEquals(List.of("theme=dark; SESSIONID=abc"), removeCookies(manager, "theme=dark; SESSIONID=abc"));
        assertEquals(List.of(), removeCookies(manager));
    }

    /**
     * The session managers look at the name of the cookie only, so it authenticates with every value and also without.
     */
    @ParameterizedTest
    @MethodSource("sessionManagers")
    void everySpellingThatIsAcceptedIsRemoved(SessionManager manager) throws Exception {
        final var cookie = createSessionCookie(manager, "a");
        final var name = getName(cookie);

        for (final var spelling : List.of(name, name + "=trueish", "  " + cookie + " ", "x=\"; " + cookie + "; y=\"", "x=\"; " + cookie)) {
            final var exc = requestWith(spelling);
            assertEquals("a", manager.getSession(exc).get("user"), spelling);

            manager.removeCookiesFromRequest(exc);

            assertFalse(String.valueOf(exc.getRequest().getHeader().getValuesAsString(COOKIE)).contains(name), spelling);
        }
    }

    /**
     * The cookies of the request are read again for the response, to expire those in the browser that the current
     * session replaces.
     */
    @ParameterizedTest
    @MethodSource("sessionManagers")
    void removedCookiesAreStillExpiredInTheBrowser(SessionManager manager) throws Exception {
        final var first = createSessionCookie(manager, "a");
        final var second = createSessionCookie(manager, "b");
        final var exc = requestWith("theme=dark; " + first, second);
        manager.getSession(exc).put("user", "c");

        manager.removeCookiesFromRequest(exc);
        manager.postProcess(exc);

        assertEquals(Set.of(getName(first), getName(second)), getNamesOfExpiredCookies(exc));
    }

    @ParameterizedTest
    @MethodSource("sessionManagers")
    void unchangedSessionStaysAliveWhenItsCookieIsRemoved(SessionManager manager) throws Exception {
        final var cookie = createSessionCookie(manager, "a");
        final var exc = requestWith(cookie);
        manager.getSession(exc);

        manager.removeCookiesFromRequest(exc);
        manager.postProcess(exc);

        assertEquals(Set.of(), getNamesOfExpiredCookies(exc));
        assertEquals("a", manager.getSession(requestWith(cookie)).get("user"));
    }

    /**
     * For example "requireAuth" and "oauth2Resource2" in one flow.
     */
    @ParameterizedTest
    @MethodSource("sessionManagers")
    void sessionCanBeReadAfterItsCookieWasRemoved(SessionManager manager) throws Exception {
        final var exc = requestWith(createSessionCookie(manager, "a"));

        manager.removeCookiesFromRequest(exc);
        manager.removeCookiesFromRequest(exc);

        assertEquals("a", manager.getSession(exc).get("user"));
    }

    /**
     * With "sessionCookie: true" the browser keeps the cookie longer than the JWT in it is valid.
     */
    @Test
    void expiredJwtIsRemovedToo() throws Exception {
        final var manager = new JwtSessionManager();
        manager.setIssuer("http://localhost/");
        manager.init(new TestRouter());
        final var current = createSessionCookie(manager, "a");
        final var expired = createExpiredJwt("http://localhost/") + "=true";
        final var otherIssuer = createExpiredJwt("https://other.example.com/") + "=true";
        final var exc = requestWith("theme=dark; " + expired + "; " + current + "; " + otherIssuer);
        assertEquals("a", manager.getSession(exc).get("user"));
        manager.getSession(exc).put("user", "c");

        manager.removeCookiesFromRequest(exc);
        manager.postProcess(exc);

        assertEquals("theme=dark; " + otherIssuer, exc.getRequest().getHeader().getValuesAsString(COOKIE));
        assertEquals(Set.of(getName(expired), getName(current)), getNamesOfExpiredCookies(exc));
    }

    private static String createExpiredJwt(String issuer) throws Exception {
        final var claims = new JwtClaims();
        claims.setIssuer(issuer);
        claims.setClaim("user", "b");
        claims.setIssuedAt(NumericDate.fromSeconds(now().getValue() - 7200));
        claims.setExpirationTime(NumericDate.fromSeconds(now().getValue() - 3600));
        final var jws = new JsonWebSignature();
        jws.setPayload(claims.toJson());
        jws.setAlgorithmHeaderValue(RSA_USING_SHA256);
        jws.setKey(RsaJwkGenerator.generateJwk(2048).getPrivateKey());
        return jws.getCompactSerialization();
    }

    /**
     * The client knows the prefix from its own cookie and can send as many names with it as fit into a request.
     */
    @Test
    void manySessionCookiesAreRemovedQuickly() throws Exception {
        final var manager = new InMemorySessionManager();
        manager.init(new TestRouter());
        final var fields = IntStream.range(0, 100).mapToObj(field -> IntStream.range(0, 500)
                .mapToObj(i -> manager.cookieNamePrefix + Integer.toString(field * 500 + i, 36))
                .collect(joining(";"))).toArray(String[]::new);

        assertEquals(List.of(), assertTimeoutPreemptively(Duration.ofSeconds(10), () -> removeCookies(manager, fields)));
    }

    private static List<String> removeCookies(SessionManager manager, String... cookieFields) throws Exception {
        final var exc = requestWith(cookieFields);
        manager.removeCookiesFromRequest(exc);
        return exc.getRequest().getHeader().getValues(new HeaderName(COOKIE)).stream().map(HeaderField::getValue).toList();
    }

    private static Set<String> getNamesOfExpiredCookies(Exchange exc) {
        return exc.getResponse().getHeader().getValues(new HeaderName(SET_COOKIE)).stream()
                .map(HeaderField::getValue)
                .filter(value -> value.contains(VALUE_TO_EXPIRE_SESSION_IN_BROWSER))
                .map(SessionManagerTest::getName)
                .collect(toSet());
    }

    private static String getName(String cookie) {
        return cookie.split("=")[0];
    }

    private static String createSessionCookie(SessionManager manager, String user) throws Exception {
        final var exc = requestWith();
        manager.getSession(exc).put("user", user);
        manager.postProcess(exc);
        return exc.getResponse().getHeader().getFirstValue(SET_COOKIE).split(";")[0];
    }

    private static Exchange requestWith(String... cookieFields) throws Exception {
        final var exc = new Request.Builder().get("/foo").buildExchange();
        for (final var cookieField : cookieFields)
            exc.getRequest().getHeader().add(COOKIE, cookieField);
        return exc;
    }
}
