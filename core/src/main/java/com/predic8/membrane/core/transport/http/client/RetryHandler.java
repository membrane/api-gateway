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

package com.predic8.membrane.core.transport.http.client;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.MalformedHeaderException;
import com.predic8.membrane.core.http.TooManyHeaderFieldsException;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.transport.http.ConnectTimeoutException;
import com.predic8.membrane.core.transport.http.EOFWhileReadingFirstLineException;
import com.predic8.membrane.core.transport.http.LineTooLongException;
import com.predic8.membrane.core.transport.http.NoResponseException;
import com.predic8.membrane.core.transport.http2.HeaderListTooLargeException;
import com.predic8.membrane.core.transport.http2.StreamNotProcessedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLHandshakeException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.*;
import java.nio.ByteBuffer;
import java.security.cert.CertificateException;
import java.util.Objects;
import java.util.Set;

import static com.predic8.membrane.core.transport.http.HttpClientStatusEventBus.reportException;
import static com.predic8.membrane.core.transport.http.HttpClientStatusEventBus.reportStatusCode;
import static com.predic8.membrane.core.util.HttpUtil.MAX_LINE_LENGTH;
import static com.predic8.membrane.core.util.HttpUtil.isIdempotent;
import static com.predic8.membrane.core.util.URLParamUtil.uriForLog;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static java.lang.Thread.sleep;
import static java.nio.charset.StandardCharsets.ISO_8859_1;

/**
 * @description Retries a request to the backend when the connection fails or the server answers with a
 *              status code that is worth another attempt. The initial call is followed by a
 *              configurable number of further attempts.
 *              <p>
 *              With several backend nodes each attempt goes to the next node, so a failing node is
 *              skipped straight away. The delay applies only to a target with a single node, where it
 *              grows exponentially between attempts. Attempts spread over several nodes follow each
 *              other without a delay.
 *              </p>
 *              <p>
 *              A retry follows a connection or IO error and HTTP 408, and optionally HTTP 500, 502,
 *              503, 504 and 507. Methods that are not idempotent, such as POST and PATCH, are not
 *              repeated once the request may have reached the server.
 *              </p>
 * @yaml <pre><code>
 * configuration:
 *   httpClientConfig:
 *     retries:
 *       retries: 3
 *       delay: 500
 *       failOverOn5XX: true
 * </code></pre>
 */
@MCElement(name = "retries", component = false)
public class RetryHandler {

    private static final Logger log = LoggerFactory.getLogger(RetryHandler.class);

    private int retries = 2;

    /**
     * Initial delay before the 1st retry (ms). Multiplied by {@link #backoffMultiplier} for each
     * further attempt. Only applied when the target has a single node.
     */
    private int delay = 100;

    /**
     * Factor applied to {@link #delay} after every retry attempt.
     */
    private double backoffMultiplier = 2;

    /**
     * Retry on HTTP 5xx (only 500, 502, 503, 504, 507) when <code>true</code>,
     * but only for idempotent methods. POST, PATCH and CONNECT will not be retried.
     */
    private boolean failOverOn5XX = false;

    /**
     * Retry on {@link ConnectTimeoutException}, the timeout Membrane itself detects while establishing
     * the connection. Safe for any request method, because no part of the request was sent. Unlike a
     * read timeout, this cannot have changed state on the server.
     * <p>
     * A connect that runs into the operating system's own timeout arrives as a
     * {@link java.net.ConnectException} instead and is governed by {@link #retryOnConnectFailure}.
     */
    private boolean retryOnConnectTimeout = true;

    /**
     * Retry on {@link java.net.ConnectException}, which the JDK raises for every connect that did not
     * come up: refused, host unreachable, or timed out in the operating system. Safe for any request
     * method for the same reason as {@link #retryOnConnectTimeout}: no part of the request reached the
     * server. Such a failure is not necessarily permanent - a full accept queue answers with a reset on
     * some platforms - so the next attempt can succeed against the very same node.
     */
    private boolean retryOnConnectFailure = true;

