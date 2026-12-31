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

package com.predic8.membrane.core.interceptor.rest;

import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.util.BrokenOffChunkedBody;
import com.predic8.membrane.core.util.UndecodableBody;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.params.provider.EnumSource.Mode.EXCLUDE;

class SOAP2RESTInterceptorTest {

    private static final String ENVELOPE = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><customer/></s:Body></s:Envelope>""";

    @ParameterizedTest
    @EnumSource
    void requestWithUndecodableBodyIsRejected(UndecodableBody undecodable) throws Exception {
        undecodable.assertRequestIsRejected(soap2Rest(), ENVELOPE);
    }

    @ParameterizedTest
    @EnumSource
    void requestWithBrokenOffChunkedBodyIsRejected(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertRequestIsRejected(soap2Rest(), ENVELOPE);
    }

    // Without XOP: such a response is not decoded, but copied into the XML-HTTP document as it is
    @ParameterizedTest
    @EnumSource(mode = EXCLUDE, names = "TRUNCATED_GZIP_XOP")
    void responseWithUndecodableBodyIsRejected(UndecodableBody undecodable) throws Exception {
        undecodable.assertResponseIsRejected(soap2Rest(), ENVELOPE);
    }

    @ParameterizedTest
    @EnumSource
    void responseWithBrokenOffChunkedBodyIsRejected(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertResponseIsRejected(soap2Rest(), ENVELOPE);
    }

    /** Without stylesheets, which copies the documents. */
    private static SOAP2RESTInterceptor soap2Rest() {
        final var interceptor = new SOAP2RESTInterceptor();
        interceptor.init(new DummyTestRouter());
        return interceptor;
    }
}
