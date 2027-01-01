/* Copyright 2022 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.interceptor.beautifier;

import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.MessageException;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.prettifier.NullPrettifier;
import com.predic8.membrane.core.prettifier.Prettifier;
import com.predic8.membrane.core.prettifier.XMLPrettifier;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.Charset;

import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;

/**
 * @description Pretty-prints the message body according to its <code>Content-Type</code>. JSON, JSON5,
 * XML and plain text are reindented; any other content type is left unchanged. Runs in both the
 * request and the response flow and is best-effort: an empty or unparseable body passes through
 * untouched and the exchange never fails. See the tutorials under tutorials/json and tutorials/xml.
 * @yaml <pre><code>
 * api:
 *   port: 2000
 *   flow:
 *     - static:
 *         contentType: application/json
 *         src: '{"name":"Membrane","tags":["api","gateway"]}'
 *     - beautifier: {}
 *     - return: {}
 * </code></pre>
 * @topic 2. Enterprise Integration Patterns
 */
@MCElement(name = "beautifier")
public class BeautifierInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(BeautifierInterceptor.class);

    public BeautifierInterceptor() {
        name = "beautifier";
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        return handleInternal(exc.getRequest());
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        return handleInternal(exc.getResponse());
    }

    private Outcome handleInternal(Message msg) {
        final var prettifier = getPrettifier(msg);
        // Shortcut to avoid reading bytes in NullPrettifier
        if (prettifier instanceof NullPrettifier)
            return CONTINUE;

        try {
            // Reads the body completely, so a body that breaks off is not replaced with the part that arrived
            if (msg.isEmptyOnceRead())
                return CONTINUE;
            try (final var body = msg.getBodyAsStreamDecoded()) {
                msg.setBodyContent(prettifier.prettify(body, getCharset(msg, prettifier)));
            }
        } catch (IOException | MessageException e) {
            // If it is not possible to beautify, to nothing
            // Cause will be often user input => do not log stacktrace
            log.info("Could not beautify message body: {}", escapeControlCharsForLog(e.getMessage()));
        }

        return CONTINUE;
    }

    private static @Nullable Charset getCharset(Message msg, Prettifier prettifier) {
        // XML is fine with no charset cause the XML prolog may contain an encoding
        if (msg.getHeader().getCharset() == null && prettifier instanceof XMLPrettifier)
            return null;

        return msg.getCharsetOrDefault();
    }

    private static Prettifier getPrettifier(Message msg) {
        return Prettifier.getInstance(msg.getHeader().getContentType());
    }

    @Override
    public String getShortDescription() {
        return "Pretty printing of message bodies. Can format JSON, JSON5, XML or text.";
    }
}
