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

package com.predic8.membrane.core.interceptor.log;

import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.Request;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URISyntaxException;

import static com.predic8.membrane.core.http.Header.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SensitiveDataFilterTest {

    SensitiveDataFilter filter;
    Header header;

    @BeforeEach
    void setUp() {
        filter = new SensitiveDataFilter();
        header = new Header();
    }

    @Test
    void masksSensitiveValues() {

        String contentTypeVal = "application/json";

        header.setValue(AUTHORIZATION, "Basic dGVzdDp0ZXN0");
        header.setValue(COOKIE, "foo=bar");
        header.setValue("X-Api-Key", "abc123");
        header.setValue("Api-Key", "abc123456789A10B11C12D13E14F15G16H17I18J19K20L21M22N23O24P25Q26R27S28T29U30V31W32X33Y34Z35");
        header.setValue(CONTENT_TYPE, contentTypeVal);

        Header masked = filter.getMaskedHeader(header);

        assertEquals("******************", masked.getAuthorization());
        assertEquals("*******", masked.getFirstValue(COOKIE));
        assertEquals("******", masked.getFirstValue("X-Api-Key"));
        assertEquals("******************** (total: 90)", masked.getFirstValue("Api-Key"));
        assertEquals(contentTypeVal, masked.getContentType());
    }

    /**
     * HTTP/2 and MIME part headers skip the field name token check, so a dotless "ı" can reach the
     * header. Lookups match "Authorızation" as Authorization, so masking must match it too.
     */
    @Test
    void masksNameEqualToSensitiveNameIgnoringCase() {
        header.add("Authorızation", "Basic dGVzdDp0ZXN0");

        assertEquals("******************", filter.getMaskedHeader(header).getAuthorization());
    }

    @Test
    void maskStartLine() throws URISyntaxException {
        assertEquals("GET /v1/users?token=********&x=1&id_token=******** HTTP/1.1\r\n",
                filter.maskStartLine(Request.get("/v1/users?token=abc123&x=1&id_token=XYZ").body("").build()));

        assertEquals("GET /v1/res?api-key=********&api_key=********&x-api-key=******** HTTP/1.1\r\n",
                filter.maskStartLine(Request.get("/v1/res?api-key=A&api_key=B&x-api-key=C").build()));

        assertEquals("GET /q?password=********&keep=ok HTTP/1.1\r\n",
                filter.maskStartLine(Request.get("/q?password=&keep=ok").build()));

        assertEquals("GET /v1/oauth?client_secret=********&keep=ok HTTP/1.1\r\n",
                filter.maskStartLine(Request.get("/v1/oauth?client_secret=mySecret123&keep=ok").build())
        );

        assertEquals("GET /v1/auth?access_token=********&keep=ok HTTP/1.1\r\n",
                filter.maskStartLine(Request.get("/v1/auth?access_token=superSecret456&keep=ok").build())
        );
    }

    @Test
    void maskStartLineKeepsAmpersandInPath() throws URISyntaxException {
        assertEquals("GET /reports&code=weekly/detail HTTP/1.1\r\n",
                filter.maskStartLine(Request.get("/reports&code=weekly/detail").build()));

        assertEquals("GET /reports&code=weekly/detail?code=******** HTTP/1.1\r\n",
                filter.maskStartLine(Request.get("/reports&code=weekly/detail?code=secret").build()));
    }
}