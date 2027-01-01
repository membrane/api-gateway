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

package com.predic8.membrane.core.router;

import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.util.*;
import org.junit.jupiter.api.*;

import java.util.concurrent.*;

import static com.predic8.membrane.core.proxies.RuleManager.RuleDefinitionSource.*;
import static java.util.concurrent.TimeUnit.*;
import static org.junit.jupiter.api.Assertions.*;

class RuleReinitializerTest {

    private DefaultRouter router;
    private RuleManager ruleManager;
    private RuleReinitializer reinitializer;

    /**
     * What the plugin of each API does in init(). Fails at startup, a test replaces it to let the retry succeed.
     */
    private volatile Runnable ordersInit = RuleReinitializerTest::failInit;
    private volatile Runnable billingInit = RuleReinitializerTest::failInit;

    @BeforeEach
    void setUp() {
        router = new DefaultRouter();
        router.getConfiguration().setRetryInit(true);
        router.getConfiguration().setRetryInitInterval(20);
        ruleManager = router.getRuleManager();
    }

    @AfterEach
    void tearDown() {
        router.stop();
    }

    @Test
    void inactiveApisAreActivated() {
        init(proxy("orders", () -> ordersInit.run()));
        ordersInit = () -> {};
        billingInit = () -> {};

        reinitializer.retry();

        assertTrue(isActive("orders"));
        assertTrue(isActive("billing"));
    }

    @Test
    void apiRemovedDuringRetryDoesNotStopRetryOfOthers() {
        final var orders = proxy("orders", () -> ordersInit.run());
        init(orders);
        ordersInit = () -> ruleManager.removeRule(orders);
        billingInit = () -> {};

        reinitializer.retry();

        assertEquals(1, ruleManager.getRules().size());
        assertTrue(isActive("billing"));
    }

    @Test
    void timerGoesOnAfterApiWasRemovedDuringRetry() throws Exception {
        final var orders = proxy("orders", () -> ordersInit.run());
        init(orders);
        // One retry initializes an API at most twice, so more than that takes another run of the timer
        final var billingInits = new CountDownLatch(3);
        ordersInit = () -> ruleManager.removeRule(orders);
        billingInit = () -> {
            billingInits.countDown();
            failInit();
        };

        reinitializer.start();

        assertTrue(billingInits.await(10, SECONDS));
    }

    @Test
    void unexpectedFailureOfOneApiDoesNotStopRetryOfOthers() {
        init(new ServiceProxy(new ServiceProxyKey(2000), null, 0) {
            @Override
            public AbstractProxy clone() {
                throw new IllegalStateException("Cloning failed on purpose.");
            }

            @Override
            public boolean isActive() {
                return false;
            }
        });
        billingInit = () -> {};

        reinitializer.retry();

        assertTrue(isActive("billing"));
    }

    /**
     * Initializes the router with the given API and, after it, the API billing.
     */
    private void init(ServiceProxy first) {
        ruleManager.addProxy(first, SPRING);
        ruleManager.addProxy(proxy("billing", () -> billingInit.run()), SPRING);
        router.init();
        reinitializer = router.getReinitializer();
        assertEquals(2, reinitializer.getInactiveRules().size());
    }

    private boolean isActive(String id) {
        return ruleManager.getRuleByIdOrName(id, Proxy.class).isActive();
    }

    private static void failInit() {
        throw new ConfigurationException("Initialization failed on purpose.");
    }

    private static ServiceProxy proxy(String id, Runnable onInit) {
        final var proxy = new ServiceProxy(new ServiceProxyKey(2000), null, 0);
        proxy.setId(id);
        proxy.getFlow().add(new AbstractInterceptor() {
            @Override
            public void init() {
                super.init();
                onInit.run();
            }
        });
        return proxy;
    }
}
