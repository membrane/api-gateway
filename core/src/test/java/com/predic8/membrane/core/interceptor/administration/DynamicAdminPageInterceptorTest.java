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

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.balancer.Balancer;
import com.predic8.membrane.core.interceptor.balancer.BalancerUtil;
import com.predic8.membrane.core.interceptor.balancer.LoadBalancingInterceptor;
import com.predic8.membrane.core.proxies.ProxyRule;
import com.predic8.membrane.core.proxies.ProxyRuleKey;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.router.TestRouter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URLEncoder;
import java.util.List;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.interceptor.balancer.Balancer.DEFAULT_NAME;
import static com.predic8.membrane.core.interceptor.balancer.Node.Status.UP;
import static com.predic8.membrane.core.proxies.RuleManager.RuleDefinitionSource.MANUAL;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class DynamicAdminPageInterceptorTest {

    private static final String DELETE_VICTIM = "/admin/service-proxy/delete?name=victim%3A3999";

    private TestRouter router;
    private DynamicAdminPageInterceptor interceptor;

    @BeforeEach
    void setUp() {
        router = new TestRouter();
        router.init();

        final var victim = new ServiceProxy(new ServiceProxyKey("*", "*", ".*", 3999, null), "localhost", 80);
        victim.setName("victim");
        victim.init(router);
        router.getRuleManager().addProxy(victim, MANUAL);

        interceptor = new DynamicAdminPageInterceptor();
        interceptor.init(router);
    }

    @AfterEach
    void tearDown() {
        router.stop();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/admin/service-proxy/save?name=evil&method=*&port=3998&targetHost=attacker.example.com&targetPort=80",
            "/admin/proxy/save?name=evil&port=3998",
            "/admin/service-proxy/delete?name=victim%3A3999",
            "/admin/service-proxy/start?name=victim%3A3999",
            "/admin/proxy/delete?name=victim%3A3999",
            "/admin/clusters/save?name=c1",
            "/admin/node/save?cluster=c1&host=localhost&port=8080",
            "/admin/node/up?cluster=c1&host=localhost&port=8080",
            "/admin/node/takeout?cluster=c1&host=localhost&port=8080",
            "/admin/node/down?cluster=c1&host=localhost&port=8080",
            "/admin/node/delete?cluster=c1&host=localhost&port=8080",
            "/admin/node/reset?cluster=c1&host=localhost&port=8080",
    })
    void stateChangingRequestsRejectGet(String pathQuery) throws Exception {
        final var exc = dispatch(Request.get(pathQuery));
        assertEquals(405, exc.getResponse().getStatusCode());
        assertEquals("POST", exc.getResponse().getHeader().getFirstValue(ALLOW));
        assertNotNull(victim());
    }

    @Test
    void crossSiteGetNavigationDoesNotDeleteProxy() throws Exception {
        dispatch(Request.get(DELETE_VICTIM).header(SEC_FETCH_SITE, "cross-site"));
        assertNotNull(victim());
    }

    @ParameterizedTest
    @ValueSource(strings = {"cross-site", "same-site"})
    void crossOriginPostIsForbidden(String secFetchSite) throws Exception {
        final var exc = dispatch(Request.post(DELETE_VICTIM).header(SEC_FETCH_SITE, secFetchSite));
        assertEquals(403, exc.getResponse().getStatusCode());
        assertNotNull(victim());
    }

    @ParameterizedTest
    @ValueSource(strings = {"same-origin", "none"})
    void sameOriginPostDeletesProxy(String secFetchSite) throws Exception {
        final var exc = dispatch(Request.post(DELETE_VICTIM).header(SEC_FETCH_SITE, secFetchSite));
        assertEquals(200, exc.getResponse().getStatusCode());
        assertNull(victim());
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://attacker.example.com", "null", "not a uri"})
    void postWithForeignOriginIsForbidden(String origin) throws Exception {
        final var exc = dispatch(Request.post(DELETE_VICTIM).header(HOST, "localhost:9000").header(ORIGIN, origin));
        assertEquals(403, exc.getResponse().getStatusCode());
        assertNotNull(victim());
    }

    @Test
    void postWithMatchingOriginDeletesProxy() throws Exception {
        dispatch(Request.post(DELETE_VICTIM).header(HOST, "localhost:9000").header(ORIGIN, "http://localhost:9000"));
        assertNull(victim());
    }

    @Test
    void postWithoutBrowserHeadersDeletesProxy() throws Exception {
        dispatch(Request.post(DELETE_VICTIM));
        assertNull(victim());
    }

    @Test
    void crossSiteGetOfReadOnlyPageIsAllowed() throws Exception {
        final var exc = dispatch(Request.get("/admin/proxy").header(SEC_FETCH_SITE, "cross-site"));
        assertEquals(200, exc.getResponse().getStatusCode());
    }

    @Test
    void proxyWithIdIsDeletedById() throws Exception {
        final var proxy = new ServiceProxy(new ServiceProxyKey("*", "*", ".*", 3995, null), "localhost", 80);
        proxy.setName("Orders");
        proxy.setId("order-api");
        proxy.init(router);
        router.getRuleManager().addProxy(proxy, MANUAL);

        dispatch(Request.post("/admin/service-proxy/delete?name=order-api"));
        assertFalse(router.getRuleManager().getRules().contains(proxy));
    }

    @Test
    void deleteOfProxyWithoutIdKeepsProxyWithIdOfSameNameAndPort() throws Exception {
        final var withId = addOrdersProxy("/v1", 3994, "orders-v1");
        final var withoutId = addOrdersProxy("/v2", 3994, null);

        dispatch(Request.post("/admin/service-proxy/delete?name=Orders%3A3994"));

        assertTrue(router.getRuleManager().getRules().contains(withId));
        assertFalse(router.getRuleManager().getRules().contains(withoutId));
    }

    @Test
    void deleteOfProxyWithoutPortKeepsProxyWhoseIdIsItsName() throws Exception {
        final var withId = addOrdersProxy("/v1", 3994, "Orders");
        final var withoutPort = addOrdersProxy("/v2", -1, null);

        dispatch(Request.post("/admin/service-proxy/delete?name=" + URLEncoder.encode(RuleUtil.getRuleIdentifier(withoutPort), UTF_8)));

        assertTrue(router.getRuleManager().getRules().contains(withId));
        assertFalse(router.getRuleManager().getRules().contains(withoutPort));
    }

    @Test
    void repeatedDeleteOfProxyWithoutIdKeepsProxyWithIdOfSameNameAndPort() throws Exception {
        final var withId = addOrdersProxy("/v1", 3994, "orders-v1");
        final var withoutId = addOrdersProxy("/v2", 3994, null);

        dispatch(Request.post("/admin/service-proxy/delete?name=Orders%3A3994"));
        dispatch(Request.post("/admin/service-proxy/delete?name=Orders%3A3994"));

        assertTrue(router.getRuleManager().getRules().contains(withId));
        assertFalse(router.getRuleManager().getRules().contains(withoutId));
    }

    /**
     * Name and port identify a proxy with id only in links from stored exchanges, which only show a proxy, see
     * {@link RuleUtil#findRuleByIdentifier}.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/admin/service-proxy/delete", "/admin/service-proxy/start", "/admin/proxy/delete"})
    void stateChangingActionsIgnoreNameAndPortOfProxiesWithId(String path) throws Exception {
        final var first = addOrdersProxy("/v1", 3994, "orders-v1");
        final var second = addOrdersProxy("/v2", 3994, "orders-v2");

        dispatch(Request.post(path + "?name=Orders%3A3994"));

        assertTrue(router.getRuleManager().getRules().containsAll(List.of(first, second)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/service-proxy/delete", "/admin/service-proxy/start", "/admin/proxy/delete"})
    void stateChangingActionsRejectNameAndPortOfSeveralProxiesWithoutId(String path) throws Exception {
        final var first = addOrdersProxy("/v1", 3994, null);
        final var second = addOrdersProxy("/v2", 3994, null);

        final var exc = dispatch(Request.post(path + "?name=Orders%3A3994"));

        assertEquals(409, exc.getResponse().getStatusCode());
        assertTrue(router.getRuleManager().getRules().containsAll(List.of(first, second)));
    }

    @Test
    void showOfNameAndPortOfSeveralProxiesWithIdIsAllowed()throws Exception {
        addOrdersProxy("/v1", 3994, "orders-v1");
        addOrdersProxy("/v2", 3994, "orders-v2");

        assertEquals(200, dispatch(Request.get("/admin/service-proxy/show?name=Orders%3A3994")).getResponse().getStatusCode());
    }

    @Test
    void proxyWithIdIsNotDeletedByItsNameAndPort() throws Exception {
        final var proxy = addOrdersProxy("/", 3993, "order-api");

        dispatch(Request.post("/admin/service-proxy/delete?name=Orders%3A3993"));

        assertTrue(router.getRuleManager().getRules().contains(proxy));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/admin/service-proxy/show?name=unknown",
            "/admin/service-proxy/show",
            "/admin/proxy/show?name=unknown",
            "/admin/proxy/show?name=victim%3A3999", // a service proxy, not a proxy rule
    })
    void showOfUnknownProxyIsNotFound(String pathQuery) throws Exception {
        assertEquals(404, dispatch(Request.get(pathQuery)).getResponse().getStatusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/admin/service-proxy/start?name=unknown",
            "/admin/proxy/delete?name=unknown",
    })
    void actionOnUnknownProxyIsNotFound(String pathQuery) throws Exception {
        assertEquals(404, dispatch(Request.post(pathQuery)).getResponse().getStatusCode());
        assertNotNull(victim());
    }

    @Test
    void startReplacesProxy() throws Exception {
        final var proxy = addOrdersProxy("/", 3991, "order-api");

        assertEquals(200, dispatch(Request.post("/admin/service-proxy/start?name=order-api")).getResponse().getStatusCode());

        assertFalse(router.getRuleManager().getRules().contains(proxy));
        assertNotNull(RuleUtil.findRuleByIdentifier(router, "order-api"));
    }

    @Test
    void startOfProxyRemovedMeanwhileIsConflict() throws Exception {
        final var orders = new ServiceProxy(new ServiceProxyKey("*", "*", ".*", 3991, null), "localhost", 80);
        orders.setId("order-api");
        // The start action initializes a clone. Removes the proxy at that point, like a concurrent request would.
        orders.getFlow().add(new AbstractInterceptor() {
            @Override
            public void init() {
                super.init();
                router.getRuleManager().removeRule(orders);
            }
        });
        orders.init(router);
        router.getRuleManager().addProxy(orders, MANUAL);

        final var exc = dispatch(Request.post("/admin/service-proxy/start?name=order-api"));

        assertEquals(409, exc.getResponse().getStatusCode());
        assertNull(RuleUtil.findRuleByIdentifier(router, "order-api"));
    }

    @Test
    void proxyDeleteIsRenderedAsPostForm() throws Exception {
        final var proxy = new ProxyRule(new ProxyRuleKey(3997, null));
        proxy.setName("p");
        proxy.init(router);
        router.getRuleManager().addProxy(proxy, MANUAL);

        final var body = dispatch(Request.get("/admin/proxy")).getResponse().getBodyAsStringDecoded();
        assertTrue(body.contains("<form class=\"mb-post-action\" action=\"../admin/proxy/delete?name=p%3A3997\" method=\"POST\">"), body);
        assertFalse(body.matches("(?s).*href=\"[^\"]*/admin/proxy/delete.*"), body);
    }

    /**
     * The node actions change a node's status. Given an unknown host, they used to add it to the cluster, so the
     * balancer sent traffic there, even when the console was readOnly.
     */
    @ParameterizedTest
    @ValueSource(strings = {"up", "down", "takeout", "reset"})
    void nodeActionsDoNotAddUnknownNodes(String action) throws Exception {
        final var balancer = addBalancer();

        final var exc = dispatch(Request.post("/admin/node/%s?cluster=%s&host=attacker.example.com&port=80".formatted(action, DEFAULT_NAME)));

        assertEquals(404, exc.getResponse().getStatusCode());
        assertTrue(balancer.getAllNodesByCluster(DEFAULT_NAME).isEmpty());
    }

    @Test
    void nodeActionsDoNotAddUnknownClusters() throws Exception {
        final var balancer = addBalancer();

        final var exc = dispatch(Request.post("/admin/node/up?cluster=evil&host=attacker.example.com&port=80"));

        assertEquals(404, exc.getResponse().getStatusCode());
        assertTrue(balancer.getClusters().stream().noneMatch(c -> "evil".equals(c.getName())));
    }

    @Test
    void nodeUpChangesStatusOfExistingNode() throws Exception {
        final var balancer = addBalancer();
        balancer.down(DEFAULT_NAME, "localhost", 8080);

        dispatch(Request.post("/admin/node/up?cluster=%s&host=localhost&port=8080".formatted(DEFAULT_NAME)));

        assertEquals(UP, balancer.getNode(DEFAULT_NAME, "localhost", 8080).getStatus());
    }

    /**
     * The id used to be inserted unquoted into an inline script, so a link could run script in the console's origin.
     */
    @ParameterizedTest
    @ValueSource(strings = {"1);alert(document.domain);//", "1%29%3Balert%281%29%3B%2F%2F", "abc", "", "1.5"})
    void callPageRejectsNonNumericId(String id) throws Exception {
        final var exc = dispatch(Request.get("/admin/call?id=" + id));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertFalse(exc.getResponse().getBodyAsStringDecoded().contains("alert"));
    }

    @Test
    void callPageRejectsMissingId() throws Exception {
        assertEquals(400, dispatch(Request.get("/admin/call")).getResponse().getStatusCode());
    }

    @Test
    void callPageLoadsExchangeWithNumericId() throws Exception {
        final var exc = dispatch(Request.get("/admin/call?id=42"));
        assertEquals(200, exc.getResponse().getStatusCode());
        assertTrue(exc.getResponse().getBodyAsStringDecoded().contains("<div id=\"exchangeTab\" data-exchange-id=\"42\">"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/admin", "/admin/proxy", "/admin/service-proxy/show?name=described%3A3992", "/admin/transport",
            "/admin/system", "/admin/balancers", "/admin/clusters?balancer=" + DEFAULT_NAME,
            "/admin/clusters/show?balancer=" + DEFAULT_NAME + "&cluster=" + DEFAULT_NAME,
            "/admin/node/show?balancer=" + DEFAULT_NAME + "&cluster=" + DEFAULT_NAME + "&host=localhost&port=8080",
            "/admin/node/sessions?balancer=" + DEFAULT_NAME + "&cluster=" + DEFAULT_NAME + "&host=localhost&port=8080",
            "/admin/statistics", "/admin/streams", "/admin/calls", "/admin/call?id=1", "/admin/clients", "/admin/about",
    })
    void pagesAreServedWithContentSecurityPolicyAndWithoutInlineScript(String pathQuery) throws Exception {
        addBalancer().up(DEFAULT_NAME, "localhost", 8080);
        addDescribedInterceptor();

        final var response = dispatch(Request.get(pathQuery)).getResponse();
        final var body = response.getBodyAsStringDecoded();

        assertEquals(200, response.getStatusCode(), body);
        assertEquals(DynamicAdminPageInterceptor.POLICY, response.getHeader().getFirstValue(CONTENT_SECURITY_POLICY));
        assertFalse(Pattern.compile("<script(?![^>]*\\ssrc=)").matcher(body).find(), body);
        assertFalse(Pattern.compile("<[a-z][^>]*\\son[a-z]+=").matcher(body).find(), body);
    }

    @Test
    void policyAllowsOnlySameOriginScripts() {
        assertTrue(DynamicAdminPageInterceptor.POLICY.contains("script-src 'self';"));
        assertFalse(DynamicAdminPageInterceptor.POLICY.contains("unsafe-eval"));
        assertTrue(DynamicAdminPageInterceptor.POLICY.contains("frame-ancestors 'none'"));
    }

    @Test
    void scriptGetsRelativeRootPathFromAttribute() throws Exception {
        final var body = dispatch(Request.get("/admin/service-proxy/show?name=victim%3A3999")).getResponse().getBodyAsStringDecoded();
        assertTrue(body.contains("src=\"../../admin/js/membrane.js\" data-relative-root-path=\"../..\""), body);
    }

    private void addDescribedInterceptor() {
        final var proxy = new ServiceProxy(new ServiceProxyKey("*", "*", ".*", 3992, null), "localhost", 80);
        proxy.setName("described");
        proxy.getFlow().add(new AbstractInterceptor() {
            @Override
            public String getShortDescription() {
                return "short";
            }

            @Override
            public String getLongDescription() {
                return "long";
            }
        });
        proxy.init(router);
        router.getRuleManager().addProxy(proxy, MANUAL);
    }

    private Balancer addBalancer() {
        final var lb = new LoadBalancingInterceptor();
        lb.setName(DEFAULT_NAME);
        final var proxy = new ServiceProxy(new ServiceProxyKey("*", "*", ".*", 3996, null), "localhost", 80);
        proxy.getFlow().add(lb);
        proxy.init(router);
        router.getRuleManager().addProxy(proxy, MANUAL);
        return BalancerUtil.lookupBalancer(router, DEFAULT_NAME);
    }

    private ServiceProxy addOrdersProxy(String path, int port, String id) {
        final var proxy = new ServiceProxy(new ServiceProxyKey("*", "*", path, port, null), "localhost", 80);
        proxy.setName("Orders");
        proxy.setId(id);
        proxy.init(router);
        router.getRuleManager().addProxy(proxy, MANUAL);
        return proxy;
    }

    private Exchange dispatch(Request.Builder builder) throws Exception {
        final var exc = builder.buildExchange();
        exc.getDestinations().add(exc.getRequest().getUri());
        interceptor.handleRequest(exc);
        return exc;
    }

    private Object victim() {
        return RuleUtil.findRuleByIdentifier(router, "victim:3999");
    }
}
