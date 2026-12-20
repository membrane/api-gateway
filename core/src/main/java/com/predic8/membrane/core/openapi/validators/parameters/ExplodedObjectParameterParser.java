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

package com.predic8.membrane.core.openapi.validators.parameters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.predic8.membrane.core.openapi.validators.SchemaValidator;
import com.predic8.membrane.core.openapi.validators.ValidationContext;
import com.predic8.membrane.core.openapi.validators.ValidationErrors;
import io.swagger.v3.oas.models.media.Schema;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.openapi.util.OpenAPIUtil.resolveSchema;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.getPatternPropertyPatterns;
import static com.predic8.membrane.core.openapi.validators.ValidationContext.ValidatedEntityType.QUERY_PARAMETER;
import static com.predic8.membrane.core.openapi.validators.parameters.ParameterTokens.propertySchema;
import static com.predic8.membrane.core.util.json.JsonUtil.scalarAsJson;
import static java.net.URLDecoder.decode;
import static java.nio.charset.StandardCharsets.UTF_8;

public class ExplodedObjectParameterParser extends AbstractParameterParser {

    private Set<String> otherParameterNames = Set.of();

    @Override
    public JsonNode getJson() throws ParameterParsingException {
        var obj = FACTORY.objectNode();
        var schema = resolveSchema(api, parameter);
        if (schema == null) {
            return obj;
        }

        Set<String> known = new HashSet<>();
        explicitProperties(schema, obj, known);
        patternProperties(schema, obj, known);

        var additional = schema.getAdditionalProperties();
        if (additional == null) {
            return obj;
        }

        // AdditionalProperties is boolean, handle here and exit
        if (additionalBoolean(additional, known, obj))
            return obj;

        additionalSchemaProperties(additional, known, obj);
        return obj;
    }

    private void explicitProperties(Schema<?> schema, ObjectNode obj, Set<String> known) {
        if (schema.getProperties() == null)
            return;

        schema.getProperties().forEach((propName, propSchema) -> {
            var paramValues = values.get(propName);
            if (paramValues != null && !paramValues.isEmpty()) {
                obj.set(propName, propertyJson(schema, propName, paramValues.getFirst()));
                known.add(propName);
            }
        });

    }

    private void additionalSchemaProperties(Object additional, Set<String> known, ObjectNode obj) {
        if (!(additional instanceof Schema<?> aps))
            return;

        var validator = new SchemaValidator(api, aps);
        values.forEach((k, vs) -> {
            if (known.contains(k) || otherParameterNames.contains(k) || vs == null || vs.isEmpty()) return;
            var json = ParameterTokens.toJson(api, aps, decode(vs.getFirst(), UTF_8));
            // Same query-parameter rules as the validation of the object, so that both accept the same values
            ValidationErrors errs = validator.validate(new ValidationContext().entityType(QUERY_PARAMETER), json);
            if (!errs.hasErrors()) {
                obj.set(k, json);
            }
        });

    }

    private boolean additionalBoolean(Object additional, Set<String> known, ObjectNode obj) {
        if (!(additional instanceof Boolean apb)) {
            return false;
        }
        if (apb) {
            values.forEach((k, vs) -> {
                if (!known.contains(k) && !otherParameterNames.contains(k) && vs != null && !vs.isEmpty()) {
                    obj.set(k, scalarAsJson(decode(vs.getFirst(),UTF_8)));
                }
            });
        }
        return true;
    }

    private void patternProperties(Schema<?> schema, ObjectNode obj, Set<String> known) {
        final var patterns = getPatternPropertyPatterns(schema);
        if (patterns.isEmpty())
            return;

        values.forEach((k, vs) -> {
            if (known.contains(k)) return; // avoid double set
            if (otherParameterNames.contains(k)) return; // belongs to another declared parameter
            if (vs != null && !vs.isEmpty() && matchesAny(patterns, k)) {
                obj.set(k, propertyJson(schema, k, vs.getFirst()));
                known.add(k);
            }
        });
    }

    /**
     * Converts a value by the schemas of the property: the declared one and the matching patternProperties.
     */
    private JsonNode propertyJson(Schema<?> schema, String name, String value) {
        return ParameterTokens.toJson(api, propertySchema(api, schema, name), decode(value, UTF_8));
    }

    /**
     * Errors of a query parameter that this object does not collect, against its <code>additionalProperties</code>
     * schema. None if <code>additionalProperties</code> is not a schema or the parameter has no value.
     */
    public ValidationErrors additionalPropertyErrors(ValidationContext ctx, String name) {
        final var vs = values.get(name);
        if (!(getAdditionalPropertiesSchema() instanceof Schema<?> aps) || vs == null || vs.isEmpty())
            return ValidationErrors.empty();
        return new SchemaValidator(api, aps).validate(ctx, ParameterTokens.toJson(api, aps, decode(vs.getFirst(), UTF_8)));
    }

    /**
     * Whether <code>additionalProperties</code> is a schema, not a boolean, so that it may reject a query parameter.
     */
    public boolean hasAdditionalPropertiesSchema() {
        return getAdditionalPropertiesSchema() != null;
    }

    private Schema<?> getAdditionalPropertiesSchema() {
        final var schema = resolveSchema(api, parameter);
        return schema != null && schema.getAdditionalProperties() instanceof Schema<?> aps ? aps : null;
    }

    /**
     * Names of the other query parameters declared for the operation. They are never collected
     * via patternProperties or additionalProperties, so e.g. a declared <code>limit</code> is no field of this object.
     */
    public void setOtherParameterNames(Set<String> otherParameterNames) {
        this.otherParameterNames = Set.copyOf(otherParameterNames);
    }

    /**
     * JSON Schema regexes are not anchored: a name matches if the pattern matches anywhere in it.
     */
    public static boolean matchesAny(List<Pattern> patterns, String name) {
        return patterns.stream().anyMatch(p -> p.matcher(name).find());
    }
}
