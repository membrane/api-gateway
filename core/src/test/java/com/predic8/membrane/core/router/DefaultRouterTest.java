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

import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.util.*;
import org.junit.jupiter.api.*;

import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static java.util.concurrent.TimeUnit.*;
import static org.junit.jupiter.api.Assertions.*;

class DefaultRouterTest {

    private DefaultRouter router;

    @BeforeEach
    void setUp() {
        router = new DefaultRouter();
        router.start();
    }

    @AfterEach
    void tearDown() {
        router.stop();
    }

    /**
     * init() starts inbounds like schedules or consumers, which nobody would stop for a proxy that is not added.
     */
    @Test
    void proxyWithDuplicateIdIsNotInitialized() throws Exception {
        router.add(internal("job"));

        final var initialized = new AtomicBoolean();
        final var duplicate = new InternalProxy() {
            @Override
            public void init() {
                initialized.set(true);
                super.init();
            }
        };
        duplicate.setId("job");

        assertThrows(ConfigurationException.class, () -> router.add(duplicate));
        assertFalse(initialized.get());
    }

    /**
     * While the first proxy is being initialized, it is not added yet. A second proxy with the same id must not
     * pass the id check meanwhile.
     */
    @Test
    void proxyAddedConcurrentlyWithTheSameIdIsNotInitialized() throws Exception {
        final var firstInInit = new CountDownLatch(1);
        final var releaseFirst = new CountDownLatch(1);
        final var first = new InternalProxy() {
            @Override
            public void init() {
                firstInInit.countDown();
                try {
                    releaseFirst.await(10, SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                super.init();
            }
        };
        first.setId("job");
        final var secondInitialized = new CountDownLatch(1);
        final var second = new InternalProxy() {
            @Override
            public void init() {
                secondInitialized.countDown();
                super.init();
            }
        };
        second.setId("job");

        try (final var executor = Executors.newFixedThreadPool(2)) {
            final Future<?> addingFirst;
            final Future<?> addingSecond;
            try {
                addingFirst = executor.submit(() -> add(first));
                assertTrue(firstInInit.await(10, SECONDS));
                addingSecond = executor.submit(() -> add(second));
                assertFalse(secondInitialized.await(1, SECONDS));
            } finally {
                releaseFirst.countDown();
            }
            addingFirst.get(10, SECONDS);
            final var e = assertThrows(ExecutionException.class, () -> addingSecond.get(10, SECONDS));
            assertInstanceOf(ConfigurationException.class, e.getCause());
        }
        assertEquals(1, secondInitialized.getCount());
        assertTrue(router.getRuleManager().getRules().contains(first));
        assertFalse(router.getRuleManager().getRules().contains(second));
    }

    private Void add(Proxy proxy) throws IOException {
        router.add(proxy);
        return null;
    }

    private static InternalProxy internal(String id) {
        final var proxy = new InternalProxy();
        proxy.setId(id);
        return proxy;
    }
}
