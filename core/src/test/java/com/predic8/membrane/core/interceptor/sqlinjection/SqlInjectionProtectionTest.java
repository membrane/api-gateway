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

package com.predic8.membrane.core.interceptor.sqlinjection;

import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.sqlinjection.SqlInjectionProtection.Detection;
import com.predic8.membrane.core.util.URIFactory;
import com.predic8.membrane.core.router.JsonLimits;
import com.predic8.membrane.core.util.json.JsonReadLimits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.Charset;
import java.util.Optional;

import static com.predic8.membrane.core.http.MimeType.*;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Request.post;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the detection engine directly, without the interceptor, router or blocking concerns.
 */
class SqlInjectionProtectionTest {

    private static SqlInjectionProtection protection(boolean inspectHeaders) {
        return new SqlInjectionProtection(SqlInjectionRuleSet.loadCrsRules(1), inspectHeaders, new URIFactory());
    }

    private static final SqlInjectionProtection PROTECTION = protection(false);

    @Test
    void detectsInQueryParameter() throws Exception {
        Optional<Detection> hit = PROTECTION.scan(
                get("/search?q=%27%20UNION%20SELECT%20pw%20FROM%20users").build());
        assertTrue(hit.isPresent());
        assertEquals("query", hit.get().location());
    }

    @Test
    void detectsInPath() throws Exception {
        Optional<Detection> hit = PROTECTION.scan(get("/users/%27%20OR%20sleep(5)").build());
        assertTrue(hit.isPresent());
        assertEquals("path", hit.get().location());
    }

    @AfterEach
    void resetJsonLimits() {
        JsonReadLimits.reset();
    }

    @Test
    void escapedJsonValueIsDecoded() throws Exception {
        assertTrue(PROTECTION.scan(post("/api").contentType(APPLICATION_JSON).body("{\"q\":{\"v\":\"\\u0055\\u004e\\u0049\\u004f\\u004e\\u0020\\u0053\\u0045\\u004c\\u0045\\u0043\\u0054\\u0020\\u0070\\u0077\\u0020\\u0046\\u0052\\u004f\\u004d\\u0020\\u0075\\u0073\\u0065\\u0072\\u0073\"}}").build()).isPresent());
    }

    /**
     * A JSON body over the read limits is not scanned as text: the text still holds the JSON escapes.
     */
    @Test
    void jsonBodyOverReadLimitsCannotBeInspected() {
        maxDepth(1);
        assertThrows(SqlInjectionProtection.UninspectableBodyException.class, () -> PROTECTION.scan(
                post("/api").contentType(APPLICATION_JSON).body("{\"q\":{\"v\":\"\\u0055\\u004e\\u0049\\u004f\\u004e\\u0020\\u0053\\u0045\\u004c\\u0045\\u0043\\u0054\\u0020\\u0070\\u0077\\u0020\\u0046\\u0052\\u004f\\u004d\\u0020\\u0075\\u0073\\u0065\\u0072\\u0073\"}}").build()));
    }

    @Test
    void malformedJsonIsScannedAsText() throws Exception {
        Optional<Detection> hit = PROTECTION.scan(post("/api").contentType(APPLICATION_JSON)
                .body("{\"q\": information_schema.tables").build());
        assertTrue(hit.isPresent());
        assertEquals("body", hit.get().location());
    }

    private static void maxDepth(int depth) {
        final var limits = new JsonLimits();
        limits.setMaxDepth(depth);
        JsonReadLimits.apply(limits);
    }

    @Test
    void detectsInJsonValue() throws Exception {
        Optional<Detection> hit = PROTECTION.scan(post("/api").contentType(APPLICATION_JSON)
                .body("{\"q\":\"information_schema.tables\"}").build());
        assertTrue(hit.isPresent());
        assertEquals("json value", hit.get().location());
    }

    /**
     * Recipients disagree on which value of a repeated key counts: some keep the first, some the last.
     * Every value is scanned.
     */
    @Test
    void everyValueOfARepeatedKeyIsScanned() throws Exception {
        Optional<Detection> hit = PROTECTION.scan(post("/api").contentType(APPLICATION_JSON)
                .body("{\"q\":\"information_schema.tables\",\"q\":\"garden\"}").build());
        assertTrue(hit.isPresent());
        assertEquals("json value", hit.get().location());
    }

    @Test
    void everyValueOfARepeatedNestedKeyIsScanned() throws Exception {
        Optional<Detection> hit = PROTECTION.scan(post("/api").contentType(APPLICATION_JSON)
                .body("{\"filter\":[{\"q\":\"information_schema.tables\",\"q\":\"garden\"}]}").build());
        assertTrue(hit.isPresent());
        assertEquals("json value", hit.get().location());
    }

