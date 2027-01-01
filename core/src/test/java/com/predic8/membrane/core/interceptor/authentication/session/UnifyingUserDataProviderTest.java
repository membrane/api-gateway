/* Copyright 2027 predic8 GmbH, www.predic8.com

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

class UnifyingUserDataProviderTest {

    @Test
    void attributeNamesOfAllProviders() {
        final var provider = new UnifyingUserDataProvider();
        provider.setUserDataProviders(List.of(userWith("headerX-Role"), userWith("headerX-Group")));
        provider.init(new DummyTestRouter());

        assertEquals(Set.of("username", "password", "headerX-Role", "headerX-Group"), provider.getAttributeNames());
    }

    private static StaticUserDataProvider userWith(String attribute) {
        final var user = new UserConfig("alice", "secret");
        user.setAttributes(Map.of(attribute, "value"));
        final var provider = new StaticUserDataProvider();
        provider.setUsers(List.of(user));
        return provider;
    }
}
