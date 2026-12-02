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

import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.router.*;
import org.junit.jupiter.api.*;

import static com.predic8.membrane.core.proxies.RuleManager.RuleDefinitionSource.*;
import static org.junit.jupiter.api.Assertions.*;

class RuleUtilTest {

    private TestRouter router;

    @BeforeEach
    void setUp() {
        router = new TestRouter();
        router.init();
    }

    @AfterEach
    void tearDown() {
        router.stop();
    }

    @Test
    void uniqueApiIsIdentifiedByNameAndPort() {
        final var shop = addApi("shop", "/shop");

        assertEquals("shop:3998", RuleUtil.getRuleIdentifier(router, shop));
        assertSame(shop, RuleUtil.findRuleByIdentifier(router, "shop:3998"));
    }

    @Test
    void apisSharingNameAndPortGetTheirRoutingOrder() {
        final var first = addApi("shop", "/a");
        addApi("other", "/other");
        final var second = addApi("shop", "/b");
        final var third = addApi("shop", "/c");

        assertEquals("shop:3998", RuleUtil.getRuleIdentifier(router, first));
        assertEquals("shop:3998#2", RuleUtil.getRuleIdentifier(router, second));
        assertEquals("shop:3998#3", RuleUtil.getRuleIdentifier(router, third));

        assertSame(first, RuleUtil.findRuleByIdentifier(router, "shop:3998"));
        assertSame(second, RuleUtil.findRuleByIdentifier(router, "shop:3998#2"));
        assertSame(third, RuleUtil.findRuleByIdentifier(router, "shop:3998#3"));
    }

    @Test
    void unknownIdentifierFindsNothing() {
        addApi("shop", "/a");
        addApi("shop", "/b");

        assertNull(RuleUtil.findRuleByIdentifier(router, "shop:3998#3"));
    }

    private ServiceProxy addApi(String name, String path) {
        final var proxy = new ServiceProxy(new ServiceProxyKey("*", "*", path, 3998, null), "localhost", 80);
        proxy.setName(name);
        proxy.init(router);
        router.getRuleManager().addProxy(proxy, MANUAL);
        return proxy;
    }
}
