/*
 *  Copyright 2026 predic8 GmbH, www.predic8.com
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package com.predic8.membrane.core.openapi.model;

import com.predic8.membrane.core.router.JsonLimits;
import com.predic8.membrane.core.util.json.JsonReadLimits;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class StringBodyTest {

    @Test
    void json() throws IOException {
        assertEquals("Bob", new StringBody("""
                {"name":"Bob"}""").getJson().get("name").asText());
    }

    /**
     * Only the first JSON value would be validated while the whole body is forwarded.
     */
    @Test
    void trailingJsonValue() {
        assertThrows(IOException.class, () -> new StringBody("""
                {"name":"Bob"}
                {"age":-1}
                """).getJson());
    }

    @Test
    void emptyStringIsEmpty() {
        assertTrue(new StringBody("").isEmpty());
        assertFalse(Request.post().body("").hasBody());
    }

    @Test
    void nonEmptyStringIsNotEmpty() {
        assertFalse(new StringBody(" ").isEmpty());
        assertTrue(Request.post().body("x").hasBody());
    }

    @Test
    void configuredJsonLimitsApply() throws IOException {
        final var body = """
                {"name":"Bob Bobson"}""";
        final var limits = new JsonLimits();
        limits.setMaxStringLength(5);
        JsonReadLimits.apply(limits);
        try {
            assertThrows(IOException.class, () -> new StringBody(body).getJson());
        } finally {
            JsonReadLimits.reset();
        }
        assertEquals("Bob Bobson", new StringBody(body).getJson().get("name").asText());
    }
}
