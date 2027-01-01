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

package com.predic8.membrane.core.interceptor.flow.invocation.internalservice;

import com.predic8.membrane.core.proxies.*;
import com.sun.net.httpserver.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.util.concurrent.atomic.*;

import static com.predic8.membrane.core.util.NetworkTestUtil.*;
import static java.net.InetAddress.*;
import static java.net.http.HttpResponse.BodyHandlers.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The percent-encoding of the path and the query reach the internal API and its backend unchanged.
 */
class KeepRequestUriInternalRoutingTest extends AbstractInternalServiceRoutingInterceptorTest {

    private final AtomicReference<String> backendUri = new AtomicReference<>();

    private HttpServer backend;
    private int directPort;
    private int chainPort;
    private int overwritePort;

    @Override
    protected void configure() throws Exception {
        final var ports = freePorts(3);
        directPort = ports[0];
        chainPort = ports[1];
        overwritePort = ports[2];

        startBackend();

        publicApi(directPort, "internal://b");
        publicApi(chainPort, "internal://a");
        publicApi(overwritePort, "internal://b/overwritten%2520path?y=%26");

        internal(a -> {
            a.setName("a");
            a.getTarget().setUrl("internal://b");
        });

        internal(b -> {
            b.setName("b");
            b.add(captureRoutingTestInterceptor);
            b.getTarget().setHost("localhost");
            b.getTarget().setPort(backend.getAddress().getPort());
        });
    }

    @AfterEach
    void stopBackend() {
        backend.stop(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/public/%252e%252e/admin/x",
            "/public/a%3Fb=1",
            "/public/a%20b",
            "/public/a%2520b",
            "/public/a%2Fb",
            "/public/a%23b",
            "/public?x=1",
            "/public/a%20b?x=%26&y=a%20b+c",
            "/public"
    })
    void keepsRequestUri(String uri) throws Exception {
        assertReachesBackendAs(uri, directPort, uri);
        assertReachesBackendAs(uri, chainPort, uri);
    }

    @Test
    void keepsEncodingOfTargetUrl() throws Exception {
        assertReachesBackendAs("/overwritten%2520path?y=%26", overwritePort, "/public?x=1");
    }

    private void assertReachesBackendAs(String expected, int port, String uri) throws Exception {
        captureRoutingTestInterceptor.uri = null;
        backendUri.set(null);

        assertEquals(200, get(port, uri));
        assertEquals(expected, captureRoutingTestInterceptor.uri);
        assertEquals(expected, backendUri.get());
    }

    private static int get(int port, String uri) throws Exception {
        try (final var client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + uri)).build(), discarding()).statusCode();
        }
    }

    private void publicApi(int port, String targetUrl) throws Exception {
        api(api -> {
            api.setKey(new ServiceProxyKey("*", "*", null, port));
            api.getTarget().setUrl(targetUrl);
        });
    }

    private void startBackend() throws IOException {
        backend = HttpServer.create(new InetSocketAddress(getByName("localhost"), 0), 0);
        backend.createContext("/", exchange -> {
            backendUri.set(exchange.getRequestURI().toString());
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        backend.start();
    }
}
