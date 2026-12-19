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
import com.fasterxml.jackson.databind.node.*;

import java.util.stream.*;

import static com.predic8.membrane.core.openapi.util.OpenAPIUtil.resolveSchema;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.itemSchema;
import static com.predic8.membrane.core.openapi.util.SchemaUtil.resolveRef;
import static com.predic8.membrane.core.openapi.validators.parameters.ParameterTokens.toJson;
import static java.net.URLDecoder.decode;
import static java.nio.charset.StandardCharsets.*;

public abstract class AbstractArrayParameterParser extends AbstractParameterParser {

    protected abstract Stream<String> getItems();

    @Override
    public JsonNode getJson() throws ParameterParsingException {
        ArrayNode an = FACTORY.arrayNode();
        Stream<String> items = getItems();
        // e.g. foo=null
        if (items == null) {
            return an.add(FACTORY.nullNode()); // Put null in an array, cause the OpenAPI wants an array.
        }
        final var schema = resolveRef(api, resolveSchema(api, parameter));
        final var tokens = items.toList();
        for (var i = 0; i < tokens.size(); i++)
            an.add(toJson(api, schema == null ? null : itemSchema(schema, i), decode(tokens.get(i), UTF_8)));
        return an;
    }

}
