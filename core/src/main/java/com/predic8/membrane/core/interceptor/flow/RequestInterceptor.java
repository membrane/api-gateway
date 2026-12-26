/* Copyright 2013 predic8 GmbH, www.predic8.com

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

import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.predic8.membrane.core.interceptor.FlowController.recordAbort;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.Set.REQUEST_FLOW;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;

/**
 * @description Interceptors are usually applied to requests and responses. By nesting interceptors into a
 * &lt;request&gt; Element you can limit their application to requests only.
 * @topic 1. Proxies and Flow
 */
@MCElement(name = "request", component = false, noEnvelope = true)
public class RequestInterceptor extends AbstractFlowWithChildrenInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RequestInterceptor.class);

    public RequestInterceptor() {
        name = "request interceptor";
        setAppliedFlow(REQUEST_FLOW);
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        // The behavior here differs from FlowController. Here after RETURN
        // the previous interceptors inside <request> should not execute
        // handleResponse().
        for (Interceptor i : getFlow()) {
            if (!i.handlesRequests())
                continue;
            log.debug("Invoking handler: {} on exchange: {}", i.getDisplayName(), exc);
            try {
                Outcome o = i.handleRequest(exc);
                if (o == ABORT)
                    recordAbort(exc, i, REQUEST);
                // Get out on RETURN and ABORT
                if (o != CONTINUE)
                    return o;
            } catch (Exception e) {
                createProblemDetails(REQUEST, i, exc, e);
                return ABORT;
            }
        }
        return CONTINUE;
    }
}
