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
package com.predic8.membrane.core.interceptor.kubernetes;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.util.BrokenOffChunkedBody;
import com.predic8.membrane.core.util.EmptyGzipBody;
import com.predic8.membrane.core.util.UndecodableBody;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static com.predic8.membrane.core.http.Header.CONTENT_ENCODING;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KubernetesValidationInterceptorTest {

    /** A DELETE carries no object, so there is nothing to validate and the request is allowed. */
    private static final String DELETE_REVIEW = """
            {"apiVersion": "admission.k8s.io/v1", "kind": "AdmissionReview", "request": {"uid": "42"}}""";

    /** The object comes first, so that a body cut in half breaks off within it. */
    private static final String CREATE_REVIEW = """
            {"request": {"uid": "42", "object": {"apiVersion": "membrane-api.io/v1beta2", "kind": "serviceproxy",
              "metadata": {"name": "demo"}, "spec": {"port": 2000}}}, "apiVersion": "admission.k8s.io/v1", "kind": "AdmissionReview"}""";

    private KubernetesValidationInterceptor interceptor;

    @BeforeEach
    void setUp() {
        interceptor = new KubernetesValidationInterceptor();
        interceptor.init(new DummyTestRouter());
    }

    @Test
    void reviewWithoutObjectIsAllowed() throws Exception {
        final var exc = Request.post("/").body(DELETE_REVIEW).buildExchange();

        assertEquals(RETURN, interceptor.handleRequest(exc));
        final var response = new ObjectMapper().readTree(exc.getResponse().getBodyAsStringDecoded()).get("response");
        assertEquals("42", response.get("uid").asText());
        assertTrue(response.get("allowed").asBoolean());
    }

    @Test
    void requestThatIsNotJsonIsAnsweredWith500() throws Exception {
        final var exc = Request.post("/").body("no JSON").buildExchange();

        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertEquals(500, exc.getResponse().getStatusCode());
    }

    @ParameterizedTest
    @EnumSource
    void emptyGzipRequestIsPassedOn(EmptyGzipBody empty) throws Exception {
        empty.assertRequestIsPassedOn(interceptor);
    }

    @ParameterizedTest
    @EnumSource
    void emptyRequestIsPassedOn(EmptyGzipBody empty) throws Exception {
        final var exc = Request.post("/").buildExchange();
        empty.applyTo(exc.getRequest()).getHeader().removeFields(CONTENT_ENCODING);

        assertEquals(CONTINUE, interceptor.handleRequest(exc));
    }

    @ParameterizedTest
    @EnumSource
    void requestWithBrokenOffChunkedBodyIsRejected(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertRequestIsRejected(interceptor, DELETE_REVIEW);
    }

    @ParameterizedTest
    @EnumSource
    void requestWithUndecodableBodyIsRejected(UndecodableBody undecodable) throws Exception {
        undecodable.assertRequestIsRejected(interceptor, DELETE_REVIEW);
    }

    /** Jackson wraps a failure that occurs within a property in its own exception. */
    @ParameterizedTest
    @EnumSource
    void requestWithUndecodableObjectIsRejected(UndecodableBody undecodable) throws Exception {
        undecodable.assertRequestIsRejected(interceptor, CREATE_REVIEW);
    }
}
