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
package com.predic8.membrane.core.interceptor.administration;

import com.predic8.membrane.core.exchangestore.LimitedMemoryExchangeStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.rest.QueryParameter;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.router.TestRouter;
import com.predic8.membrane.core.transport.http.HttpClient;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.proxies.RuleManager.RuleDefinitionSource.SPRING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdminRESTInterceptorTest {

    private TestRouter router;
    private LimitedMemoryExchangeStore store;
    private AdminRESTInterceptor interceptor;

    @BeforeEach
    void setUp() {
        router = new TestRouter();
        store = new LimitedMemoryExchangeStore();
        router.setExchangeStore(store);
        interceptor = new AdminRESTInterceptor();
        interceptor.init(router);
    }

    @AfterEach
    void tearDown() {
        router.stop();
    }

    @Test
    void storedBodyIsServedAsNonExecutableDownload() throws Exception {
        final var exc = post("/foo").contentType("text/html").body("<script>alert(document.cookie)</script>").buildExchange();
        store.snap(exc, REQUEST);

        final var res = interceptor.getRequestBody(bodyParams(exc.getId(), "request"), "");

        assertEquals(200, res.getStatusCode());
        assertEquals("<script>alert(document.cookie)</script>", res.getBodyAsStringDecoded());
        assertEquals("attachment", res.getHeader().getFirstValue(CONTENT_DISPOSITION));
        assertEquals("nosniff", res.getHeader().getFirstValue(X_CONTENT_TYPE_OPTIONS));
        assertEquals("sandbox", res.getHeader().getFirstValue(CONTENT_SECURITY_POLICY));
    }

    @Test
    void beautifiedBodyCarriesContentSecurityPolicy() throws Exception {
        final var exc = post("/foo").contentType("text/xml").body("<a>b</a>").buildExchange();
        store.snap(exc, REQUEST);

        final var res = interceptor.getBeautifiedBody(params("/admin/web/exchanges/%d/request/body".formatted(exc.getId()),
                "/admin/web/exchanges/(-?\\d+)/(response|request)/body"), "");

        assertEquals(200, res.getStatusCode());
        assertEquals(DynamicAdminPageInterceptor.POLICY, res.getHeader().getFirstValue(CONTENT_SECURITY_POLICY));
    }

    /**
     * The stored body is served as received, so the download has to declare every coding, not
     * only the one on the first field line.
     */
    @Test
    void storedBodyKeepsAllContentCodings() throws Exception {
        final var exc = post("/foo").body("encoded")
                .header(CONTENT_ENCODING, "gzip")
                .header(CONTENT_ENCODING, "br").buildExchange();
        store.snap(exc, REQUEST);

        final var res = interceptor.getRequestBody(bodyParams(exc.getId(), "request"), "");

        assertEquals("gzip, br", res.getHeader().getValuesAsString(CONTENT_ENCODING));
    }

    @Test
    void proxiesCarryTheirIdentifier() throws Exception {
        router.getRuleManager().addProxy(orderApi(), SPRING);

        final var res = interceptor.getProxies(params("/admin/rest/proxies", "/admin/rest/proxies(/?\\?.*)?"), "");

        final var proxy = new ObjectMapper().readTree(res.getBodyAsStringDecoded()).get("proxies").get(0);
        assertEquals("Orders", proxy.get("name").asText());
        assertEquals("order-api", proxy.get("identifier").asText());
    }

    @Test
    void exchangeCarriesTheIdentifierOfItsProxy() throws Exception {
        final var exc = post("/foo").body("x").buildExchange();
        exc.setProxy(orderApi());
        store.snap(exc, REQUEST);

        final var res = interceptor.getExchange(params("/admin/rest/exchanges/" + exc.getId(), "/admin/rest/exchanges/(-?\\d+)"), "");

        final var json = new ObjectMapper().readTree(res.getBodyAsStringDecoded());
        assertEquals("Orders", json.get("proxy").asText());
        assertEquals("order-api", json.get("identifier").asText());
    }

    /**
     * The list shows the scheme, host and port the request was sent to; the details of a call show
     * the full URL.
     */
    @Test
    void exchangeShowsTheTargetItWasSentTo() throws Exception {
        final var exc = post("/foo").body("x").buildExchange();
        exc.setProxy(orderApi());
        exc.setDestinations(List.of("http://node1.example.com:8080/orders?token=secret", "http://node2.example.com:8080/orders?token=secret"));
        exc.setUsedDestination("http://node2.example.com:8080/orders?token=secret");
        store.snap(exc, REQUEST);

        final var list = new ObjectMapper().readTree(interceptor.getExchanges(params("/admin/rest/exchanges", "/admin/rest/exchanges(/?\\?.*)?"), "").getBodyAsStringDecoded())
                .get("exchanges").get(0);
        assertEquals("http://node2.example.com:8080", list.get("target").asText());
        assertFalse(list.has("targetUrl"));
        assertFalse(list.has("server"));
        assertFalse(list.has("serverPort"));

        final var detail = new ObjectMapper().readTree(interceptor.getExchange(params("/admin/rest/exchanges/" + exc.getId(), "/admin/rest/exchanges/(-?\\d+)"), "").getBodyAsStringDecoded());
        assertEquals("http://node2.example.com:8080", detail.get("target").asText());
        assertEquals("http://node2.example.com:8080/orders?token=secret", detail.get("targetUrl").asText());
    }

    /**
     * The destination of an API without a target is only the path and query of the request, so the client has no
     * host to connect to.
     */
    @Test
    void callWithoutTargetHasNone() throws Exception {
        final var exchange = failingCall("/foo?x=1");

        assertTrue(exchange.get("target").isNull(), exchange.toString());
        assertTrue(exchange.get("targetUrl").isNull(), exchange.toString());
    }

    @Test
    void failedConnectionKeepsTheTarget() throws Exception {
        // Bound but not listening, so nothing else can take the port. Depending on the platform a connection is
        // refused or times out.
        try (final var reserved = new Socket()) {
            reserved.bind(new InetSocketAddress("127.0.0.1", 0));
            final var target = "http://127.0.0.1:" + reserved.getLocalPort();

            final var exchange = failingCall(target + "/foo?x=1");

            assertEquals(target, exchange.get("target").asText());
            assertEquals(target + "/foo?x=1", exchange.get("targetUrl").asText());
        }
    }

    /**
     * @return the details of a call to the destination, which must not be reachable
     */
    private JsonNode failingCall(String destination) throws Exception {
        final var exc = get("/foo?x=1").buildExchange();
        exc.setProxy(orderApi());
        exc.setDestinations(List.of(destination));
        final var config = new HttpClientConfiguration();
        config.getConnection().setTimeout(200);
        config.getRetryHandler().setRetries(0);
        try (final var client = new HttpClient(config)) {
            assertThrows(IOException.class, () -> client.call(exc));
        }
        exc.setResponse(Response.internalServerError().build());
        store.snap(exc, REQUEST);

        return new ObjectMapper().readTree(interceptor.getExchange(params("/admin/rest/exchanges/" + exc.getId(), "/admin/rest/exchanges/(-?\\d+)"), "").getBodyAsStringDecoded());
    }

    private static ServiceProxy orderApi() {
        final var proxy = new ServiceProxy(new ServiceProxyKey(3995), null, 0);
        proxy.setId("order-api");
        proxy.setName("Orders");
        return proxy;
    }

    private static QueryParameter params(String path, String regex) {
        final var matcher = Pattern.compile(regex).matcher(path);
        assertTrue(matcher.matches());
        return new QueryParameter(Map.of(), matcher);
    }

    private static QueryParameter bodyParams(long id, String direction) {
        final var matcher = Pattern.compile("/admin/rest/exchanges/(-?\\d+)/(response|request)/body")
                .matcher("/admin/rest/exchanges/%d/%s/body".formatted(id, direction));
        assertTrue(matcher.matches());
        return new QueryParameter(Map.of(), matcher);
    }
}
