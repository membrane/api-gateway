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

import com.predic8.membrane.core.exchange.snapshots.*;
import com.predic8.membrane.core.interceptor.administration.RuleUtil.Resolution.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.router.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.util.*;

import static com.predic8.membrane.core.proxies.RuleManager.RuleDefinitionSource.*;
import static org.junit.jupiter.api.Assertions.*;

class RuleUtilTest {

    @Test
    void idWinsOverTheIdentifierOfAProxyWithoutId() {
        final var router = new TestRouter();
        // Without a port, the identifier is just the name. Ids cannot contain the ':' of "name:port".
        final var withoutId = new ServiceProxy(new ServiceProxyKey(-1), null, 0);
        withoutId.setName("Orders");
        router.getRuleManager().addProxy(withoutId, SPRING);
        final var withId = new ServiceProxy(new ServiceProxyKey(2001), null, 0);
        withId.setId("Orders");
        router.getRuleManager().addProxy(withId, SPRING);

        assertSame(withId, RuleUtil.findRuleByIdentifier(router, "Orders"));
    }

    /**
     * The name and port of a proxy with id is only an alias for links from stored exchanges. It must not shadow
     * the identifier of a proxy without id.
     */
    @Test
    void currentIdentifierWinsOverLegacyAlias() {
        final var router = new TestRouter();
        final var withId = new ServiceProxy(new ServiceProxyKey("*", "*", "/v1", 2001), null, 0);
        withId.setId("orders-v1");
        withId.setName("Orders");
        router.getRuleManager().addProxy(withId, SPRING);
        final var withoutId = new ServiceProxy(new ServiceProxyKey("*", "*", "/v2", 2001), null, 0);
        withoutId.setName("Orders");
        router.getRuleManager().addProxy(withoutId, SPRING);

        assertSame(withoutId, RuleUtil.findRuleByIdentifier(router, RuleUtil.getRuleIdentifier(withoutId)));
    }

    @Test
    void nameAndPortOfSeveralProxiesWithIdIsAmbiguous() {
        final var router = new TestRouter();
        final var first = new ServiceProxy(new ServiceProxyKey("*", "*", "/v1", 2001), null, 0);
        first.setId("orders-v1");
        first.setName("Orders");
        router.getRuleManager().addProxy(first, SPRING);
        final var second = new ServiceProxy(new ServiceProxyKey("*", "*", "/v2", 2001), null, 0);
        second.setId("orders-v2");
        second.setName("Orders");
        router.getRuleManager().addProxy(second, SPRING);

        assertEquals(new Ambiguous(List.of(first, second)), RuleUtil.resolveRuleIdentifier(router, "Orders:2001"));
        assertSame(first, RuleUtil.findRuleByIdentifier(router, "Orders:2001"));
    }

    @Test
    void nameAndPortOfSeveralProxiesWithoutIdIsAmbiguous() {
        final var router = new TestRouter();
        final var first = new ServiceProxy(new ServiceProxyKey("*", "*", "/v1", 2001), null, 0);
        first.setName("Orders");
        router.getRuleManager().addProxy(first, SPRING);
        final var second = new ServiceProxy(new ServiceProxyKey("*", "*", "/v2", 2001), null, 0);
        second.setName("Orders");
        router.getRuleManager().addProxy(second, SPRING);

        assertEquals(new Ambiguous(List.of(first, second)), RuleUtil.resolveRuleIdentifier(router, "Orders:2001"));
    }

    /**
     * Persistent exchange stores keep only the name and port of a proxy, see {@link FakeProxy}.
     */
    @ParameterizedTest
    @ValueSource(strings = {"Orders", ""})
    void proxyWithIdIsFoundFromAStoredExchange(String name) {
        final var router = new TestRouter();
        final var proxy = new ServiceProxy(new ServiceProxyKey(2001), null, 0);
        proxy.setId("order-api");
        proxy.setName(name);
        router.getRuleManager().addProxy(proxy, SPRING);

        assertSame(proxy, RuleUtil.findRuleByIdentifier(router, RuleUtil.getRuleIdentifier(new FakeProxy(proxy))));
    }
}
