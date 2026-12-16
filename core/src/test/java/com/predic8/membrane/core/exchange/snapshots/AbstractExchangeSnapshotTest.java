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

package com.predic8.membrane.core.exchange.snapshots;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.predic8.membrane.core.http.Request.get;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AbstractExchangeSnapshotTest {

    /**
     * Persistent stores keep the snapshot as JSON, so the target has to survive that round trip.
     */
    @Test
    void targetSurvivesJsonRoundTrip() throws Exception {
        final var exc = get("/orders").buildExchange();
        exc.setProxy(new ServiceProxy(new ServiceProxyKey(3000), "node1.example.com", 80));
        exc.setDestinations(List.of("http://node1.example.com/orders?token=secret"));
        exc.setUsedDestination("http://node2.example.com/orders?token=secret");

        final var mapper = new ObjectMapper();
        final var json = mapper.writeValueAsString(new AbstractExchangeSnapshot(exc, null, null, null, -1));
        assertEquals("http://node2.example.com", mapper.readTree(json).get("target").asText());

        final var restored = mapper.readValue(json, AbstractExchangeSnapshot.class).toAbstractExchange();
        assertEquals("http://node2.example.com/orders?token=secret", restored.getTargetUrl());
        assertEquals("http://node2.example.com", restored.getTarget());
    }
}
