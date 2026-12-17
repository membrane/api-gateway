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

package com.predic8.membrane.core.http;

import com.predic8.membrane.core.exchange.Exchange;

import java.io.IOException;

import static com.predic8.membrane.core.util.ExceptionUtil.getRootCause;
import static com.predic8.membrane.core.util.ExceptionUtil.hasCauseMatching;
import static org.apache.commons.lang3.exception.ExceptionUtils.throwableOfType;

/**
 * Indicates that a message cannot be processed because of its own content, and names the message it
 * belongs to. That message, not the flow the exception surfaced in, decides who answers for the
 * failure: the client for a request, the backend for a response.
 * <p>
 * {@link ReadingBodyException} is the failure of a body.
 * </p>
 */
public class MessageException extends RuntimeException {
    private final Message source;

    /**
     * @param source the message the failure belongs to, or null if it is not known
     */
    public MessageException(Exception cause, Message source) {
        super(cause);
        this.source = source;
    }

    /**
     * @param source the message the failure belongs to, or null if it is not known
     */
    public MessageException(String message, Message source) {
        super(message);
        this.source = source;
    }

    /**
     * @param source the message the failure belongs to, or null if it is not known
     */
    public MessageException(String message, Exception cause, Message source) {
        super(message, cause);
        this.source = source;
    }

    /**
     * @return whether this exception belongs to the given message through an explicit association
     * or a failure recorded on its body. Useful
     * to tell which end of the exchange the failure belongs to: the client (request body) or the target
     * server (response body).
     * <p>
     * Matches either the recorded exception itself or one wrapping the same root cause. The latter is
     * needed because {@link ChunkedBody#getContentAsStream()} has to honour the {@link java.io.InputStream}
     * contract: it records the failure but throws the raw {@link java.io.IOException}, which a caller
     * may then wrap in a second {@link ReadingBodyException}. That wrapper is not the recorded instance,
     * yet it carries the very same cause object and reports the very same failure.
     */
    public boolean belongsTo(Message message) {
        if (message == null)
            return false;
        // Preserve attribution even when callers wrap the exception again.
        if (hasCauseMatching(this, cause -> cause instanceof MessageException failure && failure.source == message))
            return true;
        ReadingBodyException recorded = message.getBody().getObservedException();
        return recorded == this
                || (recorded != null && getRootCause(recorded) == getRootCause(this));
    }

    /**
     * @return whether this failure is the sender's to answer for: it belongs to the request and not
     * to the response. A message can be read in either flow, so the flow the exception surfaced in
     * does not decide this - only which message it belongs to does. Anything else, a backend response
     * above all, is the gateway's problem rather than the sender's.
     */
    public boolean isRequestFailure(Exchange exchange) {
        return belongsTo(exchange.getRequest()) && !belongsTo(exchange.getResponse());
    }

    /**
     * Does the message of the exception provide all details? This method can be consulted to
     * decide whether to log the stacktrace.
     * <p>
     * True when an {@link IOException} is in the cause chain. Their messages name what happened and
     * the frames only show the read path, which is the same for client and backend:
     * </p>
     * <ul>
     *     <li>{@link java.net.SocketException}: connection reset, broken pipe, socket closed</li>
     *     <li>{@link java.net.SocketTimeoutException}: read timed out</li>
     *     <li>{@link java.io.EOFException}: stream ended before the announced Content-Length or chunk size</li>
     *     <li>{@link javax.net.ssl.SSLException}: TLS failure while reading</li>
     *     <li>{@link DecodingException}: the message names the Content-Encoding that failed</li>
     *     <li>{@link IOException} from the body framing, for example an invalid chunk size</li>
     *     <li>{@link com.predic8.membrane.core.multipart.XopReassemblyException}: the message names
     *     what is wrong with the XOP package</li>
     * </ul>
     * <p>
     * Also true for a failure without a cause: its message is the whole explanation. And for an
     * {@link InvalidContentTypeException}: its message gives the parser's reason, and the frames
     * only show which plugin happened to read the body first.
     * </p>
     * <p>
     * False for causes that are not I/O errors, such as a {@link RuntimeException} from a decoder
     * or the chunk parser. A trace shows where such a bug sits.
     * </p>
     * @return boolean indicating whether the message of the exception provides all details
     */
    public boolean exceptionMessageIsSufficient() {
        return getCause() == null
                || throwableOfType(this, IOException.class) != null
                || throwableOfType(this, InvalidContentTypeException.class) != null;
    }
}
