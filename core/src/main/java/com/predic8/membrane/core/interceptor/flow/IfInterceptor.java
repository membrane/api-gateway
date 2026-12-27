/* Copyright 2014 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.interceptor.flow;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.annot.Required;
import com.predic8.membrane.core.config.xml.XmlConfig;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.XMLSupport;
import com.predic8.membrane.core.lang.ExchangeExpression;
import com.predic8.membrane.core.lang.ExchangeExpression.Language;
import com.predic8.membrane.core.lang.ExchangeExpressionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

import static com.predic8.membrane.core.interceptor.FlowController.recordAbortionReason;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.RESPONSE;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.lang.ExchangeExpression.Language.SPEL;
import static com.predic8.membrane.core.lang.ExchangeExpression.expression;
import static com.predic8.membrane.core.util.ExceptionUtil.getRootCause;

/**
 * @description <p>
 * if allows conditional execution of nested interceptors.
 * </p>
 * <p>See <a href="https://github.com/membrane/api-gateway/blob/master/distribution/tutorials/advanced/50-if.yaml">tutorials/advanced/50-if.yaml</a>.</p>
 * @yaml <pre><code>
 * if:
 *   test: method == 'POST'
 *   language: SpEL
 *   flow:
 *     - log: {} # nested plugins here
 *   else:
 *     - return: {}
 * </code></pre>
 * @topic 1. Proxies and Flow
 */
@MCElement(name = "if")
public class IfInterceptor extends AbstractFlowWithChildrenInterceptor implements XMLSupport {
    private static final Logger log = LoggerFactory.getLogger(IfInterceptor.class);

    private String test;
    private Language language = SPEL;

    private ExchangeExpression exchangeExpression;
    private XmlConfig xmlConfig;

    private List<Interceptor> elseFlow = new ArrayList<>();

    public IfInterceptor() {
        name = "if";
    }

    @Override
    public void init() {
        super.init();
        initElse();
        exchangeExpression = expression(this, language, test);
    }

    private void initElse() {
        elseFlow.forEach(i -> i.init(router, proxy));
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        return handleInternal(exc, REQUEST);
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        return handleInternal(exc, RESPONSE);
    }

    private Outcome handleInternal(Exchange exc, Flow flow) {
        boolean result;
        try {
            result = exchangeExpression.evaluate(exc, flow, Boolean.class);
        } catch (ExchangeExpressionException e) {
            recordAbortionReason(exc, getRootCause(e));
            e.problemDetails(router.getConfiguration().isProduction(), getDisplayName(), exc)
                    .title("Error evaluating expression on exchange.")
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (NullPointerException npe) {
            // Expression evaluated to null and can't be converted to boolean
            // We assume that null is false
            log.debug("Expression {} returned null and is therefore interpreted as false", test);
            result = false;
        }
       log.debug("Expression {} evaluated to {}.", test, result);

        if (!result) {
            return invokeFlowHandlers(exc, flow, elseFlow);
        }
        return invokeFlowHandlers(exc, flow, getFlow());
    }

    private Outcome invokeFlowHandlers(Exchange exc, Flow flow, List<Interceptor> interceptors) {
        return switch (flow) {
            case REQUEST -> getFlowController().invokeRequestHandlers(exc, interceptors);
            case RESPONSE -> getFlowController().invokeResponseHandlers(exc, interceptors);
            default -> throw new RuntimeException("Should never happen");
        };
    }

    public Language getLanguage() {
        return language;
    }

    /**
     * @description Language of the 'test' condition
     * @default SpEL
     * @example SpEL, groovy, jsonpath, xpath
     */
    @MCAttribute
    public void setLanguage(Language language) {
        this.language = language;
    }

    public String getTest() {
        return test;
    }

    /**
     * @description Condition to be tested
     * <p>XPath and JSONPath query the body. An empty body, or one of another media type, is evaluated as an
     * empty document: <code>/a</code> is false and <code>not(/a)</code> is true. A body that should be XML or JSON
     * but does not parse is rejected with 400 (request) or 502 (response).</p>
     * <p>In XPath, a comparison with a missing element is false for both <code>=</code> and <code>!=</code>. To
     * reject anything but a given value, write <code>not(/a = 'admin')</code> rather than <code>/a != 'admin'</code>.</p>
     * @example <ul><li>request.isJSON()</li><li>params['limit'] >= 0</li><li>statusCode matches '[45]\d\d'</li></ul>
     */
    @Required
    @MCAttribute
    public void setTest(String test) {
        this.test = test;
    }

    @Override
    public String getShortDescription() {
        StringBuilder ret = new StringBuilder("if (%s) {".formatted(test));
        for (Interceptor i : getFlow()) {
            ret.append("<br/>&nbsp;&nbsp;&nbsp;&nbsp;").append(i.getDisplayName());
        }
        ret.append("<br/>}");
        return ret.toString();
    }

    /**
     * @description XML configuration, e.g. namespace declarations for XPath expressions used in <code>test</code>.
     */
    @Override
    @MCChildElement(allowForeign = true,order = 10)
    public void setXmlConfig(XmlConfig xmlConfig) {
        this.xmlConfig = xmlConfig;
    }

    @Override
    public XmlConfig getXmlConfig() {
        return xmlConfig;
    }

    /**
     * @description Plugins to run when <code>test</code> evaluates to false, instead of the main flow.
     */
    @MCChildElement(order = 100)
    public void setElse(List<Interceptor> elseFlow) {
        this.elseFlow = elseFlow;
    }

    public List<Interceptor> getElseInterceptor() {
        return elseFlow;
    }
}