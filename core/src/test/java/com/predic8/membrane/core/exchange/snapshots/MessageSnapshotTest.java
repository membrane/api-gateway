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

import com.predic8.membrane.core.http.*;
import org.junit.jupiter.api.*;

import java.io.*;

import static com.predic8.membrane.core.http.BodyCollectingMessageObserver.Strategy.*;
import static org.junit.jupiter.api.Assertions.*;

class MessageSnapshotTest {

    private static final int LIMIT = 1000;

    @Test
    void bodyWithinLimitIsKept() throws Exception {
        final var body = new byte[LIMIT];
        assertArrayEquals(body, new MessageSnapshot(request(body), null, null, ERROR, LIMIT).getBody());
    }

    @Test
    void bodyOverLimitFailsWithErrorStrategy() throws Exception {
        final var request = request(new byte[100 * LIMIT]);
        assertThrows(IOException.class, () -> new MessageSnapshot(request, null, null, ERROR, LIMIT));
    }

    @Test
    void bodyOverLimitIsTruncatedWithTruncateStrategy() throws Exception {
        final var snapshot = new MessageSnapshot(request(new byte[100 * LIMIT]), null, null, TRUNCATE, LIMIT);
        assertTrue(snapshot.getBody().length <= LIMIT, "length " + snapshot.getBody().length);
    }

    @Test
    void noLimit() throws Exception {
        final var body = new byte[100 * LIMIT];
        assertArrayEquals(body, new MessageSnapshot(request(body), null, null, ERROR, -1).getBody());
    }

    private static Request request(byte[] body) throws Exception {
        return Request.post("/foo").body(body).build();
    }
}
