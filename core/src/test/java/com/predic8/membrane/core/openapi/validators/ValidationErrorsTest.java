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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.predic8.membrane.core.openapi.validators.ValidationContext.ValidatedEntityType.BODY;
import static com.predic8.membrane.core.openapi.validators.ValidationErrors.Direction.REQUEST;
import static com.predic8.membrane.core.openapi.validators.ValidationErrors.MAX_ERRORS;
import static org.junit.jupiter.api.Assertions.*;

class ValidationErrorsTest {

    private static final JsonNodeFactory json = JsonNodeFactory.instance;

    private static final String LONG_NAME = "n".repeat(20_000);

    @Test
    void maxErrorsAreNotTruncated() {
        final var errors = errors(MAX_ERRORS);

        assertEquals(MAX_ERRORS, errors.size());
        assertFalse(errors.isTruncated());
        assertFalse(errors.getErrorMessage(REQUEST).containsKey("errorsTruncated"));
    }

    @Test
    void errorsAboveTheLimitAreDroppedAndReportedAsTruncated() {
        final var errors = errors(MAX_ERRORS + 1);

        assertEquals(MAX_ERRORS, errors.size());
        assertEquals("error 0", errors.getFirst().getMessage());
        assertTrue(errors.isTruncated());
        assertEquals(true, errors.getErrorMessage(REQUEST).get("errorsTruncated"));
    }

    @Test
    void addingTruncatedErrorsIsTruncated() {
        final var errors = ValidationErrors.empty().add(errors(MAX_ERRORS + 1));

        assertEquals(MAX_ERRORS, errors.size());
        assertTrue(errors.isTruncated());
    }

    @Test
    void addingListRespectsTheLimit() {
        final var errors = ValidationErrors.empty();
        errors.add(errors(MAX_ERRORS).getErrors());
        errors.add(List.of(new ValidationError(ctx(), "one more")));

        assertEquals(MAX_ERRORS, errors.size());
        assertTrue(errors.isTruncated());
    }

    @Test
    void filterKeepsTruncated() {
        final var filtered = errors(MAX_ERRORS + 1).filter(e -> e.getMessage().equals("error 0"));

        assertEquals(1, filtered.size());
        assertTrue(filtered.isTruncated());
    }

    @Test
    void manyInvalidItems() {
        assertLimited(new ArraySchema().items(new IntegerSchema()), strings(1000));
    }

    @Test
    void uniqueItemsIsNotCheckedAfterTruncation() {
        final var array = new ArrayNode(json) {
            private int highestIndexRead;

            @Override
            public JsonNode get(int index) {
                highestIndexRead = Math.max(highestIndexRead, index);
                return super.get(index);
            }
        };
        array.addAll(strings(1000));

        assertLimited(uniqueItems(new IntegerSchema()), array);
        assertEquals(MAX_ERRORS, array.highestIndexRead);
    }

    @Test
    void manyDuplicatesAreNotAllListed() {
        final var errors = validate(uniqueItems(new StringSchema()), strings(1000));

        assertEquals(1, errors.size());
        assertEquals("Array with restriction uniqueItems contains non-unique values: %s....".formatted("\"\",".repeat(MAX_ERRORS)),
                errors.getFirst().getMessage());
    }

    @Test
    void maxDuplicatesAreAllListed() {
        final var errors = validate(uniqueItems(new StringSchema()), strings(MAX_ERRORS + 1));

        assertEquals("Array with restriction uniqueItems contains non-unique values: %s\"\".".formatted("\"\",".repeat(MAX_ERRORS - 1)),
                errors.getFirst().getMessage());
    }

    @Test
    void longDuplicatesAreShortened() {
        final var mediumValue = "m".repeat(300);
        final var items = json.arrayNode().add(mediumValue).add(mediumValue).add(LONG_NAME).add(LONG_NAME);

        final var error = validate(uniqueItems(new StringSchema()), items).getFirst();

        // The values are cut after 500 characters: "m...m"," are 304, so 196 are left for the long value
        assertEquals("Array with restriction uniqueItems contains non-unique values: \"%s\",\"%s....".formatted(mediumValue, "n".repeat(196)),
                error.getMessage());
        assertEquals("Array with restriction uniqueItems contains non-unique values: ***.", error.getMessage(true));
    }

