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

package com.predic8.membrane.core.openapi.validators;

import com.predic8.membrane.core.openapi.OpenAPIParsingException;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.*;
import jakarta.mail.internet.ParseException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;

import static com.predic8.membrane.core.http.MimeType.APPLICATION_X_WWW_FORM_URLENCODED;
import static com.predic8.membrane.core.openapi.model.Request.post;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Validation of {@code application/x-www-form-urlencoded} request bodies (specs/x-www-form-urlencoded/form.yml):
 * scalar fields (incl. {@code format}), a stringified-JSON object field, and array fields via repeated keys.
 */
public class FormUrlEncodedValidatorTest extends AbstractValidatorTest {

    private static final String VALID_UUID = "550e8400-e29b-41d4-a716-446655440000";

    @Override
    protected String getOpenAPIFileName() {
        return "/openapi/specs/x-www-form-urlencoded/form.yml";
    }

    @Test
    void validFormPasses() throws ParseException {
        String body = "id=%s&count=3&address=%s&tags=red&tags=green&counts=1&counts=2".formatted(VALID_UUID, enc("""
                {"city":"Berlin","country":"DEU"}"""));

        var errors = validateForm(body);

        assertTrue(errors.isEmpty(), () -> "Expected no errors but got: " + errors);
    }

    @Test
    void invalidUuidScalarIsReported() throws ParseException {
        var errors = validateForm("id=not-a-uuid");

        assertEquals(1, errors.size(), () -> "Errors: " + errors);
        assertTrue(errors.get(0).getMessage().toLowerCase().contains("uuid"),
                "Expected a uuid format error but got: " + errors.get(0).getMessage());
    }

    @Test
    void nonIntegerScalarIsReported() throws ParseException {
        var errors = validateForm("id=%s&count=abc".formatted(VALID_UUID));
        assertEquals(1, errors.size(), () -> "Errors: " + errors);
    }

    @Test
    void invalidFieldInStringifiedJsonObjectIsReported() throws ParseException {
        // address.country has minLength 3; "DE" violates it.
        var errors = validateForm("id=" + VALID_UUID + "&address=" + enc("""
                {"city":"Berlin","country":"DE"}"""));

        assertEquals(1, errors.size(), () -> "Errors: " + errors);
        assertTrue(errors.get(0).getMessage().toLowerCase().contains("minlength"),
                "Expected a minLength error but got: " + errors.get(0).getMessage());
    }

    @Test
    void invalidArrayItemIsReported() throws ParseException {
        // counts is an integer array; the second value is not an integer.
        var errors = validateForm("id=%s&counts=1&counts=two".formatted(VALID_UUID));

        assertEquals(1, errors.size(), () -> "Errors: " + errors);
    }

    @Test
    void minLengthOnTopLevelStringViaRefIsReported() throws ParseException {
        // The request body schema is a $ref; 'code' is a top-level string with minLength 5.
        var errors = validateForm("id=" + VALID_UUID + "&code=abc");

        assertEquals(1, errors.size(), () -> "Errors: " + errors);
        assertTrue(errors.get(0).getMessage().toLowerCase().contains("minlength"),
                "Expected a minLength error but got: " + errors.get(0).getMessage());
    }

    @Test
    void missingRequiredFieldIsReported() throws ParseException {
        var errors = validateForm("count=3");

        assertEquals(1, errors.size(), () -> "Errors: " + errors);
        assertTrue(errors.get(0).getMessage().toLowerCase().contains("id"),
                "Expected a missing 'id' error but got: " + errors.get(0).getMessage());
    }

    // -----------------------------------------------------------------------
    // Same validation must work for an inline top-level schema (no $ref)
    // -----------------------------------------------------------------------

    @Test
    void validInlineFormPasses() throws ParseException {
        var errors = validateInline("id=" + VALID_UUID + "&code=abcde");

        assertTrue(errors.isEmpty(), () -> "Expected no errors but got: " + errors);
    }

    @Test
    void minLengthOnTopLevelStringInlineIsReported() throws ParseException {
        var errors = validateInline("id=" + VALID_UUID + "&code=abc");

        assertEquals(1, errors.size(), () -> "Errors: " + errors);
        assertTrue(errors.get(0).getMessage().toLowerCase().contains("minlength"),
                "Expected a minLength error but got: " + errors.get(0).getMessage());
    }

    /**
     * A repeated key is converted item by item with the prefixItems schema of its position, otherwise
     * with items. See #3499.
     */
    /**
     * In OAS 3.1 the keywords next to a root {@code $ref} apply to the body as well as the referenced component.
     */
    @Nested
    class RootRefSiblings extends AbstractValidatorTest {

