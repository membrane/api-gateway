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

import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;

public class ProblemDetailsTutorialTest extends AbstractErrorHandlingTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "10-Problem-Details.yaml";
    }

    private static final String NOT_REACHABLE = "Target http://localhost:29999/ is not reachable.";

    @Test
    void detailsAreHiddenInProductionOnly() throws Exception {
        // @formatter:off
        given()
        .when()
            .get(LOCALHOST_2000)
        .then()
            .statusCode(502)
            .contentType("application/problem+json")
            .body("detail", equalTo(NOT_REACHABLE));

        given()
            .header("Accept", "application/xml")
        .when()
            .get(LOCALHOST_2000)
        .then()
            .statusCode(502)
            .contentType("application/problem+xml")
            .body("problem-details.detail", equalTo(NOT_REACHABLE));

        restartWith("production: false", "production: true");

        given()
        .when()
            .get(LOCALHOST_2000)
        .then()
            .statusCode(502)
            .contentType("application/problem+json")
            .body(not(containsString("29999")));
        // @formatter:on
    }
}
