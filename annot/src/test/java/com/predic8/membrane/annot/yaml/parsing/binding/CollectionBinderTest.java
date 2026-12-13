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
    void enumListItemsAreCaseInsensitive() throws Exception {
        assertEquals(List.of(FAST, SLOW), parseList("[\"fast\", \"SLOW\"]", Mode.class));
    }

    enum CamelCaseMode {
        FastMode
    }

    @Test
    void enumListItemMatchesTheExactConstantName() throws Exception {
        assertEquals(List.of(CamelCaseMode.FastMode), parseList("[\"FastMode\"]", CamelCaseMode.class));
    }

    @Test
    void enumListItemIsEvaluatedAsSpelBeforeConversion() throws Exception {
        assertEquals(List.of(FAST), parseList("[\"#{'fa' + 'st'}\"]", Mode.class));
    }

    @Test
    void enumListItemRejectsSpelEvaluatingToNull() {
        var e = assertThrows(ConfigurationParsingException.class, () -> parseList("[\"#{null}\"]", Mode.class));
        assertEquals("SpEL for list item evaluated to null, but the list expects Mode.", e.getMessage());
    }

    @Test
    void enumListItemRejectsUnknownConstant() {
        var e = assertThrows(ConfigurationParsingException.class, () -> parseList("[\"medium\"]", Mode.class));
        assertEquals("Wrong enum constant 'medium'. Possible values are: fast, slow", e.getMessage());
    }

    @Test
    void enumListItemErrorQuotesTheExpressionInsteadOfItsResult() {
        var e = assertThrows(ConfigurationParsingException.class, () -> parseList("[\"#{'sec' + 'ret'}\"]", Mode.class));
        assertEquals("Wrong enum constant '#{'sec' + 'ret'}'. Possible values are: fast, slow", e.getMessage());
    }

    private static List<Object> parseList(String json, Class<?> elemType) throws Exception {
        return CollectionBinder.parseListIncludingStartEvent(parsingContext(), MAPPER.readTree(json), elemType);
    }

    private static ParsingContext<?> parsingContext() {
        return new ParsingContext<>("foo", null, null, null, "$.foo", null);
    }
}
