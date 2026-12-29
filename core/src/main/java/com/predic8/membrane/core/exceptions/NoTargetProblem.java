/*
 *  Copyright 2026 predic8 GmbH, www.predic8.com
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

package com.predic8.membrane.core.exceptions;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.proxies.AbstractServiceProxy;

import static com.predic8.membrane.core.exceptions.ProblemDetails.internal;
import static com.predic8.membrane.core.util.URLParamUtil.uriForLog;

/**
 * Problem details for an API whose flow ended without a response although it has no target to send the request to.
 */
public final class NoTargetProblem {

    private NoTargetProblem() {}

    /**
     * @param proxy the API without a target. With internal routing that is not the proxy the client called.
     */
    public static ProblemDetails noTarget(final boolean production, final String component, final Exchange exchange, final AbstractServiceProxy proxy) {
        return internal(production, component)
                .title("No target configured")
                .addSubSee("no-target")
                .internal("proxy", proxy.getName())
                .internal("url", uriForLog(exchange.getRequest().getUri()))
                .detail("The flow of %s ended without a response, and there is no target to send the request to. End the flow with 'return' or configure a 'target' with a 'url' or 'host'."
                        .formatted(proxy.getName()));
    }
}
