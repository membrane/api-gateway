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
import com.predic8.membrane.annot.MCOtherAttributes;
import com.predic8.membrane.annot.yaml.ConfigurationParsingException;
import com.predic8.membrane.annot.yaml.ParsingContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.stream.Stream;

import static com.predic8.membrane.annot.yaml.parsing.binding.ScalarValueConverterTest.Mode.FAST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScalarValueConverterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OTHER_ATTRIBUTE_NAME = "timeout";

    private final ScalarValueConverter converter = new ScalarValueConverter();

    @SuppressWarnings("unused")
    static class IntegerAttributes {
        @MCOtherAttributes
        public void setAttributes(Map<String, Integer> attributes) {
        }
    }

    @SuppressWarnings("unused")
    static class EnumAttributes {
        @MCOtherAttributes
        public void setAttributes(Map<String, Mode> attributes) {
        }
    }

    @SuppressWarnings("unused")
    static class StringAttributes {
        @MCOtherAttributes
        public void setAttributes(Map<String, String> attributes) {
        }
    }

    enum Mode {
        FAST
    }

    @Test
    void coercesNonTextualScalars() throws Exception {
        assertEquals(true, coerce("true", boolean.class));
        assertEquals(true, coerce("true", Boolean.class));
        assertEquals(1, coerce("1", int.class));
        assertEquals(1.0, coerce("1", double.class));

        Object value = coerce("1", long.class);

        assertInstanceOf(Long.class, value);
        assertEquals(1L, value);
    }

    @ParameterizedTest
    @MethodSource("directlyConvertedOtherAttributes")
    void otherAttributeValueIsConvertedAccordingToMapValueType(
            Class<?> attributesClass,
            String json,
            Object expectedValue
    ) throws Exception {
        assertEquals(expectedValue, coerceOtherAttribute(attributesClass, json).get(OTHER_ATTRIBUTE_NAME));
    }

    static Stream<Arguments> directlyConvertedOtherAttributes() {
        return Stream.of(
                Arguments.of(IntegerAttributes.class, "5", 5),
                Arguments.of(EnumAttributes.class, "\"FAST\"", FAST),
                Arguments.of(StringAttributes.class, "\"value\"", "value"),
                Arguments.of(StringAttributes.class, "30000", "30000"),
                Arguments.of(StringAttributes.class, "1.5", "1.5"),
                Arguments.of(StringAttributes.class, "true", "true")
        );
    }

    @Test
    void enumValueIsEvaluatedAsSpelBeforeConversion() throws Exception {
        assertEquals(FAST, coerce("\"#{'fa' + 'st'}\"", Mode.class));
    }

    @Test
    void enumValueRejectsSpelEvaluatingToNull() {
        var e = assertThrows(ConfigurationParsingException.class, () -> coerce("\"#{null}\"", Mode.class));
        assertEquals("SpEL for 'value' evaluated to null, but 'value' expects Mode.", e.getMessage());
    }

    @ParameterizedTest
    @MethodSource("invalidSpelResults")
    void errorQuotesTheExpressionInsteadOfItsResult(Class<?> wanted) {
        var e = assertThrows(Exception.class, () -> coerce("\"#{'sec' + 'ret'}\"", wanted));
        assertTrue(e.getMessage().contains("'#{'sec' + 'ret'}'"), e.getMessage());
        assertFalse(e.getMessage().contains("secret"), e.getMessage());
    }

    static Stream<Class<?>> invalidSpelResults() {
        return Stream.of(Mode.class, int.class, long.class, double.class);
    }

    @ParameterizedTest
    @MethodSource("spelErrors")
    void spelErrorPointsAtTheField(String json, Class<?> wanted) {
        var e = assertThrows(ConfigurationParsingException.class,
                () -> converter.coerceScalarOrReference(parsingContext(), null, MAPPER.readTree(json), "value", wanted));
        assertEquals("value", e.getParsingContext().getKey());
    }

    static Stream<Arguments> spelErrors() {
        return Stream.of(
                Arguments.of("\"#{null}\"", Mode.class),
                Arguments.of("\"#{'a' +}\"", Mode.class),
                Arguments.of("\"#{null}\"", int.class),
                Arguments.of("\"#{'a' +}\"", int.class),
                Arguments.of("\"#{'a' +}\"", String.class)
        );
    }

    @Test
    void stringValueAcceptsSpelEvaluatingToNull() throws Exception {
        assertNull(coerce("\"#{null}\"", String.class));
    }

    @Test
    void spelErrorInStringOtherAttributePointsAtTheField() throws Exception {
        var setter = StringAttributes.class.getMethod("setAttributes", Map.class);
        var e = assertThrows(ConfigurationParsingException.class,
                () -> converter.coerceScalarOrReference(parsingContext(), setter, MAPPER.readTree("\"#{'a' +}\""), OTHER_ATTRIBUTE_NAME, Map.class));
        assertEquals(OTHER_ATTRIBUTE_NAME, e.getParsingContext().getKey());
    }

    @Test
    void stringOtherAttributeRejectsNestedObject() {
        assertThrows(ConfigurationParsingException.class,
                () -> coerceOtherAttribute(StringAttributes.class, "{\"nested\":true}"));
    }

    @Test
    void otherAttributeRejectsNullValue() {
        var e = assertThrows(ConfigurationParsingException.class,
                () -> coerceOtherAttribute(StringAttributes.class, "null"));
        assertEquals("Value of 'timeout' must not be null.", e.getMessage());
    }

    private static ParsingContext<?> parsingContext() {
        return new ParsingContext<>("foo", null, null, null, "$.foo", null);
    }

    private Object coerce(String json, Class<?> wanted) throws Exception {
        return converter.coerceScalarOrReference(null, null, MAPPER.readTree(json), "value", wanted);
    }

    private Map<?, ?> coerceOtherAttribute(Class<?> clazz, String json) throws Exception {
        Method setter = clazz.getMethod("setAttributes", Map.class);
        Object value = converter.coerceScalarOrReference(null, setter, MAPPER.readTree(json), OTHER_ATTRIBUTE_NAME, Map.class);

        return assertInstanceOf(Map.class, value);
    }
}
