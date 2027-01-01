/* Copyright 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor;

import com.predic8.membrane.core.exceptions.ProblemDetails;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.MessageException;
import com.predic8.membrane.core.interceptor.Interceptor.Flow;
import com.predic8.membrane.core.router.Router;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

import static com.predic8.membrane.core.exceptions.BodyFailureProblems.bodyFailure;
import static com.predic8.membrane.core.exceptions.ProblemDetails.internal;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.RESPONSE;
import static com.predic8.membrane.core.interceptor.Outcome.*;
import static org.apache.commons.lang3.exception.ExceptionUtils.throwableOfType;

/**
 * Controls the flow of an exchange through a chain of interceptors. What the outcomes mean and
 * when an interceptor should return which is documented on {@link Interceptor} and
 * {@link Outcome}.
 * <p>
 * In the trivial setup, an exchange passes through two chains until it hits RETURN: the main
 * chain owned by the Transport (rule matching, dispatching, the UserFeatureInterceptor and the
 * HTTP client, among others) and the inner chain owned by the UserFeatureInterceptor, holding
 * the interceptors configured for the matched proxy.
 * <p>
 * The {@link HTTPClientInterceptor}, the last interceptor in the main chain, always returns
 * {@link Outcome#RETURN} or {@link Outcome#ABORT}, never {@link Outcome#CONTINUE}.
 * <p>
 * A chain is followed calling {@link Interceptor#handleRequest(Exchange)} on every interceptor
 * that {@link Interceptor#handlesRequests()}, until one of them does not return
 * {@link Outcome#CONTINUE}. The position it stopped at is the index the flow is reversed from.
 * <p>
 * When {@link Outcome#RETURN} is hit, the chain is walked backwards from that position, calling
 * {@link Interceptor#handleResponse(Exchange)} on the interceptors before it.
 * <p>
 * When {@link Outcome#ABORT} is hit, or an interceptor throws, the chain is walked backwards the
 * same way, calling {@link Interceptor#handleAbort(Exchange)} instead. An exception or {@link Error}
 * is turned into an error response first and is kept in the exchange property {@link #ABORTION_REASON}. If an
 * interceptor returns ABORT without a cause, the property holds a {@link FlowAbortedException}.
 * <p>
 * This applies to the response flow as well: an interceptor that returns {@link Outcome#ABORT}
 * from {@link Interceptor#handleResponse(Exchange)}, or throws there, switches the rest of the
 * backwards walk to {@link Interceptor#handleAbort(Exchange)}. The interceptor that aborted does
 * not get its own abort handler called. The whole chain then reports {@link Outcome#ABORT} to its
 * caller, so an enclosing chain unwinds with abort handlers too, rather than with response
 * handlers.
 */
public class FlowController {

    private static final Logger log = LoggerFactory.getLogger(FlowController.class);

    private final Router router;

    public FlowController(Router router) {
        this.router = router;
    }

    public static final String ABORTION_REASON = "abortionReason";

    /**
     * Runs the request handlers of the given chain. If an interceptor returns
     * RETURN or ABORT the flow is reversed and the method runs the response or
     * abort flow back.
     */
    public Outcome invokeRequestHandlers(Exchange exchange, List<Interceptor> interceptors) {
        for (int i = 0; i < interceptors.size(); i++) {
            Interceptor interceptor = interceptors.get(i);
            if (!interceptor.handlesRequests())
                continue;

            try {
                Outcome o = interceptor.handleRequest(exchange);
                if (o == RETURN) {
                    log.debug("Interceptor {} returned RETURN. Returning!", interceptor.getDisplayName());
                    if (invokeResponseHandlers(exchange, interceptors, i) == ABORT)
                        return ABORT;
                    return RETURN;
                }
                if (o == ABORT) {
                    log.debug("Interceptor {} returned ABORT. Aborting!", interceptor.getDisplayName());
                    recordAbort(exchange, interceptor, REQUEST);
                    invokeAbortHandlers(exchange, interceptors, i);
                    return ABORT;
                }
            } catch (Throwable e) {
                return abortWithError(exchange, interceptors, i, REQUEST, e);
            }
        }
        return CONTINUE;
    }

    /**
     * Turns an exception or {@link Error} thrown by the interceptor at the given position into an error
     * response, records it with {@link #recordAbortionReason} and unwinds the interceptors before it
     * by calling their {@link Interceptor#handleAbort(Exchange)}.
     */
    private Outcome abortWithError(Exchange exchange, List<Interceptor> interceptors, int pos, Flow flow, Throwable e) {
        setErrorResponse(exchange, interceptors.get(pos).getDisplayName(), flow, e);
        recordAbortionReason(exchange, e);
        invokeAbortHandlers(exchange, interceptors, pos);
        return ABORT;
    }

