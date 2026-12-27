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

package com.predic8.membrane.core.interceptor.lang;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.lang.ExchangeExpression;
import com.predic8.membrane.core.lang.TemplateExchangeExpression;
import com.predic8.membrane.core.util.ExceptionUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.predic8.membrane.core.exceptions.ProblemDetails.internal;
import static com.predic8.membrane.core.interceptor.FlowController.recordAbortionReason;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.RESPONSE;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.util.text.SerializationFunction.TEXT_SERIALIZATION;
import static com.predic8.membrane.core.util.text.SerializationUtil.getSerialization;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * @description Sets the body of the current HTTP message to a static string or a computed expression.
 * SpEL template expressions are supported by default; Groovy, JsonPath, and XPath are also available.
 * For conditional output or loops, use the template interceptor instead.
 * See tutorials/getting-started/100-SetBody.yaml.
 * @topic 2. Enterprise Integration Patterns
 * @yaml
 * <pre><code>
 * api:
 *   port: 2000
 *   flow:
 *     - setBody:
 *         value: |
 *           Name: ${header.X-Name}
 *           Method: ${method}
 *           Path: ${path}
 *     - return:
 *         status: 200
 * </code></pre>
 */
@MCElement(name = "setBody")
public class SetBodyInterceptor extends AbstractExchangeExpressionInterceptor {

    private static final Logger log = LoggerFactory.getLogger(SetBodyInterceptor.class);

    protected String contentType;

    @Override
    public Outcome handleRequest(Exchange exc) {
        return handleInternal(exc, REQUEST);
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        return handleInternal(exc, RESPONSE);
    }

    private Outcome handleInternal(Exchange exchange, Flow flow) {
        var msg = exchange.getMessage(flow);
        try {
            // The value is typically set from YAML there we can assume UTF-8
            var result = exchangeExpression.evaluate(exchange, flow, Object.class);
            if (result == null) {
                result = "null";
            }
            if (result instanceof String s) {
                msg.setBodyContent(s.getBytes(UTF_8));
            } else {
                // Hope that all possibles return types are covered
                msg.setBodyContent(result.toString().getBytes(UTF_8));
            }
            if (contentType != null) {
                msg.getHeader().setContentType(contentType);
            }
            return CONTINUE;
        } catch (Exception e) {
            var root = ExceptionUtil.getRootCause(e);
            var message = "While evaluating expression %s: %s".formatted(expression, root.getMessage());
            log.info(message);

            recordAbortionReason(exchange, root);
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .title("Error evaluating expression!")
                    .internal("expression", expression)
                    .exception(root)
                    .stacktrace(false)
                    .buildAndSetResponse(exchange);
            return ABORT;
        }
    }

    protected ExchangeExpression getExchangeExpression() {
        return TemplateExchangeExpression.newInstance(this, language, expression,
                getSerialization(contentType).orElseGet(() -> {
            log.warn("Turning off escaping for 'setBody'. No escaping found for content type {}. To enable escaping set 'contentType' on setBody.", contentType);
            // TEXT_SERIALIZATION is only converting from object toString()
            return TEXT_SERIALIZATION;
        }));
    }

    /**
     * @description Body content to set, evaluated as a SpEL template expression by default.
     * The result is encoded as UTF-8 bytes.
     * @example Name: ${header.X-Name}
     */
    @MCAttribute
    public void setValue(String value) {
        this.expression = value;
    }

    public String getValue() {
        return expression;
    }

    @Override
    public String getDisplayName() {
        return "setBody";
    }

    @Override
    public String getShortDescription() {
        return "Sets the content of the HTTP message body to the expression: %s.".formatted(expression);
    }

    /**
     * @description Content-Type applied to the message after the body is written.
     * When set to a JSON media type, expression values are automatically escaped to prevent injection.
     * When omitted, no escaping is applied.
     * @example application/json
     */
    @MCAttribute
    public void setContentType(String contentType) {
        this.contentType = contentType;
    }

    public String getContentType() {
        return contentType;
    }
}
