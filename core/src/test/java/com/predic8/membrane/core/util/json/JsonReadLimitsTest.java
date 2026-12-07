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

package com.predic8.membrane.core.util.json;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.core.exc.*;
import com.fasterxml.jackson.databind.*;
import com.predic8.membrane.core.router.*;
import org.junit.jupiter.api.*;

import static com.predic8.membrane.core.util.json.JsonReadLimits.*;
import static org.junit.jupiter.api.Assertions.*;

class JsonReadLimitsTest {

    private static final String TEN_CHARS = """
            {"a":"0123456789"}""";

    @AfterEach
    void resetLimits() {
        reset();
    }

    @Test
    void defaultsAreJacksons() {
        assertSame(StreamReadConstraints.defaults(), constraints());
    }

    @Test
    void lowerLimitsApply() {
        apply(limits(5, 1000));
        assertThrows(StreamConstraintsException.class, () -> limited(ObjectMapper::new).get().readTree(TEN_CHARS));
    }

    @Test
    void higherLimitsApply() {
        apply(limits(30_000_000, 2000));
        assertEquals(30_000_000, constraints().getMaxStringLength());
        assertEquals(2000, constraints().getMaxNestingDepth());
        assertEquals(StreamReadConstraints.defaults().getMaxNumberLength(), constraints().getMaxNumberLength());
        assertEquals(StreamReadConstraints.defaults().getMaxNameLength(), constraints().getMaxNameLength());
    }

    @Test
    void nestingDepth() {
        apply(limits(1000, 2));
        assertThrows(StreamConstraintsException.class, () -> limited(ObjectMapper::new).get().readTree("[[[1]]]"));
    }

    @Test
    void limitedIsRebuiltOnlyWhenLimitsChange() throws Exception {
        final var mapper = limited(ObjectMapper::new);
        final var first = mapper.get();
        assertSame(first, mapper.get());

        apply(limits(5, 1000));
        assertNotSame(first, mapper.get());
        assertThrows(StreamConstraintsException.class, () -> mapper.get().readTree(TEN_CHARS));

        reset();
        assertEquals("0123456789", mapper.get().readTree(TEN_CHARS).get("a").asText());
    }

    @Test
    void jsonFactoryCarriesCurrentLimits() {
        apply(limits(5, 1000));
        assertEquals(5, jsonFactory().streamReadConstraints().getMaxStringLength());
    }

    static JsonLimits limits(int maxStringLength, int maxDepth) {
        final var limits = new JsonLimits();
        limits.setMaxStringLength(maxStringLength);
        limits.setMaxDepth(maxDepth);
        return limits;
    }
}
