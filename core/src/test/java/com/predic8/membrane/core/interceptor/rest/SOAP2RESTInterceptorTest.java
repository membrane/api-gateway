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
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.proxies.Target;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.util.BrokenOffChunkedBody;
import com.predic8.membrane.core.util.UndecodableBody;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static com.predic8.membrane.annot.Constants.HTTP_NS;
import static com.predic8.membrane.core.http.MimeType.TEXT_XML;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SOAP2RESTInterceptorTest {

    private static final String ENVELOPE = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><customer/></s:Body></s:Envelope>""";

    private Exchange exc;

    @ParameterizedTest
    @CsvSource({
            "http://backend,         ,        http://backend/city/7",
            "http://backend/service, ,        http://backend/service",
            ",                       backend, http://backend:8080/city/7"
    })
    void destination(String url, String host, String expected) throws Exception {
        final var target = new Target(host, 8080);
        target.setUrl(url);

        assertEquals(CONTINUE, handleRequest(target, "/city/7"));
        assertEquals("/city/7", exc.getRequest().getUri());
        assertEquals(List.of(expected), exc.getDestinations());
    }

    @Test
    void invalidPath() throws Exception {
        assertEquals(ABORT, handleRequest(new Target("backend", 8080), "/not a path"));
        assertEquals(400, exc.getResponse().getStatusCode());
    }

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

    @ParameterizedTest
    @EnumSource
    void responseWithUndecodableBodyIsRejected(UndecodableBody undecodable) throws Exception {
        undecodable.assertResponseIsRejected(soap2Rest(), ENVELOPE);
    }

    @ParameterizedTest
    @EnumSource
    void responseWithBrokenOffChunkedBodyIsRejected(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertResponseIsRejected(soap2Rest(), ENVELOPE);
    }

    /**
     * Without a stylesheet, the body is used as the description of the REST request.
     */
    private Outcome handleRequest(Target target, String path) throws Exception {
        final var proxy = new ServiceProxy();
        proxy.setKey(new ServiceProxyKey(2000));
        proxy.setTarget(target);

        exc = post("/soap").contentType(TEXT_XML).body("""
                <request xmlns="%s" method="GET">
                  <uri value="%s"/>
                </request>""".formatted(HTTP_NS, path)).buildExchange();
        exc.setProxy(proxy);

        return soap2Rest().handleRequest(exc);
    }

    /** Without stylesheets, which copies the documents. */
    private static SOAP2RESTInterceptor soap2Rest() {
        final var interceptor = new SOAP2RESTInterceptor();
        interceptor.init(new DummyTestRouter());
        return interceptor;
    }
}
