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

import com.predic8.membrane.core.openapi.model.Request;
import com.predic8.membrane.core.openapi.util.Utils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.parameters.RequestBody;

public class RequestBodyValidator extends AbstractBodyValidator {

    @Override
    public int getDefaultStatusCode() {
        return 400;
    }

    @Override
    public String getMessageName() {
        return "Request";
    }

    public RequestBodyValidator(OpenAPI api) {
        super(api);
    }

    @Override
    protected int getStatusCodeForWrongMediaType() {
        return 415;
    }

    /**
     * A missing body is an error only if the request body is declared {@code required: true}; {@code required}
     * defaults to {@code false}. See the Request Body Object in the OpenAPI specification, the same in 3.0, 3.1 and 3.2:
     * <a href="https://spec.openapis.org/oas/v3.2.0#request-body-object">OpenAPI 3.2.0, Request Body Object</a>
     */
    ValidationErrors validate(ValidationContext ctx, Request<?> request, Operation operation) {
        ValidationErrors errors = new ValidationErrors();
        if (operation.getRequestBody() == null) {
            if (!request.hasBody())
                return errors;
            else
                return errors.add(ctx.statusCode(400),"Request has a body although it shouldn't.");
        }

        final var requestBody = resolveRequestBody(operation.getRequestBody());
        // Checked first: whether the body is empty is only read where the result depends on it
        if (Boolean.TRUE.equals(requestBody.getRequired()) && !request.hasBody())
            return errors.add(ctx.statusCode(400), "Request body is required.");

        return errors.add(validateBodyInternal(ctx, request, requestBody.getContent()));
    }

    private RequestBody resolveRequestBody(RequestBody requestBody) {
        if (requestBody.getContent() != null)
            return requestBody;
        if (requestBody.get$ref() != null)
            return getRequestBodyFromSchema(requestBody.get$ref());
        throw new RuntimeException("Should not happen!");
    }

    private RequestBody getRequestBodyFromSchema(String ref) {
        return api.getComponents().getRequestBodies().get(Utils.getComponentLocalNameFromRef(ref));
    }
}