    private static final Set<Integer> RETRYABLE_5XX = Set.of(500, 502, 503, 504, 507);

    /**
     * Whether {@link #executeWithRetries(Exchange, RetryableCall)} can send the request more than once.
     * Callers writing the request to the wire have to retain the body in that case, otherwise the
     * replay has nothing left to send.
     *
     * @return true if at least one retry attempt follows the initial call
     */
    public boolean isRetryPossible() {
        return retries > 0;
    }

    /**
     * Execute the given {@link RetryableCall} applying the retry logic configured in this handler.
     *
     * @param exc  current exchange
     * @param call operation to run (lambda/functional interface)
     * @throws Exception last encountered exception if all attempts fail
     */
    public void executeWithRetries(Exchange exc, RetryableCall call) throws Exception {
        Exception exceptionInLastCall = null;
        double currentDelay = delay;
        for (int attempt = 0; attempt <= retries; attempt++) {
            var dest = getDestination(exc, attempt);
            log.debug("Attempt #{} from #{} to {}", attempt, retries + 1, dest);
            exc.setUsedDestination(dest);
            try {
                if (call.execute(exc, dest, attempt)) {
                    reportStatusCode(exc, dest, exc.getResponse().getStatusCode());
                    return;
                }
                int statusCode = getStatusCode(exc);
                String method = exc.getRequest().getMethod();
                if (!shouldRetry(statusCode) || !isIdempotent(method)) {
                    log.debug("{} with status code {}. No retry.",method, statusCode);
                    reportStatusCode(exc, dest, statusCode);
                    return;
                }
                // Whoever cancelled the call does not want another attempt. The response is the outcome of the call.
                if (Thread.currentThread().isInterrupted()) {
                    log.debug("Call to {} was interrupted. No retry after status code {}.", dest, statusCode);
                    reportStatusCode(exc, dest, statusCode);
                    return;
                }
                // This attempt answered with a response rather than an exception, so an exception from
                // an earlier attempt is no longer the outcome of the last call. E.g.:
                // 1. attempt #0 fails with a SocketException, which is retryable for a GET
                // 2. attempt #1 answers 503
                // The caller gets the 503 of the last attempt, not the exception of the first one.
                exceptionInLastCall = null;
            } catch (Exception e) {
                // Refused locally, as the request header fields exceed the node's limit: nothing was sent, so it says
                // nothing about the node's health, and must not change the routing for other requests.
                final var nodeFailure = !(e instanceof HeaderListTooLargeException);
                if (nodeFailure)
                    reportException(exc, e, dest);
                log.debug("Exception in retry #{}", attempt, e);
                exceptionInLastCall = e;

                if (shouldAbortRetries(exc, e, dest, attempt)) {
                    log.debug("Aborting retry #{} due to {}", attempt, e.getMessage());
                    throw e;
                }

                log.debug("Retryable failure on attempt #{} to {}: {}", attempt, dest, e.getMessage());
                if (nodeFailure && exc.getNodeStatusTracker() != null)
                    exc.getNodeStatusTracker().trackNodeException(attempt, e);
            }
            if (attempt < retries) {
                delayBetweenCalls(exc, currentDelay);
                currentDelay *= backoffMultiplier;
            }
        }

        if (exceptionInLastCall != null)
            throw exceptionInLastCall;

        // The last attempt returned a retryable status. Its response is what the caller gets, so that
        // is the status to report.
        reportStatusCode(exc, getDestination(exc, retries), getStatusCode(exc));
    }

    private static int getStatusCode(Exchange exc) {
        return exc.getResponse() == null ? 0 : exc.getResponse().getStatusCode();
    }

