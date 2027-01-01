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

import com.predic8.membrane.core.transport.ssl.*;
import org.junit.jupiter.api.*;

import java.io.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LDAPUserDataProviderTest {

    private LDAPUserDataProvider provider;

    @BeforeEach
    void setUp() {
        provider = new LDAPUserDataProvider();
        // Nothing listens here: any attempt to bind fails with a connection error.
        provider.setUrl("ldap://localhost:1");
        provider.setBase("ou=users,dc=example,dc=com");
        provider.setSearchPattern("(uid=%LOGIN%)");
        provider.setConnectTimeout("500");
    }

    /**
     * An LDAP simple bind with an empty password is an unauthenticated bind (RFC 4513, 5.1.2), which many directories
     * accept. It must never count as a successful login, so the provider has to reject it before contacting the server.
     */
    @Test
    void emptyPasswordIsRejectedWithoutBinding() {
        assertThrows(NoSuchElementException.class, () -> provider.verify(Map.of("username", "alice", "password", "")));
    }

    /**
     * Each provider must connect with its own TLS settings, not with those of whichever provider was initialized last.
     */
    @Test
    void eachProviderConnectsWithItsOwnTlsContext() {
        final var other = new LDAPUserDataProvider();
        other.setUrl("ldap://localhost:1");
        provider.sslContext = unusableSslContext();
        other.sslContext = unusableSslContext();

        assertThrows(RuntimeException.class, () -> provider.verify(Map.of("username", "alice", "password", "secret")));

        assertFalse(mockingDetails(provider.sslContext).getInvocations().isEmpty(), "provider's own context was not used");
        verifyNoInteractions(other.sslContext);
    }

    /**
     * @return a context whose sockets all fail, so that no LDAP server is needed
     */
    private static SSLContext unusableSslContext() {
        return mock(SSLContext.class, invocation -> {
            throw new IOException("no connection in this test");
        });
    }

    @Test
    void missingPasswordIsRejected() {
        assertThrows(NoSuchElementException.class, () -> provider.verify(Map.of("username", "alice")));
    }

    @Test
    void attributeNamesAreTheTargetsOfTheMapping() {
        provider.setAttributeMap(new HashMap<>(Map.of("employeeType", "headerX-Role", "mobile", "sms")));

        assertEquals(Set.of("headerX-Role", "sms"), provider.getAttributeNames());
    }
}
