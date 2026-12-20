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

import com.fasterxml.jackson.databind.JsonNode;
import com.predic8.membrane.core.openapi.validators.SchemaValidator;
import com.predic8.membrane.core.openapi.validators.ValidationContext;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.fasterxml.jackson.databind.node.JsonNodeFactory.instance;
import static com.predic8.membrane.core.openapi.util.OpenAPIUtil.getProperty;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.allowsType;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.compilePatternPropertyRegex;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.getEffectiveType;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.resolveRef;
import static com.predic8.membrane.core.openapi.validators.JsonSchemaValidator.STRING;
import static com.predic8.membrane.core.util.json.JsonUtil.scalarAsJson;

/**
 * Converts a name or value token of an array or object parameter, in a path, header or query, to JSON by the schema
 * of its item or property, so that e.g. a string item <code>0001</code> keeps its leading zeros.
 */
final class ParameterTokens {

    private ParameterTokens() {
    }

    /**
     * The declared property and every matching <code>patternProperties</code> schema apply together;
     * <code>additionalProperties</code> applies only if none of them does.
     */
    @SuppressWarnings("rawtypes")
    static Schema<?> propertySchema(OpenAPI api, Schema<?> schema, String name) {
        final var schemas = new ArrayList<Schema>();
        final var property = getProperty(schema, name);
        if (property != null)
            schemas.add(resolveRef(api, property));
        if (schema.getPatternProperties() != null)
            schema.getPatternProperties().forEach((regex, patternSchema) -> {
                // As in ObjectValidator, a pattern may match anywhere in the name.
                if (compilePatternPropertyRegex(regex).matcher(name).find())
                    schemas.add(resolveRef(api, patternSchema));
            });
        if (schemas.isEmpty())
            return schema.getAdditionalProperties() instanceof Schema<?> additional ? additional : null;
        final var resolved = schemas.stream().filter(Objects::nonNull).toList();
        if (resolved.size() <= 1)
            return resolved.isEmpty() ? null : resolved.getFirst();
        // If every typed schema allows strings, the token is chosen as for a single schema, against all of them
        // (allOf), next to every type one of them declares. Otherwise it is converted to the JSON value it looks like
        // (no schema), whatever the order of the schemas.
        final var typed = resolved.stream().filter(s -> getEffectiveType(s) != null).toList();
        if (!typed.isEmpty() && typed.stream().allMatch(s -> allowsType(s, STRING)))
            return new Schema<>().types(declaredTypes(typed)).allOf(resolved);
        return null;
    }

    @SuppressWarnings("rawtypes")
    private static Set<String> declaredTypes(List<Schema> schemas) {
        final var types = new HashSet<String>();
        for (final var schema : schemas) {
            if (schema.getType() != null)
                types.add(schema.getType());
            if (schema.getTypes() != null)
                types.addAll(schema.getTypes());
        }
        return types;
    }

    /**
     * A token is a string if its schema allows strings, so that e.g. <code>0001</code> keeps its leading zeros.
     * Otherwise it is converted to the JSON value it looks like. A token with surrounding whitespace, which a path
     * value or a percent-encoded query value keeps, stays a string, as <code>scalarAsJson</code> would ignore the whitespace.
     * <p>
     * If the schema allows strings and another type, the token is converted only if it is valid as the converted value
     * but not as a string, e.g. <code>12</code> for <code>type: [string, integer]</code> with <code>maxLength: 1</code>.
     * Each token is chosen on its own, as an item or property schema applies to each token independently.
     */
    static JsonNode toJson(OpenAPI api, Schema<?> unresolvedSchema, String token) {
        final var schema = resolveRef(api, unresolvedSchema);
        final var text = instance.textNode(token);
        if (!token.equals(token.trim()))
            return text;
        if (schema == null || !allowsType(schema, STRING))
            return scalarAsJson(token);
        final var converted = scalarAsJson(token);
        if (converted.isTextual())
            return text;
        final var validator = new SchemaValidator(api, unresolvedSchema);
        if (!validator.isValid(new ValidationContext(), text) && validator.isValid(new ValidationContext(), converted))
            return converted;
        return text;
    }
}
