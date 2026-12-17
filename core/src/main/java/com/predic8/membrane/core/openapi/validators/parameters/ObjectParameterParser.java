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

import com.fasterxml.jackson.databind.*;
import com.predic8.membrane.core.openapi.util.*;

import java.util.*;

import static com.predic8.membrane.core.openapi.validators.parameters.ParameterTokens.propertySchema;
import static com.predic8.membrane.core.openapi.validators.parameters.ParameterTokens.toJson;
import static java.net.URLDecoder.*;
import static java.nio.charset.StandardCharsets.*;

/**
 * Parser for form-style object parameters (non-exploded).
 *
 */
public class ObjectParameterParser extends AbstractParameterParser {

    @Override
    public JsonNode getJson() throws ParameterParsingException {
        var values = getValues();
        if (values == null || values.isEmpty())
            return FACTORY.objectNode();

        Deque<String> tokens = new ArrayDeque<>();

        Collections.addAll(tokens, values.getFirst().split(","));
        if (tokens.isEmpty()) {
            return FACTORY.objectNode();
        }
        if (tokens.size() == 1) {
            if ("null".equals(tokens.getFirst())) {
                return FACTORY.nullNode();
            }
            // foo= => interpret empty parameter as JSON null for object type
            if (tokens.getFirst().isEmpty()) {
                return FACTORY.nullNode();
            }
        }
        var obj = FACTORY.objectNode();

        var parameterSchema = OpenAPIUtil.resolveSchema(api, parameter);
        if (parameterSchema == null) {
                return FACTORY.objectNode();
        }
        while (!tokens.isEmpty()) {
            String fieldName = Optional.ofNullable(tokens.pollFirst()).orElse("").trim();
            if (fieldName.isEmpty()) continue;
            final var value = tokens.pollFirst();
            // A missing value is JSON null, whatever the schema, so that it cannot pass as the string "null"
            // Every field belongs to this parameter, so it is kept even if additionalProperties rejects it:
            // the object validator reports it.
            obj.set(fieldName, value == null ? FACTORY.nullNode() : toJson(api, propertySchema(api, parameterSchema, fieldName), decode(value, UTF_8)));
        }
        return obj;
    }

}