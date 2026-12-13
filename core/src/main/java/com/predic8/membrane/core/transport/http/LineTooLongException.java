/* Copyright 2017 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.transport.http;

import java.io.IOException;

/**
 * A line of an HTTP message reached the length limit. The message leaves the line out: it can hold a secret, e.g. a
 * cookie, and callers log the message of an exception from an HTTP call.
 */
public class LineTooLongException extends IOException {

    private final String line;

    /**
     * @param line the line as far as it was read
     */
    public LineTooLongException(String line) {
        super("A line has %d characters or more.".formatted(line.length()));
        this.line = line;
    }

    /**
     * @return the line as far as it was read. It is untrusted and can hold a secret, so log it at debug level only.
     */
    public String getLine() {
        return line;
    }
}