    /**
     * A recipient reading a stream of JSON values, e.g. JSON Lines, reads the ones after the first, too.
     */
    @Test
    void everyTopLevelValueIsScanned() throws Exception {
        Optional<Detection> hit = PROTECTION.scan(post("/api").contentType(APPLICATION_JSON)
                .body("{\"q\":\"garden\"}\n{\"q\":\"information_schema.tables\"}").build());
        assertTrue(hit.isPresent());
        assertEquals("json value", hit.get().location());
    }

    private static final String JSON_INJECTION = "{\"q\":\"information_schema.tables\"}";

    /**
     * JSON has no charset parameter (RFC 8259, section 11): compliant parsers ignore it and read the bytes.
     */
    @Test
    void jsonIsReadFromTheBytesWhateverCharsetIsDeclared() throws Exception {
        Optional<Detection> hit = PROTECTION.scan(post("/api").contentType(APPLICATION_JSON + "; charset=IBM037")
                .body(JSON_INJECTION.getBytes(UTF_8)).build());
        assertTrue(hit.isPresent());
        assertEquals("json value", hit.get().location());
    }

    /**
     * The encoding of JSON is detected from its first bytes, as parsers following RFC 4627 do.
     */
    @ParameterizedTest
    @ValueSource(strings = {"UTF-16BE", "UTF-16LE", "UTF-32BE"})
    void jsonEncodingIsDetectedFromTheContent(String encoding) throws Exception {
        Optional<Detection> hit = PROTECTION.scan(post("/api").contentType(APPLICATION_JSON)
                .body(JSON_INJECTION.getBytes(Charset.forName(encoding))).build());
        assertTrue(hit.isPresent());
        assertEquals("json value", hit.get().location());
    }

    /**
     * Bytes that are not UTF-8, UTF-16 or UTF-32 are decoded with the declared charset and parsed again,
     * so JSON escapes in the values are resolved as the recipient resolves them.
     */
    @Test
    void jsonInDeclaredLegacyCharsetIsParsedWithEscapesResolved() throws Exception {
        final var hit = PROTECTION.scan(post("/api").contentType(APPLICATION_JSON + "; charset=ISO-8859-1")
                .body("{\"name\":\"caf\u00e9\",\"q\":\"information\\u005fschema.tables\"}".getBytes(ISO_8859_1)).build());
        assertTrue(hit.isPresent());
        assertEquals("json value", hit.get().location());
    }

    @Test
    void repeatedKeyWithBenignValuesPasses() throws Exception {
        assertTrue(PROTECTION.scan(post("/api").contentType(APPLICATION_JSON)
                .body("{\"q\":\"garden\",\"q\":\"furniture\"}").build()).isEmpty());
    }

    @Test
    void detectsInFormBody() throws Exception {
        Optional<Detection> hit = PROTECTION.scan(post("/login").contentType(APPLICATION_X_WWW_FORM_URLENCODED)
                .body("user=admin&pw=sleep(5)").build());
        assertTrue(hit.isPresent());
        assertEquals("form", hit.get().location());
    }

    /**
     * A raw line break in a value must not hide the parameter from the scan: the backend's form parser reads it.
     */
    @Test
    void detectsInFormValueWithLineBreak() throws Exception {
        final var hit = PROTECTION.scan(post("/login").contentType(APPLICATION_X_WWW_FORM_URLENCODED)
                .body("user=admin&pw=sleep(5)\n").build());
        assertTrue(hit.isPresent());
        assertEquals("form", hit.get().location());
    }

    @Test
    void detectsInRawTextBody() throws Exception {
        Optional<Detection> hit = PROTECTION.scan(post("/q").contentType(TEXT_PLAIN)
                .body("give me everything from information_schema.tables").build());
        assertTrue(hit.isPresent());
        assertEquals("body", hit.get().location());
    }

    @Test
    void detectsInResponseBody() throws Exception {
        Optional<Detection> hit = PROTECTION.scan(Response.ok().contentType(APPLICATION_JSON)
                .body("{\"error\":\"near information_schema.tables: syntax error\"}").build());
        assertTrue(hit.isPresent());
    }

    @Test
    void passesBenignRequest() throws Exception {
        assertTrue(PROTECTION.scan(get("/search?q=garden+furniture&page=2").build()).isEmpty());
        assertTrue(PROTECTION.scan(post("/api").contentType(APPLICATION_JSON)
                .body("{\"name\":\"Alice\",\"city\":\"Berlin\"}").build()).isEmpty());
    }

    @Test
    void headersInspectedOnlyWhenEnabled() throws Exception {
        Request req = get("/").header("X-Filter", "id=1 union select pw from users").build();
        assertTrue(protection(false).scan(req).isEmpty(), "headers off -> clean");
        Optional<Detection> hit = protection(true).scan(req);
        assertTrue(hit.isPresent(), "headers on -> detected");
        assertTrue(hit.get().location().startsWith("header"));
    }
}
