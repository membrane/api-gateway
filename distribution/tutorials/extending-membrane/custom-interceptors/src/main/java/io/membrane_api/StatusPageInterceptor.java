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

package io.membrane_api;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.proxies.RuleManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static java.lang.System.nanoTime;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

/**
 * Answers with the uptime and the names of all APIs.
 */
public class StatusPageInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(StatusPageInterceptor.class);

    private long started;
    private RuleManager ruleManager;

    /**
     * Called once at startup, before the first request.
     */
    @Override
    public void init() {
        super.init();
        started = nanoTime();
        // The router gives access to the components of Membrane. The RuleManager knows all APIs.
        // For all components see:
        // https://github.com/membrane/api-gateway/blob/master/core/src/main/java/com/predic8/membrane/core/router/MainComponents.java
        ruleManager = getRouter().getRuleManager();
        log.info("Status page is served by '{}'.", getProxy().getName());
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        // See ResponseBuilder for more methods, e.g. for other status codes and body types:
        // https://github.com/membrane/api-gateway/blob/master/core/src/main/java/com/predic8/membrane/core/http/Response.java
        exc.setResponse(Response.ok()
                .header("X-Hello", "Hello from the status page!")
                .dontCache()
                .json(createStatus())
                .build());
        return RETURN; // Skips the rest of the flow and the backend
    }

    private String createStatus() {
        var status = JsonNodeFactory.instance.objectNode();
        status.put("uptimeSeconds", NANOSECONDS.toSeconds(nanoTime() - started));
        var apis = status.putArray("apis");
        ruleManager.getRules().forEach(api -> apis.add(api.getName()));
        return status.toString();
    }
}
