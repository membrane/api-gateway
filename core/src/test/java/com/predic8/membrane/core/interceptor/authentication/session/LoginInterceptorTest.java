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
package com.predic8.membrane.core.interceptor.authentication.session;

import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.interceptor.authentication.session.SessionManager.*;
import com.predic8.membrane.core.interceptor.authentication.session.StaticUserDataProvider.*;
import com.predic8.membrane.core.router.*;
import org.h2.jdbcx.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import javax.sql.*;
import java.net.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;

import static com.predic8.membrane.core.http.MimeType.APPLICATION_X_WWW_FORM_URLENCODED;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.Outcome.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LoginInterceptorTest {

    private LoginInterceptor interceptor;

    @BeforeEach
    void setUp() {
        interceptor = new LoginInterceptor();
        interceptor.setLocation("src/test/resources/oauth2/loginDialog/dialog");
        interceptor.setPath("/login/");
        final var users = new StaticUserDataProvider();
        users.setUsers(List.of(new UserConfig("alice", "secret")));
        interceptor.setUserDataProvider(users);
    }

    /**
     * A session that has only passed the password step must not reach the backend while the second factor is still
     * outstanding.
     */
    @Test
    void passwordOnlySessionIsSentToLoginWhenTwoFactorIsEnabled() throws Exception {
        interceptor.setTokenProvider(new EmptyTokenProvider());
        interceptor.init(new DummyTestRouter());

        final var exc = requestWith(preAuthorizedSession());

        assertEquals(RETURN, interceptor.handleRequest(exc));
        assertEquals(307, exc.getResponse().getStatusCode());
        assertNull(exc.getRequest().getHeader().getFirstValue("X-User"));
    }

    @Test
    void passwordOnlySessionIsAuthorizedWithoutTwoFactor() throws Exception {
        interceptor.init(new DummyTestRouter());

        final var session = preAuthorizedSession();
        final var exc = requestWith(session);

        assertEquals(CONTINUE, interceptor.handleRequest(exc));
        assertTrue(session.isAuthorized());
        assertEquals("alice", exc.getRequest().getHeader().getFirstValue("X-User"));
    }

    /**
     * The gateway's session cookie authenticates against the gateway. Forwarding it would let the backend, or anyone
     * reading its logs or traffic, replay the session.
     */
    @Test
    void sessionCookieIsNotForwardedToTheBackend() throws Exception {
        interceptor.init(new DummyTestRouter());

        final var session = preAuthorizedSession();
        session.authorize();
        final var exc = requestWith(session);
        exc.getRequest().getHeader().add("Cookie", "SESSIONID=abc; theme=dark");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));
        assertEquals("theme=dark", exc.getRequest().getHeader().getFirstValue("Cookie"));
    }

    /**
     * The same login can run twice on one exchange, e.g. through an internal API. The first run removes the cookie, so
     * the second one has to find the session without it.
     */
    @Test
    void sessionFromTheCookieIsFoundAgainOnTheSameExchange() throws Exception {
        interceptor.init(new DummyTestRouter());
        final var exc = requestWithSessionCookie();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));
        assertNull(exc.getRequest().getHeader().getFirstValue("Cookie"));
        assertEquals(CONTINUE, interceptor.handleRequest(exc));
    }

    /**
     * Another login may use other users, so it must not accept the session the first one found.
     */
    @Test
    void sessionFromTheCookieIsNotAcceptedByAnotherLogin() throws Exception {
        interceptor.init(new DummyTestRouter());
        final var exc = requestWithSessionCookie();
        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        setUp();
        interceptor.init(new DummyTestRouter());
        assertEquals(RETURN, interceptor.handleRequest(exc));
        assertEquals(307, exc.getResponse().getStatusCode());
    }

    private Exchange requestWithSessionCookie() throws Exception {
        final var session = preAuthorizedSession();
        session.authorize();
        interceptor.getSessionManager().sessions.put("abc", session);
        final var exc = get("/").buildExchange();
        exc.getRequest().getHeader().add("Cookie", "SESSIONID=abc");
        return exc;
    }

    /**
     * The <i>target</i> of the login form must not send the user to another site after login.
     */
    @ParameterizedTest
    @ValueSource(strings = {"https://evil.example/", "//evil.example/", "/\\evil.example/", "/\t/evil.example/"})
    void loginDoesNotRedirectToForeignTarget(String target) throws Exception {
        interceptor.init(new DummyTestRouter());

        final var exc = login(target);

        assertEquals("/", exc.getResponse().getHeader().getLocation());
    }

    @Test
    void loginRedirectsToLocalTarget() throws Exception {
        interceptor.init(new DummyTestRouter());

        final var exc = login("/resource?a=1");

        assertEquals("/resource?a=1", exc.getResponse().getHeader().getLocation());
    }

    /**
     * A backend that maps "_" and "-" to the same variable, as CGI and many WSGI servers do, would otherwise see the
     * client's value next to the one of the logged-in user.
     */
    @Test
    void identityHeaderFromTheClientIsRemovedInEverySpelling() throws Exception {
        interceptor.init(new DummyTestRouter());
        final var session = new Session();
        session.preAuthorize("alice", Map.of("headerX-User", "alice"));
        final var exc = get("/foo")
                .header("X_User", "admin")
                .header("x-user", "admin")
                .header("X-Other", "kept")
                .buildExchange();

        interceptor.applyBackendAuthorization(exc, session);

        assertEquals(List.of("X-Other: kept", "X-User: alice"),
                exc.getRequest().getHeader().getFields().stream()
                        .map(field -> field.getHeaderName() + ": " + field.getValue())
                        .filter(field -> !field.startsWith("Host"))
                        .toList());
    }

    @Test
    void identityHeadersThatDifferOnlyByUnderscoreAreBothKept() throws Exception {
        interceptor.init(new DummyTestRouter());
        final var session = new Session();
        session.preAuthorize("alice", Map.of("headerX-User", "alice", "headerX_User", "bob"));
        final var exc = get("/foo").buildExchange();

        interceptor.applyBackendAuthorization(exc, session);

        assertEquals(List.of("X-User: alice", "X_User: bob"),
                exc.getRequest().getHeader().getFields().stream()
                        .map(field -> field.getHeaderName() + ": " + field.getValue())
                        .filter(field -> !field.startsWith("Host"))
                        .sorted()
                        .toList());
    }

    /**
     * With exposeUserCredentialsToSession the credentials are added to the verified attributes, which the cache
     * returns as an immutable map, on a miss as on a hit. Other form fields must not become attributes, since those are
     * trusted as second factor secret, backend headers and claims.
     */
    @Test
    void cachedLoginWithCredentialsExposedToSession() throws Exception {
        final var users = new StaticUserDataProvider();
        users.setUsers(List.of(new UserConfig("alice", "secret")));
        final var cache = new CachingUserDataProvider();
        cache.setUserDataProvider(users);
        cache.setExpiryTime("60000");
        cache.setMaxSize("10");
        interceptor.setUserDataProvider(cache);
        interceptor.setExposeUserCredentialsToSession(true);
        interceptor.init(new DummyTestRouter());

        assertOnlyCredentialsAreExposed(login("/resource", "&secret=JBSWY3DPEHPK3PXP&headerX-Admin=true")); // cache miss
        assertOnlyCredentialsAreExposed(login("/resource", "&secret=JBSWY3DPEHPK3PXP&headerX-Admin=true")); // cache hit
    }

    private void assertOnlyCredentialsAreExposed(Exchange exc) {
        assertEquals("/resource", exc.getResponse().getHeader().getLocation());
        final var attributes = interceptor.getSessionManager().getSession(exc).getUserAttributes();
        assertEquals("alice", attributes.get("username"));
        assertEquals("secret", attributes.get("password"));
        assertFalse(attributes.containsKey("secret"));
        assertFalse(attributes.containsKey("headerX-Admin"));
        assertFalse(attributes.containsKey("target"));
    }

    /**
     * A client that follows a 307 repeats the POST at the login page, where it would count as a wrong token and end the
     * pending session.
     */
    @Test
    void postWithPendingSecondFactorLeadsToTheTokenPrompt() throws Exception {
        interceptor.setTokenProvider(new EmptyTokenProvider());
        interceptor.init(new DummyTestRouter());
        final var session = preAuthorizedSession();
        final var exc = post("/resource").body("a=1").buildExchange();
        exc.setProperty(SessionManager.SESSION, session);

        assertEquals(RETURN, interceptor.handleRequest(exc));
        assertEquals(303, exc.getResponse().getStatusCode());

        final var followed = get(exc.getResponse().getHeader().getLocation()).buildExchange();
        followed.setProperty(SessionManager.SESSION, session);
        assertEquals(RETURN, interceptor.handleRequest(followed));

        assertEquals(200, followed.getResponse().getStatusCode());
        assertTrue(followed.getResponse().getBodyAsStringDecoded().contains("name=\"token\""));
        assertTrue(session.isPreAuthorized());
    }

    /**
     * An absolute-form request to the gateway itself keeps its path and query as the login target, which only
     * accepts local paths.
     */
    @Test
    void loginTargetOfAbsoluteFormRequestIsItsPath() throws Exception {
        interceptor.init(new DummyTestRouter());

        final var exc = get("/").buildExchange();
        exc.getRequest().setUri("http://gateway.example/resource?a=1");
        exc.setOriginalRequestUri("http://gateway.example/resource?a=1");

        assertEquals(RETURN, interceptor.handleRequest(exc));
        assertTrue(exc.getResponse().getHeader().getLocation().endsWith("?target=" + URLEncoder.encode("/resource?a=1", UTF_8)),
                exc.getResponse().getHeader().getLocation());
    }

    @Test
    void identityHeaderOfAnotherUserIsRemoved() throws Exception {
        interceptor.setUserDataProvider(johnWithRoleAndBobWithout());
        interceptor.init(new DummyTestRouter());

        assertEquals(List.of("X-Other: kept"), headersForwardedFor("bob", Map.of()));
        assertEquals(List.of("X-Other: kept", "X-Role: admin"), headersForwardedFor("john", Map.of("headerX-Role", "admin")));
    }

    @Test
    void identityHeaderFromAnEmptyColumnIsRemoved() throws Exception {
        interceptor.setUserDataProvider(jdbcProvider(usersDatabase()));
        interceptor.init(new DummyTestRouter());

        assertEquals(List.of("X-Other: kept"), headersForwardedFor("bob", Map.of()));
    }

    @Test
    void requestsAreRejectedUntilTheDatabaseIsAvailable() throws Exception {
        final var h2 = usersDatabase();
        final var available = new AtomicBoolean();
        final var dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenAnswer(invocation -> {
            if (!available.get())
                throw new SQLException("database is down");
            return h2.getConnection();
        });
        final var provider = jdbcProvider(dataSource);
        provider.retryDelay = Duration.ZERO;
        interceptor.setUserDataProvider(provider);
        interceptor.init(new DummyTestRouter());

        final var exc = requestWithRoleHeaders("bob", Map.of());
        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertEquals(500, exc.getResponse().getStatusCode());

        available.set(true);
        assertEquals(List.of("X-Other: kept"), headersForwardedFor("bob", Map.of()));
    }

    /**
     * A provider written before getAttributeNames() existed keeps working.
     */
    @Test
    void providerWithoutAttributeNames() throws Exception {
        interceptor.setUserDataProvider(new UserDataProvider() {
            @Override
            public void init(Router router) {
            }

            @Override
            public Map<String, String> verify(Map<String, String> postData) {
                return Map.of();
            }
        });
        interceptor.init(new DummyTestRouter());

        assertEquals(List.of("X-Other: kept", "X-Role: admin"), headersForwardedFor("john", Map.of("headerX-Role", "admin")));
    }

    private static StaticUserDataProvider johnWithRoleAndBobWithout() {
        final var john = new UserConfig("john", "password");
        john.setAttributes(Map.of("headerX-Role", "admin"));
        final var users = new StaticUserDataProvider();
        users.setUsers(List.of(john, new UserConfig("bob", "bobpass")));
        return users;
    }

    private static JdbcDataSource usersDatabase() throws SQLException {
        final var h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:%s;DB_CLOSE_DELAY=-1".formatted(UUID.randomUUID()));
        try (var con = h2.getConnection(); var stmt = con.createStatement()) {
            stmt.execute("CREATE TABLE USERS (USERNAME VARCHAR(50), PASSWORD VARCHAR(50), \"headerX-Role\" VARCHAR(50))");
        }
        return h2;
    }

    private static JdbcUserDataProvider jdbcProvider(DataSource dataSource) {
        final var provider = new JdbcUserDataProvider();
        provider.setDatasource(dataSource);
        provider.setTableName("users");
        provider.setUserColumnName("username");
        provider.setPasswordColumnName("password");
        return provider;
    }

    /**
     * @return the X headers the backend receives if the client sends a role in two spellings and an unrelated header
     */
    private List<String> headersForwardedFor(String user, Map<String, String> attributes) throws Exception {
        final var exc = requestWithRoleHeaders(user, attributes);
        assertEquals(CONTINUE, interceptor.handleRequest(exc));
        return Arrays.stream(exc.getRequest().getHeader().getAllHeaderFields())
                .map(field -> field.getHeaderName() + ": " + field.getValue())
                .filter(field -> field.startsWith("X"))
                .toList();
    }

    private static Exchange requestWithRoleHeaders(String user, Map<String, String> attributes) throws Exception {
        final var session = new Session();
        session.preAuthorize(user, attributes);
        session.authorize();
        final var exc = requestWith(session);
        final var header = exc.getRequest().getHeader();
        header.add("X-Role", "root");
        header.add("X_Role", "root");
        header.add("X-Other", "kept");
        return exc;
    }

    private Exchange login(String target) throws Exception {
        return login(target, "");
    }

    private Exchange login(String target, String furtherFields) throws Exception {
        final var exc = post("/login/")
                .contentType(APPLICATION_X_WWW_FORM_URLENCODED)
                .body("username=alice&password=secret&target=" + URLEncoder.encode(target, UTF_8) + furtherFields)
                .buildExchange();
        assertEquals(RETURN, interceptor.handleRequest(exc));
        return exc;
    }

    private static Session preAuthorizedSession() {
        final var session = new Session();
        session.preAuthorize("alice", Map.of("headerX-User", "alice"));
        return session;
    }

    private static Exchange requestWith(Session session) throws Exception {
        final var exc = get("/resource").buildExchange();
        exc.setProperty(SessionManager.SESSION, session);
        return exc;
    }
}
