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

package com.predic8.membrane.core.openapi.validators.parameters;

import com.predic8.membrane.core.openapi.validators.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import static com.predic8.membrane.core.openapi.model.Request.get;
import static org.junit.jupiter.api.Assertions.*;

class SimpleStyleParameterParserTest extends AbstractValidatorTest {

    @Override
    protected String getOpenAPIFileName() {
        return "/openapi/specs/oas31/parameters/simple-style.yaml";
    }

    /**
     * A value that is no list of name/value pairs may still match another type of the schema.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/object-or-string/hello", "/object-or-string/R,1"})
    void objectOrStringInPath(String path) {
        final var errors = validator.validate(get().path(path));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"hello", "R=1"})
    void objectOrStringInHeader(String value) {
        final var request = get().path("/object-or-string/R,1");
        request.getHeaders().put("X-Color", value);
        final var errors = validator.validate(request);
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/object-or-string/toolong", "/object/hello"})
    void notAnObjectNorAValidString(String path) {
        assertEquals(1, validator.validate(get().path(path)).size());
    }

    /**
     * A list of name/value pairs that is no valid object may still be a valid string.
     */
    @Test
    void invalidObjectButValidStringInPath() {
        final var errors = validator.validate(get().path("/object-or-string/R,x"));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    /**
     * A value that is no valid array may still match another type of the schema.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/array-or-string/hello", "/array-or-string/1,2,3"})
    void arrayOrStringInPath(String path) {
        final var errors = validator.validate(get().path(path));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"hello", "1,2,3"})
    void arrayOrStringInHeader(String value) {
        final var request = get().path("/array-or-string/1");
        request.getHeaders().put("X-Ids", value);
        final var errors = validator.validate(request);
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void notAnArrayNorAValidString() {
        assertFalse(validator.validate(get().path("/array-or-string/hello,1")).isEmpty());
    }

    /**
     * A matching patternProperties schema applies instead of additionalProperties, and together with a declared property.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/pattern-object/R,1", "/pattern-object/G,1", "/pattern-object/R,1,G,2,other,1"})
    void patternPropertyInPath(String path) {
        final var errors = validator.validate(get().path(path));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"R=1", "G=1", "R=1,G=2,other=1"})
    void patternPropertyInHeader(String value) {
        final var request = get().path("/pattern-object/R,1");
        request.getHeaders().put("X-Color", value);
        final var errors = validator.validate(request);
        assertTrue(errors.isEmpty(), errors.toString());
    }

    /**
     * Unlike in a path, whitespace around the names and values of a header is optional whitespace (RFC 9110 §5.6.1).
     */
    @Test
    void whitespaceAroundHeaderTokensIsIgnored() {
        final var request = get().path("/pattern-object/R,1");
        request.getHeaders().put("X-Color", " R = 1 , G = 2 ");
        final var errors = validator.validate(request);
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/pattern-object/R,a", "/pattern-object/G,a"})
    void patternPropertyRejectsNonInteger(String path) {
        assertEquals(1, validator.validate(get().path(path)).size());
    }

    /**
     * Several matching patternProperties schemas with no common type name: a token that one of them requires
     * as a number or null is converted, whatever the order of the patterns.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/overlapping-pattern/R,1", "/overlapping-pattern/N,null"})
    void overlappingPatternPropertiesConvertToken(String path) {
        final var errors = validator.validate(get().path(path));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void overlappingPatternPropertiesRejectNonInteger() {
        assertEquals(1, validator.validate(get().path("/overlapping-pattern/R,a")).size());
    }

    /**
     * A property given twice is rejected rather than validating only its last value. In a path, the names are
     * compared after decoding.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/object/R,x,R,1", "/object/R,1,R,1", "/object/R,x,%52,1"})
    void duplicatePropertyInPath(String path) {
        final var errors = validator.validate(get().path(path));
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.getFirst().getMessage().contains("more than once"), errors.toString());
    }

    /**
     * A value that names a property twice is no object, but may still be a valid string.
     */
    @Test
    void duplicatePropertyFallsBackToString() {
        assertEquals(1, validator.validate(get().path("/object-or-string/R,1,R,1")).size()); // maxLength: 5
        assertTrue(validator.validate(get().path("/object-or-string/R,R")).isEmpty());
    }

    @Test
    void duplicatePropertyInHeader() {
        final var request = get().path("/pattern-object/R,1");
        request.getHeaders().put("X-Color", "R=x, R=1");
        assertEquals(1, validator.validate(request).size());
    }

    /**
     * An item whose schema allows a string and a number is valid if it is valid as either: <code>12</code> is too long
     * as a string (maxLength: 1), but valid as an integer.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/short-items/12", "/short-items/a,12", "/short-items/1,a"})
    void itemValidAsAnyDeclaredType(String path) {
        final var errors = validator.validate(get().path(path));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    /**
     * An item that is valid as no type reports the errors of the string.
     */
    @Test
    void itemValidAsNoDeclaredType() {
        final var errors = validator.validate(get().path("/short-items/ab"));
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.getFirst().getMessage().contains("MaxLength"), errors.toString());
    }

    @Test
    void propertyValidAsAnyDeclaredTypeInPath() {
        final var errors = validator.validate(get().path("/short-values/a,12,b,x"));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void propertyValidAsAnyDeclaredTypeInHeader() {
        final var request = get().path("/short-values/a,1");
        request.getHeaders().put("X-Values", "a=12,b=x");
        final var errors = validator.validate(request);
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void propertyValidAsNoDeclaredType() {
        assertEquals(1, validator.validate(get().path("/short-values/a,xy")).size());
    }

    /**
     * A property with a declared and a pattern schema is valid if it is valid as the same type under both.
     */
    @Test
    void propertyWithSeveralSchemasValidAsAnyDeclaredType() {
        final var errors = validator.validate(get().path("/short-values/c,12"));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void propertyWithSeveralSchemasValidAsNoDeclaredType() {
        assertFalse(validator.validate(get().path("/short-values/c,ab")).isEmpty());
    }
}
