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

package com.predic8.membrane.core.interceptor;

import com.predic8.membrane.core.config.Path;
import com.predic8.membrane.core.config.security.KeyStore;
import com.predic8.membrane.core.config.security.SSLParser;
import com.predic8.membrane.core.config.security.TrustStore;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.HeaderField;
import com.predic8.membrane.core.http.HeaderName;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.openapi.serviceproxy.APIProxy;
import com.predic8.membrane.core.proxies.ProxyRule;
import com.predic8.membrane.core.proxies.ProxyRuleKey;
import com.predic8.membrane.core.proxies.SSLableProxy;
import com.predic8.membrane.core.proxies.STOMPProxy;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.resolver.ResolverMap;
import com.predic8.membrane.core.router.DefaultRouter;
import com.predic8.membrane.core.router.TestRouter;
import com.predic8.membrane.core.transport.http.FakeHttpHandler;
import com.predic8.membrane.core.transport.ssl.StaticSSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;

import static com.predic8.membrane.core.http.Header.X_FORWARDED_FOR;
import static com.predic8.membrane.core.http.Header.HOST;
import static com.predic8.membrane.core.http.Header.X_FORWARDED_HOST;
import static com.predic8.membrane.core.http.Header.X_FORWARDED_PROTO;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static com.predic8.membrane.core.proxies.RuleManager.RuleDefinitionSource.MANUAL;
import static com.predic8.membrane.test.TestUtil.assembleExchange;
import static org.junit.jupiter.api.Assertions.*;

class RuleMatchingInterceptorTest {

    private TestRouter router;
    private APIProxy admin;
    private APIProxy apiAdmin;
    private APIProxy catchAll;
    private RuleMatchingInterceptor interceptor;

    @BeforeEach
    void setUp() {
        router = new TestRouter();
        router.init();

        admin = new APIProxy();
        admin.setName("admin");
        admin.setPath(new Path(false, "/admin"));
        admin.init(router);
        router.getRuleManager().addProxy(admin, MANUAL);

        apiAdmin = new APIProxy();
        apiAdmin.setName("api-admin");
        apiAdmin.setPath(new Path(false, "/api/admin"));
        apiAdmin.init(router);
        router.getRuleManager().addProxy(apiAdmin, MANUAL);

        catchAll = new APIProxy();
        catchAll.setName("catch-all");
        catchAll.init(router);
        router.getRuleManager().addProxy(catchAll, MANUAL);

        interceptor = new RuleMatchingInterceptor();
        interceptor.init(router);
    }

