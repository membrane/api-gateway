/* Copyright 2024 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.interceptor.lang;

import org.springframework.expression.spel.SpelEvaluationException;
import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.lang.*;
import org.junit.jupiter.api.*;

import java.util.*;

import static com.predic8.membrane.core.interceptor.FlowController.ABORTION_REASON;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.http.Request.*;
import static com.predic8.membrane.core.lang.ExchangeExpression.Language.*;
import static org.junit.jupiter.api.Assertions.*;

class SetPropertyInterceptorSpELTest extends AbstractSetPropertyInterceptorTest {

    @Override
    protected ExchangeExpression.Language getLanguage() {
        return SPEL;
    }

    @Test
    @DisplayName("Overwrite header when it is not absent")
    void simple() {
        interceptor.setFieldName("exists");
        interceptor.setValue("true");
        interceptor.init(router);
        interceptor.handleRequest(exc);
        assertEquals("true", exc.getProperty("exists"));
    }

    @Test
    @DisplayName("Only set if the header is absent")
    void onlyIfAbsent() {
        interceptor.setFieldName("exists");
        interceptor.setValue("true");
        interceptor.setIfAbsent(true);
        interceptor.init(router);
        interceptor.handleRequest(exc);
        assertEquals("false", exc.getProperty("exists"));
        interceptor.setFieldName("doesNotExist");
        interceptor.handleRequest(exc);
        assertEquals("true", exc.getProperty("doesNotExist"));
    }

    @Test
    void empty() {
        interceptor.setFieldName("order");
        interceptor.setValue("");
        interceptor.init(router);
        interceptor.handleRequest(exc);
        assertEquals("", exc.getProperty("order"));
    }

    @Test
    void header() {
        interceptor.setFieldName("header");
        interceptor.setValue("${header}");
        interceptor.init(router);
        interceptor.handleRequest(exc);
        assertInstanceOf(HeaderMap.class, exc.getProperty("header"));
    }

    @Test
    void map() {
        interceptor.setFieldName("m");
        interceptor.setValue("${property.map}");
        interceptor.init(router);
        interceptor.handleRequest(exc);
        assertInstanceOf(Map.class, exc.getProperty("m"));
    }

    @Test
    void body() throws Exception {
        interceptor.setFieldName("body");
        interceptor.setValue("Body:${body}");
        interceptor.init(router);
        Exchange e1 = post("/foo").body("foo").buildExchange();
        interceptor.handleRequest(e1);
        assertEquals("Body:foo", e1.getProperty("body"));
    }

    @Test
    void divisionByZeroIsTheAbortionReason() {
        assertEquals(ABORT, setProperty("${1/0}"));
        assertInstanceOf(ArithmeticException.class, exc.getProperty(ABORTION_REASON));
    }

    @Test
    void unknownFieldIsTheAbortionReason() {
        assertEquals(ABORT, setProperty("${foo.bar}"));
        assertInstanceOf(SpelEvaluationException.class, exc.getProperty(ABORTION_REASON));
    }

    @Test
    void ignoredErrorIsNoAbortionReason() {
        interceptor.setFailOnError(false);
        assertEquals(CONTINUE, setProperty("${1/0}"));
        assertNull(exc.getProperty(ABORTION_REASON));
    }

    /**
     * An error in an abort block must not hide what caused the abort.
     */
    @Test
    void firstAbortionReasonIsKept() {
        final var first = new RuntimeException("first");
        exc.setProperty(ABORTION_REASON, first);
        assertEquals(ABORT, setProperty("${1/0}"));
        assertSame(first, exc.getProperty(ABORTION_REASON));
    }

    private Outcome setProperty(String value) {
        interceptor.setFieldName("result");
        interceptor.setValue(value);
        interceptor.init(router);
        return interceptor.handleRequest(exc);
    }
}