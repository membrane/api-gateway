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
package com.predic8.membrane.core.interceptor.mcp;

import com.predic8.membrane.core.http.Header;
import org.junit.jupiter.api.Test;

import static com.predic8.membrane.core.http.Header.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

class McpPayloadSanitizerTest {

    private final McpPayloadSanitizer sanitizer = new McpPayloadSanitizer();

    @Test
    void redactsTheFieldsTheLogMasks() {
        final var header = new Header();
        header.add(AUTHORIZATION, "Basic dGVzdDp0ZXN0");
        header.add(COOKIE, "session=abc");
        header.add("X-Api-Key", "abc123");
        header.add("X-Auth-Token", "xyz789");
        header.add(CONTENT_TYPE, "application/json");

        final var sanitized = sanitizer.sanitizeHeaders(header);

        assertEquals("<redacted>", sanitized.get(AUTHORIZATION));
        assertEquals("<redacted>", sanitized.get(COOKIE));
        assertEquals("<redacted>", sanitized.get("X-Api-Key"));
        assertEquals("<redacted>", sanitized.get("X-Auth-Token"));
        assertEquals("application/json", sanitized.get(CONTENT_TYPE));
    }

    /**
     * HTTP/2 and MIME part headers skip the field name token check, so a dotless "ı" can reach the header.
     * Lookups match "Authorızation" as Authorization, so redaction must match it too.
     */
    @Test
    void redactsNameEqualToSensitiveNameIgnoringCase() {
        final var header = new Header();
        header.add("Authorızation", "Basic dGVzdDp0ZXN0");

        assertEquals("<redacted>", sanitizer.sanitizeHeaders(header).get("Authorızation"));
    }

    @Test
    void masksSensitiveQueryParametersInPath() {
        assertEquals("/v1/users?access_token=********&page=2&api_key=********",
                sanitizer.sanitizePath("/v1/users?access_token=secret&page=2&api_key=abc"));
    }

    @Test
    void keepsPathWithoutSensitiveQueryParameters() {
        assertEquals("/v1/users?page=2", sanitizer.sanitizePath("/v1/users?page=2"));
    }

    @Test
    void keepsAmpersandInPathWithoutQuery() {
        assertEquals("/reports&code=weekly/detail", sanitizer.sanitizePath("/reports&code=weekly/detail"));
    }

    @Test
    void masksOnlyQueryWhenPathContainsAmpersand() {
        assertEquals("/reports&code=weekly/detail?code=********",
                sanitizer.sanitizePath("/reports&code=weekly/detail?code=secret"));
    }
}