    /**
      * Decides if an HTTP status warrants a retry under current settings.
      * Rules:
      * - 408: always retry.
      * - 5xx: retry if {@link #failOverOn5XX} is true and status ∈ {500, 502, 503, 504, 507}.
      *
      * @param statusCode HTTP response status code
      * @return true if a retry should be attempted, false otherwise
      */
    private boolean shouldRetry(int statusCode) {
        // Used to timeout preconnections. The client can try again and hope for a new  connection
        // See <a href="https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Status/408">408 Request Timeout</a>
        if (statusCode == 408) {
            return true;
        }

        if (statusCode < 500 || !failOverOn5XX) {
            return false;
        }

        // Retry, maybe the next node can serve the request
        // 501 Not Implemented: pointless to repeat
        return RETRYABLE_5XX.contains(statusCode);
    }

    private boolean shouldAbortRetries(Exchange exc, Exception e, String dest, int attempt) {
        log.debug("Checking if call should abort immediately. Exception {}", e.getMessage());
        // Whoever cancelled the call does not want another attempt, whatever the exception is: interrupting a virtual
        // thread closes the socket it is blocked on, and waiting for an HTTP/2 response throws an InterruptedException,
        // which clears the interrupt flag.
        if (e instanceof InterruptedException || Thread.currentThread().isInterrupted()) {
            log.debug("Call to {} was interrupted.", dest);
            return true;
        }
        // The request body could not be read, e.g. the client stopped sending or it exceeded a limit. Its
        // failure is recorded, so another attempt would only send the request header fields again.
        if (e instanceof ReadingBodyException rbe && rbe.belongsTo(exc.getRequest())) {
            log.debug("Request body could not be read: {}", e.getMessage());
            return true;
        }
        // The response has invalid framing, a transfer coding Membrane does not decode, too many header
        // fields or a line that is too long. The node would answer the same way again, so only a node not yet
        // asked is worth a try. Nodes are taken round-robin, so after attempt #(nodes - 1) every node has been
        // asked. The request has been processed, so a retry is only safe for an idempotent method.
        if (e instanceof MalformedHeaderException || e instanceof TooManyHeaderFieldsException || e instanceof LineTooLongException) {
            // Logged here rather than by the caller, which does not know the node of the failed attempt.
            if (e instanceof TooManyHeaderFieldsException)
                log.warn("Backend {} returned a response with too many header fields: {}", uriForLog(dest), e.getMessage());
            else if (e instanceof LineTooLongException)
                log.warn("Backend {} returned a response with a line of {} characters or more.", uriForLog(dest), MAX_LINE_LENGTH);
            else
                log.debug("{} sent a malformed response: {}", dest, e.getMessage());
            return !isIdempotent(exc.getRequest().getMethod()) || attempt + 1 >= exc.getDestinations().size();
        }
        // switch with throwable is only possible in Java 21 with preview features
        if (e instanceof MalformedURLException || e instanceof URISyntaxException) {
            log.debug("URI {} caused: {}", dest, e);
            return true;
        }
        // The connection was refused, so nothing was sent and no state was changed on the server.
        // Retrying is safe for any method, including POST. Has to be checked before SocketException,
        // which it extends.
        if (e instanceof ConnectException) {
            log.debug("Connection to {} refused.", dest);
            return !retryOnConnectFailure;
        }
        // The connection was never established, so nothing was sent and no state was changed on the
        // server. Retrying is safe for any method. Causes: dropped SYN, host unreachable, a TLS
        // handshake that did not complete in time. Has to be checked before SocketTimeoutException,
        // which it extends.
        if (e instanceof ConnectTimeoutException) {
            log.debug("Connection to {} timed out before it was established.", dest);
            return !retryOnConnectTimeout;
        }
        // The backend announced that it did not process the request, e.g. with an HTTP/2 GOAWAY (RFC 9113 §8.7).
        // Retrying is safe for any method.
        if (e instanceof StreamNotProcessedException) {
            log.debug("{} did not process the request: {}", dest, e.getMessage());
            return false;
        }
        // The request header fields exceed the limit the backend announced, so the request was not sent. Another node
        // may accept them, but the same node would refuse them again. Safe for any method.
        if (e instanceof HeaderListTooLargeException) {
            log.warn("Request to {} not sent: {}", uriForLog(dest), e.getMessage());
            return attempt + 1 >= exc.getDestinations().size();
        }
        // The socket read took too long and exceeded the configured timeout. No data was received
        // from the server in time, but the request may already have been processed.
        // Causes: Server is overloaded, network latency or drop
        if (e instanceof SocketTimeoutException) {
            log.debug("Connection to {} timed out.", dest);
            return !isIdempotent(exc.getRequest().getMethod()) || !hasMultipleNodes(exc);
        }
        // Low-level TCP error, e.g., during write or read.
        if (e instanceof SocketException) {
            // A SocketException does not always carry a message, e.g. when the socket was closed while
            // it was read. Such a case falls through to the "unknown condition" branch below.
            String message = Objects.requireNonNullElse(e.getMessage(), "");
            if (message.contains("abort")) {
                log.debug("Connection to {} was aborted externally.", dest);
            } else if (message.contains("reset")) {
                log.debug("Connection to {} was reset externally.", dest);
            } else if (e instanceof NoRouteToHostException) {
                // A known outage (no route, firewall, host down), not an unknown condition: no stack trace.
                log.warn("No route to {}: {}", uriForLog(dest), escapeControlCharsForLog(e.getMessage()));
            } else {
                logException(exc, attempt, e);
                log.info("Unexpected SocketException: {}", e.getMessage(), e); // Unknown condition => log stacktrace
            }
            return !isIdempotent(exc.getRequest().getMethod());
        }
        if (e instanceof UnknownHostException) {
            log.warn("Unknown host: {}", uriForLog(dest)); // Could be a configuration error => WARN
            return !hasMultipleNodes(exc);
        }
        if (e instanceof EOFWhileReadingFirstLineException eofE) {
            log.debug("Server connection to {} terminated before line was read. Line so far: {}", dest, eofE.getLineSoFar());
            return true;
        }
        if (e instanceof NoResponseException) {
            log.debug("Server didn't respond to the request.");
            return !isIdempotent(exc.getRequest().getMethod());
        }
        if (e instanceof SSLHandshakeException he) {
            if (he.getCause() instanceof CertificateException) {
                  return true;
            }
        }
        log.info("Error while attempting to forward request to {}. Reason: {}", uriForLog(dest), escapeControlCharsForLog(e.getMessage()));
        logException(exc, attempt, e);
        return !isIdempotent(exc.getRequest().getMethod()); // If not sure, do not retry for non idempotent methods
    }

