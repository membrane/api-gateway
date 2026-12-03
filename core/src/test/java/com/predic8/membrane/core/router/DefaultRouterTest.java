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

import java.util.concurrent.atomic.*;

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

    private static InternalProxy internal(String id) {
        final var proxy = new InternalProxy();
        proxy.setId(id);
        return proxy;
    }
}
