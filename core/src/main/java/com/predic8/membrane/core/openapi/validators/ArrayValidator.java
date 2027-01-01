/*
 *  Copyright 2022 predic8 GmbH, www.predic8.com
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

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.predic8.membrane.core.openapi.util.*;
import io.swagger.v3.oas.models.*;
import io.swagger.v3.oas.models.media.*;

import java.io.UncheckedIOException;
import java.util.*;

import static com.fasterxml.jackson.databind.cfg.JsonNodeFeature.WRITE_PROPERTIES_SORTED;
import static com.predic8.membrane.core.openapi.validators.ValidationError.shorten;
import static com.predic8.membrane.core.openapi.validators.ValidationError.v;
import static com.predic8.membrane.core.openapi.validators.ValidationErrors.MAX_ERRORS;
import static java.lang.String.*;


@SuppressWarnings("rawtypes")
public class ArrayValidator implements JsonSchemaValidator {

    /**
     * The nesting depth is already limited when the body is read. Numbers that are too large for a double are infinite.
     * They are written without quotes, so that they differ from the string "Infinity".
     */
    private static final ObjectWriter CANONICAL_WRITER = JsonMapper.builder(JsonFactory.builder()
                    .disable(JsonWriteFeature.WRITE_NAN_AS_STRINGS)
                    .streamWriteConstraints(StreamWriteConstraints.builder().maxNestingDepth(Integer.MAX_VALUE).build())
                    .build())
            .enable(WRITE_PROPERTIES_SORTED)
            .build().writer();

    private final Schema schema;
    private final OpenAPI api;

    public ArrayValidator(OpenAPI api, Schema schema) {
        this.api = api;
        this.schema = schema;
    }

    public String canValidate(Object value) {
        if (value instanceof ArrayNode) {
            return ARRAY;
        }
        return null;
    }

    @Override
    public ValidationErrors validate(ValidationContext ctx, Object value) {
        ctx = ctx.schemaType("array");

        ValidationErrors errors = new ValidationErrors();

        JsonNode node = (JsonNode) value;

        // First, so that the items of an array that is too long are not validated
        if (schema.getMaxItems() != null && node.size() > schema.getMaxItems())
            return errors.add(ctx, format("Array has %d items. This is more than maxItems of %d.", node.size(), schema.getMaxItems()));

        // In JSON Schema 2020-12 (OAS 3.1 and later) prefixItems validates the items by position and
        // items only the items after the prefix. See #3499.
        for (int i = 0; i < node.size() && !errors.isTruncated(); i++) {
            final var itemSchema = SchemaUtil.itemSchema(schema, i);
            if (itemSchema != null)
                errors.add(new SchemaValidator(api, itemSchema).validate(ctx.addJSONpointerSegment(Integer.toString(i)), node.get(i)));
        }

        if (schema.getMinItems() != null && node.size() < schema.getMinItems()) {
            errors.add(ctx, format("Array has %d items. This is less than minItems of %d.", node.size(), schema.getMinItems()));
        }

        // Scans the whole array, but the error would be dropped
        if (errors.isTruncated())
            return errors;

        return errors.add(validateUniqueItems(ctx, node));
    }

    private ValidationErrors validateUniqueItems(ValidationContext ctx, JsonNode node) {
        if (schema.getUniqueItems() == null || !schema.getUniqueItems())
            return null;

        final var itemValues = new HashSet<String>();
        List<String> moreThanOnce = new ArrayList<>();
        for (int i = 0; i < node.size(); i++) {
            if (!itemValues.add(canonicalForm(node.get(i)))) {
                if (moreThanOnce.size() == MAX_ERRORS) {
                    moreThanOnce.add("...");
                    break;
                }
                moreThanOnce.add(shorten(node.get(i).toString()));
            }
        }
        if (!moreThanOnce.isEmpty()) {
            return ValidationErrors.error(ctx, mask -> format("Array with restriction uniqueItems contains non-unique values: %s.", v(Utils.joinByComma(moreThanOnce), mask)));
        }

        return null;
    }

    /**
     * Equal items have the same canonical form, regardless of the order of their properties. As a key in a hash set it
     * is better than the JsonNode, because strings are comparable. So lookups stay fast if many items have the same hash.
     */
    private static String canonicalForm(JsonNode item) {
        try {
            return CANONICAL_WRITER.writeValueAsString(item);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }
}
