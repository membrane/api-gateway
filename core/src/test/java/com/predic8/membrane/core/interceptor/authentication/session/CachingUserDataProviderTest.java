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
package com.predic8.membrane.core.interceptor.authentication.session;

import com.predic8.membrane.core.interceptor.authentication.session.StaticUserDataProvider.*;
import com.predic8.membrane.core.router.*;
import org.junit.jupiter.api.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class CachingUserDataProviderTest {

    private CachingUserDataProvider provider;

    @BeforeEach
    void setUp() {
        final var alice = new UserConfig("alice", "secret");
        alice.setSecret("REAL-TOTP-SECRET");
        final var users = new StaticUserDataProvider();
        users.setUsers(List.of(alice));

        provider = new CachingUserDataProvider();
        provider.setUserDataProvider(users);
        provider.setExpiryTime("600000");
        provider.setMaxSize("100");
        provider.init(new DummyTestRouter());
    }

    /**
     * A cache hit must return the attributes the wrapped provider verified, not the submitted form fields. Otherwise
     * a client can add fields such as its own TOTP secret to the login form and get them accepted as user attributes.
     */
    @Test
    void cacheHitReturnsVerifiedAttributesNotSubmittedFields() {
        final var postData = Map.of("username", "alice", "password", "secret", "secret", "ATTACKER-SECRET");

        final var verified = provider.verify(postData);
        final var cached = provider.verify(postData);

        assertEquals("REAL-TOTP-SECRET", verified.get("secret"));
        assertEquals(verified, cached);
    }

    @Test
    void wrongPasswordIsRejected() {
        provider.verify(Map.of("username", "alice", "password", "secret"));

        assertThrows(NoSuchElementException.class,
                () -> provider.verify(Map.of("username", "alice", "password", "wrong")));
    }

    @Test
    void attributeNamesOfTheWrappedProvider() {
        assertEquals(Set.of("username", "password", "secret"), provider.getAttributeNames());
    }
}
