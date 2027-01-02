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

package com.predic8.membrane.core.interceptor.oauth2.authorizationservice;

import com.predic8.membrane.core.config.security.Certificate;
import com.predic8.membrane.core.config.security.Key;
import com.predic8.membrane.core.config.security.SSLParser;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.oauth2client.rf.OAuth2Exception;
import com.predic8.membrane.core.interceptor.session.Session;
import com.predic8.membrane.core.resolver.ResolverMap;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.transport.http.HttpClient;
import com.predic8.membrane.core.util.ConfigurationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static com.predic8.membrane.core.exchange.Exchange.SSL_CONTEXT;
import static com.predic8.membrane.core.http.Response.badRequest;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.http.Response.serviceUnavailable;
import static com.predic8.membrane.core.interceptor.oauth2.authorizationservice.AuthorizationService.MEMBRANE_OAUTH2_SERVER_COMMUNICATION_ERROR;
import static org.junit.jupiter.api.Assertions.*;

class AuthorizationServiceTest {

    /**
     * A 5xx is not a verdict on the token, so it has to look like an unreachable server to the caller.
     * Anything else logs out every user whose token is refreshed while the authorization server, or a
     * proxy in front of it, is having trouble.
     */
    @Test
    void serverErrorOnTokenEndpointIsACommunicationError() {
        AuthorizationService auth = answering(serviceUnavailable("down").build());

        OAuth2Exception e = assertThrows(OAuth2Exception.class,
                () -> auth.refreshTokenRequest(session(), null, "the-refresh-token"));

        assertEquals(MEMBRANE_OAUTH2_SERVER_COMMUNICATION_ERROR, e.getError());
    }

    /**
     * A 4xx is a verdict: the refresh token was rejected and the flow has to start over, so this must
     * not be softened into a communication error.
     */
    @Test
    void clientErrorOnTokenEndpointStaysAHardFailure() {
        AuthorizationService auth = answering(badRequest().build());

        Exception e = assertThrows(Exception.class,
                () -> auth.refreshTokenRequest(session(), null, "the-refresh-token"));

        assertFalse(e instanceof OAuth2Exception, "a rejected refresh token must not look like an outage");
    }

    /**
     * An http:// URL is called without TLS, so the client secret would be sent in clear text.
     */
    @ParameterizedTest
    @ValueSource(strings = {"http://as.example.com/token", "HTTP://as.example.com/token"})
    void anHttpEndpointIsRejectedIfSslIsConfigured(String endpoint) throws Exception {
        final var auth = calling(new SSLParser(), false);

        final var e = assertThrows(ConfigurationException.class, () -> auth.doRequest(get(endpoint + "?secret=abc")));

        assertTrue(e.getMessage().contains(endpoint), e.getMessage());
        assertFalse(e.getMessage().contains("abc"), e.getMessage());
        assertTrue(auth.calls.isEmpty());
    }

    @Test
    void anHttpsEndpointIsCalledWithTheConfiguredSsl() throws Exception {
        final var auth = calling(new SSLParser(), false);

        assertEquals(200, auth.doRequest(get("https://as.example.com/token")).getStatusCode());

        assertNotNull(auth.calls.getFirst().getProperty(SSL_CONTEXT));
    }

    @Test
    void anHttpEndpointIsCalledIfNoSslIsConfigured() throws Exception {
        final var auth = calling(null, false);

        assertEquals(200, auth.doRequest(get("http://as.example.com/token")).getStatusCode());

        assertEquals(1, auth.calls.size());
    }

    /**
     * The key in ssl signs the JWT, but a client secret or an access token can be sent as well.
     */
    @Test
    void anHttpEndpointIsAlsoRejectedIfTheKeyInSslSignsTheJwt() throws Exception {
        final var auth = calling(sslWithKey(), true);

        assertThrows(ConfigurationException.class, () -> auth.doRequest(get("http://as.example.com/token")));

        assertTrue(auth.calls.isEmpty());
    }