    private static boolean hasMultipleNodes(Exchange exc) {
        return exc.getDestinations().size() > 1;
    }

    private void logException(Exchange exc, int attempt, Exception e) {
        if (!log.isDebugEnabled())
            return;

        var msg = new StringBuilder();
        msg.append("try # ").append(attempt).append(" failed\n");

        try {
            var baos = new ByteArrayOutputStream();
            exc.getRequest().writeStartLine(baos);
            exc.getRequest().getHeader().write(baos);
            msg.append(ISO_8859_1.decode(ByteBuffer.wrap(baos.toByteArray())));
        } catch (IOException ioe) {
            log.debug("Writing the request into the log caused an exception: ", ioe);
        }

        if (e != null)
            log.debug("{}", msg, e);
        else
            log.debug("{}", msg);
    }

    private void delayBetweenCalls(Exchange exc, double delay) throws InterruptedException {
        // As documented above, the delay is only applied to a target with a single destination.
        if (exc.getDestinations().size() == 1) {
            log.debug("Waiting {} ms before next try", delay);
            sleep((long) delay);
        }
    }

    private static String getDestination(Exchange exc, int counter) {
        return exc.getDestinations().get(counter % exc.getDestinations().size());
    }

    @SuppressWarnings("unused")
    public int getRetries() {
        return retries;
    }

