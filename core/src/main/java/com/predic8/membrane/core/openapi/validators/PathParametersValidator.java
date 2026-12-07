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

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.predic8.membrane.core.openapi.model.Request;
import com.predic8.membrane.core.openapi.validators.parameters.ParameterParsingException;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.PathParameter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

import static com.fasterxml.jackson.databind.node.JsonNodeFactory.instance;
import static com.predic8.membrane.core.openapi.util.OpenAPIUtil.hasArrayType;
import static com.predic8.membrane.core.openapi.util.OpenAPIUtil.hasObjectType;
import static com.predic8.membrane.core.openapi.util.OpenAPIUtil.isExplode;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.resolveRef;
import static com.predic8.membrane.core.openapi.util.Utils.getComponentLocalNameFromRef;
import static com.predic8.membrane.core.util.json.JsonUtil.scalarAsJson;
import static com.predic8.membrane.core.openapi.validators.ValidationContext.ValidatedEntityType.PATH_PARAMETER;
import static com.predic8.membrane.core.openapi.validators.ValidationError.v;
import static com.predic8.membrane.core.openapi.validators.ValidationErrors.error;

public class PathParametersValidator {

    private static final Logger log = LoggerFactory.getLogger(PathParametersValidator.class);

    final OpenAPI api;
    final ValidationErrors errors = new ValidationErrors();

    public PathParametersValidator(OpenAPI api) {
        this.api = api;
    }

    public ValidationErrors validatePathParameters(ValidationContext ctx, Request<?> req, List<Parameter> schemaParameters) {

        if (schemaParameters == null)
            return errors;

        schemaParameters.stream().map(this::resolveRefs).filter(this::isPathParameter).forEach(parameter -> {
            String value = req.getPathParameters().get(parameter.getName());
            if (value == null) {
                log.warn("Invalid OpenAPI '{}': the path parameter '{}' is declared, but the path template '{}' has no template expression {{}}. Skipping the validation of this parameter. Please correct the OpenAPI document and check it with a linter.",
                        api.getInfo() != null ? api.getInfo().getTitle() : "", parameter.getName(), ctx.getUriTemplate(), parameter.getName());
                return;
            }
            final var parameterCtx = ctx.entityType(PATH_PARAMETER)
                    .entity(parameter.getName())
                    .path(req.getPath())
                    .statusCode(400);
            final Object parsed;
            try {
                parsed = parseValue(parameter, value);
            } catch (ParameterParsingException e) {
                errors.add(error(parameterCtx, mask -> "%s %s".formatted(v(value, mask), e.getMessage())));
                return;
            }
            errors.add(new SchemaValidator(api, parameter.getSchema()).validate(parameterCtx, parsed));
        });
        return errors;
    }

    /**
     * Path parameters have style simple: the items of an array are separated by commas, with or without explode.
     * An object is a list of name,value pairs, or with explode of name=value pairs.
     * The value is already URL-decoded, so a percent-encoded comma or equals sign separates as well.
     */
    private Object parseValue(Parameter parameter, String value) {
        final var schema = resolveRef(api, parameter.getSchema());
        if (hasArrayType(schema))
            return parseArray(value);
        if (hasObjectType(schema))
            return isExplode(parameter) ? parseExplodedObject(value) : parseObject(value);
        return value;
    }

    private static ArrayNode parseArray(String value) {
        final var array = instance.arrayNode();
        for (final var item : value.split(",", -1))
            array.add(scalarAsJson(item));
        return array;
    }

    private static ObjectNode parseObject(String value) {
        final var tokens = value.split(",", -1);
        if (tokens.length % 2 != 0)
            throw new ParameterParsingException("is not a list of name,value pairs.");
        final var object = instance.objectNode();
        for (var i = 0; i < tokens.length; i += 2)
            object.set(tokens[i].trim(), scalarAsJson(tokens[i + 1]));
        return object;
    }

    private static ObjectNode parseExplodedObject(String value) {
        final var object = instance.objectNode();
        for (final var pair : value.split(",", -1)) {
            final var separator = pair.indexOf('=');
            if (separator < 0)
                throw new ParameterParsingException("is not a list of name=value pairs.");
            object.set(pair.substring(0, separator).trim(), scalarAsJson(pair.substring(separator + 1)));
        }
        return object;
    }

    private Parameter resolveRefs(Parameter p) {
        if(p.get$ref() != null) {
            p = api.getComponents().getParameters().get(getComponentLocalNameFromRef(p.get$ref()));
            if(p.getSchema().get$ref() != null)
                p.setSchema(api.getComponents().getSchemas().get(getComponentLocalNameFromRef(p.getSchema().get$ref())));
        }
        return p;
    }

    private boolean isPathParameter(Parameter p) {
        return p instanceof PathParameter;
    }
}
