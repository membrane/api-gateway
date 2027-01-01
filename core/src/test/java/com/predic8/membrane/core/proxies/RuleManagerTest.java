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
package com.predic8.membrane.core.proxies;

import com.predic8.membrane.core.router.*;
import com.predic8.membrane.core.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.*;

import java.nio.file.*;
import java.util.*;

import static com.predic8.membrane.core.proxies.RuleManager.RuleDefinitionSource.*;
import static com.predic8.membrane.core.router.YamlRouterBootstrap.loadIntoRouter;
import static org.apache.commons.lang3.exception.ExceptionUtils.getRootCause;
import static org.junit.jupiter.api.Assertions.*;

class RuleManagerTest {

    private TestRouter router;
    private RuleManager ruleManager;

    @BeforeEach
    void setUp() {
        router = new TestRouter();
        router.init();
        ruleManager = router.getRuleManager();
    }

    @AfterEach
    void tearDown() {
        router.stop();
    }

    @Test
    void duplicateIdIsRejected() {
        ruleManager.addProxy(proxy(2000, "order-api"), SPRING);
        assertThrows(ConfigurationException.class, () -> ruleManager.addProxy(proxy(2001, "order-api"), SPRING));
    }

    @Test
    void duplicateIdMessageNamesBothProxies() {
        final var orders = proxy(2000, "order-api");
        orders.setName("Orders");
        ruleManager.addProxy(orders, SPRING);
        final var shop = proxy(2001, "order-api");
        shop.setName("Shop");

        final var e = assertThrows(ConfigurationException.class, () -> ruleManager.addProxy(shop, SPRING));

        assertTrue(e.getMessage().contains("'Orders' (port 2000)"), e.getMessage());
        assertTrue(e.getMessage().contains("'Shop' (port 2001)"), e.getMessage());
    }

    @Test
    void duplicateIdInConfigurationStopsStartup(@TempDir Path tempDir) throws Exception {
        final var config = Files.writeString(tempDir.resolve("apis.yaml"), """
                api:
                  id: orders
                  port: %d
                ---
                api:
                  id: orders
                  port: %d
                """.formatted(NetworkTestUtil.freePort(), NetworkTestUtil.freePort()));

        final var e = assertThrows(Exception.class, () -> loadIntoRouter(new DefaultRouter(), config.toString()));

        final var cause = assertInstanceOf(ConfigurationException.class, getRootCause(e));
        assertTrue(cause.getMessage().contains("'orders'"), cause.getMessage());
    }

    @Test
    void proxiesWithoutIdAreAccepted() {
        ruleManager.addProxy(proxy(2000, null), SPRING);
        ruleManager.addProxy(proxy(2001, null), SPRING);
        assertEquals(2, ruleManager.getRules().size());
    }

    @Test
    void ruleIsFoundById() {
        final var proxy = proxy(2000, "order-api");
        proxy.setName("Orders");
        ruleManager.addProxy(proxy, SPRING);
        assertSame(proxy, ruleManager.getRuleByIdOrName("order-api", Proxy.class));
    }

    @Test
    void idWinsOverTheNameOfAnEarlierProxy() {
        final var shipping = proxy(2000, "shipping-api");
        shipping.setName("orders-api");
        ruleManager.addProxy(shipping, SPRING);
        final var orders = proxy(2001, "orders-api");
        ruleManager.addProxy(orders, SPRING);
        assertSame(orders, ruleManager.getRuleByIdOrName("orders-api", Proxy.class));
    }

    @Test
    void replacementWithTheIdOfAnotherProxyIsRejected() {
        ruleManager.addProxy(proxy(2000, "order-api"), SPRING);
        final var billing = proxy(2001, "billing-api");
        ruleManager.addProxy(billing, SPRING);
        assertThrows(ConfigurationException.class, () -> ruleManager.replaceRule(billing, proxy(2001, "order-api")));
        assertSame(billing, ruleManager.getRuleByIdOrName("billing-api", Proxy.class));
    }

    @Test
    void replacementMayKeepItsId() {
        final var orders = proxy(2000, "order-api");
        ruleManager.addProxy(orders, SPRING);
        final var replacement = proxy(2000, "order-api");
        ruleManager.replaceRule(orders, replacement);
        assertSame(replacement, ruleManager.getRuleByIdOrName("order-api", Proxy.class));
    }

    @Test
    void removedProxyIsNotReplaced() {
        final var orders = proxy(2000, "order-api");
        ruleManager.addProxy(orders, SPRING);
        ruleManager.removeRule(orders);
        final var replacement = proxy(2000, "order-api");

        assertFalse(ruleManager.replaceRule(orders, replacement));

        assertTrue(ruleManager.getRules().isEmpty());
        assertFalse(replacement.isActive(), "Must not be initialized");
    }

    @Test
    void alreadyReplacedProxyIsNotReplacedAgain() {
        final var orders = proxy(2000, "order-api");
        ruleManager.addProxy(orders, SPRING);
        final var first = proxy(2000, "order-api");
        assertTrue(ruleManager.replaceRule(orders, first));

        assertFalse(ruleManager.replaceRule(orders, proxy(2000, "order-api")));

        assertEquals(List.of(first), ruleManager.getRules());
    }

    private static ServiceProxy proxy(int port, String id) {
        final var proxy = new ServiceProxy(new ServiceProxyKey(port), null, 0);
        proxy.setId(id);
        return proxy;
    }
}