    /**
     * Keeps the cause of an abort in the {@link #ABORTION_REASON} property. For interceptors that turn an exception
     * into an error response themselves and return {@link Outcome#ABORT}. A reason that is already set is kept, so an
     * error while handling the abort does not hide the original cause.
     */
    public static void recordAbortionReason(Exchange exchange, Throwable reason) {
        if (exchange.getProperty(ABORTION_REASON) == null)
            exchange.setProperty(ABORTION_REASON, reason);
    }

    /**
     * Records that the given interceptor returned {@link Outcome#ABORT}. A cause the interceptor recorded itself is
     * kept. Has to be called wherever interceptors are run without the FlowController.
     */
    public static void recordAbort(Exchange exchange, Interceptor interceptor, Flow flow) {
        recordAbortionReason(exchange, new FlowAbortedException(
                "%s aborted the %s flow.".formatted(interceptor.getDisplayName(), flow)));
    }

    /**
     * Sets the error response for an exception or {@link Error} the given component threw, without unwinding.
     */
    public void setErrorResponse(Exchange exchange, String component, Flow flow, Throwable e) {
        // No URI in the detail: its query may carry secrets, and production logs the detail at info.
        var detail = "Aborting! Exception caused in %s during %s flow.".formatted(component, flow);
        log.debug("Request URI of the aborted exchange: {}", exchange.getRequest().getUri());
        createErrorProblem(exchange, component, detail, e)
                .exception(e)
                .buildAndSetResponse(exchange);
    }

    private ProblemDetails createErrorProblem(Exchange exchange, String component, String detail, Throwable e) {
        var production = router.getConfiguration().isProduction();
        // Attribute failures to the message, since either body can be read in either flow.
        var messageFailure = throwableOfType(e, MessageException.class);
        if (messageFailure == null) {
            log.warn(detail, e);
            return internal(production, component).detail(detail).exception(e);
        }

        if (messageFailure.exceptionMessageIsSufficient())
            log.info("{} {}", detail, messageFailure.getMessage()); // The message explains a broken connection
        else
            log.info(detail, e);

        return bodyFailure(production, component, exchange, messageFailure);
    }

    public Outcome invokeResponseHandlers(Exchange exchange, List<Interceptor> interceptors) {
        return invokeResponseHandlers(exchange, interceptors, interceptors.size());
    }

    /**
     * Run interceptors backward from current position. Once one of them returns
     * {@link Outcome#ABORT} or throws, the rest of the walk switches to
     * {@link Interceptor#handleAbort(Exchange)}, unwinding exactly as {@link #invokeAbortHandlers}
     * does: without looking at the applied flow.
     *
     * @param exchange     Exchange
     * @param interceptors List of all interceptors
     * @param pos          Position of called interceptors in the interceptors list
     */
    public Outcome invokeResponseHandlers(Exchange exchange, List<Interceptor> interceptors, int pos) {
        for (int i = pos - 1; i >= 0; i--) {
            Interceptor interceptor = interceptors.get(i);
            if (!interceptor.handlesResponses())
                continue;
            try {
                if (interceptor.handleResponse(exchange) == ABORT) {
                    log.debug("Interceptor {} returned ABORT. Aborting!", interceptor.getDisplayName());
                    recordAbort(exchange, interceptor, RESPONSE);
                    invokeAbortHandlers(exchange, interceptors, i);
                    return ABORT;
                }
            } catch (Throwable e) {
                return abortWithError(exchange, interceptors, i, RESPONSE, e);
            }
        }
        return CONTINUE;
    }

    public void invokeAbortHandlers(Exchange exchange, List<Interceptor> interceptors) {
        invokeAbortHandlers(exchange, interceptors, interceptors.size());
    }

    /**
     * Run interceptors backward from current position and calls handleAbort
     *
     * @param exchange
     * @param interceptors
     * @param pos          Position of called interceptors in the interceptors list
     */
    public void invokeAbortHandlers(Exchange exchange, List<Interceptor> interceptors, int pos) {
        for (int i = pos - 1; i >= 0; i--) {
            try {
                interceptors.get(i).handleAbort(exchange);
            } catch (Throwable e) {
                log.error("Exception handling abort interceptor. Ignoring: Continuing to abort!", e);
            }

        }
    }
}
