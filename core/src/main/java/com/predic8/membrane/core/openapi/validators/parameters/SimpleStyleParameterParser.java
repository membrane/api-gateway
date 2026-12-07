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
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;

import java.util.ArrayList;
import java.util.Objects;

import static com.fasterxml.jackson.databind.node.JsonNodeFactory.instance;
import static com.predic8.membrane.core.openapi.util.OpenAPIUtil.getProperty;
import static com.predic8.membrane.core.openapi.util.OpenAPIUtil.hasArrayType;
import static com.predic8.membrane.core.openapi.util.OpenAPIUtil.hasObjectType;
import static com.predic8.membrane.core.openapi.util.OpenAPIUtil.isExplode;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.allowsType;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.compilePatternPropertyRegex;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.decodingSchema;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.getEffectiveType;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.itemSchema;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.resolveRef;
import static com.predic8.membrane.core.openapi.validators.JsonSchemaValidator.STRING;
import static com.predic8.membrane.core.util.json.JsonUtil.scalarAsJson;
import static java.lang.Boolean.TRUE;

/**
 * Parses a value of style simple, the style of path parameters and of request and response headers.
 * The items of an array are separated by commas, with or without explode.
 * An object is a list of name,value pairs, or with explode of name=value pairs.
 * The value is not decoded: a path parameter is already URL-decoded, so a percent-encoded comma or equals sign
 * separates as well.
 */
public final class SimpleStyleParameterParser {

    private SimpleStyleParameterParser() {
    }

    /**
     * @return an ArrayNode or ObjectNode if the schema of the parameter is an array or object, otherwise the value as it is
     * @throws ParameterParsingException if an object is not a list of name/value pairs and the schema allows no other type
     */
    public static Object parse(OpenAPI api, Parameter parameter, String value) {
        return parse(api, parameter.getSchema(), isExplode(parameter), value);
    }

    /**
     * @return an ArrayNode or ObjectNode if the schema of the response header is an array or object, otherwise the value as it is
     * @throws ParameterParsingException if an object is not a list of name/value pairs and the schema allows no other type
     */
    public static Object parse(OpenAPI api, Header header, String value) {
        return parse(api, header.getSchema(), TRUE.equals(header.getExplode()), value);
    }

    private static Object parse(OpenAPI api, Schema<?> unresolvedSchema, boolean explode, String value) {
        final var schema = resolveRef(api, unresolvedSchema);
        if (hasArrayType(schema))
            return parseArray(api, schema, value);
        if (hasObjectType(schema))
            return parseObject(api, schema, explode, value);
        return value;
    }

    /**
     * A value that is no list of name/value pairs is left as it is if the schema allows other types,
     * e.g. a string for <code>type: [object, string]</code>.
     */
    private static Object parseObject(OpenAPI api, Schema<?> schema, boolean explode, String value) {
        try {
            return explode ? parseExplodedObject(api, schema, value) : parseObject(api, schema, value);
        } catch (ParameterParsingException e) {
            if (schema.getTypes() != null && schema.getTypes().size() > 1)
                return value;
            throw e;
        }
    }

    private static ArrayNode parseArray(OpenAPI api, Schema<?> schema, String value) {
        final var array = instance.arrayNode();
        final var items = value.split(",", -1);
        for (var i = 0; i < items.length; i++)
            array.add(toJson(api, itemSchema(schema, i), items[i]));
        return array;
    }

    private static ObjectNode parseObject(OpenAPI api, Schema<?> schema, String value) {
        final var tokens = value.split(",", -1);
        if (tokens.length % 2 != 0)
            throw new ParameterParsingException("is not a list of name,value pairs.");
        final var object = instance.objectNode();
        for (var i = 0; i < tokens.length; i += 2)
            setProperty(api, schema, object, tokens[i].trim(), tokens[i + 1]);
        return object;
    }

    private static ObjectNode parseExplodedObject(OpenAPI api, Schema<?> schema, String value) {
        final var object = instance.objectNode();
        for (final var pair : value.split(",", -1)) {
            final var separator = pair.indexOf('=');
            if (separator < 0)
                throw new ParameterParsingException("is not a list of name=value pairs.");
            setProperty(api, schema, object, pair.substring(0, separator).trim(), pair.substring(separator + 1));
        }
        return object;
    }

    private static void setProperty(OpenAPI api, Schema<?> schema, ObjectNode object, String name, String value) {
        object.set(name, toJson(api, propertySchema(api, schema, name), value));
    }

    /**
     * The declared property and every matching <code>patternProperties</code> schema apply together;
     * <code>additionalProperties</code> applies only if none of them does.
     */
    @SuppressWarnings("rawtypes")
    private static Schema<?> propertySchema(OpenAPI api, Schema<?> schema, String name) {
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
        // Keep the token a string only if every typed schema allows strings, otherwise convert it to the shared type.
        final var typed = resolved.stream().filter(s -> getEffectiveType(s) != null).toList();
        if (!typed.isEmpty() && typed.stream().allMatch(s -> allowsType(s, STRING)))
            return new Schema<>().type(STRING);
        return new Schema<>().type(getEffectiveType(decodingSchema(resolved)));
    }

    /**
     * A token is a string if its schema allows strings, so that e.g. <code>0001</code> keeps its leading zeros.
     * Otherwise it is converted to the JSON value it looks like.
     */
    private static JsonNode toJson(OpenAPI api, Schema<?> unresolvedSchema, String token) {
        final var schema = resolveRef(api, unresolvedSchema);
        if (schema != null && allowsType(schema, STRING))
            return instance.textNode(token.trim());
        return scalarAsJson(token);
    }
}