        @Override
        protected String getOpenAPIFileName() {
            return "/openapi/specs/x-www-form-urlencoded/ref-root.oas.yaml";
        }

        @Test
        void validSiblingAndReferencedFields() throws ParseException {
            final var errors = validateRootRef("/form-siblings", "name=Bob&token=abc");
            assertTrue(errors.isEmpty(), () -> "Expected no errors but got: " + errors);
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {
                "/form-siblings|name=Bob|'token' is missing",
                "/form-siblings|token=abc|'name' is missing",
                "/form-siblings|name=Bob&token=abcd|MaxLength of 3",
                "/form-siblings-closed|name=Bob&other=x|unexpected property 'other'"})
        void rejected(String path, String body, String message) throws ParseException {
            final var errors = validateRootRef(path, body);
            assertEquals(1, errors.size(), errors::toString);
            assertTrue(errors.getFirst().getMessage().contains(message), errors::toString);
        }

        private ValidationErrors validateRootRef(String path, String body) throws ParseException {
            return validator.validate(post().path(path)
                    .mediaType(APPLICATION_X_WWW_FORM_URLENCODED)
                    .body(body));
        }
    }

    @Nested
    class PrefixItems extends AbstractValidatorTest {

        @Override
        protected String getOpenAPIFileName() {
            return "/openapi/specs/oas31/prefix-items.yaml";
        }

        @ParameterizedTest
        @CsvSource({
                "closed=1&closed=a",
                "closed=1",
                "open=1&open=a&open=true"})
        void accepted(String body) throws ParseException {
            final var errors = validatePrefixItems(body);
            assertTrue(errors.isEmpty(), () -> "Expected no errors but got: " + errors);
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {
                "closed=a&closed=1|/closed/0",
                "closed=1&closed=a&closed=2|/closed/2",
                "open=a|/open/0"})
        void rejected(String body, String pointer) throws ParseException {
            final var errors = validatePrefixItems(body);
            assertEquals(List.of(pointer), errors.stream().map(e -> e.getContext().getJSONpointer()).toList(), errors::toString);
        }

        private ValidationErrors validatePrefixItems(String body) throws ParseException {
            return validator.validate(post().path("/form")
                    .mediaType(APPLICATION_X_WWW_FORM_URLENCODED)
                    .body(body));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "x-count=3,0",
            "x-count=abc,1",
            "other=3,1",
            "prefix-x-count=3,0",
            "x-count=3&other=3,1"
    })
    void patternPropertiesWithClosedSchema(String body, int expectedErrors) {
        var schema = new ObjectSchema().additionalProperties(false);
        schema.addPatternProperty("x-", new IntegerSchema());
        var errors = new FormUrlEncodedValidator(new OpenAPI()).validate(
                new ValidationContext(), new MediaType().schema(schema), body);
        assertEquals(expectedErrors, errors.size(), errors::toString);
    }

    @Test
    void allMatchingPatternsAndDeclaredPropertiesAreValidated() {
        var schema = new ObjectSchema().additionalProperties(false);
        schema.addProperty("x-name", new StringSchema().minLength(5));
        schema.addPatternProperty("^x-", new StringSchema().minLength(4));
        schema.addPatternProperty("name$", new StringSchema().minLength(3));
        var errors = new FormUrlEncodedValidator(new OpenAPI()).validate(
                new ValidationContext(), new MediaType().schema(schema), "x-name=a");
        assertEquals(3, errors.size(), errors::toString);
        assertTrue(errors.stream().allMatch(e -> "/x-name".equals(e.getContext().getJSONpointer())));
    }

