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

package com.predic8.membrane.annot.yaml.parsing.binding;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.annot.yaml.ConfigurationParsingException;
import com.predic8.membrane.annot.yaml.ParsingContext;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.predic8.membrane.annot.yaml.parsing.binding.CollectionBinderTest.Mode.FAST;
import static com.predic8.membrane.annot.yaml.parsing.binding.CollectionBinderTest.Mode.SLOW;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CollectionBinderTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    enum Mode {
        FAST, SLOW
    }

    @Test
    void enumListItemsAreEvaluatedBeforeConversion() throws Exception {
        assertEquals(List.of(FAST, SLOW), parseList("[\"#{'fa' + 'st'}\", \"slow\"]", Mode.class));
    }

    @Test
    void enumListItemEvaluatingToNullIsRejected() {
        final var e = assertThrows(ConfigurationParsingException.class, () -> parseList("[\"#{null}\"]", Mode.class));
        assertEquals("Value for enum type Mode must not be null.", e.getMessage());
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private List<Object> parseList(String json, Class<?> elemType) throws Exception {
        return CollectionBinder.parseListExcludingStartEvent(new ParsingContext("test", null, null, null, "", null), MAPPER.readTree(json), elemType);
    }
}
