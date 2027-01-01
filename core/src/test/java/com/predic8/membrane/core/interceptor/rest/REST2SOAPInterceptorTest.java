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
import com.predic8.membrane.core.interceptor.DispatchingInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.rest.REST2SOAPInterceptor.Mapping;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.proxies.Target;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.util.BrokenOffChunkedBody;
import com.predic8.membrane.core.util.InvalidContentType;
import com.predic8.membrane.core.util.UndecodableBody;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @see com.predic8.membrane.integration.withoutinternet.interceptor.REST2SOAPInterceptorIntegrationTest
 */
class REST2SOAPInterceptorTest {

    private static final String ENVELOPE = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><customer/></s:Body></s:Envelope>""";

    @ParameterizedTest
    @EnumSource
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

    @ParameterizedTest
    @CsvSource({
            "http://backend,         ,        http://backend/services/123",
            "http://backend/,        ,        http://backend/services/123",
            "http://backend/service, ,        http://backend/service",
            ",                       backend, http://backend:8080/services/123",
            "http://backend,         ignored, http://backend/services/123"
    })
    void destination(String url, String host, String expected) throws Exception {
        assertEquals(List.of(expected), getDestinations(url, host, "/bank/123"));
    }

    @Test
    void requestDoesNotChangeTheHost() throws Exception {
        assertEquals(List.of("http://backend//other/x"), getDestinations("http://backend", null, "/direct//other/x"));
    }

    private static List<String> getDestinations(String url, String host, String path) throws Exception {
        final var target = new Target(host, 8080);
        target.setUrl(url);
        final var proxy = new ServiceProxy();
        proxy.setKey(new ServiceProxyKey(2000));
        proxy.setTarget(target);

        final var router = new DummyTestRouter();
        final var exc = get(path).buildExchange();
        exc.setProxy(proxy);

        // The transport calls it in front of the flow
        final var dispatching = new DispatchingInterceptor();
        dispatching.init(router);
        assertEquals(CONTINUE, dispatching.handleRequest(exc));

        final var rest2Soap = new REST2SOAPInterceptor();
        rest2Soap.setMappings(List.of(mapping("/bank/(.*)", "/services/$1"), mapping("/direct/(.*)", "/$1")));
        rest2Soap.init(router);
        assertEquals(CONTINUE, rest2Soap.handleRequest(exc));
        return exc.getDestinations();
    }

    private static Mapping mapping(String regex, String soapUri) {
        final var mapping = new Mapping();
        mapping.regex = regex;
        mapping.soapAction = "";
        mapping.soapURI = soapUri;
        mapping.requestXSLT = "classpath:/blz-httpget2soap-request.xsl";
        mapping.responseXSLT = "";
        return mapping;
    }
}
