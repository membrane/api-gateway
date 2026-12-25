/* Copyright 2009, 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.shutdown;

import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;

import static com.predic8.membrane.core.exceptions.ProblemDetails.security;
import static com.predic8.membrane.core.exceptions.ProblemDetails.problemDetails;
import static com.predic8.membrane.core.http.Header.ALLOW;
import static com.predic8.membrane.core.http.Request.METHOD_POST;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.util.HttpUtil.isCrossOrigin;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;

/**
 * @description Stops the router when it receives a POST request, e.g. to take one instance of a cluster out of
 * service. It answers 202 Accepted and starts the shutdown 100 ms later, so that the response can still be sent.
 * Running exchanges are given time to finish before their connections are closed.
 * <p>
 * Other methods are answered with 405 and cross-origin requests from a browser with 403. Only the first request
 * starts a shutdown: later ones, and requests while the router is not running, are answered with 503.
 * </p>
 * <p>
 * The JVM exits only when Membrane was started from the command line, e.g. by <code>membrane.sh</code>,
 * <code>membrane.cmd</code> or the container image. The plugin has no access control of its own: put authentication
 * in front of it, e.g. <code>basicAuthentication</code>.
 * </p>
 * @yaml
 * <pre><code>
 * api:
 *   port: 2000
 *   path:
 *     uri: /admin/shutdown
 *   flow:
 *     - basicAuthentication:
 *         users:
 *           - username: admin
 *             password: secret
 *     - shutdown: {}
 * </code></pre>
 * @topic 9. Misc
 */
@MCElement(name="shutdown")
public class ShutdownInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(ShutdownInterceptor.class);

    private static final long DELAY_MILLIS = 100;

    /**
     * Set by the first request that starts a shutdown, so that a second one does not stop the router again while
     * the first stop is still running.
     */
    private final AtomicBoolean shutdownStarted = new AtomicBoolean();

    public ShutdownInterceptor() {
        name = "shutdown interceptor";
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        if (!exc.getRequest().isPOSTRequest()) {
            exc.setResponse(Response.methodNotAllowed().header(ALLOW, METHOD_POST).build());
            return RETURN;
        }
        if (isCrossOrigin(exc)) {
            log.info("Rejected cross-origin shutdown request from {}.", escapeControlCharsForLog(exc.getRemoteAddrIp()));
            security(isProduction(), getDisplayName())
                    .status(403)
                    .title("Cross-origin requests may not shut down the router.")
                    .buildAndSetResponse(exc);
            return RETURN;
        }
        if (!shutdownStarted.compareAndSet(false, true)) {
            serviceUnavailable(exc, "Router shutdown is already in progress.");
            return RETURN;
        }
        // Checked while holding the trigger: a stop that finished before it was taken has already cleared the
        // running state, so this request cannot stop the router a second time.
        if (!getRouter().isRunning()) {
            shutdownStarted.set(false);
            serviceUnavailable(exc, "Router is not running.");
            return RETURN;
        }

        log.info("Router shutdown requested by {}.", escapeControlCharsForLog(exc.getRemoteAddrIp()));
        try {
            Thread.ofPlatform().name("membrane-shutdown").start(this::stopRouterDelayed);
        } catch (Throwable t) {
            shutdownStarted.set(false); // No worker owns the trigger, so a later request may try again.
            throw t;
        }
        exc.setResponse(Response.accepted().body("Router shutdown procedure was started.").build());
        return RETURN;
    }

    private void stopRouterDelayed() {
        var interrupted = false;
        try {
            Thread.sleep(DELAY_MILLIS); // Give the response to the shutdown request time to be sent.
        } catch (InterruptedException e) {
            interrupted = true;
        }
        // Stop with the interrupt flag cleared: a set flag would cut short the wait for running exchanges.
        try {
            getRouter().stop();
        } catch (RuntimeException e) {
            log.error("Router shutdown failed.", e);
        } finally {
            // Released only after stop() has returned or thrown, so a retry can't overlap with this stop.
            shutdownStarted.set(false);
        }
        if (interrupted)
            Thread.currentThread().interrupt();
    }

    private void serviceUnavailable(Exchange exc, String title) {
        problemDetails("shutdown", isProduction())
                .status(503)
                .title(title)
                .component(getDisplayName())
                .buildAndSetResponse(exc);
    }

    private boolean isProduction() {
        return getRouter().getConfiguration().isProduction();
    }

    @Override
    public String getShortDescription() {
        return "Triggers Membrane to initiate a shutdown.";
    }

    @Override
    public String getLongDescription() {
        return "Triggers Membrane to initiate a shutdown on a POST request.<br/>" +
                "Note that the shutdown is triggered asynchronously after 100ms to allow the shutdown HTTP request to be completed successfully.<br/>" +
                "Also note that the shutdown is not immediate, but pending HTTP Exchanges are given a grace period to complete " +
                "(see the <code>forceSocketCloseOnHotDeployAfter</code> setting of the transport).";
    }
}
