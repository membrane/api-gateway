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
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.interceptor.rest.QueryParameter;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.router.TestRouter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.proxies.RuleManager.RuleDefinitionSource.MANUAL;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
    void apisSharingNameAndPortAreLinkedWithTheirOwnIdentifier() throws Exception {
        addApi("shop", "/a");
        addApi("shop", "/b");

        final var res = interceptor.getProxies(params("/admin/rest/proxies(/?\\?.*)?", "/admin/rest/proxies"), "");

        final var proxies = new ObjectMapper().readTree(res.getBodyAsStringDecoded()).get("proxies");
        assertEquals("shop:3998", proxies.get(0).get("proxyId").asText());
        assertEquals("shop:3998#2", proxies.get(1).get("proxyId").asText());
        assertEquals("/admin/service-proxy/delete?name=shop%3A3998%232", proxies.get(1).get("actions").get("delete").asText());
    }

    @Test
    void exchangeNamesTheIdentifierOfItsApi() throws Exception {
        addApi("shop", "/a");
        final var second = addApi("shop", "/b");
        final var exc = post("/b").buildExchange();
        exc.setProxy(second);
        store.snap(exc, REQUEST);

        final var res = interceptor.getExchange(params("/admin/rest/exchanges/(-?\\d+)", "/admin/rest/exchanges/" + exc.getId()), "");

        assertEquals("shop:3998#2", new ObjectMapper().readTree(res.getBodyAsStringDecoded()).get("proxyId").asText());
    }

    private ServiceProxy addApi(String name, String path) {
        final var proxy = new ServiceProxy(new ServiceProxyKey("*", "*", path, 3998, null), "localhost", 80);
        proxy.setName(name);
        proxy.init(router);
        router.getRuleManager().addProxy(proxy, MANUAL);
        return proxy;
    }

    private static QueryParameter params(String regex, String path) {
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
