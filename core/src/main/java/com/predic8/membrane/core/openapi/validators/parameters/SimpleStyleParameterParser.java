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
import com.predic8.membrane.core.openapi.validators.SchemaValidator;
import com.predic8.membrane.core.openapi.validators.ValidationContext;
import com.predic8.membrane.core.openapi.validators.ValidationErrors;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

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
import static com.predic8.membrane.core.openapi.validators.JsonSchemaValidator.ARRAY;
import static com.predic8.membrane.core.openapi.validators.JsonSchemaValidator.OBJECT;
import static com.predic8.membrane.core.openapi.validators.JsonSchemaValidator.STRING;
import static com.predic8.membrane.core.openapi.validators.ValidationError.v;
import static com.predic8.membrane.core.openapi.validators.ValidationErrors.error;
import static com.predic8.membrane.core.util.json.JsonUtil.scalarAsJson;
import static java.lang.Boolean.TRUE;

/**
 * Parses a value of style simple, the style of path parameters and of request and response headers, and validates it.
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
     */
    public static ValidationErrors validatePath(OpenAPI api, Parameter parameter, String value, ValidationContext ctx) {
        return validate(api, parameter.getSchema(), isExplode(parameter), Source.PATH, value, ctx);
    }

    public static ValidationErrors validateHeader(OpenAPI api, Parameter parameter, String value, ValidationContext ctx) {
        return validate(api, parameter.getSchema(), isExplode(parameter), Source.HEADER, value, ctx);
    }

    public static ValidationErrors validateHeader(OpenAPI api, Header header, String value, ValidationContext ctx) {
        return validate(api, header.getSchema(), TRUE.equals(header.getExplode()), Source.HEADER, value, ctx);
    }

    /**
     * The value is valid if one of its interpretations is, e.g. <code>hello</code> as a string for
     * <code>type: [array, string]</code> with integer items. Otherwise, the errors of the first interpretation are reported.
     */
    private static ValidationErrors validate(OpenAPI api, Schema<?> schema, boolean explode, Source source, String value, ValidationContext ctx) {
        final List<Object> interpretations;
        try {
            interpretations = parse(api, schema, explode, source, value);
        } catch (ParameterParsingException e) {
            return error(ctx, mask -> "%s %s".formatted(v(value, mask), e.getMessage()));
        }
        final var validator = new SchemaValidator(api, schema);
        ValidationErrors first = null;
        for (final var interpretation : interpretations) {
            final var errors = validator.validate(ctx, interpretation);
            if (errors.isEmpty())
                return errors;
            if (first == null)
                first = errors;
        }
        return first;
    }

    /**
     * @return the interpretations of the value the types of the schema allow, in this order: an ArrayNode, an
     * ObjectNode, the value itself
     * @throws ParameterParsingException if an object is not a list of name/value pairs or names a property more than
     * once, and the schema allows no other type
     */
    private static List<Object> parse(OpenAPI api, Schema<?> unresolvedSchema, boolean explode, Source source, String value) {
        final var schema = resolveRef(api, unresolvedSchema);
        final var interpretations = new ArrayList<Object>();
        if (hasArrayType(schema))
            interpretations.add(parseArray(api, schema, source, value));
        ParameterParsingException objectError = null;
        if (hasObjectType(schema)) {
            try {
                interpretations.add(explode ? parseExplodedObject(api, schema, source, value) : parseObject(api, schema, source, value));
            } catch (ParameterParsingException e) {
                objectError = e;
            }
        }
        if (allowsNonContainerType(schema) || (interpretations.isEmpty() && objectError == null))
            interpretations.add(source.value(value));
        if (interpretations.isEmpty())
            throw objectError;
        return interpretations;
    }

    private static boolean allowsNonContainerType(Schema<?> schema) {
        return schema != null && schema.getTypes() != null && schema.getTypes().stream().anyMatch(type -> !ARRAY.equals(type) && !OBJECT.equals(type));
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

    /**
     * @throws ParameterParsingException if the object already has the property, as only one of the values could be
     * validated. The message does not name the property, since the value may be masked.
     */
    private static void setProperty(OpenAPI api, Schema<?> schema, ObjectNode object, String name, String value) {
        if (object.has(name))
            throw new ParameterParsingException("names a property more than once.");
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
     * Otherwise it is converted to the JSON value it looks like. A token with surrounding whitespace, which only a
     * path value keeps, stays a string, as <code>scalarAsJson</code> would ignore the whitespace.
     * <p>
     * If the schema allows strings and another type, the token is converted only if it is valid as the converted value
     * but not as a string, e.g. <code>12</code> for <code>type: [string, integer]</code> with <code>maxLength: 1</code>.
     * Each token is chosen on its own, as an item or property schema applies to each token independently.
     */
    private static JsonNode toJson(OpenAPI api, Schema<?> unresolvedSchema, String token) {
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
