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

package com.predic8.membrane.core.transport.http2;

import com.twitter.hpack.Encoder;
import org.junit.jupiter.api.Test;

import static com.predic8.membrane.core.transport.http2.frame.Error.ERROR_NO_ERROR;
import static com.predic8.membrane.core.transport.http2.frame.Error.ERROR_REFUSED_STREAM;
import static com.predic8.membrane.core.transport.http2.frame.Frame.TYPE_HEADERS;
import static com.predic8.membrane.core.transport.http2.frame.Frame.TYPE_RST_STREAM;
import static org.junit.jupiter.api.Assertions.assertEquals;

class Http2ServerHandlerTest {

    /** The request is still open, so the 431 is followed by RST_STREAM(NO_ERROR). */
    @Test
    void oversizedHeadersAreAnsweredWith431() throws Exception {
        final var frames = Http2ServerHandler.answerOversizedHeaders(3, false).call(new Encoder(4096), new Settings());

        assertEquals(2, frames.size());
        assertEquals(TYPE_HEADERS, frames.getFirst().getType());
        assertEquals(TYPE_RST_STREAM, frames.get(1).getType());
        assertEquals(ERROR_NO_ERROR, frames.get(1).asRstStream().getErrorCode());
    }

    /**
     * Even the 431 exceeds the client's limit: only the stream is reset. An exception would escape on the receiver
     * thread and end the connection with all its other streams.
     */
    @Test
    void oversizedHeadersResetOnlyTheStreamWhenThe431ExceedsTheClientLimit() throws Exception {
        final var peerSettings = new Settings();
        peerSettings.setMaxHeaderListSize(10);

        final var frames = Http2ServerHandler.answerOversizedHeaders(3, true).call(new Encoder(4096), peerSettings);

        assertEquals(1, frames.size());
        assertEquals(TYPE_RST_STREAM, frames.getFirst().getType());
        assertEquals(3, frames.getFirst().getStreamId());
        assertEquals(ERROR_REFUSED_STREAM, frames.getFirst().asRstStream().getErrorCode());
    }
}
