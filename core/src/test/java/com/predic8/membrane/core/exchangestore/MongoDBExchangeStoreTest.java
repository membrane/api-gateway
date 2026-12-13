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

package com.predic8.membrane.core.exchangestore;

import com.mongodb.client.*;
import com.predic8.membrane.core.proxies.*;
import org.bson.*;
import org.junit.jupiter.api.*;

import static org.mockito.Mockito.*;

class MongoDBExchangeStoreTest {

    @Test
    void removeAllExchangesDeletesOnlyThatApi() {
        @SuppressWarnings("unchecked")
        final MongoCollection<Document> collection = mock(MongoCollection.class);
        final var proxy = new ServiceProxy(new ServiceProxyKey("localhost", "*", ".*", 3014), "example.com", 80);
        proxy.setName("orders");

        new MongoDBExchangeStore(collection).removeAllExchanges(proxy);

        verify(collection).deleteMany(new Document("rule.name", "orders").append("rule.port", 3014));
        verifyNoMoreInteractions(collection);
    }
}
