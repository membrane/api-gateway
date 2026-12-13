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

package com.predic8.membrane.core.lang;

import com.predic8.membrane.core.config.Path;
import com.predic8.membrane.core.http.HeaderMap;
import com.predic8.membrane.core.http.LazyCookieMap;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.lang.ExchangeExpression.InterceptorAdapter;
import com.predic8.membrane.core.lang.groovy.GroovyBuiltInFunctions;
import com.predic8.membrane.core.lang.groovy.PathParametersMap;
import com.predic8.membrane.core.openapi.serviceproxy.APIProxy;
import com.predic8.membrane.core.router.DefaultRouter;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.RESPONSE;
import static org.junit.jupiter.api.Assertions.*;

class ScriptingUtilsTest {

    @Nested
    class json {

        @Test
        void map() throws URISyntaxException {
            assertEquals(
                    Map.of("foo", 1),
                    assertInstanceOf(Map.class, createBinding("""
                            {"foo":1}""").get("json"))
            );
        }

        @Test
        void array() throws URISyntaxException {
            assertEquals(
                    List.of(1, 2, 3),
                    assertInstanceOf(List.class, createBinding("[1,2,3]").get("json"))
            );
        }

        @Test
        void string() throws URISyntaxException {
            assertEquals(
                    "foo",
                    assertInstanceOf(String.class, createBinding("""
                            "foo"
                            """).get("json"))
            );
        }

        @Test
        void number() throws URISyntaxException {
            assertEquals(
                    7,
                    assertInstanceOf(
                            Integer.class,
                            createBinding("7").get("json")
                    )
            );
        }

        @Test
        @DisplayName("A body of null binds json to null")
        void nullLiteral() throws URISyntaxException {
            final var bindings = createBinding("null");
            assertTrue(bindings.containsKey("json"));
            assertNull(bindings.get("json"));
        }

        @Test
        @DisplayName("A body that is no JSON leaves json unbound")
        void invalid() throws URISyntaxException {
            assertFalse(createBinding("{").containsKey("json"));
        }

        @Test
        @DisplayName("json is not bound when not requested")
        void notRequested() throws URISyntaxException {
            final var bindings = ScriptingUtils.createParameterBindings(new InterceptorAdapter(new DefaultRouter()), get("/foo").json("{\"foo\":1}").buildExchange(), REQUEST, false, null);
            assertFalse(bindings.containsKey("json"));
        }

        private static @NotNull Map<String, Object> createBinding(String json) throws URISyntaxException {
            var bindings = ScriptingUtils.createParameterBindings(new InterceptorAdapter(new DefaultRouter()), get("/foo").json(json).buildExchange(), REQUEST, true, null);
            assertNotNull(bindings);
            return bindings;
        }
    }

    @Test
    @DisplayName("Response flow without a response, e.g. in an abort block after the request flow was aborted")
    void responseFlowWithoutResponse() throws URISyntaxException {
        final var bindings = ScriptingUtils.createParameterBindings(new InterceptorAdapter(new DefaultRouter()), get("/foo").buildExchange(), RESPONSE, true, null);
        assertNull(bindings.get("response"));
        assertNull(bindings.get("statusCode"));
        for (final var key : List.of("message", "body", "header", "headers", "cookie", "cookies", "json")) {
            assertTrue(bindings.containsKey(key), key);
            assertNull(bindings.get(key), key);
        }
        assertEquals(keys("response", "statusCode", "message", "body", "header", "headers", "cookie", "cookies", "json"), bindings.keySet());
    }

    @Test
    @DisplayName("Without a message json is bound to null even when not requested")
    void responseFlowWithoutResponseJsonNotRequested() throws URISyntaxException {
        final var bindings = ScriptingUtils.createParameterBindings(new InterceptorAdapter(new DefaultRouter()), get("/foo").buildExchange(), RESPONSE, false, null);
        assertTrue(bindings.containsKey("json"));
        assertNull(bindings.get("json"));
    }

