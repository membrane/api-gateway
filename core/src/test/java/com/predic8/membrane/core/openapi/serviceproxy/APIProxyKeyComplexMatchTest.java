/* Copyright 2023 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.openapi.serviceproxy;

import com.predic8.membrane.core.http.Request.Builder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static com.predic8.membrane.core.http.MimeType.APPLICATION_XML;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.lang.ExchangeExpression.Language.SPEL;
import static com.predic8.membrane.core.lang.ExchangeExpression.Language.XPATH;
import static com.predic8.membrane.core.lang.ExchangeExpression.expression;
import static com.predic8.membrane.test.TestUtil.assembleExchange;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.of;

class APIProxyKeyComplexMatchTest {

    APIProxyKey k1;

    @BeforeEach
    void setup() {
        k1 = new APIProxyKey("","", 80, null, "*",null, true) {{
            addBasePaths(new ArrayList<>(List.of("/bar")));
        }};
    }

    @Test
    void complexMatchExpressionTrueTest() throws URISyntaxException {
        var key = new APIProxyKey("", "", 80, null,"*", null,false);
        var exc = new Builder().get("").buildExchange();
        assertTrue(key.complexMatch(exc));
    }

    @Test
    void complexMatchExpressionFalse() throws URISyntaxException {
        var key = new APIProxyKey("", "", 80, null,"*",
                expression(null, SPEL,"1 == 2"), false);
        assertFalse(key.complexMatch(new Builder().get("").buildExchange()));
    }

    @Test
    void complexMatchXPathOnMalformedBodyDoesNotMatch() throws URISyntaxException {
        var key = new APIProxyKey("", "", 80, null, "*", expression(null, XPATH, "not(/a)"), false);
        assertFalse(key.complexMatch(new Builder().post("/").contentType(APPLICATION_XML).body("<a><b></a>").buildExchange()));
    }

    @Test
    void complexMatchXPathOnEmptyBodyUsesEmptyDocument() throws URISyntaxException {
        var key = new APIProxyKey("", "", 80, null, "*", expression(null, XPATH, "not(/a)"), false);
        assertTrue(key.complexMatch(new Builder().get("/").buildExchange()));
    }

    @Test
    void complexMatchExpressionHeader() throws URISyntaxException {
        var key = new APIProxyKey("", "", 80, null,"*", null,false);
        var exc = new Builder().get("").header("X-Custom-Header", "foo").buildExchange();
        assertTrue(key.complexMatch(exc));
    }

    @Test
    void complexMatchExpressionQueryParam() throws URISyntaxException {
        var key = new APIProxyKey("", "", 80, null,"*", expression(null, SPEL, "param[foo]?.[0] == 'bar'"),false);
        assertTrue(key.complexMatch(get("/baz?foo=bar").buildExchange()));
        assertFalse(key.complexMatch(get("/baz?foo=wrong").buildExchange()));
        assertFalse(key.complexMatch(get("/baz").buildExchange())); // No query param
    }

    @DisplayName("Access old path /api-doc")
    @ParameterizedTest
    @MethodSource("urls")
    void checkAcceptsPath(String url, boolean expected) throws UnknownHostException {
        assertEquals(expected, k1.complexMatch(assembleExchange("predic8.de","GET",url, "", 80, "192.168.0.1")));
    }

    @Test
    void complexMatchServerBasePathWithTrailingSlash() throws URISyntaxException {
        var key = new APIProxyKey("", "", 80, null, "*", null, true) {{
            addBasePaths(new ArrayList<>(List.of("/foo/")));
        }};

        assertTrue(key.complexMatch(new Builder().get("/foo/").buildExchange()));
        assertTrue(key.complexMatch(new Builder().get("/foo/boo").buildExchange()));
        assertFalse(key.complexMatch(new Builder().get("/foobar").buildExchange()));
    }

    @Test
    @DisplayName("Path parameters are ignored when matching a server base path")
    void complexMatchServerBasePathIgnoresPathParameters() throws URISyntaxException {
        final var key = new APIProxyKey("", "", 80, null, "*", null, true) {{
            addBasePaths(new ArrayList<>(List.of("/shop/v2")));
        }};

        assertTrue(key.complexMatch(new Builder().get("/shop;x/v2/items").buildExchange()));
        assertTrue(key.complexMatch(new Builder().get("/shop;jsessionid=1/v2").buildExchange()));
        assertFalse(key.complexMatch(new Builder().get("/shop;x/v3").buildExchange()));
    }

    @Test
    @DisplayName("Duplicate slashes are merged when matching a server base path")
    void complexMatchServerBasePathMergesDuplicateSlashes() {
        final var key = new APIProxyKey("", "", 80, null, "*", null, true) {{
            addBasePaths(new ArrayList<>(List.of("/shop/v2")));
        }};

        // Builder.get() would parse "//shop" as a URL with the host "shop", so the target is set as sent
        assertTrue(key.complexMatch(new Builder().method("GET").uri("/shop//v2/items").buildExchange()));
        assertTrue(key.complexMatch(new Builder().method("GET").uri("//shop/v2").buildExchange()));
        assertFalse(key.complexMatch(new Builder().method("GET").uri("//shop/v3").buildExchange()));
    }

    @Test
    @DisplayName("A server base path with duplicate slashes or path parameters is compared in routing form")
    void complexMatchServerBasePathInRoutingForm() {
        final var key = new APIProxyKey("", "", 80, null, "*", null, true) {{
            addBasePaths(new ArrayList<>(List.of("/eu/ws//v1;x=1/")));
        }};

        assertTrue(key.complexMatch(new Builder().method("GET").uri("/eu/ws//v1;x=1/items").buildExchange()));
        assertTrue(key.complexMatch(new Builder().method("GET").uri("/eu/ws//v1/items").buildExchange()));
        assertTrue(key.complexMatch(new Builder().method("GET").uri("/eu/ws/v1/items").buildExchange()));
        assertFalse(key.complexMatch(new Builder().method("GET").uri("/eu/ws/v2/items").buildExchange()));
    }

    @Test
    @DisplayName("matchesPath allows /api-docs even when a path is configured")
    void matchesPathAllowsApiDocsWhenPathIsConfigured() {
        var key = new APIProxyKey("", "", 80, "/cities", "*", null, true);
        assertTrue(key.matchesPath("/api-docs"));
        assertTrue(key.matchesPath("/api-docs/ui"));
        assertTrue(key.matchesPath("/api-doc"));
        assertTrue(key.matchesPath("/api-doc/ui"));
        assertFalse(key.matchesPath("/other"));
    }

    @Test
    @DisplayName("matchesPath matches the path as URI template and recompiles it after setPath")
    void matchesPathUsesTemplateOfCurrentPath() {
        var key = new APIProxyKey("", "", 80, "/users/{id}", "*", null, false);
        assertTrue(key.matchesPath("/users/7"));
        assertEquals(Map.of("id", "7"), key.matchPathTemplate("/users/7").orElseThrow());
        assertTrue(key.matchPathTemplate("/orders/7").isEmpty());

        key.setPath("/orders/{id}");
        assertFalse(key.matchesPath("/users/7"));
        assertTrue(key.matchesPath("/orders/7"));
        assertEquals(Map.of("id", "7"), key.matchPathTemplate("/orders/7").orElseThrow());
    }

    @Test
    @DisplayName("The path is a regular expression only with isRegExp")
    void matchesPathHonoursRegExp() {
        var key = new APIProxyKey("", "", 80, "/persons/.*", "*", null, false);
        key.setPathRegExp(false);
        assertFalse(key.matchesPath("/persons/7"));

        key.setPathRegExp(true);
        assertTrue(key.matchesPath("/persons/7"));
    }

    @Test
    @DisplayName("A regular expression path anchored with $ matches (#3621)")
    void regExpPathAnchoredWithDollar() {
        var key = new APIProxyKey("", "", 80, "^\\/?$", "*", null, false);
        key.setPathRegExp(true);
        assertTrue(key.matchesPath("/"));
        assertFalse(key.matchesPath("/foo"));
    }

    @Test
    @DisplayName("A regular expression path is not matched as prefix")
    void regExpPathIsNotPrefix() {
        var key = new APIProxyKey("", "", 80, "/foo", "*", null, false);
        key.setPathRegExp(true);
        assertTrue(key.matchesPath("/foo"));
        assertTrue(key.matchesPath("/foo?a=b"));
        assertFalse(key.matchesPath("/foo/"));
        assertFalse(key.matchesPath("/foo/bar"));

        key.setPath("^/foo$");
        assertFalse(key.matchesPath("/foo/"));
    }

    @Test
    @DisplayName("Without a path every path matches without parameters")
    void matchPathTemplateWithoutPath() {
        var key = new APIProxyKey("", "", 80, null, "*", null, false);
        assertTrue(key.matchesPath("/anything"));
        assertEquals(Map.of(), key.matchPathTemplate("/anything").orElseThrow());
    }

    @Test
    @DisplayName("matchesPath honours the configured path and does not swallow a shared base path (#3173)")
    void matchesPathDoesNotSwallowSharedBasePath() {
        // Two APIs share the rewrite base path /jfa/api/ but are told apart by their configured path.
        var key = new APIProxyKey("", "", 8443, "/jfa/api/housekeeping", "*", null, true) {{
            setPathRegExp(false);
            addBasePaths(new ArrayList<>(List.of("/jfa/api/")));
        }};

        assertTrue(key.matchesPath("/jfa/api/housekeeping"));
        assertTrue(key.matchesPath("/jfa/api/housekeeping/foo"));

        assertFalse(key.matchesPath("/jfa/api/echo"));
        assertFalse(key.matchesPath("/jfa/api/user"));

        assertTrue(key.matchesPath("/api-docs"));
    }

    @Test
    @DisplayName("Api docs paths stay reachable when the key was not built from OpenAPI specs, e.g. wsdl2openapi")
    void matchesPathAllowsRegisteredApiDocsPaths() {
        var key = new APIProxyKey("", "", 2000, "/service", "*", null, false) {{
            setPathRegExp(false);
            addApiDocsPaths(new ArrayList<>(List.of("/api-docs")));
            addBasePaths(new ArrayList<>(List.of("/service")));
        }};

        assertTrue(key.matchesPath("/api-docs"));
        assertTrue(key.matchesPath("/api-docs/ui"));
        assertTrue(key.matchesPath("/service/get-city"));
        assertFalse(key.matchesPath("/other"));
    }

    @Test
    @DisplayName("Keys differing only in their api docs paths are not equal")
    void keysWithDifferentApiDocsPathsAreNotEqual() {
        var openAPIKey = new APIProxyKey("", "", 80, "/cities", "*", null, true);

        assertEquals(openAPIKey, new APIProxyKey("", "", 80, "/cities", "*", null, true));
        assertNotEquals(openAPIKey, new APIProxyKey("", "", 80, "/cities", "*", null, false));
    }

    @Test
    @DisplayName("Keys whose base paths match the same requests are equal")
    void keysWithBasePathsOfSameRoutingFormAreEqual() {
        // Plain keys, since keys of different classes are never equal
        final var withDuplicateSlashes = keyWithBasePath("/eu/ws//v1;x=1/");
        final var plain = keyWithBasePath("/eu/ws/v1/");
        final var other = keyWithBasePath("/eu/ws/v2/");

        assertEquals(withDuplicateSlashes, plain);
        assertEquals(withDuplicateSlashes.hashCode(), plain.hashCode());
        assertNotEquals(withDuplicateSlashes, other);
    }

    @Test
    @DisplayName("hashCode agrees with equals and works without an expression")
    void hashCodeWithoutExchangeExpression() {
        var key = new APIProxyKey("", "", 80, "/cities", "*", null, true);

        assertEquals(key.hashCode(), new APIProxyKey("", "", 80, "/cities", "*", null, true).hashCode());
        assertNotEquals(key.hashCode(), new APIProxyKey("", "", 80, "/cities", "*", null, false).hashCode());
    }

    private static APIProxyKey keyWithBasePath(String basePath) {
        final var key = new APIProxyKey("", "", 80, null, "*", null, true);
        key.addBasePaths(new ArrayList<>(List.of(basePath)));
        return key;
    }

    private static Stream<Arguments> urls() {
        return Stream.of(
                of("/api-docs",true),
                of("/api-docs/ui",true),
                of("/api-doc",true),
                of("/api-doc/ui",true),
                of("/apidoc",false)
                );
    }
}
