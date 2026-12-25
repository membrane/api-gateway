/* Copyright 2024 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.grease.strategies;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.predic8.membrane.core.http.Body;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.Request;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;

import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.interceptor.grease.GreaseInterceptor.X_GREASE;
import static java.time.Duration.ofSeconds;
import static org.junit.jupiter.api.Assertions.*;

public class JsonGreaseTest {

    private static final ObjectMapper objectMapper = new ObjectMapper();

    final JsonGrease jsonGrease = new JsonGrease();
    final String jsonString = """
            {"name":"John","age":30,"city":"New York","country":{"name":"USA","population":31415}}""";
    final Message msg = new Request();

    @Test
    void testJsonGrease() throws Exception {
        ObjectNode originalObject = (ObjectNode) objectMapper.readTree(jsonString);
        ObjectNode copyObject = originalObject.deepCopy();
        assertEquals(copyObject.toString(), originalObject.toString());
        JsonGrease.processJson(originalObject, JsonGrease::shuffleNodeFields);
        assertNotEquals(copyObject.toString(), originalObject.toString());
    }

    @Test
    void testNoGrease() {
        jsonGrease.setAdditionalProperties(false);
        jsonGrease.setShuffleFields(false);
        msg.setBody(new Body(getJsonBytes()));
        msg.getHeader().setContentType(APPLICATION_JSON);
        assertEquals(jsonString, jsonGrease.apply(msg).getBody().toString());
    }

    @Test
    void testAdditionalFields() {
        jsonGrease.setAdditionalProperties(true);
        jsonGrease.setShuffleFields(false);
        msg.setBody(new Body(getJsonBytes()));
        msg.getHeader().setContentType(APPLICATION_JSON);
        assertTrue(jsonGrease.apply(msg).getBody().toString().contains("\"grease\":\"Field added by Membrane's Grease plugin\""));
    }


    @Test
    void testShuffle() {
        jsonGrease.setShuffleFields(true);
        jsonGrease.setAdditionalProperties(false);
        msg.setBody(new Body(getJsonBytes()));
        msg.getHeader().setContentType(APPLICATION_JSON);
        assertNotEquals(jsonString, jsonGrease.apply(msg).getBody().toString());
    }

    @Test
    void testBoth() {
        jsonGrease.setAdditionalProperties(true);
        jsonGrease.setShuffleFields(true);
        msg.setBody(new Body(getJsonBytes()));
        msg.getHeader().setContentType(APPLICATION_JSON);
        Message applied = jsonGrease.apply(msg);
        assertNotEquals(jsonString, applied.getBodyAsStringDecoded());
        assertTrue(applied.toString().contains("\"grease\":\"Field added by Membrane's Grease plugin\""));
    }

    @Test
    void testFieldsValuesAfterProcessing() throws Exception {
        jsonGrease.setAdditionalProperties(true);
        jsonGrease.setShuffleFields(true);
        msg.setBody(new Body(getJsonBytes()));
        msg.getHeader().setContentType(APPLICATION_JSON);
        Message applied = jsonGrease.apply(msg);
        ObjectNode json = (ObjectNode) objectMapper.readTree(applied.getBodyAsStringDecoded());
        assertEquals("New York", json.get("city").asText());
        assertEquals(31415, json.get("country").get("population").asInt());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "{\"id\":7}",
            "{\"address\":{}}",
            "{\"items\":[{}]}"
    })
    void shuffleKeepsObjectsWithFewerThanTwoFields(String json) throws Exception {
        final var node = (ObjectNode) objectMapper.readTree(json);
        assertTimeoutPreemptively(ofSeconds(2), () -> JsonGrease.processJson(node, JsonGrease::shuffleNodeFields));
        assertEquals(json, node.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "[]",
            "[1, [2]]",
            "42",
            "\"Mango\"",
            "null",
            "",
            "{ invalid",
            "{\"id\":7} {\"id\":8}"
    })
    void leavesJsonWithoutObjectsUnchanged(String body) {
        assertUnchanged(body);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "[{\"id\":7}]",
            "[[{\"id\":7}]]",
            "{\"rows\":[[{\"id\":7}]]}"
    })
    void greasesObjectsInArrays(String body) {
        jsonGrease.setShuffleFields(false);
        msg.setBody(new Body(body.getBytes(StandardCharsets.UTF_8)));
        msg.getHeader().setContentType(APPLICATION_JSON);
        final var result = jsonGrease.apply(msg);
        assertTrue(result.getBodyAsStringDecoded().contains("{\"id\":7,\"grease\":"));
        assertEquals("Added random JSON fields", result.getHeader().getFirstValue(X_GREASE));
    }

    @Test
    void noHeaderWhenShuffleHasNothingToChange() {
        jsonGrease.setAdditionalProperties(false);
        assertUnchanged("{ \"id\": 7 }");
    }

    @Test
    void noHeaderWhenNothingIsEnabled() {
        jsonGrease.setAdditionalProperties(false);
        jsonGrease.setShuffleFields(false);
        assertUnchanged("{ \"id\": 7, \"name\": \"Mango\" }");
    }

    @Test
    void headerWhenObjectIsChanged() {
        msg.setBody(new Body(getJsonBytes()));
        msg.getHeader().setContentType(APPLICATION_JSON);
        assertEquals("JSON fields shuffled, Added random JSON fields", jsonGrease.apply(msg).getHeader().getFirstValue(X_GREASE));
    }

    @Test
    void leavesNumberWithExponentOutOfRangeUnchanged() {
        assertUnchanged("{\"id\":7,\"n\":1e-2147483648}");
    }

    @Test
    void keepsDecimalsAsSent() {
        jsonGrease.setShuffleFields(false);
        final var result = grease("""
                [{"price":0.1234567890123456789,"x":100.0,"y":2.50}]""", APPLICATION_JSON);
        assertTrue(result.getBodyAsStringDecoded().startsWith("""
                [{"price":0.1234567890123456789,"x":100.0,"y":2.50,"""));
    }

    @Test
    void keepsExistingGreaseField() {
        jsonGrease.setShuffleFields(false);
        final var result = grease("""
                {"rows":[[{"grease":7,"id":1}]],"id":2}""", APPLICATION_JSON);
        assertEquals("""
                {"rows":[[{"grease":7,"id":1}]],"id":2,"grease":"Field added by Membrane's Grease plugin"}""",
                result.getBodyAsStringDecoded());
    }

    @Test
    void charsetMatchesTheRewrittenBody() {
        final var result = grease("""
                {"name":"l\\u00f6sche"}""", "application/hal+json; profile=\"https://example.com/profiles/a-long-profile-name\"; charset=ISO-8859-1");
        assertTrue(result.getBodyAsStringDecoded().contains("lösche"));
        final var contentType = result.getHeader().getContentType();
        assertTrue(contentType.startsWith("application/hal+json;"));
        assertTrue(contentType.contains("profile=\"https://example.com/profiles/a-long-profile-name\""));
        assertFalse(contentType.contains("\n"));
    }

    @Test
    void contentTypeWithoutCharsetIsKept() {
        assertEquals(APPLICATION_JSON, grease("{\"id\":7}", APPLICATION_JSON).getHeader().getContentType());
    }

    @Test
    void charsetOfUnchangedBodyIsKept() {
        final var contentType = "application/json;charset=ISO-8859-1";
        assertEquals(contentType, grease("[]", contentType).getHeader().getContentType());
    }

    private Message grease(String body, String contentType) {
        msg.setBody(new Body(body.getBytes(StandardCharsets.UTF_8)));
        msg.getHeader().setContentType(contentType);
        return jsonGrease.apply(msg);
    }

    private void assertUnchanged(String body) {
        msg.setBody(new Body(body.getBytes(StandardCharsets.UTF_8)));
        msg.getHeader().setContentType(APPLICATION_JSON);
        final var result = jsonGrease.apply(msg);
        assertEquals(body, result.getBodyAsStringDecoded());
        assertNull(result.getHeader().getFirstValue(X_GREASE));
    }

    private byte @NotNull [] getJsonBytes() {
        return jsonString.getBytes(StandardCharsets.UTF_8);
    }
}
