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

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.rest.REST2SOAPInterceptor.Mapping;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.util.BrokenOffChunkedBody;
import com.predic8.membrane.core.util.InvalidContentType;
import com.predic8.membrane.core.util.UndecodableBody;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static org.junit.jupiter.params.provider.EnumSource.Mode.EXCLUDE;

/**
 * @see com.predic8.membrane.integration.withoutinternet.interceptor.REST2SOAPInterceptorIntegrationTest
 */
class REST2SOAPInterceptorTest {

    private static final String ENVELOPE = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><customer/></s:Body></s:Envelope>""";

    // Without XOP: such a request is not decoded, but copied into the XML-HTTP document as it is
    @ParameterizedTest
    @EnumSource(mode = EXCLUDE, names = "TRUNCATED_GZIP_XOP")
    void requestWithUndecodableBodyIsRejected(UndecodableBody undecodable) throws Exception {
        undecodable.assertRequestIsRejected(rest2Soap(), ENVELOPE);
    }

    @ParameterizedTest
    @EnumSource
    void requestWithBrokenOffChunkedBodyIsRejected(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertRequestIsRejected(rest2Soap(), ENVELOPE);
    }

    @ParameterizedTest
    @EnumSource
    void responseWithUndecodableBodyIsRejected(UndecodableBody undecodable) throws Exception {
        undecodable.assertResponseIsRejected(rest2Soap(), ENVELOPE);
    }

    @ParameterizedTest
    @EnumSource
    void responseWithBrokenOffChunkedBodyIsRejected(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertResponseIsRejected(rest2Soap(), ENVELOPE);
    }

    @ParameterizedTest
    @EnumSource
    void responseWithInvalidContentTypeIsRejected(InvalidContentType contentType) throws Exception {
        contentType.assertResponseIsRejected(rest2Soap(), ENVELOPE);
    }

    private static REST2SOAPInterceptor rest2Soap() {
        final var mapping = new Mapping();
        mapping.regex = ".*";
        mapping.responseXSLT = "classpath:/strip-soap-envelope.xsl";
        final var interceptor = new REST2SOAPInterceptor() {
            @Override
            public Outcome handleResponse(Exchange exc) {
                exc.setProperty("mapping", mapping); // set by handleRequest(), which the response tests skip
                return super.handleResponse(exc);
            }
        };
        interceptor.setMappings(List.of(mapping));
        interceptor.init(new DummyTestRouter());
        return interceptor;
    }
}
