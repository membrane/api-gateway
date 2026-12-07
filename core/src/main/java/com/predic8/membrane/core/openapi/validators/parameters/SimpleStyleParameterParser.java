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
import static com.predic8.membrane.core.openapi.util.SchemaUtil.getEffectiveType;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.itemSchema;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.resolveRef;
import static com.predic8.membrane.core.openapi.util.UriTemplate.decodePathSegment;
import static com.predic8.membrane.core.openapi.validators.JsonSchemaValidator.STRING;
import static com.predic8.membrane.core.util.json.JsonUtil.scalarAsJson;
import static java.lang.Boolean.TRUE;

/**
 * Parses a value of style simple, the style of path parameters and of request and response headers.
 * The items of an array are separated by commas, with or without explode.
 * An object is a list of name,value pairs, or with explode of name=value pairs.
 */
public final class SimpleStyleParameterParser {

    /**
     * Where the value comes from, which decides how the value and the names and values between the delimiters are read.
     */
    private enum Source {
        /**
         * A path parameter as it is in the path, not decoded: only a literal comma or equals sign is a delimiter, one
         * within a name or value is percent-encoded (RFC 6570 §3.2.2). Each name and value is decoded after splitting.
         * Whitespace is part of it, since a path contains whitespace only percent-encoded.
         */
        PATH {
            @Override
            String value(String raw) {
                return decodePathSegment(raw);
            }

            @Override
            String token(String raw) {
                return decodePathSegment(raw);
            }
        },
        /**
         * A header: the names and values may be surrounded by optional whitespace (RFC 9110 §5.6.1).
         */
        HEADER {
            @Override
            String value(String raw) {
                return raw;
            }

            @Override
            String token(String raw) {
                return raw.trim();
            }
        };

        /**
         * @return the whole value, if it is not split
         */
        abstract String value(String raw);

        /**
         * @return a name or value between the delimiters
         */
        abstract String token(String raw);
    }

    private SimpleStyleParameterParser() {
    }

    /**
     * @param value the value as it is in the path, not URL-decoded
     * @return an ArrayNode or ObjectNode if the schema of the parameter is an array or object, otherwise the decoded value
     * @throws ParameterParsingException if an object is not a list of name/value pairs and the schema allows no other type
     */
    public static Object parsePath(OpenAPI api, Parameter parameter, String value) {
        return parse(api, parameter.getSchema(), isExplode(parameter), Source.PATH, value);
    }

    /**
     * @return an ArrayNode or ObjectNode if the schema of the parameter is an array or object, otherwise the value as it is
     * @throws ParameterParsingException if an object is not a list of name/value pairs and the schema allows no other type
     */
    public static Object parseHeader(OpenAPI api, Parameter parameter, String value) {
        return parse(api, parameter.getSchema(), isExplode(parameter), Source.HEADER, value);
    }

    /**
     * @return an ArrayNode or ObjectNode if the schema of the response header is an array or object, otherwise the value as it is
     * @throws ParameterParsingException if an object is not a list of name/value pairs and the schema allows no other type
     */
    public static Object parseHeader(OpenAPI api, Header header, String value) {
        return parse(api, header.getSchema(), TRUE.equals(header.getExplode()), Source.HEADER, value);
    }

    private static Object parse(OpenAPI api, Schema<?> unresolvedSchema, boolean explode, Source source, String value) {
        final var schema = resolveRef(api, unresolvedSchema);
        if (hasArrayType(schema))
            return parseArray(api, schema, source, value);
        if (hasObjectType(schema))
            return parseObject(api, schema, explode, source, value);
        return source.value(value);
    }

    /**
     * A value that is no list of name/value pairs is left as it is if the schema allows other types,
     * e.g. a string for <code>type: [object, string]</code>.
     */
    private static Object parseObject(OpenAPI api, Schema<?> schema, boolean explode, Source source, String value) {
        try {
            return explode ? parseExplodedObject(api, schema, source, value) : parseObject(api, schema, source, value);
        } catch (ParameterParsingException e) {
            if (schema.getTypes() != null && schema.getTypes().size() > 1)
                return source.value(value);
            throw e;
        }
    }

    private static ArrayNode parseArray(OpenAPI api, Schema<?> schema, Source source, String value) {
        final var array = instance.arrayNode();
        final var items = value.split(",", -1);
        for (var i = 0; i < items.length; i++)
            array.add(toJson(api, itemSchema(schema, i), source.token(items[i])));
        return array;
    }

    private static ObjectNode parseObject(OpenAPI api, Schema<?> schema, Source source, String value) {
        final var tokens = value.split(",", -1);
        if (tokens.length % 2 != 0)
            throw new ParameterParsingException("is not a list of name,value pairs.");
        final var object = instance.objectNode();
        for (var i = 0; i < tokens.length; i += 2)
            setProperty(api, schema, object, source.token(tokens[i]), source.token(tokens[i + 1]));
        return object;
    }

    private static ObjectNode parseExplodedObject(OpenAPI api, Schema<?> schema, Source source, String value) {
        final var object = instance.objectNode();
        for (final var pair : value.split(",", -1)) {
            final var separator = pair.indexOf('=');
            if (separator < 0)
                throw new ParameterParsingException("is not a list of name=value pairs.");
            setProperty(api, schema, object, source.token(pair.substring(0, separator)), source.token(pair.substring(separator + 1)));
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
        // Keep the token a string only if every typed schema allows strings, otherwise convert it to the JSON value
        // it looks like (no schema), whatever the order of the schemas.
        final var typed = resolved.stream().filter(s -> getEffectiveType(s) != null).toList();
        if (!typed.isEmpty() && typed.stream().allMatch(s -> allowsType(s, STRING)))
            return new Schema<>().type(STRING);
        return null;
    }

    /**
     * A token is a string if its schema allows strings, so that e.g. <code>0001</code> keeps its leading zeros.
     * Otherwise it is converted to the JSON value it looks like. A token with surrounding whitespace, which only a
     * path value keeps, stays a string, as <code>scalarAsJson</code> would ignore the whitespace.
     */
    private static JsonNode toJson(OpenAPI api, Schema<?> unresolvedSchema, String token) {
        final var schema = resolveRef(api, unresolvedSchema);
        if ((schema != null && allowsType(schema, STRING)) || !token.equals(token.trim()))
            return instance.textNode(token);
        return scalarAsJson(token);
    }
}
