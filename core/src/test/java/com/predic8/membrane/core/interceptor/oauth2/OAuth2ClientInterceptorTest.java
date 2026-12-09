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

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.oauth2.OAuth2ClientInterceptor.ClientAuthentication;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.router.TestRouter;
import com.predic8.membrane.core.util.ConfigurationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static com.predic8.membrane.core.http.Header.AUTHORIZATION;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.interceptor.oauth2.OAuth2ClientInterceptor.ClientAuthentication.*;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePort;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class OAuth2ClientInterceptorTest {

    private static final String SECRET = "a$b+c/d";

    private TestRouter router;
    private int tokenPort;

    /**
     * Authorization header and body of the last token request.
     */
    private volatile String authorization;
    private volatile String body;

    @BeforeEach
    void startTokenServer() throws Exception {
        tokenPort = freePort();
        router = new TestRouter();
        final var tokenServer = new ServiceProxy(new ServiceProxyKey("*", "*", ".*", tokenPort), "", -1);
        tokenServer.getFlow().add(new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(Exchange exc) {
                authorization = exc.getRequest().getHeader().getFirstValue(AUTHORIZATION);
                body = exc.getRequest().getBodyAsStringDecoded();
                exc.setResponse(ok().contentType(APPLICATION_JSON).body("""
                        {"access_token":"token123","expires_in":3600}""").build());
                return RETURN;
            }
        });
        router.add(tokenServer);
        router.start();
    }

    @AfterEach
    void stopTokenServer() {
        router.stop();
    }

    @Test
    void clientSecretBasicIsDefaultAndUrlEncoded() throws Exception {
        callWith(null);
        assertEquals("gw:a%24b%2Bc%2Fd", basicCredentials());
        assertEquals("grant_type=client_credentials", body);
    }

    @Test
    void clientSecretBasicUnencoded() throws Exception {
        callWith(CLIENT_SECRET_BASIC_UNENCODED);
        assertEquals("gw:" + SECRET, basicCredentials());
        assertEquals("grant_type=client_credentials", body);
    }

    @Test
    void clientSecretPost() throws Exception {
        callWith(CLIENT_SECRET_POST);
        assertNull(authorization);
        assertEquals("grant_type=client_credentials&client_id=gw&client_secret=a%24b%2Bc%2Fd", body);
    }

    @Test
    void clientSecretPostWithScope() throws Exception {
        final var interceptor = interceptor(CLIENT_SECRET_POST, "gw", SECRET);
        interceptor.setScope("read write");
        call(interceptor);
        assertNull(authorization);
        assertEquals("grant_type=client_credentials&scope=read+write&client_id=gw&client_secret=a%24b%2Bc%2Fd", body);
    }

    @Test
    void clientSecretBasicUnencodedRejectsColonInClientId() {
        final var interceptor = interceptor(CLIENT_SECRET_BASIC_UNENCODED, "team:gw", SECRET);
        final var e = assertThrows(ConfigurationException.class, () -> interceptor.init(router));
        assertTrue(e.getMessage().contains("clientId"));
    }

    @Test
    void clientSecretBasicUnencodedAllowsColonInSecret() throws Exception {
        callWith(CLIENT_SECRET_BASIC_UNENCODED, "gw", "a:b");
        assertEquals("gw:a:b", basicCredentials());
    }

    @Test
    void clientSecretBasicEncodesColonInClientId() throws Exception {
        callWith(CLIENT_SECRET_BASIC, "team:gw", SECRET);
        assertEquals("team%3Agw:a%24b%2Bc%2Fd", basicCredentials());
    }

    private void callWith(ClientAuthentication clientAuthentication) throws Exception {
        callWith(clientAuthentication, "gw", SECRET);
    }

    private void callWith(ClientAuthentication clientAuthentication, String clientId, String clientSecret) throws Exception {
        call(interceptor(clientAuthentication, clientId, clientSecret));
    }

    private void call(OAuth2ClientInterceptor interceptor) throws Exception {
        interceptor.init(router);

        final var exc = get("/foo").buildExchange();
        assertEquals(CONTINUE, interceptor.handleRequest(exc));
        assertEquals("Bearer token123", exc.getRequest().getHeader().getFirstValue(AUTHORIZATION));
    }

    private OAuth2ClientInterceptor interceptor(ClientAuthentication clientAuthentication, String clientId, String clientSecret) {
        final var interceptor = new OAuth2ClientInterceptor();
        interceptor.setTokenUrl("http://localhost:%d/token".formatted(tokenPort));
        interceptor.setClientId(clientId);
        interceptor.setClientSecret(clientSecret);
        if (clientAuthentication != null)
            interceptor.setClientAuthentication(clientAuthentication);
        return interceptor;
    }

    private String basicCredentials() {
        assertNotNull(authorization);
        assertTrue(authorization.startsWith("Basic "));
        return new String(Base64.getDecoder().decode(authorization.substring("Basic ".length())), UTF_8);
    }
}
