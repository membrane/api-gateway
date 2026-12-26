/* Copyright 2025 predic8 GmbH, www.predic8.com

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

import com.fasterxml.jackson.databind.JsonNode;
import com.predic8.membrane.core.http.Request;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.predic8.membrane.core.http.Header.CONTENT_ENCODING;
import static com.predic8.membrane.core.util.json.JsonUtil.scalarAsJson;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.zip.GZIPOutputStream;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_16BE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class JsonUtilTest {

    @Test
    void booleanTrue() {
        JsonNode node = scalarAsJson("true");
        assertTrue(node.isBoolean());
        assertTrue(node.booleanValue());
    }

    @Test
    void booleanFalse() {
        JsonNode node = scalarAsJson("false");
        assertTrue(node.isBoolean());
        assertFalse(node.booleanValue());
    }

    @Test
    void integer() {
        JsonNode node = scalarAsJson("42");
        assertTrue(node.isInt());
        assertEquals(42, node.intValue());
    }

    @Test
    void parseLong() {
        JsonNode node = scalarAsJson("12345678901233333");
        assertTrue(node.isLong() );
        assertEquals(12345678901233333L, node.longValue());
    }

    @Test
    void parseDecimal() {
        JsonNode node = scalarAsJson("3.14");
        assertTrue(node.isBigDecimal());
        assertEquals(0, node.decimalValue().compareTo(new java.math.BigDecimal("3.14")));
    }

    @Test
    void scientific() {
        JsonNode node = scalarAsJson("3e4");
        assertTrue(node.isBigDecimal());
        assertEquals(0, node.decimalValue().compareTo(new java.math.BigDecimal("3e4")));
    }

    @Test
    void text() {
        JsonNode node = scalarAsJson("foo");
        assertTrue(node.isTextual());
        assertEquals("foo", node.textValue());
    }

    @Test
    void explicitNull() {
        JsonNode node = scalarAsJson("null");
        assertTrue(node.isNull());
    }

    @Test
    void emptyString() {
        JsonNode node = scalarAsJson("");
        assertTrue(node.isTextual());
        assertEquals("", node.textValue());
    }

    /**
     * ~ becomes ~0, then / becomes ~1, as defined by RFC 6901.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "foo|foo",
            "a/b|a~1b",
            "a~b|a~0b",
            "a~/b|a~0~1b",
            "a~1b|a~01b",
            "~01|~001",
            "/|~1",
            "''|''"})
    void escapeJsonPointerSegment(String segment, String escaped) {
        assertEquals(escaped, JsonUtil.escapeJsonPointerSegment(segment));
    }

    @Nested
    class ReadSingleValue {

        @Test
        void aValueIsRead() throws Exception {
            assertEquals(9.99, JsonUtil.readSingleValue(" {\"price\": 9.99} \n").get("price").asDouble());
        }

        @ParameterizedTest
        @ValueSource(strings = {"", " \n "})
        void noValueIsAMissingNode(String json) throws Exception {
            assertTrue(JsonUtil.readSingleValue(json).isMissingNode());
        }

        @Test
        void aSecondValueIsInputAfterTheValue() {
            final var e = assertThrows(InvalidJsonException.class,
                    () -> JsonUtil.readSingleValue("{\"price\":9.99} {\"price\":12}"));
            assertEquals("Invalid JSON: input after the JSON value at line 1, column 16", e.getMessage());
        }

        @Test
        void garbageIsInputAfterTheValue() {
            final var e = assertThrows(InvalidJsonException.class,
                    () -> JsonUtil.readSingleValue("{\"price\":9.99}]]] garbage"));
            assertTrue(e.getMessage().startsWith("Invalid JSON: input after the JSON value at line 1, column "), e.getMessage());
        }

        @Test
        void theLineIsCounted() {
            final var e = assertThrows(InvalidJsonException.class,
                    () -> JsonUtil.readSingleValue("{\n  \"a\": 1\n} 2"));
            assertEquals("Invalid JSON: input after the JSON value at line 3, column 3", e.getMessage());
        }

        @Test
        void aSyntaxErrorKeepsJacksonsExplanationAndAddsThePosition() {
            final var e = assertThrows(InvalidJsonException.class, () -> JsonUtil.readSingleValue("{a:1}"));
            assertTrue(e.getMessage().matches("Invalid JSON: Unexpected character \\('a'.* at line 1, column \\d+"), e.getMessage());
        }

        @ParameterizedTest
        @ValueSource(strings = {"{\"price\":9.99} {\"price\":12}", "{a:1}", "{\"a\":1,}", "{"})
        void theMessageNamesNoJacksonInternals(String json) {
            final var message = assertThrows(InvalidJsonException.class, () -> JsonUtil.readSingleValue(json)).getMessage();
            assertFalse(message.contains("Jackson") || message.contains("JsonNode") || message.contains("Source")
                        || message.contains("FAIL_ON_TRAILING_TOKENS"), message);
        }
    }

    @Nested
    class GetJsonText {

        private static final String JSON = "{\"name\":\"lösche\"}";

        /**
         * JSON defines no charset parameter (RFC 8259, section 11).
         */
        @Test
        void charsetParameterIsIgnored() throws Exception {
            final var message = Request.post("/").contentType("application/json; charset=ISO-8859-1").body(JSON).build();
            assertEquals(JSON, JsonUtil.getJsonText(message));
        }

        @ParameterizedTest
        @ValueSource(strings = {"UTF-8", "UTF-16BE", "UTF-16LE", "UTF-32BE", "UTF-32LE"})
        void encodingIsDetectedFromTheContent(String encoding) throws Exception {
            final var message = Request.post("/").contentType("application/json")
                    .body(JSON.getBytes(Charset.forName(encoding))).build();
            assertEquals(JSON, JsonUtil.getJsonText(message));
        }

        @Test
        void byteOrderMarkIsSkipped() throws Exception {
            final var bom = new byte[]{(byte) 0xFE, (byte) 0xFF};
            final var content = JSON.getBytes(UTF_16BE);
            final var body = new byte[bom.length + content.length];
            System.arraycopy(bom, 0, body, 0, bom.length);
            System.arraycopy(content, 0, body, bom.length, content.length);
            final var message = Request.post("/").contentType("application/json").body(body).build();
            assertEquals(JSON, JsonUtil.getJsonText(message));
        }

        /**
         * 0xFF never occurs in UTF-8. Replacing it with U+FFFD would validate other text than the bytes
         * that are forwarded.
         */
        @Test
        void malformedUtf8IsRejected() throws Exception {
            final var message = Request.post("/").contentType("application/json")
                    .body("{\"name\":\"l\u00FFsche\"}".getBytes(ISO_8859_1)).build();
            assertThrows(InvalidJsonException.class, () -> JsonUtil.getJsonText(message));
        }

        @Test
        void unpairedSurrogateIsRejected() throws Exception {
            final var message = Request.post("/").contentType("application/json")
                    .body(new byte[]{0, '"', (byte) 0xD8, 0, 0, '"'}).build();
            assertThrows(InvalidJsonException.class, () -> JsonUtil.getJsonText(message));
        }
    }

    @Nested
    class ReadJson {

        @Test
        void readsTheBody() throws Exception {
            assertEquals(7, JsonUtil.readJson(message("{\"id\":7}")).get("id").intValue());
        }

        @Test
        void emptyBodyIsMissing() throws Exception {
            assertTrue(JsonUtil.readJson(message("")).isMissingNode());
        }

        @ParameterizedTest
        @ValueSource(strings = {"{", "{\"id\":7} {\"id\":8}"})
        void anythingButOneValueIsRejected(String json) throws Exception {
            final var message = message(json);
            assertThrows(InvalidJsonException.class, () -> JsonUtil.readJson(message));
        }

        @ParameterizedTest
        @ValueSource(strings = {"UTF-8", "UTF-16BE", "UTF-16LE", "UTF-32BE", "UTF-32LE"})
        void encodingIsDetectedFromTheContent(String encoding) throws Exception {
            final var message = message("{\"name\":\"lösche\"}".getBytes(Charset.forName(encoding)));
            assertEquals("lösche", JsonUtil.readJson(message).get("name").textValue());
        }

        @ParameterizedTest
        @ValueSource(strings = {"0.1234567890123456789", "100.0", "2.50"})
        void decimalsAreKeptAsSent(String number) throws Exception {
            assertEquals("[%s]".formatted(number), JsonUtil.readJson(message("[%s]".formatted(number))).toString());
        }

        @ParameterizedTest
        @ValueSource(strings = {"1e-2147483648", "1e99999999999"})
        void exponentOutOfRangeIsRejected(String number) throws Exception {
            final var message = message("{\"n\":%s}".formatted(number));
            final var e = assertThrows(InvalidJsonException.class, () -> JsonUtil.readJson(message));
            assertTrue(e.getMessage().startsWith("Invalid JSON: number out of range at line 1, column "), e.getMessage());
        }

        @Test
        void malformedUtf8IsRejected() throws Exception {
            final var message = message("{\"name\":\"l\u00FFsche\"}".getBytes(ISO_8859_1));
            assertThrows(InvalidJsonException.class, () -> JsonUtil.readJson(message));
        }

        @Test
        void malformedUtf32IsRejected() throws Exception {
            // The second character is above U+10FFFF
            final var message = message(new byte[]{0, 0, 0, '"', 0x7F, 0, 0, 0, 0, 0, 0, '"'});
            assertThrows(InvalidJsonException.class, () -> JsonUtil.readJson(message));
        }

        @Test
        void compressedBodyIsDecoded() throws Exception {
            final var message = message(gzip("{\"id\":7}"));
            message.getHeader().add(CONTENT_ENCODING, "gzip");
            assertEquals(7, JsonUtil.readJson(message).get("id").intValue());
        }

        private static byte[] gzip(String content) throws IOException {
            final var out = new ByteArrayOutputStream();
            try (final var gzip = new GZIPOutputStream(out)) {
                gzip.write(content.getBytes(UTF_8));
            }
            return out.toByteArray();
        }

        private static Request message(byte[] body) throws Exception {
            return Request.post("/").contentType("application/json").body(body).build();
        }

        private static Request message(String json) throws Exception {
            return Request.post("/").contentType("application/json").body(json).build();
        }
    }
}
