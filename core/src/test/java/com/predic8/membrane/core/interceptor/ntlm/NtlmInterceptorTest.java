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
package com.predic8.membrane.core.interceptor.ntlm;

import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.flow.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.router.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.Response.*;
import static com.predic8.membrane.core.interceptor.Outcome.*;
import static com.predic8.membrane.core.util.NetworkTestUtil.*;
import static io.restassured.RestAssured.*;
import static org.junit.jupiter.api.Assertions.*;

class NtlmInterceptorTest {

    private final Router router = new TestRouter();

    @AfterEach
    void stopRouter() {
        router.stop();
    }

    /**
     * A response without a body has released its backend connection before the response flow runs.
     */
    @ParameterizedTest
    @CsvSource({"GET, 204", "GET, 304", "HEAD, 200"})
    void responseWithoutBodyPassesThrough(final String method, final int status) throws Exception {
        final var backendPort = freePort();
        router.add(backendAnswering(backendPort, status));
        final var gatewayPort = freePort();
        final var gateway = new ServiceProxy(new ServiceProxyKey("*", "*", ".*", gatewayPort), "localhost", backendPort);
        final var ntlm = new NtlmInterceptor();
        ntlm.setUserHeaderName("X-NTLM-User");
        ntlm.setPasswordHeaderName("X-NTLM-Pass");
        gateway.getFlow().add(ntlm);
        router.add(gateway);
        router.start();

        // @formatter:off
        when()
            .request(method, "http://localhost:%d/".formatted(gatewayPort))
        .then()
            .statusCode(status);
        // @formatter:on
    }

    /**
     * A challenge without a body, i.e. to a HEAD request, has released its backend connection as well, so the NTLM
     * handshake has no connection to run on.
     */
    @Test
    void challengeWithoutConnectionIsPassedOn() throws Exception {
        final var exc = new Request.Builder().method("HEAD").uri("/").buildExchange();
        exc.setResponse(unauthorized().header(WWW_AUTHENTICATE, "NTLM").build());

        assertEquals(CONTINUE, new NtlmInterceptor().handleResponse(exc));
        assertEquals(401, exc.getResponse().getStatusCode());
    }

    private static ServiceProxy backendAnswering(final int port, final int status) {
        final var backend = new ServiceProxy(new ServiceProxyKey("*", "*", ".*", port), null, 0);
        final var ret = new ReturnInterceptor();
        ret.setStatus(status);
        backend.getFlow().add(ret);
        return backend;
    }
}