    @Test
    void declaredPropertyAndPatternMustValidateTheSameType() {
        var schema = new ObjectSchema().additionalProperties(false);
        schema.addProperty("count", new IntegerSchema());
        schema.addPatternProperty("^count$", new StringSchema());
        assertEquals(1, validateSchema(schema, "count=1").size());
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void conflictingPatternsFailRegardlessOfInsertionOrder(boolean reverse) {
        var schema = new ObjectSchema().additionalProperties(false);
        if (reverse)
            schema.addPatternProperty("count$", new StringSchema());
        schema.addPatternProperty("^count", new IntegerSchema());
        schema.addPatternProperty("count$", new StringSchema());
        assertEquals(1, validateSchema(schema, "count=1").size());
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void compatibleNumericPatternsPassRegardlessOfInsertionOrder(boolean reverse) {
        var schema = new ObjectSchema().additionalProperties(false);
        if (reverse)
            schema.addPatternProperty("count$", new NumberSchema());
        schema.addPatternProperty("^count", new IntegerSchema());
        schema.addPatternProperty("count$", new NumberSchema());
        assertTrue(validateSchema(schema, "count=1").isEmpty());
        assertFalse(validateSchema(schema, "count=1.5").isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void propertyAndPatternChooseCommonNumericType(boolean reverse) {
        var schema = new ObjectSchema();
        schema.addProperty("count", reverse ? new IntegerSchema() : new NumberSchema());
        schema.addPatternProperty("^count$", reverse ? new NumberSchema() : new IntegerSchema());
        assertTrue(validateSchema(schema, "count=42").isEmpty());
        assertFalse(validateSchema(schema, "count=42.5").isEmpty());
    }

    /**
     * Both schemas accept 1.5. Decoding it as integer would keep it as text, which [integer, number] rejects.
     */
    @ParameterizedTest
    @CsvSource({"true", "false"})
    void fractionIsDecodedAsNumberWhenAllSchemasAllowNumber(boolean reverse) {
        var stringOrNumber = new Schema<>();
        stringOrNumber.setTypes(new LinkedHashSet<>(List.of("string", "number")));
        var integerOrNumber = new Schema<>();
        integerOrNumber.setTypes(new LinkedHashSet<>(List.of("integer", "number")));
        var schema = new ObjectSchema();
        schema.addProperty("count", reverse ? integerOrNumber : stringOrNumber);
        schema.addPatternProperty("^count$", reverse ? stringOrNumber : integerOrNumber);
        assertTrue(validateSchema(schema, "count=1.5").isEmpty(), () -> validateSchema(schema, "count=1.5").toString());
        assertTrue(validateSchema(schema, "count=1").isEmpty(), () -> validateSchema(schema, "count=1").toString());
    }

    /**
     * No non-null value satisfies both schemas. The value is decoded as integer in both orders, so the error is
     * always reported against the string schema.
     */
    @ParameterizedTest
    @CsvSource({"true", "false"})
    void conflictingNullableTypesFailTheSameWayRegardlessOfOrder(boolean reverse) {
        var nullableString = new Schema<>();
        nullableString.setTypes(new LinkedHashSet<>(List.of("string", "null")));
        var nullableInteger = new Schema<>();
        nullableInteger.setTypes(new LinkedHashSet<>(List.of("integer", "null")));
        var schema = new ObjectSchema();
        schema.addProperty("count", reverse ? nullableInteger : nullableString);
        schema.addPatternProperty("^count$", reverse ? nullableString : nullableInteger);
        var errors = validateSchema(schema, "count=1");
        assertEquals(1, errors.size(), errors::toString);
        assertTrue(errors.getFirst().getMessage().contains("1"), errors::toString);
        assertFalse(errors.getFirst().getMessage().contains("\"1\""), errors::toString);
    }

    @Test
    void propertyAndPatternsChooseCommonTypeFromUnion() {
        var union = new Schema<>();
        union.setTypes(new LinkedHashSet<>(List.of("string", "number")));
        var schema = new ObjectSchema();
        schema.addProperty("count", union);
        schema.addPatternProperty("^count", new NumberSchema());
        schema.addPatternProperty("count$", new IntegerSchema().minimum(BigDecimal.TEN));
        assertTrue(validateSchema(schema, "count=42").isEmpty());
        assertFalse(validateSchema(schema, "count=1").isEmpty());
        assertFalse(validateSchema(schema, "count=abc").isEmpty());
    }

    @Test
    void arrayItemsChooseCommonNumericType() {
        var schema = new ObjectSchema();
        schema.addProperty("counts", new ArraySchema().items(new NumberSchema()));
        schema.addPatternProperty("^counts$", new ArraySchema().items(new IntegerSchema()));
        assertTrue(validateSchema(schema, "counts=42&counts=43").isEmpty());
        assertFalse(validateSchema(schema, "counts=42&counts=43.5").isEmpty());
    }

    /**
     * The effective type of [string, object] is string, so the value stays text, even though the schema declares
     * properties. Parsing 123 as JSON would give a number, which neither string nor object accepts.
     */
    @Test
    void propertiesDoNotMakeAStringFieldJson() {
        var schema = new ObjectSchema();
        schema.addProperty("v", stringOrObjectWithProperties());
        assertTrue(validateSchema(schema, "v=123").isEmpty(), () -> validateSchema(schema, "v=123").toString());
        assertTrue(validateSchema(schema, "v=true").isEmpty(), () -> validateSchema(schema, "v=true").toString());
    }

    @Test
    void propertiesDoNotMakeAStringArrayItemJson() {
        var schema = new ObjectSchema();
        schema.addProperty("v", new ArraySchema().items(stringOrObjectWithProperties()));
        assertTrue(validateSchema(schema, "v=123&v=true").isEmpty(), () -> validateSchema(schema, "v=123&v=true").toString());
    }

    /** Without a type, properties still mark the value as a JSON object. */
    @Test
    void propertiesOfUntypedSchemaDecodeJson() {
        var untyped = new Schema<>();
        untyped.addProperty("a", new IntegerSchema());
        var schema = new ObjectSchema();
        schema.addProperty("v", untyped);
        assertTrue(validateSchema(schema, "v={\"a\":1}").isEmpty());
        assertFalse(validateSchema(schema, "v={\"a\":\"x\"}").isEmpty());
    }

    private static Schema<?> stringOrObjectWithProperties() {
        var schema = new Schema<>();
        schema.setTypes(new LinkedHashSet<>(List.of("string", "object")));
        schema.addProperty("a", new IntegerSchema());
        return schema;
    }

    @Test
    void typelessPatternDoesNotHideDeclaredType() {
        var schema = new ObjectSchema().additionalProperties(false);
        schema.addPatternProperty("^count", new Schema<>().minimum(BigDecimal.TEN));
        schema.addPatternProperty("count$", new IntegerSchema());
        assertTrue(validateSchema(schema, "count=10").isEmpty());
        assertEquals(1, validateSchema(schema, "count=1").size());
    }

    @Test
    void repeatedValuesAreOneArrayForEveryMatchingSchema() {
        var schema = new ObjectSchema().additionalProperties(false);
        schema.addProperty("counts", new ArraySchema().items(new IntegerSchema()));
        schema.addPatternProperty("^counts$", new Schema<>().maxItems(1));
        assertTrue(validateSchema(schema, "counts=1").isEmpty());
        assertEquals(1, validateSchema(schema, "counts=1&counts=2").size());
    }

    @Test
    void arrayItemsUseTypesFromMatchingSchemas() {
        var schema = new ObjectSchema().additionalProperties(false);
        schema.addPatternProperty("^counts", new ArraySchema().items(new Schema<>().minimum(BigDecimal.TEN)));
        schema.addPatternProperty("counts$", new ArraySchema().items(new IntegerSchema()));
        assertTrue(validateSchema(schema, "counts=10&counts=11").isEmpty());
        assertEquals(1, validateSchema(schema, "counts=10&counts=1").size());
    }

    @Test
    void referencedFieldUsesSiblingTypeForDecodingWhenComponentIsTypeless() {
        var component = new Schema<>().minimum(BigDecimal.TEN);
        var field = new Schema<>().$ref("#/components/schemas/Count").type("integer");
        var schema = new ObjectSchema().addProperty("count", field);
        var api = new OpenAPI().components(new Components().addSchemas("Count", component));

        assertEquals(1, new FormUrlEncodedValidator(api).validate(
                new ValidationContext(), new MediaType().schema(schema), "count=1").size());
        assertTrue(new FormUrlEncodedValidator(api).validate(
                new ValidationContext(), new MediaType().schema(schema), "count=10").isEmpty());
    }

    @Test
    void conflictingArrayItemTypesAreRejected() {
        var schema = new ObjectSchema().additionalProperties(false);
        schema.addProperty("counts", new ArraySchema().items(new IntegerSchema()));
        schema.addPatternProperty("^counts$", new ArraySchema().items(new StringSchema()));
        var errors = validateSchema(schema, "counts=1&counts=2");
        assertEquals(List.of("/counts/0", "/counts/1"),
                errors.stream().map(e -> e.getContext().getJSONpointer()).toList());
    }

    @ParameterizedTest
    @CsvSource({"additionalProperties", "properties", "patternProperties"})
    void unresolvedFieldSchemaRefReportsParsingError(String keyword) {
        // Keep components/schemas present so reference lookup returns null for the missing target.
        var api = new OpenAPI().components(new Components().addSchemas("Existing", new StringSchema()));
        var schema = new ObjectSchema();
        var ref = new Schema<>().$ref("#/components/schemas/Missing");
        switch (keyword) {
            case "additionalProperties" -> schema.setAdditionalProperties(ref);
            case "properties" -> schema.addProperty("extra", ref);
            case "patternProperties" -> {
                // Even with a usable explicit type, a broken matching schema must not be skipped.
                schema.addProperty("extra", new StringSchema());
                schema.addPatternProperty("^extra$", ref);
            }
            default -> throw new IllegalArgumentException(keyword);
        }

        var error = assertThrows(OpenAPIParsingException.class, () -> new FormUrlEncodedValidator(api).validate(
                new ValidationContext(), new MediaType().schema(schema), "extra=value"));
        assertTrue(error.getMessage().contains("#/components/schemas/Missing"));
        assertTrue(error.getMessage().contains("extra"));
    }

    /**
     * A root reference that cannot be resolved is an error in the spec. It must not let every body pass.
     */
    @Test
    void unresolvedRootSchemaRefReportsParsingError() {
        var api = new OpenAPI().components(new Components().addSchemas("Existing", new StringSchema()));

        var error = assertThrows(OpenAPIParsingException.class, () -> new FormUrlEncodedValidator(api).validate(
                new ValidationContext(), new MediaType().schema(new Schema<>().$ref("#/components/schemas/Missing")), "a=b"));
        assertTrue(error.getMessage().contains("#/components/schemas/Missing"), error::getMessage);
    }

    @Test
    void numberCloseToLimitIsRejected() {
        var schema = new ObjectSchema().addProperty("price", new Schema<>().type("number").maximum(new BigDecimal(5)));
        var errors = validateSchema(schema, "price=5.0000000000000000001");
        assertEquals(1, errors.size(), errors::toString);
        assertTrue(errors.getFirst().getMessage().contains("maximum"), errors::toString);
    }

    @Test
    void integerBeyondLongIsCheckedAgainstMaximum() {
        var schema = new ObjectSchema().addProperty("count", new Schema<>().type("integer").maximum(new BigDecimal(10)));
        var errors = validateSchema(schema, "count=123456789012345678901");
        assertEquals(1, errors.size(), errors::toString);
        assertTrue(errors.getFirst().getMessage().contains("maximum"), errors::toString);
    }

    /**
     * A number longer than the limit is reported by its length, without parsing it and without echoing it.
     */
    @ParameterizedTest
    @CsvSource({"number", "integer"})
    void numberLongerThanMaxLengthIsReported(String type) {
        var schema = new ObjectSchema().addProperty("value", new Schema<>().type(type));
        var body = "value=" + "1".repeat(1_000_000);
        var errors = assertTimeoutPreemptively(Duration.ofSeconds(2), () -> validateSchema(schema, body));
        assertEquals(1, errors.size(), errors::toString);
        assertTrue(errors.getFirst().getMessage().contains("at most 1000"), errors::toString);
        assertFalse(errors.getFirst().getMessage().contains("1111"), errors::toString);
    }

    @Test
    void longNumberIsAcceptedAsString() {
        var schema = new ObjectSchema().addProperty("value", new JsonSchema().types(new LinkedHashSet<>(List.of("number", "string"))));
        var errors = validateSchema(schema, "value=" + "1".repeat(2000));
        assertTrue(errors.isEmpty(), errors::toString);
    }

    @Test
    void invalidPatternPropertiesRegexReportsSchemaConfigurationError() {
        var schema = new ObjectSchema().additionalProperties(false);
        schema.addPatternProperty("[", new StringSchema());

        // A broken schema must use the configuration-error path, not a client validation error
        // or an uncaught PatternSyntaxException. Include the offending keyword and regex for diagnosis.
        var error = assertThrows(OpenAPIParsingException.class,
                () -> validateSchema(schema, "field=value"));
        assertTrue(error.getMessage().contains("patternProperties"), error::getMessage);
        assertTrue(error.getMessage().contains("["), error::getMessage);
    }

    private ValidationErrors validateSchema(Schema<?> schema, String body) {
        return new FormUrlEncodedValidator(new OpenAPI()).validate(
                new ValidationContext(), new MediaType().schema(schema), body);
    }

    private ValidationErrors validateForm(String body) throws ParseException {
        return validator.validate(post().path("/form")
                .mediaType(APPLICATION_X_WWW_FORM_URLENCODED)
                .body(body));
    }

    private ValidationErrors validateInline(String body) throws ParseException {
        return validator.validate(post().path("/form-inline")
                .mediaType(APPLICATION_X_WWW_FORM_URLENCODED)
                .body(body));
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, UTF_8);
    }
}
