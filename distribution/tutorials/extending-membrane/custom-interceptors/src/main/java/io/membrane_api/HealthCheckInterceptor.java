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
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.transport.http.HttpClient;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.TimerTask;

import static com.predic8.membrane.core.http.Request.METHOD_HEAD;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;

/**
 * Shows how to call other resources with an HTTP client and how to schedule a task with a timer.
 * Checks a backend periodically and answers with 503 while it is down.
 * <p>
 * This is only an example of how to use the internal components of Membrane. Before you use it in
 * production, consider how to protect it against a server that blocks the timer thread, e.g. by
 * sending its response very slowly. The timeouts below limit only the connect and each single read,
 * not the whole check. You could run the check in a thread of its own and limit its total time.
 */
public class HealthCheckInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(HealthCheckInterceptor.class);

    private static final int INTERVAL = 2_000; // ms
    private static final int TIMEOUT = 1_000; // ms

    // Set from the properties in the YAML file
    private String url;

    private HttpClient client;

    // Written by the timer thread and read by the threads that serve requests. Without volatile,
    // these threads might not see a change.
    // Until the first check, the backend is assumed to be up.
    private volatile boolean up = true;

    @Override
    public void init() {
        super.init();
        // The HTTP client and the timer are components of the router, too
        client = getRouter().getHttpClientFactory().createClient(createClientConfiguration());
        getRouter().getTimerManager().schedulePeriodicTask(new TimerTask() {
            @Override
            public void run() {
                check();
            }
        }, INTERVAL, "Health check");
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        if (up)
            return CONTINUE;
        exc.setResponse(Response.serviceUnavailable("The backend is down.").build());
        return RETURN;
    }

    private void check() {
        var wasUp = up;
        up = isUp();
        if (up)
            log.info("{} is up.", url);
        else if (wasUp)
            log.info("{} is down.", url);
    }

    private boolean isUp() {
        // An exception must not leave the task, it would stop the timer
        try {
            // The status is enough. The response to a HEAD request has no body that must be read.
            var exc = get(url).method(METHOD_HEAD).buildExchange();
            client.call(exc);
            return exc.getResponse().isOk();
        } catch (Exception e) {
            log.debug("Health check of {} failed.", url, e);
            return false;
        }
    }

    /**
     * All tasks of the router share one timer thread. With the timeouts, a backend that does not
     * answer blocks it only briefly.
     */
    private static HttpClientConfiguration createClientConfiguration() {
        var cfg = new HttpClientConfiguration();
        cfg.getRetryHandler().setRetries(0);
        cfg.getConnection().setTimeout(TIMEOUT);
        cfg.getConnection().setSoTimeout(TIMEOUT);
        return cfg;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }
}
