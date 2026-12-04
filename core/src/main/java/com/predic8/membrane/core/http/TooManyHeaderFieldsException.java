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

import java.io.IOException;

/**
 * Thrown while reading an HTTP/1 header section with more than {@link Header#MAX_HEADER_FIELDS} fields. A request is
 * answered with 431 Request Header Fields Too Large (RFC 6585 &sect;5), a backend response with 502.
 */
public class TooManyHeaderFieldsException extends IOException {

    private static final long serialVersionUID = 1L;

    public TooManyHeaderFieldsException(String message) {
        super(message);
    }
}