    /**
     * The discovery document and the keys are loaded with resolve().
     */
    @Test
    void anHttpJwksUriIsRejectedIfSslIsConfigured() throws Exception {
        final var auth = calling(new SSLParser(), false);

        assertThrows(ConfigurationException.class, () -> auth.resolve(new ResolverMap(), null, "http://as.example.com/certs"));

        assertTrue(auth.calls.isEmpty());
    }

    @Test
    void anHttpsJwksUriIsCalledWithTheConfiguredSsl() throws Exception {
        final var auth = calling(new SSLParser(), false);

        auth.resolve(new ResolverMap(), null, "https://as.example.com/certs").close();

        assertNotNull(auth.calls.getFirst().getProperty(SSL_CONTEXT));
    }

    @Test
    void anHttpJwksUriIsCalledIfNoSslIsConfigured() throws Exception {
        final var auth = calling(null, false);

        auth.resolve(new ResolverMap(), null, "http://as.example.com/certs").close();

        assertEquals(1, auth.calls.size());
    }

    private static Exchange get(String url) throws Exception {
        return Request.get(url).buildExchange();
    }

    private static SSLParser sslWithKey() {
        final var privateKey = new Key.Private();
        privateKey.setLocation("classpath:/ca/client-key.pem");
        final var certificate = new Certificate();
        certificate.setLocation("classpath:/ca/client.pem");
        final var key = new Key();
        key.setPrivate(privateKey);
        key.setCertificates(List.of(certificate));
        final var ssl = new SSLParser();
        ssl.setKey(key);
        return ssl;
    }

    private static CallingAuthorizationService calling(SSLParser ssl, boolean useJwtForClientAuth) throws Exception {
        final var auth = new CallingAuthorizationService();
        auth.setSslParser(ssl);
        auth.setUseJWTForClientAuth(useJwtForClientAuth);
        auth.setClientId("client");
        auth.setClientSecret("secret");
        auth.init(new DummyTestRouter());
        return auth;
    }

    private static Session session() {
        return new Session("username", new HashMap<>());
    }

    private static AuthorizationService answering(Response response) {
        return new StubAuthorizationService(response);
    }

    /**
     * Uses the real doRequest(), and records the calls instead of sending them.
     */
    private static class CallingAuthorizationService extends StubAuthorizationService {

        private final List<Exchange> calls = new ArrayList<>();

        CallingAuthorizationService() {
            super(null);
        }

        @Override
        public HttpClient getHttpClient() {
            return new HttpClient() {
                @Override
                public void call(Exchange exchange) {
                    calls.add(exchange);
                    exchange.setResponse(ok().build());
                }
            };
        }
    }

    /**
     * Answers every call to the authorization server with one canned response, so the status handling
     * can be tested without an HTTP client.
     */
    private static class StubAuthorizationService extends AuthorizationService {

        private final Response response;

        StubAuthorizationService(Response response) {
            this.response = response;
            this.log = LoggerFactory.getLogger(StubAuthorizationService.class);
        }

        @Override
        public Response doRequest(Exchange exchange) throws Exception {
            return response != null ? response : super.doRequest(exchange);
        }

        @Override
        public void init() {
        }

        @Override
        public String getIssuer() {
            return "http://localhost:1/issuer";
        }

        @Override
        public String getJwksEndpoint() {
            return "http://localhost:1/certs";
        }

        @Override
        public String getEndSessionEndpoint() {
            return "http://localhost:1/logout";
        }

        @Override
        public String getLoginURL(String callbackURL) {
            return "http://localhost:1/auth";
        }

        @Override
        public String getUserInfoEndpoint() {
            return "http://localhost:1/userinfo";
        }

        @Override
        public String getSubject() {
            return "sub";
        }

        @Override
        protected String getTokenEndpoint() {
            return "http://localhost:1/token";
        }

        @Override
        public String getRevocationEndpoint() {
            return "http://localhost:1/revoke";
        }
    }
}