    @Test
    void manyInvalidAdditionalProperties() {
        assertLimited(new ObjectSchema().additionalProperties(new IntegerSchema()), objectWithStrings(1000));
    }

    @Test
    void manyForbiddenAdditionalProperties() {
        assertLimited(new ObjectSchema().additionalProperties(false), objectWithStrings(1000));
    }

    @Test
    void firstAdditionalPropertiesOfTheDocumentAreReported() {
        final var errors = validate(new ObjectSchema().additionalProperties(false), objectWithStrings(1000));

        assertEquals(List.of("/p0", "/p1", "/p2", "/p3", "/p4", "/p5", "/p6", "/p7", "/p8", "/p9"),
                errors.stream().map(e -> e.getContext().getJSONpointer()).toList());
    }

    @Test
    void manyInvalidPatternProperties() {
        final var schema = new ObjectSchema();
        schema.addPatternProperty("^p", new IntegerSchema());
        assertLimited(schema, objectWithStrings(1000));
    }

    @Test
    void longPropertyNamesAreShortenedInTheReport() {
        final var schema = new ObjectSchema().additionalProperties(new ArraySchema().items(new IntegerSchema()));
        final var node = json.objectNode();
        node.set(LONG_NAME, strings(1000));

        assertReportIsSmall(validate(schema, node));
    }

    @Test
    void longForbiddenPropertyNamesAreShortenedInTheReport() {
        assertReportIsSmall(validate(new ObjectSchema().additionalProperties(false), json.objectNode().put(LONG_NAME, 1)));
    }

    @Test
    void pointerOfMissingPropertiesIsShortenedInTheReport() {
        final var schema = new ObjectSchema().additionalProperties(new ObjectSchema().required(List.of("a", "b")));
        final var node = json.objectNode();
        node.set(LONG_NAME, json.objectNode());

        assertReportIsSmall(validate(schema, node));
    }

    @Test
    void longValuesAreShortenedInTheReport() {
        final var errors = validate(new StringSchema().maxLength(10), json.textNode(LONG_NAME));

        assertReportIsSmall(errors);
        assertTrue(errors.getFirst().getMessage().contains("nnn...' is 20000 characters long"), errors.getFirst().getMessage());
    }

    @Test
    void jsonPointerOfTheContextIsComplete() {
        final var errors = validate(new ObjectSchema().additionalProperties(new IntegerSchema()), json.objectNode().put(LONG_NAME, "x"));

        assertEquals("/" + LONG_NAME, errors.getFirst().getContext().getJSONpointer());
    }

    private static Schema<?> uniqueItems(Schema<?> items) {
        final var schema = new ArraySchema().items(items);
        schema.setUniqueItems(true);
        return schema;
    }

    private static void assertLimited(Schema<?> schema, JsonNode value) {
        final var errors = validate(schema, value);
        assertEquals(MAX_ERRORS, errors.size());
        assertTrue(errors.isTruncated());
    }

    private static void assertReportIsSmall(ValidationErrors errors) {
        assertFalse(errors.isEmpty());
        assertTrue(errors.getErrorMessage(REQUEST).toString().length() < LONG_NAME.length());
        assertTrue(errors.toString().length() < LONG_NAME.length());
    }

    private static ValidationErrors validate(Schema<?> schema, JsonNode value) {
        return new SchemaValidator(new OpenAPI(), schema).validate(ctx(), value);
    }

    private static ValidationContext ctx() {
        return ValidationContext.create().entityType(BODY).entity("REQUEST").method("POST").path("/foo");
    }

    private static ValidationErrors errors(int count) {
        final var errors = new ValidationErrors();
        for (int i = 0; i < count; i++)
            errors.add(ctx(), "error " + i);
        return errors;
    }

    private static ArrayNode strings(int count) {
        final var array = json.arrayNode();
        for (int i = 0; i < count; i++)
            array.add("");
        return array;
    }

    private static JsonNode objectWithStrings(int count) {
        final var object = json.objectNode();
        for (int i = 0; i < count; i++)
            object.put("p" + i, "");
        return object;
    }
}