    @Test
    void requestFlow() throws URISyntaxException {
        final var exc = get("/foo?a=1").header("X-Foo", "bar").header("Cookie", "session=abc").body("Hello").buildExchange();
        exc.setProperty("it", "item");

        final var bindings = ScriptingUtils.createParameterBindings(new InterceptorAdapter(new DefaultRouter()), exc, REQUEST, false, null);

        assertEquals(keys("params", "param", "message", "body", "header", "headers", "cookie", "cookies"), bindings.keySet());
        assertSame(exc, bindings.get("exc"));
        assertSame(exc, bindings.get("exchange"));
        assertEquals(REQUEST, bindings.get("flow"));
        assertEquals("GET", bindings.get("method"));
        assertEquals("/foo?a=1", bindings.get("path"));
        assertSame(exc.getRequest(), bindings.get("request"));
        assertEquals(Map.of("a", List.of("1")), bindings.get("params"));
        assertSame(bindings.get("params"), bindings.get("param"));
        assertMessageBindings(bindings, exc.getRequest(), "Hello");
        assertSame(exc.getProperties(), bindings.get("properties"));
        assertSame(exc.getProperties(), bindings.get("props"));
        assertSame(exc.getProperties(), bindings.get("property"));
        assertEquals("item", bindings.get("it"));
        assertInstanceOf(PathParametersMap.class, bindings.get("pathParam"));
    }

    @Test
    @DisplayName("A query that cannot be parsed leaves params and param unbound")
    void unparsableQuery() {
        final var exc = new Request.Builder().method("GET").uri("/foo?a=%zz").buildExchange();

        final var bindings = ScriptingUtils.createParameterBindings(new InterceptorAdapter(new DefaultRouter()), exc, REQUEST, false, null);

        assertEquals(keys("message", "body", "header", "headers", "cookie", "cookies"), bindings.keySet());
    }

    @Test
    void responseFlow() throws URISyntaxException {
        final var exc = get("/foo?a=1").buildExchange();
        exc.setResponse(Response.statusCode(201).header("X-Foo", "bar").header("Cookie", "session=abc").body("Hello").build());

        final var bindings = ScriptingUtils.createParameterBindings(new InterceptorAdapter(new DefaultRouter()), exc, RESPONSE, false, null);

        assertEquals(keys("response", "statusCode", "message", "body", "header", "headers", "cookie", "cookies"), bindings.keySet());
        assertEquals(RESPONSE, bindings.get("flow"));
        assertSame(exc.getRequest(), bindings.get("request"));
        assertSame(exc.getResponse(), bindings.get("response"));
        assertEquals(201, bindings.get("statusCode"));
        assertMessageBindings(bindings, exc.getResponse(), "Hello");
    }

    @Test
    @DisplayName("fn escapes with the given serialization and sees the bindings it belongs to")
    void builtInFunctions() throws URISyntaxException {
        final var bindings = ScriptingUtils.createParameterBindings(new InterceptorAdapter(new DefaultRouter()), get("/foo").buildExchange(), REQUEST, false, o -> "escaped:" + o);

        final var fn = assertInstanceOf(GroovyBuiltInFunctions.class, bindings.get("fn"));
        assertEquals("escaped:x", fn.escape("x"));
        assertSame(bindings, fn.getVariables());
    }

    private static void assertMessageBindings(Map<String, Object> bindings, Message message, String body) {
        assertSame(message, bindings.get("message"));
        assertSame(message, assertInstanceOf(LazyBody.class, bindings.get("body")).getMessage());
        assertEquals(body, bindings.get("body").toString());
        assertEquals("bar", assertInstanceOf(HeaderMap.class, bindings.get("header")).get("X-Foo"));
        assertSame(bindings.get("header"), bindings.get("headers"));
        assertEquals("abc", assertInstanceOf(LazyCookieMap.class, bindings.get("cookie")).get("session"));
        assertSame(bindings.get("cookie"), bindings.get("cookies"));
    }

    /**
     * The keys bound in every case plus the given flow- and message-dependent ones
     */
    private static Set<String> keys(String... more) {
        final var keys = new HashSet<>(Set.of("spring", "registry", "exc", "exchange", "flow", "method", "path", "request",
                "properties", "props", "property", "it", "pathParam", "fn"));
        keys.addAll(List.of(more));
        return keys;
    }

    @Nested
    class extractPathParameters {

        @ParameterizedTest
        @ValueSource(strings = {
                "/products/42",
                "/products/42?x=1",
                "/products//42",
                "/products;jsessionid=x/42",
                "/products/42;jsessionid=x",
        })
        @DisplayName("Path parameters are extracted from the path used for routing, so every path that selects the API yields them")
        void fromRoutingPath(String uri) {
            // Request.get() would parse "//..." as a URL with a host, the HTTP parser keeps the target as sent
            final var exc = new Request.Builder().method("GET").uri(uri).buildExchange();
            exc.setProxy(apiProxy("/products/{id}"));

            assertEquals(Map.of("id", "42"), ScriptingUtils.extractPathParameters(exc));
        }

        private static APIProxy apiProxy(String path) {
            final var api = new APIProxy();
            api.setPath(new Path(false, path));
            return api;
        }
    }

}