    @AfterEach
    void tearDown() {
        router.stop();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/admin",
            "/./admin",
            "/asd/../admin",
            "/../admin",
            "/asd/%2e%2e/admin",
            "/asd/%2E%2e/admin",
            "/asd/.%2e/admin",
            "/asd/%2e./admin",
            "/%2e/admin",
            "/admin/x/..",
    })
    @DisplayName("Dot-segments are resolved before routing, so they cannot dodge a more specific API")
    void dotSegmentsDoNotBypassMoreSpecificApi(String uri) throws Exception {
        var exc = get(uri).buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(admin, exc.getProxy());
        assertTrue(exc.getRequest().getUri().startsWith("/admin"), exc.getRequest().getUri());
    }

    @Test
    @DisplayName("The request URI is rewritten to the path used for routing, so the flow and the backend see the same path")
    void requestUriIsCanonicalized() throws Exception {
        var exc = get("/asd/../admin/x/./y").buildExchange();

        interceptor.handleRequest(exc);

        assertEquals("/admin/x/y", exc.getRequest().getUri());
    }

    @Test
    @DisplayName("Dot-segments in the query are left alone")
    void queryIsNotTouched() throws Exception {
        var exc = get("/asd/../admin?next=/x/../y&p=%2e%2e").buildExchange();

        interceptor.handleRequest(exc);

        assertEquals("/admin?next=/x/../y&p=%2e%2e", exc.getRequest().getUri());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/%61dmin",
            "/adm%69n",
            "/%61%64%6d%69%6e",
            "/%61%64%6D%69%6E",
            "/%61dmin/x",
    })
    @DisplayName("Percent-encoded unreserved characters are decoded before routing, so they cannot dodge a more specific API (RFC 3986 6.2.2.2)")
    void encodedUnreservedCharactersDoNotBypassMoreSpecificApi(String uri) throws Exception {
        final var exc = get(uri).buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(admin, exc.getProxy());
        assertTrue(exc.getRequest().getUri().startsWith("/admin"), exc.getRequest().getUri());
    }

    @ParameterizedTest
    @CsvSource({
            "/file%2etxt,     /file.txt",
            "/%7euser,        /~user",
            "/a%2Db%5Fc,      /a-b_c",
            "/%30%39,         /09",
            "/a%2fb,          /a%2fb",
            "/a%3bb,          /a%3bb",
            "/a%25b,          /a%25b",
            "/a%3fb,          /a%3fb",
            "/a%23b,          /a%23b",
            "/a%20b,          /a%20b",
            "/x?q=%61,        /x?q=%61",
    })
    @DisplayName("Only percent-encoded unreserved characters in the path are decoded, reserved and other characters and the query stay encoded")
    void onlyUnreservedCharactersInPathAreDecoded(String uri, String expectedUri) throws Exception {
        final var exc = get(uri).buildExchange();

        interceptor.handleRequest(exc);

        assertEquals(expectedUri, exc.getRequest().getUri());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/%6%31dmin",
            "/%%361dmin",
            "/%6%31%6%34min",
            "/x/%2%45%2%45/admin",
            "/a%2%46..%2%46admin",
            "/%zz/admin",
            "/admin/%6",
            "/admin%",
            "/admin%4?q=1",
    })
    @DisplayName("A path with a malformed percent-escape is rejected, since decoding around it could create a new escape like %61 or %2E")
    void malformedPercentEscapeIsRejected(String uri) {
        // The HTTP parser keeps the target as sent, so set it unparsed
        final var exc = new Request.Builder().method("GET").uri(uri).buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
        assertNull(exc.getProxy());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/x/..;/admin",
            "/x/..;foo/admin",
            "/x/..;a=b;c=d/admin",
            "/x/%2e%2e;/admin",
            "/x/.%2E;/admin",
            "/x/.;/admin",
            "/x/..;",
    })
    @DisplayName("A dot-segment with path parameters is rejected, since servlet containers strip the parameters and resolve the dots")
    void dotSegmentWithPathParametersIsRejected(String uri) throws Exception {
        final var exc = get(uri).buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/admin;jsessionid=1",
            "/x/a;b=c/y",
            "/x/...;/y",
            "/x/..a;/y",
            "/x?p=/..;/admin",
    })
    @DisplayName("Path parameters on other segments and in the query are accepted")
    void pathParametersOnOtherSegmentsAreAccepted(String uri) throws Exception {
        final var exc = get(uri).buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api;x/admin",
            "/api;jsessionid=1/admin/orders",
            "/api;a=b;c=d/admin",
            "/api/admin;x",
    })
    @DisplayName("Path parameters are ignored for routing, since servlet containers strip them, but are forwarded unchanged")
    void pathParametersDoNotBypassMoreSpecificApi(String uri) throws Exception {
        final var exc = get(uri).buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(apiAdmin, exc.getProxy());
        assertEquals(uri, exc.getRequest().getUri());
    }

    @ParameterizedTest
    @CsvSource({
            "//admin,               admin",
            "///admin,              admin",
            "//admin?x=//y,         admin",
            "/api//admin,           api-admin",
            "//api///admin/orders,  api-admin",
    })
    @DisplayName("Duplicate slashes are merged for routing, since many backends merge them, but are forwarded unchanged")
    void duplicateSlashesDoNotBypassMoreSpecificApi(String uri, String expectedApi) {
        // Request.get() would parse "//admin" as a URL with the host "admin", the HTTP parser keeps the target as sent
        final var exc = new Request.Builder().method("GET").uri(uri).buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertEquals(expectedApi, exc.getProxy().getName());
        assertEquals(uri, exc.getRequest().getUri());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/eu/ws//resource",
            "/eu/ws//resource/x",
            "/eu/ws/resource",
            "//eu//ws///resource",
            "/eu;v=1/ws//resource",
    })
    @DisplayName("A configured path with duplicate slashes is compared with them merged, like the request")
    void configuredPathWithDuplicateSlashesMatches(String uri) {
        final var api = addApi("/eu/ws//resource");
        // Request.get() would parse "//eu" as a URL with the host "eu", the HTTP parser keeps the target as sent
        final var exc = new Request.Builder().method("GET").uri(uri).buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(api, exc.getProxy());
        assertEquals(uri, exc.getRequest().getUri());
    }

    @Test
    @DisplayName("A configured path with path parameters is compared without them, like the request")
    void configuredPathWithPathParametersMatches() throws Exception {
        final var api = addApi("/eu;v=1/ws");
        final var exc = get("/eu;v=1/ws/resource").buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(api, exc.getProxy());
        assertEquals("/eu;v=1/ws/resource", exc.getRequest().getUri());
    }

    /**
     * Adds an API in front of the catch-all API, so a request that doesn't match it goes to the catch-all API.
     */
    private APIProxy addApi(String path) {
        return addApi(path, false);
    }

    private APIProxy addApi(String path, boolean regExp) {
        final var api = new APIProxy();
        api.setName(path);
        api.setPath(new Path(regExp, path));
        api.init(router);
        final var ruleManager = router.getRuleManager();
        ruleManager.removeRule(catchAll);
        ruleManager.addProxy(api, MANUAL);
        ruleManager.addProxy(catchAll, MANUAL);
        return api;
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/;x/admin",
            "/;/admin",
            "/api/;x/admin",
    })
    @DisplayName("An empty segment with path parameters before another segment is rejected, since servlet containers turn it into //")
    void emptySegmentWithPathParametersIsRejected(String uri) throws Exception {
        final var exc = get(uri).buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/;jsessionid=1",
            "/app/;jsessionid=1",
            "/app/;jsessionid=1?a=b",
    })
    @DisplayName("Path parameters on a trailing empty segment, as produced by servlet URL rewriting, are accepted")
    void trailingEmptySegmentWithPathParametersIsAccepted(String uri) throws Exception {
        final var exc = get(uri).buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api\\admin",
            "/admin\\",
            "/api\\..\\admin",
            "/x\\y?q=1",
    })
    @DisplayName("A backslash in the path is rejected, since some servers treat it like / and RFC 9112 3.2 forbids correcting it")
    void backslashInPathIsRejected(String uri) {
        // The HTTP parser keeps the target as sent, so set it unparsed
        final var exc = new Request.Builder().method("GET").uri(uri).buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://localhost/api\\admin",
            "http://localhost/admin\\?q=1",
    })
    @DisplayName("A backslash in the path of an absolute-form target is rejected, too")
    void backslashInPathOfAbsoluteFormIsRejected(String uri) throws Exception {
        final var exc = assembleExchange("localhost", "GET", uri, "1.1", 80, "127.0.0.1");

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @Test
    @DisplayName("A backslash in the query is accepted, since browsers send it unencoded there")
    void backslashInQueryIsAccepted() {
        final var exc = new Request.Builder().method("GET").uri("/admin?q=a\\b").buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(admin, exc.getProxy());
        assertEquals("/admin?q=a\\b", exc.getRequest().getUri());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/asd%2f..%2fadmin",
            "/api%5Cadmin",
            "/api%3bx=1/admin",
            "/api%3Bx=1/admin/orders",
            "/api%2f./admin",
            "/api%2F./admin",
            "/api%5c./admin",
            "/api%5C./admin",
            "/api%2fadmin/..%5cpublic", // A backend that keeps \ as data sees /api/admin/..\public
            "/api%2fadmin/..%3bx/public", // A backend that keeps ; as data sees /api/admin/..;x/public
    })
    @DisplayName("An encoded ;, / or \\ is rejected if a backend that decodes it first would reach a different API")
    void encodedDelimiterSelectingAnotherApiIsRejected(String uri) throws Exception {
        final var exc = get(uri).buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/admin/projects/group%2Fproject",
            "/api/admin/files/a%5Cb",
            "/api/admin/tags/a%3Bb",
            "/other/group%2Fproject",
    })
    @DisplayName("An encoded ;, / or \\ is accepted and forwarded unchanged if decoding it reaches the same API")
    void encodedDelimiterSelectingSameApiIsAccepted(String uri) throws Exception {
        final var exc = get(uri).buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertEquals(uri, exc.getRequest().getUri());
    }

    @Test
    @DisplayName("A path without dot-segments is unchanged")
    void plainPathIsUnchanged() throws Exception {
        var exc = get("/foo/bar?a=b").buildExchange();

        interceptor.handleRequest(exc);

        assertSame(catchAll, exc.getProxy());
        assertEquals("/foo/bar?a=b", exc.getRequest().getUri());
    }

    @ParameterizedTest
    @CsvSource({
            "http://localhost:2000/admin,       /admin",
            "HTTP://localhost/asd/../admin?x=1, /admin?x=1",
    })
    @DisplayName("An absolute-form target is routed by its path, so it cannot dodge a more specific API")
    void absoluteFormDoesNotBypassMoreSpecificApi(String uri, String expectedUri) throws Exception {
        var exc = assembleExchange("localhost", "GET", uri, "1.1", 80, "127.0.0.1");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(admin, exc.getProxy());
        assertEquals(expectedUri, exc.getRequest().getUri());
    }

    @Test
    @DisplayName("An absolute-form target without a path becomes /")
    void absoluteFormWithoutPath() throws Exception {
        var exc = assembleExchange("localhost", "GET", "https://localhost", "1.1", 80, "127.0.0.1");

        interceptor.handleRequest(exc);

        assertSame(catchAll, exc.getProxy());
        assertEquals("/", exc.getRequest().getUri());
    }

    @ParameterizedTest
    @CsvSource({
            "http://a.example.com/x,              a.example.com",
            "http://a.example.com:8080/x,         a.example.com:8080",
            "https://user:secret@a.example.com/x, a.example.com",
            "HTTP://A.example.com/x,              A.example.com",
    })
    @DisplayName("An absolute-form target is routed by its authority and the received Host is replaced, so the flow and the backend see the same host (RFC 9112 3.2.2)")
    void absoluteFormIsRoutedByAuthorityNotHost(String uri, String expectedHost) throws Exception {
        final var hostApis = hostApis();
        final var exc = assembleExchange("b.example.com", "GET", uri, "1.1", 80, "127.0.0.1");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(hostApis.a(), exc.getProxy());
        assertEquals(expectedHost, exc.getRequest().getHeader().getHost());
        assertEquals("/x", exc.getRequest().getUri());
    }

    @Test
    @DisplayName("An absolute-form target without a Host header is routed by its authority")
    void absoluteFormWithoutHostIsRoutedByAuthority() {
        final var hostApis = hostApis();
        final var exc = new Request.Builder().method("GET").uri("http://a.example.com/x").buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(hostApis.a(), exc.getProxy());
        assertEquals("a.example.com", exc.getRequest().getHeader().getHost());
    }

    @Test
    @DisplayName("All received Host headers are replaced by the authority of an absolute-form target")
    void absoluteFormReplacesEveryHostHeader() {
        final var hostApis = hostApis();
        final var exc = new Request.Builder().method("GET").uri("http://a.example.com/x")
                .header("Host", "b.example.com").header("Host", "c.example.com").buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(hostApis.a(), exc.getProxy());
        assertArrayEquals(new String[]{"a.example.com"}, exc.getRequest().getHeader().getValues(new HeaderName("Host")).stream().map(HeaderField::getValue).toArray());
    }

    @Test
    @DisplayName("An origin-form target is routed by the Host header, which is left as it is")
    void originFormIsRoutedByHost() throws Exception {
        final var hostApis = hostApis();
        final var exc = assembleExchange("b.example.com:8080", "GET", "/x", "1.1", 80, "127.0.0.1");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(hostApis.b(), exc.getProxy());
        assertEquals("b.example.com:8080", exc.getRequest().getHeader().getHost());
    }

    @Test
    @DisplayName("A forward proxy keeps the Host header it received")
    void proxyRuleKeepsHost() throws Exception {
        final var proxyRule = new ProxyRule(new ProxyRuleKey(3013));
        proxyRule.init(router);
        router.getRuleManager().addProxy(proxyRule, MANUAL);
        final var exc = assembleExchange("other.example.com", "GET", "http://example.com/x", "1.1", 3013, "127.0.0.1");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(proxyRule, exc.getProxy());
        assertEquals("other.example.com", exc.getRequest().getHeader().getHost());
    }

    @Test
    @DisplayName("A forward proxy does not add a Host header that it did not receive")
    void proxyRuleDoesNotAddHost() throws Exception {
        final var proxyRule = new ProxyRule(new ProxyRuleKey(3013));
        proxyRule.init(router);
        router.getRuleManager().addProxy(proxyRule, MANUAL);
        final var exc = new Request.Builder().method("GET").uri("http://example.com/x").buildExchange(new FakeHttpHandler(3013, InetAddress.getByName("127.0.0.1")));

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(proxyRule, exc.getProxy());
        assertNull(exc.getRequest().getHeader().getHost());
    }

    /**
     * Replaces the APIs of {@link #setUp()}, whose catch-all would match first, with two APIs that differ only in
     * their host.
     */
    private HostApis hostApis() {
        router.getRuleManager().removeAllRules();
        return new HostApis(hostApi("a.example.com"), hostApi("b.example.com"));
    }

    private APIProxy hostApi(String host) {
        final var api = new APIProxy();
        api.setName(host);
        api.setHost(host);
        api.init(router);
        router.getRuleManager().addProxy(api, MANUAL);
        return api;
    }

    private record HostApis(APIProxy a, APIProxy b) {}

    @ParameterizedTest
    @ValueSource(strings = {
            "http://protected.example/bad%zz/admin",
            "http://protected.example/bad%2/admin",
            "http://protected.example:99999/admin",
            "http://:80/admin",
            "http:///admin",
    })
    @DisplayName("A malformed absolute-form target is rejected with 400")
    void malformedAbsoluteFormIsRejected(String uri) throws Exception {
        final var exc = assembleExchange("protected.example", "GET", uri, "1.1", 80, "127.0.0.1");

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "admin",
            "admin/x",
            "./admin",
            "x/../admin",
            "x:/admin",
            "http:/admin",
            "https:admin",
            "ws://example.com/admin",
            "foo:/a/../admin",
            "*",
    })
    @DisplayName("A request target that is neither a path nor an absolute http(s) URI is rejected, since the backend would get a path that was not used for routing")
    void targetThatIsNotAPathIsRejected(String uri) {
        // The HTTP parser keeps the target as sent, so set it unparsed
        final var exc = new Request.Builder().method("GET").uri(uri).buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
        assertNull(exc.getProxy());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/admin#x",
            "/admin#",
            "/admin?q=1#x",
            "/admin#?q=1",
            "/#/admin",
            "//admin#x",
    })
    @DisplayName("A request target with a fragment is rejected, since RFC 9112 3.2 does not allow one")
    void fragmentIsRejected(String uri) {
        // The HTTP parser keeps the target as sent, so set it unparsed
        final var exc = new Request.Builder().method("GET").uri(uri).buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @ParameterizedTest
    @CsvSource({
            "/orders/{id},         false, /orders/5#x",
            "/orders/{id}/items,   false, /orders/5/items#x",
            "/orders/\\d+,         true,  /orders/5#x",
            "/orders/\\d+,         true,  /orders/5?q=1#x",
    })
    @DisplayName("A fragment is rejected for an API with a template or a regular expression as path, which has to match the whole path")
    void fragmentIsRejectedForTemplateAndRegExp(String path, boolean regExp, String uri) {
        addApi(path, regExp);
        final var exc = new Request.Builder().method("GET").uri(uri).buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/admin/..#x",
            "/api/admin/%2e%2e#x",
            "/api/admin/x/../..#x",
            "/api/admin/.#x",
    })
    @DisplayName("A fragment after a dot-segment is rejected, since the dot-segment would not be resolved before routing")
    void fragmentAfterDotSegmentIsRejected(String uri) {
        final var exc = new Request.Builder().method("GET").uri(uri).buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://localhost/admin#x",
            "http://localhost/admin?q=1#x",
            "http://localhost#x",
    })
    @DisplayName("A fragment in an absolute-form target is rejected, too")
    void fragmentInAbsoluteFormIsRejected(String uri) throws Exception {
        final var exc = assembleExchange("localhost", "GET", uri, "1.1", 80, "127.0.0.1");

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/orders/a%23b",
            "/orders/5?q=a%23b",
    })
    @DisplayName("A percent-encoded # is data and is accepted in the path and the query")
    void encodedNumberSignIsAccepted(String uri) {
        final var api = addApi("/orders/{id}");
        final var exc = new Request.Builder().method("GET").uri(uri).buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(api, exc.getProxy());
        assertEquals(uri, exc.getRequest().getUri());
    }

    @Test
    @DisplayName("The asterisk-form is accepted for OPTIONS")
    void asteriskFormIsAcceptedForOptions() {
        final var exc = new Request.Builder().method("OPTIONS").uri("*").buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(catchAll, exc.getProxy());
    }

    @Test
    @DisplayName("The authority-form of CONNECT is accepted by a forward proxy")
    void connectIsAcceptedByForwardProxy() throws Exception {
        final var proxyRule = new ProxyRule(new ProxyRuleKey(3013));
        proxyRule.init(router);
        router.getRuleManager().addProxy(proxyRule, MANUAL);
        final var exc = assembleExchange("example.com:443", "CONNECT", "example.com:443", "1.1", 3013, "127.0.0.1");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(proxyRule, exc.getProxy());
        assertEquals("example.com:443", exc.getRequest().getUri());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "example.com:443",
            "/admin",
    })
    @DisplayName("CONNECT is rejected unless a forward proxy gets it, since an API would open a tunnel that bypasses the flow of every API")
    void connectToApiIsRejected(String target) {
        final var exc = new Request.Builder().method("CONNECT").uri(target).buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"CONNECT", "STOMP"})
    @DisplayName("A STOMP CONNECT or STOMP frame, which has no request target, is routed to a STOMP proxy")
    void stompConnectIsAccepted(String command) throws Exception {
        final var stompProxy = new STOMPProxy();
        stompProxy.init(router);
        router.getRuleManager().addProxy(stompProxy, MANUAL);
        final var exc = assembleExchange("localhost", command, "", "STOMP", 80, "127.0.0.1");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(stompProxy, exc.getProxy());
    }

    @Test
    @DisplayName("A STOMP frame other than CONNECT or STOMP does not open a session at a STOMP proxy")
    void stompSendIsRejected() throws Exception {
        final var stompProxy = new STOMPProxy();
        stompProxy.init(router);
        router.getRuleManager().addProxy(stompProxy, MANUAL);
        final var exc = assembleExchange("localhost", "SEND", "", "STOMP", 80, "127.0.0.1");

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @Test
    @DisplayName("A forward proxy keeps the absolute URI it received")
    void proxyRuleKeepsAbsoluteUri() throws Exception {
        var proxyRule = new ProxyRule(new ProxyRuleKey(3013));
        proxyRule.init(router);
        router.getRuleManager().addProxy(proxyRule, MANUAL);
        var exc = assembleExchange("example.com", "GET", "http://example.com/a/../b", "1.1", 3013, "127.0.0.1");

        interceptor.handleRequest(exc);

        assertSame(proxyRule, exc.getProxy());
        assertEquals("http://example.com/a/../b", exc.getRequest().getUri());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://my_service/x",
            "http://example.com/search?q={x}",
            "http://example.com/a|b",
            "http://example.com/bad%zz",
    })
    @DisplayName("A forward proxy takes an absolute URI that cannot be parsed for routing, since it does not route by path")
    void proxyRuleAcceptsUnparsableAbsoluteUri(String uri) throws Exception {
        final var proxyRule = new ProxyRule(new ProxyRuleKey(3013));
        proxyRule.init(router);
        router.getRuleManager().addProxy(proxyRule, MANUAL);
        final var exc = assembleExchange("example.com", "GET", uri, "1.1", 3013, "127.0.0.1");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(proxyRule, exc.getProxy());
        assertEquals(uri, exc.getRequest().getUri());
    }

    @Test
    @DisplayName("A forward proxy passes on an absolute URI with a fragment as it is, since it does not route by path")
    void proxyRuleAcceptsFragmentInAbsoluteUri() throws Exception {
        final var proxyRule = new ProxyRule(new ProxyRuleKey(3013));
        proxyRule.init(router);
        router.getRuleManager().addProxy(proxyRule, MANUAL);
        final var exc = assembleExchange("example.com", "GET", "http://example.com/a#x", "1.1", 3013, "127.0.0.1");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(proxyRule, exc.getProxy());
        assertEquals("http://example.com/a#x", exc.getRequest().getUri());
    }

    @Test
    @DisplayName("A forward proxy does not take a malformed origin-form target")
    void proxyRuleRejectsMalformedOriginForm() throws Exception {
        final var proxyRule = new ProxyRule(new ProxyRuleKey(3013));
        proxyRule.init(router);
        router.getRuleManager().addProxy(proxyRule, MANUAL);
        final var exc = assembleExchange("example.com", "GET", "/bad%zz", "1.1", 3013, "127.0.0.1");

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @Test
    @DisplayName("A forward proxy accepts a backslash in the path, since it does not route by path")
    void proxyRuleAcceptsBackslashInPath() throws Exception {
        final var proxyRule = new ProxyRule(new ProxyRuleKey(3013));
        proxyRule.init(router);
        router.getRuleManager().addProxy(proxyRule, MANUAL);
        final var exc = assembleExchange("example.com", "GET", "http://example.com/a\\b", "1.1", 3013, "127.0.0.1");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSame(proxyRule, exc.getProxy());
        assertEquals("http://example.com/a\\b", exc.getRequest().getUri());
    }

    @Test
    @DisplayName("All received X-Forwarded-For field lines are kept when the peer address is appended")
    void xForwardedForKeepsEveryFieldLine() throws Exception {
        final var exc = get("/x").header(X_FORWARDED_FOR, "198.51.100.7").header(X_FORWARDED_FOR, "203.0.113.5").buildExchange();
        exc.setRemoteAddrIp("10.0.0.2");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertArrayEquals(new String[]{"198.51.100.7,203.0.113.5, 10.0.0.2"}, exc.getRequest().getHeader().getValues(new HeaderName(X_FORWARDED_FOR)).stream().map(HeaderField::getValue).toArray());
    }

    /**
     * Two APIs share a TLS port. The TLS handshake is done by the context that the SNI selects, the API by the Host
     * header. A client must not reach an API that requires a client certificate through a handshake that did not
     * ask for one or that checked it against another trust store, see Traefik CVE-2026-48491 and Apache httpd
     * CVE-2025-23048.
     */
    @Nested
    class ClientCertificateOfAnotherApiOnTheSamePort {

        private static final int PORT = 3141;
        private static final String SERVER_KEY = "classpath:/ssl-rsa.keystore";
        private static final String SERVER_KEY_TRUST = "classpath:/ssl-rsa-pub.keystore";
        private static final String OTHER_KEY = "classpath:/ssl-rsa2.keystore";
        private static final String OTHER_KEY_TRUST = "classpath:/ssl-rsa-pub2.keystore";

        private DefaultRouter tlsRouter;

        @AfterEach
        void stopTlsRouter() {
            if (tlsRouter != null)
                tlsRouter.stop();
        }

        @Test
        @DisplayName("No client certificate for an API that needs one: 421")
        void noCertificateForApiThatNeedsOne() throws Exception {
            // "public" comes first, so it does the handshake of a client sending no SNI and asks for no certificate
            startRouter(api("public.example", null, null), api("secure.example", "need", SERVER_KEY_TRUST));

            final var rejected = request(null, "secure.example");
            assertEquals("HTTP/1.1 421", statusOf(rejected));
            // A retry with this host name as SNI can select the same context again, e.g. for APIs that only differ by path
            assertFalse(rejected.contains("SNI"), rejected);
            assertEquals("HTTP/1.1 200", statusOf(request(null, "public.example")));
        }

        @Test
        @DisplayName("A client certificate the API does not trust: 421")
        void certificateTheApiDoesNotTrust() throws Exception {
            // "partner" does the handshake and trusts OTHER_KEY, "secure" only trusts SERVER_KEY
            startRouter(api("partner.example", "need", OTHER_KEY_TRUST), api("secure.example", "need", SERVER_KEY_TRUST));

            assertEquals("HTTP/1.1 421", statusOf(request(OTHER_KEY, "secure.example")));
            assertEquals("HTTP/1.1 200", statusOf(request(OTHER_KEY, "partner.example")));
        }

        @Test
        @DisplayName("A client certificate the API trusts passes, and an API without client authentication admits anyone")
        void certificateTheApiTrusts() throws Exception {
            startRouter(api("secure.example", "need", SERVER_KEY_TRUST), api("public.example", null, null));

            assertEquals("HTTP/1.1 200", statusOf(request(SERVER_KEY, "secure.example")));
            assertEquals("HTTP/1.1 200", statusOf(request(SERVER_KEY, "public.example")));
        }

        @Test
        @DisplayName("Two APIs with the same TLS configuration on the same port both work")
        void sameConfigurationOnBothApis() throws Exception {
            startRouter(api("secure.example", "need", SERVER_KEY_TRUST), api("secure2.example", "need", SERVER_KEY_TRUST));

            final var response = request(SERVER_KEY, "secure2.example");
            assertEquals("HTTP/1.1 200", statusOf(response));
            assertTrue(response.endsWith("secure2.example"), response);
        }

        @Test
        @DisplayName("An earlier API whose certificate covers the host name does the handshake, even for SNI and a valid certificate: 421")
        void earlierCertificateCoveringTheHostNameShadowsClientAuthentication() throws Exception {
            // The test certificates have no DNS names, so "public" matches every SNI and does every handshake
            startRouter(api("public.example", null, null), api("secure.example", "need", SERVER_KEY_TRUST));

            assertEquals("HTTP/1.1 421", statusOf(request(SERVER_KEY, "secure.example", "/", "secure.example")));
        }

        @Test
        @DisplayName("A target that cannot be parsed does not reach a forward proxy without its client authentication")
        void malformedTargetToForwardProxyThatNeedsCertificate() throws Exception {
            // The request does not match the host of "public", so it falls through to the forward proxy
            startRouter(api("public.example", null, null), forwardProxy("need", SERVER_KEY_TRUST));

            // A proxy must not answer 421 (RFC 9110 15.5.20)
            assertEquals("HTTP/1.1 403", statusOf(request(null, "http://example.com/bad%zz", "example.com")));
        }

        @Test
        @DisplayName("A target that cannot be parsed reaches a forward proxy whose client authentication the handshake did")
        void malformedTargetToForwardProxyWithItsCertificate() throws Exception {
            // The forward proxy comes first, so it does the handshake and asks for the certificate
            startRouter(forwardProxy("need", SERVER_KEY_TRUST), api("public.example", null, null));

            assertEquals("HTTP/1.1 200", statusOf(request(SERVER_KEY, "http://example.com/bad%zz", "example.com")));
        }

        private void startRouter(SSLableProxy... apis) throws Exception {
            tlsRouter = new DefaultRouter();
            tlsRouter.getConfiguration().setHotDeploy(false);
            for (final var api : apis)
                tlsRouter.add(api);
            tlsRouter.start();
        }

        private static ServiceProxy api(String host, String clientAuth, String trustStore) {
            final var api = new ServiceProxy(new ServiceProxyKey(host, "*", ".*", PORT), null, 0);
            api.setName(host);
            return withTlsAndAnswer(api, host, clientAuth, trustStore);
        }

        private static ProxyRule forwardProxy(String clientAuth, String trustStore) {
            final var proxy = new ProxyRule(new ProxyRuleKey(PORT));
            proxy.setName("forward-proxy");
            return withTlsAndAnswer(proxy, "forward-proxy", clientAuth, trustStore);
        }

        private static <P extends SSLableProxy> P withTlsAndAnswer(P proxy, String answer, String clientAuth, String trustStore) {
            final var ssl = new SSLParser();
            // The default endpointIdentificationAlgorithm stays: it must not check client certificates
            ssl.setKeyStore(keyStore(SERVER_KEY));
            if (clientAuth != null) {
                ssl.setClientAuth(clientAuth);
                ssl.setTrustStore(trustStore(trustStore));
            }
            proxy.setSslInboundParser(ssl);
            proxy.getFlow().add(new AbstractInterceptor() {
                @Override
                public Outcome handleRequest(Exchange exc) {
                    exc.setResponse(Response.ok(answer).build());
                    return RETURN;
                }
            });
            return proxy;
        }

        private static String request(String clientKey, String host) throws Exception {
            return request(clientKey, "/", host);
        }

        /**
         * Sends a request without SNI, so that the first API on the port does the handshake.
         */
        private static String request(String clientKey, String target, String host) throws Exception {
            return request(clientKey, "", target, host);
        }

        /**
         * @param sni the SNI host name to send, or the empty string for none
         */
        private static String request(String clientKey, String sni, String target, String host) throws Exception {
            final var ssl = new SSLParser();
            ssl.setTrustStore(trustStore(SERVER_KEY_TRUST));
            ssl.setEndpointIdentificationAlgorithm(""); // The certificate was not issued for 'localhost'
            if (clientKey != null)
                ssl.setKeyStore(keyStore(clientKey));
            final var client = new StaticSSLContext(ssl, new ResolverMap(), null);
            try (final var socket = client.createSocket("localhost", PORT, 30000, sni, null)) {
                socket.getOutputStream().write("GET %s HTTP/1.1\r\nHost: %s\r\nConnection: close\r\n\r\n".formatted(target, host).getBytes(US_ASCII));
                socket.getOutputStream().flush();
                return new String(socket.getInputStream().readAllBytes(), US_ASCII);
            }
        }

        private static String statusOf(String response) {
            return response.substring(0, Math.min(12, response.length()));
        }

        private static KeyStore keyStore(String location) {
            final var keyStore = new KeyStore();
            keyStore.setLocation(location);
            keyStore.setKeyPassword("secret");
            return keyStore;
        }

        private static TrustStore trustStore(String location) {
            final var trustStore = new TrustStore();
            trustStore.setLocation(location);
            trustStore.setPassword("secret");
            return trustStore;
        }
    }

    @Test
    @DisplayName("All received X-Forwarded-Host field lines are kept when the Host is appended")
    void xForwardedHostKeepsEveryFieldLine() throws Exception {
        final var exc = get("/x").header(X_FORWARDED_HOST, "a.example.com").header(X_FORWARDED_HOST, "b.example.com").header(HOST, "membrane.example.com").buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertArrayEquals(new String[]{"a.example.com,b.example.com, membrane.example.com"}, exc.getRequest().getHeader().getValues(new HeaderName(X_FORWARDED_HOST)).stream().map(HeaderField::getValue).toArray());
    }

    @Test
    @DisplayName("All received X-Forwarded-Proto field lines are kept")
    void xForwardedProtoKeepsEveryFieldLine() throws Exception {
        final var exc = get("/x").header(X_FORWARDED_PROTO, "https").header(X_FORWARDED_PROTO, "http").buildExchange();

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertArrayEquals(new String[]{"https,http"}, exc.getRequest().getHeader().getValues(new HeaderName(X_FORWARDED_PROTO)).stream().map(HeaderField::getValue).toArray());
    }
}