    /**
     * @description Number of <em>additional</em> retry attempts after the initial call. A value of 0 or
     *              less disables retries, so only the initial call is made.
     *              With 0, the request body is streamed to the backend without keeping a copy, so it
     *              cannot be read in the response flow anymore. To use it there, read it in the request
     *              flow first, e.g. in a script:
     *              <pre><code>request:
     *  - groovy:
     *      src: |
     *        request.bodyAsStringDecoded
     *        CONTINUE</code></pre>
     *              This keeps the whole body in memory, as with retries greater than 0.
     * @default 2
     * @example 5
     */
    @MCAttribute
    public void setRetries(int retries) {
        this.retries = Math.max(0, retries);
    }

    /**
     * @description Initial delay in milliseconds before the next attempt. Only applied when the
     *              target has a single node; with several nodes the attempts follow each other
     *              without a delay.
     * @default 100
     * @example 1000
     */
    @MCAttribute
    public void setDelay(int delay) {
        this.delay = delay;
    }

    public int getDelay() {
        return delay;
    }

    public double getBackoffMultiplier() {
        return backoffMultiplier;
    }

    /**
     * @description Multiplier applied to the delay after each retry (exponential back-off).
     * @default 2
     * @example 1.5
     */
    @MCAttribute
    public void setBackoffMultiplier(double backoffMultiplier) {
        this.backoffMultiplier = backoffMultiplier;
    }

    public boolean isFailOverOn5XX() {
        return failOverOn5XX;
    }


    /**
     * @description If <code>true</code> retry on HTTP 500, 502, 503, 504 and 507 responses (fail-over).
     * @default false
     */
    @MCAttribute
    public void setFailOverOn5XX(boolean failOverOn5XX) {
        this.failOverOn5XX = failOverOn5XX;
    }

    public boolean isRetryOnConnectTimeout() {
        return retryOnConnectTimeout;
    }

    /**
     * @description If <code>true</code> retry when the connection to the target could not be
     *              established within the connection timeout Membrane applies itself. No part of the
     *              request has been sent in that case, so this applies to every request method,
     *              including POST and PATCH. A timeout while reading the response is not covered by
     *              this and stays restricted to idempotent methods, and a connect that runs into the
     *              operating system's own timeout is covered by
     *              <code>retryOnConnectFailure</code> instead. Set to <code>false</code> to fail fast.
     * @default true
     */
    @MCAttribute
    public void setRetryOnConnectTimeout(boolean retryOnConnectTimeout) {
        this.retryOnConnectTimeout = retryOnConnectTimeout;
    }

    public boolean isRetryOnConnectFailure() {
        return retryOnConnectFailure;
    }

    /**
     * @description If <code>true</code> retry when the connection to the target could not be
     *              established at all: refused, host unreachable, or timed out in the operating system.
     *              Nothing has been sent in that case, so this applies to every request method,
     *              including POST and PATCH. Such a failure can be transient, e.g. when the target's
     *              accept queue is momentarily full, so the retry goes to the same node when there is
     *              only one. Set to <code>false</code> to fail fast instead.
     * @default true
     */
    @MCAttribute
    public void setRetryOnConnectFailure(boolean retryOnConnectFailure) {
        this.retryOnConnectFailure = retryOnConnectFailure;
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) return false;

        RetryHandler that = (RetryHandler) o;
        return retries == that.retries &&
               delay == that.delay &&
               Double.compare(backoffMultiplier, that.backoffMultiplier) == 0 &&
               Objects.equals(failOverOn5XX, that.failOverOn5XX) &&
               retryOnConnectTimeout == that.retryOnConnectTimeout &&
               retryOnConnectFailure == that.retryOnConnectFailure;
    }

    @Override
    public int hashCode() {
        int result = retries;
        result = 31 * result + delay;
        result = 31 * result + Double.hashCode(backoffMultiplier);
        result = 31 * result + Boolean.hashCode(failOverOn5XX);
        result = 31 * result + Boolean.hashCode(retryOnConnectTimeout);
        result = 31 * result + Boolean.hashCode(retryOnConnectFailure);
        return result;
    }
}