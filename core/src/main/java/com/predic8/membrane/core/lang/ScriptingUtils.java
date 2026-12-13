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

package com.predic8.membrane.core.lang;

import static com.predic8.membrane.core.util.json.JsonReadLimits.limited;
import com.predic8.membrane.core.util.json.JsonReadLimits.Limited;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.HeaderMap;
import com.predic8.membrane.core.http.LazyCookieMap;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.interceptor.Interceptor.Flow;
import com.predic8.membrane.core.lang.groovy.GroovyBuiltInFunctions;
import com.predic8.membrane.core.lang.groovy.PathParametersMap;
import com.predic8.membrane.core.openapi.serviceproxy.APIProxy;
import com.predic8.membrane.core.openapi.serviceproxy.APIProxyKey;
import com.predic8.membrane.core.openapi.util.UriTemplate;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.util.text.SerializationFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;

import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.RESPONSE;
import static com.predic8.membrane.core.util.FileUtil.readInputStream;
import static com.predic8.membrane.core.util.URLParamUtil.getParams;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static java.util.Collections.emptyMap;

public class ScriptingUtils {

    private static final Logger log = LoggerFactory.getLogger(ScriptingUtils.class.getName());

    private static final Limited<ObjectMapper> om = limited(ObjectMapper::new);

    public static final String BINDING = "fn";

    /**
     * @param interceptor the interceptor that runs the script, e.g. for its router and xmlConfig
     */
    public static Map<String, Object> createParameterBindings(Interceptor interceptor, Exchange exc, Flow flow, boolean includeJsonObject, SerializationFunction serialization) {
        final var router = interceptor.getRouter();

        var msg = exc.getMessage(flow);

        Map<String, Object> params = new HashMap<>();

        params.put("spring", router.getBeanFactory());
        params.put("registry", router.getRegistry());

        // support both
        params.put("exc", exc);
        params.put("exchange", exc);
        params.put("flow", flow);

        // Null check is needed cause there are tests that don't set a request
        if (exc.getRequest() != null) {
            params.put("method", exc.getRequest().getMethod());
            params.put("path", exc.getRequest().getUri());
        }

        params.put("request", exc.getRequest());

        if (flow == REQUEST) {
            bindQueryParams(params, router, exc);
        } else if (flow == RESPONSE) {
            bindResponse(params, exc.getResponse());
        }

        bindMessage(params, msg);
        // Without a message json is bound to null like the other message variables, whether requested or not
        if (includeJsonObject || msg == null) {
            bindJson(params, msg);
        }

        bindProperties(params, exc);

        params.put("pathParam", new PathParametersMap(exc));

        // "fn" is the special key used to set the Groovy Binding.
        // The Groovy Binding allows function invocation in Groovy scripts with ${functionname()} .
        params.put(BINDING, new GroovyBuiltInFunctions(exc, flow, interceptor, params) {
            @Override
            public Object escape(Object o) {
                return serialization.apply(o);
            }
        });

        return params;
    }

    private static void bindQueryParams(Map<String, Object> params, Router router, Exchange exc) {
        try {
            final var qParams = getParams(router.getConfiguration().getUriFactory(), exc);
            params.put("params", qParams);
            params.put("param", qParams);
        } catch (Exception e) {
            log.info("Cannot parse query parameter from {}", escapeControlCharsForLog(exc.getRequest().getUri()));
        }
    }

    private static void bindResponse(Map<String, Object> params, Response response) {
        params.put("response", response);
        // No response yet, e.g. in an abort flow after the request flow was aborted
        params.put("statusCode", response != null ? response.getStatusCode() : null);
    }

    /**
     * Binds null without a message, e.g. no response in an abort flow, so a script can test for it instead of failing
     * on an undefined variable
     */
    private static void bindMessage(Map<String, Object> params, Message msg) {
        params.put("message", msg);
        params.put("body", msg != null ? new LazyBody(msg) : null);
        final var headerMap = msg != null ? new HeaderMap(msg.getHeader()) : null;
        params.put("header", headerMap);
        params.put("headers", headerMap);
        final var cookieMap = msg != null ? new LazyCookieMap(msg.getHeader()) : null;
        params.put("cookie", cookieMap);
        params.put("cookies", cookieMap);
    }

    /**
     * Binds null without a message, leaves json unbound if the body is no JSON
     */
    private static void bindJson(Map<String, Object> params, Message msg) {
        if (msg == null) {
            params.put("json", null);
            return;
        }
        try {
            log.debug("Parsing body as JSON for scripting plugins");
            try (final var body = msg.getBodyAsStreamDecoded()) {
                params.put("json", om.get().readValue(readInputStream(body), Object.class));
            }
        } catch (Exception e) {
            log.info("Can't parse body as JSON: {}", e.getMessage());
        }
    }

    private static void bindProperties(Map<String, Object> params, Exchange exc) {
        /*
          properties does not work in Groovy based Template Interceptor!
          Reason: properties is a special built-in property in Groovy. Every Groovy object has a properties property
          that returns a Map of all the object's properties.
          But it can be accessed in Groovy Interceptor
          Decision: Keep it but change examples to use property, even for spel, ..
         */
        params.put("properties", exc.getProperties());

        // Also expose properties unter props and property
        params.put("props", exc.getProperties());
        params.put("property", exc.getProperties());

        // Shortcut for 'for' loops
        params.put("it", exc.getProperty("it"));
    }

    public static Map<String, String> extractPathParameters(Exchange exchange) {
        if (!(exchange.getProxy() instanceof APIProxy ap))
            return emptyMap();

        // Match the same path as routing does, see RuleManager.getMatchingRule(), otherwise a path like "/products//42"
        // selects the API for "/products/{id}" but yields no "id"
        final var path = exchange.getRequest().getRoutingPath();
        final var parameters = ap.getKey() instanceof APIProxyKey key
                ? key.matchPathTemplate(path)
                : UriTemplate.of(ap.getPath().getUri(), ap.getPath().isRegExp()).match(path); // APIProxy not initialized yet
        if (parameters.isPresent())
            return new HashMap<>(parameters.get()); // Make lazy!

        // Log does only show up if path parameters are used in an expression
        log.info("No path parameters extracted: uriTemplate {}, path {}", ap.getPath().getUri(), path);
        return emptyMap();
    }

}
