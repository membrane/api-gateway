/*
 *  Copyright 2017 predic8 GmbH, www.predic8.com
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

package com.predic8.membrane.core.openapi.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.util.json.JsonReadLimits.Limited;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.io.UncheckedIOException;
import java.util.function.Function;

import static com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS;
import static com.predic8.membrane.core.util.json.JsonReadLimits.limited;
import static com.predic8.membrane.core.openapi.util.Utils.inputStreamToString;

public class InputStreamBody implements Body {

    private static final Logger log = LoggerFactory.getLogger(InputStreamBody.class);

    private static final Limited<ObjectMapper> om = limited(factory -> new ObjectMapper(factory).enable(FAIL_ON_TRAILING_TOKENS));

    private final PushbackInputStream is;
    private final Function<IOException, ? extends RuntimeException> readFailure;
    private JsonNode node;
    private Boolean empty;

    public InputStreamBody(InputStream is) {
        this(is, UncheckedIOException::new);
    }

    /**
     * @param readFailure turns a failure of the read in {@link #isEmpty()} into the exception to throw
     */
    public InputStreamBody(InputStream is, Function<IOException, ? extends RuntimeException> readFailure) {
        this.is = new PushbackInputStream(is);
        this.readFailure = readFailure;
    }

    /**
     * A stream can be empty, e.g. a chunked body or one with a Content-Encoding, which is only known after
     * reading. Peeks at the first byte on the first call, so this waits for the first bytes of a streamed body.
     * Call it only where the result depends on it. Closes the stream if it is empty or the read fails.
     */
    @Override
    public boolean isEmpty() {
        if (empty == null)
            empty = peekIsEmpty();
        return empty;
    }

    private boolean peekIsEmpty() {
        try {
            final var first = is.read();
            if (first != -1) {
                is.unread(first);
                return false;
            }
        } catch (IOException e) {
            closeAfterFailure(e);
            throw readFailure.apply(e);
        } catch (RuntimeException e) {
            // A decoding failure arrives unchecked, see MessageUtil.associateDecodingFailures
            closeAfterFailure(e);
            throw e;
        }
        try {
            is.close();
        } catch (IOException e) {
            log.debug("Could not close empty body stream.", e);
        }
        return true;
    }

    private void closeAfterFailure(Exception failure) {
        try {
            is.close();
        } catch (IOException suppressed) {
            failure.addSuppressed(suppressed);
        }
    }

    public InputStream getInputStream() {
        return is;
    }

    @Override
    public String asString() throws IOException {
        try (is) {
            return inputStreamToString(is);
        }
    }

    @Override
    public JsonNode getJson() throws IOException {
        if (node != null)
            return node;

        node = om.get().readValue(is, JsonNode.class);
        return node;
    }

    @Override
    public byte[] asBytes() throws IOException {
        try (is) {
            return is.readAllBytes();
        }
    }
}
