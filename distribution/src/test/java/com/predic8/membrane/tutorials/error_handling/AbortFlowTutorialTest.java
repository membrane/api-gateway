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

package com.predic8.membrane.tutorials.error_handling;

import com.predic8.membrane.examples.util.SubstringWaitableConsoleEvent;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertFalse;

public class AbortFlowTutorialTest extends AbstractErrorHandlingTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "20-Abort-Flow.yaml";
    }

    private static final String ABORT_FLOW = "Abort flow: 500 java.lang.ArithmeticException: / by zero";
    private static final String RESPONSE_FLOW = "Response flow: 200";

    @Test
    void abortBlockRunsInsteadOfResponseBlock() throws Exception {
        callAndWaitFor(500, ABORT_FLOW);
        assertFalse(logger.contains("Response flow:"), logger.toString());

        restartWith("""
                    - setProperty:
                        name: result
                        value: ${1/0}
                """, "");

        callAndWaitFor(200, RESPONSE_FLOW);
        assertFalse(logger.contains("Abort flow:"), logger.toString());
    }

    private void callAndWaitFor(int status, String message) throws Exception {
        final var logged = new SubstringWaitableConsoleEvent(process, message);
        // @formatter:off
        given()
        .when()
            .get(LOCALHOST_2000)
        .then()
            .statusCode(status);
        // @formatter:on
        logged.waitFor(5000);
    }
}
