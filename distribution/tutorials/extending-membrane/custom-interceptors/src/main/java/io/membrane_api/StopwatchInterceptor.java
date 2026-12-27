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

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;

import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static java.lang.System.nanoTime;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

/**
 * Measures how long the rest of the flow and the backend take.
 */
public class StopwatchInterceptor extends AbstractInterceptor {

    private static final String START = "stopwatch.start";

    /**
     * On the way to the backend.
     */
    @Override
    public Outcome handleRequest(Exchange exc) {
        // One instance serves all requests in parallel. A field would be overwritten by the
        // next request, so the start time is stored in the exchange.
        exc.setProperty(START, nanoTime());
        return CONTINUE;
    }

    /**
     * On the way back to the client.
     */
    @Override
    public Outcome handleResponse(Exchange exc) {
        var duration = nanoTime() - exc.getProperty(START, Long.class);
        exc.getResponse().getHeader().setValue("X-Duration", NANOSECONDS.toMillis(duration) + " ms");
        return CONTINUE;
    }
}
